package me.leaver.rexpocket.data

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class FontAsset(
    val name: String,
    val sha256: String,
    val folder: String = "",
    val weight: Int = 400,
    val italic: Boolean = false,
)

/** Installs a complete verified family; incomplete downloads never become the active font. */
internal class FontFiles(private val root: File, private val font: TerminalFont) {
    private val assets = font.assets
    private val staging = File(root, "${font.cacheKey}.partial")
    val directory = File(root, font.cacheKey)
    private val stampFile get() = File(directory, STAMP_NAME)

    fun available(): Boolean = assets.all { matches(File(directory, it.name), it.sha256) }

    /**
     * Fast availability check for cold start: trusts the verified stamp written after SHA-256
     * verification whenever every asset's file size and last-modified timestamp match, falling back
     * to a full SHA-256 check otherwise.
     */
    fun availableFast(): Boolean {
        if (matchesStamp()) return true
        val ok = available()
        if (ok) writeStamp(directory)
        return ok
    }

    fun remove() {
        // Clear any interrupted download before removing the verified family.
        check(staging.deleteRecursively() && directory.deleteRecursively()) { "Could not remove font files" }
    }

    suspend fun install(
        progress: (Float) -> Unit = {},
        fetch: ((FontAsset, File) -> Unit)? = null,
    ): File {
        if (available()) return directory
        check(root.isDirectory || root.mkdirs())
        staging.deleteRecursively()
        check(staging.mkdirs())
        try {
            assets.forEachIndexed { index, asset ->
                currentCoroutineContext().ensureActive()
                val target = File(staging, asset.name)
                if (fetch == null) {
                    val digest = downloadAndHash(asset, target)
                    check(digest == asset.sha256) { "Font checksum mismatch" }
                } else {
                    fetch(asset, target)
                    check(matches(target, asset.sha256)) { "Font checksum mismatch" }
                }
                progress((index + 1f) / assets.size)
            }
            writeStamp(staging)
            directory.deleteRecursively()
            check(staging.renameTo(directory)) { "Could not save fonts" }
            return directory
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun matches(file: File, expected: String): Boolean = runCatching {
        if (!file.isFile || file.length() !in 1..MAX_BYTES) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) } == expected
    }.getOrDefault(false)

    private suspend fun downloadAndHash(asset: FontAsset, target: File): String {
        val path = listOf(font.source, asset.folder, asset.name).filter { it.isNotEmpty() }.joinToString("/")
        val connection = URL(path).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        val digest = MessageDigest.getInstance("SHA-256")
        val completed = AtomicBoolean(false)
        try {
            coroutineScope {
                val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!completed.get()) connection.disconnect()
                    }
                }
                try {
                    currentCoroutineContext().ensureActive()
                    val code = connection.responseCode
                    currentCoroutineContext().ensureActive()
                    check(code == 200) { "Font download failed" }
                    connection.inputStream.use { input ->
                        target.outputStream().use { output ->
                            val buffer = ByteArray(16_384)
                            var total = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                check(total <= MAX_BYTES) { "Font download too large" }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                } finally {
                    completed.set(true)
                    guard.cancel()
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            connection.disconnect()
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun expectedStamp(dir: File): String? {
        val lines = ArrayList<String>(assets.size)
        for (asset in assets) {
            val file = File(dir, asset.name)
            val len = file.length()
            if (!file.isFile || len !in 1..MAX_BYTES) return null
            lines.add("${asset.name}|$len|${file.lastModified()}|${asset.sha256}")
        }
        return lines.joinToString("\n")
    }

    private fun matchesStamp(): Boolean = runCatching {
        val expected = expectedStamp(directory) ?: return false
        stampFile.isFile && stampFile.readText() == expected
    }.getOrDefault(false)

    private fun writeStamp(dir: File) {
        runCatching {
            val content = expectedStamp(dir) ?: return
            File(dir, STAMP_NAME).writeText(content)
        }
    }

    companion object {
        private const val MAX_BYTES = 16_777_216L
        private const val STAMP_NAME = ".verified"
    }
}
