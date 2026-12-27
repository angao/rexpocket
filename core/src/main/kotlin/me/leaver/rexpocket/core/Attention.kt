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
    /** Either [FINISHED_STAMP] or the last [ProgramRecord] raised for a `blocked`/`error` pane. */
    private val stamps = HashMap<String, Any>()
    private val workingBlocks = HashSet<String>()

    /** A partial refresh is not proof that an absent pane has settled. */
    fun observe(
        statuses: Map<String, ProgramRecord>,
        knownAbsent: Set<String>? = null,
        alertOnFinished: Boolean = false,
    ): AttentionChanges {
        var raised: ArrayList<String>? = null
        var settled: ArrayList<String>? = null
        for ((block, record) in statuses) {
            val wasWorking = when (record.state) {
                "working" -> {
                    workingBlocks += block
                    false
                }
                else -> workingBlocks.remove(block)
            }
            val before = stamps[block]
            when (record.state) {
                "blocked", "error" -> {
                    if (before !is ProgramRecord || !sameAttentionRecord(before, record)) {
                        stamps[block] = record
                        (raised ?: ArrayList<String>(2).also { raised = it }).add(block)
                    }
                }
                "done", "idle" -> {
                    if (alertOnFinished && (wasWorking || before === FINISHED_STAMP)) {
                        if (before !== FINISHED_STAMP) {
                            stamps[block] = FINISHED_STAMP
                            (raised ?: ArrayList<String>(2).also { raised = it }).add(block)
                        }
                    } else if (before != null) {
                        stamps.remove(block)
                        (settled ?: ArrayList<String>(2).also { settled = it }).add(block)
                    }
                }
                else -> {
                    if (before != null) {
                        stamps.remove(block)
                        (settled ?: ArrayList<String>(2).also { settled = it }).add(block)
                    }
                }
            }
        }
        // A pane that is gone, or stopped reporting, waits on no one.
        if (stamps.isNotEmpty()) {
            val iter = stamps.entries.iterator()
            while (iter.hasNext()) {
                val block = iter.next().key
                if (block !in statuses && (knownAbsent == null || block in knownAbsent)) {
                    iter.remove()
                    (settled ?: ArrayList<String>(2).also { settled = it }).add(block)
                }
            }
        }
        if (workingBlocks.isNotEmpty()) {
            val iter = workingBlocks.iterator()
            while (iter.hasNext()) {
                val block = iter.next()
                if (block !in statuses && (knownAbsent == null || block in knownAbsent)) {
                    iter.remove()
                }
            }
        }
        return if (raised == null && settled == null) {
            EMPTY_CHANGES
        } else {
            AttentionChanges(raised ?: emptyList(), settled ?: emptyList())
        }
    }

    fun pendingBlocks(): Set<String> = if (stamps.isEmpty()) emptySet() else stamps.keys.toSet()

    private fun sameAttentionRecord(a: ProgramRecord, b: ProgramRecord): Boolean =
        a.state == b.state &&
            (a.kind ?: "") == (b.kind ?: "") &&
            (a.msg ?: "") == (b.msg ?: "")

    private companion object {
        val FINISHED_STAMP = Any()
        val EMPTY_CHANGES = AttentionChanges(emptyList(), emptyList())
    }
}
