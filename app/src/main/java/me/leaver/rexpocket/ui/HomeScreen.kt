package me.leaver.rexpocket.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.data.SavedHost
import kotlin.time.Duration.Companion.milliseconds

// The hosts, each with its sessions under it and their tabs under those: one list to search, one
// place to connect from.
//
// Everything sits on two keylines, the way the reference lines up: [KEY_MARK] for the host's mark,
// a session's name and a tab's tile, [KEY_TEXT] for every title. Trailing controls sit in 48 dp
// slots flush with the right edge, so a menu, a fold and a row's chevron share one centre line.

/** The page margin: the cards and the floating controls stand this far from the screen's edge. */
private val PAGE = 16.dp

/** The first keyline, inside the page margin: marks, session names, tiles. */
internal val KEY_MARK = 16.dp

/** The second keyline, inside the page margin: every title. */
internal val KEY_TEXT = 64.dp

internal val TILE = 32.dp

/** Outer corner radius for home tab cards (matches iOS 26 grouped inset rows). */
internal val TAB_CARD_RADIUS = Radius.groupCard
internal val TabCardShape = RoundedCornerShape(TAB_CARD_RADIUS)

/** One session of a host, with the tabs the phone knows of; [view] is null until it is loaded. */
private data class HomeSession(
    val session: ListedSession,
    val view: SessionView?,
    val tabs: List<WindowInfo>,
    val working: Boolean,
)

/** Active status for a tab card, prioritizing blocked (needs user) over working. */
private fun PocketState.tabActivityOf(window: WindowInfo): ProgramRecord? =
    window.blocks.firstNotNullOfOrNull { blockStatus[it.id]?.takeIf { r -> r.state == "blocked" } }
        ?: window.blocks.firstNotNullOfOrNull { blockStatus[it.id]?.takeIf { r -> r.state == "working" } }

/** Keeps a host's live tab cards visible across a brief reconnect instead of collapsing to Cached. */
internal fun shouldShowHostViews(state: PocketState): Boolean =
    state.phase == Phase.Live || (state.phase == Phase.Reconnecting && state.views.isNotEmpty())

/** The folds of the list, as one saveable value: which hosts and sessions are open. */
private val StringSetSaver = Saver<Set<String>, List<String>>(
    save = { it.toList() },
    restore = { it.toSet() },
)

private val HostFilterSaver = Saver<HostFilter, List<String>>(
    save = {
        listOf(
            it.mode.name,
            if (it.selectedHostIds == null) "all" else "selected",
        ) + it.selectedHostIds.orEmpty()
    },
    restore = {
        HostFilter(
            mode = HostFilterMode.entries.firstOrNull { mode -> mode.name == it.firstOrNull() } ?: HostFilterMode.All,
            selectedHostIds = if (it.getOrNull(1) == "selected") it.drop(2).toSet() else null,
        )
    },
)

@Immutable
internal data class HomeActions(
    val cachedSessions: (String) -> List<ListedSession>,
    val onBrowse: () -> Unit,
    val onConnect: (SavedHost) -> Unit,
    val onOpenSession: (SavedHost, String) -> Unit,
    val onOpenTab: (SavedHost, String, String, String?) -> Unit,
    val onNewSession: (SavedHost) -> Unit,
    val onNewTab: (SavedHost, String) -> Unit,
    val onDisconnect: (String) -> Unit,
    val onRetry: (String) -> Unit,
    val onDismissHostNotice: (String, Long) -> Unit,
    val onAddHost: () -> Unit,
    val onEditHost: (SavedHost) -> Unit,
    val onOpenSettings: () -> Unit,
    val onRefresh: () -> Unit,
    val onRenameSession: (hostId: String, sessionId: String, label: String) -> Unit,
    val onCloseSession: (hostId: String, sessionId: String) -> Unit,
    val onRenameTab: (hostId: String, sessionId: String, windowId: String, label: String) -> Unit,
    val onCloseTab: (hostId: String, sessionId: String, windowId: String) -> Unit,
    val onUndoCloseTab: () -> Unit,
    val onMarkAllActivityRead: (hostIds: Set<String>?) -> Unit,
)

private sealed interface HomeOverlay {
    data object AddMenu : HomeOverlay
    data object EyeMenu : HomeOverlay
    data object HostFilter : HomeOverlay
    data class HostMenu(val host: SavedHost) : HomeOverlay
    data class HostError(val host: SavedHost) : HomeOverlay
    data class SessionMenu(val hostId: String, val sessionId: String) : HomeOverlay
    data class RenameSession(val hostId: String, val sessionId: String, val currentLabel: String) : HomeOverlay
    data class CloseSession(
        val hostId: String,
        val sessionId: String,
        val label: String,
        val anchor: AnchorBounds? = null,
    ) : HomeOverlay

    data class RenameTab(
        val hostId: String,
        val sessionId: String,
        val windowId: String,
        val currentLabel: String,
        val defaultTitle: String,
    ) : HomeOverlay
}

internal val LocalHomePulse = compositionLocalOf<State<Int>> { mutableIntStateOf(0) }

@Composable
internal fun HomeScreen(
    hosts: List<SavedHost>,
    selectedHostId: String?,
    hostStates: Map<String, PocketState>,
    /** Non-null while shown beside an open terminal pane; collapses the sidebar and marks the open tab. */
    onCollapseSidebar: (() -> Unit)?,
    /** Caps list and floating-control width while keeping the atmospheric canvas edge-to-edge. */
    contentMaxWidth: Dp,
    opening: Opening?,
    pendingTabClose: PendingTabClose?,
    activityReadStamps: Map<ActivityBlockKey, String>,
    actions: HomeActions,
) {
    var overlay by remember { mutableStateOf<HomeOverlay?>(null) }
    val popoverOverlay = remember { SheetOverlayState() }
    // What the person was looking at survives the window being rebuilt under it, which a resize in
    // a free-form window does: the search stays open on its query, and the folds stay folded.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var activityMode by rememberSaveable { mutableStateOf(false) }
    var showIdleProcesses by rememberSaveable { mutableStateOf(true) }
    var activityGroupBy by rememberSaveable { mutableStateOf(ActivityGroupBy.Status) }
    var hostFilter by rememberSaveable(stateSaver = HostFilterSaver) { mutableStateOf(HostFilter()) }
    var collapsedHosts by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var collapsedSessions by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var collapsedActivitySections by rememberSaveable(stateSaver = StringSetSaver) {
        mutableStateOf(emptySet<String>())
    }
    val resources = LocalResources.current
    val keyboard = LocalSoftwareKeyboardController.current
    val closeSearch: () -> Unit = {
        searchOpen = false
        query = ""
        keyboard?.hide()
    }

    // Back closes the search first, as the platform's search does.
    BackHandler(enabled = searchOpen, onBack = closeSearch)

    val dismissOverlay: (HomeOverlay) -> Unit = { target -> if (overlay == target) overlay = null }

    if (hosts.isEmpty()) {
        LaunchedEffect(Unit) {
            if (searchOpen) closeSearch()
            overlay = null
        }
        EmptyHome(onAdd = actions.onAddHost, contentMaxWidth = contentMaxWidth)
    } else {
        val hostListState = rememberLazyListState()
        val activityListState = rememberLazyListState()
        val activeListState = if (activityMode) activityListState else hostListState
        // A user's drag supersedes automatic restore. Restoring the list position or
        // scrolling after an explicit open must not cancel that open.
        if (opening == null) {
            LaunchedEffect(activeListState, actions.onBrowse) {
                activeListState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>()
                    .collect { actions.onBrowse() }
            }
        }
        val q = query.trim().lowercase()
        // Visibility is independent from the connections and alerts owned by the model.
        val visibleHosts = remember(hosts, hostStates, hostFilter) {
            filterHomeHosts(hosts, hostStates, hostFilter)
        }
        val hasActivityBadge = remember(visibleHosts, hostStates, activityReadStamps, pendingTabClose) {
            hasHomeActivityBadge(visibleHosts, hostStates, activityReadStamps, pendingTabClose)
        }
        val canMarkAllRead = remember(visibleHosts, hostStates, activityReadStamps, pendingTabClose) {
            hasUnreadHomeActivity(visibleHosts, hostStates, activityReadStamps, pendingTabClose)
        }
        val rows =
            remember(activityMode, visibleHosts, hostStates, q, pendingTabClose, resources, actions.cachedSessions) {
                if (activityMode) {
                    emptyList()
                } else {
                    buildHomeRows(visibleHosts, hostStates, q, pendingTabClose, resources, actions.cachedSessions)
                }
            }
        val activityGroups = remember(
            activityMode,
            visibleHosts,
            hostStates,
            q,
            activityGroupBy,
            showIdleProcesses,
            activityReadStamps,
            pendingTabClose,
            resources,
        ) {
            if (!activityMode) {
                emptyList()
            } else {
                buildActivityGroups(
                    visibleHosts = visibleHosts,
                    hostStates = hostStates,
                    query = q,
                    groupBy = activityGroupBy,
                    showIdleProcesses = showIdleProcesses,
                    readStamps = activityReadStamps,
                    pendingTabClose = pendingTabClose,
                    resources = resources,
                )
            }
        }
        val pull = rememberHomePullToRefresh(activeListState, searchOpen, actions.onRefresh)
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listBackdrop = rememberGlassBackdrop(baseColor = Colors.bg)
        val swipeController = remember { SwipeDismissController() }
        val pulseNeeded = remember(visibleHosts, hostStates, rows, activityGroups, activityMode) {
            if (activityMode) {
                activityGroups.any { group -> group.items.any { it.record.state == "working" } }
            } else {
                visibleHosts.any { host ->
                    val phase = hostStates[host.id]?.phase
                    phase == Phase.Connecting || phase == Phase.Reconnecting
                } || rows.any { (_, sessions) -> sessions.any { it.working } }
            }
        }
        val pulseStep = remember { mutableIntStateOf(0) }
        if (pulseNeeded) {
            val lifecycleOwner = LocalLifecycleOwner.current
            LaunchedEffect(lifecycleOwner) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        delay(100.milliseconds)
                        pulseStep.intValue = (pulseStep.intValue + 1) % 24
                    }
                }
            }
        }
        fun onFloatingAction(action: () -> Unit) {
            swipeController.closeAll()
            actions.onBrowse()
            action()
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sideInset = if (contentMaxWidth != Dp.Unspecified && maxWidth > contentMaxWidth) {
                (maxWidth - contentMaxWidth) / 2 + PAGE
            } else {
                PAGE
            }
            val barWidthModifier = if (contentMaxWidth != Dp.Unspecified) {
                Modifier.widthIn(max = contentMaxWidth)
            } else {
                Modifier
            }
            // Single backdrop capture over the flat background for floating controls.
            CompositionLocalProvider(
                LocalSwipeDismissController provides swipeController,
                LocalHomePulse provides pulseStep,
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .dismissSwipeOnTapOutside(swipeController)
                        .layerBackdrop(listBackdrop)
                        .background(Colors.bg),
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                            .displayCutoutPadding()
                            .imePadding(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        HomeTopHeader(
                            searchOpen = searchOpen,
                            query = query,
                            onQuery = { query = it },
                            onCloseSearch = closeSearch,
                            onCollapseSidebar = onCollapseSidebar,
                            sideInset = sideInset,
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .nestedScroll(pull),
                        ) {
                            if (activityMode) {
                                HomeActivityList(
                                    groups = activityGroups,
                                    groupBy = activityGroupBy,
                                    visibleHostsEmpty = visibleHosts.isEmpty(),
                                    hostFilterMode = hostFilter.mode,
                                    searchOpen = searchOpen,
                                    detail = onCollapseSidebar != null,
                                    sideInset = sideInset,
                                    navBottom = navBottom,
                                    listState = activityListState,
                                    pullOffsetPx = { pull.offsetPx },
                                    selectedHostId = selectedHostId,
                                    opening = opening,
                                    collapsedSections = collapsedActivitySections,
                                    onToggleSectionCollapse = { id ->
                                        collapsedActivitySections = if (id in collapsedActivitySections) {
                                            collapsedActivitySections - id
                                        } else {
                                            collapsedActivitySections + id
                                        }
                                    },
                                    onRenameTab = { hostId, sessionId, windowId, currentLabel, defaultTitle ->
                                        overlay = HomeOverlay.RenameTab(
                                            hostId,
                                            sessionId,
                                            windowId,
                                            currentLabel,
                                            defaultTitle,
                                        )
                                    },
                                    onResetFilters = {
                                        actions.onBrowse()
                                        hostFilter = hostFilter.copy(mode = HostFilterMode.All)
                                        activityMode = false
                                        closeSearch()
                                    },
                                    actions = actions,
                                )
                            } else {
                                HomeHostList(
                                    rows = rows,
                                    visibleHostsEmpty = visibleHosts.isEmpty(),
                                    hostFilterMode = hostFilter.mode,
                                    searchOpen = searchOpen,
                                    detail = onCollapseSidebar != null,
                                    sideInset = sideInset,
                                    navBottom = navBottom,
                                    listState = hostListState,
                                    pullOffsetPx = { pull.offsetPx },
                                    selectedHostId = selectedHostId,
                                    hostStates = hostStates,
                                    opening = opening,
                                    collapsedHosts = collapsedHosts,
                                    collapsedSessions = collapsedSessions,
                                    onToggleHostCollapse = { id ->
                                        collapsedHosts =
                                            if (id in collapsedHosts) collapsedHosts - id else collapsedHosts + id
                                    },
                                    onToggleSessionCollapse = { key ->
                                        collapsedSessions =
                                            if (key in
                                                collapsedSessions
                                            ) {
                                                collapsedSessions - key
                                            } else {
                                                collapsedSessions + key
                                            }
                                    },
                                    overlay = overlay,
                                    popoverOverlay = popoverOverlay,
                                    onOverlay = { overlay = it },
                                    onDismissOverlay = dismissOverlay,
                                    onResetFilters = {
                                        actions.onBrowse()
                                        hostFilter = hostFilter.copy(mode = HostFilterMode.All)
                                        closeSearch()
                                    },
                                    actions = actions,
                                )
                            }
                            val pullVisible by remember(pull) {
                                derivedStateOf { pull.offsetPx > 0.5f || pull.refreshing }
                            }
                            if (!searchOpen && pullVisible) {
                                PullToRefreshPill(pull, Modifier.align(Alignment.TopCenter))
                            }
                        }
                    }
                }
            }
            if (!searchOpen) {
                CompositionLocalProvider(LocalGlassBackdrop provides listBackdrop) {
                    FloatingControls(
                        hostFilterMode = hostFilter.mode,
                        onHostFilter = { onFloatingAction { overlay = HomeOverlay.HostFilter } },
                        onSettings = { onFloatingAction(actions.onOpenSettings) },
                        onSearch = {
                            onFloatingAction {
                                if (overlay == HomeOverlay.AddMenu || overlay == HomeOverlay.EyeMenu) overlay = null
                                searchOpen = true
                            }
                        },
                        eyeButton = {
                            EyeActivityButton(
                                active = activityMode,
                                hasActivityBadge = hasActivityBadge,
                                menuOpen = overlay == HomeOverlay.EyeMenu,
                                showIdleProcesses = showIdleProcesses,
                                groupBy = activityGroupBy,
                                canMarkAllRead = canMarkAllRead,
                                popoverOverlay = popoverOverlay,
                                onToggle = { onFloatingAction { activityMode = !activityMode } },
                                onOpenMenu = { onFloatingAction { overlay = HomeOverlay.EyeMenu } },
                                onDismissMenu = { dismissOverlay(HomeOverlay.EyeMenu) },
                                onToggleIdleProcesses = { showIdleProcesses = !showIdleProcesses },
                                onSelectGroupBy = { activityGroupBy = it },
                                onMarkAllRead = {
                                    actions.onMarkAllActivityRead(visibleHosts.mapTo(HashSet()) { it.id })
                                },
                            )
                        },
                        addButton = {
                            Box {
                                RoundButton(
                                    R.drawable.ic_add,
                                    stringResource(R.string.action_add),
                                    { onFloatingAction { overlay = HomeOverlay.AddMenu } },
                                    floating = true,
                                    tint = Colors.ink,
                                    size = 50.dp,
                                    iconSize = 22.dp,
                                )
                                HomeAddMenu(
                                    expanded = overlay == HomeOverlay.AddMenu,
                                    hosts = hosts,
                                    hostStates = hostStates,
                                    cachedSessions = actions.cachedSessions,
                                    overlay = popoverOverlay,
                                    onNewTab = actions.onNewTab,
                                    onNewSession = actions.onNewSession,
                                    onHostError = { host -> overlay = HomeOverlay.HostError(host) },
                                    onAddHost = actions.onAddHost,
                                    onDismissRequest = { dismissOverlay(HomeOverlay.AddMenu) },
                                )
                            }
                        },
                        modifier = barWidthModifier.align(Alignment.BottomCenter),
                    )
                }
            }
            CompositionLocalProvider(LocalGlassBackdrop provides listBackdrop) {
                TabClosedUndoPill(
                    visible = pendingTabClose?.canUndo == true,
                    onUndo = { onFloatingAction(actions.onUndoCloseTab) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(top = if (searchOpen) 74.dp else 12.dp),
                )
            }
            SheetOverlayHost(popoverOverlay, listBackdrop)
        }
    }

    HomeOverlays(
        hosts = hosts,
        hostStates = hostStates,
        hostFilter = hostFilter,
        onHostFilterChange = { hostFilter = it },
        overlay = overlay,
        popoverOverlay = popoverOverlay,
        onDismissOverlay = dismissOverlay,
        actions = actions,
    )
}

private fun filterHomeHosts(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    hostFilter: HostFilter,
): List<SavedHost> = hosts.filter { host -> hostFilter.includes(host.id, hostStates[host.id]?.phase) }

private fun buildHomeRows(
    visibleHosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    q: String,
    pendingTabClose: PendingTabClose?,
    resources: Resources,
    cachedSessions: (String) -> List<ListedSession>,
): List<Pair<SavedHost, List<HomeSession>>> = visibleHosts.mapNotNull { host ->
    val state = hostStates[host.id] ?: PocketState()
    val showViews = shouldShowHostViews(state)
    val allSessions = if (showViews) state.sessions else cachedSessions(host.id)
    val hostMatch = q.isEmpty() ||
        host.label.contains(q, ignoreCase = true) ||
        host.host.contains(q, ignoreCase = true)
    val sessions = allSessions.mapNotNull { session ->
        val view = if (showViews) state.views[session.id] else null
        val tabs = view?.windows.orEmpty().filterNot { w ->
            pendingTabClose?.hides(host.id, session.id, w.id) == true
        }
        val sessionWorking = tabs.any { window -> window.blocks.any { state.blockStatus[it.id]?.state == "working" } }
        val labelMatch = hostMatch || session.label.contains(q, ignoreCase = true)
        val shownTabs = if (labelMatch || view == null) {
            tabs
        } else {
            tabs.filter {
                resolveTabTitle(view, it, state) { n -> resources.getString(R.string.tab_number, n) }
                    .fullText.contains(q, ignoreCase = true)
            }
        }
        if (!labelMatch && shownTabs.isEmpty()) return@mapNotNull null
        HomeSession(session, view, shownTabs, sessionWorking)
    }
    if (sessions.isEmpty() && !hostMatch) return@mapNotNull null
    host to sessions
}

private enum class TopHeaderMode { Hidden, Sidebar, Search }

@Composable
private fun HomeTopHeader(
    searchOpen: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onCollapseSidebar: (() -> Unit)?,
    sideInset: Dp,
) {
    val currentCollapseSidebar by rememberUpdatedState(onCollapseSidebar)
    val topHeader = when {
        searchOpen -> TopHeaderMode.Search
        onCollapseSidebar != null -> TopHeaderMode.Sidebar
        else -> TopHeaderMode.Hidden
    }
    AnimatedContent(
        targetState = topHeader,
        transitionSpec = {
            fadeIn(tween(200, easing = SheetEaseOut)) togetherWith
                fadeOut(tween(150, easing = SheetEaseOut)) using
                SizeTransform(clip = true) { _, _ ->
                    spring(dampingRatio = 0.90f, stiffness = 360f)
                }
        },
        contentAlignment = Alignment.TopCenter,
        label = "homeTopHeader",
        modifier = Modifier.fillMaxWidth(),
    ) { header ->
        when (header) {
            TopHeaderMode.Search -> SearchBar(
                query = query,
                onQuery = onQuery,
                onClose = onCloseSearch,
                horizontalPadding = sideInset,
            )

            TopHeaderMode.Sidebar -> Row(
                Modifier.fillMaxWidth().padding(start = PAGE, end = 10.dp, top = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SidebarToggleButton(
                    collapsed = false,
                    onClick = { currentCollapseSidebar?.invoke() },
                )
            }

            TopHeaderMode.Hidden -> Spacer(Modifier.fillMaxWidth())
        }
    }
}

@Stable
private class HomePullToRefresh(
    val triggerPx: Float,
    private val maxPx: Float,
    private val scope: CoroutineScope,
    private val haptics: HapticFeedback,
    private val searchOpenState: State<Boolean>,
    private val onRefreshState: State<() -> Unit>,
) : NestedScrollConnection {
    private val pullPx = Animatable(0f)
    private var rawPull = 0f
    private var settleJob: Job? = null

    val offsetPx: Float get() = pullPx.value
    var armed by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set

    private fun syncFromActiveSettle() {
        if (settleJob?.isActive == true) {
            settleJob?.cancel()
            rawPull = pullPx.value
        }
    }

    fun cancelAndClear() {
        rawPull = 0f
        armed = false
        settleJob?.cancel()
        settleJob = null
        refreshing = false
    }

    suspend fun snapToZero() {
        pullPx.snapTo(0f)
    }

    fun resetIfAbandoned() {
        if (rawPull <= 0f || refreshing) return
        rawPull = 0f
        armed = false
        settleJob?.cancel()
        settleJob = scope.launch {
            pullPx.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 420f))
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (searchOpenState.value || refreshing || source != NestedScrollSource.UserInput || available.y >= 0f) {
            return Offset.Zero
        }
        syncFromActiveSettle()
        if (rawPull <= 0f) return Offset.Zero
        val consumedY = maxOf(available.y, -rawPull)
        rawPull = (rawPull + consumedY).coerceAtLeast(0f)
        armed = rawPull >= triggerPx
        scope.launch(start = CoroutineStart.UNDISPATCHED) { pullPx.snapTo(rawPull) }
        return Offset(0f, consumedY)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (searchOpenState.value || refreshing || source != NestedScrollSource.UserInput || available.y <= 0f) {
            return Offset.Zero
        }
        syncFromActiveSettle()
        val next = (rawPull + available.y * 0.55f).coerceIn(0f, maxPx)
        if (rawPull < triggerPx && next >= triggerPx) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        rawPull = next
        armed = rawPull >= triggerPx
        scope.launch(start = CoroutineStart.UNDISPATCHED) { pullPx.snapTo(rawPull) }
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (rawPull <= 0f) return Velocity.Zero
        val shouldRefresh = !searchOpenState.value && !refreshing && rawPull >= triggerPx
        rawPull = 0f
        armed = false
        settleJob?.cancel()
        if (shouldRefresh) {
            refreshing = true
            onRefreshState.value()
            settleJob = scope.launch {
                try {
                    pullPx.animateTo(triggerPx * 0.8f, spring(dampingRatio = 0.85f, stiffness = 420f))
                    delay(600.milliseconds)
                    pullPx.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 420f))
                } finally {
                    refreshing = false
                }
            }
            return available
        }
        settleJob = scope.launch {
            pullPx.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 420f))
        }
        return if (available.y > 0f) Velocity(0f, available.y) else Velocity.Zero
    }
}

@Composable
private fun rememberHomePullToRefresh(
    listState: LazyListState,
    searchOpen: Boolean,
    onRefresh: () -> Unit,
): HomePullToRefresh {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val triggerPx = with(density) { 64.dp.toPx() }
    val maxPx = with(density) { 96.dp.toPx() }
    val searchOpenState = rememberUpdatedState(searchOpen)
    val onRefreshState = rememberUpdatedState(onRefresh)
    val pull = remember(triggerPx, maxPx, scope, haptics) {
        HomePullToRefresh(triggerPx, maxPx, scope, haptics, searchOpenState, onRefreshState)
    }
    DisposableEffect(pull) {
        onDispose { pull.cancelAndClear() }
    }
    LaunchedEffect(searchOpen, pull) {
        if (searchOpen) {
            pull.cancelAndClear()
            pull.snapToZero()
        }
    }
    LaunchedEffect(listState, pull) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (!scrolling && !searchOpenState.value) {
                    pull.resetIfAbandoned()
                }
            }
    }
    return pull
}

@Composable
private fun HomeHostList(
    rows: List<Pair<SavedHost, List<HomeSession>>>,
    visibleHostsEmpty: Boolean,
    hostFilterMode: HostFilterMode,
    searchOpen: Boolean,
    detail: Boolean,
    sideInset: Dp,
    navBottom: Dp,
    listState: LazyListState,
    pullOffsetPx: () -> Float,
    selectedHostId: String?,
    hostStates: Map<String, PocketState>,
    opening: Opening?,
    collapsedHosts: Set<String>,
    collapsedSessions: Set<String>,
    onToggleHostCollapse: (String) -> Unit,
    onToggleSessionCollapse: (String) -> Unit,
    overlay: HomeOverlay?,
    popoverOverlay: SheetOverlayState,
    onOverlay: (HomeOverlay) -> Unit,
    onDismissOverlay: (HomeOverlay) -> Unit,
    onResetFilters: () -> Unit,
    actions: HomeActions,
) {
    LazyColumn(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = pullOffsetPx() * 0.55f },
        state = listState,
        contentPadding = PaddingValues(
            start = sideInset,
            end = sideInset,
            top = if (searchOpen || detail) 0.dp else 8.dp,
            // Clear of the floating controls, so the last tab can be scrolled above them.
            bottom = if (searchOpen) 16.dp else navBottom + 110.dp,
        ),
    ) {
        rows.forEachIndexed { index, (host, sessions) ->
            val state = hostStates[host.id]
            val live = state?.phase == Phase.Live
            val showViews = state != null && shouldShowHostViews(state)
            val hostExpanded = host.id !in collapsedHosts || searchOpen
            item(key = "host-${host.id}", contentType = "host") {
                val settledProblem = state?.let {
                    rememberSettledProblem(it.phase, it.problem.takeIf { _ -> it.phase != Phase.Live })
                }
                val displayPhase = state?.phase?.let { rememberSettledPhase(it) }
                Column(Modifier.animateItem()) {
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    HostHeader(
                        host = host,
                        phase = displayPhase,
                        expanded = hostExpanded,
                        onToggle = {
                            if (state != null) {
                                actions.onBrowse()
                                if (!searchOpen) onToggleHostCollapse(host.id)
                            } else {
                                actions.onConnect(host)
                            }
                        },
                        onError = if (settledProblem != null) {
                            {
                                actions.onBrowse()
                                onOverlay(HomeOverlay.HostError(host))
                            }
                        } else {
                            null
                        },
                        onMenu = {
                            actions.onBrowse()
                            onOverlay(HomeOverlay.HostMenu(host))
                        },
                    )
                    if (state != null) HostNotice(state) { actions.onDismissHostNotice(host.id, it) }
                }
            }
            if (hostExpanded) {
                sessions.forEach { row ->
                    val sessionKey = sessionRowKey(host.id, row.session.id)
                    val sessionExpanded = sessionKey !in collapsedSessions || searchOpen
                    val sessionOpening =
                        opening?.takeIf { it.hostId == host.id && it.sessionId == row.session.id }
                    val openingThis = sessionOpening != null
                    item(key = sessionKey, contentType = "session") {
                        val activeMenu = overlay as? HomeOverlay.SessionMenu
                        val menuExpanded = activeMenu?.hostId == host.id && activeMenu.sessionId == row.session.id
                        val sessionAnchor = rememberAnchorBounds()
                        Box(Modifier.animateItem().popoverAnchor(sessionAnchor)) {
                            SessionHeader(
                                row = row,
                                live = live,
                                opening = openingThis,
                                expanded = sessionExpanded,
                                onToggle = {
                                    if (row.view == null) {
                                        actions.onOpenSession(host, row.session.id)
                                    } else {
                                        actions.onBrowse()
                                        if (!searchOpen) onToggleSessionCollapse(sessionKey)
                                    }
                                },
                                onLongClick = {
                                    actions.onBrowse()
                                    onOverlay(HomeOverlay.SessionMenu(host.id, row.session.id))
                                },
                                onRename = {
                                    onOverlay(HomeOverlay.RenameSession(host.id, row.session.id, row.session.label))
                                },
                                onClose = {
                                    onOverlay(
                                        HomeOverlay.CloseSession(
                                            host.id,
                                            row.session.id,
                                            row.session.label,
                                            sessionAnchor,
                                        ),
                                    )
                                },
                                onNewTab = { actions.onNewTab(host, row.session.id) },
                            )
                            GlassDropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { if (activeMenu != null) onDismissOverlay(activeMenu) },
                                overlay = popoverOverlay,
                                maxWidth = 224.dp,
                            ) {
                                Column(
                                    Modifier.width(IntrinsicSize.Max).padding(horizontal = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    GlassPopoverAction(
                                        label = stringResource(R.string.menu_rename_session),
                                        icon = R.drawable.ic_edit,
                                        color = Colors.ink,
                                        onClick = {
                                            onOverlay(
                                                HomeOverlay.RenameSession(
                                                    host.id,
                                                    row.session.id,
                                                    row.session.label,
                                                ),
                                            )
                                        },
                                    )
                                    GlassPopoverAction(
                                        label = stringResource(R.string.menu_kill_session),
                                        icon = R.drawable.ic_close,
                                        color = Colors.danger,
                                        onClick = {
                                            onOverlay(
                                                HomeOverlay.CloseSession(
                                                    host.id,
                                                    row.session.id,
                                                    row.session.label,
                                                    sessionAnchor,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (sessionExpanded) {
                        item(key = tabsRowKey(host.id, row.session.id), contentType = "tabs") {
                            Column(Modifier.animateItem()) {
                                val view = row.view
                                if (row.tabs.isEmpty() || view == null || state == null) {
                                    EmptyTabs(
                                        text = when {
                                            openingThis -> stringResource(R.string.session_opening)
                                            !showViews -> stringResource(R.string.session_cached)
                                            view == null -> stringResource(R.string.session_open_to_load)
                                            else -> stringResource(R.string.no_tabs)
                                        },
                                        canOpen = view == null && !openingThis,
                                        onOpen = { actions.onOpenSession(host, row.session.id) },
                                    )
                                } else {
                                    TabCard(
                                        hostId = host.id,
                                        row = row,
                                        view = view,
                                        state = state,
                                        opening = sessionOpening,
                                        open =
                                        detail && showViews && selectedHostId == host.id &&
                                            state.activeSessionId == row.session.id,
                                        swipeEnabled = live && !searchOpen,
                                        onOpen = { windowId ->
                                            actions.onOpenTab(host, row.session.id, windowId, null)
                                        },
                                        onRenameTab = { windowId, label, defaultTitle ->
                                            onOverlay(
                                                HomeOverlay.RenameTab(
                                                    host.id,
                                                    row.session.id,
                                                    windowId,
                                                    label,
                                                    defaultTitle,
                                                ),
                                            )
                                        },
                                        onCloseTab = { windowId ->
                                            actions.onCloseTab(host.id, row.session.id, windowId)
                                        },
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            item(key = "no-matching-hosts", contentType = "empty") {
                NotFound(
                    text = stringResource(
                        when {
                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Online ->
                                R.string.host_filter_no_online

                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Selected ->
                                R.string.host_filter_no_selected

                            else -> R.string.search_none
                        },
                    ),
                    onReset = onResetFilters,
                )
            }
        }
    }
}

@Composable
private fun PullToRefreshPill(pull: HomePullToRefresh, modifier: Modifier = Modifier) {
    Row(
        modifier
            .padding(top = 6.dp)
            .clearAndSetSemantics {}
            .graphicsLayer {
                val p = (pull.offsetPx / pull.triggerPx).coerceIn(0f, 1f)
                alpha = p
                val s = 0.78f + 0.22f * p
                scaleX = s
                scaleY = s
                translationY = pull.offsetPx * 0.15f - 10.dp.toPx() * (1f - p)
            }
            .height(40.dp)
            .glassCard(CapsuleShape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Glyph(
            R.drawable.ic_swap,
            if (pull.armed || pull.refreshing) Colors.accent else Colors.muted,
            size = 18.dp,
        )
        Text(
            stringResource(
                when {
                    pull.refreshing -> R.string.refreshing
                    pull.armed -> R.string.release_to_refresh
                    else -> R.string.pull_to_refresh
                },
            ),
            color = if (pull.armed || pull.refreshing) Colors.ink else Colors.muted,
            fontSize = TextStyles.label,
            fontWeight = if (pull.armed || pull.refreshing) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun HomeOverlays(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    hostFilter: HostFilter,
    onHostFilterChange: (HostFilter) -> Unit,
    overlay: HomeOverlay?,
    popoverOverlay: SheetOverlayState,
    onDismissOverlay: (HomeOverlay) -> Unit,
    actions: HomeActions,
) {
    when (overlay) {
        null, HomeOverlay.AddMenu, HomeOverlay.EyeMenu, is HomeOverlay.SessionMenu -> Unit

        HomeOverlay.HostFilter -> HostFilterSheet(
            hosts = hosts,
            hostStates = hostStates,
            filter = hostFilter,
            onMode = { onHostFilterChange(hostFilter.selectMode(it, hosts.map { host -> host.id })) },
            onToggle = { onHostFilterChange(hostFilter.toggle(it, hosts.map { host -> host.id })) },
            onDismiss = { onDismissOverlay(overlay) },
        )

        is HomeOverlay.RenameSession -> RenameDialog(
            title = stringResource(R.string.menu_rename_session),
            currentLabel = overlay.currentLabel,
            key = Triple("session", overlay.hostId, overlay.sessionId),
            onDismiss = { onDismissOverlay(overlay) },
            onSave = { actions.onRenameSession(overlay.hostId, overlay.sessionId, it) },
        )

        is HomeOverlay.CloseSession -> {
            ConfirmDialog(
                title = stringResource(R.string.confirm_kill_session, overlay.label),
                body = stringResource(R.string.confirm_kill_session_body),
                confirmLabel = stringResource(R.string.action_close),
                destructive = true,
                anchor = overlay.anchor,
                overlay = popoverOverlay,
                onDismiss = { onDismissOverlay(overlay) },
                onConfirm = {
                    onDismissOverlay(overlay)
                    actions.onCloseSession(overlay.hostId, overlay.sessionId)
                },
            )
        }

        is HomeOverlay.RenameTab -> RenameDialog(
            title = stringResource(R.string.menu_rename_tab),
            currentLabel = overlay.currentLabel,
            placeholder = overlay.defaultTitle,
            key = Triple(overlay.hostId, overlay.sessionId, overlay.windowId),
            allowBlank = true,
            onDismiss = { onDismissOverlay(overlay) },
            onSave = { actions.onRenameTab(overlay.hostId, overlay.sessionId, overlay.windowId, it) },
        )

        is HomeOverlay.HostError -> {
            val state = hostStates[overlay.host.id]
            val problem = state?.problem?.takeIf { state.phase != Phase.Live }
            if (problem == null) {
                LaunchedEffect(overlay) { onDismissOverlay(overlay) }
            } else {
                ActionSheet(onDismiss = { onDismissOverlay(overlay) }, title = overlay.host.label) {
                    Spacer(Modifier.height(Space.m))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .glassCard()
                            .padding(Space.l),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        Glyph(R.drawable.ic_error, Colors.amber, size = 22.dp)
                        Text(
                            problemText(problem, state.endpointLabel),
                            color = Colors.ink,
                            fontSize = TextStyles.body,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(Space.l))
                    PrimaryButton(stringResource(R.string.action_retry)) {
                        close { actions.onRetry(overlay.host.id) }
                    }
                }
            }
        }

        is HomeOverlay.HostMenu -> {
            val host = overlay.host
            ActionSheet(onDismiss = { onDismissOverlay(overlay) }, title = host.label) {
                Group {
                    SheetItem(stringResource(R.string.session_new), icon = R.drawable.ic_add) {
                        actions.onNewSession(host)
                    }
                    SheetItem(stringResource(R.string.action_edit_host), icon = R.drawable.ic_edit) {
                        actions.onEditHost(host)
                    }
                    if (host.id in hostStates) {
                        SheetItem(
                            stringResource(R.string.action_disconnect),
                            color = Colors.danger,
                            icon = R.drawable.ic_disconnect,
                        ) {
                            actions.onDisconnect(host.id)
                        }
                    }
                }
            }
        }
    }
}

/** The fold's chevron: down while open, turned to point right while folded. */
@Composable
internal fun FoldChevron(expanded: Boolean) {
    val turn = animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 400f),
        label = "fold",
    )
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Glyph(R.drawable.ic_expand, Colors.muted, Modifier.graphicsLayer { rotationZ = turn.value })
    }
}

/**
 * One host: its mark (or an activity spinner while connecting) and its name, a connecting subtitle
 * while dialing, or a trailing warning icon that opens the failure sheet when the connection
 * failed. Tapping it folds its sessions, or connects it when not connected; the menu opens host
 * actions.
 */
@Composable
private fun HostHeader(
    host: SavedHost,
    phase: Phase?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onError: (() -> Unit)?,
    onMenu: () -> Unit,
) {
    val connecting = onError == null && (phase == Phase.Connecting || phase == Phase.Reconnecting)
    val folded = stringResource(R.string.state_folded)
    val connectingLabel = when (phase) {
        Phase.Reconnecting -> stringResource(R.string.status_reconnecting)
        else -> stringResource(R.string.status_connecting_short)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(Radius.card))
            .clickable(onClick = onToggle)
            .semantics { if (phase != null && !expanded) stateDescription = folded }
            .padding(start = KEY_MARK),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (connecting) {
            HostConnectingSpinner(Modifier.size(24.dp))
        } else {
            Glyph(host.icon.drawableRes, if (phase == Phase.Live) Colors.ink else Colors.muted, size = 24.dp)
        }
        Spacer(Modifier.width(KEY_TEXT - KEY_MARK - 24.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    host.label,
                    color = Colors.ink,
                    fontSize = TextStyles.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (phase != null && !expanded) {
                    Spacer(Modifier.width(4.dp))
                    Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 18.dp)
                }
            }
            if (connecting) {
                Spacer(Modifier.height(2.dp))
                Text(
                    connectingLabel,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onError != null) {
            RoundButton(
                R.drawable.ic_error,
                stringResource(R.string.status_failed),
                onError,
                tint = Colors.amber,
                size = 48.dp,
            )
        }
        RoundButton(R.drawable.ic_more, stringResource(R.string.action_more), onMenu, tint = Colors.muted, size = 48.dp)
    }
}

private val HOST_SPINNER_COS = FloatArray(8) { i -> kotlin.math.cos(i * (Math.PI / 4.0)).toFloat() }
private val HOST_SPINNER_SIN = FloatArray(8) { i -> kotlin.math.sin(i * (Math.PI / 4.0)).toFloat() }
private val TAB_WORKING_DOT_ALPHAS = FloatArray(12) { idx ->
    val phase = idx / 12.0 * (2.0 * Math.PI)
    val wave = ((kotlin.math.cos(phase) + 1.0) * 0.5).toFloat()
    0.28f + 0.67f * wave
}

/**
 * 8-spoke iOS-style radial activity spinner driven by the screen's shared 10 Hz [LocalHomePulse],
 * keeping all connecting hosts phase-aligned on one redraw cadence.
 */
@Composable
private fun HostConnectingSpinner(modifier: Modifier = Modifier) {
    val pulse = LocalHomePulse.current
    val color = Colors.muted
    Canvas(modifier = modifier) {
        val step = pulse.value and 7
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val rInner = size.minDimension * 0.22f
        val rOuter = size.minDimension * 0.42f
        val stroke = (size.minDimension * 0.095f).coerceAtLeast(1.8.dp.toPx())
        for (i in 0 until 8) {
            val age = (step - i + 8) and 7
            val alpha = 1f - age * 0.11f
            val cos = HOST_SPINNER_COS[i]
            val sin = HOST_SPINNER_SIN[i]
            drawLine(
                color = color.copy(alpha = alpha),
                start = Offset(cx + cos * rInner, cy + sin * rInner),
                end = Offset(cx + cos * rOuter, cy + sin * rOuter),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** A recent action failure on a connected host (e.g. a server-rejected session or tab action). */
@Composable
private fun HostNotice(state: PocketState, onDismiss: (Long) -> Unit) {
    val notice = state.notice ?: return
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Radius.chip))
            .clickable { onDismiss(notice.id) }
            .padding(start = KEY_TEXT, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            problemText(notice.problem, state.endpointLabel),
            color = Colors.danger,
            fontSize = TextStyles.label,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(R.string.action_dismiss),
            color = Colors.accent,
            fontSize = TextStyles.label,
        )
    }
}

/**
 * A session under its host: a quiet group label, the plus that makes a tab in it, and the fold.
 * Long-pressing opens its action sheet when live.
 */
@Composable
private fun SessionHeader(
    row: HomeSession,
    live: Boolean,
    opening: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onLongClick: () -> Unit,
    onRename: () -> Unit,
    onClose: () -> Unit,
    onNewTab: () -> Unit,
) {
    val renameLabel = stringResource(R.string.menu_rename_session)
    val closeLabel = stringResource(R.string.menu_kill_session)
    val detail = when {
        opening -> stringResource(R.string.session_opening)
        !live -> stringResource(R.string.session_cached)
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Radius.chip))
            .combinedClickable(
                onClick = onToggle,
                onLongClick = if (live) onLongClick else null,
            )
            .semantics {
                if (live) {
                    customActions = listOf(
                        CustomAccessibilityAction(renameLabel) {
                            onRename()
                            true
                        },
                        CustomAccessibilityAction(closeLabel) {
                            onClose()
                            true
                        },
                    )
                }
            }
            .padding(start = KEY_MARK),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                row.session.label,
                color = Colors.muted,
                fontSize = TextStyles.subhead,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (detail != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    detail,
                    color = if (opening) Colors.accent else Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1,
                )
            }
        }
        RoundButton(
            R.drawable.ic_add_circle,
            stringResource(R.string.menu_new_tab),
            onNewTab,
            tint = Colors.muted,
            size = 48.dp,
            enabled = !opening,
        )
        FoldChevron(expanded || row.view == null)
    }
}

/** The tabs of one session, on one card, hairlines between rows from the title's keyline. */
@Composable
private fun TabCard(
    hostId: String,
    row: HomeSession,
    view: SessionView,
    state: PocketState,
    opening: Opening?,
    /** True for the session whose tab the pane beside the list is showing. */
    open: Boolean,
    swipeEnabled: Boolean,
    onOpen: (String) -> Unit,
    onRenameTab: (windowId: String, currentLabel: String, defaultTitle: String) -> Unit,
    onCloseTab: (windowId: String) -> Unit,
) {
    val cardBg = Colors.cardGlass.compositeOver(Colors.bg)
    val rimBrush = glassSheetRimBrush(Colors.isDark)
    val renameLabel = stringResource(R.string.menu_rename_tab)
    val closeLabel = stringResource(R.string.menu_close_tab)
    val resources = LocalResources.current
    val tabTitles = remember(row.tabs, view, state.titles, state.programs, state.directories, resources) {
        row.tabs.associate { tab ->
            tab.id to resolveTabTitle(view, tab, state) { index -> resources.getString(R.string.tab_number, index) }
        }
    }
    SwipeableCardGroup(
        groupKey = row.session.id,
        items = row.tabs,
        itemId = { it.id },
        cardRadius = TAB_CARD_RADIUS,
        surfaceColor = cardBg,
        rimBrush = rimBrush,
        dividerStart = KEY_TEXT,
        dividerEnd = KEY_MARK,
        swipeEnabled = swipeEnabled,
        restingContainerModifier = Modifier.glassCard(TabCardShape),
        rowEnabled = { window -> opening?.blocks(Opening.Existing(hostId, row.session.id, window.id)) != true },
        primaryAction = { window ->
            val defaultTitle = defaultTabTitle(view, window, state).fullText
            SwipeAction(
                icon = R.drawable.ic_edit,
                label = renameLabel,
                fill = Colors.accentFill,
                contentColor = Colors.onAccent,
                onClick = { onRenameTab(window.id, customTabLabel(window.label), defaultTitle) },
            )
        },
        secondaryAction = { window ->
            SwipeAction(
                icon = R.drawable.ic_close,
                label = closeLabel,
                fill = Colors.dangerFill,
                contentColor = Colors.onDangerFill,
                onClick = { onCloseTab(window.id) },
            )
        },
    ) { window ->
        val title = tabTitles.getValue(window.id)
        val activity = state.tabActivityOf(window)
        val tabOpening = opening?.blocks(Opening.Existing(hostId, row.session.id, window.id)) == true
        TabRow(
            title = title,
            window = window,
            state = state,
            activity = activity,
            cardBg = cardBg,
            opening = tabOpening,
            open = open && window.id == state.view?.activeWindowId,
            onOpen = { onOpen(window.id) },
        )
    }
}

/**
 * One tab row with Rex iOS's information density: card-deck stacked pane tile on the left,
 * single-line primary title (falling back to the shell working directory when unnamed), and an
 * inline pulsing running indicator (or amber attention status when waiting) before the chevron.
 */
@Composable
private fun TabRow(
    title: TabTitle,
    window: WindowInfo,
    state: PocketState,
    activity: ProgramRecord?,
    cardBg: Color,
    opening: Boolean,
    /** True for the tab the pane beside the list is showing. */
    open: Boolean,
    onOpen: () -> Unit,
) {
    val selected = stringResource(R.string.state_selected)
    val working = activity?.state == "working"
    val waiting = activity?.state == "blocked"
    val statusText = activity?.let { statusWord(it) }.orEmpty()

    Box(
        Modifier.fillMaxWidth()
            .background(if (open) Colors.keyOn else Color.Transparent)
            .clickable(enabled = !opening, role = Role.Button, onClick = onOpen)
            .semantics {
                val parts = buildList {
                    if (open) add(selected)
                    if (statusText.isNotEmpty()) add(statusText)
                }
                if (parts.isNotEmpty()) stateDescription = parts.joinToString(", ")
            },
    ) {
        if (open) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(width = 3.dp, height = 28.dp)
                    .clip(CircleShape)
                    .background(Colors.accent),
            )
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .padding(start = KEY_MARK, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val surface = if (open) Colors.keyOn.compositeOver(cardBg) else cardBg
            TabPaneIcons(window, state, size = TILE, outline = surface)
            Spacer(Modifier.width(KEY_TEXT - KEY_MARK - TILE))
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                TabTitleLabel(
                    title = title,
                    color = Colors.ink,
                    fontWeight = FontWeight.Medium,
                )
                if (waiting && statusText.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        statusText,
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (working) {
                Spacer(Modifier.width(8.dp))
                TabWorkingDots()
                Spacer(Modifier.width(4.dp))
            } else if (waiting) {
                Spacer(Modifier.width(8.dp))
                Dot(Colors.amber, 7.dp)
                Spacer(Modifier.width(6.dp))
            }
            Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 22.dp)
        }
    }
}

/**
 * Compact 3-dot inline running indicator driven by the screen's shared 10 Hz [LocalHomePulse],
 * keeping all working tabs phase-aligned without multiplying [LayerBackdrop] redraws.
 */
@Composable
internal fun TabWorkingDots(modifier: Modifier = Modifier) {
    val pulse = LocalHomePulse.current
    val dotColor = Colors.muted
    Canvas(modifier.size(width = 18.dp, height = 10.dp)) {
        val radius = 2.dp.toPx()
        val cy = size.height * 0.5f
        val step = pulse.value % 12
        for (i in 0..2) {
            val cx = when (i) {
                0 -> radius
                1 -> size.width * 0.5f
                else -> size.width - radius
            }
            val alpha = TAB_WORKING_DOT_ALPHAS[(step - i * 2 + 12) % 12]
            drawCircle(
                color = dotColor.copy(alpha = alpha),
                radius = radius,
                center = Offset(cx, cy),
            )
        }
    }
}

/** Placeholder card shown under a session when its tabs are unloaded, cached, or empty. */
@Composable
private fun EmptyTabs(text: String, canOpen: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).glassCard(TabCardShape)
            .clickable(enabled = canOpen, onClick = onOpen).padding(start = KEY_MARK, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Colors.muted, fontSize = TextStyles.subhead, modifier = Modifier.weight(1f))
        if (canOpen) {
            Text(
                stringResource(R.string.session_tap_open),
                color = Colors.accent,
                fontSize = TextStyles.subhead,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun NotFound(text: String, onReset: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = Colors.muted, fontSize = TextStyles.subhead, textAlign = TextAlign.Center)
        GlassTextButton(onClick = onReset) {
            Text(stringResource(R.string.host_filter_reset), color = Colors.accent)
        }
    }
}

/**
 * Bottom floating Liquid Glass controls: a standalone circular Settings button on the bottom-left,
 * paired with a Search + Filter pill, an Active-only Eye button (with a live activity dot), and an
 * Add button opening [HomeAddMenu] on the bottom-right.
 */
@Composable
private fun FloatingControls(
    hostFilterMode: HostFilterMode,
    onHostFilter: () -> Unit,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    eyeButton: @Composable () -> Unit,
    addButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtered = hostFilterMode != HostFilterMode.All
    val filterLabel = hostFilterLabel(hostFilterMode)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        val compact = maxWidth < 316.dp
        val horizontalMargin = if (compact) 10.dp else PAGE
        val trailingGap = if (compact) 4.dp else 8.dp
        val pillPadding = if (compact) 0.dp else 4.dp
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = horizontalMargin, end = horizontalMargin, top = 16.dp, bottom = 28.dp),
        ) {
            RoundButton(
                R.drawable.ic_settings,
                stringResource(R.string.settings),
                onSettings,
                modifier = Modifier.align(Alignment.BottomStart),
                floating = true,
                size = 50.dp,
                iconSize = 22.dp,
            )
            Row(
                Modifier.align(Alignment.BottomEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(trailingGap),
            ) {
                Row(
                    Modifier.height(50.dp).liquidGlass(CapsuleShape, touch = GlassTouch.Ripple)
                        .padding(horizontal = pillPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundButton(
                        R.drawable.ic_search,
                        stringResource(R.string.action_search),
                        onSearch,
                        size = 42.dp,
                        iconSize = 22.dp,
                    )
                    RoundButton(
                        R.drawable.ic_filter,
                        stringResource(R.string.host_filter_title),
                        onHostFilter,
                        modifier = Modifier.semantics { stateDescription = filterLabel },
                        tint = if (filtered) Colors.accent else Colors.ink,
                        plate = if (filtered) Colors.keyOn else null,
                        size = 42.dp,
                        iconSize = 22.dp,
                    )
                }
                eyeButton()
                addButton()
            }
        }
    }
}

/** The platform's search bar: a 50 dp pill, back on the left, clear on the right. */
@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit, horizontalPadding: Dp) {
    Field(
        value = query,
        modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 8.dp),
        autoFocus = true,
        placeholder = stringResource(R.string.search_hint),
        leading = {
            RoundButton(R.drawable.ic_back, stringResource(R.string.action_back), onClose, size = 42.dp)
        },
        clearable = true,
        onChange = onQuery,
    )
}

@Composable
private fun EmptyHome(onAdd: () -> Unit, contentMaxWidth: Dp) {
    Box(Modifier.fillMaxSize().background(Colors.bg), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .then(if (contentMaxWidth != Dp.Unspecified) Modifier.widthIn(max = contentMaxWidth) else Modifier)
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.size(80.dp).glassCard(RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.ic_host, Colors.accent, size = 40.dp)
            }
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.home_no_hosts),
                color = Colors.ink,
                fontSize = TextStyles.display,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.home_no_hosts_body),
                color = Colors.muted,
                fontSize = TextStyles.label,
                fontFamily = FontFamily.Monospace,
                lineHeight = labelLeading,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            PrimaryButton(stringResource(R.string.action_add_host), onClick = onAdd)
        }
    }
}

/**
 * The LazyColumn key of a session row. A key names an item, so it carries the host too: one
 * server can be saved as two hosts, and both rows list the same session IDs.
 */
internal fun sessionRowKey(hostId: String, sessionId: String): String = "session-$hostId-$sessionId"

/** The LazyColumn key of the tabs under a session row, unique for the same reason. */
internal fun tabsRowKey(hostId: String, sessionId: String): String = "tabs-$hostId-$sessionId"
