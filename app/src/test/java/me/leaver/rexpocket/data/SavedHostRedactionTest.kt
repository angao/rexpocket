package me.leaver.rexpocket.data

import me.leaver.rexpocket.net.PairingProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedHostRedactionTest {
    @Test
    fun savedSshKeyToStringRedactsSecrets() {
        val key = SavedSshKey(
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

    @Test
    fun savedPairedHostToStringRedactsPairingCredentials() {
        val host = SavedHost(
            id = "h2",
            label = "MacBook Pro",
            host = "rex.paired",
            port = 80,
            plaintext = true,
            viaPairing = true,
            pairingAddress = "rxSECRET_ADDRESS_PAYLOAD",
            pairingClientKey = "privkey:secretclientkeyhex",
        )
        val rendered = host.toString()
        assertFalse(rendered.contains("rxSECRET_ADDRESS_PAYLOAD"))
        assertFalse(rendered.contains("secretclientkeyhex"))
        assertTrue(rendered.contains("viaPairing=true"))
    }

    @Test
    fun pairingProgressAllowedToStringRedactsSecrets() {
        val allowed = PairingProgress.Allowed(
            address = "rxSECRET_ADDRESS_PAYLOAD",
            clientKey = "privkey:secretclientkeyhex",
        )
        val rendered = allowed.toString()
        assertFalse(rendered.contains("rxSECRET_ADDRESS_PAYLOAD"))
        assertFalse(rendered.contains("secretclientkeyhex"))
        assertTrue(rendered.contains("[REDACTED]"))
    }
}
