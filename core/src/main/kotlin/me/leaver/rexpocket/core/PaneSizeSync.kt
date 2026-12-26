package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tracks the phone's terminal grid dimensions and pushes resize RPCs for a single ownership span.
 */
internal class PaneSizeSync {
    private val target = MutableStateFlow<TermSize?>(null)

    fun update(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        target.value = TermSize(
            cols.coerceIn(20, 400),
            rows.coerceIn(4, 200),
            cellWidthPx.coerceIn(1, 128),
            cellHeightPx.coerceIn(1, 128),
        )
    }

    /**
     * Syncs [target] to the active owned pane until cancelled. Each call starts with an empty
     * applied size so every ownership span pushes the current size once, then follows changes.
     */
    suspend fun sync(sendResize: suspend (TermSize) -> Unit) {
        var applied: TermSize? = null
        var retryDelayMs = RESIZE_RETRY_MS
        while (true) {
            val size = target.value ?: target.filterNotNull().first()
            if (size == applied) {
                target.first { it != null && it != applied }
                continue
            }
            try {
                sendResize(size)
                applied = size
                retryDelayMs = RESIZE_RETRY_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is RexCallException && e.code in PERMANENT_ERROR_CODES) {
                    // Do not spin against a permanent error; retry on the next size change or ownership span.
                    applied = size
                    retryDelayMs = RESIZE_RETRY_MS
                } else {
                    val waited = retryDelayMs
                    retryDelayMs = (retryDelayMs * 2L).coerceAtMost(MAX_RETRY_MS)
                    if (withTimeoutOrNull(waited.milliseconds) { target.first { it != null && it != size } } != null) {
                        retryDelayMs = RESIZE_RETRY_MS
                    }
                }
            }
        }
    }

    private companion object {
        /** Wait before a resize Rex turned down is sent again. */
        const val RESIZE_RETRY_MS = 1_000L
        const val MAX_RETRY_MS = 8_000L
        val PERMANENT_ERROR_CODES = setOf("unsupported", "method_not_found", "not_found", "bad_request")
    }
}
