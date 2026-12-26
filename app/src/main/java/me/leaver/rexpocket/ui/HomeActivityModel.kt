package me.leaver.rexpocket.ui

import android.content.res.Resources
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.programStatusRank
import me.leaver.rexpocket.data.SavedHost

internal enum class ActivityGroupBy { Status, Session, Host }

internal enum class ActivityBucket { NeedsAttention, Working, Done, Idle }

internal data class ActivityBlockKey(val hostId: String, val blockId: String)

internal data class ActivityItem(
    val host: SavedHost,
    val session: ListedSession,
    val view: SessionView,
    val window: WindowInfo,
    val state: PocketState,
    val recordBlockId: String,
    val record: ProgramRecord,
    val title: TabTitle,
) {
    val itemKey: String get() = "${host.id}:${session.id}:${window.id}"
}

internal data class ActivityGroup(
    val id: String,
    val title: String,
    val items: List<ActivityItem>,
)

internal fun isActivityReadableState(state: String): Boolean = state == "done" || state == "error"

internal fun activityReadStamp(record: ProgramRecord): String =
    "${record.state}\u0000${record.updatedAtMs ?: 0L}\u0000${record.kind.orEmpty()}\u0000${record.msg.orEmpty()}"

internal fun pruneActivityReadStamps(
    stamps: Map<ActivityBlockKey, String>,
    hostId: String,
    liveBlockIds: Set<String>,
): Map<ActivityBlockKey, String> {
    if (stamps.keys.none { it.hostId == hostId && it.blockId !in liveBlockIds }) return stamps
    return stamps.filterKeys { it.hostId != hostId || it.blockId in liveBlockIds }
}

private fun bucketForState(state: String): ActivityBucket = when (state) {
    "blocked", "error" -> ActivityBucket.NeedsAttention
    "working" -> ActivityBucket.Working
    "done" -> ActivityBucket.Done
    else -> ActivityBucket.Idle
}

internal fun formatActivityElapsed(
    updatedAtMs: Long?,
    nowMs: Long,
    lessThanMinute: String = "<1m",
    minutes: (Long) -> String = { "${it}m" },
    hours: (Long) -> String = { "${it}h" },
    days: (Long) -> String = { "${it}d" },
): String? {
    val ts = updatedAtMs ?: return null
    val deltaMs = (nowMs - ts).coerceAtLeast(0L)
    return when {
        deltaMs < 60_000L -> lessThanMinute
        deltaMs < 3_600_000L -> minutes(deltaMs / 60_000L)
        deltaMs < 86_400_000L -> hours(deltaMs / 3_600_000L)
        else -> days(deltaMs / 86_400_000L)
    }
}

internal fun formatActivityElapsed(updatedAtMs: Long?, nowMs: Long, resources: Resources): String? =
    formatActivityElapsed(
        updatedAtMs = updatedAtMs,
        nowMs = nowMs,
        lessThanMinute = resources.getString(R.string.activity_elapsed_under_minute),
        minutes = { resources.getString(R.string.activity_elapsed_minutes, it) },
        hours = { resources.getString(R.string.activity_elapsed_hours, it) },
        days = { resources.getString(R.string.activity_elapsed_days, it) },
    )

private fun PocketState.summarizeTabActivity(
    hostId: String,
    window: WindowInfo,
    showIdleProcesses: Boolean,
    readStamps: Map<ActivityBlockKey, String>,
): Pair<String, ProgramRecord>? {
    var bestBlockId: String? = null
    var bestRecord: ProgramRecord? = null
    for (block in window.blocks) {
        val record = blockStatus[block.id] ?: continue
        if (bucketForState(record.state) == ActivityBucket.Idle && !showIdleProcesses) continue
        if (isActivityReadableState(record.state) &&
            readStamps[ActivityBlockKey(hostId, block.id)] == activityReadStamp(record)
        ) {
            continue
        }
        val currentBest = bestRecord
        if (currentBest == null || isHigherPriorityRecord(record, currentBest)) {
            bestBlockId = block.id
            bestRecord = record
        }
    }
    return if (bestBlockId != null && bestRecord != null) bestBlockId to bestRecord else null
}

private fun isHigherPriorityRecord(candidate: ProgramRecord, existing: ProgramRecord): Boolean {
    val rankDiff = programStatusRank(candidate.state) - programStatusRank(existing.state)
    if (rankDiff != 0) return rankDiff < 0
    val candidateTs = candidate.updatedAtMs
    val existingTs = existing.updatedAtMs
    return when {
        candidateTs == null -> false
        existingTs == null -> true
        else -> candidateTs > existingTs
    }
}

internal fun collectUnreadActivityStamps(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    pendingTabClose: PendingTabClose? = null,
): Map<ActivityBlockKey, String> {
    val stamps = LinkedHashMap<ActivityBlockKey, String>()
    for (host in hosts) {
        val state = hostStates[host.id] ?: continue
        if (!shouldShowHostViews(state)) continue
        for (session in state.sessions) {
            val view = state.views[session.id] ?: continue
            for ((windowId, _, _, blocks) in view.windows) {
                if (pendingTabClose?.hides(host.id, session.id, windowId) == true) continue
                for (block in blocks) {
                    val record = state.blockStatus[block.id] ?: continue
                    if (isActivityReadableState(record.state)) {
                        stamps[ActivityBlockKey(host.id, block.id)] = activityReadStamp(record)
                    }
                }
            }
        }
    }
    return stamps
}

internal fun hasHomeActivityBadge(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    readStamps: Map<ActivityBlockKey, String>,
    pendingTabClose: PendingTabClose? = null,
): Boolean {
    for (host in hosts) {
        val state = hostStates[host.id] ?: continue
        if (!shouldShowHostViews(state)) continue
        for (session in state.sessions) {
            val view = state.views[session.id] ?: continue
            for (window in view.windows) {
                if (pendingTabClose?.hides(host.id, session.id, window.id) == true) continue
                if (state.summarizeTabActivity(
                        host.id,
                        window,
                        showIdleProcesses = false,
                        readStamps = readStamps
                    ) != null
                ) {
                    return true
                }
            }
        }
    }
    return false
}

internal fun hasUnreadHomeActivity(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    readStamps: Map<ActivityBlockKey, String>,
    pendingTabClose: PendingTabClose? = null,
): Boolean = collectUnreadActivityStamps(hosts, hostStates, pendingTabClose).any { (key, stamp) ->
    readStamps[key] != stamp
}

internal fun buildActivityGroups(
    visibleHosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    query: String,
    groupBy: ActivityGroupBy,
    showIdleProcesses: Boolean,
    readStamps: Map<ActivityBlockKey, String>,
    pendingTabClose: PendingTabClose?,
    bucketTitle: (ActivityBucket) -> String,
    numberFallback: (Int) -> String,
): List<ActivityGroup> {
    val q = query.trim().lowercase()
    val items = ArrayList<ActivityItem>()
    for (host in visibleHosts) {
        val state = hostStates[host.id] ?: continue
        if (!shouldShowHostViews(state)) continue
        for (session in state.sessions) {
            val view = state.views[session.id] ?: continue
            for (window in view.windows) {
                if (pendingTabClose?.hides(host.id, session.id, window.id) == true) continue
                val (blockId, record) = state.summarizeTabActivity(
                    hostId = host.id,
                    window = window,
                    showIdleProcesses = showIdleProcesses,
                    readStamps = readStamps,
                ) ?: continue
                val title = resolveTabTitle(view, window, state, numberFallback = numberFallback)
                if (q.isNotEmpty()) {
                    val matches = title.fullText.lowercase().contains(q) ||
                            session.label.lowercase().contains(q) ||
                            host.label.lowercase().contains(q) ||
                            record.msg?.lowercase()?.contains(q) == true
                    if (!matches) continue
                }
                items.add(
                    ActivityItem(
                        host = host,
                        session = session,
                        view = view,
                        window = window,
                        state = state,
                        recordBlockId = blockId,
                        record = record,
                        title = title,
                    ),
                )
            }
        }
    }
    if (items.isEmpty()) return emptyList()

    val itemOrder = compareBy<ActivityItem> { programStatusRank(it.record.state) }
        .thenByDescending { it.record.updatedAtMs }
    return when (groupBy) {
        ActivityGroupBy.Status -> {
            val byBucket = items.groupBy { bucketForState(it.record.state) }
            ActivityBucket.entries.mapNotNull { bucket ->
                val list = byBucket[bucket]?.sortedWith(itemOrder) ?: return@mapNotNull null
                ActivityGroup(
                    id = "status:${bucket.name}",
                    title = bucketTitle(bucket),
                    items = list,
                )
            }
        }

        ActivityGroupBy.Session -> {
            val bySession = LinkedHashMap<String, MutableList<ActivityItem>>()
            for (item in items) {
                bySession.getOrPut("${item.host.id}:${item.session.id}") { ArrayList() }.add(item)
            }
            bySession.entries.map { (key, list) ->
                val sorted = list.sortedWith(itemOrder)
                ActivityGroup(
                    id = "session:$key",
                    title = sorted.first().session.label,
                    items = sorted,
                )
            }
        }

        ActivityGroupBy.Host -> {
            val byHost = LinkedHashMap<String, MutableList<ActivityItem>>()
            for (item in items) {
                byHost.getOrPut(item.host.id) { ArrayList() }.add(item)
            }
            byHost.entries.map { (key, list) ->
                val sorted = list.sortedWith(itemOrder)
                ActivityGroup(
                    id = "host:$key",
                    title = sorted.first().host.label,
                    items = sorted,
                )
            }
        }
    }
}

internal fun buildActivityGroups(
    visibleHosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    query: String,
    groupBy: ActivityGroupBy,
    showIdleProcesses: Boolean,
    readStamps: Map<ActivityBlockKey, String>,
    pendingTabClose: PendingTabClose?,
    resources: Resources,
): List<ActivityGroup> = buildActivityGroups(
    visibleHosts = visibleHosts,
    hostStates = hostStates,
    query = query,
    groupBy = groupBy,
    showIdleProcesses = showIdleProcesses,
    readStamps = readStamps,
    pendingTabClose = pendingTabClose,
    bucketTitle = { bucket ->
        resources.getString(
            when (bucket) {
                ActivityBucket.NeedsAttention -> R.string.activity_section_attention
                ActivityBucket.Working -> R.string.activity_section_working
                ActivityBucket.Done -> R.string.activity_section_done
                ActivityBucket.Idle -> R.string.activity_section_idle
            },
        )
    },
    numberFallback = { index -> resources.getString(R.string.tab_number, index) },
)
