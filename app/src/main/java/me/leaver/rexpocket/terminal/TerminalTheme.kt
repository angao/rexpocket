package me.leaver.rexpocket.terminal

/** The colours the app gives a terminal; ARGB. Every palette entry stays the program's own. */
internal data class TerminalTheme(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val selection: Int,
)

/** Cursor defaults and override policy applied to a terminal session and its view. */
internal data class TerminalCursorConfig(
    val style: Int = TerminalFrame.CURSOR_BLOCK,
    val blink: Boolean = false,
    val forceStyle: Boolean = false,
)
