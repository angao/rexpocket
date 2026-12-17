package me.leaver.rexpocket.terminal

/**
 * Mosh-style speculative local echo overlay for high-latency links.
 *
 * Never mutates libghostty-vt state: predictions live in a small FIFO overlay drawn on top of the
 * authoritative [TerminalFrame] and reconciled on every incoming frame. Activates only when
 * control-plane SRTT exceeds [ADAPTIVE_RTT_THRESHOLD_MS], the pane is on the primary screen at
 * the bottom, cells ahead of the cursor are blank, and the remote PTY is echoing input
 * (`com.superlogical.terminal.input_mode`).
 */
internal class EchoPredictor {
    data class Cell(
        val column: Int,
        val row: Int,
        val ch: Char,
        val createdAtMs: Long,
    )

    private val pending = ArrayList<Cell>(16)

    /**
     * Characters that were predicted at a cell and then locally backspaced while still in flight.
     * The server may echo them transiently before processing the backspace; seeing one of them
     * must not trigger a false mismatch cooldown.
     */
    private val transientChars = HashMap<Long, MutableSet<Int>>()
    /** Cells that were locally backspaced and have not yet been overwritten by a retyped prediction. */
    private val openBackspaces = HashSet<Long>()
    private var transientUntilMs: Long = 0L

    @Volatile
    private var remoteEchoEnabled: Boolean = false
    private var cooldownUntilMs: Long = 0L

    /** Invoked when a prediction expires without server echo (e.g. password prompt); caller should re-probe input_mode. */
    var onEchoStalled: (() -> Unit)? = null

    var cursorX: Int = -1
        private set
    var cursorY: Int = -1
        private set

    val hasPredictions: Boolean get() = pending.isNotEmpty()
    val isRemoteEchoEnabled: Boolean get() = remoteEchoEnabled

    /** Milliseconds until the oldest pending prediction expires, or -1 when nothing is pending. */
    fun nextExpiryDelayMs(nowMs: Long, srttMs: Long): Long {
        if (pending.isEmpty()) return -1L
        val expiryMs = maxOf(srttMs * 3L, MIN_EXPIRY_MS)
        val deadline = pending[0].createdAtMs + expiryMs + 1L
        return (deadline - nowMs).coerceAtLeast(1L)
    }

    fun cells(): List<Cell> = pending

    fun setRemoteEcho(enabled: Boolean) {
        remoteEchoEnabled = enabled
    }

    fun clear() {
        pending.clear()
        clearTransients()
        cursorX = -1
        cursorY = -1
    }

    /** Resets per-pane echo trust and cooldown when reusing [TerminalView] for a different pane. */
    fun reset() {
        remoteEchoEnabled = false
        cooldownUntilMs = 0L
        clear()
    }

    private fun clearTransients() {
        transientChars.clear()
        openBackspaces.clear()
        transientUntilMs = 0L
    }

    /**
     * Records locally typed bytes as speculative echo when all safety and latency gates pass.
     * Returns true when the overlay visually changed and the view should redraw.
     */
    fun onInput(bytes: ByteArray, frame: TerminalFrame?, nowMs: Long, srttMs: Long): Boolean {
        if (bytes.isEmpty()) return false
        // Any control sequence, Enter, Tab, or non-ASCII UTF-8 cancels speculation to avoid
        // guessing wide-glyph layout or shell command execution.
        if (frame == null ||
            !remoteEchoEnabled ||
            nowMs < cooldownUntilMs ||
            srttMs < ADAPTIVE_RTT_THRESHOLD_MS ||
            !canPredictFrame(frame) ||
            bytes.any { b ->
                val v = b.toInt() and 0xFF
                v !in 0x20..0x7E && v != 0x7F && v != 0x08
            }
        ) {
            val hadPredictions = pending.isNotEmpty()
            clear()
            return hadPredictions
        }

        var changed = false
        if (transientChars.isNotEmpty() && nowMs > transientUntilMs) {
            clearTransients()
        }
        // Reconcile against the latest authoritative frame before appending so a newer server
        // cursor position is never overwritten with stale coordinates when onInput precedes onDraw.
        if (pending.isNotEmpty()) {
            if (reconcile(frame, nowMs, srttMs)) changed = true
            if (!remoteEchoEnabled || nowMs < cooldownUntilMs) return changed
        }
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v == 0x7F || v == 0x08) {
                // Only predict deleting our own unconfirmed characters, never server-owned text.
                if (pending.isNotEmpty()) {
                    val removed = pending.removeAt(pending.lastIndex)
                    val key = cellKey(removed.column, removed.row)
                    transientChars.getOrPut(key) { HashSet(2) }
                        .add(removed.ch.code)
                    openBackspaces.add(key)
                    transientUntilMs = nowMs + maxOf(srttMs * 3L, MIN_EXPIRY_MS)
                    cursorX = removed.column
                    cursorY = removed.row
                    if (pending.isEmpty()) {
                        cursorX = -1
                        cursorY = -1
                    }
                    changed = true
                } else {
                    // Deleting server-confirmed text moves the remote cursor left; pause local
                    // prediction briefly so immediately following bytes (e.g. IME autocorrect) are
                    // not painted at the stale pre-backspace cursor position.
                    cooldownUntilMs = maxOf(cooldownUntilMs, nowMs + maxOf(srttMs * 2L, SERVER_BACKSPACE_COOLDOWN_MS))
                    return changed
                }
            } else {
                if (pending.size >= MAX_PENDING) break
                val row = if (pending.isEmpty()) frame.cursorY else cursorY
                val col = if (pending.isEmpty()) logicalCursorX(frame, row) else cursorX
                // Stop before the last column and avoid mid-line insertion over existing text.
                if (col < 0 || row < 0 || col >= frame.columns - 1 || row >= frame.rows) break
                if (!isPredictableCell(frame, col, row)) break
                openBackspaces.remove(cellKey(col, row))
                pending.add(Cell(col, row, v.toChar(), nowMs))
                cursorX = col + 1
                cursorY = row
                changed = true
            }
        }
        return changed
    }

    /**
     * Reconciles pending predictions against the latest authoritative [TerminalFrame].
     * Confirmed cells are removed; mismatches or timeouts drop the overlay and trigger a short
     * cooldown (protecting non-echoing prompts such as sudo passwords).
     */
    fun reconcile(frame: TerminalFrame, nowMs: Long, srttMs: Long): Boolean {
        if (pending.isEmpty()) {
            if (transientChars.isNotEmpty() && (!remoteEchoEnabled || !canPredictFrame(frame) || nowMs > transientUntilMs)) {
                clearTransients()
            }
            return false
        }
        if (!remoteEchoEnabled || !canPredictFrame(frame)) {
            clear()
            return true
        }
        if (frame.cursorY != pending[0].row || frame.cursorX < pending[0].column) {
            clear()
            return true
        }

        var changed = false
        while (pending.isNotEmpty()) {
            val head = pending[0]
            if (head.column !in 0 until frame.columns || head.row !in 0 until frame.rows) {
                clear()
                return true
            }
            val idx = frame.index(head.column, head.row)
            val cp = frame.singleCodePoint(idx)
            val key = cellKey(head.column, head.row)
            val matched = (cp == head.ch.code || (head.ch == ' ' && frame.isBlank(idx))) &&
                frame.cursorX > head.column &&
                !(transientChars[key]?.contains(cp) == true && hasVisibleTransientAfter(frame, head.column, head.row))
            if (matched) {
                pending.removeAt(0)
                // Only clear transient history at this cell once a distinct character is confirmed;
                // if the same char was backspaced and retyped (a, BS, a), the first echo is ambiguous.
                if (transientChars[key]?.contains(head.ch.code) != true) {
                    transientChars.remove(key)
                }
                changed = true
                continue
            }
            // We only predict into blank cells, so any different visible glyph means server diverged,
            // unless it is a character we locally backspaced at this exact cell while still in flight.
            if (!frame.isBlank(idx) && cp != head.ch.code) {
                if (transientChars[key]?.contains(cp) == true) {
                    break
                }
                clear()
                cooldownUntilMs = nowMs + MISMATCH_COOLDOWN_MS
                return true
            }
            break
        }

        if (pending.isEmpty()) {
            cursorX = -1
            cursorY = -1
            return changed
        }

        val expiryMs = maxOf(srttMs * 3L, MIN_EXPIRY_MS)
        if (nowMs - pending[0].createdAtMs > expiryMs) {
            clear()
            // Fail closed until the remote PTY confirms echo is still enabled (prevents password leakage).
            remoteEchoEnabled = false
            cooldownUntilMs = nowMs + MISMATCH_COOLDOWN_MS
            onEchoStalled?.invoke()
            return true
        }
        return changed
    }

    /**
     * Logical cursor column when [pending] is empty: steps left over any contiguous visible
     * locally-backspaced characters whose backspace is still in flight and not yet retyped.
     */
    private fun logicalCursorX(frame: TerminalFrame, row: Int): Int {
        var col = frame.cursorX
        if (openBackspaces.isEmpty() || row !in 0 until frame.rows) return col
        while (col > 0 && cellKey(col - 1, row) in openBackspaces && isVisibleTransientAt(frame, col - 1, row)) {
            col--
        }
        return col
    }

    private fun isPredictableCell(frame: TerminalFrame, col: Int, row: Int): Boolean {
        val idx = frame.index(col, row)
        if (frame.isBlank(idx)) return true
        return isVisibleTransientAt(frame, col, row)
    }

    private fun hasVisibleTransientAfter(frame: TerminalFrame, column: Int, row: Int): Boolean {
        for (c in (column + 1) until frame.cursorX.coerceAtMost(frame.columns)) {
            if (isVisibleTransientAt(frame, c, row)) return true
        }
        return false
    }

    private fun isVisibleTransientAt(frame: TerminalFrame, col: Int, row: Int): Boolean {
        val chars = transientChars[cellKey(col, row)] ?: return false
        return frame.singleCodePoint(frame.index(col, row)) in chars
    }

    private fun cellKey(column: Int, row: Int): Long =
        (row.toLong() shl 32) or (column.toLong() and 0xFFFFFFFFL)

    private fun canPredictFrame(frame: TerminalFrame): Boolean =
        !frame.alternateScreen &&
            !frame.mouseTracking &&
            frame.atBottom &&
            frame.columns > 1 &&
            frame.rows > 0 &&
            frame.cursorX in 0 until frame.columns &&
            frame.cursorY in 0 until frame.rows

    companion object {
        /** Below this SRTT, remote echo is already snappy; stay dormant on LAN/fast links. */
        const val ADAPTIVE_RTT_THRESHOLD_MS = 80L
        const val MIN_EXPIRY_MS = 600L
        const val MISMATCH_COOLDOWN_MS = 2_000L
        const val MAX_PENDING = 64
        private const val SERVER_BACKSPACE_COOLDOWN_MS = 250L
    }
}
