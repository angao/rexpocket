package me.leaver.rexpocket.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlin.random.Random

/**
 * Deterministic seeded property-based and randomized state-machine tests covering core invariants
 * and regressions from past bug fixes.
 */
class CorePropertyTest {

    // ---- BlockOwnership invariants (#79, #82, 90652f6 + cross-block/post-claim-loss fixes) ----

    @Test
    fun blockOwnershipUnrelatedBlockEventDoesNotSuppressPendingClaimSettlement() {
        val ownership = BlockOwnership()
        val me = "client:phone"
        val desk = "client:desk"
        assertEquals(OwnershipDecision.Claim, ownership.onShown(me, "block:1", released = false))
        // Unrelated block changes owner to another client while block:1's claim is in flight.
        assertEquals(
            OwnershipDecision.Idle,
            ownership.onOwnerChanged(
                me, "block:2", shown = false, released = false,
                OwnerChange("block:2", owner = desk, previous = null, reason = OwnerReason.Take),
            ),
        )
        assertEquals(me, ownership.claimSettled("block:1", me))
        assertEquals(me, ownership.ownerOf("block:1"))
    }

    @Test
    fun blockOwnershipPostClaimLossIsNotOverwrittenByLateReply() {
        val ownership = BlockOwnership()
        val me = "client:phone"
        assertEquals(OwnershipDecision.Claim, ownership.onShown(me, "block:1", released = false))
        assertEquals(
            OwnershipDecision.Idle,
            ownership.onOwnerChanged(
                me, "block:1", shown = true, released = false,
                OwnerChange("block:1", owner = me, previous = null, reason = OwnerReason.Take),
            ),
        )
        assertEquals(
            OwnershipDecision.Idle,
            ownership.onOwnerChanged(
                me, "block:1", shown = true, released = false,
                OwnerChange("block:1", owner = null, previous = me, reason = OwnerReason.Lost),
            ),
        )
        assertNull(ownership.claimSettled("block:1", me))
        assertNull(ownership.ownerOf("block:1"))
    }

    @Test
    fun blockOwnershipStateMachinePropertiesHoldAcrossRandomTraces() {
        val rng = Random(20250101L)
        val me = "client:phone"
        val blocks = listOf("b1", "b2", "b3", "b4")
        val clients = listOf(null, me, "client:desk1", "client:desk2")
        val reasons = OwnerReason.entries

        repeat(200) { trial ->
            val sut = BlockOwnership()
            // Reference model of exact invariants
            val modelOwners = HashMap<String, String?>()
            var modelPending: String? = null
            var modelTouched = false
            var modelSeen = false

            repeat(80) { step ->
                val block = blocks[rng.nextInt(blocks.size)]
                when (rng.nextInt(9)) {
                    0 -> { // seed
                        val snap =
                            blocks.filter { rng.nextBoolean() }.associateWith { clients[rng.nextInt(clients.size)] }
                        sut.seed(snap)
                        modelOwners.putAll(snap)
                    }

                    1 -> { // noteOwners must never overwrite known entries (even null)
                        val snap =
                            blocks.filter { rng.nextBoolean() }.associateWith { clients[rng.nextInt(clients.size)] }
                        sut.noteOwners(snap)
                        for ((k, v) in snap) {
                            if (k !in modelOwners) modelOwners[k] = v
                        }
                    }

                    2 -> { // onShown
                        val released = rng.nextBoolean()
                        val takeFromOthers = rng.nextBoolean()
                        val decision = sut.onShown(me, block, released, takeFromOthers)
                        val wasPending = modelPending == block
                        if (wasPending) {
                            assertEquals("trial=$trial step=$step single-flight", OwnershipDecision.Idle, decision)
                        } else if (modelOwners[block] == me) {
                            assertEquals("trial=$trial step=$step already owned", OwnershipDecision.Owned, decision)
                        } else if (released) {
                            assertEquals(
                                "trial=$trial step=$step released stays idle",
                                OwnershipDecision.Idle,
                                decision
                            )
                        } else if (!takeFromOthers && modelOwners[block] != null) {
                            assertEquals(
                                "trial=$trial step=$step reconnect yields to other",
                                OwnershipDecision.Yield,
                                decision
                            )
                        } else {
                            assertEquals("trial=$trial step=$step claims", OwnershipDecision.Claim, decision)
                            modelPending = block
                            modelTouched = false
                            modelSeen = false
                        }
                    }

                    3 -> { // onOwnerChanged
                        val shown = rng.nextBoolean()
                        val released = rng.nextBoolean()
                        val newOwner = clients[rng.nextInt(clients.size)]
                        val prevOwner = clients[rng.nextInt(clients.size)]
                        val reason = reasons[rng.nextInt(reasons.size)]
                        val decision = sut.onOwnerChanged(
                            me,
                            block,
                            shown,
                            released,
                            OwnerChange(block, newOwner, prevOwner, reason)
                        )
                        modelOwners[block] = newOwner
                        if (modelPending == block) {
                            assertEquals("trial=$trial step=$step pending waits", OwnershipDecision.Idle, decision)
                            if (newOwner == me) modelSeen = true
                            else if (newOwner != null || modelSeen) modelTouched = true
                        } else if (newOwner == me) {
                            assertEquals("trial=$trial step=$step became owned", OwnershipDecision.Owned, decision)
                        } else if (!shown || released) {
                            assertEquals(
                                "trial=$trial step=$step unshown/released idle",
                                OwnershipDecision.Idle,
                                decision
                            )
                        } else if (newOwner == null) {
                            val ownDisown =
                                prevOwner == me && reason != OwnerReason.Lost && reason != OwnerReason.Disconnect
                            if (ownDisown) {
                                assertEquals(
                                    "trial=$trial step=$step own disown never reclaims",
                                    OwnershipDecision.Idle,
                                    decision
                                )
                            } else {
                                assertEquals(
                                    "trial=$trial step=$step free pane claimed",
                                    OwnershipDecision.Claim,
                                    decision
                                )
                                modelPending = block
                                modelTouched = false
                                modelSeen = false
                            }
                        } else {
                            assertEquals("trial=$trial step=$step takeover yields", OwnershipDecision.Yield, decision)
                        }
                    }

                    4 -> { // claimSettled
                        val replyOwner = clients[rng.nextInt(clients.size)]
                        val settled = sut.claimSettled(block, replyOwner)
                        val isPending = modelPending == block
                        val current = isPending && !modelTouched
                        val superseded = isPending && modelSeen && modelOwners[block] != replyOwner
                        if (isPending) {
                            modelPending = null
                            modelTouched = false
                            modelSeen = false
                        }
                        if (replyOwner != null && current) modelOwners[block] = replyOwner
                        val expected = if (superseded) modelOwners[block] else replyOwner
                        assertEquals("trial=$trial step=$step claimSettled return", expected, settled)
                    }

                    5 -> { // openClaim
                        sut.openClaim(block)
                        if (modelPending != block) {
                            modelPending = block
                            modelTouched = false
                            modelSeen = false
                        }
                    }

                    6 -> { // abandonClaim
                        sut.abandonClaim(block)
                        if (modelPending == block) {
                            modelPending = null
                            modelTouched = false
                            modelSeen = false
                        }
                    }

                    7 -> { // forget
                        sut.forget(block)
                        modelOwners.remove(block)
                        if (modelPending == block) {
                            modelPending = null
                            modelTouched = false
                            modelSeen = false
                        }
                    }

                    8 -> { // reset
                        sut.reset()
                        modelOwners.clear()
                        modelPending = null
                        modelTouched = false
                        modelSeen = false
                    }
                }
                for (b in blocks) {
                    assertEquals("trial=$trial step=$step ownerOf($b)", modelOwners[b], sut.ownerOf(b))
                }
            }
        }
    }

    // ---- StreamDecoder & SnapshotFrame chunk-boundary invariance (5586711, eeb2d85) ----

    @Test
    fun streamDecoderIsInvariantToArbitraryChunkSplitting() {
        val rng = Random(20250102L)
        repeat(150) { trial ->
            val nonce = rng.nextLong().toULong()
            val otherNonce = nonce + 1UL
            val hasSnapshot = rng.nextBoolean()
            val raw = ByteArrayOutputStream()
            val expectedSnapshot: ByteArray? = if (hasSnapshot) {
                buildSnapshot(rng).also { raw.write(it) }
            } else {
                null
            }

            // Build a sequence of expected outputs and resize barriers
            val expectedEvents = ArrayList<Any>() // ByteArray (merged outputs) or TerminalFeed.Resize
            val pendingOut = ByteArrayOutputStream()
            fun flushExpectedOut() {
                if (pendingOut.size() > 0) {
                    expectedEvents += pendingOut.toByteArray()
                    pendingOut.reset()
                }
            }

            repeat(rng.nextInt(1, 20)) {
                when (rng.nextInt(6)) {
                    0 -> { // plain output (avoiding accidental snapshot magic at stream start if !hasSnapshot)
                        val chunk = ByteArray(rng.nextInt(1, 64)) {
                            val b = rng.nextInt(0x20, 0x7E).toByte()
                            if (!hasSnapshot && raw.size() == 0 && b == 'G'.code.toByte()) 'X'.code.toByte() else b
                        }
                        raw.write(chunk)
                        pendingOut.write(chunk)
                    }

                    1 -> { // valid Rex resize barrier (occasionally preceded by a literal ESC to test double-ESC)
                        val cols = rng.nextInt(20, 300)
                        val rows = rng.nextInt(4, 150)
                        val cw = rng.nextInt(0, 64)
                        val ch = rng.nextInt(0, 64)
                        if (rng.nextInt(4) == 0) {
                            raw.write(0x1b)
                            pendingOut.write(0x1b)
                        }
                        val msg =
                            "\u001b_rex1;$nonce;{\"type\":\"resize\",\"cols\":$cols,\"rows\":$rows,\"cell_width_px\":$cw,\"cell_height_px\":$ch}\u001b\\"
                        raw.write(msg.toByteArray(Charsets.UTF_8))
                        flushExpectedOut()
                        expectedEvents += TerminalFeed.Resize(cols, rows, cw, ch)
                    }

                    2 -> { // valid Rex non-resize message (must be stripped silently)
                        val msg = "\u001b_rex1;$nonce;{\"type\":\"theme\",\"name\":\"dark\"}\u001b\\"
                        raw.write(msg.toByteArray(Charsets.UTF_8))
                    }

                    3 -> { // wrong-nonce APC printed by a program (must pass through verbatim)
                        val msg = "\u001b_rex1;$otherNonce;{\"type\":\"resize\",\"cols\":99,\"rows\":99}\u001b\\"
                        val bytes = msg.toByteArray(Charsets.UTF_8)
                        raw.write(bytes)
                        pendingOut.write(bytes)
                    }

                    4 -> { // random ESC sequences that are not Rex APCs (must pass through verbatim)
                        val choices =
                            listOf("\u001b[31mhi\u001b[0m", "\u001b]0;title\u0007", "\u001b_other\u001b\\", "\u001b")
                        val bytes = choices[rng.nextInt(choices.size)].toByteArray(Charsets.UTF_8)
                        raw.write(bytes)
                        pendingOut.write(bytes)
                    }

                    5 -> { // malformed Rex resize (invalid cols/json -> stripped, no resize emitted)
                        val msg = "\u001b_rex1;$nonce;{\"type\":\"resize\",\"cols\":0,\"rows\":-1}\u001b\\"
                        raw.write(msg.toByteArray(Charsets.UTF_8))
                    }
                }
            }
            // Trailing plain byte so a lone trailing ESC in case 4 is flushed cleanly.
            raw.write('!'.code)
            pendingOut.write('!'.code)
            flushExpectedOut()

            val fullBytes = raw.toByteArray()

            // Feed in 3 different chunkings: all-at-once, random chunks, and 1-byte chunks
            val wholeFeeds = decodeChunks(nonce, listOf(fullBytes))
            val randomFeeds = decodeChunks(nonce, splitRandom(fullBytes, rng))
            val byteFeeds =
                if (fullBytes.size <= 512) decodeChunks(nonce, fullBytes.map { byteArrayOf(it) }) else wholeFeeds

            for ((label, actual) in listOf("whole" to wholeFeeds, "random" to randomFeeds, "1-byte" to byteFeeds)) {
                var idx = 0
                if (expectedSnapshot != null) {
                    val snapBytes = ByteArrayOutputStream()
                    var chunksSeen = 0
                    var sawEnd = false
                    while (idx < actual.size && actual[idx] is TerminalFeed.Snapshot) {
                        val piece = actual[idx] as TerminalFeed.Snapshot
                        assertEquals("trial=$trial $label start flag at $chunksSeen", chunksSeen == 0, piece.start)
                        assertTrue("trial=$trial $label chunk after end", !sawEnd)
                        if (piece.end) sawEnd = true
                        snapBytes.write(piece.bytes)
                        chunksSeen++
                        idx++
                    }
                    assertTrue("trial=$trial $label missing snapshot", chunksSeen > 0 && sawEnd)
                    assertArrayEquals("trial=$trial $label snapshot bytes", expectedSnapshot, snapBytes.toByteArray())
                }
                val normalized = normalizeFeeds(actual.subList(idx, actual.size))
                assertEquals("trial=$trial $label event count", expectedEvents.size, normalized.size)
                for (i in expectedEvents.indices) {
                    val exp = expectedEvents[i]
                    val act = normalized[i]
                    if (exp is ByteArray) {
                        assertTrue("trial=$trial $label event $i expected Output", act is ByteArray)
                        assertArrayEquals("trial=$trial $label output $i", exp, act as ByteArray)
                    } else {
                        assertEquals("trial=$trial $label resize $i", exp, act)
                    }
                }
            }
        }
    }

    // ---- PaneSizeSync concurrency & lost-invalidation invariants ----

    @Test
    fun paneSizeSyncDoesNotLoseInvalidationDuringInFlightResize() = runBlocking {
        val sync = PaneSizeSync(TermSize(80, 24, 10, 20))
        val attached = MutableStateFlow(true)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondSent = CompletableDeferred<TermSize>()
        var count = 0

        val job = launch {
            sync.run(attached = attached, canResize = { true }) { size ->
                count++
                if (count == 1) {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                } else if (count == 2) {
                    secondSent.complete(size)
                }
            }
        }
        try {
            withTimeout(2_000L) { firstEntered.await() }
            // Invalidate while the first resize RPC is suspended in flight.
            sync.invalidate()
            releaseFirst.complete(Unit)
            val resent = withTimeout(2_000L) { secondSent.await() }
            assertEquals(TermSize(80, 24, 10, 20), resent)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun paneSizeSyncConvergesToFinalSizeUnderRandomUpdatesAndInvalidations() = runBlocking {
        val rng = Random(20250103L)
        val sync = PaneSizeSync(TermSize(80, 24, 10, 20))
        val attached = MutableStateFlow(true)
        var lastApplied: TermSize? = null
        val job = launch {
            sync.run(attached = attached, canResize = { true }) { size ->
                delay(rng.nextLong(0, 3))
                lastApplied = size
            }
        }
        try {
            var expected = TermSize(80, 24, 10, 20)
            repeat(60) {
                if (rng.nextInt(4) == 0) {
                    sync.invalidate()
                } else {
                    val cols = rng.nextInt(-10, 500)
                    val rows = rng.nextInt(-5, 250)
                    val cw = rng.nextInt(-2, 160)
                    val ch = rng.nextInt(-2, 160)
                    sync.update(cols, rows, cw, ch)
                    expected = TermSize(
                        cols.coerceIn(20, 400),
                        rows.coerceIn(4, 200),
                        cw.coerceIn(1, 128),
                        ch.coerceIn(1, 128),
                    )
                }
                if (rng.nextInt(3) == 0) delay(1)
            }
            withTimeout(3_000L) {
                while (lastApplied != expected) delay(5)
            }
            assertEquals(expected, lastApplied)
        } finally {
            job.cancelAndJoin()
        }
    }

    // ---- DiagnosticReport redaction invariants (53e2325, 5a4e01b) ----

    @Test
    fun diagnosticReportNeverLeaksIpv4SuffixesIpv6TailnetNamesOrSecrets() {
        val rng = Random(20250104L)
        repeat(100) { trial ->
            val ipv4A = rng.nextInt(1, 255)
            val ipv4B = rng.nextInt(1, 255)
            val ipv4C = rng.nextInt(10, 250)
            val ipv4D = rng.nextInt(10, 250)
            val ipv4 = "$ipv4A.$ipv4B.$ipv4C.$ipv4D"

            val ipv6Prefix = "%04x".format(rng.nextInt(0x2000, 0xfeff))
            val ipv6Mid = "%04x:%04x".format(rng.nextInt(0x1000, 0xffff), rng.nextInt(0x1000, 0xffff))
            val ipv6 = "$ipv6Prefix::$ipv6Mid"

            val node = "node-${rng.nextInt(1000, 9999)}"
            val tailnet = "$node.tail${rng.nextInt(1000, 9999)}.ts.net"
            val secretShort = "tok${rng.nextInt(100, 999)}"
            val secretLong = "${secretShort}-extended-${rng.nextInt(100, 999)}"

            val report = DiagnosticReport(
                title = "Report $tailnet $secretLong",
                facts = listOf(
                    ReportedFact("host", "[$ipv6]:7297"),
                    ReportedFact("lan", "$ipv4:7297"),
                    ReportedFact("secret", "$secretLong and $secretShort"),
                ),
                sections = listOf(
                    ReportSection(
                        "events",
                        List(15) { i -> "line $i $ipv4 $ipv6 $tailnet $secretLong $secretShort" },
                    ),
                ),
                secrets = listOf(secretShort, secretLong),
            )

            for (limit in listOf(Int.MAX_VALUE, 500, 200)) {
                val out = report.text(limit)
                assertFalse("trial=$trial limit=$limit leaked ipv4 $ipv4", ipv4 in out)
                assertFalse("trial=$trial limit=$limit leaked ipv6 $ipv6Mid", ipv6Mid in out)
                assertFalse("trial=$trial limit=$limit leaked tailnet node $node", node in out)
                assertFalse("trial=$trial limit=$limit leaked long secret $secretLong", secretLong in out)
                assertFalse("trial=$trial limit=$limit leaked short secret $secretShort", secretShort in out)
            }
        }
    }

    // ---- HostAddressParser & Endpoint invariants (500151e + bare IPv6 fix) ----

    @Test
    fun hostAddressParserHandlesBareIpv6WithoutCorruptingTrailingGroupAsPort() {
        val tailnetIpv6 = HostAddressParser.parse("fd7a:115c:a1e0::1")!!
        assertEquals("fd7a:115c:a1e0::1", tailnetIpv6.host)
        assertEquals(443, tailnetIpv6.port)
        assertFalse(tailnetIpv6.plaintext)
        assertTrue(tailnetIpv6.viaTailscale)
        assertEquals("https://[fd7a:115c:a1e0::1]:443", tailnetIpv6.endpoint().httpBase())

        val loopback = HostAddressParser.parse("::1")!!
        assertEquals("::1", loopback.host)
        assertEquals(7297, loopback.port)
        assertEquals("http://[::1]:7297", loopback.endpoint().httpBase())

        val sshBareIpv6 = HostAddressParser.parse("ssh://alice@fd7a:115c:a1e0::1")!!
        assertEquals("fd7a:115c:a1e0::1", sshBareIpv6.host)
        assertEquals(22, sshBareIpv6.port)
        assertEquals("alice", sshBareIpv6.sshUser)
        assertTrue(sshBareIpv6.viaTailscale)

        assertNull(HostAddressParser.parse(":7297"))
        assertFalse(HostAddressParser.isTailnet("fd7a:115c:a1e0.evil.com"))
    }

    @Test
    fun hostAddressParserInvariantsHoldAcrossRandomAddresses() {
        val rng = Random(20250105L)
        val schemes = listOf("", "http://", "https://", "ws://", "wss://", "ssh://")
        repeat(200) { trial ->
            val scheme = schemes[rng.nextInt(schemes.size)]
            val host = when (rng.nextInt(5)) {
                0 -> "${rng.nextInt(1, 255)}.${rng.nextInt(0, 255)}.${rng.nextInt(0, 255)}.${rng.nextInt(1, 255)}"
                1 -> "100.${rng.nextInt(64, 128)}.${rng.nextInt(0, 255)}.${rng.nextInt(1, 255)}"
                2 -> "box-${rng.nextInt(1, 999)}.tail${rng.nextInt(10, 99)}.ts.net"
                3 -> "[fd7a:115c:a1e0::${rng.nextInt(1, 9999)}]"
                else -> "fd7a:115c:a1e0::${rng.nextInt(1, 9999)}"
            }
            val bareIpv6 = !host.startsWith("[") && host.count { it == ':' } > 1
            val withPort = !bareIpv6 && rng.nextBoolean()
            val port = rng.nextInt(1, 65536)
            val userPrefix = if (scheme == "ssh://" && rng.nextBoolean()) "user${rng.nextInt(1, 99)}@" else ""
            val raw = "$scheme$userPrefix$host${if (withPort) ":$port" else ""}"

            val parsed = HostAddressParser.parse(raw)
            assertNotNull("trial=$trial raw=$raw", parsed)
            parsed!!
            assertTrue("trial=$trial port range", parsed.port in 1..65535)
            assertEquals("trial=$trial tailnet flag", HostAddressParser.isTailnet(parsed.host), parsed.viaTailscale)
            assertEquals("trial=$trial host preserved", host, parsed.host)
            if (withPort) assertEquals("trial=$trial explicit port", port, parsed.port)
            assertEquals("trial=$trial viaSsh", scheme == "ssh://", parsed.viaSsh)

            // Endpoint URIs must always be syntactically valid java.net.URI
            val ep = parsed.endpoint()
            val httpUri = URI(ep.httpBase())
            val wsUri = URI(ep.ws("/api/control"))
            assertNotNull("trial=$trial httpBase host", httpUri.host)
            assertNotNull("trial=$trial ws host", wsUri.host)
        }
    }

    // ---- Session deduplication, ProgramMark, AwayCheck, KeyModifiers (3c0fc99, 5500f14, 043583a, ac0f1d3) ----

    @Test
    fun parseSessionsAlwaysDeduplicatesIds() {
        val rng = Random(20250106L)
        repeat(100) {
            val ids = List(rng.nextInt(1, 15)) { "sess-${rng.nextInt(0, 6)}" }
            val arr = JSONArray()
            for ((i, id) in ids.withIndex()) {
                arr.put(JSONObject().put("session_id", id).put("label", "label-$i"))
            }
            val parsed = parseSessions(arr)
            assertEquals(ids.toSet().size, parsed.size)
            assertEquals(parsed.size, parsed.map { it.id }.toSet().size)
        }
    }

    @Test
    fun programMarkAndInitialNeverCrashAndRespectShells() {
        val rng = Random(20250107L)
        val shells =
            listOf("sh", "bash", "zsh", "fish", "nu", "dash", "-zsh", "/bin/bash", "/usr/bin/zsh --login", "  -fish  ")
        for (s in shells) {
            assertEquals("shell=$s", ProgramMark.Shell, programMark(s))
        }
        val chars = "abcXYZ012/-\\ \t._"
        repeat(300) {
            val randomCmd = CharArray(rng.nextInt(0, 40)) { chars[rng.nextInt(chars.length)] }.concatToString()
            val mark = programMark(randomCmd)
            val initial = programInitial(randomCmd)
            assertNotNull(mark)
            assertTrue(initial.length <= 1)
            assertEquals(initial.uppercase(), initial)
        }
    }

    @Test
    fun awayCheckInvariantsHoldAcrossRandomLifecycleSequences() {
        val rng = Random(20250108L)
        val nets = listOf(null, "wifi:a", "wifi:b", "cell:1")
        repeat(100) {
            val sut = AwayCheck()
            var away = false
            var leftOn: String? = null
            repeat(50) {
                val net = nets[rng.nextInt(nets.size)]
                when (rng.nextInt(3)) {
                    0 -> {
                        sut.leave(net)
                        away = true
                        leftOn = net
                    }

                    1 -> {
                        sut.reset(net)
                        if (away) leftOn = net
                    }

                    2 -> {
                        val expected = when {
                            net == null -> AwayCheck.Verdict.Offline
                            away && net == leftOn -> AwayCheck.Verdict.Unchanged
                            else -> AwayCheck.Verdict.Changed
                        }
                        away = false
                        leftOn = null
                        assertEquals(expected, sut.returned(net))
                    }
                }
            }
        }
    }

    @Test
    fun keyModifiersInvariantsHoldAcrossRandomSequences() {
        val rng = Random(20250109L)
        val mods = Mod.entries
        repeat(100) {
            var state = KeyModifiers()
            var now = 1_000L
            repeat(60) {
                now += rng.nextLong(10, 600)
                when (rng.nextInt(4)) {
                    0 -> {
                        val m = mods[rng.nextInt(mods.size)]
                        val before = state[m]
                        state = state.tap(m, now)
                        if (before == Latch.Off) assertEquals(Latch.Once, state[m])
                        if (before == Latch.Locked) assertEquals(Latch.Off, state[m])
                    }

                    1 -> {
                        val locked = mods.filter { state[it] == Latch.Locked }.toSet()
                        state = state.consume()
                        for (m in mods) {
                            if (m in locked) assertEquals(Latch.Locked, state[m])
                            else assertEquals(Latch.Off, state[m])
                        }
                    }

                    2 -> {
                        assertEquals(state, state.afterTextCommit(""))
                        assertEquals(state.consume(), state.afterTextCommit("x"))
                    }

                    3 -> {
                        val wire = state.mods("ctrl")
                        val parts = wire.split('+').filter { it.isNotEmpty() }
                        assertEquals(parts.size, parts.toSet().size)
                        assertTrue("ctrl" in parts)
                        val order = parts.map { p -> Mod.entries.indexOfFirst { it.wire == p } }
                        assertEquals(order.sorted(), order)
                    }
                }
            }
        }
    }

    @Test
    fun attentionLedgerRaisesOncePerDistinctUrgentStateAndSettlesCleanly() {
        val rng = Random(20250110L)
        val states = listOf("blocked", "error", "working", "done", "idle")
        repeat(80) {
            val ledger = AttentionLedger()
            var lastPending = emptySet<String>()
            repeat(40) {
                val map = (1..4).associate { i ->
                    val id = "b$i"
                    val st = states[rng.nextInt(states.size)]
                    id to ProgramRecord(
                        id = id,
                        state = st,
                        kind = if (rng.nextBoolean()) "perm" else "ask",
                        app = "pi",
                        title = "animated-${rng.nextInt(100)}",
                        msg = if (rng.nextBoolean()) "m1" else "m2",
                        progress = null,
                    )
                }
                val changes = ledger.observe(map)
                val expectedPending = map.filterValues { it.state == "blocked" || it.state == "error" }.keys
                assertEquals(expectedPending, ledger.pendingBlocks())
                // Observing identical statuses with only animated title changes must raise/settle nothing.
                val animated = map.mapValues { (_, r) -> r.copy(title = "spinner-${rng.nextInt(9999)}") }
                val repeatChanges = ledger.observe(animated)
                assertTrue(repeatChanges.raised.isEmpty())
                assertTrue(repeatChanges.settled.isEmpty())
                // Every settled block must have been previously pending.
                for (s in changes.settled) assertTrue(s in lastPending)
                lastPending = expectedPending
            }
        }
    }

    // ---- helpers ----

    private fun buildSnapshot(rng: Random): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GHOSTSNP".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(1, 0))
        val records = rng.nextInt(0, 4)
        repeat(records) {
            val payload = ByteArray(rng.nextInt(0, 40)) { rng.nextInt(0, 256).toByte() }
            writeRecord(out, tag = rng.nextInt(1, 6), payload = payload)
        }
        writeRecord(out, tag = 6, payload = ByteArray(rng.nextInt(0, 12)))
        return out.toByteArray()
    }

    private fun writeRecord(out: ByteArrayOutputStream, tag: Int, payload: ByteArray) {
        out.write(tag and 0xff)
        out.write((tag ushr 8) and 0xff)
        val n = payload.size
        out.write(n and 0xff)
        out.write((n ushr 8) and 0xff)
        out.write((n ushr 16) and 0xff)
        out.write((n ushr 24) and 0xff)
        out.write(ByteArray(4)) // flags/reserved
        out.write(payload)
    }

    private fun splitRandom(bytes: ByteArray, rng: Random): List<ByteArray> {
        val chunks = ArrayList<ByteArray>()
        var i = 0
        while (i < bytes.size) {
            val step = rng.nextInt(1, minOf(32, bytes.size - i) + 1)
            chunks += bytes.copyOfRange(i, i + step)
            i += step
        }
        return chunks
    }

    private fun decodeChunks(nonce: ULong, chunks: List<ByteArray>): List<TerminalFeed> {
        val decoder = StreamDecoder(nonce)
        val out = ArrayList<TerminalFeed>()
        for (c in chunks) out += decoder.feed(c)
        return out
    }

    private fun normalizeFeeds(feeds: List<TerminalFeed>): List<Any> {
        val out = ArrayList<Any>()
        val buf = ByteArrayOutputStream()
        fun flush() {
            if (buf.size() > 0) {
                out += buf.toByteArray()
                buf.reset()
            }
        }
        for (f in feeds) {
            when (f) {
                is TerminalFeed.Output -> buf.write(f.bytes)
                is TerminalFeed.Resize -> {
                    flush()
                    out += f
                }

                is TerminalFeed.Snapshot -> {
                    flush()
                    out += f
                }
            }
        }
        flush()
        return out
    }
}
