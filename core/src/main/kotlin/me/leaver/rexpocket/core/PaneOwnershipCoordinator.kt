package me.leaver.rexpocket.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/**
 * Coordinates pane ownership claims, desktop takeover yields, manual release/takeover, and
 * terminal grid resize synchronization for a single [PocketSession].
 */
internal class PaneOwnershipCoordinator(
    private val state: MutableStateFlow<PocketState>,
    private val liveClientFlow: StateFlow<RexClient?>,
    private val trace: (String) -> Unit,
    private val currentClient: () -> RexClient?,
    private val activeScope: () -> CoroutineScope?,
    private val rpc: suspend (method: String, payload: JSONObject) -> JSONObject,
) {
    /**
     * Identity-typed ownership grant: each confirmed instance represents one ownership span so
     * [sizeLoop] resyncs on every new grant without re-sending on duplicate notifications.
     */
    private class TrackedClaim(
        val client: RexClient,
        val sessionId: String,
        val blockId: String,
        val confirmed: Boolean = false,
    ) {
        fun matches(sessionId: String, blockId: String): Boolean =
            this.sessionId == sessionId && this.blockId == blockId

        fun confirm(): TrackedClaim = TrackedClaim(client, sessionId, blockId, confirmed = true)
    }

    private val sizeSync = PaneSizeSync()

    /** Who owns each pane, as Rex's `block_owner_changed` events report it. */
    private val paneOwners = BlockOwnership()

    /** The pane this phone holds (or has an in-flight claim on). Updated only under [ownership]. */
    private val trackedClaim = MutableStateFlow<TrackedClaim?>(null)

    /**
     * The pane this phone has been showing since the person last chose it. A connection coming
     * back is not a new showing: a desktop that took the pane meanwhile keeps it. Choosing a pane,
     * or leaving the terminal, ends the showing, and showing it again takes it as always.
     */
    @Volatile private var shownPane: Pair<String, String>? = null

    /** The panes a `watchPane` flow is collecting: the terminal screen is on one of them. */
    private val watchedPanes: MutableSet<Pair<String, String>> = ConcurrentHashMap.newKeySet()

    /**
     * The panes the user handed back to the desktop. A release belongs to the pane, not to the
     * screen: showing that pane again, in this session or another one, must not take it back. Only
     * Take over, closing the pane or the connection ends it.
     */
    private val releasedBlocks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Serializes owning and disowning, so a release cannot be undone by a take that is in flight. */
    private val ownership = Mutex()

    fun setSize(cols: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        sizeSync.update(cols, rows, cellWidthPx, cellHeightPx)
    }

    fun resetForNewConnection() {
        paneOwners.reset()
    }

    fun clearReleased() {
        releasedBlocks.clear()
    }

    fun clearShownPane() {
        shownPane = null
    }

    fun seedOwners(view: SessionView) {
        paneOwners.seed(view)
    }

    fun noteOwners(view: SessionView) {
        paneOwners.noteOwners(view)
    }

    fun forgetBlock(blockId: String) {
        releasedBlocks -= blockId
        paneOwners.forget(blockId)
    }

    fun onSessionDropped(sessionId: String) {
        trackedClaim.update { if (it?.sessionId == sessionId) null else it }
    }

    suspend fun onBlockClosed(client: RexClient, sid: String, blockId: String) {
        ownership.withLock {
            if (currentClient() === client && trackedClaim.value?.matches(sid, blockId) == true) {
                trackedClaim.value = null
            }
        }
        forgetBlock(blockId)
    }

    suspend fun onSessionSwitching(client: RexClient, targetSessionId: String) {
        ownership.withLock {
            liveClientFlow.requireCurrent(client)
            if (trackedClaim.value?.sessionId != targetSessionId) releaseTrackedClaimLocked(client)
        }
    }

    suspend fun deactivateTerminal() {
        ownership.withLock {
            releaseTrackedClaimLocked(currentClient())
            shownPane = null
            state.update { if (!it.owning) it else it.copy(owning = false) }
        }
    }

    suspend fun releaseOnDisconnect(client: RexClient) {
        ownership.withLock { releaseTrackedClaimLocked(client) }
    }

    fun isOwningPane(sessionId: String?, blockId: String?): Boolean {
        val claim = trackedClaim.value
        return sessionId != null && blockId != null && blockId !in releasedBlocks &&
            claim != null && claim.confirmed && claim.matches(sessionId, blockId)
    }

    fun registerWatched(pane: Pair<String, String>) {
        watchedPanes += pane
    }

    fun unregisterWatched(pane: Pair<String, String>) {
        watchedPanes -= pane
    }

    /**
     * Takes and sizes [blockId] for as long as [liveClientFlow] stays live on each control
     * connection. Cancelled when `watchPane` stops collecting.
     */
    suspend fun watchOwnership(sid: String, blockId: String) {
        liveClientFlow.collectLatest { client ->
            if (client == null) return@collectLatest
            coroutineScope {
                // collectLatest cancels it with the span, so a reconnect replaces the
                // loop instead of adding a second one that sizes the pane as well.
                launch { sizeLoop(client, sid, blockId) }
                var ownBackoff = MIN_OWN_BACKOFF_MS
                while (isActive && liveClientFlow.value === client) {
                    if (blockId in releasedBlocks) {
                        markReleased(sid, blockId)
                        break
                    }
                    try {
                        ensureOwned(sid, blockId)
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NotReadyException) {
                        trace("pane $blockId: ownership stopped (${e.message})")
                        break
                    } catch (e: RexCallException) {
                        trace("pane $blockId: ownership failed: ${e.code} ${e.message}")
                        if (e.isNotFound()) break
                    } catch (e: Exception) {
                        trace("pane $blockId: ownership failed: ${e.message}")
                    }
                    delay(ownBackoff.milliseconds)
                    ownBackoff = (ownBackoff * 2).coerceAtMost(MAX_OWN_BACKOFF_MS)
                }
            }
        }
    }

    /**
     * Hands the shown pane back to the desktop, and stops taking it back: the desktop then gives it
     * its own size and keyboard. The stream stays open, so the phone keeps showing the pane. The
     * release outlives this screen; it belongs to the pane until Take over.
     */
    suspend fun releasePane(sid: String, block: String) {
        trace("pane $block: release asked")
        // Marked before the lock, so an own_block already in flight sees it and gives the pane back.
        releasedBlocks.add(block)
        markReleased(sid, block)
        ownership.withLock {
            // A takeOver() that landed before this lock wins: do not disown the pane we just retook.
            if (block !in releasedBlocks) return@withLock
            if (trackedClaim.value?.matches(sid, block) == true) {
                releaseTrackedClaimLocked(currentClient())
            } else {
                // No tracked claim on this pane; explicitly leaving its line is still safe.
                val client = liveClientFlow.liveClient()
                client.call("session.disown_block", blockIdsPayload(sid, block), timeoutMs = DISOWN_TIMEOUT_MS)
                liveClientFlow.requireCurrent(client)
            }
            markReleased(sid, block)
        }
    }

    /** Takes a released pane back, and starts keeping it at this phone's size again. */
    suspend fun takeOver(sid: String, block: String) {
        trace("pane $block: take over asked")
        ownership.withLock {
            releasedBlocks.remove(block)
            takePaneLocked(sid, block)
        }
    }

    /**
     * Rex reported that a block's owner changed. The event names the new owner, the one before and
     * why, and it arrives for every change, so it is the authority here rather than a poll or a
     * view fetched in its wake. The shown pane is handed back when another client has it, shown as
     * owned when this phone does, and nothing is done to a block the person is not looking at.
     */
    fun onBlockOwnerChanged(client: RexClient, connScope: CoroutineScope, sid: String, payload: JSONObject) {
        val change = parseOwnerChange(payload) ?: return
        if (liveClientFlow.value !== client) return
        val me = client.welcome?.clientId ?: return
        applyOwnerToView(sid, change.blockId, change.owner)
        val shown = isShownPane(state.value, sid, change.blockId)
        val decision = paneOwners.onOwnerChanged(
            me,
            change.blockId,
            shown,
            released = change.blockId in releasedBlocks,
            change = change,
        )
        if (!shown) return
        when (decision) {
            OwnershipDecision.Owned -> {
                connScope.launch {
                    ownership.withLock {
                        fun stillAdoptable(): Boolean = liveClientFlow.value === client &&
                            paneOwners.ownerOf(change.blockId) == me &&
                            change.blockId !in releasedBlocks &&
                            isShownPane(state.value, sid, change.blockId)
                        if (!stillAdoptable()) return@withLock
                        try {
                            adoptOwnedLocked(client, sid, change.blockId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            trace("pane ${change.blockId}: adopt failed: ${e.message}")
                            return@withLock
                        }
                        if (!stillAdoptable()) {
                            if (liveClientFlow.value === client && paneOwners.ownerOf(change.blockId) == me) {
                                releaseTrackedClaimLocked(client)
                            }
                            return@withLock
                        }
                        markOwned(sid, change.blockId)
                    }
                }
            }

            OwnershipDecision.Yield -> {
                trace("pane ${change.blockId}: ${change.owner} has it (loss=${change.isLoss}); handing it back")
                yieldPane(sid, change.blockId, client, connScope)
            }

            // The pane became free - another client let it go, or this one lost its claim.
            OwnershipDecision.Claim -> claimPane(sid, change.blockId, client, connScope)

            OwnershipDecision.Idle -> {
                // Nobody owns the pane this phone was holding: it lost the claim without a
                // release, so it must stop showing the pane as its own. Re-check under the
                // ownership lock so a stale owner=null event cannot wipe out an in-flight claim
                // that just succeeded, and so an in-flight Owned adoption cannot outrace it.
                if (change.owner == null) {
                    connScope.launch {
                        ownership.withLock {
                            if (liveClientFlow.value !== client) return@withLock
                            val claim = trackedClaim.value
                            val ownsThisPane = claim == null || claim.matches(sid, change.blockId)
                            if (paneOwners.ownerOf(change.blockId) != me && state.value.owning && ownsThisPane) {
                                trackedClaim.value = null
                                trace("pane ${change.blockId}: no owner (loss=${change.isLoss}); not this phone's")
                                markReleased(sid, change.blockId)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Applies the phone's size to the pane for each confirmed ownership span while this phone owns it. */
    private suspend fun sizeLoop(client: RexClient, sid: String, blockId: String) {
        combine(state, trackedClaim) { st, claim ->
            if (claim == null || !claim.confirmed || claim.client !== client || !claim.matches(sid, blockId)) {
                return@combine null
            }
            val active = st.owning &&
                st.activeSessionId == sid &&
                blockId !in releasedBlocks &&
                st.view?.focusedBlock()?.id == blockId
            if (active) claim else null
        }
            .distinctUntilChanged()
            .collectLatest { claim ->
                if (claim == null) return@collectLatest
                sizeSync.sync { size ->
                    rpc(
                        "com.superlogical.terminal.resize",
                        JSONObject()
                            .put("session_id", sid)
                            .put("block_id", blockId)
                            .put(
                                "args",
                                JSONObject()
                                    .put("columns", size.cols)
                                    .put("rows", size.rows)
                                    .put("cell_width_px", size.cellWidthPx)
                                    .put("cell_height_px", size.cellHeightPx),
                            ),
                    )
                }
            }
    }

    /**
     * Shows the pane as this phone's, or takes it.
     *
     * A pane this phone is already showing keeps its holder when only the connection comes back:
     * a desktop that took it meanwhile keeps it, and the phone shows the desktop's screen until
     * Take over is tapped. Choosing the pane is what takes it from another client.
     */
    private suspend fun ensureOwned(sid: String, block: String) {
        val pane = sid to block
        val yieldClient = ownership.withLock {
            val client = liveClientFlow.liveClient()
            if (state.value.activeSessionId != sid) throw NotReadyException("Terminal session changed")
            val me = client.welcome?.clientId ?: throw NotReadyException("Not connected yet")
            val decision = paneOwners.onShown(
                me,
                block,
                released = block in releasedBlocks,
                takeFromOthers = shownPane != pane,
            )
            val result = when (decision) {
                OwnershipDecision.Owned -> {
                    adoptOwnedLocked(client, sid, block)
                    markOwned(sid, block)
                    null
                }

                OwnershipDecision.Claim -> {
                    takePaneLocked(sid, block)
                    null
                }

                OwnershipDecision.Yield -> client

                // Released, or a claim for this pane is already on the wire: its answer decides.
                OwnershipDecision.Idle -> null
            }
            // A showing is established only once this attempt got an answer, so a failed one is
            // retried as a showing and a reconnect finds the pane already established.
            shownPane = pane
            result
        }
        if (yieldClient != null) yieldPane(sid, block, yieldClient)
    }

    /** Caller holds [ownership]. Records [next] and guards against a concurrent lockless `dropSession`. */
    private fun installClaimLocked(next: TrackedClaim): TrackedClaim {
        trackedClaim.value = next
        if (state.value.sessions.none { it.id == next.sessionId }) {
            trackedClaim.compareAndSet(next, null)
            throw NotReadyException("Terminal session closed")
        }
        return next
    }

    /**
     * Caller holds [ownership]. Rex already names this phone the pane's owner - a claim made for it,
     * or one that outlived the connection - so it is tracked as one of this phone's claims. Any
     * other claim is released first, as a take would do.
     */
    private suspend fun adoptOwnedLocked(client: RexClient, sid: String, block: String) {
        val current = trackedClaim.value
        if (current != null && current.client === client && current.matches(sid, block)) {
            if (!current.confirmed) {
                trackedClaim.compareAndSet(current, current.confirm())
            }
            return
        }
        releaseTrackedClaimLocked(client)
        liveClientFlow.requireCurrent(client)
        if (state.value.sessions.none { it.id == sid }) throw NotReadyException("Terminal session closed")
        installClaimLocked(TrackedClaim(client, sid, block, confirmed = true))
    }

    /** Caller holds [ownership]. */
    private suspend fun takePaneLocked(sid: String, block: String) {
        var settled = false
        try {
            if (block in releasedBlocks) {
                // A release or a yield got in first: finally abandons any pending claim.
                markReleased(sid, block)
                return
            }
            val client = liveClientFlow.liveClient()
            if (state.value.activeSessionId != sid) throw NotReadyException("Terminal session changed")
            if (trackedClaim.value?.let { it.client === client && it.matches(sid, block) } != true) {
                releaseTrackedClaimLocked(client)
            }
            liveClientFlow.requireCurrent(client)
            val st = state.value
            if (st.phase != Phase.Live || st.activeSessionId != sid || st.sessions.none { it.id == sid }) {
                throw NotReadyException("Retired terminal target")
            }
            // Record the claim before dispatch. A timeout or cancellation cannot prove that Rex did
            // not process own_block; retirement must still attempt to disown this exact pane.
            val next = installClaimLocked(TrackedClaim(client, sid, block))
            // Take over or claimPane enters here without a showing to open the claim; doing it again is a no-op.
            paneOwners.openClaim(block)
            val reply = client.call("session.own_block", blockIdsPayload(sid, block).put("mode", "take"))
            liveClientFlow.requireCurrent(client)
            val me = client.welcome?.clientId
            val owner = reply.optJSONArray("blocks")?.let { blocks ->
                var found: String? = null
                for (i in 0 until blocks.length()) {
                    val item = blocks.optJSONObject(i) ?: continue
                    if (item.optNullableString("block_id") == block) {
                        found = item.optNullableString("owner")
                        break
                    }
                }
                found
            }
            // Rex names the owner after the take, so its answer says whether the pane was this
            // phone's. A server that leaves the list out is taken at its word, as it was before.
            // A change that named another client after this claim took effect outranks the answer.
            val settledOwner = paneOwners.claimSettled(block, owner ?: me)
            settled = true
            if (block in releasedBlocks || (me != null && settledOwner != me)) {
                if (block !in releasedBlocks) {
                    trace("pane $block: take did not win; ${settledOwner ?: "no owner"} has it")
                    if (settledOwner != null) releasedBlocks.add(block)
                }
                releaseTrackedClaimLocked(client)
                markReleased(sid, block)
                return
            }
            val confirmed = next.confirm()
            // If dropSession(sid) cleared `next` while own_block was in flight, never resurrect it.
            if (!trackedClaim.compareAndSet(next, confirmed)) {
                return
            }
            val now = state.value
            if (!isActivePane(now, sid, block)) {
                if (now.sessions.any { it.id == sid }) {
                    releaseTrackedClaimLocked(client)
                } else {
                    trackedClaim.compareAndSet(confirmed, null)
                }
                return
            }
            markOwned(sid, block)
        } finally {
            if (!settled) paneOwners.abandonClaim(block)
        }
    }

    /** Called under [ownership]. Issues a single best-effort `session.disown_block` for [trackedClaim]. */
    private suspend fun releaseTrackedClaimLocked(client: RexClient?) {
        val claim = trackedClaim.value ?: return
        if (client != null && claim.client !== client) return
        if (!trackedClaim.compareAndSet(claim, null)) return
        if (client == null) return
        disownBestEffort(client, claim.sessionId, claim.blockId, "disown")
    }

    private suspend fun disownBestEffort(client: RexClient, sid: String, blockId: String, label: String) {
        try {
            client.call("session.disown_block", blockIdsPayload(sid, blockId), timeoutMs = DISOWN_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("pane $blockId: $label failed (ignored): ${e.message}")
        }
    }

    /** Claims the shown pane this phone decided to take; [takePaneLocked] opens the claim under [ownership]. */
    private fun claimPane(sid: String, block: String, client: RexClient, scope: CoroutineScope) {
        scope.launch {
            try {
                ownership.withLock {
                    if (liveClientFlow.value !== client || !isShownPane(state.value, sid, block)) return@launch
                    val me = client.welcome?.clientId
                    if (me != null && trackedClaim.value?.matches(sid, block) == true &&
                        paneOwners.ownerOf(block) == me
                    ) {
                        return@launch
                    }
                    takePaneLocked(sid, block)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("pane $block: claim failed: ${e.message}")
                // Nothing was won, so the screen must not keep showing the pane as this phone's.
                ownership.withLock {
                    if (liveClientFlow.value !== client) return@withLock
                    markReleased(sid, block)
                }
            }
        }
    }

    /**
     * Hands a pane another client took back to it, as the desktop does when the phone takes one of
     * its panes. The claim is disowned too: losing ownership does not remove a queued claim on Rex,
     * and one left there would take the pane back as soon as the other client looked away.
     */
    private fun yieldPane(sid: String, block: String, client: RexClient, scope: CoroutineScope? = activeScope()) {
        if (liveClientFlow.value !== client) return
        // Marked before the lock, so an own_block already in flight sees it and gives the pane back.
        releasedBlocks.add(block)
        markReleased(sid, block)
        val targetScope = scope ?: return
        targetScope.launch {
            ownership.withLock {
                if (liveClientFlow.value !== client || block !in releasedBlocks) return@withLock
                // A take over that landed after this yield was queued wins: its pane is not ours
                // to disown any more.
                if (trackedClaim.value?.matches(sid, block) == true) {
                    releaseTrackedClaimLocked(client)
                } else {
                    // After a resumed reconnect trackedClaim is null, but Rex may still hold a
                    // queued claim from before the drop.
                    disownBestEffort(client, sid, block, "yield disown")
                }
            }
        }
    }

    /** Keeps the cached view's owner truthful without a round trip that could name the old one. */
    private fun applyOwnerToView(sid: String, block: String, owner: String?) {
        state.update { st ->
            val view = st.views[sid] ?: return@update st
            val updated = view.withOwner(block, owner)
            if (updated === view) st else st.copy(views = st.views + (sid to updated))
        }
    }

    private fun isActivePane(st: PocketState, sid: String, block: String): Boolean =
        st.activeSessionId == sid && ((sid to block) in watchedPanes || st.view?.focusedBlock()?.id == block)

    private fun isShownPane(st: PocketState, sid: String, block: String): Boolean =
        (sid to block) in watchedPanes && st.activeSessionId == sid && st.view?.focusedBlock()?.id == block

    private fun markOwned(sid: String, block: String) {
        var changed = false
        state.update { st ->
            if (st.owning || !isActivePane(st, sid, block)) {
                changed = false
                st
            } else {
                changed = true
                st.copy(owning = true)
            }
        }
        if (changed) trace("pane $block: owned")
    }

    private fun markReleased(sid: String, block: String) {
        var changed = false
        state.update { st ->
            if (!st.owning || !isActivePane(st, sid, block)) {
                changed = false
                st
            } else {
                changed = true
                st.copy(owning = false)
            }
        }
        if (changed) trace("pane $block: released")
    }

    private fun blockIdsPayload(sid: String, blockId: String): JSONObject =
        JSONObject().put("session_id", sid).put("block_ids", JSONArray().put(blockId))

    private companion object {
        const val MIN_OWN_BACKOFF_MS = 400L
        const val MAX_OWN_BACKOFF_MS = 5_000L
        const val DISOWN_TIMEOUT_MS = 1_000L
    }
}
