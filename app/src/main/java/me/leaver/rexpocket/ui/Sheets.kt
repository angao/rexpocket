package me.leaver.rexpocket.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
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
import kotlinx.coroutines.Job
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
    val enterOffsetPx = with(density) { 76.dp.toPx() }
    val dragOffset = remember { Animatable(enterOffsetPx) }
    val enterAlpha = remember { Animatable(0f) }
    val enterScale = remember { Animatable(0.965f) }
    val scope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)

    LaunchedEffect(Unit) {
        launch {
            dragOffset.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 340f),
            )
        }
        launch {
            enterScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.88f, stiffness = 360f),
            )
        }
        launch {
            enterAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(220, easing = SheetEaseOut),
            )
        }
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
        val scrimColor = Colors.scrim
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (recordOverlayBackdrop) Modifier.glassBackdropSource(sheetBackdrop) else Modifier)
                    .drawBehind {
                        val dragFade = 1f - (dragOffset.value / (dismissThresholdPx * 3f)).coerceIn(0f, 0.45f)
                        drawRect(scrimColor.copy(alpha = scrimColor.alpha * enterAlpha.value * dragFade))
                    }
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
                        .graphicsLayer {
                            translationY = dragOffset.value.coerceAtLeast(0f)
                            scaleX = enterScale.value
                            scaleY = enterScale.value
                            alpha = enterAlpha.value
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        }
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
                                                    spring(dampingRatio = 0.84f, stiffness = 360f),
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        scope.launch {
                                            dragOffset.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.84f, stiffness = 360f),
                                            )
                                        }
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
            Modifier
                .fillMaxWidth()
                .smoothSheetHeight()
                .verticalScroll(scrollState)
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
        ) {
            if (title != null) {
                SheetHeader(title = title, onClose = onDismiss)
            }
            rows.content()
        }
    }
}

internal val SheetEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val SheetHeightSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 340f)
private val SheetSlideInSpring = spring(
    dampingRatio = 0.92f,
    stiffness = 340f,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)
private val SheetSlideOutSpring = spring(
    dampingRatio = 0.96f,
    stiffness = 380f,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)

private class SheetHeightState {
    var anim: Animatable<Float, AnimationVector1D>? = null
    var lastMaxHeight: Int = -1
    var lastTargetHeight: Int = -1
    var job: Job? = null
}

/**
 * Smoothly animates [ActionSheet]'s viewport-clamped height across sub-page and editor transitions
 * in the layout phase (zero per-frame recomposition), while tracking window/IME height changes 1:1
 * without lag.
 */
@Composable
private fun Modifier.smoothSheetHeight(): Modifier {
    val scope = rememberCoroutineScope()
    val state = remember { SheetHeightState() }
    return this
        .clipToBounds()
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val target = placeable.height
            val maxH = constraints.maxHeight
            val anim = state.anim
            if (anim == null || maxH != state.lastMaxHeight) {
                state.job?.cancel()
                state.job = null
                state.anim = Animatable(target.toFloat())
                state.lastMaxHeight = maxH
                state.lastTargetHeight = target
                layout(placeable.width, target) {
                    placeable.placeRelative(0, 0)
                }
            } else {
                if (target != state.lastTargetHeight) {
                    state.lastTargetHeight = target
                    state.job?.cancel()
                    state.job = scope.launch {
                        anim.animateTo(
                            targetValue = target.toFloat(),
                            animationSpec = SheetHeightSpring,
                        )
                    }
                }
                val current = anim.value.roundToInt().coerceIn(constraints.minHeight, maxH)
                layout(placeable.width, current) {
                    placeable.placeRelative(0, 0)
                }
            }
        }
}

/**
 * Shared horizontal glide + fade transition for sub-pages and inline editors inside [ActionSheet].
 *
 * Uses an instant [SizeTransform] inside the scroll container so [smoothSheetHeight] animates the
 * actual viewport-clamped sheet height instead of racing across unbounded scrollable content.
 */
internal fun sheetPageTransition(forward: Boolean): ContentTransform {
    val enter = slideInHorizontally(
        animationSpec = SheetSlideInSpring,
        initialOffsetX = { if (forward) (it * 0.14f).toInt() else -(it * 0.14f).toInt() },
    ) + scaleIn(
        initialScale = 0.985f,
        animationSpec = spring(dampingRatio = 0.92f, stiffness = 340f),
    ) + fadeIn(tween(260, delayMillis = 35, easing = SheetEaseOut))
    val exit = slideOutHorizontally(
        animationSpec = SheetSlideOutSpring,
        targetOffsetX = { if (forward) -(it * 0.06f).toInt() else (it * 0.06f).toInt() },
    ) + fadeOut(tween(180, easing = SheetEaseOut))
    return ContentTransform(
        targetContentEnter = enter,
        initialContentExit = exit,
        sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
    )
}

/**
 * Circular iOS 26 Liquid Glass navigation orb for modal sheet headers (Back, Close, Cancel).
 * Renders a luminous translucent glass sphere with 45° directional Fresnel bevel lighting,
 * internal catchlight sheen, airy elevation shadow, and spring press physics without stacking
 * a second real-time backdrop blur layer over the already-blurred sheet window.
 */
@Composable
internal fun SheetGlassCircleButton(
    @DrawableRes icon: Int,
    spoken: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Colors.ink,
    enabled: Boolean = true,
    prominent: Boolean = false,
) {
    val dark = Colors.isDark
    val interaction = remember { MutableInteractionSource() }
    val glassFill = if (dark) Color(0x14DCEBFF) else Color(0x8CFFFFFF)
    val bg by animateColorAsState(
        targetValue = if (prominent) Colors.accentFill else glassFill,
        animationSpec = tween(160),
        label = "sheetGlassOrbBg",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            prominent -> Colors.onAccent
            enabled -> tint
            else -> Colors.muted.copy(alpha = 0.65f)
        },
        animationSpec = tween(160),
        label = "sheetGlassOrbTint",
    )
    val sheen = remember(dark, prominent) {
        when {
            prominent -> Brush.linearGradient(
                0.0f to Color(0x2EFFFFFF),
                0.52f to Color.Transparent,
                start = Offset.Zero,
                end = Offset.Infinite,
            )

            dark -> Brush.linearGradient(
                0.0f to Color(0x24FFFFFF),
                0.48f to Color.Transparent,
                1.0f to Color(0x10FFFFFF),
                start = Offset.Zero,
                end = Offset.Infinite,
            )

            else -> Brush.linearGradient(
                0.0f to Color(0x40FFFFFF),
                0.50f to Color.Transparent,
                1.0f to Color(0x0A0F172A),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        }
    }
    val rim = remember(dark, prominent) {
        when {
            prominent -> Brush.linearGradient(
                0.0f to Color(0x4CFFFFFF),
                0.50f to Color.Transparent,
                1.0f to Color(0x1CFFFFFF),
                start = Offset.Zero,
                end = Offset.Infinite,
            )

            dark -> Brush.linearGradient(
                0.0f to Color(0x54FFFFFF),
                0.46f to Color(0x12FFFFFF),
                1.0f to Color(0x2CFFFFFF),
                start = Offset.Zero,
                end = Offset.Infinite,
            )

            else -> Brush.linearGradient(
                0.0f to Color(0xFFFFFFFF),
                0.46f to Color(0x160F172A),
                1.0f to Color(0xA6FFFFFF),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        }
    }
    val shadowColor = when {
        prominent -> Colors.accent.copy(alpha = if (dark) 0.45f else 0.30f)
        dark -> Color(0x99000000)
        else -> Colors.shadow
    }
    val shadowElevation = when {
        prominent -> if (dark) 10.dp else 8.dp
        dark -> 10.dp
        else -> 8.dp
    }
    Box(
        modifier
            .size(48.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .then(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Modifier.glassOrb(
                            fill = bg,
                            shadowColor = when {
                                prominent -> Colors.accent
                                dark -> Color.Black
                                else -> Color(0xFF0E1B33)
                            },
                            shadowAlpha = when {
                                prominent -> if (dark) 0.40f else 0.26f
                                dark -> 0.32f
                                else -> 0.10f
                            },
                            lift = enabled,
                        )
                    } else {
                        Modifier
                            .then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.92f) else Modifier)
                            .shadow(
                                elevation = shadowElevation,
                                shape = CircleShape,
                                clip = false,
                                ambientColor = shadowColor,
                                spotColor = shadowColor,
                            )
                            .clip(CircleShape)
                            .background(bg)
                            .background(sheen)
                            .border(0.75.dp, rim, CircleShape)
                    },
                )
                .indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, iconTint, size = 22.dp)
        }
    }
}

/** Multi-page sheet header: optional Liquid Glass back orb on the left, centred title, close orb on the right. */
@Composable
internal fun SheetHeader(
    title: String,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val currentOnBack by rememberUpdatedState(onBack)
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 2.dp),
    ) {
        AnimatedVisibility(
            visible = onBack != null,
            enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
                initialScale = 0.84f,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
            ),
            exit = fadeOut(tween(150, easing = SheetEaseOut)) + scaleOut(
                targetScale = 0.84f,
                animationSpec = tween(150, easing = SheetEaseOut),
            ),
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            SheetGlassCircleButton(
                icon = R.drawable.ic_back,
                spoken = stringResource(R.string.action_back),
                onClick = { currentOnBack?.invoke() },
            )
        }
        AnimatedContent(
            targetState = title,
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 30, easing = SheetEaseOut)) + slideInVertically(
                    animationSpec = tween(240, easing = SheetEaseOut),
                    initialOffsetY = { it / 6 },
                )) togetherWith fadeOut(tween(130, easing = SheetEaseOut))
            },
            label = "sheetHeaderTitle",
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 60.dp),
        ) { shownTitle ->
            Text(
                shownTitle,
                color = Colors.ink,
                fontSize = TextStyles.title,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SheetGlassCircleButton(
            icon = R.drawable.ic_close,
            spoken = stringResource(R.string.action_close),
            onClick = onClose,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

/**
 * iOS 26 form sheet navigation bar: circular Liquid Glass `×` cancel orb on the left, centered title,
 * and circular `✓` confirm orb on the right (solid luminous sapphire when ready, glass orb when disabled).
 */
@Composable
internal fun SheetActionHeader(
    title: String,
    canConfirm: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = stringResource(R.string.action_save),
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 2.dp),
    ) {
        SheetGlassCircleButton(
            icon = R.drawable.ic_close,
            spoken = stringResource(R.string.action_cancel),
            onClick = onCancel,
            modifier = Modifier.align(Alignment.CenterStart),
        )

        Text(
            title,
            color = Colors.ink,
            fontSize = TextStyles.title,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 60.dp),
        )

        SheetGlassCircleButton(
            icon = R.drawable.ic_check,
            spoken = confirmLabel,
            onClick = onConfirm,
            enabled = canConfirm,
            prominent = canConfirm,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

/** Muted group caption above grouped cards in sheets and palettes. */
@Composable
internal fun GroupCaption(text: String) {
    Text(
        text,
        color = Colors.muted,
        fontSize = TextStyles.label,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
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
        GroupCaption(label)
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
