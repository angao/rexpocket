package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.EmptyCoroutineContext

/**
 * One terminal's bytes from Rex: a WebSocket on `/api/data` carrying a `GHOSTSNP` snapshot of the
 * pane and then its output as it comes. Typing still goes over the control connection; bytes only
 * flow this way.
 *
 * A connection that drops is resumed from the last byte handed over, so nothing is lost or shown
 * twice; when Rex cannot resume it, the stream starts over with a new snapshot. [ticket] asks the
 * control connection for the one-time ticket a new stream needs.
 */
class TerminalStream(
    private val endpoint: Endpoint,
    private val httpFactory: () -> OkHttpClient,
    /** Diagnostics: each connection, how its handshake went and why it ended. */
    private val trace: (String) -> Unit = {},
    private val ticket: suspend () -> String,
) {
    /** Stream bytes handed over so far: what a RESUME tells Rex it does not need again. */
    @Volatile private var received = 0L
    @Volatile private var resumeToken: ByteString? = null
    @Volatile private var disconnectedAtNs = 0L
    @Volatile private var active: WebSocket? = null
    @Volatile private var stopped = false
    internal var clockNs: () -> Long = System::nanoTime
    internal var maxQueuedBytes: Long = MAX_QUEUED_BYTES
    internal var maxQueuedFrames: Int = MAX_QUEUED_FRAMES

    /** Wakes a wait between attempts, and cuts an attempt short; see [retryNow]. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * Starts the next attempt now. An attempt still trying to open is abandoned: it was started
     * when the network may have been cut, and a dial that went nowhere waits out its whole timeout.
     * A stream that is flowing is left alone.
     */
    fun retryNow() {
        wake.trySend(Unit)
    }

    /**
     * Drops the connection that is flowing and resumes at once from the last byte handed over: the
     * network under it went away, and a socket on a vanished network looks open until a ping goes
     * unanswered, half a minute later. Nothing is lost or shown twice.
     */
    fun reconnectNow() {
        cancelSocket(active)
        wake.trySend(Unit)
    }

    private fun cancelSocket(ws: WebSocket?) {
        if (ws == null) return
        Dispatchers.IO.dispatch(EmptyCoroutineContext) { ws.cancel() }
    }

    /**
     * The pane's bytes in order, for as long as this flow is collected. Decoding runs off the main
     * thread: a snapshot can be megabytes, and its pieces arrive in whatever size the network made.
     */
    fun feeds(): Flow<TerminalFeed> = flow {
        var attempt = 0
        var decoder: StreamDecoder? = null
        while (!stopped) {
            val openedAt = clockNs()
            // Anything left from an earlier wake belongs to an attempt that has ended.
            wake.tryReceive()
            val socket = try {
                val opened = java.util.concurrent.atomic.AtomicReference<Connected?>(null)
                coroutineScope {
                    val opening = async { open().also { opened.set(it) } }
                    val woken = launch { wake.receive(); opening.cancel(Retried()) }
                    try {
                        opening.await()
                    } catch (e: Throwable) {
                        opened.getAndSet(null)?.let { orphan ->
                            orphan.frames.cancel()
                            if (stopped) orphan.webSocket.close(CLOSE_NORMAL, "bye") else cancelSocket(orphan.webSocket)
                            active = null
                        }
                        throw e
                    } finally {
                        woken.cancel()
                    }
                }
            } catch (_: StreamClosed) {
                return@flow
            } catch (e: Retried) {
                trace("stream open abandoned after ${elapsed(openedAt)}ms: trying again now")
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: DroppedStream) {
                trace("stream open failed after ${elapsed(openedAt)}ms: DroppedStream: ${e.message}")
                if (stopped) return@flow
                if (e.fatal || ++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
                continue
            } catch (e: RexCallException) {
                trace("stream open failed after ${elapsed(openedAt)}ms: RexCallException: ${e.code} ${e.message}")
                if (stopped) return@flow
                if (e.code == "not_found" || e.code == "session_not_found" || ++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
                continue
            } catch (e: Exception) {
                trace("stream open failed after ${elapsed(openedAt)}ms: ${e.javaClass.simpleName}: ${e.message}")
                if (stopped) return@flow
                if (++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
                continue
            }
            resumeToken = socket.token
            disconnectedAtNs = 0L
            trace("stream open after ${elapsed(openedAt)}ms (resumed at $received)")
            val existing = decoder
            val activeDecoder = if (received == 0L || existing == null) {
                StreamDecoder(socket.nonce).also { decoder = it }
            } else {
                existing.apply { updateNonce(socket.nonce) }
            }
            try {
                try {
                    for (frame in socket.frames) {
                        if (socket.overflowed.get()) {
                            throw DroppedStream("Terminal stream buffer overflow", restart = true)
                        }
                        when (frame) {
                            is Frame.Bytes -> {
                                socket.queuedBytes.addAndGet(-frame.bytes.size.toLong())
                                socket.queuedFrames.decrementAndGet()
                                // A stream that carries bytes is a stream that worked: what failed
                                // before it must not count against how often this one may start over.
                                attempt = 0
                                received += frame.bytes.size
                                for (feed in activeDecoder.feed(frame.bytes)) emit(feed)
                            }
                            is Frame.Closed -> throw frame.cause ?: DroppedStream("The terminal stream ended")
                        }
                    }
                } catch (e: CancellationException) {
                    // frames.cancel() on overflow cancels the channel with a CancellationException
                    // while this collector coroutine itself is still active.
                    if (!socket.overflowed.get() || !currentCoroutineContext().isActive) throw e
                }
                if (socket.overflowed.get()) {
                    throw DroppedStream("Terminal stream buffer overflow", restart = true)
                }
            } catch (e: CancellationException) {
                // The screen stopped collecting: not a failure, and not worth reconnecting.
                throw e
            } catch (e: DroppedStream) {
                trace("stream dropped after ${elapsed(openedAt)}ms at $received bytes: ${e.message}")
                if (stopped) return@flow
                if (e.restart) {
                    resumeToken = null
                    received = 0L
                }
                if (e.fatal) throw e
                if (disconnectedAtNs == 0L && received > 0L) disconnectedAtNs = clockNs()
                if (++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
            } catch (e: Exception) {
                trace("stream failed after ${elapsed(openedAt)}ms at $received bytes: ${e.javaClass.simpleName}: ${e.message}")
                if (stopped) return@flow
                if (disconnectedAtNs == 0L && received > 0L) disconnectedAtNs = clockNs()
                if (++attempt > MAX_ATTEMPTS) throw e
                // A drop asked for by reconnectNow is retried at once: its wake is still pending.
                pause(backoff(attempt))
            } finally {
                // Cancel frames first so queued buffers are dropped immediately.
                socket.frames.cancel()
                // A deliberate stop ends the stream; a drop keeps it waiting for a resume.
                if (stopped) socket.webSocket.close(CLOSE_NORMAL, "bye") else cancelSocket(socket.webSocket)
                active = null
            }
        }
    }.flowOn(Dispatchers.Default)

    fun close() {
        stopped = true
        active?.close(CLOSE_NORMAL, "bye")
        wake.trySend(Unit)
    }

    /** Waits [ms] between attempts, or until [retryNow]. */
    private suspend fun pause(ms: Long) {
        withTimeoutOrNull(ms) { wake.receive() }
    }

    /** An attempt given up for a fresh one, not a failure of the stream. */
    private class Retried : CancellationException("retrying now")

    /** Deliberate close while opening; ends [feeds] normally instead of cancelling its collector. */
    private class StreamClosed : CancellationException("Terminal stream closed")

    /** Opens one connection and waits for its WELCOME. */
    private suspend fun open(): Connected {
        if (stopped) throw StreamClosed()
        val hello = handshake()
        if (stopped) throw StreamClosed()
        val welcome = CompletableDeferred<Connected>()
        // Unbounded channel guarded by strict byte + frame counters so OkHttp's reader thread never
        // blocks inside runBlocking (which would stall WebSocket Pong reading and trigger ping timeouts).
        val frames = Channel<Frame>(Channel.UNLIMITED)
        val queuedBytes = AtomicLong(0L)
        val queuedFrames = AtomicInteger(0)
        val overflowed = AtomicBoolean(false)
        val request = Request.Builder()
            .url(endpoint.ws("/api/data"))
            .header("Sec-WebSocket-Protocol", PROTOCOL)
            .build()
        val ws = httpFactory().newWebSocket(request, listener(hello, welcome, frames, queuedBytes, queuedFrames, overflowed))
        active = ws
        if (stopped) {
            frames.cancel()
            ws.close(CLOSE_NORMAL, "bye")
            active = null
            throw StreamClosed()
        }
        try {
            return withTimeoutOrNull(HANDSHAKE_MS) { welcome.await() }
                ?: throw RexTimeoutException("No answer from Rex within ${HANDSHAKE_MS / 1000}s")
        } catch (e: CancellationException) {
            frames.cancel()
            cancelSocket(ws)
            active = null
            throw e
        } catch (e: Exception) {
            frames.cancel()
            cancelSocket(ws)
            active = null
            // Only a refusal that names the token or the stream means it is gone; anything else,
            // and Rex still holds the stream for a resume.
            if (e is DroppedStream && e.restart) {
                resumeToken = null
                received = 0L
            }
            throw e
        }
    }

    private fun listener(
        hello: ByteArray,
        welcome: CompletableDeferred<Connected>,
        frames: Channel<Frame>,
        queuedBytes: AtomicLong,
        queuedFrames: AtomicInteger,
        overflowed: AtomicBoolean,
    ) = object : WebSocketListener() {
        private fun deliver(webSocket: WebSocket, frame: Frame) {
            if (overflowed.get()) return
            if (frame is Frame.Bytes) {
                val nextBytes = queuedBytes.addAndGet(frame.bytes.size.toLong())
                val nextFrames = queuedFrames.incrementAndGet()
                if (nextBytes > maxQueuedBytes || nextFrames > maxQueuedFrames) {
                    if (overflowed.compareAndSet(false, true)) {
                        queuedBytes.addAndGet(-frame.bytes.size.toLong())
                        queuedFrames.decrementAndGet()
                        frames.cancel()
                        cancelSocket(webSocket)
                    }
                    return
                }
            }
            frames.trySend(frame)
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(hello.toByteString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (overflowed.get()) return
            if (!welcome.isCompleted) {
                when (val answer = parseWelcome(bytes.toByteArray())) {
                    is Welcome.Ok -> {
                        welcome.complete(Connected(webSocket, answer.token, answer.nonce, frames, queuedBytes, queuedFrames, overflowed))
                    }
                    is Welcome.Rejected -> welcome.completeExceptionally(
                        DroppedStream(
                            "Rex refused the stream (${answer.reason})",
                            fatal = answer.reason == REJECT_CLOSED,
                            // A stream that already exists answers the same way; resuming replaces it.
                            restart = answer.reason != REJECT_IN_USE,
                        ),
                    )
                }
                return
            }
            deliver(webSocket, Frame.Bytes(bytes.toByteArray()))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val dropped = DroppedStream(describe(code, reason), fatal = code == CLOSE_BLOCK_CLOSED)
            if (!welcome.isCompleted) welcome.completeExceptionally(dropped)
            deliver(webSocket, Frame.Closed(dropped))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!welcome.isCompleted) welcome.completeExceptionally(t)
            deliver(webSocket, Frame.Closed(t))
        }
    }

    /** HELLO with a fresh ticket, or RESUME where the last stream stopped. */
    private suspend fun handshake(): ByteArray {
        val token = resumeToken
        if (token != null && received > 0) {
            val offlineSince = disconnectedAtNs
            if (offlineSince == 0L || elapsed(offlineSince) < LONG_OFFLINE_SNAPSHOT_MS) {
                return resumeHandshake(token, received)
            }
            trace("stream offline for ${elapsed(offlineSince)}ms; requesting fresh snapshot instead of resuming")
            resumeToken = null
            received = 0L
            disconnectedAtNs = 0L
        }
        return helloHandshake(Base64.getUrlDecoder().decode(ticket()))
    }

    private fun parseWelcome(bytes: ByteArray): Welcome = when (bytes.firstOrNull()) {
        OP_WELCOME.toByte() ->
            if (bytes.size < WELCOME_BYTES) {
                Welcome.Rejected(REJECT_MALFORMED)
            } else {
                // The nonce is the last eight bytes, little-endian and unsigned: the first of them
                // is the least significant, so Rex's own messages carry it in decimal.
                var nonce = 0uL
                for (i in 0 until 8) nonce = nonce or (bytes[WELCOME_BYTES - 8 + i].toUByte().toULong() shl (8 * i))
                Welcome.Ok(bytes.toByteString(1, TOKEN_BYTES), nonce)
            }
        OP_REJECT.toByte() -> Welcome.Rejected(bytes.getOrElse(1) { REJECT_UNKNOWN })
        else -> Welcome.Rejected(REJECT_UNKNOWN)
    }

    private fun describe(code: Int, reason: String): String = when {
        code == CLOSE_BLOCK_CLOSED -> "The pane closed"
        reason.isNotBlank() -> reason
        else -> "The terminal stream closed ($code)"
    }

    private fun elapsed(since: Long): Long = (clockNs() - since) / 1_000_000

    private class Connected(
        val webSocket: WebSocket,
        val token: ByteString,
        val nonce: ULong,
        val frames: Channel<Frame>,
        val queuedBytes: AtomicLong,
        val queuedFrames: AtomicInteger,
        val overflowed: AtomicBoolean,
    )

    private sealed interface Frame {
        class Bytes(val bytes: ByteArray) : Frame
        class Closed(val cause: Throwable?) : Frame
    }

    private sealed interface Welcome {
        class Ok(val token: ByteString, val nonce: ULong) : Welcome
        class Rejected(val reason: Byte) : Welcome
    }

    companion object {
        /** The subprotocol Rex uses for a terminal's output. */
        const val PROTOCOL = "rex.data.terminal.v1"

        private const val OP_HELLO = 0x01
        private const val OP_RESUME = 0x02
        private const val OP_WELCOME = 0x81
        private const val OP_REJECT = 0x82

        private const val TOKEN_BYTES = 16
        private const val HELLO_BYTES = 17
        private const val RESUME_BYTES = 25
        private const val WELCOME_BYTES = 32

        /** Rex closes with 4000 when the block is gone; no reconnect helps there. */
        private const val CLOSE_BLOCK_CLOSED = 4000
        private const val CLOSE_NORMAL = 1000

        private const val REJECT_UNKNOWN = 0x00.toByte()
        /** Another connection to the same pane exists, which a RESUME replaces. */
        private const val REJECT_IN_USE = 0x02.toByte()
        private const val REJECT_MALFORMED = 0x05.toByte()
        /** The stream is no longer available, such as a block that closed. */
        private const val REJECT_CLOSED = 0x03.toByte()

        private const val MAX_ATTEMPTS = 5
        private const val HANDSHAKE_MS = 15_000L
        private const val MAX_QUEUED_FRAMES = 4_096
        private const val MAX_QUEUED_BYTES = 16L * 1024 * 1024
        /** After a long gap, jumping straight to a fresh GHOSTSNP avoids draining stale scrollback. */
        private const val LONG_OFFLINE_SNAPSHOT_MS = 25_000L

        private fun backoff(attempt: Int): Long = (300L * attempt).coerceAtMost(2_000L)

        /** `0x01` and the 16 bytes of a ticket: asking Rex to start a new stream. */
        internal fun helloHandshake(ticket: ByteArray): ByteArray {
            require(ticket.size == TOKEN_BYTES) { "a ticket is $TOKEN_BYTES bytes" }
            val out = ByteArray(HELLO_BYTES)
            out[0] = OP_HELLO.toByte()
            ticket.copyInto(out, destinationOffset = 1)
            return out
        }

        /** `0x02`, the token of the stream to continue, and how far its bytes were used, little-endian. */
        internal fun resumeHandshake(token: ByteString, received: Long): ByteArray {
            require(token.size == TOKEN_BYTES) { "a reconnect token is $TOKEN_BYTES bytes" }
            val out = ByteArray(RESUME_BYTES)
            out[0] = OP_RESUME.toByte()
            token.toByteArray().copyInto(out, 1)
            for (i in 0 until 8) out[1 + TOKEN_BYTES + i] = ((received ushr (8 * i)) and 0xff).toByte()
            return out
        }
    }
}

/**
 * The stream ended. [fatal] when connecting again cannot help, such as a pane that closed;
 * [restart] when the resume token is spent and a new stream is the only way forward.
 */
class DroppedStream(message: String, val fatal: Boolean = false, val restart: Boolean = false) : Exception(message)
