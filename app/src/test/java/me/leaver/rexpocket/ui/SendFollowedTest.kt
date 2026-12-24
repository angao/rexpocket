package me.leaver.rexpocket.ui

import me.leaver.rexpocket.terminal.TerminalSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendFollowedTest {
    @Test
    fun sendFollowedScrollsBackToBottomBeforeSending() {
        val session = requireNotNull(TerminalSession.create(columns = 20, rows = 4))
        try {
            session.feedOutput((1..20).joinToString("\r\n") { "line $it" }.toByteArray())
            assertTrue(session.scroll(-5))
            assertFalse(requireNotNull(session.frame()).atBottom)

            var sent = false
            sendFollowed(session) {
                sent = true
            }

            assertTrue(sent)
            assertTrue(requireNotNull(session.frame()).atBottom)
        } finally {
            session.close()
        }
    }

    @Test
    fun sendFollowedStillSendsWhenSessionIsNull() {
        var sent = false
        sendFollowed(null) {
            sent = true
        }
        assertTrue(sent)
    }
}
