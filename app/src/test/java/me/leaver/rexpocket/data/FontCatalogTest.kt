package me.leaver.rexpocket.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class FontCatalogTest {
    @Test fun catalogHasUniqueIdsCachesAndStyles() {
        val fonts = FontCatalog.fonts
        assertEquals(fonts.size, fonts.map { it.id }.toSet().size)
        assertEquals(fonts.size, fonts.map { it.cacheKey }.toSet().size)
        assertEquals(5, fonts.count { it.nerd })
        assertNull(FontCatalog.find(SYSTEM_FONT))
        assertNull(FontCatalog.find("unknown"))
        val roboto = FontCatalog.find("roboto-mono-nerd")
        assertNotNull(roboto)
        assertTrue(roboto!!.nerd)
        assertTrue(roboto.bundled)
        assertEquals(0, roboto.downloadMb)
        assertEquals(1, roboto.assets.size)
        assertEquals("roboto-mono-nerd-v3.4.0", roboto.cacheKey)
        for (font in fonts) {
            assertEquals(400, font.assets.first().weight)
            assertFalse(font.assets.first().italic)
            assertEquals(font.assets.size, font.assets.map { it.weight to it.italic }.toSet().size)
            assertEquals(font.assets.size, font.assets.map { it.name }.toSet().size)
            assertTrue(font.assets.all { it.sha256.matches(Regex("[0-9a-f]{64}")) })
            assertTrue(font.source.startsWith("https://raw.githubusercontent.com/"))
        }
    }

    @Test fun existingJetBrainsCacheRemainsCompatible() {
        assertEquals("jetbrains-mono-v1", FontCatalog.find("jetbrains-mono")!!.cacheKey)
    }

    @Test fun cjkFallbackTargetsChineseWithoutHijackingSymbolsOrEmoji() {
        // Simplified, Traditional, Extension A/B, CJK punctuation, Fullwidth punctuation
        for (sample in listOf("中", "繁", "㐀", "𠀀", "。", "、", "《", "》", "「", "」", "，", "：", "！", "￥")) {
            val cp = sample.codePointAt(0)
            assertTrue("expected CJK fallback for $sample (U+${cp.toString(16)})", isCjkFallbackCodePoint(cp))
            assertTrue(containsCjkFallback(sample))
        }
        // ASCII, Latin, Box Drawing, Dingbats, Misc Symbols, Nerd Font PUA, Emoji
        for (sample in listOf("A", "0", "é", "—", "…", "─", "┌", "✓", "★", "⚡", "❯", "\uE0B0", "\uF07B", "😀")) {
            val cp = sample.codePointAt(0)
            assertFalse("unexpected CJK fallback for $sample (U+${cp.toString(16)})", isCjkFallbackCodePoint(cp))
            assertFalse(containsCjkFallback(sample))
        }
        assertTrue(containsCjkFallback("abc中文123"))
        assertFalse(containsCjkFallback("git status ✓"))
    }

    @Test fun fontSizeClampsToWholeSpStepsAndFormatsCleanly() {
        assertEquals(DEFAULT_FONT_SIZE_SP, clampFontSizeSp(13f), 0.001f)
        assertEquals(MIN_FONT_SIZE_SP, clampFontSizeSp(4f), 0.001f)
        assertEquals(MAX_FONT_SIZE_SP, clampFontSizeSp(40f), 0.001f)
        assertEquals(13f, clampFontSizeSp(13.4f), 0.001f)
        assertEquals(14f, clampFontSizeSp(13.6f), 0.001f)
        assertEquals("13 sp", formatFontSizeSp(13f))
        assertEquals("14 sp", formatFontSizeSp(13.6f))
    }

    @Test fun quickCommandDefaultLabelSkipsLeadingBlankLines() {
        assertEquals("git status", QuickCommand.defaultLabel("git status"))
        assertEquals("git status", QuickCommand.defaultLabel("\n  \n  git status  \ngit diff"))
    }

    @Test fun bundledFontsAndLicensesExistAndMatchChecksums() {
        val assetsRoot = File("src/main/assets")
        val cjkFont = File(assetsRoot, BUNDLED_CJK_FONT_ASSET)
        val cjkLicense = File(assetsRoot, "licenses/LxgwWenKai-OFL.txt")
        assertTrue("missing bundled CJK font at ${cjkFont.absolutePath}", cjkFont.isFile)
        assertEquals(
            "fcdac2729fab750009af0046b23c5bb6f3a351658adb76ef6f28fdf57037d1c2",
            sha256(cjkFont),
        )
        assertTrue("missing LXGW WenKai license at ${cjkLicense.absolutePath}", cjkLicense.isFile && cjkLicense.length() > 0L)
        for (font in FontCatalog.fonts.filter { it.bundled }) {
            val dir = File(assetsRoot, checkNotNull(font.bundledAssetDir))
            for (asset in font.assets) {
                val file = File(dir, asset.name)
                assertTrue("missing bundled font asset ${file.absolutePath}", file.isFile)
                assertEquals("checksum mismatch for ${asset.name}", asset.sha256, sha256(file))
            }
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }
}
