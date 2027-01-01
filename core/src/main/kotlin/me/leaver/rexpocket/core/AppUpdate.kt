package me.leaver.rexpocket.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * A version as the app writes them in its tags: `0.0.16`, `0.1.0-alpha1`. Numeric parts compare as
 * numbers; a build without a pre-release part is newer than one with it, so `0.1.0` beats
 * `0.1.0-rc1`, and the pre-release parts compare name first (`alpha` < `beta`), then number
 * (`alpha1` < `alpha2` < `alpha10`).
 */
class AppVersion private constructor(private val numbers: IntArray, private val preRelease: List<PreReleasePart>) :
    Comparable<AppVersion> {

    private class PreReleasePart(val raw: String, val name: String, val digits: String) : Comparable<PreReleasePart> {
        override fun compareTo(other: PreReleasePart): Int {
            if (raw == other.raw) return 0
            if (name != other.name) {
                // A part that is only digits ranks below one with letters, as in SemVer.
                if (name.isEmpty() || other.name.isEmpty()) return if (name.isEmpty()) -1 else 1
                return name.compareTo(other.name)
            }
            if (digits.length != other.digits.length) return digits.length.compareTo(other.digits.length)
            return digits.compareTo(other.digits)
        }
    }

    /** A build that is still an alpha, a beta or a release candidate: it accepts pre-releases. */
    val isPreRelease: Boolean get() = preRelease.isNotEmpty()

    override fun compareTo(other: AppVersion): Int {
        val width = maxOf(numbers.size, other.numbers.size)
        for (i in 0 until width) {
            val mine = if (i < numbers.size) numbers[i] else 0
            val theirs = if (i < other.numbers.size) other.numbers[i] else 0
            if (mine != theirs) return mine.compareTo(theirs)
        }
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1
        if (other.preRelease.isEmpty()) return -1
        for (i in 0 until maxOf(preRelease.size, other.preRelease.size)) {
            // A shorter list of pre-release parts comes first: 0.1.0-alpha < 0.1.0-alpha.1.
            val mine = preRelease.getOrNull(i) ?: return -1
            val theirs = other.preRelease.getOrNull(i) ?: return 1
            val order = mine.compareTo(theirs)
            if (order != 0) return order
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is AppVersion && compareTo(other) == 0

    override fun hashCode(): Int {
        var result = 1
        var lastNonZero = numbers.size - 1
        while (lastNonZero >= 0 && numbers[lastNonZero] == 0) lastNonZero--
        for (i in 0..lastNonZero) result = result * 31 + numbers[i]
        result = result * 31 + preRelease.size
        for (part in preRelease) {
            result = result * 31 + part.name.hashCode()
            result = result * 31 + part.digits.hashCode()
        }
        return result
    }

    override fun toString(): String = buildString {
        for (i in numbers.indices) {
            if (i > 0) append('.')
            append(numbers[i])
        }
        if (preRelease.isNotEmpty()) {
            append('-')
            for (i in preRelease.indices) {
                if (i > 0) append('.')
                append(preRelease[i].raw)
            }
        }
    }

    companion object {
        /** Parses a tag or a version name; null when it is not one, so nothing is offered for it. */
        fun parse(text: String): AppVersion? {
            val raw = text.trim()
            val trimmed = if (raw.startsWith('v', ignoreCase = true)) raw.substring(1) else raw
            if (trimmed.isEmpty()) return null
            val dash = trimmed.indexOf('-')
            val core = if (dash < 0) trimmed else trimmed.substring(0, dash)
            val coreParts = core.split('.')
            val numbers = IntArray(coreParts.size)
            for (i in coreParts.indices) {
                val n = coreParts[i].toIntOrNull() ?: return null
                if (n < 0) return null
                numbers[i] = n
            }
            val preRelease = if (dash < 0) {
                emptyList()
            } else {
                val tail = trimmed.substring(dash + 1)
                val parts = buildList {
                    for (part in tail.split('.', '-')) {
                        if (part.isNotEmpty()) add(parsePart(part))
                    }
                }
                if (parts.isEmpty()) return null
                parts
            }
            return AppVersion(numbers, preRelease)
        }

        private fun parsePart(part: String): PreReleasePart {
            val digitsFrom = part.indexOfLast { !it.isDigit() } + 1
            val rawDigits = part.substring(digitsFrom)
            val normalized = if (rawDigits.isEmpty()) "" else rawDigits.trimStart('0').ifEmpty { "0" }
            return PreReleasePart(part, part.substring(0, digitsFrom), normalized)
        }
    }
}

/** The one APK a release carries, as the feed describes it. */
data class UpdateApk(
    val name: String,
    /** Where to download it: GitHub's own redirect, so the app needs no token. */
    val url: String,
    val size: Long,
    /** `sha256:` + hex, when the feed has one; checked after the download. */
    val sha256: String?,
)

/** A published build of the app. */
data class AppRelease(val tag: String, val version: AppVersion, val preRelease: Boolean, val apk: UpdateApk?) {
    companion object {
        /**
         * Reads the GitHub releases feed. A draft is not published, and a release without an APK
         * cannot be installed, so neither is offered; a version the app cannot parse is skipped
         * rather than guessed at.
         */
        fun parseFeed(json: String): List<AppRelease> = buildList {
            JSONArray(json).forEachObject { release ->
                if (release.optBoolean("draft")) return@forEachObject
                val tag = release.optNullableString("tag_name") ?: return@forEachObject
                val version = AppVersion.parse(tag) ?: return@forEachObject
                add(
                    AppRelease(
                        tag = tag,
                        version = version,
                        preRelease = release.optBoolean("prerelease"),
                        apk = apkOf(release),
                    ),
                )
            }
        }

        private fun apkOf(release: JSONObject): UpdateApk? {
            release.optJSONArray("assets").forEachObject { asset ->
                val name = asset.optNullableString("name") ?: return@forEachObject
                if (!name.endsWith(".apk")) return@forEachObject
                val url = asset.optNullableString("browser_download_url") ?: return@forEachObject
                if (!isValidHttpsUrl(url)) return@forEachObject
                return UpdateApk(
                    name = name,
                    url = url,
                    size = asset.optLong("size"),
                    sha256 = asset.optNullableString("digest")?.takeIf { it.startsWith("sha256:") },
                )
            }
            return null
        }

        private fun isValidHttpsUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                (uri.port == -1 || uri.port in 1..65535)
        }
    }
}

/**
 * Which builds the app is willing to take. Stable only takes finished releases; Preview takes
 * them too, and an alpha, a beta or a release candidate as soon as it is published.
 */
enum class UpdateChannel { Stable, Preview }

/**
 * The channel a build follows until one is picked: an alpha or a beta stays on the preview channel,
 * a finished build on the stable one, so an install that never chose keeps taking what it came from.
 */
fun defaultChannel(current: AppVersion?): UpdateChannel =
    if (current?.isPreRelease == true) UpdateChannel.Preview else UpdateChannel.Stable

/**
 * The newest release worth installing on [channel]: newer than [current], carrying an APK, and
 * never a pre-release on the stable channel - an alpha is not offered over a finished version.
 * Only newer builds are offered, so turning the channel back to stable never installs an older one.
 */
fun List<AppRelease>.newestFor(current: AppVersion, channel: UpdateChannel): AppRelease? {
    var best: AppRelease? = null
    for (release in this) {
        if (release.apk == null) continue
        if (channel == UpdateChannel.Stable && (release.preRelease || release.version.isPreRelease)) continue
        if (release.version <= current) continue
        if (best == null || release.version > best.version) best = release
    }
    return best
}
