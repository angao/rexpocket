package me.leaver.rexpocket.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.DesignMode
import me.leaver.rexpocket.data.TerminalThemePreset
import me.leaver.rexpocket.terminal.TerminalTheme

/**
 * The app's one design system, in the two appearances the device has: luminous frosted light glass
 * and deep obsidian-slate dark glass. Blue marks actions, and green marks the terminal prompt in
 * both appearances.
 *
 * Every surface token preserves WCAG AA+ legibility for primary ink, muted labels, and accents
 * while layering subtle cool atmospheric depth and specular bevel rims across both themes.
 */
internal data class Palette(
    val dark: Boolean,
    val bg: Color,
    val ambientTop: Color,
    val ambientAccent: Color,
    val surface: Color,
    val cardGlass: Color,
    val sheetCard: Color,
    val glassFill: Color,
    val glassFillSolid: Color,
    val glassSheet: Color,
    val glassAlert: Color,
    val glassSheetOpaque: Color,
    val dialogWell: Color,
    val terminal: Color,
    val key: Color,
    val keyOn: Color,
    val line: Color,
    val edge: Color,
    val shadow: Color,
    val ink: Color,
    val muted: Color,
    val accent: Color,
    val accentFill: Color,
    val onAccent: Color,
    val ok: Color,
    val amber: Color,
    val danger: Color,
    val dangerFill: Color,
    val badge: Color,
    val badgeInk: Color,
    val tile: Color,
    val tileInk: Color,
    val scrim: Color,
)

private val Light = Palette(
    dark = false,
    bg = Color(0xFFEDF2FA),
    ambientTop = Color(0xFFBCD6FF),
    ambientAccent = Color(0xFFD8CAFF),
    surface = Color(0xFFFFFFFF),
    cardGlass = Color(0x78FFFFFF),
    sheetCard = Color(0xC2FFFFFF),
    glassFill = Color(0x40FFFFFF),
    glassFillSolid = Color(0xEEF7FAFF),
    glassSheet = Color(0xB0F6F9FF),
    glassAlert = Color(0xC2F7FAFF),
    glassSheetOpaque = Color(0xF4F7FAFF),
    dialogWell = Color(0x0E0F172A),
    terminal = Color(0xFFFFFFFF),
    key = Color(0x120F172A),
    keyOn = Color(0x1C095EDB),
    line = Color(0x140F172A),
    edge = Color(0x160F172A),
    shadow = Color(0x240E1B33),
    ink = Color(0xFF151923),
    muted = Color(0xFF525B70),
    accent = Color(0xFF095EDB),
    accentFill = Color(0xFF095EDB),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF137A3D),
    amber = Color(0xFF945E00),
    danger = Color(0xFFC7162B),
    dangerFill = Color(0xFFC7162B),
    badge = Color(0xFFE9EEF7),
    badgeInk = Color(0xFF107238),
    tile = Color(0xFFF4F6FA),
    tileInk = Color(0xFF161922),
    scrim = Color(0x280B1426),
)

private val Dark = Palette(
    dark = true,
    bg = Color(0xFF070A12),
    ambientTop = Color(0xFF1F3E78),
    ambientAccent = Color(0xFF2B1E5C),
    surface = Color(0xFF131720),
    cardGlass = Color(0x18FFFFFF),
    sheetCard = Color(0x14FFFFFF),
    glassFill = Color(0x290B101C),
    glassFillSolid = Color(0xEE161C29),
    glassSheet = Color(0x9E101624),
    glassAlert = Color(0x9E101624),
    glassSheetOpaque = Color(0xF4101522),
    dialogWell = Color(0x18FFFFFF),
    terminal = Color(0xFF090B10),
    key = Color(0x16FFFFFF),
    keyOn = Color(0x470A62E2),
    line = Color(0x14FFFFFF),
    edge = Color(0x18FFFFFF),
    shadow = Color(0xB3000000),
    ink = Color(0xFFF3F5FA),
    muted = Color(0xFF9AA3B5),
    accent = Color(0xFF4EA8FF),
    accentFill = Color(0xFF0A62E2),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF34D960),
    amber = Color(0xFFFFD60A),
    danger = Color(0xFFFF6961),
    dangerFill = Color(0xFFD12438),
    badge = Color(0xFF1E2432),
    badgeInk = Color(0xFF34D960),
    tile = Color(0xFFF0F2F7),
    tileInk = Color(0xFF161922),
    scrim = Color(0x4204070E),
)

/** App-wide appearance palette set by [RexTheme], unaffected by [RexSurfaceAppearance] overrides. */
internal val LocalAppPalette = compositionLocalOf<Palette?> { null }

/** Scoped surface palette override (e.g. terminal chrome adapting to dark/light terminal paper). */
internal val LocalPalette = compositionLocalOf<Palette?> { null }

/** System-bar icon polarity for the current window (follows terminal paper when full-window). */
internal val LocalWindowSystemBarsDark = compositionLocalOf { false }

internal fun paletteFor(dark: Boolean): Palette = if (dark) Dark else Light

/** True when [background] is dark enough that floating glass chrome over it should use the dark palette. */
internal fun isDarkSurface(background: Color): Boolean = background.luminance() < 0.5f

/**
 * The palette is the current appearance, read through [LocalPalette] when scoped (for floating
 * chrome over a cross-polarity terminal paper) or the app-wide state set by [RexTheme].
 */
object Colors {
    internal var appPalette by mutableStateOf(Light)
        private set

    @Composable
    @ReadOnlyComposable
    private fun current(): Palette = LocalPalette.current ?: appPalette

    /** The page. */
    val bg: Color @Composable @ReadOnlyComposable get() = current().bg

    /** Soft top-left ambient tint painted over [bg] to give translucent glass subtle depth. */
    val ambientTop: Color @Composable @ReadOnlyComposable get() = current().ambientTop

    /** Secondary counter-ambient wash painted near the lower corner of full pages. */
    val ambientAccent: Color @Composable @ReadOnlyComposable get() = current().ambientAccent

    /** Solid base tone for a card, a sheet, or a row. */
    val surface: Color @Composable @ReadOnlyComposable get() = current().surface

    /** Translucent frosted glass fill for grouped cards and sections. */
    val cardGlass: Color @Composable @ReadOnlyComposable get() = current().cardGlass

    /** Frosted card fill inside already-frosted sheets where backdrop blur is omitted. */
    val sheetCard: Color @Composable @ReadOnlyComposable get() = current().sheetCard

    /** Translucent tint layered over a real-time blurred Liquid Glass backdrop. */
    val glassFill: Color @Composable @ReadOnlyComposable get() = current().glassFill

    /** Higher-opacity glass tint when real-time backdrop blur is unavailable. */
    val glassFillSolid: Color @Composable @ReadOnlyComposable get() = current().glassFillSolid

    /** Translucent glass container for sheets when system window blur is active. */
    val glassSheet: Color @Composable @ReadOnlyComposable get() = current().glassSheet

    /** Translucent glass container for compact alert dialogs when system window blur is active. */
    val glassAlert: Color @Composable @ReadOnlyComposable get() = current().glassAlert

    /** High-opacity glass sheet fallback when system window blur is disabled or unsupported. */
    val glassSheetOpaque: Color @Composable @ReadOnlyComposable get() = current().glassSheetOpaque

    /** Recessed tonal input well inside compact alert dialogs. */
    val dialogWell: Color @Composable @ReadOnlyComposable get() = current().dialogWell

    /** The pane's own paper: white in the day, the page at night. */
    val terminal: Color @Composable @ReadOnlyComposable get() = current().terminal

    /** A key in the dock, the plus, an inactive plate. */
    val key: Color @Composable @ReadOnlyComposable get() = current().key

    /** The armed plate behind a latched key such as Ctrl. */
    val keyOn: Color @Composable @ReadOnlyComposable get() = current().keyOn

    /** Hairlines and inactive edges. Decoration only, never a control boundary. */
    val line: Color @Composable @ReadOnlyComposable get() = current().line

    /** Rim fallback for controls that do not use directional glass specular borders. */
    val edge: Color @Composable @ReadOnlyComposable get() = current().edge

    /** Soft depth shadow under floating glass controls and dialogs in both appearances. */
    val shadow: Color @Composable @ReadOnlyComposable get() = current().shadow

    /** Titles and body text. */
    val ink: Color @Composable @ReadOnlyComposable get() = current().ink

    /** Labels, captions, secondary detail, and the key labels. */
    val muted: Color @Composable @ReadOnlyComposable get() = current().muted

    /** The one action colour: links, buttons, the live tab. */
    val accent: Color @Composable @ReadOnlyComposable get() = current().accent

    /** Solid filled primary-action surface carrying [onAccent] ink at WCAG AA+ contrast. */
    val accentFill: Color @Composable @ReadOnlyComposable get() = current().accentFill

    /** Text and icons drawn on [accentFill] and [dangerFill]. */
    val onAccent: Color @Composable @ReadOnlyComposable get() = current().onAccent

    /** Running, online, joined, a direct path. */
    val ok: Color @Composable @ReadOnlyComposable get() = current().ok

    /** Waiting on a person, a warning. */
    val amber: Color @Composable @ReadOnlyComposable get() = current().amber

    /** Something failed, or an action that removes. */
    val danger: Color @Composable @ReadOnlyComposable get() = current().danger

    /** Solid filled destructive-action surface carrying [onAccent] ink at WCAG AA+ contrast. */
    val dangerFill: Color @Composable @ReadOnlyComposable get() = current().dangerFill

    /** The tile behind a terminal glyph. */
    val badge: Color @Composable @ReadOnlyComposable get() = current().badge

    /** The glyph on [badge]. */
    val badgeInk: Color @Composable @ReadOnlyComposable get() = current().badgeInk

    /**
     * The light plate behind a program's mark - an agent, an editor - as the desktop's sidebar draws
     * it. Light in both appearances, so a mark reads the same. Shells use [badge].
     */
    val tile: Color @Composable @ReadOnlyComposable get() = current().tile

    /** A program's mark on [tile]. */
    val tileInk: Color @Composable @ReadOnlyComposable get() = current().tileInk

    /** Behind a sheet. */
    val scrim: Color @Composable @ReadOnlyComposable get() = current().scrim

    /** Nothing drawn; the far end of an edge fade. A token rather than a literal at the call site. */
    val clear: Color = Color(0x00000000)

    /** True while the active surface palette (scoped or app-wide) is dark. */
    val isDark: Boolean @Composable @ReadOnlyComposable get() = current().dark

    /** True while the app-wide [DesignMode] resolves to dark, ignoring scoped surface overrides. */
    val appIsDark: Boolean @Composable @ReadOnlyComposable get() = (LocalAppPalette.current ?: appPalette).dark

    /** Selected terminal color preset; [TerminalThemePreset.Auto] follows [appIsDark]. */
    var terminalPreset by mutableStateOf(TerminalThemePreset.Auto)
        private set

    internal fun use(dark: Boolean, preset: TerminalThemePreset = TerminalThemePreset.Auto) {
        val next = paletteFor(dark)
        if (appPalette != next) appPalette = next
        if (terminalPreset != preset) terminalPreset = preset
    }
}

/**
 * Overrides the active Liquid Glass palette for a subtree (e.g. floating terminal chrome over a
 * dark or light terminal background) while keeping the rest of the window on the app's appearance.
 */
@Composable
internal fun RexSurfaceAppearance(dark: Boolean, content: @Composable () -> Unit) {
    val p = paletteFor(dark)
    CompositionLocalProvider(
        LocalPalette provides p,
        LocalContentColor provides p.ink,
        content = content,
    )
}

/**
 * Applies the selected Liquid Glass appearance, keeps system bar icons in step, and installs
 * [GlassPressIndication] in place of Material's ink ripple.
 */
@Composable
fun RexTheme(
    designMode: DesignMode,
    themePreset: TerminalThemePreset = TerminalThemePreset.Auto,
    terminalFullWindow: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (designMode) {
        DesignMode.System -> isSystemInDarkTheme()
        DesignMode.Light -> false
        DesignMode.Dark -> true
    }
    val p = paletteFor(dark)
    val systemBarsDark = if (terminalFullWindow) {
        isDarkSurface(themePreset.colors(dark).background)
    } else {
        dark
    }
    SideEffect { Colors.use(dark, themePreset) }
    SystemBarAppearance(systemBarsDark)
    CompositionLocalProvider(
        LocalAppPalette provides p,
        LocalPalette provides p,
        LocalWindowSystemBarsDark provides systemBarsDark,
        LocalIndication provides GlassPressIndication,
        LocalContentColor provides p.ink,
        content = content,
    )
}

@Composable
internal fun SystemBarAppearance(dark: Boolean) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: view.context.findActivity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The spacing scale, in the steps the screens actually use. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
}

object Radius {
    val chip = 12.dp
    val card = 16.dp
    val sheet = 24.dp
}

/**
 * Five sizes, five jobs: an empty screen's title, a sheet or dialog title, a row's title, a group
 * header, and a label. Nothing else is allowed, which is what keeps the app from collecting a dozen
 * near-identical font sizes. They are the platform's own steps (headline, title, body, title-small,
 * body-small) rather than a second scale beside it.
 */
object TextStyles {
    val display = 28.sp
    val title = 20.sp
    val body = 16.sp
    val subhead = 14.sp
    val label = 13.sp
}

/** Line height for multi-line labels at [TextStyles.label], such as a dialog's hint. */
val labelLeading: TextUnit = 18.sp

/** The terminal's own paper, ink, cursor/selection accents, and 16-color ANSI palette. */
internal data class TerminalThemeColors(
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val selection: Color,
    val cursorText: Color? = null,
    val selectionForeground: Color? = null,
    val palette: List<Color> = emptyList(),
)

/**
 * The mark each preset wears in Settings. One family with the rest of the icons - Material Symbols
 * Rounded, 24 dp, one weight - so the list reads as settings, not as a row of colour chips.
 */
internal val TerminalThemePreset.mark: Int
    get() = when (this) {
        TerminalThemePreset.Auto -> R.drawable.ic_brightness_auto
        TerminalThemePreset.MerinoLight -> R.drawable.ic_light_mode
        TerminalThemePreset.SlateDark -> R.drawable.ic_dark_mode
        TerminalThemePreset.PureBlack -> R.drawable.ic_nightlight
        TerminalThemePreset.SolarizedLight -> R.drawable.ic_wb_twilight
        TerminalThemePreset.TokyoNight -> R.drawable.ic_nights_stay
        TerminalThemePreset.Dracula -> R.drawable.ic_moon_stars
    }

/**
 * Translucent glass tint for terminal preview cards. Keeps a luminous frost when the terminal paper
 * matches the app appearance, and raises opacity for cross-polarity combinations (such as a light
 * terminal theme over a dark glass sheet) so foreground terminal text stays WCAG AA+ legible.
 */
internal fun terminalPreviewTint(background: Color, appDark: Boolean): Color {
    val bgLight = !isDarkSurface(background)
    val alpha = when {
        appDark && !bgLight -> 0.62f
        !appDark && bgLight -> 0.78f
        else -> 0.90f
    }
    return background.copy(alpha = alpha)
}

internal fun TerminalThemePreset.colors(dark: Boolean): TerminalThemeColors = when (this) {
    TerminalThemePreset.Auto -> TerminalThemeColors(
        background = if (dark) Dark.terminal else Light.terminal,
        foreground = if (dark) Dark.ink else Light.ink,
        cursor = if (dark) Dark.accent else Light.accent,
        selection = if (dark) Dark.line else Light.line,
        cursorText = Color(0xFFFFFFFF),
        selectionForeground = if (dark) Dark.ink else Light.ink,
        palette = if (dark) DARK_SYSTEM_PALETTE else LIGHT_SYSTEM_PALETTE,
    )

    TerminalThemePreset.MerinoLight -> TerminalThemeColors(
        background = Color(0xFFFAF9F6),
        foreground = Color(0xFF1C1C1E),
        cursor = Color(0xFF0A62E8),
        selection = Color(0xFFDCE7FB),
        cursorText = Color(0xFFFFFFFF),
        selectionForeground = Color(0xFF1C1C1E),
        palette = MERINO_LIGHT_PALETTE,
    )

    TerminalThemePreset.SlateDark -> TerminalThemeColors(
        background = Color(0xFF0D1117),
        foreground = Color(0xFFE6EDF3),
        cursor = Color(0xFF58A6FF),
        selection = Color(0xFF264F78),
        cursorText = Color(0xFF0D1117),
        selectionForeground = Color(0xFFE6EDF3),
        palette = SLATE_DARK_PALETTE,
    )

    TerminalThemePreset.PureBlack -> TerminalThemeColors(
        background = Color(0xFF000000),
        foreground = Color(0xFFF2F2F7),
        cursor = Color(0xFF0A84FF),
        selection = Color(0xFF2C2C2E),
        cursorText = Color(0xFFFFFFFF),
        selectionForeground = Color(0xFFF2F2F7),
        palette = DARK_SYSTEM_PALETTE,
    )

    TerminalThemePreset.SolarizedLight -> TerminalThemeColors(
        background = Color(0xFFFDF6E3),
        foreground = Color(0xFF073642),
        cursor = Color(0xFF268BD2),
        selection = Color(0xFFEEE8D5),
        cursorText = Color(0xFFFDF6E3),
        selectionForeground = Color(0xFF073642),
        palette = SOLARIZED_LIGHT_PALETTE,
    )

    TerminalThemePreset.TokyoNight -> TerminalThemeColors(
        background = Color(0xFF1A1B26),
        foreground = Color(0xFFC0CAF5),
        cursor = Color(0xFF7AA2F7),
        selection = Color(0xFF33467C),
        cursorText = Color(0xFF15161E),
        selectionForeground = Color(0xFFC0CAF5),
        palette = TOKYO_NIGHT_PALETTE,
    )

    TerminalThemePreset.Dracula -> TerminalThemeColors(
        background = Color(0xFF212121),
        foreground = Color(0xFFF8F8F2),
        cursor = Color(0xFFECEFF4),
        selection = Color(0xFFF8F8F2),
        cursorText = Color(0xFF282828),
        selectionForeground = Color(0xFF545454),
        palette = DRACULA_PLUS_PALETTE,
    )
}

private val LIGHT_SYSTEM_PALETTE = listOf(
    Color(0xFF1C1C1E),
    Color(0xFFC7162B),
    Color(0xFF137A3D),
    Color(0xFF9A6300),
    Color(0xFF0A62E8),
    Color(0xFF8944AB),
    Color(0xFF0071A4),
    Color(0xFF8E8E93),
    Color(0xFF63636A),
    Color(0xFFE0243C),
    Color(0xFF1E8E4A),
    Color(0xFFB57600),
    Color(0xFF2478F5),
    Color(0xFFAF52DE),
    Color(0xFF0088B8),
    Color(0xFFD1D1D6),
)

private val DARK_SYSTEM_PALETTE = listOf(
    Color(0xFF1C1C1E),
    Color(0xFFFF453A),
    Color(0xFF30D158),
    Color(0xFFFFD60A),
    Color(0xFF0A84FF),
    Color(0xFFBF5AF2),
    Color(0xFF64D2FF),
    Color(0xFFE5E5EA),
    Color(0xFF636366),
    Color(0xFFFF6961),
    Color(0xFF4CD964),
    Color(0xFFFFE042),
    Color(0xFF5AC8FA),
    Color(0xFFDA8FFF),
    Color(0xFF70D7FF),
    Color(0xFFF2F2F7),
)

private val MERINO_LIGHT_PALETTE = listOf(
    Color(0xFF1C1C1E),
    Color(0xFFC4342D),
    Color(0xFF2A7B46),
    Color(0xFF9E6700),
    Color(0xFF0A62E8),
    Color(0xFF8F3F9E),
    Color(0xFF1A7585),
    Color(0xFF8E8A7F),
    Color(0xFF6E6C66),
    Color(0xFFDE473E),
    Color(0xFF359656),
    Color(0xFFBA7B00),
    Color(0xFF2B7BF0),
    Color(0xFFA953B8),
    Color(0xFF238E9E),
    Color(0xFFD4D0C5),
)

private val SLATE_DARK_PALETTE = listOf(
    Color(0xFF484F58),
    Color(0xFFFF7B72),
    Color(0xFF3FB950),
    Color(0xFFD29922),
    Color(0xFF58A6FF),
    Color(0xFFBC8CFF),
    Color(0xFF39C5CF),
    Color(0xFFB1BAC4),
    Color(0xFF6E7681),
    Color(0xFFFFA198),
    Color(0xFF56D364),
    Color(0xFFE3B341),
    Color(0xFF79C0FF),
    Color(0xFFD2A8FF),
    Color(0xFF56D4DD),
    Color(0xFFF0F6FC),
)

private val SOLARIZED_LIGHT_PALETTE = listOf(
    Color(0xFF073642),
    Color(0xFFDC322F),
    Color(0xFF859900),
    Color(0xFFB58900),
    Color(0xFF268BD2),
    Color(0xFFD33682),
    Color(0xFF2AA198),
    Color(0xFF93A1A1),
    Color(0xFF002B36),
    Color(0xFFCB4B16),
    Color(0xFF586E75),
    Color(0xFF657B83),
    Color(0xFF839496),
    Color(0xFF6C71C4),
    Color(0xFF93A1A1),
    Color(0xFFEEE8D5),
)

private val TOKYO_NIGHT_PALETTE = listOf(
    Color(0xFF15161E),
    Color(0xFFF7768E),
    Color(0xFF9ECE6A),
    Color(0xFFE0AF68),
    Color(0xFF7AA2F7),
    Color(0xFFBB9AF7),
    Color(0xFF7DCFFF),
    Color(0xFFA9B1D6),
    Color(0xFF414868),
    Color(0xFFF7768E),
    Color(0xFF9ECE6A),
    Color(0xFFE0AF68),
    Color(0xFF7AA2F7),
    Color(0xFFBB9AF7),
    Color(0xFF7DCFFF),
    Color(0xFFC0CAF5),
)

private val DRACULA_PLUS_PALETTE = listOf(
    Color(0xFF21222C),
    Color(0xFFFF5555),
    Color(0xFF50FA7B),
    Color(0xFFFFCB6B),
    Color(0xFF82AAFF),
    Color(0xFFC792EA),
    Color(0xFF8BE9FD),
    Color(0xFFF8F8F2),
    Color(0xFF545454),
    Color(0xFFFF6E6E),
    Color(0xFF69FF94),
    Color(0xFFFFCB6B),
    Color(0xFFD6ACFF),
    Color(0xFFFF92DF),
    Color(0xFFA4FFFF),
    Color(0xFFF8F8F2),
)

internal fun terminalTheme(dark: Boolean = Colors.appPalette.dark): TerminalTheme {
    val c = Colors.terminalPreset.colors(dark)
    return TerminalTheme(
        foreground = c.foreground.toArgb(),
        background = c.background.toArgb(),
        cursor = c.cursor.toArgb(),
        selection = c.selection.toArgb(),
        cursorText = c.cursorText?.toArgb(),
        selectionForeground = c.selectionForeground?.toArgb(),
        palette = c.palette.map { it.toArgb() },
    )
}
