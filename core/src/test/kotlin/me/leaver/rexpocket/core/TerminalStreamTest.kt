package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The terminal stream against a real Rex: a snapshot of the pane, then its output as it comes. */
class TerminalStreamTest {
    @Test
    fun theStreamStartsWithASnapshotAndThenCarriesOutput() {
        val endpoint = Endpoint(
            System.getenv("REX_TEST_HOST")?.takeIf { it.isNotBlank() } ?: "127.0.0.1",
            System.getenv("REX_TEST_PORT")?.toIntOrNull() ?: 7297,
            plaintext = true,
        )
        assumeTrue("rex on ${endpoint.host}:${endpoint.port}", portOpen(endpoint.host, endpoint.port))
        runBlocking {
            val control = RexClient()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var sessionId: String? = null
            try {
                control.connect(endpoint)
                control.call("session.bootstrap", JSONObject().put("event_scope", "session"))
                val created = control.call(
                    "session.create",
                    JSONObject().put("label", "rexpocket-stream-" + System.currentTimeMillis()).put(
                        "initial_windows",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "layout",
                                JSONObject().put("block", JSONObject().put("flavor", "com.superlogical.terminal.shell"))
                            ),
                        ),
                    ),
                )
                sessionId = created.getString("session_id")
                val view = parseView(
                    control.call("session.attach", JSONObject().put("session_id", sessionId)).getJSONObject("view")
                )
                val block = view.focusedBlock()!!.id

                val stream = TerminalStream(endpoint, { RexClient.defaultHttp() }) {
                    control.call(
                        "data.connect",
                        JSONObject()
                            .put("session_id", sessionId)
                            .put("block_id", block)
                            .put("data_ref_id", "terminal")
                            .put("subprotocol", TerminalStream.PROTOCOL),
                    ).getString("ticket")
                }
                val snapshot = java.io.ByteArrayOutputStream()
                val output = StringBuilder()
                scope.launch {
                    stream.feeds().collect { feed ->
                        when (feed) {
                            is TerminalFeed.Snapshot -> synchronized(snapshot) { snapshot.write(feed.bytes) }
                            is TerminalFeed.Output -> synchronized(output) { output.append(feed.bytes.decodeToString()) }
                            is TerminalFeed.Resize -> Unit
                        }
                    }
                }
                withTimeout(10_000) {
                    while (synchronized(snapshot) { snapshot.size() < 8 }) delay(50)
                }
                val prefix = synchronized(snapshot) { snapshot.toByteArray().decodeToString(0, 8) }
                assertTrue("stream did not start with GHOSTSNP: $prefix", prefix == "GHOSTSNP")

                val token = "stream-ok-" + System.nanoTime()
                control.call(
                    "com.superlogical.terminal.write",
                    JSONObject().put("session_id", sessionId).put("block_id", block)
                        .put("args", JSONObject().put("data", "printf '$token\\n'\n")),
                )
                withTimeout(10_000) {
                    while (!synchronized(output) { output.contains(token) }) delay(50)
                }
            } finally {
                sessionId?.let {
                    runCatching {
                        control.call("session.attach", JSONObject().put("session_id", it))
                        control.call("session.destroy", JSONObject().put("session_id", it))
                    }
                }
                control.close()
                scope.cancel()
            }
        }
    }

    /**
     * A connection that failed leaves its own close behind. The next connection must not take that
     * close for its own, or every reconnect cancels the one after it and the pane never shows.
     */
    @Test
    fun aFailedConnectionDoesNotEndTheNextOne() {
        val endpoint = Endpoint(
            System.getenv("REX_TEST_HOST")?.takeIf { it.isNotBlank() } ?: "127.0.0.1",
            System.getenv("REX_TEST_PORT")?.toIntOrNull() ?: 7297,
            plaintext = true,
        )
        assumeTrue("rex on ${endpoint.host}:${endpoint.port}", portOpen(endpoint.host, endpoint.port))
        runBlocking {
            val control = RexClient()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            var sessionId: String? = null
            try {
                control.connect(endpoint)
                control.call("session.bootstrap", JSONObject().put("event_scope", "session"))
                val created = control.call(
                    "session.create",
                    JSONObject().put("label", "rexpocket-stale-" + System.currentTimeMillis()).put(
                        "initial_windows",
                        org.json.JSONArray().put(
                            JSONObject().put(
                                "layout",
                                JSONObject().put("block", JSONObject().put("flavor", "com.superlogical.terminal.shell"))
                            ),
                        ),
                    ),
                )
                sessionId = created.getString("session_id")
                val view = parseView(
                    control.call("session.attach", JSONObject().put("session_id", sessionId)).getJSONObject("view")
                )
                val block = view.focusedBlock()!!.id

                val tickets = AtomicInteger()
                val drops = AtomicInteger()
                val trace: (String) -> Unit = {
                    if (it.startsWith("stream dropped") || it.startsWith("stream failed")) drops.incrementAndGet()
                }
                val stream = TerminalStream(endpoint, { RexClient.defaultHttp() }, trace) {
                    // The first ticket is one Rex never issued, so that connection is refused.
                    if (tickets.getAndIncrement() == 0) {
                        Base64.getUrlEncoder().encodeToString(ByteArray(16) { 7 })
                    } else {
                        control.call(
                            "data.connect",
                            JSONObject()
                                .put("session_id", sessionId)
                                .put("block_id", block)
                                .put("data_ref_id", "terminal")
                                .put("subprotocol", TerminalStream.PROTOCOL),
                        ).getString("ticket")
                    }
                }
                val output = StringBuilder()
                scope.launch {
                    stream.feeds().collect { feed ->
                        if (feed is TerminalFeed.Output) synchronized(output) { output.append(feed.bytes.decodeToString()) }
                    }
                }
                withTimeout(10_000) { while (tickets.get() < 2) delay(50) }
                delay(1_500)
                val token = "stale-ok-" + System.nanoTime()
                control.call(
                    "com.superlogical.terminal.write",
                    JSONObject().put("session_id", sessionId).put("block_id", block)
                        .put("args", JSONObject().put("data", "printf '$token\\n'\n")),
                )
                withTimeout(10_000) {
                    while (!synchronized(output) { output.contains(token) }) delay(50)
                }
                assertEquals("the stream kept reconnecting", 0, drops.get())
                assertEquals("tickets asked for", 2, tickets.get())
                stream.close()
            } finally {
                sessionId?.let {
                    runCatching {
                        control.call("session.attach", JSONObject().put("session_id", it))
                        control.call("session.destroy", JSONObject().put("session_id", it))
                    }
                }
                control.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun longOfflineRequestsFreshHelloInsteadOfResume() = runBlocking {
        val opcodes = CopyOnWriteArrayList<Int>()
        val secondHandshake = CompletableDeferred<Unit>()
        val clock = AtomicLong(1_000_000_000L)
        fun welcomeFrame(): ByteString {
            val out = ByteArray(32)
            out[0] = 0x81.toByte()
            for (i in 1..16) out[i] = i.toByte()
            return out.toByteString()
        }

        fun listener(conn: Int) = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                opcodes += bytes[0].toInt() and 0xFF
                webSocket.send(welcomeFrame())
                if (conn == 1) {
                    // Send a few stream bytes so received > 0, then drop.
                    webSocket.send(ByteArray(8) { 0 }.toByteString())
                    webSocket.close(1001, "gone")
                } else {
                    secondHandshake.complete(Unit)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(listener(1))
                    .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
            )
            server.enqueue(
                MockResponse().withWebSocketUpgrade(listener(2))
                    .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
            )
            val tickets = AtomicInteger(0)
            var dropped = false
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
                trace = { line ->
                    if (line.startsWith("stream dropped")) dropped = true
                },
            ) {
                tickets.incrementAndGet()
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 5 })
            }.apply {
                clockNs = {
                    if (dropped) clock.addAndGet(30_000_000_000L) else clock.get()
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val job = scope.launch { runCatching { stream.feeds().collect { } } }
            try {
                withTimeout(10_000) { secondHandshake.await() }
                assertEquals(listOf(0x01, 0x01), opcodes)
                assertEquals(2, tickets.get())
            } finally {
                stream.close()
                job.cancel()
                scope.cancel()
            }
        }
    }

    @Test
    fun resumePreservesBufferedSnapshotAndApcAcrossReconnect() = runBlocking {
        val token = ByteArray(16) { (it + 3).toByte() }
        val nonce = 42uL
        val snapshot = ByteArray(20).apply {
            "GHOSTSNP".toByteArray().copyInto(this, 0)
            this[8] = 1
            // 10-byte header + 10-byte TAG_FINISH (6) zero-payload record -> 20 bytes total
            this[10] = 6
        }
        val resizeApc = "\u001b_rex1;$nonce;{\"type\":\"resize\",\"cols\":90,\"rows\":30}\u001b\\".toByteArray()
        val firstChunk = snapshot.copyOfRange(0, 12)
        val secondChunk = snapshot.copyOfRange(12, snapshot.size) + resizeApc.copyOfRange(0, 15)
        val thirdChunk = resizeApc.copyOfRange(15, resizeApc.size) + "ok".toByteArray()
        val full = firstChunk + secondChunk + thirdChunk

        fun welcomePacket(): ByteString {
            val out = ByteArray(32)
            out[0] = 0x81.toByte()
            token.copyInto(out, 1)
            out[24] = nonce.toByte()
            return out.toByteString()
        }

        fun listener(conn: Int) = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(welcomePacket())
                when (conn) {
                    1 -> {
                        webSocket.send(firstChunk.toByteString())
                        webSocket.close(1011, "drop mid-snapshot")
                    }

                    2 -> {
                        webSocket.send(secondChunk.toByteString())
                        webSocket.close(1011, "drop mid-apc")
                    }

                    else -> {
                        webSocket.send(thirdChunk.toByteString())
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }

        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().withWebSocketUpgrade(listener(1))
                    .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
            )
            server.enqueue(
                MockResponse().withWebSocketUpgrade(listener(2))
                    .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
            )
            server.enqueue(
                MockResponse().withWebSocketUpgrade(listener(3))
                    .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
            )
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 9 })
            }
            val collected = mutableListOf<TerminalFeed>()
            try {
                withTimeout(10_000) {
                    stream.feeds().collect { feed ->
                        collected += feed
                        if (feed is TerminalFeed.Output && feed.bytes.decodeToString() == "ok") {
                            stream.close()
                        }
                    }
                }
            } finally {
                stream.close()
            }
            val snapshotPieces = collected.takeWhile { it is TerminalFeed.Snapshot }
                .map { it as TerminalFeed.Snapshot }
            assertTrue(snapshotPieces.isNotEmpty())
            assertTrue(snapshotPieces.first().start)
            assertTrue(snapshotPieces.last().end)
            assertEquals(snapshot.size, snapshotPieces.sumOf { it.bytes.size })
            val tail = collected.drop(snapshotPieces.size)
            assertEquals(2, tail.size)
            assertEquals(TerminalFeed.Resize(90, 30), tail[0])
            assertEquals("ok", (tail[1] as TerminalFeed.Output).bytes.decodeToString())
            assertEquals(full.size, snapshot.size + resizeApc.size + 2)
        }
    }

    @Test
    fun emptyCloseAfterWelcomeEventuallyHitsMaxAttempts() = runBlocking {
        val welcome = ByteArray(32).apply { this[0] = 0x81.toByte() }.toByteString()
        fun listener() = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(welcome)
                webSocket.close(1011, "empty drop")
            }
        }
        MockWebServer().use { server ->
            repeat(8) {
                server.enqueue(
                    MockResponse().withWebSocketUpgrade(listener())
                        .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL)
                )
            }
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 1 })
            }
            var failed = false
            try {
                withTimeout(15_000) {
                    stream.feeds().collect { }
                }
            } catch (_: Exception) {
                failed = true
            } finally {
                stream.close()
            }
            assertTrue("expected stream to stop after MAX_ATTEMPTS", failed)
        }
    }

    @Test
    fun overflowForcesFreshRestartWithoutResuming() = runBlocking {
        val token = ByteArray(16) { 9 }
        val welcome = ByteArray(32).apply {
            this[0] = 0x81.toByte()
            token.copyInto(this, 1)
        }.toByteString()
        val snapshot = ByteArray(20).apply {
            "GHOSTSNP".toByteArray().copyInto(this, 0)
            this[8] = 1
            this[10] = 6
        }
        val opcodes = CopyOnWriteArrayList<Int>()
        val tickets = AtomicInteger(0)
        val firstDelivered = CompletableDeferred<Unit>()
        val burstSent = CompletableDeferred<Unit>()
        val freshOutput = CompletableDeferred<Unit>()

        fun listener(conn: Int) = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                opcodes += bytes[0].toInt() and 0xff
                webSocket.send(welcome)
                if (conn == 1) {
                    webSocket.send(snapshot.toByteString())
                    Thread {
                        runCatching {
                            runBlocking { withTimeout(5_000) { firstDelivered.await() } }
                            // Exceed maxQueuedFrames = 2 while the collector is blocked.
                            repeat(6) { idx -> webSocket.send("frame-$idx".toByteArray().toByteString()) }
                            burstSent.complete(Unit)
                        }
                    }.start()
                } else {
                    webSocket.send((snapshot + "fresh".toByteArray()).toByteString())
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }

        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(listener(1)).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            server.enqueue(MockResponse().withWebSocketUpgrade(listener(2)).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                tickets.incrementAndGet()
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 2 })
            }.apply {
                maxQueuedFrames = 2
            }
            val outputs = CopyOnWriteArrayList<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val job = scope.launch {
                stream.feeds().collect { feed ->
                    if (feed is TerminalFeed.Snapshot && firstDelivered.complete(Unit)) {
                        withTimeout(5_000) { burstSent.await() }
                        delay(100)
                    } else if (feed is TerminalFeed.Output) {
                        val s = feed.bytes.decodeToString()
                        outputs += s
                        if (s == "fresh") freshOutput.complete(Unit)
                    }
                }
            }
            try {
                withTimeout(10_000) { freshOutput.await() }
                assertEquals("overflow must reconnect with HELLO (0x01), not RESUME (0x02)", listOf(0x01, 0x01), opcodes)
                assertEquals(2, tickets.get())
                assertEquals(listOf("fresh"), outputs)
            } finally {
                stream.close()
                job.cancel()
                scope.cancel()
            }
        }
    }

    @Test
    fun externalCollectorCancellationPropagatesWithoutRestarting() = runBlocking {
        val welcome = ByteArray(32).apply {
            this[0] = 0x81.toByte()
            ByteArray(16) { 7 }.copyInto(this, 1)
        }.toByteString()
        val snapshot = ByteArray(20).apply {
            "GHOSTSNP".toByteArray().copyInto(this, 0)
            this[8] = 1
            this[10] = 6
        }
        val tickets = AtomicInteger(0)
        val firstDelivered = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(welcome)
                webSocket.send(snapshot.toByteString())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(listener).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            server.enqueue(MockResponse().withWebSocketUpgrade(listener).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                tickets.incrementAndGet()
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 4 })
            }
            val caught = CompletableDeferred<Throwable?>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val job = scope.launch {
                try {
                    stream.feeds().collect { feed ->
                        if (feed is TerminalFeed.Snapshot) firstDelivered.complete(Unit)
                    }
                    caught.complete(null)
                } catch (e: Throwable) {
                    caught.complete(e)
                    throw e
                }
            }
            try {
                withTimeout(10_000) { firstDelivered.await() }
                // Wait briefly so the producer is parked inside `for (frame in socket.frames)`.
                delay(50)
                job.cancelAndJoin()
                val error = withTimeout(5_000) { caught.await() }
                assertTrue("expected CancellationException, got $error", error is CancellationException)
                assertTrue(job.isCancelled)
                delay(450)
                assertEquals("external cancellation must not restart the stream", 1, tickets.get())
            } finally {
                stream.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun overflowFollowedByCollectorCancellationDoesNotRestart() = runBlocking {
        val welcome = ByteArray(32).apply {
            this[0] = 0x81.toByte()
            ByteArray(16) { 8 }.copyInto(this, 1)
        }.toByteString()
        val snapshot = ByteArray(20).apply {
            "GHOSTSNP".toByteArray().copyInto(this, 0)
            this[8] = 1
            this[10] = 6
        }
        val tickets = AtomicInteger(0)
        val firstDelivered = CompletableDeferred<Unit>()
        val burstSent = CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(welcome)
                webSocket.send(snapshot.toByteString())
                Thread {
                    runCatching {
                        runBlocking { withTimeout(5_000) { firstDelivered.await() } }
                        repeat(6) { idx -> webSocket.send("frame-$idx".toByteArray().toByteString()) }
                        burstSent.complete(Unit)
                    }
                }.start()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(listener).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            server.enqueue(MockResponse().withWebSocketUpgrade(listener).setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL))
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                tickets.incrementAndGet()
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 6 })
            }.apply {
                maxQueuedFrames = 2
            }
            val caught = CompletableDeferred<Throwable?>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val job = scope.launch {
                try {
                    stream.feeds().collect { feed ->
                        if (feed is TerminalFeed.Snapshot) {
                            firstDelivered.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        }
                    }
                    caught.complete(null)
                } catch (e: Throwable) {
                    caught.complete(e)
                    throw e
                }
            }
            try {
                withTimeout(10_000) { burstSent.await() }
                // Cancel before the 300ms overflow backoff elapses.
                delay(50)
                job.cancelAndJoin()
                val error = withTimeout(5_000) { caught.await() }
                assertTrue("expected CancellationException, got $error", error is CancellationException)
                assertTrue(job.isCancelled)
                delay(450)
                assertEquals("cancelled collector must not reconnect after overflow", 1, tickets.get())
            } finally {
                stream.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun deterministicOversizedSnapshotTerminatesAfterMaxAttempts() = runBlocking {
        val welcome = ByteArray(32).apply {
            this[0] = 0x81.toByte()
            ByteArray(16) { 9 }.copyInto(this, 1)
        }.toByteString()
        val magicPrefix = ("GHOSTSNP".toByteArray() + byteArrayOf(1, 0)).toByteString()
        // Record header with payload = 0xFFFFFFFF (4 GiB) sent on a second frame.
        val corruptHeader = byteArrayOf(1, 0, -1, -1, -1, -1, 0, 0, 0, 0).toByteString()
        val tickets = AtomicInteger(0)
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                webSocket.send(welcome)
                webSocket.send(magicPrefix)
                webSocket.send(corruptHeader)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }
        }
        MockWebServer().use { server ->
            repeat(8) {
                server.enqueue(
                    MockResponse().withWebSocketUpgrade(listener)
                        .setHeader("Sec-WebSocket-Protocol", TerminalStream.PROTOCOL),
                )
            }
            val stream = TerminalStream(
                Endpoint(server.hostName, server.port, plaintext = true),
                { RexClient.defaultHttp() },
            ) {
                tickets.incrementAndGet()
                Base64.getUrlEncoder().encodeToString(ByteArray(16) { 7 })
            }
            try {
                val error = withTimeout(15_000) {
                    runCatching { stream.feeds().collect {} }.exceptionOrNull()
                }
                assertTrue("expected DroppedStream, got $error", error is DroppedStream)
                // Initial attempt + MAX_ATTEMPTS (5) retries = 6 total tickets, never an infinite loop.
                assertEquals(6, tickets.get())
            } finally {
                stream.close()
            }
        }
    }

    private fun portOpen(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 800); true }
    } catch (_: Exception) {
        false
    }
}
