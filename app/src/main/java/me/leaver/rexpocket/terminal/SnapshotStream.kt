package me.leaver.rexpocket.terminal

import java.io.Closeable

/**
 * Incremental decoder for a single Rex `GHOSTSNP` snapshot.
 *
 * Snapshot pieces are fed as they arrive over the stream:
 * 1. Once `TAG_READY` arrives ([feed] returns [SCREEN_IN] or [WHOLE]), [ready] returns a live
 *    [TerminalSession] carrying the active screen and VT state immediately.
 * 2. Once `TAG_FINISH` arrives ([feed] returns [WHOLE]), [history] restores scrollback pages in
 *    small batches behind the live screen so rendering and input stay responsive.
 * 3. If the snapshot exceeds [maxBytes], the decoder is freed immediately and any screen already
 *    restored is kept without scrollback so oversized panes never OOM the app.
 *
 * All native calls on the decoder and the terminal it restores share [lock], and closing the
 * terminal frees any still-active decoder first so native memory is never accessed after free.
 *
 * Callers must not locally resize the terminal returned by [ready] until scrollback restoration
 * finishes (or [close] is called); [remoteSized] defaults to `true` so Rex-streamed panes defer
 * emulator resizes to in-band server barriers that arrive strictly after `TAG_FINISH`.
 */
internal open class SnapshotStream(
    private val maxBytes: Long = MAX_BYTES,
    private val remoteSized: Boolean = true,
) : Closeable {
    private val lock = Any()
    private var decoder: Long = GhosttyVt.nativeDecoderNew()
    private var target: TerminalSession? = null
    private var screenReady: Boolean = false
    private var received: Long = 0L

    /** Feeds the next chunk of snapshot bytes. Returns [MORE_TO_COME], [SCREEN_IN], [WHOLE], [NOT_A_SNAPSHOT], or [OVER_BUDGET]. */
    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int = synchronized(lock) {
        val handle = decoder
        if (handle == 0L) return NOT_A_SNAPSHOT
        if (offset < 0 || length < 0 || offset > bytes.size || length > bytes.size - offset) {
            closeAndDetachLocked()
            return NOT_A_SNAPSHOT
        }
        if (length == 0) {
            return GhosttyVt.nativeDecoderFeed(handle, bytes, offset, 0)
        }
        if (length.toLong() > maxBytes - received) {
            closeAndDetachLocked()
            return OVER_BUDGET
        }
        received += length
        val result = GhosttyVt.nativeDecoderFeed(handle, bytes, offset, length)
        if (result == SCREEN_IN || result == WHOLE) {
            screenReady = true
        } else if (result == NOT_A_SNAPSHOT) {
            closeAndDetachLocked()
        }
        result
    }

    /** Returns the terminal restored through `TAG_READY`, or null before READY arrives or on failure. */
    fun ready(): TerminalSession? = synchronized(lock) {
        val handle = decoder
        if (handle == 0L || !screenReady || target != null) return null
        val terminal = GhosttyVt.nativeDecoderReady(handle)
        if (terminal == 0L) {
            closeDecoderLocked()
            return null
        }
        TerminalSession.restored(terminal, remoteSized = remoteSized, decoder = this, lock = lock)
            .also { target = it }
    }

    /**
     * Restores up to [maxPages] scrollback pages into the terminal returned by [ready].
     * Returns the number of rows added (>= 0), [HISTORY_DONE], or [HISTORY_FAILED].
     */
    fun history(maxPages: Int = PAGES_PER_CALL): Int {
        var session: TerminalSession? = null
        val rows = synchronized(lock) {
            val handle = decoder
            if (handle == 0L) return HISTORY_DONE
            val restored = target
            when {
                restored == null -> {
                    closeDecoderLocked()
                    HISTORY_FAILED
                }

                restored.isClosedLocked() -> {
                    closeDecoderLocked()
                    HISTORY_DONE
                }

                else -> {
                    val result = GhosttyVt.nativeDecoderNext(handle, maxPages)
                    if (result < 0) {
                        closeAndDetachLocked()
                    } else {
                        restored.markChangedLocked()
                        session = restored
                    }
                    result
                }
            }
        }
        session?.notifyChanged()
        return rows
    }

    override fun close() = synchronized(lock) {
        closeAndDetachLocked()
    }

    private fun closeAndDetachLocked() {
        val session = target
        closeDecoderLocked()
        session?.detachHistoryLocked()
    }

    /** Releases the native decoder while holding [lock]; safe to call more than once. */
    internal fun closeDecoderLocked() {
        val handle = decoder
        decoder = 0L
        target = null
        screenReady = false
        if (handle != 0L) GhosttyVt.nativeDecoderFree(handle)
    }

    companion object {
        const val MORE_TO_COME = 0
        const val SCREEN_IN = 1
        const val WHOLE = 2
        const val NOT_A_SNAPSHOT = -1
        const val OVER_BUDGET = -3

        const val HISTORY_DONE = -1
        const val HISTORY_FAILED = -2

        /** Safety cap for buffered snapshot bytes before dropping scrollback to avoid OOM. */
        const val MAX_BYTES = 48L * 1024 * 1024

        /** History pages decoded per batch between coroutine yields. */
        const val PAGES_PER_CALL = 16
    }
}
