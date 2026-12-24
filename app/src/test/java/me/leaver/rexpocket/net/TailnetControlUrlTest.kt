package me.leaver.rexpocket.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TailnetControlUrlTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun normalizesHttpsOrigins() {
        assertEquals("", normalizeControlUrl("  "))
        assertEquals("https://headscale.example.com", normalizeControlUrl(" https://Headscale.Example.com/ "))
        assertEquals("https://headscale.example.com", normalizeControlUrl("https://headscale.example.com:443"))
        assertEquals("https://headscale.example.com:8443", normalizeControlUrl("https://headscale.example.com:8443/"))
        assertEquals("https://[2001:db8::1]:8443", normalizeControlUrl("https://[2001:db8::1]:8443"))
    }

    @Test
    fun rejectsInvalidOrNonHttpsOrigins() {
        listOf(
            "http://headscale.example.com",
            "headscale.example.com",
            "https://headscale.example.com/path",
            "https://headscale.example.com?x=1",
            "https://headscale.example.com#frag",
            "https://user@headscale.example.com",
            "https://headscale.example.com:",
            "https://headscale.example.com:0",
            "https://headscale.example.com:65536",
            "https://",
        ).forEach { assertNull(it, normalizeControlUrl(it)) }
    }

    @Test
    fun separatesCustomControlServerStatesUnderTailscaleDir() {
        val filesDir = File("/tmp/rexpocket-files")
        val defaultDirectory = tailnetStateDirectory(filesDir, "")
        val first = tailnetStateDirectory(filesDir, "https://a.example.com")
        val second = tailnetStateDirectory(filesDir, "https://b.example.com")

        assertEquals(File(filesDir, "tailscale"), defaultDirectory)
        assertNotEquals(defaultDirectory, first)
        assertNotEquals(first, second)
        assertTrue(first.toPath().startsWith(defaultDirectory.toPath()))
        assertTrue(second.toPath().startsWith(defaultDirectory.toPath()))
    }

    @Test
    fun opensOnlyHttpsLoginLinks() {
        assertTrue(isHttpsLink("https://headscale.example.com/register/abc"))
        listOf(
            "http://headscale.example.com/register/abc",
            "intent://x#Intent;end",
            "javascript:alert(1)",
            "https:///x",
            "",
            "not a link",
        ).forEach { assertFalse(it, isHttpsLink(it)) }
    }

    @Test
    fun keepsOnlyTheActiveServersState() {
        val filesDir = temp.newFolder()
        val first = tailnetStateDirectory(filesDir, "https://a.example.com").apply { mkdirs() }
        val second = tailnetStateDirectory(filesDir, "https://b.example.com").apply { mkdirs() }
        File(first, "tailscaled.state").writeText("a")
        val login = File(tailnetStateDirectory(filesDir, ""), "tailscaled.state").apply {
            parentFile?.mkdirs()
            writeText("t")
        }

        assertEquals(emptyList<File>(), pruneTailnetStates(filesDir, keep = second))

        assertFalse(first.exists())
        assertTrue(second.exists())
        assertTrue("the default login is not under control/", login.exists())
        assertEquals(emptyList<File>(), pruneTailnetStates(filesDir, keep = tailnetStateDirectory(filesDir, "")))
        assertFalse(second.exists())
        assertTrue(login.exists())
    }
}
