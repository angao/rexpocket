package me.leaver.rexpocket.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.leaver.rexpocket.R
import me.leaver.rexpocket.alerts.Alerts
import me.leaver.rexpocket.core.Trouble
import me.leaver.rexpocket.data.AppLocales
import me.leaver.rexpocket.data.ClipboardReadPolicy
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.update.UpdateState
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import android.view.PointerIcon as AndroidPointerIcon

// The app root: lays the list and the pane out for the window in hand, and hosts the dialogs that
// float over both.

/** How long the shown pane's place in its tab stays up after a switch: long enough to read at a glance. */
private val PANE_HINT_DURATION = 1_600.milliseconds

/** Smooth GPU-composited Home <-> Terminal page transition timings. */
private val RouteSlideInSpring = spring(
    dampingRatio = 0.92f,
    stiffness = 340f,
    visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
)
private val RouteSlideOutSpring = spring(
    dampingRatio = 0.96f,
    stiffness = 380f,
    visibilityThreshold = androidx.compose.ui.unit.IntOffset.VisibilityThreshold,
)

@Suppress("StateFlowValueCalledInComposition")
@Composable
internal fun <T, R> StateFlow<T>.collectSelectedAsState(key: Any? = Unit, selector: (T) -> R): State<R> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentSelector by rememberUpdatedState(selector)
    val state = remember(this, key) { mutableStateOf(selector(value)) }
    LaunchedEffect(this, key, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            map { currentSelector(it) }.distinctUntilChanged().collect { state.value = it }
        }
    }
    return state
}

private sealed interface RootModal {
    data object ConnectChooser : RootModal
    data class Host(val edit: PendingHostEdit) : RootModal
    data class Tailscale(val returnTo: PendingHostEdit? = null) : RootModal
}

@Composable
internal fun rexViewModel(): RexViewModel {
    val owner = checkNotNull(LocalActivity.current as? ViewModelStoreOwner) {
        "rexViewModel() requires a ComponentActivity host"
    }
    return remember(owner) { ViewModelProvider(owner)[RexViewModel::class.java] }
}

@Composable
fun RexPocketApp(modifier: Modifier = Modifier) {
    val model = rexViewModel()
    val context = LocalContext.current
    val route by model.terminalUi.collectSelectedAsState { it.route }
    val hasHosts by model.hosts.collectSelectedAsState { it.isNotEmpty() }
    val designMode by model.designMode.collectAsStateWithLifecycle()
    val terminalThemePreset by model.terminalThemePreset.collectAsStateWithLifecycle()
    val sidebarCollapsed by model.sidebarCollapsed.collectAsStateWithLifecycle()
    // Keep ActivityResultLaunchers registered for the full Activity lifetime so results survive
    // Activity recreation or sheet dismissal while the system picker/permission dialog is shown.
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importTerminalFont(uri)
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.setAlerts(true) else toast(context, R.string.alerts_blocked)
    }
    val pendingCameraResult = remember { AtomicReference<((Boolean) -> Unit)?>(null) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingCameraResult.getAndSet(null)?.invoke(granted)
    }
    val requestCameraPermission: ((Boolean) -> Unit) -> Unit = remember(askCamera) {
        { onResult ->
            pendingCameraResult.set(onResult)
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var rootModal by remember { mutableStateOf<RootModal?>(null) }

    LaunchedEffect(Unit) { model.restore() }
    // Once a day: look for a newer build and say so. Nothing is downloaded until it is asked for.
    LaunchedEffect(Unit) { model.checkForUpdates() }
    LaunchedEffect(model, context) {
        model.toasts.collect { resId -> toast(context, resId) }
    }

    LifecycleStartEffect(model) {
        model.setForeground(true)
        onStopOrDispose { model.setForeground(false) }
    }
    TailscaleAuthUrlEffect()

    val containerSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val layout = layoutFor(
        width = with(density) { containerSize.width.toDp() },
        height = with(density) { containerSize.height.toDp() },
        hasHosts = hasHosts,
        terminalOpen = route == Route.Term,
    )
    val terminalFullWindow = route == Route.Term && (
        layout == WindowLayout.OneColumn ||
            (
                layout == WindowLayout.ListDetail && !showListSidebar(
                    terminalOpen = true,
                    sidebarCollapsed = sidebarCollapsed,
                )
                )
        )
    RexTheme(designMode, terminalThemePreset, terminalFullWindow = terminalFullWindow) {
        val renderSettings: @Composable (() -> Unit) -> Unit = { dismissSettings ->
            SettingsSheetHost(
                onImportFont = { fontPicker.launch(arrayOf("*/*")) },
                onRequestNotificationPermission = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
                onRequestCameraPermission = requestCameraPermission,
                onDismiss = dismissSettings,
            )
        }
        Box(modifier.fillMaxSize().background(Colors.bg)) {
            // Keep the list's saveable state while a compact window shows only the terminal.
            val homeState = rememberSaveableStateHolder()
            val home: @Composable ((() -> Unit)?, Dp) -> Unit = { onCollapseSidebar, contentMaxWidth ->
                homeState.SaveableStateProvider("home") {
                    HomePaneHost(
                        onCollapseSidebar = onCollapseSidebar,
                        contentMaxWidth = contentMaxWidth,
                        onAddHost = { rootModal = RootModal.ConnectChooser },
                        onEditHost = { rootModal = RootModal.Host(PendingHostEdit(it)) },
                        onOpenSettings = { settingsOpen = true },
                    )
                }
            }
            val term: @Composable (Boolean) -> Unit = { embedded ->
                TerminalPaneHost(
                    embedded = embedded,
                    onAddHost = { rootModal = RootModal.ConnectChooser },
                    settingsSheet = renderSettings,
                )
            }
            when (layout) {
                WindowLayout.ListDetail -> ListDetailLayout(
                    open = route == Route.Term,
                    sidebarCollapsed = sidebarCollapsed,
                    home = home,
                    term = term,
                )

                WindowLayout.CappedColumn -> home(null, HOME_COLUMN_MAX)

                WindowLayout.OneColumn -> AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val toTerm = targetState == Route.Term
                        val enter = slideInHorizontally(
                            animationSpec = RouteSlideInSpring,
                            initialOffsetX = { fullWidth ->
                                if (toTerm) (fullWidth * 0.16f).toInt() else -(fullWidth * 0.07f).toInt()
                            },
                        ) + scaleIn(
                            initialScale = if (toTerm) 0.985f else 0.975f,
                            animationSpec = spring(dampingRatio = 0.92f, stiffness = 340f),
                        ) + fadeIn(tween(280, easing = SheetEaseOut))
                        val exit = slideOutHorizontally(
                            animationSpec = RouteSlideOutSpring,
                            targetOffsetX = { fullWidth ->
                                if (toTerm) -(fullWidth * 0.07f).toInt() else (fullWidth * 0.16f).toInt()
                            },
                        ) + scaleOut(
                            targetScale = if (toTerm) 0.975f else 0.985f,
                            animationSpec = spring(dampingRatio = 0.96f, stiffness = 380f),
                        ) + fadeOut(tween(200, easing = SheetEaseOut))
                        enter togetherWith exit
                    },
                    label = "routeSwitch",
                ) { targetRoute ->
                    if (targetRoute == Route.Term) term(false) else home(null, Dp.Unspecified)
                }
            }
        }
        UpdateOfferHost()
        val activeRootModal = rootModal
        if (activeRootModal != null) {
            val dismissCurrent = {
                rootModal = when (activeRootModal) {
                    RootModal.ConnectChooser -> null
                    is RootModal.Host -> null
                    is RootModal.Tailscale -> activeRootModal.returnTo?.let { RootModal.Host(it) }
                }
            }
            RexModalWindow(onDismissRequest = dismissCurrent, imeAware = true) {
                when (activeRootModal) {
                    RootModal.ConnectChooser -> ConnectHostChooserSheet(
                        onManual = { rootModal = RootModal.Host(PendingHostEdit(null)) },
                        onScanned = { link ->
                            rootModal = null
                            model.startPairing(link)
                        },
                        onRequestCameraPermission = requestCameraPermission,
                        onDismiss = { rootModal = null },
                    )

                    is RootModal.Host -> ActionSheet(onDismiss = { rootModal = null }, imeAware = true) {
                        val dismissSheet = LocalSheetDismiss.current ?: { rootModal = null }
                        HostEditorHost(
                            initial = activeRootModal.edit.host,
                            initialDraft = activeRootModal.edit.draft,
                            onDismiss = dismissSheet,
                            onJoinTailnet = { unsavedDraft ->
                                val returnTo = unsavedDraft?.let { PendingHostEdit(activeRootModal.edit.host, it) }
                                rootModal = RootModal.Tailscale(returnTo)
                            },
                        )
                    }

                    is RootModal.Tailscale -> ActionSheet(onDismiss = dismissCurrent, imeAware = true) {
                        val dismissSheet = LocalSheetDismiss.current ?: dismissCurrent
                        TailscaleEditorHost(onDismiss = dismissSheet)
                    }
                }
            }
        }
        if (settingsOpen) {
            renderSettings { settingsOpen = false }
        }
        ExternalPairingConfirmHost()
        PairingSheetHost()
        SshHostKeyDialogHost()
        ServerPromptHost()
        ClipboardReadPromptHost()
    }
}

@Composable
private fun TailscaleAuthUrlEffect() {
    val model = rexViewModel()
    val context = LocalContext.current
    val authUrl by model.tailscaleStatus.collectSelectedAsState { it.authUrl }
    val loginLinkRejected by model.tailscaleStatus.collectSelectedAsState { it.loginLinkRejected }
    // A node that still needs a login can only say so through the link it prints, so take the
    // user straight to it instead of leaving a URL to copy.
    LaunchedEffect(authUrl) {
        if (authUrl.isBlank()) return@LaunchedEffect
        openLink(context, authUrl, copied = R.string.tailscale_login_copied)
    }
    LaunchedEffect(loginLinkRejected) {
        if (loginLinkRejected) toast(context, R.string.tailscale_login_link_rejected)
    }
}

@Composable
private fun HomePaneHost(
    onCollapseSidebar: (() -> Unit)?,
    contentMaxWidth: Dp,
    onAddHost: () -> Unit,
    onEditHost: (SavedHost) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val selectedHostId by model.terminalUi.collectSelectedAsState { it.hostId }
    val hostStates by model.hostStates.collectAsStateWithLifecycle()
    val opening by model.opening.collectAsStateWithLifecycle()
    val pendingTabClose by model.pendingTabClose.collectAsStateWithLifecycle()
    val activityReadStamps by model.activityReadStamps.collectAsStateWithLifecycle()
    val actions = remember(model, onAddHost, onEditHost, onOpenSettings) {
        HomeActions(
            cachedSessions = model::cachedSessions,
            onBrowse = model::browseHome,
            onConnect = { model.connect(it) },
            onOpenSession = model::openSessionOn,
            onOpenTab = model::openTabOn,
            onNewSession = model::createSessionOn,
            onNewTab = model::newTabOn,
            onDisconnect = model::disconnect,
            onRetry = model::retryNow,
            onDismissHostNotice = model::dismissHostNotice,
            onAddHost = onAddHost,
            onEditHost = onEditHost,
            onOpenSettings = onOpenSettings,
            onRefresh = model::refreshAllHosts,
            onRenameSession = model::renameSessionOnHost,
            onCloseSession = model::destroySessionOnHost,
            onRenameTab = model::renameWindowOnHost,
            onCloseTab = model::scheduleCloseWindowOnHost,
            onUndoCloseTab = model::undoPendingTabClose,
            onMarkAllActivityRead = model::markAllActivityRead,
        )
    }
    HomeScreen(
        onCollapseSidebar = onCollapseSidebar,
        contentMaxWidth = contentMaxWidth,
        hosts = hosts,
        selectedHostId = selectedHostId,
        hostStates = hostStates,
        opening = opening,
        pendingTabClose = pendingTabClose,
        activityReadStamps = activityReadStamps,
        actions = actions,
    )
}

@Composable
private fun TerminalPaneHost(
    embedded: Boolean,
    onAddHost: () -> Unit,
    settingsSheet: @Composable (() -> Unit) -> Unit,
) {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val terminal by model.terminalUi.collectAsStateWithLifecycle()
    val sidebarCollapsed by model.sidebarCollapsed.collectAsStateWithLifecycle()
    val keyBar by model.keyBar.collectAsStateWithLifecycle()
    val keyBarItems by model.keyBarItems.collectAsStateWithLifecycle()
    val keyboardDoubleTap by model.keyboardDoubleTap.collectAsStateWithLifecycle()
    val fontSizeSp by model.fontSizeSp.collectAsStateWithLifecycle()
    val terminalTypeface by model.terminalTypeface.collectAsStateWithLifecycle()
    val terminalCjkTypeface by model.terminalCjkTypeface.collectAsStateWithLifecycle()
    val terminalCursor by model.terminalCursor.collectAsStateWithLifecycle()
    val quickCommands by model.quickCommands.collectAsStateWithLifecycle()
    val pendingTabClose by model.pendingTabClose.collectAsStateWithLifecycle()

    val lastActiveTerminal = remember { MutableRef(terminal) }
    if (terminal.route == Route.Term) lastActiveTerminal.value = terminal
    // Freeze the outgoing terminal snapshot while OneColumn's exit transition slides
    // Route.Term out after showHome() bumps epoch, avoiding rebuilding TermScreen and
    // its AndroidViews solely for a 150ms fade-out.
    val snapshot = if (terminal.route == Route.Term) terminal else lastActiveTerminal.value
    val epoch = snapshot.epoch
    val terminalHostId = snapshot.hostId
    val termPocket = snapshot.pocket
    val livePane = termPocket.view?.let { view ->
        view.focusedBlock()?.let { view.sessionId to it.id }
    }
    val target = terminalHostId?.let { id ->
        (livePane ?: snapshot.pane)?.let { (sid, bid) -> TerminalTarget(id, sid, bid) }
    }
    // Keep TermScreen mounted across pane/tab/session switches on the same host so
    // TerminalImeView stays attached and the soft keyboard never closes mid-switch.
    // Per-pane streams and state still restart cleanly via epoch/sessionId/blockId.
    val activeHost = hosts.firstOrNull { it.id == terminalHostId }
    val hostLabel = activeHost?.label
    val hostIcon = activeHost?.icon ?: HostIcon.Desktop
    val currentHostLabel = rememberUpdatedState(hostLabel)
    val currentSessionLabel = rememberUpdatedState(termPocket.view?.label)
    // A pane switch inside a split shows where the pane sits for a moment.
    var paneHint by remember { mutableStateOf(false) }
    val lastTarget = remember { MutableRef<TerminalTarget?>(null) }
    LaunchedEffect(target) {
        val previous = lastTarget.value
        if (target != null) lastTarget.value = target
        val switched = previous != null && target != null &&
            previous.hostId == target.hostId &&
            previous.sessionId == target.sessionId &&
            previous.blockId != target.blockId
        if (!switched) {
            paneHint = false
            return@LaunchedEffect
        }
        paneHint = true
        try {
            delay(PANE_HINT_DURATION)
        } finally {
            paneHint = false
        }
    }
    val actions = remember(model, terminalHostId, epoch, target, onAddHost) {
        val targetSessionId = target?.sessionId
        TerminalActions(
            onFont = model::setFontSizeSp,
            onBack = { model.showHome(epoch) },
            onOpenSession = { model.openSession(epoch, it) },
            onOpenTab = { sessionId, windowId -> model.openTab(epoch, sessionId, windowId) },
            onNewTab = { sessionId -> model.newTab(epoch, sessionId) },
            onCloseTab = { sessionId, windowId -> model.closeTab(epoch, sessionId, windowId) },
            onUndoCloseTab = { model.undoCloseTab(epoch) },
            onSelectHost = { target -> model.selectHost(epoch, target) },
            onAddHost = onAddHost,
            watchPane = { model.watchPane(epoch, terminalHostId, targetSessionId, it) },
            onRetry = { terminalHostId?.let(model::retryNow) },
            onDismissNotice = { model.dismissNotice(epoch, it) },
            onInput = { blockId, bytes ->
                model.writeTerminalInput(epoch, terminalHostId, targetSessionId, blockId, bytes)
            },
            onPaneSize = { blockId, cols, rows, cw, ch ->
                model.setPaneSize(epoch, terminalHostId, targetSessionId, blockId, cols, rows, cw, ch)
            },
            onFocusPane = { blockId ->
                model.focusPane(epoch, terminalHostId, targetSessionId, blockId)
            },
            onResizeSplit = { dir, beforeId, afterId, ratio ->
                model.resizeSplit(epoch, terminalHostId, targetSessionId, dir, beforeId, afterId, ratio)
            },
            onAct = { model.act(epoch, target, it) },
            onAttach = { model.attachUpload(epoch, target, it) },
            onCancelUpload = { model.cancelUpload(epoch, target) },
            onDismissUpload = { model.dismissUpload(epoch, target) },
            onRetryUpload = { model.retryUpload(epoch, target) },
            rttMs = { model.smoothedRttMs(terminalHostId) },
            canReadClipboard = {
                if (target == null) {
                    false
                } else {
                    val promptLabel = listOfNotNull(
                        currentHostLabel.value?.takeIf { it.isNotBlank() },
                        currentSessionLabel.value?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { target.sessionId }
                    model.requestClipboardRead(target.hostId, target.sessionId, promptLabel)
                }
            },
        )
    }
    val toggleSidebar = remember(model, embedded) { if (embedded) model::toggleSidebar else null }
    key(terminalHostId) {
        TermScreen(
            epoch = epoch,
            sidebarCollapsed = sidebarCollapsed,
            onToggleSidebar = toggleSidebar,
            hostLabel = hostLabel,
            hostIcon = hostIcon,
            hostId = terminalHostId,
            hosts = hosts,
            hostStatesFlow = model.hostStates,
            pendingTabClose = pendingTabClose,
            showTabClosedUndo = !embedded || sidebarCollapsed,
            targetSessionId = target?.sessionId,
            targetBlockId = target?.blockId,
            paneHint = paneHint,
            keyBarWithKeyboard = keyBar,
            keyBarItems = keyBarItems,
            keyboardDoubleTap = keyboardDoubleTap,
            state = termPocket,
            fontSizeSp = fontSizeSp,
            terminalTypeface = terminalTypeface,
            cjkFallbackTypeface = terminalCjkTypeface,
            cursorSettings = terminalCursor,
            quickCommands = quickCommands,
            quickCommandsSheet = { dismissQuickCommands ->
                QuickCommandsSheet(
                    commands = quickCommands,
                    onSave = model::saveQuickCommand,
                    onDelete = model::deleteQuickCommand,
                    onDismiss = dismissQuickCommands,
                )
            },
            actions = actions,
            upload = model.upload,
            settingsSheet = settingsSheet,
        )
    }
}

@Composable
private fun ListDetailLayout(
    open: Boolean,
    sidebarCollapsed: Boolean,
    home: @Composable ((() -> Unit)?, Dp) -> Unit,
    term: @Composable (Boolean) -> Unit,
) {
    val model = rexViewModel()
    val sidebarWidthDp by model.sidebarWidthDp.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowWidth = maxWidth
        val showSidebar = showListSidebar(terminalOpen = open, sidebarCollapsed = sidebarCollapsed)
        var liveWidth by remember { mutableStateOf<Dp?>(null) }
        var dragging by remember { mutableStateOf(false) }
        fun clearDrag() {
            liveWidth = null
            dragging = false
        }
        LaunchedEffect(showSidebar) {
            if (!showSidebar) clearDrag()
        }
        LaunchedEffect(sidebarWidthDp) {
            if (!dragging) liveWidth = null
        }
        val committedList = resolvedSidebarWidth(
            window = windowWidth,
            preferred = sidebarWidthDp?.dp,
        )

        fun currentListWidth(): Dp = resolvedSidebarWidth(
            window = windowWidth,
            preferred = liveWidth ?: sidebarWidthDp?.dp,
        )

        val sidebarFraction = animateFloatAsState(
            targetValue = if (showSidebar) 1f else 0f,
            animationSpec = spring(
                dampingRatio = 0.92f,
                stiffness = 340f,
            ),
            visibilityThreshold = 0.001f,
            label = "sidebar",
        )
        val sidebarVisible by remember(showSidebar) {
            derivedStateOf { showSidebar || sidebarFraction.value > 0.001f }
        }
        val sidebarSettledOpen by remember(showSidebar) {
            derivedStateOf { showSidebar && sidebarFraction.value > 0.999f }
        }
        val dividerColor = animateColorAsState(
            targetValue = if (dragging) Colors.accent else Colors.line,
            animationSpec = tween(120),
            label = "sidebarDivider",
        )
        val density = LocalDensity.current
        val rtlSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
        val sidebarSpanPx = with(density) { (committedList + 1.dp).toPx() }
        val committedListPx = with(density) { committedList.toPx() }
        val handleHalfOffsetPx = with(density) { (-SIDEBAR_HANDLE_TOUCH_WIDTH / 2 + 0.5.dp).toPx() }
        val detailBg = if (open) Colors.activeTerminalPreset.colors(Colors.isDark).background else Colors.bg
        // Slide both panes on the GPU during collapse/expand springs and resize drags so
        // TerminalView never relayouts or triggers fitGrid() per frame; commit exact layout on settle.
        Box(Modifier.fillMaxSize().background(detailBg).clipToBounds()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(start = if (sidebarSettledOpen) committedList + 1.dp else 0.dp)
                    .graphicsLayer {
                        val f = sidebarFraction.value.coerceIn(0f, 1f)
                        val activeLiveWidth = liveWidth
                        translationX = when {
                            (dragging || activeLiveWidth != null) && sidebarSettledOpen ->
                                rtlSign * (currentListWidth().toPx() - committedListPx)

                            !sidebarSettledOpen && f > 0.001f -> rtlSign * sidebarSpanPx * f

                            else -> 0f
                        }
                    },
            ) {
                if (open) term(true) else NoPaneOpen()
            }
            if (sidebarVisible) {
                Row(
                    Modifier
                        .layout { measurable, constraints ->
                            val w = (currentListWidth() + 1.dp).roundToPx()
                            val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                            layout(w, placeable.height) {
                                placeable.placeRelative(0, 0)
                            }
                        }
                        .fillMaxHeight()
                        .graphicsLayer {
                            val f = sidebarFraction.value.coerceIn(0f, 1f)
                            translationX = -rtlSign * sidebarSpanPx * (1f - f)
                        },
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .graphicsLayer { alpha = 0.5f + 0.5f * sidebarFraction.value.coerceIn(0f, 1f) },
                    ) {
                        home(if (open) model::toggleSidebar else null, Dp.Unspecified)
                    }
                    Box(
                        Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .graphicsLayer { alpha = sidebarFraction.value.coerceIn(0f, 1f) }
                            .drawBehind { drawRect(dividerColor.value) },
                    )
                }
            }
        }
        if (sidebarVisible) {
            SidebarResizeHandle(
                dragging = dragging,
                enabled = showSidebar,
                alpha = { sidebarFraction.value.coerceIn(0f, 1f) },
                onDragStart = {
                    dragging = true
                    liveWidth = currentListWidth()
                },
                onDragDelta = { deltaDp ->
                    liveWidth = resolvedSidebarWidth(windowWidth, (liveWidth ?: currentListWidth()) + deltaDp)
                },
                onDragEnd = {
                    dragging = false
                    val target = liveWidth
                    if (target != null) {
                        val current = sidebarWidthDp
                        if (current != null && kotlin.math.abs(current - target.value) < 0.01f) {
                            liveWidth = null
                        } else {
                            model.setSidebarWidthDp(target.value)
                        }
                    }
                },
                onDragCancel = { clearDrag() },
                onReset = {
                    clearDrag()
                    model.setSidebarWidthDp(null)
                },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset {
                        val f = sidebarFraction.value.coerceIn(0f, 1f)
                        IntOffset((currentListWidth().toPx() * f + handleHalfOffsetPx).roundToInt(), 0)
                    },
            )
        }
    }
}

@Composable
private fun SettingsSheetHost(
    onImportFont: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestCameraPermission: ((Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val model = rexViewModel()
    val context = LocalContext.current
    val appLanguage = remember(context) { AppLocales.current(context) }
    val toggleAlerts = remember(context, model, onRequestNotificationPermission) {
        { alerts: Boolean ->
            when {
                alerts -> model.setAlerts(false)

                context.checkSelfPermission(
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED ->
                    onRequestNotificationPermission()

                !Alerts.allowed(context) -> toast(context, R.string.alerts_blocked)

                else -> model.setAlerts(true)
            }
        }
    }
    SettingsSheet(
        appLanguage = appLanguage,
        onToggleAlerts = toggleAlerts,
        onAppLanguage = { language ->
            if (language != appLanguage) {
                onDismiss()
                AppLocales.apply(context, language)
            }
        },
        onImportFont = onImportFont,
        onUpdate = { handleUpdateTap(context, model, it) },
        onRequestCameraPermission = onRequestCameraPermission,
        onDismiss = onDismiss,
    )
}

@Composable
private fun UpdateOfferHost() {
    val model = rexViewModel()
    val context = LocalContext.current
    val update by model.update.collectAsStateWithLifecycle()
    // Each offer is shown once per app run; the settings row still has it afterwards.
    var offeredOnce by remember { mutableStateOf(emptySet<String>()) }
    val offeredTag = when (val offered = update) {
        is UpdateState.Available -> offered.tag
        is UpdateState.Ready -> offered.tag
        else -> null
    }
    val offerKey = offeredTag?.let { if (update is UpdateState.Ready) "$it-ready" else "$it-available" }
    if (offeredTag != null && offerKey != null && offerKey !in offeredOnce) {
        UpdateOfferDialog(
            tag = offeredTag,
            downloaded = update is UpdateState.Ready,
            onConfirm = {
                offeredOnce = offeredOnce + offerKey
                handleUpdateTap(context, model, update)
            },
            onLater = { offeredOnce = offeredOnce + offerKey },
        )
    }
}

private fun handleUpdateTap(context: android.content.Context, model: RexViewModel, state: UpdateState) {
    when (state) {
        is UpdateState.Available -> model.downloadUpdate()

        is UpdateState.Ready -> {
            if (model.installUpdate()) {
                toast(context, R.string.update_allow_install)
            }
        }

        is UpdateState.Downloading -> Unit

        else -> model.checkForUpdates(force = true)
    }
}

@Composable
private fun SshHostKeyDialogHost() {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val pendingProblems by model.hostStates.collectSelectedAsState { states ->
        states.mapNotNull { (id, st) ->
            val p = st.problem
            if (p != null &&
                (p.trouble == Trouble.SshHostKeyUnknown || p.trouble == Trouble.SshHostKeyChanged)
            ) {
                id to p
            } else {
                null
            }
        }
    }
    val match = hosts.firstNotNullOfOrNull { h ->
        if (!h.viaSsh) null else pendingProblems.firstOrNull { it.first == h.id }?.let { h to it.second }
    }
    if (match != null) {
        val (sshHost, sshProblem) = match
        val changed = sshProblem.trouble == Trouble.SshHostKeyChanged
        val fingerprint = sshProblem.detail.orEmpty()
        ConfirmDialog(
            title = stringResource(R.string.ssh_host_key_title, sshHost.label),
            body = stringResource(
                if (changed) R.string.ssh_host_key_changed_body else R.string.ssh_host_key_unknown_body,
                fingerprint,
            ),
            confirmLabel = stringResource(R.string.action_trust),
            destructive = changed,
            onDismiss = { model.disconnect(sshHost.id) },
            onConfirm = { model.trustSshHostKey(sshHost.id, fingerprint) },
        )
    }
}

@Composable
private fun ServerPromptHost() {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val selectedHostId by model.terminalUi.collectSelectedAsState { it.hostId }
    val pendingPrompts by model.hostStates.collectSelectedAsState { states ->
        states.mapNotNull { (id, st) ->
            val prompt = st.pendingPrompt ?: return@mapNotNull null
            val actionTitle = prompt.action?.let { name ->
                st.serverActions.firstOrNull { it.name == name }?.title ?: name
            }
            Triple(id, prompt, actionTitle)
        }
    }
    val promptEntry = pendingPrompts.firstOrNull { it.first == selectedHostId }
        ?: hosts.firstNotNullOfOrNull { h -> pendingPrompts.firstOrNull { it.first == h.id } }
    if (promptEntry != null) {
        val (promptHostId, prompt, actionTitle) = promptEntry
        val promptHostLabel = hosts.takeIf { it.size > 1 }
            ?.firstOrNull { it.id == promptHostId }?.label
        key(promptHostId, prompt.callId) {
            ServerPromptSheet(
                prompt = prompt,
                actionTitle = actionTitle,
                hostLabel = promptHostLabel,
                onReply = { reply -> model.replyPrompt(promptHostId, prompt.callId, reply) },
            )
        }
    }
}

@Composable
private fun ClipboardReadPromptHost() {
    val model = rexViewModel()
    val prompt by model.clipboardReadPrompt.collectAsStateWithLifecycle()
    val active = prompt ?: return
    key(active.scope) {
        val decided = remember { MutableRef(false) }
        fun decideOnce(action: () -> Unit) {
            if (decided.value) return
            decided.value = true
            action()
        }
        ActionSheet(
            onDismiss = { decideOnce { model.denyClipboardReadForSession(active.scope) } },
            title = stringResource(R.string.clipboard_read_prompt_title),
        ) {
            Text(
                stringResource(R.string.clipboard_read_prompt_body, active.label),
                color = Colors.muted,
                fontSize = TextStyles.label,
                lineHeight = labelLeading,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Group(icons = false) {
                SheetItem(
                    stringResource(R.string.clipboard_read_allow_session),
                    color = Colors.accent,
                    keepOpen = true,
                    onClick = { decideOnce { close { model.allowClipboardReadForSession(active.scope) } } },
                )
                SheetItem(
                    stringResource(R.string.clipboard_read_allow_always),
                    keepOpen = true,
                    onClick = { decideOnce { close { model.setClipboardReadPolicy(ClipboardReadPolicy.Always) } } },
                )
                SheetItem(
                    stringResource(R.string.clipboard_read_deny),
                    color = Colors.danger,
                    keepOpen = true,
                    onClick = { decideOnce { close { model.denyClipboardReadForSession(active.scope) } } },
                )
            }
        }
    }
}

private val SIDEBAR_HANDLE_TOUCH_WIDTH = 32.dp

/**
 * Full-height invisible drag zone centered on the two-pane divider, with a quiet vertical pill
 * grabber at the centre so tablet users can drag the sidebar width or double-tap to restore the
 * adaptive default.
 */
@Composable
private fun SidebarResizeHandle(
    dragging: Boolean,
    enabled: Boolean,
    alpha: () -> Float,
    onDragStart: () -> Unit,
    onDragDelta: (Dp) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val onDragStartState = rememberUpdatedState(onDragStart)
    val onDragDeltaState = rememberUpdatedState(onDragDelta)
    val onDragEndState = rememberUpdatedState(onDragEnd)
    val onDragCancelState = rememberUpdatedState(onDragCancel)
    val onResetState = rememberUpdatedState(onReset)
    val resizeIcon = remember(context) {
        PointerIcon(AndroidPointerIcon.getSystemIcon(context, AndroidPointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
    }
    val pillWidth = animateDpAsState(if (dragging) 5.dp else 3.dp, tween(120), label = "pillW")
    val pillHeight = animateDpAsState(if (dragging) 48.dp else 34.dp, tween(120), label = "pillH")
    val pillColor = animateColorAsState(
        if (dragging) {
            Colors.accent
        } else if (Colors.isDark) {
            Color(0x47FFFFFF)
        } else {
            Colors.muted.copy(alpha = 0.38f)
        },
        tween(120),
        label = "pillColor",
    )
    Box(
        modifier
            .width(SIDEBAR_HANDLE_TOUCH_WIDTH)
            .fillMaxHeight()
            .then(
                if (enabled) {
                    Modifier
                        .pointerHoverIcon(resizeIcon)
                        .pointerInput(density, layoutDirection) {
                            var active = false
                            try {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        active = true
                                        onDragStartState.value()
                                    },
                                    onDragEnd = {
                                        active = false
                                        onDragEndState.value()
                                    },
                                    onDragCancel = {
                                        active = false
                                        onDragCancelState.value()
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        val signedPx =
                                            if (layoutDirection == LayoutDirection.Rtl) -dragAmount else dragAmount
                                        onDragDeltaState.value((signedPx / density.density).dp)
                                    },
                                )
                            } finally {
                                if (active) {
                                    active = false
                                    onDragCancelState.value()
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { onResetState.value() })
                        }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 5.dp, height = 48.dp)
                .graphicsLayer {
                    this.alpha = alpha()
                    scaleX = pillWidth.value / 5.dp
                    scaleY = pillHeight.value / 48.dp
                }
                .clip(CircleShape)
                .drawBehind { drawRect(pillColor.value) },
        )
    }
}

/**
 * The pane side of a window that has room for two, with nothing open in it yet: the list on the
 * left is where a pane is picked, and it stays there.
 */
@Composable
private fun NoPaneOpen() {
    Box(Modifier.fillMaxSize().background(Colors.bg)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.size(76.dp).glassCard(RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.ic_sessions, Colors.muted, size = 36.dp)
            }
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.pane_none_title),
                color = Colors.ink,
                fontSize = TextStyles.title,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.pane_none_body),
                color = Colors.muted,
                fontSize = TextStyles.label,
                lineHeight = labelLeading,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp),
            )
        }
    }
}
