package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AttentionLedgerTest {
    private fun record(state: String, kind: String? = null, msg: String? = null) =
        ProgramRecord(id = "r", state = state, kind = kind, app = "pi", msg = msg)

    @Test
    fun aPaneThatStartsWaitingIsRaisedOnce() {
        val ledger = AttentionLedger()
        assertEquals(emptyList<String>(), ledger.observe(mapOf("a" to record("working"))).raised)
        assertEquals(listOf("a"), ledger.observe(mapOf("a" to record("blocked", "permission"))).raised)
        // The same request reported again is not news.
        assertEquals(emptyList<String>(), ledger.observe(mapOf("a" to record("blocked", "permission"))).raised)
    }

    @Test
    fun aNewQuestionOrAnErrorIsRaisedAgain() {
        val ledger = AttentionLedger()
        ledger.observe(mapOf("a" to record("blocked", "permission", msg = "run ls?")))
        assertEquals(listOf("a"), ledger.observe(mapOf("a" to record("blocked", "permission", msg = "run rm?"))).raised)
        assertEquals(listOf("a"), ledger.observe(mapOf("a" to record("error", msg = "crashed"))).raised)
    }

    @Test
    fun runningAndFinishedAreNeverRaised() {
        val ledger = AttentionLedger()
        assertEquals(emptyList<String>(), ledger.observe(mapOf("a" to record("working"), "b" to record("done"))).raised)
        assertEquals(emptyList<String>(), ledger.observe(mapOf("a" to record("idle"), "b" to record("working"))).raised)
    }

    @Test
    fun finishingFromWorkingRaisesOnceWhenOptedIn() {
        val ledger = AttentionLedger()
        assertEquals(
            emptyList<String>(),
            ledger.observe(mapOf("a" to record("idle"), "b" to record("done")), alertOnFinished = true).raised,
        )
        assertEquals(
            emptyList<String>(),
            ledger.observe(mapOf("a" to record("working"), "b" to record("working")), alertOnFinished = true).raised,
        )
        val doneChange = ledger.observe(mapOf("a" to record("done"), "b" to record("idle")), alertOnFinished = true)
        assertEquals(setOf("a", "b"), doneChange.raised.toSet())
        assertEquals(emptyList<String>(), doneChange.settled)

        val idleAfterDone = ledger.observe(mapOf("a" to record("idle"), "b" to record("idle")), alertOnFinished = true)
        assertEquals(emptyList<String>(), idleAfterDone.raised)
        assertEquals(emptyList<String>(), idleAfterDone.settled)

        val restarted = ledger.observe(mapOf("a" to record("working"), "b" to record("idle")), alertOnFinished = true)
        assertEquals(emptyList<String>(), restarted.raised)
        assertEquals(listOf("a"), restarted.settled)
        assertEquals(
            listOf("a"),
            ledger.observe(mapOf("a" to record("idle"), "b" to record("idle")), alertOnFinished = true).raised,
        )
    }

    @Test
    fun disablingAlertOnFinishedSettlesFinishedAlertsAndBlockedToIdleDoesNotReRaise() {
        val ledger = AttentionLedger()
        ledger.observe(mapOf("a" to record("working"), "b" to record("working")), alertOnFinished = true)
        assertEquals(
            listOf("a"),
            ledger.observe(mapOf("a" to record("done"), "b" to record("blocked")), alertOnFinished = true)
                .raised.filter { it == "a" },
        )
        val disabled = ledger.observe(mapOf("a" to record("done"), "b" to record("blocked")), alertOnFinished = false)
        assertEquals(emptyList<String>(), disabled.raised)
        assertEquals(listOf("a"), disabled.settled)

        val blockedSettled = ledger.observe(mapOf("a" to record("done"), "b" to record("idle")), alertOnFinished = true)
        assertEquals(emptyList<String>(), blockedSettled.raised)
        assertEquals(listOf("b"), blockedSettled.settled)
    }

    @Test
    fun alreadyWorkingPaneNotifiesWhenOptionEnabledBeforeItFinishes() {
        val ledger = AttentionLedger()
        ledger.observe(mapOf("a" to record("working")), alertOnFinished = false)
        assertEquals(listOf("a"), ledger.observe(mapOf("a" to record("idle")), alertOnFinished = true).raised)
    }

    @Test
    fun aPaneThatStopsWaitingOrGoesAwayIsSettled() {
        val ledger = AttentionLedger()
        ledger.observe(mapOf("a" to record("blocked"), "b" to record("error"), "c" to record("working")))
        val changes = ledger.observe(mapOf("a" to record("working")))
        assertEquals(emptyList<String>(), changes.raised)
        assertEquals(setOf("a", "b"), changes.settled.toSet())
        // Once settled, the next wait is news again.
        assertEquals(listOf("a"), ledger.observe(mapOf("a" to record("blocked"))).raised)
    }

    @Test
    fun partialStatusRefreshDoesNotSettleOrRaiseTheSameRequestAgain() {
        val ledger = AttentionLedger()
        ledger.observe(mapOf("a" to record("blocked")))
        assertEquals(emptyList<String>(), ledger.observe(emptyMap(), emptySet()).settled)
        assertEquals(emptyList<String>(), ledger.observe(mapOf("a" to record("blocked")), setOf("a")).raised)
        assertEquals(listOf("a"), ledger.observe(emptyMap(), setOf("a")).settled)
    }
}

internal fun AttentionLedger.observe(
    statuses: Map<String, ProgramRecord>,
    alertOnFinished: Boolean = false,
): AttentionChanges = observe(statuses, pendingBlocks(), alertOnFinished = alertOnFinished)
