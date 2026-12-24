package me.leaver.rexpocket.diagnostics

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.singleThreadExecutor
import me.leaver.rexpocket.core.DiagnosticReport
import me.leaver.rexpocket.core.DiagnosticsSession
import me.leaver.rexpocket.core.EventJournal
import me.leaver.rexpocket.core.ReportSection
import me.leaver.rexpocket.core.ReportedFact
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The record a bug report needs, and the file it travels in.
 *
 * A bug is reported after it happened, so the record cannot start at the sheet: the journal runs
 * all along, keeping the last few hours on the phone, and the report takes its end. When a problem
 * only shows up under the person's own hands, they start a recording instead - a file of its own,
 * written as it happens and across restarts - reproduce, and stop it. The report carries both
 * stretches. The addresses and the names their hosts go by are replaced on the way out (see
 * [DiagnosticReport]).
 */
object Diagnostics {
    /** Month and day are enough to line events up inside one report; the year only adds noise. */
    private val stampFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    /** Written from every thread that has something to say, and read from the sheet. */
    private val session = AtomicReference<DiagnosticsSession?>(null)

    /** The last few hours, on the phone, whether or not anyone asked for a report. */
    @Volatile private var journal: EventJournal? = null

    private val sessionLock = Any()
    @Volatile
    private var appContext: Context? = null
    private val startGen = AtomicLong(0L)
    private val mainHandler by lazy(LazyThreadSafetyMode.PUBLICATION) { Handler(Looper.getMainLooper()) }

    /**
     * Serializes disk writes and session lifecycle off the main thread in FIFO order.
     * Unbounded so lifecycle and `submit().get()` tasks can never be evicted; incoming [event]
     * lines are shed in [event] when pending work exceeds [MAX_PENDING_TASKS].
     */
    private val ioExecutor = singleThreadExecutor("rexpocket-diag")

    /** A recording in progress: how long it has run and how many lines it has written. */
    data class Capture(val startedAt: Long, val lines: Int)

    private val _captureState = MutableStateFlow<Capture?>(null)
    val captureState: StateFlow<Capture?> = _captureState
    private var lastCaptureEmitMs = 0L

    private fun snapshotCapture(s: DiagnosticsSession): Capture =
        Capture(s.startedAtMillis, s.lines)

    /** Adds a line for the report: to the journal, and to the recording when one is running. */
    fun event(tag: String, message: String) {
        val j = journal
        val current = session.get()
        if ((j != null || current != null) && ioExecutor.queue.size < MAX_PENDING_TASKS) {
            val line = "${stampFormat.format(Instant.now())} $tag: $message"
            ioExecutor.execute {
                j?.line(line)
                if (current != null) {
                    if (!current.line(line)) {
                        synchronized(sessionLock) {
                            if (session.compareAndSet(current, null)) {
                                _captureState.value = null
                                appContext?.let { recording(it, false) }
                            }
                        }
                    } else if (session.get() === current) {
                        val nowMs = SystemClock.uptimeMillis()
                        if (current.lines <= 1 || nowMs - lastCaptureEmitMs >= CAPTURE_UI_THROTTLE_MS) {
                            lastCaptureEmitMs = nowMs
                            _captureState.value = snapshotCapture(current)
                        }
                    }
                }
            }
        }
        if (BuildConfig.DEBUG) Log.i(tag, message)
    }

    /**
     * Called once per process, before anything has anything to say: opens the journal, picks up a
     * recording the last process left running, and watches for a crash.
     */
    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (journal == null) journal = EventJournal(File(app.filesDir, "diagnostics/recent.log"))
        watchCrashes(app)
        ioExecutor.execute { resume(app) }
    }

    /** The recording running now, or null. */
    fun capture(context: Context): Capture? {
        val current = session.get() ?: return null
        if (!current.running) {
            // It ended by itself - full, or out of time - and says so in the file.
            val app = context.applicationContext
            synchronized(sessionLock) {
                if (session.compareAndSet(current, null)) {
                    _captureState.value = null
                    ioExecutor.execute {
                        synchronized(sessionLock) {
                            if (session.get() == null) recording(app, false)
                        }
                    }
                }
            }
            return null
        }
        return snapshotCapture(current).also { _captureState.value = it }
    }

    /** Starts a recording off the main thread; calls [onStarted] on Main once running. */
    fun start(context: Context, onStarted: ((Capture?) -> Unit)? = null) {
        val app = context.applicationContext
        val gen = startGen.incrementAndGet()
        ioExecutor.execute {
            val shouldOpen = synchronized(sessionLock) { startGen.get() == gen && session.get() == null }
            if (shouldOpen) {
                installSession(
                    app = app,
                    gen = gen,
                    next = DiagnosticsSession(file(app)),
                    markRecording = true,
                    startedEvent = "recording started",
                    cancelledReason = "cancelled before start completed",
                )
            }
            if (onStarted != null) {
                val sameGen = synchronized(sessionLock) { startGen.get() == gen }
                val current = if (sameGen) capture(app) else null
                mainHandler.post { onStarted(current) }
            }
        }
    }

    /** Stops the recording, saying why as the last line of the file, and cancels any queued start. */
    fun stop(context: Context, reason: String) {
        val app = context.applicationContext
        val current = synchronized(sessionLock) {
            startGen.incrementAndGet()
            _captureState.value = null
            session.getAndSet(null)
        }
        ioExecutor.execute {
            current?.end(reason)
            synchronized(sessionLock) {
                if (session.get() == null) recording(app, false)
            }
        }
    }

    /**
     * Picks a recording back up after the app was restarted: a bug that kills the process is
     * exactly the one worth recording. Must be called on [ioExecutor].
     */
    private fun resume(app: Context) {
        val gen = synchronized(sessionLock) {
            if (session.get() != null || !recording(app)) return
            startGen.get()
        }
        val file = file(app)
        // A missing file (e.g. after restore or manual clear) or a session that ran out of room
        // or time has nothing to carry on, and the next one starts from an empty file.
        if (!file.isFile || lastLine(file)?.startsWith(ENDED) == true) {
            synchronized(sessionLock) {
                if (startGen.get() == gen && session.get() == null) recording(app, false)
            }
            return
        }
        installSession(
            app = app,
            gen = gen,
            next = DiagnosticsSession(file, append = true),
            markRecording = false,
            startedEvent = "recording resumed after a restart",
            cancelledReason = "cancelled before resume completed",
        )
    }

    private fun installSession(
        app: Context,
        gen: Long,
        next: DiagnosticsSession,
        markRecording: Boolean,
        startedEvent: String,
        cancelledReason: String,
    ) {
        if (!next.running) {
            synchronized(sessionLock) {
                if (startGen.get() == gen && session.get() == null) recording(app, false)
            }
            return
        }
        val installed = synchronized(sessionLock) {
            if (startGen.get() == gen && session.get() == null) {
                session.set(next)
                _captureState.value = snapshotCapture(next)
                if (markRecording) recording(app, true)
                true
            } else {
                false
            }
        }
        if (installed) event(TAG, startedEvent) else next.end(cancelledReason)
    }

    /** A crash during a recording goes into it: the file ends with what took the app down. */
    private fun watchCrashes(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) return
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(app, previous))
    }

    /**
     * The report: what the app and the phone are, [facts] about what it was doing, the last few
     * hours - which is where a problem noticed before this sheet was opened is - and the last
     * recording, when someone made one.
     */
    fun report(context: Context, facts: List<ReportedFact>, secrets: List<String>, limit: Int = Int.MAX_VALUE): String {
        runCatching {
            ioExecutor.submit { journal?.flush() }.get(2, TimeUnit.SECONDS)
        }
        val recent = journal?.tail(REPORT_LINES).orEmpty()
        val sections = listOfNotNull(
            ReportSection("the last few hours", recent),
            lastRecording(context, limit)?.let { ReportSection("the recording", it) },
        )
        return DiagnosticReport(
            title = "RexPocket ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            facts = environment(context) + facts,
            sections = sections,
            secrets = secrets,
        ).text(limit)
    }

    /** Writes [text] to a cache file ready to share; call from an IO dispatcher. */
    private fun prepareShareFile(context: Context, text: String): File? = runCatching { write(context, text) }.getOrNull()

    /** Offers a previously written diagnostic [file] to another app. */
    private fun shareFile(context: Context, file: File): Boolean {
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return false
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return runCatching {
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    /**
     * Writes [text] to a cache file off the main thread and then launches the platform share sheet
     * on the main thread, invoking [onFailed] if writing or sharing fails.
     */
    fun shareAsync(context: Context, text: String, onFailed: () -> Unit) {
        val appContext = context.applicationContext
        ioExecutor.execute {
            val file = prepareShareFile(appContext, text)
            mainHandler.post {
                if (file == null || !shareFile(appContext, file)) {
                    onFailed()
                }
            }
        }
    }

    private fun lastLine(file: File): String? = runCatching { file.useLines { it.lastOrNull() } }.getOrNull()

    /** The lines the last recording kept, or null when nothing has been recorded. */
    private fun lastRecording(context: Context, charLimit: Int): List<String>? = runCatching {
        val f = file(context).takeIf { it.isFile } ?: return null
        val len = f.length()
        if (len <= 0L) return null
        val maxTailBytes = if (charLimit == Int.MAX_VALUE) Long.MAX_VALUE else (charLimit.toLong() * 2L).coerceAtLeast(32_768L)
        val text = if (len <= maxTailBytes) {
            f.readText()
        } else {
            RandomAccessFile(f, "r").use { raf ->
                val start = len - maxTailBytes
                raf.seek(start)
                val buf = ByteArray(maxTailBytes.toInt())
                val read = raf.read(buf)
                if (read <= 0) return null
                val raw = String(buf, 0, read, Charsets.UTF_8)
                val nl = raw.indexOf('\n')
                if (nl >= 0 && nl + 1 < raw.length) raw.substring(nl + 1) else raw
            }
        }
        text.lines().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun file(context: Context) = File(context.filesDir, "diagnostics/session.txt")

    private fun write(context: Context, text: String): File {
        val directory = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        // A report is the same short log every time, so only the last few are worth keeping.
        directory.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_REPORTS - 1)?.forEach { it.delete() }
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
        return File(directory, "rexpocket-${BuildConfig.VERSION_NAME}-$stamp.txt").apply { writeText(text) }
    }

    /** Whether a recording is on, kept in settings so a restart does not lose it. */
    private fun recording(context: Context, on: Boolean? = null, sync: Boolean = false): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (on == null) return prefs.getBoolean(KEY_RECORDING, false)
        val editor = prefs.edit().putBoolean(KEY_RECORDING, on)
        if (sync) editor.commit() else editor.apply()
        return on
    }

    /** The phone the report comes from: what the app runs on, and how it is set up to draw. */
    private fun environment(context: Context): List<ReportedFact> {
        val config = context.resources.configuration
        val screen = context.resources.displayMetrics
        val night = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return listOf(
            ReportedFact("android", "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"),
            ReportedFact("device", "${Build.MANUFACTURER} ${Build.MODEL}"),
            ReportedFact("abi", Build.SUPPORTED_ABIS.joinToString(", ")),
            ReportedFact("locale", Locale.getDefault().toLanguageTag()),
            ReportedFact("screen", "${screen.widthPixels}x${screen.heightPixels} @${screen.density}"),
            ReportedFact("theme", if (night) "dark" else "light"),
            ReportedFact("font scale", "${(config.fontScale * 100).toInt()}%"),
            ReportedFact(
                "notifications",
                if (context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true) "allowed" else "blocked",
            ),
        )
    }

    private const val KEEP_REPORTS = 3
    private const val MAX_PENDING_TASKS = 2_048
    private const val CAPTURE_UI_THROTTLE_MS = 500L

    /** How much of the last few hours a report carries: enough for a long evening, not a whole day. */
    private const val REPORT_LINES = 4_000
    private const val PREFS = "diagnostics"
    private const val KEY_RECORDING = "recording"
    private const val TAG = "RexPocketReport"

    /** The crash handler: it writes the failure into a running recording, then lets the app die. */
    private class CrashRecorder(
        private val context: Context,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            try {
                runCatching { journal?.flush() }
                val current = session.getAndSet(null)
                if (current != null) {
                    current.line("crash on ${thread.name}: ${error.javaClass.name}: ${error.message}")
                    error.stackTrace.take(CRASH_FRAMES).forEach { current.line("    at $it") }
                    current.end("the app crashed")
                    recording(context, false, sync = true)
                }
            } catch (_: Throwable) {
                // Never mask the original crash or skip the previous uncaught exception handler.
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }

    private const val CRASH_FRAMES = 40
    private const val ENDED = "— session ended:"
}
