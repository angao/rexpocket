package me.leaver.rexpocket.terminal

/**
 * One picture of the viewport, as libghostty-vt's render state reported it: every cell with its
 * resolved colours, flags and text. The words come from `nativeFrame` in native/ghostty/jni.c,
 * which documents their layout.
 */
internal class TerminalFrame(
    val columns: Int,
    val rows: Int,
    /** The cursor's cell, or -1 when it is hidden or scrolled out of view. */
    val cursorX: Int,
    val cursorY: Int,
    val cursorStyle: Int,
    val cursorBlinking: Boolean = false,
    val foreground: Int,
    val background: Int,
    /** The viewport's place in the scrollback, in rows. */
    val scrollTotal: Int,
    val scrollOffset: Int,
    val scrollVisible: Int,
    val inputFlags: Int,
    /** The size of a cell in the terminal's pixels, which image positions and sizes are measured in; 0 before one is set. */
    val cellWidthPx: Int,
    val cellHeightPx: Int,
    /** The Kitty images on screen, pre-sorted by ([TerminalImage.layer], [TerminalImage.z]) by [parse]. */
    val images: List<TerminalImage>,
    private val rowData: Array<Row>,
    val hasBlinkingCells: Boolean = false,
) {
    /** One immutable (once published) row of cells, shared across incremental frames when clean. */
    internal class Row(
        val flags: IntArray,
        val fg: IntArray,
        val bg: IntArray,
        internal var underlineColors: IntArray? = null,
        internal val textStart: IntArray,
        internal val textLength: IntArray,
        internal var text: IntArray,
        internal var textUsed: Int = text.size,
        internal var hasBlinkingCells: Boolean = false,
    ) {
        /** 1 for a cell, 2 for the head of a wide one, 0 for the tail that belongs to the cell before it. */
        fun width(column: Int): Int = (flags[column] ushr WIDTH_SHIFT) and 0x3

        fun hasLink(column: Int): Boolean = flags[column] and FLAG_LINK != 0

        /** One of [UNDERLINE_NONE]..[UNDERLINE_DASHED]. */
        fun underlineStyle(column: Int): Int {
            val f = flags[column]
            if (f and FLAG_UNDERLINE == 0) return UNDERLINE_NONE
            return ((f ushr UNDERLINE_STYLE_SHIFT) and 0x7).let { if (it == 0) UNDERLINE_SINGLE else it }
        }

        /** Explicit SGR 58 underline color, or [fallback] when unset. */
        fun underlineColor(column: Int, fallback: Int): Int {
            val colors = underlineColors ?: return fallback
            return if (flags[column] and FLAG_HAS_UL_COLOR != 0) colors[column] else fallback
        }

        fun isBlank(column: Int): Boolean =
            textLength[column] == 0 || (textLength[column] == 1 && text[textStart[column]] == ' '.code)

        /** The text of a cell as UTF-16, empty for a cell nothing was written to. */
        fun cellText(column: Int): String = String(text, textStart[column], textLength[column])

        /** Appends a cell's code points to [out] without allocating an intermediate [String]. */
        fun appendCellText(column: Int, out: StringBuilder) {
            val start = textStart[column]
            val len = textLength[column]
            for (k in 0 until len) out.appendCodePoint(text[start + k])
        }

        /** The single code point of a plain cell, or -1 when it holds nothing or a grapheme cluster. */
        fun singleCodePoint(column: Int): Int = if (textLength[column] == 1) text[textStart[column]] else -1

        companion object {
            fun blank(columns: Int, foreground: Int, background: Int): Row = Row(
                flags = IntArray(columns).also { java.util.Arrays.fill(it, DEFAULT_CELL_FLAGS) },
                fg = IntArray(columns).also { java.util.Arrays.fill(it, foreground) },
                bg = IntArray(columns).also { java.util.Arrays.fill(it, background) },
                textStart = IntArray(columns),
                textLength = IntArray(columns),
                text = EMPTY_INTS,
                textUsed = 0,
            )
        }
    }

    val mouseTracking: Boolean get() = inputFlags and INPUT_MOUSE != 0
    val alternateScreen: Boolean get() = inputFlags and INPUT_ALT_SCREEN != 0
    val alternateScroll: Boolean get() = inputFlags and INPUT_ALT_SCROLL != 0
    val focusReporting: Boolean get() = inputFlags and INPUT_FOCUS != 0

    /** Whether the viewport shows the newest output, rather than something scrolled back to. */
    val atBottom: Boolean get() = scrollOffset + scrollVisible >= scrollTotal

    internal val textUsed: Int
        get() {
            var sum = 0
            for (r in rowData) sum += r.textUsed
            return sum
        }

    fun row(row: Int): Row = rowData[row]

    fun index(column: Int, row: Int): Int = row * columns + column

    /** 1 for a cell, 2 for the head of a wide one, 0 for the tail that belongs to the cell before it. */
    fun width(index: Int): Int = rowData[index / columns].width(index % columns)

    fun hasLink(index: Int): Boolean = rowData[index / columns].hasLink(index % columns)

    /** One of [UNDERLINE_NONE]..[UNDERLINE_DASHED]. */
    fun underlineStyle(index: Int): Int = rowData[index / columns].underlineStyle(index % columns)

    /** Explicit SGR 58 underline color, or [fallback] when unset. */
    fun underlineColor(index: Int, fallback: Int): Int = rowData[index / columns].underlineColor(index % columns, fallback)

    fun isBlank(index: Int): Boolean = rowData[index / columns].isBlank(index % columns)

    /** Whether a cell draws anything visible on top of the terminal's default background. */
    private fun hasVisibleCell(r: Row, column: Int): Boolean {
        if (!r.isBlank(column)) return true
        val f = r.flags[column]
        if (f and (FLAG_UNDERLINE or FLAG_STRIKETHROUGH or FLAG_OVERLINE) != 0) return true
        if (f and FLAG_INVERSE != 0 && r.fg[column] != background) return true
        if (f and FLAG_BG_DEFAULT == 0 && r.bg[column] != background) return true
        return false
    }

    /** Cached result of [contentBottomRow] so repeated draws never re-scan the grid. */
    val cachedContentBottomRow: Int by lazy(LazyThreadSafetyMode.PUBLICATION) { contentBottomRow() }

    /**
     * The lowest visible row that has content: the maximum of [cursorY] (when the cursor is in
     * view), the lowest row covered by a visible Kitty image, and the last row with a visible
     * cell, or -1 if the viewport is completely empty with no cursor.
     */
    fun contentBottomRow(): Int {
        var lowest = if (cursorX in 0 until columns && cursorY in 0 until rows) cursorY else -1
        if (images.isNotEmpty() && cellWidthPx > 0 && cellHeightPx > 0) {
            val viewWidth = columns.toLong() * cellWidthPx
            val viewHeight = rows.toLong() * cellHeightPx
            for (image in images) {
                if (image.width <= 0 || image.height <= 0) continue
                val left = image.column.toLong() * cellWidthPx + image.offsetX
                if (left >= viewWidth || left + image.width <= 0L) continue
                val top = image.row.toLong() * cellHeightPx + image.offsetY
                val bottom = top + image.height
                if (top >= viewHeight || bottom <= 0L) continue
                val imageBottomRow = ((bottom - 1L) / cellHeightPx).coerceAtMost((rows - 1).toLong()).toInt()
                if (imageBottomRow > lowest) lowest = imageBottomRow
            }
        }
        for (row in (rows - 1) downTo (lowest + 1)) {
            val r = rowData[row]
            for (column in 0 until columns) {
                if (hasVisibleCell(r, column)) return row
            }
        }
        return lowest
    }

    /** The text of a cell as UTF-16, empty for a cell nothing was written to. */
    fun cellText(index: Int): String = rowData[index / columns].cellText(index % columns)

    /** The single code point of a plain cell, or -1 when it holds nothing or a grapheme cluster. */
    fun singleCodePoint(index: Int): Int = rowData[index / columns].singleCodePoint(index % columns)

    /** Whether the row carries on into the next one: a line the terminal wrapped, not one the program ended. */
    fun wrapped(row: Int): Boolean = columns > 0 && rowData[row].flags[0] and FLAG_WRAPPED != 0

    /**
     * The text of columns [from]..[to] of a row, one space for each empty cell. The tail of a wide
     * character adds nothing; its head already did.
     */
    fun rowText(row: Int, from: Int = 0, to: Int = columns - 1): String {
        val r = rowData[row]
        val out = StringBuilder()
        for (column in from.coerceAtLeast(0)..to.coerceAtMost(columns - 1)) {
            if (r.width(column) == 0) continue
            if (r.textLength[column] == 0) out.append(' ') else r.appendCellText(column, out)
        }
        return out.toString()
    }

    companion object {
        const val FLAG_BOLD = 1 shl 0
        const val FLAG_ITALIC = 1 shl 1
        const val FLAG_FAINT = 1 shl 2
        const val FLAG_INVERSE = 1 shl 3
        const val FLAG_INVISIBLE = 1 shl 4
        const val FLAG_STRIKETHROUGH = 1 shl 5
        const val FLAG_UNDERLINE = 1 shl 6
        const val FLAG_FG_DEFAULT = 1 shl 7
        const val FLAG_BG_DEFAULT = 1 shl 8
        const val FLAG_OVERLINE = 1 shl 9
        const val FLAG_BLINK = 1 shl 10
        private const val UNDERLINE_STYLE_SHIFT = 11
        const val FLAG_HAS_UL_COLOR = 1 shl 14
        const val FLAG_WRAPPED = 1 shl 27
        private const val FLAG_LINK = 1 shl 28
        private const val WIDTH_SHIFT = 29
        private const val FLAG_WIRE_MASK = 0x0FFFFFFF
        const val DEFAULT_CELL_FLAGS = FLAG_FG_DEFAULT or FLAG_BG_DEFAULT or (1 shl WIDTH_SHIFT)

        const val UNDERLINE_NONE = 0
        const val UNDERLINE_SINGLE = 1
        const val UNDERLINE_DOUBLE = 2
        const val UNDERLINE_CURLY = 3
        const val UNDERLINE_DOTTED = 4
        const val UNDERLINE_DASHED = 5

        const val INPUT_MOUSE = 1
        const val INPUT_ALT_SCREEN = 2
        const val INPUT_ALT_SCROLL = 4
        const val INPUT_FOCUS = 8

        const val CURSOR_BAR = 0
        const val CURSOR_BLOCK = 1
        const val CURSOR_UNDERLINE = 2
        const val CURSOR_HOLLOW = 3

        private const val HEADER = 17
        private const val CELL_WORDS = 5
        private const val IMAGE_WORDS = 15
        private const val DIRTY_NONE = 0
        private const val DIRTY_PARTIAL = 1
        private const val DIRTY_FULL = 2

        /** Reads what `nativeFrame` returned; applies incremental updates onto [previous] when present. */
        fun parse(words: IntArray, previous: TerminalFrame? = null): TerminalFrame {
            require(words.size >= HEADER) { "frame header is ${words.size} words" }
            val columns = words[0]
            val rows = words[1]
            require(columns > 0 && rows > 0) { "frame is ${columns}x$rows" }
            val countLong = columns.toLong() * rows.toLong()
            require(countLong <= Int.MAX_VALUE) { "frame ${columns}x$rows overflows grid" }
            val foreground = words[4]
            val background = words[5]
            val cellCount = words[10]
            require(cellCount >= 0) { "negative cell count $cellCount" }
            val imageCount = words[12]
            require(imageCount >= -1) { "negative image count $imageCount" }
            val dirty = words[16]
            require(dirty in DIRTY_NONE..DIRTY_FULL) { "unknown dirty mode $dirty" }
            val canReuse = previous != null &&
                previous.columns == columns && previous.rows == rows &&
                previous.foreground == foreground && previous.background == background
            require(dirty == DIRTY_FULL || canReuse) { "incremental frame (dirty=$dirty) without compatible previous frame" }
            require(imageCount >= 0 || previous != null) { "reused images without previous frame" }
            var at = HEADER

            val rowData: Array<Row>
            var hasBlink: Boolean
            val rescanBlink: Boolean
            if (dirty == DIRTY_NONE) {
                require(cellCount == 0) { "clean frame (dirty=0) with non-zero cell count $cellCount" }
                val prev = checkNotNull(previous)
                rowData = prev.rowData
                hasBlink = prev.hasBlinkingCells
                rescanBlink = false
            } else if (dirty == DIRTY_PARTIAL) {
                val prev = checkNotNull(previous)
                require(at < words.size) { "partial frame missing dirty row count" }
                val dirtyRows = words[at++]
                require(dirtyRows >= 0 && dirtyRows <= words.size - at) { "invalid dirty row count $dirtyRows" }
                rowData = prev.rowData.copyOf()
                repeat(dirtyRows) {
                    val y = words[at++]
                    require(y in 0 until rows) { "dirty row $y outside $rows" }
                    rowData[y] = BLANK_SENTINEL
                }
                hasBlink = false
                rescanBlink = prev.hasBlinkingCells
            } else {
                rowData = Array(rows) { BLANK_SENTINEL }
                hasBlink = false
                rescanBlink = false
            }

            repeat(cellCount) {
                require(CELL_WORDS <= words.size - at) { "frame ends inside a cell" }
                val x = words[at] and 0xffff
                val y = words[at] ushr 16
                require(x < columns && y < rows) { "cell $x,$y is outside ${columns}x$rows" }
                val wireFlags = words[at + 1]
                val packed = words[at + 4]
                val glyphs = packed ushr 8
                val hasUl = wireFlags and FLAG_HAS_UL_COLOR != 0
                val payload = (if (hasUl) 1 else 0) + glyphs
                require(payload <= words.size - at - CELL_WORDS) { "frame ends inside a cell's text" }
                var r = rowData[y]
                if (r === BLANK_SENTINEL) {
                    r = Row.blank(columns, foreground, background)
                    rowData[y] = r
                } else if (dirty == DIRTY_PARTIAL) {
                    require(r !== checkNotNull(previous).rowData[y]) { "cell $x,$y in non-dirty row" }
                }
                val width = (packed and 0x3) shl WIDTH_SHIFT
                val linkBit = if (packed and 0x10 != 0) FLAG_LINK else 0
                val cellFlags = (wireFlags and FLAG_WIRE_MASK) or linkBit or width
                r.flags[x] = cellFlags
                if (cellFlags and FLAG_BLINK != 0) {
                    r.hasBlinkingCells = true
                    hasBlink = true
                }
                r.fg[x] = words[at + 2]
                r.bg[x] = words[at + 3]
                var cpAt = at + CELL_WORDS
                if (hasUl) {
                    val arr = r.underlineColors ?: IntArray(columns).also { r.underlineColors = it }
                    arr[x] = words[cpAt++]
                }
                if (glyphs > 0) {
                    val used = r.textUsed
                    val nextUsed = used.toLong() + glyphs.toLong()
                    require(nextUsed <= Int.MAX_VALUE) { "frame text buffer overflows" }
                    var t = r.text
                    if (nextUsed > t.size) {
                        val grown = maxOf(t.size.toLong() * 2L, columns.toLong(), nextUsed)
                            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        t = if (t.isEmpty()) IntArray(grown) else t.copyOf(grown)
                        r.text = t
                    }
                    if (glyphs == 1) {
                        t[used] = words[cpAt]
                    } else {
                        System.arraycopy(words, cpAt, t, used, glyphs)
                    }
                    r.textStart[x] = used
                    r.textLength[x] = glyphs
                    r.textUsed = nextUsed.toInt()
                }
                at = cpAt + glyphs
            }
            if (dirty != DIRTY_NONE) {
                var blankRow: Row? = null
                for (y in rowData.indices) {
                    if (rowData[y] === BLANK_SENTINEL) {
                        rowData[y] = blankRow ?: Row.blank(columns, foreground, background).also { blankRow = it }
                    }
                }
            }
            if (!hasBlink && rescanBlink) {
                for (r in rowData) {
                    if (r.hasBlinkingCells) {
                        hasBlink = true
                        break
                    }
                }
            }

            val images: List<TerminalImage> = if (imageCount == -1) {
                checkNotNull(previous).images
            } else {
                require(imageCount <= (words.size - at) / IMAGE_WORDS) { "frame ends inside its images" }
                val rawImages = List(imageCount) { n ->
                    val w = at + n * IMAGE_WORDS
                    TerminalImage(
                        id = words[w],
                        generation = (words[w + 1].toLong() and 0xffffffffL) or (words[w + 2].toLong() shl 32),
                        layer = words[w + 3],
                        z = words[w + 4],
                        column = words[w + 5],
                        row = words[w + 6],
                        offsetX = words[w + 7],
                        offsetY = words[w + 8],
                        width = words[w + 9],
                        height = words[w + 10],
                        sourceX = words[w + 11],
                        sourceY = words[w + 12],
                        sourceWidth = words[w + 13],
                        sourceHeight = words[w + 14],
                    )
                }
                if (rawImages.size <= 1) rawImages else rawImages.sortedWith(IMAGE_ORDER)
            }

            val cursorX = words[2]
            val cursorY = words[3]
            val scrollTotal = words[6]
            val scrollOffset = words[7]
            val scrollVisible = words[8]
            val inputFlags = words[9]
            val cursorStyle = words[11]
            val cellWidthPx = words[13]
            val cellHeightPx = words[14]
            val cursorBlinking = words[15] != 0
            if (dirty == DIRTY_NONE && canReuse && images === previous.images &&
                previous.cursorX == cursorX && previous.cursorY == cursorY &&
                previous.cursorStyle == cursorStyle && previous.cursorBlinking == cursorBlinking &&
                previous.scrollTotal == scrollTotal && previous.scrollOffset == scrollOffset &&
                previous.scrollVisible == scrollVisible && previous.inputFlags == inputFlags &&
                previous.cellWidthPx == cellWidthPx && previous.cellHeightPx == cellHeightPx
            ) {
                return previous
            }
            return TerminalFrame(
                columns = columns,
                rows = rows,
                cursorX = cursorX,
                cursorY = cursorY,
                cursorStyle = cursorStyle,
                cursorBlinking = cursorBlinking,
                foreground = foreground,
                background = background,
                scrollTotal = scrollTotal,
                scrollOffset = scrollOffset,
                scrollVisible = scrollVisible,
                inputFlags = inputFlags,
                cellWidthPx = cellWidthPx,
                cellHeightPx = cellHeightPx,
                images = images,
                rowData = rowData,
                hasBlinkingCells = hasBlink,
            )
        }

        private val EMPTY_INTS = IntArray(0)
        // Placeholder for untouched dirty rows during parse; never escapes into a returned TerminalFrame.
        private val BLANK_SENTINEL = Row.blank(0, 0, 0)
        private val IMAGE_ORDER = compareBy<TerminalImage>({ it.layer }, { it.z })
    }
}

/**
 * Small bounded LRU of recently rendered immutable [TerminalFrame]s (zero native handles), so
 * revisiting a pane, tab, or session paints its last known screen on the very first frame while
 * the live stream reconnects and swaps in the authoritative snapshot.
 */
internal object TerminalFrameCache {
    private const val MAX_ENTRIES = 12
    private val entries = object : LinkedHashMap<String, TerminalFrame>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TerminalFrame>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun get(key: String): TerminalFrame? = if (key.isEmpty()) null else entries[key]

    @Synchronized
    fun put(key: String, frame: TerminalFrame) {
        if (key.isNotEmpty()) entries[key] = frame
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}
