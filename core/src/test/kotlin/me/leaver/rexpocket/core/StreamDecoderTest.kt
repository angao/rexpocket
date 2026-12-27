package me.leaver.rexpocket.core

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamDecoderTest {
    private val nonce = 17907718046957349611uL

    private fun snapshot(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("GHOSTSNP".toByteArray())
        out.write(byteArrayOf(1, 0))
        for ((tag, payload) in listOf(1 to "terminal", 2 to "screen", 5 to "", 6 to "")) {
            val body = payload.toByteArray()
            out.write(byteArrayOf(tag.toByte(), 0))
            out.write(le32(body.size))
            out.write(byteArrayOf(0, 0, 0, 0)) // the CRC is the decoder's business, not the splitter's
            out.write(body)
        }
        return out.toByteArray()
    }

    private fun le32(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())

    private fun rex(json: String, nonce: ULong = this.nonce) = "\u001b_rex1;$nonce;$json\u001b\\".toByteArray()

    @Test
    fun theSnapshotIsSplitOffAndTheOutputAfterItIsKept() {
        val stream = snapshot() + "hello\r\n".toByteArray()
        val feeds = StreamDecoder(nonce).feed(stream)
        assertEquals(2, feeds.size)
        val snap = feeds[0] as TerminalFeed.Snapshot
        assertTrue(snap.start)
        assertTrue(snap.end)
        assertArrayEquals(snapshot(), snap.bytes)
        assertEquals("hello\r\n", (feeds[1] as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun aStreamSplitAcrossMessagesComesOutTheSame() {
        val stream =
            snapshot() + "line 1\r\n".toByteArray() + rex("""{"type":"resize","cols":80}""") +
                "line 2\r\n".toByteArray()
        val decoder = StreamDecoder(nonce)
        val snapOut = java.io.ByteArrayOutputStream()
        val out = java.io.ByteArrayOutputStream()
        var starts = 0
        var ends = 0
        // One byte at a time: the worst case a WebSocket can hand over.
        for (b in stream) {
            for (feed in decoder.feed(byteArrayOf(b))) {
                when (feed) {
                    is TerminalFeed.Snapshot -> {
                        if (feed.start) starts++
                        if (feed.end) ends++
                        snapOut.write(feed.bytes)
                    }

                    is TerminalFeed.Output -> out.write(feed.bytes)

                    is TerminalFeed.Resize -> Unit
                }
            }
        }
        assertEquals(1, starts)
        assertEquals(1, ends)
        assertArrayEquals(snapshot(), snapOut.toByteArray())
        assertEquals("line 1\r\nline 2\r\n", out.toString())
    }

    @Test
    fun rexOwnMessagesAreDropped() {
        val stream = snapshot() + "a".toByteArray() + rex("""{"type":"theme"}""") + "b".toByteArray()
        val feeds = StreamDecoder(nonce).feed(stream)
        assertEquals("ab", (feeds.last() as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun aMessageAProgramPrintedIsKept() {
        // Another client's message: the nonce differs, so it is program output and must reach the screen.
        val printed = rex("""{"type":"resize"}""", nonce = nonce + 1uL)
        val feeds = StreamDecoder(nonce).feed(snapshot() + printed)
        assertArrayEquals(printed, (feeds.last() as TerminalFeed.Output).bytes)
    }

    @Test
    fun anOrdinaryApcSequenceIsUntouched() {
        val kitty = "\u001b_Gi=1;AAAA\u001b\\".toByteArray()
        val feeds = StreamDecoder(nonce).feed(snapshot() + kitty)
        assertArrayEquals(kitty, (feeds.last() as TerminalFeed.Output).bytes)
    }

    @Test
    fun bytesThatCannotBeASnapshotAreShownAsOutput() {
        val feeds = StreamDecoder(nonce).feed("plain output".toByteArray())
        assertEquals("plain output", (feeds.single() as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun snapshotPiecesStreamImmediatelyWithStartAndEndBoundaries() {
        val stream = snapshot()
        val decoder = StreamDecoder(nonce)
        val first = decoder.feed(stream.copyOf(stream.size - 3))
        assertEquals(1, first.size)
        val head = first.single() as TerminalFeed.Snapshot
        assertTrue(head.start)
        assertTrue(!head.end)

        val second = decoder.feed(stream.copyOfRange(stream.size - 3, stream.size))
        assertEquals(1, second.size)
        val tail = second.single() as TerminalFeed.Snapshot
        assertTrue(!tail.start)
        assertTrue(tail.end)
        assertArrayEquals(stream, head.bytes + tail.bytes)
    }

    @Test
    fun shortNonSnapshotOutputFlushesImmediatelyOnMagicMismatch() {
        val decoder = StreamDecoder(nonce)
        val first = decoder.feed("$ ".toByteArray())
        assertEquals("$ ", (first.single() as TerminalFeed.Output).bytes.decodeToString())

        val partialMagic = StreamDecoder(nonce)
        assertTrue(partialMagic.feed("GH".toByteArray()).isEmpty())
        val mismatch = partialMagic.feed("X".toByteArray())
        assertEquals("GHX", (mismatch.single() as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun largeRecordStaysInSnapshotFramingWithoutLeakingBinaryToOutput() {
        val largeHeader = java.io.ByteArrayOutputStream().apply {
            write("GHOSTSNP".toByteArray())
            write(byteArrayOf(1, 0))
            write(byteArrayOf(2, 0))
            write(le32(32 * 1024 * 1024)) // large valid record <= 64 MiB
            write(byteArrayOf(0, 0, 0, 0))
            write("binary-payload-chunk".toByteArray())
        }.toByteArray()
        val decoder = StreamDecoder(nonce)
        val first = decoder.feed(largeHeader)
        assertEquals(1, first.size)
        val snap1 = first.single() as TerminalFeed.Snapshot
        assertTrue(snap1.start && !snap1.end)

        val second = decoder.feed("more-binary-payload".toByteArray())
        assertEquals(1, second.size)
        val snap2 = second.single() as TerminalFeed.Snapshot
        assertTrue(!snap2.start && !snap2.end)
    }

    @Test
    fun oversizedSnapshotRecordFailsStreamWithRestartInsteadOfWedging() {
        val maxUint32 = -1 // 0xFFFFFFFFu = 4 GiB
        for (payloadSize in listOf(64 * 1024 * 1024 + 1, maxUint32)) {
            val header = java.io.ByteArrayOutputStream().apply {
                write("GHOSTSNP".toByteArray())
                write(byteArrayOf(1, 0))
                write(byteArrayOf(1, 0))
                write(le32(payloadSize))
                write(byteArrayOf(0, 0, 0, 0))
                write("after".toByteArray())
            }.toByteArray()
            val error = runCatching { StreamDecoder(nonce).feed(header) }.exceptionOrNull()
            assertTrue("expected DroppedStream for payload=$payloadSize, got $error", error is DroppedStream)
            assertTrue("oversized record must force fresh snapshot restart", (error as DroppedStream).restart)
        }
    }

    @Test
    fun anUnfinishedRexMessageHoldsBackOnlyItsOwnBytes() {
        val decoder = StreamDecoder(nonce)
        val first = decoder.feed(snapshot() + "before".toByteArray() + "\u001b_rex1;$nonce;{\"ty".toByteArray())
        assertEquals("before", (first.last() as TerminalFeed.Output).bytes.decodeToString())
        val second = decoder.feed("pe\":\"resize\"}\u001b\\after".toByteArray())
        assertEquals("after", (second.single() as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun inBandResizeIsEmittedAtExactByteBoundaryBetweenOutputChunks() {
        val stream = snapshot() +
            "before".toByteArray() +
            rex(
                """{"type":"resize","cols":93,"rows":31,"cell_width_px":8,"cell_height_px":16,"owner":"client:a"}""",
            ) +
            "after".toByteArray()
        val feeds = StreamDecoder(nonce).feed(stream)

        assertEquals(4, feeds.size)
        assertTrue(feeds[0] is TerminalFeed.Snapshot)
        assertEquals("before", (feeds[1] as TerminalFeed.Output).bytes.decodeToString())
        assertEquals(TerminalFeed.Resize(93, 31, 8, 16), feeds[2])
        assertEquals("after", (feeds[3] as TerminalFeed.Output).bytes.decodeToString())
    }

    @Test
    fun inBandResizeSplitOneByteAtATimePreservesOrderAndDimensions() {
        val stream = snapshot() +
            "old".toByteArray() +
            rex("""{"type":"resize","cols":60,"rows":20,"cell_width_px":10,"cell_height_px":22}""") +
            "new".toByteArray()
        val decoder = StreamDecoder(nonce)
        val events = mutableListOf<String>()
        for (b in stream) {
            for (feed in decoder.feed(byteArrayOf(b))) {
                when (feed) {
                    is TerminalFeed.Snapshot -> if (feed.end) events += "SNAP"

                    is TerminalFeed.Resize ->
                        events +=
                            "RESIZE:${feed.columns}x${feed.rows}@${feed.cellWidthPx}x${feed.cellHeightPx}"

                    is TerminalFeed.Output -> events += "OUT:${feed.bytes.decodeToString()}"
                }
            }
        }
        val merged = buildList<String> {
            for (e in events) {
                if (e.startsWith("OUT:") && lastOrNull()?.startsWith("OUT:") == true) {
                    set(lastIndex, last() + e.removePrefix("OUT:"))
                } else {
                    add(e)
                }
            }
        }
        assertEquals(listOf("SNAP", "OUT:old", "RESIZE:60x20@10x22", "OUT:new"), merged)
    }

    @Test
    fun splitRexResizeSurvivesUpdateNonceAcrossResume() {
        val oldNonce = 111uL
        val newNonce = 222uL
        val decoder = StreamDecoder(oldNonce)
        assertTrue(decoder.feed(snapshot()).single() is TerminalFeed.Snapshot)

        val firstHalf = "\u001b_rex1;$oldNonce;{\"type\":\"resi".toByteArray()
        assertTrue(decoder.feed(firstHalf).isEmpty())

        decoder.updateNonce(newNonce)
        val secondHalf = (
            "ze\",\"cols\":80,\"rows\":24}\u001b\\" +
                "\u001b_rex1;$newNonce;{\"type\":\"resize\",\"cols\":90,\"rows\":30}\u001b\\" +
                "\u001b_rex1;$oldNonce;{\"type\":\"resize\",\"cols\":70,\"rows\":20}\u001b\\"
            ).toByteArray()
        val feeds = decoder.feed(secondHalf)
        assertEquals(3, feeds.size)
        assertEquals(TerminalFeed.Resize(80, 24), feeds[0])
        assertEquals(TerminalFeed.Resize(90, 30), feeds[1])
        // An old-nonce APC that starts strictly AFTER resume is program output, not Rex's.
        assertEquals(
            "\u001b_rex1;$oldNonce;{\"type\":\"resize\",\"cols\":70,\"rows\":20}\u001b\\",
            (feeds[2] as TerminalFeed.Output).bytes.decodeToString(),
        )
    }

    @Test
    fun splitRexMessagesSurviveMultipleConsecutiveResumes() {
        val n1 = 1001uL
        val n2 = 2002uL
        val n3 = 3003uL
        val decoder = StreamDecoder(n1)
        assertTrue(decoder.feed(snapshot()).single() is TerminalFeed.Snapshot)

        // Partial APC started under n1, then resume #1 to n2.
        assertTrue(decoder.feed("\u001b_rex1;$n1;{\"type\":\"resi".toByteArray()).isEmpty())
        decoder.updateNonce(n2)

        // Completion of n1 APC + partial APC started under n2 in the same chunk, then resume #2 to n3.
        val midFeeds = decoder.feed(
            ("ze\",\"cols\":80,\"rows\":24}\u001b\\" + "\u001b_rex1;$n2;{\"type\":\"resi").toByteArray(),
        )
        assertEquals(listOf(TerminalFeed.Resize(80, 24)), midFeeds)
        decoder.updateNonce(n3)

        // Completion of n2 APC + complete n3 APC + spoofed n2 APC starting after resume #2.
        val finalFeeds = decoder.feed(
            (
                "ze\",\"cols\":100,\"rows\":35}\u001b\\" +
                    "\u001b_rex1;$n3;{\"type\":\"resize\",\"cols\":120,\"rows\":40}\u001b\\" +
                    "\u001b_rex1;$n2;{\"type\":\"resize\",\"cols\":50,\"rows\":10}\u001b\\"
                ).toByteArray(),
        )
        assertEquals(3, finalFeeds.size)
        assertEquals(TerminalFeed.Resize(100, 35), finalFeeds[0])
        assertEquals(TerminalFeed.Resize(120, 40), finalFeeds[1])
        assertEquals(
            "\u001b_rex1;$n2;{\"type\":\"resize\",\"cols\":50,\"rows\":10}\u001b\\",
            (finalFeeds[2] as TerminalFeed.Output).bytes.decodeToString(),
        )
    }

    @Test
    fun splitTrailingEscFollowedByCsiPassesFollowingChunkThroughWithoutLoss() {
        val decoder = StreamDecoder(42uL)
        assertTrue(decoder.feed(snapshot()).single() is TerminalFeed.Snapshot)

        val first = decoder.feed("hello\u001b".toByteArray())
        assertEquals(listOf("hello"), first.map { (it as TerminalFeed.Output).bytes.decodeToString() })

        val csi = "[32mworld".toByteArray()
        val second = decoder.feed(csi)
        assertEquals(listOf("\u001b", "[32mworld"), second.map { (it as TerminalFeed.Output).bytes.decodeToString() })
        // Zero-copy passthrough keeps the incoming array reference for the non-APC continuation.
        assertTrue((second[1] as TerminalFeed.Output).bytes === csi)
    }

    @Test
    fun nonV1GhostsnpPrefixFlushesToOutputInsteadOfWedgingSnapshotFraming() {
        val v2 = "GHOSTSNP".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(2, 0, 1, 0, 0, 0, 0, 0x40, 0, 0) +
            "after".toByteArray(Charsets.US_ASCII)
        val decoder = StreamDecoder(42uL)
        val out = java.io.ByteArrayOutputStream()
        for (b in v2) {
            for (feed in decoder.feed(byteArrayOf(b))) {
                assertTrue("non-v1 GHOSTSNP must never emit Snapshot", feed is TerminalFeed.Output)
                out.write((feed as TerminalFeed.Output).bytes)
            }
        }
        assertArrayEquals(v2, out.toByteArray())
    }
}

/** The two handshakes a data connection can open with, byte for byte. */
class HandshakeTest {
    @Test
    fun aHelloCarriesTheOpcodeAndTheTicket() {
        val ticket = ByteArray(16) { it.toByte() }
        val bytes = TerminalStream.helloHandshake(ticket)
        assertEquals(17, bytes.size)
        assertEquals(0x01, bytes[0].toInt())
        assertArrayEquals(ticket, bytes.copyOfRange(1, 17))
    }

    @Test
    fun aResumeCarriesTheTokenAndHowManyBytesWereUsed() {
        val token = ByteArray(16) { (it + 100).toByte() }.toByteString()
        val bytes = TerminalStream.resumeHandshake(token, received = 0x0102030405L)
        assertEquals(25, bytes.size)
        assertEquals(0x02, bytes[0].toInt())
        assertArrayEquals(token.toByteArray(), bytes.copyOfRange(1, 17))
        // Little-endian, so the low byte comes first.
        assertArrayEquals(byteArrayOf(5, 4, 3, 2, 1, 0, 0, 0), bytes.copyOfRange(17, 25))
    }
}
