package me.leaver.rexpocket.core

import org.json.JSONObject

/** Something to put into the terminal's emulator, in the order it arrived. */
sealed interface TerminalFeed {
    /**
     * A chunk of a `GHOSTSNP` snapshot in arrival order. Rex sends the whole pane up front, so
     * pieces are streamed through immediately instead of being buffered in core: [start] marks the
     * first piece of a snapshot and [end] marks the final piece (ending at `TAG_FINISH`).
     */
    class Snapshot(
        val bytes: ByteArray,
        val start: Boolean = false,
        val end: Boolean = false,
    ) : TerminalFeed

    /** Program output, with Rex's own messages taken out. */
    class Output(val bytes: ByteArray) : TerminalFeed

    /** Server-authoritative grid resize barrier embedded at the exact PTY byte boundary. */
    data class Resize(val columns: Int, val rows: Int, val cellWidthPx: Int = 0, val cellHeightPx: Int = 0) :
        TerminalFeed
}

/**
 * Turns the bytes of a terminal data stream into what the emulator takes. A stream begins with a
 * `GHOSTSNP` snapshot that is streamed piece by piece while scanning record headers for `TAG_FINISH`
 * so nothing in core buffers megabytes of history. After the snapshot ends, program output arrives
 * with Rex's own messages in it, each an `ESC _ rex1;<nonce>;<json> ESC \` carrying a resize or a
 * theme. Valid resize messages become ordered [TerminalFeed.Resize] barriers so the emulator
 * changes grid size at the exact byte boundary the server resized the PTY; other Rex messages are
 * dropped here, while one whose nonce differs was printed by a program and is kept.
 *
 * Not thread-safe: one reader feeds it in order.
 */
internal class StreamDecoder(nonce: ULong) {
    private var nonceBytes = nonce.toString().toByteArray(Charsets.US_ASCII)

    private class NonceSpan(val bytes: ByteArray, var limit: Int)

    private sealed interface RecordPhase {
        class Header(var have: Int = 0) : RecordPhase
        class Body(var remaining: Long, val isFinish: Boolean) : RecordPhase
    }

    private sealed interface State {
        class Undecided : State {
            val magicBuf = ByteArray(SNAPSHOT_MAGIC.size)
            var magicHave = 0
        }

        class Snapshot : State {
            var started = false
            val header = ByteArray(RECORD_HEADER_BYTES)
            var phase: RecordPhase = RecordPhase.Header()
        }

        class Output : State {
            var buffer = EMPTY
            var size = 0
            // Nonces active for buffered prefix spans held across one or more WebSocket resumes.
            val priorNonces = ArrayDeque<NonceSpan>()
        }
    }

    private var state: State = State.Undecided()

    /** Updates the Rex APC nonce across a resumed socket without discarding buffered bytes. */
    fun updateNonce(nonce: ULong) {
        val next = nonce.toString().toByteArray(Charsets.US_ASCII)
        val outState = state as? State.Output
        if (outState != null && outState.size > 0 && !next.contentEquals(nonceBytes)) {
            val last = outState.priorNonces.lastOrNull()
            if (last == null || last.limit < outState.size) {
                outState.priorNonces.addLast(NonceSpan(nonceBytes, outState.size))
            }
        }
        nonceBytes = next
    }

    /** Takes the next bytes of the stream and returns what is ready to be shown. */
    fun feed(bytes: ByteArray): List<TerminalFeed> {
        if (bytes.isEmpty()) return emptyList()
        return when (val cur = state) {
            is State.Output -> {
                if (cur.size == 0) {
                    val hit = firstPotentialRex(bytes, 0, bytes.size)
                    if (hit < 0) {
                        listOf(TerminalFeed.Output(bytes))
                    } else {
                        val out = ArrayList<TerminalFeed>(2)
                        val heldStart = stripRexMessages(cur, bytes, 0, bytes.size, hit, out, canReuse = true)
                        if (heldStart < bytes.size) holdRange(cur, bytes, heldStart, bytes.size)
                        out
                    }
                } else {
                    val out = ArrayList<TerminalFeed>(2)
                    feedOutput(cur, bytes, 0, bytes.size, out, canReuse = true)
                    out
                }
            }

            is State.Snapshot -> feedSnapshot(cur, bytes)
            is State.Undecided -> feedUndecided(cur, bytes)
        }
    }

    private fun feedUndecided(cur: State.Undecided, bytes: ByteArray): List<TerminalFeed> {
        val check = minOf(bytes.size, SNAPSHOT_MAGIC.size - cur.magicHave)
        for (i in 0 until check) {
            if (bytes[i] != SNAPSHOT_MAGIC[cur.magicHave + i]) {
                // Fail fast on the first mismatching byte so short non-snapshot prompts flush immediately.
                val next = State.Output().also { state = it }
                val out = ArrayList<TerminalFeed>(2)
                if (cur.magicHave == 0) {
                    feedOutput(next, bytes, 0, bytes.size, out, canReuse = true)
                } else {
                    val combined = ByteArray(cur.magicHave + bytes.size)
                    cur.magicBuf.copyInto(combined, 0, 0, cur.magicHave)
                    bytes.copyInto(combined, cur.magicHave)
                    feedOutput(next, combined, 0, combined.size, out, canReuse = true)
                }
                return out
            }
        }
        if (cur.magicHave + bytes.size < SNAPSHOT_MAGIC.size) {
            bytes.copyInto(cur.magicBuf, cur.magicHave)
            cur.magicHave += bytes.size
            return emptyList()
        }
        val next = State.Snapshot().also { state = it }
        val chunk = if (cur.magicHave == 0) {
            bytes
        } else {
            ByteArray(cur.magicHave + bytes.size).also {
                cur.magicBuf.copyInto(it, 0, 0, cur.magicHave)
                bytes.copyInto(it, cur.magicHave)
            }
        }
        return feedSnapshot(next, chunk)
    }

    private fun feedSnapshot(cur: State.Snapshot, chunk: ByteArray): List<TerminalFeed> {
        val out = ArrayList<TerminalFeed>(2)
        var i = if (cur.started) 0 else SNAPSHOT_MAGIC.size
        while (i < chunk.size) {
            when (val p = cur.phase) {
                is RecordPhase.Body -> {
                    val step = minOf(p.remaining, (chunk.size - i).toLong()).toInt()
                    i += step
                    p.remaining -= step
                    if (p.remaining == 0L) {
                        if (p.isFinish) {
                            emitSnapshot(cur, chunk, i, end = true, out)
                            val next = State.Output().also { state = it }
                            if (i < chunk.size) feedOutput(next, chunk, i, chunk.size, out, canReuse = false)
                            return out
                        }
                        cur.phase = RecordPhase.Header()
                    }
                }

                is RecordPhase.Header -> {
                    val need = minOf(RECORD_HEADER_BYTES - p.have, chunk.size - i)
                    chunk.copyInto(cur.header, p.have, i, i + need)
                    p.have += need
                    i += need
                    if (p.have == RECORD_HEADER_BYTES) {
                        val tag = readU16Le(cur.header, 0)
                        val payload = readU32Le(cur.header, 2)
                        if (payload > MAX_SNAPSHOT_RECORD_BYTES) {
                            throw DroppedStream(
                                "Snapshot record too large ($payload bytes)",
                                restart = true,
                            )
                        }
                        val isFinish = tag == TAG_FINISH
                        if (payload == 0L && isFinish) {
                            emitSnapshot(cur, chunk, i, end = true, out)
                            val next = State.Output().also { state = it }
                            if (i < chunk.size) feedOutput(next, chunk, i, chunk.size, out, canReuse = false)
                            return out
                        }
                        cur.phase = if (payload > 0L) RecordPhase.Body(payload, isFinish) else RecordPhase.Header()
                    }
                }
            }
        }
        emitSnapshot(cur, chunk, chunk.size, end = false, out)
        return out
    }

    private fun emitSnapshot(cur: State.Snapshot, chunk: ByteArray, length: Int, end: Boolean, out: MutableList<TerminalFeed>) {
        if (length <= 0) return
        val bytes = if (length == chunk.size) chunk else chunk.copyOfRange(0, length)
        val start = !cur.started
        cur.started = true
        out += TerminalFeed.Snapshot(bytes, start = start, end = end)
    }

    private fun feedOutput(
        cur: State.Output,
        src: ByteArray,
        from: Int,
        end: Int,
        out: MutableList<TerminalFeed>,
        canReuse: Boolean,
    ) {
        if (from >= end) return
        // Fast path: a split trailing ESC followed by anything other than '_' (e.g. CSI `ESC [`)
        // cannot start a Rex APC, so flush the single ESC and keep the incoming chunk zero-copy.
        if (cur.size == 1 && cur.buffer[0] == ESC && src[from] != APC) {
            out += TerminalFeed.Output(byteArrayOf(ESC))
            clearBuffer(cur)
        }
        if (cur.size == 0) {
            val hit = firstPotentialRex(src, from, end)
            if (hit < 0) {
                val slice = if (canReuse && from == 0 && end == src.size) src else src.copyOfRange(from, end)
                out += TerminalFeed.Output(slice)
                return
            }
            val heldStart = stripRexMessages(cur, src, from, end, hit, out, canReuse)
            if (heldStart < end) holdRange(cur, src, heldStart, end)
            return
        }
        append(cur, src, from, end)
        val heldStart = stripRexMessages(cur, cur.buffer, 0, cur.size, firstHit = 0, out, canReuse = false)
        holdRange(cur, cur.buffer, heldStart, cur.size)
    }

    /** Returns the first index of `ESC _` or a trailing `ESC` in [from]..[end], or -1 if none exists. */
    private fun firstPotentialRex(src: ByteArray, from: Int, end: Int): Int {
        var i = from
        val last = end - 1
        while (i < last) {
            if (src[i] == ESC && src[i + 1] == APC) return i
            i++
        }
        if (last >= from && src[last] == ESC) return last
        return -1
    }

    private fun append(cur: State.Output, bytes: ByteArray, from: Int, end: Int) {
        val len = end - from
        val needed = cur.size + len
        if (needed > cur.buffer.size) {
            var capacity = if (cur.buffer.isEmpty()) 256 else cur.buffer.size
            while (capacity < needed) capacity = maxOf(capacity * 2, needed)
            cur.buffer = cur.buffer.copyOf(capacity)
        }
        bytes.copyInto(cur.buffer, cur.size, from, end)
        cur.size = needed
    }

    private fun clearBuffer(cur: State.Output) {
        cur.size = 0
        cur.priorNonces.clear()
        if (cur.buffer.size > MAX_RETAINED_BUFFER) cur.buffer = EMPTY
    }

    /** Keeps [src][[from]..[end]) as the start of the next message, reusing [cur.buffer] when possible. */
    private fun holdRange(cur: State.Output, src: ByteArray, from: Int, end: Int) {
        val len = end - from
        if (len <= 0) {
            clearBuffer(cur)
            return
        }
        if (src === cur.buffer) {
            if (from > 0) {
                cur.buffer.copyInto(cur.buffer, 0, from, end)
                while (cur.priorNonces.isNotEmpty()) {
                    val first = cur.priorNonces.first()
                    val remaining = first.limit - from
                    if (remaining <= 0) {
                        cur.priorNonces.removeFirst()
                    } else {
                        first.limit = remaining
                        break
                    }
                }
                for (idx in 1 until cur.priorNonces.size) {
                    cur.priorNonces[idx].limit -= from
                }
            }
            cur.size = len
            if (len <= MAX_RETAINED_BUFFER && cur.buffer.size > MAX_RETAINED_BUFFER) {
                cur.buffer = cur.buffer.copyOf(maxOf(256, len))
            }
            return
        }
        cur.priorNonces.clear()
        if (len > cur.buffer.size) {
            cur.buffer = ByteArray(maxOf(256, len))
        }
        src.copyInto(cur.buffer, 0, from, end)
        cur.size = len
    }

    /**
     * Appends output and in-band resize events from [from]..[end] to [feeds], returning the start
     * offset of held trailing bytes (or [end] when nothing is held).
     * Avoids intermediate buffering and copies when no Rex APC is stripped.
     */
    private fun stripRexMessages(
        cur: State.Output,
        src: ByteArray,
        from: Int,
        end: Int,
        firstHit: Int,
        feeds: MutableList<TerminalFeed>,
        canReuse: Boolean,
    ): Int {
        var out: java.io.ByteArrayOutputStream? = null
        var runStart = from
        var i = firstHit
        while (i < end) {
            if (src[i] != ESC) {
                i++
                continue
            }
            // An escape sequence split by the end of this message: the next byte says whether it is
            // one of Rex's, so it waits.
            if (i + 1 >= end) {
                emitOutput(src, runStart, i, out, feeds, canReuse)
                return i
            }
            if (src[i + 1] != APC) {
                i++
                continue
            }
            when (val match = matchRexMessage(cur, src, i, end)) {
                is RexMatch.Mine -> {
                    val resize = parseRexResize(src, match.payloadStart, match.payloadEnd)
                    if (resize != null) {
                        emitOutput(src, runStart, i, out, feeds, canReuse)
                        feeds += resize
                    } else if (i > runStart) {
                        val acc = out ?: java.io.ByteArrayOutputStream(end - from).also { out = it }
                        acc.write(src, runStart, i - runStart)
                    }
                    i = match.end
                    runStart = i
                }

                RexMatch.Partial -> {
                    if (end - i <= MAX_HELD) {
                        emitOutput(src, runStart, i, out, feeds, canReuse)
                        return i
                    }
                    i++
                }

                RexMatch.NotMine -> {
                    // src[i + 1] is APC ('_'), not ESC, so skipping both bytes cannot miss an ESC.
                    i += 2
                }
            }
        }
        emitOutput(src, runStart, end, out, feeds, canReuse)
        return end
    }

    private fun emitOutput(
        src: ByteArray,
        runStart: Int,
        until: Int,
        out: java.io.ByteArrayOutputStream?,
        feeds: MutableList<TerminalFeed>,
        canReuse: Boolean,
    ) {
        if (out != null && out.size() > 0) {
            if (until > runStart) out.write(src, runStart, until - runStart)
            feeds += TerminalFeed.Output(out.toByteArray())
            out.reset()
        } else if (until > runStart) {
            val slice = if (canReuse && runStart == 0 && until == src.size) src else src.copyOfRange(runStart, until)
            feeds += TerminalFeed.Output(slice)
        }
    }

    /** Whether the APC at [start] is one of Rex's, complete ([RexMatch.Mine]) or still arriving. */
    private fun matchRexMessage(cur: State.Output, src: ByteArray, start: Int, end: Int): RexMatch {
        var i = start + 2
        for (c in PREFIX) {
            if (i >= end) return RexMatch.Partial
            if (src[i] != c) return RexMatch.NotMine
            i++
        }
        val expectedNonce = if (src === cur.buffer && cur.priorNonces.isNotEmpty()) {
            cur.priorNonces.firstOrNull { start < it.limit }?.bytes ?: nonceBytes
        } else {
            nonceBytes
        }
        for (b in expectedNonce) {
            if (i >= end) return RexMatch.Partial
            if (src[i] != b) return RexMatch.NotMine
            i++
        }
        if (i >= end) return RexMatch.Partial
        if (src[i] != SEMICOLON) return RexMatch.NotMine
        i++
        val payloadStart = i
        while (i < end) {
            if (src[i] == ESC && i + 1 < end && src[i + 1] == ST) {
                return RexMatch.Mine(payloadStart, i, i + 2)
            }
            i++
        }
        return RexMatch.Partial
    }

    private fun parseRexResize(buffer: ByteArray, start: Int, end: Int): TerminalFeed.Resize? {
        if (start >= end) return null
        return try {
            val json = JSONObject(String(buffer, start, end - start, Charsets.UTF_8))
            if (json.optString("type") != "resize") return null
            val cols = json.optInt("cols", 0)
            val rows = json.optInt("rows", 0)
            if (cols <= 0 || rows <= 0) return null
            TerminalFeed.Resize(
                columns = cols,
                rows = rows,
                cellWidthPx = json.optInt("cell_width_px", 0).coerceAtLeast(0),
                cellHeightPx = json.optInt("cell_height_px", 0).coerceAtLeast(0),
            )
        } catch (_: Exception) {
            null
        }
    }

    private sealed interface RexMatch {
        class Mine(val payloadStart: Int, val payloadEnd: Int, val end: Int) : RexMatch
        data object Partial : RexMatch
        data object NotMine : RexMatch
    }

    private companion object {
        val EMPTY = ByteArray(0)
        // Full v1 snapshot header: 8-byte "GHOSTSNP" magic + little-endian u16 version 1.
        val SNAPSHOT_MAGIC = "GHOSTSNP".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 0)
        const val RECORD_HEADER_BYTES = 10
        const val TAG_FINISH = 6
        /** Matches native/ghostty/shim.c's RP_SNAPSHOT_MAX_RECORD so corrupt headers cannot wedge framing. */
        const val MAX_SNAPSHOT_RECORD_BYTES = 64L * 1024 * 1024

        val PREFIX = "rex1;".toByteArray(Charsets.US_ASCII)
        const val ESC = 0x1b.toByte()
        const val APC = '_'.code.toByte()
        const val ST = '\\'.code.toByte()
        const val SEMICOLON = ';'.code.toByte()

        /** A program that prints the start of a Rex message and never ends it must not stall the screen. */
        const val MAX_HELD = 64 * 1024
        const val MAX_RETAINED_BUFFER = 4 * 1024

        fun readU16Le(bytes: ByteArray, at: Int): Int =
            (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

        fun readU32Le(bytes: ByteArray, at: Int): Long =
            (bytes[at].toLong() and 0xffL) or
                    ((bytes[at + 1].toLong() and 0xffL) shl 8) or
                    ((bytes[at + 2].toLong() and 0xffL) shl 16) or
                    ((bytes[at + 3].toLong() and 0xffL) shl 24)
    }
}
