package me.leaver.rexpocket.ui

import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.BuiltinKey
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.KeyModifiers
import me.leaver.rexpocket.core.KeyPress
import me.leaver.rexpocket.core.PanePlacement
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramMark
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.ServerAction
import me.leaver.rexpocket.core.ServerActionKind
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.core.UploadPhase
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.activeModifiers
import me.leaver.rexpocket.core.defaultKeyBarItems
import me.leaver.rexpocket.core.hasBuiltin
import me.leaver.rexpocket.core.keyPressFor
import me.leaver.rexpocket.core.programMark
import me.leaver.rexpocket.core.toProblem
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.terminal.TerminalFrameCache
import me.leaver.rexpocket.terminal.TerminalLink
import me.leaver.rexpocket.terminal.TerminalLinks
import me.leaver.rexpocket.terminal.TerminalSession

// The terminal, built like the reference: a floating top bar that says what this is and who holds
// it, the pane edge to edge on its own paper, and a floating dock under the thumb.

/**
 * The line under the header. A connection that is down stays there with a way to retry; an action
 * that failed shows for a few seconds and goes, or goes when tapped, so it never outlives its cause.
 */
@Composable
internal fun TermBanner(state: PocketState, onRetry: () -> Unit, onDismiss: (Long) -> Unit) {
    val problem = rememberSettledProblem(state.phase, state.problem.takeIf { state.phase != Phase.Live })
    val notice = state.notice
    LaunchedEffect(notice?.id) {
        if (notice != null) {
            delay(NOTICE_MS)
            onDismiss(notice.id)
        }
    }
    val (text, action) = when {
        problem != null -> problemText(problem, state.endpointLabel) to onRetry
        notice != null -> problemText(notice.problem, state.endpointLabel) to { onDismiss(notice.id) }
        else -> return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .liquidGlass(shape = RoundedCornerShape(Radius.chip), elevation = 4.dp)
            .clickable(onClick = action)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Colors.danger, fontSize = TextStyles.label, modifier = Modifier.weight(1f))
        Text(
            stringResource(if (problem != null) R.string.action_retry_now else R.string.action_dismiss),
            color = if (problem != null) Colors.accent else Colors.muted,
            fontSize = TextStyles.label,
        )
    }
}

/** Something long-pressed or picked from the menu that needs a rename or a confirmation. */
internal data class Rename(val kind: Level, val id: String, val current: String)

internal data class Confirm(val kind: Level, val id: String, val name: String)

internal enum class Level { Session, Tab, Pane }

/** The bottom sheet open over the terminal. */
internal sealed interface Sheet {
    data object Sessions : Sheet
    data object Actions : Sheet
    data object Navigator : Sheet
    data object CommandPalette : Sheet
    data object Settings : Sheet
    data object QuickCommands : Sheet
    data class TabActions(val windowId: String) : Sheet
    data class PaneActions(val blockId: String) : Sheet
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TermScreen(
    state: PocketState,
    fontSizeSp: Float,
    terminalTypeface: android.graphics.Typeface,
    cjkFallbackTypeface: android.graphics.Typeface? = null,
    cursorSettings: TerminalCursorSettings = TerminalCursorSettings(),
    quickCommands: List<QuickCommand> = emptyList(),
    quickCommandsSheet: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
    onFont: (Float) -> Unit,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    watchPane: (String) -> Flow<TerminalFeed>,
    onRetry: () -> Unit,
    onDismissNotice: (Long) -> Unit,
    onAct: (suspend PocketSession.() -> Unit) -> Unit,
    upload: UploadStatus?,
    onAttach: (android.net.Uri) -> Unit,
    onCancelUpload: () -> Unit,
    onDismissUpload: () -> Unit,
    onRetryUpload: () -> Unit,
    /** True when the key bar is kept even with a keyboard on the desk. */
    keyBarWithKeyboard: Boolean = false,
    keyBarItems: List<KeyBarItem> = defaultKeyBarItems(),
    /** True while the side host list is collapsed in two-pane mode so the terminal takes the full width. */
    sidebarCollapsed: Boolean = false,
    /** Collapses or expands the side host list in two-pane mode; null in single-column layouts (shows Back instead). */
    onToggleSidebar: (() -> Unit)? = null,
    /** Display label of the host this terminal belongs to, shown in the session grid switcher. */
    hostLabel: String? = null,
    /** Icon of the host this terminal belongs to, shown in the session grid switcher. */
    hostIcon: HostIcon = HostIcon.Desktop,
    /** True just after the shown pane changed: draw where the pane sits in its tab for a moment. */
    paneHint: Boolean = false,
    /** Renders the app settings sheet inside the terminal's shared modal window so transitions never flash. */
    settingsSheet: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
    /** Interaction generation for the active pane; passed to [TerminalPane] so views stay mounted across switches. */
    epoch: Long = 0L,
    /** Sends raw terminal bytes to the shown pane; buffers while a resumable control link reconnects. */
    onInput: (ByteArray) -> Unit = { bytes -> onAct { writeBytes(bytes) } },
    /** Current smoothed control-plane RTT in ms, used to gate adaptive local echo prediction. */
    rttMs: () -> Long = { 0L },
) {
    val context = LocalContext.current
    val ime = LocalSoftwareKeyboardController.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onAttach(uri)
    }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val activeKeyBarMods = remember(keyBarItems) { keyBarItems.activeModifiers() }
    var mods by remember(activeKeyBarMods) { mutableStateOf(KeyModifiers()) }
    var link by remember { mutableStateOf<TerminalLink?>(null) }
    var rename by remember { mutableStateOf<Rename?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var pendingServerAction by remember { mutableStateOf<ServerAction?>(null) }
    var termSession by remember { mutableStateOf<TerminalSession?>(null) }
    var composeOpen by remember { mutableStateOf(false) }
    var composeDraft by remember { mutableStateOf("") }
    // The pane's editor: what the keyboard key raises, and what Back and the session list drop.
    var keyboard by remember { mutableStateOf<TerminalImeView?>(null) }
    SideEffect { keyboard?.setKeyModifiers(mods.any) }
    val view = state.view
    val tab = view?.activeWindow()
    val focused = view?.focusedBlock()
    val sessionId = view?.sessionId
    val shown = focused?.id
    var echoProbeTrigger by remember(epoch, sessionId, shown) { mutableIntStateOf(0) }
    var scrolledBack by remember(epoch, sessionId, shown) { mutableStateOf(false) }
    var lastStablePane by remember { mutableStateOf<Triple<Long, String, String>?>(null) }
    LaunchedEffect(epoch, sessionId, shown) {
        mods = KeyModifiers()
        link = null
        rename = null
        confirm = null
        pendingServerAction = null
        if (sheet is Sheet.PaneActions || sheet is Sheet.TabActions) sheet = null
        val currentPane = if (sessionId != null && shown != null) Triple(epoch, sessionId, shown) else null
        val previousPane = lastStablePane
        if (currentPane != null && previousPane != null && currentPane != previousPane) {
            composeDraft = ""
            if (previousPane.first != epoch) {
                composeOpen = false
                sheet = null
            }
        }
        if (currentPane != null) lastStablePane = currentPane
    }
    val status = focused?.let { state.blockStatus[it.id] }
    val panes = tab?.blocks.orEmpty()

    /** Puts what the clipboard holds into the program, where a key on the bar or the menu asks for it. */
    fun pasteClipboard() {
        val text = clipboard(context)
        if (text.isNullOrEmpty()) {
            toast(context, R.string.toast_clipboard_empty)
        } else {
            keyboard?.finishInput()
            keyboard?.pane?.clearEchoPrediction()
            onAct { paste(text) }
        }
    }

    /** Sends a key with the modifiers the key row holds; the ones on for one key are then used up. */
    fun sendKeyPress(key: KeyPress, own: String = "") {
        val e = mods.event(key, own)
        keyboard?.pane?.clearEchoPrediction()
        if (e.code == "enter" || e.mods.contains("ctrl")) echoProbeTrigger++
        onAct { sendKey(e.code, mods = e.mods, text = e.text, codepoint = e.codepoint, consumedMods = e.consumedMods) }
        mods = mods.consume()
    }

    fun press(key: KeyPress, own: String = "") {
        keyboard?.finishInput()
        sendKeyPress(key, own)
    }

    /** Sends a custom key's literal text, applying latched modifiers when it maps to a single key. */
    fun sendCustomText(text: String) {
        if (text.isEmpty()) return
        keyboard?.finishInput()
        keyboard?.pane?.clearEchoPrediction()
        if (mods.any) {
            val mapped = keyPressFor(text)
            if (mapped != null) {
                sendKeyPress(mapped)
                return
            }
            mods = mods.afterTextCommit(text)
        }
        if (text.contains('\r') || text.contains('\n')) echoProbeTrigger++
        onInput(text.toByteArray(Charsets.UTF_8))
    }

    /**
     * A character from the phone keyboard while a modifier is on becomes that key with the modifier,
     * so C-r or Alt-b can be typed with the keyboard's letters. True when it was taken here.
     */
    fun typed(bytes: ByteArray, flushFirst: () -> Unit): Boolean {
        if (!mods.any) return false
        val text = String(bytes, Charsets.UTF_8)
        val key = keyPressFor(text) ?: run {
            // An IME commit is still the next input, even when it is not a single key.
            mods = mods.afterTextCommit(text)
            return false
        }
        flushFirst()
        sendKeyPress(key)
        return true
    }

    fun sendComposed(text: String) {
        val payload = text.trimEnd('\r', '\n')
        if (payload.isBlank()) return
        composeDraft = ""
        keyboard?.pane?.clearEchoPrediction()
        echoProbeTrigger++
        onAct {
            paste(payload)
            sendKey("enter", mods = "", text = "", codepoint = 0, consumedMods = "")
        }
    }

    fun runQuickCommand(cmd: QuickCommand, fromCompose: Boolean = false) {
        if (fromCompose && !cmd.submit) {
            composeDraft += cmd.command
            return
        }
        if (!fromCompose) keyboard?.finishInput()
        keyboard?.pane?.clearEchoPrediction()
        echoProbeTrigger++
        onAct {
            paste(cmd.command)
            if (cmd.submit) sendKey("enter", mods = "", text = "", codepoint = 0, consumedMods = "")
        }
    }

    fun toggleCompose() {
        if (composeOpen) {
            composeOpen = false
        } else {
            keyboard?.finishInput()
            keyboard?.clearFocus()
            composeOpen = true
            ime?.show()
        }
    }

    val hostView = LocalView.current
    val focusManager = LocalFocusManager.current
    val composeFocus = remember { FocusRequester() }

    fun dismissTerminalKeyboard() {
        if (composeOpen) {
            focusManager.clearFocus(force = true)
        } else {
            keyboard?.clearFocus()
        }
        ime?.hide()
    }

    // Typing goes straight to the terminal, or through the optional Compose Input box when toggled.
    fun toggleKeyboard() {
        if (composeOpen) {
            val showing = ViewCompat.getRootWindowInsets(hostView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            if (showing) {
                ime?.hide()
            } else {
                composeFocus.requestFocus()
                ime?.show()
            }
            return
        }
        val target = keyboard ?: return
        val imm = context.getSystemService(InputMethodManager::class.java)
        // Whether the keyboard is up, not whether the pane has focus: the IME can be showing while
        // focus sits in its own window, and then the same key must put it away.
        val showing = ViewCompat.getRootWindowInsets(target)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (showing) {
            imm?.hideSoftInputFromWindow(target.windowToken, 0)
            target.clearFocus()
        } else {
            target.showIme()
        }
    }

    // Close compose input first on Back; otherwise leave the terminal.
    BackHandler(onBack = {
        if (composeOpen) composeOpen = false else onBack()
    })

    // The keyboard belongs to the pane that is on screen: leaving the terminal drops it, so the
    // session list does not come back with a keyboard over it.
    DisposableEffect(Unit) {
        onDispose {
            keyboard?.clearFocus()
            ime?.hide()
        }
    }

    // One paper for the whole screen, the terminal's: the top bar and the dock float on it, as they
    // do in the reference, instead of sitting on bands of a second grey.
    //
    // Primary-screen panes keep their resting grid and glide up on the GPU only as far as needed
    // to clear the bottom overlay. Owned alternate-screen TUIs instead send one target-height PTY
    // resize at IME animation start (keeping the view bounds fixed to avoid fit-scaling flashes),
    // so headers and conversation stay pinned while the TUI refits above the keyboard.
    val hardwareKeys = rememberHardwareKeyboard()
    val dock = keyBarShown(hardwareKeys, keyBarWithKeyboard)
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeSourceInsets = WindowInsets.imeAnimationSource
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val navigationBars = WindowInsets.navigationBars
    val restingNavPx = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density)
    val restingDockPx = with(density) {
        restingDockDp(
            splitPanes = panes.size > 1,
            dock = dock,
            keyBarWithKeyboard = keyBarWithKeyboard,
            live = state.phase == Phase.Live,
        ).roundToPx()
    }
    val imeDockPx = with(density) {
        imeDockDp(
            splitPanes = panes.size > 1,
            dock = dock,
            live = state.phase == Phase.Live,
        ).roundToPx()
    }
    var liveDockPx by remember { mutableIntStateOf(0) }

    var panePx by remember { mutableIntStateOf(0) }
    val cachedPreview = remember(epoch, sessionId, shown) { shown?.let(TerminalFrameCache::get) }
    var contentBottomRow by remember(epoch, sessionId, shown) { mutableStateOf(cachedPreview?.contentBottomRow()) }
    var cellHeightPx by remember(epoch, sessionId, shown) { mutableFloatStateOf(0f) }
    var unscaledCellHeightPx by remember(epoch, sessionId, shown) { mutableFloatStateOf(0f) }
    var alternateScreen by remember(epoch, sessionId, shown) { mutableStateOf(cachedPreview?.alternateScreen == true) }
    // Non-state holder written in graphicsLayer draw phase and read lazily by floating selection UI.
    val paneTranslationY = remember(epoch, sessionId, shown) { FloatArray(1) }

    val altScreenOcclusionPx by remember(
        sessionId,
        shown,
        restingNavPx,
        restingDockPx,
        imeDockPx,
        density,
        imeTargetInsets,
        state.owning,
    ) {
        derivedStateOf {
            if (!alternateScreen || !state.owning) return@derivedStateOf 0
            altScreenImeOcclusionPx(
                alternateScreen = true,
                owning = true,
                imeTargetPx = imeTargetInsets.getBottom(density),
                targetDockPx = imeDockPx,
                restingNavPx = restingNavPx,
                restingDockPx = restingDockPx,
                paneHeightPx = panePx,
                cellHeightPx = unscaledCellHeightPx,
            )
        }
    }

    fun androidx.compose.ui.unit.Density.terminalOffsetY(): Float = -animatedOverlayShift(
        imePx = imeInsets.getBottom(this),
        imeSourcePx = imeSourceInsets.getBottom(this),
        imeTargetPx = imeTargetInsets.getBottom(this),
        navBarPx = navigationBars.getBottom(this),
        restingNavPx = restingNavPx,
        restingDockPx = restingDockPx,
        imeDockPx = imeDockPx,
        liveDockPx = liveDockPx,
        paneHeightPx = panePx,
        contentBottomRow = contentBottomRow,
        cellHeightPx = cellHeightPx,
        alternateScreen = alternateScreen,
        owning = state.owning,
        composeOpen = composeOpen,
    )

    val termBg = Colors.terminalPreset.colors(Colors.appIsDark).background
    val termDark = isDarkSurface(termBg)
    val terminalBackdrop = rememberTerminalBackdrop(termBg)
    terminalBackdrop.observeTransform = { terminalOffsetY() }
    val topBarHeight = 64.dp
    var bannerHeightPx by remember { mutableIntStateOf(0) }
    val overlayTopInset = topBarHeight + with(density) { bannerHeightPx.toDp() }
    Box(
        Modifier.fillMaxSize()
            .background(termBg)
            .statusBarsPadding()
            .windowInsetsPadding(navigationBars.only(WindowInsetsSides.Horizontal))
            .clipToBounds(),
    ) {
        // Layer 1: Native hardware-accelerated TerminalPane directly on the seamless theme paper
        // (never wrapped in an offscreen GraphicsLayer so TerminalView.invalidate() — cursor style,
        // cursor blinking, and PTY streaming — stays 100% live at native frame rate).
        // Resting bounds reserve topBarHeight + bannerHeight + bottom dock; GPU translationY glides
        // behind the floating top/bottom glass chrome while clipToBounds() above keeps the status bar clean.
        Box(
            Modifier
                .fillMaxSize()
                .padding(
                    top = overlayTopInset,
                    bottom = with(density) { (restingNavPx + restingDockPx).toDp() },
                ),
        ) {
            TerminalPane(
                blockId = shown.orEmpty(),
                feeds = watchPane,
                fontSizeSp = fontSizeSp,
                terminalTypeface = terminalTypeface,
                cjkFallbackTypeface = cjkFallbackTypeface,
                cursorSettings = cursorSettings,
                onFont = onFont,
                onInput = onInput,
                onTyped = ::typed,
                onLink = {
                    dismissTerminalKeyboard()
                    link = it
                },
                onResize = { cols, rows, cw, ch -> onAct { setSize(cols, rows, cw, ch) } },
                onSession = { termSession = it },
                onKeyboard = { keyboard = it },
                hardwareKeyboard = hardwareKeys,
                // A horizontal swipe on the pane moves to the pane beside it.
                onSwipe = { forward ->
                    if (panes.size > 1) {
                        val index = panes.indexOfFirst { it.id == focused?.id }
                        val next = (index + if (forward) 1 else -1).coerceIn(0, panes.lastIndex)
                        if (next != index) onAct { focusBlock(panes[next].id) }
                    }
                },
                onContentBounds = { bottomRow, cellHeight, unscaledCellHeight ->
                    contentBottomRow = bottomRow
                    cellHeightPx = cellHeight
                    unscaledCellHeightPx = unscaledCellHeight
                },
                onScrolledBack = { scrolledBack = it },
                onAlternateScreen = { alternateScreen = it },
                bottomOccludedPx = altScreenOcclusionPx,
                visualTranslationY = { paneTranslationY[0] },
                rttMs = rttMs,
                onProbeEcho = { onResult ->
                    if (view != null && shown != null) {
                        onAct { terminalEchoEnabled(view.sessionId, shown)?.let(onResult) }
                    }
                },
                echoProbeTrigger = echoProbeTrigger,
                terminalBackdrop = terminalBackdrop,
                onError = { onAct { note(it.toProblem()) } },
                epoch = epoch,
                sessionId = sessionId.orEmpty(),
                modifier = Modifier.fillMaxSize()
                    // GPU-translated rather than laid out per frame: keeps AndroidView out
                    // of per-frame relayout and avoids recomposing TermScreen during IME motion.
                    .graphicsLayer {
                        val offsetY = terminalOffsetY()
                        paneTranslationY[0] = offsetY
                        translationY = offsetY
                    }
                    .padding(horizontal = 3.dp, vertical = 2.dp)
                    .onSizeChanged { panePx = it.height },
            )
        }

        // Layer 2: Kyant0 Liquid Glass chrome + banners floating above live TerminalPane via
        // TerminalBackdrop (replays TerminalView's cached RenderNode for real refraction/dispersion
        // without freezing cursor blink). Scoped to the terminal paper's polarity so cross-polarity
        // combinations (e.g. Light app + Dracula terminal) stay crisp without altering sidebars or modals.
        RexSurfaceAppearance(dark = termDark) {
            CompositionLocalProvider(LocalGlassBackdrop provides terminalBackdrop) {
            SessionTopBar(
                state = state,
                view = view,
                tab = tab,
                status = status,
                onBack = onBack,
                sidebarCollapsed = sidebarCollapsed,
                onToggleSidebar = onToggleSidebar,
                onNavigate = {
                    if (view != null) {
                        dismissTerminalKeyboard()
                        sheet = Sheet.Navigator
                    }
                },
                onMore = {
                    dismissTerminalKeyboard()
                    sheet = Sheet.Actions
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(top = topBarHeight)
                    .onSizeChanged { bannerHeightPx = it.height },
            ) {
                TermBanner(state, onRetry = onRetry, onDismiss = onDismissNotice)
            }
            OtherHolderNotice(
                visible = state.phase == Phase.Live && !state.owning,
                onClick = { onAct { takeOver() } },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = overlayTopInset),
            )
            PaneLayoutHint(
                placements = tab?.placements.orEmpty(),
                shown = shown,
                visible = paneHint,
                onSelect = { blockId -> if (blockId != shown) onAct { focusBlock(blockId) } },
                modifier = Modifier.align(Alignment.TopEnd).padding(top = overlayTopInset),
            )
            // The bottom of the screen, on its own: the pane's size is measured above against the
            // resting dock, so the keyboard and transient bars can lift or expand this stack without
            // re-measuring the terminal or the dock on every IME frame.
            val composeTarget =
                if (view != null && tab != null) tabTitle(view, tab, state).text else stringResource(R.string.app_name)
            val keyBarContent: @Composable (Boolean) -> Unit = { keyBarImeUp ->
                // The dock is one hand's reach wide, whatever the window is: a tablet or a desk
                // window keeps the keys together in the middle instead of spreading them across
                // the bottom edge.
                ReachableWidth {
                    KeyBar(
                        mods = mods,
                        busy = status?.state == "working" || status?.state == "blocked",
                        imeUp = keyBarImeUp,
                        composeOpen = composeOpen,
                        onCommandPalette = { sheet = Sheet.CommandPalette },
                        onComposeToggle = { toggleCompose() },
                        onMod = {
                            keyboard?.finishInput()
                            mods = mods.tap(it, SystemClock.uptimeMillis())
                        },
                        onKey = { key, own -> press(key, own) },
                        onText = ::sendCustomText,
                        items = keyBarItems,
                        onNewLine = { press(KeyPress("enter", 0), "shift") },
                        onPaste = { pasteClipboard() },
                        onAttach = { filePicker.launch("*/*") },
                        attachReady = upload?.running != true,
                        onKeyboard = { toggleKeyboard() },
                    )
                }
            }
            AnimatedVisibility(
                visible = scrolledBack && termSession != null,
                enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
                    initialScale = 0.90f,
                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
                ),
                exit = fadeOut(tween(150, easing = SheetEaseOut)) + scaleOut(
                    targetScale = 0.92f,
                    animationSpec = tween(150, easing = SheetEaseOut),
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(navigationBars.only(WindowInsetsSides.Bottom))
                    .offset {
                        IntOffset(
                            0,
                            -dockImeLiftPx(
                                imePx = imeInsets.getBottom(this),
                                navBarPx = navigationBars.getBottom(this),
                            ) - liveDockPx,
                        )
                    }
                    .padding(end = 16.dp, bottom = 10.dp),
            ) {
                RoundButton(
                    icon = R.drawable.ic_arrow_down,
                    spoken = stringResource(R.string.command_scroll_bottom),
                    onClick = { termSession?.scrollToBottom() },
                    floating = true,
                    size = 44.dp,
                )
            }
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(navigationBars.only(WindowInsetsSides.Bottom))
                    .offset {
                        IntOffset(
                            0,
                            -dockImeLiftPx(
                                imePx = imeInsets.getBottom(this),
                                navBarPx = navigationBars.getBottom(this),
                            ),
                        )
                    },
            ) {
                TerminalBottomDock(
                    composeOpen = composeOpen,
                    composeTarget = composeTarget,
                    composeDraft = composeDraft,
                    composeFocusRequester = composeFocus,
                    onComposeDraftChange = { composeDraft = it },
                    onComposeSend = { sendComposed(composeDraft) },
                    quickCommands = quickCommands,
                    onQuickCommand = { runQuickCommand(it, fromCompose = true) },
                    tab = tab,
                    focused = focused,
                    panesCount = panes.size,
                    state = state,
                    dock = dock,
                    keyBarWithKeyboard = keyBarWithKeyboard,
                    upload = upload,
                    onAttach = { filePicker.launch("*/*") },
                    onCancelUpload = onCancelUpload,
                    onDismissUpload = onDismissUpload,
                    onRetryUpload = onRetryUpload,
                    onSelectPane = { block -> if (block.id != shown) onAct { focusBlock(block.id) } },
                    onPaneActions = { block ->
                        dismissTerminalKeyboard()
                        sheet = Sheet.PaneActions(block.id)
                    },
                    onSplit = { onAct { split(vertical = false) } },
                    onKeyboard = { toggleKeyboard() },
                    onDockHeightChanged = { liveDockPx = it },
                    keyBarContent = keyBarContent,
                )
            }
            }
        }
    }

    val tabActionWindow = (sheet as? Sheet.TabActions)?.let { open ->
        if (view != null) view.windows.firstOrNull { it.id == open.windowId } else null
    }
    val paneActionBlock = (sheet as? Sheet.PaneActions)?.let { open ->
        if (tab != null) tab.blocks.firstOrNull { it.id == open.blockId } else null
    }
    val modalSheet = when (val open = sheet) {
        null -> null
        Sheet.Navigator -> if (view != null) open else null
        Sheet.Settings -> if (settingsSheet != null) open else null
        Sheet.QuickCommands -> if (quickCommandsSheet != null) open else null
        is Sheet.TabActions -> if (tabActionWindow != null) open else null
        is Sheet.PaneActions -> if (paneActionBlock != null) open else null
        else -> open
    }
    val hasModal =
        modalSheet != null || link != null || rename != null || confirm != null || pendingServerAction != null
    if (hasModal) {
        val modalImeAware = rename != null ||
                pendingServerAction != null ||
                modalSheet == Sheet.CommandPalette ||
                modalSheet == Sheet.Settings ||
                modalSheet == Sheet.QuickCommands
        val modalBlurRadius = if (
            modalSheet == Sheet.Navigator &&
            link == null &&
            rename == null &&
            confirm == null &&
            pendingServerAction == null
        ) {
            28.dp
        } else {
            32.dp
        }
        val modalSystemBarsDark = if (modalSheet == Sheet.Navigator) {
            Colors.appIsDark
        } else {
            LocalWindowSystemBarsDark.current
        }
        RexModalWindow(
            onDismissRequest = {
                when {
                    pendingServerAction != null -> pendingServerAction = null
                    confirm != null -> confirm = null
                    rename != null -> rename = null
                    link != null -> link = null
                    sheet != null -> sheet = null
                }
            },
            blurRadius = modalBlurRadius,
            imeAware = modalImeAware,
            systemBarsDark = modalSystemBarsDark,
        ) {
            when (modalSheet) {
                null -> Unit
                Sheet.Sessions -> SessionSheet(
                    state = state,
                    onDismiss = { sheet = null },
                    onOpen = { id -> if (id != state.activeSessionId) onOpenSession(id) },
                    onCreate = { onAct { createShell(null) } },
                )

                Sheet.Actions -> ActionSheet(onDismiss = { sheet = null }) {
                    // Rex for iOS's menu: the pane's actions, the tab's, Settings, the session's - four cards
                    // in that order, no caption over any of them. One row per action a phone cannot reach
                    // elsewhere; what the key bar already carries is not repeated while it is on screen.
                    Group {
                        SheetItem(stringResource(R.string.menu_split_right), icon = R.drawable.ic_split_right) {
                            onAct {
                                split(
                                    vertical = false
                                )
                            }
                        }
                        SheetItem(stringResource(R.string.menu_split_below), icon = R.drawable.ic_split_below) {
                            onAct {
                                split(
                                    vertical = true
                                )
                            }
                        }
                        if (focused != null) {
                            SheetItem(stringResource(R.string.menu_rename_pane), icon = R.drawable.ic_edit) {
                                rename = Rename(Level.Pane, focused.id, focused.label)
                            }
                        }
                        if (focused != null && panes.size > 1) {
                            SheetItem(
                                stringResource(R.string.menu_close_pane),
                                Colors.danger,
                                icon = R.drawable.ic_close
                            ) {
                                confirm =
                                    Confirm(
                                        Level.Pane,
                                        focused.id,
                                        paneTitle(focused, status, state.programs[focused.id])
                                    )
                            }
                        }
                    }
                    if (view != null && tab != null) {
                        val activeTabTitle = tabTitle(view, tab, state).text
                        Group {
                            SheetItem(
                                stringResource(R.string.menu_new_tab),
                                icon = R.drawable.ic_add
                            ) { onAct { newWindow() } }
                            SheetItem(stringResource(R.string.menu_rename_tab), icon = R.drawable.ic_edit) {
                                rename = Rename(Level.Tab, tab.id, tab.label)
                            }
                            SheetItem(
                                stringResource(R.string.menu_close_tab),
                                Colors.danger,
                                icon = R.drawable.ic_close
                            ) {
                                confirm = Confirm(Level.Tab, tab.id, activeTabTitle)
                            }
                        }
                    }
                    if (settingsSheet != null) {
                        Group {
                            SheetItem(stringResource(R.string.settings), icon = R.drawable.ic_settings) {
                                sheet = Sheet.Settings
                            }
                        }
                    }
                    if (view != null) {
                        Group {
                            SheetItem(stringResource(R.string.menu_rename_session), icon = R.drawable.ic_edit) {
                                rename = Rename(Level.Session, view.sessionId, view.label)
                            }
                            SheetItem(
                                stringResource(R.string.menu_kill_session),
                                Colors.danger,
                                icon = R.drawable.ic_delete
                            ) {
                                confirm = Confirm(Level.Session, view.sessionId, view.label)
                            }
                        }
                    }
                    if (quickCommandsSheet != null) {
                        Group {
                            SheetItem(stringResource(R.string.quick_commands_title), icon = R.drawable.ic_bolt) {
                                sheet = Sheet.QuickCommands
                            }
                        }
                    }
                    // The bar's keys are the only way to these while it is there; a hardware keyboard
                    // or a customized bar that hides Paste/Attach surfaces them here instead.
                    val showPaletteAction = !dock
                    val showPasteAction = !dock || !keyBarItems.hasBuiltin(BuiltinKey.Paste)
                    val showAttachAction =
                        (!dock || !keyBarItems.hasBuiltin(BuiltinKey.Attach)) && upload?.running != true
                    if (showPaletteAction || showPasteAction || showAttachAction) {
                        Group {
                            if (showPaletteAction) {
                                SheetItem(stringResource(R.string.command_palette), icon = R.drawable.ic_bolt) {
                                    sheet = Sheet.CommandPalette
                                }
                            }
                            if (showPasteAction) {
                                SheetItem(
                                    stringResource(R.string.key_paste),
                                    icon = R.drawable.ic_paste
                                ) { pasteClipboard() }
                            }
                            if (showAttachAction) {
                                SheetItem(
                                    stringResource(R.string.upload_attach),
                                    icon = R.drawable.ic_attach_file
                                ) { filePicker.launch("*/*") }
                            }
                        }
                    }
                }

                Sheet.CommandPalette -> {
                    val quickGroup = stringResource(R.string.quick_commands_title)
                    val navGroup = stringResource(R.string.command_group_navigation)
                    val tabsGroup = stringResource(R.string.command_group_tabs)
                    val panesGroup = stringResource(R.string.command_group_panes)
                    val termGroup = stringResource(R.string.command_group_terminal)
                    val sessionGroup = stringResource(R.string.level_session)
                    val tabTitles = view?.windows?.associate { it.id to tabTitle(view, it, state).text }.orEmpty()
                    val commands = buildList {
                        quickCommands.forEach { cmd ->
                            add(
                                PaletteCommand(
                                    group = quickGroup,
                                    label = cmd.label,
                                    subtitle = cmd.command.replace('\n', ' ').takeIf { it != cmd.label },
                                    icon = R.drawable.ic_bolt,
                                    keywords = "snippet quick ${cmd.label} ${cmd.command}",
                                    onRun = { runQuickCommand(cmd) },
                                ),
                            )
                        }
                        if (quickCommandsSheet != null) {
                            add(
                                PaletteCommand(
                                    group = quickGroup,
                                    label = stringResource(R.string.quick_commands_manage),
                                    icon = R.drawable.ic_edit,
                                    keywords = "snippet quick commands manage edit add",
                                    onRun = { sheet = Sheet.QuickCommands },
                                ),
                            )
                        }
                        if (onToggleSidebar != null) {
                            add(
                                PaletteCommand(
                                    navGroup,
                                    stringResource(if (sidebarCollapsed) R.string.action_show_sidebar else R.string.action_hide_sidebar),
                                    icon = if (sidebarCollapsed) R.drawable.ic_sidebar_open else R.drawable.ic_sidebar_close,
                                    keywords = "sidebar panel fullscreen expand collapse",
                                    onRun = onToggleSidebar,
                                ),
                            )
                        }
                        if (view != null) {
                            add(
                                PaletteCommand(
                                    navGroup,
                                    stringResource(R.string.command_tabs_overview),
                                    icon = R.drawable.ic_sessions,
                                    keywords = "tabs grid switcher"
                                ) { sheet = Sheet.Navigator })
                        }
                        add(
                            PaletteCommand(
                                navGroup,
                                stringResource(R.string.command_switch_session),
                                icon = R.drawable.ic_swap,
                                keywords = "sessions go to"
                            ) { sheet = Sheet.Sessions })
                        add(
                            PaletteCommand(
                                navGroup,
                                stringResource(R.string.session_new),
                                icon = R.drawable.ic_add,
                                keywords = "new session shell"
                            ) { onAct { createShell(null) } })
                        state.sessions.filter { it.id != state.activeSessionId }.forEach { s ->
                            add(
                                PaletteCommand(
                                    navGroup,
                                    s.label,
                                    detail = stringResource(R.string.level_session),
                                    icon = R.drawable.ic_sessions,
                                    keywords = "session ${s.label}"
                                ) { onOpenSession(s.id) })
                        }
                        if (view != null) {
                            add(
                                PaletteCommand(
                                    tabsGroup,
                                    stringResource(R.string.menu_new_tab),
                                    icon = R.drawable.ic_add,
                                    keywords = "new tab window"
                                ) { onAct { newWindow() } })
                            if (view.windows.size > 1 && tab != null) {
                                val idx = view.windows.indexOfFirst { it.id == tab.id }
                                if (idx > 0) {
                                    add(
                                        PaletteCommand(
                                            tabsGroup,
                                            stringResource(R.string.command_prev_tab),
                                            icon = R.drawable.ic_arrow_left,
                                            keywords = "previous tab left"
                                        ) { onAct { focusWindow(view.windows[idx - 1].id) } })
                                }
                                if (idx in 0 until view.windows.lastIndex) {
                                    add(
                                        PaletteCommand(
                                            tabsGroup,
                                            stringResource(R.string.command_next_tab),
                                            icon = R.drawable.ic_arrow_right,
                                            keywords = "next tab right"
                                        ) { onAct { focusWindow(view.windows[idx + 1].id) } })
                                }
                                view.windows.filter { it.id != tab.id }.forEach { w ->
                                    val title = tabTitles[w.id].orEmpty()
                                    add(
                                        PaletteCommand(
                                            tabsGroup,
                                            title,
                                            detail = stringResource(R.string.level_tab),
                                            icon = R.drawable.ic_chevron_right,
                                            keywords = "tab $title"
                                        ) { onAct { focusWindow(w.id) } })
                                }
                            }
                            if (tab != null) {
                                val activeTabTitle = tabTitles[tab.id].orEmpty()
                                add(
                                    PaletteCommand(
                                        tabsGroup,
                                        stringResource(R.string.menu_rename_tab),
                                        icon = R.drawable.ic_edit,
                                        keywords = "rename tab"
                                    ) { rename = Rename(Level.Tab, tab.id, tab.label) })
                                add(
                                    PaletteCommand(
                                        tabsGroup,
                                        stringResource(R.string.menu_close_tab),
                                        icon = R.drawable.ic_close,
                                        danger = true,
                                        keywords = "close tab"
                                    ) { confirm = Confirm(Level.Tab, tab.id, activeTabTitle) })
                            }
                        }
                        add(
                            PaletteCommand(
                                panesGroup,
                                stringResource(R.string.menu_split_right),
                                icon = R.drawable.ic_split_right,
                                keywords = "split pane right horizontal"
                            ) { onAct { split(vertical = false) } })
                        add(
                            PaletteCommand(
                                panesGroup,
                                stringResource(R.string.menu_split_below),
                                icon = R.drawable.ic_split_below,
                                keywords = "split pane below vertical"
                            ) { onAct { split(vertical = true) } })
                        if (focused != null) {
                            add(
                                PaletteCommand(
                                    panesGroup,
                                    stringResource(R.string.menu_rename_pane),
                                    icon = R.drawable.ic_edit,
                                    keywords = "rename pane"
                                ) { rename = Rename(Level.Pane, focused.id, focused.label) })
                        }
                        if (focused != null && panes.size > 1) {
                            add(
                                PaletteCommand(
                                    panesGroup,
                                    stringResource(R.string.menu_close_pane),
                                    icon = R.drawable.ic_close,
                                    danger = true,
                                    keywords = "close pane"
                                ) {
                                    confirm =
                                        Confirm(
                                            Level.Pane,
                                            focused.id,
                                            paneTitle(focused, status, state.programs[focused.id])
                                        )
                                })
                        }
                        add(
                            PaletteCommand(
                                termGroup,
                                stringResource(R.string.compose_toggle),
                                icon = R.drawable.ic_compose,
                                keywords = "compose message input"
                            ) { toggleCompose() })
                        add(
                            PaletteCommand(
                                termGroup,
                                stringResource(R.string.key_paste),
                                icon = R.drawable.ic_paste,
                                keywords = "paste clipboard"
                            ) { pasteClipboard() })
                        if (upload?.running != true) {
                            add(
                                PaletteCommand(
                                    termGroup,
                                    stringResource(R.string.upload_attach),
                                    icon = R.drawable.ic_attach_file,
                                    keywords = "attach upload file image"
                                ) { filePicker.launch("*/*") })
                        }
                        add(
                            PaletteCommand(
                                termGroup,
                                stringResource(R.string.command_scroll_top),
                                icon = R.drawable.ic_arrow_up,
                                keywords = "scroll top"
                            ) { termSession?.scroll(-100_000) })
                        add(
                            PaletteCommand(
                                termGroup,
                                stringResource(R.string.command_scroll_bottom),
                                icon = R.drawable.ic_arrow_down,
                                keywords = "scroll bottom"
                            ) { termSession?.scrollToBottom() })
                        if (state.phase == Phase.Live) {
                            add(
                                PaletteCommand(
                                    termGroup,
                                    stringResource(if (state.owning) R.string.action_release else R.string.action_take_over),
                                    icon = R.drawable.ic_host,
                                    keywords = "take over release holder"
                                ) {
                                    if (state.owning) onAct { releasePane() } else onAct { takeOver() }
                                })
                        }
                        if (view != null) {
                            add(
                                PaletteCommand(
                                    sessionGroup,
                                    stringResource(R.string.menu_rename_session),
                                    icon = R.drawable.ic_edit,
                                    keywords = "rename session"
                                ) { rename = Rename(Level.Session, view.sessionId, view.label) })
                            add(
                                PaletteCommand(
                                    sessionGroup,
                                    stringResource(R.string.menu_kill_session),
                                    icon = R.drawable.ic_delete,
                                    danger = true,
                                    keywords = "close end kill session"
                                ) { confirm = Confirm(Level.Session, view.sessionId, view.label) })
                        }
                        if (settingsSheet != null) {
                            add(
                                PaletteCommand(
                                    termGroup,
                                    stringResource(R.string.settings),
                                    icon = R.drawable.ic_settings,
                                    keywords = "settings preferences theme font keyboard"
                                ) { sheet = Sheet.Settings })
                        }
                        state.serverActions.forEach { action ->
                            add(
                                PaletteCommand(
                                    group = action.category,
                                    label = action.title,
                                    subtitle = action.description,
                                    icon = if (action.kind == ServerActionKind.Block) R.drawable.ic_command else R.drawable.ic_bolt,
                                    keywords = "${action.name} ${action.keywords}",
                                ) {
                                    if (action.requiredArgs.isEmpty()) {
                                        onAct { runServerAction(action) }
                                    } else {
                                        pendingServerAction = action
                                    }
                                },
                            )
                        }
                    }
                    CommandPaletteSheet(
                        commands = commands,
                        onDismiss = { sheet = null },
                    )
                }

                Sheet.Settings -> settingsSheet?.invoke { sheet = null }

                Sheet.QuickCommands -> quickCommandsSheet?.invoke { sheet = null }

                Sheet.Navigator -> if (view != null) {
                    SessionGridSheet(
                        state = state,
                        view = view,
                        hostLabel = hostLabel ?: state.endpointLabel,
                        hostIcon = hostIcon,
                        onDismiss = { sheet = null },
                        onSelectTab = { windowId ->
                            sheet = null
                            if (windowId != view.activeWindowId) onAct { focusWindow(windowId) }
                        },
                        onTabActions = { windowId -> sheet = Sheet.TabActions(windowId) },
                        onNewTab = {
                            sheet = null
                            onAct { newWindow() }
                        },
                        onOpenSession = { id ->
                            if (id != state.activeSessionId) onOpenSession(id)
                        },
                        onOpenSessionsList = { sheet = Sheet.Sessions },
                        onOpenActions = { sheet = Sheet.Actions },
                    )
                }

                is Sheet.TabActions -> {
                    // The tab may close on the desktop while its sheet is open; then the sheet goes too.
                    if (view != null && tabActionWindow != null) {
                        val title = tabTitle(view, tabActionWindow, state).text
                        ActionSheet(onDismiss = { sheet = null }, title = title) {
                            Group {
                                SheetItem(stringResource(R.string.menu_rename_tab), icon = R.drawable.ic_edit) {
                                    rename = Rename(Level.Tab, tabActionWindow.id, tabActionWindow.label)
                                }
                                SheetItem(
                                    stringResource(R.string.menu_close_tab),
                                    Colors.danger,
                                    icon = R.drawable.ic_close
                                ) { confirm = Confirm(Level.Tab, tabActionWindow.id, title) }
                            }
                        }
                    }
                }

                is Sheet.PaneActions -> {
                    if (tab != null && paneActionBlock != null) {
                        val number = tab.blocks.indexOf(paneActionBlock) + 1
                        ActionSheet(
                            onDismiss = { sheet = null },
                            title = "$number  ${
                                paneTitle(
                                    paneActionBlock,
                                    state.blockStatus[paneActionBlock.id],
                                    state.programs[paneActionBlock.id]
                                )
                            }"
                        ) {
                            Group {
                                SheetItem(stringResource(R.string.menu_rename_pane), icon = R.drawable.ic_edit) {
                                    rename = Rename(Level.Pane, paneActionBlock.id, paneActionBlock.label)
                                }
                                SheetItem(
                                    stringResource(R.string.menu_close_pane),
                                    Colors.danger,
                                    icon = R.drawable.ic_close
                                ) { confirm = Confirm(Level.Pane, paneActionBlock.id, paneActionBlock.label) }
                            }
                        }
                    }
                }
            }

            link?.let { pressed ->
                val leafOpen = state.serverActions.firstOrNull { it.name == "leaf_open" }
                val leafTarget = when (pressed) {
                    is TerminalLink.Web -> pressed.url
                    is TerminalLink.File -> TerminalLinks.resolvePath(pressed.path, state.pwd)
                }
                LinkSheet(
                    link = pressed,
                    onDismiss = { link = null },
                    onOpen = { openLink(context, pressed.text) },
                    onCopy = {
                        clipboardSet(context, pressed.text)
                        toast(context, R.string.toast_copied)
                    },
                    onShare = { shareText(context, pressed.text) },
                    onOpenInLeaf = leafOpen?.let { action ->
                        { onAct { runServerAction(action, mapOf("target" to leafTarget)) } }
                    },
                )
            }

            rename?.let { target ->
                var text by remember(target) { mutableStateOf(target.current) }
                val trimmed = text.trim()
                val canSave = trimmed != target.current && (target.kind != Level.Session || trimmed.isNotEmpty())
                val submit = {
                    if (canSave) {
                        rename = null
                        onAct {
                            when (target.kind) {
                                Level.Tab -> renameWindow(trimmed, target.id)
                                Level.Pane -> renameBlock(trimmed, target.id)
                                Level.Session -> renameSession(trimmed)
                            }
                        }
                    }
                }
                RexAlertDialog(
                    onDismissRequest = { rename = null },
                    imeAware = true,
                    title = {
                        Text(
                            when (target.kind) {
                                Level.Tab -> stringResource(R.string.menu_rename_tab)
                                Level.Pane -> stringResource(R.string.menu_rename_pane)
                                Level.Session -> stringResource(R.string.menu_rename_session)
                            },
                            color = Colors.ink,
                        )
                    },
                    text = {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (target.kind != Level.Session) {
                                Text(
                                    stringResource(R.string.rename_restore_default_hint),
                                    color = Colors.muted,
                                    fontSize = TextStyles.label,
                                    lineHeight = labelLeading,
                                    textAlign = TextAlign.Center,
                                )
                            }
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
                    },
                    confirmButton = {
                        GlassTextButton(enabled = canSave, onClick = submit) {
                            Text(stringResource(R.string.action_save))
                        }
                    },
                    dismissButton = {
                        GlassTextButton(onClick = { rename = null }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                )
            }

            confirm?.let { target ->
                RexAlertDialog(
                    onDismissRequest = { confirm = null },
                    destructive = true,
                    title = {
                        Text(
                            when (target.kind) {
                                Level.Tab -> stringResource(R.string.confirm_close_tab, target.name)
                                Level.Pane -> stringResource(R.string.confirm_close_pane, target.name)
                                Level.Session -> stringResource(R.string.confirm_kill_session, target.name)
                            },
                            color = Colors.ink,
                        )
                    },
                    text = {
                        Text(
                            when (target.kind) {
                                Level.Tab -> stringResource(R.string.confirm_close_tab_body)
                                Level.Pane -> stringResource(R.string.confirm_close_pane_body)
                                Level.Session -> stringResource(R.string.confirm_kill_session_body)
                            },
                            color = Colors.muted,
                        )
                    },
                    confirmButton = {
                        GlassTextButton(onClick = {
                            confirm = null
                            onAct {
                                when (target.kind) {
                                    Level.Tab -> closeWindow(target.id)
                                    Level.Pane -> closeBlock(target.id)
                                    Level.Session -> destroySession()
                                }
                            }
                        }) {
                            Text(stringResource(R.string.action_close))
                        }
                    },
                    dismissButton = {
                        GlassTextButton(onClick = { confirm = null }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                )
            }

            pendingServerAction?.let { action ->
                var values by remember(action.name) {
                    mutableStateOf(action.requiredArgs.associate { it.name to "" })
                }
                val ready = action.requiredArgs.all { !values[it.name].isNullOrBlank() }
                RexAlertDialog(
                    onDismissRequest = { pendingServerAction = null },
                    imeAware = true,
                    title = { Text(action.title, color = Colors.ink) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            action.requiredArgs.forEachIndexed { index, arg ->
                                Field(
                                    hint = arg.name,
                                    value = values[arg.name].orEmpty(),
                                    autoFocus = index == 0,
                                ) { next ->
                                    values = values + (arg.name to next)
                                }
                                if (!arg.description.isNullOrBlank()) {
                                    Text(
                                        arg.description.orEmpty(),
                                        color = Colors.muted,
                                        fontSize = TextStyles.label,
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {
                        GlassTextButton(
                            enabled = ready,
                            onClick = {
                                pendingServerAction = null
                                val trimmed = values.mapValues { (_, v) -> v.trim() }
                                onAct { runServerAction(action, trimmed) }
                            },
                        ) {
                            Text(stringResource(R.string.action_run))
                        }
                    },
                    dismissButton = {
                        GlassTextButton(onClick = { pendingServerAction = null }) {
                            Text(stringResource(R.string.action_cancel))
                        }
                    },
                )
            }
        }
    }
}

/**
 * The floating top bar of the reference: a round back button, the pane's tile, the tab with the
 * directory it is in, the session under it, and the menu. No bar behind it; the paper is the
 * background. The title block opens the tabs and panes of the session.
 */
@Composable
private fun SessionTopBar(
    state: PocketState,
    view: SessionView?,
    tab: WindowInfo?,
    status: ProgramRecord?,
    onBack: () -> Unit,
    sidebarCollapsed: Boolean,
    /** Non-null in two-pane mode: shows the sidebar expand button while collapsed, nothing while expanded. */
    onToggleSidebar: (() -> Unit)?,
    onNavigate: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val program = tab?.let { tabProgram(it, state) }
    val path = state.workingDirectory?.displayPath
    val name = tab?.let { namedTabTitle(it, state) }
    val title = if (view == null) {
        state.endpointLabel.ifBlank { stringResource(R.string.app_name) }
    } else {
        name ?: path ?: program
    }
    Row(
        modifier.fillMaxWidth().height(64.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onToggleSidebar == null) {
            RoundButton(
                R.drawable.ic_back,
                stringResource(R.string.action_back),
                onBack,
                floating = true,
                size = 50.dp,
                iconSize = 22.dp,
            )
        } else {
            val buttonSpring = spring<IntSize>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
            val leadGap by animateDpAsState(
                targetValue = if (sidebarCollapsed) 0.dp else 4.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "sidebarLeadGap",
            )
            AnimatedVisibility(
                visible = sidebarCollapsed,
                enter = expandHorizontally(animationSpec = buttonSpring, expandFrom = Alignment.Start) +
                        fadeIn(tween(180, delayMillis = 50)),
                exit = shrinkHorizontally(animationSpec = buttonSpring, shrinkTowards = Alignment.Start) +
                        fadeOut(tween(120)),
            ) {
                SidebarToggleButton(
                    collapsed = true,
                    onClick = onToggleSidebar,
                )
            }
            if (leadGap > 0.dp) Spacer(Modifier.width(leadGap))
        }
        val titleInteraction = remember { MutableInteractionSource() }
        Row(
            Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .height(50.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(50),
                    elevation = 14.dp,
                    touch = if (view != null) GlassTouch.Lift else GlassTouch.None,
                )
                .clickable(
                    interactionSource = titleInteraction,
                    indication = LocalIndication.current,
                    enabled = view != null,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.menu_navigate),
                    onClick = onNavigate,
                )
                .padding(start = 10.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabPaneIcons(tab, state, size = 32.dp, outline = Colors.glassFillSolid)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // Keep the session row in place while the pane's title is loading.
                Row(verticalAlignment = Alignment.Bottom) {
                    SingleLineLabel(
                        title.orEmpty(),
                        color = Colors.ink,
                        fontWeight = FontWeight.SemiBold,
                        keepPathEnd = name == null && path != null,
                    )
                    if (path != null && path != title) {
                        Spacer(Modifier.width(6.dp))
                        SingleLineLabel(
                            path,
                            color = Colors.muted,
                            fontSize = TextStyles.subhead,
                            keepPathEnd = true,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(status?.let { statusTint(it) } ?: phaseTint(state.phase), 6.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        view?.label ?: phaseText(state),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Glyph(R.drawable.ic_expand, Colors.muted, size = 18.dp)
                }
            }
        }
        RoundButton(
            R.drawable.ic_more,
            stringResource(R.string.action_more),
            onMore,
            floating = true,
            size = 50.dp,
            iconSize = 22.dp,
        )
    }
}

/**
 * The pane another client holds, said over the terminal the way desktop Rex says it: the grid is
 * that client's, so this phone draws it scaled, and one tap takes it back at this phone's size.
 * There is no chip while this phone holds the pane - owning it is the ordinary case, and the
 * command palette still has Release for handing it back on purpose.
 *
 * A take in flight leaves [visible] false for a moment; the wait keeps a claim from flashing it.
 */
@Composable
private fun OtherHolderNotice(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            // Only an ownership that stays elsewhere is worth saying: the first claim is not.
            delay(700)
            shown = true
        } else {
            shown = false
        }
    }
    val action = stringResource(R.string.action_take_over)
    AnimatedVisibility(
        visible = visible && shown,
        enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
            initialScale = 0.95f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
        ),
        exit = fadeOut(tween(160, easing = SheetEaseOut)) + scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(160, easing = SheetEaseOut),
        ),
        modifier = modifier.padding(top = 10.dp),
    ) {
        val noticeInteraction = remember { MutableInteractionSource() }
        Row(
            Modifier
                .floating(RoundedCornerShape(Radius.card), touch = GlassTouch.Lift)
                .clickable(
                    interactionSource = noticeInteraction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = action,
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_host, Colors.accent, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    stringResource(R.string.holder_other_title),
                    color = Colors.ink,
                    fontSize = TextStyles.label,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    stringResource(R.string.holder_other_action),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Where the shown pane sits in its tab, for the moment after a switch: the tab's split layout drawn
 * small and to scale in the corner, the pane on screen filled.
 */
@Composable
private fun PaneLayoutHint(
    placements: List<PanePlacement>,
    shown: String?,
    visible: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && placements.size > 1,
        enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
            initialScale = 0.94f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
        ),
        exit = fadeOut(tween(220, easing = SheetEaseOut)) + scaleOut(
            targetScale = 0.95f,
            animationSpec = tween(220, easing = SheetEaseOut),
        ),
        modifier = modifier,
    ) {
        BoxWithConstraints(
            Modifier.padding(12.dp)
                .floating(RoundedCornerShape(Radius.card))
                .padding(8.dp)
                .size(width = 72.dp, height = 48.dp),
        ) {
            val w = maxWidth
            val h = maxHeight
            placements.forEach { pane ->
                val active = pane.blockId == shown
                Box(
                    Modifier
                        .offset(x = w * pane.x + 1.dp, y = h * pane.y + 1.dp)
                        .size(
                            width = (w * pane.width - 2.dp).coerceAtLeast(4.dp),
                            height = (h * pane.height - 2.dp).coerceAtLeast(4.dp),
                        )
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (active) Colors.accent else Colors.line)
                        .clickable(role = Role.Button) { onSelect(pane.blockId) },
                )
            }
        }
    }
}

/**
 * The panes of the shown tab in one floating pill under the pane: tapping switches panes, and a
 * long press opens rename/close actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneBar(
    tab: WindowInfo?,
    focused: BlockInfo?,
    status: Map<String, ProgramRecord>,
    programs: Map<String, String>,
    canSplit: Boolean,
    showKeyboardButton: Boolean = false,
    onSelect: (BlockInfo) -> Unit,
    /** A long press asks what to do with the pane: rename it, or close it. */
    onActions: (BlockInfo) -> Unit,
    onSplit: () -> Unit,
    onKeyboard: () -> Unit = {},
) {
    val blocks = tab?.blocks.orEmpty()
    val scroll = rememberScrollState()
    val selected = stringResource(R.string.state_selected)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f, fill = false).floating(RoundedCornerShape(50), touch = GlassTouch.Ripple)
                .horizontalScroll(scroll)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            blocks.forEach { block ->
                val interactions = remember(block.id) { MutableInteractionSource() }
                val on = block.id == focused?.id
                val record = status[block.id]
                val busy = record?.state == "working" || record?.state == "blocked"
                Box(
                    Modifier.height(44.dp)
                        .combinedClickable(
                            interactionSource = interactions,
                            indication = null,
                            role = Role.Tab,
                            onLongClickLabel = stringResource(R.string.action_more),
                            onLongClick = { onActions(block) },
                        ) { if (!on) onSelect(block) }
                        .semantics { if (on) stateDescription = selected }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val chipShape = RoundedCornerShape(50)
                    Row(
                        Modifier
                            .glassPressScale(interactions, pressedScale = 0.94f)
                            .fillMaxHeight()
                            .clip(chipShape)
                            .then(if (on) Modifier.background(Colors.keyOn) else Modifier)
                            .indication(interactions, LocalIndication.current)
                            .padding(horizontal = if (on) 10.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgramTile(programs[block.id], size = 24.dp, reportedApp = record?.app)
                        if (on) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                paneTitle(block, record, programs[block.id]),
                                color = Colors.accent,
                                fontSize = TextStyles.label,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 96.dp),
                            )
                        }
                        if (busy) {
                            Spacer(Modifier.width(4.dp))
                            Dot(statusTint(record), 6.dp)
                        }
                    }
                }
            }
        }
        if (canSplit) FloatingDockButton(R.drawable.ic_add, stringResource(R.string.menu_split_right), onSplit)
        if (showKeyboardButton) FloatingDockButton(
            R.drawable.ic_keyboard,
            stringResource(R.string.key_keyboard),
            onKeyboard
        )
    }
}

@Composable
private fun FloatingDockButton(icon: Int, spoken: String, onClick: () -> Unit) {
    RoundButton(
        icon,
        spoken,
        onClick,
        floating = true,
        size = 44.dp,
        iconSize = 20.dp,
    )
}

/**
 * One file's way to the desktop: what it is doing, how far it has got, and the one control that
 * makes sense there - stop it while it runs, retry a failure that inserted nothing, dismiss the
 * rest. An unconfirmed finish says so and offers no retry, because Rex may already have the file.
 */
@Composable
private fun UploadPill(
    status: UploadStatus,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val done = status.phase == UploadPhase.Done
    val failed =
        status.phase == UploadPhase.Failed || status.phase == UploadPhase.Uncertain || status.phase == UploadPhase.Unsupported
    val tint = when {
        done -> Colors.ok
        failed -> Colors.danger
        else -> Colors.ink
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
            .floating(RoundedCornerShape(Radius.card)).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                uploadText(status),
                color = tint,
                fontSize = TextStyles.subhead,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (status.phase == UploadPhase.Failed) {
                Text(
                    status.error.orEmpty(),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        when {
            status.phase == UploadPhase.Failed -> {
                if (status.retryable) {
                    GlassTextButton(onClick = onRetry) {
                        Text(
                            stringResource(R.string.action_retry),
                            color = Colors.accent,
                            fontSize = TextStyles.label
                        )
                    }
                }
                GlassTextButton(onClick = onDismiss) {
                    Text(
                        stringResource(R.string.action_dismiss),
                        color = Colors.muted,
                        fontSize = TextStyles.label
                    )
                }
            }

            failed -> GlassTextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_dismiss), color = Colors.muted, fontSize = TextStyles.label)
            }

            done -> Unit
            else -> GlassTextButton(onClick = onCancel) {
                Text(stringResource(R.string.action_cancel), color = Colors.muted, fontSize = TextStyles.label)
            }
        }
    }
}

@Composable
private fun uploadText(status: UploadStatus): String = when (status.phase) {
    UploadPhase.Preparing -> stringResource(R.string.upload_preparing, status.name)
    UploadPhase.Sending -> stringResource(R.string.upload_sending, status.name, (status.progress * 100).roundToInt())
    UploadPhase.Finishing -> stringResource(R.string.upload_finishing, status.name)
    UploadPhase.Done -> stringResource(R.string.upload_done, status.name)
    UploadPhase.Unsupported -> stringResource(R.string.upload_need_update)
    UploadPhase.Uncertain -> stringResource(R.string.upload_uncertain)
    UploadPhase.Failed -> stringResource(R.string.upload_failed, status.name)
    UploadPhase.Canceled -> stringResource(R.string.upload_canceled)
}

/**
 * Floating bottom dock isolated from [TermScreen] composition so IME inset progress only drives
 * local GPU crossfades and split-pane keybar reveal without recomposing the terminal pane.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalBottomDock(
    composeOpen: Boolean,
    composeTarget: String,
    composeDraft: String,
    composeFocusRequester: FocusRequester,
    onComposeDraftChange: (String) -> Unit,
    onComposeSend: () -> Unit,
    quickCommands: List<QuickCommand>,
    onQuickCommand: (QuickCommand) -> Unit,
    tab: WindowInfo?,
    focused: BlockInfo?,
    panesCount: Int,
    state: PocketState,
    dock: Boolean,
    keyBarWithKeyboard: Boolean,
    upload: UploadStatus?,
    onAttach: () -> Unit,
    onCancelUpload: () -> Unit,
    onDismissUpload: () -> Unit,
    onRetryUpload: () -> Unit,
    onSelectPane: (BlockInfo) -> Unit,
    onPaneActions: (BlockInfo) -> Unit,
    onSplit: () -> Unit,
    onKeyboard: () -> Unit,
    onDockHeightChanged: (Int) -> Unit,
    keyBarContent: @Composable (Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val imeSourceInsets = WindowInsets.imeAnimationSource
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val navigationBars = WindowInsets.navigationBars
    val imeVisible = WindowInsets.isImeVisible

    fun currentImeProgress(d: Density): Float = imeTravelProgress(
        imePx = imeInsets.getBottom(d),
        imeSourcePx = imeSourceInsets.getBottom(d),
        imeTargetPx = imeTargetInsets.getBottom(d),
        navBarPx = navigationBars.getBottom(d),
        imeVisible = imeVisible,
    )

    val keyBarPinned = dock && (composeOpen || keyBarWithKeyboard)
    val imeUpForIcon by remember(density, imeInsets, imeSourceInsets, imeTargetInsets, navigationBars, imeVisible) {
        derivedStateOf {
            imeTargetInsets.getBottom(density) > navigationBars.getBottom(density) || currentImeProgress(density) > 0.5f
        }
    }
    val mountResting by remember(density, imeInsets, imeSourceInsets, imeTargetInsets, navigationBars, imeVisible) {
        derivedStateOf { currentImeProgress(density) < 0.45f }
    }
    val mountKeyBar by remember(density, imeInsets, imeSourceInsets, imeTargetInsets, navigationBars, imeVisible) {
        derivedStateOf { currentImeProgress(density) > 0.01f }
    }

    Column(Modifier.onSizeChanged { onDockHeightChanged(it.height) }) {
        if (composeOpen) {
            ReachableWidth {
                ComposeInputBar(
                    targetName = composeTarget,
                    text = composeDraft,
                    onTextChange = onComposeDraftChange,
                    attachReady = upload?.running != true,
                    onAttach = onAttach,
                    onSend = onComposeSend,
                    focusRequester = composeFocusRequester,
                    quickCommands = quickCommands,
                    onQuickCommand = onQuickCommand,
                )
            }
        } else if (panesCount > 1) {
            val paneBarModifier = if (keyBarPinned) {
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
            } else if (!dock) {
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 10.dp)
            } else {
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val bottomPad = (10.dp.roundToPx() * (1f - currentImeProgress(this))).roundToInt()
                        layout(placeable.width, placeable.height + bottomPad) {
                            placeable.placeRelative(0, 0)
                        }
                    }
            }
            Box(paneBarModifier, contentAlignment = Alignment.Center) {
                PaneBar(
                    tab = tab,
                    focused = focused,
                    status = state.blockStatus,
                    programs = state.programs,
                    canSplit = state.phase == Phase.Live,
                    showKeyboardButton = dock && !keyBarPinned && !imeUpForIcon,
                    onSelect = onSelectPane,
                    onActions = onPaneActions,
                    onSplit = onSplit,
                    onKeyboard = onKeyboard,
                )
            }
        }
        upload?.let {
            ReachableWidth {
                UploadPill(
                    status = it,
                    onCancel = onCancelUpload,
                    onDismiss = onDismissUpload,
                    onRetry = onRetryUpload,
                )
            }
        }
        if (!composeOpen && panesCount <= 1) {
            // Single-pane resting controls and KeyBar share one 64 dp slot so toggling the keyboard
            // never collapses to 0 dp or stacks both to 128 dp.
            val restingButtons: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.phase == Phase.Live) FloatingDockButton(
                        R.drawable.ic_add,
                        stringResource(R.string.menu_split_right),
                        onSplit
                    )
                    if (dock) FloatingDockButton(
                        R.drawable.ic_keyboard,
                        stringResource(R.string.key_keyboard),
                        onKeyboard
                    )
                }
            }
            when {
                keyBarPinned -> keyBarContent(imeUpForIcon)
                !dock -> if (state.phase == Phase.Live) restingButtons()
                else -> Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.BottomCenter) {
                    if (mountResting) {
                        Box(
                            Modifier.graphicsLayer {
                                val a = restingControlsAlpha(currentImeProgress(this))
                                alpha = a
                                val s = 0.92f + 0.08f * a
                                scaleX = s
                                scaleY = s
                            },
                        ) { restingButtons() }
                    }
                    if (mountKeyBar) {
                        Box(
                            Modifier.graphicsLayer {
                                val a = keyBarFadeAlpha(currentImeProgress(this))
                                alpha = a
                                val s = 0.96f + 0.04f * a
                                scaleX = s
                                scaleY = s
                            },
                        ) { keyBarContent(imeUpForIcon) }
                    }
                }
            }
        } else if (keyBarPinned) {
            keyBarContent(imeUpForIcon)
        } else if (dock && mountKeyBar) {
            Box(
                Modifier.clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val h = (placeable.height * currentImeProgress(this)).roundToInt()
                        layout(placeable.width, h) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                    .graphicsLayer {
                        alpha = keyBarFadeAlpha(currentImeProgress(this))
                    },
            ) {
                keyBarContent(imeUpForIcon)
            }
        }
    }
}

/**
 * A tab's name, as the desktop's sidebar writes it. A tab someone named keeps its name; one left at
 * Rex's generated "Window" label takes the title its focused pane's program set, such as
 * `π - rexpocket`. Shell titles include the full working directory for display and search.
 */
@Composable
internal fun tabTitle(view: SessionView, window: WindowInfo, state: PocketState): TabTitle {
    val index = view.windows.indexOf(window) + 1
    val fallback = stringResource(R.string.tab_number, index)
    return resolveTabTitle(view, window, state) { fallback }
}

internal fun resolveTabTitle(
    view: SessionView,
    window: WindowInfo,
    state: PocketState,
    numberFallback: (Int) -> String,
): TabTitle {
    namedTabTitle(window, state)?.let { return TabTitle(it) }
    val path = window.focusedBlock()?.id?.let { state.directories[it]?.displayPath }
    if (path != null) {
        val program = tabProgram(window, state)?.let { "$it " }.orEmpty()
        return TabTitle(program + path, fromDirectory = true)
    }
    return TabTitle(numberFallback(view.windows.indexOf(window) + 1))
}

internal data class TabTitle(val text: String, val fromDirectory: Boolean = false)

/** A custom title or program name that identifies the tab on its own. */
private fun namedTabTitle(window: WindowInfo, state: PocketState): String? {
    if (!GENERATED_WINDOW_LABEL.matches(window.label)) return window.label
    val pane = window.focusedBlock()?.id ?: return null
    return state.titles[pane] ?: state.programs[pane]?.takeUnless { programMark(it) == ProgramMark.Shell }
}

/** What a tab's tile shows: the program in its focused pane. */
internal fun tabProgram(window: WindowInfo, state: PocketState): String? =
    window.focusedBlock()?.id?.let { state.programs[it] }

/** A pane left at the default "shell" label is named after the program running in it. */
internal fun paneTitle(block: BlockInfo, status: ProgramRecord?, program: String? = null): String {
    val app = status?.app?.takeIf { it.isNotBlank() } ?: program
    return if (block.label == "shell" && app != null) app else block.label
}

/** What the program in the pane is doing, in the app's words; null when Rex has not said. */
@Composable
internal fun statusWord(status: ProgramRecord): String? = statusWordRes(status)?.let { stringResource(it) }

/** [statusWord] as a resource, for the alerts, which are written outside a screen. */
internal fun statusWordRes(status: ProgramRecord): Int? = when (status.state) {
    "working" -> R.string.state_running
    "blocked" -> when (status.kind) {
        "permission" -> R.string.state_waiting_approval
        "question" -> R.string.state_waiting_answer
        "auth" -> R.string.state_waiting_login
        else -> R.string.state_waiting_you
    }

    "done" -> R.string.state_done
    "error" -> R.string.state_failed
    "idle" -> R.string.state_idle
    else -> null
}

/** Running is green, waiting on a person is amber, failure is red, the rest is quiet grey. */
@Composable
@ReadOnlyComposable
internal fun statusTint(status: ProgramRecord): Color = when {
    status.state == "working" -> Colors.ok
    status.state == "blocked" -> Colors.amber
    status.state == "error" -> Colors.danger
    else -> Colors.muted
}

/** The connection's own state, for when no program has reported one. */
@Composable
@ReadOnlyComposable
internal fun phaseTint(phase: Phase): Color = when (phase) {
    Phase.Live -> Colors.ok
    Phase.Failed -> Colors.danger
    Phase.Connecting, Phase.Reconnecting -> Colors.amber
    else -> Colors.muted
}

/** Reserves room for the last directory in a path before fitting its prefix to the available width. */
@Composable
internal fun SingleLineLabel(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextStyles.body,
    fontWeight: FontWeight? = null,
    keepPathEnd: Boolean = false,
) {
    val slash = if (keepPathEnd) label.trimEnd('/').lastIndexOf('/') else -1
    if (slash <= 0) {
        Text(
            label, modifier, color = color, fontSize = fontSize, fontWeight = fontWeight,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        return
    }
    val endStart = if (label[slash - 1] == ' ') slash - 1 else slash
    Row(
        modifier.clearAndSetSemantics { text = AnnotatedString(label) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label.take(endStart), Modifier.weight(1f, fill = false), color = color, fontSize = fontSize,
            fontWeight = fontWeight, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            label.substring(endStart), color = color, fontSize = fontSize, fontWeight = fontWeight,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** How long a failed action stays on the terminal screen. */
internal const val NOTICE_MS = 4_000L

internal val GENERATED_WINDOW_LABEL = Regex("Window [0-9a-f]{6,}")
