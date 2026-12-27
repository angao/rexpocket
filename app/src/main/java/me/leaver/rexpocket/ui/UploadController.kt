package me.leaver.rexpocket.ui

import android.app.Application
import android.net.Uri
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.UploadPhase

/**
 * Coordinates staging, uploading, retrying, and cleaning up files sent to the shown terminal pane.
 */
internal class UploadController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val teardown: CoroutineScope,
    private val terminalUi: StateFlow<TerminalUi>,
    private val isCurrentTarget: (Long, TerminalTarget?) -> Boolean,
    private val currentSession: () -> PocketSession?,
) {
    private val _upload = MutableStateFlow<UploadStatus?>(null)
    val upload: StateFlow<UploadStatus?> = _upload

    private class Attempt(
        val epoch: Long,
        val session: PocketSession,
        val target: TerminalTarget,
        var name: String,
    ) {
        var file: File? = null
        var job: Job? = null
        val halfClosed = AtomicBoolean(false)
    }

    private var active: Attempt? = null

    private fun setState(next: Attempt?, status: UploadStatus?) {
        active = next
        _upload.value = status
    }

    fun attach(epoch: Long, target: TerminalTarget?, uri: Uri) {
        if (!isCurrentTarget(epoch, target) || target == null) return
        val s = currentSession() ?: return
        if (s.state.value.phase != Phase.Live) return
        if (_upload.value?.running == true) return
        clear()
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
        val attempt = Attempt(epoch, s, target, name)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val staged = try {
                stageUpload(app, uri)
            } catch (e: CancellationException) {
                if (active === attempt) setState(null, null)
                throw e
            } catch (e: Exception) {
                if (isCurrentUpload(attempt)) {
                    attempt.job = null
                    _upload.value = UploadStatus(
                        attempt.name,
                        UploadPhase.Failed,
                        error = e.message ?: "Could not read this file",
                        retryable = false,
                    )
                } else if (active === attempt) {
                    setState(null, null)
                }
                return@launch
            }
            if (!isCurrentUpload(attempt)) {
                if (active === attempt) setState(null, null)
                withContext(NonCancellable + Dispatchers.IO) { staged.file.delete() }
                return@launch
            }
            attempt.name = staged.name
            attempt.file = staged.file
            _upload.value = UploadStatus(attempt.name, UploadPhase.Preparing)
            runUpload(attempt, staged.file)
        }
        attempt.job = job
        setState(attempt, UploadStatus(name, UploadPhase.Preparing))
        job.start()
    }

    private fun isCurrentTerminal(epoch: Long): Boolean {
        val ui = terminalUi.value
        return ui.epoch == epoch && ui.route == Route.Term
    }

    // A reconnect temporarily clears the live view, but does not change the selected terminal.
    // Uploads have a separate connection; keep their outcome even if the control link is down.
    // A real selection change increments the epoch and retires the attempt.
    private fun isCurrentUpload(attempt: Attempt): Boolean {
        val ui = terminalUi.value
        return active === attempt && currentSession() === attempt.session &&
            ui.epoch == attempt.epoch && ui.route == Route.Term && ui.hostId == attempt.target.hostId &&
            ui.pane == (attempt.target.sessionId to attempt.target.blockId)
    }

    /** Sends again only to the original pane, and never after an uncertain half-close. */
    fun retry(epoch: Long, target: TerminalTarget?) {
        if (!isCurrentTarget(epoch, target)) return
        val old = active ?: return
        if (old.job != null) return
        val file = old.file ?: return
        if (old.session.state.value.phase != Phase.Live) return
        if (!isCurrentUpload(old) ||
            _upload.value?.phase != UploadPhase.Failed || _upload.value?.retryable != true) return
        old.file = null
        val next = Attempt(epoch, old.session, old.target, old.name).also { it.file = file }
        val job = scope.launch(start = CoroutineStart.LAZY) { runUpload(next, file) }
        next.job = job
        setState(next, UploadStatus(next.name, UploadPhase.Preparing))
        job.start()
    }

    private fun canControlUpload(epoch: Long, target: TerminalTarget?): Boolean =
        isCurrentTarget(epoch, target) ||
            (isCurrentTerminal(epoch) && active?.let(::isCurrentUpload) == true)

    /** Cancel the captured attempt; late progress or failure must not write into a replacement. */
    fun cancel(epoch: Long, target: TerminalTarget?) {
        if (!canControlUpload(epoch, target)) return
        val current = _upload.value ?: return
        val old = active
        val wasHalfClosed = current.phase == UploadPhase.Finishing || old?.halfClosed?.get() == true
        if (wasHalfClosed && old != null) {
            setState(old, current.copy(phase = UploadPhase.Uncertain, retryable = false))
        } else {
            setState(null, null)
        }
        teardownAttempt(old)
    }

    fun dismiss(epoch: Long, target: TerminalTarget?) {
        val current = _upload.value ?: return
        if (current.running) {
            cancel(epoch, target)
        } else if (isCurrentTerminal(epoch)) {
            clear()
        }
    }

    private suspend fun runUpload(attempt: Attempt, file: File) {
        if (!isCurrentUpload(attempt)) {
            if (active === attempt) {
                attempt.job = null
                attempt.file = null
                setState(null, null)
                teardown.launch { file.delete() }
            }
            return
        }
        try {
            val target = attempt.target
            var finished = false
            attempt.session.upload(
                file = file,
                name = attempt.name,
                sessionId = target.sessionId,
                blockId = target.blockId,
                onHalfClosed = { attempt.halfClosed.set(true) },
            ).collect { progress ->
                if (!isCurrentUpload(attempt)) return@collect
                _upload.value = UploadStatus(
                    attempt.name,
                    progress.phase,
                    progress.sent,
                    progress.total,
                    progress.error,
                    retryable = progress.phase == UploadPhase.Failed,
                )
                if (progress.phase == UploadPhase.Done) finished = true
            }
            if (isCurrentUpload(attempt)) {
                val keepForRetry = _upload.value?.let { it.phase == UploadPhase.Failed && it.retryable } == true
                attempt.job = null
                if (!keepForRetry) {
                    attempt.file = null
                    teardown.launch { file.delete() }
                }
            }
            if (finished) {
                delay(UPLOAD_DONE_DELAY)
                if (isCurrentUpload(attempt) && _upload.value?.phase == UploadPhase.Done) clear()
            }
        } catch (e: CancellationException) {
            if (active === attempt && attempt.job != null) {
                val current = _upload.value
                attempt.job = null
                attempt.file = null
                if (isCurrentUpload(attempt) && current != null &&
                    (current.phase == UploadPhase.Finishing || attempt.halfClosed.get())
                ) {
                    _upload.value = current.copy(phase = UploadPhase.Uncertain, retryable = false)
                } else {
                    setState(null, null)
                }
                teardown.launch { file.delete() }
            }
            throw e
        } catch (e: Exception) {
            if (isCurrentUpload(attempt)) {
                attempt.job = null
                attempt.file = null
                teardown.launch { file.delete() }
                // An unexpected transport exception does not prove the server rejected the upload.
                _upload.value = UploadStatus(
                    attempt.name,
                    UploadPhase.Uncertain,
                    error = e.message ?: "Upload outcome unknown",
                    retryable = false,
                )
            }
        }
    }

    fun clear() {
        val old = active
        setState(null, null)
        teardownAttempt(old)
    }

    private fun teardownAttempt(old: Attempt?) {
        if (old == null) return
        val job = old.job
        val file = old.file
        old.job = null
        old.file = null
        job?.cancel()
        if (file != null) {
            teardown.launch {
                job?.join()
                file.delete()
            }
        }
    }

    private companion object {
        val UPLOAD_DONE_DELAY = 1_500.milliseconds
    }
}
