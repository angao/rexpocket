package me.leaver.rexpocket.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.terminal.SnapshotStream
import me.leaver.rexpocket.terminal.TerminalSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests [collectTerminalFeeds] lifecycle, boundaries, over-budget drops, reconnects, and ordering. */
class TerminalPaneFeedTest {
    private val sessions = mutableListOf<TerminalSession>()

    @After
    fun tearDown() {
        sessions.forEach { it.close() }
    }

    private fun realSnapshot(): ByteArray =
        javaClass.getResourceAsStream("/rex-stream.bin")!!.readBytes().copyOfRange(0, SNAPSHOT_BYTES)

    private fun readyEndOffset(snapshot: ByteArray): Int {
        var at = 10
        while (at + 10 <= snapshot.size) {
            val tag = (snapshot[at].toInt() and 0xff) or ((snapshot[at + 1].toInt() and 0xff) shl 8)
            val len = (snapshot[at + 2].toInt() and 0xff) or
                    ((snapshot[at + 3].toInt() and 0xff) shl 8) or
                    ((snapshot[at + 4].toInt() and 0xff) shl 16) or
                    ((snapshot[at + 5].toInt() and 0xff) shl 24)
            at += 10 + len
            if (tag == 5) return at
        }
        error("TAG_READY not found")
    }

    @Test
    fun streamsSnapshotInChunksThenAppliesResizeAndOutputInOrder() = runBlocking {
        val snapshot = realSnapshot()
        val readyEnd = readyEndOffset(snapshot)
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()
        val events = mutableListOf<String>()
        val outputSizes = mutableListOf<Int>()

        val feeds = flowOf(
            TerminalFeed.Snapshot(snapshot.copyOfRange(0, readyEnd - 4), start = true, end = false),
            TerminalFeed.Snapshot(snapshot.copyOfRange(readyEnd - 4, readyEnd), start = false, end = false),
            TerminalFeed.Snapshot(snapshot.copyOfRange(readyEnd, snapshot.size), start = false, end = true),
            TerminalFeed.Resize(columns = 64, rows = 20, cellWidthPx = 9, cellHeightPx = 18),
            TerminalFeed.Output("after-resize".toByteArray()),
        )

        collectTerminalFeeds(
            blockId = "b1",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            onEvent = { events += it },
            onOutputBytes = { outputSizes += it },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 100L },
        )

        assertEquals(1, attached.size)
        val session = requireNotNull(current)
        val frame = requireNotNull(session.frame())
        assertEquals(64, frame.columns)
        assertEquals(20, frame.rows)
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("after-resize"))
        assertEquals(listOf("after-resize".length), outputSizes)
        assertTrue(events.any { it.contains("screen after") })
        assertTrue(events.any { it.contains("scrollback restored") })
    }

    @Test
    fun overBudgetAfterReadyKeepsScreenSkipsRestOfSnapshotAndContinuesOutput() = runBlocking {
        val snapshot = realSnapshot()
        val readyEnd = readyEndOffset(snapshot)
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()
        val events = mutableListOf<String>()

        val feeds = flowOf(
            TerminalFeed.Snapshot(snapshot.copyOfRange(0, readyEnd), start = true, end = false),
            TerminalFeed.Snapshot(ByteArray(32) { 1 }, start = false, end = false),
            TerminalFeed.Snapshot(ByteArray(32) { 2 }, start = false, end = true),
            TerminalFeed.Output("still-alive".toByteArray()),
        )

        collectTerminalFeeds(
            blockId = "b2",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            onEvent = { events += it },
            decoderFactory = { SnapshotStream(maxBytes = readyEnd.toLong(), remoteSized = true) },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        assertEquals(1, attached.size)
        val frame = requireNotNull(current?.frame())
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("still-alive"))
        assertTrue(events.any { it.contains("scrollback dropped") })
    }

    @Test
    fun overBudgetBeforeReadyFallsBackToEmptyTerminalOnFirstOutput() = runBlocking {
        val snapshot = realSnapshot()
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()
        val events = mutableListOf<String>()

        val feeds = flowOf(
            TerminalFeed.Snapshot(snapshot, start = true, end = true),
            TerminalFeed.Output("fallback-ok".toByteArray()),
        )

        collectTerminalFeeds(
            blockId = "b3",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            onEvent = { events += it },
            decoderFactory = { SnapshotStream(maxBytes = 16L, remoteSized = true) },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        assertEquals(1, attached.size)
        val frame = requireNotNull(current?.frame())
        assertEquals("fallback-ok", frame.rowText(0).trimEnd())
        assertTrue(events.any { it.contains("scrollback dropped") })
        assertTrue(events.any { it.contains("starting empty") })
    }

    @Test
    fun reconnectStartingNewSnapshotReplacesAbandonedPartialSnapshot() = runBlocking {
        val snapshot = realSnapshot()
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()

        val feeds = flowOf(
            // Abandoned partial snapshot (never reaches READY or FINISH).
            TerminalFeed.Snapshot(snapshot.copyOfRange(0, 24), start = true, end = false),
            // Fresh snapshot from reconnect opens with start = true.
            TerminalFeed.Snapshot(snapshot, start = true, end = true),
            TerminalFeed.Output("reconnected".toByteArray()),
        )

        collectTerminalFeeds(
            blockId = "b4",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        assertEquals(1, attached.size)
        val frame = requireNotNull(current?.frame())
        val text = (0 until frame.rows).joinToString("\n") { frame.rowText(it).trimEnd() }
        assertTrue(text, text.contains("reconnected"))
    }

    @Test
    fun cutSnapshotEndingAtReadyAttachesAndClosesDecoder() = runBlocking {
        val snapshot = realSnapshot()
        val cut = snapshot.copyOfRange(0, readyEndOffset(snapshot))
        var current: TerminalSession? = null
        var closedCount = 0

        val feeds = flowOf(
            TerminalFeed.Snapshot(cut, start = true, end = true),
            TerminalFeed.Resize(70, 20, 8, 16),
        )

        collectTerminalFeeds(
            blockId = "b5",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                current = s
            },
            decoderFactory = {
                object : SnapshotStream(remoteSized = true) {
                    override fun close() {
                        closedCount++
                        super.close()
                    }
                }
            },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        val session = requireNotNull(current)
        assertEquals(70, session.frame()!!.columns)
        assertEquals(20, session.frame()!!.rows)
        assertTrue("cut snapshot must close its decoder", closedCount >= 1)
    }

    @Test
    fun cancellationMidSnapshotClosesActiveDecoder() = runBlocking {
        val snapshot = realSnapshot()
        var closedCount = 0
        val job = launch {
            collectTerminalFeeds(
                blockId = "b6",
                feeds = flow {
                    emit(TerminalFeed.Snapshot(snapshot.copyOfRange(0, 24), start = true, end = false))
                    throw CancellationException("pane switched")
                },
                currentSession = { null },
                attach = { sessions += it },
                decoderFactory = {
                    object : SnapshotStream(remoteSized = true) {
                        override fun close() {
                            closedCount++
                            super.close()
                        }
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
                clockMs = { 0L },
            )
        }
        job.join()
        assertEquals(1, closedCount)
    }

    @Test
    fun unreadableSnapshotFollowedBySecondSnapshotRestoresCleanly() = runBlocking {
        val snapshot = realSnapshot()
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()

        val feeds = flowOf(
            TerminalFeed.Snapshot("GHOSTSNP\u0063\u0000bad".toByteArray(), start = true, end = false),
            TerminalFeed.Snapshot("tail".toByteArray(), start = false, end = true),
            TerminalFeed.Snapshot(snapshot, start = true, end = true),
        )

        collectTerminalFeeds(
            blockId = "b7",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        assertEquals(1, attached.size)
        assertSame(attached.single(), current)
    }

    @Test
    fun resizeBeforeOutputWithoutSnapshotCreatesEmptySessionWithServerDimensions() = runBlocking {
        val snapshot = realSnapshot()
        var current: TerminalSession? = null
        val attached = mutableListOf<TerminalSession>()
        val events = mutableListOf<String>()

        val feeds = flowOf(
            TerminalFeed.Snapshot(snapshot, start = true, end = true),
            TerminalFeed.Resize(columns = 100, rows = 36, cellWidthPx = 9, cellHeightPx = 18),
            TerminalFeed.Output("sized-ok".toByteArray()),
        )

        collectTerminalFeeds(
            blockId = "b8",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                attached += s
                current = s
            },
            onEvent = { events += it },
            decoderFactory = { SnapshotStream(maxBytes = 16L, remoteSized = true) },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { 0L },
        )

        assertEquals(1, attached.size)
        val frame = requireNotNull(current?.frame())
        assertEquals(100, frame.columns)
        assertEquals(36, frame.rows)
        assertEquals(9, frame.cellWidthPx)
        assertEquals(18, frame.cellHeightPx)
        assertEquals("sized-ok", frame.rowText(0).trimEnd())
        assertTrue(events.any { it.contains("starting empty") })
    }

    @Test
    fun reconnectSnapshotResetsTimingBaselineWhileInitialSnapshotIncludesWaitTime() = runBlocking {
        val snapshot = realSnapshot()
        var current: TerminalSession? = null
        val events = mutableListOf<String>()
        var nowMs = 1_000L

        val feeds = flow {
            nowMs = 1_120L
            emit(TerminalFeed.Snapshot(snapshot, start = true, end = true))
            // Simulate a long-lived stream reconnecting with a fresh snapshot 5 minutes later.
            nowMs = 301_000L
            emit(TerminalFeed.Snapshot(snapshot, start = true, end = true))
        }

        collectTerminalFeeds(
            blockId = "b9",
            feeds = feeds,
            currentSession = { current },
            attach = { s ->
                sessions += s
                current = s
                nowMs += 15L
            },
            onEvent = { events += it },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { nowMs },
        )

        val screenEvents = events.filter { it.contains("screen after") }
        val scrollbackEvents = events.filter { it.contains("scrollback restored after") }
        assertEquals(listOf("pane b9: screen after 120ms", "pane b9: screen after 0ms"), screenEvents)
        assertEquals(
            listOf("pane b9: scrollback restored after 135ms", "pane b9: scrollback restored after 15ms"),
            scrollbackEvents,
        )
    }

    private companion object {
        const val SNAPSHOT_BYTES = 1260
    }
}
