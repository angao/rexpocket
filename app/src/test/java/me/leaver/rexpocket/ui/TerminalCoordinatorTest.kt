package me.leaver.rexpocket.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalCoordinatorTest {
    @Test
    fun retirementDoesNotDependOnTheUiCollectorBeingDisposed(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        try {
            val coordinator = TerminalCoordinator(scope)
            val entered = CompletableDeferred<Unit>()
            val order = mutableListOf<String>()
            val first = coordinator.startStream {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    order += "stream stopped"
                }
            }
            withTimeout(1_000) { entered.await() }
            val retired = coordinator.retire { order += "released" }
            val second = coordinator.startStream { order += "new stream" }
            withTimeout(1_000) {
                retired.join()
                second.join()
            }
            assertFalse(first.isActive)
            assertEquals(listOf("stream stopped", "released", "new stream"), order)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidReplacementCannotSkipAnEarlierNonCancellableRelease(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        val allowRelease = CompletableDeferred<Unit>()
        try {
            val coordinator = TerminalCoordinator(scope)
            val entered = CompletableDeferred<Unit>()
            val releasing = CompletableDeferred<Unit>()
            val newest = CompletableDeferred<Unit>()
            coordinator.startStream {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        releasing.complete(Unit)
                        allowRelease.await()
                    }
                }
            }
            withTimeout(1_000) { entered.await() }
            val middle = coordinator.startStream { error("superseded stream must not open") }
            withTimeout(1_000) { releasing.await() }
            val last = coordinator.startStream { newest.complete(Unit) }
            yield()
            assertFalse(newest.isCompleted)
            allowRelease.complete(Unit)
            withTimeout(1_000) {
                middle.join()
                last.join()
            }
            assertEquals(Unit, newest.await())
        } finally {
            // A failed assertion must not strand the deliberately non-cancellable release.
            allowRelease.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun aLateCollectorCannotForgetItsReplacement(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        try {
            val coordinator = TerminalCoordinator(scope)
            val started = CompletableDeferred<Unit>()
            val replacementStarted = CompletableDeferred<Unit>()
            val first = coordinator.startStream {
                started.complete(Unit)
                awaitCancellation()
            }
            withTimeout(1_000) { started.await() }
            val second = coordinator.startStream {
                replacementStarted.complete(Unit)
                awaitCancellation()
            }
            withTimeout(1_000) { replacementStarted.await() }
            assertEquals(null, coordinator.finishStream(first))
            withTimeout(1_000) { coordinator.retire { }.join() }
            assertFalse(second.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun collectorDisposalWaitsForActionsBeforeReleasingClaims(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        val allowAction = CompletableDeferred<Unit>()
        try {
            val coordinator = TerminalCoordinator(scope)
            val entered = CompletableDeferred<Unit>()
            val actionStarted = CompletableDeferred<Unit>()
            val actionCancelling = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val stream = coordinator.startStream(release = { released.complete(Unit) }) {
                entered.complete(Unit)
                awaitCancellation()
            }
            withTimeout(1_000) { entered.await() }
            coordinator.launchAction {
                try {
                    actionStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        actionCancelling.complete(Unit)
                        allowAction.await()
                    }
                }
            }
            withTimeout(1_000) { actionStarted.await() }
            val retirement = checkNotNull(coordinator.finishStream(stream))
            withTimeout(1_000) { actionCancelling.await() }
            assertFalse(released.isCompleted)
            allowAction.complete(Unit)
            withTimeout(1_000) { retirement.await() }
            assertTrue(released.isCompleted)
        } finally {
            allowAction.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun retirementCancelsAnOpeningAndAnActionBeforeRelease(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        try {
            val coordinator = TerminalCoordinator(scope)
            val actionStarted = CompletableDeferred<Unit>()
            val order = mutableListOf<String>()
            coordinator.launchAction {
                try {
                    actionStarted.complete(Unit)
                    awaitCancellation()
                } finally {
                    order += "action stopped"
                }
            }
            withTimeout(1_000) { actionStarted.await() }
            val opening = Job()
            withTimeout(1_000) {
                coordinator.retire(opening) {
                    assertFalse(opening.isActive)
                    order += "released"
                }.join()
            }
            assertEquals(listOf("action stopped", "released"), order)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun launchActionReportsUncaughtExceptionsInsteadOfSwallowingThem(): Unit = runBlocking {
        val uncaught = CompletableDeferred<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught.complete(error) }
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]) + handler)
        try {
            val coordinator = TerminalCoordinator(scope)
            coordinator.launchAction { error("boom") }
            val err = withTimeout(1_000) { uncaught.await() }
            assertEquals("boom", err.message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun launchActionSkipsActionWithoutCrashingWhenPriorRetirementFails(): Unit = runBlocking {
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, error -> uncaught += error }
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]) + handler)
        try {
            val coordinator = TerminalCoordinator(scope)
            val failed = coordinator.retire { error("release failed") }
            withTimeout(1_000) { failed.join() }
            assertTrue(failed.isCancelled)

            var ran = false
            val job = coordinator.launchAction { ran = true }
            withTimeout(1_000) { job.join() }
            assertFalse(ran)
            assertTrue(uncaught.isEmpty())

            // A subsequent clean retirement recovers the coordinator so future generations are not bricked.
            val recovered = coordinator.retire { }
            withTimeout(1_000) { recovered.join() }
            assertFalse(recovered.isCancelled)

            val streamRan = CompletableDeferred<Unit>()
            val streamJob = coordinator.startStream { streamRan.complete(Unit) }
            withTimeout(1_000) { streamJob.await() }
            assertTrue(streamRan.isCompleted)

            var postRecoveryActionRan = false
            val actionJob = coordinator.launchAction { postRecoveryActionRan = true }
            withTimeout(1_000) { actionJob.join() }
            assertTrue(postRecoveryActionRan)
            assertTrue(uncaught.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keyedStreamsRunConcurrentlyAndRetireIndependently(): Unit = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
        try {
            val coordinator = TerminalCoordinator(scope)
            val entered1 = CompletableDeferred<Unit>()
            val entered2 = CompletableDeferred<Unit>()
            val released = mutableListOf<String>()

            val s1 = coordinator.startStream(key = "b1", release = { released += "b1" }) {
                entered1.complete(Unit)
                awaitCancellation()
            }
            val s2 = coordinator.startStream(key = "b2", release = { released += "b2" }) {
                entered2.complete(Unit)
                awaitCancellation()
            }

            withTimeout(1_000) {
                entered1.await()
                entered2.await()
            }
            assertTrue(s1.isActive)
            assertTrue(s2.isActive)

            // Finishing only b1 stops and releases b1 while keeping b2 active.
            val finish1 = checkNotNull(coordinator.finishStream("b1", s1))
            withTimeout(1_000) { finish1.await() }
            assertFalse(s1.isActive)
            assertTrue(s2.isActive)
            assertEquals(listOf("b1"), released)

            // Full retire cancels remaining keyed streams and runs fallback release.
            val fullRetire = coordinator.retire { released += "all" }
            withTimeout(1_000) { fullRetire.await() }
            assertFalse(s2.isActive)
            assertEquals(listOf("b1", "all"), released)
        } finally {
            scope.cancel()
        }
    }
}
