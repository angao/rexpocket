package me.leaver.rexpocket.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalSelectionTest {

    @Test
    fun wordSelectionStopsBeforePrecedingWidePunctuation() {
        val session = requireNotNull(TerminalSession.create(20, 2))
        try {
            session.feedOutput("「foo」".toByteArray(Charsets.UTF_8))
            val frame = requireNotNull(session.frame())
            // '「' occupies columns 0..1; 'f' is at column 2.
            val sel = TerminalSelection(frame, 3, 0)
            sel.word(frame)
            assertEquals("foo", sel.text(frame))
            assertEquals(2, sel.first.column)
            assertEquals(4, sel.last.column)
        } finally {
            session.close()
        }
    }

    @Test
    fun lineSelectionSpansSoftWrappedRows() {
        val session = requireNotNull(TerminalSession.create(6, 4))
        try {
            session.feedOutput("abcdefghij\r\nnext".toByteArray(Charsets.UTF_8))
            val frame = requireNotNull(session.frame())
            val sel = TerminalSelection(frame, 1, 1) // 'h' on wrapped second row
            sel.line(frame)
            assertEquals("abcdefghij", sel.text(frame))
            assertEquals(0, sel.first.screenRow - frame.scrollOffset)
            assertEquals(1, sel.last.screenRow - frame.scrollOffset)
        } finally {
            session.close()
        }
    }
}
