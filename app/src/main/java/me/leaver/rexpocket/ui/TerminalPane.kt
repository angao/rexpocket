package me.leaver.rexpocket.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalCursorStyle
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.terminal.EchoPredictor
import me.leaver.rexpocket.terminal.SnapshotStream
import me.leaver.rexpocket.terminal.TerminalCursorConfig
import me.leaver.rexpocket.terminal.TerminalFrame
import me.leaver.rexpocket.terminal.TerminalFrameCache
import me.leaver.rexpocket.terminal.TerminalLink
import me.leaver.rexpocket.terminal.TerminalSession
import me.leaver.rexpocket.terminal.TerminalView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Terminal surface backed by the official libghostty-vt: [TerminalSession] holds the emulator and
 * [TerminalView] draws it.
 *
 * Rex streams a pane: a `GHOSTSNP` snapshot of it first, then its output as it comes. The snapshot
 * becomes the emulator itself, so the pane arrives complete - scrollback, colours, cursor and the
 * escape sequence the program was in the middle of - and everything after it is fed in order.
 */
@Composable
internal fun TerminalPane(
    blockId: String,
    feeds: (String) -> Flow<TerminalFeed>,
    fontSizeSp: Float,
    terminalTypeface: Typeface,
    onFont: (Float) -> Unit,
    onInput: (ByteArray) -> Unit,
    onResize: (columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) -> Unit,
    cjkFallbackTypeface: Typeface?,
    cursorSettings: TerminalCursorSettings,
    /** Interaction generation for the active pane; changing it restarts the stream without recreating views. */
    epoch: Long,
    /** Session that owns [blockId], used to scope per-pane state across switches. */
    sessionId: String,
    /**
     * Offered what the keyboard typed before it is sent; true when the screen sent it itself, as a
     * key with the key row's modifiers. It calls the second argument first, which sends what is
     * still batched, so the key keeps its place among what was typed before it.
     */
    onTyped: (ByteArray, () -> Unit, Boolean) -> Boolean,
    /** A link the user long-pressed in the pane: a hyperlink the program set, or a URL in its text. */
    onLink: (TerminalLink) -> Unit,
    onSession: (TerminalSession?) -> Unit,
    /** The pane's editor, which is what raises and drops the keyboard for it. */
    onKeyboard: (TerminalImeView?) -> Unit,
    /** True while a keyboard other than the screen's is attached: the pane keeps the focus then. */
    hardwareKeyboard: Boolean,
    /** A horizontal swipe across the pane: forward means towards the next pane. */
    onSwipe: (forward: Boolean) -> Unit,
    /** Reported when the lowest visible row with content or the cell height changes. */
    onContentBounds: (contentBottomRow: Int, cellHeightPx: Float, unscaledCellHeightPx: Float) -> Unit,
    /** Reported when the viewport scrolls into scrollback history or returns to the bottom. */
    onScrolledBack: (Boolean) -> Unit,
    /** Reported when the terminal enters or leaves the alternate screen buffer. */
    onAlternateScreen: (Boolean) -> Unit,
    /** Target bottom occlusion (in px) excluded when sizing an owned alternate-screen PTY grid. */
    bottomOccludedPx: Int,
    /** Visual vertical translation applied by an ancestor graphicsLayer, used to anchor floating selection UI. */
    visualTranslationY: () -> Float,
    /** Current smoothed control-plane RTT in ms, used to gate adaptive local echo prediction. */
    rttMs: () -> Long,
    /** Queries Rex's `com.superlogical.terminal.input_mode` echo flag for this pane. */
    onProbeEcho: ((Boolean) -> Unit) -> Unit,
    /** Incremented by external key senders (key bar, Compose Input) when Enter/Ctrl may change PTY echo. */
    echoProbeTrigger: Int,
    /** Kyant0 [TerminalBackdrop] bridged to this pane's GPU grid cache without freezing cursor blink. */
    terminalBackdrop: TerminalBackdrop,
    /** Pre-fetched cached preview frame for [blockId]. */
    previewFrame: TerminalFrame?,
    onError: (Exception) -> Unit,
    modifier: Modifier = Modifier,
    /** Called when the user single-taps a web link directly in a focused pane. */
    onLinkTap: (TerminalLink.Web) -> Unit = {},
    /** True when this pane is the focused pane receiving keyboard input and tap-to-open links. */
    focused: Boolean = true,
    /** Invoked when an unfocused split pane is tapped so the screen can focus it first. */
    onFocus: (() -> Unit)? = null,
    /** Optional shared [TerminalImeView] owned by [TermScreen] so split focus changes keep the IME open. */
    sharedKeyboard: TerminalImeView? = null,
    /** Called on the emulator worker thread before fulfilling an OSC 52 / 5522 clipboard read. */
    canReadClipboard: () -> Boolean = { false },
    /** When true, requires a double tap (instead of a single tap) to raise the soft keyboard. */
    keyboardDoubleTap: Boolean = false,
) {
    val context = LocalContext.current
    // Pre-fetch ClipboardManager on the main thread so its internal Handler binds to the main
    // looper; primaryClip is read on demand only when OSC 52 fires.
    val clipboardManager = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    // Replaced when Rex sends a new snapshot: a reconnect, or a pane whose stream started over.
    val sessionState = remember(epoch, sessionId, blockId) { mutableStateOf<TerminalSession?>(null) }
    // Collected again from the top when the user asks for the picture again.
    var attempt by remember(epoch, sessionId, blockId) { mutableIntStateOf(0) }
    val backdropKey = blockId.ifEmpty { "default" }
    val currentBackdropKey = rememberUpdatedState(backdropKey)
    val currentFocused = rememberUpdatedState(focused)
    val currentOnFocus = rememberUpdatedState(onFocus)
    val currentFeeds = rememberUpdatedState(feeds)
    val currentTyped = rememberUpdatedState(onTyped)
    val currentLink = rememberUpdatedState(onLink)
    val currentLinkTap = rememberUpdatedState(onLinkTap)
    val currentResize = rememberUpdatedState(onResize)
    val currentSwipe = rememberUpdatedState(onSwipe)
    val currentContentBounds = rememberUpdatedState(onContentBounds)
    val currentScrolledBack = rememberUpdatedState(onScrolledBack)
    val currentAlternateScreen = rememberUpdatedState(onAlternateScreen)
    val currentVisualTranslationY = rememberUpdatedState(visualTranslationY)
    val currentKeyboard = rememberUpdatedState(onKeyboard)
    val currentFont = rememberUpdatedState(onFont)
    val currentRttMs = rememberUpdatedState(rttMs)
    val currentProbeEcho = rememberUpdatedState(onProbeEcho)
    val currentOnSession = rememberUpdatedState(onSession)
    val currentCanReadClipboard = rememberUpdatedState(canReadClipboard)
    val currentOnError = rememberUpdatedState(onError)
    val currentBackdrop = rememberUpdatedState(terminalBackdrop)
    val currentOnInput = rememberUpdatedState(onInput)
    val paneKey = Triple(epoch, sessionId, blockId)
    val currentPaneKey = rememberUpdatedState(paneKey)
    val sendForPane = remember(epoch, sessionId, blockId) {
        { bytes: ByteArray -> currentOnInput.value(bytes) }
    }
    val input = remember(epoch, sessionId, blockId) { InputBatcher(mainHandler, sendForPane) }
    val currentBatcher = rememberUpdatedState(input)
    val echoProbeRequests = remember(epoch, sessionId, blockId) { Channel<Long>(Channel.CONFLATED) }
    val currentEchoProbeRequests = rememberUpdatedState(echoProbeRequests)
    val lastTypingAtMs = remember(epoch, sessionId, blockId) { AtomicLong(0L) }
    val lastProbeAtMs = remember(epoch, sessionId, blockId) { AtomicLong(0L) }
    var localScrolledBack by remember(epoch, sessionId, blockId) { mutableStateOf(false) }
    var localAlternateScreen by remember(epoch, sessionId, blockId) {
        mutableStateOf(previewFrame?.alternateScreen == true)
    }
    var localContentBounds by remember(epoch, sessionId, blockId) {
        mutableStateOf<Triple<Int, Float, Float>?>(null)
    }

    fun scheduleEchoProbe(delayMs: Long) {
        echoProbeRequests.trySend(delayMs)
    }

    fun handleLocalInput(bytes: ByteArray, paneView: TerminalView) {
        paneView.onLocalInput(bytes)
        if (bytes.any { it == CR || it == LF || it == CTRL_C || it == CTRL_D }) {
            scheduleEchoProbe(maxOf(currentRttMs.value() + ECHO_PROBE_RTT_MARGIN_MS, ECHO_PROBE_DEBOUNCE_MS))
        } else {
            lastTypingAtMs.set(SystemClock.uptimeMillis())
        }
    }

    val currentHandleLocal = rememberUpdatedState<(ByteArray, TerminalView) -> Unit> { bytes, paneView ->
        handleLocalInput(bytes, paneView)
    }
    val pane = remember(context) {
        TerminalView(context).also { view ->
            view.onFontSizeChanged = { currentFont.value(it) }
            // A long press on a link offers it instead of selecting its text: agents print the pull
            // requests and sign-in pages they want you to open.
            view.onLink = { currentLink.value(it) }
            // A single tap on a web URL opens it directly in the browser.
            view.onLinkTap = { currentLinkTap.value(it) }
            // A horizontal swipe moves between the panes of a split. Vertical drags stay the
            // pane's own: history, or the program's wheel.
            view.onSwipe = { forward -> currentSwipe.value(forward) }
            view.onContentBoundsChanged = { bottomRow, cellHeightPx, unscaledCellHeightPx ->
                localContentBounds = Triple(bottomRow, cellHeightPx, unscaledCellHeightPx)
                if (currentFocused.value) {
                    currentContentBounds.value(bottomRow, cellHeightPx, unscaledCellHeightPx)
                }
            }
            view.onScrollStateChanged = { scrolled ->
                localScrolledBack = scrolled
                if (currentFocused.value) currentScrolledBack.value(scrolled)
            }
            view.onAlternateScreenChanged = { alt ->
                localAlternateScreen = alt
                if (currentFocused.value) currentAlternateScreen.value(alt)
            }
            view.visualTranslationYProvider = { currentVisualTranslationY.value() }
            view.rttMsProvider = { currentRttMs.value() }
            view.onEchoStalled = { currentEchoProbeRequests.value.trySend(0L) }
            view.onGridRecorded = { topPx, bottomPx ->
                currentBackdrop.value.notifyGridUpdated(currentBackdropKey.value, topPx, bottomPx)
            }
        }
    }
    LaunchedEffect(focused, sessionState.value) {
        if (!focused) return@LaunchedEffect
        currentOnSession.value(sessionState.value)
        currentScrolledBack.value(localScrolledBack)
        currentAlternateScreen.value(localAlternateScreen)
        localContentBounds?.let { (bottomRow, cellHeightPx, unscaledCellHeightPx) ->
            currentContentBounds.value(bottomRow, cellHeightPx, unscaledCellHeightPx)
        }
    }
    LaunchedEffect(epoch, sessionId, blockId, echoProbeTrigger) {
        if (blockId.isBlank() || echoProbeTrigger == 0) return@LaunchedEffect
        scheduleEchoProbe(maxOf(currentRttMs.value() + ECHO_PROBE_RTT_MARGIN_MS, ECHO_PROBE_DEBOUNCE_MS))
    }
    LaunchedEffect(epoch, sessionId, blockId) {
        if (blockId.isBlank()) return@LaunchedEffect
        echoProbeRequests.receiveAsFlow().collectLatest { delayMs ->
            if (delayMs > 0L) delay(delayMs.milliseconds)
            lastProbeAtMs.set(SystemClock.uptimeMillis())
            currentProbeEcho.value { enabled ->
                if (currentPaneKey.value == paneKey) pane.setRemoteEcho(enabled)
            }
        }
    }

    LaunchedEffect(epoch, sessionId, blockId, attempt) {
        if (blockId.isBlank()) return@LaunchedEffect
        val stream = StreamMeter(blockId)
        // Resolve the flow on Main so ViewModel/HostConnectionManager state stays Main-confined,
        // then collect and decode snapshots/output on Dispatchers.Default.
        val feedFlow = currentFeeds.value(blockId)
        try {
            var activeSession: TerminalSession? = sessionState.value
            collectTerminalFeeds(
                blockId = blockId,
                feeds = feedFlow,
                currentSession = { activeSession },
                attach = { restored ->
                    if (!currentCoroutineContext().isActive) {
                        withContext(NonCancellable) { restored.close() }
                        currentCoroutineContext().ensureActive()
                    }
                    bind(
                        restored,
                        input,
                        currentTyped,
                        currentResize,
                        sendForPane,
                        onLocalInput = { bytes -> currentHandleLocal.value(bytes, pane) },
                        currentCanReadClipboard,
                        clipboardManager,
                        mainHandler,
                        context,
                    )
                    // Swap on Main so TerminalView detaches from the old session before we close
                    // it. Track handoff explicitly so cancellation after Main runs never closes
                    // the live session or leaks the replaced handle.
                    var handedOff = false
                    var previous: TerminalSession? = null
                    try {
                        withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            previous = sessionState.value
                            pane.session = restored
                            previous?.detach()
                            sessionState.value = restored
                            if (currentFocused.value) currentOnSession.value(restored)
                            handedOff = true
                        }
                    } finally {
                        if (!handedOff) {
                            withContext(NonCancellable) { restored.close() }
                        } else {
                            previous?.let { old -> withContext(NonCancellable) { old.close() } }
                        }
                    }
                    activeSession = restored
                    scheduleEchoProbe(0L)
                },
                onEvent = { message -> Diagnostics.event(CONN_TAG, message) },
                onOutputBytes = { count ->
                    stream.add(count)
                    // Re-probe PTY echo after unsolicited remote output (e.g. ssh/sudo password prompt)
                    // settles on high-RTT links where local echo prediction is active, throttled so
                    // continuous logs/spinners never spam control RPCs.
                    val nowMs = SystemClock.uptimeMillis()
                    if (!pane.isAlternateScreen &&
                        currentRttMs.value() >= EchoPredictor.ADAPTIVE_RTT_THRESHOLD_MS &&
                        nowMs - lastTypingAtMs.get() >= OUTPUT_PROBE_QUIET_MS &&
                        nowMs - lastProbeAtMs.get() >= OUTPUT_PROBE_MIN_INTERVAL_MS
                    ) {
                        scheduleEchoProbe(ECHO_PROBE_DEBOUNCE_MS)
                    }
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentOnError.value(e)
        }
    }

    val appDark = Colors.appIsDark
    val preset = Colors.activeTerminalPreset
    val theme = remember(appDark, preset) { terminalTheme(appDark, preset) }
    val ownKeyboard = remember(context, sharedKeyboard) {
        if (sharedKeyboard != null) {
            null
        } else {
            TerminalImeView(context)
        }
    }
    val activeKeyboard = sharedKeyboard ?: checkNotNull(ownKeyboard)
    val flushForPane: (String) -> Unit = remember(pane) {
        { pending ->
            if (pending.isNotEmpty()) {
                val bytes = pending.toByteArray(Charsets.UTF_8)
                currentHandleLocal.value(bytes, pane)
                currentBatcher.value.postImmediate(bytes)
            }
            currentBatcher.value.flush()
        }
    }
    val modifiedCommitForPane: (String, Boolean) -> Boolean = remember {
        { text, fromComposing ->
            currentTyped.value(text.toByteArray(Charsets.UTF_8), currentBatcher.value::flush, fromComposing)
        }
    }
    val showIme = remember(activeKeyboard) { { activeKeyboard.showIme() } }
    // With a keyboard on the desk the pane holds the focus itself, so its keys reach the program
    // without the screen keyboard having to be raised first. The screen keyboard's turn comes from
    // a tap on the pane, which still moves the focus to its own view.
    LaunchedEffect(focused, hardwareKeyboard) {
        if (focused && hardwareKeyboard && !activeKeyboard.hasFocus()) pane.requestFocus()
    }
    DisposableEffect(context, pane) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) pane.trimMemory()
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() = pane.trimMemory()
        }
        context.applicationContext.registerComponentCallbacks(callbacks)
        onDispose { context.applicationContext.unregisterComponentCallbacks(callbacks) }
    }
    // A tap on the pane is a tap on its text: it raises the keyboard, which the pane never asks for
    // itself - it is no text editor, and its input connection would answer with no text type at all.
    SideEffect {
        if (focused) {
            activeKeyboard.pane = pane
            activeKeyboard.flushInput = flushForPane
            activeKeyboard.onModifiedCommit = modifiedCommitForPane
            pane.onTap = if (keyboardDoubleTap) null else showIme
            pane.onDoubleTap = if (keyboardDoubleTap) showIme else null
            pane.onFocusRequested = null
            pane.allowTapLinks = true
            pane.bottomOccludedPx = bottomOccludedPx
        } else {
            pane.onTap = null
            pane.onDoubleTap = null
            pane.onFocusRequested = { currentOnFocus.value?.invoke() }
            pane.allowTapLinks = false
            pane.bottomOccludedPx = 0
        }
        terminalBackdrop.registerPane(backdropKey, pane)
    }
    // Published before the terminal view exists, so the key row can raise the keyboard at once.
    LaunchedEffect(ownKeyboard) {
        if (ownKeyboard != null) currentKeyboard.value(ownKeyboard)
    }
    Box(modifier) {
        if (ownKeyboard != null) {
            AndroidView(factory = { ownKeyboard }, modifier = Modifier.fillMaxSize())
        }
        AndroidView(
            factory = { pane },
            // The view fills its whole canvas; Compose hosts Android views without clipping.
            modifier = Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { coords ->
                terminalBackdrop.updatePaneCoordinates(currentBackdropKey.value, pane, coords)
            },
            update = { view ->
                // A restored snapshot carries the desktop's default colours; the app's own are applied
                // here, so a pane never flips from the app's paper to a white one after a reconnect.
                view.theme = theme
                view.cursorConfig = cursorSettings.toTerminalConfig()
                view.typeface = terminalTypeface
                view.cjkFallbackTypeface = cjkFallbackTypeface
                view.fontSizeSp = fontSizeSp
                view.hardwareKeys = focused && hardwareKeyboard
            },
        )
        // Until the first live snapshot arrives, offer status and retry: invisible during normal
        // warm switches with a cached preview, surfacing a retry card if the stream stalls.
        if (sessionState.value == null) {
            RexSurfaceAppearance(dark = isDarkSurface(Color(theme.background))) {
                CompositionLocalProvider(LocalGlassBackdrop provides terminalBackdrop) {
                    WaitingForPane(
                        blockId = blockId,
                        attempt = attempt,
                        hasPreview = previewFrame != null,
                        onRetry = { attempt++ },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    DisposableEffect(epoch, sessionId, blockId) {
        pane.previewFrame = previewFrame
        onDispose {
            val frame = pane.snapshotFrame()
            if (frame != null && blockId.isNotEmpty()) TerminalFrameCache.put(blockId, frame)
            input.flush()
            sessionState.value?.let { s ->
                s.detach()
                Dispatchers.Default.dispatch(EmptyCoroutineContext) { s.close() }
            }
            sessionState.value = null
            if (currentFocused.value) currentOnSession.value(null)
            pane.resetForPaneSwitch()
            if (activeKeyboard.pane === pane) activeKeyboard.resetForPaneSwitch()
        }
    }

    DisposableEffect(backdropKey, pane) {
        onDispose {
            terminalBackdrop.unregisterPane(backdropKey, pane)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (activeKeyboard.pane === pane) {
                activeKeyboard.pane = null
                activeKeyboard.flushInput = null
            }
            pane.onEchoStalled = null
            pane.onGridRecorded = null
            pane.onLinkTap = null
            pane.onFocusRequested = null
            if (ownKeyboard != null) currentKeyboard.value(null)
        }
    }
}

/**
 * Streams a pane's [TerminalFeed] events into its [TerminalSession]:
 * - Snapshots are decoded incrementally as chunks arrive so the active screen attaches at READY,
 *   scrollback restores in small batches after FINISH, and oversized snapshots (>48 MB) keep the
 *   restored screen without OOMing.
 * - In-band [TerminalFeed.Resize] barriers and [TerminalFeed.Output] chunks apply strictly in order.
 * - If a stream enters non-snapshot events without a live session, an empty session is created on
 *   demand (honoring the server's dimensions if a resize barrier arrives first).
 */
internal suspend fun collectTerminalFeeds(
    blockId: String,
    feeds: Flow<TerminalFeed>,
    currentSession: () -> TerminalSession?,
    attach: suspend (TerminalSession) -> Unit,
    onEvent: (String) -> Unit = {},
    onOutputBytes: (Int) -> Unit = {},
    decoderFactory: () -> SnapshotStream = { SnapshotStream() },
    ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    var snapshotStartedAt = clockMs()
    var hasSeenSnapshot = false
    var activeDecoder: SnapshotStream? = null
    var decoderShown = false
    var droppingUntilEnd = false

    suspend fun resetSnapshot(dropUntilEnd: Boolean = false) {
        val abandoned = activeDecoder
        activeDecoder = null
        decoderShown = false
        droppingUntilEnd = dropUntilEnd
        if (abandoned != null) {
            withContext(NonCancellable + ioDispatcher) { abandoned.close() }
        }
    }

    suspend fun attachEmpty(
        columns: Int = DEFAULT_EMPTY_COLS,
        rows: Int = DEFAULT_EMPTY_ROWS,
        prepare: (TerminalSession) -> Unit = {},
    ): TerminalSession? {
        val empty = TerminalSession.create(columns, rows) ?: return null
        prepare(empty)
        onEvent("pane $blockId: no snapshot, starting empty")
        attach(empty)
        return empty
    }

    suspend fun restoreHistory(decoder: SnapshotStream) {
        var lastNotifyMs = clockMs()
        var dirty = false
        while (true) {
            val rows = decoder.history()
            if (rows < 0) {
                if (dirty) currentSession()?.notifyChanged()
                val outcome = if (rows == SnapshotStream.HISTORY_DONE) "scrollback restored" else "scrollback failed"
                onEvent("pane $blockId: $outcome after ${clockMs() - snapshotStartedAt}ms")
                return
            }
            dirty = true
            val now = clockMs()
            if (now - lastNotifyMs >= HISTORY_NOTIFY_INTERVAL_MS) {
                currentSession()?.notifyChanged()
                lastNotifyMs = now
                dirty = false
            }
            yield()
        }
    }

    try {
        withContext(ioDispatcher) {
            feeds.collect { feed ->
                when (feed) {
                    is TerminalFeed.Snapshot -> {
                        if (feed.start) {
                            resetSnapshot()
                            if (hasSeenSnapshot) snapshotStartedAt = clockMs()
                            hasSeenSnapshot = true
                        }
                        if (droppingUntilEnd) {
                            if (feed.end) droppingUntilEnd = false
                            return@collect
                        }
                        val decoder = activeDecoder ?: decoderFactory().also { activeDecoder = it }
                        when (val state = decoder.feed(feed.bytes)) {
                            SnapshotStream.NOT_A_SNAPSHOT -> {
                                onEvent("pane $blockId: the snapshot could not be read")
                                resetSnapshot(dropUntilEnd = !feed.end)
                            }

                            SnapshotStream.MORE_TO_COME -> {
                                if (feed.end) resetSnapshot()
                            }

                            SnapshotStream.OVER_BUDGET -> {
                                onEvent(
                                    "pane $blockId: snapshot over ${SnapshotStream.MAX_BYTES / 1024 / 1024}MB, scrollback dropped",
                                )
                                resetSnapshot(dropUntilEnd = !feed.end)
                            }

                            else -> {
                                if (!decoderShown) {
                                    val restored = decoder.ready()
                                    if (restored == null) {
                                        onEvent("pane $blockId: the snapshot did not restore")
                                        resetSnapshot(dropUntilEnd = !feed.end)
                                        return@collect
                                    }
                                    decoderShown = true
                                    onEvent("pane $blockId: screen after ${clockMs() - snapshotStartedAt}ms")
                                    attach(restored)
                                }
                                if (state == SnapshotStream.WHOLE) {
                                    restoreHistory(decoder)
                                    resetSnapshot(dropUntilEnd = !feed.end)
                                } else if (feed.end) {
                                    resetSnapshot()
                                }
                            }
                        }
                    }

                    is TerminalFeed.Resize -> {
                        resetSnapshot()
                        if (feed.columns > 0 && feed.rows > 0) {
                            val active = currentSession()
                            if (active != null) {
                                active.applyRemoteResize(feed.columns, feed.rows, feed.cellWidthPx, feed.cellHeightPx)
                            } else {
                                attachEmpty(feed.columns, feed.rows) {
                                    it.applyRemoteResize(feed.columns, feed.rows, feed.cellWidthPx, feed.cellHeightPx)
                                }
                            }
                        }
                    }

                    is TerminalFeed.Output -> {
                        resetSnapshot()
                        val active = currentSession() ?: attachEmpty()
                        active?.feedOutput(feed.bytes)
                        onOutputBytes(feed.bytes.size)
                    }
                }
            }
        }
    } finally {
        withContext(NonCancellable + ioDispatcher) { activeDecoder?.close() }
    }
}

private const val DEFAULT_EMPTY_COLS = 80
private const val DEFAULT_EMPTY_ROWS = 24
private const val HISTORY_NOTIFY_INTERVAL_MS = 100L

/** Sends what the emulator produces, and reports its grid, through the screen's callbacks. */
private fun bind(
    session: TerminalSession,
    input: InputBatcher,
    typed: State<(ByteArray, () -> Unit, Boolean) -> Boolean>,
    resize: State<(Int, Int, Int, Int) -> Unit>,
    rawInput: (ByteArray) -> Unit,
    onLocalInput: (ByteArray) -> Unit,
    canReadClipboard: State<() -> Boolean>,
    clipboardManager: ClipboardManager?,
    mainHandler: Handler,
    context: Context,
) {
    session.transport = object : TerminalSession.Transport {
        override fun sendInput(data: ByteArray) {
            if (typed.value(data, input::flush, false)) return
            onLocalInput(data)
            // Synchronous IME edits emit move + backspace + insert + move in one Looper turn;
            // posting with 0ms delay coalesces them atomically without adding a 16ms typing lag.
            input.postImmediate(data)
        }

        override fun sendGestureInput(data: ByteArray) {
            // A swipe over a full-screen TUI turns into one mouse-wheel report per row, and each
            // report used to be its own round trip. Frame-batching keeps the gesture attached to the finger.
            input.postGesture(data)
        }

        override fun sendReply(data: ByteArray) {
            mainHandler.post { rawInput(data) }
        }

        override fun sendResize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
            Diagnostics.event(CONN_TAG, "resize to ${columns}x$rows")
            resize.value(columns, rows, cellWidthPx, cellHeightPx)
        }
    }
    session.clipboard = object : TerminalSession.Clipboard {
        override fun write(text: String) {
            if (clipboardManager == null) return
            mainHandler.post {
                runCatching {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("rex", text))
                }
            }
        }

        override fun read(): String? {
            if (!canReadClipboard.value()) return null
            return runCatching {
                val clip = clipboardManager?.primaryClip ?: return@runCatching null
                if (clip.itemCount <= 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
            }.getOrNull()
        }
    }
}

private const val ECHO_PROBE_DEBOUNCE_MS = 200L
private const val ECHO_PROBE_RTT_MARGIN_MS = 150L
private const val OUTPUT_PROBE_QUIET_MS = 400L
private const val OUTPUT_PROBE_MIN_INTERVAL_MS = 2_000L
private const val CR: Byte = 13
private const val LF: Byte = 10
private const val CTRL_C: Byte = 3
private const val CTRL_D: Byte = 4

private fun TerminalCursorSettings.toTerminalConfig(): TerminalCursorConfig = TerminalCursorConfig(
    style = when (style) {
        TerminalCursorStyle.Block -> TerminalFrame.CURSOR_BLOCK
        TerminalCursorStyle.Bar -> TerminalFrame.CURSOR_BAR
        TerminalCursorStyle.Underline -> TerminalFrame.CURSOR_UNDERLINE
    },
    blink = blink,
    forceStyle = forceStyle,
)

/** What a pane shows before Rex has sent its first snapshot: a line of state, and a way to ask again. */
@Composable
private fun WaitingForPane(
    blockId: String,
    attempt: Int,
    hasPreview: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var waited by remember(blockId, attempt) { mutableStateOf(false) }
    LaunchedEffect(blockId, attempt) {
        delay(PANE_WAIT)
        waited = true
    }
    if (hasPreview && !waited) return
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = if (hasPreview) {
                Modifier
                    .liquidGlass(RoundedCornerShape(Radius.card))
                    .padding(horizontal = Space.l, vertical = Space.m)
            } else {
                Modifier
            },
        ) {
            Text(
                stringResource(if (waited) R.string.pane_no_picture else R.string.pane_reading),
                color = Colors.muted,
                fontSize = TextStyles.label,
            )
            if (waited) {
                Spacer(Modifier.height(Space.xs))
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(Radius.chip))
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = Space.m),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.action_retry_now),
                        color = Colors.accent,
                        fontSize = TextStyles.label,
                    )
                }
            }
        }
    }
}

/**
 * How long a pane may wait for its snapshot before it offers to try again. A pane with a long
 * scrollback arrives as several megabytes, which takes a while over a tunnel, so this waits long
 * enough not to call a slow picture a missing one.
 */
private val PANE_WAIT = 12.seconds

/**
 * One line a second about what a pane's stream carried, not one per chunk: a busy program sends
 * dozens a second, and the shape - bursts, and the gaps between them - is what a report about a
 * stalled or slow pane needs.
 */
private class StreamMeter(private val blockId: String) {
    private var windowStart = 0L
    private var chunks = 0
    private var bytes = 0L

    fun add(size: Int) {
        val now = SystemClock.elapsedRealtime()
        if (windowStart == 0L) windowStart = now
        chunks++
        bytes += size
        if (now - windowStart < WINDOW_MS) return
        Diagnostics.event(CONN_TAG, "pane $blockId: $chunks chunks, ${bytes / 1024} KB in ${now - windowStart}ms")
        windowStart = now
        chunks = 0
        bytes = 0
    }

    private companion object {
        const val WINDOW_MS = 5_000L
    }
}

/**
 * Coalesces terminal input:
 * - [postImmediate] flushes at the end of the current Looper turn (0ms delay), keeping multi-step
 *   synchronous IME edits atomic without imposing a 16ms per-keystroke latency tax.
 * - [postGesture] batches continuous mouse-wheel reports over a single 16ms display frame.
 */
private class InputBatcher(private val handler: Handler, private val send: (ByteArray) -> Unit) {
    private val buffer = ByteArrayOutputStream()
    private val flushTask = Runnable { flush() }
    private var scheduledMode = Mode.None

    private enum class Mode { None, Delayed, Immediate }

    fun postImmediate(data: ByteArray) {
        buffer.write(data, 0, data.size)
        if (scheduledMode == Mode.Immediate) return
        if (scheduledMode == Mode.Delayed) handler.removeCallbacks(flushTask)
        scheduledMode = Mode.Immediate
        handler.post(flushTask)
    }

    fun postGesture(data: ByteArray) {
        buffer.write(data, 0, data.size)
        if (scheduledMode != Mode.None) return
        scheduledMode = Mode.Delayed
        handler.postDelayed(flushTask, WINDOW_MS)
    }

    fun flush() {
        handler.removeCallbacks(flushTask)
        scheduledMode = Mode.None
        if (buffer.size() == 0) return
        val bytes = buffer.toByteArray()
        buffer.reset()
        send(bytes)
    }

    private companion object {
        /**
         * One display frame: enough to gather the reports a frame of finger movement produces.
         * Writes are fire-and-forget, so a longer wait only delays the scrolled frame.
         */
        const val WINDOW_MS = 16L
    }
}
