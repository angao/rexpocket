package me.leaver.rexpocket.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.terminal.TerminalLink

// Bottom sheets: the session switcher and the grouped action menus.

/**
 * Every session on this Rex, nothing more. Picking one opens it on the pane the phone showed
 * there last time; the tab bar and pane strip take over from there.
 */
@Composable
internal fun SessionSheet(
    state: PocketState,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onCreate: () -> Unit,
) {
    ActionSheet(onDismiss = onDismiss, title = stringResource(R.string.sessions)) {
        Group(icons = false) {
            state.sessions.forEach { session ->
                val active = session.id == state.activeSessionId
                val tabs = state.views[session.id]?.windows?.size
                SheetItem(
                    label = session.label,
                    detail = tabs?.let { pluralStringResource(R.plurals.session_window_count, it, it) },
                    marked = active,
                ) { onOpen(session.id) }
            }
        }
        Group {
            SheetItem(
                stringResource(R.string.session_new),
                Colors.accent,
                icon = R.drawable.ic_add,
                onClick = onCreate
            )
        }
    }
}

/**
 * A link or document path long-pressed in the pane: web URLs can be opened in the browser, shared,
 * or opened in Leaf; local document paths can be opened in Leaf (when available on the Rex server)
 * or copied.
 */
@Composable
internal fun LinkSheet(
    link: TerminalLink,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onOpenInLeaf: (() -> Unit)? = null,
) {
    ActionSheet(onDismiss = onDismiss, title = link.text) {
        Group {
            when (link) {
                is TerminalLink.File -> {
                    if (onOpenInLeaf != null) {
                        SheetItem(
                            stringResource(R.string.link_open_in_leaf),
                            Colors.accent,
                            icon = R.drawable.ic_bolt,
                            onClick = onOpenInLeaf
                        )
                    }
                    SheetItem(stringResource(R.string.link_copy), icon = R.drawable.ic_copy, onClick = onCopy)
                }

                is TerminalLink.Web -> {
                    SheetItem(
                        stringResource(R.string.link_open),
                        Colors.accent,
                        icon = R.drawable.ic_open_in_new,
                        onClick = onOpen
                    )
                    if (onOpenInLeaf != null) {
                        SheetItem(
                            stringResource(R.string.link_open_in_leaf),
                            icon = R.drawable.ic_bolt,
                            onClick = onOpenInLeaf
                        )
                    }
                    SheetItem(stringResource(R.string.link_copy), icon = R.drawable.ic_copy, onClick = onCopy)
                    SheetItem(stringResource(R.string.link_share), icon = R.drawable.ic_share, onClick = onShare)
                }
            }
        }
    }
}

/**
 * Lets a sheet row close its sheet. The row's action runs once the sheet has gone: a dialog it opens
 * would otherwise ask for the keyboard while the sheet's window still holds it, and lose it when that
 * window is removed.
 */
internal class SheetScope(val close: (() -> Unit) -> Unit)

/**
 * Custom non-Material Apple Liquid Glass floating bottom sheet:
 * - Raw [Dialog] with Android 12+ cross-window blur behind the dimmed scrim (no Material
 *   ModalBottomSheet offset/border artifacts).
 * - Detached rounded glass card with dual-specular Fresnel rim, spring entrance, tap-outside and
 *   swipe-down-on-handle dismissal.
 */
@Composable
internal fun RexModalSheet(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    val sheetShape = RoundedCornerShape(34.dp)
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 100.dp.toPx() }
    val enterOffsetPx = with(density) { 48.dp.toPx() }
    val dragOffset = remember { Animatable(enterOffsetPx) }
    val scope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    LaunchedEffect(Unit) {
        dragOffset.animateTo(
            targetValue = 0f,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        )
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        SystemBarAppearance(Colors.isDark)
        ClearExpiredClipboardOnFocus()
        val blurSupported = rememberCrossWindowBlurEnabled()
        ApplyWindowBlur(enabled = blurSupported, blurRadius = 32.dp, fullScreen = true)
        val dark = Colors.isDark
        val containerFill = if (blurSupported) Colors.glassSheet else Colors.glassSheetOpaque
        val rimColor = if (dark) Color(0x26FFFFFF) else Color(0x14000000)

        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        val sheetBottomGap = maxOf(imeBottom + 12.dp, maxOf(navBottom, 18.dp) + 10.dp)
        Box(
            Modifier
                .fillMaxSize()
                .background(Colors.scrim)
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = { currentOnDismiss() },
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .padding(start = 10.dp, end = 10.dp, top = 24.dp, bottom = sheetBottomGap)
                    .widthIn(max = 580.dp)
                    .fillMaxWidth()
                    .offset { IntOffset(0, dragOffset.value.roundToInt().coerceAtLeast(0)) }
                    .shadow(
                        elevation = if (dark) 26.dp else 18.dp,
                        shape = sheetShape,
                        clip = false,
                        ambientColor = Colors.shadow,
                        spotColor = Colors.shadow,
                    )
                    .clip(sheetShape)
                    .ambientCanvas(containerFill)
                    .border(0.5.dp, rimColor, sheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                // Drag handle region: swipe down to dismiss cleanly.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .pointerInput(dismissThresholdPx) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    if (dragOffset.value >= dismissThresholdPx) {
                                        currentOnDismiss()
                                    } else {
                                        scope.launch {
                                            dragOffset.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium),
                                            )
                                        }
                                    }
                                },
                                onDragCancel = {
                                    scope.launch { dragOffset.animateTo(0f) }
                                },
                                onVerticalDrag = { _, dragAmount ->
                                    scope.launch {
                                        dragOffset.snapTo((dragOffset.value + dragAmount).coerceAtLeast(0f))
                                    }
                                },
                            )
                        }
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 38.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(if (dark) Color(0x45FFFFFF) else Color(0x2E0F172A)),
                    )
                }
                // Cross-window blur is already active behind the sheet; render cards as translucent
                // frosted glass over the blurred window instead of an opaque secondary layer.
                CompositionLocalProvider(LocalCardBackdrop provides null) {
                    content()
                }
            }
        }
    }
}

/**
 * A bottom sheet in the app's colours: rows grouped on cards over the sheet background, matching
 * the host and session lists in both light and dark appearances.
 */
@Composable
internal fun ActionSheet(onDismiss: () -> Unit, title: String? = null, content: @Composable SheetScope.() -> Unit) {
    val rows = SheetScope { action ->
        onDismiss()
        action()
    }
    RexModalSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)
                .padding(bottom = 14.dp),
        ) {
            if (title != null) {
                Text(
                    title,
                    color = Colors.ink,
                    fontSize = TextStyles.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                )
            }
            rows.content()
        }
    }
}

/** Multi-page sheet header: optional back button on the left, centred title, close button on the right. */
@Composable
internal fun SheetHeader(
    title: String,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val headerPlate = if (Colors.isDark) Color(0x1AFFFFFF) else Color(0x120F172A)
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 4.dp),
    ) {
        if (onBack != null) {
            RoundButton(
                R.drawable.ic_back,
                stringResource(R.string.action_back),
                onBack,
                plate = headerPlate,
                size = 36.dp,
                iconSize = 20.dp,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        Text(
            title,
            color = Colors.ink,
            fontSize = TextStyles.title,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 44.dp),
        )
        RoundButton(
            R.drawable.ic_close,
            stringResource(R.string.action_close),
            onClose,
            plate = headerPlate,
            size = 36.dp,
            iconSize = 20.dp,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

/**
 * A card of rows, with an optional caption above it. The rows are separated by hairlines inset to
 * where their text starts, as the platform's grouped lists are: past the icon slot when the rows
 * have icons, at the margin when they do not.
 */
@Composable
internal fun SheetScope.Group(
    label: String? = null,
    icons: Boolean = true,
    content: @Composable SheetScope.() -> Unit,
) {
    if (label != null) {
        Text(
            label,
            color = Colors.muted,
            fontSize = TextStyles.label,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 8.dp),
        )
    } else {
        Spacer(Modifier.height(12.dp))
    }
    Column(Modifier.fillMaxWidth().glassCard()) {
        val inset = if (icons) 56.dp else 16.dp
        GroupRows(this@Group, inset, content)
    }
}

/** Lays the rows of a group out with a hairline between each pair. */
@Composable
private fun GroupRows(scope: SheetScope, inset: Dp, content: @Composable SheetScope.() -> Unit) {
    SubcomposeLayout { constraints ->
        val rows = subcompose("rows") { scope.content() }.map { it.measure(constraints.copy(minHeight = 0)) }
        val line = 0.5.dp.roundToPx().coerceAtLeast(1)
        val height = rows.sumOf { it.height } + line * (rows.size - 1).coerceAtLeast(0)
        val divider = subcompose("lines") {
            repeat((rows.size - 1).coerceAtLeast(0)) {
                Box(
                    Modifier.fillMaxWidth().height(0.5.dp).background(Colors.line)
                )
            }
        }.map {
            it.measure(
                constraints.copy(
                    minHeight = 0,
                    minWidth = 0,
                    maxWidth = constraints.maxWidth - inset.roundToPx()
                )
            )
        }
        layout(constraints.maxWidth, height) {
            var y = 0
            rows.forEachIndexed { i, row ->
                if (i > 0) {
                    divider[i - 1].placeRelative(inset.roundToPx(), y)
                    y += line
                }
                row.place(0, y)
                y += row.height
            }
        }
    }
}

/**
 * One row of a sheet: an optional leading icon, the label, a detail or a check at the end. The row is
 * 56 dp high, the platform's one-line list item. A group's rows either all have icons or none do,
 * so their labels share one keyline.
 *
 * A row that only changes what its own detail shows - a switch, a pick between two - stays open
 * ([keepOpen]): closing the sheet would take away the one place the change is visible.
 */
@Composable
internal fun SheetScope.SheetItem(
    label: String,
    color: Color = Colors.ink,
    detail: String? = null,
    marked: Boolean = false,
    icon: Int? = null,
    keepOpen: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable { if (keepOpen) onClick() else close(onClick) }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Glyph(icon, if (color == Colors.ink) Colors.muted else color, size = 24.dp)
            Spacer(Modifier.width(16.dp))
        }
        SingleLineLabel(
            label,
            color = color,
            fontWeight = if (marked) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (detail != null) {
            Spacer(Modifier.width(12.dp))
            Text(detail, color = Colors.muted, fontSize = TextStyles.label, maxLines = 1)
        }
        if (marked) {
            Spacer(Modifier.width(12.dp))
            Glyph(R.drawable.ic_check, Colors.accent, size = 20.dp)
        }
    }
}
