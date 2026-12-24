package me.leaver.rexpocket.core

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Coordinates server-provided palette actions (`client.keymap`, `client.action`), interactive
 * `rex.ui` prompts (`client_prompt_requested` / `client.reply`), and post-action focus handoff.
 */
internal class ServerActionCoordinator(
    private val state: MutableStateFlow<PocketState>,
    private val trace: (String) -> Unit,
    private val liveClient: () -> RexClient,
    private val isLiveClient: (RexClient) -> Boolean,
    private val requireCurrent: (RexClient) -> Unit,
) {
    private class PendingActionFocus(val existingBlocks: Set<String>, val expiresAtNanos: Long? = null)
    private data class KeymapVersion(val hash: String?, val instanceId: String?)

    private sealed interface KeymapRequest {
        data object None : KeymapRequest
        data class Pending(val force: Boolean) : KeymapRequest
    }

    private data class KeymapSync(
        val workerClient: RexClient? = null,
        val request: KeymapRequest = KeymapRequest.None,
        val announcedHash: String? = null,
        val applied: KeymapVersion? = null,
    )

    private val keymapLock = Any()
    private var keymapSync = KeymapSync()
    private val promptJobs = ConcurrentHashMap<String, Job>()
    private val pendingActionFocus = ConcurrentHashMap<String, PendingActionFocus>()

    fun reset() {
        clearAllPrompts()
        pendingActionFocus.clear()
        synchronized(keymapLock) {
            keymapSync = KeymapSync()
        }
    }

    fun removeSession(sessionId: String) {
        pendingActionFocus.remove(sessionId)
    }

    /** Returns a newly spawned pane ID if a server action recently ran on [fromRex.sessionId]. */
    fun consumeSpawnedFocus(fromRex: SessionView): String? {
        val pendingFocus = pendingActionFocus[fromRex.sessionId] ?: return null
        if (pendingFocus.expiresAtNanos?.let { System.nanoTime() - it > 0L } == true) {
            pendingActionFocus.remove(fromRex.sessionId, pendingFocus)
            return null
        }
        var created = fromRex.focusedBlock()?.id?.takeIf { it !in pendingFocus.existingBlocks }
        if (created == null) {
            fromRex.forEachBlock { b -> if (created == null && b.id !in pendingFocus.existingBlocks) created = b.id }
        }
        if (created != null) {
            pendingActionFocus.remove(fromRex.sessionId, pendingFocus)
        }
        return created
    }

    fun scheduleKeymapRefresh(
        client: RexClient,
        scope: CoroutineScope,
        hash: String? = null,
        force: Boolean = false,
    ) {
        if ((client.welcome?.apiRevision ?: 0) < SERVER_ACTIONS_API_REVISION) return
        val shouldLaunch = synchronized(keymapLock) {
            val cur = keymapSync
            if (!force && hash != null && hash == cur.announcedHash) return
            val wasForced = (cur.request as? KeymapRequest.Pending)?.force == true
            val alreadyRunning = cur.workerClient === client
            keymapSync = cur.copy(
                workerClient = client,
                request = KeymapRequest.Pending(force = force || wasForced),
                announcedHash = if (force) null else hash,
            )
            !alreadyRunning
        }
        if (shouldLaunch) {
            scope.launch { drainKeymapRefresh(client) }
        }
    }

    private suspend fun drainKeymapRefresh(client: RexClient) {
        try {
            while (isLiveClient(client)) {
                val requestedHash: String?
                val forcePass: Boolean
                synchronized(keymapLock) {
                    val cur = keymapSync
                    val req = cur.request as? KeymapRequest.Pending ?: run {
                        if (cur.workerClient === client) keymapSync = cur.copy(workerClient = null)
                        return
                    }
                    forcePass = req.force
                    requestedHash = cur.announcedHash
                    keymapSync = cur.copy(request = KeymapRequest.None)
                }
                val response = try {
                    client.call("client.keymap", JSONObject().put("server_actions", "all"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val retryNow = synchronized(keymapLock) {
                        val cur = keymapSync
                        if (cur.request is KeymapRequest.Pending) {
                            true
                        } else {
                            if (cur.announcedHash == requestedHash) {
                                keymapSync = cur.copy(announcedHash = cur.applied?.hash)
                            }
                            false
                        }
                    }
                    // Older Rex servers do not expose `client.keymap`; keep the connection live without it.
                    trace("client.keymap unavailable: ${e.message}")
                    if (!retryNow) return
                    continue
                }
                if (!isLiveClient(client)) return
                val snapshot = parseKeymapSnapshot(response)
                val nextVersion = KeymapVersion(
                    hash = snapshot.hash.takeIf { it.isNotEmpty() },
                    instanceId = snapshot.instanceId.takeIf { it.isNotEmpty() },
                )
                val shouldPublish = synchronized(keymapLock) {
                    val cur = keymapSync
                    val publish = forcePass || nextVersion.hash == null || nextVersion != cur.applied
                    if (publish) keymapSync = cur.copy(applied = nextVersion)
                    publish
                }
                if (shouldPublish) {
                    state.update { it.copy(serverActions = snapshot.actions) }
                }
                val converged = synchronized(keymapLock) {
                    val cur = keymapSync
                    if (cur.request is KeymapRequest.None) {
                        keymapSync = cur.copy(
                            announcedHash = nextVersion.hash,
                            workerClient = if (cur.workerClient === client) null else cur.workerClient,
                        )
                        true
                    } else {
                        false
                    }
                }
                if (converged) return
            }
        } finally {
            synchronized(keymapLock) {
                val cur = keymapSync
                if (cur.workerClient === client) keymapSync = cur.copy(workerClient = null)
            }
        }
    }

    suspend fun runServerAction(action: ServerAction, args: Map<String, String> = emptyMap()) {
        val client = liveClient()
        val st = state.value
        val sid = st.activeSessionId
        val blockId = st.view?.focusedBlock()?.id
        val payload = JSONObject()
            .put("action", action.name)
            .put("origin", "palette")
        if (sid != null) payload.put("session_id", sid)
        if (sid != null && blockId != null) payload.put("block_id", blockId)
        if (action.kind != ServerActionKind.Block && args.isNotEmpty()) {
            val argsJson = JSONObject()
            for ((k, v) in args) argsJson.put(k, v)
            payload.put("args", argsJson)
        }
        val focusToken = sid?.let { id ->
            val currentView = st.views[id] ?: return@let null
            val existing = HashSet<String>().apply { currentView.forEachBlock { add(it.id) } }
            PendingActionFocus(existing).also { pendingActionFocus[id] = it }
        }
        var succeeded = false
        try {
            client.call("client.action", payload, timeoutMs = SERVER_ACTION_TIMEOUT_MS)
            succeeded = true
        } finally {
            if (sid != null && focusToken != null) {
                if (succeeded) {
                    pendingActionFocus.replace(
                        sid,
                        focusToken,
                        PendingActionFocus(focusToken.existingBlocks, System.nanoTime() + ACTION_FOCUS_WINDOW_NS),
                    )
                } else {
                    pendingActionFocus.remove(sid, focusToken)
                }
            }
        }
        requireCurrent(client)
    }

    suspend fun replyPrompt(callId: String, reply: PromptReply) {
        removePrompt(callId)
        val client = liveClient()
        val payload = JSONObject()
            .put("call_id", callId)
            .put("result", reply.toJson())
        try {
            client.call("client.reply", payload)
        } catch (e: RexCallException) {
            if (e.code != "not_found") throw e
        }
    }

    fun onPromptRequested(client: RexClient, connScope: CoroutineScope, payload: JSONObject) {
        when (val parsed = parseServerPrompt(payload)) {
            is ParsedPrompt.Supported -> {
                val prompt = parsed.prompt
                // Register the timeout before starting so an immediate reply or replacement never races it.
                var timeoutJob: Job? = null
                timeoutJob = connScope.launch(start = CoroutineStart.LAZY) {
                    delay(prompt.timeoutMs)
                    val mine = timeoutJob
                    if (mine != null && promptJobs.remove(prompt.callId, mine)) {
                        removePromptState(prompt.callId)
                    }
                }
                promptJobs.put(prompt.callId, timeoutJob)?.cancel()
                state.update { st ->
                    if (st.pendingPrompts.any { it.callId == prompt.callId }) st
                    else st.copy(pendingPrompts = st.pendingPrompts + prompt)
                }
                timeoutJob.start()
            }
            is ParsedPrompt.Unsupported -> {
                connScope.launch {
                    try {
                        client.call(
                            "client.reply",
                            JSONObject()
                                .put("call_id", parsed.callId)
                                .put(
                                    "error",
                                    JSONObject()
                                        .put("code", "not_supported")
                                        .put("message", "Unsupported prompt kind: ${parsed.kind}"),
                                ),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace("client.reply not_supported failed: ${e.message}")
                    }
                }
            }
            ParsedPrompt.Invalid -> Unit
        }
    }

    fun removePrompt(callId: String) {
        promptJobs.remove(callId)?.cancel()
        removePromptState(callId)
    }

    private fun removePromptState(callId: String) {
        state.update { st ->
            if (st.pendingPrompts.none { it.callId == callId }) st
            else st.copy(pendingPrompts = st.pendingPrompts.filterNot { it.callId == callId })
        }
    }

    fun clearAllPrompts() {
        val jobs = promptJobs.values.toList()
        promptJobs.clear()
        jobs.forEach { it.cancel() }
    }

    private companion object {
        const val SERVER_ACTION_TIMEOUT_MS = 360_000L
        const val ACTION_FOCUS_WINDOW_NS = 3_000_000_000L
    }
}
