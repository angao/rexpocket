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
class EventJournal(
    private val file: File,
    private val limitBytes: Long = LIMIT_BYTES,
) {
    private class OpenSink(val writer: BufferedWriter) {
        var pendingFlushLines = 0
        var lastFlushNs: Long? = null
    }

    private var sink: OpenSink? = null
    private var written = -1L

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
        if (written + size > limitBytes) {
            rotate()
            open = openSink() ?: return
        }
        runCatching {
            open.writer.write(bounded)
            open.writer.write('\n'.code)
            open.pendingFlushLines++
            val now = System.nanoTime()
            val last = open.lastFlushNs
            if (last == null || open.pendingFlushLines >= FLUSH_LINES || now - last >= FLUSH_INTERVAL_NS) {
                open.writer.flush()
                open.pendingFlushLines = 0
                open.lastFlushNs = now
            }
        }.onSuccess { written += size }.onFailure { close() }
    }

    /** Flushes any buffered lines to disk. */
    @Synchronized
    fun flush() {
        val open = sink ?: return
        if (open.pendingFlushLines == 0) return
        runCatching {
            open.writer.flush()
            open.pendingFlushLines = 0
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
        val chunks = ArrayList<List<String>>(2)
        var remaining = maxLines
        fun takeFrom(source: File) {
            if (remaining <= 0 || !source.exists()) return
            val ring = ArrayDeque<String>(minOf(remaining, 256))
            runCatching {
                source.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (ring.size == remaining) ring.removeFirst()
                        ring.addLast(line)
                    }
                }
            }
            if (ring.isNotEmpty()) {
                chunks.add(ring.toList())
                remaining -= ring.size
            }
        }
        takeFrom(file)
        takeFrom(backup())
        if (chunks.isEmpty()) return emptyList()
        if (chunks.size == 1) return chunks[0]
        val out = ArrayList<String>(maxLines - remaining)
        for (i in chunks.lastIndex downTo 0) out.addAll(chunks[i])
        return out
    }

    private fun backup() = File(file.parentFile, "${file.name}.1")

    private fun openSink(): OpenSink? {
        sink?.let { return it }
        val opened = runCatching {
            file.parentFile?.mkdirs()
            if (written < 0L) written = file.length()
            OpenSink(FileOutputStream(file, true).bufferedWriter())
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
        written = -1L
        runCatching { open.writer.close() }
    }

    private companion object {
        const val LIMIT_BYTES = 1L * 1024 * 1024
        const val FLUSH_LINES = 16
        const val FLUSH_INTERVAL_NS = 1_000_000_000L
    }
}
