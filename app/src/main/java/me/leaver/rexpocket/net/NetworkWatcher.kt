package me.leaver.rexpocket.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import me.leaver.rexpocket.diagnostics.Diagnostics

/**
 * Watches the phone's default network via a single [ConnectivityManager] callback.
 *
 * Calls [onChange] when the default network becomes a different one (Wi-Fi to mobile data, or back
 * after a gap; the first network seen after [start] is not a change), [onLinkChanged] when the
 * current default network's link addresses change (ignoring initial delivery and DNS/route-only
 * updates), and [onLost] when the current default network goes away.
 */
class NetworkWatcher(
    context: Context,
    private val onLost: () -> Unit = {},
    private val onLinkChanged: () -> Unit = {},
    private val onChange: (Network) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    private var current: Network? = null
    private var lastAddresses: Set<String>? = null
    private var started = false
    private var active = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val shouldNotify: Boolean
            val hadPrevious: Boolean
            synchronized(lock) {
                if (!active) return
                val previous = current
                if (previous != network) lastAddresses = null
                current = network
                hadPrevious = previous != null
                shouldNotify = started && previous != network
                started = true
            }
            Diagnostics.event(TAG, "network available (was $hadPrevious)")
            if (shouldNotify) onChange(network)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val changed = synchronized(lock) {
                if (!active || network != current) return
                val addresses = linkProperties.linkAddresses.mapTo(HashSet()) { it.toString() }
                val previous = lastAddresses
                lastAddresses = addresses
                // Ignore the initial delivery right after registration and DNS/route-only updates.
                previous != null && previous != addresses
            }
            if (changed) onLinkChanged()
        }

        override fun onLost(network: Network) {
            val lostCurrent: Boolean
            synchronized(lock) {
                if (!active) return
                lostCurrent = current == network
                if (lostCurrent) {
                    current = null
                    lastAddresses = null
                }
            }
            Diagnostics.event(TAG, "network lost (current=$lostCurrent)")
            if (lostCurrent) onLost()
        }
    }

    fun start() {
        val cm = connectivity ?: return
        // Suppress the immediate onAvailable callback when already online at start, while still
        // notifying on the first offline -> online transition.
        val offlineAtStart = runCatching { cm.activeNetwork == null }.getOrDefault(false)
        synchronized(lock) {
            if (active) return
            active = true
            started = offlineAtStart
            current = null
            lastAddresses = null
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
            lastAddresses = null
            prev
        }
        if (wasActive) runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }

    private companion object {
        const val TAG = "RexPocketNet"
    }
}
