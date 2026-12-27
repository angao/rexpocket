package me.leaver.rexpocket.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two keyboards a terminal lives with. The pane is moved for the screen keyboard and never
 * resized for it - a program takes a resize as a window change and redraws everything - and a
 * keyboard on the desk sends its keys to the pane without the screen's bar in the way.
 */
class KeyboardTest {
    @Test
    fun `a closed keyboard moves nothing`() {
        assertEquals(0f, imeShift(imePx = 0, paneHeightPx = 1000), 0.01f)
    }

    @Test
    fun `the pane moves by the keyboard, so the bottom of the terminal stays above it`() {
        // What has to stay on screen is the last row of the grid, where a program draws the line
        // being typed into - not the cursor, which a full-screen program hides.
        assertEquals(400f, imeShift(imePx = 400, paneHeightPx = 1000), 0.01f)
    }

    @Test
    fun `a keyboard taller than the pane takes the whole pane`() {
        assertEquals(1000f, imeShift(imePx = 1400, paneHeightPx = 1000), 0.01f)
    }

    @Test
    fun `a pane that has not been laid out yet is left alone`() {
        assertEquals(0f, imeShift(imePx = 400, paneHeightPx = 0), 0.01f)
    }

    @Test
    fun `a prompt near the top does not slide off screen`() {
        // 50 rows at 20px = 1000px pane; keyboard covers the bottom 400px (rows 30..49).
        // Content ending at row 2 (60px) is already well above the keyboard.
        assertEquals(
            0f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = 2, cellHeightPx = 20f),
            0.01f,
        )
    }

    @Test
    fun `content reaching the bottom shifts by the full keyboard height`() {
        // Row 49 ends at 1000px, so keeping it above the 400px keyboard takes the full 400px shift.
        assertEquals(
            400f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = 49, cellHeightPx = 20f),
            0.01f,
        )
    }

    @Test
    fun `content partly covered by the keyboard shifts only as far as needed`() {
        // Row 34 ends at 700px; visible height above keyboard is 600px, so only a 100px shift is needed.
        assertEquals(
            100f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = 34, cellHeightPx = 20f),
            0.01f,
        )
    }

    @Test
    fun `an empty viewport with no cursor does not shift`() {
        assertEquals(
            0f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = -1, cellHeightPx = 20f),
            0.01f,
        )
    }

    @Test
    fun `the room under the pane is not part of what the keyboard covers`() {
        // The pane stops 250px above the window's bottom edge, so of a 400px keyboard only 150px
        // reach it: content ending at row 34 (700px) already fits in the 850px still visible.
        assertEquals(
            0f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = 34, cellHeightPx = 20f, bottomInsetPx = 250),
            0.01f,
        )
    }

    @Test
    fun `content to the last row shifts by what the keyboard covers, not by its height`() {
        // A phone pane shaped like the one measured on a 1440x3200 device: 40 rows of 60px (a
        // 2400px grid) in a 2430px pane, a 1111px keyboard over the 75px navigation bar. The
        // keyboard covers 1036px of the pane, so 1394px stay visible and the last row needs a
        // shift of 1006px - not 1111px, which would leave rows behind the top bar for nothing.
        assertEquals(
            1006f,
            imeShift(imePx = 1111, paneHeightPx = 2430, contentBottomRow = 39, cellHeightPx = 60f, bottomInsetPx = 75),
            0.01f,
        )
    }

    @Test
    fun `content a few rows up shifts only by what is still covered`() {
        // The same pane with content to row 35: 2160px of content in the 1394px left visible.
        assertEquals(
            766f,
            imeShift(imePx = 1111, paneHeightPx = 2430, contentBottomRow = 35, cellHeightPx = 60f, bottomInsetPx = 75),
            0.01f,
        )
    }

    @Test
    fun `a keyboard that never reaches the pane moves nothing`() {
        // The pane ends above the keyboard's top edge: there is nothing to move out of its way.
        assertEquals(
            0f,
            imeShift(imePx = 400, paneHeightPx = 1000, contentBottomRow = 49, cellHeightPx = 20f, bottomInsetPx = 400),
            0.01f,
        )
    }

    @Test
    fun `the key bar goes with a keyboard on the desk, unless it was asked for`() {
        assertFalse(keyBarShown(hardwareKeyboard = true, always = false))
        assertTrue(keyBarShown(hardwareKeyboard = true, always = true))
        assertTrue(keyBarShown(hardwareKeyboard = false, always = false))
        assertTrue(keyBarShown(hardwareKeyboard = false, always = true))
    }

    @Test
    fun `overlayShift stays zero at rest and tracks expanded multi-pane dock without resizing pane`() {
        // Closed keyboard: resting nav 75px + resting PaneBar 186px == live dock 186px -> 0 shift.
        assertEquals(
            0f,
            overlayShift(
                imePx = 0,
                navBarPx = 75,
                dockPx = 186,
                restingNavPx = 75,
                restingDockPx = 186,
                paneHeightPx = 1200,
                contentBottomRow = 39,
                cellHeightPx = 30f,
            ),
            0.01f,
        )
        // Keyboard opens (700px) and KeyBar expands dock from 186px to 348px (+162px):
        // total coverage above resting bottom = (700 + 348) - (75 + 186) = 787px.
        assertEquals(
            787f,
            overlayShift(
                imePx = 700,
                navBarPx = 75,
                dockPx = 348,
                restingNavPx = 75,
                restingDockPx = 186,
                paneHeightPx = 1200,
                contentBottomRow = 39,
                cellHeightPx = 30f,
            ),
            0.01f,
        )
    }

    @Test
    fun `overlayShift handles tablet taskbar hiding while IME is open and returns to zero on close`() {
        // Tablet resting taskbar 180px hides to 0px while IME (800px) is open; dock stays 160px.
        // Coverage above resting bottom = (800 + 160) - (180 + 160) = 620px.
        assertEquals(
            620f,
            overlayShift(
                imePx = 800,
                navBarPx = 0,
                dockPx = 160,
                restingNavPx = 180,
                restingDockPx = 160,
                paneHeightPx = 1000,
                contentBottomRow = 49,
                cellHeightPx = 20f,
            ),
            0.01f,
        )
        // IME closes while taskbar is still restoring (navBarPx = 0): coveredPx clamps to 0.
        assertEquals(
            0f,
            overlayShift(
                imePx = 0,
                navBarPx = 0,
                dockPx = 160,
                restingNavPx = 180,
                restingDockPx = 160,
                paneHeightPx = 1000,
                contentBottomRow = 49,
                cellHeightPx = 20f,
            ),
            0.01f,
        )
    }

    @Test
    fun `overlayShift clears compose bar or floating keyboard dock expansion even when imePx is zero`() {
        // Floating keyboard or ComposeInputBar expands dock from 160px to 420px while imePx = 0.
        assertEquals(
            260f,
            overlayShift(
                imePx = 0,
                navBarPx = 75,
                dockPx = 420,
                restingNavPx = 75,
                restingDockPx = 160,
                paneHeightPx = 1000,
                contentBottomRow = 49,
                cellHeightPx = 20f,
            ),
            0.01f,
        )
    }

    @Test
    fun `restingDockDp returns the static resting height for each chrome configuration`() {
        assertEquals(64.dp, restingDockDp(splitPanes = false, dock = true, keyBarWithKeyboard = false, live = true))
        assertEquals(64.dp, restingDockDp(splitPanes = false, dock = false, keyBarWithKeyboard = false, live = true))
        assertEquals(0.dp, restingDockDp(splitPanes = false, dock = false, keyBarWithKeyboard = false, live = false))
        assertEquals(62.dp, restingDockDp(splitPanes = true, dock = true, keyBarWithKeyboard = false, live = true))
        assertEquals(108.dp, restingDockDp(splitPanes = true, dock = true, keyBarWithKeyboard = true, live = true))
    }

    @Test
    fun `imeDockDp matches active dock height when soft keyboard is raised`() {
        assertEquals(64.dp, imeDockDp(splitPanes = false, dock = true, live = true))
        assertEquals(64.dp, imeDockDp(splitPanes = false, dock = false, live = true))
        assertEquals(0.dp, imeDockDp(splitPanes = false, dock = false, live = false))
        assertEquals(108.dp, imeDockDp(splitPanes = true, dock = true, live = true))
        assertEquals(62.dp, imeDockDp(splitPanes = true, dock = false, live = true))
    }

    @Test
    fun `altScreenImeOcclusionPx resizes owned altscreen only when enough rows remain`() {
        // Portrait phone: 2200px pane (44 rows @ 50px), IME 900px over 100px nav -> 800px occluded,
        // leaving 28 rows (>= MIN_ALTSCREEN_IME_ROWS).
        assertEquals(
            800,
            altScreenImeOcclusionPx(
                alternateScreen = true,
                owning = true,
                imeTargetPx = 900,
                targetDockPx = 192,
                restingNavPx = 100,
                restingDockPx = 192,
                paneHeightPx = 2200,
                cellHeightPx = 50f,
            ),
        )
        // Primary screen never resizes for IME.
        assertEquals(
            0,
            altScreenImeOcclusionPx(
                alternateScreen = false,
                owning = true,
                imeTargetPx = 900,
                targetDockPx = 192,
                restingNavPx = 100,
                restingDockPx = 192,
                paneHeightPx = 2200,
                cellHeightPx = 50f,
            ),
        )
        // Remote-owned (desktop) pane never resizes for phone IME.
        assertEquals(
            0,
            altScreenImeOcclusionPx(
                alternateScreen = true,
                owning = false,
                imeTargetPx = 900,
                targetDockPx = 192,
                restingNavPx = 100,
                restingDockPx = 192,
                paneHeightPx = 2200,
                cellHeightPx = 50f,
            ),
        )
        // Landscape phone: 600px pane with 400px occlusion leaves 200px / 40px = 5 rows (< 10) -> no resize.
        assertEquals(
            0,
            altScreenImeOcclusionPx(
                alternateScreen = true,
                owning = true,
                imeTargetPx = 450,
                targetDockPx = 192,
                restingNavPx = 50,
                restingDockPx = 192,
                paneHeightPx = 600,
                cellHeightPx = 40f,
            ),
        )
        // Closed or floating keyboard (imeTargetPx = 0) -> no occlusion.
        assertEquals(
            0,
            altScreenImeOcclusionPx(
                alternateScreen = true,
                owning = true,
                imeTargetPx = 0,
                targetDockPx = 192,
                restingNavPx = 100,
                restingDockPx = 192,
                paneHeightPx = 2200,
                cellHeightPx = 50f,
            ),
        )
    }

    @Test
    fun `dockImeLiftPx and imeTravelProgress track keyboard travel cleanly above nav bar`() {
        assertEquals(0, dockImeLiftPx(imePx = 0, navBarPx = 100))
        assertEquals(0, dockImeLiftPx(imePx = 80, navBarPx = 100))
        assertEquals(800, dockImeLiftPx(imePx = 900, navBarPx = 100))

        // Opening 0 -> 900 over 100px nav bar.
        assertEquals(0f, imeTravelProgress(imePx = 0, imeSourcePx = 0, imeTargetPx = 900, navBarPx = 100), 0.001f)
        assertEquals(0f, imeTravelProgress(imePx = 100, imeSourcePx = 0, imeTargetPx = 900, navBarPx = 100), 0.001f)
        assertEquals(0.5f, imeTravelProgress(imePx = 500, imeSourcePx = 0, imeTargetPx = 900, navBarPx = 100), 0.001f)
        assertEquals(1f, imeTravelProgress(imePx = 900, imeSourcePx = 0, imeTargetPx = 900, navBarPx = 100), 0.001f)

        // Closing 900 -> 0 over 100px nav bar stays symmetrical.
        assertEquals(1f, imeTravelProgress(imePx = 900, imeSourcePx = 900, imeTargetPx = 0, navBarPx = 100), 0.001f)
        assertEquals(0.5f, imeTravelProgress(imePx = 500, imeSourcePx = 900, imeTargetPx = 0, navBarPx = 100), 0.001f)
        assertEquals(0f, imeTravelProgress(imePx = 100, imeSourcePx = 900, imeTargetPx = 0, navBarPx = 100), 0.001f)

        // Height change while open (900 -> 1100) stays near 1f so KeyBar never flickers.
        assertEquals(
            0.8f,
            imeTravelProgress(imePx = 900, imeSourcePx = 900, imeTargetPx = 1100, navBarPx = 100),
            0.001f,
        )
        assertEquals(1f, keyBarFadeAlpha(0.8f), 0.001f)

        // Floating keyboard reports visible with zero bottom inset -> full progress so KeyBar shows.
        assertEquals(
            1f,
            imeTravelProgress(imePx = 0, imeSourcePx = 0, imeTargetPx = 0, navBarPx = 100, imeVisible = true),
            0.001f,
        )
        // Docked keyboard on frame 0 still starts at 0f even once imeVisible flips true.
        assertEquals(
            0f,
            imeTravelProgress(imePx = 0, imeSourcePx = 0, imeTargetPx = 900, navBarPx = 100, imeVisible = true),
            0.001f,
        )
    }

    @Test
    fun `dock fade curves crossfade cleanly near the bottom of keyboard travel`() {
        assertEquals(1f, restingControlsAlpha(0f), 0.001f)
        assertEquals(0f, keyBarFadeAlpha(0f), 0.001f)
        assertEquals(0f, restingControlsAlpha(0.4f), 0.001f)
        assertEquals(1f, keyBarFadeAlpha(0.75f), 0.001f)
        assertEquals(0f, restingControlsAlpha(1f), 0.001f)
        assertEquals(1f, keyBarFadeAlpha(1f), 0.001f)
    }

    @Test
    fun `animatedOverlayShift keeps resized altscreen and compose-mode altscreen anchored at zero`() {
        // Opening / settled owned altscreen with sufficient rows stays anchored.
        assertEquals(
            0f,
            animatedOverlayShift(
                imePx = 900,
                imeSourcePx = 0,
                imeTargetPx = 900,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 192 },
                paneHeightPx = 2200,
                contentBottomRow = 43,
                cellHeightPx = 50f,
                alternateScreen = true,
                owning = true,
                composeOpen = false,
            ),
            0.01f,
        )
        // Closing IME in an owned altscreen stays anchored at 0f even after the full-height redraw
        // arrives mid-animation (imeTargetPx already 0 while imePx is still 700).
        assertEquals(
            0f,
            animatedOverlayShift(
                imePx = 700,
                imeSourcePx = 900,
                imeTargetPx = 0,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 192 },
                paneHeightPx = 2200,
                contentBottomRow = 43,
                cellHeightPx = 50f,
                alternateScreen = true,
                owning = true,
                composeOpen = false,
            ),
            0.01f,
        )
        // Remote-owned altscreen (not resized) still shifts smoothly while IME animates.
        assertEquals(
            600f,
            animatedOverlayShift(
                imePx = 700,
                imeSourcePx = 900,
                imeTargetPx = 0,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 192 },
                paneHeightPx = 2200,
                contentBottomRow = 43,
                cellHeightPx = 50f,
                alternateScreen = true,
                owning = false,
                composeOpen = false,
            ),
            0.01f,
        )
        // Altscreen with ComposeInputBar open (even if remote-owned) stays anchored.
        assertEquals(
            0f,
            animatedOverlayShift(
                imePx = 900,
                imeSourcePx = 900,
                imeTargetPx = 900,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 450 },
                paneHeightPx = 2200,
                contentBottomRow = 43,
                cellHeightPx = 50f,
                alternateScreen = true,
                owning = false,
                composeOpen = true,
            ),
            0.01f,
        )
    }

    @Test
    fun `animatedOverlayShift interpolates mid-screen primary content smoothly without velocity kink`() {
        // 44 rows @ 50px = 2200px pane; content ends at row 30 (1550px).
        // Final shift for 900px IME over 100px nav = (1550 - (2200 - 800)) = 150px.
        // At halfway through IME travel (imePx = 500, t = 0.5), shift is smoothly 75px instead of 0px.
        assertEquals(
            75f,
            animatedOverlayShift(
                imePx = 500,
                imeSourcePx = 0,
                imeTargetPx = 900,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 192 },
                paneHeightPx = 2200,
                contentBottomRow = 30,
                cellHeightPx = 50f,
                alternateScreen = false,
                owning = true,
                composeOpen = false,
            ),
            0.01f,
        )
        // Switching keyboard height while open (900 -> 1100, final shift 150 -> 350) interpolates
        // smoothly from 150px to 350px without jumping.
        assertEquals(
            250f,
            animatedOverlayShift(
                imePx = 1000,
                imeSourcePx = 900,
                imeTargetPx = 1100,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = { 192 },
                paneHeightPx = 2200,
                contentBottomRow = 30,
                cellHeightPx = 50f,
                alternateScreen = false,
                owning = true,
                composeOpen = false,
            ),
            0.01f,
        )
    }

    @Test
    fun `animatedOverlayShift skips liveDockPx during standard IME animation and uses occlusionCellHeightPx`() {
        var reads = 0
        assertEquals(
            75f,
            animatedOverlayShift(
                imePx = 500,
                imeSourcePx = 0,
                imeTargetPx = 900,
                navBarPx = 100,
                restingNavPx = 100,
                restingDockPx = 192,
                imeDockPx = 192,
                liveDockPx = {
                    reads += 1
                    192
                },
                paneHeightPx = 2200,
                contentBottomRow = 30,
                cellHeightPx = 50f,
                alternateScreen = false,
                owning = true,
                composeOpen = false,
            ),
            0.01f,
        )
        assertEquals(0, reads)

        // With 1300px remaining: scaled cellHeightPx=100 gives 13 rows (>=10), unscaled 150 gives 8 (<10).
        // Occlusion decision uses occlusionCellHeightPx, so it is NOT resized and shifts instead of anchoring at 0.
        val shift = animatedOverlayShift(
            imePx = 900,
            imeSourcePx = 0,
            imeTargetPx = 900,
            navBarPx = 100,
            restingNavPx = 100,
            restingDockPx = 192,
            imeDockPx = 192,
            liveDockPx = { 192 },
            paneHeightPx = 2100,
            contentBottomRow = 20,
            cellHeightPx = 100f,
            alternateScreen = true,
            owning = true,
            composeOpen = false,
            occlusionCellHeightPx = 150f,
        )
        assertEquals(800f, shift, 0.01f)
    }
}
