package me.leaver.rexpocket.core

// Which panes need the person: the news an alert is made of.

/** What changed since the last look: panes that started waiting, and panes that stopped. */
data class AttentionChanges(val raised: List<String>, val settled: List<String>)

/**
 * Remembers which request each pane is waiting on, so one request is news once. A pane needs the
 * person while it is blocked on them or has failed; when [alertOnFinished] is enabled, a pane that
 * finishes active work (`working` -> `done` or `idle`) is also raised once until work resumes.
 * The title is left out of what makes a request new, because a program animates its title while it waits.
 */
class AttentionLedger {
    private val stamps = HashMap<String, String>()
    private val workingBlocks = HashSet<String>()

    /** A partial refresh is not proof that an absent pane has settled. */
    fun observe(
        statuses: Map<String, ProgramRecord>,
        knownAbsent: Set<String>? = null,
        alertOnFinished: Boolean = false,
    ): AttentionChanges {
        val raised = ArrayList<String>()
        val settled = ArrayList<String>()
        for ((block, record) in statuses) {
            val wasWorking = when (record.state) {
                "working" -> {
                    workingBlocks += block
                    false
                }
                else -> workingBlocks.remove(block)
            }
            val before = stamps[block]
            val stamp = stampOf(record, alertOnFinished, wasWorking, before)
            if (stamp == null) {
                if (stamps.remove(block) != null) settled += block
            } else if (stamp != before) {
                stamps[block] = stamp
                raised += block
            }
        }
        // A pane that is gone, or stopped reporting, waits on no one.
        val isAbsent: (String) -> Boolean = { it !in statuses && (knownAbsent == null || it in knownAbsent) }
        val iter = stamps.entries.iterator()
        while (iter.hasNext()) {
            val block = iter.next().key
            if (isAbsent(block)) {
                iter.remove()
                settled += block
            }
        }
        workingBlocks.removeAll(isAbsent)
        return AttentionChanges(raised, settled)
    }

    fun pendingBlocks(): Set<String> = stamps.keys.toSet()

    private fun stampOf(
        record: ProgramRecord,
        alertOnFinished: Boolean,
        wasWorking: Boolean,
        before: String?,
    ): String? = when (record.state) {
        "blocked", "error" -> "${record.state}\u0000${record.kind.orEmpty()}\u0000${record.msg.orEmpty()}"
        "done", "idle" -> if (alertOnFinished && (wasWorking || before == FINISHED_STAMP)) FINISHED_STAMP else null
        else -> null
    }

    private companion object {
        const val FINISHED_STAMP = "finished"
    }
}
