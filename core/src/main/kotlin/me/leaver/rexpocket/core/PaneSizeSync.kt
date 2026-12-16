package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Tracks the phone's terminal grid dimensions and pushes resize RPCs while this phone owns the pane.
 */
internal class PaneSizeSync(initial: TermSize = TermSize(80, 24, 8, 16)) {
    private data class Target(val size: TermSize, val version: Long)

    private val target = AtomicReference(Target(initial, 1L))
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun update(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        val next = TermSize(
            cols.coerceIn(20, 400),
            rows.coerceIn(4, 200),
            cellWidthPx.coerceIn(1, 128),
            cellHeightPx.coerceIn(1, 128),
        )
        var changed = false
        target.updateAndGet { current ->
            if (current.size == next) {
                current
            } else {
                changed = true
                Target(next, current.version + 1L)
            }
        }
        if (changed) wake.trySend(Unit)
    }

    /** Forces the next [run] iteration to re-send the current size. */
    fun invalidate() {
        target.updateAndGet { current -> Target(current.size, current.version + 1L) }
        wake.trySend(Unit)
    }

    /** Applies the phone's size to the pane whenever it changes, while this phone owns it. */
    suspend fun run(
        attached: StateFlow<Boolean>,
        canResize: () -> Boolean,
        sendResize: suspend (TermSize) -> Unit,
    ) {
        var appliedVersion = 0L
        while (true) {
            val current = target.get()
            // A released pane is the desktop's, at the desktop's size. Sending ours would resize it
            // behind the user's back, which is the one thing release promises not to do.
            if (!canResize()) {
                withTimeoutOrNull(RELEASE_WAIT_MS) { wake.receive() }
                continue
            }
            if (appliedVersion != current.version) {
                try {
                    sendResize(current.size)
                    appliedVersion = current.version
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Nothing else starts this loop again, so it must not end here. A call cut short by
                    // a dropped connection waits for the next one, which invalidates the target and so
                    // sends the size again; one Rex turned down is tried again in a moment.
                    if (attached.value) delay(RESIZE_RETRY_MS) else attached.first { it }
                    continue
                }
            }
            // update() and invalidate() bump the version before waking this channel, so an
            // invalidation racing an in-flight sendResize() is never overwritten or lost.
            while (target.get().version == appliedVersion) wake.receive()
        }
    }

    private companion object {
        /** Wait before a resize Rex turned down is sent again. */
        const val RESIZE_RETRY_MS = 1_000L

        /** How often a released pane looks again at whether it may resume sizing itself. */
        const val RELEASE_WAIT_MS = 250L
    }
}
