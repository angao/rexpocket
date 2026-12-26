package me.leaver.rexpocket.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// What the window has room for. The app is one column on a phone, one column held to a readable
// width on a small tablet or an unfolded foldable, and a list beside its pane on a tablet or a desk
// window - including a window resized to either side of the lines.

/** Window size class lower bounds (matching Android WindowSizeClass breakpoints). */
internal val WINDOW_MEDIUM_WIDTH = 600.dp
internal val WINDOW_EXPANDED_WIDTH = 840.dp
private val WINDOW_MEDIUM_HEIGHT = 480.dp

/** The list beside the pane: wide enough for a title, never more than this share of the window. */
private const val LIST_SHARE = 0.4f
private val LIST_MIN = 320.dp
private val LIST_MAX = 420.dp

/** How wide the list beside a pane is drawn, in a window this wide. */
internal fun listPaneWidth(window: Dp): Dp = (window * LIST_SHARE).coerceIn(LIST_MIN, LIST_MAX)

/** One column in a window too wide for one: the width a sheet or sidebar stays readable at. */
internal val COLUMN_MAX = 560.dp

/** Maximum width for the centred home column on medium-width windows (e.g. portrait tablets). */
internal val HOME_COLUMN_MAX = 680.dp

/** How the app lays itself out in a window. */
internal enum class WindowLayout {
    /** One column, edge to edge: a phone. */
    OneColumn,

    /** One column held to [HOME_COLUMN_MAX] and centred: too wide for one line, too narrow for two. */
    CappedColumn,

    /** The list on the left, the open pane on the right. */
    ListDetail,
}

/**
 * What a window is laid out as, given what there is to show. A pane that is open takes the whole
 * window when there is no room beside it, and a host list with nothing in it has nothing to put
 * beside a pane either.
 */
internal fun layoutFor(width: Dp, height: Dp, hasHosts: Boolean, terminalOpen: Boolean): WindowLayout = when {
    width >= WINDOW_EXPANDED_WIDTH && height >= WINDOW_MEDIUM_HEIGHT && hasHosts -> WindowLayout.ListDetail
    terminalOpen -> WindowLayout.OneColumn
    width >= WINDOW_MEDIUM_WIDTH -> WindowLayout.CappedColumn
    else -> WindowLayout.OneColumn
}

/** Minimum user-resized sidebar width: keeps bottom floating controls and titles clear. */
internal val SIDEBAR_MIN = 280.dp

/** Minimum width kept for the terminal pane beside a user-resized sidebar. */
private val SIDEBAR_TERMINAL_MIN = 360.dp

private const val SIDEBAR_MAX_SHARE = 0.55f

/**
 * Clamps a user-chosen sidebar width to a range that keeps both the host list and the terminal
 * pane usable; null falls back to [listPaneWidth].
 */
internal fun resolvedSidebarWidth(window: Dp, preferred: Dp?): Dp {
    if (preferred == null) return listPaneWidth(window)
    val max = minOf(window * SIDEBAR_MAX_SHARE, window - SIDEBAR_TERMINAL_MIN, COLUMN_MAX)
        .coerceAtLeast(SIDEBAR_MIN)
    return preferred.coerceIn(SIDEBAR_MIN, max)
}

/** Whether the side host list is visible in [WindowLayout.ListDetail]: always shown when no pane is open. */
internal fun showListSidebar(terminalOpen: Boolean, sidebarCollapsed: Boolean): Boolean =
    !terminalOpen || !sidebarCollapsed

/** The widest a terminal's dock is drawn: one hand's reach, however wide the window is. */
private val DOCK_MAX = 720.dp

/**
 * A row of controls held to the width two thumbs can reach across and centred, so a terminal's dock
 * does not run the whole width of a desk window. On a phone it is the window, edge to edge.
 */
@Composable
internal fun ReachableWidth(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = DOCK_MAX).fillMaxWidth()) { content() }
    }
}
