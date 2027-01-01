package me.leaver.rexpocket.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.core.AppRelease
import me.leaver.rexpocket.core.AppVersion
import me.leaver.rexpocket.core.UpdateApk
import me.leaver.rexpocket.core.UpdateChannel
import me.leaver.rexpocket.core.defaultChannel
import me.leaver.rexpocket.core.newestFor
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.net.executeCancellable
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What the app knows about a newer build, from the check through to the downloaded APK. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState

    /** A newer release is published; nothing has been downloaded yet. */
    data class Available(val tag: String, internal val apk: UpdateApk) : UpdateState

    data class Downloading(val tag: String, val percent: Int) : UpdateState

    data class Ready(val tag: String, internal val file: File) : UpdateState
    data object Failed : UpdateState
}

/**
 * The app's own updater, against its GitHub releases.
 *
 * It follows the update channel the settings offer: stable takes finished releases only, preview
 * takes the newest one published, pre-releases included. A build that has never chosen follows what
 * it came from - an alpha keeps the previews, a finished build the finished ones. A check only says
 * what is published - once a day when the app starts, and whenever the settings row is tapped.
 * Nothing is downloaded until it is asked for, and the APK is then checked against the size and the
 * SHA-256 the feed gives before Android's installer is offered it.
 */
class Updater(context: Context, private val baseHttp: () -> OkHttpClient = { OkHttpClient() }) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("rexpocket", Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, "updates")
    private val current: AppVersion? = AppVersion.parse(BuildConfig.VERSION_NAME)
    private val client: OkHttpClient by lazy {
        baseHttp().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    private val opMutex = Mutex()
    private val stateLock = Any()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _channel = MutableStateFlow(storedChannel())
    val channel: StateFlow<UpdateChannel> = _channel.asStateFlow()

    private suspend inline fun commitIfActive(block: () -> Unit) {
        val ctx = currentCoroutineContext()
        synchronized(stateLock) {
            ctx.ensureActive()
            block()
        }
    }

    /**
     * Takes the other channel from now on. What the last check offered was looked for on the channel
     * being left, so it is dropped rather than downloaded, and the next check runs at once.
     * Callers cancel any in-flight [check] or [download] job before switching channels.
     */
    fun setChannel(next: UpdateChannel) {
        synchronized(stateLock) {
            if (_channel.value == next) return
            prefs.edit { putString(KEY_CHANNEL, next.name).remove(KEY_CHECKED_AT) }
            _channel.value = next
            _state.value = UpdateState.Idle
        }
        Diagnostics.event(TAG, "channel ${next.name}")
    }

    /**
     * Looks for a newer release. A check that is not [force] is skipped when one already ran today,
     * so starting the app often does not hammer the feed; the settings row always asks.
     */
    suspend fun check(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!BuildConfig.SELF_UPDATE) return@withContext
        opMutex.withLock {
            val (selectedChannel, currentState) = synchronized(stateLock) { _channel.value to _state.value }
            val running = current
            if (running == null) {
                Diagnostics.event(TAG, "running version is not a version: ${BuildConfig.VERSION_NAME}")
                synchronized(stateLock) { _state.value = UpdateState.Failed }
                return@withLock
            }
            // Something is already offered or on its way: the tap on it is next, not another check.
            when (currentState) {
                is UpdateState.Available, is UpdateState.Downloading, is UpdateState.Ready -> return@withLock
                else -> Unit
            }
            if (!force && checkedToday()) return@withLock

            val release = try {
                commitIfActive { _state.value = UpdateState.Checking }
                try {
                    val found = withGet(FEED) { feed ->
                        if (!feed.isSuccessful) throw IOException("releases answered HTTP ${feed.code}")
                        AppRelease.parseFeed(feed.body.string()).newestFor(running, selectedChannel)
                    }
                    val apk = found?.apk
                    commitIfActive {
                        remember()
                        _state.value = if (found != null && apk != null) {
                            UpdateState.Available(found.tag, apk)
                        } else {
                            UpdateState.UpToDate
                        }
                    }
                    found
                } catch (e: Exception) {
                    if (e !is IOException && e !is JSONException) throw e
                    val kind = if (e is JSONException) " (invalid feed)" else ""
                    Diagnostics.event(TAG, "check failed$kind: ${e.message}")
                    commitIfActive { _state.value = UpdateState.Failed }
                    return@withLock
                }
            } catch (e: CancellationException) {
                synchronized(stateLock) {
                    if (_state.value is UpdateState.Checking) _state.value = UpdateState.Idle
                }
                throw e
            }
            val apk = release?.apk
            if (release == null || apk == null) {
                Diagnostics.event(TAG, "no build newer than $running on ${selectedChannel.name}")
            } else {
                Diagnostics.event(TAG, "found ${release.tag} (${apk.size} bytes) on ${selectedChannel.name}")
            }
        }
    }

    /** Downloads the release the last check offered; the settings row and the prompt both call it. */
    suspend fun download() = withContext(Dispatchers.IO) {
        opMutex.withLock {
            val available = synchronized(stateLock) { _state.value as? UpdateState.Available } ?: return@withLock
            download(available.tag, available.apk)
        }
    }

    /**
     * Opens the system installer on the downloaded APK, opening the unknown-sources setting first
     * when Android has not yet granted package-install permission.
     *
     * @return `true` if the permission settings screen was opened, `false` otherwise.
     */
    fun install(): Boolean {
        val ready = synchronized(stateLock) { _state.value as? UpdateState.Ready } ?: return false
        if (!ready.file.isFile) {
            Diagnostics.event(TAG, "downloaded APK no longer present in cache: ${ready.file.name}")
            synchronized(stateLock) {
                if (_state.value == ready) _state.value = UpdateState.Idle
            }
            return false
        }
        if (!app.packageManager.canRequestPackageInstalls()) {
            return try {
                val setting = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(setting)
                true
            } catch (e: RuntimeException) {
                Diagnostics.event(TAG, "unknown-sources settings refused: ${e.message}")
                false
            }
        }
        try {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", ready.file)
            val install = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(install)
            Diagnostics.event(TAG, "installer opened on ${ready.file.name}")
        } catch (e: RuntimeException) {
            Diagnostics.event(TAG, "installer refused: ${e.message}")
        }
        return false
    }

    private suspend fun download(tag: String, apk: UpdateApk) {
        val ctx = currentCoroutineContext()
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val safeName = File(apk.name).name.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "update.apk"
        val part = File(dir, "$safeName.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        var lastPercent = -1
        try {
            commitIfActive { _state.value = UpdateState.Downloading(tag, 0) }
            try {
                if (apk.size > MAX_APK_BYTES) {
                    throw IOException("declared APK size exceeded maximum allowed size ($MAX_APK_BYTES bytes)")
                }
                withGet(apk.url) { response ->
                    if (!response.isSuccessful) throw IOException("download answered HTTP ${response.code}")
                    val body = response.body
                    val contentLength = body.contentLength()
                    if (contentLength > MAX_APK_BYTES) {
                        throw IOException(
                            "response content length exceeded maximum allowed size ($MAX_APK_BYTES bytes)",
                        )
                    }
                    val total = contentLength.takeIf { it > 0 } ?: apk.size
                    part.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ctx.ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                received += read
                                if (received > MAX_APK_BYTES) {
                                    throw IOException("download exceeded maximum allowed size ($MAX_APK_BYTES bytes)")
                                }
                                if (apk.size > 0 && received > apk.size) {
                                    throw IOException("download exceeded declared size (${apk.size} bytes)")
                                }
                                out.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                val percent = if (total <=
                                    0L
                                ) {
                                    0
                                } else {
                                    ((received * 100L) / total).toInt().coerceIn(0, 100)
                                }
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    commitIfActive { _state.value = UpdateState.Downloading(tag, percent) }
                                }
                            }
                        }
                    }
                }
                ctx.ensureActive()
                if (apk.size > 0 && received != apk.size) throw IOException("got $received of ${apk.size} bytes")
                val wanted = apk.sha256?.removePrefix("sha256:")?.lowercase()
                if (wanted != null && digest.digest().toHexString() != wanted) {
                    throw IOException("checksum does not match")
                }
                ctx.ensureActive()
                val file = File(dir, safeName)
                if (!part.renameTo(file)) throw IOException("cannot keep the download")
                try {
                    commitIfActive { _state.value = UpdateState.Ready(tag, file) }
                } catch (e: CancellationException) {
                    file.delete()
                    throw e
                }
                Diagnostics.event(TAG, "downloaded $tag to ${file.name}")
            } catch (e: IOException) {
                part.delete()
                Diagnostics.event(TAG, "download failed: ${e.message}")
                commitIfActive { _state.value = UpdateState.Failed }
            }
        } catch (e: CancellationException) {
            // The channel was switched away from this build, or the app is going: nothing is kept.
            part.delete()
            Diagnostics.event(TAG, "download of $tag cancelled")
            synchronized(stateLock) {
                if ((_state.value as? UpdateState.Downloading)?.tag == tag) {
                    _state.value = UpdateState.Idle
                }
            }
            throw e
        }
    }

    private suspend fun <T> withGet(url: String, block: suspend (okhttp3.Response) -> T): T {
        val request = try {
            Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        } catch (e: IllegalArgumentException) {
            throw IOException("invalid download url", e)
        }
        return client.executeCancellable(request, block)
    }

    private fun checkedToday(): Boolean =
        System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0L) < CHECK_INTERVAL_MS

    /** The channel picked last time; a build that has never had one follows what it came from. */
    private fun storedChannel(): UpdateChannel {
        val stored = prefs.getString(KEY_CHANNEL, null)
        return UpdateChannel.entries.firstOrNull { it.name == stored } ?: defaultChannel(current)
    }

    private fun remember() {
        prefs.edit { putLong(KEY_CHECKED_AT, System.currentTimeMillis()) }
    }

    private companion object {
        const val TAG = "Update"
        const val APK_MIME = "application/vnd.android.package-archive"
        const val USER_AGENT = "RexPocket"
        const val FEED = "https://api.github.com/repos/angao/rexpocket/releases?per_page=30"
        const val KEY_CHECKED_AT = "update.checkedAt"
        const val KEY_CHANNEL = "update.channel"
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val MAX_APK_BYTES = 256L * 1024 * 1024
    }
}
