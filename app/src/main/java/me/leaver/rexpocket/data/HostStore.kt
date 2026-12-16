package me.leaver.rexpocket.data

import android.content.Context
import me.leaver.rexpocket.core.KeyBarCodec
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.defaultKeyBarItems
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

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
}

/** A reusable SSH private key stored encrypted in [HostStore], shared across any number of hosts. */
data class SavedSshKey(
    val id: String,
    val label: String,
    val privateKey: String,
    val passphrase: String = "",
)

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

class HostStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rexpocket", Context.MODE_PRIVATE)
    private val secrets = SecretBox()
    private val cacheLock = Any()
    private var cachedHosts: List<SavedHost>? = null
    private var cachedSshKeys: List<SavedSshKey>? = null
    private val unopenedHostFields = HashMap<String, MutableSet<String>>()
    private val unopenedSshKeyIds = HashSet<String>()
    private val cachedSessionsByHost = HashMap<String, List<ListedSession>>()

    private inline fun edit(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
    }

    private inline fun <reified E : Enum<E>> getEnum(key: String, default: E): E {
        val saved = prefs.getString(key, null) ?: return default
        return enumValues<E>().firstOrNull { it.name == saved } ?: default
    }

    private fun readJsonArray(key: String, default: String? = null): JSONArray? {
        val raw = prefs.getString(key, default) ?: default ?: return null
        return runCatching { JSONArray(raw) }.getOrNull()
    }

    private inline fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
        for (i in 0 until length()) optJSONObject(i)?.let(action)
    }

    private inline fun <T> writeJsonList(key: String, items: List<T>, encode: (T) -> JSONObject) {
        val arr = JSONArray()
        items.forEach { arr.put(encode(it)) }
        edit { putString(key, arr.toString()) }
    }

    private fun readJsonObjects(prefKey: String): LinkedHashMap<String, JSONObject> {
        val arr = readJsonArray(prefKey) ?: return LinkedHashMap()
        return LinkedHashMap<String, JSONObject>(arr.length()).apply {
            arr.forEachObject { o ->
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@forEachObject
                put(id, o)
            }
        }
    }

    fun list(): List<SavedHost> = synchronized(cacheLock) {
        cachedHosts?.let { return it }
        val arr = readJsonArray(KEY_HOSTS, "[]") ?: return emptyList()
        unopenedHostFields.clear()
        val decoded = buildList {
            arr.forEachObject { o ->
                val id = o.optString("id")
                val host = o.optString("host")
                if (id.isBlank() || host.isBlank()) return@forEachObject
                fun openField(field: String): String {
                    val cipher = o.optString(field, "")
                    val plain = secrets.open(cipher)
                    if (cipher.isNotEmpty() && plain == null) {
                        unopenedHostFields.getOrPut(id) { HashSet() }.add(field)
                    }
                    return plain.orEmpty()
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
        if (unopenedHostFields.isEmpty()) cachedHosts = decoded
        decoded
    }

    fun upsert(host: SavedHost) = synchronized(cacheLock) {
        val current = list()
        val next = if (current.any { it.id == host.id }) {
            current.map { if (it.id == host.id) host else it }
        } else {
            current + host
        }
        writeLocked(next)
    }

    fun delete(id: String) {
        synchronized(cacheLock) {
            writeLocked(list().filter { it.id != id })
            unopenedHostFields.remove(id)
            cachedSessionsByHost.remove(id)
        }
        prefs.edit().remove(lastKey(id)).remove(panesKey(id)).remove(sessionsKey(id)).apply()
        setMonitoringEnabled(id, true)
    }

    /**
     * The session list this host had last time, so the picker can draw it while the connection is
     * still opening instead of showing an empty screen for a second.
     */
    fun cachedSessions(hostId: String): List<ListedSession> = synchronized(cacheLock) {
        cachedSessionsByHost[hostId]?.let { return it }
        val arr = readJsonArray(sessionsKey(hostId))
        val parsed = if (arr == null) emptyList() else buildList(arr.length()) {
            arr.forEachObject { o ->
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@forEachObject
                add(ListedSession(id, o.optString("label")))
            }
        }
        cachedSessionsByHost[hostId] = parsed
        parsed
    }

    fun setCachedSessions(hostId: String, sessions: List<ListedSession>) {
        val snapshot = sessions.toList()
        synchronized(cacheLock) {
            cachedSessionsByHost[hostId] = snapshot
            writeJsonList(sessionsKey(hostId), snapshot) { JSONObject().put("id", it.id).put("label", it.label) }
        }
    }

    fun lastSession(hostId: String): String? = prefs.getString(lastKey(hostId), null)

    fun setLastSession(hostId: String, sessionId: String?) = edit {
        if (sessionId.isNullOrBlank()) remove(lastKey(hostId)) else putString(lastKey(hostId), sessionId)
    }

    /** Host the app should reconnect to when it starts again after being killed. */
    fun lastHost(): String? = prefs.getString(KEY_LAST_HOST, null)

    // Older installs only stored the host and always tried to reopen its terminal.
    fun terminalWasOpen(): Boolean = prefs.getBoolean(KEY_TERMINAL_OPEN, true)

    fun setLastHost(id: String?, terminalOpen: Boolean) = edit {
        putBoolean(KEY_TERMINAL_OPEN, terminalOpen)
        if (id.isNullOrBlank()) remove(KEY_LAST_HOST) else putString(KEY_LAST_HOST, id)
    }

    fun find(id: String): SavedHost? = list().firstOrNull { it.id == id }

    /** All saved hosts are monitored by default. A manual disconnect survives restarts. */
    fun monitoringEnabled(id: String): Boolean = id !in prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty()

    fun setMonitoringEnabled(id: String, enabled: Boolean) {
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
        edit { putString(panesKey(hostId), next.toString()) }
    }

    private fun panes(hostId: String): JSONObject =
        runCatching { JSONObject(prefs.getString(panesKey(hostId), null) ?: "{}") }.getOrElse { JSONObject() }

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

    fun sshKeys(): List<SavedSshKey> = synchronized(cacheLock) {
        cachedSshKeys?.let { return it }
        val existing = readJsonObjects(KEY_SSH_KEYS)
        unopenedSshKeyIds.clear()
        val decoded = buildList(existing.size) {
            for ((id, o) in existing) {
                val rawKey = o.optString("privateKey", "")
                val privateKey = secrets.open(rawKey)
                if (rawKey.isNotEmpty() && privateKey == null) {
                    unopenedSshKeyIds += id
                    continue
                }
                if (privateKey.isNullOrBlank()) continue
                val rawPass = o.optString("passphrase", "")
                val openedPass = secrets.open(rawPass)
                if (rawPass.isNotEmpty() && openedPass == null) {
                    unopenedSshKeyIds += id
                }
                add(
                    SavedSshKey(
                        id = id,
                        label = o.optString("label", "").trim().ifBlank { "SSH" },
                        privateKey = privateKey,
                        passphrase = openedPass.orEmpty(),
                    ),
                )
            }
        }
        if (unopenedSshKeyIds.isEmpty()) cachedSshKeys = decoded
        decoded
    }

    fun setSshKeys(keys: List<SavedSshKey>) = synchronized(cacheLock) {
        writeSshKeysLocked(keys, deletedId = null)
    }

    /** Deletes [id] and clears references on hosts that used it so no host points at a missing key. */
    fun deleteSshKey(id: String) = synchronized(cacheLock) {
        writeSshKeysLocked(sshKeys().filterNot { it.id == id }, deletedId = id)
        val hosts = list()
        if (hosts.any { it.sshKeyId == id }) {
            writeLocked(hosts.map { if (it.sshKeyId == id) it.copy(sshKeyId = "") else it })
        }
    }

    private fun writeSshKeysLocked(keys: List<SavedSshKey>, deletedId: String?) {
        val existingById = readJsonObjects(KEY_SSH_KEYS)
        val priorById = cachedSshKeys?.associateBy { it.id }.orEmpty()
        val writtenIds = HashSet<String>(keys.size)
        val arr = JSONArray()
        var allSealed = true
        keys.forEach { k ->
            writtenIds += k.id
            val old = existingById[k.id]
            val prior = priorById[k.id]
            val oldKey = old?.optString("privateKey", "").orEmpty()
            val oldPass = old?.optString("passphrase", "").orEmpty()
            val wasUnopened = k.id in unopenedSshKeyIds
            var entrySealed = true
            val sealedKey = if (prior != null && prior.privateKey == k.privateKey && oldKey.isNotEmpty()) {
                oldKey
            } else {
                secrets.seal(k.privateKey) ?: run {
                    entrySealed = false
                    oldKey
                }
            }
            val sealedPass = if (k.passphrase.isEmpty() && wasUnopened && oldPass.isNotEmpty()) {
                entrySealed = false
                oldPass
            } else if (prior != null && prior.passphrase == k.passphrase && (k.passphrase.isEmpty() || oldPass.isNotEmpty())) {
                if (k.passphrase.isEmpty()) "" else oldPass
            } else {
                secrets.seal(k.passphrase) ?: run {
                    entrySealed = false
                    oldPass
                }
            }
            if (entrySealed) unopenedSshKeyIds.remove(k.id) else allSealed = false
            arr.put(
                JSONObject()
                    .put("id", k.id)
                    .put("label", k.label)
                    .put("privateKey", sealedKey)
                    .put("passphrase", sealedPass),
            )
        }
        if (deletedId != null) unopenedSshKeyIds.remove(deletedId)
        // Preserve any previously stored key that could not be decrypted at load time (even if the
        // keystore later recovered), unless it was explicitly deleted.
        for ((id, old) in existingById) {
            if (id in writtenIds || id == deletedId) continue
            val rawKey = old.optString("privateKey", "")
            if (id in unopenedSshKeyIds || (rawKey.isNotEmpty() && secrets.open(rawKey) == null)) {
                unopenedSshKeyIds += id
                arr.put(old)
            }
        }
        cachedSshKeys = if (allSealed && unopenedSshKeyIds.isEmpty()) keys.toList() else null
        prefs.edit().putString(KEY_SSH_KEYS, arr.toString()).apply()
    }

    private fun writeLocked(hosts: List<SavedHost>) {
        val existingRaw = readJsonObjects(KEY_HOSTS)
        val priorById = cachedHosts?.associateBy { it.id }.orEmpty()
        val arr = JSONArray()
        val nextUnopened = HashMap<String, MutableSet<String>>()
        hosts.forEach { h ->
            val old = existingRaw[h.id]
            val prior = priorById[h.id]
            val priorUnopened = unopenedHostFields[h.id]
            fun sealField(plain: String, priorPlain: String?, key: String): String {
                val oldSealed = old?.optString(key, "").orEmpty()
                if (plain.isEmpty()) {
                    // Preserve ciphertext if it could not be opened when loaded (including across
                    // TOFU host-key saves, label edits, or keystore recovery).
                    if (oldSealed.isNotEmpty() && (priorUnopened?.contains(key) == true || secrets.open(oldSealed) == null)) {
                        nextUnopened.getOrPut(h.id) { HashSet() }.add(key)
                        return oldSealed
                    }
                    return ""
                }
                if (prior != null && plain == priorPlain && oldSealed.isNotEmpty()) {
                    return oldSealed
                }
                return secrets.seal(plain) ?: run {
                    nextUnopened.getOrPut(h.id) { HashSet() }.add(key)
                    oldSealed
                }
            }
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("label", h.label)
                    .put("host", h.host)
                    .put("port", h.port)
                    .put("plaintext", h.plaintext)
                    .put("viaTailscale", h.viaTailscale)
                    .put("sshUser", h.sshUser)
                    .put("sshPassword", sealField(h.sshPassword, prior?.sshPassword, "sshPassword"))
                    .put("sshKeyId", h.sshKeyId)
                    .put("sshPrivateKey", sealField(h.sshPrivateKey, prior?.sshPrivateKey, "sshPrivateKey"))
                    .put("sshPassphrase", sealField(h.sshPassphrase, prior?.sshPassphrase, "sshPassphrase"))
                    .put("sshHostKey", h.sshHostKey)
                    .put("icon", h.icon.name),
            )
        }
        unopenedHostFields.clear()
        unopenedHostFields.putAll(nextUnopened)
        cachedHosts = if (unopenedHostFields.isEmpty()) hosts.toList() else null
        prefs.edit().putString(KEY_HOSTS, arr.toString()).apply()
    }

    companion object {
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
        fun newId(): String = UUID.randomUUID().toString()
        private fun lastKey(id: String) = "last:$id"
        private fun panesKey(id: String) = "panes:$id"
        private fun sessionsKey(id: String) = "sessions:$id"
    }
}
