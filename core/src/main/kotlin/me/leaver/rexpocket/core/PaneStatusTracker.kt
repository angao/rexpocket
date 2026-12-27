package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/**
 * Tracks each pane's program status, working directory, foreground process, and title: reads a
 * pane once via RPC when it enters a known view, then merges live `block_event` updates in order.
 */
internal class PaneStatusTracker(
    private val state: MutableStateFlow<PocketState>,
    private val trace: (String) -> Unit,
    private val onBlockForgotten: (String) -> Unit,
    private val blockPayload: (sid: String, blockId: String, args: JSONObject) -> JSONObject,
    private val rpc: suspend (method: String, payload: JSONObject) -> JSONObject,
    private val loadSessionViews: suspend (List<String>) -> Unit,
    private val isViewRefreshed: (String) -> Boolean,
) {
    private class PaneStatusEntry(
        val records: HashMap<String, ProgramRecord> = HashMap(2),
        var pwd: String? = null,
        var processCwd: String? = null,
        var processHome: String? = null,
        var foreground: String? = null,
        var title: String? = null,
    ) {
        fun workingDirectory(): WorkingDirectory? {
            val shell = pwd
            val cwd = processCwd
            if (shell == null) return cwd?.let { WorkingDirectory(it, processHome) }
            // The shell can report a remote path. Reuse the local home only for a matching cwd.
            val home = processHome?.takeIf { cwd != null && cwd.trimEnd('/') == shell.trimEnd('/') }
            return WorkingDirectory(shell, home)
        }
    }

    private class StatusReadUpdates {
        val events = mutableSetOf<String>()
        val programRecordIds = mutableSetOf<String>()
        var processCwdChanged = false
    }

    private val statusLock = Any()
    private val paneStatus = mutableMapOf<String, PaneStatusEntry>()
    private val statusRead: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val reportedDuringRead = mutableMapOf<String, StatusReadUpdates>()
    private val statusWake = Channel<Unit>(Channel.CONFLATED)
    private val fetchLimiter = Semaphore(STATUS_FETCH_CONCURRENCY)

    /** Runs [block] while holding [statusLock] and marks all panes unread for a new connection. */
    fun resetAndLock(block: () -> Unit) {
        synchronized(statusLock) {
            statusRead.clear()
            reportedDuringRead.clear()
            block()
        }
    }

    fun wake() {
        statusWake.trySend(Unit)
    }

    fun wakeIfUnread(view: SessionView) {
        if (view.anyBlock { it.id !in statusRead }) statusWake.trySend(Unit)
    }

    /** A pane's own news: a program's status, or the directory its shell moved to. */
    fun onBlockEvent(event: JSONObject) {
        val block = event.optNullableString("block_id") ?: return
        val body = event.optJSONObject("payload") ?: return
        val name = event.optString("name")
        synchronized(statusLock) {
            val reported = reportedDuringRead[block]
            fun entry(): PaneStatusEntry = paneStatus.getOrPut(block) { PaneStatusEntry() }
            when (name) {
                "program_status_changed" -> {
                    val e = entry()
                    val id = body.optNullableString("id") ?: ""
                    val rec = body.optJSONObject("record")
                    if (rec == null) e.records.remove(id) else e.records[id] = parseProgramRecord(rec, id)
                    reported?.programRecordIds?.add(id)
                }

                "program_status_removed" -> {
                    val ids = body.optJSONArray("ids") ?: return
                    val e = paneStatus[block]
                    var anyRemoved = false
                    for (i in 0 until ids.length()) {
                        val id = ids.opt(i) as? String ?: continue
                        anyRemoved = true
                        e?.records?.remove(id)
                        reported?.programRecordIds?.add(id)
                    }
                    if (!anyRemoved) return
                }

                "pwd_changed" -> entry().pwd = reportedPwd(body)

                "process_changed" -> {
                    val e = entry()
                    e.foreground = foregroundProgram(body)
                    processCwd(body)?.let {
                        e.processCwd = it
                        reported?.processCwdChanged = true
                    }
                }

                "title_changed" -> entry().title = programTitle(body)

                else -> return
            }
            reported?.events?.add(name)
            publishBlockStatusLocked(block)
        }
    }

    fun forgetRemovedBlocks(blocks: Collection<String>) = synchronized(statusLock) {
        if (blocks.isEmpty()) return@synchronized
        val visible = visibleBlocks(state.value.views)
        var removed: HashSet<String>? = null
        for (block in blocks) {
            if (block in visible) continue
            val hadState = statusRead.remove(block) or
                (paneStatus.remove(block) != null) or
                (reportedDuringRead.remove(block) != null)
            onBlockForgotten(block)
            if (hadState) (removed ?: HashSet<String>().also { removed = it }).add(block)
        }
        val toDrop = removed ?: return@synchronized
        state.update { st ->
            st.copy(
                blockStatus = st.blockStatus - toDrop,
                directories = st.directories - toDrop,
                programs = st.programs - toDrop,
                titles = st.titles - toDrop,
                statusKnown = st.statusKnown - toDrop,
            )
        }
    }

    /**
     * Reads each pane's status and directory once, the first time it is in a known view; after that
     * Rex's events keep them current.
     */
    suspend fun runLoop(active: StateFlow<Boolean>, watching: StateFlow<Boolean>) {
        while (true) {
            if (!active.value && !watching.value) {
                combine(active, watching) { visible, watched -> visible || watched }.first { it }
            }
            statusWake.tryReceive()
            suspend fun fetchStatuses(views: Map<String, SessionView>, onlySid: String?, skipSid: String?) {
                var toRead: ArrayList<Pair<String, String>>? = null
                var read = false
                for ((sid, view) in views) {
                    if (onlySid != null && sid != onlySid) continue
                    if (skipSid != null && sid == skipSid) continue
                    view.forEachBlock { block ->
                        if (block.id in statusRead) return@forEachBlock
                        if (block.creator != null && block.creator != "com.superlogical.terminal") {
                            synchronized(statusLock) { statusRead += block.id }
                            read = true
                            return@forEachBlock
                        }
                        (toRead ?: ArrayList<Pair<String, String>>().also { toRead = it }).add(sid to block.id)
                    }
                }
                val batch = toRead
                if (batch != null) {
                    val anyRead = AtomicBoolean(read)
                    coroutineScope {
                        for ((sid, bid) in batch) {
                            launch {
                                fetchLimiter.withPermit {
                                    if (readStatus(sid, bid)) anyRead.set(true)
                                }
                            }
                        }
                    }
                    read = anyRead.get()
                }
                if (read) publishStatus()
            }
            // Publish the already-bootstrapped active session before loading missing background views.
            val initialState = state.value
            val shown = initialState.view?.sessionId
            if (shown != null) {
                fetchStatuses(initialState.views, onlySid = shown, skipSid = null)
            }
            // Retry missing views as well as missing status reads. An initial view failure
            // must not leave a host's session absent until the next reconnect.
            val sessions = state.value.sessions
            var missing: ArrayList<String>? = null
            for (s in sessions) {
                if (!isViewRefreshed(s.id)) {
                    (missing ?: ArrayList<String>().also { missing = it }).add(s.id)
                }
            }
            if (missing != null) loadSessionViews(missing)
            fetchStatuses(state.value.views, onlySid = null, skipSid = shown)
            // Only wait on the idle retry timer if some view or status read is still missing;
            // once everything is loaded, suspend until a new view or pane signals statusWake.
            val hasPending = state.value.let { st ->
                st.sessions.any { !isViewRefreshed(it.id) } ||
                    st.views.values.any { v -> v.anyBlock { it.id !in statusRead } }
            }
            if (hasPending) {
                withTimeoutOrNull(STATUS_IDLE_MS.milliseconds) { statusWake.receive() }
            } else {
                statusWake.receive()
            }
        }
    }

    /** Caller holds [statusLock]. Updates only [block]'s entries instead of rebuilding every pane. */
    private fun publishBlockStatusLocked(block: String) {
        val entry = paneStatus[block]
        val summary = entry?.let { summarizeStatus(it.records.values) }
        val program = if (entry != null && (summary != null || entry.foreground != null)) {
            paneProgram(summary, entry.foreground)
        } else {
            null
        }
        val directory = entry?.workingDirectory()
        val title = entry?.title
        val known = block in statusRead
        state.update { st ->
            if (!isBlockVisible(st.views, block)) return@update st
            val nextStatus = st.blockStatus.withOrWithout(block, summary)
            val nextPrograms = st.programs.withOrWithout(block, program)
            val nextDirs = st.directories.withOrWithout(block, directory)
            val nextTitles = st.titles.withOrWithout(block, title)
            val knownUnchanged = known == (block in st.statusKnown)
            if (nextStatus === st.blockStatus && nextPrograms === st.programs &&
                nextDirs === st.directories && nextTitles === st.titles && knownUnchanged
            ) {
                return@update st
            }
            st.copy(
                blockStatus = nextStatus,
                directories = nextDirs,
                programs = nextPrograms,
                titles = nextTitles,
                statusKnown = if (knownUnchanged) {
                    st.statusKnown
                } else if (known) {
                    st.statusKnown + block
                } else {
                    st.statusKnown -
                        block
                },
            )
        }
    }

    private fun publishStatus() = synchronized(statusLock) {
        val snapshot = state.value
        val snapshotVisible = visibleBlocks(snapshot.views)
        // Prune orphaned entries once every session's view is refreshed so pre-view events are never lost.
        if (snapshot.sessions.all { isViewRefreshed(it.id) }) {
            paneStatus.keys.removeAll { it !in snapshotVisible && it !in reportedDuringRead }
        }
        state.update { st ->
            val visible = if (st.views === snapshot.views) snapshotVisible else visibleBlocks(st.views)
            val summary = LinkedHashMap<String, ProgramRecord>()
            val programs = LinkedHashMap<String, String>()
            val directories = LinkedHashMap<String, WorkingDirectory>()
            val titles = LinkedHashMap<String, String>()
            for ((block, entry) in paneStatus) {
                if (block !in visible) continue
                val sum = summarizeStatus(entry.records.values)
                if (sum != null) summary[block] = sum
                if (sum != null || entry.foreground != null) {
                    paneProgram(sum, entry.foreground)?.let { programs[block] = it }
                }
                entry.workingDirectory()?.let { directories[block] = it }
                entry.title?.let { titles[block] = it }
            }
            val known = HashSet.newHashSet<String>(statusRead.size)
            for (block in statusRead) {
                if (block in visible) known.add(block)
            }
            st.copy(
                blockStatus = summary,
                directories = directories,
                programs = programs,
                titles = titles,
                statusKnown = known,
            )
        }
    }

    /**
     * One pane's first read: what its program reports, where its shell is, what runs in front and
     * what title it set. The four are asked together; after this, events keep each of them current.
     */
    private suspend fun readStatus(sid: String, block: String): Boolean {
        val reported = StatusReadUpdates()
        synchronized(statusLock) { reportedDuringRead[block] = reported }
        // Read-only payload shared across the four concurrent RPCs for this pane.
        val payload = blockPayload(sid, block, JSONObject())
        suspend fun optionalRpc(method: String): JSONObject? = try {
            rpc(method, payload)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        try {
            return coroutineScope {
                val status = async { rpc("com.superlogical.terminal.program_status", payload) }
                val pwd = async { rpc("com.superlogical.terminal.pwd", payload) }
                val process = async { optionalRpc("com.superlogical.terminal.process") }
                val title = async { optionalRpc("com.superlogical.terminal.title") }
                val records = parseProgramRecords(status.await())
                val dir = reportedPwd(pwd.await())
                val foreground = process.await()
                val titleReply = title.await()
                // An event that landed while this was in flight is newer than the answer; it wins.
                synchronized(statusLock) {
                    // A read started before a pane was removed must not repopulate its cache.
                    if (reportedDuringRead[block] !== reported ||
                        state.value.views[sid]?.containsBlock(block) != true
                    ) {
                        return@coroutineScope false
                    }
                    // The event describes one record, not the entire pane snapshot. Preserve
                    // untouched records from the read, and the event's replacement or deletion
                    // for each ID changed while that read was pending.
                    val entry = paneStatus.getOrPut(block) { PaneStatusEntry() }
                    val changedIds = reported.programRecordIds
                    if (changedIds.isEmpty()) {
                        entry.records.clear()
                        for (r in records) entry.records[r.id] = r
                    } else {
                        entry.records.keys.retainAll(changedIds)
                        for (r in records) {
                            if (r.id !in changedIds) entry.records[r.id] = r
                        }
                    }
                    if ("pwd_changed" !in reported.events) entry.pwd = dir
                    if (foreground != null) {
                        entry.processHome = foreground.optNullableString("home")?.takeIf { it.isNotBlank() }
                        if ("process_changed" !in reported.events) {
                            entry.foreground = foregroundProgram(foreground)
                        }
                        // A process event can name a program without knowing its directory yet.
                        if (!reported.processCwdChanged) {
                            entry.processCwd = processCwd(foreground)
                        }
                    } else if ("process_changed" !in reported.events) {
                        entry.processHome = null
                        entry.foreground = null
                        entry.processCwd = null
                    }
                    if ("title_changed" !in reported.events) {
                        entry.title = titleReply?.let(::programTitle)
                    }
                    statusRead += block
                    true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RexCallException) {
            trace("status read failed for $block: ${e.code} ${e.message}")
            if (e.code == "unsupported" || e.code == "method_not_found" ||
                e.code == "not_found" || e.code == "session_not_found"
            ) {
                return synchronized(statusLock) {
                    if (reportedDuringRead[block] === reported) {
                        if (reported.events.isEmpty()) paneStatus.remove(block)
                        statusRead += block
                        true
                    } else {
                        false
                    }
                }
            }
            return false
        } catch (e: Exception) {
            // Left unread, so the next sweep asks again; sweeps are a wake or half a minute apart.
            trace("status read failed for $block: ${e.javaClass.simpleName}: ${e.message}")
            return false
        } finally {
            synchronized(statusLock) {
                if (reportedDuringRead[block] === reported) reportedDuringRead -= block
            }
        }
    }

    private fun reportedPwd(body: JSONObject): String? = parseReportedPwd(body.optNullableString("pwd"))

    private fun processCwd(body: JSONObject): String? =
        body.optJSONObject("foreground")?.optNullableString("cwd")?.takeIf { it.isNotBlank() }

    private fun visibleBlocks(views: Map<String, SessionView>): HashSet<String> = HashSet<String>().apply {
        for (v in views.values) {
            v.forEachBlock { add(it.id) }
        }
    }

    private fun isBlockVisible(views: Map<String, SessionView>, block: String): Boolean =
        views.values.any { v -> v.containsBlock(block) }

    private companion object {
        const val STATUS_IDLE_MS = 30_000L
        const val STATUS_FETCH_CONCURRENCY = 4
    }
}

private fun <K, V> Map<K, V>.withOrWithout(key: K, value: V?): Map<K, V> = if (value == null) {
    if (key in this) this - key else this
} else {
    if (this[key] == value) this else this + (key to value)
}

internal fun parseReportedPwd(pwd: String?): String? {
    val raw = pwd?.takeIf { it.isNotBlank() } ?: return null
    if (!raw.startsWith("file:", ignoreCase = true)) return raw
    val pathStart = if (raw.startsWith("file://", ignoreCase = true)) {
        raw.indexOf('/', 7).let { if (it >= 0) it else raw.length }
    } else {
        5
    }
    var needsEscape = false
    for (i in pathStart until raw.length) {
        if (needsUriEscape(raw, i)) {
            needsEscape = true
            break
        }
    }
    val encoded = if (!needsEscape) {
        raw
    } else {
        buildString(raw.length + 8) {
            append(raw, 0, pathStart)
            for (i in pathStart until raw.length) {
                when (val c = raw[i]) {
                    ' ' -> append("%20")

                    '"' -> append("%22")

                    '#' -> append("%23")

                    '%' -> if (i + 2 < raw.length && isHexDigit(raw[i + 1]) && isHexDigit(raw[i + 2])) {
                        append('%')
                    } else {
                        append("%25")
                    }

                    '<' -> append("%3C")

                    '>' -> append("%3E")

                    '?' -> append("%3F")

                    '[' -> append("%5B")

                    '\\' -> append("%5C")

                    ']' -> append("%5D")

                    '^' -> append("%5E")

                    '`' -> append("%60")

                    '{' -> append("%7B")

                    '|' -> append("%7C")

                    '}' -> append("%7D")

                    else -> append(c)
                }
            }
        }
    }
    return try {
        URI(encoded).path?.takeIf { it.isNotEmpty() }
    } catch (_: URISyntaxException) {
        null
    }
}

private fun needsUriEscape(raw: String, i: Int): Boolean = when (raw[i]) {
    ' ', '"', '#', '<', '>', '?', '[', '\\', ']', '^', '`', '{', '|', '}' -> true
    '%' -> !(i + 2 < raw.length && isHexDigit(raw[i + 1]) && isHexDigit(raw[i + 2]))
    else -> false
}

private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
