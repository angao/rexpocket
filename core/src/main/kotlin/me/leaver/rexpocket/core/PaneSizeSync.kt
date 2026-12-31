package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * Tracks the phone's terminal grid dimensions and pushes resize RPCs for a single ownership span.
 */
internal class PaneSizeSync {
    private val target = MutableStateFlow<TermSize?>(null)

    val current: TermSize? get() = target.value

    fun update(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        val c = cols.coerceIn(20, 400)
        val r = rows.coerceIn(4, 200)
        val cw = cellWidthPx.coerceIn(1, 128)
        val ch = cellHeightPx.coerceIn(1, 128)
        val cur = target.value
        if (cur != null && cur.cols == c && cur.rows == r && cur.cellWidthPx == cw && cur.cellHeightPx == ch) return
        target.value = TermSize(c, r, cw, ch)
    }

    /**
     * Syncs [target] to the active owned pane until cancelled. Each call starts with an empty
     * applied size so every ownership span pushes the current size once, then follows changes.
     */
    suspend fun sync(sendResize: suspend (TermSize) -> Unit) {
        var applied: TermSize? = null
        var retryDelayMs = RESIZE_RETRY_MS
        while (true) {
            val size = target.value?.takeIf { it != applied }
                ?: target.first { it != null && it != applied }!!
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
