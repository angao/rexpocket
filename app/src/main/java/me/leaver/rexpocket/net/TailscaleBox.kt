package me.leaver.rexpocket.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.core.AwayCheck
import me.leaver.rexpocket.core.TailnetPath
import me.leaver.rexpocket.core.peerFor
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.go.tailnet.Node
import me.leaver.rexpocket.go.tailnet.Platform
import me.leaver.rexpocket.go.tailnet.Tailnet
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Android's SOCKS Socket implementation asks the process authenticator for RFC 1929 credentials. */
internal object TailnetProxyAuth : Authenticator() {
    private val passwords = ConcurrentHashMap<Int, String>()

    init {
        setDefault(this)
    }

    fun register(port: Int, password: String) {
        passwords[port] = password
    }

    fun forget(port: Int) {
        passwords.remove(port)
    }

    override fun getPasswordAuthentication(): PasswordAuthentication? {
        if (requestingProtocol != "SOCKS5" || requestingSite?.hostAddress != "127.0.0.1") return null
        return passwords[requestingPort]?.let { PasswordAuthentication("rexpocket", it.toCharArray()) }
    }
}

/** What the user filled in for the built-in Tailscale node. */
data class TailscaleConfig(val authKey: String, val hostname: String)

/** What the node reports about itself: Tailscale's own state machine. */
data class TailscaleStatus(
    val backendState: String = "",
    val text: String = "",
    val authUrl: String = "",
    val networkName: String = "",
)

class TailscaleException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Tag shared by the tailnet diagnostics; `adb logcat -s RexPocketTS` shows the node's own log. */
const val LOG_TAG = "RexPocketTS"

/**
 * A Tailscale node running inside the app - the official tailscale.com tsnet library, through
 * the `tailnet` Go module - and a SOCKS5 proxy on loopback that dials through it. The Rex
 * connection is pointed at that proxy, so a tailnet name such as `host.tailnet-xxxx.ts.net` is
 * resolved and dialed by Tailscale instead of by the phone.
 *
 * Nothing here touches VpnService: the node runs in userspace, the phone keeps its own network,
 * and only the sockets this app opens for Rex go through the tunnel. That is why the Tailscale app
 * does not have to run, and why this composes with whatever VPN the phone already uses.
 */
class TailscaleBox(private val context: Context) {
    /**
     * Whether the node's own UDP sockets skip a VPN on the phone and use the network under it. On
     * by default: a proxy VPN turns every direct path into a DERP relay. Read for every socket.
     */
    @Volatile var bypassVpn: Boolean = true

    private val _status = MutableStateFlow(TailscaleStatus())
    /** Live node state, so the home screen can say whether it still needs a login. */
    val status: StateFlow<TailscaleStatus> = _status

    @Volatile private var node: Node? = null
    @Volatile private var running: TailscaleConfig? = null
    @Volatile private var port: Int = 0

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Reads the node's state off the Go callback, one read at a time, coalescing a burst. */
    private val reader = singleThreadPool("tailnet-state")
    private val networkResetter = singleThreadPool("tailnet-net")
    private val readPending = AtomicBoolean(false)
    private val resetLock = Any()
    private var resetRunning = false
    private var pendingResetReason = ""
    private var inFlightReset: CompletableDeferred<Unit>? = null
    private var lastResetNetwork: Network? = null

    private fun singleThreadPool(name: String): ThreadPoolExecutor =
        ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) {
            Thread(it, name).apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    /**
     * Starts the node for [config] and returns the SOCKS5 port, or reuses the running one when the
     * config has not changed. Blocking: call from an IO dispatcher.
     */
    @Synchronized
    fun start(config: TailscaleConfig): Int {
        running?.let {
            if (it == config && node != null) {
                Diagnostics.event(LOG_TAG, "reusing the node on port $port (hostname=${config.hostname.ifBlank { "default" }})")
                return port
            }
            Diagnostics.event(LOG_TAG, "restarting the node: config changed (hostname=${config.hostname.ifBlank { "default" }})")
        }
        Diagnostics.event(LOG_TAG, "starting the node (hostname=${config.hostname.ifBlank { "default" }})")
        stopLocked()
        dropSingBoxLeftovers()
        val started = try {
            Tailnet.start(
                stateDirectory().apply { mkdirs() }.absolutePath,
                sanitizeHostname(config.hostname).ifBlank { defaultHostname() },
                config.authKey,
                platform,
                BuildConfig.DEBUG,
            )
        } catch (e: Exception) {
            throw TailscaleException(tailscaleMessage(e), e)
        }
        node = started
        running = config
        val proxyPort = started.proxyPort()
        TailnetProxyAuth.register(proxyPort, started.proxyPassword())
        port = proxyPort
        _status.value = TailscaleStatus(backendState = "Starting")
        watchNetwork()
        readState()
        return port
    }

    /** Each peer's MagicDNS name, and its short host name, to its first tailnet address. */
    @Volatile private var peers: Map<String, String> = emptyMap()
        set(value) {
            field = value
            _peerNames.value = value.keys
        }

    private val _peerNames = MutableStateFlow<Set<String>>(emptySet())

    /** Waits until [host] is known by the node, for at most [timeoutMs]; true when it is. */
    suspend fun awaitPeer(host: String, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { _peerNames.first { peerFor(host, peers) != null } } != null

    /**
     * How this phone's node reaches [host], from a few disco pings: straight over UDP, through a
     * peer relay, or through a DERP server. A tailnet name is looked up among the peers the node
     * knows; a `100.x` address is pinged as it is. Blocking: call from an IO dispatcher.
     */
    fun probePath(host: String, pings: Int = PROBE_PINGS): TailnetPath {
        val current = node ?: return TailnetPath.Unreachable("the node is not running")
        val ip = peerFor(host, peers) ?: return TailnetPath.Unreachable("$host is not a peer of this tailnet")
        // The first ping often still goes through DERP while the direct path is being set up;
        // the last one says where the traffic settled.
        var last: TailnetPath = TailnetPath.Unreachable("no answer")
        repeat(pings) {
            last = runCatching { pathOf(current.ping(ip, PROBE_WAIT_MS)) }
                .getOrElse { TailnetPath.Unreachable(it.message ?: "ping failed") }
            if (last is TailnetPath.Direct) return last
        }
        return last
    }

    private fun pathOf(json: String): TailnetPath {
        val o = JSONObject(json)
        return TailnetPath.from(
            o.optDouble("latencyMs", 0.0),
            o.optString("endpoint"),
            o.optString("peerRelay"),
            o.optLong("derpRegionId").toInt(),
            o.optString("derpRegionCode"),
            o.optString("error"),
        )
    }

    /**
     * Tells the node its network changed under it: it takes fresh sockets and finds its paths
     * again, at once instead of when its own monitor polls - which on Android is every few
     * minutes, since apps get no netlink. This throws the direct paths away and the connection
     * falls back to DERP until they are found again, so it is only for a network that really
     * changed; [reason] says which one it was, for the report.
     */
    private fun performNetworkReset(reason: String) {
        val current = node ?: return
        Diagnostics.event(LOG_TAG, "resetting the node's paths: $reason")
        away.reset(networkFingerprint())
        runCatching { current.networkChanged() }.onFailure { Diagnostics.event(LOG_TAG, "network reset failed: ${it.message}") }
    }

    /**
     * Schedules a coalesced network reset on the dedicated single-thread executor so bursts of
     * connectivity callbacks do not queue redundant rebind/restun calls.
     */
    fun scheduleNetworkReset(reason: String, network: Network? = null) {
        val shouldExecute = synchronized(resetLock) {
            if (node == null) return
            if (network != null && network == lastResetNetwork) return
            if (network != null) lastResetNetwork = network
            pendingResetReason = reason
            if (resetRunning) {
                if (inFlightReset == null) inFlightReset = CompletableDeferred()
                false
            } else {
                resetRunning = true
                inFlightReset = CompletableDeferred()
                true
            }
        }
        away.resetIfAway(::networkFingerprint)
        if (!shouldExecute) return
        networkResetter.execute {
            try {
                while (true) {
                    val next = synchronized(resetLock) {
                        val r = pendingResetReason
                        if (r.isEmpty()) {
                            resetRunning = false
                            inFlightReset?.complete(Unit)
                            inFlightReset = null
                            null
                        } else {
                            pendingResetReason = ""
                            r
                        }
                    } ?: break
                    performNetworkReset(next)
                }
            } catch (t: Throwable) {
                synchronized(resetLock) {
                    resetRunning = false
                    inFlightReset?.complete(Unit)
                    inFlightReset = null
                }
                throw t
            }
        }
    }

    /** Records a default-network change before [awaitNetworkReset] so callbacks cannot race ahead. */
    fun notifyNetworkChanged(network: Network, reason: String) {
        scheduleNetworkReset(reason, network)
    }

    /** Schedules a coalesced reset and suspends up to [timeoutMs] until it completes. */
    suspend fun resetNetworkAndAwait(reason: String, timeoutMs: Long = 5_000L) {
        scheduleNetworkReset(reason)
        awaitNetworkReset(timeoutMs)
    }

    /** Suspends up to [timeoutMs] until any coalesced network reset completes. */
    suspend fun awaitNetworkReset(timeoutMs: Long = 5_000L) {
        val deferred = synchronized(resetLock) { inFlightReset } ?: return
        withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private val away = AwayCheck()

    /** The app left the screen: remember the network the node's paths were found on. */
    fun leave() {
        if (node == null) return
        val network = networkFingerprint()
        away.leave(network)
        Diagnostics.event(LOG_TAG, "app left the screen on ${networkLabel()}")
    }

    /**
     * The app is back. The node kept running, so its paths are good unless the network moved
     * while the app was away; only then are they found again.
     */
    fun returned() {
        if (node == null) return
        val network = networkFingerprint()
        when (away.returned(network)) {
            AwayCheck.Verdict.Unchanged -> Diagnostics.event(LOG_TAG, "app back on the same network: the node's paths stay")
            AwayCheck.Verdict.Changed -> scheduleNetworkReset("app back on a different network (${networkLabel()})")
            AwayCheck.Verdict.Offline -> Diagnostics.event(LOG_TAG, "app back with no network: waiting for one")
        }
    }

    /**
     * The default network as the report may show it: which network and what kind. Its addresses
     * stay out here (and `DiagnosticReport` also masks both IPv4 and IPv6 on export).
     */
    private fun networkLabel(): String {
        val manager = connectivity ?: return "no network"
        val network = manager.activeNetwork ?: return "no network"
        val caps = manager.getNetworkCapabilities(network)
        val kind = listOf(
            NetworkCapabilities.TRANSPORT_WIFI to "wifi",
            NetworkCapabilities.TRANSPORT_CELLULAR to "cellular",
            NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
            NetworkCapabilities.TRANSPORT_VPN to "vpn",
        ).filter { caps?.hasTransport(it.first) == true }.joinToString("+") { it.second }
        return "network $network ${kind.ifEmpty { "unknown" }}"
    }

    /** Identity and addresses of the default network, or null without one. Compared, never logged. */
    private fun networkFingerprint(): String? {
        val manager = connectivity ?: return null
        val network = manager.activeNetwork ?: return null
        val addresses = manager.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.toString() }.sorted()
        return "$network ${addresses.joinToString(",")}"
    }

    @Synchronized
    fun stop() {
        if (node != null) Diagnostics.event(LOG_TAG, "stopping the node on port $port")
        runCatching { stopLocked() }.onFailure { Diagnostics.event(LOG_TAG, "stop failed: ${it.message}") }
    }

    private fun stopLocked() {
        unwatchNetwork()
        val current = node
        node = null
        running = null
        synchronized(resetLock) {
            pendingResetReason = ""
            lastResetNetwork = null
            inFlightReset?.complete(Unit)
            inFlightReset = null
        }
        if (port != 0) TailnetProxyAuth.forget(port)
        port = 0
        peers = emptyMap()
        _status.value = TailscaleStatus()
        runCatching { current?.close() }
    }

    /** Reads the node's state into [status] and the peer map, once per burst of changes. */
    private fun readState() {
        if (!readPending.compareAndSet(false, true)) return
        reader.execute {
            readPending.set(false)
            val current = node ?: return@execute
            val json = runCatching { current.state() }.getOrElse {
                synchronized(this@TailscaleBox) {
                    if (node === current) {
                        _status.value = _status.value.copy(text = it.message.orEmpty())
                    }
                }
                return@execute
            }
            if (node !== current) return@execute
            val parsed = runCatching {
                val o = JSONObject(json)
                val found = HashMap<String, String>()
                val list = o.optJSONArray("peers") ?: JSONArray()
                for (i in 0 until list.length()) {
                    val peer = list.optJSONObject(i) ?: continue
                    val first = peer.optJSONArray("ips")?.optString(0)?.takeIf { it.isNotEmpty() } ?: continue
                    peer.optString("dnsName").lowercase().takeIf { it.isNotEmpty() }?.let { found[it] = first }
                    peer.optString("hostName").lowercase().takeIf { it.isNotEmpty() }?.let { found[it] = first }
                }
                Triple(
                    found,
                    list.length(),
                    TailscaleStatus(
                        backendState = o.optString("backendState"),
                        authUrl = o.optString("authUrl"),
                        networkName = o.optString("tailnet"),
                    ),
                )
            }.getOrElse {
                Diagnostics.event(LOG_TAG, "failed to parse node state: ${it.message}")
                return@execute
            }
            val (found, peerCount, next) = parsed
            synchronized(this@TailscaleBox) {
                if (node !== current) return@execute
                peers = found
                if (next.copy(authUrl = "") != _status.value.copy(authUrl = "")) {
                    Diagnostics.event(LOG_TAG, "node state ${next.backendState} peers=$peerCount".trim())
                }
                _status.value = next
            }
        }
    }

    // The node's own monitor polls; the app hears about a new network at once and passes it on.
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private fun watchNetwork() {
        val manager = connectivity ?: return
        if (networkCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null
            private var lastAddresses: Set<String>? = null

            override fun onAvailable(network: Network) {
                if (last != network) {
                    lastAddresses = null
                    last = network
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (network != last) return
                val addresses = linkProperties.linkAddresses.mapTo(HashSet()) { it.toString() }
                val previous = lastAddresses
                lastAddresses = addresses
                // Ignore the initial delivery right after registration and DNS/route-only updates.
                if (previous != null && previous != addresses) {
                    scheduleNetworkReset("link addresses changed")
                }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
    }

    private fun unwatchNetwork() {
        val cb = networkCallback ?: return
        networkCallback = null
        synchronized(resetLock) { lastResetNetwork = null }
        runCatching { connectivity?.unregisterNetworkCallback(cb) }
    }

    private fun stateDirectory(): File = File(context.filesDir, "tailscale")

    /**
     * The node used to run inside sing-box, which kept its cache and crash log in `files/libbox`,
     * and its configuration and command socket beside it. The login itself was always in
     * [stateDirectory], in the format tsnet reads, so it carries over; the rest is of no use now.
     */
    private fun dropSingBoxLeftovers() {
        val files = context.filesDir
        val removed = listOf(File(files, "libbox"), File(files, "configuration.json"), File(files, "command.sock"))
            // A socket is neither a file nor a directory to the tree walk, which then deletes
            // nothing and reports success: only a directory is walked.
            .filter { it.exists() && (if (it.isDirectory) it.deleteRecursively() else it.delete()) }
        if (removed.isNotEmpty()) Diagnostics.event(LOG_TAG, "removed the sing-box leftovers: ${removed.joinToString { it.name }}")
    }

    private fun tailscaleMessage(e: Exception): String {
        val text = e.message.orEmpty()
        return if (text.contains("auth", ignoreCase = true) || text.contains("login", true)) {
            "$text (check the Tailscale auth key)"
        } else {
            text.ifBlank { "Tailscale could not start" }
        }
    }

    private val platform = object : Platform {
        /**
         * The phone's interfaces, for the node's network monitor: Go cannot list them on Android,
         * where apps get no netlink. Every network the phone has, each with its addresses.
         */
        @Suppress("DEPRECATION") // allNetworks also lists networks a callback has not reported yet.
        override fun interfaces(): String {
            val manager = connectivity ?: return "[]"
            val out = JSONArray()
            for (network in manager.allNetworks) {
                val link = runCatching { manager.getLinkProperties(network) }.getOrNull() ?: continue
                val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: continue
                val name = link.interfaceName ?: continue
                val java = runCatching { java.net.NetworkInterface.getByName(name) }.getOrNull() ?: continue
                out.put(
                    JSONObject()
                        .put("name", name)
                        .put("index", java.index)
                        .put("mtu", runCatching { java.mtu }.getOrDefault(DEFAULT_MTU))
                        .put("up", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                        .put("loopback", runCatching { java.isLoopback }.getOrDefault(false))
                        .put("pointToPoint", runCatching { java.isPointToPoint }.getOrDefault(false))
                        .put("multicast", runCatching { java.supportsMulticast() }.getOrDefault(false))
                        .put(
                            "addrs",
                            JSONArray(
                                link.linkAddresses.mapNotNull { la ->
                                    la.address.hostAddress?.substringBefore('%')?.let { "$it/${la.prefixLength}" }
                                },
                            ),
                        ),
                )
            }
            return out.toString()
        }

        /**
         * A UDP socket the node is about to punch holes with, bound - with [bypassVpn] - to the
         * phone's network under any VPN. A hole punched through a proxy VPN opens on the proxy's
         * address, which the peer can never reach, so every packet falls back to DERP. Android lets
         * an app leave a VPN this way only when the VPN allows it ("bypassable"); otherwise this
         * throws and the socket keeps the default route. TCP - the control plane, DERP - is never
         * handed here: where tailscale.com is blocked, the VPN is what reaches it at all.
         */
        override fun bindUDP(fd: Int) {
            if (!bypassVpn) return
            val network = underlyingNetwork() ?: return
            // fromFd duplicates the descriptor, so closing the copy leaves the node's own socket.
            ParcelFileDescriptor.fromFd(fd).use { network.bindSocket(it.fileDescriptor) }
        }

        override fun log(line: String) {
            if (BuildConfig.DEBUG) Log.d(LOG_TAG, line)
        }

        override fun stateChanged() = readState()
    }

    /** The network under any VPN: internet-capable, preferring validated and Wi-Fi/Ethernet. */
    @Suppress("DEPRECATION") // allNetworks lists networks a callback has not reported yet.
    private fun underlyingNetwork(): Network? {
        val manager = connectivity ?: return null
        fun score(network: Network): Int {
            val caps = manager.getNetworkCapabilities(network) ?: return -1
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) return -1
            var s = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 100 else 0
            s += when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 30
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 20
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 10
                else -> 0
            }
            // Prefer the OS-selected active network over background transports (delta > 30 - 10).
            if (network == manager.activeNetwork) s += 50
            return s
        }
        val candidates = buildList {
            manager.activeNetwork?.let(::add)
            addAll(manager.allNetworks)
        }
        return candidates.distinct().mapNotNull { net -> score(net).takeIf { it >= 0 }?.let { net to it } }
            .maxByOrNull { it.second }?.first
    }

    companion object {
        private const val DEFAULT_MTU = 1500

        /** Pings in one probe: the direct path usually takes a second or two to be found. */
        private const val PROBE_PINGS = 5

        /** How long one ping may take; a DERP hop from behind a proxy can be well over a second. */
        private const val PROBE_WAIT_MS = 4_000
    }
}

/** Tailscale only accepts lowercase letters, digits and dashes in a node name. */
fun sanitizeHostname(raw: String): String = raw.lowercase()
    .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
    .joinToString("")
    .trim('-')
    .take(63)

/** Node name Tailscale registers when the settings leave the hostname empty. */
fun defaultHostname(): String = sanitizeHostname(
    listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString("-"),
).ifBlank { "rexpocket" }
