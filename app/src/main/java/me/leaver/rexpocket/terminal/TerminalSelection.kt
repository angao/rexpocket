package me.leaver.rexpocket.terminal

/**
 * A selection in absolute screen coordinates (scrollback + active area), so dragging past the
 * viewport edge can scroll and span multiple screens.
 */
internal class TerminalSelection(frame: TerminalFrame, column: Int, viewportRow: Int) {
    data class Point(val column: Int, val screenRow: Int) : Comparable<Point> {
        override fun compareTo(other: Point): Int {
            val rowCmp = screenRow.compareTo(other.screenRow)
            return if (rowCmp != 0) rowCmp else column.compareTo(other.column)
        }
    }

    var anchor = point(frame, column, viewportRow)
        private set
    var extent = anchor
        private set

    val first: Point get() = minOf(anchor, extent)
    val last: Point get() = maxOf(anchor, extent)

    /** A cell inside [frame], moved to the head of a wide character if it landed on its tail or wrap spacer. */
    private fun point(frame: TerminalFrame, column: Int, viewportRow: Int): Point {
        val r = viewportRow.coerceIn(0, frame.rows - 1)
        var c = column.coerceIn(0, frame.columns - 1)
        while (c > 0 && frame.width(frame.index(c, r)) == 0) c--
        return Point(c, frame.scrollOffset + r)
    }

    private fun blank(frame: TerminalFrame, column: Int, viewportRow: Int): Boolean {
        val i = frame.index(column, viewportRow)
        return frame.width(i) != 0 && frame.isBlank(i)
    }

    private fun rowIsBlank(frame: TerminalFrame, viewportRow: Int): Boolean {
        for (c in 0 until frame.columns) {
            if (!blank(frame, c, viewportRow)) return false
        }
        return true
    }

    private fun charClass(frame: TerminalFrame, column: Int, viewportRow: Int): Int {
        val i = frame.index(column, viewportRow)
        if (frame.width(i) == 0) return -1
        if (frame.isBlank(i)) return 0
        val cp = frame.singleCodePoint(i)
        if (cp < 0) return 1 // grapheme cluster
        return if (Character.isLetterOrDigit(cp) || cp == '_'.code || cp == '-'.code || cp == '.'.code || cp == '/'.code) 1 else 2
    }

    /** Selects the run of matching-class cells around the anchor (word, punctuation, or blank). */
    fun word(frame: TerminalFrame) {
        val r = anchor.screenRow - frame.scrollOffset
        if (r !in 0 until frame.rows) return
        val cls = charClass(frame, anchor.column, r)
        if (cls <= 0) return
        var left = anchor.column
        var right = anchor.column
        while (left > 0) {
            var probe = left - 1
            while (probe > 0 && frame.width(frame.index(probe, r)) == 0) probe--
            if (charClass(frame, probe, r) != cls) break
            left = probe
        }
        while (right < frame.columns - 1) {
            val c = charClass(frame, right + 1, r)
            if (c != cls && c != -1) break
            right++
        }
        anchor = point(frame, left, r)
        extent = point(frame, right, r)
    }

    /** Selects the entire logical line (following soft wraps) around the anchor in [frame]. */
    fun line(frame: TerminalFrame) {
        val r = (anchor.screenRow - frame.scrollOffset).coerceIn(0, frame.rows - 1)
        var top = r
        while (top > 0 && frame.wrapped(top - 1)) top--
        var bottom = r
        while (bottom < frame.rows - 1 && frame.wrapped(bottom)) bottom++
        anchor = point(frame, 0, top)
        extent = point(frame, frame.columns - 1, bottom)
    }

    /** Expands to the contiguous non-blank paragraph around the current selection in [frame]. */
    fun paragraph(frame: TerminalFrame) {
        val baseRow = (first.screenRow - frame.scrollOffset).coerceIn(0, frame.rows - 1)
        if (rowIsBlank(frame, baseRow)) {
            anchor = point(frame, 0, baseRow)
            extent = point(frame, frame.columns - 1, baseRow)
            return
        }
        var top = baseRow
        var bottom = (last.screenRow - frame.scrollOffset).coerceIn(baseRow, frame.rows - 1)
        while (top > 0 && !rowIsBlank(frame, top - 1)) top--
        while (bottom < frame.rows - 1 && !rowIsBlank(frame, bottom + 1)) bottom++
        anchor = point(frame, 0, top)
        extent = point(frame, frame.columns - 1, bottom)
    }

    /** Replaces the range with absolute screen coordinates (e.g. from OSC 133 command output). */
    fun setRange(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) {
        anchor = Point(startColumn, startRow)
        extent = Point(endColumn, endRow)
    }

    fun move(frame: TerminalFrame, column: Int, viewportRow: Int, moveAnchor: Boolean = false): Boolean {
        val next = point(frame, column, viewportRow)
        if (moveAnchor) {
            if (anchor == next) return false
            anchor = next
        } else {
            if (extent == next) return false
            extent = next
        }
        return true
    }

    fun all(frame: TerminalFrame) {
        anchor = Point(0, frame.scrollOffset)
        extent = point(frame, frame.columns - 1, frame.rows - 1)
    }

    /** The column just after [point] in [frame], accounting for wide characters when visible. */
    fun endColumn(point: Point, frame: TerminalFrame): Int {
        val r = point.screenRow - frame.scrollOffset
        val span = if (r in 0 until frame.rows && point.column in 0 until frame.columns) {
            maxOf(1, frame.width(frame.index(point.column, r)))
        } else {
            1
        }
        return point.column + span
    }

    fun contains(frame: TerminalFrame, column: Int, viewportRow: Int): Boolean {
        val screenRow = frame.scrollOffset + viewportRow
        val from = first
        val to = last
        val afterStart = screenRow > from.screenRow || (screenRow == from.screenRow && column >= from.column)
        val beforeEnd = screenRow < to.screenRow || (screenRow == to.screenRow && column < endColumn(to, frame))
        return afterStart && beforeEnd
    }

    /** Viewport-local text extraction fallback when native scrollback formatting is unavailable. */
    fun text(frame: TerminalFrame): String {
        val from = first
        val to = last
        val rawStart = from.screenRow - frame.scrollOffset
        val rawEnd = to.screenRow - frame.scrollOffset
        if (rawEnd < 0 || rawStart >= frame.rows) return ""
        val startRow = rawStart.coerceAtLeast(0)
        val endRow = rawEnd.coerceAtMost(frame.rows - 1)
        val out = StringBuilder()
        for (row in startRow..endRow) {
            val screenRow = frame.scrollOffset + row
            val start = if (screenRow == from.screenRow) from.column else 0
            val end = if (screenRow == to.screenRow) endColumn(to, frame) - 1 else frame.columns - 1
            val joinsNext = row < endRow && frame.wrapped(row)
            var line = frame.rowText(row, start, end)
            if (end >= frame.columns - 1 && !joinsNext) line = line.trimEnd()
            out.append(line)
            if (row < endRow && !joinsNext) out.append('\n')
        }
        return out.toString().trimEnd('\n')
    }
}
