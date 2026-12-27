package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.WorkingDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabTitleTest {
    private val block = BlockInfo(id = "b1", label = "shell", creator = null, owner = null)
    private val namedPaneBlock = BlockInfo(id = "b2", label = "server", creator = null, owner = null)
    private val generated =
        WindowInfo(id = "w1", label = "Window 1234abcd", focusedBlockId = "b1", blocks = listOf(block))
    private val named = WindowInfo(id = "w2", label = "nats", focusedBlockId = "b1", blocks = listOf(block))
    private val generatedWithNamedPane = WindowInfo(
        id = "w3",
        label = "Window 5678efab",
        focusedBlockId = "b2",
        blocks = listOf(namedPaneBlock),
    )
    private val view = SessionView(
        revision = 1,
        sessionId = "s1",
        label = "sandbox",
        activeWindowId = "w1",
        windows = listOf(generated, named, generatedWithNamedPane),
    )

    @Test
    fun `shell tab with directory shows program alongside directory`() {
        val state = PocketState(
            programs = mapOf("b1" to "zsh"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, generated, state) { "Tab $it" }
        assertEquals("zsh", title.text)
        assertEquals("/home/dev", title.detail)
        assertEquals("zsh /home/dev", title.fullText)
        assertTrue(title.fromDirectory)

        val dirOnly = resolveTabTitle(
            view,
            generated,
            PocketState(directories = mapOf("b1" to WorkingDirectory("/home/dev"))),
        ) { "Tab $it" }
        assertEquals("/home/dev", dirOnly.text)
        assertEquals(null, dirOnly.detail)
        assertTrue(dirOnly.fromDirectory)
    }

    @Test
    fun `shell tab without directory falls back to shell program then tab number`() {
        val withShell = PocketState(programs = mapOf("b1" to "zsh"))
        val shellTitle = resolveTabTitle(view, generated, withShell) { "Tab $it" }
        assertEquals("zsh", shellTitle.text)
        assertFalse(shellTitle.fromDirectory)

        val empty = PocketState(programs = mapOf("b1" to "   "))
        val fallbackTitle = resolveTabTitle(view, generated, empty) { "Tab $it" }
        assertEquals("Tab 1", fallbackTitle.text)
        assertFalse(fallbackTitle.fromDirectory)
    }

    @Test
    fun `custom tab label takes priority over pane label, title, program, and directory`() {
        val state = PocketState(
            titles = mapOf("b1" to "π - rexpocket"),
            programs = mapOf("b1" to "claude"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, named, state) { "Tab $it" }
        assertEquals("nats", title.text)
        assertFalse(title.fromDirectory)
    }

    @Test
    fun `custom focused pane label takes priority over program title, program, and directory`() {
        val state = PocketState(
            titles = mapOf("b2" to "π - rexpocket"),
            programs = mapOf("b2" to "zsh"),
            directories = mapOf("b2" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, generatedWithNamedPane, state) { "Tab $it" }
        assertEquals("server", title.text)
        assertFalse(title.fromDirectory)
    }

    @Test
    fun `program title and non-shell program do not fall back to directory`() {
        val titledState = PocketState(
            titles = mapOf("b1" to "π - rexpocket"),
            programs = mapOf("b1" to "pi"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val titled = resolveTabTitle(view, generated, titledState) { "Tab $it" }
        assertEquals("π - rexpocket", titled.text)
        assertFalse(titled.fromDirectory)

        val appState = PocketState(
            programs = mapOf("b1" to "claude"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val app = resolveTabTitle(view, generated, appState) { "Tab $it" }
        assertEquals("claude", app.text)
        assertFalse(app.fromDirectory)
    }

    @Test
    fun `generated tab and default shell pane labels normalize to empty for rename editing`() {
        assertEquals("", customTabLabel("Window 1234abcd"))
        assertEquals("nats", customTabLabel("nats"))
        assertEquals("", customPaneLabel("shell"))
        assertEquals("server", customPaneLabel("server"))
    }

    @Test
    fun `default rename placeholders ignore custom tab and pane labels`() {
        val state = PocketState(
            programs = mapOf("b1" to "zsh", "b2" to "zsh"),
            directories = mapOf(
                "b1" to WorkingDirectory("/home/dev"),
                "b2" to WorkingDirectory("/srv/app"),
            ),
        )
        val defaultTab = resolveTabTitle(view, named, state, ignoreWindowLabel = true) { "Tab $it" }
        assertEquals("zsh /home/dev", defaultTab.fullText)
        assertEquals("zsh /srv/app", defaultPaneTitle("zsh", "/srv/app"))
        assertEquals("server", paneTitle(namedPaneBlock, "zsh", "/srv/app"))
    }
}
