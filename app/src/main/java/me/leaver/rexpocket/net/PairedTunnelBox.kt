package me.leaver.rexpocket.net

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.core.PairingLink
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.go.tailnet.PairSession
import me.leaver.rexpocket.go.tailnet.PairedTunnel
import me.leaver.rexpocket.go.tailnet.PairedTunnelCallback
import me.leaver.rexpocket.go.tailnet.PairingCallback
import me.leaver.rexpocket.go.tailnet.Tailnet
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

const val PAIRING_LOG_TAG = "RexPocketPair"

sealed interface PairingProgress {
    data object Connecting : PairingProgress
    data class Waiting(val code: String) : PairingProgress
    data class Allowed(val address: String, val clientKey: String) : PairingProgress {
        override fun toString(): String = "Allowed(address=[REDACTED], clientKey=[REDACTED])"
    }
    data object Refused : PairingProgress
    data object Closed : PairingProgress
    data class Failed(val reason: String, val detail: String) : PairingProgress
}

/** One active interactive pairing handshake backed by Go's [PairSession]. */
class ActivePairing internal constructor(
    private val session: PairSession,
    val progress: StateFlow<PairingProgress>,
) {
    private val cancelled = AtomicBoolean(false)

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            runCatching { session.cancel() }
        }
    }
}

/**
 * One connected paired host's persistent WireGuard+PSK Tailcat tunnel and loopback SOCKS5 proxy.
 * Closing the tunnel unregisters the loopback SOCKS5 password and tears down the Go client.
 */
class PairedHostTunnel internal constructor(
    private val tunnel: PairedTunnel,
) : Closeable {
    val socksPort: Int = tunnel.proxyPort()
    private val closed = AtomicBoolean(false)

    init {
        TailnetProxyAuth.register(socksPort, tunnel.proxyPassword())
    }

    fun reset() {
        if (closed.get()) return
        runCatching { tunnel.reset() }
    }

    fun dropActive() {
        if (closed.get()) return
        runCatching { tunnel.dropActive() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        TailnetProxyAuth.forget(socksPort)
        runCatching { tunnel.close() }
    }
}

/** Factory for Rex Pairing handshakes and persistent paired host tunnels. */
class PairedTunnelBox(
    context: Context,
    private val tailscaleBox: TailscaleBox,
) {
    private val context: Context = context.applicationContext

    private fun stateDir(): File = File(context.filesDir, "pairing").apply { mkdirs() }

    fun startPairing(link: PairingLink, deviceName: String = defaultPairingDeviceName()): ActivePairing {
        val state = MutableStateFlow<PairingProgress>(PairingProgress.Connecting)
        val callback = object : PairingCallback {
            override fun onState(stateJSON: String) {
                val parsed = parsePairingState(stateJSON) ?: return
                Diagnostics.event(PAIRING_LOG_TAG, "pairing state=${parsed::class.simpleName}")
                state.value = parsed
            }

            override fun log(line: String) {
                if (BuildConfig.DEBUG) Log.d(PAIRING_LOG_TAG, line)
            }
        }
        val session = Tailnet.startPairing(
            stateDir().absolutePath,
            link.address.raw,
            link.token,
            deviceName,
            tailscaleBox.pairingPlatform(),
            callback,
            BuildConfig.DEBUG,
        )
        return ActivePairing(session, state)
    }

    fun openTunnel(
        rexAddress: String,
        clientKey: String,
        onRelaysUpdated: (String) -> Unit,
    ): PairedHostTunnel {
        val callback = object : PairedTunnelCallback {
            override fun onRelaysUpdated(newRexAddr: String) {
                Diagnostics.event(PAIRING_LOG_TAG, "paired host updated relay list")
                onRelaysUpdated(newRexAddr)
            }

            override fun log(line: String) {
                if (BuildConfig.DEBUG) Log.d(PAIRING_LOG_TAG, line)
            }
        }
        val tunnel = Tailnet.openPairedTunnel(
            stateDir().absolutePath,
            rexAddress,
            clientKey,
            tailscaleBox.pairingPlatform(),
            callback,
            BuildConfig.DEBUG,
        )
        return PairedHostTunnel(tunnel)
    }

    companion object {
        fun defaultPairingDeviceName(): String {
            val brand = Build.MANUFACTURER.orEmpty().trim()
            val model = Build.MODEL.orEmpty().trim()
            val combined = when {
                model.isBlank() -> brand
                brand.isBlank() || model.startsWith(brand, ignoreCase = true) -> model
                else -> "$brand $model"
            }
            return combined.ifBlank { "RexPocket" }.take(64)
        }

        internal fun parsePairingState(json: String): PairingProgress? = runCatching {
            val o = JSONObject(json)
            when (o.optString("state")) {
                "connecting" -> PairingProgress.Connecting
                "waiting" -> PairingProgress.Waiting(o.optString("code"))
                "allowed" -> PairingProgress.Allowed(
                    address = o.optString("address"),
                    clientKey = o.optString("clientKey"),
                )
                "refused" -> PairingProgress.Refused
                "closed" -> PairingProgress.Closed
                "error" -> PairingProgress.Failed(
                    reason = o.optString("reason"),
                    detail = o.optString("error"),
                )
                else -> null
            }
        }.getOrNull()
    }
}
