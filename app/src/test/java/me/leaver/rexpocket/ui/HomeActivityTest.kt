package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.data.SavedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeActivityTest {

    private val mac = SavedHost(id = "h-mac", label = "MacBook Pro", host = "mac.local", port = 7297, plaintext = true)
    private val devbox =
        SavedHost(id = "h-dev", label = "devbox-cn", host = "devbox.local", port = 7297, plaintext = true)

    private fun bucketTitle(bucket: ActivityBucket): String = when (bucket) {
        ActivityBucket.NeedsAttention -> "Needs Attention"
        ActivityBucket.Working -> "Working"
        ActivityBucket.Done -> "Done"
        ActivityBucket.Idle -> "Idle"
    }

    private fun stateWith(
        sessionId: String,
        sessionLabel: String,
        windows: List<WindowInfo>,
        statuses: Map<String, ProgramRecord>,
        programs: Map<String, String> = emptyMap(),
        titles: Map<String, String> = emptyMap(),
    ): PocketState = PocketState(
        phase = Phase.Live,
        sessions = listOf(ListedSession(sessionId, sessionLabel)),
        views = mapOf(
            sessionId to SessionView(
                revision = 1L,
                sessionId = sessionId,
                label = sessionLabel,
                activeWindowId = windows.firstOrNull()?.id,
                windows = windows,
            ),
        ),
        blockStatus = statuses,
        programs = programs,
        titles = titles,
    )

    private fun win(id: String, label: String, vararg blockIds: String): WindowInfo = WindowInfo(
        id = id,
        label = label,
        focusedBlockId = blockIds.firstOrNull(),
        blocks = blockIds.map { BlockInfo(it, "shell", null, null) },
    )

    @Test
    fun groupsByStatusOrdersByPriorityAndNewestFirst() {
        val now = 10_000_000_000L
        val macState = stateWith(
            sessionId = "s1",
            sessionLabel = "tidal-tundra",
            windows = listOf(
                win("w-work", "Window 111111", "b-work"),
                win("w-done-new", "Window 222222", "b-done-new"),
                win("w-idle", "Window 333333", "b-idle"),
                win("w-shell", "Window 444444", "b-shell"),
            ),
            statuses = mapOf(
                "b-work" to ProgramRecord("", "working", null, "agy", "Review changes", now - 5 * 60_000L),
                "b-done-new" to ProgramRecord("", "done", null, "agy", null, now - 20 * 3_600_000L),
                "b-idle" to ProgramRecord("", "idle", null, "claude", null, now - 60_000L),
            ),
            titles = mapOf(
                "b-work" to "Review overall architecture",
                "b-done-new" to "BPM workflow",
            ),
        )
        val devState = stateWith(
            sessionId = "s2",
            sessionLabel = "sandbox",
            windows = listOf(win("w-done-old", "nats", "b-done-old")),
            statuses = mapOf(
                "b-done-old" to ProgramRecord("", "done", null, null, null, now - 48 * 3_600_000L),
            ),
        )

        val groupsWithIdle = buildActivityGroups(
            visibleHosts = listOf(mac, devbox),
            hostStates = mapOf(mac.id to macState, devbox.id to devState),
            query = "",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = true,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("Working", "Done", "Idle"), groupsWithIdle.map { it.title })
        assertEquals(listOf("w-done-new", "w-done-old"), groupsWithIdle[1].items.map { it.window.id })

        val groupsWithoutIdle = buildActivityGroups(
            visibleHosts = listOf(mac, devbox),
            hostStates = mapOf(mac.id to macState, devbox.id to devState),
            query = "",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = false,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("Working", "Done"), groupsWithoutIdle.map { it.title })
    }

    @Test
    fun groupsBySessionAndHost() {
        val macState = stateWith(
            sessionId = "s1",
            sessionLabel = "tidal-tundra",
            windows = listOf(win("w1", "Window 111111", "b1")),
            statuses = mapOf("b1" to ProgramRecord("", "working", null, "agy", "Working", 2_000L)),
        )
        val devState = stateWith(
            sessionId = "s2",
            sessionLabel = "sandbox",
            windows = listOf(win("w2", "nats", "b2")),
            statuses = mapOf("b2" to ProgramRecord("", "done", null, null, null, 1_000L)),
        )

        val bySession = buildActivityGroups(
            visibleHosts = listOf(mac, devbox),
            hostStates = mapOf(mac.id to macState, devbox.id to devState),
            query = "",
            groupBy = ActivityGroupBy.Session,
            showIdleProcesses = true,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("tidal-tundra", "sandbox"), bySession.map { it.title })

        val byHost = buildActivityGroups(
            visibleHosts = listOf(mac, devbox),
            hostStates = mapOf(mac.id to macState, devbox.id to devState),
            query = "",
            groupBy = ActivityGroupBy.Host,
            showIdleProcesses = true,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("MacBook Pro", "devbox-cn"), byHost.map { it.title })
    }

    @Test
    fun markAllAsReadClearsDoneAndResurfacesOnNewTimestamp() {
        val doneV1 = ProgramRecord("", "done", null, "agy", null, 1_000L)
        val devStateV1 = stateWith(
            sessionId = "s2",
            sessionLabel = "sandbox",
            windows = listOf(win("w2", "nats", "b2")),
            statuses = mapOf("b2" to doneV1),
        )
        val hosts = listOf(devbox)
        val statesV1 = mapOf(devbox.id to devStateV1)

        assertTrue(hasUnreadHomeActivity(hosts, statesV1, emptyMap()))
        assertTrue(hasHomeActivityBadge(hosts, statesV1, emptyMap()))

        val readStamps = collectUnreadActivityStamps(hosts, statesV1)
        assertFalse(hasUnreadHomeActivity(hosts, statesV1, readStamps))
        assertFalse(hasHomeActivityBadge(hosts, statesV1, readStamps))
        assertTrue(
            buildActivityGroups(
                visibleHosts = hosts,
                hostStates = statesV1,
                query = "",
                groupBy = ActivityGroupBy.Status,
                showIdleProcesses = true,
                readStamps = readStamps,
                pendingTabClose = null,
                bucketTitle = ::bucketTitle,
                numberFallback = { "Tab $it" },
            ).isEmpty(),
        )

        val doneV2 = doneV1.copy(updatedAtMs = 5_000L)
        val statesV2 = mapOf(devbox.id to devStateV1.copy(blockStatus = mapOf("b2" to doneV2)))
        assertTrue(hasUnreadHomeActivity(hosts, statesV2, readStamps))
        assertEquals(
            1,
            buildActivityGroups(
                visibleHosts = hosts,
                hostStates = statesV2,
                query = "",
                groupBy = ActivityGroupBy.Status,
                showIdleProcesses = false,
                readStamps = readStamps,
                pendingTabClose = null,
                bucketTitle = ::bucketTitle,
                numberFallback = { "Tab $it" },
            ).size,
        )
    }

    @Test
    fun formatsRelativeElapsedTime() {
        val now = 1_000_000_000L
        assertNull(formatActivityElapsed(null, now))
        assertEquals("<1m", formatActivityElapsed(now - 10_000L, now))
        assertEquals("5m", formatActivityElapsed(now - 5 * 60_000L, now))
        assertEquals("20h", formatActivityElapsed(now - 20 * 3_600_000L, now))
        assertEquals("2d", formatActivityElapsed(now - 48 * 3_600_000L, now))
        assertEquals(
            "5分钟",
            formatActivityElapsed(
                updatedAtMs = now - 5 * 60_000L,
                nowMs = now,
                lessThanMinute = "<1分钟",
                minutes = { "${it}分钟" },
                hours = { "${it}小时" },
                days = { "${it}天" },
            ),
        )
    }

    @Test
    fun untimestampedRecordsSortAfterTimestampedAndNeedsAttentionOrdersBlockedBeforeError() {
        val now = 10_000_000_000L
        val state = stateWith(
            sessionId = "s1",
            sessionLabel = "work",
            windows = listOf(
                win("w-null-ts", "NoTs", "b-null"),
                win("w-real-ts", "RealTs", "b-real"),
                win("w-err", "ErrTab", "b-err"),
                win("w-blk", "BlkTab", "b-blk"),
            ),
            statuses = mapOf(
                "b-null" to ProgramRecord("", "done", null, "agy", null, updatedAtMs = null),
                "b-real" to ProgramRecord("", "done", null, "agy", null, updatedAtMs = now - 60_000L),
                "b-err" to ProgramRecord("", "error", null, "codex", "Build failed", updatedAtMs = now),
                "b-blk" to ProgramRecord("", "blocked", null, "claude", "Approve?", updatedAtMs = now - 120_000L),
            ),
        )
        val groups = buildActivityGroups(
            visibleHosts = listOf(mac),
            hostStates = mapOf(mac.id to state),
            query = "",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = false,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("Needs Attention", "Done"), groups.map { it.title })
        assertEquals(listOf("w-blk", "w-err"), groups[0].items.map { it.window.id })
        assertEquals(listOf("w-real-ts", "w-null-ts"), groups[1].items.map { it.window.id })
    }

    @Test
    fun unknownStatesRespectIdleToggleAndMultiPaneTabPicksUnreadWinner() {
        val doneRecord = ProgramRecord("", "done", null, "agy", null, 1_000L)
        val errorRecord = ProgramRecord("", "error", null, "codex", "Exit 1", 2_000L)
        val unknownRecord = ProgramRecord("", "future_state", null, "tool", null, 3_000L)
        val state = stateWith(
            sessionId = "s1",
            sessionLabel = "split-session",
            windows = listOf(
                win("w-split", "Split", "b-done", "b-err"),
                win("w-unknown", "Unknown", "b-unk"),
            ),
            statuses = mapOf(
                "b-done" to doneRecord,
                "b-err" to errorRecord,
                "b-unk" to unknownRecord,
            ),
        )
        val hosts = listOf(mac)
        val states = mapOf(mac.id to state)

        // Marking the higher-priority error block read falls back to the unread done block in the same tab.
        val errorRead = mapOf(ActivityBlockKey(mac.id, "b-err") to activityReadStamp(errorRecord))
        val groups = buildActivityGroups(
            visibleHosts = hosts,
            hostStates = states,
            query = "",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = false,
            readStamps = errorRead,
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(1, groups.size)
        assertEquals("Done", groups[0].title)
        assertEquals("b-done", groups[0].items[0].recordBlockId)

        // Once both readable blocks are marked read, the unknown state must NOT light up the badge when idle is off.
        val allRead = errorRead + (ActivityBlockKey(mac.id, "b-done") to activityReadStamp(doneRecord))
        assertFalse(hasHomeActivityBadge(hosts, states, allRead))
        assertTrue(
            buildActivityGroups(
                visibleHosts = hosts,
                hostStates = states,
                query = "",
                groupBy = ActivityGroupBy.Status,
                showIdleProcesses = false,
                readStamps = allRead,
                pendingTabClose = null,
                bucketTitle = ::bucketTitle,
                numberFallback = { "Tab $it" },
            ).isEmpty(),
        )
    }

    @Test
    fun filtersByQueryAndPendingTabCloseAndPrunesStaleReadStamps() {
        val state = stateWith(
            sessionId = "s1",
            sessionLabel = "backend",
            windows = listOf(
                win("w1", "API", "b1"),
                win("w2", "Worker", "b2"),
            ),
            statuses = mapOf(
                "b1" to ProgramRecord("", "working", null, "codex", "Deploying", 2_000L),
                "b2" to ProgramRecord("", "error", null, "agy", "Timeout", 1_000L),
            ),
        )
        val states = mapOf(mac.id to state)
        val pending = PendingTabClose(undoable = TabCloseTarget(mac.id, "s1", "w2"))

        val filteredByClose = buildActivityGroups(
            visibleHosts = listOf(mac),
            hostStates = states,
            query = "",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = true,
            readStamps = emptyMap(),
            pendingTabClose = pending,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("w1"), filteredByClose.flatMap { it.items }.map { it.window.id })

        val filteredByQuery = buildActivityGroups(
            visibleHosts = listOf(mac),
            hostStates = states,
            query = "deploying",
            groupBy = ActivityGroupBy.Status,
            showIdleProcesses = true,
            readStamps = emptyMap(),
            pendingTabClose = null,
            bucketTitle = ::bucketTitle,
            numberFallback = { "Tab $it" },
        )
        assertEquals(listOf("w1"), filteredByQuery.flatMap { it.items }.map { it.window.id })

        val stamps = mapOf(
            ActivityBlockKey(mac.id, "b1") to "s1",
            ActivityBlockKey(mac.id, "b-gone") to "s2",
            ActivityBlockKey(devbox.id, "b-other") to "s3",
        )
        assertEquals(
            mapOf(
                ActivityBlockKey(mac.id, "b1") to "s1",
                ActivityBlockKey(devbox.id, "b-other") to "s3",
            ),
            pruneActivityReadStamps(stamps, mac.id, setOf("b1")),
        )
    }
}
