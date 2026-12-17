package me.leaver.rexpocket.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** What the app knows about a newer build, from the check through to the downloaded APK. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState

    /** A newer release is published; nothing has been downloaded yet. */
    data class Available(val tag: String, val size: Long) : UpdateState

    data class Downloading(val tag: String, val received: Long, val total: Long) : UpdateState {
        val percent: Int get() = if (total <= 0) 0 else (received * 100 / total).toInt().coerceIn(0, 100)
    }

    data class Ready(val tag: String, val file: File) : UpdateState
    data class Failed(val detail: String) : UpdateState
}

/** What became of a tap on Install. */
enum class InstallResult {
    /** The system installer is open on the downloaded APK. */
    Started,

    /** Android does not let this app install packages yet; the setting is open on it. */
    NeedsPermission,

    /** Nothing has been downloaded. */
    Nothing,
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
class Updater(
    context: Context,
    private val baseHttp: () -> OkHttpClient = { OkHttpClient() },
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("rexpocket", Context.MODE_PRIVATE)
    private val dir = File(app.cacheDir, "updates")
    private val current: AppVersion? = AppVersion.parse(BuildConfig.VERSION_NAME)
    private val client: OkHttpClient by lazy {
        baseHttp().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** The release the last check offered, kept so that downloading it needs no second look. */
    @Volatile private var offered: AppRelease? = null
    private val opMutex = Mutex()
    private val stateLock = Any()
    private val channelGeneration = AtomicLong(0L)
    private val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _channel = MutableStateFlow(storedChannel())
    val channel: StateFlow<UpdateChannel> = _channel.asStateFlow()

    private fun publishState(gen: Long, state: UpdateState): Boolean =
        synchronized(stateLock) {
            if (channelGeneration.get() != gen) return@synchronized false
            _state.value = state
            true
        }

    /**
     * Takes the other channel from now on. What the last check offered was looked for on the channel
     * being left, so it is dropped rather than downloaded, and the next check runs at once.
     */
    fun setChannel(next: UpdateChannel) {
        synchronized(stateLock) {
            if (_channel.value == next) return
            channelGeneration.incrementAndGet()
            prefs.edit().putString(KEY_CHANNEL, next.name).remove(KEY_CHECKED_AT).apply()
            _channel.value = next
            offered = null
            _state.value = UpdateState.Idle
        }
        activeCall.getAndSet(null)?.cancel()
        Diagnostics.event(TAG, "channel ${next.name}")
    }

    /**
     * Looks for a newer release. A check that is not [force] is skipped when one already ran today,
     * so starting the app often does not hammer the feed; the settings row always asks.
     */
    suspend fun check(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!BuildConfig.SELF_UPDATE) return@withContext
        opMutex.withLock {
            val (gen, selectedChannel) = synchronized(stateLock) { channelGeneration.get() to _channel.value }
            val running = current
            if (running == null) {
                Diagnostics.event(TAG, "running version is not a version: ${BuildConfig.VERSION_NAME}")
                synchronized(stateLock) { _state.value = UpdateState.Failed("unreadable version") }
                return@withLock
            }
            // Something is already offered or on its way: the tap on it is next, not another check.
            when (_state.value) {
                is UpdateState.Available, is UpdateState.Downloading, is UpdateState.Ready -> return@withLock
                else -> Unit
            }
            if (!force && checkedToday()) return@withLock

            publishState(gen, UpdateState.Checking)
            val release = try {
                withGet(FEED, gen) { feed ->
                    if (!feed.isSuccessful) throw IOException("releases answered HTTP ${feed.code}")
                    AppRelease.parseFeed(feed.body?.string().orEmpty()).newestFor(running, selectedChannel)
                }
            } catch (e: CancellationException) {
                synchronized(stateLock) {
                    if (channelGeneration.get() == gen && _state.value is UpdateState.Checking) {
                        _state.value = UpdateState.Idle
                    }
                }
                throw e
            } catch (e: IOException) {
                // Offline or GitHub is down: nothing to say while it is only the app starting up.
                Diagnostics.event(TAG, "check failed: ${e.message}")
                publishState(gen, UpdateState.Failed(e.message ?: "unreachable"))
                return@withLock
            } catch (e: JSONException) {
                Diagnostics.event(TAG, "check failed (invalid feed): ${e.message}")
                publishState(gen, UpdateState.Failed("unreadable release feed"))
                return@withLock
            }
            val apk = release?.apk
            val sameChannel = synchronized(stateLock) {
                if (channelGeneration.get() != gen) return@synchronized false
                remember()
                if (release == null || apk == null) {
                    _state.value = UpdateState.UpToDate
                } else {
                    offered = release
                    _state.value = UpdateState.Available(release.tag, apk.size)
                }
                true
            }
            if (!sameChannel) return@withLock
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
            val (gen, release) = synchronized(stateLock) { channelGeneration.get() to offered }
            if (release == null) return@withLock
            if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Ready) return@withLock
            val apk = release.apk ?: return@withLock
            download(release, apk, gen)
        }
    }

    /** Opens the system installer on the downloaded APK, asking for the permission it needs first. */
    fun install(): InstallResult {
        val ready = synchronized(stateLock) { _state.value as? UpdateState.Ready } ?: return InstallResult.Nothing
        if (!ready.file.isFile) {
            Diagnostics.event(TAG, "downloaded APK no longer present in cache: ${ready.file.name}")
            synchronized(stateLock) {
                if (_state.value == ready) _state.value = UpdateState.Idle
            }
            return InstallResult.Nothing
        }
        if (!app.packageManager.canRequestPackageInstalls()) {
            return try {
                val setting = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(setting)
                InstallResult.NeedsPermission
            } catch (e: RuntimeException) {
                Diagnostics.event(TAG, "unknown-sources settings refused: ${e.message}")
                InstallResult.Nothing
            }
        }
        return try {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", ready.file)
            val install = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(install)
            Diagnostics.event(TAG, "installer opened on ${ready.file.name}")
            InstallResult.Started
        } catch (e: RuntimeException) {
            Diagnostics.event(TAG, "installer refused: ${e.message}")
            InstallResult.Nothing
        }
    }

    private suspend fun download(release: AppRelease, apk: UpdateApk, gen: Long) {
        fun ensureSameChannel() {
            if (channelGeneration.get() != gen) throw CancellationException("update channel changed")
        }
        ensureSameChannel()
        if (!publishState(gen, UpdateState.Downloading(release.tag, 0, apk.size))) {
            throw CancellationException("update channel changed")
        }
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val safeName = File(apk.name).name.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "update.apk"
        val part = File(dir, "$safeName.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        var lastPercent = -1
        var lastEmitAt = 0L
        try {
            withGet(apk.url, gen) { response ->
                if (!response.isSuccessful) throw IOException("download answered HTTP ${response.code}")
                val body = response.body ?: throw IOException("download has no body")
                val total = body.contentLength().takeIf { it > 0 } ?: apk.size
                part.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            ensureSameChannel()
                            val read = input.read(buffer)
                            if (read < 0) break
                            ensureSameChannel()
                            out.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            received += read
                            val percent = if (total <= 0L) 0 else ((received * 100L) / total).toInt().coerceIn(0, 100)
                            val now = SystemClock.uptimeMillis()
                            if (percent != lastPercent || now - lastEmitAt >= PROGRESS_THROTTLE_MS || (total > 0 && received >= total)) {
                                lastPercent = percent
                                lastEmitAt = now
                                publishState(gen, UpdateState.Downloading(release.tag, received, total))
                            }
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            ensureSameChannel()
            if (apk.size > 0 && received != apk.size) throw IOException("got $received of ${apk.size} bytes")
            val wanted = apk.sha256?.removePrefix("sha256:")?.lowercase()
            if (wanted != null && digest.digest().joinToString("") { "%02x".format(it) } != wanted) {
                throw IOException("checksum does not match")
            }
            ensureSameChannel()
            val file = File(dir, safeName)
            if (!part.renameTo(file)) throw IOException("cannot keep the download")
            if (!publishState(gen, UpdateState.Ready(release.tag, file))) {
                file.delete()
                throw CancellationException("update channel changed")
            }
            Diagnostics.event(TAG, "downloaded ${release.tag} to ${file.name}")
        } catch (e: CancellationException) {
            // The channel was switched away from this build, or the app is going: nothing is kept.
            part.delete()
            Diagnostics.event(TAG, "download of ${release.tag} cancelled")
            synchronized(stateLock) {
                if (channelGeneration.get() == gen && (_state.value as? UpdateState.Downloading)?.tag == release.tag) {
                    _state.value = UpdateState.Idle
                }
            }
            throw e
        } catch (e: IOException) {
            part.delete()
            Diagnostics.event(TAG, "download failed: ${e.message}")
            publishState(gen, UpdateState.Failed(e.message ?: "download failed"))
        }
    }

    private suspend fun <T> withGet(url: String, gen: Long, block: suspend (okhttp3.Response) -> T): T {
        val call = client.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
        activeCall.set(call)
        if (channelGeneration.get() != gen) {
            activeCall.compareAndSet(call, null)
            call.cancel()
            throw CancellationException("update channel changed")
        }
        val completed = AtomicBoolean(false)
        return try {
            coroutineScope {
                val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!completed.get()) call.cancel()
                    }
                }
                try {
                    call.execute().use { block(it) }
                } finally {
                    completed.set(true)
                    guard.cancel()
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (channelGeneration.get() != gen) throw CancellationException("update channel changed")
            throw e
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun checkedToday(): Boolean =
        System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0L) < CHECK_INTERVAL_MS

    /** The channel picked last time; a build that has never had one follows what it came from. */
    private fun storedChannel(): UpdateChannel {
        val stored = prefs.getString(KEY_CHANNEL, null)
        return UpdateChannel.entries.firstOrNull { it.name == stored } ?: defaultChannel(current)
    }

    private fun remember() {
        prefs.edit().putLong(KEY_CHECKED_AT, System.currentTimeMillis()).apply()
    }

    private companion object {
        const val TAG = "Update"
        const val APK_MIME = "application/vnd.android.package-archive"
        const val USER_AGENT = "RexPocket"
        const val FEED = "https://api.github.com/repos/leizhiyuan/rexpocket/releases?per_page=30"
        const val KEY_CHECKED_AT = "update.checkedAt"
        const val KEY_CHANNEL = "update.channel"
        const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        const val PROGRESS_THROTTLE_MS = 100L
    }
}
