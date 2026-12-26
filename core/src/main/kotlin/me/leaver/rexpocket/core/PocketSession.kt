package me.leaver.rexpocket.core

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

enum class Phase { Idle, Connecting, Live, Reconnecting, Failed }

internal data class TermSize(val cols: Int, val rows: Int, val cellWidthPx: Int, val cellHeightPx: Int)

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
    val sessions: List<ListedSession> = emptyList(),
    val activeSessionId: String? = null,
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
    /** Pane status RPCs that completed for this control connection, including empty status. */
    val statusKnown: Set<String> = emptySet(),
    /** Palette-visible actions exposed by the server (`client.keymap`), such as Lua plugins like Leaf. */
    val serverActions: List<ServerAction> = emptyList(),
    /** Open `rex.ui` prompts waiting for an answer from this or another connected Rex app. */
    val pendingPrompts: List<ServerPrompt> = emptyList(),
) {
    val view: SessionView? get() = activeSessionId?.let { views[it] }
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
    /** Diagnostics for the terminal stream and the calls a pane waits on; silent by default. */
    private val trace: (String) -> Unit = {},
    /** Every Rex connection of this host: direct, through the tailnet, or through SSH. */
    private val httpFactory: () -> OkHttpClient = { RexClient.defaultHttp() },
    /** Optional shared cap on simultaneous control handshakes across monitored hosts. */
    private val dialLimiter: Semaphore? = null,
    /** Optional hook to tear down a stale underlying transport (such as an SSH session) on roam. */
    private val onTransportReset: () -> Unit = {},
    /** Optional hook invoked when a connection attempt fails before reaching [Phase.Live]. */
    private val onDialFailed: () -> Unit = onTransportReset,
    private val clientFactory: () -> RexClient = { RexClient(httpFactory()) },
) {
    private val _state = MutableStateFlow(PocketState(sessions = cachedSessions))
    val state: StateFlow<PocketState> = _state

    private val clientRef = AtomicReference<RexClient?>(null)
    internal val currentClientId: String? get() = clientRef.get()?.welcome?.clientId
    private val sizeSync = PaneSizeSync()
    /** Who owns each pane, as Rex's `block_owner_changed` events report it. */
    private val paneOwners = BlockOwnership()
    /**
     * Identity-typed ownership grant: each confirmed instance represents one ownership span so
     * [sizeLoop] resyncs on every new grant without re-sending on duplicate notifications.
     */
    private class TrackedClaim(
        val client: RexClient,
        val sessionId: String,
        val blockId: String,
        val confirmed: Boolean = false,
    ) {
        fun matches(sessionId: String, blockId: String): Boolean =
            this.sessionId == sessionId && this.blockId == blockId

        fun confirm(): TrackedClaim = TrackedClaim(client, sessionId, blockId, confirmed = true)
    }

    /** The pane this phone holds (or has an in-flight claim on). Updated only under [ownership]. */
    private val trackedClaim = MutableStateFlow<TrackedClaim?>(null)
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

    // Serialize structural snapshots and event application on this host only. Other hosts have
    // independent locks. A delayed attach/view cannot resurrect a session removed by an event.
    private val structure = Mutex()
    private val attachSequences = mutableMapOf<String, Long>()
    private val viewsRefreshed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var listSequence: Long? = null

    private fun covered(sid: String, seq: Long?, membership: Boolean = false): Boolean =
        seq != null && (
            (attachSequences[sid]?.let { seq <= it } == true) ||
                (membership && listSequence?.let { seq <= it } == true)
            )

    private fun rememberAttachSequence(sid: String, seq: Long?) {
        if (seq != null) attachSequences[sid] = maxOf(attachSequences[sid] ?: Long.MIN_VALUE, seq)
    }

    private val statusTracker = PaneStatusTracker(
        state = _state,
        trace = trace,
        onBlockForgotten = { block ->
            releasedBlocks -= block
            paneOwners.forget(block)
        },
        blockPayload = ::blockPayload,
        rpc = ::rpc,
        loadSessionViews = ::loadSessionViews,
        isViewRefreshed = { it in viewsRefreshed },
    )

    private val serverActions = ServerActionCoordinator(
        state = _state,
        trace = trace,
        liveClient = ::liveClient,
        isLiveClient = { liveClientFlow.value === it },
        requireCurrent = ::requireCurrent,
    )

    /**
     * The pane the phone shows in each session. Rex has one active tab and pane per session for all
     * its clients, so following Rex's choice made the phone jump wherever the desktop went, and the
     * desktop jump wherever the phone went - each then took the pane the other was on. The phone's
     * place is its own; Rex's focus is left to the desktop.
     */
    private val places = ConcurrentHashMap<String, String>()
    /** Per-tab remembered pane per session (`sessionId -> (windowId -> blockId)`). */
    private val windowPlaces = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private class ActiveRunner(val scope: CoroutineScope, val job: Job)

    @Volatile private var preferred: String? = null
    // Serializes connection runners across restarts so an old runner's finally finishes before a new one starts.
    private val runnerLock = Mutex()
    private var reconnectToken: String? = null
    @Volatile private var activeRunner: ActiveRunner? = null
    @Volatile private var dialStartedAtNanos: Long = 0L

    /** The pane streams being watched now, so coming back can hurry the ones that are redialing. */
    private val streams: MutableSet<TerminalStream> = ConcurrentHashMap.newKeySet()

    /**
     * The bootstrapped live control connection, or null while connecting/disconnected. Holding the
     * client instance (rather than a Boolean) ensures fast disconnect+reconnect transitions are
     * never conflated by [MutableStateFlow] collectors.
     */
    private val liveClientFlow = MutableStateFlow<RexClient?>(null)

    /**
     * Every keystroke, paste and typed text, in the order it was typed. Rex runs `client.key` and
     * `block.event` in order but `terminal.write` whenever it arrives, so two writes sent without
     * waiting can swap places. One sender drains this queue and waits for each reply, which keeps
     * the order, and nothing else waits on it, so input never queues behind another call.
     */
    internal val inputQueue = TerminalInputQueue()

    /** EWMA smoothed control-plane RTT in milliseconds; 0 until the first reply arrives. */
    val smoothedRttMs: Long get() = clientRef.get()?.smoothedRttMs ?: 0L

    /** Monotonic token for wake requests so a wake that unpaused a dial cannot also skip its first backoff. */
    private val wakeGen = java.util.concurrent.atomic.AtomicLong()
    /** Wakes the wait between connection attempts once a newer wake generation arrives. */
    private val retryWakeGen = MutableStateFlow(0L)
    private val noticeIds = java.util.concurrent.atomic.AtomicLong()

    private fun wakeRetry(gen: Long = wakeGen.incrementAndGet()) {
        retryWakeGen.update { maxOf(it, gen) }
    }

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
        val gen = if (available && !was) wakeGen.incrementAndGet() else 0L
        online.value = available
        if (gen != 0L && _state.value.phase != Phase.Live) wakeRetry(gen)
    }

    fun start(scope: CoroutineScope, preferredSessionId: String? = null): Job {
        activeRunner?.let { prev ->
            prev.job.cancel()
            prev.scope.cancel()
        }
        preferred = preferredSessionId
        val sessionJob = SupervisorJob(scope.coroutineContext[Job])
        // Run control-plane event decoding and state reconciliation off the UI thread.
        val workScope = CoroutineScope(scope.coroutineContext + Dispatchers.Default + sessionJob)
        val job = workScope.launch {
            try {
                runnerLock.withLock {
                    var backoff = MIN_BACKOFF_MS
                    while (isActive) {
                        // Pause reconnects while offline, or while backgrounded with Background Alerts off.
                        if (!online.value || (!active.value && !watching.value)) {
                            combine(online, active, watching) { net, visible, watched ->
                                net && (visible || watched)
                            }.first { it }
                            backoff = MIN_BACKOFF_MS
                            continue
                        }
                        // Capture wake generation after resuming from any pause and before dialing:
                        // any wake emitted to unpause this attempt has gen <= attemptWakeGen and
                        // will not skip the first failure's backoff.
                        val attemptWakeGen = wakeGen.get()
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
                                _state.update { it.copy(phase = Phase.Failed) }
                                break
                            }
                            // Drop stale transport sessions before retrying; pre-live dial timeouts
                            // run onDialFailed so slow background tunnel bootstraps are not aborted.
                            if (wasLive) onTransportReset() else onDialFailed()
                            if (!online.value || (!active.value && !watching.value)) continue
                            val maxBackoff = if (active.value) MAX_BACKOFF_MS else MAX_BACKGROUND_BACKOFF_MS
                            val waitMs = backoff.coerceAtMost(maxBackoff)
                            val jitter = if (dialLimiter == null) 0L
                                else kotlin.random.Random.nextLong(0, maxOf(1L, waitMs / 4))
                            val woken = withTimeoutOrNull((waitMs + jitter).milliseconds) {
                                retryWakeGen.first { it > attemptWakeGen }
                            } != null
                            backoff = if (woken) MIN_BACKOFF_MS else (waitMs * 2).coerceAtMost(maxBackoff)
                        }
                    }
                }
            } finally {
                sessionJob.cancel()
            }
        }
        activeRunner = ActiveRunner(workScope, job)
        return job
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
        val gen = if (visible && !wasVisible) wakeGen.incrementAndGet() else 0L
        active.value = visible
        if (!visible || wasVisible) return
        // A pane stream that is redialing may be stuck on a dial made while the network was cut.
        streams.forEach { it.retryNow() }
        if (_state.value.phase != Phase.Live) {
            // A dial started while the app was away may be stuck on a dead network; abort it to
            // start fresh. Keep a dial that only just started (such as right after the OS unfroze
            // the process on return), so coming back does not cancel a handshake that is succeeding.
            if (_state.value.phase == Phase.Connecting || _state.value.phase == Phase.Reconnecting) {
                val started = dialStartedAtNanos
                if (started != 0L && System.nanoTime() - started >= FRESH_DIAL_GRACE_NS) {
                    onTransportReset()
                    clientRef.get()?.abortAsync()
                }
            }
            wakeRetry(gen)
            return
        }
        val client = clientRef.get() ?: return
        val scope = activeRunner?.scope ?: return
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

    /** Skips the rest of the wait before the next connection attempt. Nothing to skip while live or offline. */
    fun retryNow() {
        if (!online.value) return
        var retried = false
        _state.update {
            val retryable = it.phase == Phase.Connecting || it.phase == Phase.Reconnecting
            retried = retryable
            if (retryable) it.copy(problem = null) else it
        }
        if (retried) wakeRetry()
    }

    /**
     * Drops the connection and makes a new one at once: the network it ran on went away, and a
     * socket on a vanished network can take a minute of pings to notice. Rex resumes it.
     */
    fun reconnectNow() {
        onTransportReset()
        val stale = clientRef.get()
        if (stale != null) {
            liveClientFlow.compareAndSet(stale, null)
            stale.abortAsync()
        }
        // The pane streams ran on the same network, so they are as dead as the control connection.
        streams.forEach { it.reconnectNow() }
        wakeRetry()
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
        val current = activeRunner
        activeRunner = null
        releasedBlocks.clear()
        current?.scope?.cancel()
        current?.job?.cancel()
        // A caller may be about to close the transport or replace this host. An elapsed
        // cleanup budget is not proof the old runner has stopped. Abort its control socket
        // to wake pending RPCs, then join the runner before allowing transport disposal.
        val job = current?.job
        if (job != null && withTimeoutOrNull(4_000.milliseconds) { job.join(); true } != true) {
            clientRef.get()?.abortAsync()
            job.join()
        }
        liveClientFlow.value = null
        clientRef.getAndSet(null)?.close()
        _state.update { it.copy(phase = Phase.Idle, resumed = false) }
    }

    /**
     * Called after the terminal collector stops, without closing the control socket.
     * Unlike Release, navigating away does not mark a pane as explicitly released.
     */
    suspend fun deactivateTerminal() {
        ownership.withLock {
            releaseTrackedClaim(clientRef.get())
            shownPane = null
            _state.update { it.copy(owning = false) }
        }
    }

    private fun sessionPayload(sid: String): JSONObject = JSONObject().put("session_id", sid)

    private fun blockPayload(sid: String, blockId: String, args: JSONObject? = null): JSONObject =
        sessionPayload(sid).put("block_id", blockId).apply { if (args != null) put("args", args) }

    private fun blockIdsPayload(sid: String, blockId: String): JSONObject =
        sessionPayload(sid).put("block_ids", JSONArray().put(blockId))

    private fun shellLayout(): JSONObject =
        JSONObject().put("block", JSONObject().put("flavor", "com.superlogical.terminal.shell"))

    private fun RexCallException.isNotFound(): Boolean = code == "not_found" || code == "session_not_found"

    private fun clearTrackedClaim() {
        trackedClaim.value = null
    }

    /** Called under [ownership]. Issues a single best-effort `session.disown_block` for [trackedClaim]. */
    private suspend fun releaseTrackedClaim(client: RexClient?) {
        val claim = trackedClaim.value ?: return
        if (client != null && claim.client !== client) return
        if (!trackedClaim.compareAndSet(claim, null)) return
        if (client == null) return
        try {
            client.call("session.disown_block", blockIdsPayload(claim.sessionId, claim.blockId), timeoutMs = 1_000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("pane ${claim.blockId}: disown failed (ignored): ${e.message}")
        }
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
            if (trackedClaim.value?.sessionId != sessionId) releaseTrackedClaim(client)
        }
        structure.withLock {
            requireCurrent(client)
            val reply = client.callWithSequence("session.attach", sessionPayload(sessionId))
            requireCurrent(client)
            val fromRex = parseView(reply.payload.getJSONObject("view"))
            if (fromRex.sessionId != sessionId) throw NotReadyException("Rex returned a different session")
            val previous = state.value.views[sessionId]
            val refreshed = sessionId in viewsRefreshed
            // Do not force an older attach view back over a newer accepted view.
            val older = reply.sequence?.let { seq -> attachSequences[sessionId]?.let { seq < it } } == true
            val view = if (refreshed && previous != null && (older || fromRex.revision < previous.revision)) previous else fromRex
            if (older && previous == null) throw NotReadyException("Session changed while attaching")
            val preferredPane =
                windowId?.let { windowPlaces[sessionId]?.get(it) } ?: rememberedBlock ?: places[sessionId]
            val pane = view.paneToShow(preferredPane, windowId)
            if (pane != null) {
                places[sessionId] = pane.id
                rememberWindowPlace(sessionId, view, pane.id)
            }
            val placed = view.placedAt(places[sessionId], prunedWindowPlaces(view))
            val removed = previous?.blockIds().orEmpty()
            rememberAttachSequence(sessionId, reply.sequence)
            viewsRefreshed += sessionId
            paneOwners.noteOwners(view.blockOwners())
            preferred = sessionId
            _state.update {
                it.copy(
                    owning = isOwningPane(sessionId, placed.focusedBlock()?.id),
                    activeSessionId = sessionId,
                    views = it.views + (sessionId to placed),
                    sessions = mergeSession(it.sessions, ListedSession(sessionId, placed.label)),
                )
            }
            statusTracker.forgetRemovedBlocks(removed)
            statusTracker.wake()
        }
    }

    suspend fun createShell() {
        val body = JSONObject().put("initial_windows", JSONArray().put(JSONObject().put("layout", shellLayout())))
        val client = liveClient()
        val id = structure.withLock {
            requireCurrent(client)
            val payload = client.call("session.create", body)
            requireCurrent(client)
            val created = payload.getString("session_id")
            _state.update { it.copy(sessions = mergeSession(it.sessions, ListedSession(created, created))) }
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
            val view = _state.value.views[sid] ?: return@withLock
            val blockId = resolve(sid, view) ?: return@withLock
            places[sid] = blockId
            rememberWindowPlace(sid, view, blockId)
            val tabPlaces = prunedWindowPlaces(view)
            val next = view.placedAt(blockId, tabPlaces)
            _state.update { st ->
                st.copy(
                    owning = isOwningPane(sid, blockId),
                    views = st.views + (next.sessionId to next),
                )
            }
        }
    }

    /**
     * Shows a pane, and so its tab, on the phone. Rex's focus is the desktop's and is not touched:
     * moving it made the desktop follow the phone onto the same pane, and the two then took that
     * pane from each other, resizing it every time.
     */
    suspend fun focusBlock(blockId: String) = focusLocalPane { _, view ->
        blockId.takeIf { view.containsBlock(blockId) }
    }

    /** Shows a tab on the phone, on the pane the phone last showed there or the tab's own focus. */
    suspend fun focusWindow(windowId: String) = focusLocalPane { sid, view ->
        val remembered = windowPlaces[sid]?.get(windowId) ?: places[sid]
        view.paneToShow(remembered, windowId)?.id
    }

    /** Closes a pane. Closing a session's last pane destroys the session. */
    suspend fun closeBlock(blockId: String) {
        val sid = requireSession()
        val blocks = _state.value.views[sid]?.allBlocks()
        if (blocks != null && blocks.size == 1 && blocks[0].id == blockId) {
            destroySession(sid)
            return
        }
        rpc("block.close", blockPayload(sid, blockId))
    }

    /** Closes a tab and every pane in it. Closing a session's last tab destroys the session. */
    suspend fun closeWindow(windowId: String, sessionId: String? = null) {
        val sid = sessionId ?: requireSession()
        val windows = _state.value.views[sid]?.windows
        if (windows != null && windows.size == 1 && windows[0].id == windowId) {
            destroySession(sid)
            return
        }
        rpc("session.close_window", sessionPayload(sid).put("window_id", windowId))
    }

    suspend fun destroySession(sessionId: String? = null) {
        val sid = sessionId ?: requireSession()
        val client = liveClient()
        val wasActive = structure.withLock {
            requireCurrent(client)
            client.call("session.destroy", sessionPayload(sid))
            requireCurrent(client)
            val active = _state.value.activeSessionId == sid
            dropSession(sid)
            active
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

    suspend fun renameWindow(label: String, windowId: String, sessionId: String? = null) {
        val sid = sessionId ?: requireSession()
        rpc("session.set_window_label", sessionPayload(sid).put("window_id", windowId).put("label", label))
    }

    suspend fun renameBlock(label: String, blockId: String) {
        val sid = requireSession()
        rpc("session.set_block_label", blockPayload(sid, blockId).put("label", label))
    }

    /** A view may flush its last bytes after the phone has already selected another pane. */
    fun writeBytesTo(sessionId: String, blockId: String, data: ByteArray) {
        if (data.isEmpty()) return
        inputQueue.enqueueWrite(liveClient(), sessionId, blockId, String(data, Charsets.UTF_8))
    }

    /**
     * Queries Rex's `com.superlogical.terminal.input_mode` to learn whether the PTY currently
     * echoes typed characters (false on password prompts such as sudo or ssh). Returns null when
     * unavailable (for example on Windows or while disconnected).
     */
    suspend fun terminalEchoEnabled(sessionId: String, blockId: String): Boolean? {
        val client = liveClientFlow.value ?: return null
        val reply = try {
            client.call(TERMINAL_INPUT_MODE, blockPayload(sessionId, blockId, JSONObject()), timeoutMs = LIVENESS_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return if (reply.has("echo") && !reply.isNull("echo")) reply.optBoolean("echo", true) else null
    }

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
        sessionId: String,
        blockId: String,
        onHalfClosed: (() -> Unit)? = null,
    ): Flow<UploadProgress> = channelFlow {
        val uploader = FileUpload(
            endpoint,
            httpFactory,
            clientFactory,
            trace,
        )
        uploader.upload(sessionId, blockId, file, name, onHalfClosed = onHalfClosed) { trySend(it) }
    }.conflate().flowOn(Dispatchers.IO)

    suspend fun paste(text: String) {
        if (text.isEmpty()) return
        val (sid, block) = requireBlock()
        inputQueue.enqueuePaste(liveClient(), sid, block, text).await()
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

    private suspend fun runConnection(onLive: () -> Unit) {
        val client = clientFactory()
        clientRef.set(client)
        val token = reconnectToken
        // The last failure stays on screen while the next attempt runs: a picker that only says
        // "connecting" while a tunnel is down gives no way to tell retrying from hanging.
        _state.update {
            val nextPhase = if (it.phase == Phase.Reconnecting) Phase.Reconnecting else Phase.Connecting
            it.copy(phase = nextPhase, endpointLabel = endpoint.label())
        }
        dialStartedAtNanos = System.nanoTime()
        try {
            val welcome = if (dialLimiter == null) client.connect(endpoint, token)
                else dialLimiter.withPermit { client.connect(endpoint, token) }
            if (client.isClosed()) {
                throw ConnectionDroppedException("Client retired during handshake", null)
            }
            reconnectToken = welcome.reconnectToken
            // The previous runner has stopped, but an old UI request may still be unwinding.
            // Reset structural ordering under the same lock used to commit snapshots.
            structure.withLock {
                attachSequences.clear()
                viewsRefreshed.clear()
                listSequence = null
            }
            // Snapshot views before resetting state so bootstrap can fall back to a sibling pane
            // in the same tab if the shown pane closed while the connection was down.
            val previousViews = _state.value.views
            // Events sent while the connection was down are lost, so every pane is read again.
            // Keep previously loaded views and statuses visible until bootstrap and view refreshes
            // replace them, so brief reconnects do not flash empty or cached UI.
            statusTracker.resetAndLock {
                // A new control connection is a new client to Rex: the old owners name the old one.
                paneOwners.reset()
                serverActions.reset()
                _state.update {
                    it.copy(
                        resumed = welcome.resumed,
                        statusKnown = emptySet(),
                        owning = false,
                        serverActions = emptyList(),
                        pendingPrompts = emptyList(),
                    )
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
                val snapshotSequence = structure.withLock { bootstrap(client, previousViews) }
                if (client.isClosed()) {
                    throw ConnectionDroppedException("Client retired during bootstrap", null)
                }
                liveClientFlow.value = client
                _state.update {
                    it.copy(
                        phase = Phase.Live,
                        problem = null,
                        notice = it.notice?.takeUnless { n ->
                            n.problem.trouble == Trouble.Dropped || n.problem.trouble == Trouble.NotReady
                        },
                    )
                }
                onLive()
                bootstrapped.complete(snapshotSequence)
                streams.forEach { it.retryNow() }
                // Framing a long transcript includes JSON escaping and UTF-8 sizing.
                launch(Dispatchers.Default) {
                    inputQueue.run(client = client, isLive = { liveClientFlow.value === it })
                }
                serverActions.scheduleKeymapRefresh(client, connScope, force = true)
                launch { statusTracker.runLoop(active, watching) }
                val cause = client.awaitClosed()
                throw ConnectionDroppedException(cause?.message ?: "Control connection dropped", cause)
            }
        } finally {
            liveClientFlow.compareAndSet(client, null)
            _state.update {
                val nextPhase = if (it.phase == Phase.Live) Phase.Reconnecting else it.phase
                it.copy(phase = nextPhase, owning = false, pendingPrompts = emptyList())
            }
            serverActions.clearAllPrompts()
            withContext(NonCancellable) {
                ownership.withLock { releaseTrackedClaim(client) }
            }
            client.close()
            clientRef.compareAndSet(client, null)
            // Input typed for this connection is not replayed on the next one: the pane may be gone.
            inputQueue.failPending(ConnectionDroppedException("Connection dropped before the input was sent", null))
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
        view?.let { paneOwners.seed(it.blockOwners()) }
        val validIds = sessions.mapTo(HashSet()) { it.id }
        val oldBlocks = previousViews.values.flatMap { it.blockIds() }
        val nextViews = previousViews.filterKeys { it in validIds }.let { kept ->
            if (view != null && view.sessionId.isNotEmpty()) kept + (view.sessionId to view) else kept
        }
        _state.update {
            it.copy(
                sessions = sessions,
                activeSessionId = active,
                views = nextViews,
            )
        }
        if (view != null && view.sessionId.isNotEmpty()) viewsRefreshed += view.sessionId
        statusTracker.forgetRemovedBlocks(oldBlocks)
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
                serverActions.scheduleKeymapRefresh(client, connScope, hash = hash)
            }
            "event_dropped" -> {
                requireCurrent(client)
                val droppedType = event.optJSONObject("payload")?.optNullableString("event_type")
                if (droppedType == "keymap_changed") {
                    serverActions.scheduleKeymapRefresh(client, connScope, force = true)
                }
            }
            "client_prompt_requested" -> {
                requireCurrent(client)
                val payload = event.optJSONObject("payload") ?: return
                serverActions.onPromptRequested(client, connScope, payload)
            }
            "client_prompt_ended" -> {
                requireCurrent(client)
                val callId = event.optJSONObject("payload")?.optNullableString("call_id") ?: return
                serverActions.removePrompt(callId)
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
    suspend fun runServerAction(action: ServerAction, args: Map<String, String> = emptyMap()) =
        serverActions.runServerAction(action, args)

    /**
     * Answers an open `client_prompt_requested` prompt with `client.reply`. A `not_found` reply
     * is ignored because another connected Rex app or a timeout may have closed the prompt first.
     */
    suspend fun replyPrompt(callId: String, reply: PromptReply) =
        serverActions.replyPrompt(callId, reply)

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
            if (state.value.sessions.any { it.id == sid }) statusTracker.onBlockEvent(payload)
            return
        }
        // Owner changes can arrive with a sequence covered by a concurrent session.attach watermark
        // while paneOwners still holds an older owner; apply them unconditionally in wire order.
        if (type == "block_owner_changed") {
            requireCurrent(client)
            if (state.value.sessions.any { it.id == sid }) onBlockOwnerChanged(client, connScope, sid, payload)
            return
        }
        val membership = type == "session_destroyed" || type == "session_label_changed"
        val shouldFetchView = structure.withLock {
            requireCurrent(client)
            if (covered(sid, seq, membership = membership)) return
            when (type) {
                "session_view_changed" -> {
                    val revision = payload.optLong("revision")
                    val known = if (sid in viewsRefreshed) _state.value.views[sid]?.revision ?: -1 else -1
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
                    if (clientRef.get() === client && trackedClaim.value?.matches(sid, closed) == true) clearTrackedClaim()
                }
                releasedBlocks -= closed
                paneOwners.forget(closed)
            }
        }
        if (shouldFetchView) fetchAndApplyView(client, sid)
    }

    private fun dropSession(id: String) {
        val removed = _state.value.views[id]?.blockIds().orEmpty()
        attachSequences.remove(id)
        viewsRefreshed -= id
        _state.update {
            val rest = it.sessions.filter { s -> s.id != id }
            val nextViews = it.views - id
            val wasActive = it.activeSessionId == id
            val nextActiveId = if (wasActive) rest.firstOrNull()?.id else it.activeSessionId
            it.copy(
                sessions = rest,
                views = nextViews,
                activeSessionId = nextActiveId,
                owning = if (wasActive) false else it.owning,
            )
        }
        trackedClaim.update { if (it?.sessionId == id) null else it }
        places.remove(id)
        windowPlaces.remove(id)
        serverActions.removeSession(id)
        statusTracker.forgetRemovedBlocks(removed)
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
                st.copy(sessions = sessions, views = views)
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
            if (view.sessionId != sid) return
            applyView(view)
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
        if (place != null && !fromRex.containsBlock(place)) {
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
        val refreshed = fromRex.sessionId in viewsRefreshed
        if (refreshed && previous != null && fromRex.revision < previous.revision) return
        if (state.value.sessions.none { it.id == fromRex.sessionId }) return
        // If a server action just spawned a new pane in this session (e.g. Leaf opening beside),
        // switch the phone's place to that new pane without disturbing normal desktop focus isolation.
        serverActions.consumeSpawnedFocus(fromRex)?.let { created -> places[fromRex.sessionId] = created }
        // If the pane the phone was on closed, stay in the same tab when sibling panes remain,
        // or move to an adjacent tab, instead of snapping back to the desktop's active tab.
        val view = placeView(fromRex, previous)
        // A view can lag behind an owner change the events already named; it only fills in gaps.
        paneOwners.noteOwners(view.blockOwners())
        val oldBlocks = previous?.blockIds().orEmpty()
        _state.update {
            val views = it.views + (view.sessionId to view)
            val active = it.activeSessionId == view.sessionId || it.activeSessionId == null
            val focusChanged = active && (
                it.view?.sessionId != view.sessionId ||
                    it.view?.focusedBlock()?.id != view.focusedBlock()?.id
                )
            it.copy(
                owning = if (focusChanged) isOwningPane(view.sessionId, view.focusedBlock()?.id) else it.owning,
                views = views,
                activeSessionId = it.activeSessionId ?: view.sessionId,
                sessions = mergeSession(it.sessions, ListedSession(view.sessionId, view.label)),
            )
        }
        viewsRefreshed += view.sessionId
        statusTracker.forgetRemovedBlocks(oldBlocks)
        statusTracker.wakeIfUnread(view)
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
                    it.view != null)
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
            if (!view.containsBlock(blockId)) return@flow
            val pane = sid to blockId
            watchedPanes += pane
            try {
                coroutineScope {
                    // The picture is what the person is waiting for, so its stream is asked for at
                    // once; taking the pane and sizing it run beside it rather than in front of it.
                    // All three wait for the connection to be attached, though: that is what a
                    // ticket and a pane call need, and a refusal here costs the stream its whole
                    // retry cycle - the wait a pane used to sit through after the app came back.
                    liveClientFlow.filterNotNull().first()
                    val ownerJob = launch {
                        // Taking and sizing the pane follow the control connection: a resume keeps
                        // this phone's claim, a fresh client starts without one, and the first
                        // snapshot of either names the owner - so both run again when it comes back.
                        // A pane is taken on sight, unless the user handed this one back: then it
                        // stays the desktop's until they ask for it again - every time it is shown.
                        liveClientFlow.collectLatest { client ->
                            if (client == null) return@collectLatest
                            coroutineScope {
                                // collectLatest cancels it with the span, so a reconnect replaces the
                                // loop instead of adding a second one that sizes the pane as well.
                                launch { sizeLoop(client, sid, blockId) }
                                var ownBackoff = MIN_BACKOFF_MS
                                while (isActive && liveClientFlow.value === client) {
                                    if (blockId in releasedBlocks) {
                                        val shown = _state.value.let {
                                            it.activeSessionId == sid && it.view?.focusedBlock()?.id == blockId
                                        }
                                        if (shown && _state.value.owning) markReleased(sid, blockId)
                                        break
                                    }
                                    try {
                                        ensureOwned(sid, blockId)
                                        break
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: NotReadyException) {
                                        trace("pane $blockId: ownership stopped (${e.message})")
                                        break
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
            } catch (e: ConnectionDroppedException) {
                trace("pane $blockId: ${e.message}")
            } catch (e: NotReadyException) {
                trace("pane $blockId: ${e.message}")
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

    /** Applies the phone's size to the pane for each confirmed ownership span while this phone owns it. */
    private suspend fun sizeLoop(client: RexClient, sid: String, blockId: String) {
        combine(_state, trackedClaim) { st, claim ->
            val active = blockId !in releasedBlocks &&
                st.owning &&
                st.activeSessionId == sid &&
                st.view?.focusedBlock()?.id == blockId
            claim?.takeIf { active && it.confirmed && it.client === client && it.matches(sid, blockId) }
        }
            .distinctUntilChanged()
            .collectLatest { claim ->
                if (claim == null) return@collectLatest
                sizeSync.sync { size ->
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
                }
            }
    }

    /**
     * A one-time ticket for a new stream on this pane, once the connection has attached: asked for
     * before that, Rex refuses it, and the stream then waits out its backoff while the pane stays
     * empty - the wait a pane used to sit through after the app came back.
     */
    private suspend fun ticket(sid: String, blockId: String): String {
        liveClientFlow.filterNotNull().first()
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
                    markOwned(sid, block)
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
        val current = trackedClaim.value
        if (current != null && current.client === client && current.matches(sid, block)) {
            if (!current.confirmed) {
                trackedClaim.compareAndSet(current, current.confirm())
            }
            return
        }
        releaseTrackedClaim(client)
        requireCurrent(client)
        if (_state.value.sessions.none { it.id == sid }) throw NotReadyException("Terminal session closed")
        val next = TrackedClaim(client, sid, block, confirmed = true)
        trackedClaim.value = next
        if (_state.value.sessions.none { it.id == sid }) {
            trackedClaim.compareAndSet(next, null)
            throw NotReadyException("Terminal session closed")
        }
    }

    private fun isOwningPane(sessionId: String?, blockId: String?): Boolean {
        val claim = trackedClaim.value
        return sessionId != null && blockId != null && blockId !in releasedBlocks &&
            claim != null && claim.confirmed && claim.matches(sessionId, blockId)
    }

    /** Caller holds [ownership]. */
    private suspend fun takePaneLocked(sid: String, block: String) {
        var settled = false
        try {
            if (block in releasedBlocks) {
                // A release or a yield got in first: finally abandons any pending claim.
                markReleased(sid, block)
                return
            }
            val client = liveClient()
            if (state.value.activeSessionId != sid) throw NotReadyException("Terminal session changed")
            val next = TrackedClaim(client, sid, block)
            if (trackedClaim.value?.let { it.client === client && it.matches(sid, block) } != true) {
                releaseTrackedClaim(client)
            }
            requireCurrent(client)
            if (state.value.phase != Phase.Live || state.value.activeSessionId != sid ||
                state.value.sessions.none { it.id == sid }) {
                throw NotReadyException("Retired terminal target")
            }
            // Record the claim before dispatch. A timeout or cancellation cannot prove that Rex did
            // not process own_block; retirement must still attempt to disown this exact pane.
            trackedClaim.value = next
            if (state.value.sessions.none { it.id == sid }) {
                trackedClaim.compareAndSet(next, null)
                throw NotReadyException("Terminal session closed")
            }
            // Take over or claimPane enters here without a showing to open the claim; doing it again is a no-op.
            paneOwners.openClaim(block)
            val reply = client.call("session.own_block", blockIdsPayload(sid, block).put("mode", "take"))
            requireCurrent(client)
            val me = client.welcome?.clientId
            val owner = reply.optJSONArray("blocks")?.let { blocks ->
                var found: String? = null
                for (i in 0 until blocks.length()) {
                    val item = blocks.optJSONObject(i) ?: continue
                    if (item.optNullableString("block_id") == block) {
                        found = item.optNullableString("owner")
                        break
                    }
                }
                found
            }
            // Rex names the owner after the take, so its answer says whether the pane was this
            // phone's. A server that leaves the list out is taken at its word, as it was before.
            // A change that named another client after this claim took effect outranks the answer.
            val settledOwner = paneOwners.claimSettled(block, owner ?: me)
            settled = true
            if (block in releasedBlocks) {
                releaseTrackedClaim(client)
                markReleased(sid, block)
                return
            }
            if (me != null && settledOwner != me) {
                trace("pane $block: take did not win; ${settledOwner ?: "no owner"} has it")
                if (settledOwner != null) releasedBlocks.add(block)
                markReleased(sid, block)
                releaseTrackedClaim(client)
                return
            }
            val confirmed = next.confirm()
            // If dropSession(sid) cleared `next` while own_block was in flight, never resurrect it.
            if (!trackedClaim.compareAndSet(next, confirmed)) {
                return
            }
            if (!isActivePane(_state.value, sid, block)) {
                if (_state.value.sessions.any { it.id == sid }) {
                    releaseTrackedClaim(client)
                } else {
                    trackedClaim.compareAndSet(confirmed, null)
                }
                return
            }
            markOwned(sid, block)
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
        markReleased(sid, block)
        ownership.withLock {
            // A takeOver() that landed before this lock wins: do not disown the pane we just retook.
            if (block !in releasedBlocks) return@withLock
            if (trackedClaim.value?.matches(sid, block) == true) {
                releaseTrackedClaim(clientRef.get())
            } else {
                // No tracked claim on this pane; explicitly leaving its line is still safe.
                val client = liveClient()
                client.call("session.disown_block", blockIdsPayload(sid, block), timeoutMs = 1_000)
                requireCurrent(client)
            }
            markReleased(sid, block)
        }
    }

    /** Takes a released pane back, and starts keeping it at this phone's size again. */
    suspend fun takeOver() {
        val (sid, block) = requireBlock()
        trace("pane $block: take over asked")
        ownership.withLock {
            releasedBlocks.remove(block)
            takePaneLocked(sid, block)
        }
    }

    private fun isActivePane(st: PocketState, sid: String, block: String): Boolean =
        st.activeSessionId == sid && ((sid to block) in watchedPanes || st.view?.focusedBlock()?.id == block)

    private fun isShownPane(st: PocketState, sid: String, block: String): Boolean =
        (sid to block) in watchedPanes && st.activeSessionId == sid && st.view?.focusedBlock()?.id == block

    private fun markOwned(sid: String, block: String) {
        _state.update { st ->
            if (!isActivePane(st, sid, block)) return@update st
            if (!st.owning) trace("pane $block: owned")
            st.copy(owning = true)
        }
    }

    private fun markReleased(sid: String, block: String) {
        _state.update { st ->
            if (!isActivePane(st, sid, block)) return@update st
            if (st.owning) trace("pane $block: released")
            st.copy(owning = false)
        }
    }

    /**
     * Rex reported that a block's owner changed. The event names the new owner, the one before and
     * why, and it arrives for every change, so it is the authority here rather than a poll or a
     * view fetched in its wake. The shown pane is handed back when another client has it, shown as
     * owned when this phone does, and nothing is done to a block the person is not looking at.
     */
    private fun onBlockOwnerChanged(client: RexClient, connScope: CoroutineScope, sid: String, payload: JSONObject) {
        val change = parseOwnerChange(payload) ?: return
        if (liveClientFlow.value !== client) return
        val me = client.welcome?.clientId ?: return
        applyOwnerToView(sid, change.blockId, change.owner)
        val shown = isShownPane(_state.value, sid, change.blockId)
        val decision = paneOwners.onOwnerChanged(
            me, change.blockId, shown, released = change.blockId in releasedBlocks, change = change,
        )
        if (!shown) return
        when (decision) {
            OwnershipDecision.Owned -> {
                connScope.launch {
                    ownership.withLock {
                        if (liveClientFlow.value !== client || paneOwners.ownerOf(change.blockId) != me) return@withLock
                        if (change.blockId in releasedBlocks || !isShownPane(_state.value, sid, change.blockId)) {
                            return@withLock
                        }
                        try {
                            adoptOwned(client, sid, change.blockId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            trace("pane ${change.blockId}: adopt failed: ${e.message}")
                            return@withLock
                        }
                        if (liveClientFlow.value !== client || paneOwners.ownerOf(change.blockId) != me) return@withLock
                        if (change.blockId in releasedBlocks || !isShownPane(_state.value, sid, change.blockId)) {
                            releaseTrackedClaim(client)
                            return@withLock
                        }
                        markOwned(sid, change.blockId)
                    }
                }
            }
            OwnershipDecision.Yield -> {
                trace("pane ${change.blockId}: ${change.owner} has it (loss=${change.isLoss}); handing it back")
                yieldPane(sid, change.blockId, client, connScope)
            }
            // The pane became free - another client let it go, or this one lost its claim.
            OwnershipDecision.Claim -> claimPane(sid, change.blockId, client, connScope)
            OwnershipDecision.Idle -> {
                // Nobody owns the pane this phone was holding: it lost the claim without a
                // release, so it must stop showing the pane as its own. Re-check under the
                // ownership lock so a stale owner=null event cannot wipe out an in-flight claim
                // that just succeeded, and so an in-flight Owned adoption cannot outrace it.
                if (change.owner == null) {
                    connScope.launch {
                        ownership.withLock {
                            if (liveClientFlow.value !== client) return@withLock
                            val claim = trackedClaim.value
                            val ownsThisPane = claim == null || claim.matches(sid, change.blockId)
                            if (paneOwners.ownerOf(change.blockId) != me && _state.value.owning && ownsThisPane) {
                                clearTrackedClaim()
                                trace("pane ${change.blockId}: no owner (loss=${change.isLoss}); not this phone's")
                                markReleased(sid, change.blockId)
                            }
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
                    if (liveClientFlow.value !== client) return@launch
                    if (!isShownPane(_state.value, sid, block)) return@launch
                    val me = client.welcome?.clientId
                    if (me != null && trackedClaim.value?.matches(sid, block) == true && paneOwners.ownerOf(block) == me) {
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
                    if (liveClientFlow.value !== client) return@withLock
                    val st = _state.value
                    if (st.owning && isActivePane(st, sid, block)) {
                        markReleased(sid, block)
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
    private fun yieldPane(sid: String, block: String, client: RexClient, scope: CoroutineScope? = activeRunner?.scope) {
        if (liveClientFlow.value !== client) return
        // Marked before the lock, so an own_block already in flight sees it and gives the pane back.
        releasedBlocks.add(block)
        markReleased(sid, block)
        val targetScope = scope ?: return
        targetScope.launch {
            ownership.withLock {
                if (liveClientFlow.value !== client || block !in releasedBlocks) return@withLock
                // A take over that landed after this yield was queued wins: its pane is not ours
                // to disown any more.
                if (trackedClaim.value?.matches(sid, block) == true) {
                    releaseTrackedClaim(client)
                } else {
                    // After a resumed reconnect trackedClaim is null, but Rex may still hold a
                    // queued claim from before the drop.
                    try {
                        client.call("session.disown_block", blockIdsPayload(sid, block), timeoutMs = 1_000)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace("pane $block: yield disown failed (ignored): ${e.message}")
                    }
                }
            }
        }
    }

    /** Keeps the cached view's owner truthful without a round trip that could name the old one. */
    private fun applyOwnerToView(sid: String, block: String, owner: String?) {
        _state.update { st ->
            val view = st.views[sid] ?: return@update st
            val existing = view.findBlock(block) ?: return@update st
            if (existing.owner == owner) return@update st
            st.copy(views = st.views + (sid to view.withOwner(block, owner)))
        }
    }

    /**
     * One call on the control connection. Calls are not queued behind each other: Rex runs them
     * side by side and matches each answer to its request, so over a tailnet with a second of round
     * trip, a pane opening no longer waits for whatever else the app was asking. A caller that
     * depends on an earlier answer awaits it, as every sequence here does; only typed input has an
     * order Rex must keep, and it has its own queue.
     */
    internal fun liveClient(): RexClient =
        liveClientFlow.value ?: throw NotReadyException("Not connected yet")

    private fun requireCurrent(client: RexClient) {
        if (liveClientFlow.value !== client) {
            throw ConnectionDroppedException("Obsolete control connection", null)
        }
    }

    private suspend fun rpc(method: String, payload: JSONObject?): JSONObject {
        val client = liveClient()
        val sent = System.nanoTime()
        try {
            val result = client.call(method, payload)
            requireCurrent(client)
            return result
        } finally {
            trace("rpc $method took ${(System.nanoTime() - sent) / 1_000_000}ms")
        }
    }

    private fun requireSession(): String =
        _state.value.activeSessionId ?: throw NotReadyException("No open session")

    internal fun requireBlock(): Pair<String, String> {
        val st = state.value
        val sid = st.activeSessionId ?: throw NotReadyException("No open session")
        val block = st.view?.focusedBlock()?.id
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
private const val MAX_BACKGROUND_BACKOFF_MS = 30_000L
private const val VIEW_FETCH_CONCURRENCY = 4

/** Wait before the screen tries its pane again, after the connection or the stream let go. */
private const val PANE_RETRY_MAX_MS = 5_000L

/**
 * How long a call may take when the app comes back before its connection counts as dead. A tailnet
 * relay abroad answers in well under a second, so this leaves room for a slow path but not for the
 * half-minute a dead socket takes to be noticed otherwise.
 */
private const val LIVENESS_MS = 4_000L

/** How long a freshly started dial is kept on return before being treated as stuck. */
private const val FRESH_DIAL_GRACE_NS = 1_500_000_000L

private fun String.firstCodePoint(): Int =
    if (isEmpty()) 0 else codePointAt(0)

private fun SessionView.blockIds(): List<String> = buildList { forEachBlock { add(it.id) } }

private fun SessionView.blockOwners(): Map<String, String?> = buildMap { forEachBlock { put(it.id, it.owner) } }
