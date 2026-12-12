package me.leaver.rexpocket.ui

import android.os.Build
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.indication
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
    imeAware: Boolean = false,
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

    val sheetBody: @Composable (Boolean) -> Unit = { blurSupported ->
        val dark = Colors.isDark
        val containerFill = if (blurSupported) Colors.glassSheet else Colors.glassSheetOpaque
        val rim = remember(dark) { glassSheetRimBrush(dark) }
        val sheetBackdrop = rememberGlassBackdrop(baseColor = containerFill.compositeOver(Colors.bg))
        val overlayState = remember { SheetOverlayState() }
        val hasOverlay = overlayState.entries.isNotEmpty()
        val recordOverlayBackdrop = hasOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val baseBottomGap = maxOf(navBottom, 18.dp) + 10.dp
        val sheetBottomGap = if (imeAware) {
            val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            maxOf(imeBottom + 12.dp, baseBottomGap)
        } else {
            baseBottomGap
        }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (recordOverlayBackdrop) Modifier.glassBackdropSource(sheetBackdrop) else Modifier)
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
                            elevation = if (dark) 26.dp else 20.dp,
                            shape = sheetShape,
                            clip = false,
                            ambientColor = Colors.shadow,
                            spotColor = Colors.shadow,
                        )
                        .clip(sheetShape)
                        .background(containerFill)
                        .border(0.5.dp, rim, sheetShape)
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
                                .background(if (dark) Color(0x38FFFFFF) else Color(0x2E0F172A)),
                        )
                    }
                    // Cross-window blur is already active behind the sheet; render cards as translucent
                    // frosted glass over the blurred window instead of an opaque secondary layer.
                    // Reset LocalModalWindowBlur so dialogs stacked inside a sheet still open their own window.
                    CompositionLocalProvider(
                        LocalCardBackdrop provides null,
                        LocalSheetOverlay provides overlayState,
                        LocalModalWindowBlur provides null,
                    ) {
                        content()
                    }
                }
            }
            if (hasOverlay) {
                CompositionLocalProvider(LocalGlassBackdrop provides sheetBackdrop) {
                    overlayState.entries.forEach { entry ->
                        key(entry.id) {
                            entry.content()
                        }
                    }
                }
            }
        }
    }
    val hostedBlur = LocalModalWindowBlur.current
    if (hostedBlur != null) {
        sheetBody(hostedBlur)
    } else {
        RexModalWindow(onDismissRequest = onDismissRequest, blurRadius = 32.dp, imeAware = imeAware) {
            sheetBody(LocalModalWindowBlur.current == true)
        }
    }
}

/**
 * A bottom sheet in the app's colours: rows grouped on cards over the sheet background, matching
 * the host and session lists in both light and dark appearances.
 */
@Composable
internal fun ActionSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    imeAware: Boolean = false,
    scrollKey: Any? = Unit,
    content: @Composable SheetScope.() -> Unit,
) {
    val rows = SheetScope { action ->
        onDismiss()
        action()
    }
    RexModalSheet(onDismissRequest = onDismiss, imeAware = imeAware) {
        val scrollState = rememberScrollState()
        LaunchedEffect(scrollKey) {
            if (scrollState.value != 0) scrollState.scrollTo(0)
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(scrollState).padding(horizontal = 14.dp)
                .padding(bottom = 14.dp),
        ) {
            if (title != null) {
                SheetHeader(title = title, onClose = onDismiss)
            }
            rows.content()
        }
    }
}

/** Shared horizontal glide + fade transition for sub-pages inside a modal sheet. */
internal fun sheetPageTransition(forward: Boolean): ContentTransform {
    val enter = slideInHorizontally(
        animationSpec = tween(170, easing = FastOutSlowInEasing),
        initialOffsetX = { if (forward) (it * 0.08f).toInt() else -(it * 0.08f).toInt() },
    ) + fadeIn(tween(170, easing = FastOutSlowInEasing))
    val exit = slideOutHorizontally(
        animationSpec = tween(120, easing = FastOutSlowInEasing),
        targetOffsetX = { if (forward) -(it * 0.05f).toInt() else (it * 0.05f).toInt() },
    ) + fadeOut(tween(120, easing = FastOutSlowInEasing))
    return enter togetherWith exit
}

/** Multi-page sheet header: optional back button on the left, centred title, close button on the right. */
@Composable
internal fun SheetHeader(
    title: String,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val headerPlate = Colors.key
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
 * iOS 26 form sheet navigation bar: circular glass `×` cancel button on the left, centered title,
 * and circular `✓` confirm button on the right (solid sapphire when ready, muted glass when disabled).
 */
@Composable
internal fun SheetActionHeader(
    title: String,
    canConfirm: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = stringResource(R.string.action_save),
) {
    val dark = Colors.isDark
    val cancelInteraction = remember { MutableInteractionSource() }
    val saveInteraction = remember { MutableInteractionSource() }
    val saveBg by animateColorAsState(
        targetValue = if (canConfirm) Colors.accentFill else Colors.key,
        animationSpec = tween(160),
        label = "sheetHeaderSaveBg",
    )
    val saveTint by animateColorAsState(
        targetValue = if (canConfirm) Colors.onAccent else Colors.muted.copy(alpha = 0.65f),
        animationSpec = tween(160),
        label = "sheetHeaderSaveTint",
    )
    val cancelSpoken = stringResource(R.string.action_cancel)
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 2.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .size(48.dp)
                .clickable(
                    interactionSource = cancelInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onCancel,
                )
                .semantics { contentDescription = cancelSpoken },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .glassPressScale(cancelInteraction, pressedScale = 0.92f)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Colors.key)
                    .indication(cancelInteraction, LocalIndication.current),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.ic_close, Colors.ink, size = 22.dp)
            }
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
                .padding(horizontal = 56.dp),
        )

        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .size(48.dp)
                .clickable(
                    interactionSource = saveInteraction,
                    indication = null,
                    enabled = canConfirm,
                    role = Role.Button,
                    onClick = onConfirm,
                )
                .semantics { contentDescription = confirmLabel },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .then(if (canConfirm) Modifier.glassPressScale(saveInteraction, pressedScale = 0.92f) else Modifier)
                    .size(44.dp)
                    .then(
                        if (canConfirm) {
                            Modifier.shadow(
                                elevation = if (dark) 10.dp else 8.dp,
                                shape = CircleShape,
                                clip = false,
                                ambientColor = Colors.accent.copy(alpha = if (dark) 0.45f else 0.30f),
                                spotColor = Colors.accent.copy(alpha = if (dark) 0.45f else 0.30f),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .clip(CircleShape)
                    .background(saveBg)
                    .then(
                        if (canConfirm) {
                            Modifier.background(
                                Brush.verticalGradient(
                                    0.0f to Color(0x18FFFFFF),
                                    0.5f to Color.Transparent,
                                ),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .indication(saveInteraction, LocalIndication.current),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.ic_check, saveTint, size = 22.dp)
            }
        }
    }
}

/** Bold section heading placed above frosted input capsules in form sheets. */
@Composable
internal fun SectionHeading(text: String) {
    Text(
        text,
        color = Colors.ink,
        fontSize = TextStyles.subhead,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    )
}

/** Full-capsule standalone danger row (e.g. Delete host, Leave tailnet) at the foot of form sheets. */
@Composable
internal fun SheetDangerCapsule(
    label: String,
    icon: Int,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.98f)
            .height(52.dp)
            .glassCard(RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Colors.danger, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = Colors.danger,
            fontSize = TextStyles.body,
            fontWeight = FontWeight.Medium,
        )
    }
}

private val LocalSelectableGroup = compositionLocalOf { false }

/**
 * A card of rows, with an optional caption above it. The rows are separated by hairlines inset to
 * where their text starts, as the platform's grouped lists are: past the icon slot when the rows
 * have icons, at the margin when they do not.
 */
@Composable
internal fun SheetScope.Group(
    label: String? = null,
    icons: Boolean = true,
    selectable: Boolean = false,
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
    Column(
        Modifier
            .fillMaxWidth()
            .glassCard()
            .then(if (selectable) Modifier.selectableGroup() else Modifier),
    ) {
        val inset = if (icons) 56.dp else 16.dp
        CompositionLocalProvider(LocalSelectableGroup provides selectable) {
            GroupRows(this@Group, inset, content)
        }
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
    val action = { if (keepOpen) onClick() else close(onClick) }
    val inSelectableGroup = LocalSelectableGroup.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (inSelectableGroup) {
                    Modifier.selectable(selected = marked, role = Role.RadioButton, onClick = action)
                } else {
                    Modifier.clickable(onClick = action)
                },
            )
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
