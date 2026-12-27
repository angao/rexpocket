package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.Trouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettledProblemTest {
    private val unreachable = Problem(Trouble.Unreachable, "refused")
    private val timedOut = Problem(Trouble.TimedOut, "timeout")
    private val authFailed = Problem(Trouble.SshAuth, "bad key")

    @Test
    fun `clears immediately when problem is null or phase is live`() {
        assertNull(resolveSettledProblem(Phase.Connecting, problem = null, delayedProblem = unreachable))
        assertNull(resolveSettledProblem(Phase.Failed, problem = null, delayedProblem = authFailed))
        assertNull(resolveSettledProblem(Phase.Live, problem = unreachable, delayedProblem = unreachable))
    }

    @Test
    fun `surfaces fatal failures immediately without waiting for delay`() {
        assertEquals(authFailed, resolveSettledProblem(Phase.Failed, problem = authFailed, delayedProblem = null))
        assertEquals(
            authFailed,
            resolveSettledProblem(Phase.Failed, problem = authFailed, delayedProblem = unreachable),
        )
    }

    @Test
    fun `only surfaces transient delayed problem when it matches the active problem`() {
        assertNull(resolveSettledProblem(Phase.Connecting, problem = unreachable, delayedProblem = null))
        assertEquals(
            unreachable,
            resolveSettledProblem(Phase.Connecting, problem = unreachable, delayedProblem = unreachable),
        )
        assertEquals(
            unreachable,
            resolveSettledProblem(Phase.Reconnecting, problem = unreachable, delayedProblem = unreachable),
        )
        assertNull(resolveSettledProblem(Phase.Connecting, problem = timedOut, delayedProblem = unreachable))
    }
}
