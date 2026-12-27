package me.leaver.rexpocket.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger

class ReconnectStateTest {
    @Test
    fun reconnectPreservesViewsUntilBootstrapAndRefreshesLowerRevisionViews(): Unit = runBlocking {
        FakeReconnectRex(
            holdSecondBootstrap = true,
            secondRevision = 1L,
            session2TabLabel = "tab-2-restarted",
        ).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) {
                    session.state.first {
                        it.phase == Phase.Live &&
                            it.views["session:1"] != null &&
                            it.views["session:2"]?.windows?.firstOrNull()?.label == "tab-2" &&
                            it.blockStatus["block:1"]?.state == "working"
                    }
                }
                // Record a transient Dropped notice that must clear on next Live.
                session.note(Problem(Trouble.Dropped, "transient"))
                assertEquals(Trouble.Dropped, session.state.value.notice?.problem?.trouble)

                // Drop connection 1; second connection pauses in bootstrap.
                rex.dropActiveControl()
                val releaseSecondBootstrap = withTimeout(5_000) { rex.heldSecondBootstrap.await() }

                // While reconnecting and bootstrapping, previous views and status stay visible,
                // and phase stays Reconnecting (never bounces back to Connecting).
                val duringReconnect = session.state.value
                assertEquals(Phase.Reconnecting, duringReconnect.phase)
                assertEquals("tab-1", duringReconnect.views["session:1"]?.windows?.firstOrNull()?.label)
                assertEquals("tab-2", duringReconnect.views["session:2"]?.windows?.firstOrNull()?.label)
                assertEquals("working", duringReconnect.blockStatus["block:1"]?.state)

                releaseSecondBootstrap()

                // After reconnect, even though server revision reset from 5 -> 1, session:2's view
                // is still refreshed and transient Dropped notice is cleared.
                val recovered = withTimeout(5_000) {
                    session.state.first {
                        it.phase == Phase.Live &&
                            it.views["session:2"]?.windows?.firstOrNull()?.label == "tab-2-restarted"
                    }
                }
                assertNull(recovered.notice)
                assertEquals(1L, recovered.views["session:1"]?.revision)
                assertEquals(1L, recovered.views["session:2"]?.revision)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }

    @Test
    fun reconnectDropsRemovedSessionAndClearsStaleStatusWhenUnsupported(): Unit = runBlocking {
        FakeReconnectRex(
            includeSession2OnSecondConnect = false,
            failBlock1StatusUnsupportedOnSecondConnect = true,
        ).use { rex ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(rex.endpoint)
            try {
                session.start(scope)
                withTimeout(5_000) {
                    session.state.first {
                        it.phase == Phase.Live &&
                            it.views.keys == setOf("session:1", "session:2") &&
                            it.blockStatus["block:1"]?.state == "working"
                    }
                }

                rex.dropActiveControl()

                val recovered = withTimeout(5_000) {
                    session.state.first {
                        it.phase == Phase.Live &&
                            it.sessions.map { s -> s.id } == listOf("session:1") &&
                            "block:1" in it.statusKnown
                    }
                }
                assertFalse("session:2" in recovered.views)
                assertNull(recovered.blockStatus["block:1"])
                assertNull(recovered.directories["block:1"])
                assertTrue(rex.controlConnections.get() >= 2)
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }
}

private class FakeReconnectRex(
    private val holdSecondBootstrap: Boolean = false,
    private val secondRevision: Long = 5L,
    private val session2TabLabel: String = "tab-2",
    private val includeSession2OnSecondConnect: Boolean = true,
    private val failBlock1StatusUnsupportedOnSecondConnect: Boolean = false,
) : Closeable {
    private val server = MockWebServer()
    val controlConnections = AtomicInteger(0)
    val heldSecondBootstrap = CompletableDeferred<() -> Unit>()

    @Volatile private var activeSocket: WebSocket? = null

    val endpoint: Endpoint

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/control") {
                    val connIndex = controlConnections.incrementAndGet()
                    return MockResponse().withWebSocketUpgrade(controlListener(connIndex))
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        endpoint = Endpoint(server.hostName, server.port, plaintext = true)
    }

    fun dropActiveControl() {
        activeSocket?.close(1001, "simulated drop")
    }

    private fun controlListener(connIndex: Int) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
            activeSocket = webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = JSONObject(text)
            when (msg.optString("type")) {
                "hello" -> webSocket.send(
                    JSONObject()
                        .put("type", "welcome")
                        .put("client_id", "client:$connIndex")
                        .put("reconnect_token", "tok:$connIndex")
                        .put("resumed", connIndex > 1)
                        .toString(),
                )

                "request" -> {
                    val id = msg.getString("id")
                    val method = msg.getString("method")
                    val payload = msg.optJSONObject("payload") ?: JSONObject()
                    when (method) {
                        "session.bootstrap" -> {
                            val reply = {
                                val rev = if (connIndex == 1) 5L else secondRevision
                                val sessions = JSONArray()
                                    .put(JSONObject().put("session_id", "session:1").put("label", "One"))
                                if (connIndex == 1 || includeSession2OnSecondConnect) {
                                    sessions.put(JSONObject().put("session_id", "session:2").put("label", "Two"))
                                }
                                val body = JSONObject()
                                    .put("attach_all", JSONObject().put("sessions", sessions))
                                    .put(
                                        "selected_session",
                                        JSONObject()
                                            .put("session", JSONObject().put("session_id", "session:1"))
                                            .put(
                                                "view",
                                                viewJson("session:1", "One", "win:1", "tab-1", "block:1", rev),
                                            ),
                                    )
                                respond(webSocket, id, body)
                            }
                            if (connIndex == 2 && holdSecondBootstrap) {
                                heldSecondBootstrap.complete(reply)
                            } else {
                                reply()
                            }
                        }

                        "session.view" -> {
                            val sid = payload.getString("session_id")
                            val rev = if (connIndex == 1) 5L else secondRevision
                            val body = if (sid == "session:2") {
                                val tabLabel = if (connIndex == 1) "tab-2" else session2TabLabel
                                viewJson("session:2", "Two", "win:2", tabLabel, "block:2", rev)
                            } else {
                                viewJson("session:1", "One", "win:1", "tab-1", "block:1", rev)
                            }
                            respond(webSocket, id, body)
                        }

                        "com.superlogical.terminal.program_status" -> {
                            val block = payload.optString("block_id")
                            if (connIndex >= 2 && block == "block:1" && failBlock1StatusUnsupportedOnSecondConnect) {
                                webSocket.send(
                                    JSONObject()
                                        .put("type", "response")
                                        .put("id", id)
                                        .put(
                                            "error",
                                            JSONObject().put("code", "unsupported").put("message", "not terminal"),
                                        )
                                        .toString(),
                                )
                            } else {
                                val records = JSONArray()
                                if (block == "block:1") {
                                    records.put(JSONObject().put("id", "pi").put("app", "pi").put("state", "working"))
                                }
                                respond(webSocket, id, JSONObject().put("records", records))
                            }
                        }

                        "com.superlogical.terminal.pwd" -> {
                            respond(webSocket, id, JSONObject().put("pwd", "/tmp/work"))
                        }

                        "com.superlogical.terminal.process",
                        "com.superlogical.terminal.title",
                        -> respond(webSocket, id, JSONObject())

                        "client.keymap" -> respond(
                            webSocket,
                            id,
                            JSONObject().put("hash", "h1").put("actions", JSONArray()),
                        )

                        else -> respond(webSocket, id, JSONObject())
                    }
                }
            }
        }
    }

    private fun respond(ws: WebSocket, id: String, payload: JSONObject) {
        ws.send(JSONObject().put("type", "response").put("id", id).put("payload", payload).toString())
    }

    private fun viewJson(
        sid: String,
        label: String,
        winId: String,
        winLabel: String,
        blockId: String,
        revision: Long,
    ): JSONObject = JSONObject()
        .put("revision", revision)
        .put("session_id", sid)
        .put("label", label)
        .put("active_window_id", winId)
        .put(
            "windows",
            JSONArray().put(
                JSONObject()
                    .put("window_id", winId)
                    .put("label", winLabel)
                    .put("focused_block_id", blockId)
                    .put(
                        "layers",
                        JSONArray().put(
                            JSONObject().put(
                                "blocks",
                                JSONArray().put(
                                    JSONObject()
                                        .put("block_id", blockId)
                                        .put("label", "shell")
                                        .put("creator_name", "com.superlogical.terminal"),
                                ),
                            ),
                        ),
                    ),
            ),
        )

    override fun close() {
        runCatching { activeSocket?.cancel() }
        runCatching { server.shutdown() }
    }
}
