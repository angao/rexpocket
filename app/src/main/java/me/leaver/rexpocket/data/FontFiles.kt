package me.leaver.rexpocket.data

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.leaver.rexpocket.net.executeCancellable
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class FontAsset(
    val name: String,
    val sha256: String,
    val folder: String = "",
    val weight: Int = 400,
    val italic: Boolean = false,
)

/** Installs a complete verified family; incomplete downloads never become the active font. */
internal class FontFiles(
    private val root: File,
    private val font: TerminalFont,
    private val baseHttp: () -> OkHttpClient = { OkHttpClient() },
) {
    private val http: OkHttpClient by lazy {
        baseHttp().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
    private val staging = File(root, "${font.cacheKey}.partial")
    val directory = File(root, font.cacheKey)

    fun available(): Boolean = font.assets.all {
        val file = File(directory, it.name)
        file.isFile && file.length() in 1..MAX_BYTES
    }

    fun remove() {
        // Clear any interrupted download before removing the verified family.
        check(staging.deleteRecursively() && directory.deleteRecursively()) { "Could not remove font files" }
    }

    suspend fun install(
        progress: (Float) -> Unit = {},
        force: Boolean = false,
        fetch: ((FontAsset, File) -> Unit)? = null,
    ): File {
        if (!force && available()) return directory
        check(root.isDirectory || root.mkdirs())
        staging.deleteRecursively()
        check(staging.mkdirs())
        try {
            font.assets.forEachIndexed { index, asset ->
                currentCoroutineContext().ensureActive()
                val target = File(staging, asset.name)
                val digest = if (fetch == null) {
                    downloadAndHash(asset, target)
                } else {
                    fetch(asset, target)
                    hashFile(target)
                }
                check(digest == asset.sha256) { "Font checksum mismatch" }
                progress((index + 1f) / font.assets.size)
            }
            directory.deleteRecursively()
            check(staging.renameTo(directory)) { "Could not save fonts" }
            return directory
        } finally {
            staging.deleteRecursively()
        }
    }

    private suspend fun copyAndHash(input: InputStream, output: OutputStream?): String {
        val ctx = currentCoroutineContext()
        return copyAndSha256(
            input = input,
            output = output,
            maxBytes = MAX_BYTES,
            checkActive = { ctx.ensureActive() },
            onTooLarge = { error("Font download too large") },
            onEmpty = { error("Font download empty") },
        )
    }

    private suspend fun hashFile(file: File): String {
        check(file.isFile && file.length() in 1..MAX_BYTES) { "Font checksum mismatch" }
        return file.inputStream().use { copyAndHash(it, output = null) }
    }

    private suspend fun downloadAndHash(asset: FontAsset, target: File): String {
        val path = listOf(font.source, asset.folder, asset.name).filter { it.isNotEmpty() }.joinToString("/")
        return http.executeCancellable(Request.Builder().url(path).build()) { response ->
            check(response.code == 200) { "Font download failed" }
            val digest = response.body.byteStream().use { input ->
                target.outputStream().use { output -> copyAndHash(input, output) }
            }
            currentCoroutineContext().ensureActive()
            digest
        }
    }

    companion object {
        private const val MAX_BYTES = 16_777_216L
    }
}

internal inline fun copyAndSha256(
    input: InputStream,
    output: OutputStream?,
    maxBytes: Long,
    checkActive: () -> Unit,
    onTooLarge: () -> Nothing,
    onEmpty: () -> Nothing,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(16_384)
    var total = 0L
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > maxBytes) onTooLarge()
        digest.update(buffer, 0, count)
        output?.write(buffer, 0, count)
    }
    if (total == 0L) onEmpty()
    return digest.digest().toHexString()
}
