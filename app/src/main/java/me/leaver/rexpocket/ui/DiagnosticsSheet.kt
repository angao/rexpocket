package me.leaver.rexpocket.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.R
import me.leaver.rexpocket.diagnostics.Diagnostics
import kotlin.time.Duration.Companion.seconds

/**
 * Builds the report and hands the text to its callback, or null when it could not be made. The
 * work runs off the main thread and outlives the sheet, which closes as soon as a row is tapped.
 */
private typealias BuildReport = (limit: Int, use: (String?) -> Unit) -> Unit

/**
 * The report for a bug. The log of the last few hours is already on the phone, so a problem that
 * happened before this sheet was opened can be reported at once; one that only shows up under the
 * person's own hands gets a recording, started here and stopped here. Before anything leaves the
 * phone the report can be read: [onReview] is given the text that will be sent.
 */
@Composable
internal fun SheetScope.DiagnosticsBody(buildReport: BuildReport, onReview: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val capture by Diagnostics.captureState.collectAsStateWithLifecycle()
    var elapsedSec by remember {
        mutableLongStateOf(
            capture?.let {
                ((System.currentTimeMillis() - it.startedAt) / 1_000L).coerceAtLeast(0L)
            } ?: 0L,
        )
    }
    val buildingReview = remember { MutableRef(false) }
    val starting = remember { MutableRef(false) }
    val active = remember { MutableRef(true) }
    DisposableEffect(Unit) {
        onDispose { active.value = false }
    }
    LaunchedEffect(capture != null, lifecycleOwner) {
        if (capture == null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = Diagnostics.capture() ?: break
                elapsedSec = ((System.currentTimeMillis() - current.startedAt) / 1_000L).coerceAtLeast(0L)
                delay(1.seconds)
            }
        }
    }
    fun stop() {
        Diagnostics.stop(context, "stopped by the person")
        elapsedSec = 0L
    }

    val running = capture
    SheetFooter(
        if (running == null) {
            stringResource(R.string.diagnostics_what)
        } else {
            pluralStringResource(
                R.plurals.diagnostics_recording_what,
                running.lines,
                formatElapsed(elapsedSec),
                running.lines,
            )
        },
        verticalPadding = Space.m,
    )
    Group(stringResource(R.string.diagnostics_group_report)) {
        SheetItem(
            stringResource(if (running != null) R.string.diagnostics_stop_share else R.string.diagnostics_share),
            icon = R.drawable.ic_share,
            iconColor = Colors.iconBlue,
        ) {
            if (running != null) stop()
            shareReport(context, buildReport)
        }
        SheetItem(
            stringResource(R.string.diagnostics_review),
            icon = R.drawable.ic_eye,
            iconColor = Colors.iconIndigo,
            keepOpen = true,
        ) {
            if (buildingReview.value) return@SheetItem
            buildingReview.value = true
            buildReport(PREVIEW_CHARS) { text ->
                buildingReview.value = false
                if (!active.value) return@buildReport
                if (text == null) toast(context, R.string.diagnostics_report_failed) else onReview(text)
            }
        }
        SheetItem(
            stringResource(R.string.diagnostics_copy),
            icon = R.drawable.ic_copy,
            iconColor = Colors.iconTeal,
        ) {
            copyReport(context, buildReport)
        }
        // The report goes on the clipboard first, so it is already there when the issue page
        // opens: pasting it is the only thing left to do.
        SheetItem(
            stringResource(R.string.diagnostics_issue),
            icon = R.drawable.ic_open_in_new,
            iconColor = Colors.iconOrange,
        ) {
            copyReport(context, buildReport) { openLink(context, issueUrl()) }
        }
    }
    Group(stringResource(R.string.diagnostics_group_recording)) {
        // Both rows keep the sheet open: the person should see the recording begin and end.
        if (running != null) {
            SheetItem(
                stringResource(R.string.diagnostics_stop),
                icon = R.drawable.ic_close,
                iconColor = Colors.danger,
                keepOpen = true,
            ) {
                stop()
                toast(context, R.string.diagnostics_stopped)
            }
        } else {
            SheetItem(
                stringResource(R.string.diagnostics_start),
                icon = R.drawable.ic_add_circle,
                iconColor = Colors.accent,
                keepOpen = true,
            ) {
                if (starting.value) return@SheetItem
                starting.value = true
                Diagnostics.start(context) { started ->
                    starting.value = false
                    if (active.value && started != null) toast(context, R.string.diagnostics_started)
                }
            }
        }
    }
}

/** The report as it will be sent, to read before it goes. */
@Composable
internal fun SheetScope.ReportPreviewBody(text: String, buildReport: BuildReport) {
    val context = LocalContext.current
    // The actions come first: a long log would push them out of reach.
    Group {
        SheetItem(
            stringResource(R.string.diagnostics_share),
            icon = R.drawable.ic_share,
            iconColor = Colors.iconBlue,
        ) {
            shareReport(context, buildReport)
        }
        SheetItem(
            stringResource(R.string.diagnostics_copy),
            icon = R.drawable.ic_copy,
            iconColor = Colors.iconTeal,
        ) {
            copyReport(context, buildReport)
        }
    }
    Column(Modifier.padding(top = 12.dp)) {
        SheetFooter(stringResource(R.string.diagnostics_preview_hint), verticalPadding = 0.dp)
        Spacer(Modifier.height(8.dp))
        val chunks = remember(text) { chunkReportText(text) }
        Box(Modifier.fillMaxWidth().glassCard().padding(14.dp)) {
            SelectionContainer {
                Column {
                    chunks.forEach { chunk ->
                        Text(
                            chunk,
                            color = Colors.ink,
                            fontFamily = FontFamily.Monospace,
                            fontSize = TextStyles.label,
                        )
                    }
                }
            }
        }
    }
}

private fun shareReport(context: Context, buildReport: BuildReport) {
    buildReport(Int.MAX_VALUE) { text ->
        if (text == null) {
            toast(context, R.string.diagnostics_report_failed)
        } else {
            Diagnostics.shareAsync(context, text) { toast(context, R.string.diagnostics_report_failed) }
        }
    }
}

private fun copyReport(context: Context, buildReport: BuildReport, then: () -> Unit = {}) {
    buildReport(PASTE_CHARS) { text ->
        if (text == null) {
            toast(context, R.string.diagnostics_report_failed)
        } else {
            clipboardSet(context, text)
            toast(context, R.string.diagnostics_copied)
            then()
        }
    }
}

/** How long the recording has run, as minutes and seconds. */
private fun formatElapsed(seconds: Long): String {
    val clamped = seconds.coerceAtLeast(0L)
    return "${clamped / 60}:${(clamped % 60).toString().padStart(2, '0')}"
}

/**
 * Splits [text] on newline boundaries into ~[maxChars] chunks so `SelectionContainer` over a
 * `Column` of `Text` nodes never splits words or doubles newlines on copy, and falls back to
 * surrogate-safe slicing only for a single line longer than [maxChars].
 */
internal fun chunkReportText(text: String, maxChars: Int = 2048): List<String> {
    if (text.length <= maxChars) return listOf(text)
    val lines = text.split('\n')
    val out = ArrayList<String>()
    val buf = StringBuilder()
    var hasLines = false
    fun flush() {
        if (hasLines) {
            out.add(buf.toString())
            buf.setLength(0)
            hasLines = false
        }
    }
    for (line in lines) {
        if (line.length > maxChars) {
            flush()
            var start = 0
            while (start < line.length) {
                var end = (start + maxChars).coerceAtMost(line.length)
                if (end < line.length && Character.isHighSurrogate(line[end - 1])) end--
                if (end <= start) end = (start + 2).coerceAtMost(line.length)
                out.add(line.substring(start, end))
                start = end
            }
            continue
        }
        if (hasLines && buf.length + 1 + line.length > maxChars) flush()
        if (hasLines) buf.append('\n')
        buf.append(line)
        hasLines = true
    }
    flush()
    return out
}

/** A recording can be megabytes; a paste into an issue box cannot. */
private const val PASTE_CHARS = 60_000

/** Enough of the end to read the story; laying out a whole recording as one text would stall the sheet. */
private const val PREVIEW_CHARS = 20_000

/** Where a bug report goes: the project's issues, with the version it came from already in the title. */
private fun issueUrl(): String =
    "https://github.com/angao/rexpocket/issues/new?title=RexPocket%20${BuildConfig.VERSION_NAME}%3A%20"
