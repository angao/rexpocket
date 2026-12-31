package me.leaver.rexpocket.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Owns the one interactive terminal. Calls are confined to the UI dispatcher.
 * Stream disposal, navigation and foreground changes all use the same retirement barrier.
 * Stop the stream AND its actions before releasing claims. An exceptional retirement blocks
 * subsequent interaction rather than allowing a new terminal to bypass the failed cleanup.
 */
internal class TerminalCoordinator(
    private val scope: CoroutineScope,
    private val cleanupScope: CoroutineScope = scope,
) {
    private data class Stream(val job: Deferred<Unit>, val release: (suspend () -> Unit)?)
    private var stream: Stream? = null
    private val keyedStreams = LinkedHashMap<String, Stream>()
    private val keyedRetirements = HashMap<String, Deferred<Unit>>()
    private var actionsScope: CoroutineScope? = null
    private var retirement: Deferred<Unit>? = null

    fun retire(opening: Job? = null, release: suspend () -> Unit): Deferred<Unit> = retireInternal(opening, release)

    private fun retireInternal(opening: Job?, fallback: (suspend () -> Unit)?): Deferred<Unit> {
        val old = stream
        val oldKeyed = if (keyedStreams.isEmpty()) emptyList() else keyedStreams.values.toList()
        val oldKeyedRetirements = if (keyedRetirements.isEmpty()) emptyList() else keyedRetirements.values.toList()
        val oldActions = actionsScope
        val previous = retirement
        stream = null
        keyedStreams.clear()
        keyedRetirements.clear()
        actionsScope = null
        opening?.cancel()
        old?.job?.cancel()
        oldKeyed.forEach { it.job.cancel() }
        oldActions?.cancel()
        // Use a separate scope in the Activity: onCleared cancels viewModelScope before
        // its cleanup hook runs. Retirement still has to join cancelled jobs.
        val barrier = cleanupScope.async(start = CoroutineStart.LAZY) {
            previous?.join()
            oldKeyedRetirements.forEach { it.join() }
            opening?.join()
            old?.job?.join()
            oldKeyed.forEach { it.job.join() }
            oldActions?.coroutineContext?.job?.join()
            when {
                old?.release != null -> old.release.invoke()
                fallback != null -> fallback.invoke()
                else -> oldKeyed.forEach { it.release?.invoke() }
            }
            Unit
        }
        retirement = barrier
        barrier.start()
        return barrier
    }

    fun startStream(release: (suspend () -> Unit)? = null, collect: suspend () -> Unit): Deferred<Unit> {
        val barrier = if (stream != null || keyedStreams.isNotEmpty()) retireInternal(null, null) else retirement
        val job = scope.async(start = CoroutineStart.LAZY) {
            barrier?.await()
            collect()
        }
        stream = Stream(job, release)
        job.start()
        return job
    }

    /**
     * Starts an independently tracked stream for [key] (such as a split pane's block ID). Sibling
     * keys run concurrently without retiring one another; restarting the same [key] retires only
     * that key's previous stream first.
     */
    fun startStream(key: String, release: (suspend () -> Unit)? = null, collect: suspend () -> Unit): Deferred<Unit> {
        val globalBarrier = if (stream != null) retireInternal(null, null) else retirement
        val keyBarrier = if (key in keyedStreams) retireKeyInternal(key) else keyedRetirements[key]
        val job = scope.async(start = CoroutineStart.LAZY) {
            globalBarrier?.await()
            keyBarrier?.await()
            collect()
        }
        keyedStreams[key] = Stream(job, release)
        job.start()
        return job
    }

    private fun retireKeyInternal(key: String): Deferred<Unit>? {
        val old = keyedStreams.remove(key) ?: return null
        val previous = keyedRetirements[key]
        old.job.cancel()
        val barrier = cleanupScope.async(start = CoroutineStart.LAZY) {
            previous?.join()
            old.job.join()
            old.release?.invoke()
            Unit
        }
        keyedRetirements[key] = barrier
        barrier.start()
        return barrier
    }

    /** A disposed collector must never retire its replacement. */
    fun finishStream(job: Job): Deferred<Unit>? = if (stream?.job === job) retireInternal(null, null) else null

    /** Retires only [key] when [job] is still the active stream for that key. */
    fun finishStream(key: String, job: Job): Deferred<Unit>? =
        if (keyedStreams[key]?.job === job) retireKeyInternal(key) else null

    fun launchAction(action: suspend () -> Unit): Job {
        val target = actionsScope?.takeIf { it.isActive }
            ?: CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
                .also { actionsScope = it }
        val cleanup = retirement
        return target.launch {
            try {
                cleanup?.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            action()
        }
    }
}
