package me.leaver.rexpocket.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.R
import me.leaver.rexpocket.alerts.Alert
import me.leaver.rexpocket.alerts.AlertTarget
import me.leaver.rexpocket.alerts.Alerts
import me.leaver.rexpocket.core.ClientInfo
import me.leaver.rexpocket.core.Endpoint
import me.leaver.rexpocket.core.FileUpload
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.NotReadyException
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.PromptReply
import me.leaver.rexpocket.core.RexClient
import me.leaver.rexpocket.core.SERVER_ACTIONS_API_REVISION
import me.leaver.rexpocket.core.SshCredentials
import me.leaver.rexpocket.core.SshSettings
import me.leaver.rexpocket.core.SshTunnel
import me.leaver.rexpocket.core.TailnetPath
import me.leaver.rexpocket.core.TailnetRoute
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.TerminalFeed
import me.leaver.rexpocket.core.Trouble
import me.leaver.rexpocket.core.UpdateChannel
import me.leaver.rexpocket.core.tailnetRoute
import me.leaver.rexpocket.core.toProblem
import me.leaver.rexpocket.data.DesignMode
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalThemePreset
import me.leaver.rexpocket.data.clampFontSizeSp
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.net.NetworkWatcher
import me.leaver.rexpocket.net.TailscaleBox
import me.leaver.rexpocket.net.TailscaleStatus
import me.leaver.rexpocket.update.InstallResult
import me.leaver.rexpocket.update.UpdateState
import me.leaver.rexpocket.update.Updater
import okhttp3.OkHttpClient

// One control connection per monitored host; terminal selection is independent of monitoring.

/** What the session list is waiting on: one of its rows, or a session still being created. */
sealed interface Opening {
    val hostId: String
    val sessionId: String? get() = null

    /** A create may already be at Rex; cancelling its caller cannot undo it. */
    val isCreate: Boolean get() = this !is Existing

    data class Existing(
        override val hostId: String,
        override val sessionId: String,
        val windowId: String? = null,
        val blockId: String? = null,
    ) : Opening

    data class NewTab(override val hostId: String, override val sessionId: String) : Opening
    data class New(override val hostId: String) : Opening

    // Host IDs are part of the target: identical session/tab IDs on two hosts are distinct opens.
    fun blocks(next: Opening): Boolean = isCreate || this == next
}

/** Top-level screen route: either the host/session list or the active terminal. */
sealed interface Route {
    data object Home : Route
    data object Term : Route
}

/** Captured from the rendered terminal, not reconstructed from a late callback. */
data class TerminalTarget(val hostId: String, val sessionId: String, val blockId: String)

data class TerminalUi(
    val route: Route = Route.Home,
    val hostId: String? = null,
    val epoch: Long = 0,
    val pocket: PocketState = PocketState(),
)

class RexViewModel(app: Application) : AndroidViewModel(app) {
    private val store = sharedHostStore(app)
    private val tailscaleBox = TailscaleBox(app)
    private val sharedHttp: OkHttpClient by lazy { RexClient.defaultHttp() }
    private val updater = Updater(app) { sharedHttp }
    private val _toasts = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val toasts: SharedFlow<Int> = _toasts.asSharedFlow()
    private var fontPersistJob: Job? = null

    private fun hostById(id: String): SavedHost? = hosts.value.firstOrNull { it.id == id }

    private fun <T> persistStore(
        @StringRes failureMessageRes: Int,
        logMessage: String,
        readSnapshot: () -> T,
        onResult: (ok: Boolean, snapshot: T) -> Unit,
        block: () -> Boolean,
    ) {
        teardown.launch(storeIo) {
            val ok = try {
                block().also {
                    if (!it) {
                        Log.e(CONN_TAG, logMessage)
                        Diagnostics.event(CONN_TAG, logMessage)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(CONN_TAG, logMessage, e)
                Diagnostics.event(CONN_TAG, "$logMessage: ${e.message}")
                false
            }
            val snapshot = readSnapshot()
            withContext(Dispatchers.Main.immediate) {
                if (!ok) {
                    _toasts.tryEmit(failureMessageRes)
                }
                onResult(ok, snapshot)
            }
        }
    }

    private fun finishHostsPersist(gen: Long, ok: Boolean, snapshot: List<SavedHost>) {
        if (consumeHostsPersist(gen, ok)) activeInstance?.applyReconciledStore(persistedHosts = snapshot)
    }

    private fun finishSshKeysPersist(gen: Long, ok: Boolean, snapshot: List<SavedSshKey>) {
        if (consumeSshKeysPersist(gen, ok)) activeInstance?.applyReconciledStore(persistedSshKeys = snapshot)
    }

    private fun consumeHostsPersist(gen: Long, ok: Boolean): Boolean {
        if (!ok) pendingHostsHadFailure = true
        if (pendingHostsGen != gen) return false
        pendingHosts = null
        val shouldReconcile = pendingHostsHadFailure
        pendingHostsHadFailure = false
        return shouldReconcile
    }

    private fun consumeSshKeysPersist(gen: Long, ok: Boolean): Boolean {
        if (!ok) pendingSshKeysHadFailure = true
        if (pendingSshKeysGen != gen) return false
        pendingSshKeys = null
        val shouldReconcile = pendingSshKeysHadFailure
        pendingSshKeysHadFailure = false
        return shouldReconcile
    }

    private fun applyReconciledStore(
        persistedHosts: List<SavedHost>? = null,
        persistedSshKeys: List<SavedSshKey>? = null,
    ) {
        val keysChanged = persistedSshKeys != null && sshKeys.value != persistedSshKeys
        if (persistedSshKeys != null) sshKeys.value = persistedSshKeys
        val hostsById = persistedHosts?.also { hosts.value = it }?.associateBy { it.id }
        var connectionsChanged = false
        for (id in connections.keys) {
            val current = connections[id]?.target ?: continue
            val saved = if (hostsById != null) hostsById[id] else current
            if (saved == null) {
                stopConnection(id)
                connectionsChanged = true
            } else {
                val keyAffected = keysChanged && saved.viaSsh && (saved.sshKeyId.isNotBlank() || saved.usesDefaultSshKey())
                if (current != saved || keyAffected) {
                    if (store.monitoringEnabled(id)) restartConnection(saved)
                    else stopConnection(id)
                    connectionsChanged = true
                }
            }
        }
        if (connectionsChanged) updateWatchNotification()
    }

    /** The newer build the app found, from the check through to the downloaded APK. */
    val update: StateFlow<UpdateState> = updater.state

    /** Which builds the updater offers: finished ones only, or the newest published as well. */
    val updateChannel: StateFlow<UpdateChannel> = updater.channel
    private var updateJob: Job? = null
    private var tailnetAwayJob: Job? = null
    val hosts = MutableStateFlow(pendingHosts ?: store.list())
    val tailscale = MutableStateFlow(store.tailscale())
    val tailscaleStatus: StateFlow<TailscaleStatus> = tailscaleBox.status

    private val connections = HostConnectionManager(viewModelScope, teardown)
    val hostStates: StateFlow<Map<String, PocketState>> = connections.states
    val tailnetPaths: StateFlow<Map<String, TailnetPath>> = connections.paths
    private val _selectedHostId = MutableStateFlow<String?>(null)
    private val selectedConnection: HostConnection? get() = connections[_selectedHostId.value]
    private val host: SavedHost? get() = selectedConnection?.target
    private val session: PocketSession? get() = selectedConnection?.session

    // Published on Main alongside _terminalUi so background stream collectors can read RTT without
    // touching the Main-confined HostConnectionManager map.
    @Volatile
    private var selectedSession: PocketSession? = null

    // Invalidated before changing the visible terminal, including callbacks from disposed views.
    private val _terminalEpoch = MutableStateFlow(0L)
    private val terminalCoordinator = TerminalCoordinator(
        viewModelScope, CoroutineScope(teardown.coroutineContext + Dispatchers.Main.immediate),
    )
    private val foregroundState = MutableStateFlow(true)
    private var openingJob: Job? = null
    private var displayedPane: Pair<String, String>? = null
    private var restored = false
    private var tornDown = false
    private var watchLabel: String? = null

    private fun usesBuiltInTailscale(target: SavedHost?): Boolean =
        target != null && tailnetRoute(
            target.viaTailscale,
            tailscale.value.mode,
            tailscale.value.enabled
        ) == TailnetRoute.BuiltIn

    fun probeTailnetPath(hostId: String) {
        val c = connections[hostId] ?: return
        if (!usesBuiltInTailscale(c.target)) return
        c.pathJob?.cancel()
        c.pathJob = viewModelScope.launch {
            val path = try {
                withContext(Dispatchers.IO) { tailscaleBox.probePath(c.target.host) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TailnetPath.Unreachable(e.message ?: "Path probe failed")
            }
            if (!connections.publishPath(c, path)) return@launch
            Diagnostics.event(CONN_TAG, "tailnet path to ${c.target.host}: $path")
        }
    }

    private fun publish(c: HostConnection, state: PocketState, sync: Boolean = true) {
        val id = c.target.id
        if (!connections.publish(c, state)) return
        if (_selectedHostId.value == id) {
            val pane = shownPane(state)
            // Treat a new concrete pane on the same host as a new interaction generation.
            // A temporarily missing view during reconnect is not a navigation event, and events
            // arriving while an explicit session switch (openingJob) is in flight must not
            // bump the epoch or abort the switch.
            if (route.value == Route.Term && openingJob == null && pane != null && displayedPane != pane) {
                _terminalEpoch.value += 1
                displayedPane = pane
                queueTerminalCleanup()
                clearUpload()
            }
            _pocket.value = state
            if (sync) syncTerminalUi()
        }
    }

    private fun updateWatchNotification() {
        if (!foregroundState.value || !Alerts.enabled.value) return
        val label = connections.values.joinToString(", ") { it.target.label }
        val localeTag = getApplication<Application>().resources.configuration.locales.toLanguageTags()
        val key = "$localeTag|$label"
        if (key == watchLabel) return
        try {
            if (label.isEmpty()) Alerts.unwatch(getApplication())
            else Alerts.watch(getApplication(), label)
            watchLabel = key
        } catch (e: Exception) {
            watchLabel = null
            Diagnostics.event(CONN_TAG, "watch service start failed: ${e.message}")
        }
    }

    private val route = MutableStateFlow<Route>(Route.Home)
    private val _pocket = MutableStateFlow(PocketState())
    private val _terminalUi = MutableStateFlow(TerminalUi())
    val terminalUi: StateFlow<TerminalUi> = _terminalUi

    private fun syncTerminalUi() {
        selectedSession = selectedConnection?.session
        _terminalUi.value = TerminalUi(route.value, _selectedHostId.value, _terminalEpoch.value, _pocket.value)
    }

    val fontSizeSp = MutableStateFlow(store.fontSizeSp())
    val quickCommands = MutableStateFlow(store.quickCommands())
    val sshKeys = MutableStateFlow(pendingSshKeys ?: store.sshKeys())
    private val fontController = TerminalFontController(app, store, viewModelScope)
    val terminalTypeface = fontController.terminalTypeface
    val terminalCjkTypeface = fontController.cjkFallbackTypeface
    internal val terminalFont = fontController.terminalFont

    internal fun clearTerminalFontError() = fontController.clearError()
    internal fun selectTerminalFont(id: String) = fontController.select(id)
    internal fun importTerminalFont(uri: Uri) = fontController.import(uri)
    internal fun removeTerminalFont(id: String) = fontController.remove(id)

    /** The file going to the shown pane right now, if any: the terminal shows it in a pill. */
    private val uploadController = UploadController(
        app = app,
        scope = viewModelScope,
        teardown = teardown,
        isCurrentTerminal = ::isCurrentTerminal,
        isCurrentTarget = ::isCurrentTarget,
        currentHostId = { _selectedHostId.value },
        currentSession = { session },
        currentDisplayedPane = { displayedPane },
    )
    val upload: StateFlow<UploadStatus?> = uploadController.upload

    /** Background alerts: on, the app stays connected while it is away and says when a program needs you. */
    val alerts: StateFlow<Boolean> = Alerts.enabled.also { it.value = store.alerts() }

    private inline fun <T> MutableStateFlow<T>.updatePref(next: T, persist: (T) -> Unit) {
        persist(next)
        value = next
    }

    val designMode = MutableStateFlow(store.designMode())
    fun setDesignMode(mode: DesignMode) = designMode.updatePref(mode, store::setDesignMode)

    val terminalThemePreset = MutableStateFlow(store.terminalThemePreset())
    fun setTerminalThemePreset(preset: TerminalThemePreset) =
        terminalThemePreset.updatePref(preset, store::setTerminalThemePreset)

    val terminalCursor = MutableStateFlow(store.terminalCursor())
    fun setTerminalCursor(settings: TerminalCursorSettings) =
        terminalCursor.updatePref(settings, store::setTerminalCursor)

    /** True when the key bar is kept on screen with a keyboard attached, which is not the default. */
    val keyBar = MutableStateFlow(store.keyBarAlways())
    val keyBarItems = MutableStateFlow(store.keyBarItems())
    val sidebarCollapsed = MutableStateFlow(store.sidebarCollapsed())
    val sidebarWidthDp = MutableStateFlow(store.sidebarWidthDp())
    private var tailnetJob: Job? = null
    private val tailnetMutex = Mutex()
    private var networkJob: Job? = null
    private var refreshJob: Job? = null
    private val _tailnetError = MutableStateFlow<String?>(null)
    val tailnetError: StateFlow<String?> = _tailnetError

    /** The session being opened or created from the list, shown as busy until it is on screen. */
    private val _opening = MutableStateFlow<Opening?>(null)
    val opening: StateFlow<Opening?> = _opening

    /** Wi-Fi to mobile data and back: pause retries offline and redial once the network returns. */
    private val network = NetworkWatcher(
        context = app,
        onLost = {
            viewModelScope.launch {
                networkJob?.cancel()
                connections.values.forEach { it.session?.setOnline(false) }
            }
        },
    ) { newNetwork ->
        // Schedule the embedded tailnet reset synchronously on the connectivity callback so
        // awaitNetworkReset() below cannot return before TailscaleBox schedules its reset.
        tailscaleBox.notifyNetworkChanged(newNetwork, "default network changed")
        viewModelScope.launch {
            networkJob?.cancel()
            networkJob = viewModelScope.launch {
                val snapshot = connections.values
                // Reconnect direct/external hosts right away; wait for the embedded tailnet's
                // coalesced rebind/restun before marking built-in tailnet hosts online and redialing.
                val (tailnetHosts, directHosts) = snapshot.partition { usesBuiltInTailscale(it.target) }
                directHosts.forEach { it.session?.setOnline(true) }
                for ((index, c) in directHosts.withIndex()) {
                    if (index > 0) delay(150)
                    if (connections.isCurrent(c)) c.session?.reconnectNow()
                }
                if (tailnetHosts.isNotEmpty()) {
                    tailscaleBox.awaitNetworkReset(5_000L)
                    for ((index, c) in tailnetHosts.withIndex()) {
                        if (index > 0) delay(150)
                        if (connections.isCurrent(c)) {
                            c.session?.setOnline(true)
                            c.session?.reconnectNow()
                        }
                    }
                }
            }
        }
    }.also { it.start() }

    init {
        activeInstance = this
        teardown.launch(storeIo) { store.ensureStateMigrated() }
        fontController.restore()
        // The watch notification's Stop turns alerts off from outside the app; the setting follows.
        viewModelScope.launch {
            Alerts.enabled.drop(1).collect { on ->
                if (tornDown) return@collect
                Diagnostics.event(CONN_TAG, "alerts ${if (on) "on" else "off"}")
                store.setAlerts(on)
                connections.values.forEach { it.session?.setWatching(on) }
                if (!on) {
                    watchLabel = null
                    Alerts.clearAll(app)
                    Alerts.unwatch(app)
                }
            }
        }
        // The report a bug report needs follows the connection: which phase it reached, and why it
        // stopped. Recorded here rather than at each call, so no path can forget to say so. Each
        // flow gets its own coroutine: collecting one never ends, so a second collect after it in
        // the same coroutine would never run.
        viewModelScope.launch {
            _pocket.map { it.phase to it.problem }.distinctUntilChanged().collect { (phase, problem) ->
                Diagnostics.event(CONN_TAG, "phase $phase" + (problem?.let { " · ${it.describe()}" } ?: ""))
                // How long an app switch costs the person: from the screen coming back to a live link.
                if (phase == Phase.Live && returnedAt != 0L) {
                    val took = SystemClock.elapsedRealtime() - returnedAt
                    lastReturn = "live ${took}ms after coming back"
                    Diagnostics.event(CONN_TAG, "live ${took}ms after returning")
                    returnedAt = 0L
                }
            }
        }
        // An action that failed while the connection was fine: the pane could not be renamed, a
        // file did not go - the sort of thing that is invisible in a report otherwise.
        viewModelScope.launch {
            _pocket.mapNotNull { it.notice }.distinctUntilChanged().collect { notice ->
                Diagnostics.event(CONN_TAG, "action failed: ${notice.problem.describe()}")
            }
        }
        viewModelScope.launch {
            upload.map { it?.let { file -> "${file.phase} ${file.sent}/${file.total}" } }
                .distinctUntilChanged()
                .collect { state -> Diagnostics.event(CONN_TAG, "upload ${state ?: "done"}") }
        }
    }

    fun setKeyBar(always: Boolean) = keyBar.updatePref(always, store::setKeyBarAlways)

    fun setKeyBarItems(items: List<KeyBarItem>) = keyBarItems.updatePref(items, store::setKeyBarItems)

    fun resetKeyBarItems() {
        store.resetKeyBarItems()
        keyBarItems.value = store.keyBarItems()
    }

    fun toggleSidebar() = sidebarCollapsed.updatePref(!sidebarCollapsed.value, store::setSidebarCollapsed)

    fun setSidebarWidthDp(widthDp: Float?) =
        sidebarWidthDp.updatePref(widthDp?.takeIf { it.isFinite() && it > 0f }, store::setSidebarWidthDp)

    /**
     * Turns background alerts on or off. Called from the settings screen, which is on screen: Android
     * only lets an app start its foreground service while the person can see it.
     */
    fun setAlerts(on: Boolean) {
        Alerts.enabled.value = on
        if (on) updateWatchNotification()
    }

    internal fun teardownForReplacement() {
        teardownConnections(clearAlerts = false)
    }

    override fun onCleared() {
        teardownConnections(clearAlerts = true)
    }

    private fun teardownConnections(clearAlerts: Boolean) {
        if (tornDown) return
        tornDown = true
        if (activeInstance === this) activeInstance = null
        network.stop()
        tailnetJob?.cancel()
        networkJob?.cancel()
        refreshJob?.cancel()
        updateJob?.cancel()
        tailnetAwayJob?.cancel()
        if (fontPersistJob?.isActive == true) {
            fontPersistJob?.cancel()
            store.setFontSizeSp(fontSizeSp.value)
        }
        if (clearAlerts) Alerts.unwatch(getApplication())
        // The pane goes back to the desktop's size; viewModelScope is already cancelled here (or
        // will be once onCleared() runs after a finishing replacement).
        connections.keys.forEach { stopConnection(it, clearAlerts = clearAlerts) }
        val closing = connections.pendingTeardowns()
        val prevConn = activityConnectionsTeardown
        val prevTailnet = activityTailnetTeardown
        val connJob = teardown.launch {
            prevConn?.join()
            closing.forEach { it.join() }
        }
        activityConnectionsTeardown = connJob
        activityTailnetTeardown = teardown.launch {
            prevTailnet?.join()
            connJob.join()
            tailnetMutex.withLock { tailscaleBox.stop() }
        }
    }

    /**
     * Joins the tailnet under [hostname] (blank means the device's own name). The node starts here,
     * not on the first connect, so the app can hand out the login link while the user is looking
     * at the Tailscale row; a node that is already logged in just comes back up.
     */
    fun joinTailnet(hostname: String) {
        Diagnostics.event(CONN_TAG, "joining the tailnet as ${hostname.trim().ifBlank { "default" }}")
        val previous = tailscale.value
        store.setTailscale(TailscaleSettings(mode = TailscaleMode.BuiltIn, enabled = true, hostname = hostname.trim()))
        val next = store.tailscale()
        val changed = next != previous
        tailscale.value = next
        startTailnet(next)
        if (changed || connections.values.any { it.state.problem?.trouble == Trouble.TailnetNotJoined }) {
            reconnectTailnetHosts()
        }
    }

    /**
     * Switches to the phone's own Tailscale app: stops the built-in node and dials tailnet hosts
     * over the system network instead. Reconnects the open host when it is on a tailnet.
     */
    fun useExternalTailscale() {
        Diagnostics.event(CONN_TAG, "switching to external Tailscale")
        disableTailnet(TailscaleMode.External, reconnect = tailscale.value.mode != TailscaleMode.External)
    }

    private fun disableTailnet(mode: TailscaleMode, reconnect: Boolean) {
        // The hostname is kept so rejoining later does not ask for it again.
        store.setTailscale(TailscaleSettings(mode = mode, enabled = false, hostname = tailscale.value.hostname))
        tailscale.value = store.tailscale()
        tailnetJob?.cancel()
        _tailnetError.value = null
        if (reconnect) reconnectTailnetHosts()
        stopTailnet(tailscale.value)
    }

    /** Brings the node up for [settings]; the login it already has makes this a plain restart. */
    private fun startTailnet(settings: TailscaleSettings) {
        tailnetJob?.cancel()
        _tailnetError.value = null
        tailnetJob = viewModelScope.launch {
            try {
                ensureTailnet(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (tailscale.value == settings) _tailnetError.value = e.message ?: "Tailscale could not start"
            }
        }
    }

    private suspend fun ensureTailnet(settings: TailscaleSettings): Int = tailnetMutex.withLock {
        activityTailnetTeardown?.join()
        if (tailscale.value != settings || settings.mode != TailscaleMode.BuiltIn || !settings.enabled) {
            throw CancellationException("Tailnet settings changed")
        }
        val port = withContext(Dispatchers.IO) {
            tailscaleBox.start(settings.hostname)
        }
        if (tailscale.value != settings) throw CancellationException("Tailnet settings changed")
        port
    }

    private fun stopTailnet(settings: TailscaleSettings) {
        tailnetJob?.cancel()
        val closing = connections.pendingTeardowns()
        tailnetJob = viewModelScope.launch {
            closing.forEach { it.join() }
            tailnetMutex.withLock {
                if (tailscale.value == settings) withContext(Dispatchers.IO) { tailscaleBox.stop() }
            }
        }
    }

    /** Leaves the tailnet: the node stops and its login stays in the app for the next join. */
    fun leaveTailnet() {
        Diagnostics.event(CONN_TAG, "leaving the tailnet")
        disableTailnet(TailscaleMode.BuiltIn, reconnect = true)
    }

    private fun reconnectTailnetHosts() {
        val targets = connections.values.map { it.target }.filter { it.viaTailscale }
        targets.forEach(::restartConnection)
        updateWatchNotification()
    }

    fun saveHost(host: SavedHost) {
        val current = hosts.value
        val previous = current.firstOrNull { it.id == host.id }
        val next = if (previous != null) current.map { if (it.id == host.id) host else it } else current + host
        val gen = ++pendingHostsGen
        pendingHosts = next
        hosts.value = next
        if (previous != host) {
            if (store.monitoringEnabled(host.id)) restartConnection(host)
            else stopConnection(host.id)
        }
        updateWatchNotification()
        persistStore(
            failureMessageRes = R.string.error_save_host_credentials,
            logMessage = "Could not save host credentials; check Android Keystore",
            readSnapshot = store::list,
            onResult = { ok, snapshot -> finishHostsPersist(gen, ok, snapshot) },
        ) { store.upsert(host) }
    }

    fun deleteHost(id: String) {
        if (store.lastHost() == id) store.setLastHost(null, terminalOpen = false)
        stopConnection(id)
        val next = hosts.value.filterNot { it.id == id }
        val gen = ++pendingHostsGen
        pendingHosts = next
        hosts.value = next
        updateWatchNotification()
        persistStore(
            failureMessageRes = R.string.error_update_saved_hosts,
            logMessage = "Could not update saved hosts",
            readSnapshot = store::list,
            onResult = { ok, snapshot -> finishHostsPersist(gen, ok, snapshot) },
        ) { store.delete(id) }
    }

    /** Confirm only the key of the host whose dialog was displayed. */
    fun trustSshHostKey(hostId: String, fingerprint: String) {
        val current = hostById(hostId) ?: return
        val pending = connections[hostId] ?: return
        val problem = pending.state.problem ?: return
        if (!current.viaSsh || pending.target != current || fingerprint.isBlank() ||
            problem.detail != fingerprint ||
            problem.trouble !in setOf(Trouble.SshHostKeyUnknown, Trouble.SshHostKeyChanged)
        ) return
        val updated = current.copy(sshHostKey = fingerprint)
        saveHost(updated)
        connect(updated)
    }

    /** A manual connect reenables monitoring; it does not select a terminal. */
    fun connect(target: SavedHost) {
        // A menu callback may hold an old host object after an edit or deletion.
        val saved = hostById(target.id) ?: return
        store.setMonitoringEnabled(saved.id, true)
        ensureConnected(saved)
        updateWatchNotification()
    }

    private fun ensureConnected(target: SavedHost): HostConnection {
        connections[target.id]?.let { return it }
        val cached = store.cachedSessions(target.id)
        val c = connections.add(target, cached)
        val previousSession = store.lastSession(target.id)
        val settings = store.tailscale()
        val endpoint = target.endpoint()
        val tailnet = tailnetRoute(target.viaTailscale, settings.mode, settings.enabled)
        if (tailnet == TailnetRoute.NeedsBuiltInJoin) {
            publish(
                c, PocketState(
                    phase = Phase.Failed, endpointLabel = endpoint.label(), sessions = cached,
                    problem = Problem(Trouble.TailnetNotJoined, null),
                )
            )
            return c
        }
        val useBuiltInTailscale = tailnet == TailnetRoute.BuiltIn
        Diagnostics.event(CONN_TAG, "connect ${endpoint.label()} tailnet=${settings.mode} ssh=${target.viaSsh}")
        publish(c, PocketState(phase = Phase.Connecting, endpointLabel = endpoint.label(), sessions = cached))
        c.connectJob = viewModelScope.launch {
            activityConnectionsTeardown?.join()
            if (!connections.awaitPriorTeardown(c)) return@launch
            // A host on the phone's own network (or routed through an external Tailscale app) is
            // dialed directly, and the built-in node stays as it is.
            // The built-in node has to be up before Rex is dialed, because the Rex connection
            // itself is what goes through it. Joining the tailnet takes a moment on the first connect.
            val socksPort = if (useBuiltInTailscale) {
                val port = try {
                    ensureTailnet(settings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    publish(
                        c, PocketState(
                            phase = Phase.Failed, endpointLabel = endpoint.label(), sessions = cached,
                            problem = Problem(Trouble.Tailnet, e.message),
                        )
                    )
                    c.ready.completeExceptionally(e)
                    return@launch
                }
                // The node reports Running only once its WireGuard session is up; dialing before
                // that just gets a SOCKS failure, which looks like a broken tunnel.
                val settled = withTimeoutOrNull(NODE_READY_MS) {
                    tailscaleBox.status.first {
                        it.backendState in setOf("Running", "NeedsLogin", "NeedsMachineAuth", "Stopped")
                    }
                }
                // Running comes before the first netmap, and a MagicDNS name dialed before the
                // netmap lists that peer fails in the node's DNS: that was the SOCKS error the first
                // open showed for a moment. Waiting for the peer costs nothing once it is known.
                if (settled?.backendState == "Running" && !tailscaleBox.awaitPeer(target.host, PEER_READY_MS)) {
                    Diagnostics.event(CONN_TAG, "${target.host} is not in the netmap yet; dialing anyway")
                }
                port
            } else {
                0
            }
            val trace = { line: String -> if (BuildConfig.DEBUG) Log.i(CONN_TAG, line) }
            // The SSH tunnel is per host and outlives a reconnect attempt: only the channels under it
            // come and go. Every Rex connection of this host goes through the same route.
            val ssh = if (target.viaSsh) {
                SshTunnel(
                    SshSettings(
                        host = target.host,
                        port = target.port,
                        user = target.sshUser,
                        credentials = resolveSshCredentials(target, sshKeys.value),
                        hostKey = target.sshHostKey.takeIf { it.isNotEmpty() },
                        socksPort = socksPort,
                    ),
                    trace,
                    baseHttp = sharedHttp,
                ).also { c.sshTunnel = it }
            } else {
                null
            }
            val directHttp = if (ssh == null) RexClient.defaultHttp(socksPort, base = sharedHttp) else null
            val httpFactory: () -> OkHttpClient = { ssh?.http() ?: directHttp!! }
            // What `rex client ls` shows for this phone: the build's own version, never a constant.
            val clientInfo = ClientInfo(version = BuildConfig.VERSION_NAME)
            fun makeClient(apiRevision: Int = SERVER_ACTIONS_API_REVISION): RexClient =
                if (ssh != null) RexClient.forSsh(ssh, apiRevision = apiRevision, client = clientInfo)
                else RexClient(httpFactory(), apiRevision = apiRevision, client = clientInfo)
            val s = PocketSession(
                endpoint,
                httpFactory = httpFactory,
                // The SSH client also carries the transport's own reason for a failure OkHttp hides.
                clientFactory = { makeClient() },
                // Uploads reserve a file on their own revision-11 connection, over the same route.
                uploadClientFactory = { makeClient(FileUpload.API_REVISION) },
                cachedSessions = cached,
                trace = trace,
                dialLimiter = connections.dialLimiter,
                onTransportReset = { ssh?.resetSession() },
            )
            c.session = s
            if (_selectedHostId.value == target.id) selectedSession = s
            c.ready.complete(s)
            s.setActive(foregroundState.value)
            s.setWatching(Alerts.enabled.value)
            c.sessionJob = s.start(viewModelScope, previousSession)
            c.watch = viewModelScope.launch { follow(c, s) }
        }
        return c
    }

    private suspend fun follow(c: HostConnection, s: PocketSession) = coroutineScope {
        val hostId = c.target.id
        launch {
            s.state.collect {
                publish(c, it)
                if (selectedConnection === c && route.value == Route.Term && openingJob == null && shouldLeaveTerminal(
                        it
                    )
                ) {
                    showHome()
                }
            }
        }
        launch {
            s.state.filter { it.phase == Phase.Live }.map { it.sessions }.distinctUntilChanged()
                .collect { store.setCachedSessions(hostId, it) }
        }
        launch {
            combine(s.state, route, _selectedHostId) { st, r, selected ->
                if (r == Route.Term && selected == hostId) shownPane(st) else null
            }.distinctUntilChanged().filterNotNull().collect { (sid, block) ->
                store.setLastSession(hostId, sid)
                store.setLastPane(hostId, sid, block, s.state.value.sessions.map { it.id })
            }
        }
        launch {
            s.state.first { it.phase == Phase.Live }
            delay(PATH_SETTLE_MS)
            probeTailnetPath(hostId)
        }
        if (BuildConfig.DEBUG) launch { logConnection(s) }
        launch { raiseAlerts(c, s) }
    }

    /**
     * Turns the panes' status into alerts. Every change is noted, so a request already on screen is
     * not news later; only one that arrives while the app is away is raised. An alert goes once its
     * pane stops waiting, or once the person opens that pane.
     */
    private suspend fun raiseAlerts(c: HostConnection, s: PocketSession) {
        val app = getApplication<Application>()
        val hostId = c.target.id
        combine(s.state, _selectedHostId, route, foregroundState) { st, selectedId, currentRoute, visible ->
            AlertCheck(st, selectedId == hostId && currentRoute == Route.Term && visible, visible)
        }.distinctUntilChangedBy { (st, showingThisHost, visible) ->
            AlertKey(
                live = st.phase == Phase.Live,
                sessionIds = st.sessions.map { it.id },
                viewKeys = st.views.keys,
                viewBlocks = st.views.values.flatMap { it.allBlocks() }.map { it.id },
                statusKnown = st.statusKnown,
                blockStatus = st.blockStatus,
                shownPane = if (showingThisHost) shownPane(st) else null,
                visible = visible,
            )
        }.collect { (st, showingThisHost, visible) ->
            if (!connections.isCurrent(c)) return@collect
            if (st.phase != Phase.Live) {
                // The last notification is not a current status while this host is offline.
                Alerts.clearHost(app, hostId)
                return@collect
            }
            val known = st.views.values.flatMap { it.allBlocks() }.map { it.id }.toSet()
            val completeViews = st.sessions.all { it.id in st.views }
            val absent = st.statusKnown + if (completeViews) c.attention.pendingBlocks() - known else emptySet()
            val changes = c.attention.observe(st.blockStatus.filterKeys { it in known }, absent)
            changes.settled.forEach { Alerts.settle(app, hostId, it) }
            if (showingThisHost) {
                shownPane(st)?.let { (_, block) -> Alerts.settle(app, hostId, block) }
            }
            // Preserve upstream policy: system notifications are background-only.
            if (visible || !Alerts.enabled.value) return@collect
            for (block in changes.raised) alertFor(app, st, c.target, block)?.let { Alerts.raise(app, it) }
        }
    }

    private fun alertFor(app: Application, st: PocketState, target: SavedHost, block: String): Alert? {
        val record = st.blockStatus[block] ?: return null
        val view = st.views.values.firstOrNull { v -> v.allBlocks().any { it.id == block } } ?: return null
        val info = view.allBlocks().first { it.id == block }
        val name = paneTitle(info, record.app?.takeIf { it.isNotBlank() } ?: st.programs[block])
        val state =
            statusWordRes(record)?.let { app.getString(it) } ?: app.getString(R.string.alerts_failed)
        val text = record.msg?.takeIf { it.isNotBlank() }?.let { "$state: $it" } ?: state
        return Alert(AlertTarget(target.id, view.sessionId, block), "$name · ${view.label}", text, target.label)
    }

    fun openAlert(target: AlertTarget) {
        val saved = hostById(target.hostId) ?: return
        if (!store.monitoringEnabled(saved.id)) return
        enterSession(saved, Opening.Existing(saved.id, target.sessionId, blockId = target.blockId)) {
            openSession(target.sessionId, target.blockId)
            if (shownPane(state.value) != (target.sessionId to target.blockId)) {
                throw NotReadyException("The alert's pane no longer exists")
            }
        }
    }

    private fun shownPane(st: PocketState): Pair<String, String>? {
        val sid = st.activeSessionId ?: return null
        val block = st.view?.takeIf { it.sessionId == sid }?.focusedBlock()?.id ?: return null
        return sid to block
    }

    /** Connection diagnostics for `adb logcat -s RexPocketConn`: each phase change, and how long the first live state took. */
    private suspend fun logConnection(s: PocketSession) {
        val startedAt = SystemClock.elapsedRealtime()
        var timedLive = false
        s.state.map { it.phase to it.problem }.distinctUntilChanged().collect { (phase, problem) ->
            Log.i(CONN_TAG, "phase=$phase problem=${problem ?: "-"}")
            if (!timedLive && phase == Phase.Live) {
                timedLive = true
                Log.i(CONN_TAG, "first live after ${SystemClock.elapsedRealtime() - startedAt}ms")
            }
        }
    }

    /** Cancel actions before releasing a pane; a late Take over must not reclaim it. */
    private fun queueTerminalCleanup(opening: Job? = null): Deferred<Unit> {
        val old = session
        return terminalCoordinator.retire(opening) {
            if (old != null) withContext(NonCancellable) { old.deactivateTerminal() }
        }
    }

    private fun invalidateTerminal(keepRoute: Boolean = false, sync: Boolean = true): Deferred<Unit> {
        val opening = openingJob
        openingJob = null
        _opening.value = null
        _terminalEpoch.value += 1
        displayedPane = null
        if (!keepRoute) route.value = Route.Home
        val cleanup = queueTerminalCleanup(opening)
        clearUpload()
        if (sync) syncTerminalUi()
        return cleanup
    }

    private fun isCurrentTerminal(epoch: Long): Boolean =
        epoch == _terminalEpoch.value && route.value == Route.Term

    private fun isCurrentTarget(epoch: Long, target: TerminalTarget?): Boolean {
        if (!isCurrentTerminal(epoch) || openingJob != null || target == null || _selectedHostId.value != target.hostId) return false
        val pane = session?.state?.value?.let(::shownPane) ?: return false
        return pane.first == target.sessionId && pane.second == target.blockId
    }

    fun openSession(epoch: Long, id: String) {
        if (isCurrentTerminal(epoch)) host?.let { openSessionOn(it, id) }
    }

    fun openSessionOn(target: SavedHost, id: String) =
        enterSession(target, Opening.Existing(target.id, id)) { openSession(id, store.lastPane(target.id, id)) }

    fun createSessionOn(target: SavedHost) =
        enterSession(target, Opening.New(target.id)) { createShell(null) }

    fun openTabOn(target: SavedHost, sessionId: String, windowId: String) {
        val c = connections[target.id]
        val liveState = c?.session?.state?.value
        val view = liveState?.view
        if (c != null &&
            c === selectedConnection &&
            route.value == Route.Term &&
            openingJob == null &&
            liveState != null &&
            liveState.phase == Phase.Live &&
            liveState.activeSessionId == sessionId &&
            view != null &&
            view.sessionId == sessionId &&
            view.windows.any { it.id == windowId }
        ) {
            if (view.activeWindowId == windowId) return
            val currentTarget = view.focusedBlock()?.let { TerminalTarget(target.id, sessionId, it.id) }
            if (currentTarget != null) {
                act(_terminalEpoch.value, currentTarget) { focusWindow(windowId) }
                return
            }
        }
        enterSession(target, Opening.Existing(target.id, sessionId, windowId)) {
            openSession(sessionId, store.lastPane(target.id, sessionId), windowId)
        }
    }

    fun newTabOn(target: SavedHost, sessionId: String) =
        enterSession(target, Opening.NewTab(target.id, sessionId)) {
            openSession(sessionId, store.lastPane(target.id, sessionId))
            newWindow()
        }

    fun cachedSessions(hostId: String): List<ListedSession> = store.cachedSessions(hostId)

    private fun enterSession(
        target: SavedHost,
        what: Opening,
        resume: Boolean = false,
        open: suspend PocketSession.() -> Unit,
    ) {
        if (_opening.value?.blocks(what) == true) return
        connect(target)
        val c = connections[target.id] ?: return
        if (c.state.phase == Phase.Failed) {
            // A tap on an unreachable host still supersedes a pending restore or open.
            // Browsing keeps an already-visible wide-screen terminal intact.
            if (!resume) browseHome()
            return
        }
        // Switching sessions while already on a live terminal keeps the terminal route active
        // instead of briefly flashing HomeScreen between sessions. While openingJob is active,
        // isCurrentTarget() stays false so the outgoing pane is never re-subscribed mid-switch.
        val keepTerminal = !resume && route.value == Route.Term && c.state.phase == Phase.Live
        val cleanup = invalidateTerminal(keepRoute = keepTerminal, sync = false)
        _selectedHostId.value = target.id
        _pocket.value = c.state
        // A new tap is remembered only after it opens. An automatic restore keeps the prior
        // intent if the process dies while connecting; browsing or a failed open clears it.
        store.setLastHost(target.id, terminalOpen = resume)
        var activeEpoch = _terminalEpoch.value
        var opened = false
        // Restore is tracked by openingJob, while Home remains browsable. Keeping its row
        // marker empty lets a user's drag cancel restore, as it does in the single-host UI.
        _opening.value = if (resume) null else what
        openingJob = viewModelScope.launch {
            try {
                val s = withTimeout(30_000) {
                    val ready = c.ready.await()
                    val state = ready.state.first { it.phase == Phase.Live || it.phase == Phase.Failed }
                    if (state.phase != Phase.Live) return@withTimeout null
                    ready
                } ?: return@launch
                // The preceding terminal collector and actions have to finish before another can take a pane.
                cleanup.await()
                if (selectedConnection !== c || activeEpoch != _terminalEpoch.value) return@launch
                // A cleanup may have had to reconnect this same host to abandon an uncertain claim.
                withTimeout(30_000) { s.state.first { it.phase == Phase.Live } }
                if (selectedConnection !== c || activeEpoch != _terminalEpoch.value) return@launch
                s.open()
                if (selectedConnection === c && activeEpoch == _terminalEpoch.value) {
                    openingJob = null
                    _opening.value = null
                    displayedPane = shownPane(s.state.value)
                    if (shouldLeaveTerminal(s.state.value)) {
                        showHome()
                    } else {
                        opened = true
                        if (keepTerminal) {
                            _terminalEpoch.value += 1
                            activeEpoch = _terminalEpoch.value
                        }
                        publish(c, s.state.value, sync = false)
                        showTerminal()
                    }
                }
            } catch (e: TimeoutCancellationException) {
                c.session?.note(Problem(Trouble.TimedOut, null))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                c.session?.note(e.toProblem())
            } finally {
                if (activeEpoch == _terminalEpoch.value) {
                    _opening.value = null
                    openingJob = null
                    if (!opened && keepTerminal && selectedConnection === c) {
                        showHome()
                    } else if (isActive && route.value == Route.Home) {
                        store.setLastHost(target.id, terminalOpen = false)
                    }
                }
            }
        }
        syncTerminalUi()
    }

    /** Automatically monitor every saved host except those explicitly disconnected by the user. */
    fun restore() {
        if (restored) return
        restored = true
        if (tailscale.value.mode == TailscaleMode.BuiltIn && tailscale.value.enabled) startTailnet(tailscale.value)
        val last = store.lastHost()?.let(::hostById)
        hosts.value.filter { store.monitoringEnabled(it.id) }.forEach { ensureConnected(it) }
        updateWatchNotification()
        // An alert or a user tap may already have selected a terminal before this startup effect.
        if (_selectedHostId.value != null || !store.terminalWasOpen() ||
            last == null || !store.monitoringEnabled(last.id)
        ) return
        resumeTerminal(last)
    }

    /** The restore is an ordinary cancellable open, registered before its host is ready. */
    private fun resumeTerminal(target: SavedHost) {
        val sid = store.lastSession(target.id) ?: return
        enterSession(target, Opening.Existing(target.id, sid), resume = true) {
            if (state.value.sessions.none { it.id == sid }) throw CancellationException("Remembered session is gone")
            openSession(sid, store.lastPane(target.id, sid))
        }
    }

    /** A transport replacement keeps the user's navigation intent, without replaying creates. */
    private fun restartConnection(target: SavedHost) {
        val resume = _selectedHostId.value == target.id && route.value == Route.Term && store.terminalWasOpen()
        stopConnection(target.id)
        ensureConnected(target)
        if (resume) resumeTerminal(target)
    }

    /**
     * Checks whether a newer release is available without downloading it. Starting the app only
     * asks when the last check is old; the settings row asks every time it is tapped.
     */
    fun checkForUpdates(force: Boolean = false) {
        if (force) updateJob?.cancel()
        else if (updateJob?.isActive == true) return
        updateJob = viewModelScope.launch { updater.check(force) }
    }

    /** Downloads the release the check offered; nothing is fetched before this is called. */
    fun downloadUpdate() {
        updateJob?.cancel()
        updateJob = viewModelScope.launch { updater.download() }
    }

    /**
     * Takes the other update channel from now on. Whatever the last check offered belongs to the
     * channel being left, so a download of it is stopped and the next check runs at once.
     */
    fun setUpdateChannel(channel: UpdateChannel) {
        updateJob?.cancel()
        updater.setChannel(channel)
        updateJob = viewModelScope.launch { updater.check(force = true) }
    }

    /** Opens the system installer on the downloaded APK; see [Updater.install]. */
    fun installUpdate(): InstallResult = updater.install()

    /**
     * The shown pane's bytes for as long as the screen collects them; see [PocketSession.watchPane].
     * Only the visible terminal collects a data stream; all other hosts keep their control links.
     */
    fun watchPane(epoch: Long, target: TerminalTarget?, blockId: String): Flow<TerminalFeed> {
        val c = selectedConnection ?: return emptyFlow()
        val s = c.session ?: return emptyFlow()
        if (!isCurrentTerminal(epoch) || target == null || target.hostId != c.target.id ||
            target.blockId != blockId
        ) return emptyFlow()
        val pane = target.sessionId to target.blockId
        return channelFlow {
            combine(foregroundState, s.state) { visible, st ->
                visible && st.phase == Phase.Live && shownPane(st) == pane
            }.distinctUntilChanged().collectLatest { ready ->
                if (!ready || !isCurrentTarget(epoch, target) || selectedConnection !== c) return@collectLatest
                val job = terminalCoordinator.startStream(
                    release = { s.deactivateTerminal(clearBuffered = !foregroundState.value || !isCurrentTerminal(epoch)) },
                ) stream@{
                    if (!isCurrentTarget(epoch, target) || selectedConnection !== c || !foregroundState.value ||
                        s.state.value.phase != Phase.Live
                    ) return@stream
                    s.watchPane(blockId).collect { send(it) }
                }
                try {
                    job.await()
                } catch (e: CancellationException) {
                    // A navigation retirement can cancel the producer without cancelling this
                    // collector. A real collector cancellation must still propagate.
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    channel.close(e)
                } finally {
                    val cleanup = terminalCoordinator.finishStream(job)
                    withContext(NonCancellable) {
                        job.cancelAndJoin()
                        cleanup?.await()
                    }
                }
            }
        }.flowOn(Dispatchers.Main.immediate)
    }

    fun smoothedRttMs(hostId: String?): Long =
        if (hostId != null && hostId == _selectedHostId.value) selectedSession?.smoothedRttMs ?: 0L else 0L

    fun retryNow(hostId: String) {
        val c = connections[hostId] ?: return
        if (c.sessionJob?.isActive == true) c.session?.retryNow()
        else {
            val target = hostById(hostId) ?: return
            restartConnection(target)
        }
    }

    fun dismissNotice(epoch: Long, id: Long) {
        if (isCurrentTerminal(epoch)) session?.dismissNotice(id)
    }

    fun dismissHostNotice(hostId: String, id: Long) {
        connections[hostId]?.session?.dismissNotice(id)
    }

    /**
     * Polling a screen nobody sees only drains the battery. Coming back, the session checks its
     * connection, because Android may have cut it while the app was away. The node's own paths are
     * redone only if the network changed in the meantime: they are not what Android cuts, and
     * redoing them on every return made each app switch wait for them to be found again.
     */
    private fun enqueueTailnetAway(action: () -> Unit) {
        val prev = tailnetAwayJob
        tailnetAwayJob = viewModelScope.launch(Dispatchers.IO) {
            prev?.join()
            action()
        }
    }

    fun setForeground(visible: Boolean) {
        val wasForeground = foregroundState.value
        val returning = visible && !wasForeground
        val leaving = !visible && wasForeground
        val builtInTailnet = connections.values.any { usesBuiltInTailscale(it.target) }
        if (leaving && builtInTailnet) enqueueTailnetAway(tailscaleBox::leave)
        if (returning) {
            returnedAt = SystemClock.elapsedRealtime()
            val pathKind = when {
                builtInTailnet -> "tailnet"
                host?.viaTailscale == true -> "tailnet(external)"
                else -> "direct"
            }
            Diagnostics.event(CONN_TAG, "returned: phase ${_pocket.value.phase}, $pathKind")
            if (builtInTailnet) enqueueTailnetAway(tailscaleBox::returned)
        }
        if (leaving) {
            foregroundState.value = false
            val opening = openingJob
            openingJob = null
            _opening.value = null
            queueTerminalCleanup(opening)
        }
        if (visible) foregroundState.value = true
        connections.values.forEach { it.session?.setActive(visible) }
        if (visible) updateWatchNotification()
    }

    /** When the app last came back to the screen, until the connection is live again. */
    private var returnedAt = 0L

    /** How the last return to the screen went, for the report's header. */
    private var lastReturn = ""

    /**
     * Builds the report the diagnostics sheet hands out and passes it to [use] on the main thread,
     * or null when it could not be made. What the app knows now is read here, on the caller's
     * thread; the log file and the masking, which can be megabytes, are not.
     */
    fun buildDiagnosticReport(limit: Int, use: (String?) -> Unit) {
        val inputs = diagnosticInputs()
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    Diagnostics.report(getApplication(), inputs.facts, inputs.secrets, limit)
                } catch (e: Exception) {
                    Diagnostics.event(CONN_TAG, "report failed: ${e.message}")
                    null
                }
            }
            use(text)
        }
    }

    private fun diagnosticInputs(): DiagnosticInputs = buildDiagnosticInputs(
        state = _pocket.value,
        open = host,
        route = route.value,
        hosts = hosts.value,
        hostStates = hostStates.value,
        tailscale = tailscale.value,
        tailnetError = tailnetError.value,
        tailscaleStatus = tailscaleStatus.value,
        tailnetPaths = tailnetPaths.value,
        alerts = alerts.value,
        foreground = foregroundState.value,
        lastReturn = lastReturn,
        fontSizeSp = fontSizeSp.value,
        upload = upload.value,
    )

    fun disconnect(hostId: String) {
        Diagnostics.event(CONN_TAG, "disconnect $hostId")
        store.setMonitoringEnabled(hostId, false)
        if (store.lastHost() == hostId) store.setLastHost(null, terminalOpen = false)
        stopConnection(hostId)
        updateWatchNotification()
    }

    /** Back to the list keeps every control connection, not the terminal stream or ownership. */
    private fun showHome() {
        store.setLastHost(_selectedHostId.value, terminalOpen = false)
        invalidateTerminal()
    }

    fun showHome(epoch: Long) {
        if (isCurrentTerminal(epoch)) showHome()
    }

    /** Browsing the home pane on a wide screen leaves the adjacent terminal open. */
    fun browseHome() {
        if (shouldCancelOnBrowse(route.value, _opening.value, openingJob?.isActive == true, store.terminalWasOpen())) {
            showHome()
        }
    }

    private fun showTerminal() {
        store.setLastHost(_selectedHostId.value, terminalOpen = true)
        route.value = Route.Term
        syncTerminalUi()
    }

    /** Manually reconnects or refreshes all monitored hosts (e.g. pull-to-refresh on Home). */
    fun refreshAllHosts() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val targets = hosts.value.filter { store.monitoringEnabled(it.id) }
            val (tailnetTargets, directTargets) = targets.partition(::usesBuiltInTailscale)
            fun reconnectTarget(target: SavedHost) {
                val existing = connections[target.id]
                if (existing == null) {
                    ensureConnected(target)
                } else {
                    val s = existing.session
                    if (s == null || existing.state.phase == Phase.Failed) {
                        restartConnection(target)
                    } else {
                        s.setOnline(true)
                        s.reconnectNow()
                    }
                }
            }
            directTargets.forEach(::reconnectTarget)
            if (tailnetTargets.isNotEmpty()) {
                val tailnetIds = tailnetTargets.map { it.id }
                tailscaleBox.resetNetworkAndAwait("manual refresh")
                for (id in tailnetIds) {
                    val current = hostById(id) ?: continue
                    if (store.monitoringEnabled(id) && usesBuiltInTailscale(current)) {
                        reconnectTarget(current)
                    }
                }
            }
        }
    }

    private fun runOnHost(hostId: String, block: suspend PocketSession.() -> Unit) {
        val s = connections[hostId]?.session ?: return
        viewModelScope.launch {
            try {
                s.block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.note(e.toProblem())
            }
        }
    }

    /** Renames a session on [hostId] without switching the active terminal to it. */
    fun renameSessionOnHost(hostId: String, sessionId: String, label: String) {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return
        runOnHost(hostId) { renameSession(trimmed, sessionId) }
    }

    /** Closes/destroys a session on [hostId] without switching the active terminal to it. */
    fun destroySessionOnHost(hostId: String, sessionId: String) =
        runOnHost(hostId) { destroySession(sessionId) }

    /** Renames a tab on [hostId] without switching the active terminal to it; blank restores default. */
    fun renameWindowOnHost(hostId: String, sessionId: String, windowId: String, label: String) =
        runOnHost(hostId) { renameWindow(label.trim(), windowId, sessionId) }

    /** Closes a tab on [hostId] without switching the active terminal to it. */
    fun closeWindowOnHost(hostId: String, sessionId: String, windowId: String) =
        runOnHost(hostId) { closeWindow(windowId, sessionId) }

    fun setFontSizeSp(sp: Float) {
        val clamped = clampFontSizeSp(sp)
        if (fontSizeSp.value == clamped) return
        fontSizeSp.value = clamped
        fontPersistJob?.cancel()
        fontPersistJob = viewModelScope.launch {
            delay(250L)
            store.setFontSizeSp(clamped)
        }
    }

    fun saveQuickCommand(command: QuickCommand) {
        val list = quickCommands.value.toMutableList()
        val index = list.indexOfFirst { it.id == command.id }
        if (index >= 0) list[index] = command else list.add(command)
        quickCommands.value = list
        store.setQuickCommands(list)
    }

    fun deleteQuickCommand(id: String) {
        val next = quickCommands.value.filterNot { it.id == id }
        quickCommands.value = next
        store.setQuickCommands(next)
    }

    fun saveSshKey(key: SavedSshKey) {
        val current = sshKeys.value
        val index = current.indexOfFirst { it.id == key.id }
        val previous = current.getOrNull(index)
        val next = current.toMutableList().apply {
            if (index >= 0) this[index] = key else add(key)
        }
        val gen = ++pendingSshKeysGen
        pendingSshKeys = next
        sshKeys.value = next
        persistStore(
            failureMessageRes = R.string.error_save_ssh_key,
            logMessage = "Could not save SSH key; check Android Keystore",
            readSnapshot = store::sshKeys,
            onResult = { ok, snapshot -> finishSshKeysPersist(gen, ok, snapshot) },
        ) { store.setSshKeys(next) }
        val wasDefault = current.firstOrNull()?.id == key.id
        val becameDefault = next.firstOrNull()?.id == key.id
        val credentialChanged = (previous == null && becameDefault) ||
                (previous != null && (previous.privateKey != key.privateKey || previous.passphrase != key.passphrase))
        if (credentialChanged) {
            hosts.value
                .filter { it.sshKeyId == key.id || ((wasDefault || becameDefault) && it.usesDefaultSshKey()) }
                .forEach { host ->
                    if (store.monitoringEnabled(host.id)) restartConnection(host)
                    else stopConnection(host.id)
                }
            updateWatchNotification()
        }
    }

    fun deleteSshKey(id: String) {
        val wasDefault = sshKeys.value.firstOrNull()?.id == id
        val affected = hosts.value.filter { it.sshKeyId == id || (wasDefault && it.usesDefaultSshKey()) }
        affected.forEach { stopConnection(it.id) }
        val nextKeys = sshKeys.value.filterNot { it.id == id }
        val keysGen = ++pendingSshKeysGen
        pendingSshKeys = nextKeys
        sshKeys.value = nextKeys
        val hostsGen = if (affected.isNotEmpty() || pendingHosts != null) {
            val nextHosts = hosts.value.map { if (it.sshKeyId == id) it.copy(sshKeyId = "") else it }
            val gen = ++pendingHostsGen
            pendingHosts = nextHosts
            hosts.value = nextHosts
            updateWatchNotification()
            gen
        } else {
            0L
        }
        persistStore(
            failureMessageRes = R.string.error_update_saved_ssh_keys,
            logMessage = "Could not update saved SSH keys",
            readSnapshot = { store.sshKeys() to if (hostsGen != 0L) store.list() else null },
            onResult = { ok, (keysSnapshot, hostsSnapshot) ->
                val reconcileKeys = consumeSshKeysPersist(keysGen, ok)
                val reconcileHosts = hostsSnapshot != null && consumeHostsPersist(hostsGen, ok)
                if (reconcileKeys || reconcileHosts) {
                    activeInstance?.applyReconciledStore(
                        persistedHosts = if (reconcileHosts) hostsSnapshot else null,
                        persistedSshKeys = if (reconcileKeys) keysSnapshot else null,
                    )
                }
            },
        ) { store.deleteSshKey(id) }
    }

    /**
     * Sends a file or image the picker returned to the pane shown when it was picked. The copy in
     * the cache is what is sent, so the picker's stream closing later cannot shorten the upload;
     * it is deleted once the pill is dismissed.
     */
    fun attachUpload(epoch: Long, target: TerminalTarget?, uri: Uri) = uploadController.attach(epoch, target, uri)

    /** Sends again only to the original pane, and never after an uncertain half-close. */
    fun retryUpload(epoch: Long, target: TerminalTarget?) = uploadController.retry(epoch, target)

    /** Cancel the captured attempt; late progress or failure must not write into a replacement. */
    fun cancelUpload(epoch: Long, target: TerminalTarget?) = uploadController.cancel(epoch, target)

    fun dismissUpload(epoch: Long, target: TerminalTarget?) = uploadController.dismiss(epoch, target)

    private fun clearUpload() = uploadController.clear()

    fun writeTerminalInput(epoch: Long, target: TerminalTarget?, bytes: ByteArray) {
        if (!isCurrentTarget(epoch, target) || !foregroundState.value || bytes.isEmpty()) return
        val t = target ?: return
        val s = session ?: return
        if (s.state.value.phase == Phase.Live) {
            act(epoch, target) { writeBytesTo(t.sessionId, t.blockId, bytes) }
        } else {
            s.tryBufferInput(t.sessionId, t.blockId, bytes)
        }
    }

    fun act(epoch: Long, target: TerminalTarget?, block: suspend PocketSession.() -> Unit) {
        if (!isCurrentTarget(epoch, target) || !foregroundState.value) return
        val s = session ?: return
        if (s.state.value.phase != Phase.Live) return
        terminalCoordinator.launchAction action@{
            if (!isCurrentTarget(epoch, target) || session !== s || !foregroundState.value ||
                s.state.value.phase != Phase.Live
            ) return@action
            try {
                s.block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isCurrentTarget(epoch, target)) s.note(e.toProblem())
            }
        }
    }

    /** Answers an open `rex.ui` prompt on [hostId] without being tied to a single terminal pane. */
    fun replyPrompt(hostId: String, callId: String, reply: PromptReply) {
        val s = connections[hostId]?.session ?: return
        viewModelScope.launch {
            try {
                s.replyPrompt(callId, reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.note(e.toProblem())
            }
        }
    }

    private fun stopConnection(hostId: String, clearAlerts: Boolean = true) {
        val c = connections[hostId] ?: return
        val terminalRetired = if (_selectedHostId.value == hostId) {
            val job = invalidateTerminal(sync = false)
            _selectedHostId.value = null
            _pocket.value = PocketState()
            syncTerminalUi()
            job
        } else null
        connections.remove(c, terminalRetired)
        if (clearAlerts) Alerts.clearHost(getApplication(), hostId)
    }
}

private data class AlertCheck(
    val state: PocketState,
    val showingThisHost: Boolean,
    val visible: Boolean,
)

private data class AlertKey(
    val live: Boolean,
    val sessionIds: List<String>,
    val viewKeys: Set<String>,
    val viewBlocks: List<String>,
    val statusKnown: Set<String>,
    val blockStatus: Map<String, ProgramRecord>,
    val shownPane: Pair<String, String>?,
    val visible: Boolean,
)

private fun SavedHost.endpoint(): Endpoint =
    Endpoint(host, port, plaintext, sshUser = sshUser.takeIf { it.isNotBlank() })

internal fun SavedHost.usesDefaultSshKey(): Boolean =
    viaSsh && sshPassword.isEmpty() && sshKeyId.isBlank() && sshPrivateKey.isEmpty()

internal fun resolveSshCredentials(host: SavedHost, sshKeys: List<SavedSshKey>): SshCredentials {
    val password = host.sshPassword.takeIf { it.isNotEmpty() }
    if (password != null) return SshCredentials(password = password)
    if (host.sshKeyId.isNotBlank()) {
        val resolvedKey = sshKeys.firstOrNull { it.id == host.sshKeyId }
        return SshCredentials(
            privateKey = resolvedKey?.privateKey,
            passphrase = resolvedKey?.passphrase?.takeIf { it.isNotEmpty() },
        )
    }
    if (host.sshPrivateKey.isNotEmpty()) {
        return SshCredentials(
            privateKey = host.sshPrivateKey,
            passphrase = host.sshPassphrase.takeIf { it.isNotEmpty() },
        )
    }
    // No password or explicit key bound: fall back to the SSH key configured under Remote Hosts.
    val defaultKey = sshKeys.firstOrNull()
    return SshCredentials(
        privateKey = defaultKey?.privateKey,
        passphrase = defaultKey?.passphrase?.takeIf { it.isNotEmpty() },
    )
}

/**
 * Runs a session's teardown after whatever started it is gone. The disown it waits for is one
 * round trip with a time limit, so nothing here outlives the process by more than that.
 */
private val teardown = CoroutineScope(SupervisorJob() + Dispatchers.IO)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val storeIo = Dispatchers.IO.limitedParallelism(1)
private val hostStoreLock = Any()
private var processHostStore: HostStore? = null

private fun sharedHostStore(app: Application): HostStore =
    synchronized(hostStoreLock) { processHostStore ?: HostStore(app).also { processHostStore = it } }

// Written and read by Activity ViewModels on Main. A new Activity may be opened while
// the old Activity's non-cancellable socket and embedded tailnet cleanup is still running.
// Separate connection teardown from embedded tailnet teardown so direct LAN hosts do not wait
// on the prior Activity's tailnet shutdown.
private var activityConnectionsTeardown: Job? = null
private var activityTailnetTeardown: Job? = null
// Main-only authoritative snapshots bridging in-flight async storeIo writes across rapid Activity recreation
// without overwriting HostStore.cachedHosts/cachedSshKeys (which track already-sealed secret values).
private var pendingHosts: List<SavedHost>? = null
private var pendingSshKeys: List<SavedSshKey>? = null
private var pendingHostsGen = 0L
private var pendingSshKeysGen = 0L
private var pendingHostsHadFailure = false
private var pendingSshKeysHadFailure = false
private var activeInstance: RexViewModel? = null

/** How long after a connection goes live the path is measured: Tailscale needs a moment to go direct. */
private const val PATH_SETTLE_MS = 3_000L

/** How long a connection waits for the tailnet node to come up before dialing anyway. */
private const val NODE_READY_MS = 30_000L

/** How long a running node may take to list the host as a peer before it is dialed anyway. */
private const val PEER_READY_MS = 10_000L

/** What a failure says in the report: its kind, then whatever the exception carried. */
internal fun Problem.describe(): String = trouble.toString() + (detail?.let { ": $it" } ?: "")

/**
 * Browsing may cancel a restore or an existing-session open. A pending create cannot be undone
 * at Rex, so cancelling it would let a repeated tap create a duplicate session or tab.
 */
internal fun shouldCancelOnBrowse(
    route: Route,
    opening: Opening?,
    navigationActive: Boolean,
    terminalWasOpen: Boolean,
): Boolean = route == Route.Home && opening?.isCreate != true && (navigationActive || terminalWasOpen)

/**
 * True when the terminal screen has nothing left to show and should return to the session list.
 * A live session whose view is momentarily null (such as while switching to the next session after
 * destroying one) keeps the terminal open until that session's view arrives.
 */
internal fun shouldLeaveTerminal(state: PocketState): Boolean {
    if (state.phase != Phase.Live) return false
    val active = state.activeSessionId ?: return true
    val view = state.view ?: return false
    return view.sessionId == active && view.focusedBlock() == null
}

/** Connection diagnostics: `adb logcat -s RexPocketConn`. */
internal const val CONN_TAG = "RexPocketConn"
