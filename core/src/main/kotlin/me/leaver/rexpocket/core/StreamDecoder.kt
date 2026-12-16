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

    /** Updates the Rex APC nonce across a resumed socket without discarding buffered bytes. */
    fun updateNonce(nonce: ULong) {
        nonceBytes = nonce.toString().toByteArray(Charsets.US_ASCII)
    }

    private enum class Phase { Undecided, Snapshot, Output }

    private var phase = Phase.Undecided

    // Prefix probe before deciding whether the stream opens with "GHOSTSNP".
    private val magicBuf = ByteArray(SNAPSHOT_MAGIC.size)
    private var magicHave = 0

    // Incremental snapshot framing state while walking records toward TAG_FINISH.
    private var snapshotStarted = false
    private var prefixLeft = SNAPSHOT_PREFIX_BYTES
    private val header = ByteArray(RECORD_HEADER_BYTES)
    private var headerHave = 0
    private var payloadLeft = 0L
    private var inFinishRecord = false

    // Trailing partial Rex APC bytes held across output chunks (never holds snapshot data).
    private var buffer = ByteArray(0)
    private var size = 0

    /** Takes the next bytes of the stream and returns what is ready to be shown. */
    fun feed(bytes: ByteArray): List<TerminalFeed> {
        if (bytes.isEmpty()) return emptyList()
        return when (phase) {
            Phase.Output -> {
                if (size == 0 && firstPotentialRex(bytes, 0, bytes.size) < 0) {
                    listOf(TerminalFeed.Output(bytes))
                } else {
                    val out = ArrayList<TerminalFeed>(2)
                    feedOutput(bytes, 0, bytes.size, out, canReuse = true)
                    out
                }
            }

            Phase.Snapshot -> feedSnapshot(bytes)
            Phase.Undecided -> feedUndecided(bytes)
        }
    }

    private fun feedUndecided(bytes: ByteArray): List<TerminalFeed> {
        val check = minOf(bytes.size, SNAPSHOT_MAGIC.size - magicHave)
        for (i in 0 until check) {
            if (bytes[i] != SNAPSHOT_MAGIC[magicHave + i]) {
                // Fail fast on the first mismatching byte so short non-snapshot prompts flush immediately.
                phase = Phase.Output
                val out = ArrayList<TerminalFeed>(2)
                if (magicHave == 0) {
                    feedOutput(bytes, 0, bytes.size, out, canReuse = true)
                } else {
                    val combined = ByteArray(magicHave + bytes.size)
                    magicBuf.copyInto(combined, 0, 0, magicHave)
                    bytes.copyInto(combined, magicHave)
                    magicHave = 0
                    feedOutput(combined, 0, combined.size, out, canReuse = true)
                }
                return out
            }
        }
        if (magicHave + bytes.size < SNAPSHOT_MAGIC.size) {
            bytes.copyInto(magicBuf, magicHave)
            magicHave += bytes.size
            return emptyList()
        }
        phase = Phase.Snapshot
        val chunk = if (magicHave == 0) {
            bytes
        } else {
            ByteArray(magicHave + bytes.size).also {
                magicBuf.copyInto(it, 0, 0, magicHave)
                bytes.copyInto(it, magicHave)
                magicHave = 0
            }
        }
        return feedSnapshot(chunk)
    }

    private fun feedSnapshot(chunk: ByteArray): List<TerminalFeed> {
        val out = ArrayList<TerminalFeed>(2)
        var i = 0
        if (prefixLeft > 0) {
            val skip = minOf(prefixLeft, chunk.size)
            prefixLeft -= skip
            i += skip
        }
        while (i < chunk.size) {
            if (payloadLeft > 0L) {
                val step = minOf(payloadLeft, (chunk.size - i).toLong()).toInt()
                i += step
                payloadLeft -= step
                if (payloadLeft == 0L && inFinishRecord) {
                    emitSnapshot(chunk, i, end = true, out)
                    phase = Phase.Output
                    if (i < chunk.size) feedOutput(chunk, i, chunk.size, out, canReuse = false)
                    return out
                }
                continue
            }
            val need = minOf(RECORD_HEADER_BYTES - headerHave, chunk.size - i)
            chunk.copyInto(header, headerHave, i, i + need)
            headerHave += need
            i += need
            if (headerHave == RECORD_HEADER_BYTES) {
                val tag = readU16Le(header, 0)
                val payload = readU32Le(header, 2)
                headerHave = 0
                payloadLeft = payload
                inFinishRecord = tag == TAG_FINISH
                if (payloadLeft == 0L && inFinishRecord) {
                    emitSnapshot(chunk, i, end = true, out)
                    phase = Phase.Output
                    if (i < chunk.size) feedOutput(chunk, i, chunk.size, out, canReuse = false)
                    return out
                }
            }
        }
        emitSnapshot(chunk, chunk.size, end = false, out)
        return out
    }

    private fun emitSnapshot(chunk: ByteArray, length: Int, end: Boolean, out: MutableList<TerminalFeed>) {
        if (length <= 0) return
        val bytes = if (length == chunk.size) chunk else chunk.copyOfRange(0, length)
        val start = !snapshotStarted
        snapshotStarted = true
        out += TerminalFeed.Snapshot(bytes, start = start, end = end)
    }

    private fun feedOutput(
        src: ByteArray,
        from: Int,
        end: Int,
        out: MutableList<TerminalFeed>,
        canReuse: Boolean,
    ) {
        if (from >= end) return
        if (size == 0) {
            val hit = firstPotentialRex(src, from, end)
            if (hit < 0) {
                val slice = if (canReuse && from == 0 && end == src.size) src else src.copyOfRange(from, end)
                out += TerminalFeed.Output(slice)
                return
            }
            val heldStart = stripRexMessages(src, from, end, hit, out, canReuse)
            if (heldStart < end) holdRange(src, heldStart, end)
            return
        }
        append(src, from, end)
        val hit = firstPotentialRex(buffer, 0, size)
        if (hit < 0) {
            out += TerminalFeed.Output(buffer.copyOfRange(0, size))
            clearBuffer()
            return
        }
        val heldStart = stripRexMessages(buffer, 0, size, hit, out, canReuse = false)
        holdRange(buffer, heldStart, size)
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

    private fun append(bytes: ByteArray, from: Int, end: Int) {
        val len = end - from
        val needed = size + len
        if (needed > buffer.size) {
            var capacity = if (buffer.isEmpty()) 256 else buffer.size
            while (capacity < needed) capacity = maxOf(capacity * 2, needed)
            buffer = buffer.copyOf(capacity)
        }
        bytes.copyInto(buffer, size, from, end)
        size = needed
    }

    private fun clearBuffer() {
        size = 0
        if (buffer.size > MAX_RETAINED_BUFFER) buffer = EMPTY
    }

    /** Keeps [src][[from]..[end]) as the start of the next message, reusing [buffer] when possible. */
    private fun holdRange(src: ByteArray, from: Int, end: Int) {
        val len = end - from
        if (len <= 0) {
            clearBuffer()
            return
        }
        if (src === buffer) {
            if (from > 0) buffer.copyInto(buffer, 0, from, end)
            size = len
            if (len <= MAX_RETAINED_BUFFER && buffer.size > MAX_RETAINED_BUFFER) {
                buffer = buffer.copyOf(maxOf(256, len))
            }
            return
        }
        if (len > buffer.size) {
            buffer = src.copyOfRange(from, end)
        } else {
            src.copyInto(buffer, 0, from, end)
        }
        size = len
    }

    /**
     * Appends output and in-band resize events from [from]..[end] to [feeds], returning the start
     * offset of held trailing bytes (or [end] when nothing is held).
     * Avoids intermediate buffering and copies when no Rex APC is stripped.
     */
    private fun stripRexMessages(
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
            when (val match = matchRexMessage(src, i, end)) {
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
    private fun matchRexMessage(buffer: ByteArray, start: Int, end: Int): RexMatch {
        var i = start + 2
        for (c in PREFIX) {
            if (i >= end) return RexMatch.Partial
            if (buffer[i] != c) return RexMatch.NotMine
            i++
        }
        for (b in nonceBytes) {
            if (i >= end) return RexMatch.Partial
            if (buffer[i] != b) return RexMatch.NotMine
            i++
        }
        if (i >= end) return RexMatch.Partial
        if (buffer[i] != SEMICOLON) return RexMatch.NotMine
        i++
        val payloadStart = i
        while (i < end) {
            if (buffer[i] == ESC && i + 1 < end && buffer[i + 1] == ST) {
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
        val SNAPSHOT_MAGIC = "GHOSTSNP".toByteArray(Charsets.US_ASCII)
        const val SNAPSHOT_PREFIX_BYTES = 10
        const val RECORD_HEADER_BYTES = 10
        const val TAG_FINISH = 6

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
