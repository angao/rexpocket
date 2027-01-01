package me.leaver.rexpocket.terminal

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.SystemClock
import android.util.LruCache
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.DEFAULT_FONT_SIZE_SP
import me.leaver.rexpocket.data.MAX_FONT_SIZE_SP
import me.leaver.rexpocket.data.MIN_FONT_SIZE_SP
import me.leaver.rexpocket.data.clampFontSizeSp
import me.leaver.rexpocket.data.containsCjkFallback
import me.leaver.rexpocket.data.isCjkFallbackCodePoint
import me.leaver.rexpocket.singleThreadExecutor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws a [TerminalSession]'s screen and turns touches and keys into what its program reads.
 *
 * Everything on screen comes from libghostty-vt's render state ([TerminalFrame]); this view only
 * decides how a cell looks and what a gesture means: a drag scrolls the history - or, for a program
 * that asked for the mouse or that has the alternate screen, scrolls the program; a tap clicks for
 * a program that wants the mouse; a long press selects a word or opens the link under the finger;
 * two fingers change the font size.
 */
internal class TerminalView(context: Context) : View(context) {
    var session: TerminalSession? = null
        set(value) {
            if (field === value) return
            val previous = field
            field?.let {
                it.onChanged = null
                it.onScrollJump = null
            }
            field = value
            frameDirty.set(false)
            clearFrameMeta()
            resetTransientState()
            echoPredictor.clear()
            value?.let {
                it.onChanged = {
                    if (frameDirty.compareAndSet(false, true)) postInvalidateOnAnimation()
                }
                it.onScrollJump = {
                    scroller.forceFinished(true)
                    scrollRemainder = 0f
                }
                it.theme = theme
                it.cursorConfig = cursorConfig
                it.setFrameBuildsEnabled(isAttachedToWindow && windowVisibility == VISIBLE)
            }
            reportScrollState(false)
            lastReportedAlternateScreen = null
            invalidateGridCache()
            fitGrid()
            invalidate()
            onSessionChanged?.invoke(previous)
        }

    var onSessionChanged: ((previous: TerminalSession?) -> Unit)? = null
    var beforeTerminalGesture: (() -> Unit)? = null

    /** Called only when the cached GPU grid RenderNode is re-recorded (never on cursor blink). */
    var onGridRecorded: ((dirtyTopPx: Float, dirtyBottomPx: Float) -> Unit)? = null

    var theme: TerminalTheme =
        TerminalTheme(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF3366FF.toInt(), 0xFFCCCCCC.toInt())
        set(value) {
            if (field == value) return
            field = value
            session?.theme = value
            invalidateGridCache()
            invalidate()
        }

    var cursorConfig: TerminalCursorConfig = TerminalCursorConfig()
        set(value) {
            if (field == value) return
            field = value
            session?.cursorConfig = value
            resetBlink()
            invalidate()
        }

    var typeface: Typeface = Typeface.MONOSPACE
        set(value) {
            if (field === value) return
            field = value
            updatePrimaryTypeface()
            measureFont()
        }

    var cjkFallbackTypeface: Typeface? = null
        set(value) {
            if (field === value) return
            field = value
            updateCjkFallback()
            invalidateGridCache()
            invalidate()
        }

    var fontSizeSp: Float = DEFAULT_FONT_SIZE_SP
        set(value) {
            val next = clampFontSizeSp(value)
            if (field == next) return
            field = next
            measureFont()
        }

    /** The size the user pinched to, in sp. */
    var onFontSizeChanged: ((Float) -> Unit)? = null

    /** A web link or document path the user long-pressed. */
    var onLink: ((TerminalLink) -> Unit)? = null

    /** A web link the user tapped directly. */
    var onLinkTap: ((TerminalLink.Web) -> Unit)? = null

    /** A single tap when keyboard activation uses single-tap mode. */
    var onTap: (() -> Unit)? = null

    /** A double tap when keyboard activation uses double-tap mode. */
    var onDoubleTap: (() -> Unit)? = null
        set(value) {
            field = value
            if (value != null) {
                tapCandidate = false
                tapCount = 0
            }
        }

    /** A horizontal swipe; true when it went towards the next pane. */
    var onSwipe: ((forward: Boolean) -> Unit)? = null

    /** Reported when the lowest visible row with content or the cell height changes. */
    var onContentBoundsChanged: ((contentBottomRow: Int, cellHeightPx: Float, unscaledCellHeightPx: Float) -> Unit)? =
        null

    /** Reported when the user scrolls up into history or returns to the bottom. */
    var onScrollStateChanged: ((scrolledBack: Boolean) -> Unit)? = null

    /** Reported when the terminal enters or leaves the alternate screen buffer. */
    var onAlternateScreenChanged: ((alternateScreen: Boolean) -> Unit)? = null

    /**
     * Target bottom occlusion (in pixels) subtracted from the view height when computing the PTY
     * grid rows, allowing an owned alternate-screen TUI to resize above the soft keyboard without
     * shrinking the view bounds (which would trigger fit-scaling while the remote resize is in flight).
     */
    var bottomOccludedPx: Int = 0
        set(value) {
            val clamped = value.coerceAtLeast(0)
            if (field == clamped) return
            field = clamped
            fitGrid(immediate = true)
        }

    /** Current smoothed control-plane RTT in ms, used to gate adaptive local echo prediction. */
    var rttMsProvider: () -> Long = { 0L }

    /** Visual vertical translation applied by an ancestor graphicsLayer, used to position floating ActionMode. */
    var visualTranslationYProvider: () -> Float = { 0f }

    /** Called when local echo prediction times out without server confirmation so the caller can re-probe PTY echo. */
    var onEchoStalled: (() -> Unit)? = null

    /** Pure overlay predictor drawn on top of libghostty-vt frames when RTT is high. */
    private val echoPredictor = EchoPredictor().also {
        it.onEchoStalled = { post { onEchoStalled?.invoke() } }
    }

    private val predictionTick = Runnable {
        predictionScheduled = false
        invalidate()
    }
    private var predictionScheduled = false
    private var predictionDeadlineMs = Long.MAX_VALUE
    private var cursorBlinkOn = true
    private var textBlinkOn = true
    private var blinkScheduled = false
    private var terminalFocused = true
    private var lastBlinkCursorX = -1
    private var lastBlinkCursorY = -1
    private val cursorBlinkTick = Runnable {
        blinkScheduled = false
        cursorBlinkOn = !cursorBlinkOn
        textBlinkOn = !textBlinkOn
        invalidate()
    }

    private fun resetBlink() {
        removeCallbacks(cursorBlinkTick)
        blinkScheduled = false
        cursorBlinkOn = true
        textBlinkOn = true
    }

    private fun wakeCursor() {
        val frame = currentFrame()
        if (frame == null || !effectiveCursorBlinking(frame.cursorBlinking, cursorConfig) || composing.isNotEmpty()) {
            return
        }
        val active = blinkScheduled || !cursorBlinkOn
        // Keep textBlinkOn unchanged so typing/cursor motion never invalidates the cached GPU grid
        // when SGR-5 blinking cells are present on screen.
        removeCallbacks(cursorBlinkTick)
        blinkScheduled = false
        cursorBlinkOn = true
        if (active) invalidate()
    }

    fun onLocalInput(bytes: ByteArray) {
        val changed = echoPredictor.onInput(bytes, currentFrame(), SystemClock.uptimeMillis(), rttMsProvider())
        wakeCursor()
        if (changed) invalidate()
    }

    /** Cancels active local echo predictions when input is sent outside the soft IME (key bar, paste, compose). */
    fun clearEchoPrediction() {
        cancelPredictionTick()
        val hadPredictions = echoPredictor.hasPredictions
        echoPredictor.clear()
        if (hadPredictions) {
            wakeCursor()
            invalidate()
        }
    }

    val isAlternateScreen: Boolean get() = lastReportedAlternateScreen == true

    fun setRemoteEcho(enabled: Boolean) {
        echoPredictor.setRemoteEcho(enabled)
        if (!enabled) {
            post {
                if (echoPredictor.isRemoteEchoEnabled) return@post
                cancelPredictionTick()
                val hadPredictions = echoPredictor.hasPredictions
                echoPredictor.clear()
                if (hadPredictions) invalidate()
            }
        }
    }

    private fun cancelPredictionTick() {
        if (!predictionScheduled) return
        removeCallbacks(predictionTick)
        predictionScheduled = false
        predictionDeadlineMs = Long.MAX_VALUE
    }

    /** Updates focus state for DEC 1004 focus reporting and hollow-cursor rendering. */
    private fun setTerminalFocused(focused: Boolean) {
        if (terminalFocused == focused) return
        terminalFocused = focused
        resetBlink()
        session?.sendFocus(focused)
        invalidate()
    }

    private val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val bold = Paint(regular)
    private val italic = Paint(regular)
    private val boldItalic = Paint(regular)
    private val cjkRegular = Paint(regular)
    private val cjkBold = Paint(regular)
    private val cjkItalic = Paint(regular)
    private val cjkBoldItalic = Paint(regular)
    private val allTextPaints =
        arrayOf(regular, bold, italic, boldItalic, cjkRegular, cjkBold, cjkItalic, cjkBoldItalic)
    private val fill = Paint()
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val imageSource = Rect()
    private val imageTarget = RectF()

    private class BitmapEntry(val generation: Long, val bitmap: Bitmap, val bytes: Int)

    /** Bounded LRU of decoded Kitty bitmaps (32 MB), populated asynchronously off the main thread. */
    private val bitmaps = object : LruCache<Int, BitmapEntry>(MAX_BITMAP_CACHE_BYTES) {
        override fun sizeOf(key: Int, value: BitmapEntry): Int = value.bytes
        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: BitmapEntry, newValue: BitmapEntry?) {
            if (evicted && oldValue !== newValue && lastImageList?.any { it.id == key } == true) {
                evictedBitmaps.add(bitmapKey(key, oldValue.generation))
            }
        }
    }
    private val inflightBitmaps = HashSet<Long>()
    private val rejectedBitmaps = HashSet<Long>()
    private val evictedBitmaps = HashSet<Long>()
    private var lastImageList: List<TerminalImage>? = null
    private var bitmapEpoch = 0L
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val geometry = TerminalGeometry(density)

    private val frameDirty = AtomicBoolean(false)
    private var cellWidth = 1f
    private var cellHeight = 1f
    private var baseline = 0f
    private var lastReportedFrame: TerminalFrame? = null
    private var lastReportedBottomRow = Int.MIN_VALUE
    private var lastReportedCellHeight = -1f
    private var lastReportedUnscaledCellHeight = -1f
    private var lastReportedScrolledBack = false

    @Volatile
    private var lastReportedAlternateScreen: Boolean? = null

    // Open-addressed primitive table (keys > 0; 0L = empty) avoiding Long/Float boxing on every glyph.
    private val glyphCacheKeys = LongArray(GLYPH_CACHE_SLOTS)
    private val glyphCacheVals = FloatArray(GLYPH_CACHE_SLOTS)
    private var glyphCacheCount = 0

    private class GraphemeKey(
        var styleAndCjk: Int = 0,
        var chars: CharArray = CharArray(0),
        var length: Int = 0,
        var hash: Int = 0,
    ) {
        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is GraphemeKey || styleAndCjk != other.styleAndCjk || length != other.length ||
                hash != other.hash
            ) {
                return false
            }
            for (k in 0 until length) if (chars[k] != other.chars[k]) return false
            return true
        }

        fun copy(): GraphemeKey = GraphemeKey(styleAndCjk, chars.copyOf(length), length, hash)
    }

    private val graphemeBuf = StringBuilder(16)
    private val graphemeProbe = GraphemeKey()
    private val graphemeWidthCache = LruCache<GraphemeKey, Float>(256)
    private val scrollbarRect = RectF()
    private val gridNode = RenderNode("terminal-grid")
    private var dirtySpanTopPx = 0f
    private var dirtySpanBottomPx = 0f
    private var rowNodeMap = java.util.IdentityHashMap<TerminalFrame.Row, RenderNode>(64)
    private var nextRowNodeMap = java.util.IdentityHashMap<TerminalFrame.Row, RenderNode>(64)
    private val rowNodePool = ArrayDeque<RenderNode>(64)
    private var rowNodesColumns = 0
    private var rowNodesBlinkOn = true
    private var rowNodesBackground = 0
    private var rowNodesRemapDarkBg = false
    private var gridCacheFrame: TerminalFrame? = null
    private var gridCacheWidth = 0
    private var gridCacheHeight = 0
    private var gridCacheBlinkOn = true
    private var gridCacheRemapDarkBg = false
    private var gridNotifyPosted = false
    private var gridBackdropPopulated = false
    private var lastGridNotifyMs = 0L
    private var pendingDirtyTopPx = Float.POSITIVE_INFINITY
    private var pendingDirtyBottomPx = Float.NEGATIVE_INFINITY
    private val gridNotifyTick = Runnable {
        gridNotifyPosted = false
        lastGridNotifyMs = SystemClock.uptimeMillis()
        val top = pendingDirtyTopPx
        val bottom = pendingDirtyBottomPx
        pendingDirtyTopPx = Float.POSITIVE_INFINITY
        pendingDirtyBottomPx = Float.NEGATIVE_INFINITY
        if (top <= bottom) onGridRecorded?.invoke(top, bottom)
    }
    private var hasReportedMeta = false
    private var lastMetaFrame: TerminalFrame? = null
    private var lastMetaScale = 1f
    private var lastMetaCellHeight = 0f
    private var pendingClearSelection = false
    private var metaPosted = false
    private val frameMetaTick = Runnable {
        metaPosted = false
        if (pendingClearSelection) {
            pendingClearSelection = false
            clearSelection()
        }
        val f = lastMetaFrame
        if (f == null) {
            reportScrollState(false)
            reportAlternateScreen(false)
        } else {
            reportContentBounds(f, lastMetaScale)
            reportScrollState(!f.atBottom && !f.alternateScreen)
            reportAlternateScreen(f.alternateScreen)
        }
    }

    private fun clearFrameMeta() {
        removeCallbacks(frameMetaTick)
        metaPosted = false
        hasReportedMeta = false
        pendingClearSelection = false
        lastMetaFrame = null
        lastMetaCellHeight = 0f
    }

    private fun scheduleFrameMeta(frame: TerminalFrame?, scale: Float, clearSel: Boolean = false) {
        if (!clearSel && hasReportedMeta && frame === lastMetaFrame && scale == lastMetaScale &&
            cellHeight == lastMetaCellHeight
        ) {
            return
        }
        hasReportedMeta = true
        lastMetaFrame = frame
        lastMetaScale = scale
        lastMetaCellHeight = cellHeight
        if (clearSel) pendingClearSelection = true
        if (metaPosted) return
        metaPosted = true
        post(frameMetaTick)
    }

    private fun cancelGridNotify() {
        removeCallbacks(gridNotifyTick)
        gridNotifyPosted = false
        pendingDirtyTopPx = Float.POSITIVE_INFINITY
        pendingDirtyBottomPx = Float.NEGATIVE_INFINITY
    }

    private fun scheduleGridRecordedNotification(dirtyTopPx: Float, dirtyBottomPx: Float) {
        if (onGridRecorded == null || dirtyTopPx > dirtyBottomPx) return
        if (dirtyTopPx < pendingDirtyTopPx) pendingDirtyTopPx = dirtyTopPx
        if (dirtyBottomPx > pendingDirtyBottomPx) pendingDirtyBottomPx = dirtyBottomPx
        if (gridNotifyPosted) return
        gridNotifyPosted = true
        val elapsed = SystemClock.uptimeMillis() - lastGridNotifyMs
        if (elapsed >= GRID_NOTIFY_MIN_MS) {
            post(gridNotifyTick)
        } else {
            postDelayed(gridNotifyTick, GRID_NOTIFY_MIN_MS - elapsed)
        }
    }

    private fun discardGridDisplayList(notify: Boolean) {
        val hadDisplayList = if (gridNode.hasDisplayList()) {
            gridNode.discardDisplayList()
            true
        } else {
            false
        }
        for (node in rowNodeMap.values) {
            node.discardDisplayList()
            if (rowNodePool.size < MAX_ROW_NODE_POOL) rowNodePool.addLast(node)
        }
        rowNodeMap.clear()
        if (notify && (hadDisplayList || gridBackdropPopulated)) {
            gridBackdropPopulated = false
            scheduleGridRecordedNotification(0f, height.toFloat().coerceAtLeast(1f))
        }
    }

    private fun invalidateGridCache() {
        gridCacheFrame = null
        discardGridDisplayList(notify = false)
    }

    /** What the pane drew last, for the moment a session is being replaced and has nothing yet. */
    private var lastFrame: TerminalFrame? = null
    private var composing = ""
    private var selection: TerminalSelection? = null
    private var selectionMode: ActionMode? = null

    /** Which end of the selection a finger holds: its anchor, or the end that moves. */
    private var grabbedAnchor = false
    private var selectionDrag = false
    private var selectionTouchX = 0f
    private var edgeScrollDelta = 0
    private val edgeScrollTick = object : Runnable {
        override fun run() {
            val delta = edgeScrollDelta
            val current = selection
            val active = session
            if (!selectionDrag || delta == 0 || current == null || active == null) {
                stopEdgeScroll()
                return
            }
            if (active.scroll(delta)) lastScrollAt = SystemClock.uptimeMillis()
            val frame = active.latestFrame()
            if (frame == null) {
                stopEdgeScroll()
                return
            }
            lastFrame = frame
            val edgeRow = if (delta < 0) 0 else frame.rows - 1
            val (column, _) = cellAt(selectionTouchX, 0f, frame)
            current.move(frame, column, edgeRow, moveAnchor = grabbedAnchor)
            selectionMode?.invalidateContentRect()
            invalidate()
            if ((delta < 0 && frame.scrollOffset <= 0) || (delta > 0 && frame.atBottom)) {
                stopEdgeScroll()
                return
            }
            postDelayed(this, EDGE_SCROLL_TICK_MS)
        }
    }
    private var lastScrollAt = 0L
    private var scrollbarFadeScheduled = false
    private val scrollbarFadeTick = Runnable {
        scrollbarFadeScheduled = false
        invalidate()
    }
    private val glyphs = CharArray(512)

    private fun cancelScrollbarFade() {
        if (!scrollbarFadeScheduled) return
        removeCallbacks(scrollbarFadeTick)
        scrollbarFadeScheduled = false
    }

    // Touch
    private val scroller = OverScroller(context)
    private var flingLast = 0
    private var scrollRemainder = 0f
    private var axis = Axis.None
    private var downX = 0f
    private var downY = 0f
    private val swipeThreshold = SWIPE_DP * density
    private val handled = HashSet<Int>()

    private enum class Axis { None, Vertical, Horizontal }
    private enum class TouchOwner { Idle, Selection, Pinch, MouseDrag, Gesture }

    private var touchOwner = TouchOwner.Idle
    private var downPointerId = MotionEvent.INVALID_POINTER_ID
    private var mouseDragPointerId = MotionEvent.INVALID_POINTER_ID
    private var mouseDragCol = 0
    private var mouseDragRow = 0

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                scrollRemainder = 0f
                axis = Axis.None
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (axis == Axis.None && e1 != null) {
                    val dx = abs(e2.x - e1.x)
                    val dy = abs(e2.y - e1.y)
                    axis = if (dx > dy * HORIZONTAL_RATIO) Axis.Horizontal else Axis.Vertical
                }
                if (axis == Axis.Vertical) scrollByPixels(distanceY, e2.x, e2.y)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                // A fling over a program that reads the mouse or arrow keys would flood it with input.
                val frame = currentFrame() ?: return false
                if (axis != Axis.Vertical || frame.mouseTracking || frame.alternateScreen) return false
                val remainingRows = if (velocityY > 0f) {
                    frame.scrollOffset
                } else {
                    (frame.scrollTotal - frame.scrollVisible - frame.scrollOffset).coerceAtLeast(0)
                }
                if (remainingRows <= 0) return false
                val scaledCellHeight = (cellHeight * frameScale(frame)).coerceAtLeast(1f)
                val maxDist = (remainingRows.toFloat() * scaledCellHeight + scaledCellHeight)
                    .coerceAtMost(FLING_RANGE.toFloat()).roundToInt()
                val minY = if (velocityY > 0f) -maxDist else 0
                val maxY = if (velocityY > 0f) 0 else maxDist
                flingLast = 0
                scroller.fling(0, 0, 0, -velocityY.toInt(), 0, 0, minY, maxY)
                postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val frame = currentFrame()
                val active = session
                val tapWebLink = if (onLinkTap != null && frame != null) {
                    val (column, row) = cellAt(e.x, e.y, frame)
                    webLinkAt(frame, column, row)
                } else {
                    null
                }
                if (onDoubleTap == null && tapWebLink != null) {
                    tapCandidate = false
                    tapCount = 0
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onLinkTap?.invoke(tapWebLink)
                    return true
                }
                if (tapWebLink == null && frame != null && active != null && frame.mouseTracking && frame.atBottom) {
                    val (column, row) = cellAt(e.x, e.y, frame)
                    beforeTerminalGesture?.invoke()
                    active.sendRaw(active.encodeClick(column, row, cellWidth.roundToInt(), cellHeight.roundToInt()))
                }
                return performClick()
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (onDoubleTap == null || selection != null) return false
                val handler = onLinkTap ?: return false
                val frame = currentFrame() ?: return false
                val (column, row) = cellAt(e.x, e.y, frame)
                val link = webLinkAt(frame, column, row) ?: return false
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                handler(link)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                onDoubleTap?.invoke()
                return true
            }

            override fun onLongPress(e: MotionEvent) = longPress(e)
        },
    )

    private var pinchScale = 1f
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var tapCount = 0
    private var tapCandidate = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()

    private val pinch = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinchScale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val minFactor = MIN_FONT_SIZE_SP / fontSizeSp
                val maxFactor = MAX_FONT_SIZE_SP / fontSizeSp
                pinchScale = (pinchScale * detector.scaleFactor).coerceIn(minFactor, maxFactor)
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                val target = clampFontSizeSp(fontSizeSp * pinchScale)
                pinchScale = 1f
                if (target != fontSizeSp) {
                    fontSizeSp = target
                    onFontSizeChanged?.invoke(target)
                } else {
                    invalidate()
                }
            }
        },
    )

    init {
        // Typing goes through TerminalImeView, which sits under this view: its own input connection
        // would answer the keyboard with no text type at all.
        isFocusable = false
        isFocusableInTouchMode = false
        isLongClickable = true
        updatePrimaryTypeface()
        measureFont()
    }

    /**
     * True while a keyboard other than the screen's is attached. The pane then takes the focus - it
     * is not a text editor, so nothing raises the screen keyboard for it - and the keys a desk
     * keyboard sends come straight here, without a tap on the pane first.
     */
    var hardwareKeys: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            isFocusable = value
            isFocusableInTouchMode = value
            if (!value) clearFocus()
        }

    // ---- Layout ----------------------------------------------------------------------------

    private fun clearGlyphWidthCache() {
        graphemeWidthCache.evictAll()
        if (glyphCacheCount == 0) return
        glyphCacheKeys.fill(0L)
        glyphCacheCount = 0
    }

    private fun lookupGlyphWidth(key: Long): Float {
        val mask = GLYPH_CACHE_SLOTS - 1
        var slot = ((key xor (key ushr 16)).toInt() * -1640531527) and mask
        while (true) {
            val k = glyphCacheKeys[slot]
            if (k == key) return glyphCacheVals[slot]
            if (k == 0L) return -1f
            slot = (slot + 1) and mask
        }
    }

    private fun storeGlyphWidth(key: Long, width: Float) {
        if (glyphCacheCount >= GLYPH_CACHE_MAX_LOAD) clearGlyphWidthCache()
        val mask = GLYPH_CACHE_SLOTS - 1
        var slot = ((key xor (key ushr 16)).toInt() * -1640531527) and mask
        while (true) {
            val k = glyphCacheKeys[slot]
            if (k == 0L || k == key) {
                if (k == 0L) glyphCacheCount++
                glyphCacheKeys[slot] = key
                glyphCacheVals[slot] = width
                return
            }
            slot = (slot + 1) and mask
        }
    }

    private fun updatePrimaryTypeface() {
        regular.typeface = typeface
        bold.typeface = Typeface.create(typeface, Typeface.BOLD)
        italic.typeface = Typeface.create(typeface, Typeface.ITALIC)
        boldItalic.typeface = Typeface.create(typeface, Typeface.BOLD_ITALIC)
    }

    private fun updateCjkFallback() {
        clearGlyphWidthCache()
        val face = cjkFallbackTypeface ?: return
        cjkRegular.typeface = face
        cjkBold.typeface = Typeface.create(face, Typeface.BOLD)
        cjkItalic.typeface = Typeface.create(face, Typeface.ITALIC)
        cjkBoldItalic.typeface = Typeface.create(face, Typeface.BOLD_ITALIC)
    }

    private fun measureFont() {
        clearGlyphWidthCache()
        invalidateGridCache()
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics)
        for (paint in allTextPaints) paint.textSize = px
        cellWidth = regular.measureText("M").coerceAtLeast(1f)
        val metrics = regular.fontMetrics
        cellHeight = ceil(metrics.descent - metrics.ascent).coerceAtLeast(1f)
        baseline = -metrics.ascent
        clearSelection()
        fitGrid()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clearSelection()
        fitGrid()
        invalidate()
    }

    private fun fitGrid(immediate: Boolean = false) {
        val active = session ?: return
        if (width <= 0 || height <= 0) return
        val columns = max(1, floor(width / cellWidth).toInt())
        val visibleHeight = (height - bottomOccludedPx).coerceAtLeast(cellHeight.roundToInt())
        val rows = max(1, floor(visibleHeight / cellHeight).toInt())
        active.resize(columns, rows, cellWidth.roundToInt(), cellHeight.roundToInt(), immediate = immediate)
    }

    private fun frameScale(frame: TerminalFrame): Float =
        frameScaleFor(width, height, frame.columns, frame.rows, cellWidth, cellHeight)

    private fun reportContentBounds(frame: TerminalFrame, scale: Float) {
        val callback = onContentBoundsChanged ?: return
        val effectiveCellHeight = cellHeight * scale
        if (frame === lastReportedFrame &&
            effectiveCellHeight == lastReportedCellHeight &&
            cellHeight == lastReportedUnscaledCellHeight
        ) {
            return
        }
        lastReportedFrame = frame
        val bottomRow = frame.contentBottomRow()
        if (bottomRow == lastReportedBottomRow &&
            effectiveCellHeight == lastReportedCellHeight &&
            cellHeight == lastReportedUnscaledCellHeight
        ) {
            return
        }
        lastReportedBottomRow = bottomRow
        lastReportedCellHeight = effectiveCellHeight
        lastReportedUnscaledCellHeight = cellHeight
        callback(bottomRow, effectiveCellHeight, cellHeight)
    }

    private fun reportScrollState(scrolledBack: Boolean) {
        if (scrolledBack == lastReportedScrolledBack) return
        lastReportedScrolledBack = scrolledBack
        onScrollStateChanged?.invoke(scrolledBack)
    }

    private fun reportAlternateScreen(alternateScreen: Boolean) {
        if (alternateScreen == lastReportedAlternateScreen) return
        if (alternateScreen) scroller.forceFinished(true)
        if (lastReportedAlternateScreen != null && selection != null) clearSelection()
        lastReportedAlternateScreen = alternateScreen
        onAlternateScreenChanged?.invoke(alternateScreen)
    }

    /** Last rendered frame shown until the first live frame of a newly attached session arrives. */
    var previewFrame: TerminalFrame? = null
        set(value) {
            if (field === value) return
            field = value
            if (session == null && lastFrame == null) {
                invalidateGridCache()
                invalidate()
            }
        }

    /** Most recent authoritative frame drawn by this view, for instant warm-switch previews. */
    fun snapshotFrame(): TerminalFrame? = session?.latestFrame() ?: lastFrame

    /** Releases cached bitmaps and offscreen display lists under memory pressure. */
    fun trimMemory() {
        dropBitmaps()
        discardGridDisplayList(notify = false)
        gridCacheFrame = null
    }

    /** Replays the hardware-cached terminal cell grid into a Liquid Glass backdrop canvas. */
    fun drawGridForBackdrop(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated) return
        if (gridNode.hasDisplayList()) canvas.drawRenderNode(gridNode)
    }

    private fun resetTransientState() {
        clearSelection()
        cancelPredictionTick()
        cancelScrollbarFade()
        resetBlink()
        lastBlinkCursorX = -1
        lastBlinkCursorY = -1
        pinchScale = 1f
        tapCandidate = false
        tapCount = 0
        downPointerId = MotionEvent.INVALID_POINTER_ID
        mouseDragPointerId = MotionEvent.INVALID_POINTER_ID
        touchOwner = TouchOwner.Idle
        // Image ids belong to one emulator; a new session's image 1 is another picture.
        dropBitmaps()
    }

    /** Clears per-pane visual, echo-prediction, and gesture state when reusing this view for a different pane. */
    fun resetForPaneSwitch() {
        val hadSession = session != null
        session = null
        cancelGridNotify()
        if (!hadSession) {
            clearFrameMeta()
            resetTransientState()
            invalidateGridCache()
        }
        echoPredictor.reset()
        lastFrame = null
        previewFrame = null
        lastReportedFrame = null
        lastReportedBottomRow = Int.MIN_VALUE
        lastReportedCellHeight = -1f
        lastReportedUnscaledCellHeight = -1f
        lastScrollAt = 0L
        scroller.forceFinished(true)
        flingLast = 0
        scrollRemainder = 0f
        axis = Axis.None
        handled.clear()
        composing = ""
        if (!hadSession) invalidate()
    }

    private fun currentFrame(): TerminalFrame? {
        val frame = session?.latestFrame()
        if (frame != null) lastFrame = frame
        return frame ?: lastFrame ?: previewFrame
    }

    private fun cellAt(x: Float, y: Float, frame: TerminalFrame? = currentFrame()): Pair<Int, Int> {
        val scale = frame?.let(::frameScale) ?: 1f
        val column = floor(x / (cellWidth * scale)).toInt().coerceIn(0, (frame?.columns ?: 1) - 1)
        val row = floor(y / (cellHeight * scale)).toInt().coerceIn(0, (frame?.rows ?: 1) - 1)
        return column to row
    }

    // ---- Drawing ---------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        frameDirty.set(false)
        val frame = currentFrame()
        if (frame == null) {
            discardGridDisplayList(notify = true)
            canvas.drawColor(theme.background)
            resetBlink()
            scheduleFrameMeta(null, 1f)
            return
        }
        val prevMeta = lastMetaFrame
        val resized = prevMeta != null && (frame.columns != prevMeta.columns || frame.rows != prevMeta.rows)
        val scale = frameScale(frame)
        scheduleFrameMeta(frame, scale, clearSel = selection != null && resized)
        val columns = if (scale < 1f) frame.columns else min(frame.columns, ceil(width / cellWidth).toInt())
        val rows = if (scale < 1f) frame.rows else min(frame.rows, ceil(height / cellHeight).toInt())
        val images = frame.images
        if (images !== lastImageList) {
            lastImageList = images
            evictedBitmaps.clear()
        }

        // Apply temporary visual zoom during pinch without discarding the RenderNode or resizing PTY.
        val zooming = pinchScale != 1f
        if (zooming) {
            canvas.drawColor(frame.background)
            canvas.save()
            canvas.scale(pinchScale, pinchScale)
        }

        // Resolve cursor position and blink visibility before checking blinkDirty/drawing the grid
        // so SGR 5 blinking cells never stay hidden when unfocusing or moving the cursor during blink-off.
        val hasLiveCursor = selection == null && session != null
        val cursorShouldBlink = effectiveCursorBlinking(frame.cursorBlinking, cursorConfig) && composing.isEmpty()
        val nowMs = SystemClock.uptimeMillis()
        val srttMs = if (hasLiveCursor) rttMsProvider() else 0L
        if (hasLiveCursor) echoPredictor.reconcile(frame, nowMs, srttMs)
        val usePredicted = hasLiveCursor && echoPredictor.hasPredictions &&
            echoPredictor.cursorX in 0 until frame.columns &&
            echoPredictor.cursorY in 0 until frame.rows
        val cursorX = when {
            !hasLiveCursor -> -1
            usePredicted -> echoPredictor.cursorX
            frame.cursorX in 0 until frame.columns && frame.cursorY in 0 until frame.rows -> frame.cursorX
            else -> -1
        }
        val cursorY = when {
            cursorX < 0 -> -1
            usePredicted -> echoPredictor.cursorY
            else -> frame.cursorY
        }
        val cursorVisible = cursorX >= 0
        val needBlink = ((cursorVisible && cursorShouldBlink) || frame.hasBlinkingCells) &&
            isAttachedToWindow && windowVisibility == VISIBLE && terminalFocused
        if (!needBlink) {
            resetBlink()
        } else if (cursorVisible && (cursorX != lastBlinkCursorX || cursorY != lastBlinkCursorY)) {
            lastBlinkCursorX = cursorX
            lastBlinkCursorY = cursorY
            if (cursorShouldBlink) {
                removeCallbacks(cursorBlinkTick)
                blinkScheduled = false
                cursorBlinkOn = true
            }
        }

        // Reuse a hardware RenderNode for the static cell grid (including Kitty images) so cursor
        // blinks, selection drags, scrollbar fades, and local echo replay on the GPU and floating
        // Liquid Glass pills keep live refraction.
        val canUseGridCache = canvas.isHardwareAccelerated &&
            width > 0 && height > 0
        val blinkDirty = frame.hasBlinkingCells && gridCacheBlinkOn != textBlinkOn
        if (canUseGridCache) {
            val node = gridNode
            val prev = gridCacheFrame
            if (!frame.hasSameGridAs(prev) ||
                gridCacheWidth != width ||
                gridCacheHeight != height ||
                blinkDirty ||
                !node.hasDisplayList()
            ) {
                val remapDarkBg = TerminalColorContrast.shouldRemapDarkSurfaces(frame, rows, columns)
                computeDirtySpanPx(
                    prev,
                    frame,
                    rows,
                    scale,
                    blinkDirty || remapDarkBg != gridCacheRemapDarkBg,
                    node.hasDisplayList(),
                )
                node.setPosition(0, 0, width, height)
                val rec = node.beginRecording(width, height)
                try {
                    drawGrid(rec, frame, images, rows, columns, scale, remapDarkBg)
                } finally {
                    node.endRecording()
                }
                gridCacheFrame = frame
                gridCacheWidth = width
                gridCacheHeight = height
                gridCacheBlinkOn = textBlinkOn
                gridCacheRemapDarkBg = remapDarkBg
                gridBackdropPopulated = true
                scheduleGridRecordedNotification(dirtySpanTopPx, dirtySpanBottomPx)
            }
            canvas.drawRenderNode(node)
        } else {
            val remapDarkBg = TerminalColorContrast.shouldRemapDarkSurfaces(frame, rows, columns)
            drawGrid(canvas, frame, images, rows, columns, scale, remapDarkBg)
        }

        canvas.withScale(scale) {
            selection?.let { drawSelectionOverlay(canvas, frame, it, rows, columns) }
            if (hasLiveCursor) {
                drawPredictedEcho(canvas, frame)
                if (cursorVisible) drawCursor(canvas, frame, cursorX, cursorY, cursorShouldBlink, scale)
                val delayMs = echoPredictor.nextExpiryDelayMs(nowMs, srttMs)
                if (delayMs > 0L) {
                    val deadlineMs = nowMs + delayMs
                    if (!predictionScheduled || deadlineMs < predictionDeadlineMs) {
                        if (predictionScheduled) removeCallbacks(predictionTick)
                        predictionScheduled = true
                        predictionDeadlineMs = deadlineMs
                        postDelayed(predictionTick, delayMs)
                    }
                } else {
                    cancelPredictionTick()
                }
            } else {
                cancelPredictionTick()
            }
            if (needBlink && !blinkScheduled) {
                blinkScheduled = true
                postDelayed(cursorBlinkTick, CURSOR_BLINK_MS)
            }
            drawHandles(canvas, frame)
        }
        if (zooming) canvas.restore()
        drawScrollbar(canvas, frame, nowMs)
    }

    private fun computeDirtySpanPx(
        prev: TerminalFrame?,
        frame: TerminalFrame,
        rows: Int,
        scale: Float,
        fullDirty: Boolean,
        hasDisplayList: Boolean,
    ) {
        val fullBottom = height.toFloat().coerceAtLeast(1f)
        if (prev == null ||
            !hasDisplayList ||
            fullDirty ||
            gridCacheWidth != width ||
            gridCacheHeight != height ||
            prev.columns != frame.columns ||
            prev.rows != frame.rows ||
            prev.background != frame.background ||
            prev.images != frame.images ||
            (
                frame.images.isNotEmpty() &&
                    (prev.cellWidthPx != frame.cellWidthPx || prev.cellHeightPx != frame.cellHeightPx)
                )
        ) {
            dirtySpanTopPx = 0f
            dirtySpanBottomPx = fullBottom
            return
        }
        var minRow = rows
        var maxRow = -1
        for (r in 0 until rows) {
            if (frame.row(r) !== prev.row(r)) {
                if (r < minRow) minRow = r
                maxRow = r
            }
        }
        if (maxRow < minRow) {
            dirtySpanTopPx = 1f
            dirtySpanBottomPx = 0f
            return
        }
        val scaledCellH = cellHeight * scale
        dirtySpanTopPx = minRow * scaledCellH
        dirtySpanBottomPx = min(fullBottom, (maxRow + 1) * scaledCellH)
    }

    private fun drawGrid(
        canvas: Canvas,
        frame: TerminalFrame,
        images: List<TerminalImage>,
        rows: Int,
        columns: Int,
        scale: Float,
        remapDarkBg: Boolean,
    ) {
        canvas.drawColor(frame.background)
        val useRowCache = canvas.isHardwareAccelerated && rows > 0 && columns > 0
        var wrappedTop = -1
        var wrappedBottom = -1
        var wrappedMasks: Array<BooleanArray?>? = null
        fun wrappedWebLinks(row: Int): BooleanArray? {
            if (row !in wrappedTop..wrappedBottom) {
                var top = row
                while (top > 0 && frame.wrapped(top - 1)) top--
                var bottom = row
                while (bottom < frame.rows - 1 && frame.wrapped(bottom)) bottom++
                wrappedTop = top
                wrappedBottom = bottom
                wrappedMasks = TerminalLinks.webUrlColumnsForLogicalLine(frame, top, bottom)
            }
            return wrappedMasks?.get(row - wrappedTop)
        }
        canvas.withScale(scale) {
            drawImages(canvas, frame, images, TerminalImage.LAYER_BELOW_BACKGROUND)
            for (row in 0 until rows) drawBackgrounds(canvas, frame, row, columns, remapDarkBg)
            drawImages(canvas, frame, images, TerminalImage.LAYER_BELOW_TEXT)
            if (useRowCache) {
                val rowW = ceil(columns * cellWidth).toInt().coerceAtLeast(1)
                val rowH = ceil(cellHeight).toInt().coerceAtLeast(1)
                val blinkChanged = rowNodesBlinkOn != textBlinkOn
                if (rowNodesColumns != columns ||
                    rowNodesBackground != frame.background ||
                    rowNodesRemapDarkBg != remapDarkBg
                ) {
                    for (node in rowNodeMap.values) {
                        node.discardDisplayList()
                        if (rowNodePool.size < MAX_ROW_NODE_POOL) rowNodePool.addLast(node)
                    }
                    rowNodeMap.clear()
                }
                nextRowNodeMap.clear()
                for (row in 0 until rows) {
                    val rowData = frame.row(row)
                    if (rowData.textUsed == 0 && !rowData.hasDecorations) continue
                    val top = row * cellHeight
                    val wrappedNeighbor = frame.wrapped(row) || (row > 0 && frame.wrapped(row - 1))
                    if (wrappedNeighbor) {
                        // Soft-wrapped rows cannot reuse per-row RenderNodes across frames because
                        // adjacent rows affect URL spans; draw directly into gridNode without pooling churn.
                        val webLinks = if (rowData.textUsed > 0) wrappedWebLinks(row) else null
                        drawText(
                            canvas,
                            frame,
                            row,
                            columns,
                            top = top,
                            remapDarkBg = remapDarkBg,
                            webLinkColumns = webLinks,
                        )
                        continue
                    }
                    val existing = nextRowNodeMap[rowData]
                    val node = if (existing != null) {
                        existing
                    } else {
                        val cached = rowNodeMap.remove(rowData)
                        val validCached = cached != null &&
                            !(blinkChanged && rowData.hasBlinkingCells) &&
                            cached.hasDisplayList()
                        if (validCached) {
                            nextRowNodeMap[rowData] = cached
                            cached
                        } else {
                            val target = cached
                                ?: rowNodePool.removeLastOrNull()
                                ?: RenderNode("terminal-row").also { it.setClipToBounds(false) }
                            target.setPosition(0, 0, rowW, rowH)
                            val rec = target.beginRecording(rowW, rowH)
                            try {
                                val webLinks = if (rowData.textUsed >
                                    0
                                ) {
                                    TerminalLinks.webUrlColumnsForRow(frame, row)
                                } else {
                                    null
                                }
                                drawText(
                                    rec,
                                    frame,
                                    row,
                                    columns,
                                    top = 0f,
                                    remapDarkBg = remapDarkBg,
                                    webLinkColumns = webLinks,
                                )
                            } finally {
                                target.endRecording()
                            }
                            nextRowNodeMap[rowData] = target
                            target
                        }
                    }
                    canvas.withTranslation(0f, top) {
                        drawRenderNode(node)
                    }
                }
                val maxPool = min(rows + 8, MAX_ROW_NODE_POOL)
                for (unused in rowNodeMap.values) {
                    unused.discardDisplayList()
                    if (rowNodePool.size < maxPool) rowNodePool.addLast(unused)
                }
                rowNodeMap.clear()
                val swap = rowNodeMap
                rowNodeMap = nextRowNodeMap
                nextRowNodeMap = swap
                rowNodesColumns = columns
                rowNodesBlinkOn = textBlinkOn
                rowNodesBackground = frame.background
                rowNodesRemapDarkBg = remapDarkBg
            } else {
                for (row in 0 until rows) {
                    val rowData = frame.row(row)
                    if (rowData.textUsed != 0 || rowData.hasDecorations) {
                        val webLinks = if (rowData.textUsed > 0) {
                            if (frame.wrapped(row) || (row > 0 && frame.wrapped(row - 1))) {
                                wrappedWebLinks(row)
                            } else {
                                TerminalLinks.webUrlColumnsForRow(frame, row)
                            }
                        } else {
                            null
                        }
                        drawText(
                            canvas,
                            frame,
                            row,
                            columns,
                            top = row * cellHeight,
                            remapDarkBg = remapDarkBg,
                            webLinkColumns = webLinks,
                        )
                    }
                }
            }
            drawImages(canvas, frame, images, TerminalImage.LAYER_ABOVE_TEXT)
        }
    }

    private fun drawSelectionOverlay(
        canvas: Canvas,
        frame: TerminalFrame,
        sel: TerminalSelection,
        rows: Int,
        columns: Int,
    ) {
        val from = sel.first
        val to = sel.last
        val selStartRow = from.screenRow - frame.scrollOffset
        val selEndRow = to.screenRow - frame.scrollOffset
        if (selStartRow > selEndRow) return
        val selStartCol = from.column
        val selEndColExcl = sel.endColumn(to, frame)
        val fromRow = selStartRow.coerceAtLeast(0)
        val toRow = selEndRow.coerceAtMost(rows - 1)
        val selBg = theme.selection
        val selFg = theme.selectionForeground
        var wrappedTop = -1
        var wrappedBottom = -1
        var wrappedMasks: Array<BooleanArray?>? = null
        for (row in fromRow..toRow) {
            val start = (if (row == selStartRow) selStartCol else 0).coerceIn(0, columns)
            val end = (if (row == selEndRow) selEndColExcl else columns).coerceIn(start, columns)
            if (start >= end) continue
            val top = row * cellHeight
            drawCellRect(canvas, start, end, top, top + cellHeight, selBg)
            val rowData = frame.row(row)
            val flagsArr = rowData.flags
            for (col in start until end) {
                if (rowData.width(col) == 0) continue
                val f = flagsArr[col]
                if (rowData.isBlank(col)) continue
                if (!isCellHidden(f)) drawGlyph(canvas, rowData, col, top, selFg)
            }
            val webLinkCols = if (rowData.textUsed > 0) {
                if (frame.wrapped(row) || (row > 0 && frame.wrapped(row - 1))) {
                    if (row !in wrappedTop..wrappedBottom) {
                        var t = row
                        while (t > 0 && frame.wrapped(t - 1)) t--
                        var b = row
                        while (b < frame.rows - 1 && frame.wrapped(b)) b++
                        wrappedTop = t
                        wrappedBottom = b
                        wrappedMasks = TerminalLinks.webUrlColumnsForLogicalLine(frame, t, b)
                    }
                    wrappedMasks?.get(row - wrappedTop)
                } else {
                    TerminalLinks.webUrlColumnsForRow(frame, row)
                }
            } else {
                null
            }
            if (rowData.hasDecorations || webLinkCols != null) {
                drawRowDecorations(
                    canvas,
                    frame,
                    row,
                    start,
                    end,
                    overrideColor = selFg,
                    top = top,
                    webLinkColumns = webLinkCols,
                )
            }
        }
    }

    private fun drawPredictedEcho(canvas: Canvas, frame: TerminalFrame) {
        if (!echoPredictor.hasPredictions) return
        val cells = echoPredictor.cells()
        regular.color = frame.foreground
        regular.alpha = PREDICTION_ALPHA
        stroke.color = frame.foreground
        stroke.alpha = PREDICTION_UNDERLINE_ALPHA
        stroke.strokeWidth = density.coerceAtLeast(1f)
        fill.color = frame.background
        for (cell in cells) {
            if (cell.column !in 0 until frame.columns || cell.row !in 0 until frame.rows) continue
            val left = x(cell.column)
            val top = cell.row * cellHeight
            canvas.drawRect(left, top, left + cellWidth, top + cellHeight, fill)
            glyphs[0] = cell.ch
            canvas.drawText(glyphs, 0, 1, left, top + baseline, regular)
            canvas.drawLine(left, top + baseline + 2f, left + cellWidth, top + baseline + 2f, stroke)
        }
        regular.alpha = 255
        stroke.alpha = 255
    }

    /**
     * The Kitty images of one layer, in z order. Their rectangles are in the terminal's pixels; the
     * pane's own cells can differ from those by rounding, or for the moment a desktop-sized snapshot
     * is on screen before the resize lands, so they are scaled cell for cell. Clipped to the view: an
     * image can start above it or run past its edge.
     */
    private fun drawImages(canvas: Canvas, frame: TerminalFrame, images: List<TerminalImage>, layer: Int) {
        if (images.isEmpty() || frame.cellWidthPx <= 0 || frame.cellHeightPx <= 0) return
        val scaleX = cellWidth / frame.cellWidthPx
        val scaleY = cellHeight / frame.cellHeightPx
        for (image in images) {
            if (image.layer != layer || image.width <= 0 || image.height <= 0) continue
            val bitmap = bitmapFor(image) ?: continue
            val sw = if (image.sourceWidth > 0) image.sourceWidth else bitmap.width
            val sh = if (image.sourceHeight > 0) image.sourceHeight else bitmap.height
            imageSource.set(image.sourceX, image.sourceY, image.sourceX + sw, image.sourceY + sh)
            val left = (image.column * frame.cellWidthPx + image.offsetX) * scaleX
            val top = (image.row * frame.cellHeightPx + image.offsetY) * scaleY
            imageTarget.set(left, top, left + image.width * scaleX, top + image.height * scaleY)
            canvas.drawBitmap(bitmap, imageSource, imageTarget, imagePaint)
        }
    }

    private fun bitmapKey(id: Int, generation: Long): Long = (id.toLong() shl 32) xor generation

    private fun bitmapFor(image: TerminalImage): Bitmap? {
        bitmaps.get(image.id)?.let { entry -> if (entry.generation == image.generation) return entry.bitmap }
        val active = session ?: return null
        val key = bitmapKey(image.id, image.generation)
        if (key in rejectedBitmaps || key in evictedBitmaps) return null
        if (!inflightBitmaps.add(key)) return null
        val id = image.id
        val gen = image.generation
        val epoch = bitmapEpoch
        bitmapExecutor.execute {
            val result = active.loadImage(id)
            val bitmap = (result as? TerminalSession.ImageLoad.Ready)?.pixels?.let {
                runCatching {
                    Bitmap.createBitmap(it.argb, 0, it.width, it.width, it.height, Bitmap.Config.ARGB_8888)
                }.getOrNull()
            }
            post {
                if (epoch != bitmapEpoch) return@post
                inflightBitmaps.remove(key)
                if (session !== active || !isAttachedToWindow) return@post
                if (result is TerminalSession.ImageLoad.Rejected) {
                    rejectedBitmaps.add(key)
                    return@post
                }
                if (bitmap == null) return@post
                if (lastImageList?.none { it.id == id && it.generation == gen } != false) return@post
                val bytes = bitmap.allocationByteCount.coerceAtLeast(1)
                if (bytes <= MAX_BITMAP_CACHE_BYTES) {
                    bitmaps.put(id, BitmapEntry(gen, bitmap, bytes))
                    // Only gridNode draws images; leave text rowNodes warm.
                    gridCacheFrame = null
                    invalidate()
                } else {
                    rejectedBitmaps.add(key)
                }
            }
        }
        return null
    }

    private fun dropBitmaps() {
        bitmapEpoch++
        inflightBitmaps.clear()
        rejectedBitmaps.clear()
        evictedBitmaps.clear()
        lastImageList = null
        bitmaps.evictAll()
    }

    fun selectedText(): String {
        val s = selection ?: return ""
        val from = s.first
        val to = s.last
        return session?.formatSelection(from.column, from.screenRow, to.column, to.screenRow)
            ?: currentFrame()?.let(s::text).orEmpty()
    }

    private fun x(column: Int): Float = column * cellWidth

    private inline fun Canvas.withScale(scale: Float, block: () -> Unit) {
        val scaled = scale < 1f
        if (scaled) {
            save()
            scale(scale, scale)
        }
        try {
            block()
        } finally {
            if (scaled) restore()
        }
    }

    private fun drawCellRect(canvas: Canvas, start: Int, end: Int, top: Float, bottom: Float, color: Int) {
        fill.color = color
        canvas.drawRect(x(start).roundToInt().toFloat(), top, x(end).roundToInt().toFloat(), bottom, fill)
    }

    private fun flushGlyphRun(canvas: Canvas, runStart: Int, runLength: Int, runKey: Int, runColor: Int, y: Float) {
        canvas.drawTextRun(glyphs, 0, runLength, 0, runLength, x(runStart), y, false, styledPaint(runKey, runColor))
    }

    private fun styledPaint(flags: Int, color: Int, cjk: Boolean = false): Paint = paintFor(flags, cjk).also {
        it.color = color
        it.alpha = if (flags and TerminalFrame.FLAG_FAINT != 0) FAINT_ALPHA else 255
    }

    private inline fun drawClippedIfWide(
        canvas: Canvas,
        left: Float,
        top: Float,
        y: Float,
        allowed: Float,
        advance: Float,
        draw: () -> Unit,
    ) {
        if (advance > allowed * 1.02f) {
            canvas.withClip(left, top, left + allowed, top + cellHeight) {
                scale(allowed / advance, 1f, left, y)
                draw()
            }
        } else {
            draw()
        }
    }

    private fun resolveCellBg(frame: TerminalFrame, flags: Int, fg: Int, bg: Int, remapDarkBg: Boolean): Int = when {
        flags and TerminalFrame.FLAG_INVERSE != 0 -> fg
        flags and TerminalFrame.FLAG_BG_DEFAULT != 0 -> frame.background
        else -> TerminalColorContrast.adaptBackground(bg, remapDarkBg)
    }

    private fun drawBackgrounds(canvas: Canvas, frame: TerminalFrame, row: Int, columns: Int, remapDarkBg: Boolean) {
        val rowData = frame.row(row)
        if (!rowData.hasBackground) return
        val top = row * cellHeight
        val bottom = top + cellHeight
        val flagsArr = rowData.flags
        val fgArr = rowData.fg
        val bgArr = rowData.bg
        var start = 0
        var end = 0
        var color = 0
        var open = false
        for (column in 0 until columns) {
            val f = flagsArr[column]
            val hasColor: Boolean
            val nextColor: Int
            when {
                f and TerminalFrame.FLAG_INVERSE != 0 -> {
                    hasColor = true
                    nextColor = fgArr[column]
                }

                f and TerminalFrame.FLAG_BG_DEFAULT != 0 -> {
                    hasColor = false
                    nextColor = 0
                }

                else -> {
                    hasColor = true
                    nextColor = TerminalColorContrast.adaptBackground(bgArr[column], remapDarkBg)
                }
            }
            if (!hasColor) {
                if (open) {
                    drawCellRect(canvas, start, end, top, bottom, color)
                    open = false
                }
            } else if (open && nextColor == color) {
                end = column + 1
            } else {
                if (open) drawCellRect(canvas, start, end, top, bottom, color)
                start = column
                end = column + 1
                color = nextColor
                open = true
            }
        }
        if (open) drawCellRect(canvas, start, end, top, bottom, color)
    }

    private fun paintFor(flags: Int, cjk: Boolean = false): Paint {
        val base = if (cjk && cjkFallbackTypeface != null) 4 else 0
        val boldBit = if (flags and TerminalFrame.FLAG_BOLD != 0) 1 else 0
        val italicBit = if (flags and TerminalFrame.FLAG_ITALIC != 0) 2 else 0
        return allTextPaints[base + boldBit + italicBit]
    }

    private fun drawText(
        canvas: Canvas,
        frame: TerminalFrame,
        row: Int,
        columns: Int,
        top: Float,
        remapDarkBg: Boolean,
        webLinkColumns: BooleanArray? = null,
    ) {
        val y = top + baseline
        val rowData = frame.row(row)
        val flagsArr = rowData.flags
        val fgArr = rowData.fg
        val bgArr = rowData.bg
        var runStart = -1
        var runLength = 0
        var runKey = 0
        var runColor = 0
        var hasCachedColor = false
        var cachedRawFg = 0
        var cachedRawBg = 0
        var cachedColorFlags = 0
        var cachedAdaptedColor = 0

        if (rowData.textUsed > 0) {
            for (column in 0 until columns) {
                val width = rowData.width(column)
                if (width == 0) continue
                val flags = flagsArr[column]
                val invisible = isCellHidden(flags)
                val blank = rowData.isBlank(column)
                val rawFg = fgArr[column]
                val rawBg = bgArr[column]
                val colorFlags = flags and (
                    TerminalFrame.FLAG_INVERSE or TerminalFrame.FLAG_BG_DEFAULT or TerminalFrame.FLAG_FAINT
                    )
                val color = if (!invisible && !blank) {
                    if (hasCachedColor && rawFg == cachedRawFg && rawBg == cachedRawBg &&
                        colorFlags == cachedColorFlags
                    ) {
                        cachedAdaptedColor
                    } else {
                        val effectiveFg = if (flags and TerminalFrame.FLAG_INVERSE != 0) rawBg else rawFg
                        val effectiveBg = resolveCellBg(frame, flags, rawFg, rawBg, remapDarkBg)
                        val adapted = TerminalColorContrast.adaptForeground(
                            effectiveFg,
                            effectiveBg,
                            faint = flags and TerminalFrame.FLAG_FAINT != 0,
                            faintAlpha = FAINT_ALPHA,
                        )
                        hasCachedColor = true
                        cachedRawFg = rawFg
                        cachedRawBg = rawBg
                        cachedColorFlags = colorFlags
                        cachedAdaptedColor = adapted
                        adapted
                    }
                } else {
                    0
                }
                val point = rowData.singleCodePoint(column)
                val key = flags and (TerminalFrame.FLAG_BOLD or TerminalFrame.FLAG_ITALIC or TerminalFrame.FLAG_FAINT)

                // Batch printable ASCII (including spaces inside an open matching run) into one drawText call.
                val isSpace = blank && width == 1
                val isAscii = !invisible && !blank && width == 1 && point in ' '.code + 1..'~'.code
                val continues = runLength in 1 until glyphs.size &&
                    key == runKey && column == runStart + runLength && (isSpace || color == runColor)
                if (isAscii || (isSpace && continues)) {
                    if (!continues) {
                        if (runLength > 0) {
                            flushGlyphRun(canvas, runStart, runLength, runKey, runColor, y)
                            runLength = 0
                        }
                        runStart = column
                        runKey = key
                        runColor = color
                    }
                    glyphs[runLength++] = if (isSpace) ' ' else point.toChar()
                } else {
                    if (runLength > 0) {
                        flushGlyphRun(canvas, runStart, runLength, runKey, runColor, y)
                        runLength = 0
                    }
                    if (!invisible && !blank) drawGlyph(canvas, rowData, column, top, color)
                }
            }
            if (runLength > 0) flushGlyphRun(canvas, runStart, runLength, runKey, runColor, y)
        }
        if (rowData.hasDecorations || webLinkColumns != null) {
            drawRowDecorations(
                canvas,
                frame,
                row,
                0,
                columns,
                overrideColor = null,
                top = top,
                webLinkColumns = webLinkColumns,
                remapDarkBg = remapDarkBg,
            )
        }
    }

    private fun drawUnderlineRun(canvas: Canvas, style: Int, color: Int, start: Int, end: Int, top: Float) {
        geometry.drawUnderline(canvas, stroke, style, color, x(start), x(end), top, baseline, cellHeight)
    }

    private fun drawStrikeRun(canvas: Canvas, color: Int, start: Int, end: Int, top: Float) {
        stroke.color = color
        stroke.strokeWidth = density.coerceAtLeast(1f)
        canvas.drawLine(x(start), top + cellHeight * 0.5f, x(end), top + cellHeight * 0.5f, stroke)
    }

    private fun drawOverlineRun(canvas: Canvas, color: Int, start: Int, end: Int, top: Float) {
        val t = density.coerceAtLeast(1f)
        stroke.color = color
        stroke.strokeWidth = t
        canvas.drawLine(x(start), top + t * 0.5f, x(end), top + t * 0.5f, stroke)
    }

    private fun drawRowDecorations(
        canvas: Canvas,
        frame: TerminalFrame,
        row: Int,
        startCol: Int,
        endCol: Int,
        overrideColor: Int?,
        top: Float,
        webLinkColumns: BooleanArray? = null,
        remapDarkBg: Boolean = false,
    ) {
        val rowData = frame.row(row)
        val flagsArr = rowData.flags
        val fgArr = rowData.fg
        val bgArr = rowData.bg
        var ulStyle = TerminalFrame.UNDERLINE_NONE
        var ulColor = 0
        var ulStart = 0
        var ulEnd = 0
        var stOpen = false
        var stColor = 0
        var stStart = 0
        var stEnd = 0
        var ovOpen = false
        var ovColor = 0
        var ovStart = 0
        var ovEnd = 0

        for (column in startCol until endCol) {
            val width = rowData.width(column)
            if (width == 0) continue
            val flags = flagsArr[column]
            val hidden = isCellHidden(flags)
            val explicitUl = if (hidden) TerminalFrame.UNDERLINE_NONE else rowData.underlineStyle(column)
            val isWebLink = webLinkColumns != null && column < webLinkColumns.size && webLinkColumns[column]
            val nextUlStyle = when {
                hidden -> TerminalFrame.UNDERLINE_NONE
                explicitUl != TerminalFrame.UNDERLINE_NONE -> explicitUl
                rowData.hasLink(column) || isWebLink -> TerminalFrame.UNDERLINE_DOTTED
                else -> TerminalFrame.UNDERLINE_NONE
            }
            val hasSt = !hidden && flags and TerminalFrame.FLAG_STRIKETHROUGH != 0
            val hasOv = !hidden && flags and TerminalFrame.FLAG_OVERLINE != 0

            val color: Int
            val nextUlColor: Int
            if (nextUlStyle != TerminalFrame.UNDERLINE_NONE || hasSt || hasOv) {
                val faint = flags and TerminalFrame.FLAG_FAINT != 0
                val effectiveBg = if (overrideColor == null) {
                    resolveCellBg(frame, flags, fgArr[column], bgArr[column], remapDarkBg)
                } else {
                    0
                }
                val baseColor = overrideColor ?: run {
                    val rawFg = if (flags and TerminalFrame.FLAG_INVERSE != 0) bgArr[column] else fgArr[column]
                    TerminalColorContrast.adaptForeground(rawFg, effectiveBg, faint = faint, faintAlpha = FAINT_ALPHA)
                }
                color = if (overrideColor == null && faint) withFaintAlpha(baseColor) else baseColor
                nextUlColor = when {
                    explicitUl != TerminalFrame.UNDERLINE_NONE -> {
                        val rawUl = rowData.underlineColor(column, baseColor)
                        val adaptedUl = if (overrideColor == null && rawUl != baseColor) {
                            TerminalColorContrast.adaptForeground(
                                rawUl,
                                effectiveBg,
                                faint = faint,
                                faintAlpha = FAINT_ALPHA,
                            )
                        } else {
                            rawUl
                        }
                        if (overrideColor == null && faint) withFaintAlpha(adaptedUl) else adaptedUl
                    }

                    nextUlStyle != TerminalFrame.UNDERLINE_NONE ->
                        (color and 0x00FFFFFF) or (LINK_UNDERLINE_ALPHA shl 24)

                    else -> 0
                }
            } else {
                color = 0
                nextUlColor = 0
            }
            if (nextUlStyle != ulStyle || nextUlColor != ulColor || column != ulEnd) {
                if (ulStyle != TerminalFrame.UNDERLINE_NONE) {
                    drawUnderlineRun(canvas, ulStyle, ulColor, ulStart, ulEnd, top)
                    ulStyle = TerminalFrame.UNDERLINE_NONE
                }
                if (nextUlStyle != TerminalFrame.UNDERLINE_NONE) {
                    ulStyle = nextUlStyle
                    ulColor = nextUlColor
                    ulStart = column
                }
            }
            if (nextUlStyle != TerminalFrame.UNDERLINE_NONE) ulEnd = column + width

            if (!hasSt || !stOpen || stColor != color || column != stEnd) {
                if (stOpen) {
                    drawStrikeRun(canvas, stColor, stStart, stEnd, top)
                    stOpen = false
                }
                if (hasSt) {
                    stOpen = true
                    stColor = color
                    stStart = column
                }
            }
            if (hasSt) stEnd = column + width

            if (!hasOv || !ovOpen || ovColor != color || column != ovEnd) {
                if (ovOpen) {
                    drawOverlineRun(canvas, ovColor, ovStart, ovEnd, top)
                    ovOpen = false
                }
                if (hasOv) {
                    ovOpen = true
                    ovColor = color
                    ovStart = column
                }
            }
            if (hasOv) ovEnd = column + width
        }
        if (ulStyle != TerminalFrame.UNDERLINE_NONE) drawUnderlineRun(canvas, ulStyle, ulColor, ulStart, ulEnd, top)
        if (stOpen) drawStrikeRun(canvas, stColor, stStart, stEnd, top)
        if (ovOpen) drawOverlineRun(canvas, ovColor, ovStart, ovEnd, top)
    }

    private fun isCellHidden(flags: Int): Boolean = flags and TerminalFrame.FLAG_INVISIBLE != 0 ||
        (flags and TerminalFrame.FLAG_BLINK != 0 && !textBlinkOn)

    private fun withFaintAlpha(color: Int): Int = (color and 0x00FFFFFF) or (FAINT_ALPHA shl 24)

    /** One cell's text, squeezed into the cell if the font made it wider than the cell allows. */
    private fun drawGlyph(canvas: Canvas, rowData: TerminalFrame.Row, column: Int, top: Float, color: Int) {
        val flags = rowData.flags[column]
        val left = x(column)
        val y = top + baseline
        val allowed = max(1, rowData.width(column)) * cellWidth
        val cp = rowData.singleCodePoint(column)
        if (cp > 0) {
            if (cp in 0x2500..0x259F) {
                val boxColor = if (flags and TerminalFrame.FLAG_FAINT != 0) withFaintAlpha(color) else color
                if (geometry.drawBoxOrBlock(canvas, fill, cp, left, top, allowed, cellHeight, boxColor)) return
            }
            val useCjk = isCjkFallbackCodePoint(cp)
            val paint = styledPaint(flags, color, useCjk)
            val count = Character.toChars(cp, glyphs, 0)
            val styleBits = flags and (TerminalFrame.FLAG_BOLD or TerminalFrame.FLAG_ITALIC)
            val cacheKey = (styleBits.toLong() shl 22) or (if (useCjk) (1L shl 21) else 0L) or cp.toLong()
            var advance = lookupGlyphWidth(cacheKey)
            if (advance < 0f) {
                advance = paint.measureText(glyphs, 0, count)
                storeGlyphWidth(cacheKey, advance)
            }
            drawClippedIfWide(canvas, left, top, y, allowed, advance) {
                canvas.drawText(glyphs, 0, count, left, y, paint)
            }
            return
        }
        graphemeBuf.setLength(0)
        rowData.appendCellText(column, graphemeBuf)
        val charLen = graphemeBuf.length
        if (charLen == 0) return
        if (graphemeProbe.chars.size < charLen) graphemeProbe.chars = CharArray(charLen)
        graphemeBuf.toCharArray(graphemeProbe.chars, 0, 0, charLen)
        val useCjk = isCjkFallbackCodePoint(Character.codePointAt(graphemeProbe.chars, 0, charLen))
        val paint = styledPaint(flags, color, useCjk)
        val styleBits = flags and (TerminalFrame.FLAG_BOLD or TerminalFrame.FLAG_ITALIC)
        val styleAndCjk = (styleBits shl 1) or (if (useCjk) 1 else 0)
        var h = styleAndCjk
        for (k in 0 until charLen) h = 31 * h + graphemeProbe.chars[k].code
        graphemeProbe.styleAndCjk = styleAndCjk
        graphemeProbe.length = charLen
        graphemeProbe.hash = h
        val advance = graphemeWidthCache.get(graphemeProbe)
            ?: paint.measureText(graphemeProbe.chars, 0, charLen)
                .also { graphemeWidthCache.put(graphemeProbe.copy(), it) }
        drawClippedIfWide(canvas, left, top, y, allowed, advance) {
            canvas.drawText(graphemeProbe.chars, 0, charLen, left, y, paint)
        }
    }

    private fun drawCursor(
        canvas: Canvas,
        frame: TerminalFrame,
        cx: Int,
        cy: Int,
        cursorShouldBlink: Boolean,
        scale: Float,
    ) {
        val rowData = frame.row(cy)
        val span = max(1, rowData.width(cx))
        val left = x(cx)
        val top = cy * cellHeight
        val right = left + span * cellWidth
        val bottom = top + cellHeight
        val resolvedStyle = effectiveCursorStyle(frame.cursorStyle, cursorConfig).let { s ->
            if (!terminalFocused && s == TerminalFrame.CURSOR_BLOCK) TerminalFrame.CURSOR_HOLLOW else s
        }
        if (!cursorShouldBlink || cursorBlinkOn || !terminalFocused) {
            fill.color = theme.cursor
            stroke.color = theme.cursor
            stroke.strokeWidth = density.coerceAtLeast(1f)
            when (resolvedStyle) {
                TerminalFrame.CURSOR_BAR -> canvas.drawRect(left, top, left + 2 * density, bottom, fill)

                TerminalFrame.CURSOR_UNDERLINE -> canvas.drawRect(left, bottom - 2 * density, right, bottom, fill)

                TerminalFrame.CURSOR_HOLLOW -> {
                    stroke.style = Paint.Style.STROKE
                    canvas.drawRect(left + 0.5f, top + 0.5f, right - 0.5f, bottom - 0.5f, stroke)
                    stroke.style = Paint.Style.FILL
                }

                else -> {
                    canvas.drawRect(left, top, right, bottom, fill)
                    if (!rowData.isBlank(cx) && rowData.flags[cx] and TerminalFrame.FLAG_INVISIBLE == 0) {
                        drawGlyph(canvas, rowData, cx, top, theme.cursorText)
                    }
                }
            }
        }
        if (composing.isNotEmpty()) drawComposing(canvas, left, top, scale)
    }

    /** What the keyboard is still composing, over the cursor and underlined: it is not input yet. */
    private fun drawComposing(canvas: Canvas, left: Float, top: Float, scale: Float) {
        val paint = if (cjkFallbackTypeface != null && containsCjkFallback(composing)) cjkRegular else regular
        val composingWidth = max(cellWidth, paint.measureText(composing))
        val maxRight = if (width > 0) width / scale else Float.MAX_VALUE
        val drawLeft = left.coerceAtMost((maxRight - composingWidth).coerceAtLeast(0f))
        fill.color = theme.background
        canvas.drawRect(drawLeft, top, drawLeft + composingWidth, top + cellHeight, fill)
        paint.color = theme.foreground
        paint.alpha = 255
        canvas.drawText(composing, drawLeft, top + baseline, paint)
        stroke.color = theme.foreground
        stroke.strokeWidth = density.coerceAtLeast(1f)
        canvas.drawLine(drawLeft, top + baseline + 2f, drawLeft + composingWidth, top + baseline + 2f, stroke)
    }

    private fun drawHandles(canvas: Canvas, frame: TerminalFrame) {
        val s = selection ?: return
        fill.color = theme.cursor
        val radius = 5 * density
        val startRow = s.first.screenRow - frame.scrollOffset
        if (startRow in 0 until frame.rows) {
            canvas.drawCircle(x(s.first.column), (startRow + 1) * cellHeight, radius, fill)
        }
        val endRow = s.last.screenRow - frame.scrollOffset
        if (endRow in 0 until frame.rows) {
            canvas.drawCircle(x(s.endColumn(s.last, frame)), (endRow + 1) * cellHeight, radius, fill)
        }
    }

    private fun drawScrollbar(canvas: Canvas, frame: TerminalFrame, nowMs: Long) {
        val age = nowMs - lastScrollAt
        if (age >= SCROLLBAR_MS || frame.scrollTotal <= frame.scrollVisible) {
            cancelScrollbarFade()
            return
        }
        val trackHeight = height.toFloat()
        val barHeight = max(24 * density, trackHeight * frame.scrollVisible / frame.scrollTotal)
        val barTop = (trackHeight - barHeight) * frame.scrollOffset / (frame.scrollTotal - frame.scrollVisible)
        val alphaFrac = if (age < SCROLLBAR_HOLD_MS) {
            1f
        } else {
            1f - (age - SCROLLBAR_HOLD_MS) / (SCROLLBAR_MS - SCROLLBAR_HOLD_MS).toFloat()
        }
        fill.color = (theme.foreground and 0xFFFFFF) or ((120 * alphaFrac).toInt().coerceIn(0, 255) shl 24)
        scrollbarRect.set(width - 4 * density, barTop, width - 1 * density, barTop + barHeight)
        canvas.drawRoundRect(scrollbarRect, 2 * density, 2 * density, fill)
        if (age < SCROLLBAR_HOLD_MS) {
            // Stay solid without ticking 60–120 Hz VSync frames during the hold phase.
            if (!scrollbarFadeScheduled) {
                scrollbarFadeScheduled = true
                postDelayed(scrollbarFadeTick, SCROLLBAR_HOLD_MS - age)
            }
        } else {
            cancelScrollbarFade()
            postInvalidateOnAnimation()
        }
    }

    // ---- Scrolling -------------------------------------------------------------------------

    private fun consumeScrollLines(pixels: Float, frame: TerminalFrame): Int {
        val scaledCellHeight = (cellHeight * frameScale(frame)).coerceAtLeast(1f)
        scrollRemainder += pixels
        val lines = (scrollRemainder / scaledCellHeight).toInt()
        if (lines != 0) scrollRemainder -= lines * scaledCellHeight
        return lines
    }

    private fun scrollByPixels(pixels: Float, x: Float, y: Float) {
        val frame = currentFrame() ?: return
        val lines = consumeScrollLines(pixels, frame)
        if (lines == 0) return
        val (column, row) = cellAt(x, y, frame)
        scrollLines(lines, column, row, frame)
    }

    private fun repeatEncoded(encoded: ByteArray, times: Int): ByteArray {
        if (times <= 1 || encoded.isEmpty()) return encoded
        val out = ByteArray(encoded.size * times)
        var offset = 0
        repeat(times) {
            System.arraycopy(encoded, 0, out, offset, encoded.size)
            offset += encoded.size
        }
        return out
    }

    /** Rows towards newer output when positive; what that means depends on what the program asked for. */
    private fun scrollLines(lines: Int, column: Int, row: Int, frame: TerminalFrame? = currentFrame()) {
        val active = session ?: return
        val f = frame ?: return
        val steps = min(abs(lines), MAX_STEPS_PER_MOVE)
        val down = lines > 0
        when {
            f.mouseTracking -> {
                beforeTerminalGesture?.invoke()
                val encoded = active.encodeWheel(
                    down,
                    column,
                    row,
                    cellWidth.roundToInt(),
                    cellHeight.roundToInt(),
                )
                if (encoded.isNotEmpty()) active.sendRaw(repeatEncoded(encoded, steps))
            }

            // The alternate screen has no history; the program takes the wheel as the arrow keys.
            f.alternateScreen && f.alternateScroll -> {
                beforeTerminalGesture?.invoke()
                val key = if (down) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                val encoded = active.encodeKey(key, false, 0, null) ?: return
                if (encoded.isNotEmpty()) active.sendRaw(repeatEncoded(encoded, steps))
            }

            else -> {
                if (active.scroll(lines)) lastScrollAt = SystemClock.uptimeMillis()
            }
        }
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val frame = currentFrame()
        if (frame == null || frame.mouseTracking || frame.alternateScreen) {
            scroller.forceFinished(true)
            return
        }
        val y = scroller.currY
        val lines = consumeScrollLines((y - flingLast).toFloat(), frame)
        if (lines != 0) {
            if (session?.scroll(lines) == true) {
                lastScrollAt = SystemClock.uptimeMillis()
            } else {
                scroller.forceFinished(true)
            }
        }
        flingLast = y
        if (!scroller.isFinished) postInvalidateOnAnimation()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL && selection == null) {
            val lines = (-event.getAxisValue(MotionEvent.AXIS_VSCROLL) * WHEEL_LINES).roundToInt()
            if (lines != 0) {
                val (column, row) = cellAt(event.x, event.y)
                scrollLines(lines, column, row)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    // ---- Touch -----------------------------------------------------------------------------

    private fun cancelGestureDetectors(event: MotionEvent, includePinch: Boolean = true) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        try {
            if (includePinch) pinch.onTouchEvent(cancel)
            gestures.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap?.invoke()
        return true
    }

    private fun maybeStartMouseDrag(event: MotionEvent, dx: Float, dy: Float): Boolean {
        if (axis != Axis.None || event.getPointerId(0) != downPointerId) return false
        val active = session ?: return false
        val frame = currentFrame() ?: return false
        if (!frame.mouseMotion || !frame.atBottom) return false
        val isMousePointer = event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE &&
            (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0
        val (downCol, downRow) = cellAt(downX, downY, frame)
        val snapCol = if (!isMousePointer) {
            findVerticalBorderSnapColumn(frame, downCol, downRow, downX, cellWidth * frameScale(frame))
        } else {
            downCol
        }
        val onVerticalBorder = !isMousePointer && isVerticalSplitBorder(frame, snapCol, downRow)
        val horizontalDrag = if (onVerticalBorder) dx > dy else dx > dy * HORIZONTAL_RATIO
        val shouldDrag = isMousePointer || horizontalDrag || isHorizontalSplitBorder(frame, downCol, downRow)
        if (!shouldDrag) return false

        val startCol = if (horizontalDrag) snapCol else downCol
        val startRow = downRow
        cancelGestureDetectors(event, includePinch = false)
        touchOwner = TouchOwner.MouseDrag
        mouseDragPointerId = downPointerId
        mouseDragCol = startCol
        mouseDragRow = startRow
        axis = Axis.None
        tapCandidate = false
        tapCount = 0
        beforeTerminalGesture?.invoke()
        if (!isMousePointer) performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
        val cw = cellWidth.roundToInt()
        val ch = cellHeight.roundToInt()
        active.sendRaw(active.encodeMousePress(startCol, startRow, cw, ch))
        val (curCol, curRow) = cellAt(event.x, event.y, frame)
        if (curCol != startCol || curRow != startRow) {
            mouseDragCol = curCol
            mouseDragRow = curRow
            active.sendRaw(active.encodeMouseDrag(curCol, curRow, cw, ch))
        }
        return true
    }

    private fun finishMouseDrag() {
        val wasActive = touchOwner == TouchOwner.MouseDrag
        touchOwner = TouchOwner.Idle
        mouseDragPointerId = MotionEvent.INVALID_POINTER_ID
        if (!wasActive) return
        val active = session ?: return
        active.sendRaw(
            active.encodeMouseRelease(mouseDragCol, mouseDragRow, cellWidth.roundToInt(), cellHeight.roundToInt()),
        )
    }

    private fun mouseDragEvent(event: MotionEvent) {
        val frame = currentFrame()
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (frame == null) return
                val active = session ?: return
                val idx = event.findPointerIndex(mouseDragPointerId)
                if (idx < 0) return
                val (col, row) = cellAt(event.getX(idx), event.getY(idx), frame)
                if (col != mouseDragCol || row != mouseDragRow) {
                    mouseDragCol = col
                    mouseDragRow = row
                    active.sendRaw(active.encodeMouseDrag(col, row, cellWidth.roundToInt(), cellHeight.roundToInt()))
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == mouseDragPointerId) {
                    if (frame != null) {
                        val (col, row) = cellAt(event.getX(event.actionIndex), event.getY(event.actionIndex), frame)
                        mouseDragCol = col
                        mouseDragRow = row
                    }
                    finishMouseDrag()
                }
            }

            MotionEvent.ACTION_UP -> {
                if (frame != null) {
                    val idx = event.findPointerIndex(mouseDragPointerId)
                    if (idx >= 0) {
                        val (col, row) = cellAt(event.getX(idx), event.getY(idx), frame)
                        mouseDragCol = col
                        mouseDragRow = row
                    }
                }
                finishMouseDrag()
            }

            MotionEvent.ACTION_CANCEL -> finishMouseDrag()
        }
    }

    // Single-tap clicks delegate to performClick() from GestureDetector.onSingleTapUp.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val isStreamEnd = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downPointerId = event.getPointerId(0)
                touchOwner = if (selection != null) TouchOwner.Selection else TouchOwner.Gesture
                if (onDoubleTap == null && event.pointerCount == 1 && !pinch.isInProgress &&
                    (selection == null || tapCount == 2)
                ) {
                    tapCandidate = true
                } else {
                    tapCandidate = false
                    tapCount = 0
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                downPointerId = MotionEvent.INVALID_POINTER_ID
                tapCandidate = false
                tapCount = 0
            }

            MotionEvent.ACTION_MOVE -> {
                if (tapCandidate && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    tapCandidate = false
                    tapCount = 0
                }
            }

            MotionEvent.ACTION_UP -> if (tapCandidate) {
                tapCandidate = false
                val now = event.eventTime
                val withinTime = now - lastTapAt <= doubleTapTimeout
                val withinSlop = hypot(event.x - lastTapX, event.y - lastTapY) <= doubleTapSlop
                tapCount = if (withinTime && withinSlop) tapCount + 1 else 1
                lastTapAt = now
                lastTapX = event.x
                lastTapY = event.y
                val frame = currentFrame()
                if (onDoubleTap == null && frame != null && !frame.mouseTracking && (tapCount == 2 || tapCount == 3)) {
                    val (column, row) = cellAt(event.x, event.y, frame)
                    val sel = TerminalSelection(frame, column, row)
                    if (tapCount == 2) sel.word(frame) else sel.line(frame)
                    if (tapCount == 3) tapCount = 0
                    stopEdgeScroll()
                    selection = sel
                    selectionDrag = false
                    grabbedAnchor = false
                    touchOwner = TouchOwner.Idle
                    parent?.requestDisallowInterceptTouchEvent(true)
                    performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
                    startSelectionMode()
                    // Cancel GestureDetector/ScaleGestureDetector so tap-2's armed LONG_PRESS cannot fire later.
                    cancelGestureDetectors(event)
                    invalidate()
                    return true
                }
            }
        }
        return when (touchOwner) {
            TouchOwner.Idle -> true

            TouchOwner.Selection -> {
                val handledEvent = selectionEvent(event)
                if (isStreamEnd) touchOwner = TouchOwner.Idle
                handledEvent
            }

            TouchOwner.Pinch -> {
                pinch.onTouchEvent(event)
                if (isStreamEnd) touchOwner = TouchOwner.Idle
                true
            }

            TouchOwner.MouseDrag -> {
                mouseDragEvent(event)
                if (isStreamEnd) touchOwner = TouchOwner.Idle
                true
            }

            TouchOwner.Gesture -> {
                if (action == MotionEvent.ACTION_DOWN) {
                    // The pane owns the gesture: a parent that scrolls would take it from a drag along the history.
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                pinch.onTouchEvent(event)
                if (pinch.isInProgress) {
                    touchOwner = if (isStreamEnd) TouchOwner.Idle else TouchOwner.Pinch
                    axis = Axis.None
                    cancelGestureDetectors(event, includePinch = false)
                    return true
                }
                if (action == MotionEvent.ACTION_MOVE && event.pointerCount == 1) {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (hypot(dx, dy) > touchSlop && maybeStartMouseDrag(event, dx, dy)) return true
                }
                val consumed = gestures.onTouchEvent(event)
                if (action == MotionEvent.ACTION_UP && axis == Axis.Horizontal) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (abs(dx) > swipeThreshold && abs(dx) > abs(dy) * HORIZONTAL_RATIO) onSwipe?.invoke(dx < 0)
                }
                if (isStreamEnd) touchOwner = TouchOwner.Idle
                consumed || super.onTouchEvent(event)
            }
        }
    }

    private fun webLinkAt(frame: TerminalFrame, column: Int, row: Int): TerminalLink.Web? {
        val active = session
        val oscWeb = if (active != null && frame.row(row).hasLink(column)) {
            active.hyperlinkAt(column, row)?.let(TerminalLinks::webUrl)?.let(TerminalLink::Web)
        } else {
            null
        }
        return oscWeb ?: TerminalLinks.webTargetAt(frame, column, row)
    }

    private fun longPress(e: MotionEvent) {
        tapCandidate = false
        tapCount = 0
        if (selection != null) return
        val active = session ?: return
        val frame = currentFrame() ?: return
        val (column, row) = cellAt(e.x, e.y, frame)
        // An agent prints links and document paths it wants opened: offer them rather than word selection.
        // Only cross JNI / TerminalSession.lock for OSC 8 hyperlinks when the cell actually carries one.
        val url = (
            if (frame.row(row).hasLink(column)) {
                active.hyperlinkAt(column, row)
                    ?.let(TerminalLinks::hyperlinkTarget)
            } else {
                null
            }
            )
            ?: TerminalLinks.targetAt(frame, column, row)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (url != null) {
            onLink?.invoke(url)
            return
        }
        selection = TerminalSelection(frame, column, row).also { it.word(frame) }
        // The finger that held the press carries on, and it moves the end of the word it selected.
        selectionDrag = true
        grabbedAnchor = false
        touchOwner = TouchOwner.Selection
        parent?.requestDisallowInterceptTouchEvent(true)
        startSelectionMode()
        invalidate()
    }

    private fun stopEdgeScroll() {
        removeCallbacks(edgeScrollTick)
        edgeScrollDelta = 0
    }

    private fun updateEdgeScroll(y: Float) {
        val frame = currentFrame()
        val zone = EDGE_SCROLL_DP * density
        val next = when {
            frame == null || frame.alternateScreen || !selectionDrag -> 0
            y < zone && frame.scrollOffset > 0 -> -1
            y > height - zone && !frame.atBottom -> 1
            else -> 0
        }
        if (next == edgeScrollDelta) return
        stopEdgeScroll()
        edgeScrollDelta = next
        if (next != 0) postDelayed(edgeScrollTick, EDGE_SCROLL_TICK_MS)
    }

    private fun selectionEvent(event: MotionEvent): Boolean {
        val current = selection ?: return true
        val frame = currentFrame() ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                selectionTouchX = event.x
                val isTripleTap = tapCount == 2 &&
                    event.eventTime - lastTapAt <= doubleTapTimeout &&
                    hypot(event.x - lastTapX, event.y - lastTapY) <= doubleTapSlop
                if (isTripleTap) {
                    // Hold the existing selection intact so ACTION_UP expands it cleanly without
                    // flashing ActionMode or dragging a handle on tap-3 jitter.
                    selectionDrag = false
                    return true
                }
                val scale = frameScale(frame)
                val startRow = current.first.screenRow - frame.scrollOffset
                val endRow = current.last.screenRow - frame.scrollOffset
                val toStart = if (startRow in 0 until frame.rows) {
                    hypot(event.x - x(current.first.column) * scale, event.y - (startRow + 1) * cellHeight * scale)
                } else {
                    Float.POSITIVE_INFINITY
                }
                val toEnd = if (endRow in 0 until frame.rows) {
                    hypot(
                        event.x - x(current.endColumn(current.last, frame)) * scale,
                        event.y - (endRow + 1) * cellHeight * scale,
                    )
                } else {
                    Float.POSITIVE_INFINITY
                }
                if (min(toStart, toEnd) <= HANDLE_REACH_DP * density) {
                    selectionDrag = true
                    // The start handle is the anchor unless the selection was dragged backwards.
                    grabbedAnchor = (toStart < toEnd) == (current.anchor <= current.extent)
                } else {
                    selectionDrag = false
                    clearSelection()
                    touchOwner = TouchOwner.Idle
                }
                tapCandidate = false
                tapCount = 0
            }

            MotionEvent.ACTION_MOVE -> if (selectionDrag && event.pointerCount == 1) {
                selectionTouchX = event.x
                val (column, row) = cellAt(event.x, event.y, frame)
                val moved = current.move(frame, column, row, moveAnchor = grabbedAnchor)
                updateEdgeScroll(event.y)
                if (moved) {
                    selectionMode?.invalidateContentRect()
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                selectionDrag = false
                stopEdgeScroll()
            }
        }
        return true
    }

    private fun selectBlock() {
        val current = selection ?: return
        val frame = currentFrame() ?: return
        val output = session?.selectOutputAt(current.first.column, current.first.screenRow)
        if (output != null) {
            current.setRange(output[0], output[1], output[2], output[3])
        } else {
            current.paragraph(frame)
        }
        invalidate()
        selectionMode?.invalidateContentRect()
    }

    private fun startSelectionMode() {
        selectionMode?.let {
            it.invalidateContentRect()
            return
        }
        selectionMode = startActionMode(
            object : ActionMode.Callback2() {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.add(0, android.R.id.copy, 0, android.R.string.copy)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    menu.add(0, MENU_SELECT_BLOCK, 1, R.string.selection_block)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    menu.add(0, android.R.id.selectAll, 2, android.R.string.selectAll)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    return true
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = when (item.itemId) {
                    android.R.id.copy -> {
                        val text = selectedText()
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Terminal selection", text))
                        mode.finish()
                        true
                    }

                    MENU_SELECT_BLOCK -> {
                        selectBlock()
                        true
                    }

                    android.R.id.selectAll -> {
                        currentFrame()?.let { selection?.all(it) }
                        invalidate()
                        mode.invalidateContentRect()
                        true
                    }

                    else -> false
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    if (selectionMode === mode) clearSelection(finishMode = false)
                }

                override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                    val s = selection ?: return super.onGetContentRect(mode, view, outRect)
                    val frame = currentFrame() ?: return super.onGetContentRect(mode, view, outRect)
                    val scale = frameScale(frame)
                    val startRow = (s.first.screenRow - frame.scrollOffset).coerceIn(0, frame.rows - 1)
                    val endRow = (s.last.screenRow - frame.scrollOffset).coerceIn(startRow, frame.rows - 1)
                    val multiLine = s.first.screenRow < s.last.screenRow
                    val leftCol = if (multiLine || s.first.screenRow < frame.scrollOffset) {
                        0
                    } else {
                        s.first.column.coerceIn(0, frame.columns)
                    }
                    val rightCol = if (multiLine || s.last.screenRow >= frame.scrollOffset + frame.rows) {
                        frame.columns
                    } else {
                        s.endColumn(s.last, frame).coerceIn(leftCol, frame.columns)
                    }
                    val shiftY = visualTranslationYProvider().roundToInt()
                    val left = (x(leftCol) * scale).toInt().coerceIn(0, width)
                    val right = (x(rightCol) * scale).toInt().coerceIn(left, width)
                    val top = ((startRow * cellHeight * scale).toInt() + shiftY).coerceIn(0, height)
                    val bottom = (((endRow + 1) * cellHeight * scale).toInt() + shiftY).coerceIn(top, height)
                    outRect.set(left, top, right, bottom)
                }
            },
            ActionMode.TYPE_FLOATING,
        )
    }

    private fun clearSelection(finishMode: Boolean = true) {
        pendingClearSelection = false
        val hadState = selection != null || selectionMode != null || selectionDrag || edgeScrollDelta != 0
        if (!hadState) return
        stopEdgeScroll()
        selectionDrag = false
        val mode = selectionMode
        selectionMode = null
        selection = null
        if (finishMode) mode?.finish()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        session?.setFrameBuildsEnabled(false)
        cancelGridNotify()
        clearFrameMeta()
        resetTransientState()
        handled.clear()
        discardGridDisplayList(notify = false)
        gridBackdropPopulated = false
        gridCacheFrame = null
        scroller.abortAnimation()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        setTerminalFocused(hasWindowFocus)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        terminalFocused = hasWindowFocus()
        resetBlink()
        session?.setFrameBuildsEnabled(windowVisibility == VISIBLE)
        // A desk keyboard types here, and the pane is the only view that can take the keys for it.
        if (hardwareKeys) requestFocus()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val visible = visibility == VISIBLE
        resetBlink()
        if (!visible) cancelScrollbarFade()
        session?.setFrameBuildsEnabled(isAttachedToWindow && visible)
        if (visible) invalidate()
    }

    // ---- Keys and text ---------------------------------------------------------------------

    /** Types text the keyboard committed. */
    fun sendText(text: CharSequence) {
        wakeCursor()
        session?.sendText(text)
    }

    /** What the keyboard is composing, shown over the cursor until it is committed or dropped. */
    fun setComposingText(text: String) {
        if (composing == text) return
        composing = text
        invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val active = session ?: return false
        if (event.isShiftPressed && (keyCode == KeyEvent.KEYCODE_PAGE_UP || keyCode == KeyEvent.KEYCODE_PAGE_DOWN)) {
            val rows = currentFrame()?.rows ?: return false
            if (active.scroll(if (keyCode == KeyEvent.KEYCODE_PAGE_UP) -rows else rows)) {
                lastScrollAt = SystemClock.uptimeMillis()
            }
            return true
        }
        if (event.isShiftPressed && event.isCtrlPressed &&
            (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
        ) {
            val frame = currentFrame()
            if (frame != null && !frame.alternateScreen) {
                active.scrollPrompt(if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                lastScrollAt = SystemClock.uptimeMillis()
                return true
            }
        }
        // The text the key types without Ctrl or Alt: the terminal turns it into the chord's bytes.
        val chord = KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK
        val point = event.getUnicodeChar(event.metaState and chord.inv())
        // Only printable text: Enter, Tab and Escape are named by their keys, not by their control characters.
        val text =
            if (point >= ' '.code && point != DELETE &&
                point and COMBINING_ACCENT == 0
            ) {
                String(Character.toChars(point))
            } else {
                null
            }
        val encoded = active.encodeKey(keyCode, event.repeatCount > 0, event.metaState, text)
        if (encoded != null) {
            wakeCursor()
            active.send(encoded)
            handled.add(keyCode)
            return true
        }
        // A character no key of the table makes: typed as it is, unless a chord needs a key to name it.
        if (text != null && event.metaState and chord == 0) {
            wakeCursor()
            active.sendText(text)
            handled.add(keyCode)
            return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = handled.remove(keyCode)

    private companion object {
        const val MENU_SELECT_BLOCK = 1
        const val SWIPE_DP = 72f
        const val HORIZONTAL_RATIO = 1.5f
        const val HANDLE_REACH_DP = 28f
        const val EDGE_SCROLL_DP = 44f
        const val EDGE_SCROLL_TICK_MS = 55L
        const val FLING_RANGE = 1_000_000
        const val MAX_STEPS_PER_MOVE = 12
        const val WHEEL_LINES = 3
        const val FAINT_ALPHA = 150
        const val PREDICTION_ALPHA = 185
        const val PREDICTION_UNDERLINE_ALPHA = 110
        const val CURSOR_BLINK_MS = 530L
        const val SCROLLBAR_HOLD_MS = 600L
        const val SCROLLBAR_MS = 900L
        const val COMBINING_ACCENT = Int.MIN_VALUE
        const val DELETE = 0x7f
        const val GLYPH_CACHE_SLOTS = 4096
        const val GLYPH_CACHE_MAX_LOAD = 2048
        const val GRID_NOTIFY_MIN_MS = 32L
        const val LINK_UNDERLINE_ALPHA = 140
        const val MAX_BITMAP_CACHE_BYTES = 32 * 1024 * 1024
        const val MAX_ROW_NODE_POOL = 96
        val bitmapExecutor = singleThreadExecutor("rexpocket-img")
    }
}

/**
 * Uniform scale factor to fit a server grid inside the view without clipping when the grid is
 * larger than the view (e.g. during rotation/split-screen resize in flight, or while a desktop
 * client owns the pane). Returns 1f whenever the grid already fits.
 */
internal fun frameScaleFor(
    viewWidth: Int,
    viewHeight: Int,
    columns: Int,
    rows: Int,
    cellWidth: Float,
    cellHeight: Float,
): Float {
    if (viewWidth <= 0 || viewHeight <= 0 || columns <= 0 || rows <= 0 || cellWidth <= 0f || cellHeight <= 0f) return 1f
    val gridWidth = columns * cellWidth
    val gridHeight = rows * cellHeight
    if (gridWidth <= viewWidth && gridHeight <= viewHeight) return 1f
    return min(viewWidth / gridWidth, viewHeight / gridHeight).coerceAtLeast(MIN_FRAME_SCALE)
}

private const val MIN_FRAME_SCALE = 0.1f

internal fun effectiveCursorStyle(frameStyle: Int, config: TerminalCursorConfig): Int =
    if (config.forceStyle) config.style else frameStyle

internal fun effectiveCursorBlinking(frameBlinking: Boolean, config: TerminalCursorConfig): Boolean =
    if (config.forceStyle) config.blink else frameBlinking

/**
 * Snaps a horizontal touch-drag start column by at most ±1 cell onto an adjacent TUI vertical
 * split separator (such as `nvim-tree` / `:vsplit`'s `│` column) so a 1-cell border is easy to
 * grab with a finger. Returns [column] unchanged when no continuous vertical divider is adjacent.
 */
internal fun findVerticalBorderSnapColumn(
    frame: TerminalFrame,
    column: Int,
    row: Int,
    xPx: Float,
    cellWidthPx: Float,
): Int {
    if (column !in 0 until frame.columns || row !in 0 until frame.rows) return column
    if (isVerticalSplitBorder(frame, column, row)) return column
    val frac = if (cellWidthPx > 0f) (xPx / cellWidthPx) - column else 0.5f
    val first = if (frac < 0.5f) column - 1 else column + 1
    val second = if (frac < 0.5f) column + 1 else column - 1
    if (first in 0 until frame.columns && isVerticalSplitBorder(frame, first, row)) return first
    if (second in 0 until frame.columns && isVerticalSplitBorder(frame, second, row)) return second
    return column
}

/**
 * True when ([column], [row]) sits on a horizontal TUI split divider spanning from edge or vertical
 * border junction to edge or vertical border junction (avoiding short inline rules and boxed text).
 */
internal fun isHorizontalSplitBorder(frame: TerminalFrame, column: Int, row: Int): Boolean {
    if (column !in 0 until frame.columns || row !in 0 until frame.rows) return false
    val r = frame.row(row)
    if (!isHorizontalBorderCodePoint(r.singleCodePoint(column))) return false
    var left = column
    while (left > 0 && isHorizontalBorderCodePoint(r.singleCodePoint(left - 1))) left--
    var right = column
    while (right + 1 < frame.columns && isHorizontalBorderCodePoint(r.singleCodePoint(right + 1))) right++
    val minRun = min(frame.columns, HORIZONTAL_BORDER_MIN_RUN)
    if (right - left + 1 < minRun) return false
    val leftAnchored = left == 0 ||
        isBoxJunction(r.singleCodePoint(left)) ||
        isVerticalBorderCodePoint(r.singleCodePoint(left - 1))
    val rightAnchored = right == frame.columns - 1 ||
        isBoxJunction(r.singleCodePoint(right)) ||
        isVerticalBorderCodePoint(r.singleCodePoint(right + 1))
    return leftAnchored && rightAnchored
}

private fun isVerticalSplitBorder(frame: TerminalFrame, column: Int, row: Int): Boolean {
    if (!isVerticalBorderCodePoint(frame.row(row).singleCodePoint(column))) return false
    if (frame.rows <= 1) return true
    val above = row > 0 && isVerticalBorderCodePoint(frame.row(row - 1).singleCodePoint(column))
    val below = row + 1 < frame.rows && isVerticalBorderCodePoint(frame.row(row + 1).singleCodePoint(column))
    return above || below
}

private fun isBoxJunction(cp: Int): Boolean = cp in 0x251C..0x254B || cp in 0x2552..0x256C

private fun isVerticalBorderCodePoint(cp: Int): Boolean = isBoxJunction(cp) || when (cp) {
    '|'.code,
    0x2502, 0x2503, 0x2506, 0x2507, 0x250A, 0x250B, 0x254E, 0x254F, 0x2551,
    0x258C, 0x258D, 0x258E, 0x258F, 0x2590, 0x2595,
    -> true

    else -> false
}

private fun isHorizontalBorderCodePoint(cp: Int): Boolean = isBoxJunction(cp) || when (cp) {
    0x2500, 0x2501, 0x2504, 0x2505, 0x2508, 0x2509, 0x254C, 0x254D, 0x2550,
    0x2581, 0x2594,
    -> true

    else -> false
}

private const val HORIZONTAL_BORDER_MIN_RUN = 6
