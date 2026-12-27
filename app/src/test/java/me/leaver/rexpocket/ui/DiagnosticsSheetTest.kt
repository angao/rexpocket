package me.leaver.rexpocket.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsSheetTest {
    @Test
    fun chunkReportTextPreservesLeadingBoundaryAndPostOverlongBlankLines() {
        assertEquals(listOf("\na", "b"), chunkReportText("\na\nb", maxChars = 2))
        assertEquals(listOf("aaaa", "\nb"), chunkReportText("aaaa\n\nb", maxChars = 4))
        assertEquals(listOf("aaaa", "aa", "\nb"), chunkReportText("aaaaaa\n\nb", maxChars = 4))
        assertEquals(listOf("ab\n", "cd"), chunkReportText("ab\n\ncd", maxChars = 3))
        assertEquals(listOf("\n\n", ""), chunkReportText("\n\n\n", maxChars = 2))
        for ((input, limit) in listOf(
            "\na\nb" to 2,
            "aaaa\n\nb" to 4,
            "aaaaaa\n\nb" to 4,
            "ab\n\ncd" to 3,
            "\n\n\n" to 2,
        )) {
            val expected = if (input.startsWith("aaaaaa")) "aaaa\naa\n\nb" else input
            assertEquals(expected, chunkReportText(input, maxChars = limit).joinToString("\n"))
        }
    }
}
