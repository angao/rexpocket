package me.leaver.rexpocket.net

import org.junit.Assert.assertEquals
import org.junit.Test

class TailnetHostnameTest {
    @Test
    fun sanitizesToValidTailscaleLabel() {
        assertEquals("oppo-pad-mini", sanitizeHostname("  OPPO  Pad Mini  "))
        assertEquals("angao-s-phone", sanitizeHostname("Angao’s Phone"))
        assertEquals("", sanitizeHostname("---"))
        val truncated = sanitizeHostname("a".repeat(62) + "-bbb")
        assertEquals("a".repeat(62), truncated)
    }

    @Test
    fun prefersAsciiDeviceNameOverManufacturerModel() {
        assertEquals(
            "oppo-pad-mini",
            resolveDefaultHostname("OPPO Pad Mini", "OPPO", "OPD2515"),
        )
        assertEquals(
            "angao-s-pad",
            resolveDefaultHostname("Angao’s Pad", "OPPO", "OPD2515"),
        )
    }

    @Test
    fun fallsBackToManufacturerAndModelWhenDeviceNameHasNonAsciiLetters() {
        assertEquals(
            "oppo-opd2515",
            resolveDefaultHostname("安高的平板", "OPPO", "OPD2515"),
        )
        assertEquals(
            "oppo-opd2515",
            resolveDefaultHostname("安高的平板 2", "OPPO", "OPD2515"),
        )
        assertEquals(
            "oppo-opd2515",
            resolveDefaultHostname("   ", "OPPO", "OPD2515"),
        )
    }

    @Test
    fun avoidsDuplicatingManufacturerPrefixAndFallsBackToRexpocket() {
        assertEquals(
            "google-pixel-9",
            resolveDefaultHostname(null, "Google", "Google Pixel 9"),
        )
        assertEquals(
            "google-pixel-9",
            resolveDefaultHostname(null, "Google", "Pixel 9"),
        )
        assertEquals(
            "rexpocket",
            resolveDefaultHostname(null, "", ""),
        )
    }
}
