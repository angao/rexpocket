package me.leaver.rexpocket.ui

import android.os.SystemClock
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BuiltinKey
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.KeyModifiers
import me.leaver.rexpocket.core.KeyPress
import me.leaver.rexpocket.core.Mod
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ServerAction
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.SplitDirection
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.core.activeModifiers
import me.leaver.rexpocket.core.hasBuiltin
import me.leaver.rexpocket.core.keyPressFor
import me.leaver.rexpocket.core.toProblem
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.terminal.TerminalFrameCache
import me.leaver.rexpocket.terminal.TerminalLink
import me.leaver.rexpocket.terminal.TerminalLinks
import me.leaver.rexpocket.terminal.TerminalSession
import android.view.WindowInsets as AndroidWindowInsets

// The terminal, built like the reference: a floating top bar that says what this is and who holds
// it, the pane edge to edge on its own paper, and a floating dock under the thumb.

/** Something long-pressed or picked from the menu that needs a rename or a confirmation. */
internal sealed interface Rename {
    val current: String
    val placeholder: String get() = ""

    @get:StringRes val titleRes: Int

    @get:StringRes val closeLabelRes: Int

    @get:DrawableRes val closeIconRes: Int get() = R.drawable.ic_close
    val allowBlank: Boolean get() = true

    data class Session(override val current: String, val sessionId: String? = null) : Rename {
        override val titleRes: Int get() = R.string.menu_rename_session
        override val closeLabelRes: Int get() = R.string.menu_kill_session
        override val closeIconRes: Int get() = R.drawable.ic_delete
        override val allowBlank: Boolean get() = false
    }

    data class Tab(
        val id: String,
        override val current: String,
        override val placeholder: String = "",
        val sessionId: String? = null,
    ) : Rename {
        override val titleRes: Int get() = R.string.menu_rename_tab
        override val closeLabelRes: Int get() = R.string.menu_close_tab
    }

    data class Pane(val id: String, override val current: String, override val placeholder: String = "") : Rename {
        override val titleRes: Int get() = R.string.menu_rename_pane
        override val closeLabelRes: Int get() = R.string.menu_close_pane
    }
}

@Composable
private fun SheetScope.RenameCloseItems(
    rename: Rename,
    onRename: (Rename) -> Unit,
    onClose: () -> Unit,
    allowClose: Boolean = true,
) {
    SheetItem(stringResource(rename.titleRes), icon = R.drawable.ic_edit) { onRename(rename) }
    if (allowClose) {
        SheetItem(
            stringResource(rename.closeLabelRes),
            color = Colors.danger,
            icon = rename.closeIconRes,
            onClick = onClose,
        )
    }
}

/** The modal sheet or dialog open over the terminal (mutually exclusive). */
internal sealed interface Sheet {
    val imeAware: Boolean get() = false

    data object Sessions : Sheet
    data object Actions : Sheet
    data class SessionActions(val sessionId: String) : Sheet
    data object Navigator : Sheet
    data object CommandPalette : Sheet {
        override val imeAware: Boolean get() = true
    }
    data object Settings : Sheet {
        override val imeAware: Boolean get() = true
    }
    data object QuickCommands : Sheet {
        override val imeAware: Boolean get() = true
    }
    data class TabActions(val sessionId: String, val windowId: String) : Sheet
    data class PaneActions(val blockId: String) : Sheet
    data class Link(val link: TerminalLink) : Sheet
    data class RenameTarget(val target: Rename) : Sheet {
        override val imeAware: Boolean get() = true
    }
    data class ConfirmKillSession(val name: String, val sessionId: String? = null) : Sheet
    data class ServerActionPrompt(val action: ServerAction) : Sheet {
        override val imeAware: Boolean get() = true
    }
}

private val Sheet.clearsOnPaneSwitch: Boolean
    get() = this is Sheet.Link || this is Sheet.RenameTarget ||
        this is Sheet.ConfirmKillSession || this is Sheet.ServerActionPrompt

/**
 * Sends a key or a paste that reaches the program through Rex rather than through the pane's own
 * terminal: the pane follows it to the newest output first, as typing does, so whoever had scrolled
 * back sees what it did.
 */
internal inline fun sendFollowed(pane: TerminalSession?, send: () -> Unit) {
    pane?.scrollToBottom()
    send()
}

@Immutable
internal class TerminalActions(
    val onFont: (Float) -> Unit,
    val onBack: () -> Unit,
    val onOpenSession: (String) -> Unit,
    val onOpenTab: (sessionId: String, windowId: String) -> Unit,
    val onNewTab: (sessionId: String) -> Unit,
    val onCloseTab: (sessionId: String, windowId: String) -> Unit,
    val onUndoCloseTab: () -> Unit,
    val onSelectHost: (SavedHost) -> Unit = {},
    val onAddHost: () -> Unit = {},
    val watchPane: (String) -> Flow<TerminalFeed>,
    val onRetry: () -> Unit,
    val onDismissNotice: (Long) -> Unit,
    val onInput: (blockId: String, ByteArray) -> Unit,
    val onPaneSize: (blockId: String, cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) -> Unit,
    val onFocusPane: (blockId: String) -> Unit,
    val onResizeSplit: (
        direction: SplitDirection,
        beforeBlockId: String,
        afterBlockId: String,
        ratio: Float,
    ) -> Unit,
    val onAct: (suspend PocketSession.() -> Unit) -> Unit,
    val onAttach: (android.net.Uri) -> Unit,
    val onCancelUpload: () -> Unit,
    val onDismissUpload: () -> Unit,
    val onRetryUpload: () -> Unit,
    val rttMs: () -> Long,
    val canReadClipboard: () -> Boolean = { false },
)

@Composable
internal fun TermScreen(
    state: PocketState,
    fontSizeSp: Float,
    terminalTypeface: android.graphics.Typeface,
    cjkFallbackTypeface: android.graphics.Typeface?,
    cursorSettings: TerminalCursorSettings,
    quickCommands: List<QuickCommand>,
    quickCommandsSheet: @Composable (onDismiss: () -> Unit) -> Unit,
    actions: TerminalActions,
    upload: StateFlow<UploadStatus?>,
    /** True when the key bar is kept even with a keyboard on the desk. */
    keyBarWithKeyboard: Boolean,
    keyBarItems: List<KeyBarItem>,
    /** True while the side host list is collapsed in two-pane mode so the terminal takes the full width. */
    sidebarCollapsed: Boolean,
    /** Collapses or expands the side host list in two-pane mode; null in single-column layouts (shows Back instead). */
    onToggleSidebar: (() -> Unit)?,
    /** Display label of the host this terminal belongs to, shown in the session grid switcher. */
    hostLabel: String?,
    /** Icon of the host this terminal belongs to, shown in the session grid switcher. */
    hostIcon: HostIcon,
    /** True just after the shown pane changed: draw where the pane sits in its tab for a moment. */
    paneHint: Boolean,
    /** Renders the app settings sheet inside the terminal's shared modal window so transitions never flash. */
    settingsSheet: @Composable (onDismiss: () -> Unit) -> Unit,
    /** Interaction generation for the active pane; passed to [TerminalPane] so views stay mounted across switches. */
    epoch: Long,
    /** True when double-tapping the terminal raises the soft keyboard instead of a single tap. */
    keyboardDoubleTap: Boolean = false,
    /** Host ID of this terminal for filtering any pending undo-able tab close. */
    hostId: String? = null,
    hosts: List<SavedHost> = emptyList(),
    hostStatesFlow: StateFlow<Map<String, PocketState>>? = null,
    pendingTabClose: PendingTabClose? = null,
    /** False when the Home sidebar is already showing the undo pill beside this terminal. */
    showTabClosedUndo: Boolean = true,
    /** Fallback session/pane IDs so a brief reconnect with a null view never disposes TerminalPane. */
    targetSessionId: String? = null,
    targetBlockId: String? = null,
) {
    val onFont = actions.onFont
    val onBack = actions.onBack
    val onOpenSession = actions.onOpenSession
    val onOpenTab = actions.onOpenTab
    val onNewTab = actions.onNewTab
    val onCloseTab = actions.onCloseTab
    val onUndoCloseTab = actions.onUndoCloseTab
    val watchPane = actions.watchPane
    val onRetry = actions.onRetry
    val onDismissNotice = actions.onDismissNotice
    val onInput = actions.onInput
    val onAct = actions.onAct
    val onAttach = actions.onAttach
    val onCancelUpload = actions.onCancelUpload
    val onDismissUpload = actions.onDismissUpload
    val onRetryUpload = actions.onRetryUpload
    val rttMs = actions.rttMs
    val context = LocalContext.current
    val resources = LocalResources.current
    val ime = LocalSoftwareKeyboardController.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onAttach(uri)
    }
    val launchFilePicker: () -> Unit = remember(filePicker) { { filePicker.launch("*/*") } }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val activeKeyBarMods = remember(keyBarItems) { keyBarItems.activeModifiers() }
    var mods by remember(activeKeyBarMods) { mutableStateOf(KeyModifiers()) }
    var termSession by remember { mutableStateOf<TerminalSession?>(null) }
    var composeOpen by remember { mutableStateOf(false) }
    val composeDraft = remember { TextFieldState() }
    // Shared editor behind the terminal area so switching focus between split panes or toggling
    // zoom keeps the soft keyboard attached without closing mid-switch.
    val sharedKeyboard = remember(context) { TerminalImeView(context) }
    val keyboard: TerminalImeView = sharedKeyboard
    SideEffect { keyboard.setKeyModifiers(mods.any) }
    val visibleState = remember(state, hostId, pendingTabClose) {
        filterPendingClosedTab(state, hostId, pendingTabClose)
    }
    val visibleView = visibleState.view
    val visibleTab = visibleView?.activeWindow()
    val visibleFocused = visibleView?.focusedBlock()
    val visiblePanes = visibleTab?.blocks.orEmpty()
    val view = state.view
    val tab = view?.activeWindow()
    val focused = view?.focusedBlock()
    val sessionId = view?.sessionId ?: targetSessionId
    val shown = focused?.id ?: targetBlockId
    val splitLayout = tab?.splitLayout()
    var zoomedPane by remember(epoch, sessionId, tab?.id) { mutableStateOf(false) }
    val showSplitLayout = splitLayout != null && !zoomedPane
    val onToggleZoom: (() -> Unit)? = if (splitLayout != null) {
        { zoomedPane = !zoomedPane }
    } else {
        null
    }
    var draggingRatios by remember(epoch, sessionId, tab?.id) { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var pendingRatios by remember(epoch, sessionId, tab?.id) { mutableStateOf<Map<String, Float>>(emptyMap()) }
    LaunchedEffect(view?.revision) {
        if (pendingRatios.isNotEmpty()) pendingRatios = emptyMap()
    }
    val liveRatios = remember(draggingRatios, pendingRatios) { pendingRatios + draggingRatios }
    var echoProbeTrigger by remember(epoch, sessionId, shown) { mutableIntStateOf(0) }
    var scrolledBack by remember(epoch, sessionId, shown) { mutableStateOf(false) }
    val lastStablePane = remember { MutableRef<Triple<Long, String, String>?>(null) }
    LaunchedEffect(epoch, sessionId, shown) {
        mods = KeyModifiers()
        if (sheet?.clearsOnPaneSwitch == true) sheet = null
        val currentPane = if (sessionId != null && shown != null) Triple(epoch, sessionId, shown) else null
        val previousPane = lastStablePane.value
        if (currentPane != null && previousPane != null && currentPane != previousPane) {
            composeDraft.clearText()
            if (previousPane.first != epoch) {
                composeOpen = false
                sheet = null
            }
        }
        if (currentPane != null) lastStablePane.value = currentPane
    }
    val status = focused?.let { state.blockStatus[it.id] }
    val panes = tab?.blocks.orEmpty()

    /** Puts what the clipboard holds into the program, where a key on the bar or the menu asks for it. */
    fun pasteClipboard() {
        val text = clipboard(context)
        if (text.isNullOrEmpty()) {
            toast(context, R.string.toast_clipboard_empty)
        } else {
            keyboard.finishInput()
            keyboard.pane?.clearEchoPrediction()
            mods = mods.consume()
            sendFollowed(termSession) { onAct { paste(text) } }
        }
    }

    /** Sends a key with the modifiers the key row holds; the ones on for one key are then used up. */
    fun sendKeyPress(key: KeyPress, own: Set<Mod> = emptySet()) {
        val e = mods.event(key, own)
        keyboard.pane?.clearEchoPrediction()
        if (e.code == "enter" || e.mods.contains("ctrl")) echoProbeTrigger++
        sendFollowed(termSession) {
            onAct {
                sendKey(e.code, mods = e.mods, text = e.text, codepoint = e.codepoint, consumedMods = e.consumedMods)
            }
        }
        mods = mods.consume()
    }

    fun press(key: KeyPress, own: Set<Mod> = emptySet()) {
        keyboard.finishInput()
        sendKeyPress(key, own)
    }

    /** Sends a custom key's literal text, applying latched modifiers when it maps to a single key. */
    fun sendCustomText(text: String) {
        if (text.isEmpty()) return
        keyboard.finishInput()
        keyboard.pane?.clearEchoPrediction()
        if (mods.any) {
            val mapped = keyPressFor(text)
            if (mapped != null) {
                sendKeyPress(mapped)
                return
            }
            mods = mods.afterTextCommit(text)
        }
        if (text.contains('\r') || text.contains('\n')) echoProbeTrigger++
        val blockId = shown ?: return
        sendFollowed(termSession) { onInput(blockId, text.toByteArray(Charsets.UTF_8)) }
    }

    /**
     * A character from the phone keyboard while a modifier is on becomes that key with the modifier,
     * so C-r or Alt-b can be typed with the keyboard's letters. True when it was taken here.
     */
    fun typed(bytes: ByteArray, flushFirst: () -> Unit, fromComposing: Boolean = false): Boolean {
        if (!mods.any) return false
        val text = String(bytes, Charsets.UTF_8)
        val key = keyPressFor(text) ?: run {
            // An uncommitted multi-character IME preedit must not disarm Latch.Once prematurely;
            // consume one-shot modifiers only once non-key text actually commits.
            if (!fromComposing) mods = mods.afterTextCommit(text)
            return false
        }
        flushFirst()
        sendKeyPress(key)
        return true
    }

    fun sendComposed() {
        val payload = composeDraft.text.toString().trimEnd('\r', '\n')
        if (payload.isBlank()) return
        composeDraft.clearText()
        keyboard.pane?.clearEchoPrediction()
        mods = mods.consume()
        echoProbeTrigger++
        sendFollowed(termSession) {
            onAct {
                paste(payload)
                sendKey("enter", mods = "", text = "", codepoint = 0, consumedMods = "")
            }
        }
    }

    fun runQuickCommand(cmd: QuickCommand, fromCompose: Boolean = false) {
        if (fromCompose && !cmd.submit) {
            composeDraft.edit { append(cmd.command) }
            return
        }
        if (!fromCompose) keyboard.finishInput()
        keyboard.pane?.clearEchoPrediction()
        mods = mods.consume()
        echoProbeTrigger++
        sendFollowed(termSession) {
            onAct {
                paste(cmd.command)
                if (cmd.submit) sendKey("enter", mods = "", text = "", codepoint = 0, consumedMods = "")
            }
        }
    }

    val hostView = LocalView.current
    val hardwareKeys = rememberHardwareKeyboard()
    val focusManager = LocalFocusManager.current
    val composeFocus = remember { FocusRequester() }

    fun closeCompose() {
        composeOpen = false
        if (hardwareKeys) {
            keyboard.pane?.requestFocus()
        } else if (hostView.isImeVisibleCompat()) {
            keyboard.requestFocus()
        }
    }

    fun toggleCompose() {
        if (composeOpen) {
            closeCompose()
        } else {
            keyboard.finishInput()
            keyboard.clearFocus()
            composeOpen = true
            ime?.show()
        }
    }

    fun dismissTerminalKeyboard() {
        if (composeOpen) {
            focusManager.clearFocus(force = true)
            ime?.hide()
        } else {
            keyboard.hideIme()
        }
    }

    // Typing goes straight to the terminal, or through the optional Compose Input box when toggled.
    fun toggleKeyboard() {
        if (composeOpen) {
            if (hostView.isImeVisibleCompat()) {
                ime?.hide()
            } else {
                composeFocus.requestFocus()
                ime?.show()
            }
            return
        }
        // Whether the keyboard is up, not whether the pane has focus: the IME can be showing while
        // focus sits in its own window, and then the same key must put it away.
        if (keyboard.isImeVisibleCompat()) {
            keyboard.hideIme()
        } else {
            keyboard.showIme()
        }
    }

    // Close compose input first on Back; otherwise leave the terminal.
    BackHandler(onBack = {
        if (composeOpen) closeCompose() else onBack()
    })

    // The keyboard belongs to the pane that is on screen: leaving the terminal drops it, so the
    // session list does not come back with a keyboard over it.
    DisposableEffect(Unit) {
        onDispose {
            keyboard.hideIme()
            keyboard.pane = null
            keyboard.flushInput = null
        }
    }

    // One paper for the whole screen, the terminal's: the top bar and the dock float on it, as they
    // do in the reference, instead of sitting on bands of a second grey.
    //
    // Primary-screen panes keep their resting grid and glide up on the GPU only as far as needed
    // to clear the bottom overlay. Owned alternate-screen TUIs instead send one target-height PTY
    // resize at IME animation start (keeping the view bounds fixed to avoid fit-scaling flashes),
    // so headers and conversation stay pinned while the TUI refits above the keyboard.
    val dock = keyBarShown(hardwareKeys, keyBarWithKeyboard)
    LaunchedEffect(dock) {
        if (!dock && mods.any) mods = KeyModifiers()
    }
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
    val dockVisualHeight = remember { MutableRef<(androidx.compose.ui.unit.Density.() -> Float)?>(null) }

    var panePx by remember { mutableIntStateOf(0) }
    var focusedPaneTopPx by remember(epoch, sessionId, tab?.id, showSplitLayout) { mutableFloatStateOf(0f) }
    val cachedPreview = remember(epoch, sessionId, shown) { shown?.let(TerminalFrameCache::get) }
    var contentBottomRow by remember(epoch, sessionId, shown) { mutableStateOf(cachedPreview?.contentBottomRow()) }
    var cellHeightPx by remember(epoch, sessionId, shown) { mutableFloatStateOf(0f) }
    var unscaledCellHeightPx by remember(epoch, sessionId, shown) { mutableFloatStateOf(0f) }
    var alternateScreen by remember(epoch, sessionId, shown) { mutableStateOf(cachedPreview?.alternateScreen == true) }

    val altScreenOcclusionPx by remember(
        epoch,
        sessionId,
        shown,
        showSplitLayout,
        restingNavPx,
        restingDockPx,
        imeDockPx,
        density,
        imeTargetInsets,
        state.owning,
    ) {
        derivedStateOf {
            if (showSplitLayout || !alternateScreen || !state.owning) return@derivedStateOf 0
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
        liveDockPx = { liveDockPx },
        paneHeightPx = panePx,
        contentBottomRow = contentBottomRow,
        cellHeightPx = cellHeightPx,
        alternateScreen = !showSplitLayout && alternateScreen,
        owning = state.owning,
        composeOpen = composeOpen,
        occlusionCellHeightPx = unscaledCellHeightPx,
        contentTopOffsetPx = if (showSplitLayout) focusedPaneTopPx else 0f,
    )

    val terminalTranslationY = remember(
        epoch,
        sessionId,
        shown,
        showSplitLayout,
        density,
        imeInsets,
        imeSourceInsets,
        imeTargetInsets,
        navigationBars,
        restingNavPx,
        restingDockPx,
        imeDockPx,
        state.owning,
        composeOpen,
    ) {
        derivedStateOf { with(density) { terminalOffsetY() } }
    }

    val termBg = Colors.activeTerminalPreset.colors(Colors.appIsDark).background
    val termDark = isDarkSurface(termBg)
    val terminalBackdrop = rememberTerminalBackdrop(termBg)
    SideEffect { terminalBackdrop.observeTransform = { terminalTranslationY.value } }
    LaunchedEffect(density, imeInsets, imeSourceInsets, imeTargetInsets, navigationBars, terminalBackdrop) {
        snapshotFlow {
            if (imeSourceInsets.getBottom(density) == imeTargetInsets.getBottom(density)) {
                dockImeLiftPx(imeInsets.getBottom(density), navigationBars.getBottom(density))
            } else {
                -1
            }
        }
            .distinctUntilChanged()
            .collect { lift -> if (lift >= 0) terminalBackdrop.notifyGridUpdated() }
    }
    val topBarHeight = 64.dp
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
        val currentPanes by rememberUpdatedState(panes)
        val currentFocusedId by rememberUpdatedState(focused?.id)
        val currentDismissKeyboard by rememberUpdatedState(::dismissTerminalKeyboard)
        val currentTyped by rememberUpdatedState<
            (
                ByteArray,
                () -> Unit,
                Boolean,
            ) -> Boolean,
            > { bytes, flushFirst, fromComposing ->
            typed(bytes, flushFirst, fromComposing)
        }
        val paneOnTyped = remember {
            { bytes: ByteArray, flushFirst: () -> Unit, fromComposing: Boolean ->
                currentTyped(bytes, flushFirst, fromComposing)
            }
        }
        val paneOnLink = remember {
            { link: TerminalLink ->
                currentDismissKeyboard()
                sheet = Sheet.Link(link)
            }
        }
        val paneOnLinkTap = remember(context) {
            { web: TerminalLink.Web ->
                openLink(context, web.url)
            }
        }
        val paneOnSession = remember { { s: TerminalSession? -> termSession = s } }
        val paneOnSwipe = remember(actions.onFocusPane) {
            { forward: Boolean ->
                val list = currentPanes
                if (list.size > 1) {
                    val index = list.indexOfFirst { it.id == currentFocusedId }
                    val next = (index + if (forward) 1 else -1).coerceIn(0, list.lastIndex)
                    if (next != index) actions.onFocusPane(list[next].id)
                }
            }
        }
        val paneNoSwipe = remember { { _: Boolean -> } }
        val paneOnContentBounds = remember(epoch, sessionId, shown) {
            { bottomRow: Int, cellHeight: Float, unscaledCellHeight: Float ->
                contentBottomRow = bottomRow
                cellHeightPx = cellHeight
                unscaledCellHeightPx = unscaledCellHeight
            }
        }
        val paneOnScrolledBack = remember(epoch, sessionId, shown) { { value: Boolean -> scrolledBack = value } }
        val paneOnAlternateScreen = remember(epoch, sessionId, shown) { { value: Boolean -> alternateScreen = value } }
        val paneVisualTranslationY = remember(terminalTranslationY) { { terminalTranslationY.value } }
        val paneOnError = remember(onAct) { { e: Exception -> onAct { note(e.toProblem()) } } }
        // Defer remote PTY resize RPCs while the user is actively dragging a split divider so the
        // remote shell/TUI does not thrash redraws mid-drag; flush the final size once on release.
        val isDraggingSplit = draggingRatios.isNotEmpty()
        val currentDraggingSplit by rememberUpdatedState(isDraggingSplit)
        val bufferedPaneSizes = remember(epoch, sessionId, tab?.id) { HashMap<String, IntArray>() }
        LaunchedEffect(isDraggingSplit, actions.onPaneSize) {
            if (!isDraggingSplit && bufferedPaneSizes.isNotEmpty()) {
                val snapshot = bufferedPaneSizes.entries.toList()
                bufferedPaneSizes.clear()
                for ((blockId, dims) in snapshot) {
                    actions.onPaneSize(blockId, dims[0], dims[1], dims[2], dims[3])
                }
            }
        }
        val paneOnRatioPreview = remember {
            { splitId: String, ratio: Float ->
                draggingRatios = draggingRatios + (splitId to ratio)
            }
        }
        val paneOnRatioCancel = remember {
            { splitId: String ->
                draggingRatios = draggingRatios - splitId
            }
        }
        val paneOnResizeSplit = remember(actions.onResizeSplit) {
            { splitId: String, direction: SplitDirection, beforeId: String, afterId: String, ratio: Float ->
                pendingRatios = pendingRatios + (splitId to ratio)
                draggingRatios = draggingRatios - splitId
                actions.onResizeSplit(direction, beforeId, afterId, ratio)
            }
        }

        val renderPane: @Composable (
            blockId: String,
            isFocused: Boolean,
            swipeEnabled: Boolean,
            modifier: Modifier,
        ) -> Unit = { blockId, isFocused, swipeEnabled, paneModifier ->
            val preview = remember(epoch, sessionId, blockId) {
                blockId.takeIf { it.isNotEmpty() }?.let(TerminalFrameCache::get)
            }
            val blockOnInput = remember(onInput, blockId) {
                { bytes: ByteArray -> if (blockId.isNotEmpty()) onInput(blockId, bytes) }
            }
            val blockOnResize = remember(actions.onPaneSize, bufferedPaneSizes, blockId) {
                { cols: Int, rows: Int, cw: Int, ch: Int ->
                    if (blockId.isNotEmpty()) {
                        if (currentDraggingSplit) {
                            bufferedPaneSizes[blockId] = intArrayOf(cols, rows, cw, ch)
                        } else {
                            actions.onPaneSize(blockId, cols, rows, cw, ch)
                        }
                    }
                }
            }
            val blockOnProbeEcho = remember(onAct, sessionId, blockId) {
                { onResult: (Boolean) -> Unit ->
                    if (sessionId != null && blockId.isNotEmpty()) {
                        onAct { terminalEchoEnabled(sessionId, blockId)?.let(onResult) }
                    }
                }
            }
            val blockOnFocus = remember(actions.onFocusPane, blockId) {
                { actions.onFocusPane(blockId) }
            }
            TerminalPane(
                blockId = blockId,
                feeds = watchPane,
                fontSizeSp = fontSizeSp,
                terminalTypeface = terminalTypeface,
                cjkFallbackTypeface = cjkFallbackTypeface,
                cursorSettings = cursorSettings,
                onFont = onFont,
                onInput = blockOnInput,
                onTyped = paneOnTyped,
                onLink = paneOnLink,
                onLinkTap = paneOnLinkTap,
                onResize = blockOnResize,
                onSession = paneOnSession,
                onKeyboard = {},
                hardwareKeyboard = hardwareKeys,
                onSwipe = if (swipeEnabled) paneOnSwipe else paneNoSwipe,
                onContentBounds = paneOnContentBounds,
                onScrolledBack = paneOnScrolledBack,
                onAlternateScreen = paneOnAlternateScreen,
                bottomOccludedPx = if (isFocused) altScreenOcclusionPx else 0,
                visualTranslationY = paneVisualTranslationY,
                rttMs = rttMs,
                onProbeEcho = blockOnProbeEcho,
                echoProbeTrigger = if (isFocused) echoProbeTrigger else 0,
                terminalBackdrop = terminalBackdrop,
                focused = isFocused,
                onFocus = if (isFocused) null else blockOnFocus,
                sharedKeyboard = sharedKeyboard,
                canReadClipboard = actions.canReadClipboard,
                keyboardDoubleTap = keyboardDoubleTap,
                previewFrame = preview,
                onError = paneOnError,
                epoch = epoch,
                sessionId = sessionId.orEmpty(),
                modifier = paneModifier,
            )
        }

        // Resting bounds reserve topBarHeight + bottom dock; transient banners float over the pane
        // so appearing/disappearing notices never resize the PTY. GPU translationY glides behind
        // the floating top/bottom glass chrome while clipToBounds() above keeps the status bar clean.
        Box(
            Modifier
                .fillMaxSize()
                .padding(
                    top = topBarHeight,
                    bottom = with(density) { (restingNavPx + restingDockPx).toDp() },
                )
                .onSizeChanged { panePx = it.height },
        ) {
            AndroidView(factory = { sharedKeyboard }, modifier = Modifier.fillMaxSize())
            if (showSplitLayout) {
                SplitTerminalLayout(
                    layout = splitLayout,
                    focusedBlockId = shown,
                    liveRatios = liveRatios,
                    canResize = state.phase == Phase.Live,
                    onRatioPreview = paneOnRatioPreview,
                    onRatioCancel = paneOnRatioCancel,
                    onResizeSplit = paneOnResizeSplit,
                    onFocusedPaneTopChanged = { top -> focusedPaneTopPx = top },
                    paneContent = { blockId, isFocused ->
                        renderPane(
                            blockId,
                            isFocused,
                            false,
                            Modifier.fillMaxSize().padding(horizontal = 3.dp, vertical = 2.dp),
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer { translationY = terminalTranslationY.value },
                )
            } else {
                renderPane(
                    shown.orEmpty(),
                    true,
                    true,
                    Modifier.fillMaxSize()
                        // GPU-translated rather than laid out per frame: keeps AndroidView out
                        // of per-frame relayout and avoids recomposing TermScreen during IME motion.
                        .graphicsLayer { translationY = terminalTranslationY.value }
                        .padding(horizontal = 3.dp, vertical = 2.dp),
                )
            }
        }

        // Layer 2: Kyant0 Liquid Glass chrome + banners floating above live TerminalPane via
        // TerminalBackdrop (replays TerminalView's cached RenderNode for real refraction/dispersion
        // without freezing cursor blink). Scoped to the terminal paper's polarity so cross-polarity
        // combinations (e.g. Light app + Dracula terminal) stay crisp without altering sidebars or modals.
        RexSurfaceAppearance(dark = termDark) {
            CompositionLocalProvider(LocalGlassBackdrop provides terminalBackdrop) {
                SessionTopBar(
                    state = visibleState,
                    onBack = onBack,
                    sidebarCollapsed = sidebarCollapsed,
                    onToggleSidebar = onToggleSidebar,
                    onNavigate = {
                        if (visibleView != null) {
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
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = topBarHeight),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TermBanner(state, onRetry = onRetry, onDismiss = onDismissNotice)
                    OtherHolderNotice(
                        visible = state.phase == Phase.Live && !state.owning,
                        onClick = { onAct { takeOver() } },
                    )
                    TabClosedUndoPill(
                        visible = showTabClosedUndo && pendingTabClose?.canUndo == true,
                        onUndo = onUndoCloseTab,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                PaneLayoutHint(
                    placements = tab?.placements.orEmpty(),
                    shown = shown,
                    visible = paneHint && !showSplitLayout,
                    onSelect = { blockId -> if (blockId != shown) actions.onFocusPane(blockId) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = topBarHeight),
                )
                // The bottom of the screen, on its own: the pane's size is measured above against the
                // resting dock, so the keyboard and transient bars can lift or expand this stack without
                // re-measuring the terminal or the dock on every IME frame.
                val composeTarget =
                    if (view != null &&
                        tab != null
                    ) {
                        tabTitle(view, tab, state).fullText
                    } else {
                        stringResource(R.string.app_name)
                    }
                val keyBarContent: @Composable (Boolean, (() -> Unit)?) -> Unit = { keyBarImeUp, onAttachFile ->
                    // The dock is one hand's reach wide, whatever the window is: a tablet or a desk
                    // window keeps the keys together in the middle instead of spreading them across
                    // the bottom edge.
                    ReachableWidth {
                        KeyBar(
                            mods = mods,
                            busy = status?.isActive == true,
                            imeUp = keyBarImeUp,
                            composeOpen = composeOpen,
                            onCommandPalette = {
                                dismissTerminalKeyboard()
                                sheet = Sheet.CommandPalette
                            },
                            onComposeToggle = { toggleCompose() },
                            onMod = {
                                keyboard.finishInput()
                                mods = mods.tap(it, SystemClock.uptimeMillis())
                            },
                            onKey = { key, own -> press(key, own) },
                            onText = { sendCustomText(it) },
                            items = keyBarItems,
                            onPaste = { pasteClipboard() },
                            onAttach = onAttachFile,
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
                        .graphicsLayer {
                            val visualDockPx = dockVisualHeight.value?.invoke(this) ?: liveDockPx.toFloat()
                            translationY = -(
                                dockImeLiftPx(
                                    imePx = imeInsets.getBottom(this),
                                    navBarPx = navigationBars.getBottom(this),
                                ).toFloat() + visualDockPx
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
                        .graphicsLayer {
                            translationY = -dockImeLiftPx(
                                imePx = imeInsets.getBottom(this),
                                navBarPx = navigationBars.getBottom(this),
                            ).toFloat()
                        },
                ) {
                    TerminalBottomDock(
                        composeOpen = composeOpen,
                        composeTarget = composeTarget,
                        composeDraft = composeDraft,
                        composeFocusRequester = composeFocus,
                        onComposeSend = { sendComposed() },
                        quickCommands = quickCommands,
                        onQuickCommand = { runQuickCommand(it, fromCompose = true) },
                        tab = tab,
                        phase = state.phase,
                        blockStatus = state.blockStatus,
                        programs = state.programs,
                        dock = dock,
                        keyBarWithKeyboard = keyBarWithKeyboard,
                        upload = upload,
                        onAttach = launchFilePicker,
                        onCancelUpload = onCancelUpload,
                        onDismissUpload = onDismissUpload,
                        onRetryUpload = onRetryUpload,
                        onSelectPane = { block -> if (block.id != shown) actions.onFocusPane(block.id) },
                        onPaneActions = { block ->
                            dismissTerminalKeyboard()
                            sheet = Sheet.PaneActions(block.id)
                        },
                        onSplit = { onAct { split(vertical = false) } },
                        onKeyboard = { toggleKeyboard() },
                        onDockHeightChanged = { liveDockPx = it },
                        onDockVisualHeightProvider = { dockVisualHeight.value = it },
                        keyBarContent = keyBarContent,
                        zoomedPane = zoomedPane,
                        onToggleZoom = onToggleZoom,
                    )
                }
            }
        }
    }

    val tabActionView = (sheet as? Sheet.TabActions)?.let { open ->
        visibleState.views[open.sessionId] ?: visibleState.view?.takeIf { it.sessionId == open.sessionId }
    }
    val tabActionWindow = (sheet as? Sheet.TabActions)?.let { open ->
        tabActionView?.windows?.firstOrNull { it.id == open.windowId }
    }
    val paneActionBlock = (sheet as? Sheet.PaneActions)?.let { open ->
        visibleTab?.blocks?.firstOrNull { it.id == open.blockId }
    }
    val modalSheet = when (val open = sheet) {
        null -> null

        Sheet.Navigator -> if (visibleState.view != null) open else null

        is Sheet.SessionActions -> if (
            visibleState.sessions.any { it.id == open.sessionId } || visibleState.views.containsKey(open.sessionId)
        ) {
            open
        } else {
            null
        }

        is Sheet.TabActions -> if (tabActionView != null && tabActionWindow != null) open else null

        is Sheet.PaneActions -> if (paneActionBlock != null) open else null

        else -> open
    }
    LaunchedEffect(sheet, modalSheet) {
        if (sheet != null && modalSheet == null) sheet = null
    }
    if (modalSheet != null) {
        val modalBlurRadius = if (modalSheet == Sheet.Navigator) 28.dp else 32.dp
        val modalSystemBarsDark = if (modalSheet == Sheet.Navigator) {
            Colors.appIsDark
        } else {
            LocalWindowSystemBarsDark.current
        }
        RexModalWindow(
            onDismissRequest = { sheet = null },
            blurRadius = modalBlurRadius,
            imeAware = modalSheet.imeAware,
            systemBarsDark = modalSystemBarsDark,
        ) {
            when (modalSheet) {
                Sheet.Sessions -> SessionSheet(
                    state = visibleState,
                    onDismiss = { sheet = null },
                    onOpen = { id -> if (id != visibleState.activeSessionId) onOpenSession(id) },
                    onCreate = { onAct { createShell() } },
                )

                Sheet.Actions -> {
                    val uploadRunning by upload.collectSelectedAsState { it?.running == true }
                    ActionSheet(onDismiss = { sheet = null }) {
                        // Rex for iOS's menu: the pane's actions, the tab's, Settings, the session's - four cards
                        // in that order, no caption over any of them. One row per action a phone cannot reach
                        // elsewhere; what the key bar already carries is not repeated while it is on screen.
                        Group {
                            SheetItem(stringResource(R.string.menu_split_right), icon = R.drawable.ic_split_right) {
                                onAct { split(vertical = false) }
                            }
                            SheetItem(stringResource(R.string.menu_split_below), icon = R.drawable.ic_split_below) {
                                onAct { split(vertical = true) }
                            }
                            if (visibleTab?.splitLayout() != null) {
                                SheetItem(
                                    stringResource(
                                        if (zoomedPane) R.string.menu_show_split_panes else R.string.menu_focus_pane,
                                    ),
                                    icon = if (zoomedPane) R.drawable.ic_split_right else R.drawable.ic_unfold_more,
                                ) { zoomedPane = !zoomedPane }
                            }
                            if (visibleFocused != null) {
                                RenameCloseItems(
                                    rename = Rename.Pane(
                                        visibleFocused.id,
                                        customPaneLabel(visibleFocused.label),
                                        placeholder = defaultPaneTitle(
                                            visibleState.programs[visibleFocused.id],
                                            visibleState.directories[visibleFocused.id]?.displayPath,
                                        ),
                                    ),
                                    allowClose = visiblePanes.size > 1,
                                    onRename = { sheet = Sheet.RenameTarget(it) },
                                    onClose = { onAct { closeBlock(visibleFocused.id) } },
                                )
                            }
                        }
                        if (visibleView != null && visibleTab != null) {
                            Group {
                                SheetItem(stringResource(R.string.menu_new_tab), icon = R.drawable.ic_add) {
                                    onAct { newWindow() }
                                }
                                val tabPlaceholder = defaultTabTitle(visibleView, visibleTab, visibleState).fullText
                                RenameCloseItems(
                                    rename = Rename.Tab(
                                        visibleTab.id,
                                        customTabLabel(visibleTab.label),
                                        placeholder = tabPlaceholder,
                                    ),
                                    onRename = { sheet = Sheet.RenameTarget(it) },
                                    onClose = { onCloseTab(visibleView.sessionId, visibleTab.id) },
                                )
                            }
                        }
                        Group {
                            SheetItem(stringResource(R.string.settings), icon = R.drawable.ic_settings) {
                                sheet = Sheet.Settings
                            }
                        }
                        if (visibleView != null) {
                            Group {
                                RenameCloseItems(
                                    rename = Rename.Session(visibleView.label),
                                    onRename = { sheet = Sheet.RenameTarget(it) },
                                    onClose = { sheet = Sheet.ConfirmKillSession(visibleView.label) },
                                )
                            }
                        }
                        Group {
                            SheetItem(stringResource(R.string.quick_commands_title), icon = R.drawable.ic_bolt) {
                                sheet = Sheet.QuickCommands
                            }
                        }
                        // The bar's keys are the only way to these while it is there; a hardware keyboard
                        // or a customized bar that hides Paste/Attach surfaces them here instead.
                        val showPaletteAction = !dock
                        val showPasteAction = !dock || !keyBarItems.hasBuiltin(BuiltinKey.Paste)
                        val showAttachAction =
                            (!dock || !keyBarItems.hasBuiltin(BuiltinKey.Attach)) && !uploadRunning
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
                                        icon = R.drawable.ic_paste,
                                    ) { pasteClipboard() }
                                }
                                if (showAttachAction) {
                                    SheetItem(
                                        stringResource(R.string.upload_attach),
                                        icon = R.drawable.ic_attach_file,
                                        onClick = launchFilePicker,
                                    )
                                }
                            }
                        }
                    }
                }

                Sheet.CommandPalette -> {
                    val uploadRunning by upload.collectSelectedAsState { it?.running == true }
                    val visibleView = visibleState.view
                    val tabTitles = visibleView?.windows?.associate {
                        it.id to
                            tabTitle(visibleView, it, visibleState).fullText
                    }.orEmpty()
                    val commands = remember(
                        context,
                        resources,
                        ime,
                        onAct,
                        onOpenSession,
                        onCloseTab,
                        onToggleSidebar,
                        quickCommands,
                        sidebarCollapsed,
                        visibleView,
                        visibleState.sessions,
                        visibleState.activeSessionId,
                        visibleState.phase,
                        visibleState.owning,
                        visibleState.serverActions,
                        visibleState.titles,
                        visibleState.programs,
                        visibleState.directories,
                        tabTitles,
                        uploadRunning,
                        launchFilePicker,
                        hardwareKeys,
                        hostView,
                        zoomedPane,
                        splitLayout != null,
                    ) {
                        buildTerminalPaletteCommands(
                            resources = resources,
                            state = visibleState,
                            tabTitles = tabTitles,
                            quickCommands = quickCommands,
                            sidebarCollapsed = sidebarCollapsed,
                            onToggleSidebar = onToggleSidebar,
                            onOpenSession = onOpenSession,
                            onCloseTab = onCloseTab,
                            onAct = onAct,
                            onRunQuickCommand = ::runQuickCommand,
                            onOpenSheet = { sheet = it },
                            onToggleCompose = ::toggleCompose,
                            onPaste = ::pasteClipboard,
                            onAttach = if (uploadRunning) null else launchFilePicker,
                            currentTermSession = { termSession },
                            zoomedPane = zoomedPane,
                            onToggleZoom = onToggleZoom,
                        )
                    }
                    CommandPaletteSheet(
                        commands = commands,
                        onDismiss = { sheet = null },
                    )
                }

                Sheet.Settings -> settingsSheet { sheet = null }

                Sheet.QuickCommands -> quickCommandsSheet { sheet = null }

                Sheet.Navigator -> {
                    val activeView = checkNotNull(visibleState.view)
                    SessionGridSheet(
                        state = visibleState,
                        view = activeView,
                        hostId = hostId,
                        hosts = hosts,
                        hostStatesFlow = hostStatesFlow,
                        hostLabel = hostLabel ?: state.endpointLabel,
                        hostIcon = hostIcon,
                        onDismiss = { sheet = null },
                        onSelectTab = { targetSessionId, windowId ->
                            sheet = null
                            if (targetSessionId == activeView.sessionId) {
                                if (windowId != activeView.activeWindowId) onAct { focusWindow(windowId) }
                            } else {
                                onOpenTab(targetSessionId, windowId)
                            }
                        },
                        onTabActions = { targetSessionId, windowId ->
                            sheet = Sheet.TabActions(targetSessionId, windowId)
                        },
                        onNewTab = { targetSessionId ->
                            sheet = null
                            if (targetSessionId == activeView.sessionId) {
                                onAct { newWindow() }
                            } else {
                                onNewTab(targetSessionId)
                            }
                        },
                        onOpenSession = { id ->
                            sheet = null
                            if (id != visibleState.activeSessionId) onOpenSession(id)
                        },
                        onSelectHost = { target ->
                            sheet = null
                            actions.onSelectHost(target)
                        },
                        onAddHost = {
                            sheet = null
                            actions.onAddHost()
                        },
                        onOpenActions = { targetSessionId -> sheet = Sheet.SessionActions(targetSessionId) },
                    )
                }

                is Sheet.SessionActions -> {
                    val targetSid = modalSheet.sessionId
                    val targetLabel = state.views[targetSid]?.label
                        ?: state.sessions.firstOrNull { it.id == targetSid }?.label
                        ?: targetSid
                    ActionSheet(onDismiss = { sheet = null }, title = targetLabel) {
                        Group {
                            SheetItem(stringResource(R.string.menu_new_tab), icon = R.drawable.ic_add) {
                                if (targetSid == view?.sessionId) {
                                    onAct { newWindow() }
                                } else {
                                    onNewTab(targetSid)
                                }
                            }
                            RenameCloseItems(
                                rename = Rename.Session(targetLabel, sessionId = targetSid),
                                onRename = { sheet = Sheet.RenameTarget(it) },
                                onClose = { sheet = Sheet.ConfirmKillSession(targetLabel, targetSid) },
                            )
                        }
                        Group {
                            SheetItem(stringResource(R.string.settings), icon = R.drawable.ic_settings) {
                                sheet = Sheet.Settings
                            }
                        }
                    }
                }

                is Sheet.TabActions -> {
                    val targetView = checkNotNull(tabActionView)
                    val window = checkNotNull(tabActionWindow)
                    val title = tabTitle(targetView, window, visibleState).fullText
                    val placeholder = defaultTabTitle(targetView, window, visibleState).fullText
                    ActionSheet(onDismiss = { sheet = null }, title = title) {
                        Group {
                            RenameCloseItems(
                                rename = Rename.Tab(
                                    window.id,
                                    customTabLabel(window.label),
                                    placeholder = placeholder,
                                    sessionId = modalSheet.sessionId,
                                ),
                                onRename = { sheet = Sheet.RenameTarget(it) },
                                onClose = { onCloseTab(modalSheet.sessionId, window.id) },
                            )
                        }
                    }
                }

                is Sheet.PaneActions -> {
                    val block = checkNotNull(paneActionBlock)
                    val number = checkNotNull(visibleTab).blocks.indexOf(block) + 1
                    val program = visibleState.programs[block.id]
                    val directory = visibleState.directories[block.id]?.displayPath
                    val title = paneTitle(block, program, directory)
                    val placeholder = defaultPaneTitle(program, directory)
                    ActionSheet(onDismiss = { sheet = null }, title = "$number  $title") {
                        Group {
                            RenameCloseItems(
                                rename = Rename.Pane(block.id, customPaneLabel(block.label), placeholder = placeholder),
                                allowClose = visiblePanes.size > 1,
                                onRename = { sheet = Sheet.RenameTarget(it) },
                                onClose = { onAct { closeBlock(block.id) } },
                            )
                        }
                    }
                }

                is Sheet.Link -> {
                    val pressed = modalSheet.link
                    val leafOpen = state.serverActions.firstOrNull { it.name == "leaf_open" }
                    val leafTarget = when (pressed) {
                        is TerminalLink.Web -> pressed.url
                        is TerminalLink.File -> TerminalLinks.resolvePath(pressed.path, state.pwd)
                    }
                    LinkSheet(
                        link = pressed,
                        onDismiss = { sheet = null },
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

                is Sheet.RenameTarget -> {
                    val target = modalSheet.target
                    RenameDialog(
                        title = stringResource(target.titleRes),
                        currentLabel = target.current,
                        placeholder = target.placeholder,
                        key = target,
                        allowBlank = target.allowBlank,
                        onDismiss = { sheet = null },
                        onSave = { trimmed ->
                            onAct {
                                when (target) {
                                    is Rename.Tab -> renameWindow(trimmed, target.id, sessionId = target.sessionId)
                                    is Rename.Pane -> renameBlock(trimmed, target.id)
                                    is Rename.Session -> renameSession(trimmed, sessionId = target.sessionId)
                                }
                            }
                        },
                    )
                }

                is Sheet.ConfirmKillSession -> {
                    ConfirmDialog(
                        title = stringResource(R.string.confirm_kill_session, modalSheet.name),
                        body = stringResource(R.string.confirm_kill_session_body),
                        confirmLabel = stringResource(R.string.action_close),
                        destructive = true,
                        onDismiss = { sheet = null },
                        onConfirm = {
                            sheet = null
                            onAct { destroySession(sessionId = modalSheet.sessionId) }
                        },
                    )
                }

                is Sheet.ServerActionPrompt -> {
                    val action = modalSheet.action
                    var values by remember(action.name) {
                        mutableStateOf(action.requiredArgs.associate { it.name to "" })
                    }
                    val ready = action.requiredArgs.all { !values[it.name].isNullOrBlank() }
                    ConfirmDialog(
                        title = action.title,
                        confirmLabel = stringResource(R.string.action_run),
                        imeAware = true,
                        confirmEnabled = ready,
                        onDismiss = { sheet = null },
                        onConfirm = {
                            sheet = null
                            val trimmed = values.mapValues { (_, v) -> v.trim() }
                            onAct { runServerAction(action, trimmed) }
                        },
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            action.requiredArgs.forEachIndexed { index, arg ->
                                Field(
                                    hint = arg.name,
                                    value = values[arg.name].orEmpty(),
                                    autoFocus = index == 0,
                                ) { next -> values = values + (arg.name to next) }
                                arg.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                    Text(desc, color = Colors.muted, fontSize = TextStyles.label)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun filterPendingClosedTab(
    state: PocketState,
    hostId: String?,
    pendingTabClose: PendingTabClose?,
): PocketState {
    if (hostId == null || pendingTabClose == null) return state
    var updatedViews: MutableMap<String, SessionView>? = null
    var emptySessions: MutableSet<String>? = null
    for ((sid, view) in state.views) {
        val filtered = view.windows.filterNot { w -> pendingTabClose.hides(hostId, sid, w.id) }
        if (filtered.size != view.windows.size) {
            val next = updatedViews ?: state.views.toMutableMap().also { updatedViews = it }
            if (filtered.isEmpty()) {
                next.remove(sid)
                (emptySessions ?: HashSet<String>().also { emptySessions = it }).add(sid)
            } else {
                val nextActiveWindowId = view.activeWindowId?.takeIf { id -> filtered.any { it.id == id } }
                    ?: filtered.first().id
                next[sid] = view.copy(activeWindowId = nextActiveWindowId, windows = filtered)
            }
        }
    }
    if (updatedViews == null) return state
    val nextSessions = emptySessions?.let { dropped -> state.sessions.filterNot { it.id in dropped } } ?: state.sessions
    val nextActiveSessionId = state.activeSessionId?.takeUnless { emptySessions?.contains(it) == true }
    return state.copy(
        sessions = nextSessions,
        activeSessionId = nextActiveSessionId,
        views = updatedViews,
    )
}

internal fun View.isImeVisibleCompat(): Boolean = rootWindowInsets?.isVisible(AndroidWindowInsets.Type.ime()) == true
