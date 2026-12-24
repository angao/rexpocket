package me.leaver.rexpocket.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import me.leaver.rexpocket.core.KeyBarCodec
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.defaultKeyBarItems
import me.leaver.rexpocket.core.forEachObject
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import kotlin.enums.enumEntries

/** Visual icon for a saved host, shown in the home list, settings, and session switcher. */
enum class HostIcon {
    Globe,
    Cloud,
    Server,
    MacBook,
    MacMini,
    MacStudio,
    Desktop;

    companion object {
        fun fromName(name: String?): HostIcon =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Desktop
    }
}

data class SavedHost(
    val id: String,
    val label: String,
    val host: String,
    val port: Int,
    val plaintext: Boolean,
    /** Reach this host through the built-in Tailscale node instead of the phone's network. */
    val viaTailscale: Boolean = false,
    /** The SSH account when Rex is reached over SSH, empty when Rex listens on a port. */
    val sshUser: String = "",
    /** The `SHA256:...` the person confirmed, empty until the first connection asks. */
    val sshHostKey: String = "",
    /** True when this host is reached over Rex Pairing, even if its credentials are unavailable. */
    val viaPairing: Boolean = false,
    /** Rex pairing address (`rx...`, embeds WireGuard PSK and server keys), empty unless paired. */
    val pairingAddress: String = "",
    /** Persistent WireGuard private key (`privkey:...`) identifying this phone to the paired host. */
    val pairingClientKey: String = "",
    val icon: HostIcon = HostIcon.Desktop,
) {
    val viaSsh: Boolean get() = sshUser.isNotBlank()
    val hasPairingCredentials: Boolean get() = viaPairing && pairingAddress.isNotBlank() && pairingClientKey.isNotBlank()

    override fun toString(): String =
        "SavedHost(id=$id, label=$label, host=$host, port=$port, plaintext=$plaintext, " +
            "viaTailscale=$viaTailscale, sshUser=$sshUser, sshHostKey=$sshHostKey, viaPairing=$viaPairing, icon=$icon)"
}

/** The app's SSH private key stored encrypted in [HostStore], shared across SSH hosts. */
data class SavedSshKey(
    val label: String,
    val privateKey: String,
    val passphrase: String = "",
) {
    override fun toString(): String =
        "SavedSshKey(label=$label, privateKey=${if (privateKey.isEmpty()) "" else "[REDACTED]"}, " +
            "passphrase=${if (passphrase.isEmpty()) "" else "[REDACTED]"})"
}

/** Settings for reaching tailnet hosts: built-in tsnet node (and its name) or the phone's Tailscale app. */
data class TailscaleSettings(
    val mode: TailscaleMode = TailscaleMode.BuiltIn,
    val enabled: Boolean = false,
    val hostname: String = "",
    val controlUrl: String = "",
)

/** User-defined shortcut snippet sent to the active terminal pane. */
data class QuickCommand(
    val id: String,
    val label: String,
    val command: String,
    val submit: Boolean = true,
) {
    companion object {
        fun defaultLabel(command: String): String =
            command.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() }.orEmpty()
    }
}

enum class DesignMode { System, Light, Dark }

enum class TerminalThemePreset {
    Auto,
    SlateDark,
    Dracula,
}

/** Whether remote programs may read the device clipboard via OSC 52 / OSC 5522. */
enum class ClipboardReadPolicy { Off, Ask, Always }

enum class TerminalCursorStyle {
    Block,
    Bar,
    Underline,
}

data class TerminalCursorSettings(
    val style: TerminalCursorStyle = TerminalCursorStyle.Block,
    val blink: Boolean = false,
    val forceStyle: Boolean = false,
)

class HostStore internal constructor(
    private val prefs: SharedPreferences,
    private val statePrefs: SharedPreferences,
    private val sealSecret: (String) -> String?,
    private val openSecret: (String) -> SecretBox.OpenResult,
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences("rexpocket", Context.MODE_PRIVATE),
        statePrefs = context.applicationContext.getSharedPreferences("rexpocket_state", Context.MODE_PRIVATE),
        secrets = SecretBox(),
    )

    private constructor(prefs: SharedPreferences, statePrefs: SharedPreferences, secrets: SecretBox) : this(
        prefs = prefs,
        statePrefs = statePrefs,
        sealSecret = secrets::seal,
        openSecret = secrets::openResult,
    )
    private sealed interface VaultState<out T> {
        data object Unloaded : VaultState<Nothing>
        data class Ready<T>(val value: T) : VaultState<T>
        data class Partial(val transientIds: Set<String>) : VaultState<Nothing>
        data object Corrupt : VaultState<Nothing>
    }

    private val lock = Any()
    private var hostsState: VaultState<List<SavedHost>> = VaultState.Unloaded
    private var sshKeyState: VaultState<SavedSshKey?> = VaultState.Unloaded
    private val cachedSessionsByHost = HashMap<String, List<ListedSession>>()

    private inline fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
    }

    private inline fun editState(block: SharedPreferences.Editor.() -> Unit) {
        statePrefs.edit().apply(block).apply()
    }

    private inline fun <reified E : Enum<E>> getEnum(key: String, default: E): E {
        val saved = prefs.getString(key, null) ?: return default
        return enumEntries<E>().firstOrNull { it.name == saved } ?: default
    }

    private fun parseJsonArray(key: String, raw: String): JSONArray? = try {
        JSONArray(raw)
    } catch (_: JSONException) {
        Log.e(TAG, "Corrupt JSON for $key (length=${raw.length})")
        null
    }

    private fun parseJsonObject(key: String, raw: String): JSONObject? = try {
        JSONObject(raw)
    } catch (_: JSONException) {
        Log.e(TAG, "Corrupt JSON for $key (length=${raw.length})")
        null
    }

    private fun readJsonArray(key: String): JSONArray? =
        prefs.getString(key, null)?.let { parseJsonArray(key, it) }

    private fun indexById(arr: JSONArray): LinkedHashMap<String, JSONObject> =
        LinkedHashMap<String, JSONObject>(arr.length()).apply {
            arr.forEachObject { o ->
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@forEachObject
                put(id, o)
            }
        }

    private inline fun <T> writeJsonList(key: String, items: List<T>, encode: (T) -> JSONObject) {
        val arr = JSONArray()
        items.forEach { arr.put(encode(it)) }
        edit { putString(key, arr.toString()) }
    }

    fun list(): List<SavedHost> = synchronized(lock) { readHostsLocked() }

    /** True while either hosts or SSH key secrets have not yet reached a non-transient loaded state. */
    fun needsReload(): Boolean = synchronized(lock) {
        hostsState is VaultState.Unloaded ||
            hostsState is VaultState.Partial ||
            sshKeyState is VaultState.Unloaded ||
            sshKeyState is VaultState.Partial
    }

    fun upsert(host: SavedHost): Boolean = synchronized(lock) {
        val priorTransient = (hostsState as? VaultState.Partial)?.transientIds.orEmpty()
        val current = readHostsLocked()
        if (hostsState is VaultState.Corrupt) return false
        val existing = current.firstOrNull { it.id == host.id }
        // Preserve already-stored pairing credentials when an editor submits a stale snapshot read
        // during transient Keystore unavailability (or before a background relay rotation landed).
        val merged = if (existing != null && host.viaPairing) {
            val sameKey = host.pairingClientKey.isEmpty() || host.pairingClientKey == existing.pairingClientKey
            val keepAddr = if (existing.pairingAddress.isNotEmpty() &&
                (host.pairingAddress.isEmpty() || (existing.viaPairing && sameKey))
            ) {
                existing.pairingAddress
            } else {
                host.pairingAddress
            }
            host.copy(
                pairingAddress = keepAddr,
                pairingClientKey = host.pairingClientKey.ifEmpty { existing.pairingClientKey },
            )
        } else {
            host
        }
        val next = if (existing != null) {
            current.map { if (it.id == merged.id) merged else it }
        } else {
            current + merged
        }
        val preserve = if (merged.id in priorTransient &&
            (merged.pairingAddress.isEmpty() || merged.pairingClientKey.isEmpty())
        ) setOf(merged.id) else emptySet()
        writeHostsLocked(
            hosts = next,
            priorById = current.associateBy { it.id },
            preserveTransientIds = preserve,
        )
    }

    /** Updates the stored `rx...` pairing address for [hostId] when the server rotates relays. */
    fun updatePairingAddress(hostId: String, newAddress: String): Boolean = synchronized(lock) {
        if (newAddress.isBlank()) return false
        val current = readHostsLocked()
        if (hostsState is VaultState.Corrupt) return false
        val existing = current.firstOrNull { it.id == hostId } ?: return false
        if (!existing.hasPairingCredentials || existing.pairingAddress == newAddress) return false
        val updated = existing.copy(pairingAddress = newAddress)
        writeHostsLocked(
            hosts = current.map { if (it.id == hostId) updated else it },
            priorById = current.associateBy { it.id },
        )
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val current = readHostsLocked()
        if (hostsState is VaultState.Corrupt) return false
        if (!writeHostsLocked(current.filter { it.id != id }, current.associateBy { it.id })) return false
        editState { remove(lastKey(id)).remove(panesKey(id)).remove(sessionsKey(id)) }
        cachedSessionsByHost.remove(id)
        setMonitoringEnabled(id, true)
        true
    }

    /**
     * The session list this host had last time, so the picker can draw it while the connection is
     * still opening instead of showing an empty screen for a second.
     */
    fun cachedSessions(hostId: String): List<ListedSession> = synchronized(lock) {
        cachedSessionsByHost[hostId]?.let { return it }
        val raw = statePrefs.getString(sessionsKey(hostId), null)
        val arr = raw?.let { parseJsonArray(sessionsKey(hostId), it) }
        val parsed = if (arr == null) emptyList() else buildList(arr.length()) {
            arr.forEachObject { o ->
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@forEachObject
                add(ListedSession(id, o.optString("label")))
            }
        }
        cachedSessionsByHost[hostId] = parsed
        parsed
    }

    fun setCachedSessions(hostId: String, sessions: List<ListedSession>) = synchronized(lock) {
        val snapshot = sessions.toList()
        if (cachedSessionsByHost[hostId] == snapshot) return@synchronized
        cachedSessionsByHost[hostId] = snapshot
        val arr = JSONArray()
        snapshot.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label)) }
        editState { putString(sessionsKey(hostId), arr.toString()) }
    }

    fun lastSession(hostId: String): String? = statePrefs.getString(lastKey(hostId), null)

    /** Host the app should reconnect to when it starts again after being killed. */
    fun lastHost(): String? = statePrefs.getString(KEY_LAST_HOST, null)

    fun terminalWasOpen(): Boolean = statePrefs.getBoolean(KEY_TERMINAL_OPEN, true)

    fun setLastHost(id: String?, terminalOpen: Boolean) = editState {
        putBoolean(KEY_TERMINAL_OPEN, terminalOpen)
        if (id.isNullOrBlank()) remove(KEY_LAST_HOST) else putString(KEY_LAST_HOST, id)
    }

    /** All saved hosts are monitored by default. A manual disconnect survives restarts. */
    fun monitoringEnabled(id: String): Boolean = synchronized(lock) {
        id !in prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty()
    }

    fun setMonitoringEnabled(id: String, enabled: Boolean) = synchronized(lock) {
        val disabled = prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty().toMutableSet()
        val changed = if (enabled) disabled.remove(id) else disabled.add(id)
        if (changed) edit { putStringSet("monitoring_disabled", disabled) }
    }

    /** The pane the phone last showed in [sessionId], so reopening the session goes back to it. */
    fun lastPane(hostId: String, sessionId: String): String? = synchronized(lock) {
        panes(hostId).optString(sessionId).takeIf { it.isNotEmpty() }
    }

    /** Updates last session and last pane in one `statePrefs` write, skipping when unchanged. */
    fun setLastSessionAndPane(
        hostId: String,
        sessionId: String,
        blockId: String,
        alive: Collection<String>,
    ) = synchronized(lock) {
        val aliveSet = if (alive is Set<*>) alive else alive.toHashSet()
        val current = panes(hostId)
        val next = JSONObject()
        var panesChanged = false
        current.keys().forEach { key ->
            if (key in aliveSet) {
                val value = current.optString(key)
                if (value.isNotEmpty()) next.put(key, value) else panesChanged = true
            } else if (key != sessionId) {
                panesChanged = true
            }
        }
        if (current.optString(sessionId) != blockId) panesChanged = true
        next.put(sessionId, blockId)
        val normalizedSession = sessionId.ifBlank { null }
        val sessionChanged = statePrefs.getString(lastKey(hostId), null) != normalizedSession
        if (!sessionChanged && !panesChanged) return@synchronized
        editState {
            if (sessionChanged) {
                if (normalizedSession == null) remove(lastKey(hostId)) else putString(lastKey(hostId), normalizedSession)
            }
            if (panesChanged) putString(panesKey(hostId), next.toString())
        }
    }

    private fun panes(hostId: String): JSONObject =
        runCatching { JSONObject(statePrefs.getString(panesKey(hostId), null) ?: "{}") }.getOrElse { JSONObject() }

    fun tailscale(): TailscaleSettings = TailscaleSettings(
        mode = getEnum(KEY_TAILSCALE_MODE, TailscaleMode.BuiltIn),
        enabled = prefs.getBoolean(KEY_TAILSCALE_ENABLED, false),
        hostname = prefs.getString(KEY_TAILSCALE_HOSTNAME, "").orEmpty(),
        controlUrl = prefs.getString(KEY_TAILSCALE_CONTROL_URL, "").orEmpty(),
    )

    fun setTailscale(settings: TailscaleSettings) = edit {
        putString(KEY_TAILSCALE_MODE, settings.mode.name)
        putBoolean(KEY_TAILSCALE_ENABLED, settings.enabled)
        putString(KEY_TAILSCALE_HOSTNAME, settings.hostname.trim())
        putString(KEY_TAILSCALE_CONTROL_URL, settings.controlUrl)
    }

    /** Whether the app watches the open host in the background and alerts when a program needs you. */
    fun alerts(): Boolean = prefs.getBoolean(KEY_ALERTS, false)
    fun setAlerts(on: Boolean) = edit { putBoolean(KEY_ALERTS, on) }

    /** Whether background alerts also fire when a working pane finishes and enters done or idle. */
    fun alertOnFinished(): Boolean = prefs.getBoolean(KEY_ALERT_ON_FINISHED, false)
    fun setAlertOnFinished(on: Boolean) = edit { putBoolean(KEY_ALERT_ON_FINISHED, on) }

    fun clipboardReadPolicy(): ClipboardReadPolicy = getEnum(KEY_CLIPBOARD_READ, ClipboardReadPolicy.Ask)
    fun setClipboardReadPolicy(policy: ClipboardReadPolicy) = edit { putString(KEY_CLIPBOARD_READ, policy.name) }

    fun keyboardDoubleTap(): Boolean = prefs.getBoolean(KEY_KEYBOARD_DOUBLE_TAP, false)
    fun setKeyboardDoubleTap(enabled: Boolean) = edit { putBoolean(KEY_KEYBOARD_DOUBLE_TAP, enabled) }

    fun designMode(): DesignMode = getEnum(KEY_DESIGN_MODE, DesignMode.System)
    fun setDesignMode(mode: DesignMode) = edit { putString(KEY_DESIGN_MODE, mode.name) }

    fun terminalThemePreset(): TerminalThemePreset = getEnum(KEY_THEME_PRESET, TerminalThemePreset.Auto)
    fun setTerminalThemePreset(preset: TerminalThemePreset) = edit { putString(KEY_THEME_PRESET, preset.name) }

    fun terminalCursor(): TerminalCursorSettings = TerminalCursorSettings(
        style = getEnum(KEY_CURSOR_STYLE, TerminalCursorStyle.Block),
        blink = prefs.getBoolean(KEY_CURSOR_BLINK, false),
        forceStyle = prefs.getBoolean(KEY_CURSOR_FORCE_STYLE, false),
    )

    fun setTerminalCursor(settings: TerminalCursorSettings) = edit {
        putString(KEY_CURSOR_STYLE, settings.style.name)
        putBoolean(KEY_CURSOR_BLINK, settings.blink)
        putBoolean(KEY_CURSOR_FORCE_STYLE, settings.forceStyle)
    }

    /**
     * Whether the key bar stays on screen with a keyboard attached. Off by default: the bar is the
     * screen keyboard's, and a desk keyboard already has every key on it.
     */
    fun keyBarAlways(): Boolean = prefs.getBoolean(KEY_KEY_BAR, false)
    fun setKeyBarAlways(on: Boolean) = edit { putBoolean(KEY_KEY_BAR, on) }

    /** Ordered list of keys shown in the center capsule of the key bar. */
    fun keyBarItems(): List<KeyBarItem> =
        prefs.getString(KEY_KEY_BAR_ITEMS, null)?.let { KeyBarCodec.decode(it) } ?: defaultKeyBarItems()

    fun setKeyBarItems(items: List<KeyBarItem>) = edit { putString(KEY_KEY_BAR_ITEMS, KeyBarCodec.encode(items)) }

    fun resetKeyBarItems() = edit { remove(KEY_KEY_BAR_ITEMS) }

    /** Whether the tablet side host list is collapsed while a terminal pane is open. */
    fun sidebarCollapsed(): Boolean = prefs.getBoolean(KEY_SIDEBAR_COLLAPSED, false)
    fun setSidebarCollapsed(collapsed: Boolean) = edit { putBoolean(KEY_SIDEBAR_COLLAPSED, collapsed) }

    /** User-resized tablet sidebar width in dp, or null to use the adaptive default. */
    fun sidebarWidthDp(): Float? =
        prefs.getFloat(KEY_SIDEBAR_WIDTH_DP, -1f).takeIf { it.isFinite() && it > 0f }

    fun setSidebarWidthDp(widthDp: Float?) = edit {
        if (widthDp == null || !widthDp.isFinite() || widthDp <= 0f) remove(KEY_SIDEBAR_WIDTH_DP)
        else putFloat(KEY_SIDEBAR_WIDTH_DP, widthDp)
    }

    fun fontSizeSp(): Float = clampFontSizeSp(prefs.getFloat(KEY_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP))

    fun setFontSizeSp(sp: Float) = edit { putFloat(KEY_FONT_SIZE_SP, clampFontSizeSp(sp)) }

    fun terminalFont(): String = prefs.getString("terminal_font", null) ?: SYSTEM_FONT

    fun setTerminalFont(id: String) = edit { putString("terminal_font", id) }

    fun quickCommands(): List<QuickCommand> {
        val arr = readJsonArray(KEY_QUICK_COMMANDS) ?: return emptyList()
        return buildList(arr.length()) {
            arr.forEachObject { o ->
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@forEachObject
                val command = o.optString("command").takeIf { it.isNotBlank() } ?: return@forEachObject
                val label = o.optString("label").trim().ifEmpty { QuickCommand.defaultLabel(command) }
                add(QuickCommand(id = id, label = label, command = command, submit = o.optBoolean("submit", true)))
            }
        }
    }

    fun setQuickCommands(commands: List<QuickCommand>) = writeJsonList(KEY_QUICK_COMMANDS, commands) { cmd ->
        JSONObject().put("id", cmd.id).put("label", cmd.label).put("command", cmd.command).put("submit", cmd.submit)
    }

    fun sshKey(): SavedSshKey? = synchronized(lock) {
        when (val st = sshKeyState) {
            is VaultState.Ready -> return st.value
            VaultState.Corrupt -> return null
            VaultState.Unloaded, is VaultState.Partial -> Unit
        }
        val raw = prefs.getString(KEY_SSH_KEY, null) ?: run {
            sshKeyState = VaultState.Ready(null)
            return null
        }
        val obj = parseJsonObject(KEY_SSH_KEY, raw) ?: run {
            sshKeyState = VaultState.Corrupt
            return null
        }
        val privateKey = openSshSecret(obj.optString("privateKey", "")) ?: return null
        if (privateKey.isBlank()) {
            sshKeyState = VaultState.Ready(null)
            return null
        }
        val passphrase = openSshSecret(obj.optString("passphrase", "")) ?: return null
        val decoded = SavedSshKey(
            label = obj.optString("label", "").trim().ifBlank { "SSH" },
            privateKey = privateKey,
            passphrase = passphrase,
        )
        sshKeyState = VaultState.Ready(decoded)
        decoded
    }

    private fun openSshSecret(encoded: String): String? = when (val result = openSecret(encoded)) {
        is SecretBox.OpenResult.Ok -> result.plain
        SecretBox.OpenResult.BadKey -> ""
        SecretBox.OpenResult.Transient -> {
            sshKeyState = VaultState.Unloaded
            null
        }
    }

    private fun sealSshSecret(value: String, priorValue: String?, oldSealed: String, allowEmpty: Boolean, fieldName: String): String? =
        when {
            allowEmpty && value.isEmpty() -> ""
            priorValue == value && oldSealed.isNotEmpty() -> oldSealed
            else -> sealSecret(value) ?: run {
                Log.e(TAG, "Could not seal $fieldName; keeping previous SSH key")
                null
            }
        }

    /**
     * Stores [key] (sealing private key and passphrase) or removes it when `null`.
     * Returns `false` if sealing fails, [key] has a blank private key, or corrupt JSON / a
     * transient Keystore error blocks safe overwrite.
     */
    fun setSshKey(key: SavedSshKey?): Boolean = synchronized(lock) {
        if (sshKeyState is VaultState.Corrupt) {
            Log.e(TAG, "Refusing to overwrite corrupt $KEY_SSH_KEY store")
            return false
        }
        val raw = prefs.getString(KEY_SSH_KEY, null)
        val existing = if (raw == null) {
            null
        } else {
            parseJsonObject(KEY_SSH_KEY, raw) ?: run {
                sshKeyState = VaultState.Corrupt
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_SSH_KEY store")
                return false
            }
        }
        if (existing != null && sshKeyState !is VaultState.Ready) {
            if (openSecret(existing.optString("privateKey", "")) == SecretBox.OpenResult.Transient ||
                openSecret(existing.optString("passphrase", "")) == SecretBox.OpenResult.Transient
            ) {
                Log.e(TAG, "Refusing to overwrite $KEY_SSH_KEY while keystore is transiently unavailable")
                return false
            }
        }
        if (key == null) {
            sshKeyState = VaultState.Ready(null)
            edit { remove(KEY_SSH_KEY) }
            return true
        }
        if (key.privateKey.isBlank()) return false
        val prior = (sshKeyState as? VaultState.Ready)?.value
        val sealedKey = sealSshSecret(
            value = key.privateKey,
            priorValue = prior?.privateKey,
            oldSealed = existing?.optString("privateKey", "").orEmpty(),
            allowEmpty = false,
            fieldName = "privateKey",
        ) ?: return false
        val sealedPass = sealSshSecret(
            value = key.passphrase,
            priorValue = prior?.passphrase,
            oldSealed = existing?.optString("passphrase", "").orEmpty(),
            allowEmpty = true,
            fieldName = "passphrase",
        ) ?: return false
        val json = JSONObject()
            .put("label", key.label)
            .put("privateKey", sealedKey)
            .put("passphrase", sealedPass)
            .toString()
        sshKeyState = VaultState.Ready(key)
        edit { putString(KEY_SSH_KEY, json) }
        true
    }

    /** Caller holds [lock]. */
    private fun readHostsLocked(): List<SavedHost> {
        when (val st = hostsState) {
            is VaultState.Ready -> return st.value
            VaultState.Corrupt -> return emptyList()
            VaultState.Unloaded, is VaultState.Partial -> Unit
        }
        val raw = prefs.getString(KEY_HOSTS, null) ?: run {
            hostsState = VaultState.Ready(emptyList())
            return emptyList()
        }
        val arr = parseJsonArray(KEY_HOSTS, raw) ?: run {
            hostsState = VaultState.Corrupt
            return emptyList()
        }
        val nextTransient = HashSet<String>()
        val decoded = buildList {
            arr.forEachObject { o ->
                val id = o.optString("id")
                val host = o.optString("host")
                if (id.isBlank() || host.isBlank()) return@forEachObject
                fun openField(field: String): String = when (val result = openSecret(o.optString(field, ""))) {
                    is SecretBox.OpenResult.Ok -> result.plain
                    SecretBox.OpenResult.BadKey -> ""
                    SecretBox.OpenResult.Transient -> {
                        nextTransient += id
                        ""
                    }
                }
                val pairingAddr = openField("pairingAddress")
                val pairingKey = openField("pairingClientKey")
                add(
                    SavedHost(
                        id = id,
                        label = o.optString("label"),
                        host = host,
                        port = o.optInt("port", 7297),
                        plaintext = o.optBoolean("plaintext", true),
                        viaTailscale = o.optBoolean("viaTailscale", false),
                        sshUser = o.optString("sshUser", ""),
                        sshHostKey = o.optString("sshHostKey", ""),
                        viaPairing = o.optBoolean("viaPairing", false),
                        pairingAddress = pairingAddr,
                        pairingClientKey = pairingKey,
                        icon = HostIcon.fromName(o.optString("icon", "")),
                    ),
                )
            }
        }
        hostsState = if (nextTransient.isEmpty()) VaultState.Ready(decoded) else VaultState.Partial(nextTransient)
        return decoded
    }

    /** Caller holds [lock]. */
    private fun writeHostsLocked(
        hosts: List<SavedHost>,
        priorById: Map<String, SavedHost>,
        preserveTransientIds: Set<String> = emptySet(),
    ): Boolean {
        if (hostsState is VaultState.Corrupt) {
            Log.e(TAG, "Refusing to overwrite corrupt $KEY_HOSTS store")
            return false
        }
        val rawExisting = prefs.getString(KEY_HOSTS, null)
        val existingRaw = if (rawExisting == null) {
            LinkedHashMap()
        } else {
            val parsed = parseJsonArray(KEY_HOSTS, rawExisting) ?: run {
                hostsState = VaultState.Corrupt
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_HOSTS store")
                return false
            }
            indexById(parsed)
        }
        val knownTransient = (hostsState as? VaultState.Partial)?.transientIds.orEmpty()
        val arr = JSONArray()
        val nextTransient = HashSet<String>()
        for (h in hosts) {
            val prior = priorById[h.id]
            fun sealField(field: String, value: String, priorValue: String?): String? {
                val oldSealed = existingRaw[h.id]?.optString(field, "").orEmpty()
                return when {
                    value.isEmpty() -> {
                        val keepTransient = oldSealed.isNotEmpty() && (
                            h.id in knownTransient ||
                                h.id in preserveTransientIds ||
                                openSecret(oldSealed) == SecretBox.OpenResult.Transient
                            )
                        if (keepTransient) {
                            nextTransient += h.id
                            oldSealed
                        } else {
                            ""
                        }
                    }
                    priorValue != null && priorValue == value && oldSealed.isNotEmpty() -> oldSealed
                    else -> sealSecret(value) ?: run {
                        Log.e(TAG, "Could not seal $field for host ${h.id}; keeping previous stored hosts")
                        null
                    }
                }
            }
            val sealedPairingAddr = sealField("pairingAddress", h.pairingAddress, prior?.pairingAddress) ?: return false
            val sealedPairingKey = sealField("pairingClientKey", h.pairingClientKey, prior?.pairingClientKey) ?: return false
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("label", h.label)
                    .put("host", h.host)
                    .put("port", h.port)
                    .put("plaintext", h.plaintext)
                    .put("viaTailscale", h.viaTailscale)
                    .put("sshUser", h.sshUser)
                    .put("sshHostKey", h.sshHostKey)
                    .put("viaPairing", h.viaPairing)
                    .put("pairingAddress", sealedPairingAddr)
                    .put("pairingClientKey", sealedPairingKey)
                    .put("icon", h.icon.name),
            )
        }
        hostsState = if (nextTransient.isEmpty()) VaultState.Ready(hosts.toList()) else VaultState.Partial(nextTransient)
        edit { putString(KEY_HOSTS, arr.toString()) }
        return true
    }

    companion object {
        private const val TAG = "HostStore"
        private val storeLock = Any()
        private var processStore: HostStore? = null

        internal fun shared(context: Context): HostStore =
            synchronized(storeLock) { processStore ?: HostStore(context.applicationContext).also { processStore = it } }
        private const val KEY_HOSTS = "hosts"
        private const val KEY_SSH_KEY = "ssh_key"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_TERMINAL_OPEN = "terminal_open"
        private const val KEY_FONT_SIZE_SP = "terminal_font_size_sp"
        private const val KEY_QUICK_COMMANDS = "quick_commands"
        private const val KEY_ALERTS = "background_alerts"
        private const val KEY_ALERT_ON_FINISHED = "background_alerts_on_finished"
        private const val KEY_CLIPBOARD_READ = "clipboard_read_policy"
        private const val KEY_KEYBOARD_DOUBLE_TAP = "keyboard_double_tap"
        private const val KEY_DESIGN_MODE = "design_mode"
        private const val KEY_THEME_PRESET = "terminal_theme_preset"
        private const val KEY_CURSOR_STYLE = "terminal_cursor_style"
        private const val KEY_CURSOR_BLINK = "terminal_cursor_blink"
        private const val KEY_CURSOR_FORCE_STYLE = "terminal_cursor_force_style"
        private const val KEY_KEY_BAR = "key_bar_always"
        private const val KEY_KEY_BAR_ITEMS = "key_bar_items"
        private const val KEY_SIDEBAR_COLLAPSED = "sidebar_collapsed"
        private const val KEY_SIDEBAR_WIDTH_DP = "sidebar_width_dp"
        private const val KEY_TAILSCALE_MODE = "tailscale_mode"
        private const val KEY_TAILSCALE_ENABLED = "tailscale_enabled"
        private const val KEY_TAILSCALE_HOSTNAME = "tailscale_hostname"
        private const val KEY_TAILSCALE_CONTROL_URL = "tailscale_control_url"
        fun newId(): String = UUID.randomUUID().toString()
        private fun lastKey(id: String) = "last:$id"
        private fun panesKey(id: String) = "panes:$id"
        private fun sessionsKey(id: String) = "sessions:$id"
    }
}
