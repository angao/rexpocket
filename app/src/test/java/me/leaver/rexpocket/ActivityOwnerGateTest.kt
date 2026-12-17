package me.leaver.rexpocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityOwnerGateTest {
    @Test
    fun refusesConcurrentOwnerAndIgnoresItsDestruction() {
        val gate = ActivityOwnerGate<Any>()
        val first = Any()
        val duplicate = Any()
        assertTrue(gate.claim(first))
        assertFalse(gate.claim(duplicate))
        gate.release(duplicate)
        assertSame(first, gate.current)
        assertTrue(gate.claim(first))
    }

    @Test
    fun oldOwnerCannotReleaseItsReplacement() {
        val gate = ActivityOwnerGate<Any>()
        val old = Any()
        val next = Any()
        assertTrue(gate.claim(old))
        gate.release(old)
        assertNull(gate.current)
        assertTrue(gate.claim(next))
        gate.release(old)
        assertSame(next, gate.current)
    }

    @Test
    fun replacementCanTakeOverFinishingOwnerBeforeOnDestroy() {
        val gate = ActivityOwnerGate<String>()
        assertTrue(gate.claim("finishing"))
        assertTrue(gate.claim("relaunch", canReplace = { it == "finishing" }))
        assertSame("relaunch", gate.current)
        gate.release("finishing")
        assertSame("relaunch", gate.current)
    }

    @Test
    fun onReplaceRunsOnlyWhenAnotherOwnerIsReplacedAfterCurrentUpdates() {
        val gate = ActivityOwnerGate<String>()
        val replaced = mutableListOf<Pair<String, String?>>()
        assertTrue(gate.claim("first", onReplace = { replaced += it to gate.current }))
        assertTrue(gate.claim("first", canReplace = { true }, onReplace = { replaced += it to gate.current }))
        assertFalse(gate.claim("refused", canReplace = { false }, onReplace = { replaced += it to gate.current }))
        assertTrue(replaced.isEmpty())

        assertTrue(gate.claim("second", canReplace = { it == "first" }, onReplace = { replaced += it to gate.current }))
        assertSame("second", gate.current)
        org.junit.Assert.assertEquals(listOf("first" to "second"), replaced)
    }
}
