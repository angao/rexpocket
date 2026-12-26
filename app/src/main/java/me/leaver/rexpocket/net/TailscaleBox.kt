package me.leaver.rexpocket.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.withTimeoutOrNull
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.singleThreadExecutor
import me.leaver.rexpocket.core.AwayCheck
import me.leaver.rexpocket.core.TailnetPath
import me.leaver.rexpocket.core.forEachObject
import me.leaver.rexpocket.core.peerFor
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.go.tailnet.Node
import me.leaver.rexpocket.go.tailnet.Platform
import me.leaver.rexpocket.go.tailnet.Tailnet
import org.json.JSONArray
import org.json.JSONObject
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.util.concurrent.ConcurrentHashMap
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

/** What the node reports about itself: Tailscale's own state machine. */
data class TailscaleStatus(
    val backendState: String = "",
    val authUrl: String = "",
    val networkName: String = "",
    /** The node printed a login link that is not HTTPS; the app does not open it. */
    val loginLinkRejected: Boolean = false,
)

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
class TailscaleBox(context: Context) {
    private val context: Context = context.applicationContext
    private val _status = MutableStateFlow(TailscaleStatus())
    /** Live node state, so the home screen can say whether it still needs a login. */
    val status: StateFlow<TailscaleStatus> = _status

    private class RunningNode(
        val node: Node,
        val hostname: String,
        val controlUrl: String,
        val port: Int,
    )

    @Volatile private var running: RunningNode? = null

    private val connectivity = this.context.getSystemService(ConnectivityManager::class.java)

    private class NetworkState(
        @Volatile var caps: NetworkCapabilities? = null,
        @Volatile var link: LinkProperties? = null,
    )

    private class NetworkTracker(private val manager: ConnectivityManager) {
        val networks = ConcurrentHashMap<Network, NetworkState>()
        private val seedLock = Any()
        private var lostDuringSeed: HashSet<Network>? = HashSet()

        val request: NetworkRequest = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                val link = runCatching { manager.getLinkProperties(network) }.getOrNull()
                update(network, caps = caps, link = link)
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                update(network, caps = networkCapabilities)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                update(network, link = linkProperties)
            override fun onLost(network: Network) {
                synchronized(seedLock) {
                    lostDuringSeed?.add(network)
                    networks.remove(network)
                }
            }
        }

        private fun update(network: Network, caps: NetworkCapabilities? = null, link: LinkProperties? = null) {
            synchronized(seedLock) {
                val state = networks.computeIfAbsent(network) { NetworkState() }
                if (caps != null) state.caps = caps
                if (link != null) state.link = link
            }
        }

        /** Seeds existing matching networks after registration without reviving lost or stale entries. */
        fun seed() {
            @Suppress("DEPRECATION")
            val snapshot = runCatching { manager.allNetworks }.getOrNull().orEmpty()
            val active = manager.activeNetwork
            fun add(network: Network) {
                val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return
                if (!request.canBeSatisfiedBy(caps)) return
                val link = runCatching { manager.getLinkProperties(network) }.getOrNull()
                synchronized(seedLock) {
                    if (lostDuringSeed?.contains(network) == true) return
                    val state = networks.computeIfAbsent(network) { NetworkState() }
                    if (state.caps == null) state.caps = caps
                    if (state.link == null && link != null) state.link = link
                }
            }
            for (network in snapshot) add(network)
            if (active != null && active !in snapshot) add(active)
            synchronized(seedLock) { lostDuringSeed = null }
        }
    }

    @Volatile private var networkTracker: NetworkTracker? = null

    /** Reads the node's state off the Go callback, one read at a time, coalescing a burst. */
    private sealed interface ResetState {
        data object Idle : ResetState
        data class Draining(val done: CompletableDeferred<Unit>, val pendingReason: String?) : ResetState
    }

    private val reader = singleThreadExecutor("tailnet-state")
    private val networkResetter = singleThreadExecutor("tailnet-net")
    private val readPending = AtomicBoolean(false)
    private val resetLock = Any()
    private var resetState: ResetState = ResetState.Idle

    /**
     * Starts the node for [hostname] and [controlUrl] (empty selects Tailscale's default control
     * plane) and returns the SOCKS5 port, or reuses the running one when neither has changed.
     * Blocking: call from an IO dispatcher.
     */
    @Synchronized
    fun start(hostname: String, controlUrl: String = ""): Int {
        val current = running
        if (current != null && current.hostname == hostname && current.controlUrl == controlUrl) {
            Diagnostics.event(LOG_TAG, "reusing the node on port ${current.port} (hostname=${hostname.ifBlank { "default" }})")
            return current.port
        }
        if (current != null) {
            Diagnostics.event(LOG_TAG, "restarting the node: settings changed (hostname=${hostname.ifBlank { "default" }})")
        }
        Diagnostics.event(LOG_TAG, "starting the node (hostname=${hostname.ifBlank { "default" }})")
        stopLocked()
        watchAllNetworks()
        val stateDirectory = tailnetStateDirectory(context.filesDir, controlUrl)
        if (pruneTailnetStates(context.filesDir, keep = stateDirectory).isNotEmpty()) {
            Diagnostics.event(LOG_TAG, "could not delete the login state of a previous control server")
        }
        val started = try {
            Tailnet.start(
                stateDirectory.apply { mkdirs() }.absolutePath,
                sanitizeHostname(hostname).ifBlank { defaultHostname(context) },
                controlUrl,
                platform,
                BuildConfig.DEBUG,
            )
        } catch (e: Exception) {
            unwatchAllNetworks()
            throw IllegalStateException(e.message.orEmpty().ifBlank { "Tailscale could not start" }, e)
        }
        val proxyPort = started.proxyPort()
        TailnetProxyAuth.register(proxyPort, started.proxyPassword())
        running = RunningNode(started, hostname, controlUrl, proxyPort)
        _status.value = TailscaleStatus(backendState = "Starting")
        readState()
        return proxyPort
    }

    /** Each peer's MagicDNS name, and its short host name, to its first tailnet address. */
    private val peers = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Waits until [host] is known by the node, for at most [timeoutMs]; true when it is. */
    suspend fun awaitPeer(host: String, timeoutMs: Long): Boolean {
        val clean = host.trim().trim('[', ']').trimEnd('.').lowercase()
        // A subnet-routed corporate FQDN (e.g. dev.corp.internal) is never listed as a Tailscale
        // peer; once the initial netmap populates `peers`, dial immediately instead of timing out.
        val subnetFqdn = '.' in clean && !clean.endsWith(".ts.net")
        return withTimeoutOrNull(timeoutMs.milliseconds) {
            peers.first { peerFor(host, it) != null || (subnetFqdn && it.isNotEmpty()) }
        } != null
    }

    /**
     * How this phone's node reaches [host], from a few disco pings: straight over UDP, through a
     * peer relay, or through a DERP server. A tailnet name is looked up among the peers the node
     * knows; a `100.x` address is pinged as it is. Blocking: call from an IO dispatcher.
     */
    suspend fun probePath(host: String): TailnetPath {
        val current = running?.node ?: return TailnetPath.Unreachable("the node is not running")
        val ip = peerFor(host, peers.value) ?: return TailnetPath.Unreachable("$host is not a peer of this tailnet")
        // The first ping often still goes through DERP while the direct path is being set up;
        // the last one says where the traffic settled.
        var last: TailnetPath = TailnetPath.Unreachable("no answer")
        repeat(PROBE_PINGS) {
            currentCoroutineContext().ensureActive()
            if (running?.node !== current) return TailnetPath.Unreachable("the node is not running")
            last = runCatching { pathOf(current.ping(ip, PROBE_WAIT_MS)) }
                .getOrElse { TailnetPath.Unreachable(it.message ?: "ping failed") }
            if (last is TailnetPath.Direct) return last
        }
        return last
    }

    internal fun pairingPlatform(): Platform = platform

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
        val current = running?.node ?: return
        Diagnostics.event(LOG_TAG, "resetting the node's paths: $reason")
        runCatching { current.networkChanged() }.onFailure { Diagnostics.event(LOG_TAG, "network reset failed: ${it.message}") }
    }

    /**
     * Schedules a coalesced network reset on the dedicated single-thread executor so bursts of
     * connectivity callbacks do not queue redundant rebind/restun calls.
     */
    fun scheduleNetworkReset(reason: String) {
        val batch = synchronized(resetLock) {
            if (running == null) return
            when (val cur = resetState) {
                is ResetState.Draining -> {
                    resetState = cur.copy(pendingReason = reason)
                    null
                }
                ResetState.Idle -> CompletableDeferred<Unit>().also {
                    resetState = ResetState.Draining(done = it, pendingReason = reason)
                }
            }
        }
        away.resetIfAway(::networkFingerprint)
        if (batch == null) return
        networkResetter.execute { drainNetworkResets(batch) }
    }

    private fun drainNetworkResets(batch: CompletableDeferred<Unit>) {
        try {
            while (true) {
                val next = synchronized(resetLock) {
                    val cur = resetState as? ResetState.Draining
                    if (cur == null || cur.done !== batch) {
                        null
                    } else if (cur.pendingReason == null) {
                        resetState = ResetState.Idle
                        null
                    } else {
                        resetState = cur.copy(pendingReason = null)
                        cur.pendingReason
                    }
                } ?: return
                performNetworkReset(next)
            }
        } finally {
            synchronized(resetLock) {
                val cur = resetState as? ResetState.Draining
                if (cur != null && cur.done === batch) resetState = ResetState.Idle
            }
            batch.complete(Unit)
        }
    }

    /** Schedules a coalesced reset and suspends up to [NETWORK_RESET_TIMEOUT_MS] until it completes. */
    suspend fun resetNetworkAndAwait(reason: String) {
        scheduleNetworkReset(reason)
        awaitNetworkReset()
    }

    /** Suspends up to [NETWORK_RESET_TIMEOUT_MS] until any coalesced network reset completes. */
    suspend fun awaitNetworkReset() {
        val deferred = synchronized(resetLock) { (resetState as? ResetState.Draining)?.done } ?: return
        withTimeoutOrNull(NETWORK_RESET_TIMEOUT_MS.milliseconds) { deferred.await() }
    }

    private val away = AwayCheck()

    /** The app left the screen: remember the network the node's paths were found on. */
    fun leave() {
        if (running == null) return
        val network = networkFingerprint()
        away.leave(network)
        Diagnostics.event(LOG_TAG, "app left the screen on ${networkLabel()}")
    }

    /**
     * The app is back. The node kept running, so its paths are good unless the network moved
     * while the app was away; only then are they found again.
     */
    fun returned() {
        if (running == null) return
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
        running?.let { Diagnostics.event(LOG_TAG, "stopping the node on port ${it.port}") }
        runCatching { stopLocked() }.onFailure { Diagnostics.event(LOG_TAG, "stop failed: ${it.message}") }
    }

    private fun stopLocked() {
        unwatchAllNetworks()
        val current = running
        running = null
        synchronized(resetLock) {
            (resetState as? ResetState.Draining)?.done?.complete(Unit)
            resetState = ResetState.Idle
        }
        if (current != null && current.port != 0) TailnetProxyAuth.forget(current.port)
        peers.value = emptyMap()
        _status.value = TailscaleStatus()
        runCatching { current?.node?.close() }
    }

    /** Reads the node's state into [status] and the peer map, once per burst of changes. */
    private fun readState() {
        if (!readPending.compareAndSet(false, true)) return
        reader.execute {
            readPending.set(false)
            val current = running?.node ?: return@execute
            val json = runCatching { current.state() }.getOrElse {
                Diagnostics.event(LOG_TAG, "failed to read node state: ${it.message}")
                return@execute
            }
            if (running?.node !== current) return@execute
            val parsed = runCatching {
                val o = JSONObject(json)
                val found = HashMap<String, String>()
                val list = o.optJSONArray("peers")
                list.forEachObject { peer ->
                    val first = peer.optJSONArray("ips")?.optString(0)?.takeIf { it.isNotEmpty() } ?: return@forEachObject
                    peer.optString("dnsName").lowercase().takeIf { it.isNotEmpty() }?.let { found[it] = first }
                    peer.optString("hostName").lowercase().takeIf { it.isNotEmpty() }?.let { found[it] = first }
                }
                val link = o.optString("authUrl")
                val authUrl = if (isHttpsLink(link)) link else ""
                Triple(
                    found,
                    list?.length() ?: 0,
                    TailscaleStatus(
                        backendState = o.optString("backendState"),
                        authUrl = authUrl,
                        networkName = o.optString("tailnet"),
                        loginLinkRejected = link.isNotBlank() && authUrl.isEmpty(),
                    ),
                )
            }.getOrElse {
                Diagnostics.event(LOG_TAG, "failed to parse node state: ${it.message}")
                return@execute
            }
            val (found, peerCount, next) = parsed
            synchronized(this@TailscaleBox) {
                if (running?.node !== current) return@execute
                peers.value = found
                if (next.copy(authUrl = "") != _status.value.copy(authUrl = "")) {
                    Diagnostics.event(LOG_TAG, "node state ${next.backendState} peers=$peerCount".trim())
                    if (next.loginLinkRejected) Diagnostics.event(LOG_TAG, "the login link is not HTTPS: not opened")
                }
                _status.value = next
            }
        }
    }

    private fun watchAllNetworks() {
        val manager = connectivity ?: return
        if (networkTracker != null) return
        val tracker = NetworkTracker(manager)
        try {
            manager.registerNetworkCallback(tracker.request, tracker.callback)
        } catch (e: Exception) {
            Diagnostics.event(LOG_TAG, "network tracking callback failed: ${e.message}")
            return
        }
        tracker.seed()
        networkTracker = tracker
    }

    private fun unwatchAllNetworks() {
        val tracker = networkTracker ?: return
        networkTracker = null
        runCatching { connectivity?.unregisterNetworkCallback(tracker.callback) }
    }

    private val platform = object : Platform {
        /**
         * The phone's interfaces, for the node's network monitor: Go cannot list them on Android,
         * where apps get no netlink. Every network the phone has, each with its addresses.
         */
        override fun interfaces(): String {
            val manager = connectivity ?: return "[]"
            val defaultNet = underlyingNetwork()
            val out = JSONArray()
            forEachNetwork(manager, includeLinks = true) { network, caps, link ->
                if (link == null || caps == null) return@forEachNetwork
                val name = link.interfaceName ?: return@forEachNetwork
                val java = runCatching { java.net.NetworkInterface.getByName(name) }.getOrNull() ?: return@forEachNetwork
                out.put(
                    JSONObject()
                        .put("name", name)
                        .put("index", java.index)
                        .put("mtu", runCatching { java.mtu }.getOrDefault(DEFAULT_MTU))
                        .put("up", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                        .put("default", network == defaultNet)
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
         * A UDP socket the node is about to punch holes with, bound to the
         * phone's network under any VPN. A hole punched through a proxy VPN opens on the proxy's
         * address, which the peer can never reach, so every packet falls back to DERP. Android lets
         * an app leave a VPN this way only when the VPN allows it ("bypassable"); otherwise this
         * throws and the socket keeps the default route. TCP - the control plane, DERP - is never
         * handed here: where tailscale.com is blocked, the VPN is what reaches it at all.
         */
        override fun bindUDP(fd: Int) {
            val network = underlyingNetwork() ?: return
            // fromFd duplicates the descriptor, so closing the copy leaves the node's own socket.
            ParcelFileDescriptor.fromFd(fd).use { network.bindSocket(it.fileDescriptor) }
        }

        override fun log(line: String) {
            if (BuildConfig.DEBUG) Log.d(LOG_TAG, line)
        }

        override fun stateChanged() = readState()
    }

    private fun forEachNetwork(
        manager: ConnectivityManager,
        includeLinks: Boolean,
        block: (Network, NetworkCapabilities?, LinkProperties?) -> Unit,
    ) {
        fun queryAndEmit(network: Network) {
            val caps = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
            val link = if (includeLinks) runCatching { manager.getLinkProperties(network) }.getOrNull() else null
            block(network, caps, link)
        }
        val active = manager.activeNetwork
        val tracker = networkTracker
        if (tracker != null) {
            for ((network, state) in tracker.networks) {
                val caps = state.caps ?: runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                val link = if (includeLinks) {
                    state.link ?: runCatching { manager.getLinkProperties(network) }.getOrNull()
                } else {
                    null
                }
                block(network, caps, link)
            }
            if (active != null && !tracker.networks.containsKey(active)) queryAndEmit(active)
            return
        }
        @Suppress("DEPRECATION")
        val nets = runCatching { manager.allNetworks }.getOrNull().orEmpty()
        for (network in nets) queryAndEmit(network)
        if (active != null && active !in nets) queryAndEmit(active)
    }

    /** The network under any VPN: internet-capable, preferring validated and Wi-Fi/Ethernet. */
    private fun underlyingNetwork(): Network? {
        val manager = connectivity ?: return null
        val active = manager.activeNetwork
        var best: Network? = null
        var bestScore = -1
        forEachNetwork(manager, includeLinks = false) { network, caps, _ ->
            if (caps == null ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) return@forEachNetwork
            var s = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 100 else 0
            s += when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 30
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 20
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 10
                else -> 0
            }
            // Prefer the OS-selected active network over background transports (delta > 30 - 10).
            if (network == active) s += 50
            if (s > bestScore) {
                bestScore = s
                best = network
            }
        }
        return best
    }

    companion object {
        private const val DEFAULT_MTU = 1500
        private const val NETWORK_RESET_TIMEOUT_MS = 5_000L

        /** Pings in one probe: the direct path usually takes a second or two to be found. */
        private const val PROBE_PINGS = 5

        /** How long one ping may take; a DERP hop from behind a proxy can be well over a second. */
        private const val PROBE_WAIT_MS = 4_000
    }
}

private val NON_HOSTNAME_RUN = Regex("[^a-z0-9]+")

/** Tailscale only accepts lowercase letters, digits and dashes in a node name. */
fun sanitizeHostname(raw: String): String = raw.lowercase()
    .replace(NON_HOSTNAME_RUN, "-")
    .trim('-')
    .take(63)
    .trimEnd('-')

internal fun deviceModelLabel(manufacturer: String?, model: String?, separator: String = " "): String {
    val brand = manufacturer.orEmpty().trim()
    val device = model.orEmpty().trim()
    return when {
        device.isEmpty() -> brand
        brand.isEmpty() || device.startsWith(brand, ignoreCase = true) -> device
        else -> "$brand$separator$device"
    }
}

/** Node name Tailscale registers when the settings leave the hostname empty. */
fun defaultHostname(context: Context): String {
    val deviceName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()
    return resolveDefaultHostname(deviceName, Build.MANUFACTURER, Build.MODEL)
}

internal fun resolveDefaultHostname(
    deviceName: String?,
    manufacturer: String?,
    model: String?,
): String {
    val asciiDeviceName = deviceName?.trim()?.takeIf { name ->
        name.isNotEmpty() && name.none { it.code > 127 && it.isLetter() }
    }
    asciiDeviceName?.let(::sanitizeHostname)?.takeIf { it.isNotEmpty() }?.let { return it }
    return sanitizeHostname(deviceModelLabel(manufacturer, model, separator = "-")).ifBlank { "rexpocket" }
}
