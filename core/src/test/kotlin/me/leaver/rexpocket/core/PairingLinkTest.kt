package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingLinkTest {
    private val sampleUri =
        "rex://pair?a=rxAQEg4E09oEuWEvxt_7zdgXP_yfUkMAMkxplVOr4NRJF49hsCIPa0sCgAqnfYX4pO_yASf65h8agfdq50kj8s1TTe6iUMAyA_tQ4Im7Aj5AkiDsZK-9EW43lb4ezrU4gQPV7sfcjwcAQEA-sD_A&n=MacBook%20Pro&t=9fFtBbKLCKWPAukLXovIOw"

    @Test
    fun parsesRealRexPairingLink() {
        val link = PairingLinkParser.parse(sampleUri)
        assertNotNull(link)
        link!!
        assertEquals("MacBook Pro", link.name)
        assertEquals("9fFtBbKLCKWPAukLXovIOw", link.token)
        assertEquals(
            "e04d3da04b9612fc6dffbcdd8173ffc9f524300324c699553abe0d449178f61b",
            link.address.serverKeyHex,
        )
        assertEquals(listOf(1003, 1020), link.address.relayIds)
        assertEquals(
            "nodekey:e04d3da04b9612fc6dffbcdd8173ffc9f524300324c699553abe0d449178f61b",
            link.address.serverId,
        )
    }

    @Test
    fun toStringRedactsSecrets() {
        val link = PairingLinkParser.parse(sampleUri)!!
        val rendered = link.toString()
        assertFalse(rendered.contains(link.token))
        assertFalse(rendered.contains(link.address.raw))
        assertTrue(rendered.contains("[REDACTED]"))
    }

    @Test
    fun rejectsMalformedLinks() {
        assertNull(PairingLinkParser.parse("https://example.com"))
        assertNull(PairingLinkParser.parse("rex://session?id=1"))
        assertNull(PairingLinkParser.parse("rex://pair?n=Mac&t=9fFtBbKLCKWPAukLXovIOw"))
        assertNull(PairingLinkParser.parse("rex://pair?a=rxAQEg&n=Mac&t=9fFtBbKLCKWPAukLXovIOw"))
        assertNull(PairingLinkParser.parse("rex://pair?a=tcInvalid&n=Mac&t=9fFtBbKLCKWPAukLXovIOw"))
        // Missing token
        assertNull(
            PairingLinkParser.parse(
                "rex://pair?a=rxAQEg4E09oEuWEvxt_7zdgXP_yfUkMAMkxplVOr4NRJF49hsCIPa0sCgAqnfYX4pO_yASf65h8agfdq50kj8s1TTe6iUMAyA_tQ4Im7Aj5AkiDsZK-9EW43lb4ezrU4gQPV7sfcjwcAQEA-sD_A&n=Mac",
            ),
        )
    }

    @Test
    fun allowsMissingNameAndStripsControlChars() {
        val noName =
            "rex://pair?a=rxAQEg4E09oEuWEvxt_7zdgXP_yfUkMAMkxplVOr4NRJF49hsCIPa0sCgAqnfYX4pO_yASf65h8agfdq50kj8s1TTe6iUMAyA_tQ4Im7Aj5AkiDsZK-9EW43lb4ezrU4gQPV7sfcjwcAQEA-sD_A&t=9fFtBbKLCKWPAukLXovIOw"
        val parsed = PairingLinkParser.parse(noName)
        assertNotNull(parsed)
        assertEquals("", parsed!!.name)

        val ctrlName = "$noName&n=Mac%00%0ABook"
        assertEquals("MacBook", PairingLinkParser.parse(ctrlName)!!.name)
    }
}
