package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.data.SavedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostDialogTest {

    @Test
    fun formatHostAddressRoundTripsBareIpv6WithoutCorruptingPort() {
        val bareTailnet = SavedHost(
            id = "h1",
            label = "box",
            host = "fd7a:115c:a1e0::1",
            port = 443,
            plaintext = false,
            viaTailscale = true,
        )
        val formatted = formatHostAddress(bareTailnet)
        assertEquals("wss://[fd7a:115c:a1e0::1]:443", formatted)
        val reparsed = HostAddressParser.parse(formatted)
        assertNotNull(reparsed)
        assertEquals("[fd7a:115c:a1e0::1]", reparsed!!.host)
        assertEquals(443, reparsed.port)
        assertFalse(reparsed.plaintext)
        assertTrue(reparsed.viaTailscale)
        assertTrue(sameHostLiteral(bareTailnet.host, reparsed.host))
    }

    @Test
    fun formatHostAddressRoundTripsBareIpv6SshAndCustomPort() {
        val sshHost = SavedHost(
            id = "h2",
            label = "ssh-box",
            host = "fd7a:115c:a1e0::1",
            port = 2222,
            plaintext = true,
            viaTailscale = true,
            sshUser = "alice",
            sshHostKey = "SHA256:abc",
        )
        val formatted = formatHostAddress(sshHost)
        assertEquals("ssh://[fd7a:115c:a1e0::1]:2222", formatted)
        val reparsed = HostAddressParser.parse(formatted)
        assertNotNull(reparsed)
        assertEquals("[fd7a:115c:a1e0::1]", reparsed!!.host)
        assertEquals(2222, reparsed.port)
        assertTrue(reparsed.viaSsh)
        assertTrue(reparsed.viaTailscale)
        assertTrue(sameHostLiteral(sshHost.host, reparsed.host))
    }

    @Test
    fun formatHostAddressKeepsExistingBracketsAndHostnameUnchanged() {
        val bracketed = SavedHost(id = "h3", label = "v6", host = "[::1]", port = 7297, plaintext = true, viaTailscale = false)
        assertEquals("ws://[::1]:7297", formatHostAddress(bracketed))

        val named = SavedHost(id = "h4", label = "mac", host = "studio.local", port = 7297, plaintext = true, viaTailscale = false)
        assertEquals("ws://studio.local:7297", formatHostAddress(named))
        assertTrue(sameHostLiteral("::1", "[::1]"))
        assertFalse(sameHostLiteral("::1", "::2"))
    }
}
