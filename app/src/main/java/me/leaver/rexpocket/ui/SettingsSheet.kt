package me.leaver.rexpocket.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Resources
import android.graphics.Typeface
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.UpdateChannel
import me.leaver.rexpocket.core.removeById
import me.leaver.rexpocket.core.upsertCustom
import me.leaver.rexpocket.data.AppLanguage
import me.leaver.rexpocket.data.ClipboardReadPolicy
import me.leaver.rexpocket.data.DEFAULT_FONT_SIZE_SP
import me.leaver.rexpocket.data.DesignMode
import me.leaver.rexpocket.data.FontCatalog
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.ImportedFont
import me.leaver.rexpocket.data.MAX_FONT_SIZE_SP
import me.leaver.rexpocket.data.MIN_FONT_SIZE_SP
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.data.SYSTEM_FONT
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.data.TerminalCursorSettings
import me.leaver.rexpocket.data.TerminalCursorStyle
import me.leaver.rexpocket.data.TerminalThemePreset
import me.leaver.rexpocket.data.formatFontSizeSp
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.net.TailscaleStatus
import me.leaver.rexpocket.update.UpdateState
import kotlin.time.Duration.Companion.milliseconds

/** Where the credit for the interface goes; the README carries the long version. */
private const val SOURCE_URL = "https://github.com/angao/rexpocket"

internal enum class SettingsStart { Root, QuickCommands, AddQuickCommand }

private sealed interface SettingsDest {
    sealed interface Page : SettingsDest
    sealed interface FullEditor : SettingsDest

    data object Root : Page
    data object General : Page
    data object Language : Page
    data object RemoteHosts : Page
    data object SshKeys : Page
    data object Appearance : Page
    data object Themes : Page
    data object Terminal : Page
    data object Font : Page
    data object Keyboard : Page
    data object KeyBar : Page
    data object QuickCommands : Page
    data object Diagnostics : Page
    data class DiagnosticsPreview(val text: String) : Page
    data object About : Page

    data object SshKeyImport : FullEditor
    data class QuickCommandDraft(val command: QuickCommand) : FullEditor
    data class CustomKeyDraft(val item: KeyBarItem.Custom) : FullEditor
    data class HostDraft(val edit: PendingHostEdit) : FullEditor
    data object Tailscale : FullEditor
}

@Composable
internal fun SettingsSheet(
    appLanguage: AppLanguage,
    onToggleAlerts: (Boolean) -> Unit,
    onAppLanguage: (AppLanguage) -> Unit,
    onImportFont: () -> Unit,
    onUpdate: (UpdateState) -> Unit,
    onRequestCameraPermission: ((Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    start: SettingsStart = SettingsStart.Root,
) {
    val model = rexViewModel()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var stack by remember(start) {
        mutableStateOf<List<SettingsDest>>(
            when (start) {
                SettingsStart.Root -> listOf(SettingsDest.Root)

                SettingsStart.QuickCommands -> listOf(SettingsDest.QuickCommands)

                SettingsStart.AddQuickCommand -> listOf(
                    SettingsDest.QuickCommands,
                    SettingsDest.QuickCommandDraft(
                        QuickCommand(id = HostStore.newId(), label = "", command = "", submit = true),
                    ),
                )
            },
        )
    }
    var search by remember { mutableStateOf("") }
    val recording by Diagnostics.captureState.collectSelectedAsState { it != null }
    var showConnectChooser by remember { mutableStateOf(false) }
    val current = stack.last()

    fun push(dest: SettingsDest) {
        keyboard?.hide()
        stack = stack + dest
    }

    fun pop() {
        keyboard?.hide()
        if (stack.size > 1) stack = stack.dropLast(1)
    }

    val canPop = stack.size > 1

    ActionSheet(
        onDismiss = onDismiss,
        imeAware = true,
        maxHeightFraction = if (current == SettingsDest.KeyBar) SHEET_THREE_QUARTER_HEIGHT else 1f,
        scrollKey = current,
    ) {
        val dismissGuard = LocalSheetDismissGuard.current
        val backProgress = remember { Animatable(0f) }
        val backEdge = remember { MutableRef(BackEventCompat.EDGE_LEFT) }
        PredictiveBackHandler(enabled = canPop) { progress ->
            try {
                progress.collect { event ->
                    backEdge.value = event.swipeEdge
                    backProgress.snapTo(event.progress.coerceIn(0f, 1f))
                }
                if (dismissGuard == null || dismissGuard.allowDismiss(::pop)) {
                    backProgress.snapTo(0f)
                    pop()
                } else {
                    backProgress.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 360f))
                }
            } catch (_: CancellationException) {
                backProgress.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 360f))
            }
        }
        AnimatedContent(
            targetState = stack,
            contentKey = { it.last() },
            transitionSpec = {
                val forward = targetState.size > initialState.size ||
                    (targetState.size == initialState.size && targetState.last() == SettingsDest.Tailscale)
                sheetPageTransition(forward = forward)
            },
            label = "settingsDest",
            modifier = Modifier.graphicsLayer {
                val p = backProgress.value
                if (p > 0f) {
                    val dir = if (backEdge.value == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    translationX = dir * size.width * 0.12f * p
                    val s = lerp(1f, 0.97f, p)
                    scaleX = s
                    scaleY = s
                    alpha = lerp(1f, 0.86f, p)
                }
            },
        ) { activeStack ->
            val dest = activeStack.last()
            val canGoBack = activeStack.size > 1
            // Unregister any exiting editor's dismiss guard immediately when stack pops/pushes
            // so taps/pulls during the exit animation never trigger a stale discard dialog.
            CompositionLocalProvider(
                LocalSheetDismissGuard provides if (activeStack == stack) dismissGuard else null,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    when (dest) {
                        is SettingsDest.FullEditor -> when (dest) {
                            SettingsDest.SshKeyImport -> SshKeyImportContent(
                                onCancel = ::pop,
                                onImported = { saved ->
                                    model.saveSshKey(saved)
                                    pop()
                                },
                            )

                            is SettingsDest.QuickCommandDraft -> SettingsQuickCommandEditor(
                                command = dest.command,
                                onClose = ::pop,
                            )

                            is SettingsDest.CustomKeyDraft -> SettingsCustomKeyEditor(
                                item = dest.item,
                                onClose = ::pop,
                            )

                            is SettingsDest.HostDraft -> HostEditorHost(
                                initial = dest.edit.host,
                                initialDraft = dest.edit.draft,
                                onDismiss = ::pop,
                                onJoinTailnet = { unsavedDraft ->
                                    keyboard?.hide()
                                    stack = buildList {
                                        addAll(stack.dropLast(1))
                                        if (unsavedDraft != null) {
                                            add(dest.copy(edit = dest.edit.copy(draft = unsavedDraft)))
                                        }
                                        add(SettingsDest.Tailscale)
                                    }
                                },
                            )

                            SettingsDest.Tailscale -> TailscaleEditorHost(
                                onDismiss = ::pop,
                            )
                        }

                        is SettingsDest.Page -> {
                            val title = when (dest) {
                                SettingsDest.Root -> stringResource(R.string.settings)
                                SettingsDest.General -> stringResource(R.string.settings_group_general)
                                SettingsDest.Language -> stringResource(R.string.settings_language)
                                SettingsDest.RemoteHosts -> stringResource(R.string.settings_remote_hosts)
                                SettingsDest.SshKeys -> stringResource(R.string.ssh_keys_title)
                                SettingsDest.Appearance -> stringResource(R.string.settings_design)
                                SettingsDest.Themes -> stringResource(R.string.settings_themes)
                                SettingsDest.Terminal -> stringResource(R.string.settings_group_terminal)
                                SettingsDest.Font -> stringResource(R.string.terminal_font_title)
                                SettingsDest.Keyboard -> stringResource(R.string.settings_keyboard)
                                SettingsDest.KeyBar -> stringResource(R.string.keybar_customize_title)
                                SettingsDest.QuickCommands -> stringResource(R.string.quick_commands_title)
                                SettingsDest.Diagnostics -> stringResource(R.string.diagnostics)
                                is SettingsDest.DiagnosticsPreview -> stringResource(R.string.diagnostics_review)
                                SettingsDest.About -> stringResource(R.string.settings_group_about)
                            }
                            SheetHeader(
                                title = title,
                                onBack = if (canGoBack) (::pop) else null,
                            )

                            val query = search.trim()
                            if (dest == SettingsDest.Root && query.isNotEmpty()) {
                                SettingsSearchResults(
                                    query = query,
                                    appLanguage = appLanguage,
                                    recording = recording,
                                    onToggleAlerts = onToggleAlerts,
                                    onPush = { next ->
                                        search = ""
                                        push(next)
                                    },
                                )
                            } else {
                                when (dest) {
                                    SettingsDest.Root -> SettingsRootPage(
                                        recording = recording,
                                        onPush = ::push,
                                    )

                                    SettingsDest.General -> SettingsGeneralPage(
                                        appLanguage = appLanguage,
                                        onToggleAlerts = onToggleAlerts,
                                        onOpenLanguage = { push(SettingsDest.Language) },
                                    )

                                    SettingsDest.Language -> {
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

                                    SettingsDest.RemoteHosts -> SettingsRemoteHostsPage(
                                        onEditHost = { push(SettingsDest.HostDraft(PendingHostEdit(it))) },
                                        onAddHost = { showConnectChooser = true },
                                        onOpenSshKeys = { push(SettingsDest.SshKeys) },
                                    )

                                    SettingsDest.Appearance -> SettingsAppearancePage()

                                    SettingsDest.Themes -> SettingsThemesPage()

                                    SettingsDest.Terminal -> SettingsTerminalPage(
                                        onOpenFont = { push(SettingsDest.Font) },
                                    )

                                    SettingsDest.Keyboard -> SettingsKeyboardPage(
                                        onOpenKeyBar = { push(SettingsDest.KeyBar) },
                                        onOpenQuickCommands = { push(SettingsDest.QuickCommands) },
                                    )

                                    SettingsDest.KeyBar -> SettingsKeyBarPage(
                                        onEditCustom = { push(SettingsDest.CustomKeyDraft(it)) },
                                    )

                                    SettingsDest.Font -> SettingsFontPage(
                                        onImportFont = onImportFont,
                                    )

                                    SettingsDest.SshKeys -> SettingsSshKeysPage(
                                        onImport = { push(SettingsDest.SshKeyImport) },
                                    )

                                    SettingsDest.QuickCommands -> SettingsQuickCommandsPage(
                                        onEdit = { push(SettingsDest.QuickCommandDraft(it)) },
                                    )

                                    SettingsDest.Diagnostics -> {
                                        DiagnosticsBody(
                                            buildReport = model::buildDiagnosticReport,
                                            onReview = { text ->
                                                if (stack.last() == SettingsDest.Diagnostics) {
                                                    push(SettingsDest.DiagnosticsPreview(text))
                                                }
                                            },
                                        )
                                    }

                                    is SettingsDest.DiagnosticsPreview -> {
                                        ReportPreviewBody(
                                            text = dest.text,
                                            buildReport = model::buildDiagnosticReport,
                                        )
                                    }

                                    SettingsDest.About -> SettingsAboutPage(
                                        onUpdate = onUpdate,
                                    )
                                }
                            }

                            // Bottom search bar on the root settings page
                            if (dest == SettingsDest.Root) {
                                Spacer(Modifier.height(16.dp))
                                SheetSearchBar(
                                    value = search,
                                    onValueChange = { search = it },
                                    placeholder = stringResource(R.string.settings_search_hint),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConnectChooser) {
        ConnectHostChooserSheet(
            onManual = {
                showConnectChooser = false
                push(SettingsDest.HostDraft(PendingHostEdit(null)))
            },
            onScanned = { link ->
                showConnectChooser = false
                model.startPairing(link)
            },
            onRequestCameraPermission = onRequestCameraPermission,
            onDismiss = { showConnectChooser = false },
        )
    }
}

private sealed interface SettingsSearchAction {
    data class Navigate(val dest: SettingsDest) : SettingsSearchAction
    data object ToggleAlerts : SettingsSearchAction
    data object ToggleAlertOnFinished : SettingsSearchAction
    data object ToggleKeyBar : SettingsSearchAction
    data object ToggleKeyboardDoubleTap : SettingsSearchAction
}

private data class SettingsSearchEntry(
    val action: SettingsSearchAction,
    val label: String,
    @DrawableRes val icon: Int,
    val iconColor: Palette.() -> Color,
    val detail: String? = null,
    val count: Int? = null,
    val searchTerms: List<String> = emptyList(),
)

@Composable
private fun resolveTailscaleDetail(
    tailscale: TailscaleSettings,
    tailscaleStatus: TailscaleStatus,
    tailnetError: String?,
): String {
    val builtIn = tailscale.mode == TailscaleMode.BuiltIn
    return when {
        !builtIn -> stringResource(R.string.tailscale_mode_external)
        tailnetError != null || tailscaleStatus.loginLinkRejected -> stringResource(R.string.tailscale_state_failed)
        tailscale.enabled -> tailnetState(tailscaleStatus)
        else -> stringResource(R.string.tailscale_not_joined)
    }
}

private fun resolveFontName(resources: Resources, selected: String, imported: List<ImportedFont>): String =
    when (selected) {
        SYSTEM_FONT -> resources.getString(R.string.terminal_font_system)

        else -> FontCatalog.find(selected)?.name
            ?: imported.firstOrNull { it.id == selected }?.name
            ?: resources.getString(R.string.terminal_font_system)
    }

@Composable
private fun SheetScope.SettingsSearchResults(
    query: String,
    appLanguage: AppLanguage,
    recording: Boolean,
    onToggleAlerts: (Boolean) -> Unit,
    onPush: (SettingsDest) -> Unit,
) {
    val model = rexViewModel()
    val resources = LocalResources.current
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val sshKey by model.sshKey.collectAsStateWithLifecycle()
    val tailscale by model.tailscale.collectAsStateWithLifecycle()
    val tailscaleStatus by model.tailscaleStatus.collectAsStateWithLifecycle()
    val tailnetError by model.tailnetError.collectAsStateWithLifecycle()
    val alerts by model.alerts.collectAsStateWithLifecycle()
    val alertOnFinished by model.alertOnFinished.collectAsStateWithLifecycle()
    val designMode by model.designMode.collectAsStateWithLifecycle()
    val terminalThemePreset by model.terminalThemePreset.collectAsStateWithLifecycle()
    val clipboardReadPolicy by model.clipboardReadPolicy.collectAsStateWithLifecycle()
    val terminalFontSelection by model.terminalFont.collectSelectedAsState { it.selected to it.imported }
    val cursorSettings by model.terminalCursor.collectAsStateWithLifecycle()
    val keyBarItems by model.keyBarItems.collectAsStateWithLifecycle()
    val keyBar by model.keyBar.collectAsStateWithLifecycle()
    val keyboardDoubleTap by model.keyboardDoubleTap.collectAsStateWithLifecycle()
    val quickCommands by model.quickCommands.collectAsStateWithLifecycle()
    val tailscaleDetail = resolveTailscaleDetail(tailscale, tailscaleStatus, tailnetError)
    val languageLabel = appLanguageLabel(appLanguage)
    val sshKeySummary = resolveSshKeySummary(resources, hasKey = sshKey != null)
    val entries = remember(
        resources,
        tailscaleDetail,
        alerts,
        alertOnFinished,
        languageLabel,
        designMode,
        terminalThemePreset,
        clipboardReadPolicy,
        terminalFontSelection,
        cursorSettings.style,
        keyBar,
        keyboardDoubleTap,
        keyBarItems.size,
        quickCommands.size,
        recording,
        hosts.size,
        sshKeySummary,
    ) {
        val keyBarLabel = resources.getString(R.string.keybar_title)
        buildList {
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Tailscale),
                    resources.getString(R.string.tailscale_title),
                    R.drawable.ic_tailnet,
                    Palette::iconTeal,
                    detail = tailscaleDetail,
                    searchTerms = listOf("headscale", "control", "tailnet"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.ToggleAlerts,
                    resources.getString(R.string.alerts_title),
                    R.drawable.ic_notifications,
                    Palette::iconOrange,
                    detail = resolveAlertsDetail(resources, alerts),
                ),
            )
            if (alerts) {
                add(
                    SettingsSearchEntry(
                        SettingsSearchAction.ToggleAlertOnFinished,
                        resources.getString(R.string.alerts_on_finished_title),
                        R.drawable.ic_check_circle,
                        Palette::ok,
                        detail = resolveAlertsDetail(resources, alertOnFinished),
                        searchTerms = listOf("done", "idle", "finish", "完成", "空闲"),
                    ),
                )
            }
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Language),
                    resources.getString(R.string.settings_language),
                    R.drawable.ic_host_globe,
                    Palette::iconBlue,
                    detail = languageLabel,
                    searchTerms = listOf("language", "语言", "語言", "english", "中文"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Appearance),
                    resources.getString(R.string.settings_design),
                    R.drawable.ic_contrast,
                    Palette::iconIndigo,
                    detail = resources.getString(designMode.label),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Themes),
                    resources.getString(R.string.settings_themes),
                    R.drawable.ic_palette,
                    Palette::iconPurple,
                    detail = resources.getString(terminalThemePreset.label),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Font),
                    resources.getString(R.string.terminal_font_title),
                    R.drawable.ic_text_fields,
                    Palette::accent,
                    detail = resolveFontName(resources, terminalFontSelection.first, terminalFontSelection.second),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Terminal),
                    resources.getString(R.string.settings_cursor),
                    R.drawable.ic_text_select_start,
                    Palette::accent,
                    detail = resources.getString(cursorSettings.style.label),
                    searchTerms = listOf(
                        resources.getString(R.string.cursor_style),
                        resources.getString(R.string.cursor_blink),
                        resources.getString(R.string.cursor_force_style),
                    ),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Terminal),
                    resources.getString(R.string.clipboard_read_title),
                    R.drawable.ic_paste,
                    Palette::iconTeal,
                    detail = resources.getString(clipboardReadPolicy.label),
                    searchTerms = listOf("clipboard", "osc", "osc52", "剪贴板"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.ToggleKeyBar,
                    keyBarLabel,
                    R.drawable.ic_keyboard,
                    Palette::iconBlue,
                    detail = resolveKeyBarDetail(resources, keyBar),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.ToggleKeyboardDoubleTap,
                    resources.getString(R.string.keyboard_activation_title),
                    R.drawable.ic_touch_app,
                    Palette::iconTeal,
                    detail = resolveKeyboardActivationDetail(resources, keyboardDoubleTap),
                    searchTerms = listOf("tap", "double", "keyboard", "双击", "单击"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.KeyBar),
                    resources.getString(R.string.keybar_customize_title),
                    R.drawable.ic_edit,
                    Palette::iconPurple,
                    count = keyBarItems.size,
                    searchTerms = listOf(keyBarLabel, "shift", "alt", "ctrl", "custom", "key", "自定义", "自訂"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.QuickCommands),
                    resources.getString(R.string.quick_commands_title),
                    R.drawable.ic_bolt,
                    Palette::amber,
                    count = quickCommands.size.takeIf { it > 0 },
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.Diagnostics),
                    resources.getString(R.string.diagnostics),
                    R.drawable.ic_build,
                    Palette::iconOrange,
                    detail = resources.getString(
                        if (recording) R.string.diagnostics_state_on else R.string.diagnostics_state_off,
                    ),
                    searchTerms = listOf(
                        resources.getString(R.string.settings_developer),
                        "developer",
                        "log",
                        "开发者",
                        "開發者",
                    ),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.RemoteHosts),
                    resources.getString(R.string.settings_remote_hosts),
                    R.drawable.ic_host,
                    Palette::iconBlue,
                    count = hosts.size,
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.SshKeys),
                    resources.getString(R.string.ssh_keys_title),
                    R.drawable.ic_key,
                    Palette::amber,
                    detail = sshKeySummary,
                    searchTerms = listOf("ssh", "key", "trusted", "密钥", "金鑰", "信任"),
                ),
            )
            add(
                SettingsSearchEntry(
                    SettingsSearchAction.Navigate(SettingsDest.About),
                    resources.getString(R.string.settings_group_about),
                    R.drawable.ic_info,
                    Palette::iconSlate,
                    detail = BuildConfig.VERSION_NAME,
                    searchTerms = listOf("about", "version", "update", "关于", "關於", "版本", "更新"),
                ),
            )
        }
    }
    val matches = remember(entries, query) {
        entries.filter { entry ->
            entry.label.contains(query, ignoreCase = true) ||
                entry.searchTerms.any { it.contains(query, ignoreCase = true) }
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
        val palette = LocalPalette.current
        Group {
            for ((action, label, icon, resolveColor, detail, count) in matches) {
                val iconColor = palette.resolveColor()
                key(action) {
                    when (action) {
                        is SettingsSearchAction.Navigate -> CategoryNavRow(
                            label,
                            icon,
                            iconColor = iconColor,
                            detail = detail,
                            count = count,
                        ) { onPush(action.dest) }

                        SettingsSearchAction.ToggleAlerts,
                        SettingsSearchAction.ToggleAlertOnFinished,
                        SettingsSearchAction.ToggleKeyBar,
                        SettingsSearchAction.ToggleKeyboardDoubleTap,
                        -> SheetItem(
                            label,
                            icon = icon,
                            iconColor = iconColor,
                            detail = detail,
                            keepOpen = true,
                        ) {
                            when (action) {
                                SettingsSearchAction.ToggleAlerts -> onToggleAlerts(alerts)

                                SettingsSearchAction.ToggleAlertOnFinished -> model.setAlertOnFinished(!alertOnFinished)

                                SettingsSearchAction.ToggleKeyBar -> model.setKeyBar(!keyBar)

                                SettingsSearchAction.ToggleKeyboardDoubleTap ->
                                    model.setKeyboardDoubleTap(!keyboardDoubleTap)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetScope.SettingsRootPage(recording: Boolean, onPush: (SettingsDest) -> Unit) {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val tailscale by model.tailscale.collectAsStateWithLifecycle()
    val tailscaleStatus by model.tailscaleStatus.collectAsStateWithLifecycle()
    val tailnetError by model.tailnetError.collectAsStateWithLifecycle()
    val designMode by model.designMode.collectAsStateWithLifecycle()
    val terminalThemePreset by model.terminalThemePreset.collectAsStateWithLifecycle()
    val tailscaleDetail = resolveTailscaleDetail(tailscale, tailscaleStatus, tailnetError)
    Group {
        CategoryNavRow(
            label = stringResource(R.string.settings_group_general),
            icon = R.drawable.ic_settings,
            iconColor = Colors.iconSlate,
            onClick = { onPush(SettingsDest.General) },
        )
        CategoryNavRow(
            label = stringResource(R.string.settings_remote_hosts),
            icon = R.drawable.ic_host,
            iconColor = Colors.iconBlue,
            count = hosts.size,
            onClick = { onPush(SettingsDest.RemoteHosts) },
        )
        CategoryNavRow(
            label = stringResource(R.string.tailscale_title),
            icon = R.drawable.ic_tailnet,
            iconColor = Colors.iconTeal,
            detail = tailscaleDetail,
            onClick = { onPush(SettingsDest.Tailscale) },
        )
    }
    Group {
        CategoryNavRow(
            label = stringResource(R.string.settings_design),
            icon = R.drawable.ic_contrast,
            iconColor = Colors.iconIndigo,
            detail = stringResource(designMode.label),
            onClick = { onPush(SettingsDest.Appearance) },
        )
        CategoryNavRow(
            label = stringResource(R.string.settings_themes),
            icon = R.drawable.ic_palette,
            iconColor = Colors.iconPurple,
            detail = stringResource(terminalThemePreset.label),
            onClick = { onPush(SettingsDest.Themes) },
        )
    }
    Group {
        CategoryNavRow(
            label = stringResource(R.string.settings_group_terminal),
            icon = R.drawable.ic_sessions,
            iconColor = Colors.accent,
            onClick = { onPush(SettingsDest.Terminal) },
        )
        CategoryNavRow(
            label = stringResource(R.string.settings_keyboard),
            icon = R.drawable.ic_keyboard,
            iconColor = Colors.iconBlue,
            onClick = { onPush(SettingsDest.Keyboard) },
        )
    }
    Group {
        CategoryNavRow(
            label = stringResource(R.string.settings_developer),
            icon = R.drawable.ic_build,
            iconColor = Colors.iconOrange,
            detail = stringResource(if (recording) R.string.diagnostics_state_on else R.string.diagnostics_state_off),
            onClick = { onPush(SettingsDest.Diagnostics) },
        )
    }
    Group {
        CategoryNavRow(
            label = stringResource(R.string.settings_group_about),
            icon = R.drawable.ic_info,
            iconColor = Colors.iconSlate,
            detail = BuildConfig.VERSION_NAME,
            onClick = { onPush(SettingsDest.About) },
        )
    }
}

@Composable
private fun SheetScope.SettingsGeneralPage(
    appLanguage: AppLanguage,
    onToggleAlerts: (Boolean) -> Unit,
    onOpenLanguage: () -> Unit,
) {
    val model = rexViewModel()
    val resources = LocalResources.current
    val alerts by model.alerts.collectAsStateWithLifecycle()
    val alertOnFinished by model.alertOnFinished.collectAsStateWithLifecycle()
    Group {
        SheetItem(
            label = stringResource(R.string.alerts_title),
            icon = R.drawable.ic_notifications,
            iconColor = Colors.iconOrange,
            detail = resolveAlertsDetail(resources, alerts),
            keepOpen = true,
            onClick = { onToggleAlerts(alerts) },
        )
        if (alerts) {
            SheetItem(
                label = stringResource(R.string.alerts_on_finished_title),
                icon = R.drawable.ic_check_circle,
                iconColor = Colors.ok,
                detail = resolveAlertsDetail(resources, alertOnFinished),
                keepOpen = true,
                onClick = { model.setAlertOnFinished(!alertOnFinished) },
            )
            val batteryContext = LocalContext.current
            fun isIgnoringBattery(): Boolean = batteryContext.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(batteryContext.packageName) == true
            var ignoringBattery by remember(batteryContext) { mutableStateOf(isIgnoringBattery()) }
            LifecycleResumeEffect(batteryContext) {
                ignoringBattery = isIgnoringBattery()
                onPauseOrDispose {}
            }
            SheetItem(
                label = stringResource(R.string.battery_opt_title),
                icon = R.drawable.ic_battery_saver,
                iconColor = Colors.amber,
                detail = stringResource(
                    if (ignoringBattery) {
                        R.string.battery_opt_unrestricted
                    } else {
                        R.string.battery_opt_restricted
                    },
                ),
                keepOpen = true,
                onClick = {
                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        batteryContext.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        openAppSettings(batteryContext)
                    }
                },
            )
        }
        CategoryNavRow(
            label = stringResource(R.string.settings_language),
            icon = R.drawable.ic_host_globe,
            iconColor = Colors.iconBlue,
            detail = appLanguageLabel(appLanguage),
            onClick = onOpenLanguage,
        )
    }
}

@Composable
private fun SheetScope.SettingsRemoteHostsPage(
    onEditHost: (SavedHost) -> Unit,
    onAddHost: () -> Unit,
    onOpenSshKeys: () -> Unit,
) {
    val model = rexViewModel()
    val resources = LocalResources.current
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val hostStates by model.hostStates.collectAsStateWithLifecycle()
    val sshKey by model.sshKey.collectAsStateWithLifecycle()
    val sshKeySummary = resolveSshKeySummary(resources, hasKey = sshKey != null)
    var confirmDeleteHost by remember { mutableStateOf<Pair<SavedHost, AnchorBounds>?>(null) }
    if (hosts.isNotEmpty()) {
        GroupCaption(stringResource(R.string.remote_hosts_section))
        RemoteHostsCard(
            hosts = hosts,
            hostStates = hostStates,
            onEditHost = onEditHost,
            onReconnectHost = { model.reconnectHost(it.id) },
            onRequestDeleteHost = { host, anchor -> confirmDeleteHost = host to anchor },
        )
    }
    Group {
        SheetItem(
            label = stringResource(R.string.action_add_host),
            icon = R.drawable.ic_add_circle,
            iconColor = Colors.accent,
            keepOpen = true,
            onClick = onAddHost,
        )
    }
    Group(icons = false) {
        CategoryNavRow(
            label = stringResource(R.string.ssh_keys_title),
            detail = sshKeySummary,
            onClick = onOpenSshKeys,
        )
    }
    SheetFooter(stringResource(R.string.ssh_key_remote_hosts_footer))

    confirmDeleteHost?.let { (host, anchor) ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_delete_host, host.label),
            body = stringResource(R.string.confirm_delete_host_body),
            confirmLabel = stringResource(R.string.action_delete),
            destructive = true,
            anchor = anchor,
            onDismiss = { confirmDeleteHost = null },
            onConfirm = {
                confirmDeleteHost = null
                model.deleteHost(host.id)
            },
        )
    }
}

@Composable
private fun RemoteHostsCard(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    onEditHost: (SavedHost) -> Unit,
    onReconnectHost: (SavedHost) -> Unit,
    onRequestDeleteHost: (SavedHost, AnchorBounds) -> Unit,
) {
    val surfaceColor = Colors.sheetCard
    val borderColor = sheetCardBorderColor(Colors.isDark)
    val rimBrush = remember(borderColor) { SolidColor(borderColor) }
    val reconnectLabel = stringResource(R.string.action_reconnect)
    val deleteLabel = stringResource(R.string.action_delete)
    SwipeableCardGroup(
        groupKey = "remote_hosts",
        items = hosts,
        itemId = { it.id },
        cardRadius = Radius.groupCard,
        surfaceColor = surfaceColor,
        rimBrush = rimBrush,
        dividerStart = 56.dp,
        alwaysDetached = true,
        maskActionsUnderRow = true,
        primaryAction = { host ->
            SwipeAction(
                icon = R.drawable.ic_refresh,
                label = reconnectLabel,
                fill = Colors.okFill,
                contentColor = Colors.onOkFill,
                onClick = { onReconnectHost(host) },
            )
        },
        secondaryAction = { host ->
            SwipeAction(
                icon = R.drawable.ic_delete,
                label = deleteLabel,
                fill = Colors.dangerFill,
                contentColor = Colors.onDangerFill,
                onClick = { anchor -> onRequestDeleteHost(host, anchor) },
            )
        },
    ) { host ->
        RemoteHostRow(
            host = host,
            state = hostStates[host.id],
            onClick = { onEditHost(host) },
        )
    }
}

@Composable
private fun SheetScope.SettingsAppearancePage() {
    val model = rexViewModel()
    val designMode by model.designMode.collectAsStateWithLifecycle()
    Group(icons = false, selectable = true) {
        for (option in DesignMode.entries) {
            SheetItem(
                label = stringResource(option.label),
                marked = option == designMode,
                keepOpen = true,
                onClick = { model.setDesignMode(option) },
            )
        }
    }
}

@Composable
private fun SheetScope.SettingsThemesPage() {
    val model = rexViewModel()
    val terminalThemePreset by model.terminalThemePreset.collectAsStateWithLifecycle()
    Group(selectable = true) {
        for (preset in TerminalThemePreset.entries) {
            SheetItem(
                label = stringResource(preset.label),
                marked = preset == terminalThemePreset,
                keepOpen = true,
                icon = preset.mark,
                iconColor = preset.markColor(),
                onClick = { model.setTerminalThemePreset(preset) },
            )
        }
    }
}

@Composable
@ReadOnlyComposable
private fun TerminalThemePreset.markColor(): Color = when (this) {
    TerminalThemePreset.Auto -> Colors.accent
    TerminalThemePreset.SlateDark -> Colors.iconBlue
    TerminalThemePreset.Dracula -> Colors.iconPurple
}

@Composable
private fun SheetScope.SettingsTerminalPage(onOpenFont: () -> Unit) {
    val model = rexViewModel()
    val resources = LocalResources.current
    val terminalFontSelection by model.terminalFont.collectSelectedAsState { it.selected to it.imported }
    val terminalTypeface by model.terminalTypeface.collectAsStateWithLifecycle()
    val fontSizeSp by model.fontSizeSp.collectAsStateWithLifecycle()
    val cursorSettings by model.terminalCursor.collectAsStateWithLifecycle()
    val clipboardReadPolicy by model.clipboardReadPolicy.collectAsStateWithLifecycle()
    val fontName = resolveFontName(resources, terminalFontSelection.first, terminalFontSelection.second)
    Spacer(Modifier.height(Space.m))
    TerminalPreviewCard(
        typeface = terminalTypeface,
        fontSizeSp = fontSizeSp,
        cursorSettings = cursorSettings,
    )
    Group(stringResource(R.string.settings_typography), icons = false) {
        CategoryNavRow(
            label = stringResource(R.string.terminal_font_title),
            detail = fontName,
            onClick = onOpenFont,
        )
        FontSizeControl(fontSizeSp = fontSizeSp, onFontSizeSp = model::setFontSizeSp)
    }
    Group(stringResource(R.string.settings_cursor), icons = false) {
        CursorStyleRow(
            selected = cursorSettings.style,
            onSelect = { model.setTerminalCursor(cursorSettings.copy(style = it)) },
        )
        SheetSwitchRow(
            label = stringResource(R.string.cursor_blink),
            checked = cursorSettings.blink,
            onCheckedChange = { model.setTerminalCursor(cursorSettings.copy(blink = it)) },
        )
        SheetSwitchRow(
            label = stringResource(R.string.cursor_force_style),
            subtitle = stringResource(R.string.cursor_force_style_hint),
            checked = cursorSettings.forceStyle,
            onCheckedChange = { model.setTerminalCursor(cursorSettings.copy(forceStyle = it)) },
        )
    }
    Group(stringResource(R.string.clipboard_read_title), icons = false) {
        for (option in ClipboardReadPolicy.entries) {
            SheetItem(
                label = stringResource(option.label),
                marked = option == clipboardReadPolicy,
                keepOpen = true,
                onClick = { model.setClipboardReadPolicy(option) },
            )
        }
    }
}

@Composable
private fun SheetScope.SettingsKeyboardPage(onOpenKeyBar: () -> Unit, onOpenQuickCommands: () -> Unit) {
    val model = rexViewModel()
    val resources = LocalResources.current
    val keyBar by model.keyBar.collectAsStateWithLifecycle()
    val keyboardDoubleTap by model.keyboardDoubleTap.collectAsStateWithLifecycle()
    val keyBarItems by model.keyBarItems.collectAsStateWithLifecycle()
    val quickCommands by model.quickCommands.collectAsStateWithLifecycle()
    Group {
        SheetItem(
            label = stringResource(R.string.keybar_title),
            icon = R.drawable.ic_keyboard,
            iconColor = Colors.iconBlue,
            detail = resolveKeyBarDetail(resources, keyBar),
            keepOpen = true,
            onClick = { model.setKeyBar(!keyBar) },
        )
        SheetItem(
            label = stringResource(R.string.keyboard_activation_title),
            icon = R.drawable.ic_touch_app,
            iconColor = Colors.iconTeal,
            detail = resolveKeyboardActivationDetail(resources, keyboardDoubleTap),
            keepOpen = true,
            onClick = { model.setKeyboardDoubleTap(!keyboardDoubleTap) },
        )
        CategoryNavRow(
            label = stringResource(R.string.keybar_customize_title),
            icon = R.drawable.ic_edit,
            iconColor = Colors.iconPurple,
            count = keyBarItems.size,
            onClick = onOpenKeyBar,
        )
        CategoryNavRow(
            label = stringResource(R.string.quick_commands_title),
            icon = R.drawable.ic_bolt,
            iconColor = Colors.amber,
            count = quickCommands.size.takeIf { it > 0 },
            onClick = onOpenQuickCommands,
        )
    }
}

@Composable
private fun SheetScope.SettingsKeyBarPage(onEditCustom: (KeyBarItem.Custom) -> Unit) {
    val model = rexViewModel()
    val keyBarItems by model.keyBarItems.collectAsStateWithLifecycle()
    KeyBarCustomizerBody(
        items = keyBarItems,
        onChange = model::setKeyBarItems,
        onEditCustom = onEditCustom,
        onReset = model::resetKeyBarItems,
    )
}

@Composable
private fun SheetScope.SettingsFontPage(onImportFont: () -> Unit) {
    val model = rexViewModel()
    val terminalFont by model.terminalFont.collectAsStateWithLifecycle()
    val terminalTypeface by model.terminalTypeface.collectAsStateWithLifecycle()
    val terminalCjkTypeface by model.terminalCjkTypeface.collectAsStateWithLifecycle()
    val fontSizeSp by model.fontSizeSp.collectAsStateWithLifecycle()
    FontSettingsBody(
        state = terminalFont,
        typeface = terminalTypeface,
        cjkFallbackTypeface = terminalCjkTypeface,
        fontSizeSp = fontSizeSp,
        onFontSizeSp = model::setFontSizeSp,
        onSelect = model::selectTerminalFont,
        onImport = onImportFont,
        onRemove = model::removeTerminalFont,
        onClearError = model::clearTerminalFontError,
    )
}

@Composable
private fun SheetScope.SettingsSshKeysPage(onImport: () -> Unit) {
    val model = rexViewModel()
    LaunchedEffect(model) { model.refreshSecretsIfTransient() }
    val sshKey by model.sshKey.collectAsStateWithLifecycle()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    SshKeysBody(
        onImport = onImport,
        sshKey = sshKey,
        hosts = hosts,
        onSave = model::saveSshKey,
        onDelete = model::deleteSshKey,
        onForgetHostKey = { host -> model.saveHost(host.copy(sshHostKey = "")) },
    )
}

@Composable
private fun SheetScope.SettingsQuickCommandsPage(onEdit: (QuickCommand) -> Unit) {
    val model = rexViewModel()
    val quickCommands by model.quickCommands.collectAsStateWithLifecycle()
    QuickCommandsList(
        commands = quickCommands,
        onEdit = onEdit,
        onDelete = model::deleteQuickCommand,
        onReorder = model::reorderQuickCommands,
    )
}

@Composable
private fun SheetScope.SettingsAboutPage(onUpdate: (UpdateState) -> Unit) {
    val model = rexViewModel()
    val context = LocalContext.current
    val update by model.update.collectAsStateWithLifecycle()
    val channel by model.updateChannel.collectAsStateWithLifecycle()
    if (BuildConfig.SELF_UPDATE) {
        Group(stringResource(R.string.settings_group_version)) {
            SheetItem(
                label = stringResource(R.string.update_channel),
                icon = R.drawable.ic_swap,
                iconColor = Colors.iconTeal,
                detail = stringResource(
                    if (channel ==
                        UpdateChannel.Preview
                    ) {
                        R.string.update_channel_preview
                    } else {
                        R.string.update_channel_stable
                    },
                ),
                keepOpen = true,
                onClick = {
                    val next =
                        if (channel == UpdateChannel.Preview) UpdateChannel.Stable else UpdateChannel.Preview
                    model.setUpdateChannel(next)
                    toast(
                        context,
                        if (next == UpdateChannel.Preview) {
                            R.string.update_channel_switched_preview
                        } else {
                            R.string.update_channel_switched_stable
                        },
                    )
                },
            )
            SheetItem(
                label = stringResource(R.string.update_title),
                icon = R.drawable.ic_arrow_down,
                iconColor = Colors.accent,
                detail = updateDetail(update),
                keepOpen = true,
                onClick = { onUpdate(update) },
            )
        }
    }
    Group {
        SheetItem(
            stringResource(R.string.settings_source),
            icon = R.drawable.ic_open_in_new,
            iconColor = Colors.iconIndigo,
        ) {
            openLink(context, SOURCE_URL)
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
        val versionLine = if (BuildConfig.GIT_COMMIT.isNotEmpty()) {
            "RexPocket ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_COMMIT})"
        } else {
            "RexPocket ${BuildConfig.VERSION_NAME}"
        }
        Text(
            versionLine,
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

@Composable
private fun SheetScope.SettingsQuickCommandEditor(command: QuickCommand, onClose: () -> Unit) {
    val model = rexViewModel()
    val quickCommands by model.quickCommands.collectAsStateWithLifecycle()
    QuickCommandsEditor(
        initial = command,
        isNew = quickCommands.none { it.id == command.id },
        onCancel = onClose,
        onSave = { saved ->
            model.saveQuickCommand(saved)
            onClose()
        },
    )
}

@Composable
private fun SettingsCustomKeyEditor(item: KeyBarItem.Custom, onClose: () -> Unit) {
    val model = rexViewModel()
    val keyBarItems by model.keyBarItems.collectAsStateWithLifecycle()
    CustomKeyEditor(
        initial = item,
        isNew = keyBarItems.none { it.id == item.id },
        onCancel = onClose,
        onSave = { saved ->
            model.setKeyBarItems(keyBarItems.upsertCustom(saved))
            onClose()
        },
        onDelete = {
            model.setKeyBarItems(keyBarItems.removeById(item.id))
            onClose()
        },
    )
}

@Composable
private fun RemoteHostRow(host: SavedHost, state: PocketState?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(host.icon.drawableRes, Colors.iconBlue, size = 22.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                host.label,
                color = Colors.ink,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                if (host.viaPairing) {
                    stringResource(R.string.host_transport_paired)
                } else {
                    formatHostAddress(host, includeUser = true, omitDefaultSshPort = true)
                },
                color = Colors.muted,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            remoteHostStatusText(state),
            color = Colors.muted,
            fontSize = TextStyles.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        Glyph(R.drawable.ic_info, Colors.muted, size = 18.dp)
    }
}

@Composable
private fun remoteHostStatusText(state: PocketState?): String = when (state?.phase) {
    null -> stringResource(R.string.host_not_connected)

    // Keep the status compact because the host's address is already shown on the left.
    Phase.Connecting -> stringResource(R.string.status_connecting_short)

    else -> phaseText(state)
}

@Composable
private fun CategoryNavRow(
    label: String,
    @DrawableRes icon: Int? = null,
    iconColor: Color = Colors.muted,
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
        if (icon != null) {
            Glyph(icon, iconColor, size = 24.dp)
            Spacer(Modifier.width(16.dp))
        }
        if (detail != null && count == null) {
            TwoLabelRow(
                leading = {
                    Text(
                        label,
                        color = Colors.ink,
                        fontSize = TextStyles.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailing = {
                    Text(
                        detail,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                    )
                },
                gap = 12.dp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
        } else {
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
                        fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
        }
        Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 20.dp)
    }
}

@Composable
private fun TerminalPreviewCard(typeface: Typeface, fontSizeSp: Float, cursorSettings: TerminalCursorSettings) {
    val family = remember(typeface) { FontFamily(typeface) }
    val termColors = Colors.activeTerminalPreset.colors(Colors.appIsDark)
    val fontSize = fontSizeSp.sp
    val lineHeight = (fontSize.value * 1.45f).sp
    val density = LocalDensity.current
    val line1 = remember(termColors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = termColors.palette[6])) { append("~/rexpocket ") }
            withStyle(SpanStyle(color = termColors.palette[5])) { append("main ") }
            withStyle(SpanStyle(color = termColors.palette[2])) { append("✓") }
        }
    }
    val line2 = remember(termColors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = termColors.palette[13], fontWeight = FontWeight.SemiBold)) { append("$ ") }
            withStyle(SpanStyle(color = termColors.foreground)) { append("git status") }
        }
    }
    val line3 = remember(termColors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = termColors.palette[4])) { append("-> != === ") }
            withStyle(SpanStyle(color = termColors.palette[3], fontWeight = FontWeight.Bold)) { append("bold ") }
            withStyle(SpanStyle(color = termColors.palette[1], fontStyle = FontStyle.Italic)) { append("italic") }
        }
    }

    @Composable
    fun PreviewLine(text: androidx.compose.ui.text.AnnotatedString) {
        Text(
            text,
            fontFamily = family,
            fontSize = fontSize,
            lineHeight = lineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    TerminalPreviewSurface(termColors) {
        PreviewLine(line1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PreviewLine(line2)
            BlinkingPreviewCursor(
                cursorSettings = cursorSettings,
                color = termColors.cursor,
                width = with(density) { (fontSize * 0.62f).toDp() },
                height = with(density) { lineHeight.toDp() },
            )
        }
        PreviewLine(line3)
    }
}

@Composable
private fun BlinkingPreviewCursor(
    cursorSettings: TerminalCursorSettings,
    color: Color,
    width: androidx.compose.ui.unit.Dp,
    height: androidx.compose.ui.unit.Dp,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var blinkOn by remember { mutableStateOf(true) }
    LaunchedEffect(cursorSettings.blink, cursorSettings.style, lifecycleOwner) {
        blinkOn = true
        if (!cursorSettings.blink) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(530.milliseconds)
                blinkOn = !blinkOn
            }
        }
    }
    Box(
        Modifier
            .size(width = width, height = height)
            .graphicsLayer { alpha = if (!cursorSettings.blink || blinkOn) 1f else 0f },
    ) {
        when (cursorSettings.style) {
            TerminalCursorStyle.Block -> Box(Modifier.fillMaxSize().background(color))

            TerminalCursorStyle.Bar -> Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(color),
            )

            TerminalCursorStyle.Underline -> Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(color),
            )
        }
    }
}

@Composable
internal fun FontSizeControl(fontSizeSp: Float, onFontSizeSp: (Float) -> Unit) {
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
                FontStepChip(
                    label = "A−",
                    spoken = stringResource(R.string.font_size_smaller),
                    enabled = fontSizeSp > MIN_FONT_SIZE_SP,
                ) { onFontSizeSp(fontSizeSp - 1f) }
                FontStepChip(
                    label = stringResource(R.string.font_size_default),
                    spoken = stringResource(R.string.font_size_default),
                    enabled = fontSizeSp != DEFAULT_FONT_SIZE_SP,
                ) { onFontSizeSp(DEFAULT_FONT_SIZE_SP) }
                FontStepChip(
                    label = "A+",
                    spoken = stringResource(R.string.font_size_larger),
                    enabled = fontSizeSp < MAX_FONT_SIZE_SP,
                ) { onFontSizeSp(fontSizeSp + 1f) }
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
private fun FontStepChip(label: String, spoken: String, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = spoken }
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.94f) else Modifier)
                .clip(CircleShape)
                .background(Colors.key)
                .then(if (enabled) Modifier.indication(interaction, LocalIndication.current) else Modifier)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = if (enabled) Colors.ink else Colors.muted,
                fontSize = TextStyles.label,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun CursorStyleRow(selected: TerminalCursorStyle, onSelect: (TerminalCursorStyle) -> Unit) {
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
                val bg = animateColorAsState(
                    targetValue = if (active) Colors.accentFill else Colors.clear,
                    animationSpec = tween(150),
                    label = "cursorSegmentBg",
                )
                val tint = animateColorAsState(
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
                            .drawBehind { drawRect(bg.value) }
                            .indication(optionInteraction, LocalIndication.current),
                        contentAlignment = Alignment.Center,
                    ) {
                        CursorShapeGlyph(option) { tint.value }
                    }
                }
            }
        }
    }
}

@Composable
private fun CursorShapeGlyph(style: TerminalCursorStyle, tint: () -> Color) {
    when (style) {
        TerminalCursorStyle.Block -> Box(
            Modifier
                .size(width = 7.dp, height = 14.dp)
                .clip(RoundedCornerShape(2.dp))
                .drawBehind { drawRect(tint()) },
        )

        TerminalCursorStyle.Bar -> Box(
            Modifier
                .size(width = 2.dp, height = 14.dp)
                .clip(RoundedCornerShape(1.dp))
                .drawBehind { drawRect(tint()) },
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
                    .drawBehind { drawRect(tint()) },
            )
        }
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
        TerminalThemePreset.SlateDark -> R.string.theme_slate_dark
        TerminalThemePreset.Dracula -> R.string.theme_dracula
    }

private val ClipboardReadPolicy.label: Int
    get() = when (this) {
        ClipboardReadPolicy.Off -> R.string.clipboard_read_off
        ClipboardReadPolicy.Ask -> R.string.clipboard_read_ask
        ClipboardReadPolicy.Always -> R.string.clipboard_read_always
    }

private fun resolveAlertsDetail(resources: Resources, enabled: Boolean): String =
    resources.getString(if (enabled) R.string.alerts_on else R.string.alerts_off)

private fun resolveKeyBarDetail(resources: Resources, always: Boolean): String =
    resources.getString(if (always) R.string.keybar_always else R.string.keybar_auto)

private fun resolveKeyboardActivationDetail(resources: Resources, doubleTap: Boolean): String = resources.getString(
    if (doubleTap) R.string.keyboard_activation_double_tap else R.string.keyboard_activation_single_tap,
)

private fun resolveSshKeySummary(resources: Resources, hasKey: Boolean): String =
    resources.getString(if (hasKey) R.string.ssh_key_status_created else R.string.ssh_key_status_none)

/**
 * Lays out two labels side by side separated by [gap]. Both keep their natural width when they fit;
 * otherwise the shorter label is capped at half the available width and the longer keeps the rest.
 */
@Composable
private fun TwoLabelRow(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 8.dp,
) {
    Layout(
        content = {
            leading()
            trailing()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        require(measurables.size == 2) { "TwoLabelRow requires exactly 2 children" }
        val leadM = measurables[0]
        val trailM = measurables[1]
        val gapPx = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead: Placeable
        val trail: Placeable
        if (!constraints.hasBoundedWidth) {
            lead = leadM.measure(loose)
            trail = trailM.measure(loose)
        } else {
            val avail = (constraints.maxWidth - gapPx).coerceAtLeast(0)
            val half = avail / 2
            val leadIntrinsic = leadM.maxIntrinsicWidth(constraints.maxHeight)
            val trailIntrinsic = trailM.maxIntrinsicWidth(constraints.maxHeight)
            if (leadIntrinsic <= trailIntrinsic) {
                lead = leadM.measure(loose.copy(maxWidth = half))
                trail = trailM.measure(loose.copy(maxWidth = (avail - lead.width).coerceAtLeast(0)))
            } else {
                trail = trailM.measure(loose.copy(maxWidth = half))
                lead = leadM.measure(loose.copy(maxWidth = (avail - trail.width).coerceAtLeast(0)))
            }
        }
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (lead.width + gapPx + trail.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        val height = maxOf(lead.height, trail.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            lead.placeRelative(0, Alignment.CenterVertically.align(lead.height, height))
            trail.placeRelative(width - trail.width, Alignment.CenterVertically.align(trail.height, height))
        }
    }
}
