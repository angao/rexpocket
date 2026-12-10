package me.leaver.rexpocket.core

import org.json.JSONObject

/** Splits the first bytes of a Rex terminal stream off: they are a `GHOSTSNP` snapshot of the pane. */
internal object SnapshotFrame {
    private val MAGIC = "GHOSTSNP".toByteArray(Charsets.US_ASCII)
    private const val VERSION_BYTES = 2
    private const val RECORD_HEADER = 10
    private const val TAG_FINISH = 6

    /** Longest record this accepts; the format's pages are far smaller, and a wrong guess must not wait forever. */
    private const val MAX_RECORD = 64 * 1024 * 1024

    /**
     * Length of the snapshot at the start of [bytes], or null while more bytes are needed. Malformed
     * input returns -1: the caller then treats it as program output rather than losing it.
     */
    fun length(bytes: ByteArray, size: Int = bytes.size): Int {
        for (i in 0 until minOf(size, MAGIC.size)) if (bytes[i] != MAGIC[i]) return -1
        if (size < MAGIC.size + VERSION_BYTES) return 0
        var at = MAGIC.size + VERSION_BYTES
        while (true) {
            if (at + RECORD_HEADER > size) return 0
            val tag = readShort(bytes, at)
            val payload = readInt(bytes, at + 2)
            if (payload < 0 || payload > MAX_RECORD) return -1
            val end = at + RECORD_HEADER + payload
            if (end > size) return 0
            if (tag == TAG_FINISH) return end
            at = end
        }
    }

    private fun readShort(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

    private fun readInt(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or
            ((bytes[at + 1].toInt() and 0xff) shl 8) or
            ((bytes[at + 2].toInt() and 0xff) shl 16) or
            ((bytes[at + 3].toInt() and 0xff) shl 24)
}

/** Something to put into the terminal's emulator, in the order it arrived. */
sealed interface TerminalFeed {
    /** The whole pane as Rex has it: the start of every stream, and again after a reconnect. */
    class Snapshot(val bytes: ByteArray) : TerminalFeed

    /** Program output, with Rex's own messages taken out. */
    class Output(val bytes: ByteArray) : TerminalFeed

    /** Server-authoritative grid resize barrier embedded at the exact PTY byte boundary. */
    data class Resize(val columns: Int, val rows: Int, val cellWidthPx: Int = 0, val cellHeightPx: Int = 0) : TerminalFeed
}

/**
 * Turns the bytes of a terminal data stream into what the emulator takes. A stream begins with a
 * `GHOSTSNP` snapshot; after it, program output arrives with Rex's own messages in it, each an
 * `ESC _ rex1;<nonce>;<json> ESC \` carrying a resize or a theme. Valid resize messages become
 * ordered [TerminalFeed.Resize] barriers so the emulator changes grid size at the exact byte
 * boundary the server resized the PTY; other Rex messages are dropped here, while one whose nonce
 * differs was printed by a program and is kept.
 *
 * Not thread-safe: one reader feeds it in order.
 */
internal class StreamDecoder(private val nonce: ULong) {
    private val nonceText = nonce.toString()

    /**
     * The bytes of the stream not decoded yet, and how many of [buffer] they occupy. A large
     * snapshot arrives in whatever pieces the network hands over - many small ones over SSH - so
     * appending grows the array geometrically instead of copying all of it on every piece.
     */
    private var buffer = ByteArray(0)
    private var size = 0
    private var snapshotDone = false

    /** Takes the next bytes of the stream and returns what is ready to be shown. */
    fun feed(bytes: ByteArray): List<TerminalFeed> {
        if (bytes.isEmpty()) return emptyList()
        append(bytes)
        val out = ArrayList<TerminalFeed>(2)
        var at = 0
        if (!snapshotDone) {
            when (val length = SnapshotFrame.length(buffer, size)) {
                0 -> return out // Still incomplete, and it may be a snapshot yet.
                -1 -> snapshotDone = true
                else -> {
                    out += TerminalFeed.Snapshot(buffer.copyOfRange(0, length))
                    at = length
                    snapshotDone = true
                }
            }
        }
        consume(stripRexMessages(buffer, at, size, out))
        return out
    }

    /** Appends without copying the old bytes every time: a snapshot can be megabytes. */
    private fun append(bytes: ByteArray) {
        val needed = size + bytes.size
        if (needed > buffer.size) {
            var capacity = if (buffer.isEmpty()) 256 else buffer.size
            while (capacity < needed) capacity = maxOf(capacity * 2, needed)
            buffer = buffer.copyOf(capacity)
        }
        bytes.copyInto(buffer, size)
        size = needed
    }

    /** Keeps [rest] as the start of the next message, in the same array when there is room. */
    private fun consume(rest: ByteArray) {
        if (rest.size > buffer.size) buffer = rest.copyOf() else rest.copyInto(buffer, 0)
        size = rest.size
    }

    /** Appends output and in-band resize events from [from]..[end] to [feeds], returning held trailing bytes. */
    private fun stripRexMessages(buffer: ByteArray, from: Int, end: Int, feeds: MutableList<TerminalFeed>): ByteArray {
        val out = java.io.ByteArrayOutputStream(end - from)
        fun flushOutput() {
            if (out.size() > 0) {
                feeds += TerminalFeed.Output(out.toByteArray())
                out.reset()
            }
        }
        var i = from
        while (i < end) {
            // An escape sequence split by the end of this message: the next byte says whether it is
            // one of Rex's, so it waits.
            if (buffer[i] == ESC && i + 1 >= end) {
                flushOutput()
                return buffer.copyOfRange(i, end)
            }
            if (buffer[i] == ESC && buffer[i + 1] == APC) {
                when (val match = matchRexMessage(buffer, i, end)) {
                    is RexMatch.Mine -> {
                        parseRexResize(buffer, match.payloadStart, match.payloadEnd)?.let { resize ->
                            flushOutput()
                            feeds += resize
                        }
                        i = match.end
                    }
                    RexMatch.Partial -> {
                        if (end - i <= MAX_HELD) {
                            flushOutput()
                            return buffer.copyOfRange(i, end)
                        }
                        out.write(buffer[i].toInt())
                        i++
                    }
                    RexMatch.NotMine -> {
                        out.write(buffer[i].toInt())
                        i++
                    }
                }
                continue
            }
            out.write(buffer[i].toInt())
            i++
        }
        flushOutput()
        return ByteArray(0)
    }

    /** Whether the APC at [start] is one of Rex's, complete ([RexMatch.Mine]) or still arriving. */
    private fun matchRexMessage(buffer: ByteArray, start: Int, end: Int): RexMatch {
        var i = start + 2
        for (c in PREFIX) {
            if (i >= end) return RexMatch.Partial
            if (buffer[i] != c) return RexMatch.NotMine
            i++
        }
        for (c in nonceText) {
            if (i >= end) return RexMatch.Partial
            if (buffer[i] != c.code.toByte()) return RexMatch.NotMine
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
        val PREFIX = "rex1;".toByteArray(Charsets.US_ASCII)
        const val ESC = 0x1b.toByte()
        const val APC = '_'.code.toByte()
        const val ST = '\\'.code.toByte()
        const val SEMICOLON = ';'.code.toByte()

        /** A program that prints the start of a Rex message and never ends it must not stall the screen. */
        const val MAX_HELD = 64 * 1024
    }
}
