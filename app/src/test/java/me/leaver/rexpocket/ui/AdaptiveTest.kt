package me.leaver.rexpocket.ui

import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a window is laid out as. The classes are the platform's - a phone, a small tablet or an
 * unfolded foldable, a tablet or a desk window - and a phone held sideways is wide but has no height
 * for two panes. This is the one part of the layout a computer can check: the rest is the screen.
 */
class AdaptiveTest {
    private val phone = WindowSizeClass(0, WindowSizeClass.HEIGHT_DP_EXPANDED_LOWER_BOUND)
    private val phoneSideways = WindowSizeClass(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND, 0)
    private val foldable = WindowSizeClass(
        WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND,
        WindowSizeClass.HEIGHT_DP_EXPANDED_LOWER_BOUND,
    )
    private val tablet = WindowSizeClass(
        WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND,
        WindowSizeClass.HEIGHT_DP_EXPANDED_LOWER_BOUND,
    )

    @Test
    fun `a phone keeps one column, with or without a pane open`() {
        assertEquals(WindowLayout.OneColumn, layoutFor(phone, hasHosts = true, terminalOpen = false))
        assertEquals(WindowLayout.OneColumn, layoutFor(phone, hasHosts = true, terminalOpen = true))
    }

    @Test
    fun `a window too narrow for two panes holds the list to the width it reads at`() {
        assertEquals(WindowLayout.CappedColumn, layoutFor(foldable, hasHosts = true, terminalOpen = false))
    }

    @Test
    fun `a pane takes the whole window when there is no room beside it`() {
        assertEquals(WindowLayout.OneColumn, layoutFor(foldable, hasHosts = true, terminalOpen = true))
    }

    @Test
    fun `a tablet or a desk window keeps the list beside the pane`() {
        assertEquals(WindowLayout.ListDetail, layoutFor(tablet, hasHosts = true, terminalOpen = false))
        assertEquals(WindowLayout.ListDetail, layoutFor(tablet, hasHosts = true, terminalOpen = true))
    }

    @Test
    fun `a phone held sideways keeps one column, wide as it is`() {
        // The width class alone would give it two panes; the height class is what says no.
        assertEquals(WindowLayout.CappedColumn, layoutFor(phoneSideways, hasHosts = true, terminalOpen = false))
        assertEquals(WindowLayout.OneColumn, layoutFor(phoneSideways, hasHosts = true, terminalOpen = true))
    }

    @Test
    fun `nothing to list leaves nothing to put beside a pane`() {
        assertEquals(WindowLayout.CappedColumn, layoutFor(tablet, hasHosts = false, terminalOpen = false))
    }

    @Test
    fun `the list takes two fifths of the window, held between a title and the terminal's room`() {
        assertEquals(336.dp, listPaneWidth(840.dp))
        assertEquals(384.dp, listPaneWidth(960.dp))
        assertEquals(420.dp, listPaneWidth(1280.dp))
        assertEquals(420.dp, listPaneWidth(2560.dp))
        assertEquals(320.dp, listPaneWidth(600.dp))
    }

    @Test
    fun `collapsing the sidebar hides it only while a terminal pane is open`() {
        assertEquals(true, showListSidebar(terminalOpen = true, sidebarCollapsed = false))
        assertEquals(false, showListSidebar(terminalOpen = true, sidebarCollapsed = true))
        assertEquals(true, showListSidebar(terminalOpen = false, sidebarCollapsed = true))
        assertEquals(true, showListSidebar(terminalOpen = false, sidebarCollapsed = false))
    }

    @Test
    fun `user-resized sidebar width respects min, max, and adaptive default`() {
        assertEquals(listPaneWidth(1280.dp), resolvedSidebarWidth(1280.dp, preferred = null))
        assertEquals(300.dp, resolvedSidebarWidth(1280.dp, preferred = 300.dp))
        assertEquals(500.dp, resolvedSidebarWidth(1280.dp, preferred = 500.dp))
        assertEquals(SIDEBAR_MIN, resolvedSidebarWidth(1280.dp, preferred = 120.dp))
        assertEquals(COLUMN_MAX, resolvedSidebarWidth(1280.dp, preferred = 720.dp))
        // On a smaller tablet (840 dp), max is capped at 55% (462 dp) so the terminal keeps room.
        assertEquals(462.dp, resolvedSidebarWidth(840.dp, preferred = 560.dp))
        // Even on an unexpectedly narrow window, clamping never fails with min > max.
        assertEquals(SIDEBAR_MIN, resolvedSidebarWidth(500.dp, preferred = 400.dp))
    }
}
