package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.core.SshKeySummary
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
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
        val bracketed = SavedHost(id = "h3", label = "v6", host = "[::1]", port = 7297, plaintext = true, viaTailscale = false)
        assertEquals("ws://[::1]:7297", formatHostAddress(bracketed))

        val named = SavedHost(id = "h4", label = "mac", host = "studio.local", port = 7297, plaintext = true, viaTailscale = false)
        assertEquals("ws://studio.local:7297", formatHostAddress(named))
        assertTrue(sameHostLiteral("::1", "[::1]"))
        assertFalse(sameHostLiteral("::1", "::2"))
    }

    @Test
    fun asSavedHostStoresSshKeyIdOnlyForSshAddresses() {
        val sshParsed = HostAddressParser.parse("ssh://alice@box.local")!!
        val sshSaved = asSavedHost(
            initial = null,
            label = "Box",
            parsed = sshParsed,
            viaTailscale = false,
            sshUser = "alice",
            sshKeyId = "key-1",
        )
        assertEquals("key-1", sshSaved.sshKeyId)
        assertEquals("", sshSaved.sshPrivateKey)
        assertEquals("", sshSaved.sshPassword)

        val wsParsed = HostAddressParser.parse("ws://box.local:7297")!!
        val wsSaved = asSavedHost(
            initial = sshSaved,
            label = "Box",
            parsed = wsParsed,
            viaTailscale = false,
            sshUser = "alice",
            sshKeyId = "key-1",
        )
        assertEquals("", wsSaved.sshKeyId)
        assertEquals("", wsSaved.sshUser)
    }

    @Test
    fun authorizedKeysInstallCommandEscapesSingleQuotesSafely() {
        val cmd = authorizedKeysInstallCommand("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5 bob's phone\n")
        assertTrue(cmd.contains("'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5 bob'\"'\"'s phone'"))
        assertTrue(cmd.contains("~/.ssh/authorized_keys"))
        assertFalse(cmd.contains('\n'))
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
    fun resolveSshCredentialsPrefersKeyLibraryAndHandlesMissingKey() {
        val library = listOf(
            SavedSshKey(id = "k1", label = "Work", privateKey = "LIB_KEY", passphrase = "secret"),
        )
        val libraryHost = SavedHost(
            id = "h1",
            label = "Box",
            host = "box.local",
            port = 22,
            plaintext = true,
            sshUser = "alice",
            sshKeyId = "k1",
            sshPrivateKey = "STALE_INLINE",
            sshPassphrase = "stale",
        )
        val fromLibrary = resolveSshCredentials(libraryHost, library)
        assertEquals("LIB_KEY", fromLibrary.privateKey)
        assertEquals("secret", fromLibrary.passphrase)
        assertNull(fromLibrary.password)

        val missingKeyHost = libraryHost.copy(sshKeyId = "deleted")
        val fromMissing = resolveSshCredentials(missingKeyHost, library)
        assertNull(fromMissing.privateKey)
        assertNull(fromMissing.passphrase)

        val inlineHost = libraryHost.copy(sshKeyId = "", sshPrivateKey = "INLINE_KEY", sshPassphrase = "")
        val fromInline = resolveSshCredentials(inlineHost, library)
        assertEquals("INLINE_KEY", fromInline.privateKey)
        assertNull(fromInline.passphrase)

        val passwordHost = libraryHost.copy(sshKeyId = "", sshPrivateKey = "", sshPassword = "pw")
        val fromPassword = resolveSshCredentials(passwordHost, library)
        assertEquals("pw", fromPassword.password)
        assertNull(fromPassword.privateKey)

        val defaultKeyHost = libraryHost.copy(sshKeyId = "", sshPrivateKey = "", sshPassword = "")
        val fromDefault = resolveSshCredentials(defaultKeyHost, library)
        assertEquals("LIB_KEY", fromDefault.privateKey)
        assertEquals("secret", fromDefault.passphrase)
        assertNull(fromDefault.password)
    }

    @Test
    fun sshKeyMetaLabelOmitsNullFingerprintForLockedSummary() {
        val locked = SshKeySummary(
            publicKey = null,
            fingerprint = null,
            algorithm = "RSA",
            encrypted = true,
            passphraseValid = false,
        )
        assertEquals("RSA · Passphrase", sshKeyMetaLabel(locked, protectedLabel = "Passphrase"))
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
            viaTailscale = false,
            icon = HostIcon.MacStudio,
        )
        assertEquals(HostIcon.MacStudio, created.icon)

        val edited = asSavedHost(
            initial = created,
            label = "Studio Pro",
            parsed = parsed,
            viaTailscale = false,
            icon = HostIcon.MacMini,
        )
        assertEquals(created.id, edited.id)
        assertEquals("Studio Pro", edited.label)
        assertEquals(HostIcon.MacMini, edited.icon)
    }

    @Test
    fun hostEditorDraftToStringRedactsNonEmptyPassword() {
        val withPassword = HostEditorDraft(
            label = "Box",
            icon = HostIcon.Desktop,
            address = "ssh://alice@box.local",
            sshUser = "alice",
            password = "super-secret-password",
            lastAppliedAddressUser = "alice",
        )
        val rendered = withPassword.toString()
        assertFalse(rendered.contains("super-secret-password"))
        assertTrue(rendered.contains("password=[REDACTED]"))

        val withoutPassword = withPassword.copy(password = "")
        assertFalse(withoutPassword.toString().contains("[REDACTED]"))
        assertTrue(withoutPassword.toString().contains("password=,"))
    }
}
