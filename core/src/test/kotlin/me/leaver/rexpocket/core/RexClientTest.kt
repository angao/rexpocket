package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy

class RexClientTest {
    @Test
    fun plainClientHasNoProxyAndRaisedPerHostLimit() {
        val client = RexClient.defaultHttp()
        assertNull(client.proxy)
        assertTrue(client.dispatcher.maxRequestsPerHost >= 32)
    }

    @Test
    fun chunkPastePreservesEscapedCharactersAndSurrogatePairs() {
        val client = RexClient()
        val template = JSONObject().put(
            "event",
            JSONObject().put("type", "paste").put("payload", JSONObject().put("text", "")),
        )
        // Mix ASCII, control chars (escaped as \u0001), slashes (escaped as \/), and surrogate-pair emoji.
        val text = ("a/\u0001\uD83D\uDE80").repeat(8_000)
        val chunks = client.chunkPaste(template, text)
        assertTrue("expected multiple chunks, got ${chunks.size}", chunks.size > 1)
        assertEquals(text, chunks.joinToString(""))
        for (chunk in chunks) {
            assertTrue("chunk ended with unpaired high surrogate", !Character.isHighSurrogate(chunk.last()))
            assertTrue("chunk started with unpaired low surrogate", !Character.isLowSurrogate(chunk.first()))
        }
    }

    @Test
    fun socksClientSendsTheHostnameToTheLocalInbound() {
        val proxy = RexClient.defaultHttp(10800).proxy
        assertEquals(Proxy.Type.SOCKS, proxy?.type())
        assertEquals("127.0.0.1", proxy?.address()?.let { (it as java.net.InetSocketAddress).address.hostAddress })
        assertEquals(10800, (proxy?.address() as java.net.InetSocketAddress).port)
    }

    /** `rex client ls` reads the version from the hello, so it has to be the build's own, not a constant. */
    @Test
    fun theHelloCarriesTheClientItWasGiven() = runBlocking {
        val hello = CompletableDeferred<JSONObject>()
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        hello.complete(JSONObject(text))
                    }

                    // Answer the client's close, or the server waits for this socket forever.
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }),
            )
            server.start()
            val client = RexClient(
                connectTimeoutMs = 5_000,
                clientVersion = "0.2.2",
            )
            // No welcome comes back, so the connect keeps waiting while its hello is read.
            val connecting = launch {
                try {
                    client.connect(Endpoint(server.hostName, server.port, plaintext = true))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The closed client fails the connect; the test only needs the hello.
                }
            }
            try {
                val message = withTimeout(5_000) { hello.await() }
                assertEquals("hello", message.getString("type"))
                assertEquals("RexPocket", message.getJSONObject("client").getString("name"))
                assertEquals("0.2.2", message.getJSONObject("client").getString("version"))
            } finally {
                client.close()
                connecting.cancelAndJoin()
            }
        }
    }

    @Test
    fun smoothedRttMeasuresLightweightCallsAndIgnoresSlowActions() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val msg = JSONObject(text)
                        if (msg.optString("type") == "hello") {
                            webSocket.send("""{"type":"welcome","client":{"id":"c1"}}""")
                            return
                        }
                        val method = msg.optString("method")
                        if (method == "client.action") Thread.sleep(250)
                        val reply = JSONObject()
                            .put("type", "response")
                            .put("id", msg.getString("id"))
                            .put("payload", JSONObject())
                        webSocket.send(reply.toString())
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }),
            )
            server.start()
            val client = RexClient(connectTimeoutMs = 5_000)
            try {
                client.connect(Endpoint(server.hostName, server.port, plaintext = true))
                val afterWelcome = client.smoothedRttMs
                assertTrue("expected welcome RTT sample > 0, got $afterWelcome", afterWelcome > 0L)
                // A slow interactive server action must not pollute the control-plane RTT estimate.
                client.call("client.action", JSONObject())
                assertEquals(afterWelcome, client.smoothedRttMs)
                // Lightweight RPCs still refresh the smoothed RTT.
                client.call("session.list", null)
                assertTrue(client.smoothedRttMs in 1L..80L)
                // Inbound frames mark the connection recently active so foreground resumes skip redundant probes.
                assertTrue(client.isRecentlyActive(5_000L))
                assertEquals(false, client.isRecentlyActive(0L))
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun foregroundResumeSkipsRedundantLivenessProbeWhenRecentlyActive() = runBlocking {
        val listCalls = java.util.concurrent.atomic.AtomicInteger()
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val msg = JSONObject(text)
                        if (msg.optString("type") == "hello") {
                            webSocket.send("""{"type":"welcome","client":{"id":"c1"}}""")
                            return
                        }
                        val id = msg.getString("id")
                        val payload = when (msg.optString("method")) {
                            "session.bootstrap" -> JSONObject().put(
                                "attach_all",
                                JSONObject().put("sessions", org.json.JSONArray()),
                            )

                            "session.list" -> {
                                listCalls.incrementAndGet()
                                JSONObject().put("sessions", org.json.JSONArray())
                            }

                            else -> JSONObject()
                        }
                        webSocket.send(
                            JSONObject()
                                .put("type", "response")
                                .put("id", id)
                                .put("payload", payload)
                                .toString(),
                        )
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                }),
            )
            server.start()
            val scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
            )
            val session = PocketSession(Endpoint(server.hostName, server.port, plaintext = true))
            try {
                session.start(scope)
                withTimeout(5_000) { session.awaitReady() }
                assertEquals(0, listCalls.get())
                // Brief background/foreground toggle right after live traffic skips redundant liveness RPC.
                session.setActive(false)
                session.setActive(true)
                kotlinx.coroutines.delay(150)
                assertEquals(0, listCalls.get())
            } finally {
                session.stop()
                scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
    }
}
