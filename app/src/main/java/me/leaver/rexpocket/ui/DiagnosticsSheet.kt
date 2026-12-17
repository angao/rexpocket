package me.leaver.rexpocket.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.R
import me.leaver.rexpocket.diagnostics.Diagnostics

/**
 * Builds the report and hands the text to its callback, or null when it could not be made. The
 * work runs off the main thread and outlives the sheet, which closes as soon as a row is tapped.
 */
internal typealias BuildReport = (limit: Int, use: (String?) -> Unit) -> Unit

/**
 * The report for a bug. The log of the last few hours is already on the phone, so a problem that
 * happened before this sheet was opened can be reported at once; one that only shows up under the
 * person's own hands gets a recording, started here and stopped here. Before anything leaves the
 * phone the report can be read: [onReview] is given the text that will be sent.
 */
@Composable
internal fun SheetScope.DiagnosticsBody(
    buildReport: BuildReport,
    onReview: (String) -> Unit,
    onRecordingChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var capture by remember { mutableStateOf(Diagnostics.capture(context)) }
    var buildingReview by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(true) }
    val currentOnRecordingChanged by rememberUpdatedState(onRecordingChanged)
    DisposableEffect(Unit) {
        onDispose { active = false }
    }
    // While a recording runs, the sheet keeps up with it: how long, and how much it has caught.
    LaunchedEffect(capture != null) {
        while (capture != null) {
            delay(1_000)
            val next = Diagnostics.capture(context)
            capture = next
            if (next == null) currentOnRecordingChanged(false)
        }
    }
    fun stop() {
        Diagnostics.stop(context, "stopped by the person")
        capture = null
        currentOnRecordingChanged(false)
    }

    val running = capture
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            if (running == null) {
                stringResource(R.string.diagnostics_what)
            } else {
                stringResource(R.string.diagnostics_recording_what, elapsed(running), running.lines)
            },
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
        )
    }
    Group(stringResource(R.string.diagnostics_group_report)) {
        SheetItem(
            stringResource(if (running != null) R.string.diagnostics_stop_share else R.string.diagnostics_share),
            icon = R.drawable.ic_share,
        ) {
            if (running != null) stop()
            shareReport(context, buildReport)
        }
        SheetItem(stringResource(R.string.diagnostics_review), icon = R.drawable.ic_eye, keepOpen = true) {
            if (buildingReview) return@SheetItem
            buildingReview = true
            buildReport(PREVIEW_CHARS) { text ->
                buildingReview = false
                if (!active) return@buildReport
                if (text == null) toast(context, R.string.diagnostics_report_failed) else onReview(text)
            }
        }
        SheetItem(stringResource(R.string.diagnostics_copy), icon = R.drawable.ic_copy) {
            copyReport(context, buildReport)
        }
        // The report goes on the clipboard first, so it is already there when the issue page
        // opens: pasting it is the only thing left to do.
        SheetItem(stringResource(R.string.diagnostics_issue), icon = R.drawable.ic_open_in_new) {
            copyReport(context, buildReport) { openLink(context, issueUrl()) }
        }
    }
    Group(stringResource(R.string.diagnostics_group_recording)) {
        // Both rows keep the sheet open: the person should see the recording begin and end.
        if (running != null) {
            SheetItem(stringResource(R.string.diagnostics_stop), icon = R.drawable.ic_close, keepOpen = true) {
                stop()
                toast(context, R.string.diagnostics_stopped)
            }
        } else {
            SheetItem(
                stringResource(R.string.diagnostics_start),
                icon = R.drawable.ic_add_circle,
                keepOpen = true
            ) {
                if (starting) return@SheetItem
                starting = true
                Diagnostics.start(context) { started ->
                    starting = false
                    val next = started ?: Diagnostics.capture(context)
                    val isRunning = next != null
                    currentOnRecordingChanged(isRunning)
                    if (!active) return@start
                    capture = next
                    if (isRunning) toast(context, R.string.diagnostics_started)
                }
            }
        }
    }
}

/** The report as it will be sent, to read before it goes. */
@Composable
internal fun SheetScope.ReportPreviewBody(
    text: String,
    buildReport: BuildReport,
) {
    val context = LocalContext.current
    // The actions come first: a long log would push them out of reach.
    Group {
        SheetItem(stringResource(R.string.diagnostics_share), icon = R.drawable.ic_share) {
            shareReport(context, buildReport)
        }
        SheetItem(stringResource(R.string.diagnostics_copy), icon = R.drawable.ic_copy) {
            copyReport(context, buildReport)
        }
    }
    Column(Modifier.padding(top = 12.dp)) {
        Text(
            stringResource(R.string.diagnostics_preview_hint),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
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
private fun elapsed(capture: Diagnostics.Capture): String {
    val seconds = ((System.currentTimeMillis() - capture.startedAt) / 1_000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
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
    "https://github.com/leizhiyuan/rexpocket/issues/new?title=RexPocket%20${BuildConfig.VERSION_NAME}%3A%20"
