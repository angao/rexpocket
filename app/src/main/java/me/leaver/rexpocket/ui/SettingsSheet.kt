package me.leaver.rexpocket.ui

import android.graphics.Typeface
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.UpdateChannel
import me.leaver.rexpocket.core.removeById
import me.leaver.rexpocket.core.upsertCustom
import me.leaver.rexpocket.data.AppLanguage
import me.leaver.rexpocket.data.DEFAULT_FONT_SIZE_SP
import me.leaver.rexpocket.data.DesignMode
import me.leaver.rexpocket.data.FontCatalog
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.MAX_FONT_SIZE_SP
import me.leaver.rexpocket.data.MIN_FONT_SIZE_SP
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.SYSTEM_FONT
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalCursorStyle
import me.leaver.rexpocket.data.TerminalFontState
import me.leaver.rexpocket.data.TerminalThemePreset
import me.leaver.rexpocket.data.formatFontSizeSp
import me.leaver.rexpocket.net.TailscaleStatus
import me.leaver.rexpocket.update.UpdateState

/** Where the credit for the interface goes; the README carries the long version. */
private const val SOURCE_URL = "https://github.com/leizhiyuan/rexpocket"

private enum class SettingsPage(val depth: Int) {
    Root(0),
    General(1),
    Language(2),
    RemoteHosts(1),
    SshKeys(1),
    Appearance(1),
    Themes(1),
    Terminal(1),
    Font(2),
    Keyboard(1),
    KeyBar(2),
    QuickCommands(2),
    Diagnostics(1),
    DiagnosticsPreview(2),
    About(1),
}

private sealed interface SettingsEditor {
    data class QuickCommandDraft(val command: QuickCommand) : SettingsEditor
    data class CustomKeyDraft(val item: KeyBarItem.Custom) : SettingsEditor
    data class HostDraft(val host: SavedHost?, val nonce: String = HostStore.newId()) : SettingsEditor
    data object Tailscale : SettingsEditor
}

@Composable
internal fun SettingsSheet(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    sshKeys: List<SavedSshKey>,
    onSaveSshKey: (SavedSshKey) -> Unit,
    onDeleteSshKey: (String) -> Unit,
    onManageSshKeys: () -> Unit,
    onSaveHost: (SavedHost) -> Unit,
    onDeleteHost: (String) -> Unit,
    tailscale: TailscaleSettings,
    tailscaleStatus: TailscaleStatus,
    tailnetError: String?,
    onDismiss: () -> Unit,
    onJoinTailnet: (String) -> Unit,
    onUseExternalTailscale: () -> Unit,
    onLeaveTailnet: () -> Unit,
    alerts: Boolean,
    onAlerts: () -> Unit,
    appLanguage: AppLanguage,
    onAppLanguage: (AppLanguage) -> Unit,
    designMode: DesignMode,
    onDesignMode: (DesignMode) -> Unit,
    terminalThemePreset: TerminalThemePreset,
    onTerminalThemePreset: (TerminalThemePreset) -> Unit,
    fontSizeSp: Float,
    onFontSizeSp: (Float) -> Unit,
    terminalTypeface: Typeface,
    terminalCjkTypeface: Typeface?,
    terminalFont: TerminalFontState,
    onSelectFont: (String) -> Unit,
    onImportFont: () -> Unit,
    onRemoveFont: (String) -> Unit,
    onClearFontError: () -> Unit,
    cursorSettings: TerminalCursorSettings,
    onCursorSettings: (TerminalCursorSettings) -> Unit,
    keyBarItems: List<KeyBarItem>,
    onKeyBarItems: (List<KeyBarItem>) -> Unit,
    onResetKeyBar: () -> Unit,
    /** True when the key bar is kept on screen with a keyboard attached, which is not the default. */
    keyBar: Boolean,
    onKeyBar: (Boolean) -> Unit,
    quickCommands: List<QuickCommand>,
    onSaveQuickCommand: (QuickCommand) -> Unit,
    onDeleteQuickCommand: (String) -> Unit,
    recording: Boolean,
    buildDiagnosticReport: BuildReport,
    onRecordingChanged: (Boolean) -> Unit,
    update: UpdateState,
    onUpdate: () -> Unit,
    channel: UpdateChannel,
    onChannel: (UpdateChannel) -> Unit,
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var page by remember { mutableStateOf(SettingsPage.Root) }
    var search by remember { mutableStateOf("") }
    var sshKeysRoute by remember { mutableStateOf<SshKeysRoute>(SshKeysRoute.List) }
    var languageParent by remember { mutableStateOf(SettingsPage.General) }
    var fontParent by remember { mutableStateOf(SettingsPage.Terminal) }
    var keyBarParent by remember { mutableStateOf(SettingsPage.Keyboard) }
    var quickCommandsParent by remember { mutableStateOf(SettingsPage.Keyboard) }
    var diagnosticsPreview by remember { mutableStateOf<String?>(null) }
    var editor by remember { mutableStateOf<SettingsEditor?>(null) }

    fun closeEditor() {
        keyboard?.hide()
        editor = null
    }

    val browseGoBack: (() -> Unit)? = when {
        page == SettingsPage.SshKeys && sshKeysRoute != SshKeysRoute.List -> ({ sshKeysRoute = SshKeysRoute.List })
        page == SettingsPage.DiagnosticsPreview -> ({ page = SettingsPage.Diagnostics })
        page == SettingsPage.KeyBar -> ({ page = keyBarParent })
        page == SettingsPage.QuickCommands -> ({ page = quickCommandsParent })
        page == SettingsPage.Font -> ({ page = fontParent })
        page == SettingsPage.Language -> ({ page = languageParent })
        page != SettingsPage.Root -> ({ page = SettingsPage.Root })
        else -> null
    }
    val goBack: (() -> Unit)? = if (editor != null) ({ closeEditor() }) else browseGoBack

    val builtIn = tailscale.mode == TailscaleMode.BuiltIn
    val joined = builtIn && tailscale.enabled && tailscaleStatus.backendState == "Running"
    val tailscaleDetail = when {
        !builtIn -> stringResource(R.string.tailscale_mode_external)
        tailnetError != null -> stringResource(R.string.tailscale_state_failed)
        joined -> stringResource(R.string.tailscale_state_running)
        tailscale.enabled -> tailnetState(tailscaleStatus)
        else -> stringResource(R.string.tailscale_not_joined)
    }
    val switchedToStable = stringResource(R.string.update_channel_switched_stable)
    val switchedToPreview = stringResource(R.string.update_channel_switched_preview)

    val fontName = when (terminalFont.selected) {
        SYSTEM_FONT -> stringResource(R.string.terminal_font_system)
        else -> FontCatalog.find(terminalFont.selected)?.name
            ?: terminalFont.imported.firstOrNull { it.id == terminalFont.selected }?.name
            ?: stringResource(R.string.terminal_font_system)
    }

    val pageTitle = when (page) {
        SettingsPage.Root -> stringResource(R.string.settings)
        SettingsPage.General -> stringResource(R.string.settings_group_general)
        SettingsPage.Language -> stringResource(R.string.settings_language)
        SettingsPage.RemoteHosts -> stringResource(R.string.settings_remote_hosts)
        SettingsPage.SshKeys -> sshKeysTitle(sshKeysRoute, sshKeys)
        SettingsPage.Appearance -> stringResource(R.string.settings_design)
        SettingsPage.Themes -> stringResource(R.string.settings_themes)
        SettingsPage.Terminal -> stringResource(R.string.settings_group_terminal)
        SettingsPage.Font -> stringResource(R.string.terminal_font_title)
        SettingsPage.Keyboard -> stringResource(R.string.settings_keyboard)
        SettingsPage.KeyBar -> stringResource(R.string.keybar_customize_title)
        SettingsPage.QuickCommands -> stringResource(R.string.quick_commands_title)
        SettingsPage.Diagnostics -> stringResource(R.string.diagnostics)
        SettingsPage.DiagnosticsPreview -> stringResource(R.string.diagnostics_review)
        SettingsPage.About -> stringResource(R.string.settings_group_about)
    }

    val browseContent: @Composable SheetScope.() -> Unit = {
        SheetHeader(
            title = pageTitle,
            onBack = browseGoBack,
            onClose = { close {} },
        )

        val query = search.trim().lowercase()
        if (page == SettingsPage.Root && query.isNotEmpty()) {
            // Instant filtered search results across all settings
            val matches = buildList<@Composable SheetScope.() -> Unit> {
                val tailscaleLabel = stringResource(R.string.tailscale_title)
                if (tailscaleLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = tailscaleLabel,
                            icon = R.drawable.ic_tailnet,
                            detail = tailscaleDetail,
                            onClick = {
                                search = ""
                                editor = SettingsEditor.Tailscale
                            },
                        )
                    }
                }
                val alertsLabel = stringResource(R.string.alerts_title)
                if (alertsLabel.lowercase().contains(query)) {
                    add {
                        SheetItem(
                            alertsLabel,
                            icon = R.drawable.ic_notifications,
                            detail = stringResource(if (alerts) R.string.alerts_on else R.string.alerts_off),
                            keepOpen = true,
                            onClick = onAlerts,
                        )
                    }
                }
                val languageLabel = stringResource(R.string.settings_language)
                val languageTerms = listOf(languageLabel, "language", "语言", "語言", "english", "中文")
                if (languageTerms.any { it.lowercase().contains(query) }) {
                    add {
                        CategoryNavRow(
                            label = languageLabel,
                            icon = R.drawable.ic_host_globe,
                            detail = appLanguageLabel(appLanguage),
                            onClick = {
                                languageParent = SettingsPage.Root
                                page = SettingsPage.Language
                                search = ""
                            },
                        )
                    }
                }
                val designLabel = stringResource(R.string.settings_design)
                if (designLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = designLabel,
                            icon = R.drawable.ic_contrast,
                            detail = stringResource(designMode.label),
                            onClick = { page = SettingsPage.Appearance; search = "" },
                        )
                    }
                }
                val themesLabel = stringResource(R.string.settings_themes)
                if (themesLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = themesLabel,
                            icon = R.drawable.ic_palette,
                            detail = stringResource(terminalThemePreset.label),
                            onClick = { page = SettingsPage.Themes; search = "" },
                        )
                    }
                }
                val fontLabel = stringResource(R.string.terminal_font_title)
                if (fontLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = fontLabel,
                            icon = R.drawable.ic_settings,
                            detail = fontName,
                            onClick = {
                                fontParent = SettingsPage.Root
                                page = SettingsPage.Font
                                search = ""
                            },
                        )
                    }
                }
                val cursorLabel = stringResource(R.string.settings_cursor)
                val cursorTerms = listOf(
                    cursorLabel,
                    stringResource(R.string.cursor_style),
                    stringResource(R.string.cursor_blink),
                    stringResource(R.string.cursor_force_style),
                )
                if (cursorTerms.any { it.lowercase().contains(query) }) {
                    add {
                        CategoryNavRow(
                            label = cursorLabel,
                            icon = R.drawable.ic_sessions,
                            detail = stringResource(cursorSettings.style.label),
                            onClick = { page = SettingsPage.Terminal; search = "" },
                        )
                    }
                }
                val keyBarLabel = stringResource(R.string.keybar_title)
                if (keyBarLabel.lowercase().contains(query)) {
                    add {
                        SheetItem(
                            keyBarLabel,
                            icon = R.drawable.ic_keyboard,
                            detail = stringResource(if (keyBar) R.string.keybar_always else R.string.keybar_auto),
                            keepOpen = true,
                            onClick = { onKeyBar(!keyBar) },
                        )
                    }
                }
                val customizeKeyBarLabel = stringResource(R.string.keybar_customize_title)
                val customizeKeyBarTerms = listOf(
                    customizeKeyBarLabel,
                    keyBarLabel,
                    "shift",
                    "alt",
                    "ctrl",
                    "custom",
                    "key",
                    "自定义",
                    "自訂",
                )
                if (customizeKeyBarTerms.any { it.lowercase().contains(query) }) {
                    add {
                        CategoryNavRow(
                            label = customizeKeyBarLabel,
                            icon = R.drawable.ic_edit,
                            count = keyBarItems.size,
                            onClick = {
                                keyBarParent = SettingsPage.Root
                                editor = null
                                page = SettingsPage.KeyBar
                                search = ""
                            },
                        )
                    }
                }
                val quickLabel = stringResource(R.string.quick_commands_title)
                if (quickLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = quickLabel,
                            icon = R.drawable.ic_bolt,
                            count = quickCommands.size.takeIf { it > 0 },
                            onClick = {
                                quickCommandsParent = SettingsPage.Root
                                editor = null
                                page = SettingsPage.QuickCommands
                                search = ""
                            },
                        )
                    }
                }
                val diagLabel = stringResource(R.string.diagnostics)
                if (diagLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = diagLabel,
                            icon = R.drawable.ic_build,
                            detail = stringResource(if (recording) R.string.diagnostics_state_on else R.string.diagnostics_state_off),
                            onClick = {
                                page = SettingsPage.Diagnostics
                                search = ""
                            },
                        )
                    }
                }
                val hostsLabel = stringResource(R.string.settings_remote_hosts)
                if (hostsLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = hostsLabel,
                            icon = R.drawable.ic_host,
                            count = hosts.size,
                            onClick = { page = SettingsPage.RemoteHosts; search = "" },
                        )
                    }
                }
                val sshKeysLabel = stringResource(R.string.ssh_keys_title)
                if (sshKeysLabel.lowercase().contains(query)) {
                    add {
                        CategoryNavRow(
                            label = sshKeysLabel,
                            icon = R.drawable.ic_key,
                            count = sshKeys.size,
                            onClick = {
                                sshKeysRoute = SshKeysRoute.List
                                page = SettingsPage.SshKeys
                                search = ""
                            },
                        )
                    }
                }
            }
            if (matches.isEmpty()) {
                Text(
                    stringResource(R.string.search_none),
                    color = Colors.muted,
                    fontSize = TextStyles.subhead,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            } else {
                Group { matches.forEach { it() } }
            }
        } else {
            AnimatedContent(
                targetState = page,
                transitionSpec = { sheetPageTransition(forward = targetState.depth > initialState.depth) },
                label = "settingsPage",
            ) { currentPage ->
                Column(Modifier.fillMaxWidth()) {
                    when (currentPage) {
                        SettingsPage.Root -> {
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_group_general),
                                    icon = R.drawable.ic_settings,
                                    onClick = { page = SettingsPage.General },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_remote_hosts),
                                    icon = R.drawable.ic_host,
                                    count = hosts.size,
                                    onClick = { page = SettingsPage.RemoteHosts },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.ssh_keys_title),
                                    icon = R.drawable.ic_key,
                                    count = sshKeys.size,
                                    onClick = {
                                        sshKeysRoute = SshKeysRoute.List
                                        page = SettingsPage.SshKeys
                                    },
                                )
                            }
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_design),
                                    icon = R.drawable.ic_contrast,
                                    detail = stringResource(designMode.label),
                                    onClick = { page = SettingsPage.Appearance },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_themes),
                                    icon = R.drawable.ic_palette,
                                    detail = stringResource(terminalThemePreset.label),
                                    onClick = { page = SettingsPage.Themes },
                                )
                            }
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_group_terminal),
                                    icon = R.drawable.ic_sessions,
                                    onClick = { page = SettingsPage.Terminal },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_keyboard),
                                    icon = R.drawable.ic_keyboard,
                                    onClick = { page = SettingsPage.Keyboard },
                                )
                            }
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_developer),
                                    icon = R.drawable.ic_build,
                                    detail = stringResource(if (recording) R.string.diagnostics_state_on else R.string.diagnostics_state_off),
                                    onClick = { page = SettingsPage.Diagnostics },
                                )
                            }
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_group_about),
                                    icon = R.drawable.ic_info,
                                    detail = BuildConfig.VERSION_NAME,
                                    onClick = { page = SettingsPage.About },
                                )
                            }
                        }

                        SettingsPage.General -> {
                            Group(stringResource(R.string.settings_group_connection)) {
                                CategoryNavRow(
                                    label = stringResource(R.string.tailscale_title),
                                    icon = R.drawable.ic_tailnet,
                                    detail = tailscaleDetail,
                                    onClick = { editor = SettingsEditor.Tailscale },
                                )
                                SheetItem(
                                    label = stringResource(R.string.alerts_title),
                                    icon = R.drawable.ic_notifications,
                                    detail = stringResource(if (alerts) R.string.alerts_on else R.string.alerts_off),
                                    keepOpen = true,
                                    onClick = onAlerts,
                                )
                            }
                            Group {
                                CategoryNavRow(
                                    label = stringResource(R.string.settings_language),
                                    icon = R.drawable.ic_host_globe,
                                    detail = appLanguageLabel(appLanguage),
                                    onClick = {
                                        languageParent = SettingsPage.General
                                        page = SettingsPage.Language
                                    },
                                )
                            }
                        }

                        SettingsPage.Language -> {
                            Group(icons = false, selectable = true) {
                                for (option in AppLanguage.entries) {
                                    SheetItem(
                                        label = appLanguageLabel(option),
                                        marked = option == appLanguage,
                                        keepOpen = true,
                                        onClick = { onAppLanguage(option) },
                                    )
                                }
                            }
                        }

                        SettingsPage.RemoteHosts -> {
                            if (hosts.isNotEmpty()) {
                                Group(stringResource(R.string.settings_remote_hosts)) {
                                    hosts.forEach { host ->
                                        val st = hostStates[host.id]
                                        SheetItem(
                                            label = host.label,
                                            icon = host.icon.drawableRes,
                                            detail = if (st == null) stringResource(R.string.host_not_connected) else phaseText(
                                                st
                                            ),
                                            keepOpen = true,
                                            onClick = { editor = SettingsEditor.HostDraft(host) },
                                        )
                                    }
                                }
                            }
                            Group {
                                SheetItem(
                                    label = stringResource(R.string.action_add_host),
                                    color = Colors.accent,
                                    icon = R.drawable.ic_add,
                                    keepOpen = true,
                                    onClick = { editor = SettingsEditor.HostDraft(null) },
                                )
                            }
                        }

                        SettingsPage.Appearance -> {
                            Group(icons = false) {
                                for (option in DesignMode.entries) {
                                    SheetItem(
                                        label = stringResource(option.label),
                                        marked = option == designMode,
                                        keepOpen = true,
                                        onClick = { onDesignMode(option) },
                                    )
                                }
                            }
                        }

                        SettingsPage.Themes -> {
                            Group {
                                for (preset in TerminalThemePreset.entries) {
                                    SheetItem(
                                        label = stringResource(preset.label),
                                        marked = preset == terminalThemePreset,
                                        keepOpen = true,
                                        icon = preset.mark,
                                        onClick = { onTerminalThemePreset(preset) },
                                    )
                                }
                            }
                        }

                        SettingsPage.Terminal -> {
                            Spacer(Modifier.height(Space.m))
                            TerminalPreviewCard(
                                typeface = terminalTypeface,
                                fontSizeSp = fontSizeSp,
                                cursorSettings = cursorSettings,
                            )
                            Group(stringResource(R.string.settings_typography), icons = false) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .clickable(role = Role.Button) {
                                            fontParent = SettingsPage.Terminal
                                            page = SettingsPage.Font
                                        }
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        stringResource(R.string.terminal_font_title),
                                        color = Colors.ink,
                                        fontSize = TextStyles.body,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        fontName,
                                        color = Colors.muted,
                                        fontSize = TextStyles.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 20.dp)
                                }
                                FontSizeControl(fontSizeSp = fontSizeSp, onFontSizeSp = onFontSizeSp)
                            }
                            Group(stringResource(R.string.settings_cursor), icons = false) {
                                CursorStyleRow(
                                    selected = cursorSettings.style,
                                    onSelect = { onCursorSettings(cursorSettings.copy(style = it)) },
                                )
                                CursorToggleRow(
                                    label = stringResource(R.string.cursor_blink),
                                    checked = cursorSettings.blink,
                                    onCheckedChange = { onCursorSettings(cursorSettings.copy(blink = it)) },
                                )
                                CursorToggleRow(
                                    label = stringResource(R.string.cursor_force_style),
                                    subtitle = stringResource(R.string.cursor_force_style_hint),
                                    checked = cursorSettings.forceStyle,
                                    onCheckedChange = { onCursorSettings(cursorSettings.copy(forceStyle = it)) },
                                )
                            }
                        }

                        SettingsPage.Keyboard -> {
                            Group {
                                SheetItem(
                                    label = stringResource(R.string.keybar_title),
                                    icon = R.drawable.ic_keyboard,
                                    detail = stringResource(if (keyBar) R.string.keybar_always else R.string.keybar_auto),
                                    keepOpen = true,
                                    onClick = { onKeyBar(!keyBar) },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.keybar_customize_title),
                                    icon = R.drawable.ic_edit,
                                    count = keyBarItems.size,
                                    onClick = {
                                        keyBarParent = SettingsPage.Keyboard
                                        editor = null
                                        page = SettingsPage.KeyBar
                                    },
                                )
                                CategoryNavRow(
                                    label = stringResource(R.string.quick_commands_title),
                                    icon = R.drawable.ic_bolt,
                                    count = quickCommands.size.takeIf { it > 0 },
                                    onClick = {
                                        quickCommandsParent = SettingsPage.Keyboard
                                        editor = null
                                        page = SettingsPage.QuickCommands
                                    },
                                )
                            }
                        }

                        SettingsPage.KeyBar -> {
                            KeyBarCustomizerBody(
                                items = keyBarItems,
                                onChange = onKeyBarItems,
                                onEditCustom = { editor = SettingsEditor.CustomKeyDraft(it) },
                                onReset = onResetKeyBar,
                            )
                        }

                        SettingsPage.Font -> {
                            FontSettingsBody(
                                state = terminalFont,
                                typeface = terminalTypeface,
                                cjkFallbackTypeface = terminalCjkTypeface,
                                fontSizeSp = fontSizeSp,
                                onFontSizeSp = onFontSizeSp,
                                onSelect = onSelectFont,
                                onImport = onImportFont,
                                onRemove = onRemoveFont,
                                onClearError = onClearFontError,
                            )
                        }

                        SettingsPage.SshKeys -> {
                            SshKeysBody(
                                route = sshKeysRoute,
                                onRouteChange = { sshKeysRoute = it },
                                keys = sshKeys,
                                hosts = hosts,
                                onSave = onSaveSshKey,
                                onDelete = onDeleteSshKey,
                            )
                        }

                        SettingsPage.QuickCommands -> {
                            QuickCommandsList(
                                commands = quickCommands,
                                onEdit = { editor = SettingsEditor.QuickCommandDraft(it) },
                                onDelete = onDeleteQuickCommand,
                            )
                        }

                        SettingsPage.Diagnostics -> {
                            DiagnosticsBody(
                                buildReport = buildDiagnosticReport,
                                onReview = { text ->
                                    if (page == SettingsPage.Diagnostics && editor == null) {
                                        diagnosticsPreview = text
                                        page = SettingsPage.DiagnosticsPreview
                                    }
                                },
                                onRecordingChanged = onRecordingChanged,
                            )
                        }

                        SettingsPage.DiagnosticsPreview -> {
                            diagnosticsPreview?.let { text ->
                                ReportPreviewBody(
                                    text = text,
                                    buildReport = buildDiagnosticReport,
                                )
                            }
                        }

                        SettingsPage.About -> {
                            if (BuildConfig.SELF_UPDATE) {
                                Group(stringResource(R.string.settings_group_version)) {
                                    SheetItem(
                                        label = stringResource(R.string.update_channel),
                                        icon = R.drawable.ic_swap,
                                        detail = stringResource(
                                            if (channel == UpdateChannel.Preview) R.string.update_channel_preview else R.string.update_channel_stable,
                                        ),
                                        keepOpen = true,
                                        onClick = {
                                            val next =
                                                if (channel == UpdateChannel.Preview) UpdateChannel.Stable else UpdateChannel.Preview
                                            onChannel(next)
                                            toast(
                                                context,
                                                if (next == UpdateChannel.Preview) switchedToPreview else switchedToStable
                                            )
                                        },
                                    )
                                    SheetItem(
                                        label = stringResource(R.string.update_title),
                                        icon = R.drawable.ic_arrow_down,
                                        detail = updateDetail(update),
                                        keepOpen = true,
                                        onClick = onUpdate,
                                    )
                                }
                            }
                            Group {
                                SheetItem(stringResource(R.string.settings_source), icon = R.drawable.ic_open_in_new) {
                                    openLink(context, SOURCE_URL)
                                }
                            }
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                                Text(
                                    "RexPocket ${BuildConfig.VERSION_NAME}",
                                    color = Colors.muted,
                                    fontSize = TextStyles.label,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    stringResource(R.string.settings_credits),
                                    color = Colors.muted,
                                    fontSize = TextStyles.label,
                                    lineHeight = labelLeading,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom search bar on the root settings page
        if (page == SettingsPage.Root) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .glassCard(RoundedCornerShape(50))
                    .padding(start = 16.dp, end = if (search.isNotEmpty()) 4.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(R.drawable.ic_search, Colors.muted, size = 20.dp)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (search.isEmpty()) {
                        Text(
                            stringResource(R.string.settings_search_hint),
                            color = Colors.muted,
                            fontSize = TextStyles.body,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = search,
                        onValueChange = { search = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Colors.ink, fontSize = TextStyles.body),
                        cursorBrush = SolidColor(Colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (search.isNotEmpty()) {
                    RoundButton(
                        R.drawable.ic_close,
                        stringResource(R.string.action_clear),
                        { search = "" },
                        tint = Colors.muted,
                        size = 38.dp,
                        iconSize = 18.dp,
                    )
                }
            }
        }
    }

    val scrollKey = Triple(page, if (page == SettingsPage.SshKeys) sshKeysRoute else null, editor)
    ActionSheet(onDismiss = onDismiss, imeAware = true, scrollKey = scrollKey) {
        BackHandler(enabled = goBack != null) { goBack?.invoke() }
        AnimatedContent(
            targetState = editor,
            contentKey = { it },
            transitionSpec = { sheetPageTransition(forward = targetState != null) },
            label = "settingsEditor",
        ) { activeEditor ->
            Column(Modifier.fillMaxWidth()) {
                when (activeEditor) {
                    is SettingsEditor.QuickCommandDraft -> QuickCommandsEditor(
                        initial = activeEditor.command,
                        isNew = quickCommands.none { it.id == activeEditor.command.id },
                        onCancel = ::closeEditor,
                        onSave = { saved ->
                            onSaveQuickCommand(saved)
                            closeEditor()
                        },
                    )

                    is SettingsEditor.CustomKeyDraft -> CustomKeyEditor(
                        initial = activeEditor.item,
                        isNew = keyBarItems.none { it.id == activeEditor.item.id },
                        onCancel = ::closeEditor,
                        onSave = { saved ->
                            onKeyBarItems(keyBarItems.upsertCustom(saved))
                            closeEditor()
                        },
                        onDelete = {
                            onKeyBarItems(keyBarItems.removeById(activeEditor.item.id))
                            closeEditor()
                        },
                    )

                    is SettingsEditor.HostDraft -> HostEditor(
                        initial = activeEditor.host,
                        tailscale = tailscale,
                        existingHosts = hosts,
                        sshKeys = sshKeys,
                        onSaveSshKey = onSaveSshKey,
                        onManageSshKeys = onManageSshKeys,
                        onCancel = ::closeEditor,
                        onDelete = activeEditor.host?.let { target ->
                            {
                                onDeleteHost(target.id)
                                closeEditor()
                            }
                        },
                        onSave = { saved ->
                            onSaveHost(saved)
                            closeEditor()
                        },
                        onJoinTailnet = {
                            keyboard?.hide()
                            editor = SettingsEditor.Tailscale
                        },
                    )

                    SettingsEditor.Tailscale -> TailscaleEditor(
                        initial = tailscale,
                        status = tailscaleStatus,
                        error = tailnetError,
                        onCancel = ::closeEditor,
                        onJoin = { name ->
                            onJoinTailnet(name)
                            closeEditor()
                        },
                        onUseExternal = {
                            onUseExternalTailscale()
                            closeEditor()
                        },
                        onLeave = {
                            onLeaveTailnet()
                            closeEditor()
                        },
                    )

                    null -> browseContent()
                }
            }
        }
    }
}

@Composable
private fun CategoryNavRow(
    label: String,
    @DrawableRes icon: Int,
    detail: String? = null,
    count: Int? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Colors.muted, size = 24.dp)
        Spacer(Modifier.width(16.dp))
        Text(
            label,
            color = Colors.ink,
            fontSize = TextStyles.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (count != null) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(Colors.key)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    count.toString(),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.width(6.dp))
        } else if (detail != null) {
            Text(detail, color = Colors.muted, fontSize = TextStyles.label, maxLines = 1)
            Spacer(Modifier.width(6.dp))
        }
        Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 20.dp)
    }
}

@Composable
private fun TerminalPreviewCard(
    typeface: Typeface,
    fontSizeSp: Float,
    cursorSettings: TerminalCursorSettings,
) {
    val family = remember(typeface) { FontFamily(typeface) }
    val appDark = Colors.appIsDark
    val termColors = Colors.terminalPreset.colors(appDark)
    val fontSize = fontSizeSp.sp
    val lineHeight = (fontSize.value * 1.45f).sp
    val density = LocalDensity.current
    var blinkOn by remember { mutableStateOf(true) }
    LaunchedEffect(cursorSettings.blink, cursorSettings.style) {
        blinkOn = true
        if (!cursorSettings.blink) return@LaunchedEffect
        while (true) {
            delay(530L)
            blinkOn = !blinkOn
        }
    }
    val previewShape = RoundedCornerShape(Radius.card)
    val previewTint = terminalPreviewTint(termColors.background, appDark)
    Column(
        Modifier
            .fillMaxWidth()
            .glassCard(shape = previewShape, surfaceColor = previewTint)
            .padding(horizontal = Space.l, vertical = 14.dp),
    ) {
        Text(
            buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        color = termColors.palette.getOrNull(6) ?: termColors.foreground.copy(alpha = 0.55f)
                    )
                ) { append("~/rexpocket ") }
                withStyle(
                    SpanStyle(
                        color = termColors.palette.getOrNull(5) ?: termColors.foreground
                    )
                ) { append("main ") }
                withStyle(SpanStyle(color = termColors.palette.getOrNull(2) ?: Colors.ok)) { append("✓") }
            },
            fontFamily = family,
            fontSize = fontSize,
            lineHeight = lineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = termColors.palette.getOrNull(13) ?: termColors.cursor,
                            fontWeight = FontWeight.SemiBold
                        )
                    ) { append("$ ") }
                    withStyle(SpanStyle(color = termColors.foreground)) { append("git status") }
                },
                fontFamily = family,
                fontSize = fontSize,
                lineHeight = lineHeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val cursorHeight = with(density) { lineHeight.toDp() }
            val cursorWidth = with(density) { (fontSize * 0.62f).toDp() }
            Box(Modifier.size(width = cursorWidth, height = cursorHeight)) {
                if (!cursorSettings.blink || blinkOn) {
                    when (cursorSettings.style) {
                        TerminalCursorStyle.Block -> Box(Modifier.fillMaxSize().background(termColors.cursor))
                        TerminalCursorStyle.Bar -> Box(
                            Modifier
                                .align(Alignment.CenterStart)
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(termColors.cursor),
                        )

                        TerminalCursorStyle.Underline -> Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(termColors.cursor),
                        )
                    }
                }
            }
        }
        Text(
            buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        color = termColors.palette.getOrNull(4) ?: termColors.foreground.copy(alpha = 0.55f)
                    )
                ) { append("-> != === ") }
                withStyle(
                    SpanStyle(
                        color = termColors.palette.getOrNull(3) ?: Colors.amber,
                        fontWeight = FontWeight.Bold
                    )
                ) { append("bold ") }
                withStyle(
                    SpanStyle(
                        color = termColors.palette.getOrNull(1) ?: termColors.cursor,
                        fontStyle = FontStyle.Italic
                    )
                ) { append("italic") }
            },
            fontFamily = family,
            fontSize = fontSize,
            lineHeight = lineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun FontSizeControl(
    fontSizeSp: Float,
    onFontSizeSp: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.settings_font_size),
                color = Colors.ink,
                fontSize = TextStyles.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                formatFontSizeSp(fontSizeSp),
                color = Colors.muted,
                fontSize = TextStyles.label,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FontStepChip("A−") { onFontSizeSp(fontSizeSp - 1f) }
                FontStepChip(stringResource(R.string.font_size_default)) { onFontSizeSp(DEFAULT_FONT_SIZE_SP) }
                FontStepChip("A+") { onFontSizeSp(fontSizeSp + 1f) }
            }
        }
        GlassSlider(
            value = fontSizeSp,
            onValueChange = onFontSizeSp,
            valueRange = MIN_FONT_SIZE_SP..MAX_FONT_SIZE_SP,
            steps = (MAX_FONT_SIZE_SP - MIN_FONT_SIZE_SP).toInt() - 1,
        )
    }
}

@Composable
private fun FontStepChip(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .glassPressScale(interaction, pressedScale = 0.94f)
                .clip(CircleShape)
                .background(Colors.key)
                .indication(interaction, LocalIndication.current)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = Colors.ink, fontSize = TextStyles.label, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun CursorStyleRow(
    selected: TerminalCursorStyle,
    onSelect: (TerminalCursorStyle) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.cursor_style),
            color = Colors.ink,
            fontSize = TextStyles.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier
                .clip(CircleShape)
                .background(Colors.key)
                .padding(horizontal = 2.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (option in TerminalCursorStyle.entries) {
                val active = option == selected
                val description = stringResource(option.label)
                val optionInteraction = remember(option) { MutableInteractionSource() }
                val bg by animateColorAsState(
                    targetValue = if (active) Colors.accentFill else Colors.clear,
                    animationSpec = tween(150),
                    label = "cursorSegmentBg",
                )
                val tint by animateColorAsState(
                    targetValue = if (active) Colors.onAccent else Colors.muted,
                    animationSpec = tween(150),
                    label = "cursorSegmentTint",
                )
                Box(
                    Modifier
                        .size(width = 50.dp, height = 48.dp)
                        .selectable(
                            selected = active,
                            interactionSource = optionInteraction,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .semantics { contentDescription = description }
                        .padding(horizontal = 2.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .glassPressScale(optionInteraction, pressedScale = 0.93f)
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(bg)
                            .indication(optionInteraction, LocalIndication.current),
                        contentAlignment = Alignment.Center,
                    ) {
                        CursorShapeGlyph(option, tint)
                    }
                }
            }
        }
    }
}

@Composable
private fun CursorShapeGlyph(style: TerminalCursorStyle, tint: Color) {
    when (style) {
        TerminalCursorStyle.Block -> Box(
            Modifier
                .size(width = 7.dp, height = 14.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(tint),
        )

        TerminalCursorStyle.Bar -> Box(
            Modifier
                .size(width = 2.dp, height = 14.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(tint),
        )

        TerminalCursorStyle.Underline -> Box(
            Modifier.size(14.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                Modifier
                    .padding(bottom = 1.dp)
                    .size(width = 11.dp, height = 2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(tint),
            )
        }
    }
}

@Composable
private fun CursorToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 64.dp else 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = if (subtitle != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = Colors.ink,
                fontSize = TextStyles.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    lineHeight = labelLeading,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        GlassSwitch(checked = checked)
    }
}

private val TerminalCursorStyle.label: Int
    get() = when (this) {
        TerminalCursorStyle.Block -> R.string.cursor_style_block
        TerminalCursorStyle.Bar -> R.string.cursor_style_bar
        TerminalCursorStyle.Underline -> R.string.cursor_style_underline
    }

@Composable
private fun appLanguageLabel(language: AppLanguage): String = when (language) {
    AppLanguage.System -> stringResource(R.string.design_system)
    AppLanguage.English -> "English"
    AppLanguage.SimplifiedChinese -> "简体中文"
    AppLanguage.TraditionalChinese -> "繁體中文"
}

private val DesignMode.label: Int
    get() = when (this) {
        DesignMode.System -> R.string.design_system
        DesignMode.Light -> R.string.design_light
        DesignMode.Dark -> R.string.design_dark
    }

private val TerminalThemePreset.label: Int
    get() = when (this) {
        TerminalThemePreset.Auto -> R.string.theme_auto
        TerminalThemePreset.MerinoLight -> R.string.theme_merino_light
        TerminalThemePreset.SlateDark -> R.string.theme_slate_dark
        TerminalThemePreset.PureBlack -> R.string.theme_pure_black
        TerminalThemePreset.SolarizedLight -> R.string.theme_solarized_light
        TerminalThemePreset.TokyoNight -> R.string.theme_tokyo_night
        TerminalThemePreset.Dracula -> R.string.theme_dracula
    }
