package me.leaver.rexpocket.core

/**
 * One `block_owner_changed` payload: who owns [blockId] now, if anyone, who did before, and
 * whether the change was an involuntary loss (`lost` or `disconnect`).
 */
internal data class OwnerChange(
    val blockId: String,
    val owner: String?,
    val previous: String?,
    val isLoss: Boolean,
)

/** What the session should do about the shown pane after an ownership change. */
internal enum class OwnershipDecision {
    /** Leave the pane as it is: it is another client's, or nothing is to be done yet. */
    Idle,

    /** The shown pane is this phone's now. */
    Owned,

    /** Another client has the shown pane: hand it back and stop claiming it. */
    Yield,

    /** Claim the shown pane, as the phone does when it shows one. */
    Claim,
}

/**
 * Who owns each pane, as Rex reports it, and whether this phone is claiming one.
 *
 * Rex sends `block_owner_changed` for every change of owner, naming the new owner, the one before
 * and why it changed. That event is the authority here, the way it is in the desktop client: a
 * `session.view` fetched in answer to the event can still name the old owner, so a view only seeds
 * what the events have not described - the snapshot of a new connection and blocks never seen
 * before.
 *
 * The rules are the desktop client's. A pane is taken when it is shown. A pane another client takes
 * from this phone is handed back, never taken again in a loop: the desktop takes a pane when its
 * own window is focused, and taking it back made the two trade it every few seconds. And a claim
 * that has not been answered is not sent again - one outstanding claim at a time.
 */
internal class BlockOwnership {
    private class PendingClaim(
        val blockId: String,
        /** True once a change naming this phone arrives while its claim is on the wire. */
        var seen: Boolean = false,
    )

    /** The last owner each block was reported to have; a null value means nobody owns it. */
    private val owners = HashMap<String, String?>()

    /** The block whose claim is on the wire, if one is: the single-flight guard. */
    private var pending: PendingClaim? = null

    /** A new control connection is a new client: the old owners and any claim describe the old one. */
    @Synchronized
    fun reset() {
        owners.clear()
        pending = null
    }

    /** Takes the owners of a connection's first snapshot; events take over from there. */
    @Synchronized
    fun seed(snapshot: Map<String, String?>) {
        owners.putAll(snapshot)
    }

    /** Takes the owners of a connection's first snapshot directly from [view] without a temporary map. */
    @Synchronized
    fun seed(view: SessionView) {
        view.forEachBlock { owners[it.id] = it.owner }
    }

    /** Fills in blocks the events have not named yet; a later view never overrides one that they have. */
    @Synchronized
    fun noteOwners(view: Map<String, String?>) {
        for ((block, owner) in view) {
            if (!owners.containsKey(block)) owners[block] = owner
        }
    }

    /** Fills in blocks from [view] that events have not named yet without allocating an intermediate map. */
    @Synchronized
    fun noteOwners(view: SessionView) {
        view.forEachBlock { b ->
            if (!owners.containsKey(b.id)) owners[b.id] = b.owner
        }
    }

    @Synchronized
    fun forget(blockId: String) {
        owners.remove(blockId)
        if (pending?.blockId == blockId) pending = null
    }

    @Synchronized
    fun ownerOf(blockId: String): String? = owners[blockId]

    /**
     * The pane was just shown: this phone takes it, unless Rex already names this client as its
     * owner or a claim for it is still unanswered.
     *
     * [takeFromOthers] is false when the pane was already on screen and only the connection came
     * back. Then a pane another client owns is handed back as [OwnershipDecision.Yield] rather than
     * taken: the desktop may have taken it while the phone was away, and taking it now would be
     * the fight that a yield ends. A pane nobody owns is still taken, as when it was shown.
     */
    @Synchronized
    fun onShown(
        me: String,
        blockId: String,
        released: Boolean,
        takeFromOthers: Boolean = true,
    ): OwnershipDecision {
        if (pending?.blockId == blockId) return OwnershipDecision.Idle
        if (owners[blockId] == me) return OwnershipDecision.Owned
        if (released) return OwnershipDecision.Idle
        if (!takeFromOthers && owners[blockId] != null) return OwnershipDecision.Yield
        openClaim(blockId)
        return OwnershipDecision.Claim
    }

    /**
     * Rex reported a change of owner. [shown] is true for the pane on screen, which is the only one
     * this phone claims or hands back; every other block is remembered and left alone. [released]
     * is true while the user handed this pane back, which keeps it the desktop's.
     */
    @Synchronized
    fun onOwnerChanged(
        me: String,
        blockId: String,
        shown: Boolean,
        released: Boolean,
        change: OwnerChange,
    ): OwnershipDecision {
        owners[blockId] = change.owner
        // A claim for this pane is on the wire: its answer decides, not an older change.
        val claim = pending
        if (claim != null && claim.blockId == blockId) {
            if (change.owner == me) claim.seen = true
            return OwnershipDecision.Idle
        }
        if (!shown || released) return OwnershipDecision.Idle
        if (change.owner == me) return OwnershipDecision.Owned
        if (change.owner == null) {
            // Nobody owns it now. This is also how this phone's own disown comes back, and taking
            // the pane again there is the fight with the desktop that a release ends. Anything
            // else - another client let go, or this client lost the claim - leaves it free to take.
            val ownDisown = change.previous == me && !change.isLoss
            // Do not open the claim here: onOwnerChanged runs outside PocketSession's ownership
            // lock, so the caller acquires ownership and calls openClaim in takePaneLocked.
            return if (ownDisown) OwnershipDecision.Idle else OwnershipDecision.Claim
        }
        // Another client took the pane: hand it back rather than fight for it, as the desktop does
        // when the phone takes one of its panes.
        return OwnershipDecision.Yield
    }

    /**
     * The claim finished: [owner] is what Rex answered with, or null when it could not be sent.
     *
     * Returns the owner the caller should act on: the event that superseded the answer when the
     * claim had already taken effect before a takeover, or [owner] otherwise.
     */
    @Synchronized
    fun claimSettled(blockId: String, owner: String?): String? {
        // An answer that arrives after this claim already took effect and was superseded by a
        // later owner event must not overwrite that newer owner; otherwise the reply is current.
        val claim = pending?.takeIf { it.blockId == blockId }
        val superseded = claim != null && claim.seen && owners[blockId] != owner
        if (claim != null) pending = null
        if (owner != null && claim != null && !superseded) owners[blockId] = owner
        return if (superseded) owners[blockId] else owner
    }

    /** The claim ended without an answer; it may be sent again on the next change. */
    @Synchronized
    fun abandonClaim(blockId: String) {
        if (pending?.blockId == blockId) pending = null
    }

    /**
     * Opens the claim for a pane this phone decided to take - Take over, or a pane that became
     * free - so that a change of owner arriving while it is on the wire waits for its answer
     * instead of naming an owner behind it. Claiming the same pane again changes nothing.
     */
    @Synchronized
    fun openClaim(blockId: String) {
        if (pending?.blockId == blockId) return
        pending = PendingClaim(blockId)
    }
}

/** Reads a `block_owner_changed` payload, or null when it names no block. */
internal fun parseOwnerChange(payload: org.json.JSONObject): OwnerChange? {
    val block = payload.optNullableString("block_id") ?: return null
    val reason = payload.optNullableString("reason")
    return OwnerChange(
        blockId = block,
        owner = payload.optNullableString("owner"),
        previous = payload.optNullableString("previous"),
        isLoss = reason == "lost" || reason == "disconnect",
    )
}
