package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TailnetPathTest {
    @Test
    fun aNameIsKnownOnlyOnceTheNetmapListsIt() {
        assertEquals(null, peerFor("my-mac.tail1234.ts.net", emptyMap()))
        val peers = mapOf("my-mac.tail1234.ts.net" to "100.64.0.2", "my-mac" to "100.64.0.2")
        assertEquals("100.64.0.2", peerFor("My-Mac.tail1234.ts.net.", peers))
        assertEquals("100.64.0.2", peerFor("my-mac", peers))
        // An address needs no netmap; bracketed IPv6 literals and user@ prefixes are unwrapped.
        assertEquals("100.64.0.9", peerFor("100.64.0.9", emptyMap()))
        assertEquals("fd7a:115c:a1e0::1", peerFor("[fd7a:115c:a1e0::1]", emptyMap()))
        assertEquals("100.64.0.2", peerFor("alice@my-mac.tail1234.ts.net", peers))
        assertEquals("100.64.0.2", peerFor("alice@my-mac", peers))
        assertEquals("100.64.0.9", peerFor("alice@100.64.0.9", emptyMap()))
        assertEquals("fd7a:115c:a1e0::1", peerFor("alice@[fd7a:115c:a1e0::1]", emptyMap()))
        assertEquals(null, peerFor("alice@", peers))
        assertEquals(null, peerFor("", peers))
    }

    @Test
    fun peerForPrioritizesIpLiteralsAndEnforcesDomainBoundariesAndValidIpv6() {
        val peers = mapOf("100" to "100.64.0.99", "dev" to "100.64.0.5")
        // A numeric peer name must never hijack a literal IPv4 address.
        assertEquals("100.64.0.5", peerFor("100.64.0.5", peers))
        assertEquals("100.64.0.5", peerFor("alice@100.64.0.5", peers))
        // An unrelated FQDN sharing a first label must not alias a tailnet peer.
        assertEquals(null, peerFor("dev.corp.internal", peers))
        assertEquals(null, peerFor("dev.other.example", peers))
        assertEquals("100.64.0.5", peerFor("dev.tail1234.ts.net", peers))
        assertEquals("100.64.0.5", peerFor("dev", peers))
        // Malformed colon strings are not IPv6 literals.
        assertEquals(null, peerFor(":::", peers))
        assertEquals(null, peerFor("a:b", peers))
        assertEquals(null, peerFor("1::2::3", peers))
        assertEquals(null, peerFor("1:2:3:4:5:6:7:8:9", peers))
        assertEquals(null, peerFor("1:2:3:4:5:6:7:8::", peers))
        assertEquals(null, peerFor("::1:", peers))
        assertEquals(null, peerFor(":1", peers))
        assertEquals(null, peerFor("1.2.3.4::", peers))
        assertEquals(null, peerFor("1:2.3.4.5::", peers))
        assertEquals(null, peerFor("1.2.3.", peers))
        assertEquals(null, peerFor("1..2.3", peers))
        assertEquals(null, peerFor("256.0.0.1", peers))
        // Valid IPv6 edge forms including ::, trailing ::, uppercase hex, full 8 groups, and IPv4 tail.
        assertEquals("::", peerFor("::", peers))
        assertEquals("1::", peerFor("1::", peers))
        assertEquals("::1", peerFor("[::1]", peers))
        assertEquals("2001:db8::1", peerFor("2001:DB8::1", peers))
        assertEquals("1:2:3:4:5:6:7:8", peerFor("1:2:3:4:5:6:7:8", peers))
        assertEquals("1:2:3:4:5:6:1.2.3.4", peerFor("1:2:3:4:5:6:1.2.3.4", peers))
        assertEquals("::ffff:100.64.0.1", peerFor("::ffff:100.64.0.1", peers))
    }

    @Test
    fun anEndpointMeansADirectPath() {
        assertEquals(
            TailnetPath.Direct("192.168.31.66:61511", 4.2),
            TailnetPath.from(4.2, "192.168.31.66:61511", "", 2, "sfo", ""),
        )
    }

    @Test
    fun aPeerRelayIsNamedWhenThereIsNoDirectPath() {
        assertEquals(
            TailnetPath.PeerRelay("100.64.0.9:7777", 38.0),
            TailnetPath.from(38.0, "", "100.64.0.9:7777", 2, "sfo", null),
        )
    }

    @Test
    fun otherwiseTheTrafficGoesThroughDerp() {
        assertEquals(
            TailnetPath.Derp(2, "sfo", 312.0),
            TailnetPath.from(312.0, null, null, 2, "sfo", null),
        )
    }

    @Test
    fun anErrorWinsOverEverythingElse() {
        assertEquals(
            TailnetPath.Unreachable("timeout"),
            TailnetPath.from(0.0, "1.2.3.4:5", null, 2, "sfo", "timeout"),
        )
    }

    @Test
    fun tailnetRouteFollowsModeAndJoinState() {
        // Non-tailnet hosts always dial directly over the phone's network.
        assertEquals(
            TailnetRoute.Direct,
            tailnetRoute(hostOnTailnet = false, TailscaleMode.BuiltIn, builtInJoined = false),
        )
        assertEquals(
            TailnetRoute.Direct,
            tailnetRoute(hostOnTailnet = false, TailscaleMode.BuiltIn, builtInJoined = true),
        )
        assertEquals(
            TailnetRoute.Direct,
            tailnetRoute(hostOnTailnet = false, TailscaleMode.External, builtInJoined = false),
        )

        // External Tailscale dials tailnet hosts directly through the phone's network even when built-in is off.
        assertEquals(
            TailnetRoute.Direct,
            tailnetRoute(hostOnTailnet = true, TailscaleMode.External, builtInJoined = false),
        )
        assertEquals(
            TailnetRoute.Direct,
            tailnetRoute(hostOnTailnet = true, TailscaleMode.External, builtInJoined = true),
        )

        // Built-in mode requires joining the built-in node before dialing a tailnet host.
        assertEquals(
            TailnetRoute.NeedsBuiltInJoin,
            tailnetRoute(hostOnTailnet = true, TailscaleMode.BuiltIn, builtInJoined = false),
        )
        assertEquals(
            TailnetRoute.BuiltIn,
            tailnetRoute(hostOnTailnet = true, TailscaleMode.BuiltIn, builtInJoined = true),
        )
    }
}
