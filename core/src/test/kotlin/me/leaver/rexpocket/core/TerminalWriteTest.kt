package me.leaver.rexpocket.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class TerminalWriteTest {
    @Test
    fun longDictationFitsNegotiatedFramesAndFinishesBeforeTheNextKey() {
        val transcript = "É🌒中文\n\t\u0001\\\"</>".repeat(5_000)
        val writes = CopyOnWriteArrayList<String>()
        val targets = CopyOnWriteArrayList<Pair<String, String>>()
        withSession(onRequest = { message, _ ->
            val payload = message.getJSONObject("payload")
            when (message.getString("method")) {
                TERMINAL_WRITE -> {
                    targets += payload.getString("session_id") to payload.getString("block_id")
                    writes += payload.getJSONObject("args").getString("data")
                }
                "client.key" -> writes += "<Enter>"
            }
        }) { session ->
            val first = session.writeBytesAwaitable("prefix ".toByteArray())
            val last = session.writeBytesAwaitable(transcript.toByteArray())
            session.writeBytesTo("previous session", "previous pane", "!".toByteArray())
            session.sendKey("enter")
            first.await()
            last.await()
        }
        assertTrue(writes.size > 3)
        assertEquals("prefix $transcript!<Enter>", writes.joinToString(""))
        assertEquals(setOf("s" to "b"), targets.dropLast(1).toSet())
        assertEquals("previous session" to "previous pane", targets.last())
    }

    @Test
    fun aRejectedChunkStopsThatWriteWithoutReplayingItsPrefix() {
        val received = CopyOnWriteArrayList<String>()
        withSession(onRequest = { message, reply ->
            if (message.getString("method") == TERMINAL_WRITE) {
                received += message.getJSONObject("payload").getJSONObject("args").getString("data")
                if (received.size == 2) reply.put("error", JSONObject().put("message", "pane closed"))
            }
        }) { session ->
            val error = runCatching { session.sendText("a".repeat(12_000)) }.exceptionOrNull()
            assertTrue(error is RexCallException)
            assertEquals("pane closed", error?.message)
            session.sendText("next write")
        }
        assertEquals(3, received.size)
        assertEquals("next write", received.last())
    }

    @Test
    fun reconnectBuffersAndReplaysInputInOrderBeforeLiveWrites() = runBlocking {
        val writes = CopyOnWriteArrayList<String>()
        val firstSocket = CompletableDeferred<WebSocket>()
        val allowSecondConnect = CompletableDeferred<Unit>()
        val connections = AtomicInteger(0)
        val bootstrapPayload = JSONObject("""{
            "selected_session":{"view":{"session_id":"s","active_window_id":"w","windows":[
              {"window_id":"w","focused_block_id":"b","layers":[{"blocks":[{"block_id":"b"}]}]}]}}
        }""")
        fun listener(connIndex: Int) = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                if (connIndex == 1) firstSocket.complete(webSocket)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = JSONObject(text)
                if (message.getString("type") == "hello") {
                    if (connIndex == 2) runBlocking { allowSecondConnect.await() }
                    val resumed = connIndex > 1
                    webSocket.send(
                        """{"type":"welcome","client":{"id":"c$connIndex","reconnect_token":"tok-1","resumed":$resumed},"limits":{"max_message_bytes":65536}}""",
                    )
                    return
                }
                val reply = JSONObject().put("type", "response").put("id", message.getString("id"))
                when (message.getString("method")) {
                    "session.bootstrap" -> reply.put("payload", bootstrapPayload)
                    TERMINAL_WRITE -> writes += message.getJSONObject("payload").getJSONObject("args").getString("data")
                }
                webSocket.send(reply.toString())
            }
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(listener(1)).setHeader("Sec-WebSocket-Protocol", "rex.control.v1"))
            server.enqueue(MockResponse().withWebSocketUpgrade(listener(2)).setHeader("Sec-WebSocket-Protocol", "rex.control.v1"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(Endpoint(server.hostName, server.port, plaintext = true)) {
                connections.incrementAndGet()
                RexClient()
            }
            try {
                withTimeout(15_000) {
                    session.start(scope)
                    session.awaitReady()
                    firstSocket.await().close(1001, "drop")
                    session.state.first { it.phase == Phase.Reconnecting || it.phase == Phase.Connecting }
                    // Simulates watchPane releasing on drop without leaving the terminal.
                    session.deactivateTerminal(clearBuffered = false)
                    assertTrue(session.tryBufferInput("s", "b", "abc".toByteArray()))
                    allowSecondConnect.complete(Unit)
                    session.state.first { it.phase == Phase.Live && it.resumed }
                    session.writeBytesAwaitable("def".toByteArray()).await()
                }
            } finally {
                session.stop()
                scope.cancel()
            }
        }
        assertEquals("abcdef", writes.joinToString(""))
    }

    @Test
    fun terminalEchoEnabledReadsPtyInputMode() {
        var modeReply: JSONObject? = JSONObject().put("echo", false)
        withSession(onRequest = { message, reply ->
            if (message.getString("method") == TERMINAL_INPUT_MODE) {
                modeReply?.let { reply.put("payload", it) }
            }
        }) { session ->
            assertEquals(false, session.terminalEchoEnabled("s", "b"))
            modeReply = JSONObject().put("echo", true)
            assertEquals(true, session.terminalEchoEnabled("s", "b"))
            modeReply = JSONObject()
            assertNull(session.terminalEchoEnabled("s", "b"))
        }
    }

    private fun withSession(onRequest: (JSONObject, JSONObject) -> Unit, test: suspend (PocketSession) -> Unit) = runBlocking {
        val limit = 2048
        MockWebServer().use { server ->
            val listener = object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val message = JSONObject(text)
                    if (message.getString("type") == "hello") {
                        webSocket.send("""{"type":"welcome","limits":{"max_message_bytes":$limit}}""")
                        return
                    }
                    val reply = JSONObject().put("type", "response").put("id", message.getString("id"))
                    if (text.toByteArray().size > limit) {
                        reply.put("error", JSONObject().put("message", "frame exceeds $limit bytes"))
                    } else if (message.getString("method") == "session.bootstrap") {
                        reply.put("payload", JSONObject("""{
                            "selected_session":{"view":{"session_id":"s","active_window_id":"w","windows":[
                              {"window_id":"w","focused_block_id":"b","layers":[{"blocks":[{"block_id":"b"}]}]}]}}
                        }"""))
                    } else {
                        onRequest(message, reply)
                    }
                    webSocket.send(reply.toString())
                }
            }
            server.enqueue(MockResponse().withWebSocketUpgrade(listener).setHeader("Sec-WebSocket-Protocol", "rex.control.v1"))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(Endpoint(server.hostName, server.port, plaintext = true))
            try {
                withTimeout(15_000) {
                    session.start(scope)
                    session.awaitReady()
                    test(session)
                }
            } finally {
                session.stop()
                scope.cancel()
            }
        }
    }
}
