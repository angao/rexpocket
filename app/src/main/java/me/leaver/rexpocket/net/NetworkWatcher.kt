package me.leaver.rexpocket.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import me.leaver.rexpocket.diagnostics.Diagnostics

/**
 * Calls [onChange] when the phone's default network becomes a different one: Wi-Fi to mobile data,
 * or back after a gap. A socket on the network that went away can take a minute of pings to notice,
 * so the connection is better redialed at once. The first network seen after [start] is not a change.
 */
class NetworkWatcher(
    context: Context,
    private val onLost: () -> Unit = {},
    private val onChange: (Network) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    private var current: Network? = null
    private var started = false
    private var active = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val shouldNotify: Boolean
            val hadPrevious: Boolean
            synchronized(lock) {
                if (!active) return
                val previous = current
                current = network
                hadPrevious = previous != null
                shouldNotify = started && previous != network
                started = true
            }
            Diagnostics.event(TAG, "network available (was $hadPrevious)")
            if (shouldNotify) onChange(network)
        }

        override fun onLost(network: Network) {
            val lostCurrent: Boolean
            synchronized(lock) {
                if (!active) return
                lostCurrent = current == network
                if (lostCurrent) current = null
            }
            Diagnostics.event(TAG, "network lost (current=$lostCurrent)")
            if (lostCurrent) onLost()
        }
    }

    fun start() {
        val cm = connectivity ?: return
        synchronized(lock) {
            if (active) return
            active = true
            started = false
            current = null
        }
        val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        if (!registered) synchronized(lock) { active = false }
    }

    fun stop() {
        val wasActive = synchronized(lock) {
            val prev = active
            active = false
            started = false
            current = null
            prev
        }
        if (wasActive) runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }

    private companion object {
        const val TAG = "RexPocketNet"
    }
}
