package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.SavedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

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
        val bracketed =
            SavedHost(id = "h3", label = "v6", host = "[::1]", port = 7297, plaintext = true, viaTailscale = false)
        assertEquals("ws://[::1]:7297", formatHostAddress(bracketed))

        val named =
            SavedHost(
                id = "h4",
                label = "mac",
                host = "studio.local",
                port = 7297,
                plaintext = true,
                viaTailscale = false,
            )
        assertEquals("ws://studio.local:7297", formatHostAddress(named))
        assertTrue(sameHostLiteral("::1", "[::1]"))
        assertFalse(sameHostLiteral("::1", "::2"))
    }

    @Test
    fun asSavedHostStoresSshFieldsOnlyForSshAddresses() {
        val sshParsed = HostAddressParser.parse("ssh://alice@box.local")!!
        val sshSaved = asSavedHost(
            initial = null,
            label = "Box",
            parsed = sshParsed,
            sshUser = "alice",
            sshHostKey = "SHA256:abc",
        )
        assertEquals("alice", sshSaved.sshUser)
        assertEquals("SHA256:abc", sshSaved.sshHostKey)

        val wsParsed = HostAddressParser.parse("ws://box.local:7297")!!
        val wsSaved = asSavedHost(
            initial = sshSaved,
            label = "Box",
            parsed = wsParsed,
            sshUser = "alice",
            sshHostKey = "SHA256:abc",
        )
        assertEquals("", wsSaved.sshUser)
        assertEquals("", wsSaved.sshHostKey)
    }

    @Test
    fun shortFingerprintTruncatesLongFingerprintsOnly() {
        assertEquals("SHA256:short", shortFingerprint("SHA256:short"))
        assertEquals(
            "SHA256:+DiY3wvvV6Tu…",
            shortFingerprint("SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU"),
        )
    }

    @Test
    fun readBoundedSshKeyRejectsBlankAndOversizedStreams() {
        val sample = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----\n"
        assertEquals(sample, readBoundedSshKey(ByteArrayInputStream(sample.toByteArray()), maxBytes = 1024))
        assertNull(readBoundedSshKey(ByteArrayInputStream("   \n\t ".toByteArray()), maxBytes = 1024))
        assertNull(readBoundedSshKey(ByteArrayInputStream(ByteArray(129) { 'A'.code.toByte() }), maxBytes = 128))
        assertNotNull(readBoundedSshKey(ByteArrayInputStream(ByteArray(128) { 'A'.code.toByte() }), maxBytes = 128))
    }

    @Test
    fun hostIconFromNameResolvesKnownIconsAndDefaultsToDesktop() {
        for (icon in HostIcon.entries) {
            assertEquals(icon, HostIcon.fromName(icon.name))
            assertEquals(icon, HostIcon.fromName(icon.name.lowercase()))
        }
        assertEquals(HostIcon.Desktop, HostIcon.fromName(""))
        assertEquals(HostIcon.Desktop, HostIcon.fromName(null))
        assertEquals(HostIcon.Desktop, HostIcon.fromName("unknown"))

        val parsed = HostAddressParser.parse("studio.local:7297")!!
        val created = asSavedHost(
            initial = null,
            label = "Studio",
            parsed = parsed,
            icon = HostIcon.MacStudio,
        )
        assertEquals(HostIcon.MacStudio, created.icon)

        val edited = asSavedHost(
            initial = created,
            label = "Studio Pro",
            parsed = parsed,
            icon = HostIcon.MacMini,
        )
        assertEquals(created.id, edited.id)
        assertEquals("Studio Pro", edited.label)
        assertEquals(HostIcon.MacMini, edited.icon)
    }
}
