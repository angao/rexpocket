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
    MerinoLight,
    SlateDark,
    PureBlack,
    SolarizedLight,
    TokyoNight,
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
    private val unopenedHostFields = HashMap<String, MutableSet<String>>()
    private val unopenedSshKeyIds = HashSet<String>()
    private val cachedSessionsByHost = HashMap<String, List<ListedSession>>()

    private fun readJsonObjects(prefKey: String): LinkedHashMap<String, JSONObject> {
        val raw = prefs.getString(prefKey, null) ?: return LinkedHashMap()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return LinkedHashMap()
        return LinkedHashMap<String, JSONObject>(arr.length()).apply {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                put(id, o)
            }
        }
    }

    fun list(): List<SavedHost> = synchronized(cacheLock) {
        cachedHosts?.let { return it }
        val raw = prefs.getString(KEY_HOSTS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        unopenedHostFields.clear()
        val decoded = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val host = o.optString("host")
                if (id.isBlank() || host.isBlank()) continue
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
        val next = list().filter { it.id != host.id } + host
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
        val raw = prefs.getString(sessionsKey(hostId), null)
        val arr = raw?.let { runCatching { JSONArray(it) }.getOrNull() }
        val parsed = if (arr == null) {
            emptyList()
        } else {
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    add(ListedSession(id, o.optString("label")))
                }
            }
        }
        cachedSessionsByHost[hostId] = parsed
        parsed
    }

    fun setCachedSessions(hostId: String, sessions: List<ListedSession>) {
        val snapshot = sessions.toList()
        synchronized(cacheLock) {
            cachedSessionsByHost[hostId] = snapshot
            val arr = JSONArray()
            snapshot.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label)) }
            prefs.edit().putString(sessionsKey(hostId), arr.toString()).apply()
        }
    }

    fun lastSession(hostId: String): String? = prefs.getString(lastKey(hostId), null)

    fun setLastSession(hostId: String, sessionId: String?) {
        prefs.edit().apply {
            if (sessionId.isNullOrBlank()) remove(lastKey(hostId)) else putString(lastKey(hostId), sessionId)
        }.apply()
    }

    /** Host the app should reconnect to when it starts again after being killed. */
    fun lastHost(): String? = prefs.getString(KEY_LAST_HOST, null)

    // Older installs only stored the host and always tried to reopen its terminal.
    fun terminalWasOpen(): Boolean = prefs.getBoolean(KEY_TERMINAL_OPEN, true)

    fun setLastHost(id: String?, terminalOpen: Boolean) {
        prefs.edit().apply {
            putBoolean(KEY_TERMINAL_OPEN, terminalOpen)
            if (id.isNullOrBlank()) remove(KEY_LAST_HOST) else putString(KEY_LAST_HOST, id)
        }.apply()
    }

    fun find(id: String): SavedHost? = list().firstOrNull { it.id == id }

    /** All saved hosts are monitored by default. A manual disconnect survives restarts. */
    fun monitoringEnabled(id: String): Boolean = id !in prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty()

    fun setMonitoringEnabled(id: String, enabled: Boolean) {
        val disabled = prefs.getStringSet("monitoring_disabled", emptySet()).orEmpty().toMutableSet()
        if (enabled) disabled.remove(id) else disabled.add(id)
        prefs.edit().putStringSet("monitoring_disabled", disabled).apply()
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
        current.keys().forEach { key -> if (key in alive) next.put(key, current.getString(key)) }
        next.put(sessionId, blockId)
        prefs.edit().putString(panesKey(hostId), next.toString()).apply()
    }

    private fun panes(hostId: String): JSONObject =
        JSONObject(prefs.getString(panesKey(hostId), null) ?: "{}")

    fun tailscale(): TailscaleSettings {
        val savedMode = prefs.getString(KEY_TAILSCALE_MODE, null)
        val mode = TailscaleMode.entries.firstOrNull { it.name == savedMode } ?: TailscaleMode.BuiltIn
        return TailscaleSettings(
            mode = mode,
            enabled = prefs.getBoolean(KEY_TAILSCALE_ENABLED, false),
            hostname = prefs.getString(KEY_TAILSCALE_HOSTNAME, "").orEmpty(),
        )
    }

    fun setTailscale(settings: TailscaleSettings) {
        prefs.edit()
            .putString(KEY_TAILSCALE_MODE, settings.mode.name)
            .putBoolean(KEY_TAILSCALE_ENABLED, settings.enabled)
            .putString(KEY_TAILSCALE_HOSTNAME, settings.hostname.trim())
            .apply()
    }

    /** Whether the app watches the open host in the background and alerts when a program needs you. */
    fun alerts(): Boolean = prefs.getBoolean(KEY_ALERTS, false)

    fun setAlerts(on: Boolean) {
        prefs.edit().putBoolean(KEY_ALERTS, on).apply()
    }

    fun designMode(): DesignMode {
        val saved = prefs.getString(KEY_DESIGN_MODE, null)
        return DesignMode.entries.firstOrNull { it.name == saved } ?: DesignMode.System
    }

    fun setDesignMode(mode: DesignMode) {
        prefs.edit().putString(KEY_DESIGN_MODE, mode.name).apply()
    }

    fun terminalThemePreset(): TerminalThemePreset {
        val saved = prefs.getString(KEY_THEME_PRESET, null)
        return TerminalThemePreset.entries.firstOrNull { it.name == saved } ?: TerminalThemePreset.Auto
    }

    fun setTerminalThemePreset(preset: TerminalThemePreset) {
        prefs.edit().putString(KEY_THEME_PRESET, preset.name).apply()
    }

    fun terminalCursor(): TerminalCursorSettings {
        val savedStyle = prefs.getString(KEY_CURSOR_STYLE, null)
        val style = TerminalCursorStyle.entries.firstOrNull { it.name == savedStyle } ?: TerminalCursorStyle.Block
        return TerminalCursorSettings(
            style = style,
            blink = prefs.getBoolean(KEY_CURSOR_BLINK, false),
            forceStyle = prefs.getBoolean(KEY_CURSOR_FORCE_STYLE, false),
        )
    }

    fun setTerminalCursor(settings: TerminalCursorSettings) {
        prefs.edit()
            .putString(KEY_CURSOR_STYLE, settings.style.name)
            .putBoolean(KEY_CURSOR_BLINK, settings.blink)
            .putBoolean(KEY_CURSOR_FORCE_STYLE, settings.forceStyle)
            .apply()
    }

    /**
     * Whether the key bar stays on screen with a keyboard attached. Off by default: the bar is the
     * screen keyboard's, and a desk keyboard already has every key on it.
     */
    fun keyBarAlways(): Boolean = prefs.getBoolean(KEY_KEY_BAR, false)

    fun setKeyBarAlways(on: Boolean) {
        prefs.edit().putBoolean(KEY_KEY_BAR, on).apply()
    }

    /**
     * Ordered list of keys shown in the center capsule of the key bar. On upgrades from installs
     * that only stored `keybar_shift` / `keybar_alt`, preserves those flags in the default order.
     */
    fun keyBarItems(): List<KeyBarItem> {
        val raw = prefs.getString(KEY_KEY_BAR_ITEMS, null)
        if (raw != null) {
            KeyBarCodec.decode(raw)?.let { return it }
        }
        return defaultKeyBarItems(
            includeAlt = prefs.getBoolean(KEY_KEY_BAR_ALT, false),
            includeShift = prefs.getBoolean(KEY_KEY_BAR_SHIFT, false),
        )
    }

    fun setKeyBarItems(items: List<KeyBarItem>) {
        prefs.edit().putString(KEY_KEY_BAR_ITEMS, KeyBarCodec.encode(items)).apply()
    }

    fun resetKeyBarItems() {
        prefs.edit()
            .remove(KEY_KEY_BAR_ITEMS)
            .remove(KEY_KEY_BAR_SHIFT)
            .remove(KEY_KEY_BAR_ALT)
            .apply()
    }

    /** Whether the tablet side host list is collapsed while a terminal pane is open. */
    fun sidebarCollapsed(): Boolean = prefs.getBoolean(KEY_SIDEBAR_COLLAPSED, false)

    fun setSidebarCollapsed(collapsed: Boolean) {
        prefs.edit().putBoolean(KEY_SIDEBAR_COLLAPSED, collapsed).apply()
    }

    /** User-resized tablet sidebar width in dp, or null to use the adaptive default. */
    fun sidebarWidthDp(): Float? =
        prefs.getFloat(KEY_SIDEBAR_WIDTH_DP, -1f).takeIf { it.isFinite() && it > 0f }

    fun setSidebarWidthDp(widthDp: Float?) {
        if (widthDp == null || !widthDp.isFinite() || widthDp <= 0f) {
            prefs.edit().remove(KEY_SIDEBAR_WIDTH_DP).apply()
        } else {
            prefs.edit().putFloat(KEY_SIDEBAR_WIDTH_DP, widthDp).apply()
        }
    }

    fun fontSizeSp(): Float = when {
        prefs.contains(KEY_FONT_SIZE_SP) -> clampFontSizeSp(prefs.getFloat(KEY_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP))
        prefs.contains(KEY_FONT) -> clampFontSizeSp(prefs.getFloat(KEY_FONT, 1f) * LEGACY_BASE_FONT_SP)
        else -> DEFAULT_FONT_SIZE_SP
    }

    fun setFontSizeSp(sp: Float) {
        prefs.edit().putFloat(KEY_FONT_SIZE_SP, clampFontSizeSp(sp)).apply()
    }

    fun terminalFont(): String = prefs.getString("terminal_font", null)
        ?: if (prefs.getBoolean("downloaded_font", false)) "jetbrains-mono" else SYSTEM_FONT

    fun setTerminalFont(id: String) {
        prefs.edit().putString("terminal_font", id).apply()
    }

    fun quickCommands(): List<QuickCommand> {
        val raw = prefs.getString(KEY_QUICK_COMMANDS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val command = o.optString("command").takeIf { it.isNotBlank() } ?: continue
                    val label = o.optString("label").trim().ifEmpty { QuickCommand.defaultLabel(command) }
                    add(QuickCommand(id = id, label = label, command = command, submit = o.optBoolean("submit", true)))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun setQuickCommands(commands: List<QuickCommand>) {
        val arr = JSONArray()
        commands.forEach { cmd ->
            arr.put(
                JSONObject()
                    .put("id", cmd.id)
                    .put("label", cmd.label)
                    .put("command", cmd.command)
                    .put("submit", cmd.submit),
            )
        }
        prefs.edit().putString(KEY_QUICK_COMMANDS, arr.toString()).apply()
    }

    fun sshKeys(): List<SavedSshKey> = synchronized(cacheLock) {
        val existing = readJsonObjects(KEY_SSH_KEYS)
        unopenedSshKeyIds.clear()
        buildList(existing.size) {
            for ((id, o) in existing) {
                val rawKey = o.optString("privateKey", "")
                val privateKey = secrets.open(rawKey)
                if (rawKey.isNotEmpty() && privateKey == null) {
                    unopenedSshKeyIds += id
                    continue
                }
                if (privateKey.isNullOrBlank()) continue
                add(
                    SavedSshKey(
                        id = id,
                        label = o.optString("label", "").trim().ifBlank { "SSH" },
                        privateKey = privateKey,
                        passphrase = secrets.open(o.optString("passphrase", "")).orEmpty(),
                    ),
                )
            }
        }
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
        val writtenIds = HashSet<String>(keys.size)
        val arr = JSONArray()
        keys.forEach { k ->
            writtenIds += k.id
            val old = existingById[k.id]
            val sealedKey = secrets.seal(k.privateKey) ?: old?.optString("privateKey", "").orEmpty()
            val sealedPass = secrets.seal(k.passphrase) ?: old?.optString("passphrase", "").orEmpty()
            unopenedSshKeyIds.remove(k.id)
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
        prefs.edit().putString(KEY_SSH_KEYS, arr.toString()).apply()
    }

    private fun writeLocked(hosts: List<SavedHost>) {
        val existingRaw = readJsonObjects(KEY_HOSTS)
        val arr = JSONArray()
        val nextUnopened = HashMap<String, MutableSet<String>>()
        hosts.forEach { h ->
            val old = existingRaw[h.id]
            val priorUnopened = unopenedHostFields[h.id]
            fun sealField(plain: String, key: String): String {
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
                    .put("sshPassword", sealField(h.sshPassword, "sshPassword"))
                    .put("sshKeyId", h.sshKeyId)
                    .put("sshPrivateKey", sealField(h.sshPrivateKey, "sshPrivateKey"))
                    .put("sshPassphrase", sealField(h.sshPassphrase, "sshPassphrase"))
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
