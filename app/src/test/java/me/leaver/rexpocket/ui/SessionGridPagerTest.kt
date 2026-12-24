package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionGridPagerTest {
    private fun sessionView(id: String, label: String): SessionView = SessionView(
        sessionId = id,
        label = label,
        revision = 1L,
        activeWindowId = "w-$id",
        windows = listOf(
            WindowInfo(
                id = "w-$id",
                label = "tab-$id",
                focusedBlockId = "b-$id",
                blocks = listOf(BlockInfo(id = "b-$id", label = "shell", creator = null, owner = null)),
            ),
        ),
    )

    @Test
    fun sessionGridPagesFallsBackToActiveViewWhenSessionListEmpty() {
        val view = sessionView("s1", "One")
        val pages = sessionGridPages(PocketState(), view)
        assertEquals(listOf(ListedSession("s1", "One")), pages)
    }

    @Test
    fun resolveSessionGridPageIndexKeepsTrackedSessionAcrossReorder() {
        val pages = listOf(
            ListedSession("s2", "Two"),
            ListedSession("s1", "One"),
            ListedSession("s3", "Three"),
        )
        assertEquals(1, resolveSessionGridPageIndex(pages, trackedSessionId = "s1", fallbackIndex = 0))
        assertEquals(2, resolveSessionGridPageIndex(pages, trackedSessionId = "missing", fallbackIndex = 5))
    }

    @Test
    fun sessionGridViewForPrefersStateViewsAndFallsBackToActiveView() {
        val view1 = sessionView("s1", "One")
        val view2 = sessionView("s2", "Two")
        val state = PocketState(views = mapOf("s2" to view2))
        assertEquals(view1, sessionGridViewFor(state, view1, "s1"))
        assertEquals(view2, sessionGridViewFor(state, view1, "s2"))
        assertNull(sessionGridViewFor(state, view1, "s3"))
    }

    @Test
    fun reconnectChromeHelpersDelayReconnectingAndKeepHostViews() {
        assertTrue(shouldDelayPhaseDisplay(Phase.Live, Phase.Reconnecting))
        assertFalse(shouldDelayPhaseDisplay(Phase.Connecting, Phase.Reconnecting))
        assertFalse(shouldDelayPhaseDisplay(Phase.Reconnecting, Phase.Live))

        val view = sessionView("s1", "One")
        assertTrue(shouldShowHostViews(PocketState(phase = Phase.Live)))
        assertTrue(shouldShowHostViews(PocketState(phase = Phase.Reconnecting, views = mapOf("s1" to view))))
        assertFalse(shouldShowHostViews(PocketState(phase = Phase.Reconnecting)))
        assertFalse(shouldShowHostViews(PocketState(phase = Phase.Connecting, views = mapOf("s1" to view))))
    }
}
