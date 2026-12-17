package me.leaver.rexpocket.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlin.math.abs
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.TailnetPath
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.data.SavedHost

// The hosts, each with its sessions under it and their tabs under those: one list to search, one
// place to connect from.
//
// Everything sits on two keylines, the way the reference lines up: [KEY_MARK] for the host's mark,
// a session's name and a tab's tile, [KEY_TEXT] for every title. Trailing controls sit in 48 dp
// slots flush with the right edge, so a menu, a fold and a row's chevron share one centre line.

/** The page margin: the cards and the floating controls stand this far from the screen's edge. */
private val PAGE = 16.dp

/** The first keyline, inside the page margin: marks, session names, tiles. */
private val KEY_MARK = 16.dp

/** The second keyline, inside the page margin: every title. */
private val KEY_TEXT = 64.dp

private val TILE = 32.dp

/** Outer corner radius for home tab cards (matches iOS 26 grouped inset rows). */
private val TAB_CARD_RADIUS = 24.dp
private val TabCardShape = RoundedCornerShape(TAB_CARD_RADIUS)

/** One session of a host, with the tabs the phone knows of; [view] is null until it is loaded. */
private data class HomeSession(
    val session: ListedSession,
    val view: SessionView?,
    val tabs: List<WindowInfo>,
    val activity: Boolean,
)

/** A pane that is working or waiting is what the eye filters on. */
private fun PocketState.activityOf(block: BlockInfo): ProgramRecord? =
    blockStatus[block.id]?.takeIf { it.isActive }

/** The folds of the list, as one saveable value: which hosts and sessions are open. */
private val StringSetSaver = Saver<Set<String>, List<String>>(
    save = { it.toList() },
    restore = { it.toSet() },
)

private val HostFilterSaver = Saver<HostFilter, List<String>>(
    save = {
        listOf(
            it.mode.name,
            if (it.selectedHostIds == null) "all" else "selected"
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
    val onOpenTab: (SavedHost, String, String) -> Unit,
    val onNewSession: (SavedHost) -> Unit,
    val onNewTab: (SavedHost, String) -> Unit,
    val onDisconnect: (String) -> Unit,
    val onRetry: (String) -> Unit,
    val onProbePath: (String) -> Unit,
    val onDismissHostNotice: (String, Long) -> Unit,
    val onAddHost: () -> Unit,
    val onEditHost: (SavedHost) -> Unit,
    val onOpenSettings: () -> Unit,
    val onRefresh: () -> Unit = {},
    val onRenameSession: (hostId: String, sessionId: String, label: String) -> Unit = { _, _, _ -> },
    val onCloseSession: (hostId: String, sessionId: String) -> Unit = { _, _ -> },
    val onRenameTab: (hostId: String, sessionId: String, windowId: String, label: String) -> Unit = { _, _, _, _ -> },
    val onCloseTab: (hostId: String, sessionId: String, windowId: String) -> Unit = { _, _, _ -> },
)

private sealed interface HomeDialog {
    data class SessionMenu(val hostId: String, val sessionId: String) : HomeDialog
    data class RenameSession(val hostId: String, val sessionId: String, val currentLabel: String) : HomeDialog
    data class CloseSession(val hostId: String, val sessionId: String, val label: String) : HomeDialog
    data class RenameTab(val hostId: String, val sessionId: String, val windowId: String, val currentLabel: String) : HomeDialog
    data class CloseTab(val hostId: String, val sessionId: String, val windowId: String, val title: String) : HomeDialog
}

@Composable
internal fun HomeScreen(
    hosts: List<SavedHost>,
    selectedHostId: String?,
    hostStates: Map<String, PocketState>,
    /** True while the open pane stands beside this list, so the tab on the right carries a mark. */
    detail: Boolean = false,
    /** Collapses the sidebar when shown beside an open terminal pane; null otherwise. */
    onCollapseSidebar: (() -> Unit)? = null,
    /** Caps list and floating-control width while keeping the atmospheric canvas edge-to-edge. */
    contentMaxWidth: Dp = Dp.Unspecified,
    tailnetPaths: Map<String, TailnetPath>,
    opening: Opening?,
    actions: HomeActions,
) {
    var menuHost by remember { mutableStateOf<SavedHost?>(null) }
    var hostFilterOpen by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<HomeDialog?>(null) }
    // What the person was looking at survives the window being rebuilt under it, which a resize in
    // a free-form window does: the search stays open on its query, and the folds stay folded.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var activeOnly by rememberSaveable { mutableStateOf(false) }
    var hostFilter by rememberSaveable(stateSaver = HostFilterSaver) { mutableStateOf(HostFilter()) }
    var collapsedHosts by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var collapsedSessions by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    val resources = LocalResources.current
    val keyboard = LocalSoftwareKeyboardController.current
    val closeSearch: () -> Unit = {
        searchOpen = false
        query = ""
        keyboard?.hide()
    }

    // Back closes the search first, as the platform's search does.
    BackHandler(enabled = searchOpen, onBack = closeSearch)

    if (hosts.isEmpty()) {
        LaunchedEffect(Unit) {
            if (searchOpen) closeSearch()
        }
        EmptyHome(onAdd = actions.onAddHost, contentMaxWidth = contentMaxWidth)
    } else {
        val listState = rememberLazyListState()
        // A user's drag supersedes automatic restore. Restoring the list position or
        // scrolling after an explicit open must not cancel that open.
        if (opening == null) {
            LaunchedEffect(listState, actions.onBrowse) {
                listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>()
                    .collect { actions.onBrowse() }
            }
        }
        val q = query.trim().lowercase()
        // Visibility is independent from the connections and alerts owned by the model.
        val (visibleHosts, hasAnyActivity) = remember(hosts, hostStates, hostFilter) {
            filterHomeHosts(hosts, hostStates, hostFilter)
        }
        val rows = remember(visibleHosts, hostStates, q, activeOnly, resources, actions.cachedSessions) {
            buildHomeRows(visibleHosts, hostStates, q, activeOnly, resources, actions.cachedSessions)
        }
        val pull = rememberHomePullToRefresh(listState, searchOpen, actions.onRefresh)
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listBackdrop = rememberGlassBackdrop(baseColor = Colors.bg)
        val popoverOverlay = remember { SheetOverlayState() }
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
            Box(Modifier.fillMaxSize().glassBackdropSource(listBackdrop).background(Colors.bg)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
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
                        HomeHostList(
                            rows = rows,
                            visibleHostsEmpty = visibleHosts.isEmpty(),
                            hostFilterMode = hostFilter.mode,
                            activeOnly = activeOnly,
                            searchOpen = searchOpen,
                            hasSidebarToggle = onCollapseSidebar != null,
                            sideInset = sideInset,
                            navBottom = navBottom,
                            listState = listState,
                            pullOffsetPx = { pull.offsetPx },
                            selectedHostId = selectedHostId,
                            detail = detail,
                            hostStates = hostStates,
                            tailnetPaths = tailnetPaths,
                            opening = opening,
                            collapsedHosts = collapsedHosts,
                            collapsedSessions = collapsedSessions,
                            onToggleHostCollapse = { id, expanded ->
                                collapsedHosts = if (expanded) collapsedHosts + id else collapsedHosts - id
                            },
                            onToggleSessionCollapse = { key, expanded ->
                                collapsedSessions = if (expanded) collapsedSessions + key else collapsedSessions - key
                            },
                            onMenuHost = { menuHost = it },
                            dialog = dialog,
                            popoverOverlay = popoverOverlay,
                            onDialog = { dialog = it },
                            onDismissDialog = { target -> if (dialog == target) dialog = null },
                            onResetFilters = {
                                actions.onBrowse()
                                hostFilter = hostFilter.copy(mode = HostFilterMode.All)
                                activeOnly = false
                                closeSearch()
                            },
                            actions = actions,
                        )
                        val pullVisible by remember(pull) { derivedStateOf { pull.offsetPx > 0.5f || pull.refreshing } }
                        if (!searchOpen && pullVisible) {
                            PullToRefreshPill(pull, Modifier.align(Alignment.TopCenter))
                        }
                    }
                }
            }
            if (!searchOpen) {
                CompositionLocalProvider(LocalGlassBackdrop provides listBackdrop) {
                    FloatingControls(
                        activeOnly = activeOnly,
                        hasAnyActivity = hasAnyActivity,
                        hostFilterMode = hostFilter.mode,
                        onHostFilter = { actions.onBrowse(); hostFilterOpen = true },
                        onSettings = { actions.onBrowse(); actions.onOpenSettings() },
                        onEye = { actions.onBrowse(); activeOnly = !activeOnly },
                        onSearch = { actions.onBrowse(); searchOpen = true },
                        modifier = barWidthModifier.align(Alignment.BottomCenter),
                    )
                }
            }
            if (popoverOverlay.entries.isNotEmpty()) {
                CompositionLocalProvider(LocalGlassBackdrop provides listBackdrop) {
                    popoverOverlay.entries.forEach { entry ->
                        key(entry.id) {
                            entry.content()
                        }
                    }
                }
            }
        }
    }

    HomeOverlays(
        hosts = hosts,
        hostStates = hostStates,
        hostFilter = hostFilter,
        hostFilterOpen = hostFilterOpen,
        onHostFilterChange = { hostFilter = it },
        onDismissHostFilter = { hostFilterOpen = false },
        dialog = dialog,
        onDismissDialog = { target -> if (dialog == target) dialog = null },
        menuHost = menuHost,
        onDismissMenu = { menuHost = null },
        actions = actions,
    )
}

private fun filterHomeHosts(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    hostFilter: HostFilter,
): Pair<List<SavedHost>, Boolean> {
    var anyActivity = false
    val visible = ArrayList<SavedHost>(hosts.size)
    for (host in hosts) {
        val st = hostStates[host.id]
        if (hostFilter.includes(host.id, st?.phase)) visible.add(host)
        if (!anyActivity && st != null && st.phase == Phase.Live) {
            anyActivity = st.views.values.any { v ->
                v.windows.any { w -> w.blocks.any { st.activityOf(it) != null } }
            }
        }
    }
    return visible to anyActivity
}

private fun buildHomeRows(
    visibleHosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    q: String,
    activeOnly: Boolean,
    resources: Resources,
    cachedSessions: (String) -> List<ListedSession>,
): List<Pair<SavedHost, List<HomeSession>>> = visibleHosts.mapNotNull { host ->
    val state = hostStates[host.id] ?: PocketState()
    val live = state.phase == Phase.Live
    val allSessions = if (live) state.sessions else cachedSessions(host.id)
    val hostMatch = q.isEmpty() || host.label.lowercase().contains(q) || host.host.contains(q, ignoreCase = true)
    val sessions = allSessions.mapNotNull { session ->
        val view = if (live) state.views[session.id] else null
        val tabs = view?.windows.orEmpty()
        val sessionActivity = tabs.any { window -> window.blocks.any { state.activityOf(it) != null } }
        if (activeOnly && !sessionActivity) return@mapNotNull null
        val labelMatch = hostMatch || session.label.lowercase().contains(q)
        // The eye keeps the tabs that are doing something; search then narrows by name.
        val activeTabs =
            if (activeOnly) tabs.filter { window -> window.blocks.any { state.activityOf(it) != null } } else tabs
        val shownTabs = if (labelMatch || view == null) {
            activeTabs
        } else {
            activeTabs.filter {
                resolveTabTitle(view, it, state) { n -> resources.getString(R.string.tab_number, n) }
                    .text.lowercase().contains(q)
            }
        }
        if (!labelMatch && shownTabs.isEmpty()) return@mapNotNull null
        HomeSession(session, view, shownTabs, sessionActivity)
    }
    if (sessions.isEmpty() && (activeOnly || !hostMatch)) return@mapNotNull null
    host to sessions
}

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
        searchOpen -> 2
        onCollapseSidebar != null -> 1
        else -> 0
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
            2 -> SearchBar(
                query = query,
                onQuery = onQuery,
                onClose = onCloseSearch,
                horizontalPadding = sideInset,
            )
            1 -> Row(
                Modifier.fillMaxWidth().padding(start = PAGE, end = 10.dp, top = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SidebarToggleButton(
                    collapsed = false,
                    onClick = { currentCollapseSidebar?.invoke() },
                )
            }
            else -> Spacer(Modifier.fillMaxWidth())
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
                    delay(600L)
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
    activeOnly: Boolean,
    searchOpen: Boolean,
    hasSidebarToggle: Boolean,
    sideInset: Dp,
    navBottom: Dp,
    listState: LazyListState,
    pullOffsetPx: () -> Float,
    selectedHostId: String?,
    detail: Boolean,
    hostStates: Map<String, PocketState>,
    tailnetPaths: Map<String, TailnetPath>,
    opening: Opening?,
    collapsedHosts: Set<String>,
    collapsedSessions: Set<String>,
    onToggleHostCollapse: (String, Boolean) -> Unit,
    onToggleSessionCollapse: (String, Boolean) -> Unit,
    onMenuHost: (SavedHost) -> Unit,
    dialog: HomeDialog?,
    popoverOverlay: SheetOverlayState,
    onDialog: (HomeDialog) -> Unit,
    onDismissDialog: (HomeDialog) -> Unit,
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
            top = if (searchOpen || hasSidebarToggle) 0.dp else 8.dp,
            // Clear of the floating controls, so the last tab can be scrolled above them.
            bottom = if (searchOpen) 16.dp else navBottom + 110.dp,
        ),
    ) {
        rows.forEachIndexed { index, (host, sessions) ->
            val state = hostStates[host.id] ?: PocketState()
            val connected = host.id in hostStates
            val live = state.phase == Phase.Live
            val hostExpanded = host.id !in collapsedHosts || searchOpen
            item(key = "host-${host.id}", contentType = "host") {
                Column(Modifier.animateItem()) {
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    HostHeader(
                        host = host,
                        live = connected,
                        status = if (connected) phaseText(state) else null,
                        phase = if (connected) state.phase else null,
                        sessionCount = sessions.size,
                        expanded = hostExpanded,
                        onToggle = {
                            if (connected) {
                                actions.onBrowse()
                                onToggleHostCollapse(host.id, hostExpanded)
                            } else {
                                actions.onConnect(host)
                            }
                        },
                        onMenu = { actions.onBrowse(); onMenuHost(host) },
                    )
                    if (connected) HostStatus(
                        state,
                        tailnetPaths[host.id],
                        { actions.onRetry(host.id) },
                        { actions.onProbePath(host.id) },
                        { actions.onDismissHostNotice(host.id, it) },
                    )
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
                        val activeMenu = dialog as? HomeDialog.SessionMenu
                        val menuExpanded = activeMenu?.hostId == host.id && activeMenu.sessionId == row.session.id
                        Box(Modifier.animateItem()) {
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
                                        onToggleSessionCollapse(sessionKey, sessionExpanded)
                                    }
                                },
                                onLongClick = {
                                    actions.onBrowse()
                                    onDialog(HomeDialog.SessionMenu(host.id, row.session.id))
                                },
                                onRename = {
                                    onDialog(HomeDialog.RenameSession(host.id, row.session.id, row.session.label))
                                },
                                onClose = {
                                    onDialog(HomeDialog.CloseSession(host.id, row.session.id, row.session.label))
                                },
                                onNewTab = { actions.onNewTab(host, row.session.id) },
                            )
                            GlassDropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { if (activeMenu != null) onDismissDialog(activeMenu) },
                                overlay = popoverOverlay,
                                alignment = Alignment.TopStart,
                                minWidth = 148.dp,
                                maxWidth = 224.dp,
                            ) {
                                Column(
                                    Modifier.width(IntrinsicSize.Max).padding(horizontal = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    SessionPopoverItem(
                                        label = stringResource(R.string.menu_rename_session),
                                        icon = R.drawable.ic_edit,
                                        color = Colors.ink,
                                        onClick = {
                                            onDialog(HomeDialog.RenameSession(host.id, row.session.id, row.session.label))
                                        },
                                    )
                                    SessionPopoverItem(
                                        label = stringResource(R.string.menu_kill_session),
                                        icon = R.drawable.ic_close,
                                        color = Colors.danger,
                                        onClick = {
                                            onDialog(HomeDialog.CloseSession(host.id, row.session.id, row.session.label))
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (sessionExpanded) {
                        item(key = tabsRowKey(host.id, row.session.id), contentType = "tabs") {
                            Column(Modifier.animateItem()) {
                                if (row.tabs.isEmpty()) {
                                    EmptyTabs(
                                        text = when {
                                            openingThis -> stringResource(R.string.session_opening)
                                            !live -> stringResource(R.string.session_cached)
                                            row.view == null -> stringResource(R.string.session_open_to_load)
                                            else -> stringResource(R.string.no_tabs)
                                        },
                                        canOpen = row.view == null && !openingThis,
                                        onOpen = { actions.onOpenSession(host, row.session.id) },
                                    )
                                } else {
                                    TabCard(
                                        hostId = host.id,
                                        row = row,
                                        state = state,
                                        opening = sessionOpening,
                                        open = detail && live && selectedHostId == host.id && state.activeSessionId == row.session.id,
                                        swipeEnabled = live && !searchOpen,
                                        onOpen = { windowId ->
                                            actions.onOpenTab(host, row.session.id, windowId)
                                        },
                                        onRenameTab = { windowId, label ->
                                            onDialog(HomeDialog.RenameTab(host.id, row.session.id, windowId, label))
                                        },
                                        onCloseTab = { windowId, title ->
                                            onDialog(HomeDialog.CloseTab(host.id, row.session.id, windowId, title))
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
                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Online -> R.string.host_filter_no_online
                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Selected -> R.string.host_filter_no_selected
                            activeOnly -> R.string.no_activity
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
    hostFilterOpen: Boolean,
    onHostFilterChange: (HostFilter) -> Unit,
    onDismissHostFilter: () -> Unit,
    dialog: HomeDialog?,
    onDismissDialog: (HomeDialog) -> Unit,
    menuHost: SavedHost?,
    onDismissMenu: () -> Unit,
    actions: HomeActions,
) {
    if (hostFilterOpen) {
        HostFilterSheet(
            hosts = hosts,
            hostStates = hostStates,
            filter = hostFilter,
            onMode = { onHostFilterChange(hostFilter.selectMode(it, hosts.map { host -> host.id })) },
            onToggle = { onHostFilterChange(hostFilter.toggle(it, hosts.map { host -> host.id })) },
            onDismiss = onDismissHostFilter,
        )
    }

    when (val active = dialog) {
        is HomeDialog.SessionMenu, null -> Unit
        is HomeDialog.RenameSession -> {
            var text by remember(active.hostId, active.sessionId) { mutableStateOf(active.currentLabel) }
            val trimmed = text.trim()
            val canSave = trimmed.isNotEmpty() && trimmed != active.currentLabel
            val submit = {
                if (canSave) actions.onRenameSession(active.hostId, active.sessionId, trimmed)
                onDismissDialog(active)
            }
            ConfirmDialog(
                title = stringResource(R.string.menu_rename_session),
                confirmLabel = stringResource(R.string.action_save),
                imeAware = true,
                confirmEnabled = trimmed.isNotEmpty(),
                onDismiss = { onDismissDialog(active) },
                onConfirm = submit,
            ) {
                Field(
                    value = text,
                    autoFocus = true,
                    placeholder = stringResource(R.string.field_name),
                    clearable = true,
                    imeAction = ImeAction.Done,
                    onDone = submit,
                    onChange = { text = it },
                )
            }
        }
        is HomeDialog.CloseSession -> {
            ConfirmDialog(
                title = stringResource(R.string.confirm_kill_session, active.label),
                body = stringResource(R.string.confirm_kill_session_body),
                confirmLabel = stringResource(R.string.action_close),
                destructive = true,
                onDismiss = { onDismissDialog(active) },
                onConfirm = {
                    onDismissDialog(active)
                    actions.onCloseSession(active.hostId, active.sessionId)
                },
            )
        }
        is HomeDialog.RenameTab -> {
            var text by remember(active.hostId, active.sessionId, active.windowId) { mutableStateOf(active.currentLabel) }
            val trimmed = text.trim()
            val canSave = trimmed != active.currentLabel
            val submit = {
                if (canSave) actions.onRenameTab(active.hostId, active.sessionId, active.windowId, trimmed)
                onDismissDialog(active)
            }
            ConfirmDialog(
                title = stringResource(R.string.menu_rename_tab),
                confirmLabel = stringResource(R.string.action_save),
                imeAware = true,
                confirmEnabled = canSave,
                onDismiss = { onDismissDialog(active) },
                onConfirm = submit,
            ) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.rename_restore_default_hint),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        textAlign = TextAlign.Center,
                    )
                    Field(
                        value = text,
                        autoFocus = true,
                        placeholder = stringResource(R.string.field_name),
                        clearable = true,
                        imeAction = ImeAction.Done,
                        onDone = submit,
                        onChange = { text = it },
                    )
                }
            }
        }
        is HomeDialog.CloseTab -> {
            ConfirmDialog(
                title = stringResource(R.string.confirm_close_tab, active.title),
                body = stringResource(R.string.confirm_close_tab_body),
                confirmLabel = stringResource(R.string.action_close),
                destructive = true,
                onDismiss = { onDismissDialog(active) },
                onConfirm = {
                    onDismissDialog(active)
                    actions.onCloseTab(active.hostId, active.sessionId, active.windowId)
                },
            )
        }
    }

    menuHost?.let { host ->
        ActionSheet(onDismiss = onDismissMenu, title = host.label) {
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
                        Colors.danger,
                        icon = R.drawable.ic_disconnect,
                    ) {
                        actions.onDisconnect(host.id)
                    }
                }
            }
        }
    }
}

/** The fold's chevron: down while open, turned to point right while folded. */
@Composable
private fun FoldChevron(expanded: Boolean) {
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
 * One host: its mark, its name with the connection's dot, and what it is doing. Tapping it folds
 * its sessions, or connects it when not connected; the menu opens host actions.
 */
@Composable
private fun HostHeader(
    host: SavedHost,
    live: Boolean,
    status: String?,
    phase: Phase?,
    sessionCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    onMenu: () -> Unit,
) {
    val folded = stringResource(R.string.state_folded)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(Radius.card))
            .clickable(onClick = onToggle)
            .semantics { if (live && !expanded) stateDescription = folded }
            .padding(start = KEY_MARK),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(host.icon.drawableRes, if (live) Colors.ink else Colors.muted, size = 24.dp)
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
                if (live) {
                    Spacer(Modifier.width(8.dp))
                    Dot(phaseTint(phase ?: Phase.Idle), 8.dp)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                (if (live) status.orEmpty() else stringResource(R.string.host_not_connected)) +
                        if (sessionCount > 0) " · " + pluralStringResource(
                            R.plurals.session_count,
                            sessionCount,
                            sessionCount
                        ) else "",
                color = Colors.muted,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RoundButton(R.drawable.ic_more, stringResource(R.string.action_more), onMenu, tint = Colors.muted, size = 48.dp)
        // Without this a folded host looks like a host with nothing in it: same header, no rows.
        if (live) FoldChevron(expanded) else Spacer(Modifier.width(KEY_MARK))
    }
}

/** The line under a connected host: why it is not live, and how the tailnet carries it. */
@Composable
private fun HostStatus(
    state: PocketState,
    path: TailnetPath?,
    onRetry: () -> Unit,
    onProbe: () -> Unit,
    onDismiss: (Long) -> Unit
) {
    val problem = rememberSettledProblem(state.phase, state.problem.takeIf { state.phase != Phase.Live })
    val notice = state.notice
    val banner = when {
        problem != null -> Triple(problem, R.string.action_retry_now, onRetry)
        notice != null -> Triple(notice.problem, R.string.action_dismiss) { onDismiss(notice.id) }
        else -> null
    }
    if (banner != null) {
        val (alertProblem, actionRes, onAction) = banner
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Radius.chip))
                .clickable(onClick = onAction)
                .padding(start = KEY_TEXT, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                problemText(alertProblem, state.endpointLabel),
                color = Colors.danger,
                fontSize = TextStyles.label,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(actionRes),
                color = Colors.accent,
                fontSize = TextStyles.label,
                fontWeight = if (problem != null) FontWeight.Medium else null,
            )
        }
    }
    if (path != null) {
        val ms = path.latencyMs?.let { " · ${it.toInt()} ms" }.orEmpty()
        val (text, color) = when (path) {
            is TailnetPath.Direct -> stringResource(R.string.tailnet_path_direct) + ms to Colors.ok
            is TailnetPath.PeerRelay -> stringResource(R.string.tailnet_path_peer_relay) + ms to Colors.amber
            is TailnetPath.Derp ->
                stringResource(
                    R.string.tailnet_path_derp,
                    path.regionCode.ifBlank { path.regionId.toString() }) + ms to Colors.amber

            is TailnetPath.Unreachable -> stringResource(
                R.string.tailnet_path_unreachable,
                path.reason
            ) to Colors.danger
        }
        Box(
            Modifier
                .padding(start = KEY_TEXT - 8.dp)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(Radius.chip))
                .clickable(role = Role.Button, onClick = onProbe)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(text, color = color, fontSize = TextStyles.label)
        }
    }
}

@Composable
private fun SessionPopoverItem(
    label: String,
    icon: Int,
    color: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val itemShape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.96f)
            .heightIn(min = 48.dp)
            .clip(itemShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Glyph(icon, color, size = 19.dp)
        Text(
            label,
            color = color,
            fontSize = TextStyles.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Reveals circular rename and close buttons on the exposed canvas when swiping a tab row. */
@Composable
private fun SwipeableTabRow(
    enabled: Boolean,
    detached: Boolean,
    surfaceColor: Color,
    offsetX: Animatable<Float, AnimationVector1D>,
    actionsWidthPx: Float,
    dir: Float,
    buttonSize: Dp,
    topSplit: () -> Float,
    botSplit: () -> Float,
    onRename: () -> Unit,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val renameLabel = stringResource(R.string.menu_rename_tab)
    val closeLabel = stringResource(R.string.menu_close_tab)
    val scope = rememberCoroutineScope()
    val currentRename by rememberUpdatedState(onRename)
    val currentClose by rememberUpdatedState(onClose)
    val currentTopSplit by rememberUpdatedState(topSplit)
    val currentBotSplit by rememberUpdatedState(botSplit)
    val rimBrush = glassSheetRimBrush(Colors.isDark)

    LaunchedEffect(enabled, dir, actionsWidthPx, offsetX) {
        if (!enabled || offsetX.value * dir < 0f || abs(offsetX.value) > actionsWidthPx) {
            offsetX.snapTo(0f)
        }
    }

    fun settle(open: Boolean) {
        scope.launch {
            offsetX.animateTo(
                targetValue = if (open) dir * actionsWidthPx else 0f,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
            )
        }
    }

    val swiping by remember(enabled, dir, offsetX) { derivedStateOf { enabled && offsetX.value * dir > 0.5f } }
    val revealed by remember(enabled, dir, offsetX) { derivedStateOf { enabled && offsetX.value * dir > 2f } }
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (swiping) Modifier.clip(TabCardShape) else Modifier)
            .semantics {
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction(renameLabel) { currentRename(); true },
                        CustomAccessibilityAction(closeLabel) { currentClose(); true },
                    )
                }
            },
    ) {
        if (revealed) {
            Row(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 2.dp)
                    .graphicsLayer {
                        val p = if (actionsWidthPx > 0f) (offsetX.value * dir / actionsWidthPx).coerceIn(0f, 1f) else 0f
                        val s = 0.72f + 0.28f * p
                        scaleX = s
                        scaleY = s
                        alpha = (p * 1.4f).coerceIn(0f, 1f)
                    },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SwipeActionCircle(
                    icon = R.drawable.ic_edit,
                    label = renameLabel,
                    fill = Colors.accentFill,
                    size = buttonSize,
                ) {
                    settle(false)
                    currentRename()
                }
                SwipeActionCircle(
                    icon = R.drawable.ic_close,
                    label = closeLabel,
                    fill = Colors.dangerFill,
                    size = buttonSize,
                ) {
                    settle(false)
                    currentClose()
                }
            }
        }
        val surfaceModifier = if (detached) {
            Modifier
                .graphicsLayer { translationX = if (enabled) offsetX.value else 0f }
                .drawWithCache {
                    val strokePx = 0.5.dp.toPx()
                    val half = strokePx * 0.5f
                    val cardR = TAB_CARD_RADIUS.toPx()
                    val pillR = 36.dp.toPx()
                    val borderStroke = Stroke(width = strokePx)
                    val clipOutline = Path()
                    val strokeOutline = Path()
                    onDrawWithContent {
                        val cur = if (enabled && actionsWidthPx > 0f) {
                            (offsetX.value * dir / actionsWidthPx).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val top = currentTopSplit()
                        val bot = currentBotSplit()
                        val topBase = cardR * top
                        val botBase = cardR * bot
                        val topR = topBase + (pillR - topBase) * cur
                        val botR = botBase + (pillR - botBase) * cur
                        val w = size.width
                        val h = size.height
                        if (topR > 0.1f || botR > 0.1f) {
                            clipOutline.rewind()
                            clipOutline.addRoundRect(
                                RoundRect(
                                    left = 0f,
                                    top = 0f,
                                    right = w,
                                    bottom = h,
                                    topLeftCornerRadius = CornerRadius(topR),
                                    topRightCornerRadius = CornerRadius(topR),
                                    bottomRightCornerRadius = CornerRadius(botR),
                                    bottomLeftCornerRadius = CornerRadius(botR),
                                ),
                            )
                            clipPath(clipOutline) {
                                drawRect(surfaceColor)
                                this@onDrawWithContent.drawContent()
                            }
                        } else {
                            drawRect(surfaceColor)
                            drawContent()
                        }
                        strokeOutline.rewind()
                        strokeOutline.addRoundRect(
                            RoundRect(
                                left = half,
                                top = half,
                                right = (w - half).coerceAtLeast(half),
                                bottom = (h - half).coerceAtLeast(half),
                                topLeftCornerRadius = CornerRadius((topR - half).coerceAtLeast(0f)),
                                topRightCornerRadius = CornerRadius((topR - half).coerceAtLeast(0f)),
                                bottomRightCornerRadius = CornerRadius((botR - half).coerceAtLeast(0f)),
                                bottomLeftCornerRadius = CornerRadius((botR - half).coerceAtLeast(0f)),
                            ),
                        )
                        // Skip shared horizontal edges between adjacent un-split rows so they stay one card.
                        clipRect(
                            top = if (top > 0.001f) 0f else strokePx,
                            bottom = if (bot > 0.001f) h else h - strokePx,
                        ) {
                            drawPath(strokeOutline, rimBrush, style = borderStroke)
                        }
                    }
                }
        } else {
            Modifier
        }
        Box(
            Modifier
                .fillMaxWidth()
                .then(surfaceModifier)
                .then(
                    if (enabled) {
                        Modifier.pointerInput(dir, actionsWidthPx, offsetX) {
                            var dragX = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dragX = offsetX.value },
                                onDragCancel = { settle(false) },
                                onDragEnd = { settle(dragX * dir >= actionsWidthPx * 0.45f) },
                                onHorizontalDrag = { change, dragAmount ->
                                    val next = dragX + dragAmount
                                    val clamped = if (dir > 0f) next.coerceIn(0f, actionsWidthPx) else next.coerceIn(-actionsWidthPx, 0f)
                                    if (clamped != dragX) {
                                        change.consume()
                                        dragX = clamped
                                        scope.launch(start = CoroutineStart.UNDISPATCHED) { offsetX.snapTo(clamped) }
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun SwipeActionCircle(
    icon: Int,
    label: String,
    fill: Color,
    size: Dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(size)
            .glassPressScale(interaction, pressedScale = 0.92f)
            .clip(CircleShape)
            .background(fill)
            .indication(interaction, GlassPressIndication)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Colors.onAccent, size = 20.dp)
    }
}

/**
 * A session under its host, as the reference writes it: a quiet group label with its tab count, the
 * plus that makes a tab in it, and the fold. Long-pressing opens its action sheet when live.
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
    val tabs = row.view?.windows?.size ?: 0
    val detail = when {
        opening -> stringResource(R.string.session_opening)
        row.view != null -> pluralStringResource(R.plurals.session_window_count, tabs, tabs)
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
                        CustomAccessibilityAction(renameLabel) { onRename(); true },
                        CustomAccessibilityAction(closeLabel) { onClose(); true },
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
            if (row.activity) {
                Spacer(Modifier.width(8.dp))
                Dot(Colors.accent, 6.dp)
            }
            if (detail != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    detail,
                    color = if (opening) Colors.accent else Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1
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
    state: PocketState,
    opening: Opening?,
    /** True for the session whose tab the pane beside the list is showing. */
    open: Boolean,
    swipeEnabled: Boolean,
    onOpen: (String) -> Unit,
    onRenameTab: (windowId: String, currentLabel: String) -> Unit,
    onCloseTab: (windowId: String, title: String) -> Unit,
) {
    val cardBg = Colors.cardGlass.compositeOver(Colors.bg)
    val buttonSize = 48.dp
    val actionsWidthPx = with(LocalDensity.current) { (buttonSize * 2 + 10.dp + 12.dp + 2.dp).toPx() }
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val offsets = remember(row.session.id) { mutableStateMapOf<String, Animatable<Float, AnimationVector1D>>() }
    val currentSwipeEnabled by rememberUpdatedState(swipeEnabled)
    val currentDir by rememberUpdatedState(dir)
    val currentActionsWidthPx by rememberUpdatedState(actionsWidthPx)

    fun progressOf(windowId: String): Float {
        val w = currentActionsWidthPx
        if (!currentSwipeEnabled || w <= 0f) return 0f
        val anim = offsets[windowId] ?: return 0f
        return (anim.value * currentDir / w).coerceIn(0f, 1f)
    }

    val anySwiped by remember(row.session.id) {
        derivedStateOf { offsets.keys.any { progressOf(it) > 0.001f } }
    }
    val lastIndex = row.tabs.lastIndex
    Column(if (anySwiped) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().glassCard(TabCardShape)) {
        row.tabs.forEachIndexed { index, window ->
            key(window.id) {
                val offsetX = remember(row.session.id, window.id) { Animatable(0f) }
                val prevId = if (index > 0) row.tabs[index - 1].id else null
                val nextId = if (index < lastIndex) row.tabs[index + 1].id else null
                val topSplit: () -> Float = {
                    if (prevId == null) 1f else maxOf(progressOf(window.id), progressOf(prevId))
                }
                val botSplit: () -> Float = {
                    if (nextId == null) 1f else maxOf(progressOf(window.id), progressOf(nextId))
                }
                if (index > 0) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .graphicsLayer { alpha = (1f - topSplit()).coerceIn(0f, 1f) }
                            .background(if (anySwiped) cardBg else Color.Transparent)
                            .padding(start = KEY_TEXT, end = KEY_MARK)
                            .background(Colors.line),
                    )
                }
                val title = row.view?.let { tabTitle(it, window, state) } ?: TabTitle(window.label)
                val activity = window.blocks.firstNotNullOfOrNull { state.activityOf(it) }
                val focusedBlockId = window.focusedBlock()?.id
                val directory = focusedBlockId?.let { state.directories[it]?.displayPath }
                val tabOpening = opening?.blocks(Opening.Existing(hostId, row.session.id, window.id)) == true
                DisposableEffect(row.session.id, window.id, offsetX) {
                    offsets[window.id] = offsetX
                    onDispose { offsets.remove(window.id) }
                }
                SwipeableTabRow(
                    enabled = swipeEnabled && !tabOpening,
                    detached = anySwiped,
                    surfaceColor = cardBg,
                    offsetX = offsetX,
                    actionsWidthPx = actionsWidthPx,
                    dir = dir,
                    buttonSize = buttonSize,
                    topSplit = topSplit,
                    botSplit = botSplit,
                    onRename = { onRenameTab(window.id, window.label) },
                    onClose = { onCloseTab(window.id, title.text) },
                ) {
                    TabRow(
                        title = title,
                        directory = directory,
                        window = window,
                        state = state,
                        activity = activity,
                        opening = tabOpening,
                        open = open && window.id == state.view?.activeWindowId,
                        onOpen = { onOpen(window.id) },
                    )
                }
            }
        }
    }
}

/**
 * One tab row with Rex iOS's information density: stacked pane tile + live badge on the left,
 * primary title + inline muted working directory on one line, and an optional compact
 * attention/multi-pane subtitle only when relevant.
 */
@Composable
private fun TabRow(
    title: TabTitle,
    directory: String?,
    window: WindowInfo,
    state: PocketState,
    activity: ProgramRecord?,
    opening: Boolean,
    /** True for the tab the pane beside the list is showing. */
    open: Boolean,
    onOpen: () -> Unit,
) {
    val selected = stringResource(R.string.state_selected)
    val busy = activity != null
    val waiting = activity?.state == "blocked"
    // The working directory rides beside the title when it says something the title does not.
    val primaryText = title.prefix ?: title.text
    val inlinePath = title.path ?: directory?.takeIf { !title.fromDirectory && !title.text.contains(it) }
    val secondaryText = activity?.let { statusWord(it) }.orEmpty()

    Box(
        Modifier.fillMaxWidth()
            .background(if (open) Colors.keyOn else Color.Transparent)
            .clickable(enabled = !opening, role = Role.Button, onClick = onOpen)
            .semantics { if (open) stateDescription = selected },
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
            Box {
                val cardBg = Colors.cardGlass.compositeOver(Colors.bg)
                val surface = if (open) Colors.keyOn.compositeOver(cardBg) else cardBg
                TabPaneIcons(window, state, size = TILE, outline = surface)
                if (busy) {
                    Dot(
                        if (activity.state == "blocked") Colors.amber else Colors.accent, 8.dp,
                        Modifier.align(Alignment.TopEnd).offset(4.dp, (-4).dp), ring = surface
                    )
                }
            }
            Spacer(Modifier.width(KEY_TEXT - KEY_MARK - TILE))
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SingleLineLabel(
                        primaryText,
                        color = Colors.ink,
                        fontWeight = FontWeight.Medium,
                        keepPathEnd = title.fromDirectory && title.prefix == null,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (inlinePath != null) {
                        Spacer(Modifier.width(6.dp))
                        SingleLineLabel(
                            inlinePath,
                            color = Colors.muted,
                            fontSize = TextStyles.subhead,
                            keepPathEnd = true,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                if (secondaryText.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        secondaryText,
                        color = when {
                            waiting -> Colors.amber
                            busy -> Colors.accent
                            else -> Colors.muted
                        },
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 22.dp)
        }
    }
}

/**
 * The end of the list: the way to add another computer, where the list runs out. It sits under the
 * hosts rather than in the settings, because adding one is a thing to do to this list.
 */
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
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun NotFound(text: String, onReset: () -> Unit) {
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
 * paired with a Search + Filter pill and a standalone circular Active-only Eye button (with a live
 * activity dot) on the bottom-right.
 */
@Composable
private fun FloatingControls(
    activeOnly: Boolean,
    hasAnyActivity: Boolean,
    hostFilterMode: HostFilterMode,
    onHostFilter: () -> Unit,
    onSettings: () -> Unit,
    onEye: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val on = stringResource(R.string.filter_on)
    val off = stringResource(R.string.filter_off)
    val filtered = hostFilterMode != HostFilterMode.All
    val filterLabel = hostFilterLabel(hostFilterMode)
    Box(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = PAGE, end = PAGE, top = 16.dp, bottom = 28.dp),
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.height(50.dp).floating(CapsuleShape, touch = GlassTouch.Ripple)
                    .padding(horizontal = 4.dp),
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
            Box {
                RoundButton(
                    if (activeOnly) R.drawable.ic_eye_filled else R.drawable.ic_eye,
                    stringResource(R.string.action_show_active),
                    onEye,
                    modifier = Modifier.semantics { stateDescription = if (activeOnly) on else off },
                    floating = true,
                    tint = if (activeOnly) Colors.accent else Colors.ink,
                    plate = if (activeOnly) Colors.keyOn else null,
                    size = 50.dp,
                    iconSize = 22.dp,
                )
                if (hasAnyActivity && !activeOnly) {
                    Dot(
                        Colors.accent,
                        7.dp,
                        Modifier.align(Alignment.TopEnd).offset((-8).dp, 8.dp),
                    )
                }
            }
        }
    }
}

/** The platform's search bar: a 50 dp pill, back on the left, clear on the right. */
@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    horizontalPadding: Dp,
) {
    val state = rememberSyncedTextFieldState(value = query, onChange = onQuery)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 8.dp).height(50.dp)
            .glassCard(CapsuleShape).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(R.drawable.ic_back, stringResource(R.string.action_back), onClose, size = 42.dp)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    stringResource(R.string.search_hint),
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    maxLines = 1
                )
            }
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = TextStyle(color = Colors.ink, fontSize = TextStyles.body),
                cursorBrush = SolidColor(Colors.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        if (query.isNotEmpty()) {
            RoundButton(
                R.drawable.ic_close,
                stringResource(R.string.action_clear),
                { onQuery("") },
                tint = Colors.muted,
                size = 38.dp,
                iconSize = 18.dp,
            )
        }
    }
}

@Composable
private fun EmptyHome(onAdd: () -> Unit, contentMaxWidth: Dp = Dp.Unspecified) {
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
                fontWeight = FontWeight.SemiBold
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
