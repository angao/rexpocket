package me.leaver.rexpocket.terminal

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalColorContrastTest {
    private val sessions = mutableListOf<TerminalSession>()

    @After
    fun close() = sessions.forEach { it.close() }

    private fun lightSession(columns: Int, rows: Int, output: String): TerminalFrame {
        val session = requireNotNull(TerminalSession.create(columns, rows))
        sessions += session
        session.theme = TerminalTheme(
            foreground = 0xFF202328.toInt(),
            background = 0xFFFFFFFF.toInt(),
            cursor = 0xFF1D68E4.toInt(),
            selection = 0xFFBAD4F4.toInt(),
        )
        session.feedOutput(output.toByteArray())
        return requireNotNull(session.frame())
    }

    private fun darkSession(columns: Int, rows: Int, output: String): TerminalFrame {
        val session = requireNotNull(TerminalSession.create(columns, rows))
        sessions += session
        session.theme = TerminalTheme(
            foreground = 0xFFD1DAE1.toInt(),
            background = 0xFF0C1016.toInt(),
            cursor = 0xFF7EF4B6.toInt(),
            selection = 0xFF1F3549.toInt(),
        )
        session.feedOutput(output.toByteArray())
        return requireNotNull(session.frame())
    }

    @Test
    fun lightNeutralForegroundsInvertToCrispInkWhilePreservingHierarchy() {
        val white = 0xFFFFFFFF.toInt()
        val primaryLight = 0xFFE6EDF3.toInt()
        val secondaryLight = 0xFFC2CAD2.toInt()

        val adaptedWhite = TerminalColorContrast.adaptForeground(white, white, faint = false)
        val adaptedPrimary = TerminalColorContrast.adaptForeground(primaryLight, white, faint = false)
        val adaptedSecondary = TerminalColorContrast.adaptForeground(secondaryLight, white, faint = false)

        assertTrue(TerminalColorContrast.contrastRatio(adaptedWhite, white) >= 10f)
        assertTrue(TerminalColorContrast.contrastRatio(adaptedPrimary, white) >= 8f)
        assertTrue(TerminalColorContrast.contrastRatio(adaptedSecondary, white) >= 5f)
        // Brighter dark-mode primary text maps darker than dimmer secondary text on light paper.
        val lumWhite = TerminalColorContrast.relativeLuminance(adaptedWhite)
        val lumPrimary = TerminalColorContrast.relativeLuminance(adaptedPrimary)
        val lumSecondary = TerminalColorContrast.relativeLuminance(adaptedSecondary)
        assertTrue(lumWhite < lumSecondary)
        assertTrue(lumPrimary < lumSecondary)
    }

    @Test
    fun chromaticPastelsDeepenToWcagAaWhilePreservingDominantHue() {
        val white = 0xFFFFFFFF.toInt()
        val pastelCyan = 0xFF8BE9FD.toInt()
        val pastelGreen = 0xFF50FA7B.toInt()
        val pastelYellow = 0xFFF1FA8C.toInt()
        val pastelPink = 0xFFFF79C6.toInt()

        for (color in listOf(pastelCyan, pastelGreen, pastelYellow, pastelPink)) {
            val adapted = TerminalColorContrast.adaptForeground(color, white, faint = false)
            assertTrue(
                "expected >= 4.5 contrast for 0x${color.toUInt().toString(16)}",
                TerminalColorContrast.contrastRatio(adapted, white) >= 4.5f,
            )
        }
        val adaptedGreen = TerminalColorContrast.adaptForeground(pastelGreen, white, faint = false)
        val r = (adaptedGreen ushr 16) and 0xFF
        val g = (adaptedGreen ushr 8) and 0xFF
        val b = adaptedGreen and 0xFF
        assertTrue("green hue preserved: r=$r g=$g b=$b", g > r && g > b)
    }

    @Test
    fun alreadyReadableLightAndDarkColorsPassThroughUntouched() {
        val white = 0xFFFFFFFF.toInt()
        for (c in listOf(0xFF202328, 0xFF1D68E4, 0xFF348034, 0xFFB83D25, 0xFF666D75)) {
            assertEquals(c.toInt(), TerminalColorContrast.adaptForeground(c.toInt(), white, faint = false))
        }
        // White text on a saturated blue badge stays pure white.
        assertEquals(
            0xFFFFFFFF.toInt(),
            TerminalColorContrast.adaptForeground(0xFFFFFFFF.toInt(), 0xFF1D68E4.toInt(), faint = false),
        )

        // Dark-mode palette colors (including dim comment grays) pass through untouched.
        val darkPaper = 0xFF0C1016.toInt()
        for (c in listOf(0xFFD1DAE1, 0xFF546270, 0xFF5DE39E, 0xFF6CA3E6, 0xFFEB6C85)) {
            assertEquals(c.toInt(), TerminalColorContrast.adaptForeground(c.toInt(), darkPaper, faint = false))
        }
        // Near-invisible dark-on-dark is rescued.
        val rescued = TerminalColorContrast.adaptForeground(0xFF101216.toInt(), darkPaper, faint = false)
        assertTrue(TerminalColorContrast.contrastRatio(rescued, darkPaper) >= 2.0f)

        // Mid-tone gray (lum ~0.48, below light-paper 0.50 but above WCAG 0.179 midpoint) darkens
        // illegible white ink toward black instead of getting stuck at white (< 2:1).
        val midGray = 0xFFB8B8B8.toInt()
        val rescuedOnMidGray = TerminalColorContrast.adaptForeground(white, midGray, faint = false)
        assertTrue(
            "expected >= 2.0 contrast on mid-gray, got ${TerminalColorContrast.contrastRatio(
                rescuedOnMidGray,
                midGray,
            )}",
            TerminalColorContrast.contrastRatio(rescuedOnMidGray, midGray) >= 2.0f,
        )
    }

    @Test
    fun darkNeutralPillsRemapToSoftLightSurfacesWhileColoredBadgesStayIntact() {
        val codeBlock = 0xFF161B22.toInt()
        val inlinePill = 0xFF262B33.toInt()
        val elevatedPill = 0xFF3B4252.toInt()

        val lightBlock = TerminalColorContrast.adaptBackground(codeBlock, remapDarkNeutralBg = true)
        val lightPill = TerminalColorContrast.adaptBackground(inlinePill, remapDarkNeutralBg = true)
        val lightElevated = TerminalColorContrast.adaptBackground(elevatedPill, remapDarkNeutralBg = true)

        assertTrue(TerminalColorContrast.relativeLuminance(lightBlock) > 0.75f)
        assertTrue(TerminalColorContrast.relativeLuminance(lightPill) > 0.70f)
        assertTrue(TerminalColorContrast.relativeLuminance(lightElevated) > 0.65f)
        // Deeper dark blocks map closer to white paper than elevated pills (monotonic hierarchy).
        assertTrue(
            TerminalColorContrast.relativeLuminance(lightBlock) >
                TerminalColorContrast.relativeLuminance(lightElevated),
        )

        // Light foreground text inside the remapped pill adapts to crisp readable ink.
        val codeText = TerminalColorContrast.adaptForeground(0xFFE6EDF3.toInt(), lightPill, faint = false)
        assertTrue(TerminalColorContrast.contrastRatio(codeText, lightPill) >= 7f)

        // Saturated colored backgrounds (status badges, git diff lines) are never remapped.
        for (badge in listOf(0xFF1D68E4, 0xFF107338, 0xFFC41429, 0xFF1A3B22, 0xFF3D1C1E)) {
            assertEquals(badge.toInt(), TerminalColorContrast.adaptBackground(badge.toInt(), remapDarkNeutralBg = true))
        }
        // Disabled remapping leaves dark neutral pills untouched.
        assertEquals(inlinePill, TerminalColorContrast.adaptBackground(inlinePill, remapDarkNeutralBg = false))
    }

    @Test
    fun faintTextOnLightPaperMaintainsLegibleCompositedContrast() {
        val white = 0xFFFFFFFF.toInt()
        val faintLightGray = TerminalColorContrast.adaptForeground(
            0xFFD1D7DD.toInt(),
            white,
            faint = true,
            faintAlpha = 150,
        )
        val blended = blend(faintLightGray, white, 150)
        assertTrue(TerminalColorContrast.contrastRatio(blended, white) >= 3.0f)
    }

    @Test
    fun shouldRemapDarkSurfacesDistinguishesPartialPillsFromFullScreenDarkTui() {
        // Light paper with inline dark code pills -> remap enabled.
        val partialPills = lightSession(
            30,
            5,
            "see \u001b[48;2;38;43;51m\u001b[38;2;230;237;243m/v1/sandbox\u001b[0m here",
        )
        assertTrue(TerminalColorContrast.shouldRemapDarkSurfaces(partialPills))

        // Full-screen explicitly painted dark TUI (e.g. dark-themed Neovim) -> keep authentic dark theme.
        val fullDarkBg = "\u001b[48;2;26;27;38m" + (0 until 5).joinToString("\r\n") { " ".repeat(30) }
        val fullScreenDark = lightSession(30, 5, fullDarkBg)
        assertFalse(TerminalColorContrast.shouldRemapDarkSurfaces(fullScreenDark))

        // Dark terminal theme never remaps dark surfaces.
        val darkTerm = darkSession(30, 5, "see \u001b[48;2;38;43;51mcode\u001b[0m")
        assertFalse(TerminalColorContrast.shouldRemapDarkSurfaces(darkTerm))
    }

    private fun blend(fg: Int, bg: Int, alpha: Int): Int {
        val inv = 255 - alpha
        val r = (((fg ushr 16) and 0xFF) * alpha + ((bg ushr 16) and 0xFF) * inv + 127) / 255
        val g = (((fg ushr 8) and 0xFF) * alpha + ((bg ushr 8) and 0xFF) * inv + 127) / 255
        val b = ((fg and 0xFF) * alpha + (bg and 0xFF) * inv + 127) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
