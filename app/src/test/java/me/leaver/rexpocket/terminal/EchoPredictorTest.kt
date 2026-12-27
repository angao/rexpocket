package me.leaver.rexpocket.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoPredictorTest {
    @Test
    fun staysDormantUntilRemoteEchoIsConfirmed() {
        val predictor = EchoPredictor()
        val frame = frameOf(cursorX = 2, cursorY = 0)
        assertFalse(predictor.onInput("a".toByteArray(), frame, nowMs = 1_000L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun staysDormantWhenRttIsLow() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frame = frameOf(cursorX = 2, cursorY = 0)
        assertFalse(predictor.onInput("a".toByteArray(), frame, nowMs = 1_000L, srttMs = 20L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun predictsAsciiAtHighRttAndReconcilesWhenEchoArrives() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val initial = frameOf(cursorX = 2, cursorY = 0)
        assertTrue(predictor.onInput("hi".toByteArray(), initial, nowMs = 1_000L, srttMs = 150L))
        assertEquals(2, predictor.cells().size)
        assertEquals(4, predictor.cursorX)
        assertEquals(0, predictor.cursorY)

        // First character echoed back by Rex.
        val partial = frameOf(cursorX = 3, cursorY = 0, cells = mapOf((2 to 0) to 'h'))
        assertTrue(predictor.reconcile(partial, nowMs = 1_120L, srttMs = 150L))
        assertEquals(1, predictor.cells().size)
        assertEquals('i', predictor.cells()[0].ch)

        // Second character echoed back.
        val complete = frameOf(cursorX = 4, cursorY = 0, cells = mapOf((2 to 0) to 'h', (3 to 0) to 'i'))
        assertTrue(predictor.reconcile(complete, nowMs = 1_180L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
        assertEquals(-1, predictor.cursorX)
    }

    @Test
    fun backspaceOnlyUndoesUnconfirmedPredictions() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frame = frameOf(cursorX = 5, cursorY = 0)
        assertTrue(predictor.onInput("ab".toByteArray(), frame, nowMs = 1_000L, srttMs = 120L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), frame, nowMs = 1_010L, srttMs = 120L))
        assertEquals(1, predictor.cells().size)
        assertEquals('a', predictor.cells()[0].ch)
        assertEquals(6, predictor.cursorX)

        assertTrue(predictor.onInput(byteArrayOf(0x7F), frame, nowMs = 1_020L, srttMs = 120L))
        assertFalse(predictor.hasPredictions)
        // Additional backspace does not predict deleting server-side prompt text.
        assertFalse(predictor.onInput(byteArrayOf(0x7F), frame, nowMs = 1_030L, srttMs = 120L))
    }

    @Test
    fun skipsPredictionWhenRemoteEchoDisabledOrOnAlternateScreen() {
        val predictor = EchoPredictor()
        val normal = frameOf(cursorX = 2, cursorY = 0)
        predictor.setRemoteEcho(false)
        assertFalse(predictor.onInput("secret".toByteArray(), normal, nowMs = 1_000L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)

        predictor.setRemoteEcho(true)
        val altScreen = frameOf(cursorX = 2, cursorY = 0, inputFlags = TerminalFrame.INPUT_ALT_SCREEN)
        assertFalse(predictor.onInput("j".toByteArray(), altScreen, nowMs = 1_000L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun skipsMidLinePredictionOverExistingText() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frame = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((2 to 0) to 'x'))
        assertFalse(predictor.onInput("a".toByteArray(), frame, nowMs = 1_000L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun expiresUnconfirmedPredictionFailsClosedAndSignalsStall() {
        var stalledCount = 0
        val predictor = EchoPredictor().apply {
            setRemoteEcho(true)
            onEchoStalled = { stalledCount++ }
        }
        val frame = frameOf(cursorX = 2, cursorY = 0)
        assertTrue(predictor.onInput("p".toByteArray(), frame, nowMs = 1_000L, srttMs = 100L))
        assertTrue(predictor.reconcile(frame, nowMs = 1_700L, srttMs = 100L))
        assertFalse(predictor.hasPredictions)
        assertEquals(1, stalledCount)
        // Stays disabled even after cooldown until remote echo is explicitly re-confirmed.
        assertFalse(predictor.onInput("w".toByteArray(), frame, nowMs = 1_800L, srttMs = 100L))
        assertFalse(predictor.onInput("w".toByteArray(), frame, nowMs = 4_000L, srttMs = 100L))
        predictor.setRemoteEcho(true)
        assertTrue(predictor.onInput("w".toByteArray(), frame, nowMs = 4_000L, srttMs = 100L))
    }

    @Test
    fun serverBackspacePausesPredictionToAvoidStaleAutocorrectOverlay() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frame = frameOf(cursorX = 10, cursorY = 0, cells = mapOf((7 to 0) to 't', (8 to 0) to 'e', (9 to 0) to 'h'))
        // IME autocorrect deletes confirmed server text ("eh") then types "he".
        assertFalse(predictor.onInput(byteArrayOf(0x7F), frame, nowMs = 1_000L, srttMs = 150L))
        assertFalse(predictor.onInput("he".toByteArray(), frame, nowMs = 1_005L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun onInputReconcilesNewerFrameBeforePredicting() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frame0 = frameOf(cursorX = 5, cursorY = 0)
        assertTrue(predictor.onInput("a".toByteArray(), frame0, nowMs = 1_000L, srttMs = 150L))
        // Server echoed 'a' and moved cursor to 8 before onDraw ran reconcile().
        val frame1 = frameOf(cursorX = 8, cursorY = 0, cells = mapOf((5 to 0) to 'a'))
        assertTrue(predictor.onInput("d".toByteArray(), frame1, nowMs = 1_050L, srttMs = 150L))
        assertEquals(listOf('d'), predictor.cells().map { it.ch })
        assertEquals(8, predictor.cells()[0].column)
    }

    @Test
    fun resetDisablesRemoteEchoAndClearsCooldownAcrossPaneSwitch() {
        val predictor = EchoPredictor()
        assertFalse(predictor.isRemoteEchoEnabled)
        predictor.setRemoteEcho(true)
        assertTrue(predictor.isRemoteEchoEnabled)
        val frame = frameOf(cursorX = 2, cursorY = 0)
        assertTrue(predictor.onInput("a".toByteArray(), frame, nowMs = 1_000L, srttMs = 150L))
        // Trigger a mismatch cooldown on pane A.
        assertTrue(
            predictor.reconcile(
                frameOf(cursorX = 3, cursorY = 0, cells = mapOf((2 to 0) to 'x')),
                nowMs = 1_050L,
                srttMs = 150L,
            ),
        )
        // Switching to pane B resets echo trust (never echoes passwords before probe) and cooldown.
        predictor.reset()
        assertFalse(predictor.isRemoteEchoEnabled)
        assertFalse(predictor.hasPredictions)
        assertFalse(predictor.onInput("s".toByteArray(), frame, nowMs = 1_100L, srttMs = 150L))
        // Once pane B confirms remote echo, prediction works immediately without inheriting pane A's cooldown.
        predictor.setRemoteEcho(true)
        assertTrue(predictor.onInput("s".toByteArray(), frame, nowMs = 1_100L, srttMs = 150L))
    }

    @Test
    fun reconcileClearsOutOfBoundsPredictionsAfterTerminalShrink() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val wide = frameOf(columns = 10, rows = 2, cursorX = 6, cursorY = 0)
        assertTrue(predictor.onInput("abc".toByteArray(), wide, nowMs = 1_000L, srttMs = 150L))
        assertEquals(3, predictor.cells().size)
        assertEquals(9, predictor.cursorX)

        // Narrow grid to 8 columns while cursor stays at column 6: pending[2] (col 8) is now OOB.
        val narrow = frameOf(columns = 8, rows = 2, cursorX = 6, cursorY = 0)
        assertTrue(predictor.reconcile(narrow, nowMs = 1_010L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
        assertEquals(-1, predictor.cursorX)
    }

    @Test
    fun sameCharBackspaceAndRetypeKeepsOverlayAcrossStaleEchoAndBackspaceFrame() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val f0 = frameOf(cursorX = 5, cursorY = 0)

        // Type 'a', locally backspace it, then retype the exact same 'a' while all 3 are in flight.
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 1_000L, srttMs = 150L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 1_010L, srttMs = 150L))
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 1_020L, srttMs = 150L))
        assertEquals(listOf('a'), predictor.cells().map { it.ch })
        assertEquals(6, predictor.cursorX)

        // 1. Server echoes the FIRST (backspaced) 'a' -> must NOT prematurely retire retyped 'a'.
        val f1 = frameOf(cursorX = 6, cursorY = 0, cells = mapOf((5 to 0) to 'a'))
        assertFalse(predictor.reconcile(f1, nowMs = 1_080L, srttMs = 150L))
        assertEquals(listOf('a'), predictor.cells().map { it.ch })
        assertEquals(6, predictor.cursorX)

        // 2. Server processes BS -> cell 5 blanks and server cursor drops to 5; overlay stays intact,
        // and typing 'b' during F2 lands at column 6 rather than drifting to column 5.
        val f2 = frameOf(cursorX = 5, cursorY = 0)
        assertFalse(predictor.reconcile(f2, nowMs = 1_090L, srttMs = 150L))
        assertEquals(listOf('a'), predictor.cells().map { it.ch })
        assertEquals(6, predictor.cursorX)
        assertTrue(predictor.onInput("b".toByteArray(), f2, nowMs = 1_095L, srttMs = 150L))
        assertEquals(listOf(5 to 'a', 6 to 'b'), predictor.cells().map { it.column to it.ch })

        // 3. Server echoes the SECOND 'a' -> retires 'a' and leaves 'b' pending at column 6.
        val f3 = frameOf(cursorX = 6, cursorY = 0, cells = mapOf((5 to 0) to 'a'))
        assertTrue(predictor.reconcile(f3, nowMs = 1_150L, srttMs = 150L))
        assertEquals(listOf(6 to 'b'), predictor.cells().map { it.column to it.ch })

        // 4. Server echoes 'b' -> all predictions confirmed.
        val f4 = frameOf(cursorX = 7, cursorY = 0, cells = mapOf((5 to 0) to 'a', (6 to 0) to 'b'))
        assertTrue(predictor.reconcile(f4, nowMs = 1_180L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun sameCharBackspaceAndRetypeCoalescedIntoSingleFrameSettlesWithoutFalseStall() {
        var stalls = 0
        val predictor = EchoPredictor().apply {
            setRemoteEcho(true)
            onEchoStalled = { stalls++ }
        }
        val f0 = frameOf(cursorX = 5, cursorY = 0)
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 1_000L, srttMs = 100L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 1_005L, srttMs = 100L))
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 1_010L, srttMs = 100L))

        // Server coalesced 'a' + BS + 'a' into a single frame with no subsequent frames.
        val coalesced = frameOf(cursorX = 6, cursorY = 0, cells = mapOf((5 to 0) to 'a'))
        assertFalse(predictor.reconcile(coalesced, nowMs = 1_080L, srttMs = 100L))
        assertTrue(predictor.reconcile(coalesced, nowMs = 1_700L, srttMs = 100L))
        assertFalse(predictor.hasPredictions)
        assertEquals(0, stalls)
        assertTrue(predictor.isRemoteEchoEnabled)
    }

    @Test
    fun ambiguousRetypeDoesNotLeakAcrossBackspaceToDifferentChar() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val f0 = frameOf(cursorX = 0, cursorY = 0)

        // "a" -> BS -> "a" (creates ambiguity for 'a') -> BS -> "b" (never backspaced).
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 0L, srttMs = 200L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 10L, srttMs = 200L))
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 20L, srttMs = 200L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 30L, srttMs = 200L))
        assertTrue(predictor.onInput("b".toByteArray(), f0, nowMs = 40L, srttMs = 200L))

        // Server echoes unambiguous 'b' -> must confirm immediately without waiting for expiry.
        val f1 = frameOf(cursorX = 1, cursorY = 0, cells = mapOf((0 to 0) to 'b'))
        assertTrue(predictor.reconcile(f1, nowMs = 150L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)

        // Pressing backspace now deletes server-confirmed 'b' and must enter cooldown.
        assertFalse(predictor.onInput(byteArrayOf(0x7F), f1, nowMs = 160L, srttMs = 200L))
        assertFalse(predictor.onInput("c".toByteArray(), f1, nowMs = 165L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)
    }

    @Test
    fun doubleBackspaceAndRetypeOfSameCharTracksBothPriorInFlightEchoes() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val f0 = frameOf(cursorX = 0, cursorY = 0)

        // Three 'a's separated by two backspaces -> two stale 'a' echoes may arrive first.
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 0L, srttMs = 200L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 10L, srttMs = 200L))
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 20L, srttMs = 200L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), f0, nowMs = 30L, srttMs = 200L))
        assertTrue(predictor.onInput("a".toByteArray(), f0, nowMs = 40L, srttMs = 200L))

        val echoedA = frameOf(cursorX = 1, cursorY = 0, cells = mapOf((0 to 0) to 'a'))
        // 1st stale 'a' + 1st BS blank
        assertFalse(predictor.reconcile(echoedA, nowMs = 100L, srttMs = 200L))
        assertFalse(predictor.reconcile(f0, nowMs = 110L, srttMs = 200L))
        // 2nd stale 'a' + 2nd BS blank
        assertFalse(predictor.reconcile(echoedA, nowMs = 120L, srttMs = 200L))
        assertFalse(predictor.reconcile(f0, nowMs = 130L, srttMs = 200L))
        // 3rd (final) 'a' confirms immediately.
        assertTrue(predictor.reconcile(echoedA, nowMs = 140L, srttMs = 200L))
        assertFalse(predictor.hasPredictions)
    }

    private fun frameOf(
        columns: Int = 20,
        rows: Int = 5,
        cursorX: Int = 0,
        cursorY: Int = 0,
        inputFlags: Int = 0,
        cells: Map<Pair<Int, Int>, Char> = emptyMap(),
    ): TerminalFrame {
        val rowData = Array(rows) { r ->
            val row = TerminalFrame.Row.blank(columns, 0xFFFFFFFF.toInt(), 0xFF000000.toInt())
            val codePoints = ArrayList<Int>()
            for ((pos, ch) in cells) {
                if (pos.second != r) continue
                row.textStart[pos.first] = codePoints.size
                row.textLength[pos.first] = 1
                codePoints.add(ch.code)
            }
            row.text = codePoints.toIntArray()
            row.textUsed = row.text.size
            row
        }
        return TerminalFrame(
            columns = columns,
            rows = rows,
            cursorX = cursorX,
            cursorY = cursorY,
            cursorStyle = TerminalFrame.CURSOR_BLOCK,
            foreground = 0xFFFFFFFF.toInt(),
            background = 0xFF000000.toInt(),
            scrollTotal = rows,
            scrollOffset = 0,
            scrollVisible = rows,
            inputFlags = inputFlags,
            cellWidthPx = 10,
            cellHeightPx = 20,
            images = emptyList(),
            rowData = rowData,
        )
    }
}
