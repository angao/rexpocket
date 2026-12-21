package me.leaver.rexpocket.terminal

/** The colours the app gives a terminal; ARGB. An empty [palette] keeps libghostty's built-in palette. */
internal data class TerminalTheme(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val selection: Int,
    val cursorText: Int = background,
    val selectionForeground: Int = foreground,
    val palette: List<Int> = emptyList(),
)

/** Cursor defaults and override policy applied to a terminal session and its view. */
internal data class TerminalCursorConfig(
    val style: Int = TerminalFrame.CURSOR_BLOCK,
    val blink: Boolean = false,
    val forceStyle: Boolean = false,
)
