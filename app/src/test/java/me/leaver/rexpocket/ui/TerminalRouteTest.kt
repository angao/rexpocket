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

/**
 * When the terminal screen has nothing left to show and should return to the session list.
 * Destroying one session while another exists clears `view` briefly while the next session opens;
 * that transition must keep the terminal open rather than bouncing the user back to Home.
 */
class TerminalRouteTest {
    @Test
    fun `a pending open yields to a different tab session or host`() {
        val pending = Opening.Existing("host-a", "session-a", "tab-a")
        assertTrue(pending.blocks(pending.copy()))
        assertFalse(pending.blocks(pending.copy(windowId = "tab-b")))
        assertFalse(pending.blocks(Opening.Existing("host-a", "session-b")))
        assertFalse(pending.blocks(pending.copy(hostId = "host-b")))
    }

    @Test
    fun `notification panes in the same session are distinct navigation targets`() {
        val pending = Opening.Existing("host-a", "session-a", blockId = "pane-a")
        assertTrue(pending.blocks(pending.copy()))
        assertFalse(pending.blocks(pending.copy(blockId = "pane-b")))
        assertFalse(pending.blocks(pending.copy(hostId = "host-b")))
        assertFalse(pending.blocks(Opening.Existing("host-a", "session-a")))
    }

    @Test
    fun `opening an existing session can yield to a create`() {
        val pending = Opening.Existing("host-a", "session-a")
        assertFalse(pending.blocks(Opening.New("host-a")))
        assertFalse(pending.blocks(Opening.NewTab("host-a", "session-a")))
        assertFalse(pending.blocks(Opening.New("host-b")))
    }

    @Test
    fun `creating a session or tab cannot be superseded by another tap`() {
        for (pending in listOf(Opening.New("host-a"), Opening.NewTab("host-a", "session-a"))) {
            assertTrue(pending.blocks(pending))
            assertTrue(pending.blocks(Opening.Existing("host-a", "session-b")))
            assertTrue(pending.blocks(Opening.NewTab("host-b", "session-b")))
        }
    }

    @Test
    fun `browsing home cancels an auto-restore or an open session`() {
        assertTrue(shouldCancelOnBrowse(Route.Home, opening = null, navigationActive = true, terminalWasOpen = false))
        assertTrue(shouldCancelOnBrowse(Route.Home, opening = null, navigationActive = false, terminalWasOpen = true))
        assertTrue(
            shouldCancelOnBrowse(
                Route.Home,
                opening = Opening.Existing("host-a", "session-a"),
                navigationActive = true,
                terminalWasOpen = false,
            ),
        )
    }

    @Test
    fun `browsing home never cancels a create that already reached rex`() {
        for (opening in listOf(Opening.New("host-a"), Opening.NewTab("host-a", "session-a"))) {
            assertFalse(shouldCancelOnBrowse(Route.Home, opening, navigationActive = true, terminalWasOpen = false))
            assertFalse(shouldCancelOnBrowse(Route.Home, opening, navigationActive = false, terminalWasOpen = true))
        }
    }

    @Test
    fun `browsing home does not cancel on the wide-screen terminal route`() {
        assertFalse(shouldCancelOnBrowse(Route.Term, opening = null, navigationActive = true, terminalWasOpen = true))
        assertFalse(
            shouldCancelOnBrowse(
                Route.Term,
                opening = Opening.Existing("host-a", "session-a"),
                navigationActive = true,
                terminalWasOpen = false,
            ),
        )
    }

    @Test
    fun `browsing a settled home does not retire another terminal generation`() {
        assertFalse(shouldCancelOnBrowse(Route.Home, opening = null, navigationActive = false, terminalWasOpen = false))
    }

    private fun view(sessionId: String, blocks: List<String>): SessionView = SessionView(
        revision = 1,
        sessionId = sessionId,
        label = sessionId,
        activeWindowId = "win:1",
        windows = listOf(
            WindowInfo(
                id = "win:1",
                label = "tab",
                focusedBlockId = blocks.firstOrNull(),
                blocks = blocks.map { BlockInfo(it, it, null, null) },
            ),
        ),
    )

    @Test
    fun `leaves terminal when live and no active session remains`() {
        val state = PocketState(phase = Phase.Live, activeSessionId = null)
        assertTrue(shouldLeaveTerminal(state))
    }

    @Test
    fun `leaves terminal when live and the active session view has no panes`() {
        val state = PocketState(
            phase = Phase.Live,
            activeSessionId = "session:1",
            views = mapOf("session:1" to view("session:1", emptyList())),
        )
        assertTrue(shouldLeaveTerminal(state))
    }

    @Test
    fun `stays on terminal while switching to the next session after destroy`() {
        val state = PocketState(
            phase = Phase.Live,
            activeSessionId = "session:2",
        )
        assertFalse(shouldLeaveTerminal(state))
    }

    @Test
    fun `stays on terminal while the active session has no loaded view yet`() {
        val state = PocketState(
            phase = Phase.Live,
            activeSessionId = "session:2",
            views = mapOf("session:1" to view("session:1", emptyList())),
        )
        assertFalse(shouldLeaveTerminal(state))
    }

    @Test
    fun `stays on terminal when the active session has a focused pane`() {
        val state = PocketState(
            phase = Phase.Live,
            activeSessionId = "session:1",
            views = mapOf("session:1" to view("session:1", listOf("block:1"))),
        )
        assertFalse(shouldLeaveTerminal(state))
    }

    @Test
    fun `stays on terminal while reconnecting`() {
        val state = PocketState(phase = Phase.Reconnecting, activeSessionId = null)
        assertFalse(shouldLeaveTerminal(state))
    }

    @Test
    fun `pane title uses resolved program for default shell label and preserves custom labels`() {
        val shellPane = BlockInfo("b1", "shell", null, null)
        val customPane = BlockInfo("b2", "dispatcher", null, null)

        assertEquals("zsh", paneTitle(shellPane, "zsh"))
        assertEquals("zsh ~/repo", paneTitle(shellPane, "zsh", "~/repo"))
        assertEquals("claude", paneTitle(shellPane, "claude", "~/repo"))
        assertEquals("shell", paneTitle(shellPane, null))
        assertEquals("shell", paneTitle(shellPane, "   "))
        assertEquals("dispatcher", paneTitle(customPane, "zsh", "~/repo"))
    }

    @Test
    fun `switching to another host is cancellable and does not lock out browsing`() {
        val hostOpen = Opening.Host("host-b")
        assertFalse(hostOpen.isCreate)
        assertTrue(hostOpen.blocks(Opening.Host("host-b")))
        assertFalse(hostOpen.blocks(Opening.Host("host-a")))
        assertFalse(hostOpen.blocks(Opening.Existing("host-a", "session-a")))
        assertTrue(shouldCancelOnBrowse(Route.Home, hostOpen, navigationActive = true, terminalWasOpen = false))
    }

    @Test
    fun `pending tab close keeps committing tabs hidden after undo pill expires`() {
        val t1 = TabCloseTarget("host-a", "s1", "w1")
        val t2 = TabCloseTarget("host-a", "s1", "w2")
        val undoable = PendingTabClose(undoable = t1)
        assertTrue(undoable.canUndo)
        assertTrue(undoable.hides("host-a", "s1", "w1"))
        assertFalse(undoable.hides("host-a", "s1", "w2"))

        val committing = PendingTabClose(undoable = null, committing = setOf(t1))
        assertFalse(committing.canUndo)
        assertTrue(committing.hides("host-a", "s1", "w1"))

        val overlapping = PendingTabClose(undoable = t2, committing = setOf(t1))
        assertTrue(overlapping.canUndo)
        assertTrue(overlapping.hides("host-a", "s1", "w1"))
        assertTrue(overlapping.hides("host-a", "s1", "w2"))

        assertNull(overlapping.without { it.hostId == "host-a" && it.sessionId == "s1" })
        val afterUndoRemoved = overlapping.without { it == t2 }
        assertEquals(PendingTabClose(undoable = null, committing = setOf(t1)), afterUndoRemoved)
    }

    @Test
    fun `filterPendingClosedTab falls back activeWindowId and drops emptied sessions`() {
        val win1 = WindowInfo("w1", "Tab 1", "b1", listOf(BlockInfo("b1", "shell", null, null)))
        val win2 = WindowInfo("w2", "Tab 2", "b2", listOf(BlockInfo("b2", "shell", null, null)))
        val winOnly = WindowInfo("w3", "Only", "b3", listOf(BlockInfo("b3", "shell", null, null)))
        val state = PocketState(
            phase = Phase.Live,
            activeSessionId = "s1",
            sessions = listOf(ListedSession("s1", "One"), ListedSession("s2", "Two")),
            views = mapOf(
                "s1" to SessionView(1L, "s1", "One", activeWindowId = "w1", windows = listOf(win1, win2)),
                "s2" to SessionView(1L, "s2", "Two", activeWindowId = "w3", windows = listOf(winOnly)),
            ),
        )

        val hideActive =
            filterPendingClosedTab(state, "host-a", PendingTabClose(undoable = TabCloseTarget("host-a", "s1", "w1")))
        assertEquals(listOf("w2"), hideActive.views["s1"]?.windows?.map { it.id })
        assertEquals("w2", hideActive.views["s1"]?.activeWindowId)
        assertEquals(listOf("s1", "s2"), hideActive.sessions.map { it.id })

        val hideLastOfS2 =
            filterPendingClosedTab(state, "host-a", PendingTabClose(undoable = TabCloseTarget("host-a", "s2", "w3")))
        assertNull(hideLastOfS2.views["s2"])
        assertEquals(listOf("s1"), hideLastOfS2.sessions.map { it.id })

        // Closing on a different host leaves this host's state untouched.
        assertEquals(
            state,
            filterPendingClosedTab(state, "host-b", PendingTabClose(undoable = TabCloseTarget("host-a", "s1", "w1"))),
        )
    }
}
