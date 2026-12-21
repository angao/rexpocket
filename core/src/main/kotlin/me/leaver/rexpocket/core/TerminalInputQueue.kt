package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/**
 * Serializes keystrokes, pastes, and terminal writes in press order while coalescing adjacent
 * writes to the same pane into a single RPC frame and pipelining multi-chunk `block.event` pastes.
 */
internal class TerminalInputQueue {
    private sealed class InputCall(val connection: RexClient) {
        val done = CompletableDeferred<Unit>()

        class Rpc(
            connection: RexClient,
            val method: String,
            val payload: JSONObject,
        ) : InputCall(connection)

        class Paste(
            connection: RexClient,
            val sessionId: String,
            val blockId: String,
            val text: String,
        ) : InputCall(connection)

        class Write(
            connection: RexClient,
            val sessionId: String,
            val blockId: String,
            val data: String,
        ) : InputCall(connection)
    }

    private val channel = Channel<InputCall>(Channel.UNLIMITED)

    fun enqueue(client: RexClient, method: String, payload: JSONObject): CompletableDeferred<Unit> =
        submit(InputCall.Rpc(client, method, payload))

    fun enqueuePaste(client: RexClient, sessionId: String, blockId: String, text: String): CompletableDeferred<Unit> =
        submit(InputCall.Paste(client, sessionId, blockId, text))

    fun enqueueWrite(client: RexClient, sessionId: String, blockId: String, text: String): CompletableDeferred<Unit> =
        submit(InputCall.Write(client, sessionId, blockId, text))

    private fun submit(call: InputCall): CompletableDeferred<Unit> {
        if (!call.connection.isClosed()) channel.trySend(call)
        if (call.connection.isClosed()) {
            call.done.completeExceptionally(ConnectionDroppedException("Connection closed", null))
        }
        return call.done
    }

    /** Fails every input still sitting in the queue when a control connection drops. */
    fun failPending(cause: Throwable) {
        while (true) {
            val left = channel.tryReceive().getOrNull() ?: break
            left.done.completeExceptionally(cause)
        }
    }

    /**
     * Sends queued input one call at a time, each after the reply to the one before. Writes to the
     * same pane that queued up while the last call was out go together as one write: a swipe over a
     * full-screen program makes a report per row, and one round trip each held a fling for seconds
     * over a tailnet. Multi-chunk `block.event` pastes pipeline bounded windows in wire order since
     * Rex processes `block.event` in arrival order.
     */
    suspend fun run(
        client: RexClient,
        isLive: (RexClient) -> Boolean,
    ) {
        val limit = checkNotNull(client.welcome).maxMessageBytes
        var held: InputCall? = null
        while (true) {
            val first = held ?: channel.receive()
            held = null
            if (first.done.isCompleted) continue
            var coalesced: ArrayList<InputCall.Write>? = null
            if (first is InputCall.Write) {
                var length = first.data.length.toLong()
                while (length < limit) {
                    val next = channel.tryReceive().getOrNull() ?: break
                    if (next.done.isCompleted) continue
                    if (next is InputCall.Write && next.connection === first.connection &&
                        next.sessionId == first.sessionId && next.blockId == first.blockId) {
                        val list = coalesced ?: ArrayList<InputCall.Write>(4).also {
                            it.add(first)
                            coalesced = it
                        }
                        list.add(next)
                        length += next.data.length
                    } else {
                        // A key or a paste, or another pane: it goes after this batch, in its turn.
                        held = next
                        break
                    }
                }
            }
            try {
                fun current() = first.connection === client && !client.isClosed() && isLive(client)
                if (!current()) throw NotReadyException("Terminal input was cancelled by navigation")
                when (first) {
                    is InputCall.Write -> {
                        val text = if (coalesced == null) {
                            first.data
                        } else {
                            buildString { for (item in coalesced) append(item.data) }
                        }
                        val writePayload = JSONObject()
                            .put("session_id", first.sessionId)
                            .put("block_id", first.blockId)
                            .put("args", JSONObject())
                        client.writeTerminal(writePayload, text, ::current)
                    }
                    is InputCall.Rpc -> client.call(first.method, first.payload)
                    is InputCall.Paste -> sendPipelinedPaste(client, first.sessionId, first.blockId, first.text, ::current)
                }
                if (coalesced == null) {
                    first.done.complete(Unit)
                } else {
                    coalesced.forEach { it.done.complete(Unit) }
                }
            } catch (e: CancellationException) {
                if (coalesced == null) {
                    first.done.completeExceptionally(e)
                } else {
                    coalesced.forEach { it.done.completeExceptionally(e) }
                }
                held?.done?.completeExceptionally(e)
                throw e
            } catch (e: Exception) {
                if (coalesced == null) {
                    first.done.completeExceptionally(e)
                } else {
                    coalesced.forEach { it.done.completeExceptionally(e) }
                }
            }
        }
    }

    private suspend fun sendPipelinedPaste(
        client: RexClient,
        sessionId: String,
        blockId: String,
        text: String,
        stillCurrent: () -> Boolean,
    ) {
        val template = pastePayload(sessionId, blockId, "")
        val chunks = client.chunkPaste(template, text)
        var i = 0
        while (i < chunks.size) {
            if (!stillCurrent()) throw NotReadyException("Terminal input was cancelled by navigation")
            val end = minOf(i + PASTE_PIPELINE_WINDOW, chunks.size)
            coroutineScope {
                // UNDISPATCHED executes each ws.send synchronously in 0..window-1 order before suspending.
                val inflight = (i until end).map { idx ->
                    async(start = CoroutineStart.UNDISPATCHED) {
                        client.call("block.event", pastePayload(sessionId, blockId, chunks[idx]))
                    }
                }
                inflight.awaitAll()
            }
            i = end
        }
    }

    private fun pastePayload(sessionId: String, blockId: String, text: String): JSONObject =
        JSONObject()
            .put("session_id", sessionId)
            .put("block_id", blockId)
            .put("event", JSONObject().put("type", "paste").put("payload", JSONObject().put("text", text)))

    private companion object {
        const val PASTE_PIPELINE_WINDOW = 8
    }
}
