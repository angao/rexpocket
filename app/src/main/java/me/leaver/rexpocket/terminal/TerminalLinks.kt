package me.leaver.rexpocket.terminal

import java.net.URI
import java.net.URLDecoder

/** A link long-pressed in the terminal: either a web URL or a local file/document path on the host. */
internal sealed interface TerminalLink {
    val text: String
    data class Web(val url: String) : TerminalLink {
        override val text: String get() = url
    }
    data class File(val path: String) : TerminalLink {
        override val text: String get() = path
    }
}

/** Finding the web link or document path under a cell: OSC 8 hyperlinks come from the terminal, others from the text. */
internal object TerminalLinks {
    private val webCandidate =
        Regex("""(?i)(?<![A-Za-z0-9_@/])(?:https?://|www\.)[^\s\p{Cc}<>"`“”‘’。，；：！？、（）【】《》「」『』]+""")
    private val fileUriCandidate =
        Regex("""(?i)(?<![A-Za-z0-9_@/])file://[^\s\p{Cc}<>"`“”‘’。，；：！？、（）【】《》「」『』]+""")
    private val docPathCandidate = Regex(
        """(?i)(?<![\p{L}\p{N}_@/~])(?:~?/)?(?:[\p{L}\p{N}._+-]+/)*[\p{L}\p{N}._+-]+\.(?:md|markdown|mdx|pdf|epub|rst|html?|csv|tsv|docx|pptx|xlsx|ods|excalidraw)(?::\d+(?::\d+)?)?(?:#L\d+(?:-L?\d+)?)?(?![\p{L}\p{N}_/])""",
    )
    private val trailingLineRef = Regex("""(?::\d+(?::\d+)?|#L\d+(?:-L?\d+)?)$""", RegexOption.IGNORE_CASE)

    /** The address if it is a plain web page, else null: nothing else is offered to open in the phone browser. */
    fun webUrl(value: String): String? {
        val normalized = if (value.startsWith("www.", ignoreCase = true)) "https://$value" else value
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
        val web = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
        return normalized.takeIf { web && !uri.host.isNullOrBlank() }
    }

    /** Extracts a local path from a `file://` URI, decoding percent-escapes and stripping `#...` / `?query`. */
    fun fileUriPath(value: String): String? {
        if (!value.startsWith("file://", ignoreCase = true)) return null
        val uri = runCatching { URI(value) }.getOrNull()
        val rawPath = uri?.rawPath?.takeIf { it.isNotEmpty() }
            ?: value.substring(7).substringBefore('#').substringBefore('?')
                .let { rest ->
                    val slash = rest.indexOf('/')
                    if (slash >= 0) rest.substring(slash) else return null
                }
        val decoded = runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: rawPath
        return decoded.takeIf { it.isNotBlank() }
    }

    /** Accepts an OSC 8 hyperlink when it is a web URL or a `file://` URI. */
    fun hyperlinkTarget(value: String): TerminalLink? =
        webUrl(value)?.let(TerminalLink::Web) ?: fileUriPath(value)?.let(TerminalLink::File)

    /** Resolves a printed file path against the pane's working directory [cwd] when it is relative. */
    fun resolvePath(path: String, cwd: String?): String {
        val clean = trailingLineRef.replace(path.trim(), "")
        if (clean.startsWith("/") || clean.startsWith("~") || cwd.isNullOrEmpty()) return clean
        return "${cwd.trimEnd('/')}/${clean.removePrefix("./")}"
    }

    /**
     * The web address, `file://` URI, or printed document path (such as Markdown or PDF) over the
     * cell at [column], [row]. An address the terminal wrapped onto the next row is one address; a
     * stray full stop, comma or closing bracket after it is not part of it.
     */
    fun targetAt(frame: TerminalFrame, column: Int, row: Int): TerminalLink? {
        val line = logicalLine(frame, column, row) ?: return null
        return firstMatch(line, webCandidate) { webUrl(it)?.let(TerminalLink::Web) }
            ?: firstMatch(line, fileUriCandidate) { fileUriPath(it)?.let(TerminalLink::File) }
            ?: firstMatch(line, docPathCandidate) { TerminalLink.File(trailingLineRef.replace(it, "")) }
    }

    /**
     * Only a printed web address (`http://`, `https://`, or `www.`) over the cell at [column],
     * [row]. Used for single-tap link opening so file paths and plain text never launch externally.
     */
    fun webTargetAt(frame: TerminalFrame, column: Int, row: Int): TerminalLink.Web? {
        val line = logicalLine(frame, column, row) ?: return null
        return firstMatch(line, webCandidate) { webUrl(it)?.let(TerminalLink::Web) }
    }

    /**
     * Returns per-row column masks for the soft-wrapped logical line spanning [top]..[bottom]
     * (indexed by `row - top`), or null when no web URL falls anywhere on that logical line.
     */
    fun webUrlColumnsForLogicalLine(frame: TerminalFrame, top: Int, bottom: Int): Array<BooleanArray?>? {
        val columns = frame.columns
        if (columns <= 0 || top < 0 || bottom < top || bottom >= frame.rows) return null
        if (!logicalLineMayContainWebUrl(frame, top, bottom, columns)) return null

        val rowCount = bottom - top + 1
        val text = StringBuilder(rowCount * columns)
        val cellStarts = IntArray(rowCount * columns) { -1 }
        val cellEnds = IntArray(rowCount * columns)
        for (r in top..bottom) {
            val rd = frame.row(r)
            val rowBase = (r - top) * columns
            for (c in 0 until columns) {
                val width = rd.width(c)
                if (width == 0) continue
                val startIndex = text.length
                if (rd.isBlank(c)) text.append(' ') else rd.appendCellText(c, text)
                cellStarts[rowBase + c] = startIndex
                cellEnds[rowBase + c] = text.length
            }
        }
        val lineText = text.toString()
        if (!lineText.contains("://") && !lineText.contains("www.", ignoreCase = true)) return null

        var masks: Array<BooleanArray?>? = null
        for (match in webCandidate.findAll(lineText)) {
            val value = trimTail(match.value)
            if (webUrl(value) == null) continue
            val urlStart = match.range.first
            val urlEnd = urlStart + value.length
            for (r in top..bottom) {
                val rd = frame.row(r)
                val rowIdx = r - top
                val rowBase = rowIdx * columns
                for (c in 0 until columns) {
                    val cs = cellStarts[rowBase + c]
                    if (cs < 0) continue
                    val ce = cellEnds[rowBase + c]
                    if (ce > urlStart && cs < urlEnd) {
                        val all = masks ?: arrayOfNulls<BooleanArray>(rowCount).also { masks = it }
                        val out = all[rowIdx] ?: BooleanArray(columns).also { all[rowIdx] = it }
                        val width = rd.width(c).coerceAtLeast(1)
                        val endCol = (c + width).coerceAtMost(columns)
                        for (k in c until endCol) out[k] = true
                    }
                }
            }
        }
        return masks
    }

    /**
     * Returns a per-column mask marking cells on [row] that belong to a plain-text web URL
     * (including URLs soft-wrapped across adjacent rows), or null when no web URL falls on [row].
     */
    fun webUrlColumnsForRow(frame: TerminalFrame, row: Int): BooleanArray? {
        if (frame.columns <= 0 || row !in 0 until frame.rows) return null
        if (frame.row(row).textUsed == 0) return null
        var top = row
        while (top > 0 && frame.wrapped(top - 1)) top--
        var bottom = row
        while (bottom < frame.rows - 1 && frame.wrapped(bottom)) bottom++
        return webUrlColumnsForLogicalLine(frame, top, bottom)?.get(row - top)
    }

    private fun logicalLineMayContainWebUrl(frame: TerminalFrame, top: Int, bottom: Int, columns: Int): Boolean {
        var sawColon = false
        var sawW = false
        for (r in top..bottom) {
            val rowData = frame.row(r)
            if (rowData.textUsed == 0) continue
            for (c in 0 until columns) {
                if (rowData.width(c) == 0 || rowData.isBlank(c)) continue
                val cp = rowData.singleCodePoint(c)
                if (cp == ':'.code) {
                    sawColon = true
                } else if (cp == '/'.code && sawColon) {
                    return true
                } else if (cp == 'w'.code || cp == 'W'.code) {
                    sawW = true
                } else if (cp == '.'.code && sawW) {
                    return true
                }
            }
        }
        return false
    }

    private fun <T : TerminalLink> firstMatch(line: LogicalLine, pattern: Regex, normalize: (String) -> T?): T? {
        for (match in pattern.findAll(line.text)) {
            val value = trimTail(match.value)
            if (line.pressed in match.range.first until match.range.first + value.length) {
                return normalize(value)
            }
        }
        return null
    }

    private class LogicalLine(val text: String, val pressed: Int)

    private fun logicalLine(frame: TerminalFrame, column: Int, row: Int): LogicalLine? {
        if (column !in 0 until frame.columns || row !in 0 until frame.rows) return null
        var top = row
        while (top > 0 && frame.wrapped(top - 1)) top--
        var bottom = row
        while (bottom < frame.rows - 1 && frame.wrapped(bottom)) bottom++

        val text = StringBuilder()
        var pressed = -1
        for (r in top..bottom) {
            val rowData = frame.row(r)
            for (c in 0 until frame.columns) {
                val width = rowData.width(c)
                if (width == 0) continue
                val startIndex = text.length
                if (rowData.isBlank(c)) text.append(' ') else rowData.appendCellText(c, text)
                if (pressed < 0 && r == row && column >= c && column < c + width) {
                    pressed = startIndex
                }
            }
        }
        if (pressed < 0) return null
        return LogicalLine(text.toString(), pressed)
    }

    private fun trimTail(match: String): String {
        var value = match
        while (value.isNotEmpty()) {
            val last = value.last()
            val opener = when (last) {
                ')' -> '('
                ']' -> '['
                '}' -> '{'
                else -> null
            }
            val unbalanced = opener != null && value.count { it == last } > value.count { it == opener }
            if (last in ".,;!:'’" || unbalanced) value = value.dropLast(1) else break
        }
        return value
    }
}
