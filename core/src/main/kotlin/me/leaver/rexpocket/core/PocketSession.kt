package me.leaver.rexpocket.core

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class Phase { Idle, Connecting, Live, Reconnecting, Failed }

data class TermSize(val cols: Int, val rows: Int, val cellWidthPx: Int, val cellHeightPx: Int)

data class WorkingDirectory(val path: String, val home: String? = null) {
    val displayPath: String
        get() {
            val root = home?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return path
            return if (path == root || path.startsWith("$root/")) "~${path.removePrefix(root)}" else path
        }
}

data class PocketState(
    val phase: Phase = Phase.Idle,
    /** host:port of the server this state belongs to, shown while connecting. */
    val endpointLabel: String = "",
    /** True when the server accepted our reconnect token and kept the session. */
    val resumed: Boolean = false,
    /** Why the connection is not live right now; kept while the next attempt runs, cleared once live. */
    val problem: Problem? = null,
    /** The last action that failed while the connection was fine; the UI shows it for a moment. */
    val notice: Notice? = null,
    val clientId: String? = null,
    val sessions: List<ListedSession> = emptyList(),
    val activeSessionId: String? = null,
    val view: SessionView? = null,
    val views: Map<String, SessionView> = emptyMap(),
    /** What each pane's program says it is doing, summarized; kept current by Rex's events. */
    val blockStatus: Map<String, ProgramRecord> = emptyMap(),
    /** The working directory of each pane, including tabs that are not open on the phone. */
    val directories: Map<String, WorkingDirectory> = emptyMap(),
    /** What each pane runs, by name - an agent such as `pi`, an editor, or a shell. */
    val programs: Map<String, String> = emptyMap(),
    /** The title each pane's program set, such as `π - rexpocket`; absent until one is set. */
    val titles: Map<String, String> = emptyMap(),
    /** True while Rex has the shown pane at this phone's size: this phone is the one controlling it. */
    val owning: Boolean = false,
    /** True after the pane was handed back to the desktop, so taking it again has to be asked for. */
    val released: Boolean = false,
    /** Pane status RPCs that completed for this control connection, including empty status. */
    val statusKnown: Set<String> = emptySet(),
    /** Palette-visible actions exposed by the server (`client.keymap`), such as Lua plugins like Leaf. */
    val serverActions: List<ServerAction> = emptyList(),
    /** Open `rex.ui` prompts waiting for an answer from this or another connected Rex app. */
    val pendingPrompts: List<ServerPrompt> = emptyList(),
) {
    val workingDirectory: WorkingDirectory? get() = view?.focusedBlock()?.id?.let { directories[it] }
    val pwd: String? get() = workingDirectory?.path
    val pendingPrompt: ServerPrompt? get() = pendingPrompts.firstOrNull()
}

/**
 * Phone-side session: bootstrap, sidebar model, and a polled VT screen.
 * Owning the focused block makes Rex use this client's size, the same way a
 * phone client takes the pane while it is on screen. Leaving disowns it.
 */
class PocketSession(
    private val endpoint: Endpoint,
    /** The list this host had last time, shown until the live one arrives with the bootstrap. */
    cachedSessions: List<ListedSession> = emptyList(),
    /** The app's own Tailscale inbound, when a terminal stream has to go through it like the control one. */
    private val socksPort: Int = 0,
    /** Diagnostics for the terminal stream and the calls a pane waits on; silent by default. */
    private val trace: (String) -> Unit = {},
    /** Every Rex connection of this host: direct, through the tailnet, or through SSH. */
    private val httpFactory: () -> OkHttpClient = { RexClient.defaultHttp(socksPort) },
    /** Uploads speak API revision 11 on their own connection, so the live one keeps its contract. */
    private val uploadClientFactory: () -> RexClient = { RexClient(httpFactory(), apiRevision = FileUpload.API_REVISION) },
    /** Optional shared cap on simultaneous control handshakes across monitored hosts. */
    private val dialLimiter: Semaphore? = null,
    /** Optional hook to tear down a stale underlying transport (such as an SSH session) on roam. */
    private val onTransportReset: () -> Unit = {},
    private val clientFactory: () -> RexClient = { RexClient(httpFactory()) },
) {
    private val _state = MutableStateFlow(PocketState(sessions = cachedSessions))
    val state: StateFlow<PocketState> = _state

    private val clientRef = AtomicReference<RexClient?>(null)
    private val sizeSync = PaneSizeSync()
    /** Who owns each pane, as Rex's `block_owner_changed` events report it. */
    private val paneOwners = BlockOwnership()
    private data class TrackedClaim(
        val sessionId: String,
        val blockId: String,
        val confirmed: Boolean = false,
    ) {
        fun matches(sessionId: String, blockId: String): Boolean =
            this.sessionId == sessionId && this.blockId == blockId
    }

    /** The pane this phone holds (or has an in-flight claim on). Updated only under [ownership]. */
    private val trackedClaim = AtomicReference<TrackedClaim?>(null)
    /**
     * The pane this phone has been showing since the person last chose it. A connection coming
     * back is not a new showing: a desktop that took the pane meanwhile keeps it. Choosing a pane,
     * or leaving the terminal, ends the showing, and showing it again takes it as always.
     */
    @Volatile private var shownPane: Pair<String, String>? = null
    /** The panes a [watchPane] flow is collecting: the terminal screen is on one of them. */
    private val watchedPanes: MutableSet<Pair<String, String>> = ConcurrentHashMap.newKeySet()
    /**
     * The panes the user handed back to the desktop. A release belongs to the pane, not to the
     * screen: showing that pane again, in this session or another one, must not take it back. Only
     * Take over, closing the pane or the connection ends it.
     */
    private val releasedBlocks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Serializes owning and disowning, so a release cannot be undone by a take that is in flight. */
    private val ownership = Mutex()
    // Layout creation and user key bindings may create claims other than the explicit pane.
    // Guard this set with ownership; it belongs to the current control connection.
    private val possibleImplicitClaims = mutableSetOf<String>()
    // client.key can execute configured Lua, which is not limited to the key's session.
    // This flag is protected by ownership and remains set until the client is swept or abandoned.
    private var possibleScriptClaims = false

    // Serialize structural snapshots and event application on this host only. Other hosts have
    // independent locks. A delayed attach/view cannot resurrect a session removed by an event.
    private val structure = Mutex()
    private val attachSequences = mutableMapOf<String, Long>()
    private var listSequence: Long? = null

    private val keymapMutex = Mutex()
    @Volatile private var keymapHash: String? = null
    @Volatile private var keymapInstanceId: String? = null
    private val promptJobs = ConcurrentHashMap<String, Job>()

    private fun covered(sid: String, seq: Long?, membership: Boolean = false): Boolean =
        seq != null && (
            (attachSequences[sid]?.let { seq <= it } == true) ||
                (membership && listSequence?.let { seq <= it } == true)
            )

    private fun rememberAttachSequence(sid: String, seq: Long?) {
        if (seq != null) attachSequences[sid] = maxOf(attachSequences[sid] ?: Long.MIN_VALUE, seq)
    }

    /**
     * Each pane's status records and directory as Rex last reported them. Rex sends a change as an
     * event, so a pane is read once and then followed; [statusRead] remembers which ones were.
     */
    private class PaneStatusEntry(
        var records: Map<String, ProgramRecord> = emptyMap(),
        var pwd: String? = null,
        var processCwd: String? = null,
        var processHome: String? = null,
        var foreground: String? = null,
        var title: String? = null,
    ) {
        fun workingDirectory(): WorkingDirectory? {
            val native = processCwd?.let { WorkingDirectory(it, processHome) }
            val shell = pwd ?: return native
            // The shell can report a remote path. Reuse the local home only for a matching cwd.
            val home = native?.home?.takeIf { native.path.trimEnd('/') == shell.trimEnd('/') }
            return WorkingDirectory(shell, home)
        }
    }

    private val statusLock = Any()
    private val paneStatus = mutableMapOf<String, PaneStatusEntry>()
    private val statusRead: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * The pane the phone shows in each session. Rex has one active tab and pane per session for all
     * its clients, so following Rex's choice made the phone jump wherever the desktop went, and the
     * desktop jump wherever the phone went - each then took the pane the other was on. The phone's
     * place is its own; Rex's focus is left to the desktop.
     */
    private val places = ConcurrentHashMap<String, String>()
    /** Per-tab remembered pane per session (`sessionId -> (windowId -> blockId)`). */
    private val windowPlaces = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private class PendingActionFocus(val existingBlocks: Set<String>, val expiresAtNanos: Long? = null)

    /** Tracks a server action in flight (or just finished) so a pane it spawns becomes the phone's place. */
    private val pendingActionFocus = ConcurrentHashMap<String, PendingActionFocus>()

    private class StatusReadUpdates {
        val events = mutableSetOf<String>()
        val programRecordIds = mutableSetOf<String>()
        var processCwdChanged = false
    }

    /** During a read, each event replaces only the fields it updated. */
    private val reportedDuringRead = mutableMapOf<String, StatusReadUpdates>()

    /** Wakes the status reader when a pane it has not read yet comes into view. */
    private val statusWake = Channel<Unit>(Channel.CONFLATED)

    private var preferred: String? = null
    // The runner and terminal retirement can race with a reconnect handshake. Clearing a token
    // must also prevent an abandoned handshake from storing it again.
    private val resumeLock = Any()
    private var reconnectToken: String? = null
    private var abandonedClient: RexClient? = null
    private val ready = CompletableDeferred<Unit>()
    @Volatile private var runner: Job? = null
    @Volatile private var sessionScope: CoroutineScope? = null

    /** The pane streams being watched now, so coming back can hurry the ones that are redialing. */
    private val streams: MutableSet<TerminalStream> = ConcurrentHashMap.newKeySet()

    /**
     * True while the control connection in use has told Rex which session this client is on, which
     * is what a data ticket and every pane call need. A pane that starts before that is refused,
     * and then waits out its backoff while the person looks at an empty pane.
     */
    private val attached = MutableStateFlow(false)

    /**
     * Every keystroke, paste and typed text, in the order it was typed. Rex runs `client.key` and
     * `block.event` in order but `terminal.write` whenever it arrives, so two writes sent without
     * waiting can swap places. One sender drains this queue and waits for each reply, which keeps
     * the order, and nothing else waits on it, so input never queues behind another call.
     */
    private val inputQueue = TerminalInputQueue()
    // Reconnect input buffer, guarded by [resumeLock].
    private var bufferedSessionId: String? = null
    private var bufferedBlockId: String? = null
    private val bufferedText = StringBuilder()
    private var bufferedBytes = 0

    /** EWMA smoothed control-plane RTT in milliseconds; 0 until the first reply arrives. */
    val smoothedRttMs: Long get() = clientRef.get()?.smoothedRttMs ?: 0L

    /** Wakes the wait between connection attempts. */
    private val retry = Channel<Unit>(Channel.CONFLATED)
    private val noticeIds = java.util.concurrent.atomic.AtomicLong()

    /** False while nobody can see the screen; the polls wait instead of reading it. */
    private val active = MutableStateFlow(true)

    /**
     * True while background alerts want each pane's status kept current. The status reader then
     * also runs with the screen off - it reads a pane once, after which Rex's events keep it - and
     * the loops that take and size panes still wait for someone to look.
     */
    private val watching = MutableStateFlow(false)
    private val online = MutableStateFlow(true)

    /** Pauses reconnect attempts while the device has no network; resumes when [available] is true. */
    fun setOnline(available: Boolean) {
        val was = online.value
        online.value = available
        if (available && !was && _state.value.phase != Phase.Live) retry.trySend(Unit)
    }

    fun start(scope: CoroutineScope, preferredSessionId: String? = null): Job {
        preferred = preferredSessionId
        val sessionJob = SupervisorJob(scope.coroutineContext[Job])
        // Run control-plane event decoding and state reconciliation off the UI thread.
        val workScope = CoroutineScope(scope.coroutineContext + Dispatchers.Default + sessionJob)
        sessionScope = workScope
        val job = workScope.launch {
            try {
                var backoff = MIN_BACKOFF_MS
                while (isActive) {
                    if (!online.value) {
                        online.first { it }
                        backoff = MIN_BACKOFF_MS
                        continue
                    }
                    var wasLive = false
                    try {
                        runConnection { wasLive = true }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!isActive) break
                        trace("connection ended: " + generateSequence(e as Throwable) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" })
                        // A connection that was up starts over from the shortest wait.
                        if (wasLive) backoff = MIN_BACKOFF_MS
                        _state.update {
                            it.copy(
                                phase = if (it.phase == Phase.Live || it.phase == Phase.Reconnecting) Phase.Reconnecting else Phase.Connecting,
                                problem = e.toProblem(),
                            )
                        }
                        // A wrong key or an unconfirmed host key stays wrong until the person changes it.
                        if (e.isFatalConnectionProblem()) {
                            clearBufferedInput()
                            _state.update { it.copy(phase = Phase.Failed) }
                            if (!ready.isCompleted) ready.completeExceptionally(e)
                            break
                        }
                        if (!online.value) {
                            online.first { it }
                            backoff = MIN_BACKOFF_MS
                            continue
                        }
                        val jitter = if (dialLimiter == null) 0L
                            else kotlin.random.Random.nextLong(0, maxOf(1L, backoff / 4))
                        val woken = withTimeoutOrNull((backoff + jitter).milliseconds) { retry.receive() } != null
                        backoff = if (woken) MIN_BACKOFF_MS else (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                    }
                }
            } finally {
                sessionJob.cancel()
            }
        }
        runner = job
        return job
    }

    suspend fun awaitReady() {
        ready.await()
    }

    /**
     * Pauses the screen and status polls while the app is in the background, and reads the screen
     * at once when it comes back.
     *
     * Android cuts an app's network soon after it leaves the screen unless a foreground service
     * holds it, so the sockets are often dead on return - and a connection that died quietly looks
     * open until OkHttp's ping notices, half a minute later. Coming back therefore skips any
     * backoff, and checks a connection that still claims to be live with one quick call, replacing
     * it at once when that goes unanswered. That is the wait a pane used to sit through.
     */
    fun setActive(visible: Boolean) {
        val wasVisible = active.value
        active.value = visible
        if (!visible || wasVisible) return
        // A pane stream that is redialing may be stuck on a dial made while the network was cut.
        streams.forEach { it.retryNow() }
        if (_state.value.phase != Phase.Live) {
            // A dial in flight was made while the network may have been cut; start a fresh one.
            if (_state.value.phase == Phase.Connecting || _state.value.phase == Phase.Reconnecting) {
                onTransportReset()
                val stale = clientRef.get()
                if (stale != null && stale.fenceClose()) {
                    Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { stale.finishClose() }
                }
            }
            retry.trySend(Unit)
            return
        }
        val client = clientRef.get() ?: return
        val scope = sessionScope ?: return
        scope.launch {
            val alive = try {
                client.call("session.list", null, timeoutMs = LIVENESS_MS)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!alive && clientRef.get() === client) {
                trace("control connection did not answer after the app came back; reconnecting")
                reconnectNow()
            }
        }
    }

    fun setWatching(on: Boolean) {
        watching.value = on
    }

    /** Skips the rest of the wait before the next connection attempt. Nothing to skip while live. */
    fun retryNow() {
        if (_state.value.phase != Phase.Live) retry.trySend(Unit)
    }

    /**
     * Drops the connection and makes a new one at once: the network it ran on went away, and a
     * socket on a vanished network can take a minute of pings to notice. Rex resumes it.
     */
    fun reconnectNow() {
        onTransportReset()
        val stale = clientRef.get()
        if (stale != null) {
            attached.value = false
            if (stale.fenceClose()) {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { stale.finishClose() }
            }
        }
        // The pane streams ran on the same network, so they are as dead as the control connection.
        streams.forEach { it.reconnectNow() }
        retry.trySend(Unit)
    }

    fun note(problem: Problem) {
        val notice = Notice(noticeIds.incrementAndGet(), problem)
        _state.update { it.copy(notice = notice) }
    }

    fun dismissNotice(id: Long) {
        _state.update { if (it.notice?.id == id) it.copy(notice = null) else it }
    }

    /**
     * Tears the session down: cancel, then wait for the connection's NonCancellable finally to
     * disown its pane before the socket closes. Suspending, because that wait is a network round
     * trip and callers used to pay for it on the main thread.
     */
    suspend fun stop() {
        clearBufferedInput()
        val job = runner
        val childScope = sessionScope
        sessionScope = null
        releasedBlocks.clear()
        childScope?.cancel()
        job?.cancel()
        // A caller may be about to close the transport or replace this host. An elapsed
        // cleanup budget is not proof the old runner has stopped. Abort its control socket
        // to wake pending RPCs, then join the runner before allowing transport disposal.
        if (job != null && withTimeoutOrNull(4_000.milliseconds) { job.join(); true } != true) {
            abandonControl(clientRef.get())
            job.join()
        }
        if (runner === job) runner = null
        clientRef.getAndSet(null)?.close()
        _state.update { it.copy(phase = Phase.Idle, resumed = false) }
    }

    /**
     * Called after the terminal collector stops, without closing the control socket.
     * Unlike Release, navigating away does not mark a pane as explicitly released.
     */
    suspend fun deactivateTerminal(clearBuffered: Boolean = true) {
        if (clearBuffered) clearBufferedInput()
        // New UI actions have already been fenced by the coordinator. Do not dispatch queued
        // input from the retired terminal. An RPC already sent cannot be recalled.
        val inputClient = clientRef.get()
        val drained = inputQueue.fence(2_000)
        if (!drained && inputClient != null && clientRef.get() === inputClient) {
            // Abort before waiting for ownership: a key binding may be holding ownership while
            // awaiting the same missing reply.
            abandonControl(inputClient)
            trace("retired terminal: input acknowledgement uncertain; abandoned control client")
        }
        ownership.withLock {
            releaseAllClaims(clientRef.get())
            shownPane = null
            _state.update { st ->
                st.copy(owning = false, released = st.view?.focusedBlock()?.id?.let { it in releasedBlocks } ?: false)
            }
        }
    }

    /** Caller holds ownership. Release explicit and potentially implicit claims, not other clients' claims. */
    private fun sessionPayload(sid: String): JSONObject = JSONObject().put("session_id", sid)

    private fun blockPayload(sid: String, blockId: String, args: JSONObject? = null): JSONObject =
        sessionPayload(sid).put("block_id", blockId).apply { if (args != null) put("args", args) }

    private fun blockIdsPayload(sid: String, blockId: String): JSONObject =
        sessionPayload(sid).put("block_ids", JSONArray().put(blockId))

    private fun shellLayout(): JSONObject =
        JSONObject().put("block", JSONObject().put("flavor", "com.superlogical.terminal.shell"))

    private fun RexCallException.isNotFound(): Boolean = code == "not_found" || code == "session_not_found"

    private suspend fun retryDisown(client: RexClient?, attempt: suspend (RexClient) -> Boolean): Boolean =
        client != null && withTimeoutOrNull(2_500.milliseconds) {
            repeat(2) {
                try {
                    if (attempt(client)) return@withTimeoutOrNull true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                delay(100)
            }
            false
        } == true

    private suspend fun releaseAllClaims(client: RexClient?, keepSession: String? = state.value.activeSessionId) {
        if (possibleScriptClaims) {
            // A Lua key binding can have attached or claimed a different session, including
            // one not yet published by the event collector. Enumerate the SERVER's sessions,
            // not the cached view. Detaching is a no-op for sessions we never joined.
            val confirmed = client != null && sweepScriptClaims(client, keepSession)
            if (!confirmed) {
                abandonControl(client)
                trace("retired scripted client: cross-session release unconfirmed; discarded resume token")
            }
            possibleScriptClaims = false
            possibleImplicitClaims.clear()
            clearTrackedClaim()
            return
        }
        releaseTrackedClaim(client)
        val sessions = possibleImplicitClaims.toList()
        for (sid in sessions) {
            val released = retryDisown(client) { active ->
                try {
                    // No block_ids: Rex releases every claim this client has in this session,
                    // including claims not yet present in the local view.
                    active.call("session.disown_block", sessionPayload(sid), timeoutMs = 1_000)
                    true
                } catch (e: RexCallException) {
                    e.code == "session_not_found"
                }
            }
            if (!released) {
                abandonControl(client)
                trace("retired session $sid: implicit claims unconfirmed; discarded resume token")
                break
            }
        }
        possibleImplicitClaims.clear()
    }

    /**
     * Caller holds ownership, after input/actions are fenced and outstanding calls have settled.
     * Preserve attach_all monitoring and (if it still exists) the selected attachment.
     * The total budget is bounded even for a slow server or a very large session list.
     * A server without detach support, or a malformed/failed response, forces a fresh client.
     */
    private suspend fun sweepScriptClaims(client: RexClient, keepSession: String?): Boolean =
        withTimeoutOrNull(5_000.milliseconds) {
            try {
                val response = client.call("session.list", timeoutMs = 1_500)
                val sessions = response.getJSONArray("sessions")
                if (sessions.length() > 128) return@withTimeoutOrNull false
                val ids = (0 until sessions.length()).map {
                    val id = sessions.getJSONObject(it).get("session_id") as? String
                    require(!id.isNullOrBlank()) { "Invalid session ID in release sweep" }
                    id
                }.distinct()
                // Drop all other individual attachments, without stopping global subscription.
                for (sid in ids) {
                    if (sid == keepSession) continue
                    client.call("session.detach", sessionPayload(sid), timeoutMs = 1_200)
                }
                if (keepSession != null && keepSession in ids) {
                    try {
                        client.call("session.disown_block", sessionPayload(keepSession), timeoutMs = 1_200)
                    } catch (e: RexCallException) {
                        if (e.code != "session_not_found") throw e
                    }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("script release sweep failed: ${e.message}")
                false
            }
        } == true

    private fun clearTrackedClaim() {
        trackedClaim.set(null)
        sizeSync.invalidate()
    }

    /** Called under ownership. A successful disown is preferable to any control reconnect. */
    private suspend fun releaseTrackedClaim(client: RexClient?) {
        val (sid, block) = trackedClaim.get() ?: return
        val released = retryDisown(client) { active ->
            try {
                active.call("session.disown_block", blockIdsPayload(sid, block), timeoutMs = 1_000)
                true
            } catch (e: RexCallException) {
                // bad_request can also mean the client is not attached. It is NOT confirmation.
                if (e.isNotFound()) return@retryDisown true
                if (e.code != "bad_request") return@retryDisown false
                // Only treat a bad_request as settled if the authoritative view no longer
                // contains that pane (a close event may not have arrived yet).
                try {
                    // A detached block is absent from session.view but still exists.
                    val list = active.call("session.list_blocks", sessionPayload(sid), timeoutMs = 500)
                        .optJSONArray("blocks")
                    list != null && (0 until list.length()).all {
                        val id = list.optJSONObject(it)?.optNullableString("block_id")
                        id != null && id != block
                    }
                } catch (missing: RexCallException) {
                    missing.isNotFound()
                }
            }
        }
        if (!released) {
            // Rex restores ownership on a resumed client. Never resume a client whose release was
            // not confirmed. The server transfers ownership when it detects the lost connection.
            abandonControl(client)
            trace("retired pane $block: disown unconfirmed; discarded resume token")
        }
        clearTrackedClaim()
    }

    private fun abandonControl(expected: RexClient?) {
        val abandoned = synchronized(resumeLock) {
            val current = clientRef.get()
            if (expected != null && current !== expected) return
            reconnectToken = null
            abandonedClient = current
            attached.value = false
            // Publish the loss before an opener waiting for Live can proceed.
            _state.update { if (it.phase == Phase.Live) it.copy(phase = Phase.Reconnecting, owning = false) else it }
            current
        }
        // An abort also handles a handshake still in progress; close off caller thread in case it is Main.
        if (abandoned != null) Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { abandoned.abort() }
        retry.trySend(Unit)
    }

    fun setSize(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        sizeSync.update(cols, rows, cellWidthPx, cellHeightPx)
    }

    /**
     * Opens a session on [rememberedBlock], the pane the phone showed there last time, when it
     * still exists; otherwise on the pane Rex has focused. With [windowId] it opens on that tab
     * instead, on its remembered or focused pane. The pane is focused before the view is published,
     * so the terminal never shows another pane first, and one focus call moves the tab and the pane.
     */
    suspend fun openSession(sessionId: String, rememberedBlock: String? = null, windowId: String? = null) {
        val client = liveClient()
        ownership.withLock {
            requireCurrent(client)
            if (trackedClaim.get()?.sessionId != sessionId) releaseAllClaims(client)
        }
        structure.withLock {
            requireCurrent(client)
            val reply = mutationCall(client, "session.attach", sessionPayload(sessionId))
            requireCurrent(client)
            val fromRex = parseView(reply.payload.getJSONObject("view"))
            if (fromRex.sessionId != sessionId) throw NotReadyException("Rex returned a different session")
            val previous = state.value.views[sessionId]
            // Do not force an older attach view back over a newer accepted view.
            val older = reply.sequence?.let { seq -> attachSequences[sessionId]?.let { seq < it } } == true
            val view = if (previous != null && (older || fromRex.revision < previous.revision)) previous else fromRex
            if (older && previous == null) throw NotReadyException("Session changed while attaching")
            val preferredPane =
                windowId?.let { windowPlaces[sessionId]?.get(it) } ?: rememberedBlock ?: places[sessionId]
            val pane = view.paneToShow(preferredPane, windowId)
            if (pane != null) {
                places[sessionId] = pane.id
                rememberWindowPlace(sessionId, view, pane.id)
            }
            val placed = view.placedAt(places[sessionId], prunedWindowPlaces(view))
            val removed = previous?.allBlocks()?.map { it.id }.orEmpty()
            rememberAttachSequence(sessionId, reply.sequence)
            preferred = sessionId
            _state.update {
                val claim = trackedClaim.get()
                val isReleased = pane?.id?.let { it in releasedBlocks } ?: false
                val isOwning = pane != null && !isReleased && claim != null &&
                    claim.confirmed && claim.matches(sessionId, pane.id)
                it.copy(
                    owning = isOwning, released = isReleased, activeSessionId = sessionId, view = placed,
                    views = it.views + (sessionId to placed),
                    sessions = mergeSession(it.sessions, ListedSession(sessionId, placed.label)),
                )
            }
            forgetRemovedBlocks(removed)
            statusWake.trySend(Unit)
        }
    }

    suspend fun createShell(label: String?) {
        val body = JSONObject().put("initial_windows", JSONArray().put(JSONObject().put("layout", shellLayout())))
        if (!label.isNullOrBlank()) body.put("label", label.trim())
        val client = liveClient()
        val id = structure.withLock {
            requireCurrent(client)
            val payload = mutationCall(client, "session.create", body).payload
            requireCurrent(client)
            val created = payload.getString("session_id")
            val createdLabel = label?.trim().takeUnless { it.isNullOrEmpty() } ?: created
            _state.update { it.copy(sessions = mergeSession(it.sessions, ListedSession(created, createdLabel))) }
            created
        }
        openSession(id)
    }

    private suspend fun createLayoutBlock(sid: String, method: String, body: JSONObject = sessionPayload(sid)) {
        val made = rpc(method, body.put("focus", false).put("layout", shellLayout()))
        // The new pane is shown here; the desktop keeps the focus it has.
        val block = made.optJSONArray("block_ids")?.optString(0)?.takeIf { it.isNotEmpty() } ?: return
        places[sid] = block
        // The view event that announces the tab/pane may already have come; this one surely has it.
        refreshView(sid)
    }

    /** Makes a tab and shows it on the phone; the desktop stays on the tab it has. */
    suspend fun newWindow() = createLayoutBlock(requireSession(), "session.new_window")

    suspend fun split(vertical: Boolean) {
        val sid = requireSession()
        val anchor = _state.value.view?.focusedBlock()?.id
        val body = sessionPayload(sid)
            .put("direction", if (vertical) "vertical" else "horizontal")
            .put("side", "after")
            .put("ratio", 0.5)
        if (anchor != null) body.put("anchor_id", anchor)
        createLayoutBlock(sid, "session.new_split", body)
    }

    private suspend fun focusLocalPane(resolve: (sid: String, view: SessionView) -> String?) {
        shownPane = null
        structure.withLock {
            val sid = requireSession()
            val view = _state.value.view?.takeIf { it.sessionId == sid } ?: return@withLock
            val blockId = resolve(sid, view) ?: return@withLock
            places[sid] = blockId
            rememberWindowPlace(sid, view, blockId)
            val tabPlaces = prunedWindowPlaces(view)
            showLocally { it.placedAt(blockId, tabPlaces) }
        }
    }

    /**
     * Shows a pane, and so its tab, on the phone. Rex's focus is the desktop's and is not touched:
     * moving it made the desktop follow the phone onto the same pane, and the two then took that
     * pane from each other, resizing it every time.
     */
    suspend fun focusBlock(blockId: String) = focusLocalPane { _, view ->
        blockId.takeIf { view.allBlocks().any { b -> b.id == blockId } }
    }

    /** Shows a tab on the phone, on the pane the phone last showed there or the tab's own focus. */
    suspend fun focusWindow(windowId: String) = focusLocalPane { sid, view ->
        val remembered = windowPlaces[sid]?.get(windowId) ?: places[sid]
        view.paneToShow(remembered, windowId)?.id
    }

    /** Closes a pane, the shown one by default. Closing a session's last pane destroys the session. */
    suspend fun closeBlock(blockId: String? = null) {
        val sid = requireSession()
        val view = _state.value.view?.takeIf { it.sessionId == sid }
        val block = blockId ?: view?.focusedBlock()?.id ?: return
        val blocks = view?.allBlocks()
        if (blocks != null && blocks.size == 1 && blocks[0].id == block) {
            destroySession(sid)
            return
        }
        rpc("block.close", blockPayload(sid, block))
    }

    /** Closes a tab and every pane in it, the shown tab by default. Closing a session's last tab destroys the session. */
    suspend fun closeWindow(windowId: String? = null) {
        val sid = requireSession()
        val view = _state.value.view?.takeIf { it.sessionId == sid }
        val window = windowId ?: view?.activeWindow()?.id
        val windows = view?.windows
        if (window != null && windows != null && windows.size == 1 && windows[0].id == window) {
            destroySession(sid)
            return
        }
        val body = sessionPayload(sid).apply { if (window != null) put("window_id", window) }
        rpc("session.close_window", body)
    }

    suspend fun destroySession(sessionId: String? = null) {
        val sid = sessionId ?: requireSession()
        val client = liveClient()
        val wasActive = structure.withLock {
            requireCurrent(client)
            mutationCall(client, "session.destroy", sessionPayload(sid))
            requireCurrent(client)
            val active = _state.value.activeSessionId == sid
            dropSession(sid)
            active
        }
        // Its blocks are gone with it; never clear a claim belonging to another session.
        ownership.withLock {
            possibleImplicitClaims -= sid
            if (trackedClaim.get()?.sessionId == sid) clearTrackedClaim()
        }
        if (wasActive) {
            val next = _state.value.activeSessionId
            if (next != null) openSession(next)
        }
    }

    suspend fun renameSession(label: String, sessionId: String? = null) {
        val sid = sessionId ?: requireSession()
        rpc("session.set_label", sessionPayload(sid).put("label", label))
    }

    suspend fun renameWindow(label: String, windowId: String? = null) {
        val sid = requireSession()
        val window = windowId ?: _state.value.view?.activeWindow()?.id ?: return
        rpc("session.set_window_label", sessionPayload(sid).put("window_id", window).put("label", label))
    }

    suspend fun renameBlock(label: String, blockId: String? = null) {
        val sid = requireSession()
        val block = blockId ?: _state.value.view?.focusedBlock()?.id ?: return
        rpc("session.set_block_label", blockPayload(sid, block).put("label", label))
    }

    /** Types [text] into the shown pane, after everything typed before it. */
    suspend fun sendText(text: String) {
        if (text.isEmpty()) return
        enqueueWrite(text).await()
    }

    /**
     * Keystrokes and mouse reports from the terminal view arrive as UTF-8 bytes. They join the
     * input queue without waiting, so a swipe is never throttled by the caller.
     */
    fun writeBytes(data: ByteArray) {
        if (data.isEmpty()) return
        val text = String(data, Charsets.UTF_8)
        val target = currentBlockOrNull()
        if (target != null && tryBufferDuringReconnect(target.first, target.second, text)) return
        enqueueWrite(text)
    }

    /** A view may flush its last bytes after the phone has already selected another pane. */
    fun writeBytesTo(sessionId: String, blockId: String, data: ByteArray) {
        if (data.isEmpty()) return
        val text = String(data, Charsets.UTF_8)
        if (tryBufferDuringReconnect(sessionId, blockId, text)) return
        enqueueWrite(text, sessionId to blockId)
    }

    /**
     * Attempts to hold [data] in the reconnect buffer while a resumable control connection is
     * reconnecting. Returns true when accepted (or dropped because the buffer is already full).
     */
    fun tryBufferInput(sessionId: String, blockId: String, data: ByteArray): Boolean =
        data.isNotEmpty() && tryBufferDuringReconnect(sessionId, blockId, String(data, Charsets.UTF_8))

    /** Caller holds [resumeLock]. */
    private fun resetBufferedInputLocked(sessionId: String? = null, blockId: String? = null) {
        bufferedSessionId = sessionId
        bufferedBlockId = blockId
        bufferedText.setLength(0)
        bufferedBytes = 0
    }

    /** Drops any input that was held while waiting for a resumable reconnect. */
    private fun clearBufferedInput() = synchronized(resumeLock) { resetBufferedInputLocked() }

    /**
     * Queries Rex's `com.superlogical.terminal.input_mode` to learn whether the PTY currently
     * echoes typed characters (false on password prompts such as sudo or ssh). Returns null when
     * unavailable (for example on Windows or while disconnected).
     */
    suspend fun terminalEchoEnabled(sessionId: String, blockId: String): Boolean? {
        val client = clientRef.get() ?: return null
        if (!attached.value || _state.value.phase != Phase.Live) return null
        val reply = try {
            client.call(TERMINAL_INPUT_MODE, blockPayload(sessionId, blockId, JSONObject()), timeoutMs = LIVENESS_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return if (reply.has("echo") && !reply.isNull("echo")) reply.optBoolean("echo", true) else null
    }

    private fun currentBlockOrNull(): Pair<String, String>? {
        val st = _state.value
        val sid = st.activeSessionId ?: return null
        val block = st.view?.focusedBlock()?.id ?: return null
        return sid to block
    }

    private fun tryBufferDuringReconnect(sessionId: String, blockId: String, text: String): Boolean {
        val phase = _state.value.phase
        if (phase != Phase.Reconnecting && phase != Phase.Connecting) return false
        val added = text.utf8Size().toInt()
        return synchronized(resumeLock) {
            val currentPhase = _state.value.phase
            if (attached.value || (currentPhase != Phase.Reconnecting && currentPhase != Phase.Connecting) ||
                reconnectToken.isNullOrBlank()) {
                return@synchronized false
            }
            if (bufferedSessionId != sessionId || bufferedBlockId != blockId) {
                resetBufferedInputLocked(sessionId, blockId)
            }
            if (bufferedBytes + added > MAX_RECONNECT_BUFFER_BYTES) {
                trace("reconnect input buffer full ($bufferedBytes+$added > $MAX_RECONNECT_BUFFER_BYTES); dropping input")
                return@synchronized true
            }
            bufferedText.append(text)
            bufferedBytes += added
            true
        }
    }

    /** Caller holds [resumeLock]. */
    private fun takeBufferedInputLocked(): Triple<String, String, String>? {
        val sid = bufferedSessionId
        val bid = bufferedBlockId
        if (sid == null || bid == null || bufferedBytes == 0) return null
        val content = bufferedText.toString()
        resetBufferedInputLocked()
        return Triple(sid, bid, content)
    }

    /** [writeBytes], with a way to wait until Rex has the bytes; for tests. */
    internal fun writeBytesAwaitable(data: ByteArray): CompletableDeferred<Unit> =
        enqueueWrite(String(data, Charsets.UTF_8))

    /**
     * Sends [file] to a pane with Rex's native upload. [sessionId] and [blockId] fix the target when
     * the file is picked, so moving around the app while it is staged or sent cannot deliver it
     * somewhere else. The flow reports every phase and ends with the final one; cancelling it
     * stops the upload, and a stop after the half-close is reported as [UploadPhase.Uncertain]
     * rather than retried.
     */
    fun upload(
        file: File,
        name: String,
        sessionId: String? = null,
        blockId: String? = null,
    ): Flow<UploadProgress> = channelFlow {
        val sid = sessionId ?: requireSession()
        val block = blockId
            ?: _state.value.view?.focusedBlock()?.id
            ?: throw NotReadyException("No terminal in this window")
        val uploader = FileUpload(
            endpoint,
            httpFactory,
            uploadClientFactory,
            trace,
        )
        uploader.upload(sid, block, file, name) { trySend(it) }
    }.flowOn(Dispatchers.IO)

    suspend fun paste(text: String) {
        if (text.isEmpty()) return
        val (sid, block) = requireBlock()
        val client = liveClient()
        val template = blockPayload(sid, block)
            .put("event", JSONObject().put("type", "paste").put("payload", JSONObject().put("text", "")))
        val chunks = withContext(Dispatchers.Default) { client.chunkPaste(template, text) }
        val deferreds = chunks.map { chunk ->
            inputQueue.enqueue(
                client,
                "block.event",
                blockPayload(sid, block)
                    .put("event", JSONObject().put("type", "paste").put("payload", JSONObject().put("text", chunk))),
            )
        }
        for (deferred in deferreds) deferred.await()
    }

    suspend fun sendKey(
        code: String,
        mods: String = "",
        text: String = "",
        codepoint: Int = text.firstCodePoint(),
        consumedMods: String = "",
    ) {
        val (sid, block) = requireBlock()
        inputQueue.enqueue(
            liveClient(),
            "client.key",
            blockPayload(sid, block).put(
                "key",
                JSONObject()
                    .put("key", code)
                    .put("mods", mods)
                    .put("consumed_mods", consumedMods)
                    .put("text", text)
                    .put("unshifted_codepoint", codepoint)
                    .put("composing", false)
                    .put("action", "press"),
            ),
        ).await()
    }

    private fun enqueueWrite(text: String, target: Pair<String, String> = requireBlock()): CompletableDeferred<Unit> {
        val (sid, block) = target
        return inputQueue.enqueueWrite(liveClient(), sid, block, text)
    }

    private suspend fun inputLoop(client: RexClient) {
        inputQueue.run(
            client = client,
            isLive = { clientRef.get() === it && attached.value },
            onScriptKey = { activeClient, method, payload, isCurrent ->
                // Configured Lua may mutate attachments/claims in ANY session; the
                // reply's handled flag is not proof that no such mutation happened.
                ownership.withLock {
                    if (!isCurrent()) throw NotReadyException("Terminal input was cancelled by navigation")
                    possibleScriptClaims = true
                    mutationCall(activeClient, method, payload)
                }
            },
        )
    }

    private suspend fun runConnection(onLive: () -> Unit) {
        val client = clientFactory()
        val token = synchronized(resumeLock) {
            abandonedClient = null
            clientRef.set(client)
            reconnectToken
        }
        // The last failure stays on screen while the next attempt runs: a picker that only says
        // "connecting" while a tunnel is down gives no way to tell retrying from hanging.
        _state.update {
            val nextPhase = if (it.phase == Phase.Reconnecting) Phase.Reconnecting else Phase.Connecting
            it.copy(phase = nextPhase, endpointLabel = endpoint.label())
        }
        try {
            val welcome = if (dialLimiter == null) client.connect(endpoint, token)
                else dialLimiter.withPermit { client.connect(endpoint, token) }
            synchronized(resumeLock) {
                if (abandonedClient === client || client.isClosed()) {
                    throw ConnectionDroppedException("Client retired during handshake", null)
                }
                reconnectToken = welcome.reconnectToken
            }
            // The previous runner has stopped, but an old UI request may still be unwinding.
            // Reset structural ordering under the same lock used to commit snapshots.
            structure.withLock {
                attachSequences.clear()
                listSequence = null
            }
            // Snapshot views before resetting state so bootstrap can fall back to a sibling pane
            // in the same tab if the shown pane closed while the connection was down.
            val previousViews = _state.value.views
            // Events sent while the connection was down are lost, so every pane is read again.
            synchronized(statusLock) {
                statusRead.clear()
                paneStatus.clear()
                reportedDuringRead.clear()
                // A new control connection is a new client to Rex: the old owners name the old one.
                paneOwners.reset()
                clearAllPrompts()
                pendingActionFocus.clear()
                keymapHash = null
                keymapInstanceId = null
                _state.update {
                    it.copy(clientId = welcome.clientId, resumed = welcome.resumed,
                        view = null, views = emptyMap(), blockStatus = emptyMap(),
                        directories = emptyMap(), programs = emptyMap(), titles = emptyMap(),
                        statusKnown = emptySet(), owning = false,
                        serverActions = emptyList(), pendingPrompts = emptyList())
                }
            }
            coroutineScope {
                val connScope = this
                val bootstrapped = CompletableDeferred<Long?>()
                launch(start = CoroutineStart.UNDISPATCHED) {
                    client.events.collect { event ->
                        val snapshotSequence = bootstrapped.await()
                        val eventSequence = event.sequence
                        // The server may deliver events before the bootstrap response. Its snapshot
                        // already includes events at or below the response sequence.
                        if (snapshotSequence != null && eventSequence != null &&
                            eventSequence <= snapshotSequence) return@collect
                        try {
                            onEvent(client, connScope, event.payload, event.sequence)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // A failed structural update cannot leave the monitor live with an
                            // indefinitely stale view. Reconnect and obtain a fresh snapshot.
                            throw ConnectionDroppedException("Event reconciliation failed: ${e.message}", e)
                        }
                    }
                }
                val snapshotSequence = try {
                    structure.withLock { bootstrap(client, previousViews) }
                } catch (e: Exception) {
                    // The server may have partially established attachments before failing.
                    // The bootstrap contract requires a fresh client, not a resumed one.
                    abandonControl(client)
                    throw e
                }
                synchronized(resumeLock) {
                    if (abandonedClient === client || client.isClosed()) {
                        throw ConnectionDroppedException("Client retired during bootstrap", null)
                    }
                    takeBufferedInputLocked()?.let { (sid, bid, text) ->
                        val st = _state.value
                        val stillFocused = st.activeSessionId == sid && st.view?.focusedBlock()?.id == bid
                        if (welcome.resumed && stillFocused) {
                            trace("replaying ${text.length} buffered chars to $bid after resume")
                            inputQueue.enqueueWrite(client, sid, bid, text)
                        } else {
                            trace("discarding buffered input (resumed=${welcome.resumed}, stillFocused=$stillFocused)")
                        }
                    }
                    attached.value = true
                    _state.update { it.copy(phase = Phase.Live, problem = null) }
                    onLive()
                }
                bootstrapped.complete(snapshotSequence)
                if (!ready.isCompleted) ready.complete(Unit)
                streams.forEach { it.retryNow() }
                // Framing a long transcript includes JSON escaping and UTF-8 sizing.
                launch(Dispatchers.Default) { inputLoop(client) }
                launch { refreshKeymap(client, force = true) }
                launch { statusLoop() }
                val cause = client.awaitClosed()
                throw ConnectionDroppedException(cause?.message ?: "Control connection dropped", cause)
            }
        } finally {
            attached.value = false
            clearAllPrompts()
            _state.update {
                val nextPhase = if (it.phase == Phase.Live) Phase.Reconnecting else it.phase
                it.copy(phase = nextPhase, owning = false, pendingPrompts = emptyList())
            }
            withContext(NonCancellable) {
                try {
                    ownership.withLock { releaseAllClaims(client, keepSession = null) }
                } catch (_: Exception) {
                    abandonControl(client)
                }
            }
            client.close()
            synchronized(resumeLock) {
                if (clientRef.get() === client) clientRef.set(null)
            }
            // Input typed for this connection is not replayed on the next one: the pane may be gone.
            inputQueue.failPending(ConnectionDroppedException("Connection dropped before the input was sent", null))
            sizeSync.invalidate()
        }
    }

    private suspend fun bootstrap(client: RexClient, previousViews: Map<String, SessionView>): Long? {
        // 'all' adds block events - a program's status, the shell's directory - which the screen
        // would otherwise have to poll for, one round trip each.
        val body = JSONObject().put("event_scope", "all")
        val preferredId = preferred
        if (!preferredId.isNullOrBlank()) body.put("preferred_session_id", preferredId)
        val reply = client.callWithSequence("session.bootstrap", body)
        val payload = reply.payload
        val sessions = parseSessions(payload.optJSONObject("attach_all")?.optJSONArray("sessions"))
        val selected = payload.optJSONObject("selected_session")
        val view = selected?.optJSONObject("view")?.let { parseView(it) }?.let { raw ->
            placeView(raw, previousViews[raw.sessionId]).also { placed ->
                placed.focusedBlock()?.id?.let {
                    places.putIfAbsent(placed.sessionId, it)
                    rememberWindowPlace(placed.sessionId, placed, it)
                }
            }
        }
        val active = view?.sessionId ?: selected?.optJSONObject("session")?.optNullableString("session_id")
        // The first snapshot of a connection is what the events that follow it describe.
        view?.let { paneOwners.seed(it.allBlocks().associate { block -> block.id to block.owner }) }
        _state.update {
            it.copy(
                sessions = sessions,
                activeSessionId = active,
                view = view,
                views = if (view != null && view.sessionId.isNotEmpty()) it.views + (view.sessionId to view) else it.views,
            )
        }
        preferred = active
        listSequence = reply.sequence
        if (view != null) rememberAttachSequence(view.sessionId, reply.sequence)
        return reply.sequence
    }

    /**
     * Fetches the views of [ids], so the home can name their tabs before they are opened.
     * Runs after the connection becomes live; different hosts load independently.
     * session.view neither attaches nor moves the desktop's focus.
     */
    private suspend fun loadSessionViews(ids: List<String>) {
        if (ids.isEmpty()) return
        val limiter = Semaphore(VIEW_FETCH_CONCURRENCY)
        coroutineScope {
            for (id in ids) {
                launch {
                    limiter.withPermit {
                        try {
                            refreshView(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            trace("view $id unavailable: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    /** All structural events are consumed in wire order; [structure] is held only for state checks/commits. */
    private suspend fun onEvent(client: RexClient, connScope: CoroutineScope, event: JSONObject, seq: Long?) {
        when (event.optString("type")) {
            "session_created" -> {
                val session = event.optJSONObject("payload")?.optJSONObject("session") ?: return
                val id = session.optNullableString("session_id") ?: return
                val added = structure.withLock {
                    requireCurrent(client)
                    if (covered(id, seq, membership = true)) return@withLock false
                    val label = session.optNullableString("label") ?: shortId(id)
                    _state.update { it.copy(sessions = mergeSession(it.sessions, ListedSession(id, label))) }
                    true
                }
                if (added) fetchAndApplyView(client, id)
            }
            "session_destroyed" -> {
                val id = event.optJSONObject("payload")?.optNullableString("session_id")
                    ?: event.optNullableString("session_id")
                    ?: return
                structure.withLock {
                    requireCurrent(client)
                    if (!covered(id, seq, membership = true)) {
                        dropSession(id)
                    }
                }
            }
            "session_moved" -> {
                val shouldRefresh = structure.withLock {
                    requireCurrent(client)
                    seq == null || listSequence?.let { seq > it } != false
                }
                if (shouldRefresh) refreshSessionList(client)
            }
            "keymap_changed" -> {
                requireCurrent(client)
                val hash = event.optJSONObject("payload")?.optNullableString("hash")
                if (hash == null || hash != keymapHash) {
                    connScope.launch { refreshKeymap(client) }
                }
            }
            "event_dropped" -> {
                requireCurrent(client)
                val droppedType = event.optJSONObject("payload")?.optNullableString("event_type")
                if (droppedType == "keymap_changed") {
                    connScope.launch { refreshKeymap(client, force = true) }
                }
            }
            "client_prompt_requested" -> {
                requireCurrent(client)
                val payload = event.optJSONObject("payload") ?: return
                onPromptRequested(client, connScope, payload)
            }
            "client_prompt_ended" -> {
                requireCurrent(client)
                val callId = event.optJSONObject("payload")?.optNullableString("call_id") ?: return
                removePrompt(callId)
            }
            "session_event" -> {
                val payload = event.optJSONObject("payload") ?: return
                val sid = payload.optNullableString("session_id") ?: return
                val inner = payload.optJSONObject("event") ?: return
                onSessionEvent(client, connScope, sid, inner, seq)
            }
        }
    }

    /**
     * Runs a server-provided action (Lua `rex.action` from `init.lua` or a titled block action)
     * from the command palette. Interactive actions may wait on `rex.ui` prompts for several
     * minutes, so this uses a generous RPC timeout.
     */
    suspend fun runServerAction(action: ServerAction, args: Map<String, String> = emptyMap()) {
        val client = liveClient()
        val st = _state.value
        val sid = st.activeSessionId
        val blockId = sid?.let { id -> st.view?.takeIf { it.sessionId == id }?.focusedBlock()?.id }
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
        if (action.kind == ServerActionKind.Lua) {
            ownership.withLock { possibleScriptClaims = true }
        }
        val focusToken = sid?.let { id ->
            val existing = st.views[id]?.allBlocks()?.mapTo(HashSet()) { it.id }.orEmpty()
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
            if (action.kind == ServerActionKind.Lua && clientRef.get() === client) {
                withContext(NonCancellable) {
                    ownership.withLock {
                        if (clientRef.get() === client) possibleScriptClaims = true
                    }
                }
            }
        }
        requireCurrent(client)
    }

    /**
     * Answers an open `client_prompt_requested` prompt with `client.reply`. A `not_found` reply
     * is ignored because another connected Rex app or a timeout may have closed the prompt first.
     */
    suspend fun replyPrompt(callId: String, reply: PromptReply) {
        removePrompt(callId)
        val client = liveClient()
        // Resuming a paused Lua action may create new claims after a mid-prompt sweep.
        ownership.withLock { possibleScriptClaims = true }
        val payload = JSONObject()
            .put("call_id", callId)
            .put("result", reply.toJson())
        try {
            client.call("client.reply", payload)
        } catch (e: RexCallException) {
            if (e.code != "not_found") throw e
        }
    }

    private suspend fun refreshKeymap(client: RexClient, force: Boolean = false) {
        if ((client.welcome?.apiRevision ?: 0) < SERVER_ACTIONS_API_REVISION) return
        keymapMutex.withLock {
            if (clientRef.get() !== client || !attached.value) return
            val response = try {
                client.call("client.keymap", JSONObject().put("server_actions", "all"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Older Rex servers do not expose `client.keymap`; keep the connection live without it.
                trace("client.keymap unavailable: ${e.message}")
                return
            }
            if (clientRef.get() !== client) return
            val snapshot = parseKeymapSnapshot(response)
            if (!force && snapshot.hash.isNotEmpty() &&
                snapshot.hash == keymapHash && snapshot.instanceId == keymapInstanceId) {
                return
            }
            keymapHash = snapshot.hash.takeIf { it.isNotEmpty() }
            keymapInstanceId = snapshot.instanceId.takeIf { it.isNotEmpty() }
            _state.update { it.copy(serverActions = snapshot.actions) }
        }
    }

    private fun onPromptRequested(client: RexClient, connScope: CoroutineScope, payload: JSONObject) {
        when (val parsed = parseServerPrompt(payload)) {
            is ParsedPrompt.Supported -> {
                val prompt = parsed.prompt
                // Register the timeout before publishing so an immediate reply cancels it cleanly.
                promptJobs.remove(prompt.callId)?.cancel()
                val timeoutJob = connScope.launch {
                    delay(prompt.timeoutMs)
                    removePrompt(prompt.callId)
                }
                promptJobs[prompt.callId] = timeoutJob
                _state.update { st ->
                    if (st.pendingPrompts.any { it.callId == prompt.callId }) st
                    else st.copy(pendingPrompts = st.pendingPrompts + prompt)
                }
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

    private fun removePrompt(callId: String) {
        promptJobs.remove(callId)?.cancel()
        _state.update { st ->
            if (st.pendingPrompts.none { it.callId == callId }) st
            else st.copy(pendingPrompts = st.pendingPrompts.filterNot { it.callId == callId })
        }
    }

    private fun clearAllPrompts() {
        val jobs = promptJobs.values.toList()
        promptJobs.clear()
        jobs.forEach { it.cancel() }
    }

    private suspend fun onSessionEvent(
        client: RexClient,
        connScope: CoroutineScope,
        sid: String,
        event: JSONObject,
        seq: Long?,
    ) {
        val payload = event.optJSONObject("payload") ?: JSONObject()
        val type = event.optString("type")
        // A layout snapshot does not contain program status, directory or title. Those events
        // must not be suppressed by the layout watermark.
        if (type == "block_event") {
            requireCurrent(client)
            if (state.value.sessions.any { it.id == sid }) onBlockEvent(payload)
            return
        }
        val membership = type == "session_destroyed" || type == "session_label_changed"
        val shouldFetchView = structure.withLock {
            requireCurrent(client)
            if (covered(sid, seq, membership = membership)) return
            when (type) {
                "session_view_changed" -> {
                    val revision = payload.optLong("revision")
                    val known = _state.value.views[sid]?.revision ?: -1
                    revision > known
                }
                // A queued label event can precede a view we already hold. Ask for the current
                // view instead of overwriting its label with that event's older payload.
                "session_label_changed", "block_closed",
                "window_closed", "window_created", "active_window_changed" -> true
                "session_destroyed" -> {
                    dropSession(sid)
                    false
                }
                else -> false
            }
        }
        if (type == "block_closed") {
            val closed = payload.optNullableString("block_id") ?: event.optNullableString("block_id")
            if (closed != null) {
                ownership.withLock {
                    if (clientRef.get() === client && trackedClaim.get()?.matches(sid, closed) == true) clearTrackedClaim()
                }
                releasedBlocks -= closed
                paneOwners.forget(closed)
            }
        } else if (type == "block_owner_changed") {
            onBlockOwnerChanged(client, connScope, sid, payload)
        }
        if (shouldFetchView) fetchAndApplyView(client, sid)
    }

    /** A pane's own news: a program's status, or the directory its shell moved to. */
    private fun onBlockEvent(event: JSONObject) {
        val block = event.optNullableString("block_id") ?: return
        val body = event.optJSONObject("payload") ?: return
        val name = event.optString("name")
        synchronized(statusLock) {
            val reported = reportedDuringRead[block]
            fun entry(): PaneStatusEntry = paneStatus.getOrPut(block) { PaneStatusEntry() }
            when (name) {
                "program_status_changed" -> {
                    val e = entry()
                    e.records = applyStatusEvent(e.records, body)
                    reported?.programRecordIds?.add(body.optNullableString("id") ?: "")
                }
                "program_status_removed" -> {
                    val ids = body.optJSONArray("ids") ?: return
                    val removed = (0 until ids.length()).mapNotNull { ids.opt(it) as? String }
                    if (removed.isEmpty()) return
                    val e = paneStatus[block]
                    if (e != null) e.records = e.records - removed.toSet()
                    reported?.programRecordIds?.addAll(removed)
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
            publishBlockStatus(block)
        }
    }

    private fun reportedPwd(body: JSONObject): String? {
        val pwd = body.optNullableString("pwd")?.takeIf { it.isNotBlank() } ?: return null
        if (!pwd.startsWith("file:", ignoreCase = true)) return pwd
        return try {
            URI(pwd).path?.takeIf { it.isNotEmpty() }
        } catch (_: URISyntaxException) {
            null
        }
    }

    private fun processCwd(body: JSONObject): String? =
        body.optJSONObject("foreground")?.optNullableString("cwd")?.takeIf { it.isNotBlank() }

    private fun visibleBlocks(views: Map<String, SessionView>): HashSet<String> = HashSet<String>().apply {
        for (v in views.values) {
            for (w in v.windows) {
                for (b in w.blocks) add(b.id)
            }
        }
    }

    private fun isBlockVisible(views: Map<String, SessionView>, block: String): Boolean =
        views.values.any { v -> v.windows.any { w -> w.blocks.any { it.id == block } } }

    /** Caller holds [statusLock]. Updates only [block]'s entries instead of rebuilding every pane. */
    private fun publishBlockStatus(block: String) {
        _state.update { st ->
            if (!isBlockVisible(st.views, block)) return@update st
            val entry = paneStatus[block]
            val sum = entry?.records?.values?.let(::summarizeStatus)
            val prog = if (sum != null || entry?.foreground != null) paneProgram(sum, entry.foreground) else null
            val dir = entry?.workingDirectory()
            val title = entry?.title
            val known = block in statusRead
            val nextStatus = st.blockStatus.withOrWithout(block, sum)
            val nextPrograms = st.programs.withOrWithout(block, prog)
            val nextDirs = st.directories.withOrWithout(block, dir)
            val nextTitles = st.titles.withOrWithout(block, title)
            val knownUnchanged = known == (block in st.statusKnown)
            if (nextStatus === st.blockStatus && nextPrograms === st.programs &&
                nextDirs === st.directories && nextTitles === st.titles && knownUnchanged) {
                return@update st
            }
            st.copy(
                blockStatus = nextStatus,
                directories = nextDirs,
                programs = nextPrograms,
                titles = nextTitles,
                statusKnown = if (knownUnchanged) st.statusKnown else if (known) st.statusKnown + block else st.statusKnown - block,
            )
        }
    }

    private fun publishStatus() = synchronized(statusLock) {
        _state.update { st ->
            val visible = visibleBlocks(st.views)
            val summary = LinkedHashMap<String, ProgramRecord>()
            val programs = LinkedHashMap<String, String>()
            val directories = LinkedHashMap<String, WorkingDirectory>()
            val titles = LinkedHashMap<String, String>()
            for ((block, entry) in paneStatus) {
                if (block !in visible) continue
                val sum = summarizeStatus(entry.records.values)?.also { summary[block] = it }
                if (sum != null || entry.foreground != null) {
                    paneProgram(sum, entry.foreground)?.let { programs[block] = it }
                }
                entry.workingDirectory()?.let { directories[block] = it }
                entry.title?.let { titles[block] = it }
            }
            val known = HashSet<String>()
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

    private fun forgetRemovedBlocks(blocks: Collection<String>) = synchronized(statusLock) {
        if (blocks.isEmpty()) return@synchronized
        val visible = visibleBlocks(_state.value.views)
        var removedAny = false
        for (block in blocks) {
            if (block in visible) continue
            removedAny = true
            statusRead -= block
            paneStatus -= block
            reportedDuringRead -= block
            releasedBlocks -= block
            paneOwners.forget(block)
        }
        if (removedAny) publishStatus()
    }

    private fun dropSession(id: String) {
        val removed = _state.value.views[id]?.allBlocks()?.map { it.id }.orEmpty()
        attachSequences.remove(id)
        _state.update {
            val rest = it.sessions.filter { s -> s.id != id }
            val view = if (it.view?.sessionId == id) null else it.view
            it.copy(
                sessions = rest,
                views = it.views - id,
                view = view,
                activeSessionId = if (it.activeSessionId == id) rest.firstOrNull()?.id else it.activeSessionId,
            )
        }
        places.remove(id)
        windowPlaces.remove(id)
        pendingActionFocus.remove(id)
        forgetRemovedBlocks(removed)
    }

    private suspend fun refreshSessionList(client: RexClient) {
        val missing = structure.withLock {
            requireCurrent(client)
            // attach_all explicitly documents the response sequence as the membership snapshot
            // watermark. It preserves existing individual attachments.
            val reply = client.callWithSequence("session.attach_all", JSONObject().put("event_scope", "all"))
            requireCurrent(client)
            if (reply.sequence != null && listSequence?.let { reply.sequence < it } == true) return
            val sessions = parseSessions(reply.payload.optJSONArray("sessions"))
            val ids = sessions.map { it.id }.toSet()
            val oldIds = _state.value.sessions.map { it.id }
            oldIds.filter { it !in ids }.forEach(::dropSession)
            listSequence = reply.sequence?.let { maxOf(listSequence ?: Long.MIN_VALUE, it) } ?: listSequence
            _state.update { st ->
                val labels = sessions.associate { it.id to it.label }
                val views = st.views.mapValues { (id, view) -> view.copy(label = labels[id] ?: view.label) }
                st.copy(sessions = sessions, views = views, view = st.view?.let { views[it.sessionId] })
            }
            val currentViews = state.value.views
            sessions.mapNotNull { s -> s.id.takeIf { it !in currentViews } }
        }
        for (id in missing) fetchAndApplyView(client, id)
    }

    private suspend fun refreshView(sid: String) {
        val client = liveClient()
        if (state.value.sessions.none { it.id == sid }) return
        fetchAndApplyView(client, sid)
    }

    private suspend fun fetchAndApplyView(client: RexClient, sid: String) {
        val viewPayload = try {
            client.call("session.view", sessionPayload(sid))
        } catch (e: RexCallException) {
            if (e.isNotFound()) {
                structure.withLock {
                    requireCurrent(client)
                    trace("session $sid: ${e.code} during refreshView; dropping")
                    dropSession(sid)
                }
                return
            }
            throw e
        }
        val view = parseView(viewPayload)
        structure.withLock {
            requireCurrent(client)
            if (view.sessionId != sid || state.value.sessions.none { it.id == sid }) return
            applyView(view)
        }
    }

    /**
     * Mirrors a focus change the server just accepted. The change carries the revision the call
     * returned, so a view fetched before it cannot overwrite it, while any later change still does.
     */
    private fun showLocally(change: (SessionView) -> SessionView?) {
        _state.update { st ->
            val next = st.view?.let(change) ?: return@update st
            st.copy(view = next, views = st.views + (next.sessionId to next))
        }
    }

    private fun rememberWindowPlace(sessionId: String, view: SessionView, blockId: String) {
        val window = view.windows.firstOrNull { w -> w.blocks.any { it.id == blockId } } ?: return
        windowPlaces.getOrPut(sessionId) { ConcurrentHashMap() }[window.id] = blockId
    }

    private fun prunedWindowPlaces(fromRex: SessionView): Map<String, String> {
        val map = windowPlaces[fromRex.sessionId] ?: return emptyMap()
        val byId = fromRex.windows.associateBy { it.id }
        map.entries.removeAll { (wid, bid) -> byId[wid]?.blocks?.none { it.id == bid } != false }
        return if (map.isEmpty()) emptyMap() else HashMap(map)
    }

    private fun placeView(fromRex: SessionView, previous: SessionView?): SessionView {
        val tabPlaces = prunedWindowPlaces(fromRex)
        val place = places[fromRex.sessionId]
        if (place != null && fromRex.allBlocks().none { it.id == place }) {
            val fallback = previous?.fallbackBlockAfterClose(place, fromRex.placedAt(null, tabPlaces))
            if (fallback != null) {
                places[fromRex.sessionId] = fallback
            } else {
                places.remove(fromRex.sessionId)
            }
        }
        val activePlace = places[fromRex.sessionId]
        if (activePlace != null) rememberWindowPlace(fromRex.sessionId, fromRex, activePlace)
        return fromRex.placedAt(activePlace, tabPlaces)
    }

    private fun applyView(fromRex: SessionView) {
        if (fromRex.sessionId.isEmpty()) return
        val previous = state.value.views[fromRex.sessionId]
        if (previous != null && fromRex.revision < previous.revision) return
        if (state.value.sessions.none { it.id == fromRex.sessionId }) return
        // If a server action just spawned a new pane in this session (e.g. Leaf opening beside),
        // switch the phone's place to that new pane without disturbing normal desktop focus isolation.
        val pendingFocus = pendingActionFocus[fromRex.sessionId]
        if (pendingFocus != null) {
            if (pendingFocus.expiresAtNanos?.let { System.nanoTime() - it > 0L } == true) {
                pendingActionFocus.remove(fromRex.sessionId, pendingFocus)
            } else {
                val allIds = fromRex.allBlocks().map { it.id }
                val created = fromRex.focusedBlock()?.id?.takeIf { it !in pendingFocus.existingBlocks }
                    ?: allIds.firstOrNull { it !in pendingFocus.existingBlocks }
                if (created != null) {
                    places[fromRex.sessionId] = created
                    pendingActionFocus.remove(fromRex.sessionId, pendingFocus)
                }
            }
        }
        // If the pane the phone was on closed, stay in the same tab when sibling panes remain,
        // or move to an adjacent tab, instead of snapping back to the desktop's active tab.
        val view = placeView(fromRex, previous)
        // A view can lag behind an owner change the events already named; it only fills in gaps.
        paneOwners.noteOwners(view.allBlocks().associate { block -> block.id to block.owner })
        val oldBlocks = _state.value.views[view.sessionId]?.allBlocks()?.map { it.id }.orEmpty()
        _state.update {
            val known = it.views[view.sessionId]?.revision ?: -1
            if (view.revision < known || it.sessions.none { session -> session.id == view.sessionId }) return@update it
            val views = it.views + (view.sessionId to view)
            val active = it.activeSessionId == view.sessionId || it.activeSessionId == null
            it.copy(
                views = views,
                view = if (active) view else it.view,
                activeSessionId = it.activeSessionId ?: view.sessionId,
                sessions = mergeSession(it.sessions, ListedSession(view.sessionId, view.label)),
            )
        }
        forgetRemovedBlocks(oldBlocks)
        if (view.allBlocks().any { it.id !in statusRead }) statusWake.trySend(Unit)
    }

    /**
     * The shown pane's bytes, for as long as this flow is collected: Rex's snapshot of it first,
     * then its output as it comes. Taking the pane, so Rex sizes it for this phone, and sizing it
     * happen here too, because all three belong to watching it. Ending the collection stops it.
     */
    fun watchPane(blockId: String): Flow<TerminalFeed> = flow {
        if (blockId.isBlank()) return@flow
        var backoff = MIN_BACKOFF_MS
        var targetSession = _state.value.activeSessionId
        while (true) {
            // A data connection needs a ticket from the control connection: while that one is down,
            // asking for a pane only spins. This waits for it to come back.
            val live = _state.first {
                it.phase == Phase.Live && (it.activeSessionId == null ||
                    targetSession?.let { sid -> it.activeSessionId != sid } == true ||
                    it.view?.sessionId == it.activeSessionId)
            }
            val sid = live.activeSessionId
            if (targetSession != null && sid != targetSession) return@flow
            if (sid == null) {
                // Nothing to watch until a session is open; the connection may still be coming up.
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(PANE_RETRY_MAX_MS)
                continue
            }
            targetSession = sid
            val view = live.view ?: return@flow
            if (view.sessionId != sid || view.allBlocks().none { it.id == blockId }) return@flow
            val pane = sid to blockId
            watchedPanes += pane
            try {
                coroutineScope {
                    // The picture is what the person is waiting for, so its stream is asked for at
                    // once; taking the pane and sizing it run beside it rather than in front of it.
                    // All three wait for the connection to be attached, though: that is what a
                    // ticket and a pane call need, and a refusal here costs the stream its whole
                    // retry cycle - the wait a pane used to sit through after the app came back.
                    attached.first { it }
                    val ownerJob = launch {
                        // Taking and sizing the pane follow the control connection: a resume keeps
                        // this phone's claim, a fresh client starts without one, and the first
                        // snapshot of either names the owner - so both run again when it comes back.
                        // A pane is taken on sight, unless the user handed this one back: then it
                        // stays the desktop's until they ask for it again - every time it is shown.
                        attached.collectLatest { up ->
                            if (!up) return@collectLatest
                            coroutineScope {
                                // collectLatest cancels it with the span, so a reconnect replaces the
                                // loop instead of adding a second one that sizes the pane as well.
                                launch { sizeLoop(sid, blockId) }
                                var ownBackoff = MIN_BACKOFF_MS
                                while (isActive && attached.value) {
                                    if (blockId in releasedBlocks) {
                                        if (_state.value.owning || !_state.value.released) markReleased()
                                        break
                                    }
                                    _state.update { if (blockId !in releasedBlocks && it.released) it.copy(released = false) else it }
                                    try {
                                        ensureOwned(sid, blockId)
                                        break
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: RexCallException) {
                                        trace("pane $blockId: ownership failed: ${e.code} ${e.message}")
                                        if (e.isNotFound()) break
                                    } catch (e: Exception) {
                                        trace("pane $blockId: ownership failed: ${e.message}")
                                    }
                                    delay(ownBackoff)
                                    ownBackoff = (ownBackoff * 2).coerceAtMost(PANE_RETRY_MAX_MS)
                                }
                            }
                        }
                    }
                    val stream = TerminalStream(endpoint, httpFactory, trace) { ticket(sid, blockId) }
                    streams += stream
                    try {
                        stream.feeds().collect {
                            backoff = MIN_BACKOFF_MS
                            emit(it)
                        }
                    } finally {
                        ownerJob.cancel()
                        streams -= stream
                        stream.close()
                    }
                }
            } catch (e: CancellationException) {
                trace("pane $blockId: no longer watched")
                throw e
            } catch (e: DroppedStream) {
                trace("pane $blockId: ${e.message}")
                // A closed pane ends its stream with a fatal close (4000 / REJECT_CLOSED);
                // that is normal when closing a pane, not a problem to warn about or retry.
                if (e.fatal) return@flow
                note(e.toProblem())
            } catch (e: RexCallException) {
                trace("pane $blockId: ${e.code} ${e.message}")
                // The pane or its session is gone; watching it again cannot help.
                if (e.isNotFound()) return@flow
                note(e.toProblem())
            } catch (e: Exception) {
                trace("pane $blockId: ${e.javaClass.simpleName}: ${e.message}")
                note(e.toProblem())
            } finally {
                watchedPanes -= pane
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(PANE_RETRY_MAX_MS)
        }
    }

    /** Applies the phone's size to the pane whenever it changes, while this phone owns it. */
    private suspend fun sizeLoop(sid: String, blockId: String) {
        fun resizable(st: PocketState): Boolean =
            blockId !in releasedBlocks && st.owning &&
                st.activeSessionId == sid && st.view?.focusedBlock()?.id == blockId
        sizeSync.run(
            attached = attached,
            canResize = { resizable(_state.value) },
            awaitCanResize = { state.first(::resizable) },
            sendResize = { size ->
                rpc(
                    "com.superlogical.terminal.resize",
                    blockPayload(
                        sid,
                        blockId,
                        JSONObject()
                            .put("columns", size.cols)
                            .put("rows", size.rows)
                            .put("cell_width_px", size.cellWidthPx)
                            .put("cell_height_px", size.cellHeightPx),
                    ),
                )
            },
        )
    }

    /**
     * A one-time ticket for a new stream on this pane, once the connection has attached: asked for
     * before that, Rex refuses it, and the stream then waits out its backoff while the pane stays
     * empty - the wait a pane used to sit through after the app came back.
     */
    private suspend fun ticket(sid: String, blockId: String): String {
        attached.first { it }
        val payload = rpc(
            "data.connect",
            blockPayload(sid, blockId)
                .put("data_ref_id", "terminal")
                .put("subprotocol", TerminalStream.PROTOCOL),
        )
        return payload.getString("ticket")
    }

    /**
     * Shows the pane as this phone's, or takes it.
     *
     * A pane this phone is already showing keeps its holder when only the connection comes back:
     * a desktop that took it meanwhile keeps it, and the phone shows the desktop's screen until
     * Take over is tapped. Choosing the pane is what takes it from another client.
     */
    private suspend fun ensureOwned(sid: String, block: String) {
        val pane = sid to block
        val yieldClient = ownership.withLock {
            val client = liveClient()
            if (state.value.activeSessionId != sid) throw NotReadyException("Terminal session changed")
            val me = client.welcome?.clientId ?: throw NotReadyException("Not connected yet")
            val decision = paneOwners.onShown(
                me, block, released = block in releasedBlocks, takeFromOthers = shownPane != pane,
            )
            val result = when (decision) {
                OwnershipDecision.Owned -> {
                    adoptOwned(client, sid, block)
                    markOwned()
                    sizeSync.invalidate()
                    null
                }
                OwnershipDecision.Claim -> {
                    takePaneLocked(sid, block)
                    null
                }
                OwnershipDecision.Yield -> client
                // Released, or a claim for this pane is already on the wire: its answer decides.
                OwnershipDecision.Idle -> null
            }
            // A showing is established only once this attempt got an answer, so a failed one is
            // retried as a showing and a reconnect finds the pane already established.
            shownPane = pane
            result
        }
        if (yieldClient != null) yieldPane(sid, block, yieldClient)
    }

    /**
     * Caller holds ownership. Rex already names this phone the pane's owner - a claim made for it,
     * or one that outlived the connection - so it is tracked as one of this phone's claims. Any
     * other claim is released first, as a take would do.
     */
    private suspend fun adoptOwned(client: RexClient, sid: String, block: String) {
        val current = trackedClaim.get()
        if (current?.matches(sid, block) == true) {
            if (!current.confirmed) {
                trackedClaim.set(TrackedClaim(sid, block, confirmed = true))
            }
            return
        }
        releaseAllClaims(client, keepSession = sid)
        requireCurrent(client)
        trackedClaim.set(TrackedClaim(sid, block, confirmed = true))
    }

    /** Takes the pane, after which Rex applies this phone's size to it instead of the old owner's. */
    private suspend fun takePane(sid: String, block: String) {
        ownership.withLock { takePaneLocked(sid, block) }
    }

    /** Caller holds [ownership]. */
    private suspend fun takePaneLocked(sid: String, block: String) {
        var settled = false
        try {
            if (block in releasedBlocks) {
                // A release or a yield got in first: nothing was asked of Rex, so nothing is pending.
                paneOwners.claimSettled(block, null)
                settled = true
                markReleased()
                return
            }
            val client = liveClient()
            if (state.value.activeSessionId != sid) throw NotReadyException("Terminal session changed")
            val next = TrackedClaim(sid, block)
            if (trackedClaim.get()?.matches(sid, block) != true) {
                releaseAllClaims(client, keepSession = sid)
            }
            requireCurrent(client)
            if (state.value.phase != Phase.Live || state.value.activeSessionId != sid) {
                throw NotReadyException("Retired terminal target")
            }
            // Record the claim before dispatch. A timeout or cancellation cannot prove that Rex did
            // not process own_block; retirement must still attempt to disown this exact pane.
            trackedClaim.set(next)
            // Take over or claimPane enters here without a showing to open the claim; doing it again is a no-op.
            paneOwners.openClaim(block)
            val reply = mutationCall(client, "session.own_block", blockIdsPayload(sid, block).put("mode", "take"))
            val me = client.welcome?.clientId
            val owner = reply.payload.optJSONArray("blocks")?.let { blocks ->
                (0 until blocks.length())
                    .mapNotNull { blocks.optJSONObject(it) }
                    .firstOrNull { it.optNullableString("block_id") == block }
                    ?.optNullableString("owner")
            }
            // Rex names the owner after the take, so its answer says whether the pane was this
            // phone's. A server that leaves the list out is taken at its word, as it was before.
            // A change that named another client after this claim took effect outranks the answer.
            val settledOwner = paneOwners.claimSettled(block, owner ?: me)
            settled = true
            if (block in releasedBlocks) {
                releaseTrackedClaim(client)
                markReleased()
                return
            }
            if (me != null && settledOwner != me) {
                trace("pane $block: take did not win; ${settledOwner ?: "no owner"} has it")
                if (settledOwner != null) releasedBlocks.add(block)
                markReleased()
                releaseTrackedClaim(client)
                return
            }
            sizeSync.invalidate()
            trackedClaim.set(TrackedClaim(sid, block, confirmed = true))
            markOwned()
        } finally {
            if (!settled) paneOwners.abandonClaim(block)
        }
    }

    /**
     * Hands the shown pane back to the desktop, and stops taking it back: the desktop then gives it
     * its own size and keyboard. The stream stays open, so the phone keeps showing the pane. The
     * release outlives this screen; it belongs to the pane until Take over.
     */
    suspend fun releasePane() {
        val (sid, block) = requireBlock()
        trace("pane $block: release asked")
        // Marked before the lock, so an own_block already in flight sees it and gives the pane back.
        releasedBlocks.add(block)
        markReleased()
        ownership.withLock {
            if (possibleScriptClaims || possibleImplicitClaims.isNotEmpty()) {
                releaseAllClaims(clientRef.get(), keepSession = sid)
            } else if (trackedClaim.get()?.matches(sid, block) == true) {
                releaseTrackedClaim(clientRef.get())
            } else {
                // No tracked claim on this pane; explicitly leaving its line is still safe.
                rpc("session.disown_block", blockIdsPayload(sid, block))
            }
            sizeSync.invalidate()
            markReleased()
        }
    }

    /** Takes a released pane back, and starts keeping it at this phone's size again. */
    suspend fun takeOver() {
        val (sid, block) = requireBlock()
        trace("pane $block: take over asked")
        releasedBlocks.remove(block)
        takePane(sid, block)
    }

    private fun markOwned() {
        trace("pane: owned")
        _state.update { it.copy(owning = true, released = false) }
    }

    private fun markReleased() {
        if (!_state.value.released) trace("pane: released")
        _state.update { it.copy(owning = false, released = true) }
    }

    /**
     * Rex reported that a block's owner changed. The event names the new owner, the one before and
     * why, and it arrives for every change, so it is the authority here rather than a poll or a
     * view fetched in its wake. The shown pane is handed back when another client has it, shown as
     * owned when this phone does, and nothing is done to a block the person is not looking at.
     */
    private suspend fun onBlockOwnerChanged(client: RexClient, connScope: CoroutineScope, sid: String, payload: JSONObject) {
        val change = parseOwnerChange(payload) ?: return
        if (clientRef.get() !== client) return
        val me = client.welcome?.clientId ?: return
        applyOwnerToView(sid, change.blockId, change.owner)
        val st = _state.value
        val pane = sid to change.blockId
        val shown = pane in watchedPanes && st.activeSessionId == sid &&
            st.view?.focusedBlock()?.id == change.blockId
        val decision = paneOwners.onOwnerChanged(
            me, change.blockId, shown, released = change.blockId in releasedBlocks, change = change,
        )
        if (!shown) return
        when (decision) {
            OwnershipDecision.Owned -> {
                ownership.withLock {
                    if (clientRef.get() !== client || paneOwners.ownerOf(change.blockId) != me) return@withLock
                    try {
                        adoptOwned(client, sid, change.blockId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace("pane ${change.blockId}: adopt failed: ${e.message}")
                        return@withLock
                    }
                    if (clientRef.get() !== client || paneOwners.ownerOf(change.blockId) != me) return@withLock
                    releasedBlocks.remove(change.blockId)
                    trace("pane ${change.blockId}: owned")
                    markOwned()
                    // Rex applies this phone's size again now that the pane is its own.
                    sizeSync.invalidate()
                }
            }
            OwnershipDecision.Yield -> {
                trace("pane ${change.blockId}: ${change.owner} has it (${change.reason}); handing it back")
                yieldPane(sid, change.blockId, client, connScope)
            }
            // The pane became free - another client let it go, or this one lost its claim.
            OwnershipDecision.Claim -> claimPane(sid, change.blockId, client, connScope)
            OwnershipDecision.Idle -> {
                // Nobody owns the pane this phone was holding: it lost the claim without a
                // release, so it must stop showing the pane as its own. Re-check under the
                // ownership lock so a stale owner=null event cannot wipe out an in-flight claim
                // that just succeeded.
                if (change.owner == null && _state.value.owning) {
                    ownership.withLock {
                        if (clientRef.get() !== client) return@withLock
                        val claim = trackedClaim.get()
                        val ownsThisPane = claim == null || claim.matches(sid, change.blockId)
                        if (paneOwners.ownerOf(change.blockId) != me && _state.value.owning && ownsThisPane) {
                            clearTrackedClaim()
                            trace("pane ${change.blockId}: no owner (${change.reason}); not this phone's")
                            markReleased()
                        }
                    }
                }
            }
        }
    }

    /** Claims the shown pane this phone decided to take; [takePaneLocked] opens the claim under [ownership]. */
    private fun claimPane(sid: String, block: String, client: RexClient, scope: CoroutineScope) {
        scope.launch {
            try {
                ownership.withLock {
                    if (clientRef.get() !== client) return@launch
                    val st = _state.value
                    if ((sid to block) !in watchedPanes || st.activeSessionId != sid ||
                        st.view?.focusedBlock()?.id != block) {
                        return@launch
                    }
                    val me = client.welcome?.clientId
                    if (me != null && trackedClaim.get()?.matches(sid, block) == true && paneOwners.ownerOf(block) == me) {
                        return@launch
                    }
                    takePaneLocked(sid, block)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("pane $block: claim failed: ${e.message}")
                // Nothing was won, so the screen must not keep showing the pane as this phone's.
                ownership.withLock {
                    if (clientRef.get() !== client) return@withLock
                    val st = _state.value
                    if (st.owning && st.activeSessionId == sid && st.view?.focusedBlock()?.id == block) {
                        markReleased()
                    }
                }
            }
        }
    }

    /**
     * Hands a pane another client took back to it, as the desktop does when the phone takes one of
     * its panes. The claim is disowned too: losing ownership does not remove a queued claim on Rex,
     * and one left there would take the pane back as soon as the other client looked away.
     */
    private fun yieldPane(sid: String, block: String, client: RexClient, scope: CoroutineScope? = sessionScope) {
        if (clientRef.get() !== client) return
        // Marked before the lock, so an own_block already in flight sees it and gives the pane back.
        releasedBlocks.add(block)
        if (_state.value.activeSessionId == sid && _state.value.view?.focusedBlock()?.id == block) {
            markReleased()
        }
        val targetScope = scope ?: return
        targetScope.launch {
            ownership.withLock {
                if (clientRef.get() !== client) return@withLock
                // A take over that landed after this yield was queued wins: its pane is not ours
                // to disown any more.
                if (block in releasedBlocks && trackedClaim.get()?.matches(sid, block) == true) {
                    releaseTrackedClaim(client)
                }
            }
            sizeSync.invalidate()
        }
    }

    /** Keeps the cached view's owner truthful without a round trip that could name the old one. */
    private fun applyOwnerToView(sid: String, block: String, owner: String?) {
        _state.update { st ->
            val view = st.views[sid] ?: return@update st
            if (view.allBlocks().none { it.id == block }) return@update st
            val updated = view.withOwner(block, owner)
            st.copy(
                views = st.views + (sid to updated),
                view = if (st.view?.sessionId == sid) updated else st.view,
            )
        }
    }

    /**
     * Reads each pane's status and directory once, the first time it is in a known view; after that
     * Rex's events keep them current. Over a slow tailnet every call is a round trip, so polling
     * them used to fill the one control connection and push the user's own calls back by seconds.
     */
    private suspend fun statusLoop() {
        while (true) {
            if (!active.value && !watching.value) {
                combine(active, watching) { visible, watched -> visible || watched }.first { it }
            }
            statusWake.tryReceive()
            // Retry missing views as well as missing status reads. An initial view failure
            // must not leave a host's session absent until the next reconnect.
            val missing = _state.value.let { st -> st.sessions.map { it.id }.filter { it !in st.views } }
            if (missing.isNotEmpty()) loadSessionViews(missing)
            val state = _state.value
            val shown = state.view?.sessionId
            // The shown session first: those are the panes a person is about to look at.
            val order = state.views.entries.sortedBy { if (it.key == shown) 0 else 1 }
            val toRead = ArrayList<Pair<String, String>>()
            var read = false
            for ((sid, view) in order) {
                for (block in view.allBlocks()) {
                    if (block.id in statusRead) continue
                    if (block.creator != null && block.creator != "com.superlogical.terminal") {
                        synchronized(statusLock) { statusRead += block.id }
                        read = true
                        continue
                    }
                    toRead.add(sid to block.id)
                }
            }
            if (toRead.isNotEmpty()) {
                val limiter = Semaphore(STATUS_FETCH_CONCURRENCY)
                val anyRead = AtomicBoolean(read)
                coroutineScope {
                    for ((sid, bid) in toRead) {
                        launch {
                            limiter.withPermit {
                                if (readStatus(sid, bid)) anyRead.set(true)
                            }
                        }
                    }
                }
                read = anyRead.get()
            }
            if (read) publishStatus()
            // Only wait on the idle retry timer if some view or status read is still missing;
            // once everything is loaded, suspend until a new view or pane signals statusWake.
            val hasPending = _state.value.let { st ->
                st.sessions.any { it.id !in st.views } ||
                    st.views.values.any { v -> v.allBlocks().any { it.id !in statusRead } }
            }
            if (hasPending) {
                withTimeoutOrNull(STATUS_IDLE_MS.milliseconds) { statusWake.receive() }
            } else {
                statusWake.receive()
            }
        }
    }

    /**
     * One pane's first read: what its program reports, where its shell is, what runs in front and
     * what title it set. The four are asked together; after this, events keep each of them current.
     */
    private suspend fun readStatus(sid: String, block: String): Boolean {
        val reported = StatusReadUpdates()
        synchronized(statusLock) { reportedDuringRead[block] = reported }
        fun args() = blockPayload(sid, block, JSONObject())
        suspend fun optionalRpc(method: String): JSONObject? = try {
            rpc(method, args())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        try {
            return coroutineScope {
                val status = async { rpc("com.superlogical.terminal.program_status", args()) }
                val pwd = async { rpc("com.superlogical.terminal.pwd", args()) }
                val process = async { optionalRpc("com.superlogical.terminal.process") }
                val title = async { optionalRpc("com.superlogical.terminal.title") }
                val records = parseProgramRecords(status.await()).associateBy { it.id }
                val dir = reportedPwd(pwd.await())
                val foreground = process.await()
                val titleReply = title.await()
                // An event that landed while this was in flight is newer than the answer; it wins.
                synchronized(statusLock) {
                    // A read started before a pane was removed must not repopulate its cache.
                    if (reportedDuringRead[block] !== reported ||
                        _state.value.views[sid]?.allBlocks()?.none { it.id == block } != false) {
                        return@coroutineScope false
                    }
                    // The event describes one record, not the entire pane snapshot. Preserve
                    // untouched records from the read, and the event's replacement or deletion
                    // for each ID changed while that read was pending.
                    val entry = paneStatus.getOrPut(block) { PaneStatusEntry() }
                    val eventRecords = entry.records
                    entry.records = records.toMutableMap().apply {
                        for (id in reported.programRecordIds) {
                            val eventRecord = eventRecords[id]
                            if (eventRecord == null) remove(id) else put(id, eventRecord)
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
                    }
                    if (titleReply != null && "title_changed" !in reported.events) {
                        entry.title = programTitle(titleReply)
                    }
                    statusRead += block
                    true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RexCallException) {
            trace("status read failed for $block: ${e.code} ${e.message}")
            if (e.code == "unsupported" || e.code == "method_not_found" || e.isNotFound()) {
                return synchronized(statusLock) {
                    if (reportedDuringRead[block] === reported) {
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

    /**
     * One call on the control connection. Calls are not queued behind each other: Rex runs them
     * side by side and matches each answer to its request, so over a tailnet with a second of round
     * trip, a pane opening no longer waits for whatever else the app was asking. A caller that
     * depends on an earlier answer awaits it, as every sequence here does; only typed input has an
     * order Rex must keep, and it has its own queue.
     */
    private fun liveClient(): RexClient =
        clientRef.get()?.takeIf { attached.value && state.value.phase == Phase.Live }
            ?: throw NotReadyException("Not connected yet")

    private fun requireCurrent(client: RexClient) {
        if (clientRef.get() !== client || !attached.value ||
            synchronized(resumeLock) { abandonedClient === client }) {
            throw ConnectionDroppedException("Obsolete control connection", null)
        }
    }

    // A transport timeout or cancellation does not prove the server did not execute a mutation.
    // Retire the old client rather than resume its potentially unacknowledged effects.
    private suspend fun mutationCall(client: RexClient, method: String, payload: JSONObject?): ControlReply {
        requireCurrent(client)
        try {
            val reply = client.callWithSequence(method, payload)
            requireCurrent(client)
            return reply
        } catch (e: RexCallException) {
            // A server-side script can fail after partially executing its actions.
            // Treat its timeout/error as uncertain, just like a lost reply.
            if (method == "client.key" || e.code == "timeout" || e.code == "internal") {
                abandonControl(client)
            }
            throw e
        } catch (e: Exception) {
            abandonControl(client)
            throw e
        }
    }

    private suspend fun rpc(method: String, payload: JSONObject?): JSONObject {
        val client = liveClient()
        val sent = System.nanoTime()
        try {
            val result = when (method) {
                "session.new_window", "session.new_split" -> ownership.withLock {
                    requireCurrent(client)
                    val sid = payload?.optNullableString("session_id")
                        ?: throw NotReadyException("Missing session for layout mutation")
                    possibleImplicitClaims += sid
                    mutationCall(client, method, payload).payload
                }
                else -> client.call(method, payload)
            }
            requireCurrent(client)
            return result
        } finally {
            trace("rpc $method took ${(System.nanoTime() - sent) / 1_000_000}ms")
        }
    }

    private fun requireSession(): String =
        _state.value.activeSessionId ?: throw NotReadyException("No open session")

    private fun requireBlock(): Pair<String, String> {
        val st = state.value
        val sid = st.activeSessionId ?: throw NotReadyException("No open session")
        val block = st.view?.takeIf { it.sessionId == sid }?.focusedBlock()?.id
            ?: throw NotReadyException("No terminal in this window")
        return sid to block
    }

    private fun mergeSession(list: List<ListedSession>, item: ListedSession): List<ListedSession> {
        val idx = list.indexOfFirst { it.id == item.id }
        if (idx < 0) return list + item
        return list.map { if (it.id == item.id) item else it }
    }
}

/** First wait before a connection attempt is retried, and the wait after a connection that was up. */
private const val MIN_BACKOFF_MS = 400L

private const val MAX_BACKOFF_MS = 8_000L

/** Longest wait between the status reader's sweeps; a new pane in a view ends it sooner. */
private const val STATUS_IDLE_MS = 30_000L
private const val VIEW_FETCH_CONCURRENCY = 4
private const val STATUS_FETCH_CONCURRENCY = 4

/** Wait before the screen tries its pane again, after the connection or the stream let go. */
private const val PANE_RETRY_MAX_MS = 5_000L

/**
 * How long a call may take when the app comes back before its connection counts as dead. A tailnet
 * relay abroad answers in well under a second, so this leaves room for a slow path but not for the
 * half-minute a dead socket takes to be noticed otherwise.
 */
private const val LIVENESS_MS = 4_000L

/** Maximum UTF-8 bytes of typed input held while waiting for a resumable control reconnect. */
private const val MAX_RECONNECT_BUFFER_BYTES = 4_096

/** How long a `client.action` may wait while a user answers a `rex.ui` prompt (default 300s + action limit). */
private const val SERVER_ACTION_TIMEOUT_MS = 360_000L

/** Grace window after a server action finishes to follow a detached pane split (such as `leaf rex place`). */
private const val ACTION_FOCUS_WINDOW_NS = 3_000_000_000L

private fun <K, V> Map<K, V>.withOrWithout(key: K, value: V?): Map<K, V> =
    if (value == null) {
        if (key in this) this - key else this
    } else {
        if (this[key] == value) this else this + (key to value)
    }

private fun String.firstCodePoint(): Int =
    if (isEmpty()) 0 else codePointAt(0)
