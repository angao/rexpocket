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

    private class AttemptRef(
        val epoch: Long,
        val session: PocketSession,
        val target: TerminalTarget,
        val name: String,
    )

    private sealed interface Slot {
        data object Idle : Slot
        data class Staging(val ref: AttemptRef, val job: Job) : Slot
        data class Running(
            val ref: AttemptRef,
            val file: File,
            val job: Job,
            val halfClosed: AtomicBoolean = AtomicBoolean(false),
        ) : Slot
        data class Settled(val ref: AttemptRef, val file: File?) : Slot
    }

    private var slot: Slot = Slot.Idle

    private fun setState(next: Slot, status: UploadStatus?) {
        slot = next
        _upload.value = status
    }

    private fun currentRef(): AttemptRef? = when (val s = slot) {
        Slot.Idle -> null
        is Slot.Staging -> s.ref
        is Slot.Running -> s.ref
        is Slot.Settled -> s.ref
    }

    fun attach(epoch: Long, target: TerminalTarget?, uri: Uri) {
        if (!isCurrentTarget(epoch, target) || target == null) return
        val s = currentSession() ?: return
        if (s.state.value.phase != Phase.Live) return
        if (_upload.value?.running == true) return
        clear()
        val name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
        val ref = AttemptRef(epoch, s, target, name)
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            val staged = try {
                stageUpload(app, uri)
            } catch (e: CancellationException) {
                if (currentRef() === ref) setState(Slot.Idle, null)
                throw e
            } catch (e: Exception) {
                if (isCurrentUpload(ref)) {
                    setState(
                        Slot.Settled(ref, file = null),
                        UploadStatus(
                            ref.name,
                            UploadPhase.Failed,
                            error = e.message ?: "Could not read this file",
                            retryable = false,
                        ),
                    )
                } else if (currentRef() === ref) {
                    setState(Slot.Idle, null)
                }
                return@launch
            }
            if (!isCurrentUpload(ref)) {
                if (currentRef() === ref) setState(Slot.Idle, null)
                withContext(NonCancellable + Dispatchers.IO) { staged.file.delete() }
                return@launch
            }
            val readyRef = AttemptRef(epoch, s, target, staged.name)
            val halfClosed = AtomicBoolean(false)
            setState(
                Slot.Running(readyRef, staged.file, job, halfClosed),
                UploadStatus(readyRef.name, UploadPhase.Preparing),
            )
            runUpload(readyRef, staged.file, halfClosed)
        }
        setState(Slot.Staging(ref, job), UploadStatus(name, UploadPhase.Preparing))
        job.start()
    }

    private fun isCurrentTerminal(epoch: Long): Boolean {
        val ui = terminalUi.value
        return ui.epoch == epoch && ui.route == Route.Term
    }

    // A reconnect temporarily clears the live view, but does not change the selected terminal.
    // Uploads have a separate connection; keep their outcome even if the control link is down.
    // A real selection change increments the epoch and retires the attempt.
    private fun isCurrentUpload(ref: AttemptRef): Boolean {
        val ui = terminalUi.value
        return currentRef() === ref && currentSession() === ref.session &&
            ui.epoch == ref.epoch && ui.route == Route.Term && ui.hostId == ref.target.hostId &&
            ui.pane == (ref.target.sessionId to ref.target.blockId)
    }

    /** Sends again only to the original pane, and never after an uncertain half-close. */
    fun retry(epoch: Long, target: TerminalTarget?) {
        if (!isCurrentTarget(epoch, target)) return
        val settled = slot as? Slot.Settled ?: return
        val file = settled.file ?: return
        val old = settled.ref
        if (old.session.state.value.phase != Phase.Live) return
        if (!isCurrentUpload(old) ||
            _upload.value?.phase != UploadPhase.Failed || _upload.value?.retryable != true) return
        val nextRef = AttemptRef(epoch, old.session, old.target, old.name)
        val halfClosed = AtomicBoolean(false)
        val job = scope.launch(start = CoroutineStart.LAZY) { runUpload(nextRef, file, halfClosed) }
        setState(
            Slot.Running(nextRef, file, job, halfClosed),
            UploadStatus(nextRef.name, UploadPhase.Preparing),
        )
        job.start()
    }

    private fun canControlUpload(epoch: Long, target: TerminalTarget?): Boolean =
        isCurrentTarget(epoch, target) ||
            (isCurrentTerminal(epoch) && currentRef()?.let(::isCurrentUpload) == true)

    /** Cancel the captured attempt; late progress or failure must not write into a replacement. */
    fun cancel(epoch: Long, target: TerminalTarget?) {
        if (!canControlUpload(epoch, target)) return
        val current = _upload.value ?: return
        val old = slot
        val ref = currentRef()
        val wasHalfClosed = current.phase == UploadPhase.Finishing ||
            (old as? Slot.Running)?.halfClosed?.get() == true
        if (wasHalfClosed && ref != null) {
            setState(
                Slot.Settled(ref, file = null),
                current.copy(phase = UploadPhase.Uncertain, retryable = false),
            )
        } else {
            setState(Slot.Idle, null)
        }
        teardownSlot(old)
    }

    fun dismiss(epoch: Long, target: TerminalTarget?) {
        val current = _upload.value ?: return
        if (current.running) {
            cancel(epoch, target)
        } else if (isCurrentTerminal(epoch)) {
            clear()
        }
    }

    private suspend fun runUpload(ref: AttemptRef, file: File, halfClosed: AtomicBoolean) {
        if (!isCurrentUpload(ref)) {
            if (currentRef() === ref) {
                setState(Slot.Idle, null)
                teardown.launch { file.delete() }
            }
            return
        }
        try {
            val target = ref.target
            var finished = false
            ref.session.upload(
                file = file,
                name = ref.name,
                sessionId = target.sessionId,
                blockId = target.blockId,
                onHalfClosed = { halfClosed.set(true) },
            ).collect { progress ->
                if (!isCurrentUpload(ref)) return@collect
                _upload.value = UploadStatus(
                    ref.name,
                    progress.phase,
                    progress.sent,
                    progress.total,
                    progress.error,
                    retryable = progress.phase == UploadPhase.Failed,
                )
                if (progress.phase == UploadPhase.Done) finished = true
            }
            if (isCurrentUpload(ref)) {
                val keepForRetry = _upload.value?.let { it.phase == UploadPhase.Failed && it.retryable } == true
                slot = Slot.Settled(ref, if (keepForRetry) file else null)
                if (!keepForRetry) teardown.launch { file.delete() }
            }
            if (finished) {
                delay(UPLOAD_DONE_DELAY)
                if (isCurrentUpload(ref) && _upload.value?.phase == UploadPhase.Done) clear()
            }
        } catch (e: CancellationException) {
            if ((slot as? Slot.Running)?.ref === ref) {
                val current = _upload.value
                if (isCurrentUpload(ref) && current != null &&
                    (current.phase == UploadPhase.Finishing || halfClosed.get())
                ) {
                    setState(
                        Slot.Settled(ref, file = null),
                        current.copy(phase = UploadPhase.Uncertain, retryable = false),
                    )
                } else {
                    setState(Slot.Idle, null)
                }
                teardown.launch { file.delete() }
            }
            throw e
        } catch (e: Exception) {
            if (isCurrentUpload(ref)) {
                teardown.launch { file.delete() }
                // An unexpected transport exception does not prove the server rejected the upload.
                setState(
                    Slot.Settled(ref, file = null),
                    UploadStatus(
                        ref.name,
                        UploadPhase.Uncertain,
                        error = e.message ?: "Upload outcome unknown",
                        retryable = false,
                    ),
                )
            }
        }
    }

    fun clear() {
        val old = slot
        setState(Slot.Idle, null)
        teardownSlot(old)
    }

    private fun teardownSlot(old: Slot) {
        when (old) {
            Slot.Idle -> Unit
            is Slot.Staging -> old.job.cancel()
            is Slot.Running -> {
                old.job.cancel()
                teardown.launch {
                    old.job.join()
                    old.file.delete()
                }
            }
            is Slot.Settled -> old.file?.let { f -> teardown.launch { f.delete() } }
        }
    }

    private companion object {
        val UPLOAD_DONE_DELAY = 1_500.milliseconds
    }
}
