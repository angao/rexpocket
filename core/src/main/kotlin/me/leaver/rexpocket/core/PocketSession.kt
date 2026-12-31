package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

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

    // Serialize structural snapshots and event application on this host only. Other hosts have
    // independent locks. A delayed attach/view cannot resurrect a session removed by an event.
    private val structure = Mutex()
    private val attachSequences = mutableMapOf<String, Long>()
    private val viewsRefreshed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var listSequence: Long? = null

    private fun covered(sid: String, seq: Long?, membership: Boolean = false): Boolean = seq != null && (
        (attachSequences[sid]?.let { seq <= it } == true) ||
            (membership && listSequence?.let { seq <= it } == true)
        )

    private fun rememberAttachSequence(sid: String, seq: Long?) {
        if (seq != null) attachSequences[sid] = maxOf(attachSequences[sid] ?: Long.MIN_VALUE, seq)
    }

    /**
     * The bootstrapped live control connection, or null while connecting/disconnected. Holding the
     * client instance (rather than a Boolean) ensures fast disconnect+reconnect transitions are
     * never conflated by [MutableStateFlow] collectors.
     */
    private val liveClientFlow = MutableStateFlow<RexClient?>(null)

    private val ownershipCoordinator = PaneOwnershipCoordinator(
        state = _state,
        liveClientFlow = liveClientFlow,
        trace = trace,
        currentClient = { clientRef.get() },
        activeScope = { activeRunner?.scope },
        rpc = ::rpc,
    )

    private val statusTracker = PaneStatusTracker(
        state = _state,
        trace = trace,
        onBlockForgotten = ownershipCoordinator::forgetBlock,
        blockPayload = ::blockPayload,
        rpc = ::rpc,
        loadSessionViews = ::loadSessionViews,
        isViewRefreshed = { it in viewsRefreshed },
    )

    private val serverActions = ServerActionCoordinator(
        state = _state,
        liveClientFlow = liveClientFlow,
        trace = trace,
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
    private val probingClient = AtomicReference<RexClient?>(null)

    /** The pane streams being watched now, so coming back can hurry the ones that are redialing. */
    private val streams: MutableSet<TerminalStream> = ConcurrentHashMap.newKeySet()

    /**
     * Every keystroke, paste and typed text, in the order it was typed. Rex runs `client.key` and
     * `block.event` in order but `terminal.write` whenever it arrives, so two writes sent without
     * waiting can swap places. One sender drains this queue and waits for each reply, which keeps
     * the order, and nothing else waits on it, so input never queues behind another call.
     */
    internal val inputQueue = TerminalInputQueue()

    /** EWMA smoothed control-plane RTT in milliseconds; 0 until the first reply arrives. */
    val smoothedRttMs: Long get() = clientRef.get()?.smoothedRttMs ?: 0L

    /** Monotonic wake counter for the reconnect backoff wait; incremented before unpausing `online`/`active`. */
    private val retryWake = MutableStateFlow(0L)
    private val noticeIds = AtomicLong()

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
        if (available && !was && _state.value.phase != Phase.Live) retryWake.update { it + 1 }
        online.value = available
    }

    fun start(scope: CoroutineScope, preferredSessionId: String? = null): Job {
        activeRunner?.scope?.cancel()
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
                        // Snapshot after unpausing and before dialing so the wake that resumed this
                        // attempt cannot also skip its first failure's backoff.
                        val wakeToken = retryWake.value
                        var wasLive = false
                        try {
                            runConnection { wasLive = true }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!isActive) break
                            trace("connection ended: " + formatCauseChain(e))
                            // A connection that was up starts over from the shortest wait.
                            if (wasLive) backoff = MIN_BACKOFF_MS
                            _state.update {
                                it.copy(
                                    phase = if (it.phase == Phase.Live ||
                                        it.phase == Phase.Reconnecting
                                    ) {
                                        Phase.Reconnecting
                                    } else {
                                        Phase.Connecting
                                    },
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
                            val jitter = if (dialLimiter == null) {
                                0L
                            } else {
                                kotlin.random.Random.nextLong(0, maxOf(1L, waitMs / 4))
                            }
                            val woken = withTimeoutOrNull((waitMs + jitter).milliseconds) {
                                retryWake.first { it > wakeToken }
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
        if (!visible || wasVisible) {
            active.value = visible
            return
        }
        val phase = _state.value.phase
        if (phase != Phase.Live) {
            // A dial started while the app was away may be stuck on a dead network; abort it to
            // start fresh. Keep a dial that only just started (such as right after the OS unfroze
            // the process on return), so coming back does not cancel a handshake that is succeeding.
            if (phase == Phase.Connecting || phase == Phase.Reconnecting) {
                val started = dialStartedAtNanos
                if (started != 0L && System.nanoTime() - started >= FRESH_DIAL_GRACE_NS) {
                    onTransportReset()
                    clientRef.get()?.abortAsync()
                }
            }
            retryWake.update { it + 1 }
        }
        active.value = true
        // A pane stream that is redialing may be stuck on a dial made while the network was cut.
        streams.forEach { it.retryNow() }
        if (phase != Phase.Live) return
        val client = clientRef.get() ?: return
        // Skip redundant liveness RPCs after brief UI interruptions (e.g. notification shade)
        // when the socket just received traffic, and coalesce concurrent probes on the same client.
        if (client.isRecentlyActive(RECENT_ACTIVITY_MS)) return
        val scope = activeRunner?.scope ?: return
        if (probingClient.getAndSet(client) === client) return
        scope.launch {
            try {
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
            } finally {
                probingClient.compareAndSet(client, null)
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
            if (retryable && it.problem != null) it.copy(problem = null) else it
        }
        if (retried) retryWake.update { it + 1 }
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
        retryWake.update { it + 1 }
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
        ownershipCoordinator.clearReleased()
        current?.scope?.cancel()
        // A caller may be about to close the transport or replace this host. An elapsed
        // cleanup budget is not proof the old runner has stopped. Abort its control socket
        // to wake pending RPCs, then join the runner before allowing transport disposal.
        val job = current?.job
        if (job != null && withTimeoutOrNull(4_000.milliseconds) {
                job.join()
                true
            } != true
        ) {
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
    suspend fun deactivateTerminal() = ownershipCoordinator.deactivateTerminal()

    /**
     * Called when an individual split pane collector stops, disowning only that pane so sibling
     * split panes in the same window remain live and owned.
     */
    suspend fun deactivatePane(sessionId: String, blockId: String) =
        ownershipCoordinator.deactivatePane(sessionId, blockId)

    private fun sessionPayload(sid: String): JSONObject = JSONObject().put("session_id", sid)

    private fun blockPayload(sid: String, blockId: String, args: JSONObject? = null): JSONObject =
        sessionPayload(sid).put("block_id", blockId).apply { if (args != null) put("args", args) }

    private fun shellLayout(): JSONObject =
        JSONObject().put("block", JSONObject().put("flavor", "com.superlogical.terminal.shell"))

    fun setSize(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        ownershipCoordinator.setSize(cols, rows, cellWidthPx, cellHeightPx)
    }

    fun setSize(blockId: String, cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        ownershipCoordinator.setSize(blockId, cols, rows, cellWidthPx, cellHeightPx)
    }

    /**
     * Opens a session on [rememberedBlock], the pane the phone showed there last time, when it
     * still exists; otherwise on the pane Rex has focused. With [windowId] it opens on that tab
     * instead, on its remembered or focused pane. The pane is focused before the view is published,
     * so the terminal never shows another pane first, and one focus call moves the tab and the pane.
     */
    suspend fun openSession(sessionId: String, rememberedBlock: String? = null, windowId: String? = null) {
        val client = liveClient()
        ownershipCoordinator.onSessionSwitching(client, sessionId)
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
            val view = if (refreshed && previous != null &&
                (older || fromRex.revision < previous.revision)
            ) {
                previous
            } else {
                fromRex
            }
            if (older && previous == null) throw NotReadyException("Session changed while attaching")
            val preferredPane =
                windowId?.let { windowPlaces[sessionId]?.get(it) } ?: rememberedBlock ?: places[sessionId]
            val pane = view.paneToShow(preferredPane, windowId)
            if (pane != null) {
                places[sessionId] = pane.id
                rememberWindowPlace(sessionId, view, pane.id)
            }
            val placed = view.placedAt(places[sessionId], prunedWindowPlaces(view))
            val removed = previous?.removedBlockIds(placed)
            rememberAttachSequence(sessionId, reply.sequence)
            viewsRefreshed += sessionId
            ownershipCoordinator.noteOwners(view)
            preferred = sessionId
            _state.update {
                it.copy(
                    owning = ownershipCoordinator.isOwningPane(sessionId, placed.focusedBlock()?.id),
                    activeSessionId = sessionId,
                    views = it.views + (sessionId to placed),
                    sessions = mergeSession(it.sessions, ListedSession(sessionId, placed.label)),
                )
            }
            if (removed != null) statusTracker.forgetRemovedBlocks(removed)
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

    /**
     * Resizes the split divider between [beforeBlockId] and [afterBlockId] along [direction] to
     * [ratio] (clamped to [MIN_SPLIT_RATIO]..[MAX_SPLIT_RATIO]) and refreshes the session view.
     */
    suspend fun resizePane(direction: SplitDirection, beforeBlockId: String, afterBlockId: String, ratio: Float) {
        val sid = requireSession()
        val clamped = ratio.coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)
        val body = sessionPayload(sid)
            .put("direction", if (direction == SplitDirection.Vertical) "vertical" else "horizontal")
            .put("before_block_id", beforeBlockId)
            .put("after_block_id", afterBlockId)
            .put("ratio", clamped.toDouble())
        rpc("session.resize_pane", body)
        refreshView(sid)
    }

    private suspend fun focusLocalPane(resolve: (sid: String, view: SessionView) -> String?) {
        structure.withLock {
            val sid = requireSession()
            val view = _state.value.views[sid] ?: return@withLock
            val blockId = resolve(sid, view) ?: return@withLock
            val previousWindowId = view.activeWindow()?.id
            places[sid] = blockId
            rememberWindowPlace(sid, view, blockId)
            val next = view.placedAt(blockId, prunedWindowPlaces(view))
            val sameWindow = previousWindowId != null && next.activeWindow()?.id == previousWindowId
            if (sameWindow) {
                ownershipCoordinator.clearShownPane(blockId)
            } else {
                ownershipCoordinator.clearShownPane()
            }
            _state.update { st ->
                val owning = ownershipCoordinator.isOwningPane(sid, blockId)
                if (next === view && st.owning == owning) {
                    st
                } else {
                    st.copy(owning = owning, views = st.views + (next.sessionId to next))
                }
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
        if (_state.value.views[sid]?.isSoleBlock(blockId) == true) {
            destroySession(sid)
            return
        }
        rpc("block.close", blockPayload(sid, blockId))
        ownershipCoordinator.unregisterWatched(sid to blockId)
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
        // Wait for the server's updated view so callers holding an optimistic hide don't flash
        // the closed tab back on screen while waiting for the asynchronous `window_closed` event.
        refreshView(sid)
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
            val welcome = dialLimiter?.withPermit { client.connect(endpoint, token) }
                ?: client.connect(endpoint, token)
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
                ownershipCoordinator.resetForNewConnection()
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
                            eventSequence <= snapshotSequence
                        ) {
                            return@collect
                        }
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
                launch {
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
                ownershipCoordinator.releaseOnDisconnect(client)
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
        view?.let(ownershipCoordinator::seedOwners)
        val validIds = sessions.mapTo(HashSet.newHashSet(sessions.size)) { it.id }
        val nextViews = previousViews.filterKeys { it in validIds }.let { kept ->
            if (view != null && view.sessionId.isNotEmpty()) kept + (view.sessionId to view) else kept
        }
        var removedBlocks: ArrayList<String>? = null
        for ((sid, prevView) in previousViews) {
            val nextView = nextViews[sid]
            if (nextView !== prevView) {
                removedBlocks = prevView.collectRemovedBlockIds(nextView, removedBlocks)
            }
        }
        _state.update {
            it.copy(
                sessions = sessions,
                activeSessionId = active,
                views = nextViews,
            )
        }
        if (view != null && view.sessionId.isNotEmpty()) viewsRefreshed += view.sessionId
        if (removedBlocks != null) statusTracker.forgetRemovedBlocks(removedBlocks)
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
    suspend fun replyPrompt(callId: String, reply: PromptReply) = serverActions.replyPrompt(callId, reply)

    private suspend fun onSessionEvent(
        client: RexClient,
        connScope: CoroutineScope,
        sid: String,
        event: JSONObject,
        seq: Long?,
    ) {
        val payload = event.optJSONObject("payload")
        val type = event.optString("type")
        // A layout snapshot does not contain program status, directory or title. Those events
        // must not be suppressed by the layout watermark.
        if (type == "block_event") {
            requireCurrent(client)
            if (payload != null && state.value.sessions.any { it.id == sid }) statusTracker.onBlockEvent(payload)
            return
        }
        // Owner changes can arrive with a sequence covered by a concurrent session.attach watermark
        // while paneOwners still holds an older owner; apply them unconditionally in wire order.
        if (type == "block_owner_changed") {
            requireCurrent(client)
            if (payload != null && state.value.sessions.any { it.id == sid }) {
                ownershipCoordinator.onBlockOwnerChanged(client, connScope, sid, payload)
            }
            return
        }
        val membership = type == "session_destroyed" || type == "session_label_changed"
        val shouldFetchView = structure.withLock {
            requireCurrent(client)
            if (covered(sid, seq, membership = membership)) return
            when (type) {
                "session_view_changed" -> {
                    val revision = payload?.optLong("revision") ?: 0L
                    val known = if (sid in viewsRefreshed) _state.value.views[sid]?.revision ?: -1 else -1
                    revision > known
                }

                // A queued label event can precede a view we already hold. Ask for the current
                // view instead of overwriting its label with that event's older payload.
                "session_label_changed", "block_closed",
                "window_closed", "window_created", "active_window_changed",
                -> true

                "session_destroyed" -> {
                    dropSession(sid)
                    false
                }

                else -> false
            }
        }
        if (type == "block_closed") {
            val closed = payload?.optNullableString("block_id") ?: event.optNullableString("block_id")
            if (closed != null) {
                ownershipCoordinator.onBlockClosed(client, sid, closed)
            }
        }
        if (shouldFetchView) fetchAndApplyView(client, sid)
    }

    private fun dropSession(id: String) {
        val removed = _state.value.views[id]?.blockIds()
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
                owning = !wasActive && it.owning,
            )
        }
        ownershipCoordinator.onSessionDropped(id)
        places.remove(id)
        windowPlaces.remove(id)
        serverActions.removeSession(id)
        if (removed != null) statusTracker.forgetRemovedBlocks(removed)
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
            val ids = sessions.mapTo(HashSet.newHashSet(sessions.size)) { it.id }
            val toDrop = _state.value.sessions.mapNotNull { s -> s.id.takeIf { it !in ids } }
            for (oldId in toDrop) dropSession(oldId)
            listSequence = reply.sequence?.let { maxOf(listSequence ?: Long.MIN_VALUE, it) } ?: listSequence
            _state.update { st ->
                val labels = HashMap.newHashMap<String, String>(sessions.size)
                for (s in sessions) labels[s.id] = s.label
                var viewsChanged = false
                for ((id, view) in st.views) {
                    val nextLabel = labels[id]
                    if (nextLabel != null && nextLabel != view.label) {
                        viewsChanged = true
                        break
                    }
                }
                val views = if (!viewsChanged) {
                    st.views
                } else {
                    st.views.mapValues { (id, view) ->
                        val nextLabel = labels[id]
                        if (nextLabel != null && nextLabel != view.label) view.copy(label = nextLabel) else view
                    }
                }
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
        if (map.isEmpty()) return emptyMap()
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val (wid, bid) = iter.next()
            val win = fromRex.windows.firstOrNull { it.id == wid }
            if (win == null || win.blocks.none { it.id == bid }) iter.remove()
        }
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
        ownershipCoordinator.noteOwners(view)
        val removed = previous?.removedBlockIds(view)
        _state.update {
            val views = it.views + (view.sessionId to view)
            val active = it.activeSessionId == view.sessionId || it.activeSessionId == null
            val focusChanged = active && (
                it.view?.sessionId != view.sessionId ||
                    it.view?.focusedBlock()?.id != view.focusedBlock()?.id
                )
            it.copy(
                owning = if (focusChanged) {
                    ownershipCoordinator.isOwningPane(
                        view.sessionId,
                        view.focusedBlock()?.id,
                    )
                } else {
                    it.owning
                },
                views = views,
                activeSessionId = it.activeSessionId ?: view.sessionId,
                sessions = mergeSession(it.sessions, ListedSession(view.sessionId, view.label)),
            )
        }
        viewsRefreshed += view.sessionId
        if (removed != null) statusTracker.forgetRemovedBlocks(removed)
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
                it.phase == Phase.Live && (
                    it.activeSessionId == null ||
                        targetSession?.let { sid -> it.activeSessionId != sid } == true ||
                        it.view != null
                    )
            }
            val sid = live.activeSessionId
            if (targetSession != null && sid != targetSession) return@flow
            if (sid == null) {
                // Nothing to watch until a session is open; the connection may still be coming up.
                delay(backoff.milliseconds)
                backoff = (backoff * 2).coerceAtMost(PANE_RETRY_MAX_MS)
                continue
            }
            targetSession = sid
            val view = live.view ?: return@flow
            if (!view.containsBlock(blockId)) return@flow
            val pane = sid to blockId
            ownershipCoordinator.registerWatched(pane)
            try {
                coroutineScope {
                    // The picture is what the person is waiting for, so its stream is asked for at
                    // once; taking the pane and sizing it run beside it rather than in front of it.
                    val ownerJob = launch {
                        ownershipCoordinator.watchOwnership(sid, blockId)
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
                ownershipCoordinator.unregisterWatched(pane)
            }
            delay(backoff.milliseconds)
            backoff = (backoff * 2).coerceAtMost(PANE_RETRY_MAX_MS)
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
     * Hands the shown pane back to the desktop, and stops taking it back: the desktop then gives it
     * its own size and keyboard. The stream stays open, so the phone keeps showing the pane. The
     * release outlives this screen; it belongs to the pane until Take over.
     */
    suspend fun releasePane() {
        val (sid, block) = requireBlock()
        ownershipCoordinator.releasePane(sid, block)
    }

    /** Takes a released pane back, and starts keeping it at this phone's size again. */
    suspend fun takeOver() {
        val (sid, block) = requireBlock()
        ownershipCoordinator.takeOver(sid, block)
    }

    /**
     * One call on the control connection. Calls are not queued behind each other: Rex runs them
     * side by side and matches each answer to its request, so over a tailnet with a second of round
     * trip, a pane opening no longer waits for whatever else the app was asking. A caller that
     * depends on an earlier answer awaits it, as every sequence here does; only typed input has an
     * order Rex must keep, and it has its own queue.
     */
    internal fun liveClient(): RexClient = liveClientFlow.liveClient()

    private fun requireCurrent(client: RexClient) = liveClientFlow.requireCurrent(client)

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

    private fun requireSession(): String = _state.value.activeSessionId ?: throw NotReadyException("No open session")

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
        if (list[idx] == item) return list
        return ArrayList(list).apply { this[idx] = item }
    }
}

internal fun StateFlow<RexClient?>.liveClient(): RexClient = value ?: throw NotReadyException("Not connected yet")

internal fun StateFlow<RexClient?>.requireCurrent(client: RexClient) {
    if (value !== client) {
        throw ConnectionDroppedException("Obsolete control connection", null)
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

/** Skip foreground liveness RPCs when the socket already received traffic this recently. */
private const val RECENT_ACTIVITY_MS = 2_000L

/** How long a freshly started dial is kept on return before being treated as stuck. */
private const val FRESH_DIAL_GRACE_NS = 1_500_000_000L

private fun String.firstCodePoint(): Int = if (isEmpty()) 0 else codePointAt(0)

private fun formatCauseChain(e: Throwable): String = buildString {
    var cur: Throwable? = e
    while (cur != null) {
        if (isNotEmpty()) append(" <- ")
        append(cur.javaClass.simpleName).append(": ").append(cur.message)
        cur = cur.cause
    }
}

private fun SessionView.blockIds(): List<String> = buildList { forEachBlock { add(it.id) } }

private fun SessionView.removedBlockIds(next: SessionView): List<String>? = collectRemovedBlockIds(next, null)

private fun SessionView.collectRemovedBlockIds(next: SessionView?, into: ArrayList<String>?): ArrayList<String>? {
    var removed = into
    forEachBlock { b ->
        if (next == null || !next.containsBlock(b.id)) {
            (removed ?: ArrayList<String>(2).also { removed = it }).add(b.id)
        }
    }
    return removed
}
