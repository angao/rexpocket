package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.utf8Size
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal const val TERMINAL_WRITE = "com.superlogical.terminal.write"
internal const val TERMINAL_INPUT_MODE = "com.superlogical.terminal.input_mode"
private const val CALL_TIMEOUT_MS = 20_000L
private const val MAX_RTT_SAMPLE_MS = 5_000L

private fun isRttSampleMethod(method: String): Boolean = when (method) {
    TERMINAL_WRITE,
    TERMINAL_INPUT_MODE,
    "session.list",
    "data.connect",
    "com.superlogical.terminal.program_status",
    -> true
    else -> false
}

private fun jsonEscapedUtf8Length(c: Char): Int = when {
    // AOSP org.json.JSONStringer escapes every '/' as '\/' unconditionally, unlike Maven org.json.
    c == '"' || c == '\\' || c == '/' || c == '\b' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' -> 2
    c < ' ' -> 6
    c.code in 0x0080..0x009F || c.code in 0x2000..0x20FF -> 6
    c.code <= 0x007F -> 1
    c.code <= 0x07FF -> 2
    else -> 3
}

private fun terminalChunkEnd(text: String, start: Int, budget: Int): Int {
    require(budget > 0) { "Rex's message limit is too small for a terminal write" }
    val remaining = text.length - start
    // Even a JSON Unicode escape takes at most six bytes per UTF-16 unit. Small writes need no scan.
    if (remaining <= budget / 6) return text.length
    var used = 0
    var i = start
    while (i < text.length) {
        val c = text[i]
        val step: Int
        val cost: Int
        if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
            step = 2
            cost = 4
        } else {
            step = 1
            cost = jsonEscapedUtf8Length(c)
        }
        if (used + cost > budget) break
        used += cost
        i += step
    }
    require(i > start) { "Rex's message limit is too small for the next terminal character" }
    return i
}

/**
 * What Rex records for this app, as `rex client ls` shows it: the app's name, and the build it
 * came from. The version is the app's own `BuildConfig.VERSION_NAME`, passed in because this
 * module is a plain JVM library that cannot see the Android build.
 */
data class ClientInfo(val name: String = "RexPocket", val version: String = "")

/**
 * One Rex control connection: WebSocket `GET /api/control`, subprotocol `rex.control.v1`.
 * Every message is one JSON object. See the server's `/llms.txt`.
 */
data class ControlEvent(val payload: JSONObject, val sequence: Long?)
internal data class ControlReply(val payload: JSONObject, val sequence: Long?)

private fun JSONObject.controlSequence(): Long? =
    optLong("seq", Long.MIN_VALUE).takeUnless { it == Long.MIN_VALUE }

class RexClient(
    private val http: OkHttpClient = defaultHttp(),
    private val connectTimeoutMs: Long = 12_000,
    /** The API revision asked for in the hello; Rex answers the highest it knows up to this one. */
    private val apiRevision: Int = SERVER_ACTIONS_API_REVISION,
    /** Why the transport itself failed, when OkHttp reduced it to "exhausted all routes". */
    private val transportFailure: () -> Throwable? = { null },
    /** Who Rex shows this connection as; the app passes its own build version. */
    private val client: ClientInfo = ClientInfo(),
) {
    private val ids = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val opened = CompletableDeferred<Welcome>()
    private val closed = AtomicBoolean(false)
    @Volatile private var socket: WebSocket? = null

    private val finished = CompletableDeferred<Throwable?>()
    private val _events = MutableSharedFlow<ControlEvent>(
        replay = 64,
        extraBufferCapacity = 256,
        // A dropped status event leaves a monitor silently stale. Reconnect and bootstrap instead.
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    val events: SharedFlow<ControlEvent> = _events

    suspend fun awaitClosed(): Throwable? = finished.await()

    @Volatile var welcome: Welcome? = null
        private set

    private val srttUs = AtomicLong(0L)
    @Volatile private var helloSentAtNs = 0L

    /** EWMA smoothed control-plane RTT in milliseconds; 0 until the first reply arrives. */
    val smoothedRttMs: Long
        get() {
            val us = srttUs.get()
            return if (us == 0L) 0L else (us + 500L) / 1_000L
        }

    private fun recordRttSample(sentAtNs: Long) {
        if (sentAtNs <= 0L) return
        val sampleUs = ((System.nanoTime() - sentAtNs) / 1_000L).coerceAtLeast(1_000L)
        if (sampleUs > MAX_RTT_SAMPLE_MS * 1_000L) return
        srttUs.updateAndGet { prev -> if (prev == 0L) sampleUs else (prev * 7L + sampleUs) / 8L }
    }

    suspend fun connect(endpoint: Endpoint, reconnectToken: String? = null): Welcome {
        val request = Request.Builder()
            .url(endpoint.ws("/api/control"))
            .header("Sec-WebSocket-Protocol", "rex.control.v1")
            .build()
        if (closed.get()) throw ConnectionDroppedException("Connection already closed", null)
        socket = http.newWebSocket(request, listener(reconnectToken))
        if (closed.get()) socket?.cancel()
        // withTimeout throws a CancellationException, which callers rightly pass through; a host
        // that never says hello is a failure to retry, not a cancellation.
        return try {
            withTimeoutOrNull(connectTimeoutMs) { opened.await() }
                ?: run {
                    socket?.cancel()
                    throw RexTimeoutException("No answer from Rex within ${connectTimeoutMs / 1000}s")
                }
        } catch (e: CancellationException) {
            socket?.cancel()
            throw e
        } catch (e: Exception) {
            throw e.explainedBy(transportFailure())
        }
    }

    suspend fun call(method: String, payload: JSONObject? = null, timeoutMs: Long = CALL_TIMEOUT_MS): JSONObject =
        callWithSequence(method, payload, timeoutMs).payload

    internal suspend fun callWithSequence(method: String, payload: JSONObject? = null, timeoutMs: Long = CALL_TIMEOUT_MS): ControlReply {
        val id = ids.incrementAndGet().toString()
        return awaitReply(id, method, request(id, method, payload), timeoutMs)
    }

    private fun request(id: String, method: String, payload: JSONObject?): JSONObject =
        JSONObject().put("type", "request").put("id", id).put("method", method).apply {
            if (payload != null) put("payload", payload)
        }

    /** The receiver limits the complete UTF-8 JSON message, including escaping and the request ID. */
    internal suspend fun writeTerminal(payload: JSONObject, text: String, stillCurrent: () -> Boolean = { true }) {
        val limit = checkNotNull(welcome).maxMessageBytes
        val args = payload.getJSONObject("args")
        args.put("data", "")
        val baseOverhead = request("", TERMINAL_WRITE, payload).toString().utf8Size().toInt()
        var start = 0
        while (start < text.length) {
            if (!stillCurrent()) throw NotReadyException("Terminal input was cancelled by navigation")
            val id = ids.incrementAndGet().toString()
            val budget = limit - baseOverhead - id.length
            val end = terminalChunkEnd(text, start, budget)
            val chunk = if (start == 0 && end == text.length) text else text.substring(start, end)
            args.put("data", chunk)
            val message = request(id, TERMINAL_WRITE, payload)
            if (!stillCurrent()) throw NotReadyException("Terminal input was cancelled by navigation")
            awaitReply(id, TERMINAL_WRITE, message, CALL_TIMEOUT_MS)
            start = end
        }
    }

    /** Splits [text] so each `block.event` paste JSON frame stays within [Welcome.maxMessageBytes]. */
    internal fun chunkPaste(template: JSONObject, text: String): List<String> {
        val limit = welcome?.maxMessageBytes ?: 65_536
        val baseOverhead = request("99999999", "block.event", template).toString().utf8Size().toInt()
        val budget = limit - baseOverhead
        require(budget > 0) { "Paste frame overhead ($baseOverhead) exceeds maxMessageBytes ($limit)" }
        if (text.length <= budget / 6) return listOf(text)
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            val end = terminalChunkEnd(text, start, budget)
            out.add(text.substring(start, end))
            start = end
        }
        return out
    }

    private suspend fun awaitReply(id: String, method: String, msg: JSONObject, timeoutMs: Long): ControlReply {
        if (closed.get()) throw ConnectionDroppedException("Connection closed", null)
        val ws = socket ?: throw IllegalStateException("Not connected to Rex")
        // Rex closes a connection whose first message is not the hello, so nothing else goes out
        // before its welcome. A connection that never opens fails this call the way it failed.
        if (!opened.isCompleted) {
            withTimeoutOrNull(timeoutMs) { opened.await() }
                ?: throw RexTimeoutException("$method got no answer within ${timeoutMs / 1000}s")
        }
        val waiter = CompletableDeferred<JSONObject>()
        pending[id] = waiter
        val sentAtNs = if (isRttSampleMethod(method)) System.nanoTime() else 0L
        if (closed.get() || !ws.send(msg.toString())) {
            pending.remove(id)
            // A connection that went away under a call is a drop, which the app says in its own
            // words; a socket that never opened is the failure that kept it from opening.
            throw closedError("The connection went away before the request was sent", null)
        }
        try {
            val response = withTimeoutOrNull(timeoutMs) { waiter.await() }
                ?: throw RexTimeoutException("$method got no answer within ${timeoutMs / 1000}s")
            recordRttSample(sentAtNs)
            if (response.has("error") && !response.isNull("error")) {
                val err = response.getJSONObject("error")
                throw RexCallException(
                    code = err.optString("code", "internal"),
                    status = err.optInt("status", 500),
                    message = err.optString("message", "request failed"),
                )
            }
            return ControlReply(response.optJSONObject("payload") ?: JSONObject(), response.controlSequence())
        } finally {
            pending.remove(id)
        }
    }

    fun close() {
        if (!fenceClose()) return
        finishClose()
    }

    fun isClosed(): Boolean = closed.get()

    internal fun fenceClose(): Boolean = closed.compareAndSet(false, true)

    internal fun finishClose() {
        socket?.close(1000, "bye")
        terminate(
            err = ConnectionDroppedException("Connection closed", null),
            openedErr = IllegalStateException("Connection closed"),
            finishErr = null,
        )
    }

    /** Stop an uncertain client without leaving its outgoing WebSocket queue active. */
    internal fun abort() {
        close()
        socket?.cancel()
    }

    private fun listener(reconnectToken: String?): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (closed.get()) {
                webSocket.cancel()
                return
            }
            val hello = JSONObject()
                .put("type", "hello")
                .put("api_revision", apiRevision)
                .put("api_min_revision", 0)
                .put(
                    "client",
                    JSONObject()
                        .put("kind", "app")
                        .put("platform", "android")
                        .put("name", client.name)
                        .put("version", client.version),
                )
            if (!reconnectToken.isNullOrBlank()) hello.put("reconnect_token", reconnectToken)
            helloSentAtNs = System.nanoTime()
            webSocket.send(hello.toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val obj = try {
                JSONObject(text)
            } catch (_: Exception) {
                return
            }
            when (obj.optString("type")) {
                "welcome" -> {
                    recordRttSample(helloSentAtNs)
                    val client = obj.optJSONObject("client")
                    val w = Welcome(
                        clientId = client?.optNullableString("id") ?: "",
                        reconnectToken = client?.optNullableString("reconnect_token"),
                        resumed = client?.optBoolean("resumed") ?: false,
                        apiRevision = obj.optInt("api_revision"),
                        maxMessageBytes = obj.optJSONObject("limits")?.optInt("max_message_bytes", 65_536) ?: 65_536,
                    )
                    welcome = w
                    if (!opened.isCompleted) opened.complete(w)
                }
                "response" -> {
                    val id = obj.optString("id")
                    pending.remove(id)?.complete(obj)
                }
                "event" -> {
                    val payload = obj.optJSONObject("payload") ?: return
                    if (!_events.tryEmit(ControlEvent(payload, obj.controlSequence()))) abort()
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            closed.set(true)
            terminate(closedError(reason.ifBlank { "Connection closed ($code)" }, null))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            closed.set(true)
            terminate(closedError(response?.message?.takeIf { it.isNotBlank() } ?: t.message ?: "Connection failed", t))
        }
    }

    /** A connection that was up dropped; one that never opened failed for [cause]'s reason. */
    private fun closedError(message: String, cause: Throwable?): Exception =
        if (welcome != null) ConnectionDroppedException(message, cause) else IllegalStateException(message, cause)

    private fun terminate(err: Throwable, openedErr: Throwable = err, finishErr: Throwable? = err) {
        failPending(err)
        if (!opened.isCompleted) opened.completeExceptionally(openedErr)
        if (!finished.isCompleted) finished.complete(finishErr)
    }

    private fun failPending(err: Throwable) {
        val left = pending.values.toList()
        pending.clear()
        left.forEach { if (!it.isCompleted) it.completeExceptionally(err) }
    }

    companion object {
        /**
         * [socksPort] is the loopback port of the app's own Tailscale inbound. OkHttp hands a SOCKS5
         * proxy the hostname unresolved, so a tailnet name is resolved by Tailscale itself.
         */
        fun defaultHttp(socksPort: Int = 0, base: OkHttpClient? = null): OkHttpClient =
            (base?.newBuilder() ?: OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = 32 }))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(30, TimeUnit.SECONDS)
                .apply {
                    if (socksPort > 0) {
                        proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                    } else {
                        proxy(null)
                    }
                }
                .build()

        /** A client whose sockets are exec channels on [tunnel], so Rex is reached over SSH. */
        fun forSsh(
            tunnel: SshTunnel,
            apiRevision: Int = SERVER_ACTIONS_API_REVISION,
            client: ClientInfo = ClientInfo(),
        ): RexClient =
            RexClient(
                tunnel.http(),
                apiRevision = apiRevision,
                transportFailure = { tunnel.lastFailure() },
                client = client,
            )
    }
}
