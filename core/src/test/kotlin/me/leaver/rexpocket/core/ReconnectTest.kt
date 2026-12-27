package me.leaver.rexpocket.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ReconnectTest {
    /** A host that takes the TCP connection and never answers must not end the retries. */
    @Test
    fun aConnectThatNeverAnswersKeepsRetrying() = runBlocking {
        ServerSocket(0).use { server ->
            val held = CopyOnWriteArrayList<Socket>()
            thread(isDaemon = true) { runCatching { while (true) held += server.accept() } }
            val attempts = AtomicInteger()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val session = PocketSession(Endpoint("127.0.0.1", server.localPort)) {
                attempts.incrementAndGet()
                RexClient(connectTimeoutMs = 200)
            }
            try {
                val job = session.start(scope)
                withTimeout(5_000) { while (attempts.get() < 3) delay(50) }
                assertTrue("the retry loop ended", job.isActive)
                assertEquals(Trouble.TimedOut, session.state.value.problem?.trouble)
            } finally {
                session.stop()
                scope.cancel()
                runCatching { server.close() }
                held.forEach { runCatching { it.close() } }
            }
        }
    }

    /** "Retry now" skips the rest of the backoff instead of waiting up to eight seconds. */
    @Test
    fun retryNowSkipsTheBackoff() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val attempt5Gate = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port)) {
            if (attempts.incrementAndGet() == 5) {
                attempt5Gate.await(5, TimeUnit.SECONDS)
            }
            RexClient()
        }
        try {
            session.start(scope)
            // 400 + 800 + 1600 ms of backoff; the next wait is 3.2 s.
            withTimeout(6_000) { while (attempts.get() < 4) delay(20) }
            assertEquals(Trouble.Unreachable, session.state.value.problem?.trouble)
            delay(100)
            session.retryNow()
            assertNull(session.state.value.problem)
            withTimeout(1_500) { while (attempts.get() < 5) delay(20) }
            attempt5Gate.countDown()
        } finally {
            attempt5Gate.countDown()
            session.stop()
            scope.cancel()
        }
    }

    /** Retrying while the device is offline does not clear the error into an endless spinner. */
    @Test
    fun retryNowPreservesProblemWhileOffline() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port)) {
            attempts.incrementAndGet()
            RexClient()
        }
        try {
            session.start(scope)
            withTimeout(5_000) { while (session.state.value.problem == null) delay(20) }
            session.setOnline(false)
            val beforeRetry = attempts.get()
            session.retryNow()
            assertEquals(Trouble.Unreachable, session.state.value.problem?.trouble)
            delay(100)
            assertEquals(beforeRetry, attempts.get())
        } finally {
            session.stop()
            scope.cancel()
        }
    }

    /** After a fatal failure ends the retry loop, retryNow must not wipe the recorded problem. */
    @Test
    fun retryNowPreservesProblemWhenFailed() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", 1)) {
            throw SshAuthException("Permission denied")
        }
        try {
            val job = session.start(scope)
            withTimeout(5_000) { job.join() }
            assertEquals(Phase.Failed, session.state.value.phase)
            assertEquals(Trouble.SshAuth, session.state.value.problem?.trouble)
            session.retryNow()
            assertEquals(Phase.Failed, session.state.value.phase)
            assertEquals(Trouble.SshAuth, session.state.value.problem?.trouble)
        } finally {
            session.stop()
            scope.cancel()
        }
    }

    /** Pre-live dial timeouts invoke onDialFailed instead of tearing down an in-flight tunnel bootstrap. */
    @Test
    fun preLiveDialFailureCallsOnDialFailedWithoutFullTransportReset() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val resets = AtomicInteger()
        val dialFailures = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(
            endpoint = Endpoint("127.0.0.1", port),
            onTransportReset = { resets.incrementAndGet() },
            onDialFailed = { dialFailures.incrementAndGet() },
        )
        try {
            session.start(scope)
            withTimeout(5_000) { while (dialFailures.get() < 1) delay(20) }
            assertEquals(0, resets.get())
            session.reconnectNow()
            assertEquals(1, resets.get())
        } finally {
            session.stop()
            scope.cancel()
        }
    }
}

/**
 * Coming back from the background: the sockets may have died while the app was away, and the
 * retry loop may be sleeping a long backoff. The person is looking now, so it tries at once.
 */
class ForegroundTest {
    @Test
    fun comingBackSkipsTheBackoff() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port)) {
            attempts.incrementAndGet()
            RexClient()
        }
        try {
            session.setWatching(true)
            session.setActive(false)
            session.start(scope)
            withTimeout(6_000) { while (attempts.get() < 4) delay(20) }
            delay(100)
            session.setActive(true)
            withTimeout(1_500) { while (attempts.get() < 5) delay(20) }
        } finally {
            session.stop()
            scope.cancel()
        }
    }

    /** Backgrounded without Background Alerts: unreachable hosts pause retries until foreground or alerts turn on. */
    @Test
    fun backgroundWithoutWatchingPausesReconnectsUntilForeground() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port)) {
            attempts.incrementAndGet()
            RexClient()
        }
        try {
            session.setActive(false)
            session.setWatching(false)
            session.start(scope)
            delay(600)
            assertEquals("no background dials when alerts are off", 0, attempts.get())
            session.setActive(true)
            withTimeout(2_000) { while (attempts.get() < 1) delay(20) }
            // Stale retry token from setActive(true) must not trigger an immediate 0ms second dial.
            delay(150)
            assertEquals("first failure must honor initial backoff", 1, attempts.get())
        } finally {
            session.stop()
            scope.cancel()
        }
    }

    /** Turning Background Alerts on while backgrounded resumes paused reconnects without double-dialing. */
    @Test
    fun enablingWatchingWakesBackgroundPausedReconnect() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val attempts = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port)) {
            attempts.incrementAndGet()
            RexClient()
        }
        try {
            session.setActive(false)
            session.setWatching(false)
            session.start(scope)
            delay(600)
            assertEquals(0, attempts.get())
            session.setWatching(true)
            withTimeout(2_000) { while (attempts.get() < 1) delay(20) }
            delay(150)
            assertEquals("first failure must honor initial backoff", 1, attempts.get())
        } finally {
            session.stop()
            scope.cancel()
        }
    }
}

class ProblemTest {
    @Test
    fun aRefusedConnectionIsUnreachable() {
        val e = IllegalStateException("Failed to connect", java.net.ConnectException("refused"))
        assertEquals(Trouble.Unreachable, e.toProblem().trouble)
    }

    /** A port that accepts and closes again, such as adb's forward with nothing behind it. */
    @Test
    fun aHandshakeCutShortIsUnreachable() {
        val e =
            IllegalStateException(
                "unexpected end of stream",
                java.io.IOException("x", java.io.EOFException("\n not found")),
            )
        assertEquals(Trouble.Unreachable, e.toProblem().trouble)
    }

    @Test
    fun anUnknownNameIsUnreachable() {
        assertEquals(Trouble.Unreachable, java.net.UnknownHostException("nope").toProblem().trouble)
    }

    @Test
    fun noAnswerIsTimedOut() {
        assertEquals(Trouble.TimedOut, RexTimeoutException("late").toProblem().trouble)
        assertEquals(Trouble.TimedOut, java.net.SocketTimeoutException("late").toProblem().trouble)
    }

    @Test
    fun anErrorFromRexKeepsItsMessage() {
        val p = RexCallException("not_found", "block not found").toProblem()
        assertEquals(Trouble.Rejected, p.trouble)
        assertEquals("block not found", p.detail)
    }

    @Test
    fun aDropIsADropWhateverCausedIt() {
        val e = ConnectionDroppedException("reset", java.net.SocketException("Connection reset"))
        assertEquals(Trouble.Dropped, e.toProblem().trouble)
    }
}

/** The screen keeps asking for its pane while the connection is down; that must not crash it. */
class WatchPaneTest {
    @Test
    fun watchingAPaneWhileDisconnectedKeepsTryingInsteadOfThrowing() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = PocketSession(Endpoint("127.0.0.1", port))
        try {
            session.start(scope)
            // No connection, no session: the flow has nothing to show yet and must wait, not fail.
            val job = scope.launch(Dispatchers.Default) {
                session.watchPane("block:none").collect { }
            }
            delay(2_000)
            assertTrue("watching a pane threw or finished", job.isActive)
        } finally {
            session.stop()
            scope.cancel()
        }
    }
}
