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
import java.util.concurrent.atomic.AtomicReference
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
internal class TerminalStream(
    private val endpoint: Endpoint,
    private val httpFactory: () -> OkHttpClient,
    /** Diagnostics: each connection, how its handshake went and why it ended. */
    private val trace: (String) -> Unit = {},
    private val ticket: suspend () -> String,
) {
    private class ResumeState(
        val token: ByteString,
        var received: Long = 0L,
        var disconnectedAtNs: Long = 0L,
    )

    private val socketLock = Any()
    private var activeSocket: WebSocket? = null
    private var reconnectingSocket: WebSocket? = null
    @Volatile private var closed = false
    internal var clockNs: () -> Long = System::nanoTime
    internal var maxQueuedFrames: Int = MAX_QUEUED_FRAMES

    /** Wakes a wait between attempts, and cuts an attempt short; see [retryNow]. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private fun isStopped(): Boolean = closed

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
        val ws = synchronized(socketLock) {
            if (closed) null
            else activeSocket?.also { reconnectingSocket = it }
        }
        if (closed) return
        cancelSocket(ws)
        wake.trySend(Unit)
    }

    private fun cancelSocket(ws: WebSocket?) {
        if (ws == null) return
        Dispatchers.IO.dispatch(EmptyCoroutineContext) { ws.cancel() }
    }

    private fun consumeReconnectRequest(ws: WebSocket): Boolean = synchronized(socketLock) {
        if (reconnectingSocket === ws) {
            reconnectingSocket = null
            true
        } else {
            false
        }
    }

    /** Releases [ws] if it is still the active socket, closing gracefully on stop/cancellation or cancelling on drop. */
    private fun releaseSocket(ws: WebSocket, graceful: Boolean) {
        val owned = synchronized(socketLock) {
            if (reconnectingSocket === ws) reconnectingSocket = null
            if (activeSocket === ws) {
                activeSocket = null
                true
            } else {
                false
            }
        }
        if (!owned) return
        if (graceful) ws.close(CLOSE_NORMAL, "bye") else cancelSocket(ws)
    }

    /**
     * The pane's bytes in order, for as long as this flow is collected. Decoding runs off the main
     * thread: a snapshot can be megabytes, and its pieces arrive in whatever size the network made.
     */
    fun feeds(): Flow<TerminalFeed> = flow {
        var attempt = 0
        var decoder: StreamDecoder? = null
        var resume: ResumeState? = null
        while (!isStopped()) {
            val openedAt = clockNs()
            // Anything left from an earlier wake belongs to an attempt that has ended.
            wake.tryReceive()
            val curResume = resume
            val resumeForAttempt = if (curResume != null && curResume.received > 0L) {
                val offlineSince = curResume.disconnectedAtNs
                if (offlineSince == 0L || elapsed(offlineSince) < LONG_OFFLINE_SNAPSHOT_MS) {
                    curResume
                } else {
                    trace("stream offline for ${elapsed(offlineSince)}ms; requesting fresh snapshot instead of resuming")
                    resume = null
                    null
                }
            } else {
                null
            }
            val opened = AtomicReference<Connected?>(null)
            val socket = try {
                coroutineScope {
                    val opening = async { open(resumeForAttempt).also { opened.set(it) } }
                    val woken = launch { wake.receive(); opening.cancel(Retried()) }
                    try {
                        opening.await()
                    } finally {
                        woken.cancel()
                    }
                }
            } catch (e: Throwable) {
                opened.getAndSet(null)?.let { orphan ->
                    orphan.queue.cancel()
                    releaseSocket(orphan.webSocket, graceful = isStopped() || (e is CancellationException && e !is Retried))
                }
                when (e) {
                    is StreamClosed -> return@flow
                    is Retried -> {
                        trace("stream open abandoned after ${elapsed(openedAt)}ms: trying again now")
                        continue
                    }
                    is CancellationException -> throw e
                    is Exception -> {
                        val (detail, fatal) = when (e) {
                            is DroppedStream -> {
                                if (e.restart) resume = null
                                "DroppedStream: ${e.message}" to e.fatal
                            }
                            is RexCallException -> "RexCallException: ${e.code} ${e.message}" to (e.code == "not_found" || e.code == "session_not_found")
                            else -> "${e.javaClass.simpleName}: ${e.message}" to false
                        }
                        trace("stream open failed after ${elapsed(openedAt)}ms: $detail")
                        if (isStopped()) return@flow
                        if (fatal || ++attempt > MAX_ATTEMPTS) throw e
                        pause(backoff(attempt))
                        continue
                    }
                    else -> throw e
                }
            }
            val activeResume = ResumeState(token = socket.token, received = resumeForAttempt?.received ?: 0L)
            resume = activeResume
            trace("stream open after ${elapsed(openedAt)}ms (resumed at ${activeResume.received})")
            val existing = decoder
            val activeDecoder = if (activeResume.received == 0L || existing == null) {
                StreamDecoder(socket.nonce).also { decoder = it }
            } else {
                existing.apply { updateNonce(socket.nonce) }
            }
            var cancelled = false
            try {
                try {
                    for (frame in socket.queue.frames) {
                        if (socket.queue.isOverflowed) {
                            throw DroppedStream("Terminal stream buffer overflow", restart = true)
                        }
                        when (frame) {
                            is Frame.Bytes -> {
                                socket.queue.dequeueBytes(frame.bytes.size)
                                activeResume.received += frame.bytes.size
                                val decoded = activeDecoder.feed(frame.bytes.toByteArray())
                                for (feed in decoded) {
                                    // Reset retry count only after a snapshot finishes or live
                                    // output/resize flows so malformed snapshot headers cannot
                                    // reset attempt to 0 and loop forever.
                                    if (feed !is TerminalFeed.Snapshot || feed.end) attempt = 0
                                    emit(feed)
                                }
                            }
                            is Frame.Closed -> throw frame.cause ?: DroppedStream("The terminal stream ended")
                        }
                    }
                } catch (e: CancellationException) {
                    // frames.cancel() on overflow cancels the channel with a CancellationException
                    // while this collector coroutine itself is still active.
                    if (!socket.queue.isOverflowed || !currentCoroutineContext().isActive) throw e
                }
                if (socket.queue.isOverflowed) {
                    throw DroppedStream("Terminal stream buffer overflow", restart = true)
                }
            } catch (e: CancellationException) {
                // The screen stopped collecting: not a failure, and not worth reconnecting.
                cancelled = true
                throw e
            } catch (e: DroppedStream) {
                val requested = consumeReconnectRequest(socket.webSocket)
                trace("stream dropped after ${elapsed(openedAt)}ms at ${activeResume.received} bytes: ${e.message}")
                if (isStopped()) return@flow
                if (e.restart) {
                    resume = null
                } else if (!requested && activeResume.disconnectedAtNs == 0L && activeResume.received > 0L) {
                    activeResume.disconnectedAtNs = clockNs()
                }
                if (e.fatal) throw e
                if (requested) continue
                if (++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
            } catch (e: Exception) {
                val requested = consumeReconnectRequest(socket.webSocket)
                trace("stream failed after ${elapsed(openedAt)}ms at ${activeResume.received} bytes: ${e.javaClass.simpleName}: ${e.message}")
                if (isStopped()) return@flow
                if (requested) continue
                if (activeResume.disconnectedAtNs == 0L && activeResume.received > 0L) {
                    activeResume.disconnectedAtNs = clockNs()
                }
                if (++attempt > MAX_ATTEMPTS) throw e
                pause(backoff(attempt))
            } finally {
                // Cancel frames first so queued buffers are dropped immediately.
                socket.queue.cancel()
                // A deliberate stop or collector cancellation ends the stream cleanly; a drop keeps
                // Rex's buffer waiting for a resume.
                releaseSocket(socket.webSocket, graceful = isStopped() || cancelled)
            }
        }
    }.flowOn(Dispatchers.Default)

    fun close() {
        val ws = synchronized(socketLock) {
            closed = true
            activeSocket.also { activeSocket = null }
        }
        ws?.close(CLOSE_NORMAL, "bye")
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
    private suspend fun open(resume: ResumeState?): Connected {
        if (isStopped()) throw StreamClosed()
        val hello = if (resume != null) {
            resumeHandshake(resume.token, resume.received)
        } else {
            helloHandshake(Base64.getUrlDecoder().decode(ticket()))
        }
        if (isStopped()) throw StreamClosed()
        val welcome = CompletableDeferred<Connected>()
        val queue = FrameQueue()
        val request = Request.Builder()
            .url(endpoint.ws("/api/data"))
            .header("Sec-WebSocket-Protocol", PROTOCOL)
            .build()
        val ws = httpFactory().newWebSocket(request, listener(hello, welcome, queue))
        val registered = synchronized(socketLock) {
            if (closed || activeSocket != null) {
                false
            } else {
                activeSocket = ws
                true
            }
        }
        if (!registered) {
            queue.cancel()
            if (isStopped()) {
                ws.close(CLOSE_NORMAL, "bye")
                throw StreamClosed()
            }
            cancelSocket(ws)
            throw DroppedStream("Terminal stream replaced")
        }
        try {
            return withTimeoutOrNull(HANDSHAKE_MS) { welcome.await() }
                ?: throw RexTimeoutException("No answer from Rex within ${HANDSHAKE_MS / 1000}s")
        } catch (e: CancellationException) {
            queue.cancel()
            releaseSocket(ws, graceful = isStopped() || e !is Retried)
            throw e
        } catch (e: Exception) {
            queue.cancel()
            releaseSocket(ws, graceful = isStopped())
            throw e
        }
    }

    private fun listener(
        hello: ByteArray,
        welcome: CompletableDeferred<Connected>,
        queue: FrameQueue,
    ) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(hello.toByteString())
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (queue.isOverflowed) return
            if (!welcome.isCompleted) {
                when (val answer = parseWelcome(bytes)) {
                    is Welcome.Ok -> welcome.complete(Connected(webSocket, answer.token, answer.nonce, queue))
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
            queue.enqueue(webSocket, Frame.Bytes(bytes))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val dropped = DroppedStream(describe(code, reason), fatal = code == CLOSE_BLOCK_CLOSED)
            if (!welcome.isCompleted) welcome.completeExceptionally(dropped)
            queue.enqueue(webSocket, Frame.Closed(dropped))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!welcome.isCompleted) welcome.completeExceptionally(t)
            queue.enqueue(webSocket, Frame.Closed(t))
        }
    }

    private fun parseWelcome(bytes: ByteString): Welcome = when {
        bytes.size == 0 -> Welcome.Rejected(REJECT_UNKNOWN)
        bytes[0] == OP_WELCOME.toByte() ->
            if (bytes.size < WELCOME_BYTES) {
                Welcome.Rejected(REJECT_MALFORMED)
            } else {
                // The nonce is the last eight bytes, little-endian and unsigned: the first of them
                // is the least significant, so Rex's own messages carry it in decimal.
                var nonce = 0uL
                for (i in 0 until 8) nonce = nonce or (bytes[WELCOME_BYTES - 8 + i].toUByte().toULong() shl (8 * i))
                Welcome.Ok(bytes.substring(1, 1 + TOKEN_BYTES), nonce)
            }
        bytes[0] == OP_REJECT.toByte() -> Welcome.Rejected(if (bytes.size > 1) bytes[1] else REJECT_UNKNOWN)
        else -> Welcome.Rejected(REJECT_UNKNOWN)
    }

    private fun describe(code: Int, reason: String): String = when {
        code == CLOSE_BLOCK_CLOSED -> "The pane closed"
        reason.isNotBlank() -> reason
        else -> "The terminal stream closed ($code)"
    }

    private fun elapsed(since: Long): Long = (clockNs() - since) / 1_000_000

    /**
     * Unbounded frame channel guarded by strict byte + frame counters so OkHttp's reader thread
     * never blocks inside runBlocking (which would stall WebSocket Pong reading and trigger ping timeouts).
     */
    private inner class FrameQueue {
        val frames = Channel<Frame>(Channel.UNLIMITED)
        private val queuedBytes = AtomicLong(0L)
        private val queuedFrames = AtomicInteger(0)
        private val overflowed = AtomicBoolean(false)

        val isOverflowed: Boolean get() = overflowed.get()

        fun enqueue(webSocket: WebSocket, frame: Frame) {
            if (overflowed.get()) return
            if (frame is Frame.Bytes) {
                val nextBytes = queuedBytes.addAndGet(frame.bytes.size.toLong())
                val nextFrames = queuedFrames.incrementAndGet()
                if (nextBytes > MAX_QUEUED_BYTES || nextFrames > maxQueuedFrames) {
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

        fun dequeueBytes(size: Int) {
            queuedBytes.addAndGet(-size.toLong())
            queuedFrames.decrementAndGet()
        }

        fun cancel() {
            frames.cancel()
        }
    }

    private class Connected(
        val webSocket: WebSocket,
        val token: ByteString,
        val nonce: ULong,
        val queue: FrameQueue,
    )

    private sealed interface Frame {
        class Bytes(val bytes: ByteString) : Frame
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
            for (i in 0 until TOKEN_BYTES) out[1 + i] = token[i]
            for (i in 0 until 8) out[1 + TOKEN_BYTES + i] = ((received ushr (8 * i)) and 0xff).toByte()
            return out
        }
    }
}

/**
 * The stream ended. [fatal] when connecting again cannot help, such as a pane that closed;
 * [restart] when the resume token is spent and a new stream is the only way forward.
 */
internal class DroppedStream(message: String, val fatal: Boolean = false, val restart: Boolean = false) : Exception(message)
