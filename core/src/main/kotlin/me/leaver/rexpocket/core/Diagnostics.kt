package me.leaver.rexpocket.core

import okio.utf8Size
import java.io.BufferedWriter
import java.io.File

/**
 * A diagnostics session: what the app does after a person turns recording on, written line by line
 * to [file] as it happens, so a bug that kills the app still leaves its story behind.
 *
 * A session ends by itself at [limitBytes] or [limitMillis] - half an hour of a terminal app is
 * hundreds of thousands of lines for something that is read by a human - and says so in the file.
 * Nothing is written once it has ended, so a forgotten session cannot grow on the phone.
 */
class DiagnosticsSession(
    private val file: File,
    private val limitBytes: Long = LIMIT_BYTES,
    private val limitMillis: Long = LIMIT_MILLIS,
    /** True to carry on with a session a previous process left behind. */
    append: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val startedAtMillis: Long = clock()
    private var written = if (append && file.isFile) file.length() else 0L

    /** Lines written so far, for the sheet that shows a recording running. */
    @Volatile var lines = 0
        private set

    @Volatile private var out: BufferedWriter? = runCatching {
        file.parentFile?.mkdirs()
        java.io.FileOutputStream(file, append).bufferedWriter()
    }.getOrNull()

    val running: Boolean get() = out != null

    /** Appends one line; false once the session is over, so the caller can stop asking. */
    @Synchronized
    fun line(text: String): Boolean {
        val sink = out ?: return false
        if (clock() - startedAtMillis >
            limitMillis
        ) {
            return refuse("the session ran its ${limitMillis / 60_000} minutes")
        }
        val size = text.utf8Size() + 1L
        if (written + size > limitBytes) return refuse("the session filled ${limitBytes / (1024 * 1024)} MB")
        val writtenOk = runCatching {
            sink.write(text)
            sink.write('\n'.code)
            sink.flush()
        }.isSuccess
        if (!writtenOk) return refuse("the file could not be written")
        written += size
        lines++
        return true
    }

    /** Ends the session, saying why in the file, and closes it. Safe to call twice. */
    @Synchronized
    fun end(reason: String) {
        val sink = out ?: return
        out = null
        runCatching { sink.write("— session ended: $reason\n") }
        runCatching { sink.close() }
    }

    private fun refuse(reason: String): Boolean {
        end(reason)
        return false
    }

    private companion object {
        const val LIMIT_BYTES = 4L * 1024 * 1024
        const val LIMIT_MILLIS = 30L * 60_000
    }
}

/** One labelled line of a report: what it is, and what it says. */
data class ReportedFact(val label: String, val value: String)

/** A named stretch of the log: the last few hours, or a recording someone made. */
data class ReportSection(val name: String, val lines: List<String>)

/**
 * The file a person attaches to a bug report: what the app and the phone are, what it was doing, and
 * what happened before it went wrong.
 *
 * The addresses and names the person's hosts go by are replaced before anything is written: a
 * tailnet name or a LAN address says who they are and nothing about the bug. Their shape stays, so
 * a report still says whether a host was on the local network or on the tailnet.
 */
class DiagnosticReport(
    private val title: String,
    private val facts: List<ReportedFact>,
    private val sections: List<ReportSection>,
    /** Addresses, host names and labels that must not leave the phone. */
    secrets: List<String>,
) {
    private sealed interface SecretRule {
        class Substring(val value: String) : SecretRule
        class Token(val value: String, val regex: Regex) : SecretRule
    }

    private val secretRules: List<SecretRule> = secrets.asSequence()
        .map { it.trim() }
        .filter { secret ->
            secret.length >= MIN_ASCII_SECRET ||
                (secret.length == MIN_SHORT_ASCII_SECRET && secret.all { it.code < 0x80 }) ||
                (secret.isNotEmpty() && secret.any { it.code >= 0x80 })
        }
        .distinctBy { it.lowercase() }
        .sortedByDescending { it.length }
        .map { secret ->
            if (secret.length < MIN_ASCII_SECRET && secret.all { it.code < 0x80 }) {
                SecretRule.Token(
                    secret,
                    Regex("""(?<![A-Za-z0-9])${Regex.escape(secret)}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE),
                )
            } else {
                SecretRule.Substring(secret)
            }
        }
        .toList()

    /**
     * The report, kept to [limit] characters of log when a session has run for a while: a file
     * travels happily at a few megabytes, a paste into an issue box does not.
     */
    fun text(limit: Int = Int.MAX_VALUE): String {
        val head = StringBuilder()
        head.appendLine(masked(title))
        head.appendLine()
        for (fact in facts) head.appendLine("${fact.label}: ${masked(fact.value)}")
        head.appendLine()
        val bound = limit.coerceAtLeast(0)
        if (sections.all { it.lines.isEmpty() }) {
            val empty = "events:\n  (none)\n"
            if (head.length + empty.length <= bound) head.append(empty)
            return if (head.length <= bound) head.toString() else head.substring(0, bound)
        }
        if (limit == Int.MAX_VALUE) {
            for (section in sections) {
                if (section.lines.isEmpty()) continue
                head.append(section.name).append(":\n")
                for (line in section.lines) head.append("  ").append(masked(line)).append('\n')
            }
            return head.toString()
        }
        // Select and mask only from the tail so megabytes of discarded history are never regex-scanned.
        val room = (bound - head.length).coerceAtLeast(0)
        val trimmedRoom = (bound - head.length - NOTE_ROOM).coerceAtLeast(0)
        var remaining = 0
        for (section in sections) {
            if (section.lines.isNotEmpty()) remaining += 1 + section.lines.size
        }
        val kept = ArrayDeque<String>()
        var keptLen = 0
        var dropped = 0
        var exceeded = false
        fun pushLine(formatted: String): Boolean {
            remaining--
            if (keptLen + formatted.length > room) {
                exceeded = true
                // Re-trim if we just crossed the full budget and now need NOTE_ROOM for the banner.
                while (kept.isNotEmpty() && keptLen > trimmedRoom) {
                    keptLen -= kept.removeFirst().length
                    dropped++
                }
                dropped += 1 + remaining
                return false
            }
            kept.addFirst(formatted)
            keptLen += formatted.length
            return true
        }
        outer@ for (sIdx in sections.lastIndex downTo 0) {
            val section = sections[sIdx]
            if (section.lines.isEmpty()) continue
            for (lIdx in section.lines.lastIndex downTo 0) {
                if (!pushLine("  ${masked(section.lines[lIdx])}\n")) break@outer
            }
            if (!pushLine("${section.name}:\n")) break@outer
        }
        if (exceeded && dropped > 0) {
            val note = "  ($dropped earlier lines left out)\n"
            if (head.length + note.length + keptLen <= bound) head.append(note)
        }
        for (line in kept) head.append(line)
        return if (head.length <= bound) head.toString() else head.substring(0, bound)
    }

    private fun masked(text: String): String {
        var out = text
        if (mayContainIpv4(out)) {
            out = IPV4.replace(out) { "${it.groups[1]!!.value}.${it.groups[2]!!.value}.x.x" }
        }
        if (mayContainIpv6(out)) {
            out = IPV6.replace(out) { maskedIpv6(it.value) }
        }
        if (out.contains(".net", ignoreCase = true)) {
            out = TAILNET_NAME.replace(out) { "$PLACEHOLDER.${it.groups[1]!!.value.lowercase()}.net" }
        }
        // Longest first: one host's address can be the start of another's. Replace via a private-use
        // sentinel so a secret that is a substring of "<hidden>" cannot rewrite earlier placeholders.
        for (rule in secretRules) {
            out = when (rule) {
                is SecretRule.Substring -> out.replace(rule.value, PLACEHOLDER, ignoreCase = true)

                is SecretRule.Token ->
                    if (out.contains(rule.value, ignoreCase = true)) rule.regex.replace(out, PLACEHOLDER) else out
            }
        }
        return if (PLACEHOLDER in out) out.replace(PLACEHOLDER, HIDDEN) else out
    }

    private fun mayContainIpv4(text: String): Boolean {
        var dots = 0
        val last = text.length - 1
        for (i in 1 until last) {
            if (text[i] == '.' && text[i - 1] in '0'..'9' && text[i + 1] in '0'..'9') {
                if (++dots >= 3) return true
            }
        }
        return false
    }

    private fun mayContainIpv6(text: String): Boolean {
        var colons = 0
        var prevColon = false
        for (i in text.indices) {
            if (text[i] == ':') {
                if (prevColon) return true
                colons++
                if (colons >= 7) return true
                prevColon = true
            } else {
                prevColon = false
            }
        }
        return false
    }

    /** `2409:8a00::1` becomes `2409:x:x`; an address with no first group, such as `::1`, becomes `::x`. */
    private fun maskedIpv6(address: String): String =
        address.substringBefore(':').let { first -> if (first.isEmpty()) "::x" else "$first:x:x" }

    private companion object {
        const val HIDDEN = "<hidden>"
        const val PLACEHOLDER = "\uE000"
        const val MIN_ASCII_SECRET = 3
        const val MIN_SHORT_ASCII_SECRET = 2

        /** Room for the note that says lines were left out. */
        const val NOTE_ROOM = 64

        /** Keeps the network the address belongs to, which is what says LAN or public. */
        val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")

        /**
         * An IPv6 address, which names the phone's own line: only its first group stays, which says
         * what kind of network it is (`fe80` link-local, `fd` private, a global prefix). Written out
         * in full it has seven colons, shortened it has `::`; a clock time has neither, so it is
         * left alone.
         */
        const val GROUP = "[0-9A-Fa-f]{1,4}"
        val IPV6 = Regex(
            """(?<![\w:.])(?:(?:$GROUP:){7}$GROUP|(?:$GROUP(?::$GROUP)*)?::(?:$GROUP(?::$GROUP)*)?)(?![\w:])""",
        )

        /** A MagicDNS name is the person's node name; the tailnet's suffix says nothing about them. */
        val TAILNET_NAME = Regex("""\b(?:[A-Za-z0-9][A-Za-z0-9-]*\.)+(ts|tailscale)\.net\b""", RegexOption.IGNORE_CASE)
    }
}
