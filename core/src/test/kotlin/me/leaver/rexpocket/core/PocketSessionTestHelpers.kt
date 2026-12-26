package me.leaver.rexpocket.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first

internal suspend fun PocketSession.awaitReady() {
    val st = state.first { it.phase == Phase.Live || it.phase == Phase.Failed }
    if (st.phase == Phase.Failed) error("Session failed: ${st.problem}")
}

internal fun PocketSession.writeBytesAwaitable(data: ByteArray): CompletableDeferred<Unit> {
    val (sid, block) = requireBlock()
    return inputQueue.enqueueWriteAwaitable(liveClient(), sid, block, String(data, Charsets.UTF_8))
}

internal suspend fun PocketSession.sendText(text: String) {
    if (text.isEmpty()) return
    writeBytesAwaitable(text.toByteArray(Charsets.UTF_8)).await()
}
