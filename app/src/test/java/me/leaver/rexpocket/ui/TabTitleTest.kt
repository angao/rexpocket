package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.WorkingDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabTitleTest {
    private val block = BlockInfo(id = "b1", label = "shell", creator = null, owner = null)
    private val generated = WindowInfo(id = "w1", label = "Window 1234abcd", focusedBlockId = "b1", blocks = listOf(block))
    private val named = WindowInfo(id = "w2", label = "nats", focusedBlockId = "b1", blocks = listOf(block))
    private val view = SessionView(
        revision = 1,
        sessionId = "s1",
        label = "sandbox",
        activeWindowId = "w1",
        windows = listOf(generated, named),
    )

    @Test
    fun `shell tab with directory splits prefix and path while preserving text`() {
        val state = PocketState(
            programs = mapOf("b1" to "zsh"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, generated, state) { "Tab $it" }
        assertEquals("zsh /home/dev", title.text)
        assertTrue(title.fromDirectory)
        assertEquals("zsh", title.prefix)
        assertEquals("/home/dev", title.path)
    }

    @Test
    fun `directory tab without program or with blank program keeps path unsplit`() {
        val state = PocketState(
            programs = mapOf("b1" to "   "),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, generated, state) { "Tab $it" }
        assertEquals("/home/dev", title.text)
        assertTrue(title.fromDirectory)
        assertNull(title.prefix)
        assertNull(title.path)
    }

    @Test
    fun `named tab does not populate directory prefix or path`() {
        val state = PocketState(
            programs = mapOf("b1" to "zsh"),
            directories = mapOf("b1" to WorkingDirectory("/home/dev")),
        )
        val title = resolveTabTitle(view, named, state) { "Tab $it" }
        assertEquals("nats", title.text)
        assertFalse(title.fromDirectory)
        assertNull(title.prefix)
        assertNull(title.path)
    }
}
