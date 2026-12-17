package me.leaver.rexpocket.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import me.leaver.rexpocket.core.KeyBarCodec
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.defaultKeyBarItems
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    val sshPassword: String = "",
    /** References a [SavedSshKey] by id when this host uses a key from the key library. */
    val sshKeyId: String = "",
    val sshPrivateKey: String = "",
    val sshPassphrase: String = "",
    /** The `SHA256:...` the person confirmed, empty until the first connection asks. */
    val sshHostKey: String = "",
    val icon: HostIcon = HostIcon.Desktop,
) {
    val viaSsh: Boolean get() = sshUser.isNotBlank()

    override fun toString(): String =
        "SavedHost(id=$id, label=$label, host=$host, port=$port, plaintext=$plaintext, " +
            "viaTailscale=$viaTailscale, sshUser=$sshUser, sshPassword=${if (sshPassword.isEmpty()) "" else "[REDACTED]"}, " +
            "sshKeyId=$sshKeyId, sshPrivateKey=${if (sshPrivateKey.isEmpty()) "" else "[REDACTED]"}, " +
            "sshPassphrase=${if (sshPassphrase.isEmpty()) "" else "[REDACTED]"}, " +
            "sshHostKey=$sshHostKey, icon=$icon)"
}

/** A reusable SSH private key stored encrypted in [HostStore], shared across any number of hosts. */
data class SavedSshKey(
    val id: String,
    val label: String,
    val privateKey: String,
    val passphrase: String = "",
) {
    override fun toString(): String =
        "SavedSshKey(id=$id, label=$label, privateKey=${if (privateKey.isEmpty()) "" else "[REDACTED]"}, " +
            "passphrase=${if (passphrase.isEmpty()) "" else "[REDACTED]"})"
}

/** Settings for reaching tailnet hosts: built-in tsnet node (and its name) or the phone's Tailscale app. */
data class TailscaleSettings(
    val mode: TailscaleMode = TailscaleMode.BuiltIn,
    val enabled: Boolean = false,
    val hostname: String = "",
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
    // Lock ordering: writeLock -> cacheLock; sessionsLock -> migrationLock; monitoringLock is independent.
    // Keystore IPC (secrets.seal/openResult) never runs under cacheLock so readers never block on it.
    private val cacheLock = Any()
    private val writeLock = Any()
    private val migrationLock = Any()
    private val monitoringLock = Any()
    private val sessionsLock = Any()
    @Volatile private var cachedHosts: List<SavedHost>? = null
    @Volatile private var cachedSshKeys: List<SavedSshKey>? = null
    private var hostsVersion = 0L
    private var sshKeysVersion = 0L
    private var corruptHosts = false
    private var corruptSshKeys = false
    private val unopenedHostFields = HashMap<String, MutableSet<String>>()
    private val unopenedSshKeyIds = HashSet<String>()
    private val cachedSessionsByHost = ConcurrentHashMap<String, List<ListedSession>>()
    @Volatile private var stateMigrated = false

    private inline fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
    }

    private inline fun editState(block: SharedPreferences.Editor.() -> Unit) {
        ensureStateMigrated()
        statePrefs.edit().apply(block).apply()
    }

    /** Copies volatile UI state keys out of the main preferences file once, atomically committing before cleanup. */
    internal fun ensureStateMigrated() {
        if (stateMigrated) return
        synchronized(migrationLock) {
            if (stateMigrated) return
            if (!statePrefs.getBoolean(KEY_STATE_MIGRATED, false)) {
                val stateEditor = statePrefs.edit()
                val legacyEditor = prefs.edit()
                var anyLegacy = false
                for ((key, value) in prefs.all) {
                    val isState = key == KEY_LAST_HOST || key == KEY_TERMINAL_OPEN ||
                        key.startsWith("sessions:") || key.startsWith("last:") || key.startsWith("panes:")
                    if (!isState) continue
                    anyLegacy = true
                    if (!statePrefs.contains(key)) {
                        when (value) {
                            is String -> stateEditor.putString(key, value)
                            is Boolean -> stateEditor.putBoolean(key, value)
                        }
                    }
                    legacyEditor.remove(key)
                }
                stateEditor.putBoolean(KEY_STATE_MIGRATED, true)
                if (!anyLegacy) {
                    stateEditor.apply()
                    stateMigrated = true
                } else {
                    if (stateEditor.commit()) legacyEditor.apply()
                    // Avoid repeating blocking prefs.all + commit() on every state touch if storage is full;
                    // KEY_STATE_MIGRATED stays false so migration is retried on the next process start.
                    stateMigrated = true
                }
                return
            }
            stateMigrated = true
        }
    }

    private fun readStateString(key: String): String? {
        ensureStateMigrated()
        return statePrefs.getString(key, null)
    }

    private fun readStateBoolean(key: String, default: Boolean): Boolean {
        ensureStateMigrated()
        return statePrefs.getBoolean(key, default)
    }

    private inline fun <reified E : Enum<E>> getEnum(key: String, default: E): E {
        val saved = prefs.getString(key, null) ?: return default
        return enumValues<E>().firstOrNull { it.name == saved } ?: default
    }

    private fun parseJsonArray(key: String, raw: String): JSONArray? = try {
        JSONArray(raw)
    } catch (_: JSONException) {
        Log.e(TAG, "Corrupt JSON for $key (length=${raw.length})")
        null
    }

    private fun readJsonArray(key: String): JSONArray? =
        prefs.getString(key, null)?.let { parseJsonArray(key, it) }

    private inline fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
        for (i in 0 until length()) optJSONObject(i)?.let(action)
    }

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

    fun list(): List<SavedHost> {
        cachedHosts?.let { return it }
        while (true) {
            val version = synchronized(cacheLock) {
                cachedHosts?.let { return it }
                hostsVersion
            }
            val raw = prefs.getString(KEY_HOSTS, null)
            val arr = if (raw == null) {
                JSONArray()
            } else {
                parseJsonArray(KEY_HOSTS, raw) ?: run {
                    synchronized(cacheLock) {
                        if (hostsVersion == version) corruptHosts = true
                    }
                    return emptyList()
                }
            }
            val nextUnopened = HashMap<String, MutableSet<String>>()
            var hadTransient = false
            val decoded = buildList {
                arr.forEachObject { o ->
                    val id = o.optString("id")
                    val host = o.optString("host")
                    if (id.isBlank() || host.isBlank()) return@forEachObject
                    fun openField(field: String): String {
                        val cipher = o.optString(field, "")
                        return when (val result = openSecret(cipher)) {
                            is SecretBox.OpenResult.Ok -> result.plain
                            SecretBox.OpenResult.BadKey -> {
                                nextUnopened.getOrPut(id) { HashSet() }.add(field)
                                ""
                            }
                            SecretBox.OpenResult.Transient -> {
                                hadTransient = true
                                nextUnopened.getOrPut(id) { HashSet() }.add(field)
                                ""
                            }
                        }
                    }
                    add(
                        SavedHost(
                            id = id,
                            label = o.optString("label"),
                            host = host,
                            port = o.optInt("port", 7297),
                            plaintext = o.optBoolean("plaintext", true),
                            viaTailscale = o.optBoolean("viaTailscale", false),
                            sshUser = o.optString("sshUser", ""),
                            sshPassword = openField("sshPassword"),
                            sshKeyId = o.optString("sshKeyId", ""),
                            sshPrivateKey = openField("sshPrivateKey"),
                            sshPassphrase = openField("sshPassphrase"),
                            sshHostKey = o.optString("sshHostKey", ""),
                            icon = HostIcon.fromName(o.optString("icon", "")),
                        ),
                    )
                }
            }
            synchronized(cacheLock) {
                cachedHosts?.let { return it }
                if (hostsVersion != version) continue
                corruptHosts = false
                unopenedHostFields.clear()
                unopenedHostFields.putAll(nextUnopened)
                // Cache decoded hosts (including permanent BadKey entries tracked in unopenedHostFields)
                // so we skip repeated JSON/Keystore IPC; retry on next read after transient keystore errors.
                if (!hadTransient) cachedHosts = decoded
                return decoded
            }
        }
    }

    fun upsert(host: SavedHost): Boolean = synchronized(writeLock) {
        val current = list()
        val next = if (current.any { it.id == host.id }) {
            current.map { if (it.id == host.id) host else it }
        } else {
            current + host
        }
        writeHostsLocked(next)
    }

    fun delete(id: String): Boolean {
        val removed = synchronized(writeLock) {
            writeHostsLocked(list().filter { it.id != id })
        }
        if (!removed) return false
        synchronized(sessionsLock) {
            synchronized(migrationLock) {
                // Remove legacy keys before statePrefs under migrationLock so ensureStateMigrated() cannot resurrect them.
                prefs.edit().remove(lastKey(id)).remove(panesKey(id)).remove(sessionsKey(id)).apply()
                statePrefs.edit().remove(lastKey(id)).remove(panesKey(id)).remove(sessionsKey(id)).apply()
                cachedSessionsByHost.remove(id)
            }
        }
        setMonitoringEnabled(id, true)
        return true
    }

    /**
     * The session list this host had last time, so the picker can draw it while the connection is
     * still opening instead of showing an empty screen for a second.
     */
    fun cachedSessions(hostId: String): List<ListedSession> {
        cachedSessionsByHost[hostId]?.let { return it }
        return synchronized(sessionsLock) {
            cachedSessionsByHost[hostId]?.let { return it }
            val raw = readStateString(sessionsKey(hostId))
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
    }

    fun setCachedSessions(hostId: String, sessions: List<ListedSession>) {
        val snapshot = sessions.toList()
        if (cachedSessionsByHost[hostId] == snapshot) return
        synchronized(sessionsLock) {
            if (cachedSessionsByHost[hostId] == snapshot) return
            cachedSessionsByHost[hostId] = snapshot
            val arr = JSONArray()
            snapshot.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label)) }
            editState { putString(sessionsKey(hostId), arr.toString()) }
        }
    }

    fun lastSession(hostId: String): String? = readStateString(lastKey(hostId))

    fun setLastSession(hostId: String, sessionId: String?) = editState {
        if (sessionId.isNullOrBlank()) remove(lastKey(hostId)) else putString(lastKey(hostId), sessionId)
    }

    /** Host the app should reconnect to when it starts again after being killed. */
    fun lastHost(): String? = readStateString(KEY_LAST_HOST)

    // Older installs only stored the host and always tried to reopen its terminal.
    fun terminalWasOpen(): Boolean = readStateBoolean(KEY_TERMINAL_OPEN, true)

    fun setLastHost(id: String?, terminalOpen: Boolean) = editState {
        putBoolean(KEY_TERMINAL_OPEN, terminalOpen)
        if (id.isNullOrBlank()) remove(KEY_LAST_HOST) else putString(KEY_LAST_HOST, id)
    }

    /** All saved hosts are monitored by default. A manual disconnect survives restarts. */
    fun monitoringEnabled(id: String): Boolean = synchronized(monitoringLock) {
        id !in prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty()
    }

    fun setMonitoringEnabled(id: String, enabled: Boolean) = synchronized(monitoringLock) {
        val disabled = prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty().toMutableSet()
        if (enabled) disabled.remove(id) else disabled.add(id)
        edit { putStringSet("monitoring_disabled", disabled) }
    }

    /** The pane the phone last showed in [sessionId], so reopening the session goes back to it. */
    fun lastPane(hostId: String, sessionId: String): String? =
        panes(hostId).optString(sessionId).takeIf { it.isNotEmpty() }

    /**
     * Remembers the pane shown in [sessionId]. Entries for sessions missing from [alive] are
     * dropped, so destroyed sessions do not pile up.
     */
    fun setLastPane(hostId: String, sessionId: String, blockId: String, alive: Collection<String>) {
        val current = panes(hostId)
        val next = JSONObject()
        current.keys().forEach { key ->
            if (key in alive) {
                val value = current.optString(key)
                if (value.isNotEmpty()) next.put(key, value)
            }
        }
        next.put(sessionId, blockId)
        editState { putString(panesKey(hostId), next.toString()) }
    }

    private fun panes(hostId: String): JSONObject =
        runCatching { JSONObject(readStateString(panesKey(hostId)) ?: "{}") }.getOrElse { JSONObject() }

    fun tailscale(): TailscaleSettings = TailscaleSettings(
        mode = getEnum(KEY_TAILSCALE_MODE, TailscaleMode.BuiltIn),
        enabled = prefs.getBoolean(KEY_TAILSCALE_ENABLED, false),
        hostname = prefs.getString(KEY_TAILSCALE_HOSTNAME, "").orEmpty(),
    )

    fun setTailscale(settings: TailscaleSettings) = edit {
        putString(KEY_TAILSCALE_MODE, settings.mode.name)
        putBoolean(KEY_TAILSCALE_ENABLED, settings.enabled)
        putString(KEY_TAILSCALE_HOSTNAME, settings.hostname.trim())
    }

    /** Whether the app watches the open host in the background and alerts when a program needs you. */
    fun alerts(): Boolean = prefs.getBoolean(KEY_ALERTS, false)
    fun setAlerts(on: Boolean) = edit { putBoolean(KEY_ALERTS, on) }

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

    /**
     * Ordered list of keys shown in the center capsule of the key bar. On upgrades from installs
     * that only stored `keybar_shift` / `keybar_alt`, preserves those flags in the default order.
     */
    fun keyBarItems(): List<KeyBarItem> {
        prefs.getString(KEY_KEY_BAR_ITEMS, null)?.let { KeyBarCodec.decode(it) }?.let { return it }
        return defaultKeyBarItems(
            includeAlt = prefs.getBoolean(KEY_KEY_BAR_ALT, false),
            includeShift = prefs.getBoolean(KEY_KEY_BAR_SHIFT, false),
        )
    }

    fun setKeyBarItems(items: List<KeyBarItem>) = edit { putString(KEY_KEY_BAR_ITEMS, KeyBarCodec.encode(items)) }

    fun resetKeyBarItems() = edit {
        remove(KEY_KEY_BAR_ITEMS)
        remove(KEY_KEY_BAR_SHIFT)
        remove(KEY_KEY_BAR_ALT)
    }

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

    fun fontSizeSp(): Float = when {
        prefs.contains(KEY_FONT_SIZE_SP) -> clampFontSizeSp(prefs.getFloat(KEY_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP))
        prefs.contains(KEY_FONT) -> clampFontSizeSp(prefs.getFloat(KEY_FONT, 1f) * LEGACY_BASE_FONT_SP)
        else -> DEFAULT_FONT_SIZE_SP
    }

    fun setFontSizeSp(sp: Float) = edit { putFloat(KEY_FONT_SIZE_SP, clampFontSizeSp(sp)) }

    fun terminalFont(): String = prefs.getString("terminal_font", null)
        ?: if (prefs.getBoolean("downloaded_font", false)) "jetbrains-mono" else SYSTEM_FONT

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

    private class PreparedWrite<T, U>(
        val json: String,
        val cached: List<T>?,
        val unopened: U,
    )

    private class HostsSnapshot(
        val priorById: Map<String, SavedHost>,
        val unopened: Map<String, Set<String>>,
        val cachedWasNull: Boolean,
    )

    private class SshKeysSnapshot(
        val priorById: Map<String, SavedSshKey>,
        val unopened: Set<String>,
        val cachedWasNull: Boolean,
    )

    fun sshKeys(): List<SavedSshKey> {
        cachedSshKeys?.let { return it }
        while (true) {
            val version = synchronized(cacheLock) {
                cachedSshKeys?.let { return it }
                sshKeysVersion
            }
            val raw = prefs.getString(KEY_SSH_KEYS, null)
            val existing = if (raw == null) {
                LinkedHashMap()
            } else {
                val arr = parseJsonArray(KEY_SSH_KEYS, raw) ?: run {
                    synchronized(cacheLock) {
                        if (sshKeysVersion == version) corruptSshKeys = true
                    }
                    return emptyList()
                }
                indexById(arr)
            }
            val nextUnopened = HashSet<String>()
            var hadTransient = false
            val decoded = buildList(existing.size) {
                for ((id, o) in existing) {
                    val rawKey = o.optString("privateKey", "")
                    val privateKey = when (val result = openSecret(rawKey)) {
                        is SecretBox.OpenResult.Ok -> result.plain
                        SecretBox.OpenResult.BadKey -> {
                            nextUnopened += id
                            continue
                        }
                        SecretBox.OpenResult.Transient -> {
                            hadTransient = true
                            nextUnopened += id
                            continue
                        }
                    }
                    if (privateKey.isBlank()) continue
                    val rawPass = o.optString("passphrase", "")
                    val openedPass = when (val result = openSecret(rawPass)) {
                        is SecretBox.OpenResult.Ok -> result.plain
                        SecretBox.OpenResult.BadKey -> {
                            nextUnopened += id
                            ""
                        }
                        SecretBox.OpenResult.Transient -> {
                            hadTransient = true
                            nextUnopened += id
                            ""
                        }
                    }
                    add(
                        SavedSshKey(
                            id = id,
                            label = o.optString("label", "").trim().ifBlank { "SSH" },
                            privateKey = privateKey,
                            passphrase = openedPass,
                        ),
                    )
                }
            }
            synchronized(cacheLock) {
                cachedSshKeys?.let { return it }
                if (sshKeysVersion != version) continue
                corruptSshKeys = false
                unopenedSshKeyIds.clear()
                unopenedSshKeyIds.addAll(nextUnopened)
                if (!hadTransient) cachedSshKeys = decoded
                return decoded
            }
        }
    }

    fun setSshKeys(keys: List<SavedSshKey>): Boolean = synchronized(writeLock) {
        writeSshKeysLocked(keys)
    }

    /** Deletes [id] and clears references on hosts that used it so no host points at a missing key. */
    fun deleteSshKey(id: String): Boolean = synchronized(writeLock) {
        val preparedKeys = prepareSshKeysWriteLocked(sshKeys().filterNot { it.id == id }, deletedId = id) ?: return false
        val hosts = list()
        if (synchronized(cacheLock) { corruptHosts }) return false
        val preparedHosts = if (hosts.any { it.sshKeyId == id }) {
            prepareHostsWriteLocked(hosts.map { if (it.sshKeyId == id) it.copy(sshKeyId = "") else it }) ?: return false
        } else {
            null
        }
        synchronized(cacheLock) {
            val editor = prefs.edit()
            applySshKeysWrite(preparedKeys, editor)
            preparedHosts?.let { applyHostsWrite(it, editor) }
            editor.apply()
        }
        true
    }

    private fun writeSshKeysLocked(keys: List<SavedSshKey>): Boolean {
        val prepared = prepareSshKeysWriteLocked(keys, deletedId = null) ?: return false
        synchronized(cacheLock) {
            val editor = prefs.edit()
            applySshKeysWrite(prepared, editor)
            editor.apply()
        }
        return true
    }

    private fun applySshKeysWrite(
        prepared: PreparedWrite<SavedSshKey, Set<String>>,
        editor: SharedPreferences.Editor,
    ) {
        sshKeysVersion++
        unopenedSshKeyIds.clear()
        unopenedSshKeyIds.addAll(prepared.unopened)
        cachedSshKeys = prepared.cached
        editor.putString(KEY_SSH_KEYS, prepared.json)
    }

    private fun prepareSshKeysWriteLocked(
        keys: List<SavedSshKey>,
        deletedId: String?,
    ): PreparedWrite<SavedSshKey, Set<String>>? {
        val snapshot = synchronized(cacheLock) {
            if (corruptSshKeys) {
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_SSH_KEYS store")
                return null
            }
            val prior = cachedSshKeys
            SshKeysSnapshot(
                priorById = prior?.associateBy { it.id }.orEmpty(),
                unopened = HashSet(unopenedSshKeyIds),
                cachedWasNull = prior == null,
            )
        }
        val rawExisting = prefs.getString(KEY_SSH_KEYS, null)
        val existingById = if (rawExisting == null) {
            LinkedHashMap()
        } else {
            val parsed = parseJsonArray(KEY_SSH_KEYS, rawExisting)
            if (parsed == null) {
                synchronized(cacheLock) { corruptSshKeys = true }
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_SSH_KEYS store")
                return null
            }
            indexById(parsed)
        }
        val nextUnopened = HashSet(snapshot.unopened)
        val writtenIds = HashSet<String>(keys.size)
        val arr = JSONArray()
        var allSealed = true
        for (k in keys) {
            writtenIds += k.id
            val old = existingById[k.id]
            val prior = snapshot.priorById[k.id]
            val oldKey = old?.optString("privateKey", "").orEmpty()
            val oldPass = old?.optString("passphrase", "").orEmpty()
            val wasUnopened = k.id in nextUnopened
            var entrySealed = true
            val sealedKey = if (prior != null && prior.privateKey == k.privateKey && oldKey.isNotEmpty()) {
                oldKey
            } else {
                sealSecret(k.privateKey) ?: run {
                    Log.e(TAG, "Could not seal privateKey for SSH key ${k.id}; keeping previous stored keys")
                    return null
                }
            }
            val sealedPass = if (k.passphrase.isEmpty() && wasUnopened && oldPass.isNotEmpty()) {
                entrySealed = false
                oldPass
            } else if (prior != null && prior.passphrase == k.passphrase && (k.passphrase.isEmpty() || oldPass.isNotEmpty())) {
                if (k.passphrase.isEmpty()) "" else oldPass
            } else {
                sealSecret(k.passphrase) ?: run {
                    Log.e(TAG, "Could not seal passphrase for SSH key ${k.id}; keeping previous stored keys")
                    return null
                }
            }
            if (entrySealed) nextUnopened.remove(k.id) else allSealed = false
            arr.put(
                JSONObject()
                    .put("id", k.id)
                    .put("label", k.label)
                    .put("privateKey", sealedKey)
                    .put("passphrase", sealedPass),
            )
        }
        if (deletedId != null) nextUnopened.remove(deletedId)
        // Preserve any previously stored key that could not be decrypted at load time (even if the
        // keystore later recovered), unless it was explicitly deleted.
        for ((id, old) in existingById) {
            if (id in writtenIds || id == deletedId) continue
            val rawKey = old.optString("privateKey", "")
            if (id in nextUnopened) {
                if (snapshot.cachedWasNull) allSealed = false
                arr.put(old)
            } else if (rawKey.isNotEmpty()) {
                when (openSecret(rawKey)) {
                    SecretBox.OpenResult.BadKey -> {
                        nextUnopened += id
                        arr.put(old)
                    }
                    SecretBox.OpenResult.Transient -> {
                        allSealed = false
                        nextUnopened += id
                        arr.put(old)
                    }
                    is SecretBox.OpenResult.Ok -> Unit
                }
            }
        }
        return PreparedWrite(
            json = arr.toString(),
            cached = if (allSealed) keys.toList() else null,
            unopened = nextUnopened,
        )
    }

    private fun writeHostsLocked(hosts: List<SavedHost>): Boolean {
        val prepared = prepareHostsWriteLocked(hosts) ?: return false
        synchronized(cacheLock) {
            val editor = prefs.edit()
            applyHostsWrite(prepared, editor)
            editor.apply()
        }
        return true
    }

    private fun applyHostsWrite(
        prepared: PreparedWrite<SavedHost, Map<String, MutableSet<String>>>,
        editor: SharedPreferences.Editor,
    ) {
        hostsVersion++
        unopenedHostFields.clear()
        unopenedHostFields.putAll(prepared.unopened)
        cachedHosts = prepared.cached
        editor.putString(KEY_HOSTS, prepared.json)
    }

    private fun prepareHostsWriteLocked(
        hosts: List<SavedHost>,
    ): PreparedWrite<SavedHost, Map<String, MutableSet<String>>>? {
        val snapshot = synchronized(cacheLock) {
            if (corruptHosts) {
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_HOSTS store")
                return null
            }
            val prior = cachedHosts
            val unopenedCopy = HashMap<String, Set<String>>(unopenedHostFields.size).apply {
                unopenedHostFields.forEach { (k, v) -> put(k, HashSet(v)) }
            }
            HostsSnapshot(
                priorById = prior?.associateBy { it.id }.orEmpty(),
                unopened = unopenedCopy,
                cachedWasNull = prior == null,
            )
        }
        val rawExisting = prefs.getString(KEY_HOSTS, null)
        val existingRaw = if (rawExisting == null) {
            LinkedHashMap()
        } else {
            val parsed = parseJsonArray(KEY_HOSTS, rawExisting)
            if (parsed == null) {
                synchronized(cacheLock) { corruptHosts = true }
                Log.e(TAG, "Refusing to overwrite corrupt $KEY_HOSTS store")
                return null
            }
            indexById(parsed)
        }
        val arr = JSONArray()
        val nextUnopened = HashMap<String, MutableSet<String>>()
        var allSealed = true
        for (h in hosts) {
            val old = existingRaw[h.id]
            val prior = snapshot.priorById[h.id]
            val priorUnopened = snapshot.unopened[h.id]
            fun sealField(plain: String, priorPlain: String?, key: String): String? {
                val oldSealed = old?.optString(key, "").orEmpty()
                if (plain.isEmpty()) {
                    // Preserve ciphertext if it could not be opened when loaded (including across
                    // TOFU host-key saves, label edits, or keystore recovery).
                    if (oldSealed.isNotEmpty()) {
                        if (priorUnopened?.contains(key) == true) {
                            nextUnopened.getOrPut(h.id) { HashSet() }.add(key)
                            if (snapshot.cachedWasNull) allSealed = false
                            return oldSealed
                        }
                        when (openSecret(oldSealed)) {
                            SecretBox.OpenResult.BadKey -> {
                                nextUnopened.getOrPut(h.id) { HashSet() }.add(key)
                                return oldSealed
                            }
                            SecretBox.OpenResult.Transient -> {
                                allSealed = false
                                nextUnopened.getOrPut(h.id) { HashSet() }.add(key)
                                return oldSealed
                            }
                            is SecretBox.OpenResult.Ok -> Unit
                        }
                    }
                    return ""
                }
                if (prior != null && plain == priorPlain && oldSealed.isNotEmpty()) {
                    return oldSealed
                }
                return sealSecret(plain) ?: run {
                    Log.e(TAG, "Could not seal $key for host ${h.id}; keeping previous stored hosts")
                    null
                }
            }
            val sealedPassword = sealField(h.sshPassword, prior?.sshPassword, "sshPassword") ?: return null
            val sealedPrivateKey = sealField(h.sshPrivateKey, prior?.sshPrivateKey, "sshPrivateKey") ?: return null
            val sealedPassphrase = sealField(h.sshPassphrase, prior?.sshPassphrase, "sshPassphrase") ?: return null
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("label", h.label)
                    .put("host", h.host)
                    .put("port", h.port)
                    .put("plaintext", h.plaintext)
                    .put("viaTailscale", h.viaTailscale)
                    .put("sshUser", h.sshUser)
                    .put("sshPassword", sealedPassword)
                    .put("sshKeyId", h.sshKeyId)
                    .put("sshPrivateKey", sealedPrivateKey)
                    .put("sshPassphrase", sealedPassphrase)
                    .put("sshHostKey", h.sshHostKey)
                    .put("icon", h.icon.name),
            )
        }
        return PreparedWrite(
            json = arr.toString(),
            cached = if (allSealed) hosts.toList() else null,
            unopened = nextUnopened,
        )
    }

    companion object {
        private const val TAG = "HostStore"
        private const val KEY_HOSTS = "hosts"
        private const val KEY_SSH_KEYS = "ssh_keys"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_TERMINAL_OPEN = "terminal_open"
        private const val KEY_FONT = "font_scale"
        private const val KEY_FONT_SIZE_SP = "terminal_font_size_sp"
        private const val KEY_QUICK_COMMANDS = "quick_commands"
        private const val KEY_ALERTS = "background_alerts"
        private const val KEY_DESIGN_MODE = "design_mode"
        private const val KEY_THEME_PRESET = "terminal_theme_preset"
        private const val KEY_CURSOR_STYLE = "terminal_cursor_style"
        private const val KEY_CURSOR_BLINK = "terminal_cursor_blink"
        private const val KEY_CURSOR_FORCE_STYLE = "terminal_cursor_force_style"
        private const val KEY_KEY_BAR = "key_bar_always"
        private const val KEY_KEY_BAR_ITEMS = "key_bar_items"
        private const val KEY_KEY_BAR_SHIFT = "keybar_shift"
        private const val KEY_KEY_BAR_ALT = "keybar_alt"
        private const val KEY_SIDEBAR_COLLAPSED = "sidebar_collapsed"
        private const val KEY_SIDEBAR_WIDTH_DP = "sidebar_width_dp"
        private const val KEY_TAILSCALE_MODE = "tailscale_mode"
        private const val KEY_TAILSCALE_ENABLED = "tailscale_enabled"
        private const val KEY_TAILSCALE_HOSTNAME = "tailscale_hostname"
        private const val KEY_STATE_MIGRATED = "state_migrated_v1"
        fun newId(): String = UUID.randomUUID().toString()
        private fun lastKey(id: String) = "last:$id"
        private fun panesKey(id: String) = "panes:$id"
        private fun sessionsKey(id: String) = "sessions:$id"
    }
}
