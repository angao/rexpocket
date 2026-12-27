package me.leaver.rexpocket.core

/**
 * Whether the phone's network is still the one the tailnet node last found its paths on when the
 * app comes back to the screen. Rebinding the node's sockets throws its direct paths away, and the
 * connection then crawls back through DERP; on an unchanged network that cost is pure loss, so it
 * is paid only when the network really moved. A network is described by a string that changes
 * whenever its identity or addresses do.
 */
class AwayCheck {
    enum class Verdict { Unchanged, Changed, Offline }

    private var away = false
    private var awayNetwork: String? = null

    /** The app left the screen while on [network]. */
    @Synchronized
    fun leave(network: String?) {
        away = true
        awayNetwork = network
    }

    /**
     * The node already found its paths again while the app was away; computes [network] only when
     * away so callers skip unnecessary network lookups while foregrounded.
     */
    @Synchronized
    fun resetIfAway(network: () -> String?) {
        if (away) awayNetwork = network()
    }

    /**
     * The app is back on [network]. Without a matching [leave] nothing is known about the node's
     * paths, so they count as changed. No network at all is left to the callback that will see one
     * come back.
     */
    @Synchronized
    fun returned(network: String?): Verdict {
        val wasAway = away
        val prevNetwork = awayNetwork
        away = false
        awayNetwork = null
        return when {
            network == null -> Verdict.Offline
            wasAway && network == prevNetwork -> Verdict.Unchanged
            else -> Verdict.Changed
        }
    }
}
