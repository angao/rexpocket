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
        assertTrue(gate.claim("relaunch") { it == "finishing" })
        assertSame("relaunch", gate.current)
        gate.release("finishing")
        assertSame("relaunch", gate.current)
    }
}
