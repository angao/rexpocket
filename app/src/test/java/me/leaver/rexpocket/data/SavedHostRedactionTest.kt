package me.leaver.rexpocket.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedHostRedactionTest {
    @Test
    fun savedHostToStringRedactsSecrets() {
        val host = SavedHost(
            id = "h1",
            label = "Work",
            host = "10.0.0.1",
            port = 22,
            plaintext = false,
            sshUser = "alice",
            sshPassword = "super-secret-password",
            sshPrivateKey = "-----BEGIN OPENSSH PRIVATE KEY-----\nsecret",
            sshPassphrase = "super-secret-passphrase",
        )
        val rendered = host.toString()
        assertFalse(rendered.contains("super-secret-password"))
        assertFalse(rendered.contains("BEGIN OPENSSH PRIVATE KEY"))
        assertFalse(rendered.contains("super-secret-passphrase"))
        assertTrue(rendered.contains("[REDACTED]"))
        assertTrue(rendered.contains("10.0.0.1"))
    }

    @Test
    fun savedSshKeyToStringRedactsSecrets() {
        val key = SavedSshKey(
            id = "k1",
            label = "Primary",
            privateKey = "private-key-material",
            passphrase = "key-passphrase-value",
        )
        val rendered = key.toString()
        assertFalse(rendered.contains("private-key-material"))
        assertFalse(rendered.contains("key-passphrase-value"))
        assertTrue(rendered.contains("Primary"))
        assertTrue(rendered.contains("[REDACTED]"))
    }
}
