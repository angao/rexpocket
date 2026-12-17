package me.leaver.rexpocket.terminal

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests [SnapshotStream] and [TerminalSession] incremental snapshot decoding against the real
 * native `libghostty-vt` host library.
 */
class SnapshotStreamTest {
    private val sessions = mutableListOf<TerminalSession>()
    private val streams = mutableListOf<SnapshotStream>()

    @After
    fun tearDown() {
        streams.forEach { it.close() }
        sessions.forEach { it.close() }
    }

    private fun realSnapshot(): ByteArray =
        javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes().copyOfRange(0, SNAPSHOT_BYTES)

    /** Returns the byte offset immediately after `TAG_READY` (tag 5) inside a valid GHOSTSNP snapshot. */
    private fun readyEndOffset(snapshot: ByteArray): Int {
        var at = 10 // "GHOSTSNP" + u16 version
        while (at + 10 <= snapshot.size) {
            val tag = (snapshot[at].toInt() and 0xff) or ((snapshot[at + 1].toInt() and 0xff) shl 8)
            val len = (snapshot[at + 2].toInt() and 0xff) or
                    ((snapshot[at + 3].toInt() and 0xff) shl 8) or
                    ((snapshot[at + 4].toInt() and 0xff) shl 16) or
                    ((snapshot[at + 5].toInt() and 0xff) shl 24)
            at += 10 + len
            if (tag == 5) return at
        }
        error("TAG_READY not found in test fixture")
    }

    @Test
    fun incrementalFeedRestoresScreenAtReadyAndHistoryAfterFinish() {
        val snapshot = realSnapshot()
        val readyEnd = readyEndOffset(snapshot)
        val decoder = SnapshotStream().also { streams += it }

        // Before READY completes, decoder asks for more bytes and ready() stays null.
        assertEquals(SnapshotStream.MORE_TO_COME, decoder.feed(snapshot.copyOfRange(0, readyEnd - 1)))
        assertNull(decoder.ready())

        // Completing READY allows the screen to attach before FINISH arrives.
        assertEquals(SnapshotStream.SCREEN_IN, decoder.feed(snapshot.copyOfRange(readyEnd - 1, readyEnd)))
        assertEquals(SnapshotStream.SCREEN_IN, decoder.feed(ByteArray(0)))
        val session = requireNotNull(decoder.ready()) { "expected restored session at READY" }
        sessions += session
        assertNull("ready() returns the session only once", decoder.ready())

        var changes = 0
        session.onChanged = { changes++ }

        val screenText = (0 until session.frame()!!.rows).joinToString("\n") { session.frame()!!.rowText(it).trimEnd() }
        assertTrue(screenText, screenText.contains("λ🦀"))

        // Feeding the remaining bytes through FINISH enables history restoration.
        assertEquals(SnapshotStream.WHOLE, decoder.feed(snapshot.copyOfRange(readyEnd, snapshot.size)))
        var batches = 0
        while (true) {
            val rows = decoder.history(maxPages = 1)
            if (rows < 0) {
                assertEquals(SnapshotStream.HISTORY_DONE, rows)
                break
            }
            batches++
        }
        assertEquals(batches, changes)
        assertEquals(SnapshotStream.HISTORY_DONE, decoder.history())
    }

    @Test
    fun cutSnapshotEndingAtReadyRestoresActiveScreen() {
        val snapshot = realSnapshot()
        val cut = snapshot.copyOfRange(0, readyEndOffset(snapshot))
        val session = requireNotNull(TerminalSession.restore(cut)) { "cut snapshot should still restore screen" }
        sessions += session

        val frame = requireNotNull(session.frame())
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("λ🦀"))
    }

    @Test
    fun overBudgetAfterReadyKeepsScreenAndAllowsSubsequentResize() {
        val snapshot = realSnapshot()
        val readyEnd = readyEndOffset(snapshot)
        val decoder = SnapshotStream(maxBytes = readyEnd.toLong(), remoteSized = true).also { streams += it }

        assertEquals(SnapshotStream.SCREEN_IN, decoder.feed(snapshot.copyOfRange(0, readyEnd)))
        val session = requireNotNull(decoder.ready())
        sessions += session
        val initial = requireNotNull(session.frame())
        val targetCols = initial.columns + 5

        // Exceeding the budget frees the decoder while keeping the restored screen usable.
        assertEquals(SnapshotStream.OVER_BUDGET, decoder.feed(snapshot.copyOfRange(readyEnd, snapshot.size)))
        assertEquals(SnapshotStream.HISTORY_DONE, decoder.history())

        session.applyRemoteResize(targetCols, initial.rows, 8, 16)
        assertEquals(targetCols, session.frame()!!.columns)
    }

    @Test
    fun overBudgetBeforeReadyFreesDecoderAndCannotRestore() {
        val snapshot = realSnapshot()
        val decoder = SnapshotStream(maxBytes = 32L).also { streams += it }
        assertEquals(SnapshotStream.OVER_BUDGET, decoder.feed(snapshot))
        assertNull(decoder.ready())
        assertEquals(SnapshotStream.NOT_A_SNAPSHOT, decoder.feed(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun closingTerminalBeforeDecoderFreesDecoderSafely() {
        val snapshot = realSnapshot()
        val decoder = SnapshotStream(remoteSized = true).also { streams += it }
        assertEquals(SnapshotStream.WHOLE, decoder.feed(snapshot))
        val session = requireNotNull(decoder.ready())

        // TerminalSession.close() must free the borrowed decoder first so no native UAF occurs.
        session.close()
        assertNull(session.frame())
        assertEquals(SnapshotStream.HISTORY_DONE, decoder.history())
        decoder.close()
    }

    @Test
    fun invalidMagicAndUnsupportedVersionFailFast() {
        val wrongMagic = SnapshotStream().also { streams += it }
        assertEquals(SnapshotStream.NOT_A_SNAPSHOT, wrongMagic.feed("NOTASNAPSHOT".toByteArray()))
        assertNull(wrongMagic.ready())

        val wrongVersion = SnapshotStream().also { streams += it }
        val badHeader = "GHOSTSNP".toByteArray() + byteArrayOf(99, 0)
        assertEquals(SnapshotStream.NOT_A_SNAPSHOT, wrongVersion.feed(badHeader))
        assertNull(wrongVersion.ready())
    }

    @Test
    fun feedWithOffsetDefaultsLengthToRemainingBytes() {
        val snapshot = realSnapshot()
        val padded = ByteArray(16 + snapshot.size)
        System.arraycopy(snapshot, 0, padded, 16, snapshot.size)
        val decoder = SnapshotStream().also { streams += it }
        assertEquals(SnapshotStream.WHOLE, decoder.feed(padded, offset = 16))
        val session = requireNotNull(decoder.ready())
        sessions += session
        val frame = requireNotNull(session.frame())
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("λ🦀"))
    }

    private companion object {
        const val SNAPSHOT_BYTES = 1260
    }
}
