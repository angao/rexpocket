package me.leaver.rexpocket.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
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
import me.leaver.rexpocket.core.Endpoint
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.NotReadyException
import me.leaver.rexpocket.core.PairingLink
import me.leaver.rexpocket.core.PairingLinkParser
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.PromptReply
import me.leaver.rexpocket.core.RexClient
import me.leaver.rexpocket.core.SplitDirection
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
import me.leaver.rexpocket.data.ClipboardReadPolicy
import me.leaver.rexpocket.data.DesignMode
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalThemePreset
import me.leaver.rexpocket.data.clampFontSizeSp
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.net.ActivePairing
import me.leaver.rexpocket.net.NetworkWatcher
import me.leaver.rexpocket.net.PairedTunnelBox
import me.leaver.rexpocket.net.PairingProgress
import me.leaver.rexpocket.net.TailscaleBox
import me.leaver.rexpocket.net.TailscaleStatus
import me.leaver.rexpocket.terminal.ClipboardReadDecision
import me.leaver.rexpocket.terminal.ClipboardReadGate
import me.leaver.rexpocket.terminal.ClipboardReadScope
import me.leaver.rexpocket.update.UpdateState
import me.leaver.rexpocket.update.Updater
import okhttp3.OkHttpClient
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// One control connection per monitored host; terminal selection is independent of monitoring.

internal data class TabCloseTarget(val hostId: String, val sessionId: String, val windowId: String) {
    fun matches(hostId: String, sessionId: String, windowId: String): Boolean =
        this.hostId == hostId && this.sessionId == sessionId && this.windowId == windowId
}

internal data class PendingTabClose(
    val undoable: TabCloseTarget? = null,
    val committing: Set<TabCloseTarget> = emptySet(),
) {
    val canUndo: Boolean get() = undoable != null

    fun hides(hostId: String, sessionId: String, windowId: String): Boolean =
        undoable?.matches(hostId, sessionId, windowId) == true ||
            committing.any { it.matches(hostId, sessionId, windowId) }

    fun without(predicate: (TabCloseTarget) -> Boolean): PendingTabClose? {
        val nextUndoable = undoable?.takeUnless(predicate)
        val nextCommitting = committing.filterNotTo(LinkedHashSet(), predicate)
        return if (nextUndoable == null &&
            nextCommitting.isEmpty()
        ) {
            null
        } else {
            PendingTabClose(nextUndoable, nextCommitting)
        }
    }
}

/** What the session list is waiting on: one of its rows, or a session still being created. */
sealed interface Opening {
    val hostId: String
    val sessionId: String? get() = null

    /** A create may already be at Rex; cancelling its caller cannot undo it. */
    val isCreate: Boolean get() = this is New || this is NewTab

    data class Host(override val hostId: String) : Opening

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

/** Pending confirmation shown when a remote program asks to read the device clipboard. */
data class ClipboardReadPrompt(val scope: ClipboardReadScope, val label: String)

data class TerminalUi(
    val route: Route = Route.Home,
    val hostId: String? = null,
    val epoch: Long = 0,
    val pocket: PocketState = PocketState(),
    val pane: Pair<String, String>? = null,
    val window: Pair<String, String>? = null,
)

data class PairingUiState(val link: PairingLink, val label: String, val icon: HostIcon, val progress: PairingProgress)

class RexViewModel(app: Application) : AndroidViewModel(app) {
    private val store = HostStore.shared(app)
    private val tailscaleBox = TailscaleBox(app)
    private val pairedTunnelBox = PairedTunnelBox(app, tailscaleBox)
    private val sharedHttp: OkHttpClient by lazy { RexClient.defaultHttp() }
    private val updater = Updater(app) { sharedHttp }
    private val _toasts = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val toasts: SharedFlow<Int> = _toasts.asSharedFlow()
    private var fontPersistJob: Job? = null

    private fun hostById(id: String): SavedHost? = hosts.value.firstOrNull { it.id == id }

    private fun logStoreWrite(logMessage: String, block: () -> Boolean): Boolean = block().also { ok ->
        if (!ok) {
            Log.e(CONN_TAG, logMessage)
            Diagnostics.event(CONN_TAG, logMessage)
        }
    }

    /** The newer build the app found, from the check through to the downloaded APK. */
    val update: StateFlow<UpdateState> = updater.state

    /** Which builds the updater offers: finished ones only, or the newest published as well. */
    val updateChannel: StateFlow<UpdateChannel> = updater.channel
    private var updateJob: Job? = null
    private var tailnetAwayJob: Job? = null
    val hosts = MutableStateFlow<List<SavedHost>>(emptyList())
    val tailscale = MutableStateFlow(store.tailscale())

    /** The settings the running node was started for; null while it is stopped or being replaced. */
    private val tailnetStarted = MutableStateFlow<TailscaleSettings?>(null)

    /** The node's status while it runs for the current settings, so a replaced node's login link never shows. */
    val tailscaleStatus: StateFlow<TailscaleStatus> =
        combine(tailscaleBox.status, tailscale, tailnetStarted) { status, settings, started ->
            if (settings.mode == TailscaleMode.BuiltIn && settings.enabled && started == settings) {
                status
            } else {
                TailscaleStatus()
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, TailscaleStatus())

    private val connections = HostConnectionManager(viewModelScope, teardown)
    val hostStates: StateFlow<Map<String, PocketState>> = connections.states
    private val _terminalUi = MutableStateFlow(TerminalUi())
    val terminalUi: StateFlow<TerminalUi> = _terminalUi
    private val currentRoute: Route get() = _terminalUi.value.route
    private val selectedHostId: String? get() = _terminalUi.value.hostId
    private val terminalEpoch: Long get() = _terminalUi.value.epoch
    private val currentPocket: PocketState get() = _terminalUi.value.pocket
    private val selectedConnection: HostConnection? get() = connections[selectedHostId]
    private val host: SavedHost? get() = selectedConnection?.target
    private val session: PocketSession? get() = selectedConnection?.session

    // Published on Main alongside _terminalUi so background stream collectors can read RTT without
    // touching the Main-confined HostConnectionManager map.
    @Volatile
    private var selectedSession: PocketSession? = null

    private inline fun updateTerminalUi(transform: (TerminalUi) -> TerminalUi) {
        val next = transform(_terminalUi.value)
        selectedSession = connections[next.hostId]?.session
        _terminalUi.value = next
    }

    private val terminalCoordinator = TerminalCoordinator(
        viewModelScope,
        CoroutineScope(teardown.coroutineContext + Dispatchers.Main.immediate),
    )
    private val foregroundState = MutableStateFlow(true)
    private val terminalStreamActive = MutableStateFlow(true)
    private var backgroundReleaseJob: Job? = null
    private var openingJob: Job? = null
    private var restored = false
    private var tornDown = false
    private var watchLabel: String? = null

    private fun usesBuiltInTailscale(target: SavedHost?): Boolean = target != null && tailnetRoute(
        target.viaTailscale,
        tailscale.value.mode,
        tailscale.value.enabled,
    ) == TailnetRoute.BuiltIn

    private fun probeTailnetPath(hostId: String) {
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

    private fun publish(c: HostConnection, state: PocketState) {
        val id = c.target.id
        if (!connections.publish(c, state)) return
        if (selectedHostId == id) {
            val pane = shownPane(state)
            val window = shownWindow(state)
            var nextPane = _terminalUi.value.pane
            var nextWindow = _terminalUi.value.window
            var bumpEpoch = false
            // Treat a new tab or session on the same host as a new interaction generation.
            // Focusing a sibling pane inside the same split window keeps all visible pane
            // streams live so split view switches focus instantaneously without reloading snapshots.
            if (currentRoute == Route.Term && openingJob == null && pane != null && nextPane != pane) {
                val sameWindow = window != null && nextWindow != null && nextWindow == window
                nextPane = pane
                if (window != null) nextWindow = window
                uploadController.clear()
                if (!sameWindow) {
                    bumpEpoch = true
                    releaseTerminalAsync()
                }
            } else if (currentRoute == Route.Term && openingJob == null && window != null && nextWindow == null) {
                nextWindow = window
            }
            updateTerminalUi { ui ->
                ui.copy(
                    epoch = if (bumpEpoch) ui.epoch + 1 else ui.epoch,
                    pocket = state,
                    pane = nextPane,
                    window = nextWindow,
                )
            }
        }
    }

    private fun updateWatchNotification() {
        if (!foregroundState.value || !Alerts.enabled.value) return
        val label = connections.values.joinToString(", ") { it.target.label }
        val localeTag = getApplication<Application>().resources.configuration.locales.toLanguageTags()
        val key = "$localeTag|$label"
        if (key == watchLabel && (label.isEmpty() || Alerts.watchServiceActive)) return
        try {
            if (label.isEmpty()) {
                Alerts.unwatch(getApplication())
            } else {
                Alerts.watch(getApplication(), label)
            }
            watchLabel = key
        } catch (e: Exception) {
            watchLabel = null
            Diagnostics.event(CONN_TAG, "watch service start failed: ${e.message}")
        }
    }

    val fontSizeSp = MutableStateFlow(store.fontSizeSp())
    val quickCommands = MutableStateFlow(store.quickCommands())
    val sshKey = MutableStateFlow<SavedSshKey?>(null)
    private val initialVaultLoad: Deferred<Unit> = viewModelScope.async(storeIo) {
        val loadedHosts = store.list()
        val loadedKey = store.sshKey()
        withContext(Dispatchers.Main.immediate) {
            hosts.value = loadedHosts
            sshKey.value = loadedKey
        }
    }

    private suspend fun awaitVaultReady() {
        initialVaultLoad.await()
        if (!store.needsReload()) return
        val (reloadedHosts, reloadedKey) = withContext(storeIo) {
            store.list() to store.sshKey()
        }
        hosts.value = reloadedHosts
        sshKey.value = reloadedKey
    }

    fun refreshSecretsIfTransient() {
        if (!initialVaultLoad.isCompleted || store.needsReload()) {
            viewModelScope.launch { awaitVaultReady() }
        }
    }

    private val fontController = TerminalFontController(app, store, viewModelScope) { sharedHttp }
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
        terminalUi = _terminalUi,
        isCurrentTarget = ::isCurrentTarget,
        currentSession = { session },
    )
    val upload: StateFlow<UploadStatus?> = uploadController.upload

    /** Background alerts: on, the app stays connected while it is away and says when a program needs you. */
    val alerts: StateFlow<Boolean> = Alerts.enabled.also { it.value = store.alerts() }

    /** Opt-in: also raise a background alert when an actively working pane enters done or idle. */
    val alertOnFinished = MutableStateFlow(store.alertOnFinished())
    fun setAlertOnFinished(on: Boolean) = alertOnFinished.updatePref(on, store::setAlertOnFinished)

    val clipboardReadPolicy = MutableStateFlow(store.clipboardReadPolicy())
    private val clipboardReadGate = ClipboardReadGate()
    private val _clipboardReadPrompt = MutableStateFlow<ClipboardReadPrompt?>(null)
    val clipboardReadPrompt: StateFlow<ClipboardReadPrompt?> = _clipboardReadPrompt

    fun setClipboardReadPolicy(policy: ClipboardReadPolicy) {
        store.setClipboardReadPolicy(policy)
        clipboardReadPolicy.value = policy
        clipboardReadGate.clearAll()
        _clipboardReadPrompt.value = null
    }

    /** Evaluates an OSC 52 / 5522 clipboard read request; safe to call from the emulator worker thread. */
    fun requestClipboardRead(hostId: String, sessionId: String, label: String): Boolean {
        val scope = ClipboardReadScope(hostId, sessionId)
        return when (clipboardReadGate.evaluate(scope, clipboardReadPolicy.value)) {
            ClipboardReadDecision.Allow -> true

            ClipboardReadDecision.Deny -> false

            ClipboardReadDecision.Prompt -> {
                _clipboardReadPrompt.value = ClipboardReadPrompt(scope, label)
                false
            }
        }
    }

    fun allowClipboardReadForSession(scope: ClipboardReadScope) {
        clipboardReadGate.allowForSession(scope)
        if (_clipboardReadPrompt.value?.scope == scope) _clipboardReadPrompt.value = null
    }

    fun denyClipboardReadForSession(scope: ClipboardReadScope) {
        clipboardReadGate.denyForSession(scope)
        if (_clipboardReadPrompt.value?.scope == scope) _clipboardReadPrompt.value = null
    }

    val keyboardDoubleTap = MutableStateFlow(store.keyboardDoubleTap())
    fun setKeyboardDoubleTap(enabled: Boolean) = keyboardDoubleTap.updatePref(enabled, store::setKeyboardDoubleTap)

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

    private val _pairingUi = MutableStateFlow<PairingUiState?>(null)
    val pairingUi: StateFlow<PairingUiState?> = _pairingUi
    private val _pendingExternalPairing = MutableStateFlow<PairingLink?>(null)
    val pendingExternalPairing: StateFlow<PairingLink?> = _pendingExternalPairing
    private var activePairing: ActivePairing? = null
    private var pairingJob: Job? = null

    /** The session being opened or created from the list, shown as busy until it is on screen. */
    private val _opening = MutableStateFlow<Opening?>(null)
    val opening: StateFlow<Opening?> = _opening

    private val pendingTabCloseFlow = MutableStateFlow<PendingTabClose?>(null)
    internal val pendingTabClose: StateFlow<PendingTabClose?> = pendingTabCloseFlow
    private var pendingTabCloseJob: Job? = null
    private var restoreFocusTarget: TabCloseTarget? = null
    private val tabCloseMutex = Mutex()

    private val activityReadStampsFlow = MutableStateFlow<Map<ActivityBlockKey, String>>(emptyMap())
    internal val activityReadStamps: StateFlow<Map<ActivityBlockKey, String>> = activityReadStampsFlow

    /** Wi-Fi to mobile data and back: pause retries offline and redial once the network returns. */
    private val network = NetworkWatcher(
        context = app,
        onLost = {
            viewModelScope.launch {
                networkJob?.cancel()
                connections.values.forEach { it.session?.setOnline(false) }
            }
        },
        onLinkChanged = { tailscaleBox.scheduleNetworkReset("link addresses changed") },
    ) {
        // Schedule the embedded tailnet reset synchronously on the connectivity callback so
        // awaitNetworkReset() below cannot return before TailscaleBox schedules its reset.
        tailscaleBox.scheduleNetworkReset("default network changed")
        viewModelScope.launch {
            networkJob?.cancel()
            networkJob = viewModelScope.launch {
                val snapshot = connections.values
                // Reconnect direct/external/paired hosts right away; wait for the embedded
                // tailnet's coalesced rebind/restun before marking built-in tailnet hosts online.
                val (tailnetHosts, directHosts) = snapshot.partition { usesBuiltInTailscale(it.target) }
                suspend fun reconnectBatch(batch: List<HostConnection>) {
                    for ((index, c) in batch.withIndex()) {
                        if (index > 0) delay(150.milliseconds)
                        if (connections.isCurrent(c)) {
                            c.session?.setOnline(true)
                            c.session?.reconnectNow()
                        }
                    }
                }
                reconnectBatch(directHosts)
                if (tailnetHosts.isNotEmpty()) {
                    tailscaleBox.awaitNetworkReset()
                    reconnectBatch(tailnetHosts)
                }
            }
        }
    }.also { it.start() }

    init {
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
            _terminalUi.map { it.pocket.phase to it.pocket.problem }.distinctUntilChanged()
                .collect { (phase, problem) ->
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
            _terminalUi.mapNotNull { it.pocket.notice }.distinctUntilChanged().collect { notice ->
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
        if (!on) watchLabel = null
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
        network.stop()
        cancelPairingInternal()
        tailnetJob?.cancel()
        networkJob?.cancel()
        refreshJob?.cancel()
        updateJob?.cancel()
        tailnetAwayJob?.cancel()
        backgroundReleaseJob?.cancel()
        backgroundReleaseJob = null
        pendingTabCloseJob?.cancel()
        pendingTabCloseJob = null
        pendingTabCloseFlow.value = null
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
            closing.joinAll()
        }
        activityConnectionsTeardown = connJob
        activityTailnetTeardown = teardown.launch {
            prevTailnet?.join()
            connJob.join()
            tailnetMutex.withLock { tailscaleBox.stop() }
        }
    }

    /**
     * Joins the tailnet under [hostname] (blank means the device's own name) and optional
     * [controlUrl] (blank selects Tailscale's default control plane). The node starts here,
     * not on the first connect, so the app can hand out the login link while the user is looking
     * at the Tailscale row; a node that is already logged in just comes back up.
     */
    fun joinTailnet(hostname: String, controlUrl: String = "") {
        val normalizedControl = me.leaver.rexpocket.net.normalizeControlUrl(controlUrl) ?: return
        Diagnostics.event(CONN_TAG, "joining the tailnet as ${hostname.trim().ifBlank { "default" }}")
        val previous = tailscale.value
        store.setTailscale(
            TailscaleSettings(
                mode = TailscaleMode.BuiltIn,
                enabled = true,
                hostname = hostname.trim(),
                controlUrl = normalizedControl,
            ),
        )
        val next = store.tailscale()
        val changed = next != previous
        tailscale.value = next
        startTailnet(next)
        if (changed || hostStates.value.values.any { it.problem?.trouble == Trouble.TailnetNotJoined }) {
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
        // The hostname and control URL are kept so rejoining later does not ask for them again.
        store.setTailscale(
            TailscaleSettings(
                mode = mode,
                enabled = false,
                hostname = tailscale.value.hostname,
                controlUrl = tailscale.value.controlUrl,
            ),
        )
        tailscale.value = store.tailscale()
        tailnetJob?.cancel()
        _tailnetError.value = null
        if (reconnect) reconnectTailnetHosts()
        stopTailnet(tailscale.value)
    }

    /** Brings the node up for [settings]; the login it already has makes this a plain restart. */
    private fun startTailnet(settings: TailscaleSettings) {
        tailnetJob?.cancel()
        if (tailnetStarted.value != settings) tailnetStarted.value = null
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
        if (tailnetStarted.value != settings) tailnetStarted.value = null
        val port = withContext(Dispatchers.IO) {
            tailscaleBox.start(settings.hostname, settings.controlUrl)
        }
        if (tailscale.value != settings) throw CancellationException("Tailnet settings changed")
        tailnetStarted.value = settings
        port
    }

    private fun stopTailnet(settings: TailscaleSettings) {
        tailnetJob?.cancel()
        tailnetStarted.value = null
        val closing = connections.pendingTeardowns()
        tailnetJob = viewModelScope.launch {
            closing.joinAll()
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
        viewModelScope.launch {
            initialVaultLoad.await()
            val (ok, snapshot) = withContext(storeIo) {
                val saved = logStoreWrite("Could not save host credentials; check Android Keystore") {
                    store.upsert(host)
                }
                saved to store.list()
            }
            val previous = hostById(host.id)
            hosts.value = snapshot
            if (!ok) {
                _toasts.tryEmit(R.string.error_save_host_credentials)
                return@launch
            }
            val saved = snapshot.firstOrNull { it.id == host.id } ?: return@launch
            if (previous != saved) {
                if (store.monitoringEnabled(saved.id)) {
                    restartConnection(saved)
                } else {
                    stopConnection(saved.id)
                }
            }
            updateWatchNotification()
        }
    }

    fun deleteHost(id: String) {
        viewModelScope.launch {
            initialVaultLoad.await()
            val (ok, snapshot) = withContext(storeIo) {
                val deleted = logStoreWrite("Could not update saved hosts") {
                    store.delete(id)
                }
                deleted to store.list()
            }
            hosts.value = snapshot
            if (!ok) {
                _toasts.tryEmit(R.string.error_update_saved_hosts)
                return@launch
            }
            if (store.lastHost() == id) store.setLastHost(null, terminalOpen = false)
            stopConnection(id)
            updateWatchNotification()
        }
    }

    /** Confirm only the key of the host whose dialog was displayed. */
    fun trustSshHostKey(hostId: String, fingerprint: String) {
        val current = hostById(hostId) ?: return
        val pending = connections[hostId] ?: return
        val problem = connections.stateOf(hostId)?.problem ?: return
        if (!current.viaSsh || pending.target != current || fingerprint.isBlank() ||
            problem.detail != fingerprint ||
            problem.trouble !in setOf(Trouble.SshHostKeyUnknown, Trouble.SshHostKeyChanged)
        ) {
            return
        }
        val updated = current.copy(sshHostKey = fingerprint)
        saveHost(updated)
    }

    /** A manual connect reenables monitoring; it does not select a terminal. */
    fun connect(target: SavedHost, priority: Boolean = false) {
        // A menu callback may hold an old host object after an edit or deletion.
        val saved = hostById(target.id) ?: return
        store.setMonitoringEnabled(saved.id, true)
        ensureConnected(saved, priority = priority)
        updateWatchNotification()
    }

    private fun ensureConnected(target: SavedHost, priority: Boolean = false): HostConnection {
        val prioritized = priority || selectedHostId == target.id
        connections[target.id]?.let { existing ->
            if (!prioritized || existing.prioritized || connections.stateOf(target.id)?.phase != Phase.Connecting) {
                return existing
            }
            // Promote a background host stuck behind offline peers on dialLimiter.
            stopConnection(target.id)
        }
        val cached = store.cachedSessions(target.id)
        val c = connections.add(target, prioritized = prioritized)
        val previousSession = store.lastSession(target.id)
        val settings = tailscale.value
        val endpoint = target.endpoint()
        fun failMissingPairingCredentials(completeReady: Boolean) {
            val msg = getApplication<Application>().getString(R.string.pairing_credentials_missing)
            publish(
                c,
                PocketState(
                    phase = Phase.Failed,
                    endpointLabel = endpoint.label(),
                    sessions = cached,
                    problem = Problem(Trouble.Other, msg),
                ),
            )
            if (completeReady) c.ready.completeExceptionally(IllegalStateException(msg))
        }
        if (target.viaPairing && !target.hasPairingCredentials && !store.needsReload()) {
            failMissingPairingCredentials(completeReady = false)
            return c
        }
        val tailnet = if (target.viaPairing) {
            TailnetRoute.Direct
        } else {
            tailnetRoute(
                target.viaTailscale,
                settings.mode,
                settings.enabled,
            )
        }
        if (tailnet == TailnetRoute.NeedsBuiltInJoin) {
            publish(
                c,
                PocketState(
                    phase = Phase.Failed,
                    endpointLabel = endpoint.label(),
                    sessions = cached,
                    problem = Problem(Trouble.TailnetNotJoined, null),
                ),
            )
            return c
        }
        val useBuiltInTailscale = tailnet == TailnetRoute.BuiltIn
        Diagnostics.event(
            CONN_TAG,
            "connect ${endpoint.label()} tailnet=${settings.mode} ssh=${target.viaSsh} paired=${target.viaPairing}",
        )
        publish(c, PocketState(phase = Phase.Connecting, endpointLabel = endpoint.label(), sessions = cached))
        c.connectJob = viewModelScope.launch {
            awaitVaultReady()
            activityConnectionsTeardown?.join()
            if (!connections.awaitPriorTeardown(c)) return@launch
            val activeTarget = hostById(target.id) ?: target
            c.target = activeTarget
            if (activeTarget.viaPairing && !activeTarget.hasPairingCredentials) {
                failMissingPairingCredentials(completeReady = true)
                return@launch
            }
            fun failTailnet(e: Exception) {
                publish(
                    c,
                    PocketState(
                        phase = Phase.Failed,
                        endpointLabel = endpoint.label(),
                        sessions = cached,
                        problem = Problem(Trouble.Tailnet, e.message),
                    ),
                )
                c.ready.completeExceptionally(e)
            }

            val pairedTunnel = if (activeTarget.viaPairing) {
                try {
                    withContext(Dispatchers.IO) {
                        pairedTunnelBox.openTunnel(
                            rexAddress = activeTarget.pairingAddress,
                            clientKey = activeTarget.pairingClientKey,
                            onRelaysUpdated = { nextAddr -> persistUpdatedPairingAddress(c, nextAddr) },
                        ).also { c.pairedTunnel = it }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failTailnet(e)
                    return@launch
                }
            } else {
                null
            }
            // A host on the phone's own network (or routed through an external Tailscale app) is
            // dialed directly, and the built-in node stays as it is.
            // The built-in node has to be up before Rex is dialed, because the Rex connection
            // itself is what goes through it. Joining the tailnet takes a moment on the first connect.
            val socksPort = when {
                pairedTunnel != null -> pairedTunnel.socksPort

                useBuiltInTailscale -> {
                    val port = try {
                        ensureTailnet(settings)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failTailnet(e)
                        return@launch
                    }
                    // The node reports Running only once its WireGuard session is up; dialing before
                    // that just gets a SOCKS failure, which looks like a broken tunnel.
                    val settled = withTimeoutOrNull(NODE_READY_MS.milliseconds) {
                        tailscaleBox.status.first {
                            it.backendState in setOf("Running", "NeedsLogin", "NeedsMachineAuth", "Stopped")
                        }
                    }
                    // Running comes before the first netmap, and a MagicDNS name dialed before the
                    // netmap lists that peer fails in the node's DNS: that was the SOCKS error the first
                    // open showed for a moment. Waiting for the peer costs nothing once it is known.
                    if (settled?.backendState == "Running" && !tailscaleBox.awaitPeer(
                            activeTarget.host,
                            PEER_READY_MS,
                        )
                    ) {
                        Diagnostics.event(CONN_TAG, "${activeTarget.host} is not in the netmap yet; dialing anyway")
                    }
                    port
                }

                else -> 0
            }
            val trace = { line: String -> if (BuildConfig.DEBUG) Log.i(CONN_TAG, line) }
            // The SSH tunnel is per host and outlives a reconnect attempt: only the channels under it
            // come and go. Every Rex connection of this host goes through the same route.
            val ssh = if (activeTarget.viaSsh) {
                val key = sshKey.value
                SshTunnel(
                    SshSettings(
                        host = activeTarget.host,
                        port = activeTarget.port,
                        user = activeTarget.sshUser,
                        credentials = SshCredentials(
                            privateKey = key?.privateKey,
                            passphrase = key?.passphrase?.takeIf { it.isNotEmpty() },
                        ),
                        hostKey = activeTarget.sshHostKey.takeIf { it.isNotEmpty() },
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
            val clientVersion = BuildConfig.VERSION_NAME
            val clientFactory: () -> RexClient = {
                if (ssh != null) {
                    RexClient.forSsh(ssh, clientVersion = clientVersion)
                } else {
                    RexClient(httpFactory(), clientVersion = clientVersion)
                }
            }
            val s = PocketSession(
                endpoint,
                httpFactory = httpFactory,
                // The SSH client also carries the transport's own reason for a failure OkHttp hides.
                clientFactory = clientFactory,
                cachedSessions = cached,
                trace = trace,
                dialLimiter = if (prioritized) null else connections.dialLimiter,
                onTransportReset = {
                    ssh?.resetSession()
                    pairedTunnel?.reset()
                },
                onDialFailed = {
                    ssh?.resetSession()
                    pairedTunnel?.dropActive()
                },
            )
            c.session = s
            if (selectedHostId == target.id) selectedSession = s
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
                if (selectedConnection === c && currentRoute == Route.Term && openingJob == null && shouldLeaveTerminal(
                        it,
                    )
                ) {
                    showHome()
                }
            }
        }
        launch {
            s.state.filter { it.phase == Phase.Live }.map { it.sessions }.distinctUntilChanged()
                .collect { sessions -> store.setCachedSessions(hostId, sessions) }
        }
        launch {
            combine(s.state, _terminalUi) { st, ui ->
                if (ui.route == Route.Term && ui.hostId == hostId) shownPane(st) else null
            }.distinctUntilChanged().filterNotNull().collect { (sid, block) ->
                val alive = s.state.value.sessions.mapTo(HashSet()) { it.id }
                store.setLastSessionAndPane(hostId, sid, block, alive)
            }
        }
        launch {
            s.state.first { it.phase == Phase.Live }
            delay(PATH_SETTLE_MS.milliseconds)
            probeTailnetPath(hostId)
        }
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
        val onThisHostFlow = _terminalUi
            .map { it.hostId == hostId && it.route == Route.Term }
            .distinctUntilChanged()
        combine(s.state, onThisHostFlow, foregroundState, alertOnFinished) { st, onThisHost, visible, onFinished ->
            AlertInputs(st, onThisHost && visible, visible, onFinished)
        }.distinctUntilChanged(::sameAlertInputs)
            .collect { (st, showingThisHost, visible, onFinished) ->
                if (!connections.isCurrent(c)) return@collect
                if (st.phase != Phase.Live) {
                    // The last notification is not a current status while this host is offline.
                    Alerts.clearHost(app, hostId)
                    return@collect
                }
                val known = st.views.values.collectBlockIds()
                val completeViews = st.sessions.all { it.id in st.views }
                if (completeViews) {
                    activityReadStampsFlow.update { pruneActivityReadStamps(it, hostId, known) }
                }
                val absent = st.statusKnown + if (completeViews) c.attention.pendingBlocks() - known else emptySet()
                val changes = c.attention.observe(
                    st.blockStatus.filterKeys { it in known },
                    absent,
                    alertOnFinished = onFinished,
                )
                changes.settled.forEach { Alerts.settle(app, hostId, it) }
                if (showingThisHost) {
                    shownPane(st)?.let { (_, block) ->
                        Alerts.settle(app, hostId, block)
                        markBlockActivityRead(hostId, block, st)
                    }
                }
                // Preserve upstream policy: system notifications are background-only.
                if (visible || !Alerts.enabled.value) return@collect
                for (block in changes.raised) alertFor(app, st, c.target, block)?.let { Alerts.raise(app, it) }
            }
    }

    private fun alertFor(app: Application, st: PocketState, target: SavedHost, block: String): Alert? {
        val record = st.blockStatus[block] ?: return null
        var view: me.leaver.rexpocket.core.SessionView? = null
        var info: me.leaver.rexpocket.core.BlockInfo? = null
        for (v in st.views.values) {
            val found = v.findBlock(block)
            if (found != null) {
                view = v
                info = found
                break
            }
        }
        if (view == null || info == null) return null
        val name = paneTitle(info, record.app?.takeIf { it.isNotBlank() } ?: st.programs[block])
        val state =
            statusWordRes(record)?.let { app.getString(it) } ?: app.getString(R.string.alerts_failed)
        val text = record.msg?.takeIf { it.isNotBlank() }?.let { "$state: $it" } ?: state
        return Alert(AlertTarget(target.id, view.sessionId, block), "$name · ${view.label}", text, target.label)
    }

    fun openAlert(target: AlertTarget) {
        viewModelScope.launch {
            awaitVaultReady()
            if (tornDown) return@launch
            val saved = hostById(target.hostId) ?: return@launch
            if (!store.monitoringEnabled(saved.id)) return@launch
            enterSession(saved, Opening.Existing(saved.id, target.sessionId, blockId = target.blockId)) {
                openSession(target.sessionId, target.blockId)
                if (shownPane(state.value) != (target.sessionId to target.blockId)) {
                    throw NotReadyException("The alert's pane no longer exists")
                }
            }
        }
    }

    private fun shownPane(st: PocketState): Pair<String, String>? {
        val sid = st.activeSessionId ?: return null
        val block = st.view?.takeIf { it.sessionId == sid }?.focusedBlock()?.id ?: return null
        return sid to block
    }

    private fun shownWindow(st: PocketState): Pair<String, String>? {
        val sid = st.activeSessionId ?: return null
        val windowId = st.view?.takeIf { it.sessionId == sid }?.activeWindow()?.id ?: return null
        return sid to windowId
    }

    /** Cancel actions before releasing a pane; a late Take over must not reclaim it. */
    private fun queueTerminalCleanup(opening: Job? = null): Deferred<Unit> {
        val old = session
        return terminalCoordinator.retire(opening) {
            if (old != null) withContext(NonCancellable) { old.deactivateTerminal() }
        }
    }

    /** Fires terminal retirement when the coordinator's internal barrier is sufficient. */
    private fun releaseTerminalAsync(opening: Job? = null) {
        @Suppress("DeferredResultUnused")
        queueTerminalCleanup(opening)
    }

    private fun invalidateTerminal(
        keepRoute: Boolean = false,
        nextHostId: String? = selectedHostId,
        nextPocket: PocketState = currentPocket,
    ): Deferred<Unit> {
        backgroundReleaseJob?.cancel()
        backgroundReleaseJob = null
        val opening = openingJob
        openingJob = null
        _opening.value = null
        returnedAt = 0L
        val cleanup = queueTerminalCleanup(opening)
        uploadController.clear()
        updateTerminalUi { ui ->
            TerminalUi(
                route = if (keepRoute) ui.route else Route.Home,
                hostId = nextHostId,
                epoch = ui.epoch + 1,
                pocket = nextPocket,
                pane = null,
                window = null,
            )
        }
        return cleanup
    }

    private fun isCurrentTerminal(epoch: Long): Boolean = epoch == terminalEpoch && currentRoute == Route.Term

    private fun isCurrentTarget(epoch: Long, target: TerminalTarget?): Boolean {
        if (!isCurrentTerminal(epoch) || openingJob != null || target == null ||
            selectedHostId != target.hostId
        ) {
            return false
        }
        val pane = session?.state?.value?.let(::shownPane) ?: return false
        return pane.first == target.sessionId && pane.second == target.blockId
    }

    private fun isCurrentSession(epoch: Long, hostId: String?, sessionId: String?): Boolean {
        if (!isCurrentTerminal(epoch) || openingJob != null || hostId == null || sessionId == null ||
            selectedHostId != hostId
        ) {
            return false
        }
        val st = session?.state?.value ?: return false
        return st.activeSessionId == sessionId
    }

    private fun isBlockInCurrentWindow(epoch: Long, hostId: String?, sessionId: String?, blockId: String): Boolean {
        if (!isCurrentSession(epoch, hostId, sessionId) || blockId.isBlank()) return false
        val st = session?.state?.value ?: return false
        val view = st.view?.takeIf { it.sessionId == sessionId } ?: return false
        return view.activeWindow()?.blocks?.any { it.id == blockId } == true
    }

    fun openSession(epoch: Long, id: String) {
        if (isCurrentTerminal(epoch)) host?.let { openSessionOn(it, id) }
    }

    fun openTab(epoch: Long, sessionId: String, windowId: String) {
        if (isCurrentTerminal(epoch)) host?.let { openTabOn(it, sessionId, windowId) }
    }

    fun newTab(epoch: Long, sessionId: String) {
        if (isCurrentTerminal(epoch)) host?.let { newTabOn(it, sessionId) }
    }

    fun closeTab(epoch: Long, sessionId: String, windowId: String) {
        if (isCurrentTerminal(epoch)) selectedHostId?.let { scheduleCloseWindowOnHost(it, sessionId, windowId) }
    }

    fun undoCloseTab(epoch: Long) {
        if (isCurrentTerminal(epoch)) undoPendingTabClose()
    }

    fun selectHost(epoch: Long, target: SavedHost) {
        if (isCurrentTerminal(epoch)) openHost(target)
    }

    fun openSessionOn(target: SavedHost, id: String) =
        enterSession(target, Opening.Existing(target.id, id)) { openSession(id, store.lastPane(target.id, id)) }

    fun createSessionOn(target: SavedHost) = enterSession(target, Opening.New(target.id)) { createShell() }

    /** Switches the terminal to [target]'s active, last-used, or first session (or creates one). */
    fun openHost(target: SavedHost) {
        if (target.id == selectedHostId && currentRoute == Route.Term) return
        val live = connections.stateOf(target.id)
        val liveSessions = live?.takeIf { it.phase != Phase.Failed }?.sessions.orEmpty()
        val knownSessions = liveSessions.ifEmpty { store.cachedSessions(target.id) }
        val preferredSid = live?.takeIf { it.phase != Phase.Failed }?.activeSessionId
            ?.takeIf { sid -> knownSessions.any { it.id == sid } }
            ?: store.lastSession(target.id)?.takeIf { sid -> knownSessions.any { it.id == sid } }
            ?: knownSessions.firstOrNull()?.id
        val opening = if (preferredSid != null) Opening.Existing(target.id, preferredSid) else Opening.Host(target.id)
        if (_opening.value?.blocks(opening) == true) return
        if (live?.phase == Phase.Failed) {
            stopConnection(target.id, clearAlerts = false)
        }
        enterSession(target, opening) {
            val sessions = state.value.sessions
            val sid = preferredSid?.takeIf { id -> sessions.any { it.id == id } }
                ?: store.lastSession(target.id)?.takeIf { id -> sessions.any { it.id == id } }
                ?: sessions.firstOrNull()?.id
            if (sid != null) {
                openSession(sid, store.lastPane(target.id, sid))
            } else {
                // Upgrade to a non-cancellable create once we commit to creating a remote shell.
                _opening.value = Opening.New(target.id)
                createShell()
            }
        }
    }

    fun openTabOn(target: SavedHost, sessionId: String, windowId: String, blockId: String? = null) {
        val c = connections[target.id]
        val liveState = c?.session?.state?.value
        val view = liveState?.view
        val targetWindow = view?.takeIf { it.sessionId == sessionId }?.windows?.firstOrNull { it.id == windowId }
        if (c != null &&
            c === selectedConnection &&
            currentRoute == Route.Term &&
            openingJob == null &&
            liveState != null &&
            liveState.phase == Phase.Live &&
            liveState.activeSessionId == sessionId &&
            targetWindow != null
        ) {
            val targetBlockId = blockId?.takeIf { id -> targetWindow.blocks.any { it.id == id } }
            val currentFocused = view.focusedBlock()?.id
            if (targetBlockId != null) {
                if (currentFocused == targetBlockId) return
                val currentTarget = currentFocused?.let { TerminalTarget(target.id, sessionId, it) }
                if (currentTarget != null) {
                    act(terminalEpoch, currentTarget) { focusBlock(targetBlockId) }
                    return
                }
            } else {
                if (view.activeWindow()?.id == windowId) return
                val currentTarget = currentFocused?.let { TerminalTarget(target.id, sessionId, it) }
                if (currentTarget != null) {
                    act(terminalEpoch, currentTarget) { focusWindow(windowId) }
                    return
                }
            }
        }
        enterSession(target, Opening.Existing(target.id, sessionId, windowId, blockId)) {
            openSession(sessionId, blockId ?: store.lastPane(target.id, sessionId), windowId)
        }
    }

    fun newTabOn(target: SavedHost, sessionId: String) = enterSession(target, Opening.NewTab(target.id, sessionId)) {
        openSession(sessionId, store.lastPane(target.id, sessionId))
        newWindow()
    }

    fun cachedSessions(hostId: String): List<ListedSession> = store.cachedSessions(hostId)

    internal fun markAllActivityRead(hostIds: Set<String>? = null) {
        val targets = if (hostIds == null) hosts.value else hosts.value.filter { it.id in hostIds }
        val stamps = collectUnreadActivityStamps(targets, hostStates.value, pendingTabCloseFlow.value)
        if (stamps.isEmpty()) return
        activityReadStampsFlow.update { it + stamps }
        val app = getApplication<Application>()
        for (key in stamps.keys) {
            Alerts.settle(app, key.hostId, key.blockId)
        }
    }

    private fun markBlockActivityRead(hostId: String, blockId: String, state: PocketState) {
        val record = state.blockStatus[blockId] ?: return
        if (!isActivityReadableState(record.state)) return
        val key = ActivityBlockKey(hostId, blockId)
        val stamp = activityReadStamp(record)
        activityReadStampsFlow.update { current ->
            if (current[key] == stamp) current else current + (key to stamp)
        }
    }

    private fun enterSession(
        target: SavedHost,
        what: Opening,
        resume: Boolean = false,
        open: suspend PocketSession.() -> Unit,
    ) {
        if (_opening.value?.blocks(what) == true) return
        connect(target, priority = true)
        val c = connections[target.id] ?: return
        val currentState = connections.stateOf(target.id) ?: PocketState()
        if (currentState.phase == Phase.Failed) {
            // A tap on an unreachable host still supersedes a pending restore or open.
            // Browsing keeps an already-visible wide-screen terminal intact; from an active
            // terminal switch, surface the failure on the current banner instead of silently no-oping.
            if (!resume) {
                if (currentRoute == Route.Term) {
                    session?.note(currentState.problem ?: Problem(Trouble.Other, null))
                } else {
                    browseHome()
                }
            }
            return
        }
        // Switching sessions while already on a live terminal keeps the terminal route active
        // instead of briefly flashing HomeScreen between sessions. While openingJob is active,
        // isCurrentTarget() stays false so the outgoing pane is never re-subscribed mid-switch.
        val keepTerminal = !resume && currentRoute == Route.Term && currentState.phase == Phase.Live
        val cleanup = invalidateTerminal(
            keepRoute = keepTerminal,
            nextHostId = target.id,
            nextPocket = currentState,
        )
        // A new tap is remembered only after it opens. An automatic restore keeps the prior
        // intent if the process dies while connecting; browsing or a failed open clears it.
        store.setLastHost(target.id, terminalOpen = resume)
        var activeEpoch = terminalEpoch
        var opened = false
        // Restore is tracked by openingJob, while Home remains browsable. Keeping its row
        // marker empty lets a user's drag cancel restore, as it does in the single-host UI.
        _opening.value = if (resume) null else what
        openingJob = viewModelScope.launch {
            try {
                val s = withTimeout(30.seconds) {
                    val ready = c.ready.await()
                    val state = ready.state.first { it.phase == Phase.Live || it.phase == Phase.Failed }
                    if (state.phase != Phase.Live) return@withTimeout null
                    ready
                } ?: return@launch
                // The preceding terminal collector and actions have to finish before another can take a pane.
                cleanup.await()
                if (selectedConnection !== c || activeEpoch != terminalEpoch) return@launch
                // A cleanup may have had to reconnect this same host to abandon an uncertain claim.
                withTimeout(30.seconds) { s.state.first { it.phase == Phase.Live } }
                if (selectedConnection !== c || activeEpoch != terminalEpoch) return@launch
                s.open()
                if (selectedConnection === c && activeEpoch == terminalEpoch) {
                    openingJob = null
                    _opening.value = null
                    val nextState = s.state.value
                    val nextPane = shownPane(nextState)
                    val nextWindow = shownWindow(nextState)
                    if (shouldLeaveTerminal(nextState)) {
                        showHome()
                    } else {
                        opened = true
                        connections.publish(c, nextState)
                        store.setLastHost(selectedHostId, terminalOpen = true)
                        updateTerminalUi { ui ->
                            val nextEpoch = if (keepTerminal) ui.epoch + 1 else ui.epoch
                            activeEpoch = nextEpoch
                            ui.copy(
                                route = Route.Term,
                                epoch = nextEpoch,
                                pocket = nextState,
                                pane = nextPane,
                                window = nextWindow,
                            )
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                c.session?.note(Problem(Trouble.TimedOut, null))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                c.session?.note(e.toProblem())
            } finally {
                if (activeEpoch == terminalEpoch) {
                    _opening.value = null
                    openingJob = null
                    if (!opened && currentRoute == Route.Term && selectedConnection === c) {
                        val latest = c.session?.state?.value ?: currentPocket
                        val fallbackPane = shownPane(latest)
                        val fallbackWindow = shownWindow(latest)
                        if (fallbackPane != null && !shouldLeaveTerminal(latest)) {
                            store.setLastHost(selectedHostId, terminalOpen = true)
                            updateTerminalUi { ui ->
                                ui.copy(
                                    epoch = ui.epoch + 1,
                                    pocket = latest,
                                    pane = fallbackPane,
                                    window = fallbackWindow,
                                )
                            }
                        } else {
                            showHome()
                        }
                    } else if (!opened && currentRoute == Route.Home) {
                        store.setLastHost(target.id, terminalOpen = false)
                    }
                }
            }
        }
    }

    /** Automatically monitor every saved host except those explicitly disconnected by the user. */
    fun restore() {
        if (restored) return
        restored = true
        viewModelScope.launch {
            awaitVaultReady()
            if (tornDown) return@launch
            if (tailscale.value.mode == TailscaleMode.BuiltIn && tailscale.value.enabled) startTailnet(tailscale.value)
            val last = store.lastHost()?.let(::hostById)
            if (last != null && store.monitoringEnabled(last.id)) {
                ensureConnected(last, priority = true)
            }
            hosts.value
                .filter { it.id != last?.id && store.monitoringEnabled(it.id) }
                .forEach { ensureConnected(it) }
            updateWatchNotification()
            // An alert or a user tap may already have selected a terminal before this startup effect.
            if (selectedHostId != null || !store.terminalWasOpen() ||
                last == null || !store.monitoringEnabled(last.id)
            ) {
                return@launch
            }
            resumeTerminal(last)
        }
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
        val resume = selectedHostId == target.id && currentRoute == Route.Term && store.terminalWasOpen()
        stopConnection(target.id)
        ensureConnected(target)
        if (resume) resumeTerminal(target)
    }

    /**
     * Checks whether a newer release is available without downloading it. Starting the app only
     * asks when the last check is old; the settings row asks every time it is tapped.
     */
    fun checkForUpdates(force: Boolean = false) {
        if (force) {
            updateJob?.cancel()
        } else if (updateJob?.isActive == true) {
            return
        }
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
    fun installUpdate(): Boolean = updater.install()

    /**
     * A visible pane's bytes for as long as the screen collects them; see [PocketSession.watchPane].
     * Any pane in the active window may be collected concurrently in split view; all other hosts
     * keep only their control links.
     */
    fun watchPane(epoch: Long, hostId: String?, sessionId: String?, blockId: String): Flow<TerminalFeed> {
        val c = selectedConnection ?: return emptyFlow()
        val s = c.session ?: return emptyFlow()
        if (!isCurrentTerminal(epoch) || hostId == null || sessionId == null ||
            hostId != c.target.id || blockId.isBlank()
        ) {
            return emptyFlow()
        }
        return channelFlow {
            combine(terminalStreamActive, s.state) { keepStream, st ->
                keepStream &&
                    st.phase == Phase.Live &&
                    st.activeSessionId == sessionId &&
                    st.view?.takeIf { it.sessionId == sessionId }
                        ?.activeWindow()?.blocks?.any { it.id == blockId } == true
            }.distinctUntilChanged().collectLatest { ready ->
                if (!ready || !isBlockInCurrentWindow(epoch, hostId, sessionId, blockId) || selectedConnection !== c) {
                    return@collectLatest
                }
                val job = terminalCoordinator.startStream(
                    key = blockId,
                    release = { s.deactivatePane(sessionId, blockId) },
                ) stream@{
                    if (!isBlockInCurrentWindow(epoch, hostId, sessionId, blockId) ||
                        selectedConnection !== c ||
                        !terminalStreamActive.value ||
                        s.state.value.phase != Phase.Live
                    ) {
                        return@stream
                    }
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
                    val cleanup = terminalCoordinator.finishStream(blockId, job)
                    withContext(NonCancellable) {
                        job.cancelAndJoin()
                        cleanup?.await()
                    }
                }
            }
        }.flowOn(Dispatchers.Main.immediate)
    }

    fun smoothedRttMs(hostId: String?): Long =
        if (hostId != null && hostId == selectedHostId) selectedSession?.smoothedRttMs ?: 0L else 0L

    fun retryNow(hostId: String) {
        val c = connections[hostId] ?: return
        if (c.sessionJob?.isActive == true && connections.stateOf(hostId)?.phase != Phase.Failed) {
            c.session?.retryNow()
        } else {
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
        val builtInTailnet = tailnetStarted.value != null || connections.values.any { usesBuiltInTailscale(it.target) }
        if (leaving && builtInTailnet) enqueueTailnetAway(tailscaleBox::leave)
        if (returning) {
            backgroundReleaseJob?.cancel()
            backgroundReleaseJob = null
            terminalStreamActive.value = true
            // Only measure return-to-live latency when a selected host is actually reconnecting.
            if (selectedHostId != null && currentPocket.phase == Phase.Live) {
                returnedAt = 0L
                lastReturn = "already live on return"
            } else if (selectedHostId != null) {
                returnedAt = SystemClock.elapsedRealtime()
            } else {
                returnedAt = 0L
            }
            val pathKind = when {
                builtInTailnet -> "tailnet"
                host?.viaTailscale == true -> "tailnet(external)"
                else -> "direct"
            }
            Diagnostics.event(CONN_TAG, "returned: phase ${currentPocket.phase}, $pathKind")
            if (builtInTailnet) enqueueTailnetAway(tailscaleBox::returned)
        }
        if (leaving) {
            returnedAt = 0L
            foregroundState.value = false
            val opening = openingJob
            openingJob = null
            _opening.value = null
            if (currentRoute == Route.Term) {
                opening?.cancel()
                // Keep the terminal stream and pane ownership warm across brief app switches so
                // returning within the grace window needs no full snapshot reload or PTY resize.
                backgroundReleaseJob?.cancel()
                backgroundReleaseJob = viewModelScope.launch {
                    delay(BACKGROUND_TERMINAL_GRACE_MS.milliseconds)
                    if (!foregroundState.value) {
                        terminalStreamActive.value = false
                        releaseTerminalAsync()
                    }
                }
            } else {
                releaseTerminalAsync(opening)
            }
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
        state = currentPocket,
        open = host,
        route = currentRoute,
        hosts = hosts.value,
        hostStates = hostStates.value,
        tailscale = tailscale.value,
        tailnetError = tailnetError.value,
        tailscaleStatus = tailscaleStatus.value,
        tailnetPaths = connections.paths,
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
        store.setLastHost(selectedHostId, terminalOpen = false)
        @Suppress("DeferredResultUnused")
        invalidateTerminal()
    }

    fun showHome(epoch: Long) {
        if (isCurrentTerminal(epoch)) showHome()
    }

    /** Browsing the home pane on a wide screen leaves the adjacent terminal open. */
    fun browseHome() {
        if (shouldCancelOnBrowse(currentRoute, _opening.value, openingJob?.isActive == true, store.terminalWasOpen())) {
            showHome()
        }
    }

    private fun reconnectTarget(target: SavedHost) {
        val existing = connections[target.id]
        if (existing == null) {
            ensureConnected(target)
        } else {
            val s = existing.session
            if (s == null || connections.stateOf(target.id)?.phase == Phase.Failed ||
                existing.sessionJob?.isActive != true
            ) {
                restartConnection(target)
            } else {
                s.setOnline(true)
                s.reconnectNow()
            }
        }
    }

    /** Manually reconnects a single host, re-enabling monitoring if it was disconnected. */
    fun reconnectHost(hostId: String) {
        val saved = hostById(hostId) ?: return
        store.setMonitoringEnabled(saved.id, true)
        reconnectTarget(saved)
        updateWatchNotification()
    }

    /** Manually reconnects or refreshes all monitored hosts (e.g. pull-to-refresh on Home). */
    fun refreshAllHosts() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val targets = hosts.value.filter { store.monitoringEnabled(it.id) }
            val (tailnetTargets, directTargets) = targets.partition(::usesBuiltInTailscale)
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
    fun destroySessionOnHost(hostId: String, sessionId: String) {
        if (pendingTabCloseFlow.value?.undoable?.let { it.hostId == hostId && it.sessionId == sessionId } == true) {
            pendingTabCloseJob?.cancel()
            pendingTabCloseJob = null
        }
        pendingTabCloseFlow.update { it?.without { t -> t.hostId == hostId && t.sessionId == sessionId } }
        runOnHost(hostId) { destroySession(sessionId) }
    }

    /** Renames a tab on [hostId] without switching the active terminal to it; blank restores default. */
    fun renameWindowOnHost(hostId: String, sessionId: String, windowId: String, label: String) =
        runOnHost(hostId) { renameWindow(label.trim(), windowId, sessionId) }

    /**
     * Optimistically hides a tab (switching to an adjacent tab or returning Home if it is the
     * currently displayed tab) and delays the destructive close RPC for a short undo window so
     * accidental closes can be restored with live processes intact.
     */
    fun scheduleCloseWindowOnHost(hostId: String, sessionId: String, windowId: String) {
        val target = TabCloseTarget(hostId, sessionId, windowId)
        val previous = pendingTabCloseFlow.value
        if (previous?.committing?.contains(target) == true) return
        val previousUndoable = previous?.undoable
        if (previousUndoable != null) {
            pendingTabCloseJob?.cancel()
            pendingTabCloseJob = null
            if (previousUndoable != target) {
                commitTabClose(previousUndoable)
            }
        }
        val currentPending = pendingTabCloseFlow.value
        val liveState = connections.stateOf(hostId)
        val activeView = liveState?.view
        val closingDisplayed = currentRoute == Route.Term &&
            selectedHostId == hostId &&
            liveState?.activeSessionId == sessionId &&
            activeView != null &&
            activeView.sessionId == sessionId &&
            activeView.activeWindow()?.id == windowId
        var focusShifted = false
        if (closingDisplayed) {
            val visibleBefore = activeView.windows.filterNot { w ->
                w.id != windowId && currentPending?.hides(hostId, sessionId, w.id) == true
            }
            val closedIndex = visibleBefore.indexOfFirst { it.id == windowId }
            val remaining = visibleBefore.filterNot { it.id == windowId }
            if (remaining.isNotEmpty()) {
                val neighbor = remaining[closedIndex.coerceIn(0, remaining.lastIndex)]
                focusShifted = true
                if (openingJob == null) {
                    runOnHost(hostId) { focusWindow(neighbor.id) }
                }
            } else {
                showHome()
            }
        }
        restoreFocusTarget = if (focusShifted) target else null
        pendingTabCloseFlow.update { current ->
            PendingTabClose(
                undoable = target,
                committing = current?.committing.orEmpty(),
            )
        }
        pendingTabCloseJob = viewModelScope.launch {
            delay(UNDO_TAB_CLOSE_MS.milliseconds)
            if (pendingTabCloseFlow.value?.undoable == target) {
                pendingTabCloseJob = null
                commitTabClose(target)
            }
        }
    }

    private fun commitTabClose(target: TabCloseTarget) {
        if (restoreFocusTarget == target) restoreFocusTarget = null
        pendingTabCloseFlow.update { current ->
            PendingTabClose(
                undoable = current?.undoable?.takeIf { it != target },
                committing = current?.committing.orEmpty() + target,
            )
        }
        val c = connections[target.hostId]
        val s = c?.session
        if (s == null) {
            clearCommittingTabClose(target)
            return
        }
        viewModelScope.launch {
            try {
                // Serialize remote closeWindow + refreshView so rapid closes of the last two tabs
                // observe the updated window count and trigger destroySession on the final tab.
                tabCloseMutex.withLock {
                    val stillPresent = s.state.value.views[target.sessionId]?.windows
                        ?.any { it.id == target.windowId } == true
                    if (!stillPresent) return@withLock
                    s.closeWindow(target.windowId, target.sessionId)
                    // Publish the refreshed PocketState synchronously before clearing the optimistic
                    // hide so Home/Terminal never render a frame with the closed tab restored.
                    publish(c, s.state.value)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.note(e.toProblem())
            } finally {
                clearCommittingTabClose(target)
            }
        }
    }

    private fun clearCommittingTabClose(target: TabCloseTarget) {
        pendingTabCloseFlow.update { current ->
            if (current == null) return@update null
            val remaining = current.committing - target
            if (current.undoable == null && remaining.isEmpty()) {
                null
            } else {
                current.copy(committing = remaining)
            }
        }
    }

    fun undoPendingTabClose() {
        pendingTabCloseJob?.cancel()
        pendingTabCloseJob = null
        val current = pendingTabCloseFlow.value ?: return
        val target = current.undoable ?: return
        val restoreFocus = restoreFocusTarget == target
        restoreFocusTarget = null
        pendingTabCloseFlow.value = if (current.committing.isEmpty()) {
            null
        } else {
            current.copy(undoable = null)
        }
        if (restoreFocus &&
            openingJob == null &&
            currentRoute == Route.Term &&
            selectedHostId == target.hostId &&
            connections.stateOf(target.hostId)?.activeSessionId == target.sessionId
        ) {
            runOnHost(target.hostId) { focusWindow(target.windowId) }
        }
    }

    fun setFontSizeSp(sp: Float) {
        val clamped = clampFontSizeSp(sp)
        if (fontSizeSp.value == clamped) return
        fontSizeSp.value = clamped
        fontPersistJob?.cancel()
        fontPersistJob = viewModelScope.launch {
            delay(250.milliseconds)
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

    fun saveSshKey(key: SavedSshKey) = updateSshKey(
        key = key,
        logMessage = "Could not save SSH key; check Android Keystore",
        errorToastRes = R.string.error_save_ssh_key,
    )

    fun deleteSshKey() = updateSshKey(
        key = null,
        logMessage = "Could not update saved SSH keys",
        errorToastRes = R.string.error_update_saved_ssh_keys,
    )

    private fun updateSshKey(key: SavedSshKey?, logMessage: String, errorToastRes: Int) {
        viewModelScope.launch {
            initialVaultLoad.await()
            val (ok, snapshot) = withContext(storeIo) {
                val updated = logStoreWrite(logMessage) { store.setSshKey(key) }
                updated to store.sshKey()
            }
            val previous = sshKey.value
            sshKey.value = snapshot
            if (!ok) {
                _toasts.tryEmit(errorToastRes)
                return@launch
            }
            val credentialChanged = if (key == null) {
                previous != null
            } else {
                previous == null || previous.privateKey != key.privateKey || previous.passphrase != key.passphrase
            }
            if (credentialChanged) {
                hosts.value
                    .filter { it.viaSsh }
                    .forEach { host ->
                        if (store.monitoringEnabled(host.id)) {
                            restartConnection(host)
                        } else {
                            stopConnection(host.id)
                        }
                    }
                updateWatchNotification()
            }
        }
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

    fun writeTerminalInput(epoch: Long, hostId: String?, sessionId: String?, blockId: String, bytes: ByteArray) {
        if (bytes.isEmpty() || sessionId == null) return
        if (!isBlockInCurrentWindow(epoch, hostId, sessionId, blockId) || !foregroundState.value) return
        val s = session ?: return
        if (s.state.value.phase != Phase.Live) return
        terminalCoordinator.launchAction action@{
            if (!isBlockInCurrentWindow(epoch, hostId, sessionId, blockId) || session !== s ||
                !foregroundState.value || s.state.value.phase != Phase.Live
            ) {
                return@action
            }
            try {
                s.writeBytesTo(sessionId, blockId, bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isBlockInCurrentWindow(epoch, hostId, sessionId, blockId)) s.note(e.toProblem())
            }
        }
    }

    fun setPaneSize(
        epoch: Long,
        hostId: String?,
        sessionId: String?,
        blockId: String,
        cols: Int,
        rows: Int,
        cellWidthPx: Int,
        cellHeightPx: Int,
    ) {
        if (!isBlockInCurrentWindow(epoch, hostId, sessionId, blockId) || !foregroundState.value) return
        val s = session ?: return
        if (s.state.value.phase != Phase.Live) return
        s.setSize(blockId, cols, rows, cellWidthPx, cellHeightPx)
    }

    fun focusPane(epoch: Long, hostId: String?, sessionId: String?, blockId: String) {
        actInSession(epoch, hostId, sessionId) { focusBlock(blockId) }
    }

    fun resizeSplit(
        epoch: Long,
        hostId: String?,
        sessionId: String?,
        direction: SplitDirection,
        beforeBlockId: String,
        afterBlockId: String,
        ratio: Float,
    ) {
        actInSession(epoch, hostId, sessionId) {
            resizePane(direction, beforeBlockId, afterBlockId, ratio)
        }
    }

    private fun actInSession(
        epoch: Long,
        hostId: String?,
        sessionId: String?,
        block: suspend PocketSession.() -> Unit,
    ) {
        if (!isCurrentSession(epoch, hostId, sessionId) || !foregroundState.value) return
        val s = session ?: return
        if (s.state.value.phase != Phase.Live) return
        terminalCoordinator.launchAction action@{
            if (!isCurrentSession(epoch, hostId, sessionId) || session !== s || !foregroundState.value ||
                s.state.value.phase != Phase.Live
            ) {
                return@action
            }
            try {
                s.block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isCurrentSession(epoch, hostId, sessionId)) s.note(e.toProblem())
            }
        }
    }

    fun act(epoch: Long, target: TerminalTarget?, block: suspend PocketSession.() -> Unit) {
        if (!isCurrentTarget(epoch, target) || !foregroundState.value) return
        val s = session ?: return
        if (s.state.value.phase != Phase.Live) return
        terminalCoordinator.launchAction action@{
            if (!isCurrentTarget(epoch, target) || session !== s || !foregroundState.value ||
                s.state.value.phase != Phase.Live
            ) {
                return@action
            }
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
    fun replyPrompt(hostId: String, callId: String, reply: PromptReply) =
        runOnHost(hostId) { replyPrompt(callId, reply) }

    /** Stages an incoming external `rex://pair?...` deep link for explicit user confirmation. */
    fun openExternalPairingUri(raw: String) {
        val link = PairingLinkParser.parse(raw)
        if (link == null) {
            _toasts.tryEmit(R.string.pairing_link_invalid)
            return
        }
        _pendingExternalPairing.value = link
    }

    fun confirmExternalPairing() {
        val link = _pendingExternalPairing.value ?: return
        _pendingExternalPairing.value = null
        startPairing(link)
    }

    fun dismissExternalPairing() {
        _pendingExternalPairing.value = null
    }

    private fun findPairedHost(serverId: String): SavedHost? = hosts.value.firstOrNull { host ->
        host.hasPairingCredentials &&
            PairingLinkParser.parseAddress(host.pairingAddress)?.serverId == serverId
    }

    /** Starts an interactive Rex pairing handshake and saves/connects the host on approval. */
    fun startPairing(link: PairingLink, label: String = "", icon: HostIcon? = null) {
        cancelPairingInternal()
        val explicitLabel = label.trim()
        val existing = findPairedHost(link.address.serverId)
        val effectiveLabel = explicitLabel
            .ifBlank { existing?.label.orEmpty() }
            .ifBlank { link.name }
            .ifBlank { "Rex" }
        val effectiveIcon = icon ?: existing?.icon ?: inferHostIcon(effectiveLabel)
        _pairingUi.value = PairingUiState(
            link = link,
            label = effectiveLabel,
            icon = effectiveIcon,
            progress = PairingProgress.Connecting,
        )
        pairingJob = viewModelScope.launch {
            val active = try {
                // StartPairing spawns a Go goroutine immediately; run under NonCancellable so a
                // concurrent cancel never discards the returned handle before we can cancel it.
                withContext(Dispatchers.IO + NonCancellable) { pairedTunnelBox.startPairing(link) }
            } catch (e: Exception) {
                if (currentCoroutineContext().isActive) {
                    _pairingUi.value = _pairingUi.value?.copy(
                        progress = PairingProgress.Failed(reason = "", detail = e.message ?: "Pairing failed"),
                    )
                }
                return@launch
            }
            if (!currentCoroutineContext().isActive) {
                active.cancel()
                return@launch
            }
            activePairing = active
            val outcome = active.progress.first { step ->
                val cur = _pairingUi.value ?: return@first true
                _pairingUi.value = cur.copy(progress = step)
                step !is PairingProgress.Connecting && step !is PairingProgress.Waiting
            }
            activePairing = null
            if (outcome is PairingProgress.Allowed) {
                val cur = _pairingUi.value ?: return@launch
                val currentExisting = findPairedHost(link.address.serverId)
                val hostId = currentExisting?.id ?: HostStore.newId()
                // Re-pairing an explicitly disconnected host should bring it back online.
                store.setMonitoringEnabled(hostId, true)
                saveHost(
                    SavedHost(
                        id = hostId,
                        label = cur.label,
                        host = Endpoint.PAIRING_HOST,
                        port = Endpoint.PAIRING_PORT,
                        plaintext = true,
                        viaTailscale = false,
                        viaPairing = true,
                        pairingAddress = outcome.address,
                        pairingClientKey = outcome.clientKey,
                        icon = cur.icon,
                    ),
                )
            }
        }
    }

    fun dismissPairing() {
        cancelPairingInternal()
        _pairingUi.value = null
    }

    private fun cancelPairingInternal() {
        pairingJob?.cancel()
        pairingJob = null
        val active = activePairing
        activePairing = null
        active?.cancel()
    }

    private fun persistUpdatedPairingAddress(c: HostConnection, newAddress: String) {
        viewModelScope.launch {
            initialVaultLoad.await()
            if (!connections.isCurrent(c)) return@launch
            val (ok, snapshot) = withContext(storeIo) {
                store.updatePairingAddress(c.target.id, newAddress) to store.list()
            }
            if (ok) hosts.value = snapshot
        }
    }

    private fun inferHostIcon(name: String): HostIcon {
        val lower = name.lowercase()
        return when {
            "macbook" in lower -> HostIcon.MacBook
            "studio" in lower -> HostIcon.MacStudio
            "mini" in lower -> HostIcon.MacMini
            else -> HostIcon.Desktop
        }
    }

    private fun stopConnection(hostId: String, clearAlerts: Boolean = true) {
        val c = connections[hostId] ?: return
        val terminalRetired = if (selectedHostId == hostId) {
            invalidateTerminal(nextHostId = null, nextPocket = PocketState())
        } else {
            null
        }
        connections.remove(c, terminalRetired)
        clipboardReadGate.clearHost(hostId)
        if (pendingTabCloseFlow.value?.undoable?.hostId == hostId) {
            pendingTabCloseJob?.cancel()
            pendingTabCloseJob = null
        }
        pendingTabCloseFlow.update { it?.without { t -> t.hostId == hostId } }
        if (_clipboardReadPrompt.value?.scope?.hostId == hostId) _clipboardReadPrompt.value = null
        if (clearAlerts) {
            activityReadStampsFlow.update { stamps ->
                if (stamps.keys.none { it.hostId == hostId }) {
                    stamps
                } else {
                    stamps.filterKeys { it.hostId != hostId }
                }
            }
            Alerts.clearHost(getApplication(), hostId)
        }
    }

    private fun sameAlertInputs(a: AlertInputs, b: AlertInputs): Boolean {
        if (a.visible != b.visible ||
            a.showingThisHost != b.showingThisHost ||
            a.alertOnFinished != b.alertOnFinished
        ) {
            return false
        }
        val sa = a.state
        val sb = b.state
        val live = sa.phase == Phase.Live
        if (live != (sb.phase == Phase.Live)) return false
        if (!live) return true
        if ((if (a.showingThisHost) shownPane(sa) else null) !=
            (if (b.showingThisHost) shownPane(sb) else null)
        ) {
            return false
        }
        if (sa.blockStatus != sb.blockStatus || sa.statusKnown != sb.statusKnown) return false
        if (sa.sessions !== sb.sessions &&
            (
                sa.sessions.size != sb.sessions.size ||
                    sa.sessions.indices.any { sa.sessions[it].id != sb.sessions[it].id }
                )
        ) {
            return false
        }
        if (sa.views !== sb.views &&
            (
                sa.views.keys != sb.views.keys ||
                    sa.views.values.collectBlockIds() != sb.views.values.collectBlockIds()
                )
        ) {
            return false
        }
        return true
    }
}

private data class AlertInputs(
    val state: PocketState,
    val showingThisHost: Boolean,
    val visible: Boolean,
    val alertOnFinished: Boolean,
)

private fun Collection<me.leaver.rexpocket.core.SessionView>.collectBlockIds(): HashSet<String> =
    HashSet<String>().also { ids -> forEach { v -> v.forEachBlock { ids.add(it.id) } } }

private fun SavedHost.endpoint(): Endpoint = if (viaPairing) {
    Endpoint(
        host = label.ifBlank { Endpoint.PAIRING_HOST },
        port = Endpoint.PAIRING_PORT,
        plaintext = true,
        viaPairing = true,
    )
} else {
    Endpoint(host, port, plaintext, sshUser = sshUser.takeIf { it.isNotBlank() })
}

/**
 * Runs a session's teardown after whatever started it is gone. The disown it waits for is one
 * round trip with a time limit, so nothing here outlives the process by more than that.
 */
private val teardown = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val storeIo = Dispatchers.IO.limitedParallelism(1)

// Written and read by Activity ViewModels on Main. A new Activity may be opened while
// the old Activity's non-cancellable socket and embedded tailnet cleanup is still running.
// Separate connection teardown from embedded tailnet teardown so direct LAN hosts do not wait
// on the prior Activity's tailnet shutdown.
private var activityConnectionsTeardown: Job? = null
private var activityTailnetTeardown: Job? = null

/** How long an open terminal stream and pane claim stay warm after switching away from the app. */
private const val BACKGROUND_TERMINAL_GRACE_MS = 60_000L

/** Undo window before a tab closed from Home sends its destructive close RPC. */
private const val UNDO_TAB_CLOSE_MS = 3_000L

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
