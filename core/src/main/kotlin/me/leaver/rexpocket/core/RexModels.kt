package me.leaver.rexpocket.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

data class Endpoint(
    val host: String,
    val port: Int = 7297,
    val plaintext: Boolean = true,
    /** The SSH account when this host is reached over SSH, null when Rex listens on a port. */
    val sshUser: String? = null,
    /** True when this host is reached over a Rex pairing tunnel (Tailcat WireGuard+PSK). */
    val viaPairing: Boolean = false,
) {
    val viaSsh: Boolean get() = !sshUser.isNullOrBlank()

    fun ws(path: String): String {
        if (viaSsh) return "ws://$SSH_HOST:$SSH_PORT$path"
        if (viaPairing) return "ws://$PAIRING_HOST:$PAIRING_PORT$path"
        val scheme = if (plaintext) "ws" else "wss"
        return "$scheme://${normalizedHost()}:$port$path"
    }

    /** What the screens and a report call this connection: the address as the person typed it. */
    fun label(): String = when {
        viaPairing -> host
        viaSsh -> "$sshUser@$host:$port"
        else -> "$host:$port"
    }

    private fun normalizedHost(): String {
        var h = host.trim()
        for (prefix in SCHEME_PREFIXES) {
            if (h.startsWith(prefix, ignoreCase = true)) {
                h = h.substring(prefix.length)
                break
            }
        }
        h = h.trimEnd('/')
        val slash = h.indexOf('/')
        if (slash >= 0) h = h.substring(0, slash)
        if (h.startsWith('[') && h.contains(']')) return h.substring(0, h.indexOf(']') + 1)
        if (h.count { it == ':' } > 1) return "[$h]"
        val colon = h.lastIndexOf(':')
        if (colon > 0 && h.substring(colon + 1).all { it.isDigit() }) return h.substring(0, colon)
        return h
    }

    companion object {
        /** Virtual host forwarded by the paired tunnel's loopback SOCKS5 proxy to port 80 inside WireGuard. */
        const val PAIRING_HOST = "rex.paired"
        const val PAIRING_PORT = 80

        /** No listener lives here: the SSH socket factory turns every connection into a channel. */
        private const val SSH_HOST = "127.0.0.1"
        private const val SSH_PORT = 7297
        private val SCHEME_PREFIXES = arrayOf("http://", "https://", "ws://", "wss://")
    }
}

data class Welcome(
    val clientId: String,
    val reconnectToken: String?,
    val resumed: Boolean,
    val apiRevision: Int,
    val maxMessageBytes: Int,
)

data class ListedSession(val id: String, val label: String)

data class BlockInfo(val id: String, val label: String, val creator: String?, val owner: String?)

/** Minimum and maximum split ratios enforced when interactively resizing panes. */
const val MIN_SPLIT_RATIO = 0.15f
const val MAX_SPLIT_RATIO = 0.85f

enum class SplitDirection { Horizontal, Vertical }

/**
 * Binary split layout tree for a tab, mirroring Rex's layer `layout`.
 */
sealed interface LayoutNode {
    data class Leaf(val blockId: String) : LayoutNode

    data class Split(val direction: SplitDirection, val ratio: Float, val before: LayoutNode, val after: LayoutNode) :
        LayoutNode {
        val beforeBlockId: String get() = before.boundaryBlockId(direction, isBefore = true)
        val afterBlockId: String get() = after.boundaryBlockId(direction, isBefore = false)

        /** Stable key identifying this divider by its adjacent boundary blocks and axis. */
        val id: String get() = "$beforeBlockId|$afterBlockId|$direction"
    }

    /**
     * Picks a leaf block on the side of this subtree that directly touches a parent split
     * divider along [targetDirection]. On same-axis nested splits, steps toward the divider; on
     * cross-axis splits, picks `before` consistently on both sides so the returned blocks share
     * an overlapping segment along the divider.
     */
    fun boundaryBlockId(targetDirection: SplitDirection, isBefore: Boolean): String = when (this) {
        is Leaf -> blockId

        is Split -> if (direction == targetDirection) {
            if (isBefore) {
                after.boundaryBlockId(targetDirection, isBefore = true)
            } else {
                before.boundaryBlockId(targetDirection, isBefore = false)
            }
        } else {
            before.boundaryBlockId(targetDirection, isBefore)
        }
    }
}

/** Where a pane sits in its tab: the rectangle Rex laid it out in, in 0..1 of the window. */
data class PanePlacement(val blockId: String, val x: Float, val y: Float, val width: Float, val height: Float)

data class WindowInfo(
    val id: String,
    val label: String,
    val focusedBlockId: String?,
    val blocks: List<BlockInfo>,
    /** The tab's split layout, in [blocks] order; empty when Rex sent no layout tree. */
    val placements: List<PanePlacement> = emptyList(),
    /** The tab's binary split layout tree, when Rex sent a structured `layout`. */
    val layout: LayoutNode? = null,
) {
    /** The pane this tab shows on the phone: its focused block, or its first one. */
    fun focusedBlock(): BlockInfo? = blocks.firstOrNull { it.id == focusedBlockId } ?: blocks.firstOrNull()

    /** Returns the split tree when this tab contains a split layout, else null. */
    fun splitLayout(): LayoutNode.Split? = layout as? LayoutNode.Split
}

data class SessionView(
    val revision: Long,
    val sessionId: String,
    val label: String,
    val activeWindowId: String?,
    val windows: List<WindowInfo>,
) {
    fun activeWindow(): WindowInfo? = windows.firstOrNull { it.id == activeWindowId } ?: windows.firstOrNull()

    fun focusedBlock(): BlockInfo? = activeWindow()?.focusedBlock()

    /**
     * The pane to show when this session is opened: the one the phone showed last time, if it
     * still exists, otherwise the one Rex has focused, which is where the desktop is. Asked for a
     * tab, [windowId], it is a pane of that tab: the remembered one if it is there, else the tab's
     * own focus. Choosing the pane up front lets one focus call switch the tab and the pane.
     */
    fun paneToShow(remembered: String?, windowId: String? = null): BlockInfo? {
        val tab = windowId?.let { id -> windows.firstOrNull { it.id == id } }
        if (tab != null) return remembered?.let { id -> tab.blocks.firstOrNull { it.id == id } } ?: tab.focusedBlock()
        return remembered?.let(::findBlock) ?: focusedBlock()
    }

    fun allBlocks(): List<BlockInfo> = windows.flatMap { it.blocks }

    fun findBlock(id: String): BlockInfo? {
        for (w in windows) {
            for (b in w.blocks) if (b.id == id) return b
        }
        return null
    }

    fun containsBlock(id: String): Boolean = findBlock(id) != null

    inline fun anyBlock(predicate: (BlockInfo) -> Boolean): Boolean {
        for (w in windows) {
            for (b in w.blocks) if (predicate(b)) return true
        }
        return false
    }

    inline fun forEachBlock(action: (BlockInfo) -> Unit) {
        for (w in windows) {
            for (b in w.blocks) action(b)
        }
    }

    internal fun isSoleBlock(id: String): Boolean {
        var matched = false
        forEachBlock { b ->
            if (matched || b.id != id) return false
            matched = true
        }
        return matched
    }

    /**
     * This view as the phone shows it, on its own [place] - the pane it chose - and each tab's
     * remembered pane in [windowPlaces], rather than on the tab and pane Rex has active, which is
     * the desktop's: Rex keeps one active tab per session for every client. Kept while each pane
     * exists; once a pane closes, Rex's choice is used again.
     */
    fun placedAt(place: String?, windowPlaces: Map<String, String> = emptyMap()): SessionView {
        val activeWindow = place?.let { id -> windows.firstOrNull { w -> w.blocks.any { it.id == id } } }
        if (activeWindow == null && windowPlaces.isEmpty()) return this
        val nextActiveId = activeWindow?.id ?: activeWindowId
        var nextWindows: ArrayList<WindowInfo>? = null
        for (i in windows.indices) {
            val window = windows[i]
            val focused = when {
                activeWindow != null && window.id == activeWindow.id -> place
                else -> windowPlaces[window.id]?.takeIf { id -> window.blocks.any { it.id == id } }
            }
            if (focused != null && focused != window.focusedBlockId) {
                val copy = nextWindows ?: ArrayList(windows).also { nextWindows = it }
                copy[i] = window.copy(focusedBlockId = focused)
            }
        }
        if (nextActiveId == activeWindowId && nextWindows == null) return this
        return copy(activeWindowId = nextActiveId, windows = nextWindows ?: windows)
    }

    /**
     * When the phone's shown pane [closedBlockId] is no longer in [next], chooses the best
     * surviving pane to stay on instead of jumping back to the desktop's active tab:
     * 1. A remaining sibling pane in the same tab (preferring the next sibling after the closed
     *    pane, then the preceding sibling, then the tab's focused block).
     * 2. If the tab itself closed, an adjacent surviving tab's focused block.
     */
    fun fallbackBlockAfterClose(closedBlockId: String, next: SessionView): String? {
        val prevWindowIndex = windows.indexOfFirst { w -> w.blocks.any { it.id == closedBlockId } }
        if (prevWindowIndex < 0) return null
        val prevWindow = windows[prevWindowIndex]
        val nextWindow = next.windows.firstOrNull { it.id == prevWindow.id }
        if (nextWindow != null && nextWindow.blocks.isNotEmpty()) {
            val surviving = nextWindow.blocks.mapTo(HashSet()) { it.id }
            val closedIndex = prevWindow.blocks.indexOfFirst { it.id == closedBlockId }
            return prevWindow.blocks.nearestMatch(closedIndex) { it.id.takeIf { id -> id in surviving } }
                ?: nextWindow.focusedBlock()?.id
        }
        val survivingWindows = next.windows.associateBy { it.id }
        return windows.nearestMatch(prevWindowIndex) { survivingWindows[it.id]?.focusedBlock()?.id }
            ?: next.focusedBlock()?.id
    }

    /**
     * The same view with one block's owner replaced. Rex's events decide an owner change at once,
     * while a view fetched in their wake can still name the old owner; the revision stays the
     * server's to raise, because this is not a new snapshot of the session.
     */
    internal fun withOwner(blockId: String, owner: String?): SessionView {
        for (wIdx in windows.indices) {
            val window = windows[wIdx]
            val blocks = window.blocks
            for (bIdx in blocks.indices) {
                val block = blocks[bIdx]
                if (block.id == blockId) {
                    if (block.owner == owner) return this
                    val nextBlocks = ArrayList(blocks).apply { this[bIdx] = block.copy(owner = owner) }
                    val nextWindows = ArrayList(windows).apply { this[wIdx] = window.copy(blocks = nextBlocks) }
                    return copy(windows = nextWindows)
                }
            }
        }
        return this
    }
}

private inline fun <T, R : Any> List<T>.nearestMatch(fromIndex: Int, match: (T) -> R?): R? {
    for (i in fromIndex + 1 until size) match(this[i])?.let { return it }
    for (i in fromIndex - 1 downTo 0) match(this[i])?.let { return it }
    return null
}

data class ProgramRecord(
    val id: String,
    val state: String,
    val kind: String?,
    val app: String?,
    val msg: String?,
    val updatedAtMs: Long? = null,
) {
    val isActive: Boolean get() = state == "working" || state == "blocked"
}

/** Lower rank means higher urgency in status summaries and activity ordering. */
fun programStatusRank(state: String): Int = when (state) {
    "blocked" -> 0
    "error" -> 1
    "working" -> 2
    "done" -> 3
    "idle" -> 4
    else -> 9
}

/** Orders [ProgramRecord]s from highest urgency and most recent update to lowest. */
val PROGRAM_RECORD_PRIORITY: Comparator<ProgramRecord> =
    compareBy<ProgramRecord> { programStatusRank(it.state) }.thenByDescending { it.updatedAtMs }

internal fun summarizeStatus(records: Collection<ProgramRecord>): ProgramRecord? =
    records.minWithOrNull(PROGRAM_RECORD_PRIORITY)

inline fun JSONArray?.forEachObject(action: (JSONObject) -> Unit) {
    if (this == null) return
    for (i in 0 until length()) {
        optJSONObject(i)?.let(action)
    }
}

internal fun parseView(obj: JSONObject): SessionView {
    val windows = buildList {
        obj.optJSONArray("windows").forEachObject { w ->
            val blocks = ArrayList<BlockInfo>()
            val placements = ArrayList<PanePlacement>()
            var layout: LayoutNode? = null
            w.optJSONArray("layers").forEachObject { layer ->
                val bounds = layer.optJSONArray("bounds")
                val bx: Float
                val by: Float
                val bw: Float
                val bh: Float
                if (bounds != null && bounds.length() >= 4) {
                    bx = bounds.optDouble(0).toFloat()
                    by = bounds.optDouble(1).toFloat()
                    bw = bounds.optDouble(2).toFloat()
                    bh = bounds.optDouble(3).toFloat()
                } else {
                    bx = 0f
                    by = 0f
                    bw = 1f
                    bh = 1f
                }
                layer.optJSONObject("layout")?.let { layoutObj ->
                    collectPlacements(layoutObj, bx, by, bw, bh, placements)
                    if (layout == null) layout = parseLayoutNode(layoutObj)
                }
                layer.optJSONArray("blocks").forEachObject { b ->
                    val id = b.optNullableString("block_id") ?: return@forEachObject
                    blocks.add(
                        BlockInfo(
                            id = id,
                            label = b.optNullableString("label") ?: shortId(id),
                            creator = b.optNullableString("creator_name"),
                            owner = b.optNullableString("owner"),
                        ),
                    )
                }
            }
            val id = w.optNullableString("window_id") ?: return@forEachObject
            add(
                WindowInfo(
                    id = id,
                    label = w.optNullableString("label") ?: shortId(id),
                    focusedBlockId = w.optNullableString("focused_block_id"),
                    blocks = blocks,
                    placements = placements,
                    layout = layout,
                ),
            )
        }
    }
    val sessionId = obj.optNullableString("session_id") ?: ""
    return SessionView(
        revision = obj.optLong("revision"),
        sessionId = sessionId,
        label = obj.optNullableString("label") ?: shortId(sessionId),
        activeWindowId = obj.optNullableString("active_window_id"),
        windows = windows,
    )
}

internal fun parseSessions(array: JSONArray?): List<ListedSession> {
    if (array == null) return emptyList()
    val seen = LinkedHashMap<String, ListedSession>()
    array.forEachObject { o ->
        val id = o.optNullableString("session_id") ?: return@forEachObject
        // Rex can list a session twice while one is being moved; the list is drawn with the id as
        // its key, so a repeat is a crash rather than a repeated row.
        seen[id] = ListedSession(id, o.optNullableString("label") ?: shortId(id))
    }
    return seen.values.toList()
}

internal fun parseProgramRecords(obj: JSONObject): List<ProgramRecord> = buildList {
    obj.optJSONArray("records").forEachObject { o ->
        add(parseProgramRecord(o, o.optNullableString("id") ?: ""))
    }
}

internal fun parseProgramRecord(o: JSONObject, id: String) = ProgramRecord(
    id = id,
    state = o.optNullableString("state") ?: "idle",
    kind = o.optNullableString("kind"),
    app = o.optNullableString("effective_app") ?: o.optNullableString("app"),
    msg = o.optNullableString("msg"),
    updatedAtMs = parseRfc3339Millis(o.optNullableString("updated_at")),
)

internal fun parseRfc3339Millis(raw: String?): Long? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

/**
 * A pane's status records, keyed by record id, after Rex's `program_status_changed` [event]: each
 * report replaces its record, and an event without one clears it.
 */
internal fun applyStatusEvent(records: Map<String, ProgramRecord>, event: JSONObject): Map<String, ProgramRecord> {
    val id = event.optNullableString("id") ?: ""
    val record = event.optJSONObject("record") ?: return records - id
    return records + (id to parseProgramRecord(record, id))
}

private val PAGERS = setOf("less", "more", "most", "pg", "delta", "bat", "moar", "moor", "ov")

/** Minimal POSIX wrapper shells spawned by tools like `git` (`sh -c $GIT_PAGER`). */
private val PAGER_WRAPPER_SHELLS = setOf("sh", "dash")

private fun processLabel(proc: JSONObject): String? {
    val script = proc.optNullableString("script")?.trim()?.basename()
    if (!script.isNullOrBlank()) return script
    val started = proc.optNullableString("argv0")?.trim()?.removePrefix("-")?.basename()
    if (!started.isNullOrBlank()) return started
    return proc.optTrimmedString("name")
}

private fun isLoginProcess(proc: JSONObject): Boolean =
    proc.optNullableString("argv0")?.trimStart()?.startsWith("-") == true

private fun hasOuterShellAncestor(ancestors: JSONArray, startIndex: Int): Boolean {
    for (i in startIndex until ancestors.length()) {
        val proc = ancestors.optJSONObject(i) ?: continue
        val label = processLabel(proc) ?: continue
        if (programMark(label) == ProgramMark.Shell) return true
    }
    return false
}

/**
 * The program in a terminal's foreground, from Rex's `process` answer or `process_changed` event.
 * Uses the first of `script`, `argv0`, and `name` as Rex specifies, dropping a login shell's
 * leading dash. When the foreground process is a pager (e.g. `less` spawned by `git diff` or
 * `man`), prefers the nearest non-pager ancestor inside the current shell session, stopping at
 * interactive or login shells so direct pager runs never leak enclosing host/daemon processes.
 */
internal fun foregroundProgram(process: JSONObject): String? {
    val fg = process.optJSONObject("foreground")?.let(::processLabel) ?: return null
    if (fg.normalizeExe() in PAGERS) {
        val ancestors = process.optJSONArray("ancestors")
        if (ancestors != null) {
            for (i in 0 until ancestors.length()) {
                val proc = ancestors.optJSONObject(i) ?: continue
                val ancestor = processLabel(proc) ?: continue
                val exe = ancestor.normalizeExe()
                if (exe in PAGERS) continue
                if (programMark(ancestor) == ProgramMark.Shell) {
                    if (!isLoginProcess(proc) && exe in PAGER_WRAPPER_SHELLS && hasOuterShellAncestor(
                            ancestors,
                            i + 1,
                        )
                    ) {
                        continue
                    }
                    break
                }
                return ancestor
            }
        }
    }
    return fg
}

/**
 * The title a program set, from Rex's `title` answer or `title_changed` event, or null when it is
 * not one to show. A shell writes the command it is about to run, or `user@host:dir`, into the
 * title; that is noise, and Rex says who set it, so only a title from a program other than a shell
 * is kept - `π - rexpocket` from pi, not `( exec -a claude … )` from zsh.
 */
internal fun programTitle(answer: JSONObject): String? {
    val title = answer.optTrimmedString("title") ?: return null
    val owner = answer.optJSONObject("owner")?.optNullableString("name")
    return if (programMark(owner) == ProgramMark.Shell) null else title
}

/**
 * What a pane runs: the app a program said it is, else the foreground process. Resting status
 * records (`idle`, `done`, `error`) can outlive the process that emitted them in OSC 7501; once
 * the foreground has returned to a shell, show the shell instead of the exited program.
 */
internal fun paneProgram(status: ProgramRecord?, foreground: String?): String? {
    val reported = status?.app?.takeIf { it.isNotBlank() }
    val fg = foreground?.takeIf { it.isNotBlank() }
    if (reported != null && (fg == null || status.isActive || programMark(fg) != ProgramMark.Shell)) {
        return reported
    }
    return fg
}

/**
 * The marks the app draws for a pane. A program the app knows gets its own; a shell, or nothing at
 * all, gets the terminal prompt; anything else gets its initial on the tile.
 */
enum class ProgramMark {
    Shell,
    Pi,
    Claude,
    Codex,
    Gemini,
    Cursor,
    OpenCode,
    Copilot,
    Antigravity,
    Devin,
    Droid,
    OhMyPi,
    Crush,
    Grok,
    Amp,
    Cline,
    Qoder,
    Qwen,
    Kimi,
    Muse,
    CodeBuddy,
    Trae,
    MiniMax,
    Fx,
    Vim,
    Emacs,
    Docker,
    Node,
    Python,
    Git,
    Ssh,
    Top,
    Other,
}

private fun cleanProgram(program: String?): String? = program?.trim()?.removePrefix("-")?.takeIf { it.isNotEmpty() }

private fun String.basename(): String = substringAfterLast('/').substringAfterLast('\\')

private fun String.normalizeExe(): String = lowercase().removeSuffix(".exe")

private fun firstWhitespaceIndex(s: String): Int {
    for (i in s.indices) if (s[i].isWhitespace()) return i
    return -1
}

private fun restAfterWhitespace(s: String, wsIdx: Int): String {
    var i = wsIdx + 1
    while (i < s.length && s[i].isWhitespace()) i++
    return if (i < s.length) s.substring(i) else ""
}

private fun collapseWhitespaceToHyphen(s: String): String = buildString(s.length) {
    var inWs = false
    for (i in s.indices) {
        val c = s[i]
        if (c.isWhitespace()) {
            if (!inWs) {
                append('-')
                inWs = true
            }
        } else {
            append(c)
            inWs = false
        }
    }
}

/** The mark for a program name, matching full display names and leading executable words alike. */
fun programMark(program: String?, reportedApp: String? = null): ProgramMark {
    val trimmed = cleanProgram(program) ?: return ProgramMark.Shell
    val wsIdx = firstWhitespaceIndex(trimmed)
    // A program name without a path separator is the whole command line: "Claude Code" is a
    // display name, and "claude --resume" names its program in the first word only.
    if ('/' !in trimmed && '\\' !in trimmed) {
        if (wsIdx < 0) {
            val single = trimmed.normalizeExe()
            if (single.isEmpty()) return ProgramMark.Shell
            return markForName(single, reportedApp) ?: ProgramMark.Other
        }
        val full = collapseWhitespaceToHyphen(trimmed.normalizeExe())
        val head = trimmed.substring(0, wsIdx).normalizeExe()
        return markForName(full, reportedApp)
            ?: head.takeIf { it != full }?.let { markForName(it, reportedApp) }
            ?: ProgramMark.Other
    }
    // A path is the executable and everything after its last separator; a command line's first
    // word is the program, and the rest only matters when the path itself has spaces in it.
    val firstRaw = if (wsIdx < 0) trimmed else trimmed.substring(0, wsIdx)
    val rest = if (wsIdx < 0) "" else restAfterWhitespace(trimmed, wsIdx)
    val firstToken = firstRaw.basename().normalizeExe()
    val tailBase = if (looksLikeSpacedExecutablePath(firstRaw, rest)) {
        collapseWhitespaceToHyphen(trimmed.basename().normalizeExe())
    } else {
        ""
    }
    if (firstToken.isEmpty() && tailBase.isEmpty()) return ProgramMark.Shell
    return firstToken.takeIf { it.isNotEmpty() }?.let { markForName(it, reportedApp) }
        ?: tailBase.takeIf { it.isNotEmpty() && it != firstToken }?.let { markForName(it, reportedApp) }
        ?: ProgramMark.Other
}

/** The one fallback letter for a program, ignoring its directory and its arguments. */
fun programInitial(program: String?): String {
    val trimmed = cleanProgram(program) ?: return ""
    val wsIdx = firstWhitespaceIndex(trimmed)
    val firstRaw = if (wsIdx < 0) trimmed else trimmed.substring(0, wsIdx)
    val rest = if (wsIdx < 0) "" else restAfterWhitespace(trimmed, wsIdx)
    val base = if (looksLikeSpacedExecutablePath(firstRaw, rest)) trimmed.basename() else firstRaw.basename()
    return base.take(1).uppercase()
}

private fun looksLikeSpacedExecutablePath(firstRaw: String, rest: String): Boolean {
    if (rest.isEmpty()) return false
    if ('/' !in firstRaw && '\\' !in firstRaw) return false
    if ('/' !in rest && '\\' !in rest) return false
    if (firstRaw.endsWith(".exe", ignoreCase = true)) return false
    if (rest[0] == '/' || rest[0] == '\\' || rest[0] == '-' || rest[0] == '~') return false
    if (rest.length >= 2 && rest[1] == ':') return false
    return true
}

private fun markForName(name: String, reportedApp: String?): ProgramMark? = when (name) {
    "sh", "bash", "zsh", "fish", "nu", "nushell", "dash", "ksh", "tcsh", "csh", "login", "shell" -> ProgramMark.Shell

    "pi" -> ProgramMark.Pi

    "claude", "claude-code" -> ProgramMark.Claude

    "codex" -> ProgramMark.Codex

    "gemini" -> ProgramMark.Gemini

    "cursor", "cursor-agent" -> ProgramMark.Cursor

    "opencode" -> ProgramMark.OpenCode

    "copilot", "gh-copilot", "github-copilot" -> ProgramMark.Copilot

    "agy", "antigravity", "antigravity-cli" -> ProgramMark.Antigravity

    "devin", "devin-cli" -> ProgramMark.Devin

    "droid", "factory-droid" -> ProgramMark.Droid

    "omp", "oh-my-pi" -> ProgramMark.OhMyPi

    "crush" -> ProgramMark.Crush

    "grok", "grok-build" -> ProgramMark.Grok

    "amp" -> ProgramMark.Amp

    "cline" -> ProgramMark.Cline

    "qoder", "qodercli", "qoder-cli", "qodercn", "qoderclicn" -> ProgramMark.Qoder

    "qwen", "qwen-code" -> ProgramMark.Qwen

    "kimi", "kimi-code" -> ProgramMark.Kimi

    "muse", "muse-code" -> ProgramMark.Muse

    "codebuddy" -> ProgramMark.CodeBuddy

    "traecli", "trae-cli", "trae-agent", "trae" -> ProgramMark.Trae

    "mcode", "minimax-code" -> ProgramMark.MiniMax

    // The JSON viewer has the same executable name. The agent reports its own identity.
    "fx" -> if (reportedApp?.trim().equals("fx", ignoreCase = true)) ProgramMark.Fx else null

    "vim", "nvim", "vi", "hx", "helix" -> ProgramMark.Vim

    "emacs" -> ProgramMark.Emacs

    "docker", "podman" -> ProgramMark.Docker

    "node", "bun", "deno", "npm", "pnpm", "yarn" -> ProgramMark.Node

    "python", "python3", "ipython", "uv" -> ProgramMark.Python

    "git", "lazygit", "tig", "jj" -> ProgramMark.Git

    "ssh", "mosh", "et" -> ProgramMark.Ssh

    "top", "htop", "btop" -> ProgramMark.Top

    else -> null
}

internal fun shortId(id: String): String {
    val tail = id.substringAfterLast(':').substringAfterLast('-')
    return if (tail.length >= 4) tail.takeLast(6) else id.takeLast(6)
}

internal fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key)
}

internal fun JSONObject.optTrimmedString(key: String): String? =
    optNullableString(key)?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Walks a layer's layout tree: every leaf carries a `block_id` and the rectangle it was given, and
 * every split carries its direction and ratio. Rects are absolute in window space, so a leaf only
 * has to be moved by the layer's own bounds.
 */
private fun collectPlacements(
    node: JSONObject,
    bx: Float,
    by: Float,
    bw: Float,
    bh: Float,
    into: MutableList<PanePlacement>,
) {
    val blockId = node.optNullableString("block_id")
    if (blockId != null) {
        val rect = node.optJSONArray("rect") ?: return
        if (rect.length() < 4) return
        into.add(
            PanePlacement(
                blockId = blockId,
                x = bx + rect.optDouble(0).toFloat() * bw,
                y = by + rect.optDouble(1).toFloat() * bh,
                width = rect.optDouble(2).toFloat() * bw,
                height = rect.optDouble(3).toFloat() * bh,
            ),
        )
        return
    }
    val split = node.optJSONObject("split") ?: return
    split.optJSONObject("before")?.let { collectPlacements(it, bx, by, bw, bh, into) }
    split.optJSONObject("after")?.let { collectPlacements(it, bx, by, bw, bh, into) }
}

internal fun parseLayoutNode(node: JSONObject): LayoutNode? {
    val blockId = node.optNullableString("block_id")
    if (blockId != null) return LayoutNode.Leaf(blockId)
    val split = node.optJSONObject("split") ?: return null
    val direction = when (split.optNullableString("direction")?.lowercase()) {
        "horizontal" -> SplitDirection.Horizontal
        "vertical" -> SplitDirection.Vertical
        else -> return null
    }
    val rawRatio = split.optDouble("ratio", 0.5).toFloat()
    val ratio = if (rawRatio.isFinite()) rawRatio.coerceIn(0.05f, 0.95f) else 0.5f
    val before = split.optJSONObject("before")?.let(::parseLayoutNode)
    val after = split.optJSONObject("after")?.let(::parseLayoutNode)
    return when {
        before != null && after != null -> LayoutNode.Split(direction, ratio, before, after)
        before != null -> before
        after != null -> after
        else -> null
    }
}

internal class RexCallException(val code: String, message: String) : Exception(message)

internal fun RexCallException.isNotFound(): Boolean = code == "not_found" || code == "session_not_found"
