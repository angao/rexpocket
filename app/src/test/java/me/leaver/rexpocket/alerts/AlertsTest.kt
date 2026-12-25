package me.leaver.rexpocket.alerts

import me.leaver.rexpocket.data.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertsTest {
    @Test
    fun alertTokensSurviveProcessRestartAreOneUseAndScopeRevocationByHost() {
        val prefs = FakeSharedPreferences()
        val firstProcess = AlertTokenStore(prefs)

        val issuedA = (1..80).map { idx ->
            val target = AlertTarget("host-a", "session-$idx", "block-$idx")
            firstProcess.issue(target) to target
        }
        val targetB = AlertTarget("host-b", "session-b", "block-b")
        val tokenB = firstProcess.issue(targetB)

        // Simulate Android killing the background process and cold-starting on notification tap:
        // >64 concurrent notifications remain valid, forged tokens fail, and each token is one-use.
        val secondProcess = AlertTokenStore(prefs)
        assertNull(secondProcess.consume("forged-token"))
        assertNull(secondProcess.consume(null))
        val (firstTokenA, firstTargetA) = issuedA.first()
        assertEquals(firstTargetA, secondProcess.consume(firstTokenA))
        assertNull(secondProcess.consume(firstTokenA))

        // Revoking host-a (e.g. clearHost on offline host-a) never invalidates host-b's unread alert.
        secondProcess.revokeWhere { it.hostId == "host-a" }
        val thirdProcess = AlertTokenStore(prefs)
        assertNull(thirdProcess.consume(issuedA.last().first))
        assertEquals(targetB, thirdProcess.consume(tokenB))
        assertNull(thirdProcess.consume(tokenB))
    }

    @Test
    fun issueWithRevokeWhereReplacesMatchingTokensAtomically() {
        val prefs = FakeSharedPreferences()
        val store = AlertTokenStore(prefs)
        val targetA = AlertTarget("host-a", "session-1", "block-1")
        val targetB = AlertTarget("host-a", "session-1", "block-2")

        val oldToken = store.issue(targetA)
        val otherToken = store.issue(targetB)
        val newToken = store.issue(targetA) { it.hostId == "host-a" && it.blockId == "block-1" }

        assertNull(store.consume(oldToken))
        assertEquals(targetA, store.consume(newToken))
        assertEquals(targetB, store.consume(otherToken))
    }
}
