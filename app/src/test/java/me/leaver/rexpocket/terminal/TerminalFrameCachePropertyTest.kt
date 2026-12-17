package me.leaver.rexpocket.terminal

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Differential property test verifying that incremental dirty-row caching in nativeFrame()
 * produces cell-for-cell identical [TerminalFrame]s to a fresh full render across arbitrary VT
 * sequences, scrolling, resizes, alt-screen toggles, wrapping, wide chars, hyperlinks, and themes.
 */
class TerminalFrameCachePropertyTest {

    private sealed interface Step {
        data class Resize(val cols: Int, val rows: Int) : Step
        data class Theme(val theme: TerminalTheme) : Step
        data class Output(val bytes: ByteArray) : Step
    }

    @Test
    fun incrementalDirtyRowCacheMatchesFullRenderAcrossRandomVtTraces() {
        val rng = Random(20250201L)
        val fragments = listOf(
            "hello world\r\n",
            "\u001b[1;31mBOLD RED\u001b[0m ",
            "\u001b[48;5;236m\u001b[38;5;82m256color\u001b[0m",
            "\u001b[7minverse\u001b[0m",
            "\u001b[2K\roverwrite",
            "\u001b[1;1Htop-left",
            "\u001b[5;10Hmid",
            "\u001b[2J\u001b[H",
            "\u001b[?1049hALT SCREEN\r\nline2",
            "\u001b[?1049l",
            "中文宽字符🎉",
            "\u001b]8;;https://example.com\u0007link\u001b]8;;\u0007",
            "\u001b[4:1mS\u001b[4:2mD\u001b[4:3;58;2;255;0;128mC\u001b[4:4;58;5;196m.\u001b[4:5m-\u001b[0m",
            "\u001b[53mover\u001b[5mblink\u001b[25;55mplain",
            "\u001b]10;#aabbcc\u0007\u001b]11;#112233\u0007",
            "a".repeat(95), // forces soft wrap
            "\b\b  \b\b",
            "\u001b[3A\u001b[K",
        )

        val incremental = requireNotNull(TerminalSession.create(40, 12))
        val history = ArrayList<Step>()
        try {
            repeat(60) { step ->
                when (rng.nextInt(10)) {
                    0 -> {
                        val c = rng.nextInt(20, 60)
                        val r = rng.nextInt(6, 20)
                        incremental.applyRemoteResize(c, r, 10, 20)
                        history += Step.Resize(c, r)
                    }
                    1 -> {
                        val fg = 0xFF000000.toInt() or rng.nextInt(0x1000000)
                        val bg = 0xFF000000.toInt() or rng.nextInt(0x1000000)
                        val palette = if (rng.nextBoolean()) {
                            List(16) { 0xFF000000.toInt() or rng.nextInt(0x1000000) }
                        } else {
                            emptyList()
                        }
                        val theme = TerminalTheme(bg, fg, 0xFF3366FF.toInt(), fg, palette = palette)
                        incremental.theme = theme
                        history += Step.Theme(theme)
                    }
                    else -> {
                        val bytes = fragments[rng.nextInt(fragments.size)].toByteArray(Charsets.UTF_8)
                        incremental.feedOutput(bytes)
                        history += Step.Output(bytes)
                    }
                }
                // Exercise dirty-row cache on EVERY step!
                val cachedFrame = requireNotNull(incremental.frame())

                // Every 5 steps, replay the exact same history into a fresh TerminalSession with NO prior frame.
                if (step % 5 == 4) {
                    val fresh = requireNotNull(TerminalSession.create(40, 12))
                    try {
                        for (entry in history) {
                            when (entry) {
                                is Step.Resize -> fresh.applyRemoteResize(entry.cols, entry.rows, 10, 20)
                                is Step.Theme -> fresh.theme = entry.theme
                                is Step.Output -> fresh.feedOutput(entry.bytes)
                            }
                        }
                        val refFrame = requireNotNull(fresh.frame())
                        assertFramesEquivalent("step=$step", refFrame, cachedFrame)
                    } finally {
                        fresh.close()
                    }
                }
            }
        } finally {
            incremental.close()
        }
    }

    private fun assertFramesEquivalent(ctx: String, expected: TerminalFrame, actual: TerminalFrame) {
        assertEquals("$ctx cols", expected.columns, actual.columns)
        assertEquals("$ctx rows", expected.rows, actual.rows)
        assertEquals("$ctx cursorX", expected.cursorX, actual.cursorX)
        assertEquals("$ctx cursorY", expected.cursorY, actual.cursorY)
        assertEquals("$ctx fg", expected.foreground, actual.foreground)
        assertEquals("$ctx bg", expected.background, actual.background)
        assertEquals("$ctx inputFlags", expected.inputFlags, actual.inputFlags)
        assertEquals("$ctx hasBlinkingCells", expected.hasBlinkingCells, actual.hasBlinkingCells)
        assertEquals("$ctx images", expected.images, actual.images)
        val styleMask = TerminalFrame.FLAG_BOLD or TerminalFrame.FLAG_ITALIC or TerminalFrame.FLAG_FAINT or
            TerminalFrame.FLAG_INVERSE or TerminalFrame.FLAG_INVISIBLE or TerminalFrame.FLAG_STRIKETHROUGH or
            TerminalFrame.FLAG_UNDERLINE or TerminalFrame.FLAG_FG_DEFAULT or TerminalFrame.FLAG_BG_DEFAULT or
            TerminalFrame.FLAG_OVERLINE or TerminalFrame.FLAG_BLINK or TerminalFrame.FLAG_HAS_UL_COLOR
        for (y in 0 until expected.rows) {
            assertEquals("$ctx row=$y wrapped", expected.wrapped(y), actual.wrapped(y))
            assertEquals("$ctx row=$y text", expected.rowText(y), actual.rowText(y))
            for (x in 0 until expected.columns) {
                val i = expected.index(x, y)
                val expRow = expected.row(y)
                val actRow = actual.row(y)
                assertEquals("$ctx ($x,$y) style", expRow.flags[x] and styleMask, actRow.flags[x] and styleMask)
                assertEquals("$ctx ($x,$y) fg", expRow.fg[x], actRow.fg[x])
                assertEquals("$ctx ($x,$y) bg", expRow.bg[x], actRow.bg[x])
                assertEquals("$ctx ($x,$y) ulStyle", expected.underlineStyle(i), actual.underlineStyle(i))
                assertEquals("$ctx ($x,$y) ulColor", expected.underlineColor(i, -1), actual.underlineColor(i, -1))
                assertEquals("$ctx ($x,$y) width", expected.width(i), actual.width(i))
                assertEquals("$ctx ($x,$y) link", expected.hasLink(i), actual.hasLink(i))
            }
        }
    }
}
