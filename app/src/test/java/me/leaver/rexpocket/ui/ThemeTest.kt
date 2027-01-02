package me.leaver.rexpocket.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.TerminalThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private val expectedAutoLight = TerminalThemeColors(
        background = Color(0xFFFFFFFF),
        foreground = Color(0xFF202328),
        cursor = Color(0xFF1D68E4),
        selection = Color(0xFFBAD4F4),
        cursorText = Color(0xFFFFFFFF),
        selectionForeground = Color(0xFF202328),
        palette = listOf(
            Color(0xFF202328),
            Color(0xFFB83D25),
            Color(0xFF348034),
            Color(0xFF976A00),
            Color(0xFF1D68E4),
            Color(0xFF764CB1),
            Color(0xFF1E7D92),
            Color(0xFFD1D7DD),
            Color(0xFF666D75),
            Color(0xFFD34D31),
            Color(0xFF40973F),
            Color(0xFFB07E0B),
            Color(0xFF4A88E7),
            Color(0xFF8E60C9),
            Color(0xFF2A95AD),
            Color(0xFFFFFFFF),
        ),
    )

    private val expectedAutoDark = TerminalThemeColors(
        background = Color(0xFF0C1016),
        foreground = Color(0xFFD1DAE1),
        cursor = Color(0xFF7EF4B6),
        selection = Color(0xFF1F3549),
        cursorText = Color(0xFF0C1016),
        selectionForeground = Color(0xFFE9F1F7),
        palette = listOf(
            Color(0xFF161D26),
            Color(0xFFEB6C85),
            Color(0xFF5DE39E),
            Color(0xFFE2C66B),
            Color(0xFF6CA3E6),
            Color(0xFFA387EE),
            Color(0xFF4ED5DB),
            Color(0xFFACBAC5),
            Color(0xFF546270),
            Color(0xFFF5889E),
            Color(0xFF83F1B7),
            Color(0xFFEFD886),
            Color(0xFF8BBBF1),
            Color(0xFFBBA2F5),
            Color(0xFF74E7EC),
            Color(0xFFE9F1F7),
        ),
    )

    private val expectedSlateDark = TerminalThemeColors(
        background = Color(0xFF0D1117),
        foreground = Color(0xFFE6EDF3),
        cursor = Color(0xFF58A6FF),
        selection = Color(0xFF264F78),
        cursorText = Color(0xFF0D1117),
        selectionForeground = Color(0xFFE6EDF3),
        palette = listOf(
            Color(0xFF484F58),
            Color(0xFFFF7B72),
            Color(0xFF3FB950),
            Color(0xFFD29922),
            Color(0xFF58A6FF),
            Color(0xFFBC8CFF),
            Color(0xFF39C5CF),
            Color(0xFFB1BAC4),
            Color(0xFF6E7681),
            Color(0xFFFFA198),
            Color(0xFF56D364),
            Color(0xFFE3B341),
            Color(0xFF79C0FF),
            Color(0xFFD2A8FF),
            Color(0xFF56D4DD),
            Color(0xFFF0F6FC),
        ),
    )

    private val expectedDracula = TerminalThemeColors(
        background = Color(0xFF212121),
        foreground = Color(0xFFF8F8F2),
        cursor = Color(0xFF50FA7B),
        selection = Color(0xFFF8F8F2),
        cursorText = Color(0xFF282828),
        selectionForeground = Color(0xFF545454),
        palette = listOf(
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
        ),
    )

    private fun assertTerminalTheme(preset: TerminalThemePreset, dark: Boolean, expected: TerminalThemeColors) {
        assertEquals(expected, preset.colors(dark))
        val theme = terminalTheme(dark = dark, preset = preset)
        assertEquals(expected.background.toArgb(), theme.background)
        assertEquals(expected.foreground.toArgb(), theme.foreground)
        assertEquals(expected.cursor.toArgb(), theme.cursor)
        assertEquals(expected.selection.toArgb(), theme.selection)
        assertEquals(expected.cursorText.toArgb(), theme.cursorText)
        assertEquals(expected.selectionForeground.toArgb(), theme.selectionForeground)
        assertEquals(expected.palette.map { it.toArgb() }, theme.palette)
    }

    @Test
    fun `available terminal theme presets and marks match supported themes`() {
        assertEquals(
            listOf(TerminalThemePreset.Auto, TerminalThemePreset.SlateDark, TerminalThemePreset.Dracula),
            TerminalThemePreset.entries,
        )
        assertEquals(R.drawable.ic_brightness_auto, TerminalThemePreset.Auto.mark)
        assertEquals(R.drawable.ic_dark_mode, TerminalThemePreset.SlateDark.mark)
        assertEquals(R.drawable.ic_moon_stars, TerminalThemePreset.Dracula.mark)
    }

    @Test
    fun `auto preset uses default light and dark terminal colors and converts to ARGB`() {
        assertTerminalTheme(TerminalThemePreset.Auto, dark = false, expected = expectedAutoLight)
        assertTerminalTheme(TerminalThemePreset.Auto, dark = true, expected = expectedAutoDark)
    }

    @Test
    fun `fixed presets ignore app appearance and convert to ARGB`() {
        assertTerminalTheme(TerminalThemePreset.SlateDark, dark = false, expected = expectedSlateDark)
        assertTerminalTheme(TerminalThemePreset.SlateDark, dark = true, expected = expectedSlateDark)
        assertTerminalTheme(TerminalThemePreset.Dracula, dark = false, expected = expectedDracula)
        assertTerminalTheme(TerminalThemePreset.Dracula, dark = true, expected = expectedDracula)
    }

    @Test
    fun `every theme preset defines a full 16-color ANSI palette with cursor and selection text colors`() {
        for (preset in TerminalThemePreset.entries) {
            for (dark in listOf(false, true)) {
                val colors = preset.colors(dark)
                assertEquals("$preset (dark=$dark) palette size", 16, colors.palette.size)
                assertNotEquals(
                    "$preset (dark=$dark) cursorText contrasts with cursor",
                    colors.cursor,
                    colors.cursorText,
                )
                assertNotEquals(
                    "$preset (dark=$dark) selectionForeground contrasts with selection",
                    colors.selection,
                    colors.selectionForeground,
                )
                if (isDarkSurface(colors.background)) {
                    assertNotEquals(
                        "$preset (dark=$dark) bright white does not vanish into background",
                        colors.background,
                        colors.palette[15],
                    )
                }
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
            val popoverWell = p.dialogWell.compositeOver(glassPopover)
            val dismissPill = p.key.compositeOver(glassAlert)
            val keyOnCard = p.key.compositeOver(glassCard)
            val keyOnSheetCard = p.key.compositeOver(sheetCard)
            val iconColors = listOf(
                "iconSlate" to p.iconSlate,
                "iconBlue" to p.iconBlue,
                "iconTeal" to p.iconTeal,
                "iconIndigo" to p.iconIndigo,
                "iconPurple" to p.iconPurple,
                "iconOrange" to p.iconOrange,
            )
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
                popoverWell,
                dismissPill,
                keyOnCard,
            )) {
                assertTrue("dark=$dark ink contrast >= 12", contrastRatio(p.ink, surface) >= 12.0f)
                assertTrue("dark=$dark muted contrast >= 4.5", contrastRatio(p.muted, surface) >= 4.5f)
                assertTrue("dark=$dark accent contrast >= 4.5", contrastRatio(p.accent, surface) >= 4.5f)
                assertTrue("dark=$dark ok contrast >= 4.5", contrastRatio(p.ok, surface) >= 4.5f)
                assertTrue("dark=$dark amber contrast >= 4.5", contrastRatio(p.amber, surface) >= 4.5f)
                assertTrue("dark=$dark danger contrast >= 4.5", contrastRatio(p.danger, surface) >= 4.5f)
                for ((name, color) in iconColors) {
                    assertTrue("dark=$dark $name contrast >= 4.5", contrastRatio(color, surface) >= 4.5f)
                }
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
                for ((name, color) in iconColors) {
                    assertTrue("dark=$dark stacked plate $name >= 4.5", contrastRatio(color, stackedPlate) >= 4.5f)
                }
            }
            for (plateHost in listOf(p.surface, glassCard, glassPill, glassPillOnCard, glassPillSolid, sheetCard)) {
                assertTrue(
                    "dark=$dark accent on keyOn contrast >= 4.5",
                    contrastRatio(p.accent, p.keyOn.compositeOver(plateHost)) >= 4.5f,
                )
            }
            assertTrue("dark=$dark accent and ok stay visually distinct", p.accent != p.ok)
            for (alertHost in listOf(p.bg, glassCard, sheetCard)) {
                for (alertFill in listOf(p.glassAlert, p.glassSheetOpaque)) {
                    val alertBg = alertFill.compositeOver(alertHost)
                    val actionSurface = p.dialogAction.compositeOver(alertBg)
                    assertTrue(
                        "dark=$dark ink on dialog dismiss capsule >= 4.5",
                        contrastRatio(p.ink, actionSurface) >= 4.5f,
                    )
                    assertTrue(
                        "dark=$dark accent on dialog confirm capsule >= 4.5",
                        contrastRatio(p.accent, actionSurface) >= 4.5f,
                    )
                    assertTrue(
                        "dark=$dark danger on dialog destructive capsule >= 4.5",
                        contrastRatio(p.danger, actionSurface) >= 4.5f,
                    )
                }
            }
            assertTrue("dark=$dark badgeInk contrast >= 4.5", contrastRatio(p.badgeInk, p.badge) >= 4.5f)
            assertTrue("dark=$dark onAccent on accentFill >= 4.5", contrastRatio(p.onAccent, p.accentFill) >= 4.5f)
            assertTrue("dark=$dark onOkFill on okFill >= 4.5", contrastRatio(p.onOkFill, p.okFill) >= 4.5f)
            assertTrue(
                "dark=$dark onDangerFill on dangerFill >= 4.5",
                contrastRatio(p.onDangerFill, p.dangerFill) >= 4.5f,
            )
            assertTrue(
                "dark=$dark onAccent on 92% sheet primary button >= 4.5",
                contrastRatio(p.onAccent, p.accentFill.copy(alpha = 0.92f).compositeOver(glassSheet)) >= 4.5f,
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
                    contrastRatio(
                        term.foreground.copy(alpha = 0.72f).compositeOver(previewSurface),
                        previewSurface,
                    ) >= 4.5f,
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
            alignment = PopoverAlignment.Start,
            isRtl = false,
        )
        assertTrue(aboveIme.opensUp)
        assertTrue(aboveIme.alignLeft)
        assertEquals(40, aboveIme.x)
        assertEquals(480 - 260, aboveIme.y)

        // Short menu with plenty of room below opens downward without covering the anchor.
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
            alignment = PopoverAlignment.End,
            isRtl = false,
        )
        assertEquals(false, shortMenu.opensUp)
        assertEquals(false, shortMenu.alignLeft)
        assertEquals(360 - 180, shortMenu.x)
        assertEquals(748, shortMenu.y)

        // RTL TopStart aligns right edge to anchor.right and opens below anchor.bottom.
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
            alignment = PopoverAlignment.Start,
            isRtl = true,
        )
        assertEquals(false, rtlStart.alignLeft)
        assertEquals(360 - 180, rtlStart.x)
        assertEquals(248, rtlStart.y)
    }
}
