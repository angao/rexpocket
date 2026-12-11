package me.leaver.rexpocket.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor

// The two keyboards a terminal has to live with: the screen's, which comes and goes over the pane,
// and a real one on the desk, which needs the screen's bar out of the way.

/**
 * True while a keyboard that is not the screen's is attached: a tablet's cover, a keyboard over
 * Bluetooth or USB, a window on a desk. The activity handles `keyboard` and `keyboardHidden`
 * itself, so the configuration changes when one is connected or taken away rather than the app
 * being restarted around it.
 */
@Composable
internal fun rememberHardwareKeyboard(): Boolean {
    val configuration = LocalConfiguration.current
    return configuration.keyboard == Configuration.KEYBOARD_QWERTY &&
        configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
}

/**
 * Whether the key bar is drawn. It is the screen keyboard's bar - the keys a phone's keyboard has
 * no room for - so with a keyboard on the desk it is in the way and the pane gets the space, unless
 * someone asked to keep it.
 */
internal fun keyBarShown(hardwareKeyboard: Boolean, always: Boolean): Boolean = always || !hardwareKeyboard

/**
 * How far the pane slides up while the keyboard covers it. The terminal is not resized for the
 * keyboard - the program would take that as a window change and redraw everything - so the pane is
 * moved instead: only as far as needed to keep the lowest row with content above the keyboard,
 * capped at what the keyboard covers.
 *
 * Content is the lowest of the cursor row, visible Kitty images, and the last row with visible
 * cells. A fresh shell near the top of the pane stays put instead of sliding off the top of the
 * screen, while a full-screen program (`pi`, `htop`, Claude Code) that hides the terminal's cursor
 * and draws down to the bottom still shifts by the full keyboard height.
 *
 * The keyboard is measured from the window's bottom edge, and the pane's own bottom edge is
 * [bottomInsetPx] above it: only the part of the keyboard above that line covers the pane, and
 * moving the pane by more than that covers would hide rows off the top of the screen for nothing.
 *
 * What the pane has to clear is the lowest thing floating over it, which is the dock and not the
 * keyboard's top edge: the dock rises with the keyboard and sits on the last [bottomInsetPx] of the
 * window, so on the terminal screen the inset is the navigation bar alone and the dock's own height
 * is not part of it.
 */
internal fun imeShift(
    imePx: Int,
    paneHeightPx: Int,
    contentBottomRow: Int? = null,
    cellHeightPx: Float = 0f,
    bottomInsetPx: Int = 0,
): Float {
    if (imePx <= 0 || paneHeightPx <= 0) return 0f
    val coveredPx = (imePx - bottomInsetPx).coerceIn(0, paneHeightPx)
    if (coveredPx <= 0) return 0f
    val maxShift = coveredPx.toFloat()
    if (contentBottomRow == null || cellHeightPx <= 0f) return maxShift
    if (contentBottomRow < 0) return 0f
    val contentBottomPx = (contentBottomRow + 1) * cellHeightPx
    val visibleHeightPx = paneHeightPx - coveredPx
    return (contentBottomPx - visibleHeightPx).coerceIn(0f, maxShift)
}

/**
 * How far the pane slides up when the bottom overlay (IME or navigation bar plus floating dock)
 * rises above the pane's resting bottom edge ([restingNavPx] + [restingDockPx]).
 */
internal fun overlayShift(
    imePx: Int,
    navBarPx: Int,
    dockPx: Int,
    restingNavPx: Int,
    restingDockPx: Int,
    paneHeightPx: Int,
    contentBottomRow: Int? = null,
    cellHeightPx: Float = 0f,
): Float = imeShift(
    imePx = maxOf(imePx, navBarPx) + dockPx,
    paneHeightPx = paneHeightPx,
    contentBottomRow = contentBottomRow,
    cellHeightPx = cellHeightPx,
    bottomInsetPx = restingNavPx + restingDockPx,
)

/**
 * Resting height of the terminal's bottom chrome when no transient overlay (IME, compose input,
 * upload pill, or expanded multi-pane key bar) is active.
 */
internal fun restingDockDp(
    splitPanes: Boolean,
    dock: Boolean,
    keyBarWithKeyboard: Boolean,
    live: Boolean,
): Dp = dockChromeDp(
    splitPanes = splitPanes,
    keyBarVisible = dock && keyBarWithKeyboard,
    hasSinglePaneControls = dock || live,
)

/**
 * Target height of the terminal's bottom chrome when the soft keyboard is raised (excluding
 * transient compose input / upload pills).
 */
internal fun imeDockDp(
    splitPanes: Boolean,
    dock: Boolean,
    live: Boolean,
): Dp = dockChromeDp(
    splitPanes = splitPanes,
    keyBarVisible = dock,
    hasSinglePaneControls = dock || live,
)

private fun dockChromeDp(
    splitPanes: Boolean,
    keyBarVisible: Boolean,
    hasSinglePaneControls: Boolean,
): Dp = when {
    splitPanes -> if (keyBarVisible) 116.dp else 62.dp
    hasSinglePaneControls -> 64.dp
    else -> 0.dp
}

/**
 * Minimum visible row count required before resizing an owned alternate-screen TUI for the soft
 * keyboard. Below this (e.g. phone landscape or very large font) the TUI would be crushed, so we
 * keep the resting grid instead.
 */
internal const val MIN_ALTSCREEN_IME_ROWS = 10

/**
 * Target bottom occlusion (in px) to subtract from the pane's resting height when resizing an
 * owned alternate-screen TUI to fit above the soft keyboard. Returns 0 when the pane should keep
 * its resting grid (primary screen, remote-owned pane, closed/floating IME, or too few rows left).
 */
internal fun altScreenImeOcclusionPx(
    alternateScreen: Boolean,
    owning: Boolean,
    imeTargetPx: Int,
    targetDockPx: Int,
    restingNavPx: Int,
    restingDockPx: Int,
    paneHeightPx: Int,
    cellHeightPx: Float,
): Int {
    if (!alternateScreen || !owning || imeTargetPx <= 0 || paneHeightPx <= 0 || cellHeightPx <= 0f) return 0
    val coveredPx = ((imeTargetPx + targetDockPx) - (restingNavPx + restingDockPx)).coerceIn(0, paneHeightPx)
    if (coveredPx <= 0) return 0
    val remainingRows = floor((paneHeightPx - coveredPx) / cellHeightPx).toInt()
    return if (remainingRows >= MIN_ALTSCREEN_IME_ROWS) coveredPx else 0
}

/** Upward lift (in px) applied to the floating bottom dock above [navBarPx] to sit flush on the IME. */
internal fun dockImeLiftPx(imePx: Int, navBarPx: Int): Int = (imePx - navBarPx).coerceAtLeast(0)

/**
 * Normalized `[0f, 1f]` progress of the soft keyboard's travel above [navBarPx]. Stays 0 while the
 * keyboard is still below the resting dock edge and rises smoothly to 1 at its full height,
 * following the system IME animation curve in both directions (including interactive dismissal).
 * For floating keyboards ([imeVisible] with zero bottom inset), returns `1f` so the KeyBar shows.
 */
internal fun imeTravelProgress(
    imePx: Int,
    imeSourcePx: Int,
    imeTargetPx: Int,
    navBarPx: Int,
    imeVisible: Boolean = false,
): Float {
    val peak = maxOf(imePx, imeSourcePx, imeTargetPx)
    val totalTravel = peak - navBarPx
    if (totalTravel <= 0) return if (imeVisible) 1f else 0f
    return ((imePx - navBarPx).toFloat() / totalTravel.toFloat()).coerceIn(0f, 1f)
}

/** Opacity for the single-pane resting controls (`+` / keyboard) synced to [imeProgress]. */
internal fun restingControlsAlpha(imeProgress: Float): Float =
    (1f - imeProgress / 0.4f).coerceIn(0f, 1f)

/** Opacity for the KeyBar synced to [imeProgress]. */
internal fun keyBarFadeAlpha(imeProgress: Float): Float =
    ((imeProgress - 0.2f) / 0.55f).coerceIn(0f, 1f)

/**
 * Smooth vertical shift for the terminal pane during IME animations and bottom overlay changes.
 *
 * - Alternate-screen TUIs that are resized for the IME (including while closing back to resting
 *   height) or have `ComposeInputBar` open stay anchored at `0f` so their top header and
 *   conversation are never pushed off-screen.
 * - During an IME animation (`imeSourcePx != imeTargetPx`), interpolates directly between the
 *   start and target shifts over the keyboard's travel above [restingNavPx], avoiding both the
 *   mid-flight velocity kink of piecewise clipping and 1-frame `onSizeChanged` dock feedback jitter.
 */
internal fun animatedOverlayShift(
    imePx: Int,
    imeSourcePx: Int,
    imeTargetPx: Int,
    navBarPx: Int,
    restingNavPx: Int,
    restingDockPx: Int,
    imeDockPx: Int,
    liveDockPx: Int,
    paneHeightPx: Int,
    contentBottomRow: Int?,
    cellHeightPx: Float,
    alternateScreen: Boolean,
    owning: Boolean,
    composeOpen: Boolean,
): Float {
    if (alternateScreen) {
        if (composeOpen) return 0f
        if (imePx <= navBarPx && imeTargetPx <= navBarPx && imeSourcePx <= navBarPx) return 0f
        val resizedForTarget = altScreenImeOcclusionPx(
            alternateScreen = true,
            owning = owning,
            imeTargetPx = imeTargetPx,
            targetDockPx = imeDockPx,
            restingNavPx = restingNavPx,
            restingDockPx = restingDockPx,
            paneHeightPx = paneHeightPx,
            cellHeightPx = cellHeightPx,
        ) > 0
        // Keep owned alt-screen TUIs anchored throughout IME dismissal even after the remote
        // full-height redraw arrives mid-animation.
        val closingFromResized = imeTargetPx <= restingNavPx && altScreenImeOcclusionPx(
            alternateScreen = true,
            owning = owning,
            imeTargetPx = imeSourcePx,
            targetDockPx = imeDockPx,
            restingNavPx = restingNavPx,
            restingDockPx = restingDockPx,
            paneHeightPx = paneHeightPx,
            cellHeightPx = cellHeightPx,
        ) > 0
        if (resizedForTarget || closingFromResized) return 0f
    }
    if (imeSourcePx != imeTargetPx) {
        val startIme = maxOf(imeSourcePx, restingNavPx)
        val endIme = maxOf(imeTargetPx, restingNavPx)
        if (startIme != endIme) {
            val t = ((imePx - startIme).toFloat() / (endIme - startIme).toFloat()).coerceIn(0f, 1f)
            val startBaseDock = if (imeSourcePx > restingNavPx) imeDockPx else restingDockPx
            val endBaseDock = if (imeTargetPx > restingNavPx) imeDockPx else restingDockPx
            val startDock = if (composeOpen) maxOf(liveDockPx, startBaseDock) else startBaseDock
            val endDock = if (composeOpen) maxOf(liveDockPx, endBaseDock) else endBaseDock
            val startShift = overlayShift(
                imePx = imeSourcePx,
                navBarPx = restingNavPx,
                dockPx = startDock,
                restingNavPx = restingNavPx,
                restingDockPx = restingDockPx,
                paneHeightPx = paneHeightPx,
                contentBottomRow = contentBottomRow,
                cellHeightPx = cellHeightPx,
            )
            val endShift = overlayShift(
                imePx = imeTargetPx,
                navBarPx = restingNavPx,
                dockPx = endDock,
                restingNavPx = restingNavPx,
                restingDockPx = restingDockPx,
                paneHeightPx = paneHeightPx,
                contentBottomRow = contentBottomRow,
                cellHeightPx = cellHeightPx,
            )
            return startShift + (endShift - startShift) * t
        }
    }
    val fallbackDock = if (imePx > navBarPx) imeDockPx else restingDockPx
    val effectiveDock = if (liveDockPx > 0) liveDockPx else fallbackDock
    return overlayShift(
        imePx = imePx,
        navBarPx = navBarPx,
        dockPx = effectiveDock,
        restingNavPx = restingNavPx,
        restingDockPx = restingDockPx,
        paneHeightPx = paneHeightPx,
        contentBottomRow = contentBottomRow,
        cellHeightPx = cellHeightPx,
    )
}
