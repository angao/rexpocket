package me.leaver.rexpocket.core

import okio.utf8Size
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream

/**
 * The last few hours of what the app did, written as it happens and rotated.
 *
 * A person reports a bug after it happened, not while it happens, so the record cannot start when
 * they open the diagnostics sheet: it runs all along, keeps a bounded tail on the phone, and the
 * report takes the end of it. It never leaves the phone unmasked (see [DiagnosticReport]) and can
 * never grow: at [limitBytes] the file is rotated to `.1`, keeping at most one backup.
 */
class EventJournal(private val file: File, private val limitBytes: Long = LIMIT_BYTES) {
    private class OpenSink(val writer: BufferedWriter, var written: Long) {
        var pendingFlushLines = 0
        var hasFlushed = false
        var lastFlushNs = 0L
    }

    private var sink: OpenSink? = null

    /** Appends one line, rotating first when the file is full. */
    @Synchronized
    fun line(text: String) {
        if (limitBytes <= 0L) return
        val maxContentBytes = (limitBytes - 1L).coerceAtLeast(0L)
        val rawSize = text.utf8Size()
        val bounded: String
        val contentSize: Long
        if (rawSize <= maxContentBytes) {
            bounded = text
            contentSize = rawSize
        } else {
            bounded = truncateUtf8(text, maxContentBytes)
            contentSize = bounded.utf8Size()
        }
        val size = contentSize + 1L
        var open = openSink() ?: return
        if (open.written + size > limitBytes) {
            rotate()
            open = openSink() ?: return
        }
        runCatching {
            open.writer.write(bounded)
            open.writer.write('\n'.code)
            open.pendingFlushLines++
            val now = System.nanoTime()
            if (!open.hasFlushed || open.pendingFlushLines >= FLUSH_LINES ||
                now - open.lastFlushNs >= FLUSH_INTERVAL_NS
            ) {
                open.writer.flush()
                open.pendingFlushLines = 0
                open.hasFlushed = true
                open.lastFlushNs = now
            }
        }.onSuccess { open.written += size }.onFailure { close() }
    }

    /** Flushes any buffered lines to disk. */
    @Synchronized
    fun flush() {
        val open = sink ?: return
        if (open.pendingFlushLines == 0) return
        runCatching {
            open.writer.flush()
            open.pendingFlushLines = 0
            open.hasFlushed = true
            open.lastFlushNs = System.nanoTime()
        }.onFailure { close() }
    }

    /**
     * The last [maxLines] lines, oldest first, reaching back into the rotated `.1` file when the
     * current one is shorter than that.
     */
    @Synchronized
    fun tail(maxLines: Int): List<String> {
        if (maxLines <= 0) return emptyList()
        flush()
        fun readTail(source: File, limit: Int): ArrayDeque<String>? {
            if (limit <= 0 || !source.exists()) return null
            val ring = ArrayDeque<String>(minOf(limit, 256))
            runCatching {
                source.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (ring.size == limit) ring.removeFirst()
                        ring.addLast(line)
                    }
                }
            }
            return ring.takeIf { it.isNotEmpty() }
        }
        val current = readTail(file, maxLines)
        val remaining = maxLines - (current?.size ?: 0)
        val older = if (remaining > 0) readTail(backup(), remaining) else null
        if (older == null) return current ?: emptyList()
        if (current == null) return older
        val out = ArrayList<String>(older.size + current.size)
        out.addAll(older)
        out.addAll(current)
        return out
    }

    private fun backup() = File(file.parentFile, "${file.name}.1")

    private fun openSink(): OpenSink? {
        sink?.let { return it }
        val opened = runCatching {
            file.parentFile?.mkdirs()
            val length = file.length()
            OpenSink(FileOutputStream(file, true).bufferedWriter(), length)
        }.getOrNull() ?: return null
        sink = opened
        return opened
    }

    /** Moves the full file aside, dropping the oldest one: the tail is what a report wants. */
    private fun rotate() {
        close()
        runCatching {
            val rotated = backup()
            rotated.delete()
            if (!file.renameTo(rotated) && file.exists()) {
                FileOutputStream(file, false).close()
            }
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Long): String {
        if (maxBytes <= 0L) return ""
        var lo = 0
        var hi = maxBytes.coerceAtMost(text.length.toLong()).toInt()
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (text.utf8Size(0, mid) <= maxBytes) lo = mid else hi = mid - 1
        }
        var end = lo
        if (end in 1 until text.length && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }

    private fun close() {
        val open = sink ?: return
        sink = null
        runCatching { open.writer.close() }
    }

    private companion object {
        const val LIMIT_BYTES = 1L * 1024 * 1024
        const val FLUSH_LINES = 16
        const val FLUSH_INTERVAL_NS = 5_000_000_000L
    }
}
