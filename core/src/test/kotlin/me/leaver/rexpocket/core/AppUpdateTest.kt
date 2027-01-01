package me.leaver.rexpocket.core

import me.leaver.rexpocket.core.UpdateChannel.Preview
import me.leaver.rexpocket.core.UpdateChannel.Stable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {

    private fun feed(vararg releases: String): String = releases.joinToString(",", "[", "]")

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        asset: String? = "RexPocket-$tag.apk",
    ): String {
        val assets = asset?.let {
            """[{"name":"$it","browser_download_url":"https://example.test/$it","size":42,"digest":"sha256:abc"}]"""
        } ?: "[]"
        return """{"tag_name":"$tag","prerelease":$prerelease,"draft":$draft,"assets":$assets}"""
    }

    @Test
    fun `versions compare as numbers, not as text`() {
        assertTrue(AppVersion.parse("0.0.16")!! < AppVersion.parse("0.1.0")!!)
        assertTrue(AppVersion.parse("0.9.0")!! < AppVersion.parse("0.10.0")!!)
        assertEquals(0, AppVersion.parse("v0.1.0")!!.compareTo(AppVersion.parse("0.1.0")!!))
        assertEquals(0, AppVersion.parse("0.1")!!.compareTo(AppVersion.parse("0.1.0")!!))
    }

    @Test
    fun `a pre-release comes before the release it leads to`() {
        assertTrue(AppVersion.parse("0.1.0-alpha1")!! < AppVersion.parse("0.1.0")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha1")!! < AppVersion.parse("0.1.0-alpha2")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha2")!! < AppVersion.parse("0.1.0-alpha10")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha10")!! < AppVersion.parse("0.1.0-beta1")!!)
        assertTrue(AppVersion.parse("0.1.0-rc1")!! < AppVersion.parse("0.1.0")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha")!! < AppVersion.parse("0.1.0-alpha0")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha0")!! < AppVersion.parse("0.1.0-alpha1")!!)
        assertTrue(AppVersion.parse("0.1.0-alpha")!! < AppVersion.parse("0.1.0-alpha.1")!!)
    }

    @Test
    fun `something that is not a version is not parsed`() {
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("latest"))
        assertNull(AppVersion.parse("0.x.1"))
        assertNull(AppVersion.parse("1.0.0-"))
        assertNull(AppVersion.parse("1.0.0--"))
    }

    @Test
    fun `the feed drops drafts and tags that are not versions`() {
        val releases = AppRelease.parseFeed(
            feed(
                release("v1.0.0", draft = true),
                release("nightly"),
                release("v1.1.0", asset = null),
                release("v1.2.0"),
            ),
        )
        assertEquals(listOf("v1.1.0", "v1.2.0"), releases.map { it.tag })
        assertNull(releases.first().apk)
        assertEquals("https://example.test/RexPocket-v1.2.0.apk", releases.last().apk?.url)
        assertEquals("sha256:abc", releases.last().apk?.sha256)
    }

    @Test
    fun `a release without an APK is never offered`() {
        val releases = AppRelease.parseFeed(feed(release("v1.1.0", asset = null), release("v1.0.0")))
        assertEquals("v1.0.0", releases.newestFor(AppVersion.parse("0.9.0")!!, Stable)?.tag)
    }

    @Test
    fun `the running build is never offered itself`() {
        val releases = AppRelease.parseFeed(feed(release("v0.0.16"), release("v0.1.0-alpha1", prerelease = true)))
        assertNull(releases.newestFor(AppVersion.parse("0.0.16")!!, Stable))
        assertNull(releases.newestFor(AppVersion.parse("0.1.0-alpha1")!!, Preview))
        // An alpha does take the stable version that follows it.
        assertEquals("v0.0.16", releases.newestFor(AppVersion.parse("0.0.9")!!, Stable)?.tag)
    }

    @Test
    fun `the stable channel never gets offered a pre-release, whatever the build is`() {
        val releases = AppRelease.parseFeed(feed(release("v0.1.0-alpha1", prerelease = true)))
        assertNull(releases.newestFor(AppVersion.parse("0.0.16")!!, Stable))
        // Not even an alpha that would rather keep following the alphas.
        assertNull(releases.newestFor(AppVersion.parse("0.0.9-alpha3")!!, Stable))
        assertEquals("v0.1.0-alpha1", releases.newestFor(AppVersion.parse("0.0.9-alpha3")!!, Preview)?.tag)
    }

    @Test
    fun `the preview channel takes the newest build, pre-release or not`() {
        val releases = AppRelease.parseFeed(
            feed(
                release("v0.2.0"),
                release("v0.3.0-alpha1", prerelease = true),
                release("v0.2.1"),
            ),
        )
        val running = AppVersion.parse("0.1.0")!!
        assertEquals("v0.2.1", releases.newestFor(running, Stable)?.tag)
        assertEquals("v0.3.0-alpha1", releases.newestFor(running, Preview)?.tag)
    }

    @Test
    fun `turning back to stable never offers an older build`() {
        val releases = AppRelease.parseFeed(feed(release("v0.1.9"), release("v0.2.0-beta1", prerelease = true)))
        assertNull(releases.newestFor(AppVersion.parse("0.2.0-alpha2")!!, Stable))
    }

    @Test
    fun `an install that never chose a channel follows the build it came from`() {
        assertEquals(UpdateChannel.Stable, defaultChannel(AppVersion.parse("0.1.0")!!))
        assertEquals(UpdateChannel.Preview, defaultChannel(AppVersion.parse("0.1.0-alpha2")!!))
        assertEquals(UpdateChannel.Preview, defaultChannel(AppVersion.parse("0.1.0-rc1")!!))
        assertEquals(UpdateChannel.Stable, defaultChannel(null))
    }

    @Test
    fun `the newest of several newer releases is the one offered`() {
        val releases = AppRelease.parseFeed(
            feed(
                release("v0.0.15"),
                release("v0.0.17"),
                release("v0.0.16"),
            ),
        )
        assertEquals("v0.0.17", releases.newestFor(AppVersion.parse("0.0.14")!!, Stable)?.tag)
    }

    @Test
    fun `equal versions share hashCode and reject negative or overflowing components`() {
        val v1 = AppVersion.parse("1.0")!!
        val v2 = AppVersion.parse("1.0.0")!!
        assertEquals(v1, v2)
        assertEquals(v1.hashCode(), v2.hashCode())

        val p1 = AppVersion.parse("1.0.0-alpha01")!!
        val p2 = AppVersion.parse("1.0.0-alpha1")!!
        assertEquals(p1, p2)
        assertEquals(p1.hashCode(), p2.hashCode())

        val huge = AppVersion.parse("1.0.0-alpha99999999999999999999")!!
        assertTrue(huge > p2)
        assertNull(AppVersion.parse("1.-2.0"))
    }

    @Test
    fun `the feed ignores json null fields instead of treating them as text`() {
        val releases = AppRelease.parseFeed(
            feed(
                """{"tag_name":null,"prerelease":false,"draft":false,"assets":[]}""",
                """{"tag_name":"v1.0.0","prerelease":false,"draft":false,"assets":[{"name":null,"browser_download_url":null,"size":1,"digest":null}]}""",
                """{"tag_name":"v1.1.0","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"https://example.test/app.apk","size":10,"digest":null}]}""",
            ),
        )
        assertEquals(listOf("v1.0.0", "v1.1.0"), releases.map { it.tag })
        assertNull(releases[0].apk)
        assertEquals("https://example.test/app.apk", releases[1].apk?.url)
        assertNull(releases[1].apk?.sha256)
    }

    @Test
    fun `stable channel skips prerelease version tags even when prerelease flag is false`() {
        val releases = AppRelease.parseFeed(
            feed(
                """{"tag_name":"v1.1.0-alpha.1","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"https://example.test/a.apk","size":10}]}""",
            ),
        )
        val current = AppVersion.parse("1.0.0")!!
        assertNull(releases.newestFor(current, UpdateChannel.Stable))
        assertEquals("v1.1.0-alpha.1", releases.newestFor(current, UpdateChannel.Preview)?.tag)
    }

    @Test
    fun `the feed rejects non-https and malformed apk download urls`() {
        val releases = AppRelease.parseFeed(
            feed(
                """{"tag_name":"v1.2.0","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"http://example.test/a.apk","size":10}]}""",
                """{"tag_name":"v1.2.1","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"https://","size":10}]}""",
                """{"tag_name":"v1.2.2","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"https://bad host/a.apk","size":10}]}""",
                """{"tag_name":"v1.2.3","prerelease":false,"draft":false,"assets":[{"name":"RexPocket.apk","browser_download_url":"https://example.test:99999/a.apk","size":10}]}""",
            ),
        )
        assertEquals(4, releases.size)
        assertTrue(releases.all { it.apk == null })
    }
}
