package me.leaver.rexpocket.core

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
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class SplitResizeTest {
    @Test
    fun resizePaneSendsRpcPayloadClampsRatioAndRefreshesView(): Unit = runBlocking {
        SplitFakeRexServer().use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) {
                    session.state.first { it.phase == Phase.Live && it.view != null }
                }

                session.resizePane(
                    direction = SplitDirection.Horizontal,
                    beforeBlockId = "block:1",
                    afterBlockId = "block:2",
                    ratio = 0.65f,
                )

                val first = rex.resizePanePayloads.single()
                assertEquals("session:1", first.getString("session_id"))
                assertEquals("horizontal", first.getString("direction"))
                assertEquals("block:1", first.getString("before_block_id"))
                assertEquals("block:2", first.getString("after_block_id"))
                assertEquals(0.65, first.getDouble("ratio"), 0.001)

                val split = session.state.value.view?.activeWindow()?.splitLayout()
                assertEquals(0.65f, split?.ratio ?: 0f, 0.001f)

                // Out-of-range ratios are clamped to Rex's [MIN_SPLIT_RATIO, MAX_SPLIT_RATIO].
                session.resizePane(
                    direction = SplitDirection.Vertical,
                    beforeBlockId = "block:1",
                    afterBlockId = "block:2",
                    ratio = 0.99f,
                )
                val second = rex.resizePanePayloads.last()
                assertEquals("vertical", second.getString("direction"))
                assertEquals(MAX_SPLIT_RATIO.toDouble(), second.getDouble("ratio"), 0.001)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun splitPanesOwnAndResizeIndependentlyAndDeactivateIndividually(): Unit = runBlocking {
        SplitFakeRexServer().use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) {
                    session.state.first { it.phase == Phase.Live && it.view != null }
                }

                session.setSize("block:1", 60, 24, 8, 16)
                session.setSize("block:2", 40, 24, 8, 16)

                val watch1 = scope.launch { session.watchPane("block:1").collect { } }
                val watch2 = scope.launch { session.watchPane("block:2").collect { } }
                try {
                    withTimeout(5_000) {
                        while (rex.owners["block:1"] != "client:test" || rex.owners["block:2"] != "client:test") {
                            delay(20)
                        }
                    }
                    withTimeout(5_000) {
                        while (rex.blockSizes["block:1"] != (60 to 24) || rex.blockSizes["block:2"] != (40 to 24)) {
                            delay(20)
                        }
                    }
                    assertEquals(60 to 24, rex.blockSizes["block:1"])
                    assertEquals(40 to 24, rex.blockSizes["block:2"])

                    // Stopping only pane 2 disowns block:2 while keeping block:1 owned.
                    watch2.cancelAndJoin()
                    session.deactivatePane("session:1", "block:2")
                    assertFalse("block:2 should be disowned", rex.owners.containsKey("block:2"))
                    assertEquals("block:1 must remain owned", "client:test", rex.owners["block:1"])
                    assertTrue(session.state.value.owning)
                } finally {
                    watch1.cancelAndJoin()
                    watch2.cancelAndJoin()
                }
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }
}

private class SplitFakeRexServer : AutoCloseable {
    val owners = ConcurrentHashMap<String, String>()
    val blockSizes = ConcurrentHashMap<String, Pair<Int, Int>>()
    val resizePanePayloads = CopyOnWriteArrayList<JSONObject>()
    private val revision = AtomicLong(1L)

    @Volatile
    private var ratio: Double = 0.5

    @Volatile
    private var controlSocket: WebSocket? = null

    private val ticketText =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { (it + 1).toByte() })

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/control" -> MockResponse().withWebSocketUpgrade(control())
                "/api/data" -> MockResponse().withWebSocketUpgrade(data())
                else -> MockResponse().setResponseCode(404)
            }
        }
        start()
    }

    val endpoint = Endpoint(server.hostName, server.port, plaintext = true)

    private fun control() = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            controlSocket = webSocket
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = JSONObject(text)
            if (msg.optString("type") == "hello") {
                webSocket.send(
                    JSONObject()
                        .put("type", "welcome")
                        .put("api_revision", 11)
                        .put("limits", JSONObject().put("max_message_bytes", 1_048_576))
                        .put("client", JSONObject().put("id", "client:test").put("reconnect_token", "tok:split"))
                        .toString(),
                )
                return
            }
            if (msg.optString("type") != "request") return
            val id = msg.getString("id")
            val method = msg.getString("method")
            val payload = msg.optJSONObject("payload") ?: JSONObject()
            when (method) {
                "session.bootstrap" -> {
                    val sessions = JSONArray().put(
                        JSONObject().put("session_id", "session:1").put("label", "work"),
                    )
                    webSocket.send(
                        response(
                            id,
                            JSONObject()
                                .put("attach_all", JSONObject().put("sessions", sessions))
                                .put("selected_session", JSONObject().put("view", viewJson())),
                            seq = 1,
                        ),
                    )
                }

                "session.view" -> webSocket.send(response(id, viewJson()))

                "session.resize_pane" -> {
                    resizePanePayloads += JSONObject(payload.toString())
                    ratio = payload.getDouble("ratio")
                    revision.incrementAndGet()
                    webSocket.send(response(id, JSONObject()))
                }

                "session.own_block" -> {
                    val blockId = payload.getJSONArray("block_ids").getString(0)
                    val previous = owners.put(blockId, "client:test")
                    sendOwnerChanged(webSocket, blockId, owner = "client:test", previous = previous, reason = "take")
                    val claimed = JSONArray().put(JSONObject().put("block_id", blockId).put("owner", "client:test"))
                    webSocket.send(response(id, JSONObject().put("blocks", claimed)))
                }

                "session.disown_block" -> {
                    val ids = payload.optJSONArray("block_ids") ?: JSONArray(listOf("block:1", "block:2"))
                    for (i in 0 until ids.length()) {
                        val blockId = ids.getString(i)
                        if (owners.remove(blockId, "client:test")) {
                            sendOwnerChanged(
                                webSocket,
                                blockId,
                                owner = null,
                                previous = "client:test",
                                reason = "disown",
                            )
                        }
                    }
                    webSocket.send(response(id, JSONObject()))
                }

                "data.connect" -> webSocket.send(response(id, JSONObject().put("ticket", ticketText)))

                "com.superlogical.terminal.resize" -> {
                    val blockId = payload.getString("block_id")
                    val args = payload.getJSONObject("args")
                    blockSizes[blockId] = args.getInt("columns") to args.getInt("rows")
                    webSocket.send(response(id, JSONObject()))
                }

                "com.superlogical.terminal.program_status" ->
                    webSocket.send(response(id, JSONObject().put("records", JSONArray())))

                "com.superlogical.terminal.pwd",
                "com.superlogical.terminal.process",
                "com.superlogical.terminal.title",
                -> webSocket.send(response(id, JSONObject()))

                else -> webSocket.send(
                    JSONObject()
                        .put("type", "response")
                        .put("id", id)
                        .put(
                            "error",
                            JSONObject().put("code", "method_not_found").put("status", 404).put("message", method),
                        )
                        .toString(),
                )
            }
        }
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

    private fun viewJson(): JSONObject {
        val b1 = JSONObject()
            .put("block_id", "block:1")
            .put("label", "left")
            .put("creator_name", "com.superlogical.terminal")
            .apply { owners["block:1"]?.let { put("owner", it) } }
        val b2 = JSONObject()
            .put("block_id", "block:2")
            .put("label", "right")
            .put("creator_name", "com.superlogical.terminal")
            .apply { owners["block:2"]?.let { put("owner", it) } }
        val layout = JSONObject()
            .put("rect", JSONArray(listOf(0.0, 0.0, 1.0, 1.0)))
            .put(
                "split",
                JSONObject()
                    .put("direction", "horizontal")
                    .put("ratio", ratio)
                    .put(
                        "before",
                        JSONObject().put("rect", JSONArray(listOf(0.0, 0.0, ratio, 1.0))).put("block_id", "block:1"),
                    )
                    .put(
                        "after",
                        JSONObject().put(
                            "rect",
                            JSONArray(listOf(ratio, 0.0, 1.0 - ratio, 1.0)),
                        ).put("block_id", "block:2"),
                    ),
            )
        val layer = JSONObject()
            .put("layout", layout)
            .put("blocks", JSONArray().put(b1).put(b2))
        val window = JSONObject()
            .put("window_id", "win:1")
            .put("label", "main")
            .put("focused_block_id", "block:1")
            .put("layers", JSONArray().put(layer))
        return JSONObject()
            .put("revision", revision.get())
            .put("session_id", "session:1")
            .put("label", "work")
            .put("active_window_id", "win:1")
            .put("windows", JSONArray().put(window))
    }

    private fun sendOwnerChanged(
        webSocket: WebSocket,
        blockId: String,
        owner: String?,
        previous: String?,
        reason: String,
    ) {
        val payload = JSONObject()
            .put("block_id", blockId)
            .put("owner", owner ?: JSONObject.NULL)
            .put("previous_owner", previous ?: JSONObject.NULL)
            .put("reason", reason)
        webSocket.send(
            JSONObject()
                .put("type", "event")
                .put(
                    "payload",
                    JSONObject()
                        .put("type", "session_event")
                        .put(
                            "payload",
                            JSONObject()
                                .put("session_id", "session:1")
                                .put("event", JSONObject().put("type", "block_owner_changed").put("payload", payload)),
                        ),
                )
                .toString(),
        )
    }

    private fun response(id: String, payload: JSONObject, seq: Long = 0) = JSONObject()
        .put("type", "response")
        .put("id", id)
        .put("seq", seq)
        .put("payload", payload)
        .toString()

    override fun close() {
        server.shutdown()
    }
}
