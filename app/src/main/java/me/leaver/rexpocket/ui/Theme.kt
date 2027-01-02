package me.leaver.rexpocket.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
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
 * The app's one design system, in the two appearances the device has: pale mist-sage light glass
 * and deep midnight-obsidian dark glass. Emerald green anchors actions and the terminal prompt in
 * both appearances.
 *
 * Every surface token preserves WCAG AA+ legibility for primary ink, muted labels, and accents
 * across both themes.
 */
internal data class Palette(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val cardGlass: Color,
    val sheetCard: Color,
    val glassFill: Color,
    val glassFillSolid: Color,
    val glassOrb: Color,
    val glassPopover: Color,
    val glassSheet: Color,
    val glassAlert: Color,
    val glassSheetOpaque: Color,
    val dialogWell: Color,
    val dialogAction: Color,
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
    val okFill: Color,
    val onOkFill: Color,
    val amber: Color,
    val danger: Color,
    val dangerFill: Color,
    val onDangerFill: Color,
    val badge: Color,
    val badgeInk: Color,
    val tile: Color,
    val tileInk: Color,
    val scrim: Color,
    val iconSlate: Color,
    val iconBlue: Color,
    val iconTeal: Color,
    val iconIndigo: Color,
    val iconPurple: Color,
    val iconOrange: Color,
)

private val Light = Palette(
    dark = false,
    bg = Color(0xFFE8EEEC),
    surface = Color(0xFFF7FBFA),
    cardGlass = Color(0xCCFBFFFE),
    sheetCard = Color(0xD6FBFFFE),
    glassFill = Color(0x59FFFFFF),
    glassFillSolid = Color(0xEEF2F7F5),
    glassOrb = Color(0xA6F7FBFA),
    glassPopover = Color(0x66F7FBFA),
    glassSheet = Color(0xB8EFF4F2),
    glassAlert = Color(0xD6F5FAF8),
    glassSheetOpaque = Color(0xF5EFF4F2),
    dialogWell = Color(0x0D0E1A16),
    dialogAction = Color(0x140E1A16),
    terminal = Color(0xFFFFFFFF),
    key = Color(0x110E1A16),
    keyOn = Color(0x1C1B704F),
    line = Color(0x140E1A16),
    edge = Color(0x160E1A16),
    shadow = Color(0x1F0E1A16),
    ink = Color(0xFF1B2420),
    muted = Color(0xFF56615D),
    accent = Color(0xFF1B704F),
    accentFill = Color(0xFF1F7755),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF107338),
    okFill = Color(0xFF107338),
    onOkFill = Color(0xFFFFFFFF),
    amber = Color(0xFF8C5800),
    danger = Color(0xFFC41429),
    dangerFill = Color(0xFFC41429),
    onDangerFill = Color(0xFFFFFFFF),
    badge = Color(0xFF2B2D31),
    badgeInk = Color(0xFF34D960),
    tile = Color(0xFFF7FBFA),
    tileInk = Color(0xFF1B2420),
    scrim = Color(0x280E1A16),
    iconSlate = Color(0xFF3D5E7A),
    iconBlue = Color(0xFF1961BF),
    iconTeal = Color(0xFF0A6A75),
    iconIndigo = Color(0xFF4B4DC2),
    iconPurple = Color(0xFF8238B0),
    iconOrange = Color(0xFFA8400C),
)

private val Dark = Palette(
    dark = true,
    bg = Color(0xFF080B12),
    surface = Color(0xFF1B1E25),
    cardGlass = Color(0x14FFFFFF),
    sheetCard = Color(0x14FFFFFF),
    glassFill = Color(0x73282D35),
    glassFillSolid = Color(0xEE22272F),
    glassOrb = Color(0x66282D35),
    glassPopover = Color(0x73232832),
    glassSheet = Color(0x9E141821),
    glassAlert = Color(0xBD1D222B),
    glassSheetOpaque = Color(0xF4141821),
    dialogWell = Color(0x16FFFFFF),
    dialogAction = Color(0x18FFFFFF),
    terminal = Color(0xFF0C1016),
    key = Color(0x14FFFFFF),
    keyOn = Color(0x33137939),
    line = Color(0x14FFFFFF),
    edge = Color(0x18FFFFFF),
    shadow = Color(0xB3000000),
    ink = Color(0xFFF2F5FA),
    muted = Color(0xFFA0A5AE),
    accent = Color(0xFF34D986),
    accentFill = Color(0xFF32D284),
    onAccent = Color(0xFF0E291B),
    ok = Color(0xFF34D960),
    okFill = Color(0xFF137939),
    onOkFill = Color(0xFFFFFFFF),
    amber = Color(0xFFFFD60A),
    danger = Color(0xFFFF756E),
    dangerFill = Color(0xFFD12438),
    onDangerFill = Color(0xFFFFFFFF),
    badge = Color(0xFF2B2D33),
    badgeInk = Color(0xFF34D960),
    tile = Color(0xFFF7FBFA),
    tileInk = Color(0xFF1B2420),
    scrim = Color(0x4204060B),
    iconSlate = Color(0xFF8EB0D4),
    iconBlue = Color(0xFF64A8FF),
    iconTeal = Color(0xFF3AD6DE),
    iconIndigo = Color(0xFF969CFF),
    iconPurple = Color(0xFFC88DFF),
    iconOrange = Color(0xFFFC9542),
)

/** App-wide appearance palette set by [RexTheme], unaffected by [RexSurfaceAppearance] overrides. */
private val LocalAppPalette = staticCompositionLocalOf { Light }

/** Scoped surface palette override (e.g. terminal chrome adapting to dark/light terminal paper). */
internal val LocalPalette = staticCompositionLocalOf { Light }

/** System-bar icon polarity for the current window (follows terminal paper when full-window). */
internal val LocalWindowSystemBarsDark = staticCompositionLocalOf { false }

/** Scoped terminal color preset provided synchronously by [RexTheme]. */
private val LocalTerminalPreset = staticCompositionLocalOf { TerminalThemePreset.Auto }

internal fun paletteFor(dark: Boolean): Palette = if (dark) Dark else Light

/** True when [background] is dark enough that floating glass chrome over it should use the dark palette. */
internal fun isDarkSurface(background: Color): Boolean = background.luminance() < 0.5f

/**
 * The palette is the current appearance, read through [LocalPalette] when scoped (for floating
 * chrome over a cross-polarity terminal paper) or the app-wide state set by [RexTheme].
 */
object Colors {
    @Composable
    @ReadOnlyComposable
    private fun current(): Palette = LocalPalette.current

    /** The page. */
    val bg: Color
        @Composable @ReadOnlyComposable
        get() = current().bg

    /** Solid base tone for a card, a sheet, or a row. */
    val surface: Color
        @Composable @ReadOnlyComposable
        get() = current().surface

    /** Translucent frosted glass fill for grouped cards and sections. */
    val cardGlass: Color
        @Composable @ReadOnlyComposable
        get() = current().cardGlass

    /** Frosted card fill inside already-frosted sheets where backdrop blur is omitted. */
    val sheetCard: Color
        @Composable @ReadOnlyComposable
        get() = current().sheetCard

    /** Translucent tint layered over a real-time blurred Liquid Glass backdrop. */
    val glassFill: Color
        @Composable @ReadOnlyComposable
        get() = current().glassFill

    /** Higher-opacity glass tint when real-time backdrop blur is unavailable. */
    val glassFillSolid: Color
        @Composable @ReadOnlyComposable
        get() = current().glassFillSolid

    /** Translucent fill for circular Liquid Glass navigation orbs inside modal sheets. */
    val glassOrb: Color
        @Composable @ReadOnlyComposable
        get() = current().glassOrb

    /** Translucent fill for in-window Liquid Glass popover menus over a live sheet backdrop. */
    val glassPopover: Color
        @Composable @ReadOnlyComposable
        get() = current().glassPopover

    /** Translucent glass container for sheets when system window blur is active. */
    val glassSheet: Color
        @Composable @ReadOnlyComposable
        get() = current().glassSheet

    /** Translucent glass container for compact alert dialogs when system window blur is active. */
    val glassAlert: Color
        @Composable @ReadOnlyComposable
        get() = current().glassAlert

    /** High-opacity glass sheet fallback when system window blur is disabled or unsupported. */
    val glassSheetOpaque: Color
        @Composable @ReadOnlyComposable
        get() = current().glassSheetOpaque

    /** Recessed tonal input well inside compact alert dialogs. */
    val dialogWell: Color
        @Composable @ReadOnlyComposable
        get() = current().dialogWell

    /** Neutral tonal capsule fill for action buttons inside compact alert dialogs. */
    val dialogAction: Color
        @Composable @ReadOnlyComposable
        get() = current().dialogAction

    /** A key in the dock, the plus, an inactive plate. */
    val key: Color
        @Composable @ReadOnlyComposable
        get() = current().key

    /** The armed plate behind a latched key such as Ctrl. */
    val keyOn: Color
        @Composable @ReadOnlyComposable
        get() = current().keyOn

    /** Hairlines and inactive edges. Decoration only, never a control boundary. */
    val line: Color
        @Composable @ReadOnlyComposable
        get() = current().line

    /** Rim fallback for controls that do not use directional glass specular borders. */
    val edge: Color
        @Composable @ReadOnlyComposable
        get() = current().edge

    /** Soft depth shadow under floating glass controls and dialogs in both appearances. */
    val shadow: Color
        @Composable @ReadOnlyComposable
        get() = current().shadow

    /** Titles and body text. */
    val ink: Color
        @Composable @ReadOnlyComposable
        get() = current().ink

    /** Labels, captions, secondary detail, and the key labels. */
    val muted: Color
        @Composable @ReadOnlyComposable
        get() = current().muted

    /** The one action colour: links, buttons, the live tab. */
    val accent: Color
        @Composable @ReadOnlyComposable
        get() = current().accent

    /** Solid filled primary-action surface carrying [onAccent] ink at WCAG AA+ contrast. */
    val accentFill: Color
        @Composable @ReadOnlyComposable
        get() = current().accentFill

    /** Text and icons drawn on [accentFill]. */
    val onAccent: Color
        @Composable @ReadOnlyComposable
        get() = current().onAccent

    /** Running, online, joined, a direct path. */
    val ok: Color
        @Composable @ReadOnlyComposable
        get() = current().ok

    /** Solid filled positive-action surface carrying [onOkFill] ink at WCAG AA+ contrast. */
    val okFill: Color
        @Composable @ReadOnlyComposable
        get() = current().okFill

    /** Text and icons drawn on [okFill]. */
    val onOkFill: Color
        @Composable @ReadOnlyComposable
        get() = current().onOkFill

    /** Waiting on a person, a warning. */
    val amber: Color
        @Composable @ReadOnlyComposable
        get() = current().amber

    /** Something failed, or an action that removes. */
    val danger: Color
        @Composable @ReadOnlyComposable
        get() = current().danger

    /** Solid filled destructive-action surface carrying [onDangerFill] ink at WCAG AA+ contrast. */
    val dangerFill: Color
        @Composable @ReadOnlyComposable
        get() = current().dangerFill

    /** Text and icons drawn on [dangerFill]. */
    val onDangerFill: Color
        @Composable @ReadOnlyComposable
        get() = current().onDangerFill

    /** The tile behind a terminal glyph. */
    val badge: Color
        @Composable @ReadOnlyComposable
        get() = current().badge

    /** The glyph on [badge]. */
    val badgeInk: Color
        @Composable @ReadOnlyComposable
        get() = current().badgeInk

    /**
     * The light plate behind a program's mark - an agent, an editor - as the desktop's sidebar draws
     * it. Light in both appearances, so a mark reads the same. Shells use [badge].
     */
    val tile: Color
        @Composable @ReadOnlyComposable
        get() = current().tile

    /** A program's mark on [tile]. */
    val tileInk: Color
        @Composable @ReadOnlyComposable
        get() = current().tileInk

    /** Behind a sheet. */
    val scrim: Color
        @Composable @ReadOnlyComposable
        get() = current().scrim

    /** Functional icon tint for system, general, and info entries. */
    val iconSlate: Color
        @Composable @ReadOnlyComposable
        get() = current().iconSlate

    /** Functional icon tint for connectivity, hosts, language, keyboard, and sharing. */
    val iconBlue: Color
        @Composable @ReadOnlyComposable
        get() = current().iconBlue

    /** Functional icon tint for tailnet mesh, clipboard, and channel switching. */
    val iconTeal: Color
        @Composable @ReadOnlyComposable
        get() = current().iconTeal

    /** Functional icon tint for appearance, inspection, and source links. */
    val iconIndigo: Color
        @Composable @ReadOnlyComposable
        get() = current().iconIndigo

    /** Functional icon tint for themes, palettes, and customization. */
    val iconPurple: Color
        @Composable @ReadOnlyComposable
        get() = current().iconPurple

    /** Functional icon tint for notifications, developer diagnostics, and issue reporting. */
    val iconOrange: Color
        @Composable @ReadOnlyComposable
        get() = current().iconOrange

    /** Nothing drawn; the far end of an edge fade. A token rather than a literal at the call site. */
    val clear: Color = Color(0x00000000)

    /** True while the active surface palette (scoped or app-wide) is dark. */
    val isDark: Boolean
        @Composable @ReadOnlyComposable
        get() = current().dark

    /** True while the app-wide [DesignMode] resolves to dark, ignoring scoped surface overrides. */
    val appIsDark: Boolean
        @Composable @ReadOnlyComposable
        get() = LocalAppPalette.current.dark

    /** Selected terminal color preset read synchronously from composition. */
    val activeTerminalPreset: TerminalThemePreset
        @Composable @ReadOnlyComposable
        get() = LocalTerminalPreset.current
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
    SystemBarAppearance(systemBarsDark)
    CompositionLocalProvider(
        LocalAppPalette provides p,
        LocalPalette provides p,
        LocalTerminalPreset provides themePreset,
        LocalWindowSystemBarsDark provides systemBarsDark,
        LocalIndication provides GlassPressIndication,
        LocalContentColor provides p.ink,
        content = content,
    )
}

@Composable
internal fun SystemBarAppearance(dark: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, dark) {
        val window = (view.parent as? DialogWindowProvider)?.window
            ?: view.context.findActivity()?.window
        if (window != null) {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        onDispose {}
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
    val groupCard = 24.dp
    val sheet = 38.dp
    val dialog = 38.dp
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

/** Line heights aligned with [TextStyles.title], [TextStyles.subhead], and [TextStyles.label]. */
val titleLeading: TextUnit = 25.sp
val subheadLeading: TextUnit = 20.sp
val labelLeading: TextUnit = 18.sp

/** The terminal's own paper, ink, cursor/selection accents, and 16-color ANSI palette. */
internal data class TerminalThemeColors(
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val selection: Color,
    val cursorText: Color,
    val selectionForeground: Color,
    val palette: List<Color>,
)

/**
 * The mark each preset wears in Settings. One family with the rest of the icons - Material Symbols
 * Rounded, 24 dp, one weight - so the list reads as settings, not as a row of colour chips.
 */
internal val TerminalThemePreset.mark: Int
    get() = when (this) {
        TerminalThemePreset.Auto -> R.drawable.ic_brightness_auto
        TerminalThemePreset.SlateDark -> R.drawable.ic_dark_mode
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

private val LIGHT_SYSTEM_PALETTE = listOf(
    Color(0xFF202328),
    Color(0xFFB83D25),
    Color(0xFF348034),
    Color(0xFF976A00),
    Color(0xFF1D68E4),
    Color(0xFF764CB1),
    Color(0xFF1E7D92),
    Color(0xFFD1D7DD),
    Color(0xFF666D75),
    Color(0xFFD34D31),
    Color(0xFF40973F),
    Color(0xFFB07E0B),
    Color(0xFF4A88E7),
    Color(0xFF8E60C9),
    Color(0xFF2A95AD),
    Color(0xFFFFFFFF),
)

private val DARK_SYSTEM_PALETTE = listOf(
    Color(0xFF161D26),
    Color(0xFFEB6C85),
    Color(0xFF5DE39E),
    Color(0xFFE2C66B),
    Color(0xFF6CA3E6),
    Color(0xFFA387EE),
    Color(0xFF4ED5DB),
    Color(0xFFACBAC5),
    Color(0xFF546270),
    Color(0xFFF5889E),
    Color(0xFF83F1B7),
    Color(0xFFEFD886),
    Color(0xFF8BBBF1),
    Color(0xFFBBA2F5),
    Color(0xFF74E7EC),
    Color(0xFFE9F1F7),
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

private val AUTO_DARK_COLORS = TerminalThemeColors(
    background = Dark.terminal,
    foreground = Color(0xFFD1DAE1),
    cursor = Color(0xFF7EF4B6),
    selection = Color(0xFF1F3549),
    cursorText = Color(0xFF0C1016),
    selectionForeground = Color(0xFFE9F1F7),
    palette = DARK_SYSTEM_PALETTE,
)

private val AUTO_LIGHT_COLORS = TerminalThemeColors(
    background = Light.terminal,
    foreground = Color(0xFF202328),
    cursor = Color(0xFF1D68E4),
    selection = Color(0xFFBAD4F4),
    cursorText = Color(0xFFFFFFFF),
    selectionForeground = Color(0xFF202328),
    palette = LIGHT_SYSTEM_PALETTE,
)

private val SLATE_DARK_COLORS = TerminalThemeColors(
    background = Color(0xFF0D1117),
    foreground = Color(0xFFE6EDF3),
    cursor = Color(0xFF58A6FF),
    selection = Color(0xFF264F78),
    cursorText = Color(0xFF0D1117),
    selectionForeground = Color(0xFFE6EDF3),
    palette = SLATE_DARK_PALETTE,
)

private val DRACULA_COLORS = TerminalThemeColors(
    background = Color(0xFF212121),
    foreground = Color(0xFFF8F8F2),
    cursor = Color(0xFF50FA7B),
    selection = Color(0xFFF8F8F2),
    cursorText = Color(0xFF282828),
    selectionForeground = Color(0xFF545454),
    palette = DRACULA_PLUS_PALETTE,
)

private fun TerminalThemeColors.toTerminalTheme() = TerminalTheme(
    foreground = foreground.toArgb(),
    background = background.toArgb(),
    cursor = cursor.toArgb(),
    selection = selection.toArgb(),
    cursorText = cursorText.toArgb(),
    selectionForeground = selectionForeground.toArgb(),
    palette = palette.map { it.toArgb() },
)

private val AUTO_DARK_THEME = AUTO_DARK_COLORS.toTerminalTheme()
private val AUTO_LIGHT_THEME = AUTO_LIGHT_COLORS.toTerminalTheme()
private val SLATE_DARK_THEME = SLATE_DARK_COLORS.toTerminalTheme()
private val DRACULA_THEME = DRACULA_COLORS.toTerminalTheme()

internal fun TerminalThemePreset.colors(dark: Boolean): TerminalThemeColors = when (this) {
    TerminalThemePreset.Auto -> if (dark) AUTO_DARK_COLORS else AUTO_LIGHT_COLORS
    TerminalThemePreset.SlateDark -> SLATE_DARK_COLORS
    TerminalThemePreset.Dracula -> DRACULA_COLORS
}

internal fun terminalTheme(dark: Boolean, preset: TerminalThemePreset): TerminalTheme = when (preset) {
    TerminalThemePreset.Auto -> if (dark) AUTO_DARK_THEME else AUTO_LIGHT_THEME
    TerminalThemePreset.SlateDark -> SLATE_DARK_THEME
    TerminalThemePreset.Dracula -> DRACULA_THEME
}
