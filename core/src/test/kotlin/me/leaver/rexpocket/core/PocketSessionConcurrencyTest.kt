package me.leaver.rexpocket.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class PocketSessionConcurrencyTest {
    @Test
    fun watchPaneRetriesTransientOwnershipFailureAndRunsSizeLoop(): Unit = runBlocking {
        FakeRexServer(transientOwnFailures = 1).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }
                session.setSize(100, 30, 8, 16)

                val watch = scope.launch { session.watchPane("block:1").collect { } }
                try {
                    withTimeout(5_000) { session.state.first { it.owning } }
                    withTimeout(5_000) { while (rex.resizeCalls.isEmpty()) delay(20) }
                    assertTrue("expected ownership retry", rex.ownCalls.size >= 2)
                    assertEquals("retry must stay on the same control connection", 1, rex.controlConnectionCount.get())
                    assertTrue("expected resize (100, 30), got ${rex.resizeCalls}", (100 to 30) in rex.resizeCalls)
                } finally {
                    watch.cancelAndJoin()
                }
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun watchPaneStopsOwnershipRetryOnNotFoundWhileSizeLoopStillRuns(): Unit = runBlocking {
        FakeRexServer(ownNotFound = true).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }
                session.setSize(110, 32, 8, 16)

                val watch = scope.launch { session.watchPane("block:1").collect { } }
                try {
                    withTimeout(5_000) { while (rex.ownCalls.isEmpty()) delay(20) }
                    delay(650)
                    assertEquals("not_found must stop retrying ensureOwned", 1, rex.ownCalls.size)
                    assertFalse(session.state.value.owning)
                    assertTrue(rex.resizeCalls.isEmpty())

                    // Ownership granted externally should still wake sizeLoop.
                    rex.sendOwnerChanged(
                        "session:1",
                        "block:1",
                        owner = "client:test",
                        previous = null,
                        reason = "take",
                    )
                    withTimeout(5_000) { session.state.first { it.owning } }
                    withTimeout(5_000) { while ((110 to 32) !in rex.resizeCalls) delay(20) }
                } finally {
                    watch.cancelAndJoin()
                }
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun refreshSessionListConcurrentWithCreateShellDoesNotDropNewSession(): Unit = runBlocking {
        FakeRexServer(holdNextAttachAll = true).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }

                rex.sendSessionMoved(seq = 2)
                val releaseAttachAll = withTimeout(5_000) { rex.heldAttachAllReply.await() }

                val createJob = scope.launch { session.createShell() }
                delay(100)
                assertEquals("createShell must wait for attach_all under structure lock", 0, rex.createCalls.get())

                releaseAttachAll()
                withTimeout(5_000) { createJob.join() }

                val ids = session.state.value.sessions.map { it.id }.toSet()
                assertTrue("expected both session:1 and session:2, got $ids", ids == setOf("session:1", "session:2"))
                assertEquals("session:2", session.state.value.activeSessionId)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun openSessionDoesNotOverwriteOwnershipChangedDuringAttach(): Unit = runBlocking {
        FakeRexServer().use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }

                val watch = scope.launch { session.watchPane("block:1").collect { } }
                withTimeout(5_000) { session.state.first { it.owning } }

                // 1. Ownership lost (without marking released) while session.attach is in flight.
                val heldLoss = rex.armHoldNextAttach()
                val openDuringLoss = scope.launch { session.openSession("session:1") }
                val releaseLossAttach = withTimeout(5_000) { heldLoss.await() }

                watch.cancelAndJoin()
                session.deactivateTerminal()
                assertFalse(session.state.value.owning)

                releaseLossAttach()
                withTimeout(5_000) { openDuringLoss.join() }
                assertFalse("stale pre-RPC claim must not restore owning=true", session.state.value.owning)

                // 2. Ownership gained while session.attach is in flight.
                val heldGain = rex.armHoldNextAttach()
                val openDuringGain = scope.launch { session.openSession("session:1") }
                val releaseGainAttach = withTimeout(5_000) { heldGain.await() }

                session.takeOver()
                assertTrue(session.state.value.owning)

                releaseGainAttach()
                withTimeout(5_000) { openDuringGain.join() }
                assertTrue("stale pre-RPC null claim must not clobber owning=true", session.state.value.owning)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun openSessionDoesNotPublishOwningForUnconfirmedClaim(): Unit = runBlocking {
        FakeRexServer(transientOwnFailures = 1).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }

                // (a) session.own_block is in flight (unconfirmed) when session.attach completes.
                val heldAttach = rex.armHoldNextAttach()
                val openDuringOwn = scope.launch { session.openSession("session:1") }
                val releaseAttach = withTimeout(5_000) { heldAttach.await() }

                val heldOwn = rex.armHoldNextOwn()
                val ownError = AtomicReference<Throwable?>(null)
                val takeJob = scope.launch {
                    try {
                        session.takeOver()
                    } catch (e: RexCallException) {
                        ownError.set(e)
                    }
                }
                val releaseOwn = withTimeout(5_000) { heldOwn.await() }

                releaseAttach()
                withTimeout(5_000) { openDuringOwn.join() }
                assertFalse("in-flight unconfirmed claim must not publish owning=true", session.state.value.owning)

                // (b) session.own_block fails (leaving an unconfirmed claim, block not in releasedBlocks).
                releaseOwn()
                withTimeout(5_000) { takeJob.join() }
                assertTrue("expected takeOver to fail with unavailable", ownError.get() is RexCallException)
                assertFalse(session.state.value.owning)

                withTimeout(5_000) { session.openSession("session:1") }
                assertFalse("failed unconfirmed claim must not publish owning=true", session.state.value.owning)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun reconnectBackoffDoesNotResetAcrossRepeatedFailures(): Unit = runBlocking {
        FakeRexServer().use { rex ->
            val failReconnects = AtomicBoolean(false)
            val attemptTimesNs = CopyOnWriteArrayList<Long>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint) {
                if (failReconnects.get()) {
                    attemptTimesNs += System.nanoTime()
                    throw ConnectException("still down")
                }
                RexClient()
            }
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }

                failReconnects.set(true)
                rex.dropControl()

                // First retry waits 400ms (wasLive), then 800ms, then 1600ms.
                withTimeout(6_000) { while (attemptTimesNs.size < 3) delay(20) }
                val gap1Ms = (attemptTimesNs[1] - attemptTimesNs[0]) / 1_000_000
                val gap2Ms = (attemptTimesNs[2] - attemptTimesNs[1]) / 1_000_000
                assertEquals(Phase.Reconnecting, session.state.value.phase)
                assertTrue("expected ~800ms backoff after first failed reconnect, got ${gap1Ms}ms", gap1Ms >= 650)
                assertTrue("expected ~1600ms backoff after second failed reconnect, got ${gap2Ms}ms", gap2Ms >= 1_350)
                assertTrue("expected backoff to grow (${gap1Ms}ms -> ${gap2Ms}ms)", gap2Ms > gap1Ms)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun fatalConnectionErrorCompletesReadyExceptionally(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", 1, plaintext = true)) {
            throw SshAuthException("bad key")
        }
        try {
            session.start(scope)
            try {
                withTimeout(5_000) { session.awaitReady() }
                fail("expected awaitReady() to fail on fatal connection error")
            } catch (_: IllegalStateException) {
                // awaitReady() fails once state reaches Phase.Failed.
            }
            val failed = session.state.value
            assertEquals(Phase.Failed, failed.phase)
            assertEquals(Trouble.SshAuth, failed.problem?.trouble)
            assertEquals("bad key", failed.problem?.detail)
        } finally {
            session.stop()
            scope.cancel()
        }
    }

    @Test
    fun disconnectTriggersOnTransportResetBeforeRetry(): Unit = runBlocking {
        FakeRexServer().use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val resets = AtomicInteger(0)
            val session = PocketSession(rex.endpoint, onTransportReset = { resets.incrementAndGet() })
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }
                rex.dropControl()
                withTimeout(5_000) {
                    session.state.first {
                        resets.get() >= 1 && it.phase == Phase.Live &&
                            rex.controlConnectionCount.get() >= 2
                    }
                }
                assertTrue(resets.get() >= 1)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }
}

private class FakeRexServer(
    transientOwnFailures: Int = 0,
    private val ownNotFound: Boolean = false,
    private val holdNextAttachAll: Boolean = false,
) : AutoCloseable {
    private val server = MockWebServer()
    private val sessionOrder = CopyOnWriteArrayList(listOf("session:1"))
    private val liveBlocks = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>().apply {
        put("session:1", CopyOnWriteArrayList(listOf("block:1")))
    }
    private val labels = ConcurrentHashMap<String, String>()
    private val owners = ConcurrentHashMap<String, String>()
    private val revision = AtomicLong(1)
    private val controlSockets = CopyOnWriteArrayList<WebSocket>()
    private val remainingOwnFailures = AtomicInteger(transientOwnFailures)
    private val nextAttachHold = AtomicReference<CompletableDeferred<() -> Unit>?>(null)
    private val nextOwnHold = AtomicReference<CompletableDeferred<() -> Unit>?>(null)

    val controlConnectionCount = AtomicInteger()
    val ownCalls = CopyOnWriteArrayList<String>()
    val resizeCalls = CopyOnWriteArrayList<Pair<Int, Int>>()
    val createCalls = AtomicInteger()
    val heldAttachAllReply = CompletableDeferred<() -> Unit>()

    private val ticketText = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { (it + 1).toByte() })

    val endpoint: Endpoint
        get() = Endpoint(server.hostName, server.port, plaintext = true)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/control" -> MockResponse().withWebSocketUpgrade(control())
                "/api/data" -> MockResponse().withWebSocketUpgrade(data())
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    fun armHoldNextAttach(): CompletableDeferred<() -> Unit> {
        val deferred = CompletableDeferred<() -> Unit>()
        nextAttachHold.set(deferred)
        return deferred
    }

    fun armHoldNextOwn(): CompletableDeferred<() -> Unit> {
        val deferred = CompletableDeferred<() -> Unit>()
        nextOwnHold.set(deferred)
        return deferred
    }

    fun dropControl() {
        controlSockets.forEach { it.close(1001, "gone") }
    }

    fun sendSessionMoved(seq: Long) {
        val msg = JSONObject()
            .put("type", "event")
            .put("seq", seq)
            .put("payload", JSONObject().put("type", "session_moved"))
            .toString()
        controlSockets.forEach { it.send(msg) }
    }

    fun sendOwnerChanged(sid: String, blockId: String, owner: String?, previous: String?, reason: String) {
        if (owner == null) owners.remove(blockId) else owners[blockId] = owner
        val body = JSONObject().put("block_id", blockId).put("reason", reason).apply {
            if (owner != null) put("owner", owner)
            if (previous != null) put("previous", previous)
        }
        val msg = sessionEvent(sid, "block_owner_changed", body)
        controlSockets.forEach { it.send(msg) }
    }

    private fun control() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            controlSockets += webSocket
            controlConnectionCount.incrementAndGet()
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            controlSockets -= webSocket
            webSocket.close(code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            controlSockets -= webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = JSONObject(text)
            when (message.optString("type")) {
                "hello" -> webSocket.send(
                    JSONObject()
                        .put("type", "welcome")
                        .put("api_revision", 11)
                        .put("limits", JSONObject().put("max_message_bytes", 1_048_576))
                        .put("client", JSONObject().put("id", "client:test").put("reconnect_token", "tok:test"))
                        .toString(),
                )

                "request" -> handleRequest(webSocket, message)
            }
        }
    }

    private fun handleRequest(webSocket: WebSocket, message: JSONObject) {
        val id = message.getString("id")
        val method = message.getString("method")
        val payload = message.optJSONObject("payload") ?: JSONObject()
        when (method) {
            "session.bootstrap" -> {
                val first = sessionOrder.first()
                webSocket.send(
                    response(
                        id,
                        JSONObject()
                            .put("attach_all", JSONObject().put("sessions", sessionsArray()))
                            .put("selected_session", JSONObject().put("view", viewJson(first))),
                        seq = 1,
                    ),
                )
            }

            "session.attach_all" -> {
                val snapshot = response(id, JSONObject().put("sessions", sessionsArray()), seq = 5)
                val release: () -> Unit = { webSocket.send(snapshot) }
                if (!holdNextAttachAll || !heldAttachAllReply.complete(release)) release()
            }

            "session.create" -> {
                createCalls.incrementAndGet()
                val sid = "session:${sessionOrder.size + 1}"
                val bid = "block:${sessionOrder.size + 1}"
                val label = payload.optString("label").takeIf { it.isNotBlank() } ?: sid
                labels[sid] = label
                liveBlocks[sid] = CopyOnWriteArrayList(listOf(bid))
                sessionOrder += sid
                webSocket.send(response(id, JSONObject().put("session_id", sid), seq = 6))
            }

            "session.attach" -> {
                val sid = payload.getString("session_id")
                val reply = response(id, JSONObject().put("view", viewJson(sid)), seq = 10)
                val release: () -> Unit = { webSocket.send(reply) }
                val hold = nextAttachHold.getAndSet(null)
                if (hold == null || !hold.complete(release)) release()
            }

            "session.view" -> {
                val sid = payload.getString("session_id")
                webSocket.send(response(id, viewJson(sid)))
            }

            "session.own_block" -> {
                val sid = payload.getString("session_id")
                val ids = payload.optJSONArray("block_ids") ?: JSONArray()
                val blockId = ids.getString(0)
                ownCalls += blockId
                val reply = when {
                    ownNotFound -> error(id, "not_found", 404, "block $blockId not found")

                    remainingOwnFailures.getAndUpdate { if (it > 0) it - 1 else 0 } > 0 ->
                        error(id, "unavailable", 503, "busy")

                    else -> null
                }
                val release: () -> Unit = {
                    if (reply != null) {
                        webSocket.send(reply)
                    } else {
                        val previous = owners.put(blockId, "client:test")
                        val claimed = JSONArray().put(JSONObject().put("block_id", blockId).put("owner", "client:test"))
                        sendOwnerChanged(sid, blockId, owner = "client:test", previous = previous, reason = "take")
                        webSocket.send(response(id, JSONObject().put("blocks", claimed)))
                    }
                }
                val hold = nextOwnHold.getAndSet(null)
                if (hold == null || !hold.complete(release)) release()
            }

            "session.disown_block" -> {
                val sid = payload.getString("session_id")
                val requested = payload.optJSONArray("block_ids")
                val ids = if (requested == null || requested.length() == 0) {
                    JSONArray(liveBlocks[sid].orEmpty())
                } else {
                    requested
                }
                for (i in 0 until ids.length()) {
                    val blockId = ids.getString(i)
                    if (owners.remove(blockId, "client:test")) {
                        sendOwnerChanged(sid, blockId, owner = null, previous = "client:test", reason = "disown")
                    }
                }
                webSocket.send(response(id, JSONObject()))
            }

            "data.connect" -> webSocket.send(response(id, JSONObject().put("ticket", ticketText)))

            "com.superlogical.terminal.resize" -> {
                val args = payload.getJSONObject("args")
                resizeCalls += args.getInt("columns") to args.getInt("rows")
                webSocket.send(response(id, JSONObject()))
            }

            "com.superlogical.terminal.program_status" ->
                webSocket.send(response(id, JSONObject().put("records", JSONArray())))

            "com.superlogical.terminal.pwd",
            "com.superlogical.terminal.process",
            "com.superlogical.terminal.title",
            -> webSocket.send(response(id, JSONObject()))

            else -> webSocket.send(error(id, "method_not_found", 404, "unknown method $method"))
        }
    }

    private fun sessionsArray(): JSONArray = JSONArray().apply {
        for (sid in sessionOrder) {
            put(JSONObject().put("session_id", sid).put("label", labels[sid] ?: sid))
        }
    }

    private fun viewJson(sid: String): JSONObject {
        val blocks = JSONArray()
        val sessionBlocks = liveBlocks[sid].orEmpty()
        for (blockId in sessionBlocks) {
            blocks.put(
                JSONObject()
                    .put("block_id", blockId)
                    .put("label", blockId)
                    .put("creator_name", "com.superlogical.terminal")
                    .apply { owners[blockId]?.let { put("owner", it) } },
            )
        }
        val window = JSONObject()
            .put("window_id", "win:1")
            .put("label", "win:1")
            .put("focused_block_id", sessionBlocks.firstOrNull())
            .put("layers", JSONArray().put(JSONObject().put("blocks", blocks)))
        return JSONObject()
            .put("revision", revision.get())
            .put("session_id", sid)
            .put("label", labels[sid] ?: sid)
            .put("active_window_id", "win:1")
            .put("windows", JSONArray().put(window))
    }

    private fun data() = object : WebSocketListener() {
        private var greeted = false
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!greeted) {
                greeted = true
                val welcome = ByteArray(32).apply {
                    this[0] = 0x81.toByte()
                    ByteArray(16) { (it + 0x20).toByte() }.copyInto(this, 1)
                }
                webSocket.send(welcome.toByteString())
            }
        }
    }

    private fun response(id: String, payload: JSONObject, seq: Long = 0) = JSONObject()
        .put("type", "response")
        .put("id", id)
        .put("seq", seq)
        .put("payload", payload)
        .toString()

    private fun sessionEvent(sid: String, type: String, payload: JSONObject) = JSONObject()
        .put("type", "event")
        .put(
            "payload",
            JSONObject().put("type", "session_event").put(
                "payload",
                JSONObject().put("session_id", sid)
                    .put("event", JSONObject().put("type", type).put("payload", payload)),
            ),
        )
        .toString()

    private fun error(id: String, code: String, status: Int, message: String) = JSONObject()
        .put("type", "response")
        .put("id", id)
        .put("error", JSONObject().put("code", code).put("status", status).put("message", message))
        .toString()

    override fun close() {
        server.shutdown()
    }
}
