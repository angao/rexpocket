package me.leaver.rexpocket.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
            cursor = Color(0xFF50FA7B),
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
        val prevDark = Colors.appPalette.dark
        val prevPreset = Colors.terminalPreset
        try {
            Colors.use(dark = false, preset = TerminalThemePreset.Dracula)
            val theme = terminalTheme()
            assertEquals(Color(0xFF212121).toArgb(), theme.background)
            assertEquals(Color(0xFFF8F8F2).toArgb(), theme.foreground)
            assertEquals(Color(0xFF50FA7B).toArgb(), theme.cursor)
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
                assertNotEquals(
                    "$preset (dark=$dark) cursorText contrasts with cursor",
                    colors.cursor,
                    colors.cursorText
                )
                assertNotEquals(
                    "$preset (dark=$dark) selectionForeground contrasts with selection",
                    colors.selection,
                    colors.selectionForeground
                )
                assertNotEquals(
                    "$preset (dark=$dark) bright white does not vanish into background",
                    colors.background,
                    colors.palette[15]
                )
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

    @Test
    fun `liquid glass light and dark palettes preserve accessible contrast on all glass surfaces`() {
        for (dark in listOf(false, true)) {
            val p = paletteFor(dark)
            val glassCard = p.cardGlass.compositeOver(p.bg)
            val glassPill = p.glassFill.compositeOver(p.bg)
            val glassPillOnCard = p.glassFill.compositeOver(glassCard)
            val glassPillSolid = p.glassFillSolid.compositeOver(p.bg)
            val glassSheet = p.glassSheet.compositeOver(p.bg)
            val glassAlert = p.glassAlert.compositeOver(p.bg)
            val glassSheetOpaque = p.glassSheetOpaque.compositeOver(p.bg)
            val sheetCard = p.sheetCard.compositeOver(glassSheet)
            val glassOrb = p.glassOrb.compositeOver(glassSheet)
            val glassPopover = p.glassPopover.compositeOver(glassSheet)
            val glassPopoverOnCard = p.glassPopover.compositeOver(sheetCard)
            val dialogWell = p.dialogWell.compositeOver(glassAlert)
            val dismissPill = p.key.compositeOver(glassAlert)
            val keyOnCard = p.key.compositeOver(glassCard)
            val keyOnSheetCard = p.key.compositeOver(sheetCard)
            for (surface in listOf(
                p.bg,
                p.surface,
                glassCard,
                glassPill,
                glassPillOnCard,
                glassPillSolid,
                glassSheet,
                glassAlert,
                glassSheetOpaque,
                sheetCard,
                glassOrb,
                glassPopover,
                glassPopoverOnCard,
                dialogWell,
                dismissPill,
                keyOnCard,
            )) {
                assertTrue("dark=$dark ink contrast >= 12", contrastRatio(p.ink, surface) >= 12.0f)
                assertTrue("dark=$dark muted contrast >= 4.5", contrastRatio(p.muted, surface) >= 4.5f)
                assertTrue("dark=$dark accent contrast >= 4.5", contrastRatio(p.accent, surface) >= 4.5f)
                assertTrue("dark=$dark ok contrast >= 4.5", contrastRatio(p.ok, surface) >= 4.5f)
                assertTrue("dark=$dark amber contrast >= 4.5", contrastRatio(p.amber, surface) >= 4.5f)
                assertTrue("dark=$dark danger contrast >= 4.5", contrastRatio(p.danger, surface) >= 4.5f)
            }
            for (stackedPlate in listOf(
                keyOnSheetCard,
                p.keyOn.compositeOver(glassPill),
                p.keyOn.compositeOver(glassPillOnCard),
            )) {
                assertTrue("dark=$dark stacked plate ink >= 10.5", contrastRatio(p.ink, stackedPlate) >= 10.5f)
                assertTrue("dark=$dark stacked plate muted >= 4.5", contrastRatio(p.muted, stackedPlate) >= 4.5f)
                assertTrue("dark=$dark stacked plate accent >= 4.5", contrastRatio(p.accent, stackedPlate) >= 4.5f)
                assertTrue("dark=$dark stacked plate ok >= 4.5", contrastRatio(p.ok, stackedPlate) >= 4.5f)
                assertTrue("dark=$dark stacked plate amber >= 4.5", contrastRatio(p.amber, stackedPlate) >= 4.5f)
                assertTrue("dark=$dark stacked plate danger >= 4.5", contrastRatio(p.danger, stackedPlate) >= 4.5f)
            }
            for (plateHost in listOf(p.surface, glassCard, glassPill, glassPillOnCard, glassPillSolid, sheetCard)) {
                assertTrue(
                    "dark=$dark accent on keyOn contrast >= 4.5",
                    contrastRatio(p.accent, p.keyOn.compositeOver(plateHost)) >= 4.5f,
                )
            }
            assertTrue("dark=$dark badgeInk contrast >= 4.5", contrastRatio(p.badgeInk, p.badge) >= 4.5f)
            assertTrue("dark=$dark onAccent on accentFill >= 4.5", contrastRatio(p.onAccent, p.accentFill) >= 4.5f)
            assertTrue("dark=$dark onAccent on dangerFill >= 4.5", contrastRatio(p.onAccent, p.dangerFill) >= 4.5f)
            val buttonCatchlight = Color(0x18FFFFFF)
            assertTrue(
                "dark=$dark onAccent on accentFill catchlight >= 4.5",
                contrastRatio(p.onAccent, buttonCatchlight.compositeOver(p.accentFill)) >= 4.5f,
            )
            assertTrue(
                "dark=$dark onAccent on dangerFill catchlight >= 4.5",
                contrastRatio(p.onAccent, buttonCatchlight.compositeOver(p.dangerFill)) >= 4.5f,
            )
            assertTrue("dark=$dark glassFill is translucent", p.glassFill.alpha in 0.10f..0.55f)
            assertTrue("dark=$dark glassFillSolid is high-opacity fallback", p.glassFillSolid.alpha >= 0.90f)
            assertTrue("dark=$dark glassOrb is translucent", p.glassOrb.alpha in 0.30f..0.70f)
            assertTrue("dark=$dark glassPopover is translucent", p.glassPopover.alpha in 0.30f..0.55f)
            assertTrue("dark=$dark glassSheet is translucent", p.glassSheet.alpha in 0.55f..0.85f)
            assertTrue("dark=$dark glassAlert is translucent", p.glassAlert.alpha in 0.55f..0.85f)
            assertTrue("dark=$dark glassSheetOpaque is high-opacity fallback", p.glassSheetOpaque.alpha >= 0.90f)
            for (preset in TerminalThemePreset.entries) {
                val term = preset.colors(dark)
                val previewSurface = terminalPreviewTint(term.background, dark).compositeOver(glassSheet)
                val previewPalette = paletteFor(isDarkSurface(term.background))
                assertTrue(
                    "$preset (dark=$dark) preview foreground contrast >= 4.5",
                    contrastRatio(term.foreground, previewSurface) >= 4.5f,
                )
                assertTrue(
                    "$preset (dark=$dark) preview secondary text contrast >= 4.5",
                    contrastRatio(term.foreground.copy(alpha = 0.72f).compositeOver(previewSurface), previewSurface) >= 4.5f,
                )
                assertTrue(
                    "$preset (dark=$dark) preview status ok contrast >= 4.5",
                    contrastRatio(previewPalette.ok, previewSurface) >= 4.5f,
                )
                assertTrue(
                    "$preset (dark=$dark) preview status amber contrast >= 4.5",
                    contrastRatio(previewPalette.amber, previewSurface) >= 4.5f,
                )
                assertTrue(
                    "$preset (dark=$dark) preview status danger contrast >= 4.5",
                    contrastRatio(previewPalette.danger, previewSurface) >= 4.5f,
                )
            }
        }
    }

    @Test
    fun `light and dark palettes match mist-sage and midnight-obsidian surfaces with restrained tint`() {
        val lightPalette = paletteFor(dark = false)
        assertEquals(Color(0xFFE8EEEC), lightPalette.bg)
        assertEquals(Color(0xFFF7FBFA), lightPalette.surface)

        val darkPalette = paletteFor(dark = true)
        assertEquals(Color(0xFF080B12), darkPalette.bg)
        assertEquals(Color(0xFF1B1E25), darkPalette.surface)
        assertEquals(Color(0xFF1B1E25), darkPalette.cardGlass.compositeOver(darkPalette.bg))
        assertEquals(lightPalette.tile, darkPalette.tile)
        assertEquals(lightPalette.tileInk, darkPalette.tileInk)

        for (dark in listOf(false, true)) {
            val p = paletteFor(dark = dark)
            val maxSpread = if (dark) 0.06f else 0.05f
            val surfaces = listOf(
                "bg" to p.bg,
                "surface" to p.surface,
                "glassFill" to p.glassFill,
                "glassFillSolid" to p.glassFillSolid,
                "glassOrb" to p.glassOrb,
                "glassPopover" to p.glassPopover,
                "glassSheet" to p.glassSheet,
                "glassAlert" to p.glassAlert,
                "glassSheetOpaque" to p.glassSheetOpaque,
                "terminal" to p.terminal,
                "badge" to p.badge,
                "tile" to p.tile,
                "tileInk" to p.tileInk,
                "ink" to p.ink,
                "muted" to p.muted,
                "scrim" to p.scrim,
            )
            for ((name, color) in surfaces) {
                val spread = maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
                assertTrue("dark=$dark $name RGB spread=$spread exceeds $maxSpread", spread <= maxSpread)
            }
        }
    }

    @Test
    fun `floating terminal chrome adapts to terminal paper luminance across all presets`() {
        for (appDark in listOf(false, true)) {
            for (preset in TerminalThemePreset.entries) {
                val termBg = preset.colors(appDark).background
                val chrome = paletteFor(isDarkSurface(termBg))
                val pillSurface = chrome.glassFill.compositeOver(termBg)
                val activePlate = chrome.keyOn.compositeOver(pillSurface)
                val label = "$preset (appDark=$appDark, chromeDark=${chrome.dark})"
                assertTrue("$label ink >= 12", contrastRatio(chrome.ink, pillSurface) >= 12.0f)
                assertTrue("$label muted >= 4.5", contrastRatio(chrome.muted, pillSurface) >= 4.5f)
                assertTrue("$label accent >= 4.5", contrastRatio(chrome.accent, pillSurface) >= 4.5f)
                assertTrue("$label accent on keyOn >= 4.5", contrastRatio(chrome.accent, activePlate) >= 4.5f)
                assertTrue("$label ok >= 4.5", contrastRatio(chrome.ok, pillSurface) >= 4.5f)
                assertTrue("$label amber >= 4.5", contrastRatio(chrome.amber, pillSurface) >= 4.5f)
                assertTrue("$label danger >= 4.5", contrastRatio(chrome.danger, pillSurface) >= 4.5f)
            }
        }
    }

    @Test
    fun `computePopoverPlacement flips upward above IME and respects RTL and safe insets`() {
        // Anchor sits right above a 400 px keyboard on a 1000 px screen: menu must flip upward.
        val aboveIme = PopoverPlacement.compute(
            anchorLeft = 40f,
            anchorTop = 480f,
            anchorRight = 140f,
            anchorBottom = 528f,
            menuWidth = 180,
            menuHeight = 260,
            rootWidth = 400,
            rootHeight = 1000,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 412,
            alignStart = true,
            isRtl = false,
        )
        assertTrue(aboveIme.opensUp)
        assertTrue(aboveIme.alignLeft)
        assertEquals(40, aboveIme.x)
        assertEquals(528 - 260, aboveIme.y)

        // Short menu with plenty of room below opens downward without flipping.
        val shortMenu = PopoverPlacement.compute(
            anchorLeft = 200f,
            anchorTop = 700f,
            anchorRight = 360f,
            anchorBottom = 748f,
            menuWidth = 180,
            menuHeight = 100,
            rootWidth = 400,
            rootHeight = 1000,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 48,
            alignStart = false,
            isRtl = false,
        )
        assertEquals(false, shortMenu.opensUp)
        assertEquals(false, shortMenu.alignLeft)
        assertEquals(360 - 180, shortMenu.x)
        assertEquals(700, shortMenu.y)

        // RTL TopStart aligns right edge to anchor.right.
        val rtlStart = PopoverPlacement.compute(
            anchorLeft = 260f,
            anchorTop = 200f,
            anchorRight = 360f,
            anchorBottom = 248f,
            menuWidth = 180,
            menuHeight = 120,
            rootWidth = 400,
            rootHeight = 1000,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 48,
            alignStart = true,
            isRtl = true,
        )
        assertEquals(false, rtlStart.alignLeft)
        assertEquals(360 - 180, rtlStart.x)
        assertEquals(200, rtlStart.y)
    }
}
