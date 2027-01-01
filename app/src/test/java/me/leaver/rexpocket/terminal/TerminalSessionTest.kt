package me.leaver.rexpocket.terminal

import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The real libghostty-vt, built for this computer by tools/build-ghostty.py --host, driven through
 * the same JNI the app uses.
 */
class TerminalSessionTest {
    private val sessions = mutableListOf<TerminalSession>()

    @After
    fun close() = sessions.forEach { it.close() }

    private fun terminal(columns: Int, rows: Int, vararg output: String): TerminalSession {
        val session = requireNotNull(TerminalSession.create(columns, rows)) { "no terminal" }
        sessions += session
        output.forEach { session.feedOutput(it.toByteArray()) }
        return session
    }

    private fun TerminalSession.frameOf(): TerminalFrame = requireNotNull(frame()) { "no frame" }

    private fun parseFrame(words: IntArray, previous: TerminalFrame? = null): TerminalFrame =
        TerminalFrame.parse(words, words.size, previous)

    private fun TerminalFrame.lines(): List<String> = (0 until rows).map { rowText(it).trimEnd() }

    @Test
    fun printedTextLandsOnTheGridAndMovesTheCursor() {
        val frame = terminal(20, 3, "hello\r\nworld").frameOf()

        assertEquals(listOf("hello", "world", ""), frame.lines())
        assertEquals(5, frame.cursorX)
        assertEquals(1, frame.cursorY)
    }

    @Test
    fun colourAndWeightComeBackResolved() {
        val frame = terminal(10, 1, "\u001b[1;38;2;12;200;90mG\u001b[0mx").frameOf()

        val row0 = frame.row(0)
        assertEquals(0xFF0CC85A.toInt(), row0.fg[0])
        assertTrue(row0.flags[0] and TerminalFrame.FLAG_BOLD != 0)
        assertEquals(0, row0.flags[1] and TerminalFrame.FLAG_BOLD)
    }

    @Test
    fun theAppsColoursReplaceTheDefaultsButNotTheProgramsOwn() {
        val session = terminal(10, 1, "a\u001b[31mb")
        session.theme = TerminalTheme(0xFF111111.toInt(), 0xFFFAFAF5.toInt(), 0xFF0000FF.toInt(), 0xFFCCCCCC.toInt())
        val frame = session.frameOf()

        assertEquals(0xFFFAFAF5.toInt(), frame.background)
        assertEquals(0xFF111111.toInt(), frame.row(0).fg[0])
        assertNotEquals(0xFF111111.toInt(), frame.row(0).fg[1])
    }

    @Test
    fun themePaletteOverridesAnsiColorsAndResetsToBuiltInDefaults() {
        // Cell 0: ANSI red (1), Cell 1: bright magenta (13), Cell 2: 24-bit truecolor.
        val session = terminal(10, 1, "\u001b[31mr\u001b[95mp\u001b[38;2;12;34;56mt")
        val baseline = session.frameOf()
        val defaultRed = baseline.row(0).fg[0]
        val defaultBrightMagenta = baseline.row(0).fg[1]
        val trueColor = 0xFF0C2238.toInt()
        assertEquals(trueColor, baseline.row(0).fg[2])

        val draculaPalette = listOf(
            0xFF21222C.toInt(), 0xFFFF5555.toInt(), 0xFF50FA7B.toInt(), 0xFFFFCB6B.toInt(),
            0xFF82AAFF.toInt(), 0xFFC792EA.toInt(), 0xFF8BE9FD.toInt(), 0xFFF8F8F2.toInt(),
            0xFF545454.toInt(), 0xFFFF6E6E.toInt(), 0xFF69FF94.toInt(), 0xFFFFCB6B.toInt(),
            0xFFD6ACFF.toInt(), 0xFFFF92DF.toInt(), 0xFFA4FFFF.toInt(), 0xFFF8F8F2.toInt(),
        )
        session.theme = TerminalTheme(
            foreground = 0xFFF8F8F2.toInt(),
            background = 0xFF212121.toInt(),
            cursor = 0xFFECEFF4.toInt(),
            selection = 0xFFF8F8F2.toInt(),
            cursorText = 0xFF282828.toInt(),
            selectionForeground = 0xFF545454.toInt(),
            palette = draculaPalette,
        )
        val themed = session.frameOf()
        assertEquals(0xFFFF5555.toInt(), themed.row(0).fg[0])
        assertEquals(0xFFFF92DF.toInt(), themed.row(0).fg[1])
        assertEquals(trueColor, themed.row(0).fg[2])

        // Switching to a theme without a custom palette restores libghostty's built-in palette.
        session.theme = TerminalTheme(0xFFF2F2F7.toInt(), 0xFF0A0A0B.toInt(), 0xFF0A84FF.toInt(), 0xFF2C2C2E.toInt())
        val reset = session.frameOf()
        assertEquals(defaultRed, reset.row(0).fg[0])
        assertEquals(defaultBrightMagenta, reset.row(0).fg[1])
        assertEquals(trueColor, reset.row(0).fg[2])
    }

    @Test
    fun paletteOnlyChangeRedrawsCellsAndPreservesOsc4Overrides() {
        val fg = 0xFFF8F8F2.toInt()
        val bg = 0xFF212121.toInt()
        val session = terminal(10, 1, "\u001b[31mr\u001b[32mg")
        session.theme = TerminalTheme(fg, bg, 0xFFECEFF4.toInt(), 0xFFF8F8F2.toInt())
        val initial = session.frameOf()
        assertNotEquals(0xFF50FA7B.toInt(), initial.row(0).fg[1])

        // Program overrides ANSI red (1) via OSC 4.
        session.feedOutput("\u001b]4;1;rgb:11/22/33\u0007".toByteArray())
        assertEquals(0xFF112233.toInt(), session.frameOf().row(0).fg[0])

        // Change ONLY palette (identical fg/bg): dirty.palette must redraw cells while preserving OSC 4.
        val palette = listOf(
            0xFF21222C.toInt(),
            0xFFFF5555.toInt(),
            0xFF50FA7B.toInt(),
            0xFFFFCB6B.toInt(),
        )
        session.theme = TerminalTheme(fg, bg, 0xFFECEFF4.toInt(), 0xFFF8F8F2.toInt(), palette = palette)
        val afterPalette = session.frameOf()
        assertEquals(0xFF112233.toInt(), afterPalette.row(0).fg[0])
        assertEquals(0xFF50FA7B.toInt(), afterPalette.row(0).fg[1])

        // Resetting OSC 4 on index 1 falls back to the theme's custom palette red.
        session.feedOutput("\u001b]104;1\u0007".toByteArray())
        assertEquals(0xFFFF5555.toInt(), session.frameOf().row(0).fg[0])
    }

    private fun assertNotEquals(unexpected: Int, actual: Int) = assertFalse("$actual", unexpected == actual)

    @Test
    fun aWideCharacterTakesTwoCellsAndSelectsAsOne() {
        val frame = terminal(10, 1, "你好a").frameOf()

        assertEquals(2, frame.row(0).width(0))
        assertEquals(0, frame.row(0).width(1))
        assertEquals("你好a", frame.rowText(0).trimEnd())

        // A finger on the tail of a wide character selects the character.
        val selection = TerminalSelection(frame, 1, 0)
        selection.word(frame)
        assertEquals("你好a", selection.text(frame))
    }

    @Test
    fun aSnapshotFromRexRestoresThePaneAndTheStreamAfterItContinuesIt() {
        val stream = javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes()
        // Real stream from a Rex server: its first 1260 bytes are the GHOSTSNP snapshot.
        val session = requireNotNull(restoreSnapshot(stream.copyOfRange(0, SNAPSHOT_BYTES))) { "did not restore" }
        sessions += session
        session.feedOutput(stream.copyOfRange(SNAPSHOT_BYTES, stream.size))
        val frame = session.frameOf()

        // The stream's Rex resize message, which the app's decoder takes out, would make this 93x31;
        // the app sizes the terminal itself, so the grid here is the snapshot's own.
        val text = frame.lines().joinToString("\n")
        assertTrue(text, text.contains("λ🦀"))
        assertTrue(text, text.contains("REPLY:during-gap"))
    }

    @Test
    fun aSnapshotThatIsNotOneDoesNotRestore() {
        assertNull(restoreSnapshot(ByteArray(64) { 7 }))
    }

    @Test
    fun linesTheTerminalWrappedRunTogetherWhenSelected() {
        val frame = terminal(5, 3, "abcdefgh").frameOf()

        assertTrue(frame.wrapped(0))
        assertFalse(frame.wrapped(1))
        val selection = TerminalSelection(frame, 0, 0)
        selection.all(frame)
        assertEquals("abcdefgh", selection.text(frame))
    }

    @Test
    fun linesTheProgramEndedKeepTheirBreaksAndLoseTheirTrailingSpaces() {
        // Four lines into three rows: the first has scrolled off, and the viewport is what is left.
        val frame = terminal(8, 3, "ab\r\ncd  \r\n\r\nef").frameOf()
        val selection = TerminalSelection(frame, 0, 0)
        selection.all(frame)

        assertEquals("cd\n\nef", selection.text(frame))
    }

    @Test
    fun aLinkPrintedAcrossWrappedRowsIsOneLinkWithoutItsTrailingPunctuation() {
        val frame = terminal(20, 4, "see https://example.com/a/b?q=1 (docs).").frameOf()

        assertEquals(TerminalLink.Web("https://example.com/a/b?q=1"), TerminalLinks.targetAt(frame, 5, 0))
        // The part of the address that wrapped onto the second row is still that address.
        assertEquals(TerminalLink.Web("https://example.com/a/b?q=1"), TerminalLinks.targetAt(frame, 3, 1))
        assertNull("plain text is not a link", TerminalLinks.targetAt(frame, 1, 0))
        assertNull("nor is what follows it", TerminalLinks.targetAt(frame, 12, 1))
        assertNull("nor is the full stop after the bracket", TerminalLinks.targetAt(frame, 18, 1))
    }

    @Test
    fun onlyWebAddressesAreOffered() {
        assertEquals("https://a.example/x", TerminalLinks.webUrl("https://a.example/x"))
        assertEquals("https://www.example.com", TerminalLinks.webUrl("www.example.com"))
        assertNull(TerminalLinks.webUrl("javascript:alert(1)"))
        assertNull(TerminalLinks.webUrl("file:///etc/passwd"))
        assertNull(TerminalLinks.webUrl("https://"))
    }

    @Test
    fun aLinkTheProgramSetIsFoundByItsCell() {
        val session = terminal(30, 2, "\u001b]8;;https://example.com/set\u001b\\click\u001b]8;;\u001b\\ here")
        val frame = session.frameOf()

        assertTrue(frame.row(0).hasLink(2))
        assertFalse(frame.row(0).hasLink(8))
        assertEquals("https://example.com/set", session.hyperlinkAt(2, 0))
        assertNull(session.hyperlinkAt(8, 0))
    }

    @Test
    fun markdownAndFileHyperlinksAreDetectedAndResolved() {
        val session = terminal(
            60,
            4,
            "read \u001b]8;;file:///tmp/my%20notes.md#L10-L20\u001b\\notes.md\u001b]8;;\u001b\\ and docs/plan.md:42 or foo.kt",
        )
        val frame = session.frameOf()

        assertEquals(
            TerminalLink.File("/tmp/my notes.md"),
            session.hyperlinkAt(6, 0)?.let(TerminalLinks::hyperlinkTarget),
        )
        assertEquals(TerminalLink.File("docs/plan.md"), TerminalLinks.targetAt(frame, 20, 0))
        assertNull("non-document source files stay word-selectable", TerminalLinks.targetAt(frame, 39, 0))
        val nested = terminal(60, 2, "open /Users/alice/docs/guide.md#L10 here").frameOf()
        assertEquals(TerminalLink.File("/Users/alice/docs/guide.md"), TerminalLinks.targetAt(nested, 18, 0))
        assertEquals("/work/repo/docs/plan.md", TerminalLinks.resolvePath("docs/plan.md:42", "/work/repo"))
        assertEquals("/docs/plan.md", TerminalLinks.resolvePath("docs/plan.md", "/"))
        assertEquals("/abs/README.md", TerminalLinks.resolvePath("/abs/README.md#L5", "/work/repo"))
        assertEquals("~/notes.md", TerminalLinks.resolvePath("~/notes.md", "/work/repo"))
    }

    @Test
    fun webTargetAtOpensWebUrlsOnlyAndRespectsCjkBoundaries() {
        val frame = terminal(
            80,
            3,
            "打开https://example.com/path?a=1，或者www.example.org/docs。\r\n" +
                "file:///tmp/notes.md docs/plan.md:42",
        ).frameOf()

        // Row 0: "打开" occupies columns 0..3 (2 wide chars), "https://..." starts at col 4.
        assertEquals(TerminalLink.Web("https://example.com/path?a=1"), TerminalLinks.webTargetAt(frame, 4, 0))
        assertEquals(TerminalLink.Web("https://example.com/path?a=1"), TerminalLinks.webTargetAt(frame, 31, 0))
        // CJK comma after the URL is excluded.
        assertNull(TerminalLinks.webTargetAt(frame, 32, 0))
        // "www.example.org/docs" after "或者" (cols 34..37) starts at col 38.
        assertEquals(TerminalLink.Web("https://www.example.org/docs"), TerminalLinks.webTargetAt(frame, 38, 0))
        // Row 1: file:// URIs and document paths are ignored on single-tap web detection.
        assertNull(TerminalLinks.webTargetAt(frame, 3, 1))
        assertNull(TerminalLinks.webTargetAt(frame, 25, 1))
        // Long-press targetAt still recognizes document paths.
        assertEquals(TerminalLink.File("docs/plan.md"), TerminalLinks.targetAt(frame, 25, 1))
    }

    @Test
    fun webUrlColumnsForRowMarksSingleAndWrappedWebUrlsOnly() {
        val frame = terminal(20, 4, "see https://example.com/a/b\r\ndocs/plan.md\r\nplain line").frameOf()

        val row0 = requireNotNull(TerminalLinks.webUrlColumnsForRow(frame, 0))
        assertFalse(row0[0])
        assertFalse(row0[3])
        assertTrue(row0[4])
        assertTrue(row0[19])

        // Continuation of the wrapped URL on row 1 ("com/a/b" -> cols 0..6).
        val row1 = requireNotNull(TerminalLinks.webUrlColumnsForRow(frame, 1))
        assertTrue(row1[0])
        assertTrue(row1[6])
        assertFalse(row1[7])

        // File path row and plain text row get no web URL underline mask.
        assertNull(TerminalLinks.webUrlColumnsForRow(frame, 2))
        assertNull(TerminalLinks.webUrlColumnsForRow(frame, 3))

        // Logical-line API returns both wrapped rows in one pass and null for wrapped plain prose.
        val logicalMasks = requireNotNull(TerminalLinks.webUrlColumnsForLogicalLine(frame, 0, 1))
        assertEquals(2, logicalMasks.size)
        assertArrayEquals(row0, logicalMasks[0])
        assertArrayEquals(row1, logicalMasks[1])
        val plainWrapped = terminal(10, 3, "abcdefghijklmnopqrst").frameOf()
        assertNull(TerminalLinks.webUrlColumnsForLogicalLine(plainWrapped, 0, 1))
    }

    @Test
    fun scrollingMovesTheViewportThroughTheHistoryAndBackToTheBottom() {
        val session = terminal(10, 3, (1..12).joinToString("\r\n") { "line$it" })
        assertTrue(session.frameOf().atBottom)
        assertEquals("line12", session.frameOf().rowText(2).trimEnd())

        session.scroll(-4)
        val back = session.frameOf()
        assertFalse(back.atBottom)
        assertEquals("line8", back.rowText(2).trimEnd())

        session.scrollToBottom()
        assertTrue(session.frameOf().atBottom)
    }

    @Test
    fun coalescedScrollAndScrollToBottomPreserveOrder() {
        val session = terminal(10, 3, (1..20).joinToString("\r\n") { "line$it" })
        session.frameOf()

        session.scroll(-100)
        session.scrollToBottom()
        val atBottom = session.frameOf()
        assertTrue(atBottom.atBottom)
        assertEquals("line20", atBottom.rowText(2).trimEnd())

        // Scroll up and flush so scrollToBottom() actually sets SCROLL_TO_BOTTOM_BIT before scroll(-4).
        session.scroll(-15)
        assertFalse(session.frameOf().atBottom)
        session.scrollToBottom()
        session.scroll(-4)
        val scrolledUp = session.frameOf()
        assertFalse(scrolledUp.atBottom)
        assertEquals("line16", scrolledUp.rowText(2).trimEnd())
    }

    @Test
    fun scrollingUpBeforeOutputKeepsViewportPinned() {
        val session = terminal(10, 3, (1..20).joinToString("\r\n") { "line$it" })
        session.frameOf()

        session.scroll(-5)
        session.feedOutput(("\r\n" + (21..25).joinToString("\r\n") { "line$it" }).toByteArray())
        val frame = session.frameOf()
        assertFalse(frame.atBottom)
        assertEquals(12, frame.scrollOffset)
        assertEquals("line15", frame.rowText(2).trimEnd())
    }

    @Test
    fun styledLinesAcrossScrollbackPagesKeepDistinctColors() {
        val totalLines = 1200
        val rows = 24
        val output = buildString(totalLines * 32) {
            for (i in 0 until totalLines) {
                val r = (i * 37) and 0xFF
                val g = (i * 73) and 0xFF
                val b = (i * 151) and 0xFF
                append("\u001b[38;2;").append(r).append(';').append(g).append(';').append(b).append('m')
                append("L").append(i.toString().padStart(4, '0'))
                if (i + 1 < totalLines) append("\r\n")
            }
        }
        val session = terminal(80, rows, output)
        var verified = 0
        var offset = 0
        while (offset < totalLines - rows) {
            val frame = session.frameOf()
            for (row in 0 until rows) {
                val text = frame.rowText(row).trimEnd()
                assertTrue("unexpected row text: $text", text.startsWith("L"))
                val idx = text.substring(1).toInt()
                val expected = (0xFF shl 24) or
                    (((idx * 37) and 0xFF) shl 16) or
                    (((idx * 73) and 0xFF) shl 8) or
                    ((idx * 151) and 0xFF)
                assertEquals("line $idx fg mismatch", expected, frame.row(row).fg[0])
                verified++
            }
            session.scroll(-rows)
            offset += rows
        }
        assertTrue("expected to verify many styled rows", verified >= 1000)
    }

    @Test
    fun modesTheProgramSetAreReported() {
        assertFalse(terminal(10, 3).frameOf().alternateScreen)
        val frame = terminal(10, 3, "\u001b[?1049h\u001b[?1000h").frameOf()

        assertTrue(frame.alternateScreen)
        assertTrue(frame.mouseTracking)
    }

    @Test
    fun cursorShapeIsTheProgramsChoice() {
        assertEquals(TerminalFrame.CURSOR_BAR, terminal(10, 3, "\u001b[6 q").frameOf().cursorStyle)
        assertEquals(TerminalFrame.CURSOR_UNDERLINE, terminal(10, 3, "\u001b[4 q").frameOf().cursorStyle)
    }

    @Test
    fun cursorDefaultsApplyWhenUnsetAndRestoreOnDecscusrReset() {
        val session = terminal(10, 3)
        session.cursorConfig = TerminalCursorConfig(style = TerminalFrame.CURSOR_BAR, blink = true)
        val initial = session.frameOf()
        assertEquals(TerminalFrame.CURSOR_BAR, initial.cursorStyle)
        assertTrue(initial.cursorBlinking)

        // Program explicitly sets steady underline (DECSCUSR 4).
        session.feedOutput("\u001b[4 q".toByteArray())
        val overridden = session.frameOf()
        assertEquals(TerminalFrame.CURSOR_UNDERLINE, overridden.cursorStyle)
        assertFalse(overridden.cursorBlinking)

        // Updating defaults does not clobber an explicit DECSCUSR style until the program resets it.
        session.cursorConfig = TerminalCursorConfig(style = TerminalFrame.CURSOR_BLOCK, blink = true)
        val stillOverridden = session.frameOf()
        assertEquals(TerminalFrame.CURSOR_UNDERLINE, stillOverridden.cursorStyle)
        assertFalse(stillOverridden.cursorBlinking)

        // DECSCUSR reset (CSI 0 q) restores the configured defaults.
        session.feedOutput("\u001b[0 q".toByteArray())
        val restored = session.frameOf()
        assertEquals(TerminalFrame.CURSOR_BLOCK, restored.cursorStyle)
        assertTrue(restored.cursorBlinking)
    }

    @Test
    fun forceCursorStyleOverridesRemoteStyleAndBlink() {
        val soft = TerminalCursorConfig(style = TerminalFrame.CURSOR_BAR, blink = true, forceStyle = false)
        assertEquals(TerminalFrame.CURSOR_UNDERLINE, effectiveCursorStyle(TerminalFrame.CURSOR_UNDERLINE, soft))
        assertFalse(effectiveCursorBlinking(false, soft))

        val forced = soft.copy(forceStyle = true)
        assertEquals(TerminalFrame.CURSOR_BAR, effectiveCursorStyle(TerminalFrame.CURSOR_UNDERLINE, forced))
        assertTrue(effectiveCursorBlinking(false, forced))
    }

    @Test
    fun restoredRexSnapshotAppliesCursorDefaults() {
        val stream = javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes()
        val session = requireNotNull(restoreSnapshot(stream.copyOfRange(0, SNAPSHOT_BYTES))) { "did not restore" }
        sessions += session

        session.cursorConfig = TerminalCursorConfig(style = TerminalFrame.CURSOR_UNDERLINE, blink = true)
        val frame = session.frameOf()
        assertEquals(TerminalFrame.CURSOR_UNDERLINE, frame.cursorStyle)
        assertTrue(frame.cursorBlinking)
    }

    @Test
    fun resizingReflowsTheEmulator() {
        val session = terminal(10, 3, "abcdefghij")
        session.applyRemoteResize(5, 3, 8, 16)

        assertEquals(5, session.frameOf().columns)
        assertEquals("abcde", session.frameOf().rowText(0))
    }

    @Test
    fun keysAreEncodedInTheModesTheProgramSet() {
        val plain = terminal(10, 3)
        assertArrayEquals("\r".toByteArray(), plain.encodeKey(KeyEvent.KEYCODE_ENTER, false, 0, null))
        assertArrayEquals("\u007f".toByteArray(), plain.encodeKey(KeyEvent.KEYCODE_DEL, false, 0, null))
        assertArrayEquals("\u001b[A".toByteArray(), plain.encodeKey(KeyEvent.KEYCODE_DPAD_UP, false, 0, null))
        assertArrayEquals("a".toByteArray(), plain.encodeKey(KeyEvent.KEYCODE_A, false, 0, "a"))
        assertArrayEquals(
            "\u0003".toByteArray(),
            plain.encodeKey(KeyEvent.KEYCODE_C, false, KeyEvent.META_CTRL_ON, "c"),
        )
        assertArrayEquals(
            "\u001bb".toByteArray(),
            plain.encodeKey(KeyEvent.KEYCODE_B, false, KeyEvent.META_ALT_ON, "b"),
        )

        val application = terminal(10, 3, "\u001b[?1h")
        assertArrayEquals("\u001bOA".toByteArray(), application.encodeKey(KeyEvent.KEYCODE_DPAD_UP, false, 0, null))
    }

    @Test
    fun aKeyTheTerminalDoesNotNameIsLeftToTheCaller() {
        assertNull(terminal(10, 3).encodeKey(KeyEvent.KEYCODE_SHIFT_LEFT, false, 0, null))
    }

    @Test
    fun keyTextEncodesSupplementaryPairsAndReplacesUnpairedSurrogates() {
        val plain = terminal(10, 3)
        // Standard 4-byte RFC-3629 UTF-8 for U+1F680 (not JNI's 6-byte Modified UTF-8 surrogates).
        assertArrayEquals(
            "\uD83D\uDE80".toByteArray(Charsets.UTF_8),
            plain.encodeKey(KeyEvent.KEYCODE_A, false, 0, "\uD83D\uDE80"),
        )
        // Unpaired UTF-16 surrogates become U+FFFD rather than invalid CESU-8 surrogate bytes.
        assertArrayEquals("\uFFFD".toByteArray(Charsets.UTF_8), plain.encodeKey(KeyEvent.KEYCODE_A, false, 0, "\uD83D"))
        assertArrayEquals(
            "\uFFFDa".toByteArray(Charsets.UTF_8),
            plain.encodeKey(KeyEvent.KEYCODE_A, false, 0, "\uDC00a"),
        )
    }

    @Test
    fun theMouseIsReportedOnlyToAProgramThatAskedForIt() {
        assertEquals(0, terminal(20, 5).encodeWheel(true, 3, 2, 8, 16).size)

        val mouse = terminal(20, 5, "\u001b[?1000h\u001b[?1006h")
        assertEquals("\u001b[<65;4;3M", String(mouse.encodeWheel(true, 3, 2, 8, 16)))
        assertEquals("\u001b[<64;4;3M", String(mouse.encodeWheel(false, 3, 2, 8, 16)))
        assertEquals("\u001b[<0;4;3M\u001b[<0;4;3m", String(mouse.encodeClick(3, 2, 8, 16)))
    }

    @Test
    fun mouseDragEncodesButtonEventPressMotionAndReleaseWithCellDeduplication() {
        // Normal ?1000h enables mouseTracking without mouseMotion.
        val normalOnly = terminal(40, 10, "\u001b[?1000h\u001b[?1006h")
        val normalFrame = normalOnly.frameOf()
        assertTrue(normalFrame.mouseTracking)
        assertFalse(normalFrame.mouseMotion)
        assertEquals("\u001b[<0;6;4M", String(normalOnly.encodeMousePress(5, 3, 8, 16)))
        assertTrue(normalOnly.encodeMouseDrag(6, 3, 8, 16).isEmpty())
        assertEquals("\u001b[<0;6;4m", String(normalOnly.encodeMouseRelease(5, 3, 8, 16)))

        // Neovim / tmux button-event tracking (?1002h + SGR ?1006h) reports mouseMotion and drag motion.
        val nvim = terminal(40, 10, "\u001b[?1002h\u001b[?1006h")
        assertTrue(nvim.frameOf().mouseTracking)
        assertTrue(nvim.frameOf().mouseMotion)
        assertEquals("\u001b[<0;21;6M", String(nvim.encodeMousePress(20, 5, 8, 16)))
        // Same-cell motion is deduplicated by libghostty's mouse encoder.
        assertTrue(nvim.encodeMouseDrag(20, 5, 8, 16).isEmpty())
        assertEquals("\u001b[<32;22;6M", String(nvim.encodeMouseDrag(21, 5, 8, 16)))
        assertTrue(nvim.encodeMouseDrag(21, 5, 8, 16).isEmpty())
        assertEquals("\u001b[<32;26;6M", String(nvim.encodeMouseDrag(25, 5, 8, 16)))
        assertEquals("\u001b[<0;26;6m", String(nvim.encodeMouseRelease(25, 5, 8, 16)))
        // Follow-up wheel and click continue working with no leaked pressed-button state.
        assertEquals("\u001b[<65;4;3M", String(nvim.encodeWheel(true, 3, 2, 8, 16)))
        assertEquals("\u001b[<0;4;3M\u001b[<0;4;3m", String(nvim.encodeClick(3, 2, 8, 16)))

        // Disabling ?1002l clears mouseMotion; enabling ?1003h sets it again.
        nvim.feedOutput("\u001b[?1002l".toByteArray())
        assertFalse(nvim.frameOf().mouseMotion)
        nvim.feedOutput("\u001b[?1003h".toByteArray())
        assertTrue(nvim.frameOf().mouseMotion)
    }

    @Test
    fun verticalBorderSnapGrabsAdjacentDividerWithoutAffectingPlainText() {
        val screen = listOf(
            "src/     │fun main() {",
            "  App.kt │  val x = a | b",
            "  Ui.kt  │}",
        ).joinToString("\r\n")
        val frame = terminal(30, 3, screen).frameOf()

        // Column 9 is the continuous │ divider separating the file tree from the editor.
        assertEquals(9, findVerticalBorderSnapColumn(frame, 9, 1, xPx = 95f, cellWidthPx = 10f))
        assertEquals(9, findVerticalBorderSnapColumn(frame, 8, 1, xPx = 88f, cellWidthPx = 10f))
        assertEquals(9, findVerticalBorderSnapColumn(frame, 10, 1, xPx = 102f, cellWidthPx = 10f))
        // Two columns away stays unsnapped so drags inside text start where touched.
        assertEquals(7, findVerticalBorderSnapColumn(frame, 7, 1, xPx = 75f, cellWidthPx = 10f))
        // Isolated '|' in code (`a | b` at column 22 on row 1 only) does NOT snap.
        assertEquals(21, findVerticalBorderSnapColumn(frame, 21, 1, xPx = 219f, cellWidthPx = 10f))
    }

    @Test
    fun horizontalSplitBorderDetectsAnchoredSplitDividersOnly() {
        val screen = listOf(
            "top window",
            "────────────────────",
            "left │──────────────",
            "tree ├──────────────",
            "────────────┤ editor",
            "  ┌──────────┐  ",
            "  ──────────  ",
            "a ─── b",
        ).joinToString("\r\n")
        val frame = terminal(20, 8, screen).frameOf()

        assertTrue(isHorizontalSplitBorder(frame, 5, 1))
        assertTrue(isHorizontalSplitBorder(frame, 10, 2))
        assertTrue(isHorizontalSplitBorder(frame, 10, 3))
        assertTrue(isHorizontalSplitBorder(frame, 5, 4))
        assertFalse(isHorizontalSplitBorder(frame, 5, 0))
        // Decorative boxes, indented rules, and short inline dashes do not hijack vertical scrolling.
        assertFalse(isHorizontalSplitBorder(frame, 6, 5))
        assertFalse(isHorizontalSplitBorder(frame, 5, 6))
        assertFalse(isHorizontalSplitBorder(frame, 3, 7))
    }

    @Test
    fun typedInputGoesToTheTransportAndTheViewportFollowsIt() {
        val session = terminal(10, 3, (1..12).joinToString("\r\n") { "l$it" })
        val sent = StringBuilder()
        session.transport = object : TerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                sent.append(String(data))
            }

            override fun sendResize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) = Unit
        }
        session.scroll(-5)
        assertFalse(session.frameOf().atBottom)

        session.sendText("é🦀")
        assertEquals("é🦀", sent.toString())
        assertTrue(session.frameOf().atBottom)

        session.scroll(-5)
        session.sendRaw("x".toByteArray())
        assertFalse("a mouse report does not move the viewport", session.frameOf().atBottom)
    }

    /** A Kitty graphics transmit-and-place of raw RGBA pixels, the shape `kitten icat` sends. */
    private fun kittyImage(id: Int, width: Int, height: Int, rgba: ByteArray, extra: String = ""): String =
        "\u001b_Ga=T,f=32,q=2,i=$id,s=$width,v=$height$extra;" + java.util.Base64.getEncoder().encodeToString(rgba) +
            "\u001b\\"

    @Test
    fun aKittyImageIsPlacedAtTheCursorAndItsPixelsCanBeRead() {
        val session = terminal(10, 5)
        // The terminal sizes images by its cells, so it needs their size in pixels first.
        session.applyRemoteResize(10, 5, 8, 16)
        val red = byteArrayOf(-1, 0, 0, -1)
        val halfGreen = byteArrayOf(0, -1, 0, -128)
        session.feedOutput(("\r\n" + kittyImage(7, 2, 1, red + halfGreen)).toByteArray())

        val image = session.frameOf().images.single()
        assertEquals(7, image.id)
        assertEquals(0, image.column)
        assertEquals(1, image.row)
        assertEquals(2, image.width)
        assertEquals(1, image.height)
        assertEquals(TerminalImage.LAYER_ABOVE_TEXT, image.layer)
        assertEquals(8, session.frameOf().cellWidthPx)
        assertEquals(16, session.frameOf().cellHeightPx)
        val pixels = (session.loadImage(7) as? TerminalSession.ImageLoad.Ready)?.pixels
            ?: error("no pixels")
        assertEquals(2, pixels.width)
        assertEquals(1, pixels.height)
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0x8000FF00.toInt()), pixels.argb)
    }

    @Test
    fun aNegativeZPutsTheImageUnderTheText() {
        val session = terminal(10, 5)
        session.applyRemoteResize(10, 5, 8, 16)
        session.feedOutput(kittyImage(3, 1, 1, byteArrayOf(1, 2, 3, -1), ",z=-1").toByteArray())

        assertEquals(TerminalImage.LAYER_BELOW_TEXT, session.frameOf().images.single().layer)
    }

    @Test
    fun aDeletedImageLeavesTheFrame() {
        val session = terminal(10, 5)
        session.applyRemoteResize(10, 5, 8, 16)
        session.feedOutput(kittyImage(4, 1, 1, byteArrayOf(1, 2, 3, -1)).toByteArray())
        assertEquals(1, session.frameOf().images.size)

        session.feedOutput("\u001b_Ga=d,d=I,i=4,q=2\u001b\\".toByteArray())
        assertTrue(session.frameOf().images.isEmpty())
        assertTrue(session.loadImage(4) is TerminalSession.ImageLoad.Unavailable)
    }

    @Test
    fun aClosedSessionHasNothingToShow() {
        val session = terminal(10, 3, "x")
        assertNotNull(session.frame())
        session.close()
        assertNull(session.frame())
        session.feedOutput("more".toByteArray())
    }

    @Test
    fun contentBottomRowTracksCursorAndLowestNonBlankRow() {
        // Fresh shell with prompt on row 0: lowest content is row 0.
        assertEquals(0, terminal(20, 10, "$ ").frameOf().contentBottomRow())

        // Cursor moved down to row 3 on a blank line: cursor row wins.
        assertEquals(3, terminal(20, 10, "hi\r\n\r\n\r\n").frameOf().contentBottomRow())

        // Full-screen style: cursor hidden and text drawn near the bottom.
        assertEquals(8, terminal(20, 10, "\u001b[?25l\u001b[9;1Hstatus").frameOf().contentBottomRow())

        // Cursor above text on a lower row: lower non-blank row wins.
        assertEquals(6, terminal(20, 10, "\u001b[7;1Hbottom\u001b[2;1H").frameOf().contentBottomRow())

        // Completely empty viewport with hidden cursor: -1.
        assertEquals(-1, terminal(20, 10, "\u001b[?25l").frameOf().contentBottomRow())

        // Inverse-video blank cell (e.g., a TUI software cursor with hardware cursor hidden).
        assertEquals(8, terminal(20, 10, "\u001b[?25l\u001b[9;1H\u001b[7m \u001b[0m").frameOf().contentBottomRow())

        // Styled blank cells: non-default background, underline, strikethrough.
        assertEquals(7, terminal(20, 10, "\u001b[?25l\u001b[8;1H\u001b[44m   \u001b[0m").frameOf().contentBottomRow())
        assertEquals(6, terminal(20, 10, "\u001b[?25l\u001b[7;1H\u001b[4m \u001b[0m").frameOf().contentBottomRow())
        assertEquals(5, terminal(20, 10, "\u001b[?25l\u001b[6;1H\u001b[9m \u001b[0m").frameOf().contentBottomRow())

        // Explicit background matching the terminal default does not count as visible content.
        assertEquals(-1, terminal(20, 10, "\u001b[?25l\u001b[48;2;0;0;0m\u001b[2J").frameOf().contentBottomRow())
    }

    @Test
    fun contentBottomRowIncludesVisibleKittyImages() {
        val session = terminal(10, 8)
        session.applyRemoteResize(10, 8, 8, 16)
        // 1x40px image placed at row 1 covers rows 1..3 (16..56px -> bottom row 3), with cursor hidden at row 0.
        val pixels = ByteArray(1 * 40 * 4) { -1 }
        session.feedOutput(
            ("\u001b[?25l\u001b[2;1H" + kittyImage(9, 1, 40, pixels, ",C=1") + "\u001b[1;1H").toByteArray(),
        )
        assertEquals(3, session.frameOf().contentBottomRow())
    }

    private fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private class FakeClipboard(var current: String? = null) : TerminalSession.Clipboard {
        val writes = mutableListOf<String>()

        override fun write(text: String) {
            writes += text
            current = text
        }

        override fun read(): String? = current
    }

    private class FakeTransport : TerminalSession.Transport {
        val inputs = mutableListOf<String>()
        val replies = mutableListOf<String>()

        override fun sendInput(data: ByteArray) {
            inputs += String(data, Charsets.UTF_8)
        }

        override fun sendReply(data: ByteArray) {
            replies += String(data, Charsets.UTF_8)
        }

        override fun sendResize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) = Unit
    }

    @Test
    fun osc52WritesStandardAndSelectionToClipboard() {
        val session = terminal(40, 4)
        val clipboard = FakeClipboard("initial")
        session.clipboard = clipboard

        session.feedOutput("\u001b]52;c;${b64("osc52-test")}\u0007".toByteArray())
        session.feedOutput("\u001b]52;;${b64("你好🦀")}\u001b\\".toByteArray())
        session.feedOutput("\u001b]52;s;${b64("selection")}\u0007".toByteArray())
        // Primary selection, empty clears, and malformed base64 must not overwrite the clipboard.
        session.feedOutput("\u001b]52;p;${b64("primary")}\u0007".toByteArray())
        session.feedOutput("\u001b]52;c;\u0007".toByteArray())
        session.feedOutput("\u001b]52;c;!!!not-base64!!!\u0007".toByteArray())

        assertEquals(listOf("osc52-test", "你好🦀", "selection"), clipboard.writes)
        assertEquals("selection", clipboard.current)
    }

    @Test
    fun osc52OversizedWriteIsIgnoredWithoutCrashing() {
        val session = terminal(20, 2)
        val clipboard = FakeClipboard("keep")
        session.clipboard = clipboard

        val oversized = "a".repeat(512 * 1024 + 1)
        session.feedOutput("\u001b]52;c;${b64(oversized)}\u0007ok".toByteArray())

        assertTrue(clipboard.writes.isEmpty())
        assertEquals("keep", clipboard.current)
        assertEquals("ok", session.frameOf().rowText(0).trimEnd())
    }

    @Test
    fun osc52ReadsClipboardAndAnswersWithMatchingTerminator() {
        val session = terminal(20, 2)
        val transport = FakeTransport()
        val clipboard = FakeClipboard("hello 你好")
        session.transport = transport
        session.clipboard = clipboard

        session.feedOutput("\u001b]52;c;?\u0007".toByteArray())
        session.feedOutput("\u001b]52;c;?\u001b\\".toByteArray())
        clipboard.current = null
        session.feedOutput("\u001b]52;c;?\u0007".toByteArray())
        clipboard.current = "ignored-for-primary"
        session.feedOutput("\u001b]52;p;?\u0007".toByteArray())

        assertEquals(
            listOf(
                "\u001b]52;c;${b64("hello 你好")}\u0007",
                "\u001b]52;c;${b64("hello 你好")}\u001b\\",
                "\u001b]52;c;\u0007",
                "\u001b]52;p;\u0007",
            ),
            transport.replies,
        )

        // Detaching the clipboard makes read queries silent.
        transport.replies.clear()
        session.clipboard = null
        session.feedOutput("\u001b]52;c;?\u0007".toByteArray())
        assertTrue(transport.replies.isEmpty())
    }

    @Test
    fun iterm2AndKittyClipboardProtocolsShareTheClipboardChannel() {
        val session = terminal(40, 4)
        val transport = FakeTransport()
        val clipboard = FakeClipboard()
        session.transport = transport
        session.clipboard = clipboard

        session.feedOutput("\u001b]1337;Copy=:${b64("from-iterm2")}\u0007".toByteArray())
        session.feedOutput(
            (
                "\u001b]5522;type=write:id=1\u001b\\" +
                    "\u001b]5522;type=wdata:mime=${b64("text/plain")};${b64("from-kitty")}\u001b\\" +
                    "\u001b]5522;type=wdata\u001b\\"
                ).toByteArray(),
        )
        session.feedOutput("\u001b]5522;type=read:id=2;${b64("text/plain")}\u0007".toByteArray())

        assertEquals(listOf("from-iterm2", "from-kitty"), clipboard.writes)
        assertEquals(
            listOf(
                "\u001b]5522;type=write:status=DONE:id=1\u001b\\",
                "\u001b]5522;type=read:status=OK:id=2\u0007" +
                    "\u001b]5522;type=read:status=DATA:id=2:mime=${b64("text/plain")};${b64("from-kitty")}\u0007" +
                    "\u001b]5522;type=read:status=DONE:id=2\u0007",
            ),
            transport.replies,
        )
    }

    @Test
    fun nonClipboardTerminalQueriesRemainSilent() {
        val session = terminal(20, 2)
        val transport = FakeTransport()
        val clipboard = FakeClipboard("clip")
        session.transport = transport
        session.clipboard = clipboard

        session.feedOutput("\u001b[c\u001b[6n\u001b[?2004\$p".toByteArray())
        assertTrue(transport.replies.isEmpty())
        assertTrue(transport.inputs.isEmpty())

        session.feedOutput("\u001b[c\u001b]52;c;?\u0007hi".toByteArray())
        assertEquals(listOf("\u001b]52;c;${b64("clip")}\u0007"), transport.replies)
        assertTrue(transport.inputs.isEmpty())
        assertEquals("hi", session.frameOf().rowText(0).trimEnd())
    }

    @Test
    fun restoringASnapshotDoesNotTriggerClipboardCallbacks() {
        val stream = javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes()
        val session = requireNotNull(restoreSnapshot(stream.copyOfRange(0, SNAPSHOT_BYTES))) { "did not restore" }
        sessions += session
        val clipboard = FakeClipboard()
        session.clipboard = clipboard

        assertTrue(clipboard.writes.isEmpty())
        session.feedOutput("\u001b]52;c;${b64("after-restore")}\u0007".toByteArray())
        assertEquals(listOf("after-restore"), clipboard.writes)
    }

    @Test
    fun remoteSizedSessionIgnoresSpeculativeLocalResizeAndAppliesInBandResizeInOrder() {
        val stream = javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes()
        val session = requireNotNull(
            restoreSnapshot(stream.copyOfRange(0, SNAPSHOT_BYTES)),
        ) { "did not restore" }
        sessions += session

        // Populate alternate screen so a speculative shrink would permanently destroy rows.
        session.feedOutput("\u001b[?1049h\u001b[1;1HTOP\u001b[10;1HBOTTOM".toByteArray())
        val initial = session.frameOf()
        val initialCols = initial.columns
        val initialRows = initial.rows

        // Transient view jitter (e.g. keyboard/animation/rotation) must not mutate local GhosttyVt.
        session.resize(initialCols, 4, 8, 16)
        session.resize(initialCols, initialRows, 8, 16)
        val afterJitter = session.frameOf()
        assertEquals(initialCols, afterJitter.columns)
        assertEquals(initialRows, afterJitter.rows)
        assertEquals("TOP", afterJitter.rowText(0).trimEnd())
        assertEquals("BOTTOM", afterJitter.rowText(9).trimEnd())

        // Server-authoritative in-band resize applies immediately at the stream boundary.
        session.applyRemoteResize(93, 31, 9, 18)
        val resized = session.frameOf()
        assertEquals(93, resized.columns)
        assertEquals(31, resized.rows)
        assertEquals(9, resized.cellWidthPx)
        assertEquals(18, resized.cellHeightPx)

        // Omitted cell pixel dimensions in a subsequent resize retain known cell size instead of 1x1.
        session.resize(80, 24, 10, 20)
        session.applyRemoteResize(80, 24, 0, 0)
        val preserved = session.frameOf()
        assertEquals(80, preserved.columns)
        assertEquals(24, preserved.rows)
        assertEquals(10, preserved.cellWidthPx)
        assertEquals(20, preserved.cellHeightPx)
    }

    @Test
    fun frameScaleFitsOversizedServerGridWithoutClippingAndStaysNativeWhenFitting() {
        assertEquals(
            1f,
            frameScaleFor(
                viewWidth = 800,
                viewHeight = 600,
                columns = 80,
                rows = 30,
                cellWidth = 10f,
                cellHeight = 20f,
            ),
            0.001f,
        )
        // Width exceeds view (1600 > 800) -> scales by 0.5.
        assertEquals(
            0.5f,
            frameScaleFor(
                viewWidth = 800,
                viewHeight = 600,
                columns = 160,
                rows = 30,
                cellWidth = 10f,
                cellHeight = 20f,
            ),
            0.001f,
        )
        // Height exceeds view more than width -> height ratio wins (600 / 1200 = 0.5).
        assertEquals(
            0.5f,
            frameScaleFor(
                viewWidth = 800,
                viewHeight = 600,
                columns = 100,
                rows = 60,
                cellWidth = 10f,
                cellHeight = 20f,
            ),
            0.001f,
        )
        // Extreme grid clamps to minimum scale rather than collapsing to zero.
        assertEquals(
            0.1f,
            frameScaleFor(
                viewWidth = 100,
                viewHeight = 100,
                columns = 400,
                rows = 200,
                cellWidth = 20f,
                cellHeight = 40f,
            ),
            0.001f,
        )
    }

    @Test
    fun selectionFormatsTextAcrossScrollback() {
        val session = terminal(20, 4, (1..10).joinToString("\r\n") { "line-$it" })
        val bottom = session.frameOf()
        assertTrue(bottom.scrollOffset > 0)
        // Start selection at the end of "line-10" on the last visible row, then scroll up to the top of scrollback.
        val selection = TerminalSelection(bottom, 6, 3)
        session.scroll(-100)
        val top = session.frameOf()
        assertEquals(0, top.scrollOffset)
        assertFalse(top.atBottom)
        selection.move(top, 0, 0, moveAnchor = false)
        assertEquals(TerminalSelection.Point(0, 0), selection.first)
        assertEquals(TerminalSelection.Point(6, bottom.scrollOffset + 3), selection.last)

        val formatted = session.formatSelection(
            selection.first.column,
            selection.first.screenRow,
            selection.last.column,
            selection.last.screenRow,
        )
        assertEquals((1..10).joinToString("\n") { "line-$it" }, formatted)
    }

    @Test
    fun selectionFallbackTextReturnsEmptyWhenOffScreen() {
        val session = terminal(20, 4, (1..10).joinToString("\r\n") { "line-$it" })
        val bottom = session.frameOf()
        val bottomSelection = TerminalSelection(bottom, 0, 3).also { it.word(bottom) }
        session.scroll(-100)
        val top = session.frameOf()
        assertEquals("", bottomSelection.text(top))

        val topSelection = TerminalSelection(top, 0, 0).also { it.word(top) }
        assertEquals("", topSelection.text(bottom))
    }

    @Test
    fun selectionParagraphExpandsToContiguousNonBlankLines() {
        val frame = terminal(20, 6, "header\r\n\r\npara-1\r\npara-2\r\n\r\nfooter").frameOf()
        val selection = TerminalSelection(frame, 2, 2)
        selection.paragraph(frame)
        assertEquals("para-1\npara-2", selection.text(frame))
    }

    @Test
    fun selectOutputAtUsesOsc133SemanticCommandOutputAcrossScrollback() {
        val osc = "\u001b]133;A\u0007$ cmd\u001b]133;C\u0007" +
            "out-1\r\nout-2\r\nout-3\r\nout-4\r\nout-5" +
            "\u001b]133;D;0\u0007\r\n\u001b]133;A\u0007$ "
        val session = terminal(20, 4, osc)
        val frame = session.frameOf()
        // Row 2 on the 4-row viewport holds "out-5" (part of the OSC 133 command output).
        val bounds = session.selectOutputAt(0, frame.scrollOffset + 2)
        assertNotNull(bounds)
        val output = session.formatSelection(bounds!![0], bounds[1], bounds[2], bounds[3])
        assertEquals("out-1\nout-2\nout-3\nout-4\nout-5", output)

        // Calling selectOutputAt again on the returned start (which lies in scrollback above the
        // viewport) is idempotent.
        assertTrue(bounds[1] < frame.scrollOffset)
        val repeated = session.selectOutputAt(bounds[0], bounds[1])
        assertArrayEquals(bounds, repeated)
    }

    @Test
    fun immediateResizeDispatchesSynchronouslyAndDeduplicates() {
        val session = terminal(80, 24)
        val resizes = mutableListOf<List<Int>>()
        session.transport = object : TerminalSession.Transport {
            override fun sendInput(data: ByteArray) = Unit
            override fun sendResize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
                resizes += listOf(columns, rows, cellWidthPx, cellHeightPx)
            }
        }

        session.resize(80, 16, 10, 20, immediate = true)
        session.resize(80, 16, 10, 20, immediate = true)
        session.resize(80, 24, 10, 20, immediate = true)

        assertEquals(listOf(listOf(80, 16, 10, 20), listOf(80, 24, 10, 20)), resizes)
    }

    @Test
    fun underlineStyleColorOverlineAndBlinkAreParsed() {
        val session = terminal(20, 4)
        session.feedOutput("\u001b[4:3;58;2;255;0;128;53;5mA\u001b[0mB".toByteArray())
        val frame = session.frameOf()
        val row = frame.row(0)
        assertEquals(TerminalFrame.UNDERLINE_CURLY, row.underlineStyle(0))
        assertEquals(0xFFFF0080.toInt(), row.underlineColor(0, 0))
        assertTrue(row.flags[0] and TerminalFrame.FLAG_OVERLINE != 0)
        assertTrue(row.flags[0] and TerminalFrame.FLAG_BLINK != 0)
        assertTrue(frame.hasBlinkingCells)
        assertEquals(TerminalFrame.UNDERLINE_NONE, row.underlineStyle(1))
        assertEquals(0x123456, row.underlineColor(1, 0x123456))
    }

    @Test
    fun focusReportingEncodesOnlyWhenMode1004Enabled() {
        val session = terminal(20, 4)
        assertNull(session.encodeFocus(true))
        session.feedOutput("\u001b[?1004h".toByteArray())
        assertArrayEquals("\u001b[I".toByteArray(), session.encodeFocus(true))
        assertArrayEquals("\u001b[O".toByteArray(), session.encodeFocus(false))
        session.feedOutput("\u001b[?1004l".toByteArray())
        assertNull(session.encodeFocus(true))
    }

    @Test
    fun scrollPromptJumpsAcrossOsc133Markers() {
        val session = terminal(40, 4)
        session.feedOutput(
            "\u001b]133;A\u0007\$ first\r\nl1\r\nl2\r\nl3\r\nl4\r\nl5\r\n\u001b]133;A\u0007\$ second".toByteArray(),
        )
        val bottom = session.frameOf()
        assertTrue(bottom.scrollOffset > 0)
        session.scrollPrompt(-1)
        val jumpedUp = session.frameOf()
        assertTrue(
            "expected scrollOffset to decrease: ${jumpedUp.scrollOffset} < ${bottom.scrollOffset}",
            jumpedUp.scrollOffset < bottom.scrollOffset,
        )
        session.scrollPrompt(1)
        val jumpedDown = session.frameOf()
        assertTrue(
            "expected scrollOffset to increase: ${jumpedDown.scrollOffset} > ${jumpedUp.scrollOffset}",
            jumpedDown.scrollOffset > jumpedUp.scrollOffset,
        )
    }

    @Test
    fun partialFrameClearsHasBlinkingCellsWhenLastBlinkIsOverwritten() {
        val session = terminal(20, 4)
        session.feedOutput("\u001b[5mblink\u001b[0m\r\nplain".toByteArray())
        assertTrue(session.frameOf().hasBlinkingCells)
        // Overwrite only row 0 (partial dirty update) with non-blinking text.
        session.feedOutput("\u001b[1;1H\u001b[2Ksteady".toByteArray())
        val next = session.frameOf()
        assertFalse("expected hasBlinkingCells to clear after partial overwrite", next.hasBlinkingCells)
    }

    @Test
    fun themeChangePreservesKittyImages() {
        val session = terminal(20, 6)
        session.applyRemoteResize(20, 6, 10, 20)
        session.feedOutput(kittyImage(11, 1, 1, byteArrayOf(-1, 0, 0, -1)).toByteArray())
        val before = session.frameOf()
        assertEquals(1, before.images.size)
        // Changing foreground/background triggers dirty == 2 in nativeFrame; unchanged images are reused.
        session.theme = TerminalTheme(0xFF101010.toInt(), 0xFFEEEEEE.toInt(), 0xFF3366FF.toInt(), 0xFF444444.toInt())
        val after = session.frameOf()
        assertEquals(1, after.images.size)
        assertEquals(11, after.images.single().id)
        assertSame(before.images, after.images)
    }

    @Test
    fun paletteUnderlineColorIsResolved() {
        val session = terminal(20, 2)
        val palette = List(16) { idx -> if (idx == 1) 0xFF112233.toInt() else 0xFF000000.toInt() }
        session.theme =
            TerminalTheme(
                0xFF000000.toInt(),
                0xFFFFFFFF.toInt(),
                0xFFFFFFFF.toInt(),
                0xFF333333.toInt(),
                palette = palette,
            )
        session.feedOutput("\u001b[4;58;5;1mX\u001b[0m".toByteArray())
        val frame = session.frameOf()
        assertEquals(TerminalFrame.UNDERLINE_SINGLE, frame.row(0).underlineStyle(0))
        assertEquals(0xFF112233.toInt(), frame.row(0).underlineColor(0, 0))
    }

    @Test
    fun chunkedFeedOutputOver16KbAndCompactionStayConsistent() {
        val session = terminal(40, 4)
        // > 16 KB payload spanning multiple WRITE_CHUNK_BYTES chunks.
        val payload = "A".repeat(20_000) + "\r\nEND-MARKER"
        session.feedOutput(payload.toByteArray())
        val afterChunked = session.frameOf()
        val combined = (0 until afterChunked.rows).joinToString("") { afterChunked.rowText(it) }
        assertTrue("expected END-MARKER after chunked write, got: $combined", combined.contains("END-MARKER"))

        // Repeated partial overwrites replace only the dirty row, keeping textUsed bounded without
        // accumulating stale text.
        repeat(400) { idx ->
            session.feedOutput("\u001b[1;1H\u001b[2Kline-$idx".toByteArray())
            session.frameOf()
        }
        val compacted = session.frameOf()
        val textUsed = (0 until compacted.rows).sumOf { compacted.row(it).textUsed }
        assertTrue(
            "expected compacted textUsed <= 2 * cells + 160, got $textUsed",
            textUsed <= compacted.columns * compacted.rows * 2 + 160,
        )
    }

    @Test
    fun terminalFrameParseRejectsUnknownDirtyModeAndNonZeroCleanCellCount() {
        val base = terminal(4, 2).apply { feedOutput("hi".toByteArray()) }.frameOf()
        fun header(dirty: Int, cellCount: Int): IntArray = IntArray(17).apply {
            this[0] = base.columns
            this[1] = base.rows
            this[4] = base.foreground
            this[5] = base.background
            this[10] = cellCount
            this[16] = dirty
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseFrame(header(dirty = 3, cellCount = 0), base)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseFrame(header(dirty = 0, cellCount = 1), base)
        }
    }

    @Test
    fun partialFrameSharesCleanRowsAndRejectsCellInNonDirtyRow() {
        val session = terminal(20, 4)
        session.feedOutput("row0\r\nrow1\r\nrow2\u001b[1;1H".toByteArray())
        val prev = session.frameOf()
        session.feedOutput("\u001b[2Kupdated".toByteArray())
        val next = session.frameOf()
        assertNotSame(prev.row(0), next.row(0))
        assertSame(prev.row(1), next.row(1))
        assertSame(prev.row(2), next.row(2))
        assertEquals("updated", next.rowText(0).trimEnd())
        assertEquals("row0", prev.rowText(0).trimEnd())

        // Malformed DIRTY_PARTIAL packet placing a cell in row 1 when dirtyRows = 0 must not mutate prev.
        val bad = IntArray(17 + 1 + 5 + 1).apply {
            this[0] = prev.columns
            this[1] = prev.rows
            this[4] = prev.foreground
            this[5] = prev.background
            this[10] = 1 // cellCount
            this[12] = -1 // reuse images
            this[16] = 1 // DIRTY_PARTIAL
            this[17] = 0 // dirtyRows
            this[18] = (1 shl 16) or 0 // y=1, x=0
            this[19] = TerminalFrame.DEFAULT_CELL_FLAGS
            this[20] = prev.foreground
            this[21] = prev.background
            this[22] = 1 or (1 shl 8) // width=1, glyphs=1
            this[23] = 'Z'.code
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseFrame(bad, prev)
        }
        assertEquals("row1", prev.rowText(1).trimEnd())
    }

    @Test
    fun terminalFrameParseReusesImagesOnDirtyFullWhenPreviousPresent() {
        val session = terminal(20, 6)
        session.applyRemoteResize(20, 6, 10, 20)
        session.feedOutput(kittyImage(19, 1, 1, byteArrayOf(-1, 0, 0, -1)).toByteArray())
        val base = session.frameOf()
        val words = IntArray(17).apply {
            this[0] = base.columns
            this[1] = base.rows
            this[4] = base.foreground xor 0x00010101 // incompatible fg for grid reuse
            this[5] = base.background
            this[12] = -1 // reuse images
            this[16] = 2 // DIRTY_FULL
        }
        val parsed = parseFrame(words, base)
        assertSame(base.images, parsed.images)
        assertThrows(IllegalArgumentException::class.java) {
            parseFrame(words, null)
        }
    }

    @Test
    fun scrollReturnsFalseWhenZeroClosedOrKnownClamped() {
        val session = terminal(20, 3)
        session.feedOutput("1\r\n2\r\n3\r\n4\r\n5\r\n6".toByteArray())
        session.frameOf()
        assertFalse(session.scroll(0))
        assertFalse(session.scroll(1)) // known to be at bottom against latest published frame
        assertTrue(session.scroll(-2))
        assertTrue(session.scroll(-100)) // not yet clamped against latest published frame
        session.frameOf()
        assertFalse(session.scroll(-1)) // known to be at top against latest published frame
        assertTrue(session.scroll(1))
        session.close()
        assertFalse(session.scroll(-1))
    }

    @Test
    fun detachClearsCallbacksAndIsIdempotentWithClose() {
        val session = requireNotNull(TerminalSession.create(20, 4)).also { sessions += it }
        assertNotNull(session.frame())
        var transportCalls = 0
        var changedCalls = 0
        var scrollJumpCalls = 0
        session.transport = object : TerminalSession.Transport {
            override fun sendInput(data: ByteArray) {
                transportCalls++
            }
            override fun sendResize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
                transportCalls++
            }
        }
        session.clipboard = object : TerminalSession.Clipboard {
            override fun write(text: String) = Unit
            override fun read(): String = "clip"
        }
        session.onChanged = { changedCalls++ }
        session.onScrollJump = { scrollJumpCalls++ }
        session.resize(30, 5, 10, 20)

        session.detach()
        assertNull(session.transport)
        assertNull(session.clipboard)
        assertNull(session.onChanged)
        assertNull(session.onScrollJump)
        assertNull(session.latestFrame())
        assertNull(session.frame())

        session.feedOutput("more".toByteArray())
        session.resize(40, 6, 10, 20, immediate = true)
        session.sendText("hi")
        assertEquals(0, transportCalls)
        assertEquals(0, changedCalls)
        assertEquals(0, scrollJumpCalls)

        session.detach()
        session.close()
        session.close()
    }

    @Test
    fun terminalFrameParseSharesSingleBlankRowAndDoesNotMutatePrevious() {
        val fg = 0xFFEEEEEE.toInt()
        val bg = 0xFF111111.toInt()
        val fullWords = IntArray(17 + 5 + 1).apply {
            this[0] = 10 // columns
            this[1] = 4 // rows
            this[4] = fg
            this[5] = bg
            this[10] = 1 // cellCount
            this[16] = 2 // DIRTY_FULL
            this[17] = (0 shl 16) or 0 // y=0, x=0
            this[18] = TerminalFrame.DEFAULT_CELL_FLAGS
            this[19] = fg
            this[20] = bg
            this[21] = 1 or (1 shl 8) // width=1, glyphs=1
            this[22] = 'A'.code
        }
        val full = parseFrame(fullWords)
        assertEquals("A", full.rowText(0).trimEnd())
        assertSame(full.row(1), full.row(2))
        assertSame(full.row(2), full.row(3))
        assertNotSame(full.row(0), full.row(1))
        assertEquals(10, full.row(1).fg.size)
        assertEquals(fg, full.row(1).fg[0])
        assertEquals(bg, full.row(1).bg[0])

        // Mark rows 0, 1, 2 dirty; write only row 2 so rows 0 and 1 share a single newly allocated blank row.
        val partialWords = IntArray(17 + 1 + 3 + 5 + 1).apply {
            this[0] = 10
            this[1] = 4
            this[4] = fg
            this[5] = bg
            this[10] = 1 // cellCount
            this[12] = -1 // reuse images
            this[16] = 1 // DIRTY_PARTIAL
            this[17] = 3 // dirtyRows
            this[18] = 0
            this[19] = 1
            this[20] = 2
            this[21] = (2 shl 16) or 0 // y=2, x=0
            this[22] = TerminalFrame.DEFAULT_CELL_FLAGS
            this[23] = fg
            this[24] = bg
            this[25] = 1 or (1 shl 8)
            this[26] = 'B'.code
        }
        val partial = parseFrame(partialWords, full)
        assertSame(partial.row(0), partial.row(1))
        assertNotSame(full.row(0), partial.row(0))
        assertNotSame(partial.row(0), partial.row(2))
        assertSame(full.row(3), partial.row(3))
        assertEquals("", partial.rowText(0).trimEnd())
        assertEquals("B", partial.rowText(2).trimEnd())
        assertEquals("A", full.rowText(0).trimEnd())
        assertEquals("", full.rowText(2).trimEnd())
    }

    @Test fun cursorOnlyFrameSharesGridWithPreviousFrame() {
        val session = requireNotNull(TerminalSession.create(40, 10))
        try {
            session.feedOutput("hello".toByteArray())
            val first = requireNotNull(session.frame())
            // Move cursor left without mutating any cell content.
            session.feedOutput("\u001b[D".toByteArray())
            val moved = requireNotNull(session.frame())
            assertEquals(first.cursorX - 1, moved.cursorX)
            assertTrue("cursor-only move must reuse grid", moved.hasSameGridAs(first))

            session.feedOutput("X".toByteArray())
            val edited = requireNotNull(session.frame())
            assertFalse("cell mutation must invalidate grid", edited.hasSameGridAs(moved))
        } finally {
            session.close()
        }
    }

    @Test fun nativeWriteChunksPayloadsLargerThanInternalBuffer() {
        val handle = GhosttyVt.nativeCreate(80, 24)
        assertTrue(handle != 0L)
        try {
            val marker = "TAIL_MARKER_OK"
            val payload = (" ".repeat(20_000) + "\r\n$marker").toByteArray()
            GhosttyVt.nativeWrite(handle, payload, 0, payload.size, null)
            val buf = java.nio.ByteBuffer.allocateDirect(64 * 1024).order(java.nio.ByteOrder.nativeOrder())
            val words = GhosttyVt.nativeFrame(handle, true, buf)
            assertTrue(words > 17)
            val rawWords = IntArray(words)
            buf.asIntBuffer().get(rawWords, 0, words)
            val directFrame = TerminalFrame.parse(rawWords, words, null)
            val directScreen = (0 until directFrame.rows).joinToString("\n") { directFrame.rowText(it) }
            assertTrue("expected marker from direct nativeWrite >16KB: $directScreen", directScreen.contains(marker))
        } finally {
            GhosttyVt.nativeFree(handle)
        }
    }

    @Test fun oneLineScrollReusesImmutableRowInstancesFromPreviousFrame() {
        val session = requireNotNull(TerminalSession.create(40, 6))
        try {
            val initial = (1..6).joinToString("\r\n") { "line-$it" }
            session.feedOutput(initial.toByteArray())
            val before = requireNotNull(session.frame())

            session.feedOutput("\r\nline-7".toByteArray())
            val after = requireNotNull(session.frame())

            // Rows 0..4 of `after` match rows 1..5 of `before` and must share Row identity.
            var reused = 0
            for (y in 0 until 5) {
                if (after.row(y) === before.row(y + 1)) reused++
            }
            assertEquals("expected all 5 shifted rows to preserve Row identity", 5, reused)
        } finally {
            session.close()
        }
    }

    @Test fun parseRejectsWordCountBeyondArraySize() {
        val error = runCatching { TerminalFrame.parse(IntArray(16), Int.MAX_VALUE / 2, null) }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $error", error is IllegalArgumentException)
    }

    @Test fun invisibleFrameConsumerDefersOffscreenBuildsUntilVisible() {
        val session = requireNotNull(TerminalSession.create(40, 6))
        sessions += session
        val notifications = java.util.concurrent.atomic.AtomicInteger(0)
        val firstReady = java.util.concurrent.CountDownLatch(1)
        session.onChanged = {
            if (notifications.incrementAndGet() == 1) firstReady.countDown()
        }

        // While invisible (e.g. backgrounded during grace window), output updates VT state without building frames.
        session.setFrameBuildsEnabled(false)
        session.feedOutput("hidden-1\r\nhidden-2".toByteArray())
        Thread.sleep(80)
        assertEquals(0, notifications.get())

        // Becoming visible triggers a single build containing the accumulated VT state.
        session.setFrameBuildsEnabled(true)
        assertTrue(firstReady.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, notifications.get())

        val frame = requireNotNull(session.latestFrame())
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("hidden-1"))
        assertTrue(text, text.contains("hidden-2"))
    }

    @Test fun rapidDisableAndReenableDuringQueuedBuildsNeverStallsFramePending() {
        val session = requireNotNull(TerminalSession.create(40, 6))
        sessions += session
        val finalReady = java.util.concurrent.CountDownLatch(1)
        val expectMarker = java.util.concurrent.atomic.AtomicBoolean(false)
        session.onChanged = {
            if (expectMarker.get()) {
                val frame = session.latestFrame()
                if (frame != null && (0 until frame.rows).any { frame.rowText(it).contains("FINAL_OK") }) {
                    finalReady.countDown()
                }
            }
        }

        // Repeatedly queue async builds and immediately disable/re-enable to exercise the race
        // between scheduleFrameBuild() and frameExecutor dequeuing while disabled.
        repeat(60) { i ->
            session.setFrameBuildsEnabled(true)
            session.feedOutput("tick-$i\r\n".toByteArray())
            session.setFrameBuildsEnabled(false)
        }

        expectMarker.set(true)
        session.setFrameBuildsEnabled(true)
        session.feedOutput("FINAL_OK".toByteArray())
        assertTrue(
            "framePending wedged after disable/re-enable race",
            finalReady.await(2, java.util.concurrent.TimeUnit.SECONDS),
        )
    }

    @Test fun x10MouseDropsNonUtf8HighColumnsWhileSgrEncodesThem() {
        val session = requireNotNull(TerminalSession.create(120, 10))
        sessions += session
        // Enable legacy X10/normal mouse reporting (without SGR 1006).
        session.feedOutput("\u001b[?1000h".toByteArray())
        // Column 94 -> 32 + 94 + 1 = 127 (0x7F, valid UTF-8).
        val ok94 = session.encodeClick(94, 0, 10, 20)
        assertEquals("\u001b[M \u007f!\u001b[M#\u007f!", ok94.decodeToString())
        // Column 95 -> 32 + 95 + 1 = 128 (0x80, invalid UTF-8) must be dropped instead of corrupted to U+FFFD.
        assertTrue(session.encodeClick(95, 0, 10, 20).isEmpty())
        assertTrue(
            session.encodeWheel(down = true, column = 95, row = 0, cellWidthPx = 10, cellHeightPx = 20).isEmpty(),
        )

        // Enabling SGR 1006 produces pure-ASCII coordinates at any column.
        session.feedOutput("\u001b[?1006h".toByteArray())
        val sgr95 = session.encodeClick(95, 0, 10, 20)
        assertEquals("\u001b[<0;96;1M\u001b[<0;96;1m", sgr95.decodeToString())
    }

    private companion object {
        const val SNAPSHOT_BYTES = 1260
    }
}

/** Restores a complete `GHOSTSNP` snapshot synchronously for tests, or returns null if unreadable. */
internal fun restoreSnapshot(snapshot: ByteArray): TerminalSession? = SnapshotStream().use { stream ->
    val state = stream.feed(snapshot)
    if (state != SnapshotStream.SCREEN_IN && state != SnapshotStream.WHOLE) return null
    val session = stream.ready() ?: return null
    if (state == SnapshotStream.WHOLE) {
        while (stream.history() >= 0) {
            // Drain all scrollback pages synchronously.
        }
    }
    session
}
