package me.leaver.rexpocket.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.PointerIcon as AndroidPointerIcon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.core.content.ContextCompat
import me.leaver.rexpocket.alerts.Alerts
import me.leaver.rexpocket.diagnostics.Diagnostics
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Trouble
import me.leaver.rexpocket.data.AppLocales
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.SavedHost
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import me.leaver.rexpocket.update.InstallResult
import me.leaver.rexpocket.update.UpdateState

// The app root: lays the list and the pane out for the window in hand, and hosts the dialogs that
// float over both.

/** How long the shown pane's place in its tab stays up after a switch: long enough to read at a glance. */
private const val PANE_HINT_MS = 1600L

/** Smooth GPU-composited Home <-> Terminal page transition timings. */
private const val PAGE_SWITCH_MS = 200
private const val PAGE_SWITCH_EXIT_MS = 150

@Composable
fun RexPocketApp(model: RexViewModel) {
    val terminal by model.terminalUi.collectAsState()
    val route = terminal.route
    val pocket = terminal.pocket
    val selectedHostId = terminal.hostId
    val hosts by model.hosts.collectAsState()
    val hostStates by model.hostStates.collectAsState()
    val fontSizeSp by model.fontSizeSp.collectAsState()
    val quickCommands by model.quickCommands.collectAsState()
    val sshKeys by model.sshKeys.collectAsState()
    val terminalTypeface by model.terminalTypeface.collectAsState()
    val terminalCjkTypeface by model.terminalCjkTypeface.collectAsState()
    val terminalFont by model.terminalFont.collectAsState()
    var fontSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var sshKeysOpen by rememberSaveable { mutableStateOf(false) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importTerminalFont(uri)
    }
    val tailscale by model.tailscale.collectAsState()
    val tailscaleStatus by model.tailscaleStatus.collectAsState()
    val tailnetError by model.tailnetError.collectAsState()
    val opening by model.opening.collectAsState()
    val tailnetPaths by model.tailnetPaths.collectAsState()
    val alerts by model.alerts.collectAsState()
    val designMode by model.designMode.collectAsState()
    val terminalThemePreset by model.terminalThemePreset.collectAsState()
    val terminalCursor by model.terminalCursor.collectAsState()
    val keyBarShift by model.keyBarShift.collectAsState()
    val keyBarAlt by model.keyBarAlt.collectAsState()
    val keyBar by model.keyBar.collectAsState()
    val sidebarCollapsed by model.sidebarCollapsed.collectAsState()
    val sidebarWidthDp by model.sidebarWidthDp.collectAsState()
    val upload by model.upload.collectAsState()
    val update by model.update.collectAsState()
    val updateChannel by model.updateChannel.collectAsState()
    val context = LocalContext.current
    var tailscaleOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var creatingHost by remember { mutableStateOf(false) }
    var editingHost by remember { mutableStateOf<SavedHost?>(null) }
    var diagnosticsOpen by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(Diagnostics.capture(context) != null) }
    var reportPreview by remember { mutableStateOf<String?>(null) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.setAlerts(true) else toast(context, R.string.alerts_blocked)
    }
    val toggleAlerts = {
        when {
            alerts -> model.setAlerts(false)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED ->
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

            !Alerts.allowed(context) -> toast(context, R.string.alerts_blocked)
            else -> model.setAlerts(true)
        }
    }
    // Each offer is shown once per app run; the settings row still has it afterwards.
    var offeredOnce by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) { model.restore() }
    // Once a day: look for a newer build and say so. Nothing is downloaded until it is asked for.
    LaunchedEffect(Unit) { model.checkForUpdates() }

    // The settings row and the offer do the same next thing: download what was found, install what
    // was downloaded, or ask again. Nothing here runs on its own.
    val install = {
        if (model.installUpdate() == InstallResult.NeedsPermission) {
            toast(context, R.string.update_allow_install)
        }
    }
    val updateTapped: (UpdateState) -> Unit = { state ->
        when (state) {
            is UpdateState.Available -> model.downloadUpdate()
            is UpdateState.Ready -> install()
            is UpdateState.Downloading -> Unit
            else -> model.checkForUpdates(force = true)
        }
    }
    LifecycleStartEffect(model) {
        model.setForeground(true)
        onStopOrDispose { model.setForeground(false) }
    }
    ClearExpiredClipboardOnFocus()
    // A node that still needs a login can only say so through the link it prints, so take the
    // user straight to it instead of leaving a URL to copy.
    val authUrl = tailscaleStatus.authUrl
    LaunchedEffect(authUrl) {
        if (authUrl.isBlank()) return@LaunchedEffect
        openLink(context, authUrl, copied = R.string.tailscale_login_copied)
    }
    RexTheme(designMode, terminalThemePreset) {
        val renderSettings: @Composable (() -> Unit) -> Unit = { dismissSettings ->
            val appLanguage = remember { AppLocales.current(context) }
            SettingsSheet(
                hosts = hosts,
                hostStates = hostStates,
                sshKeys = sshKeys,
                onSaveSshKey = model::saveSshKey,
                onDeleteSshKey = model::deleteSshKey,
                onAddHost = {
                    dismissSettings()
                    creatingHost = true
                },
                onEditHost = { host ->
                    dismissSettings()
                    editingHost = host
                },
                tailscale = tailscale,
                tailscaleStatus = tailscaleStatus,
                tailnetError = tailnetError,
                onDismiss = dismissSettings,
                onTailscale = {
                    dismissSettings()
                    tailscaleOpen = true
                },
                alerts = alerts,
                onAlerts = toggleAlerts,
                appLanguage = appLanguage,
                onAppLanguage = { language ->
                    if (language != appLanguage) {
                        dismissSettings()
                        if (AppLocales.apply(context, language)) {
                            context.findActivity()?.recreate()
                        }
                    }
                },
                designMode = designMode,
                onDesignMode = model::setDesignMode,
                terminalThemePreset = terminalThemePreset,
                onTerminalThemePreset = model::setTerminalThemePreset,
                fontSizeSp = fontSizeSp,
                onFontSizeSp = model::setFontSizeSp,
                terminalTypeface = terminalTypeface,
                terminalFont = terminalFont,
                cursorSettings = terminalCursor,
                onCursorSettings = model::setTerminalCursor,
                keyBarShift = keyBarShift,
                keyBarAlt = keyBarAlt,
                onKeyBarShift = model::setKeyBarShift,
                onKeyBarAlt = model::setKeyBarAlt,
                keyBar = keyBar,
                onKeyBar = model::setKeyBar,
                quickCommands = quickCommands,
                onSaveQuickCommand = model::saveQuickCommand,
                onDeleteQuickCommand = model::deleteQuickCommand,
                onFontSettings = { fontSettingsOpen = true },
                recording = recording,
                onDiagnostics = {
                    dismissSettings()
                    diagnosticsOpen = true
                },
                update = update,
                onUpdate = { updateTapped(update) },
                channel = updateChannel,
                onChannel = model::setUpdateChannel,
            )
        }
        Box(Modifier.fillMaxSize().ambientCanvas()) {
            val window = windowSize()
            // A tablet or a desk window keeps the list beside the pane: a session or a tab is
            // switched without leaving the terminal it was showing. With nothing open, the pane
            // side says so and waits for a pick.
            // Keep the list's saveable state while a compact window shows only the terminal.
            val homeState = rememberSaveableStateHolder()
            val home: @Composable (Boolean, (() -> Unit)?, Dp) -> Unit = { detail, onCollapseSidebar, contentMaxWidth ->
                homeState.SaveableStateProvider("home") {
                    HomeScreen(
                        detail = detail,
                        onCollapseSidebar = onCollapseSidebar,
                        contentMaxWidth = contentMaxWidth,
                        hosts = hosts,
                        selectedHostId = selectedHostId,
                        hostStates = hostStates,
                        tailnetPaths = tailnetPaths,
                        opening = opening,
                        cachedSessions = model::cachedSessions,
                        onBrowse = model::browseHome,
                        onConnect = { model.connect(it) },
                        onOpenSession = model::openSessionOn,
                        onOpenTab = model::openTabOn,
                        onNewSession = model::createSessionOn,
                        onNewTab = model::newTabOn,
                        onDisconnect = model::disconnect,
                        onRetry = model::retryNow,
                        onProbePath = model::probeTailnetPath,
                        onDismissHostNotice = model::dismissHostNotice,
                        onAddHost = { creatingHost = true },
                        onEditHost = { editingHost = it },
                        onOpenSettings = { settingsOpen = true },
                    )
                }
            }
            val lastActiveTerminal = remember { arrayOf(terminal) }
            if (route == Route.Term) lastActiveTerminal[0] = terminal
            val term: @Composable (Boolean) -> Unit = { embedded ->
                // Freeze the outgoing terminal snapshot while OneColumn's exit transition slides
                // Route.Term out after showHome() bumps epoch, avoiding rebuilding TermScreen and
                // its AndroidViews solely for a 150ms fade-out.
                val snapshot = if (route == Route.Term) terminal else lastActiveTerminal[0]
                val epoch = snapshot.epoch
                val terminalHostId = snapshot.hostId
                val termPocket = snapshot.pocket
                val target = terminalHostId?.let { id ->
                    termPocket.view?.let { view ->
                        view.focusedBlock()?.let { TerminalTarget(id, view.sessionId, it.id) }
                    }
                }
                // Keep TermScreen mounted across pane/tab/session switches on the same host so
                // TerminalImeView stays attached and the soft keyboard never closes mid-switch.
                // Per-pane streams and state still restart cleanly via epoch/sessionId/blockId.
                val activeHost = hosts.firstOrNull { it.id == terminalHostId }
                val hostLabel = activeHost?.label
                val hostIcon = activeHost?.icon ?: HostIcon.Desktop
                // A pane switch inside a split shows where the pane sits for a moment.
                var paneHint by remember { mutableStateOf(false) }
                var lastTarget by remember { mutableStateOf<TerminalTarget?>(null) }
                LaunchedEffect(target) {
                    val previous = lastTarget
                    if (target != null) lastTarget = target
                    val switched = previous != null && target != null &&
                            previous.hostId == target.hostId &&
                            previous.sessionId == target.sessionId &&
                            previous.blockId != target.blockId
                    if (!switched) return@LaunchedEffect
                    paneHint = true
                    delay(PANE_HINT_MS)
                    paneHint = false
                }
                key(terminalHostId) {
                    TermScreen(
                        epoch = epoch,
                        sidebarCollapsed = sidebarCollapsed,
                        onToggleSidebar = if (embedded) model::toggleSidebar else null,
                        hostLabel = hostLabel,
                        hostIcon = hostIcon,
                        paneHint = paneHint,
                        keyBarWithKeyboard = keyBar,
                        keyBarShift = keyBarShift,
                        keyBarAlt = keyBarAlt,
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
                        onFont = model::setFontSizeSp,
                        onBack = { model.showHome(epoch) },
                        onOpenSession = { model.openSession(epoch, it) },
                        watchPane = { model.watchPane(epoch, target, it) },
                        onRetry = { terminalHostId?.let(model::retryNow) },
                        onDismissNotice = { model.dismissNotice(epoch, it) },
                        onInput = { model.writeTerminalInput(epoch, target, it) },
                        onAct = { model.act(epoch, target, it) },
                        upload = upload,
                        onAttach = { model.attachUpload(epoch, target, it) },
                        onCancelUpload = { model.cancelUpload(epoch, target) },
                        onDismissUpload = { model.dismissUpload(epoch, target) },
                        onRetryUpload = { model.retryUpload(epoch, target) },
                        settingsSheet = renderSettings,
                        rttMs = { model.smoothedRttMs(terminalHostId) },
                    )
                }
            }
            when (layoutFor(window, hasHosts = hosts.isNotEmpty(), terminalOpen = route == Route.Term)) {
                WindowLayout.ListDetail -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    val windowWidth = maxWidth
                    val open = route == Route.Term
                    val showSidebar = showListSidebar(terminalOpen = open, sidebarCollapsed = sidebarCollapsed)
                    var liveWidth by remember { mutableStateOf<Dp?>(null) }
                    var dragging by remember { mutableStateOf(false) }
                    LaunchedEffect(showSidebar) {
                        if (!showSidebar) {
                            liveWidth = null
                            dragging = false
                        }
                    }
                    val list = resolvedSidebarWidth(
                        window = windowWidth,
                        preferred = liveWidth ?: sidebarWidthDp?.dp,
                    )
                    val sidebarFraction by animateFloatAsState(
                        targetValue = if (showSidebar) 1f else 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        visibilityThreshold = 0.001f,
                        label = "sidebar",
                    )
                    val clampedFraction = sidebarFraction.coerceIn(0f, 1f)
                    val sidebarVisible = showSidebar || clampedFraction > 0.001f
                    val sidebarSettledOpen = showSidebar && clampedFraction > 0.999f
                    val visibleSidebarWidth = list * clampedFraction
                    val dividerColor by animateColorAsState(
                        targetValue = if (dragging) Colors.accent else Colors.line,
                        animationSpec = tween(120),
                        label = "sidebarDivider",
                    )
                    val density = LocalDensity.current
                    val rtlSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
                    val sidebarSpanPx = with(density) { (list + 1.dp).toPx() }
                    // Slide both panes on the GPU during the collapse/expand spring so TerminalView
                    // never relayouts or triggers fitGrid() per frame; commit exact layout on settle.
                    Box(Modifier.fillMaxSize().clipToBounds()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(start = if (sidebarSettledOpen) list + 1.dp else 0.dp)
                                .graphicsLayer {
                                    translationX = if (!sidebarSettledOpen && clampedFraction > 0.001f) {
                                        rtlSign * sidebarSpanPx * clampedFraction
                                    } else {
                                        0f
                                    }
                                },
                        ) {
                            if (open) term(true) else NoPaneOpen()
                        }
                        if (sidebarVisible) {
                            Row(
                                Modifier
                                    .width(list + 1.dp)
                                    .fillMaxHeight()
                                    .graphicsLayer {
                                        translationX = -rtlSign * sidebarSpanPx * (1f - clampedFraction)
                                    },
                            ) {
                                Box(
                                    Modifier
                                        .width(list)
                                        .fillMaxHeight()
                                        .graphicsLayer { alpha = 0.5f + 0.5f * clampedFraction },
                                ) {
                                    home(open, if (open) model::toggleSidebar else null, Dp.Unspecified)
                                }
                                Box(
                                    Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .graphicsLayer { alpha = clampedFraction }
                                        .background(dividerColor),
                                )
                            }
                        }
                    }
                    if (sidebarVisible) {
                        SidebarResizeHandle(
                            dragging = dragging,
                            enabled = showSidebar,
                            alpha = clampedFraction,
                            windowWidth = windowWidth,
                            currentWidth = list,
                            onDragStart = {
                                dragging = true
                                liveWidth = list
                            },
                            onDrag = { next -> liveWidth = next },
                            onDragEnd = {
                                liveWidth?.let { model.setSidebarWidthDp(it.value) }
                                liveWidth = null
                                dragging = false
                            },
                            onDragCancel = {
                                liveWidth = null
                                dragging = false
                            },
                            onReset = {
                                liveWidth = null
                                dragging = false
                                model.setSidebarWidthDp(null)
                            },
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .offset(x = visibleSidebarWidth - SIDEBAR_HANDLE_TOUCH_WIDTH / 2 + 0.5.dp),
                        )
                    }
                }

                WindowLayout.CappedColumn -> home(false, null, COLUMN_MAX)

                WindowLayout.OneColumn -> AnimatedContent(
                    targetState = route,
                    transitionSpec = {
                        val toTerm = targetState == Route.Term
                        val enter = slideInHorizontally(
                            animationSpec = tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing),
                            initialOffsetX = { fullWidth -> if (toTerm) (fullWidth * 0.12f).toInt() else -(fullWidth * 0.06f).toInt() },
                        ) + fadeIn(tween(PAGE_SWITCH_MS, easing = FastOutSlowInEasing))
                        val exit = slideOutHorizontally(
                            animationSpec = tween(PAGE_SWITCH_EXIT_MS, easing = FastOutSlowInEasing),
                            targetOffsetX = { fullWidth -> if (toTerm) -(fullWidth * 0.06f).toInt() else (fullWidth * 0.12f).toInt() },
                        ) + fadeOut(tween(PAGE_SWITCH_EXIT_MS, easing = FastOutSlowInEasing))
                        enter togetherWith exit
                    },
                    label = "routeSwitch",
                ) { targetRoute ->
                    if (targetRoute == Route.Term) term(false) else home(false, null, Dp.Unspecified)
                }
            }
        }
        val offered = update
        val offeredTag = when (offered) {
            is UpdateState.Available -> offered.tag
            is UpdateState.Ready -> offered.tag
            else -> null
        }
        val offerKey = offeredTag?.let { if (offered is UpdateState.Ready) "$it-ready" else "$it-available" }
        if (offeredTag != null && offerKey != null && offerKey !in offeredOnce) {
            UpdateOfferDialog(
                tag = offeredTag,
                downloaded = offered is UpdateState.Ready,
                onConfirm = {
                    offeredOnce = offeredOnce + offerKey
                    updateTapped(offered)
                },
                onLater = { offeredOnce = offeredOnce + offerKey },
            )
        }
        if (fontSettingsOpen) {
            FontSettingsDialog(
                state = terminalFont,
                typeface = terminalTypeface,
                cjkFallbackTypeface = terminalCjkTypeface,
                fontSizeSp = fontSizeSp,
                onFontSizeSp = model::setFontSizeSp,
                onSelect = model::selectTerminalFont,
                onImport = { fontPicker.launch(arrayOf("*/*")) },
                onRemove = model::removeTerminalFont,
            ) {
                fontSettingsOpen = false
                model.clearTerminalFontError()
            }
        }
        if (creatingHost || editingHost != null) {
            HostDialog(
                initial = editingHost,
                tailscale = tailscale,
                existingHosts = hosts,
                sshKeys = sshKeys,
                onSaveSshKey = model::saveSshKey,
                onManageSshKeys = { sshKeysOpen = true },
                onDismiss = { creatingHost = false; editingHost = null },
                onDelete = editingHost?.let { host ->
                    {
                        model.deleteHost(host.id); creatingHost = false; editingHost = null
                    }
                },
                onSave = {
                    model.saveHost(it)
                    creatingHost = false
                    editingHost = null
                },
                onJoinTailnet = {
                    creatingHost = false
                    editingHost = null
                    tailscaleOpen = true
                },
            )
        }
        if (sshKeysOpen) {
            SshKeysSheet(
                keys = sshKeys,
                hosts = hosts,
                onSave = model::saveSshKey,
                onDelete = model::deleteSshKey,
                onDismiss = { sshKeysOpen = false },
            )
        }
        if (settingsOpen) {
            renderSettings { settingsOpen = false }
        }
        if (diagnosticsOpen) {
            DiagnosticsSheet(
                onDismiss = { diagnosticsOpen = false },
                buildReport = model::buildDiagnosticReport,
                onReview = { reportPreview = it },
                onRecordingChanged = { recording = it },
            )
        }
        reportPreview?.let { text ->
            ReportPreviewSheet(
                text = text,
                onDismiss = { reportPreview = null },
                buildReport = model::buildDiagnosticReport
            )
        }
        if (tailscaleOpen) {
            TailscaleDialog(
                initial = tailscale,
                status = tailscaleStatus,
                error = tailnetError,
                onDismiss = { tailscaleOpen = false },
                onJoin = { name ->
                    model.joinTailnet(name)
                    tailscaleOpen = false
                },
                onUseExternal = {
                    model.useExternalTailscale()
                    tailscaleOpen = false
                },
                onLeave = {
                    model.leaveTailnet()
                    tailscaleOpen = false
                },
            )
        }
        val sshHost = hosts.firstOrNull { h ->
            val trouble = hostStates[h.id]?.problem?.trouble
            h.viaSsh && (trouble == Trouble.SshHostKeyUnknown || trouble == Trouble.SshHostKeyChanged)
        }
        val sshProblem = sshHost?.let { hostStates[it.id]?.problem }
        if (sshHost != null && sshProblem != null) {
            SshHostKeyDialog(
                host = sshHost,
                changed = sshProblem.trouble == Trouble.SshHostKeyChanged,
                fingerprint = sshProblem.detail.orEmpty(),
                onTrust = { fingerprint -> model.trustSshHostKey(sshHost.id, fingerprint) },
                onCancel = { model.disconnect(sshHost.id) },
            )
        }
        val promptEntry = selectedHostId?.let { id ->
            pocket.pendingPrompt?.let { prompt -> Triple(id, pocket, prompt) }
        } ?: hosts.firstNotNullOfOrNull { h ->
            val st = hostStates[h.id] ?: return@firstNotNullOfOrNull null
            st.pendingPrompt?.let { prompt -> Triple(h.id, st, prompt) }
        }
        if (promptEntry != null) {
            val (promptHostId, promptState, prompt) = promptEntry
            val actionTitle = prompt.action?.let { name ->
                promptState.serverActions.firstOrNull { it.name == name }?.title ?: name
            }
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
}

private val SIDEBAR_HANDLE_TOUCH_WIDTH = 20.dp

/**
 * Full-height invisible drag zone centered on the two-pane divider, with a quiet vertical pill
 * grabber at the centre so tablet users can drag the sidebar width or double-tap to restore the
 * adaptive default.
 */
@Composable
private fun SidebarResizeHandle(
    dragging: Boolean,
    enabled: Boolean,
    alpha: Float,
    windowWidth: Dp,
    currentWidth: Dp,
    onDragStart: () -> Unit,
    onDrag: (Dp) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val currentWidthState = rememberUpdatedState(currentWidth)
    val windowWidthState = rememberUpdatedState(windowWidth)
    val onDragStartState = rememberUpdatedState(onDragStart)
    val onDragState = rememberUpdatedState(onDrag)
    val onDragEndState = rememberUpdatedState(onDragEnd)
    val onDragCancelState = rememberUpdatedState(onDragCancel)
    val onResetState = rememberUpdatedState(onReset)
    val resizeIcon = remember(context) {
        PointerIcon(AndroidPointerIcon.getSystemIcon(context, AndroidPointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
    }
    val pillWidth by animateDpAsState(if (dragging) 5.dp else 3.dp, tween(120), label = "pillW")
    val pillHeight by animateDpAsState(if (dragging) 48.dp else 34.dp, tween(120), label = "pillH")
    val pillColor by animateColorAsState(
        if (dragging) Colors.accent else if (Colors.isDark) Color(0x47FFFFFF) else Colors.muted.copy(alpha = 0.38f),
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
                            var trackedWidth = 0.dp
                            var active = false
                            try {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        active = true
                                        trackedWidth = currentWidthState.value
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
                                        val deltaDp = (signedPx / density.density).dp
                                        trackedWidth =
                                            resolvedSidebarWidth(windowWidthState.value, trackedWidth + deltaDp)
                                        onDragState.value(trackedWidth)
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
                .graphicsLayer { this.alpha = alpha }
                .size(width = pillWidth, height = pillHeight)
                .clip(CircleShape)
                .background(pillColor),
        )
    }
}

/**
 * The pane side of a window that has room for two, with nothing open in it yet: the list on the
 * left is where a pane is picked, and it stays there.
 */
@Composable
private fun NoPaneOpen() {
    val canvasBackdrop = rememberGlassBackdrop(baseColor = Colors.bg)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().glassBackdropSource(canvasBackdrop).ambientCanvas(Colors.bg))
        CompositionLocalProvider(LocalCardBackdrop provides canvasBackdrop) {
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
}

/**
 * The SSH key of the machine, before anything about the account is sent. First use and a changed
 * key take the same dialog; only the wording, and how loudly it warns, differ.
 */
@Composable
private fun SshHostKeyDialog(
    host: SavedHost,
    changed: Boolean,
    fingerprint: String,
    onTrust: (String) -> Unit,
    onCancel: () -> Unit,
) {
    RexAlertDialog(
        onDismissRequest = onCancel,
        destructive = changed,
        title = { Text(stringResource(R.string.ssh_host_key_title, host.label), color = Colors.ink) },
        text = {
            Text(
                stringResource(
                    if (changed) R.string.ssh_host_key_changed_body else R.string.ssh_host_key_unknown_body,
                    fingerprint,
                ),
                color = Colors.muted,
            )
        },
        confirmButton = {
            GlassTextButton(onClick = { onTrust(fingerprint) }) {
                Text(stringResource(R.string.action_trust))
            }
        },
        dismissButton = {
            GlassTextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
