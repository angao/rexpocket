package me.leaver.rexpocket.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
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
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalCursorStyle
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.terminal.EchoPredictor
import me.leaver.rexpocket.terminal.TerminalCursorConfig
import me.leaver.rexpocket.terminal.TerminalFrame
import me.leaver.rexpocket.terminal.TerminalFrameCache
import me.leaver.rexpocket.terminal.TerminalLink
import me.leaver.rexpocket.terminal.TerminalSession
import me.leaver.rexpocket.terminal.TerminalView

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
    modifier: Modifier = Modifier,
    cjkFallbackTypeface: Typeface? = null,
    cursorSettings: TerminalCursorSettings = TerminalCursorSettings(),
    /** Interaction generation for the active pane; changing it restarts the stream without recreating views. */
    epoch: Long = 0L,
    /** Session that owns [blockId], used to scope per-pane state across switches. */
    sessionId: String = "",
    /**
     * Offered what the keyboard typed before it is sent; true when the screen sent it itself, as a
     * key with the key row's modifiers. It calls the second argument first, which sends what is
     * still batched, so the key keeps its place among what was typed before it.
     */
    onTyped: (ByteArray, () -> Unit) -> Boolean = { _, _ -> false },
    /** A link the user long-pressed in the pane: a hyperlink the program set, or a URL in its text. */
    onLink: (TerminalLink) -> Unit = {},
    onSession: (TerminalSession?) -> Unit = {},
    /** The pane's editor, which is what raises and drops the keyboard for it. */
    onKeyboard: (TerminalImeView?) -> Unit = {},
    /** True while a keyboard other than the screen's is attached: the pane keeps the focus then. */
    hardwareKeyboard: Boolean = false,
    /** A horizontal swipe across the pane: forward means towards the next pane. */
    onSwipe: ((forward: Boolean) -> Unit)? = null,
    /** Reported when the lowest visible row with content or the cell height changes. */
    onContentBounds: (contentBottomRow: Int, cellHeightPx: Float, unscaledCellHeightPx: Float) -> Unit = { _, _, _ -> },
    /** Reported when the viewport scrolls into scrollback history or returns to the bottom. */
    onScrolledBack: (Boolean) -> Unit = {},
    /** Reported when the terminal enters or leaves the alternate screen buffer. */
    onAlternateScreen: (Boolean) -> Unit = {},
    /** Target bottom occlusion (in px) excluded when sizing an owned alternate-screen PTY grid. */
    bottomOccludedPx: Int = 0,
    /** Visual vertical translation applied by an ancestor graphicsLayer, used to anchor floating selection UI. */
    visualTranslationY: () -> Float = { 0f },
    /** Current smoothed control-plane RTT in ms, used to gate adaptive local echo prediction. */
    rttMs: () -> Long = { 0L },
    /** Queries Rex's `com.superlogical.terminal.input_mode` echo flag for this pane. */
    onProbeEcho: (((Boolean) -> Unit) -> Unit)? = null,
    /** Incremented by external key senders (key bar, Compose Input) when Enter/Ctrl may change PTY echo. */
    echoProbeTrigger: Int = 0,
    /** Optional Kyant0 [TerminalBackdrop] bridged to this pane's GPU grid cache without freezing cursor blink. */
    terminalBackdrop: TerminalBackdrop? = null,
    onError: (Exception) -> Unit = {},
) {
    val context = LocalContext.current
    // Pre-fetch ClipboardManager on the main thread so its internal Handler binds to the main
    // looper and primaryClip can be read synchronously from Dispatchers.Default.
    val clipboardManager = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    // Replaced when Rex sends a new snapshot: a reconnect, or a pane whose stream started over.
    val sessionState = remember(epoch, sessionId, blockId) { mutableStateOf<TerminalSession?>(null) }
    var session by sessionState
    // Collected again from the top when the user asks for the picture again.
    var attempt by remember(epoch, sessionId, blockId) { mutableIntStateOf(0) }
    val currentFeeds = rememberUpdatedState(feeds)
    val currentTyped = rememberUpdatedState(onTyped)
    val currentLink = rememberUpdatedState(onLink)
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
    val currentOnError = rememberUpdatedState(onError)
    val paneKey = Triple(epoch, sessionId, blockId)
    val currentPaneKey = rememberUpdatedState(paneKey)
    val sendForPane = remember(epoch, sessionId, blockId) { onInput }
    val input = remember(epoch, sessionId, blockId) { InputBatcher(sendForPane) }
    val currentBatcher = rememberUpdatedState(input)
    val echoProbeRequests = remember(epoch, sessionId, blockId) { Channel<Long>(Channel.CONFLATED) }
    val lastTypingAtMs = remember(epoch, sessionId, blockId) { AtomicLong(0L) }
    val lastProbeAtMs = remember(epoch, sessionId, blockId) { AtomicLong(0L) }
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
    val currentHandleLocal = rememberUpdatedState<(ByteArray, TerminalView) -> Unit>(::handleLocalInput)
    val previewFrame = remember(epoch, sessionId, blockId) { TerminalFrameCache.get(blockId) }
    val pane = remember(context) {
        TerminalView(context).also { view ->
            view.previewFrame = previewFrame
            view.onFontSizeChanged = { currentFont.value(it) }
            // A long press on a link offers it instead of selecting its text: agents print the pull
            // requests and sign-in pages they want you to open.
            view.onLink = { currentLink.value(it) }
            // A horizontal swipe moves between the panes of a split. Vertical drags stay the
            // pane's own: history, or the program's wheel.
            view.onSwipe = { forward -> currentSwipe.value?.invoke(forward) }
            view.onContentBoundsChanged = { bottomRow, cellHeightPx, unscaledCellHeightPx ->
                currentContentBounds.value(bottomRow, cellHeightPx, unscaledCellHeightPx)
            }
            view.onScrollStateChanged = { currentScrolledBack.value(it) }
            view.onAlternateScreenChanged = { currentAlternateScreen.value(it) }
            view.visualTranslationYProvider = { currentVisualTranslationY.value() }
            view.rttMsProvider = { currentRttMs.value() }
        }
    }
    LaunchedEffect(epoch, sessionId, blockId, echoProbeTrigger) {
        if (blockId.isBlank() || echoProbeTrigger == 0) return@LaunchedEffect
        scheduleEchoProbe(maxOf(currentRttMs.value() + ECHO_PROBE_RTT_MARGIN_MS, ECHO_PROBE_DEBOUNCE_MS))
    }
    LaunchedEffect(epoch, sessionId, blockId) {
        if (blockId.isBlank()) return@LaunchedEffect
        val activeKey = Triple(epoch, sessionId, blockId)
        echoProbeRequests.receiveAsFlow().collectLatest { delayMs ->
            val probe = currentProbeEcho.value ?: return@collectLatest
            if (delayMs > 0L) delay(delayMs)
            lastProbeAtMs.set(SystemClock.uptimeMillis())
            probe { enabled ->
                if (currentPaneKey.value == activeKey) pane.setRemoteEcho(enabled)
            }
        }
    }

    LaunchedEffect(epoch, sessionId, blockId, attempt) {
        if (blockId.isBlank()) return@LaunchedEffect
        // How long a picture takes to arrive is the number that says whether the tunnel under it is
        // good enough, so it is logged with the snapshot's size.
        val askedAt = SystemClock.elapsedRealtime()
        val stream = StreamMeter(blockId)
        // Resolve the flow on Main so ViewModel/HostConnectionManager state stays Main-confined,
        // then collect and feed output on Dispatchers.Default so chunks avoid bouncing through Main.
        val feedFlow = currentFeeds.value(blockId)
        try {
            withContext(Dispatchers.Default) {
                var activeSession: TerminalSession? = sessionState.value
                feedFlow.collect { feed ->
                    when (feed) {
                        is TerminalFeed.Snapshot -> {
                            Diagnostics.event(CONN_TAG, "pane $blockId: ${feed.bytes.size} bytes after ${SystemClock.elapsedRealtime() - askedAt}ms")
                            val restored = TerminalSession.restore(feed.bytes, remoteSized = true)
                            if (restored == null) {
                                Diagnostics.event(CONN_TAG, "pane $blockId: the snapshot did not restore")
                                return@collect
                            }
                            if (!currentCoroutineContext().isActive) {
                                restored.close()
                                currentCoroutineContext().ensureActive()
                            }
                            bind(
                                restored,
                                input,
                                currentTyped,
                                currentResize,
                                sendForPane,
                                onLocalInput = { bytes -> currentHandleLocal.value(bytes, pane) },
                                clipboardManager,
                                mainHandler,
                                context,
                            )
                            // Swap on Main so TerminalView detaches from the old session before we
                            // close it. Track handoff explicitly so cancellation after the Main
                            // block runs never closes the live session or leaks the replaced handle.
                            var handedOff = false
                            var previous: TerminalSession? = null
                            try {
                                withContext(Dispatchers.Main.immediate) {
                                    ensureActive()
                                    previous = sessionState.value
                                    pane.session = restored
                                    sessionState.value = restored
                                    currentOnSession.value(restored)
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
                        }
                        is TerminalFeed.Resize -> {
                            // Applied strictly in stream order between pre-resize bytes and post-resize redraw.
                            activeSession?.applyRemoteResize(feed.columns, feed.rows, feed.cellWidthPx, feed.cellHeightPx)
                        }
                        is TerminalFeed.Output -> {
                            // One reader, in order: a second coroutine would interleave the bytes.
                            activeSession?.feedOutput(feed.bytes)
                            stream.add(feed.bytes.size)
                            // Re-probe PTY echo after unsolicited remote output (e.g. ssh/sudo password prompt)
                            // settles on high-RTT links where local echo prediction is active, throttled so
                            // continuous logs/spinners never spam control RPCs.
                            val nowMs = SystemClock.uptimeMillis()
                            if (!pane.isAlternateScreen &&
                                currentRttMs.value() >= EchoPredictor.ADAPTIVE_RTT_THRESHOLD_MS &&
                                nowMs - lastTypingAtMs.get() >= OUTPUT_PROBE_QUIET_MS &&
                                nowMs - lastProbeAtMs.get() >= OUTPUT_PROBE_MIN_INTERVAL_MS) {
                                scheduleEchoProbe(ECHO_PROBE_DEBOUNCE_MS)
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentOnError.value(e)
        }
    }

    val appDark = Colors.appIsDark
    val theme = remember(appDark, Colors.terminalPreset) { terminalTheme(appDark) }
    // The keyboard types into this, not into the pane: see TerminalImeView for why the pane cannot
    // hold it itself. It sits under the terminal, so every gesture still lands on the pane, and
    // stays attached across pane/tab switches so the soft keyboard never closes mid-switch.
    val keyboard = remember(context) {
        TerminalImeView(context) { pending ->
            if (pending.isNotEmpty()) {
                val bytes = pending.toByteArray(Charsets.UTF_8)
                currentHandleLocal.value(bytes, pane)
                currentBatcher.value.postImmediate(bytes)
            }
            currentBatcher.value.flush()
        }
    }
    // With a keyboard on the desk the pane holds the focus itself, so its keys reach the program
    // without the screen keyboard having to be raised first. The screen keyboard's turn comes from
    // a tap on the pane, which still moves the focus to its own view.
    LaunchedEffect(hardwareKeyboard) {
        if (hardwareKeyboard && !keyboard.hasFocus()) pane.requestFocus()
    }
    // A tap on the pane is a tap on its text: it raises the keyboard, which the pane never asks for
    // itself - it is no text editor, and its input connection would answer with no text type at all.
    SideEffect {
        keyboard.pane = pane
        keyboard.onModifiedCommit = { text -> currentTyped.value(text.toByteArray(Charsets.UTF_8), input::flush) }
        pane.onTap = { keyboard.showIme() }
        pane.onEchoStalled = { scheduleEchoProbe(0L) }
        pane.onGridRecorded = terminalBackdrop?.let { bd -> { bd.notifyGridUpdated() } }
        terminalBackdrop?.terminalView = pane
        // Applied after DisposableEffect detaches any outgoing pane's session so an occlusion
        // transition on switch never emits a spurious resize for the pane we just left.
        pane.bottomOccludedPx = bottomOccludedPx
    }
    // Published before the terminal view exists, so the key row can raise the keyboard at once.
    LaunchedEffect(keyboard) { currentKeyboard.value(keyboard) }
    Box(modifier) {
        AndroidView(factory = { keyboard }, modifier = Modifier.fillMaxSize())
        AndroidView(
            factory = { pane },
            // The view fills its whole canvas; Compose hosts Android views without clipping.
            modifier = Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { coords ->
                terminalBackdrop?.terminalCoordinates = coords
            },
            update = { view ->
                // A restored snapshot carries the desktop's default colours; the app's own are applied
                // here, so a pane never flips from the app's paper to a white one after a reconnect.
                view.theme = theme
                view.cursorConfig = cursorSettings.toTerminalConfig()
                view.typeface = terminalTypeface
                view.cjkFallbackTypeface = cjkFallbackTypeface
                view.fontSizeSp = fontSizeSp
                view.hardwareKeys = hardwareKeyboard
            },
        )
        // Until the first live snapshot arrives, offer status and retry: invisible during normal
        // warm switches with a cached preview, surfacing a retry card if the stream stalls.
        if (session == null) {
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
            val frame = sessionState.value?.frame() ?: pane.snapshotFrame()
            if (frame != null && blockId.isNotEmpty()) TerminalFrameCache.put(blockId, frame)
            input.flush()
            sessionState.value?.let { s ->
                if (pane.session === s) pane.session = null
                s.transport = null
                s.clipboard = null
                s.close()
            }
            sessionState.value = null
            currentOnSession.value(null)
            keyboard.resetForPaneSwitch()
            pane.resetForPaneSwitch(null)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            keyboard.pane = null
            pane.onEchoStalled = null
            pane.onGridRecorded = null
            terminalBackdrop?.let {
                if (it.terminalView === pane) {
                    it.terminalView = null
                    it.terminalCoordinates = null
                }
            }
            currentKeyboard.value(null)
        }
    }
}

/** Sends what the emulator produces, and reports its grid, through the screen's callbacks. */
private fun bind(
    session: TerminalSession,
    input: InputBatcher,
    typed: State<(ByteArray, () -> Unit) -> Boolean>,
    resize: State<(Int, Int, Int, Int) -> Unit>,
    rawInput: (ByteArray) -> Unit,
    onLocalInput: (ByteArray) -> Unit,
    clipboardManager: ClipboardManager?,
    mainHandler: Handler,
    context: Context,
) {
    session.transport = object : TerminalSession.Transport {
        override fun sendInput(data: ByteArray) {
            if (typed.value(data, input::flush)) return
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
        override fun write(text: String): Boolean {
            if (clipboardManager == null || text.toByteArray(Charsets.UTF_8).size > MAX_CLIPBOARD_BYTES) {
                return false
            }
            mainHandler.post {
                val ok = runCatching {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("rex", text))
                }.isSuccess
                // Android 13+ already shows a system clipboard confirmation overlay.
                if (ok && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    toast(context, context.getString(R.string.toast_copied))
                }
            }
            return true
        }

        override fun read(): String? = runCatching {
            val clip = clipboardManager?.primaryClip ?: return@runCatching null
            if (clip.itemCount <= 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
        }.getOrNull()
    }
}

private const val MAX_CLIPBOARD_BYTES = 512 * 1024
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
        delay(PANE_WAIT_MS)
        waited = true
    }
    if (hasPreview && !waited) return
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = if (hasPreview) {
                Modifier
                    .floating(RoundedCornerShape(Radius.card))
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
                Spacer(Modifier.height(Space.s))
                Text(
                    stringResource(R.string.action_retry_now),
                    color = Colors.accent,
                    fontSize = TextStyles.label,
                    modifier = Modifier.clip(RoundedCornerShape(Radius.chip))
                        .clickable(onClick = onRetry)
                        .padding(horizontal = Space.m, vertical = Space.s),
                )
            }
        }
    }
}

/**
 * How long a pane may wait for its snapshot before it offers to try again. A pane with a long
 * scrollback arrives as several megabytes, which takes a while over a tunnel, so this waits long
 * enough not to call a slow picture a missing one.
 */
private const val PANE_WAIT_MS = 12_000L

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
        const val WINDOW_MS = 1_000L
    }
}

/**
 * Coalesces terminal input:
 * - [postImmediate] flushes at the end of the current Looper turn (0ms delay), keeping multi-step
 *   synchronous IME edits atomic without imposing a 16ms per-keystroke latency tax.
 * - [postGesture] batches continuous mouse-wheel reports over a single 16ms display frame.
 */
private class InputBatcher(private val send: (ByteArray) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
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
