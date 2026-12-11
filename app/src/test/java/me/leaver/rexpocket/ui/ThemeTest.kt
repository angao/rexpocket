package me.leaver.rexpocket.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.TerminalThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private val expectedDraculaPalette = listOf(
        Color(0xFF21222C),
        Color(0xFFFF5555),
        Color(0xFF50FA7B),
        Color(0xFFFFCB6B),
        Color(0xFF82AAFF),
        Color(0xFFC792EA),
        Color(0xFF8BE9FD),
        Color(0xFFF8F8F2),
        Color(0xFF545454),
        Color(0xFFFF6E6E),
        Color(0xFF69FF94),
        Color(0xFFFFCB6B),
        Color(0xFFD6ACFF),
        Color(0xFFFF92DF),
        Color(0xFFA4FFFF),
        Color(0xFFF8F8F2),
    )

    @Test
    fun `dracula preset uses Dracula+ terminal colors and 16-color palette regardless of app appearance`() {
        val expected = TerminalThemeColors(
            background = Color(0xFF212121),
            foreground = Color(0xFFF8F8F2),
            cursor = Color(0xFFECEFF4),
            selection = Color(0xFFF8F8F2),
            cursorText = Color(0xFF282828),
            selectionForeground = Color(0xFF545454),
            palette = expectedDraculaPalette,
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
            assertEquals(Color(0xFF212121).toArgb(), theme.background)
            assertEquals(Color(0xFFF8F8F2).toArgb(), theme.foreground)
            assertEquals(Color(0xFFECEFF4).toArgb(), theme.cursor)
            assertEquals(Color(0xFFF8F8F2).toArgb(), theme.selection)
            assertEquals(Color(0xFF282828).toArgb(), theme.cursorText)
            assertEquals(Color(0xFF545454).toArgb(), theme.selectionForeground)
            assertEquals(expectedDraculaPalette.map { it.toArgb() }, theme.palette)
        } finally {
            Colors.use(dark = prevDark, preset = prevPreset)
        }
    }

    @Test
    fun `every theme preset defines a full 16-color ANSI palette with cursor and selection text colors`() {
        for (preset in TerminalThemePreset.entries) {
            for (dark in listOf(false, true)) {
                val colors = preset.colors(dark)
                assertEquals("$preset (dark=$dark) palette size", 16, colors.palette.size)
                assertNotNull("$preset (dark=$dark) cursorText", colors.cursorText)
                assertNotNull("$preset (dark=$dark) selectionForeground", colors.selectionForeground)
                assertNotEquals("$preset (dark=$dark) cursorText contrasts with cursor", colors.cursor, colors.cursorText)
                assertNotEquals("$preset (dark=$dark) selectionForeground contrasts with selection", colors.selection, colors.selectionForeground)
                assertNotEquals("$preset (dark=$dark) bright white does not vanish into background", colors.background, colors.palette[15])
                assertTrue(
                    "$preset (dark=$dark) ANSI bright white contrasts with ANSI black for TUI bars",
                    contrastRatio(colors.palette[15], colors.palette[0]) >= 4.5f,
                )
            }
        }
        assertNotEquals(
            TerminalThemePreset.Auto.colors(dark = false).palette,
            TerminalThemePreset.Auto.colors(dark = true).palette,
        )
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    @Test
    fun `named presets expose their canonical ANSI palettes`() {
        val slate = TerminalThemePreset.SlateDark.colors(dark = true)
        assertEquals(Color(0xFFFF7B72), slate.palette[1])
        assertEquals(Color(0xFF3FB950), slate.palette[2])
        assertEquals(Color(0xFF58A6FF), slate.palette[4])

        val solarized = TerminalThemePreset.SolarizedLight.colors(dark = false)
        assertEquals(Color(0xFFDC322F), solarized.palette[1])
        assertEquals(Color(0xFF859900), solarized.palette[2])
        assertEquals(Color(0xFF268BD2), solarized.palette[4])
        assertEquals(Color(0xFF6C71C4), solarized.palette[13])

        val tokyo = TerminalThemePreset.TokyoNight.colors(dark = true)
        assertEquals(Color(0xFFF7768E), tokyo.palette[1])
        assertEquals(Color(0xFF9ECE6A), tokyo.palette[2])
        assertEquals(Color(0xFF7AA2F7), tokyo.palette[4])
        assertEquals(Color(0xFFBB9AF7), tokyo.palette[5])
    }
}
