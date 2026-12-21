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

    private sealed interface State {
        data object Foreground : State
        data class Background(val network: String?) : State
    }

    private var state: State = State.Foreground

    /** The app left the screen while on [network]. */
    @Synchronized
    fun leave(network: String?) {
        state = State.Background(network)
    }

    /**
     * The node already found its paths again while the app was away; computes [network] only when
     * away so callers skip unnecessary network lookups while foregrounded.
     */
    @Synchronized
    fun resetIfAway(network: () -> String?) {
        if (state is State.Background) state = State.Background(network())
    }

    /**
     * The app is back on [network]. Without a matching [leave] nothing is known about the node's
     * paths, so they count as changed. No network at all is left to the callback that will see one
     * come back.
     */
    @Synchronized
    fun returned(network: String?): Verdict {
        val prev = state
        state = State.Foreground
        return when {
            network == null -> Verdict.Offline
            prev is State.Background && network == prev.network -> Verdict.Unchanged
            else -> Verdict.Changed
        }
    }
}
