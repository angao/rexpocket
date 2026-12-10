package me.leaver.rexpocket.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Property-based and counterexample regression tests for [EchoPredictor].
 */
class EchoPredictorPropertyTest {

    @Test
    fun backspaceThenRetypeDoesNotTriggerFalseMismatchOnIntermediateServerEcho() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val initial = frameOf(cursorX = 0, cursorY = 0)

        // User types "ab", backspaces 'b', and types 'c' while RTT hides server echoes.
        assertTrue(predictor.onInput("ab".toByteArray(), initial, nowMs = 1_000L, srttMs = 150L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), initial, nowMs = 1_010L, srttMs = 150L))
        assertTrue(predictor.onInput("c".toByteArray(), initial, nowMs = 1_020L, srttMs = 150L))
        assertEquals(listOf('a', 'c'), predictor.cells().map { it.ch })

        // Intermediate frame arrives where server echoed "ab" before processing 0x7F + 'c'.
        val intermediate = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((0 to 0) to 'a', (1 to 0) to 'b'))
        assertTrue(predictor.reconcile(intermediate, nowMs = 1_120L, srttMs = 150L))
        // 'a' is confirmed; 'c' stays pending (no false divergence cooldown!).
        assertEquals(listOf('c'), predictor.cells().map { it.ch })

        // Server applies 0x7F and echoes 'c'.
        val finalFrame = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((0 to 0) to 'a', (1 to 0) to 'c'))
        assertTrue(predictor.reconcile(finalFrame, nowMs = 1_180L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)

        // Predictor is NOT stuck in mismatch cooldown: next keystroke still predicts.
        assertTrue(predictor.onInput("d".toByteArray(), finalFrame, nowMs = 1_200L, srttMs = 150L))
        assertEquals(listOf('d'), predictor.cells().map { it.ch })
    }

    @Test
    fun realServerDivergenceStillClearsAndTriggersCooldown() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val initial = frameOf(cursorX = 0, cursorY = 0)
        assertTrue(predictor.onInput("ab".toByteArray(), initial, nowMs = 1_000L, srttMs = 150L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), initial, nowMs = 1_010L, srttMs = 150L))
        assertTrue(predictor.onInput("c".toByteArray(), initial, nowMs = 1_020L, srttMs = 150L))

        // Server printed 'Z' (never typed by user) at col 1 -> true divergence.
        val diverged = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((0 to 0) to 'a', (1 to 0) to 'Z'))
        assertTrue(predictor.reconcile(diverged, nowMs = 1_120L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
        assertFalse(predictor.onInput("d".toByteArray(), diverged, nowMs = 1_200L, srttMs = 150L))
    }

    @Test
    fun onInputClearsStalePredictionsWhenFrameCursorMovedToNewRow() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val row0 = frameOf(cursorX = 0, cursorY = 0)
        assertTrue(predictor.onInput("a".toByteArray(), row0, nowMs = 1_000L, srttMs = 150L))
        val row1 = frameOf(cursorX = 3, cursorY = 1)
        assertTrue(predictor.onInput("b".toByteArray(), row1, nowMs = 1_050L, srttMs = 150L))
        assertEquals(1, predictor.cells().size)
        assertEquals(3, predictor.cells()[0].column)
        assertEquals(1, predictor.cells()[0].row)
        assertEquals('b', predictor.cells()[0].ch)
    }

    @Test
    fun nonPredictableInputClearsTransientCharsEvenWhenPendingIsEmpty() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val initial = frameOf(cursorX = 0, cursorY = 0)

        assertTrue(predictor.onInput("a".toByteArray(), initial, nowMs = 1_000L, srttMs = 150L))
        assertTrue(predictor.onInput(byteArrayOf(0x7F), initial, nowMs = 1_010L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)

        // Pressing Enter cancels any leftover transient tracking without triggering a false redraw.
        assertFalse(predictor.onInput("\r".toByteArray(), initial, nowMs = 1_020L, srttMs = 150L))

        // Even if cell (0,0) shows 'a' after a scroll/prompt redraw, typing at col 1 still predicts.
        val nextPrompt = frameOf(cursorX = 1, cursorY = 0, cells = mapOf((0 to 0) to 'a'))
        assertTrue(predictor.onInput("b".toByteArray(), nextPrompt, nowMs = 1_050L, srttMs = 150L))
        assertEquals(listOf('b'), predictor.cells().map { it.ch })
        assertEquals(1, predictor.cells()[0].column)
    }

    @Test
    fun onInputClearsStalePredictionsWhenServerCursorMovedBackwards() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frameAtCol2 = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((0 to 0) to 'a', (1 to 0) to 'b'))
        assertTrue(predictor.onInput("c".toByteArray(), frameAtCol2, nowMs = 1_000L, srttMs = 150L))
        assertEquals(2, predictor.cells()[0].column)

        // New keystroke arrives before reconcile() after an earlier backspace moved cursorX to 1.
        val frameAfterBs = frameOf(cursorX = 1, cursorY = 0, cells = mapOf((0 to 0) to 'a'))
        assertTrue(predictor.onInput("d".toByteArray(), frameAfterBs, nowMs = 1_050L, srttMs = 150L))
        assertEquals(1, predictor.cells().size)
        assertEquals(1, predictor.cells()[0].column)
        assertEquals('d', predictor.cells()[0].ch)
    }

    @Test
    fun reconcileClearsStalePredictionsWhenServerCursorMovesBackwards() {
        val predictor = EchoPredictor().apply { setRemoteEcho(true) }
        val frameAtCol2 = frameOf(cursorX = 2, cursorY = 0, cells = mapOf((0 to 0) to 'a', (1 to 0) to 'b'))
        assertTrue(predictor.onInput("c".toByteArray(), frameAtCol2, nowMs = 1_000L, srttMs = 150L))
        assertEquals(2, predictor.cells()[0].column)

        // An earlier backspace lands on the server and moves cursorX back to 1 (< pending[0].column).
        val frameAfterBs = frameOf(cursorX = 1, cursorY = 0, cells = mapOf((0 to 0) to 'a'))
        assertTrue(predictor.reconcile(frameAfterBs, nowMs = 1_050L, srttMs = 150L))
        assertFalse(predictor.hasPredictions)
        // Must clear cleanly without disabling echo or entering mismatch cooldown.
        assertTrue(predictor.onInput("d".toByteArray(), frameAfterBs, nowMs = 1_060L, srttMs = 150L))
        assertEquals(1, predictor.cells()[0].column)
    }

    @Test
    fun delayedEchoSimulationMaintainsBoundsAndDrainsCleanly() {
        val rng = Random(20250111L)
        repeat(100) { trial ->
            val cols = rng.nextInt(12, 80)
            val rows = rng.nextInt(3, 20)
            val row = rng.nextInt(0, rows)
            val startCol = rng.nextInt(0, cols - 4)
            var stalled = 0
            val predictor = EchoPredictor().apply {
                setRemoteEcho(true)
                onEchoStalled = { stalled++ }
            }

            val wire = ArrayDeque<Byte>()
            val serverLine = StringBuilder()
            var now = 1_000L
            val srtt = 150L

            fun serverFrame(): TerminalFrame {
                val map = HashMap<Pair<Int, Int>, Char>()
                for (i in serverLine.indices) map[(startCol + i) to row] = serverLine[i]
                return frameOf(
                    columns = cols,
                    rows = rows,
                    cursorX = startCol + serverLine.length,
                    cursorY = row,
                    cells = map,
                )
            }

            fun applyServerByte(b: Byte) {
                val v = b.toInt() and 0xFF
                if (v == 0x7F) {
                    if (serverLine.isNotEmpty()) serverLine.deleteCharAt(serverLine.lastIndex)
                } else {
                    serverLine.append(v.toChar())
                }
            }

            // Track logical client buffer length so we only emit backspaces on our own unconfirmed chars
            var clientLen = 0
            repeat(30) {
                now += 5L
                val frame = serverFrame()
                val doBackspace = clientLen > serverLine.length && rng.nextInt(4) == 0
                val byte: Byte = if (doBackspace) {
                    clientLen--
                    0x7F.toByte()
                } else if (startCol + clientLen < cols - 2) {
                    clientLen++
                    ('a'.code + rng.nextInt(0, 26)).toByte()
                } else {
                    return@repeat
                }
                wire.addLast(byte)
                predictor.onInput(byteArrayOf(byte), frame, nowMs = now, srttMs = srtt)

                // Assert structural invariants after every input
                assertTrue("trial=$trial max pending", predictor.cells().size <= EchoPredictor.MAX_PENDING)
                for (cell in predictor.cells()) {
                    assertTrue("trial=$trial col bounds", cell.column in 0 until cols - 1)
                    assertEquals("trial=$trial row invariant", row, cell.row)
                }

                // Randomly deliver 0..2 server bytes and reconcile
                repeat(rng.nextInt(0, 3)) {
                    if (wire.isNotEmpty()) applyServerByte(wire.removeFirst())
                }
                predictor.reconcile(serverFrame(), nowMs = now + 2L, srttMs = srtt)
            }

            // Drain all remaining in-flight bytes on server
            while (wire.isNotEmpty()) {
                applyServerByte(wire.removeFirst())
                now += 5L
                predictor.reconcile(serverFrame(), nowMs = now, srttMs = srtt)
            }
            assertFalse("trial=$trial pending drained", predictor.hasPredictions)
            assertEquals("trial=$trial cursorX reset", -1, predictor.cursorX)
            assertEquals("trial=$trial cursorY reset", -1, predictor.cursorY)
            assertEquals("trial=$trial no echo stall", 0, stalled)
        }
    }

    @Test
    fun delayedTypoCorrectionSimulationNeverTriggersFalseMismatchCooldown() {
        val rng = Random(20250113L)
        repeat(100) { trial ->
            val cols = rng.nextInt(16, 80)
            val rows = rng.nextInt(3, 20)
            val row = rng.nextInt(0, rows)
            val startCol = rng.nextInt(0, cols - 4)
            var stalled = 0
            val predictor = EchoPredictor().apply {
                setRemoteEcho(true)
                onEchoStalled = { stalled++ }
            }

            val wire = ArrayDeque<Byte>()
            val serverLine = StringBuilder()
            val clientLine = StringBuilder()
            val deletedAtCol = HashMap<Int, MutableSet<Char>>()
            var now = 1_000L
            val srtt = 150L

            fun serverFrame(): TerminalFrame {
                val map = HashMap<Pair<Int, Int>, Char>()
                for (i in serverLine.indices) map[(startCol + i) to row] = serverLine[i]
                return frameOf(
                    columns = cols,
                    rows = rows,
                    cursorX = startCol + serverLine.length,
                    cursorY = row,
                    cells = map,
                )
            }

            fun applyServerByte(b: Byte) {
                val v = b.toInt() and 0xFF
                if (v == 0x7F) {
                    if (serverLine.isNotEmpty()) serverLine.deleteCharAt(serverLine.lastIndex)
                } else {
                    serverLine.append(v.toChar())
                }
            }

            repeat(30) {
                now += 5L
                val frame = serverFrame()
                val doBackspace = clientLine.length > serverLine.length && rng.nextInt(4) == 0
                val byte: Byte = if (doBackspace) {
                    val col = startCol + clientLine.length - 1
                    deletedAtCol.getOrPut(col) { HashSet() }.add(clientLine[clientLine.lastIndex])
                    clientLine.deleteCharAt(clientLine.lastIndex)
                    0x7F.toByte()
                } else if (startCol + clientLine.length < cols - 2) {
                    val col = startCol + clientLine.length
                    val forbidden = deletedAtCol[col].orEmpty()
                    val choices = ('a'..'z').filter { it !in forbidden }
                    val ch = choices[rng.nextInt(choices.size)]
                    clientLine.append(ch)
                    ch.code.toByte()
                } else {
                    return@repeat
                }
                wire.addLast(byte)
                predictor.onInput(byteArrayOf(byte), frame, nowMs = now, srttMs = srtt)

                repeat(rng.nextInt(0, 3)) {
                    if (wire.isNotEmpty()) applyServerByte(wire.removeFirst())
                }
                predictor.reconcile(serverFrame(), nowMs = now + 2L, srttMs = srtt)
            }

            while (wire.isNotEmpty()) {
                applyServerByte(wire.removeFirst())
                now += 5L
                predictor.reconcile(serverFrame(), nowMs = now, srttMs = srtt)
            }
            assertFalse("trial=$trial pending drained", predictor.hasPredictions)
            assertEquals("trial=$trial no echo stall", 0, stalled)
            val settled = serverFrame()
            assertTrue(
                "trial=$trial predictor entered false mismatch cooldown",
                predictor.onInput("x".toByteArray(), settled, nowMs = now + 1L, srttMs = srtt),
            )
            assertEquals("trial=$trial post-drain col", startCol + serverLine.length, predictor.cells()[0].column)
        }
    }

    private fun frameOf(
        columns: Int = 20,
        rows: Int = 5,
        cursorX: Int = 0,
        cursorY: Int = 0,
        inputFlags: Int = 0,
        cells: Map<Pair<Int, Int>, Char> = emptyMap(),
    ): TerminalFrame {
        val total = columns * rows
        val flags = IntArray(total) { TerminalFrame.FLAG_FG_DEFAULT or TerminalFrame.FLAG_BG_DEFAULT }
        val fg = IntArray(total) { 0xFFFFFFFF.toInt() }
        val bg = IntArray(total) { 0xFF000000.toInt() }
        val widths = ByteArray(total) { 1 }
        val links = BooleanArray(total)
        val textStart = IntArray(total)
        val textLength = IntArray(total)
        val codePoints = ArrayList<Int>()
        for ((pos, ch) in cells) {
            val idx = pos.second * columns + pos.first
            textStart[idx] = codePoints.size
            textLength[idx] = 1
            codePoints.add(ch.code)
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
            flags = flags,
            fg = fg,
            bg = bg,
            widths = widths,
            links = links,
            textStart = textStart,
            textLength = textLength,
            text = codePoints.toIntArray(),
        )
    }
}
