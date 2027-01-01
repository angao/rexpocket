package me.leaver.rexpocket.terminal

/**
 * The official libghostty-vt, through native/ghostty/jni.c. A handle is one terminal; it is not
 * thread-safe, so [TerminalSession] serializes every call made with it.
 */
internal object GhosttyVt {
    init {
        System.loadLibrary("ghostty_jni")
    }

    /** 0 when the terminal could not be made. */
    @JvmStatic
    external fun nativeCreate(columns: Int, rows: Int): Long

    /** Streaming `GHOSTSNP` snapshot decoder handle; 0 on failure. */
    @JvmStatic
    external fun nativeDecoderNew(): Long

    /** Feeds snapshot bytes into [handle]: 0=more, 1=ready, 2=complete, -1=invalid. */
    @JvmStatic
    external fun nativeDecoderFeed(handle: Long, bytes: ByteArray, offset: Int, length: Int): Int

    /** Restores the active screen once READY has arrived; returns a terminal handle or 0. */
    @JvmStatic
    external fun nativeDecoderReady(handle: Long): Long

    /** Restores up to [maxPages] scrollback pages: rows added, -1=done, -2=failed. */
    @JvmStatic
    external fun nativeDecoderNext(handle: Long, maxPages: Int): Int

    /** Frees a snapshot decoder without freeing any terminal returned by [nativeDecoderReady]. */
    @JvmStatic
    external fun nativeDecoderFree(handle: Long)

    @JvmStatic
    external fun nativeFree(handle: Long)

    /** Bridge invoked synchronously during [nativeWrite] for program-initiated clipboard access. */
    interface ClipboardBridge {
        fun onWrite(data: ByteArray)
        fun onRead(listOnly: Boolean): ByteArray?
        fun onReply(bytes: ByteArray)
    }

    @JvmStatic
    external fun nativeWrite(handle: Long, data: ByteArray, offset: Int, length: Int, clipboard: ClipboardBridge?)

    @JvmStatic
    external fun nativeResize(handle: Long, columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int)

    /** [which] is [COLOR_FOREGROUND] or [COLOR_BACKGROUND]; the alpha of [argb] is ignored. */
    @JvmStatic
    external fun nativeSetColor(handle: Long, which: Int, argb: Int)

    /** Sets default palette entries `0 until argb.size` (ARGB, alpha ignored); null or empty resets to built-in defaults. */
    @JvmStatic
    external fun nativeSetPalette(handle: Long, argb: IntArray?)

    /** Sets the default cursor shape ([TerminalFrame.CURSOR_BAR], etc.) and blink used when the program has not overridden them. */
    @JvmStatic
    external fun nativeSetCursorDefaults(handle: Long, style: Int, blink: Boolean)

    /** Rows towards the newer output when positive. */
    @JvmStatic
    external fun nativeScroll(handle: Long, lines: Int)

    @JvmStatic
    external fun nativeScrollToBottom(handle: Long)

    /** Scrolls by [delta] OSC 133 prompts relative to the viewport top (negative = previous). */
    @JvmStatic
    external fun nativeScrollPrompt(handle: Long, delta: Int)

    /** Encodes DEC 1004 focus report (CSI I / CSI O) when enabled, or null otherwise. */
    @JvmStatic
    external fun nativeFocus(handle: Long, gained: Boolean): ByteArray?

    /**
     * Packs the viewport (or delta when [forceFull] is false) into caller-owned direct [out]
     * (native byte order). Returns word count written, negative `-neededWords` if [out] is too
     * small (staged until the next call under the same lock), or 0 on error.
     */
    @JvmStatic
    external fun nativeFrame(handle: Long, forceFull: Boolean, out: java.nio.ByteBuffer?): Int

    /** What the program reads for a wheel step over a cell, or null/empty if it asked for no mouse. */
    @JvmStatic
    external fun nativeWheel(
        handle: Long,
        down: Boolean,
        column: Int,
        row: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ): ByteArray?

    @JvmStatic
    external fun nativeClick(handle: Long, column: Int, row: Int, cellWidthPx: Int, cellHeightPx: Int): ByteArray?

    /** Encodes a left-button press, motion, or release event for mouse-tracking programs. */
    @JvmStatic
    external fun nativeMouseEvent(
        handle: Long,
        action: Int,
        column: Int,
        row: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ): ByteArray?

    /** What the program reads for an Android key, in its current modes; null if the key is not one it encodes. */
    @JvmStatic
    external fun nativeKey(handle: Long, keyCode: Int, repeat: Boolean, metaState: Int, text: ByteArray?): ByteArray?

    /**
     * Copies a stored Kitty image's raw pixel bytes into a standalone native buffer so the caller
     * can release [TerminalSession]'s lock before allocating and swizzling. Returns 0 when absent,
     * incomplete, or on OOM, and [IMAGE_REJECTED] (`-1L`) when above `MAX_IMAGE_PIXELS`.
     */
    @JvmStatic
    external fun nativeImageCopy(handle: Long, imageId: Int): Long

    /**
     * Converts a raw buffer returned by [nativeImageCopy] into ARGB pixels (`width * height`),
     * writing `[width, height]` into [outDims], and unconditionally frees [rawHandle].
     */
    @JvmStatic
    external fun nativeImageToArgb(rawHandle: Long, outDims: IntArray): IntArray?

    /**
     * libghostty-vt has no PNG decoder of its own, so jni.c lends it this one, Android's, for the
     * Kitty images programs send as PNG. Called from native code while a terminal is being written
     * to: `[width, height, ARGB...]`, or null when the bytes are not an image it can read.
     */
    @JvmStatic
    fun decodePng(png: ByteArray): IntArray? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        val outWidth = bounds.outWidth
        val outHeight = bounds.outHeight
        // The same ceiling libghostty puts on a decoded image, checked BEFORE decoding pixels.
        if (outWidth <= 0 || outHeight <= 0 || outWidth.toLong() * outHeight > MAX_IMAGE_PIXELS) return null
        val opts = android.graphics.BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            inPremultiplied = false
            inScaled = false
        }
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, opts) ?: return null
        return try {
            val width = bitmap.width
            val height = bitmap.height
            val out = IntArray(2 + width * height)
            out[0] = width
            out[1] = height
            bitmap.getPixels(out, 2, width, 0, 0, width, height)
            out
        } finally {
            bitmap.recycle()
        }
    }

    /** 4 MP (16 MB RGBA) cap aligned with nativeFrame and the 32 MB bitmap cache. */
    private const val MAX_IMAGE_PIXELS = 4L * 1000 * 1000

    /** The OSC 8 link on a viewport cell, UTF-8, or null. */
    @JvmStatic
    external fun nativeHyperlinkAt(handle: Long, column: Int, row: Int): ByteArray?

    /** Plain UTF-8 text formatted across screen coordinates (scrollback + active), unwrapped and trimmed. */
    @JvmStatic
    external fun nativeFormatSelection(
        handle: Long,
        startColumn: Int,
        startRow: Int,
        endColumn: Int,
        endRow: Int,
    ): ByteArray?

    /** OSC 133 command output bounds `[startCol, startRow, endCol, endRow]` for a screen coordinate, or null. */
    @JvmStatic
    external fun nativeSelectOutput(handle: Long, column: Int, screenRow: Int): IntArray?

    const val COLOR_FOREGROUND = 0
    const val COLOR_BACKGROUND = 1

    // Matches RP_MOUSE_* in native/ghostty/shim.h.
    const val MOUSE_ACTION_PRESS = 0
    const val MOUSE_ACTION_RELEASE = 1
    const val MOUSE_ACTION_MOTION = 2
}
