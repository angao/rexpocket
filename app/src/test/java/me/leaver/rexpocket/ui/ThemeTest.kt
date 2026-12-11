package me.leaver.rexpocket.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.TerminalThemePreset
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTest {
    @Test
    fun `dracula preset uses official dracula terminal colors regardless of app appearance`() {
        val expected = TerminalThemeColors(
            background = Color(0xFF282A36),
            foreground = Color(0xFFF8F8F2),
            cursor = Color(0xFFBD93F9),
            selection = Color(0xFF44475A),
        )
        assertEquals(expected, TerminalThemePreset.Dracula.colors(dark = true))
        assertEquals(expected, TerminalThemePreset.Dracula.colors(dark = false))
        assertEquals(R.drawable.ic_moon_stars, TerminalThemePreset.Dracula.mark)
    }

    @Test
    fun `terminalTheme converts selected dracula preset to ARGB values`() {
        val prevDark = Colors.isDark
        val prevPreset = Colors.terminalPreset
        try {
            Colors.use(dark = false, preset = TerminalThemePreset.Dracula)
            val theme = terminalTheme()
            assertEquals(Color(0xFF282A36).toArgb(), theme.background)
            assertEquals(Color(0xFFF8F8F2).toArgb(), theme.foreground)
            assertEquals(Color(0xFFBD93F9).toArgb(), theme.cursor)
            assertEquals(Color(0xFF44475A).toArgb(), theme.selection)
        } finally {
            Colors.use(dark = prevDark, preset = prevPreset)
        }
    }
}
