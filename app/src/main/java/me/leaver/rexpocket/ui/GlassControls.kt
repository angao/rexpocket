package me.leaver.rexpocket.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import me.leaver.rexpocket.R
import kotlin.math.roundToInt

// ---- Non-Material Apple Liquid Glass Controls ------------------------------------------------

/** Apple-style translucent capsule toggle replacing Material Switch. */
@Composable
internal fun GlassSwitch(checked: Boolean, modifier: Modifier = Modifier) {
    val offTrack = if (Colors.isDark) Color(0x24FFFFFF) else Color(0x1F0E1A16)
    val trackColor = animateColorAsState(
        targetValue = if (checked) Colors.ok else offTrack,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "glassSwitchTrack",
    )
    val thumbOffset = animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = Spring.StiffnessMedium),
        label = "glassSwitchThumb",
    )
    Box(
        modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(CircleShape)
            .drawBehind { drawRect(trackColor.value) }
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset { IntOffset(thumbOffset.value.roundToPx(), 0) }
                .size(26.dp)
                .shadow(
                    elevation = 4.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Colors.shadow,
                    spotColor = Colors.shadow,
                )
                .background(Color.White, CircleShape),
        )
    }
}

/** Apple-style glass slider replacing Material Slider, with full TalkBack semantics and RTL support. */
@Composable
internal fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    steps: Int = 0,
) {
    val currentOnChange by rememberUpdatedState(onValueChange)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val coercedValue = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val fraction = ((coercedValue - valueRange.start) / span).coerceIn(0f, 1f)
    var trackWidthPx by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val thumbSize = 26.dp
    val density = LocalDensity.current
    val thumbPx = with(density) { thumbSize.toPx() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dragProgress = animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = GLASS_PRESS_SPRING,
        label = "glassSliderThumb",
    )

    fun snapValue(raw: Float): Float {
        val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
        if (steps <= 0) return clamped
        val intervals = steps + 1
        val stepIndex = (((clamped - valueRange.start) / span) * intervals).roundToInt().coerceIn(0, intervals)
        return (valueRange.start + (stepIndex.toFloat() / intervals) * span)
            .coerceIn(valueRange.start, valueRange.endInclusive)
    }

    fun valueForX(x: Float): Float {
        val usable = (trackWidthPx - thumbPx).coerceAtLeast(1f)
        val rawFraction = ((x - thumbPx * 0.5f) / usable).coerceIn(0f, 1f)
        val directional = if (isRtl) 1f - rawFraction else rawFraction
        return snapValue(valueRange.start + directional * span)
    }

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(coercedValue, valueRange, steps)
                setProgress { target ->
                    val next = snapValue(target)
                    if (next == coercedValue) {
                        false
                    } else {
                        currentOnChange(next)
                        true
                    }
                }
            }
            .onSizeChanged { trackWidthPx = it.width }
            .pointerInput(valueRange, steps, isRtl, thumbPx) {
                detectTapGestures { offset -> currentOnChange(valueForX(offset.x)) }
            }
            .pointerInput(valueRange, steps, isRtl, thumbPx) {
                try {
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = true },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, _ ->
                        change.consume()
                        currentOnChange(valueForX(change.position.x))
                    }
                } finally {
                    dragging = false
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // Track background
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(if (Colors.isDark) Color(0x22FFFFFF) else Color(0x1C0E1A16)),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(6.dp)
                    .background(Colors.accent, CircleShape),
            )
        }
        // Luminous tactile liquid thumb
        Box(
            Modifier
                .offset { IntOffset(((trackWidthPx - thumbPx).coerceAtLeast(0f) * fraction).roundToInt(), 0) }
                .graphicsLayer {
                    val p = dragProgress.value
                    scaleX = lerp(1f, 1.18f, p)
                    scaleY = lerp(1f, 1.08f, p)
                }
                .size(thumbSize)
                .shadow(
                    elevation = if (dragging) 10.dp else 6.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Colors.shadow,
                    spotColor = Colors.shadow,
                )
                .background(Color.White, CircleShape)
                .border(0.5.dp, if (Colors.isDark) Color(0x20FFFFFF) else Color(0x140E1A16), CircleShape),
        )
    }
}

/** Apple-style circular selection badge replacing Material Checkbox & RadioButton. */
@Composable
internal fun GlassSelectionCircle(selected: Boolean, modifier: Modifier = Modifier) {
    val bg = animateColorAsState(
        targetValue = if (selected) Colors.accentFill else Colors.clear,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "glassCheckBg",
    )
    Box(
        modifier
            .size(24.dp)
            .clip(CircleShape)
            .drawBehind { drawRect(bg.value) }
            .border(
                width = if (selected) 0.dp else 1.5.dp,
                color = if (selected) Colors.clear else Colors.muted.copy(alpha = 0.65f),
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Glyph(R.drawable.ic_check, Colors.onAccent, size = 15.dp)
        }
    }
}

/** Zero-overhead anchor reference that reads root bounds live while attached. */
@Stable
internal class AnchorBounds {
    internal var coords: LayoutCoordinates? = null
    fun read(): Rect? = coords?.takeIf { it.isAttached }?.boundsInRoot()
}

@Composable
internal fun rememberAnchorBounds(): AnchorBounds = remember { AnchorBounds() }

internal fun Modifier.popoverAnchor(anchor: AnchorBounds): Modifier = onGloballyPositioned { anchor.coords = it }

internal enum class PopoverAlignment { Start, Center, End }

private val DefaultPopoverShape = RoundedCornerShape(Radius.groupCard)

/** Shared horizontal slide + size transform for multi-page [GlassPopover] menus. */
internal fun AnimatedContentTransitionScope<*>.popoverPageTransition(forward: Boolean): ContentTransform {
    val enter = slideInHorizontally(
        animationSpec = spring(dampingRatio = 0.90f, stiffness = 380f),
        initialOffsetX = { if (forward) (it * 0.2f).toInt() else -(it * 0.2f).toInt() },
    ) + fadeIn(tween(200, delayMillis = 20, easing = SheetEaseOut))
    val exit = slideOutHorizontally(
        animationSpec = tween(160, easing = SheetEaseOut),
        targetOffsetX = { if (forward) -(it * 0.12f).toInt() else (it * 0.12f).toInt() },
    ) + fadeOut(tween(130, easing = SheetEaseOut))
    return (enter togetherWith exit) using SizeTransform(clip = true) { _, _ ->
        spring(dampingRatio = 0.88f, stiffness = 380f)
    }
}

/** Shared back-navigable header for sub-pages inside a multi-page [GlassPopover]. */
@Composable
internal fun GlassPopoverSubPageHeader(title: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 4.dp),
        ) {
            RoundButton(
                icon = R.drawable.ic_chevron_left,
                spoken = stringResource(R.string.action_back),
                onClick = onBack,
                modifier = Modifier.align(Alignment.CenterStart),
                tint = Colors.accent,
                size = 48.dp,
                iconSize = 22.dp,
            )
            Text(
                title,
                color = Colors.ink,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 48.dp),
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Colors.line),
        )
    }
}

@Immutable
internal data class GlassPopoverStyle(
    val blurRadius: Dp = 10.dp,
    val refractionHeight: Dp = 16.dp,
    val refractionAmount: Dp = 32.dp,
    val surfaceColor: Color? = null,
    val shape: Shape = DefaultPopoverShape,
)

/**
 * Unified floating Liquid Glass popover rendered in-window over the live [LayerBackdrop] hosted by
 * [SheetOverlayHost] (used by [GlassDropdownMenu], [HomeAddMenu], [EyeActivityButton], and
 * anchored [ConfirmDialog]s).
 *
 * Anchors to [anchor] (tracked live across rotation/resize while attached) when provided, or to the
 * enclosing parent layout via an empty sibling marker when null.
 */
@Composable
internal fun GlassPopover(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    overlay: SheetOverlayState? = null,
    anchor: AnchorBounds? = null,
    minWidth: Dp = POPOVER_MIN_WIDTH,
    maxWidth: Dp = 248.dp,
    alignment: PopoverAlignment = PopoverAlignment.Start,
    anchorGap: Dp = 0.dp,
    dimScale: Float = 0f,
    style: GlassPopoverStyle = GlassPopoverStyle(),
    dismissLabel: String? = null,
    onBack: (() -> Unit)? = null,
    onExitFinished: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val resolvedOverlay = overlay ?: checkNotNull(LocalSheetOverlay.current) {
        "GlassPopover requires an enclosing RexModalSheet or explicit overlay"
    }
    val anchorCoords = remember { MutableRef<LayoutCoordinates?>(null) }
    var keepMounted by remember { mutableStateOf(expanded) }
    val active = expanded || keepMounted
    LaunchedEffect(expanded) { if (expanded) keepMounted = true }
    var liveAnchor by remember { mutableStateOf<Rect?>(null) }

    if (anchor == null) {
        // Store only the LayoutCoordinates ref while closed so scrolling rows never call boundsInRoot();
        // publish the resolved Rect only while active so rotation, resize, or IME reposition immediately.
        Box(
            Modifier.onGloballyPositioned { coords ->
                anchorCoords.value = coords
                if (active) {
                    val rect = coords.parentLayoutCoordinates?.boundsInRoot()
                    if (liveAnchor != rect) liveAnchor = rect
                }
            },
        )
    }
    if (!active) return

    GlassPopoverHost(
        expanded = expanded,
        overlay = resolvedOverlay,
        readAnchor = {
            anchor?.read()
                ?: liveAnchor
                ?: anchorCoords.value?.takeIf { it.isAttached }?.parentLayoutCoordinates?.boundsInRoot()
        },
        minWidth = minWidth,
        maxWidth = maxWidth,
        alignment = alignment,
        anchorGap = anchorGap,
        dimScale = dimScale,
        style = style,
        dismissLabel = dismissLabel,
        onDismissRequest = onDismissRequest,
        onBack = onBack,
        onFinishedExit = {
            keepMounted = false
            liveAnchor = null
            onExitFinished?.invoke()
        },
        content = content,
    )
}

/**
 * Apple iOS 26 floating Liquid Glass popover menu replacing Material DropdownMenu.
 */
@Composable
internal fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 248.dp,
    overlay: SheetOverlayState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassPopover(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        overlay = overlay,
        minWidth = POPOVER_MIN_WIDTH,
        maxWidth = maxWidth,
    ) {
        Column(
            modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
    }
}

@Composable
private fun GlassPopoverHost(
    expanded: Boolean,
    overlay: SheetOverlayState,
    readAnchor: () -> Rect?,
    minWidth: Dp,
    maxWidth: Dp,
    alignment: PopoverAlignment,
    anchorGap: Dp,
    dimScale: Float,
    style: GlassPopoverStyle,
    dismissLabel: String?,
    onDismissRequest: () -> Unit,
    onBack: (() -> Unit)?,
    onFinishedExit: () -> Unit,
    content: @Composable () -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnFinishedExit by rememberUpdatedState(onFinishedExit)
    val currentReadAnchor by rememberUpdatedState(readAnchor)
    val currentContent by rememberUpdatedState(content)
    val currentMinWidth by rememberUpdatedState(minWidth)
    val currentMaxWidth by rememberUpdatedState(maxWidth)
    val currentAlignment by rememberUpdatedState(alignment)
    val currentAnchorGap by rememberUpdatedState(anchorGap)
    val currentDimScale by rememberUpdatedState(dimScale)
    val currentStyle by rememberUpdatedState(style)
    val currentDismissLabel by rememberUpdatedState(dismissLabel)
    val currentExpanded by rememberUpdatedState(expanded)

    val entryId = remember { Any() }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(expanded) {
        if (expanded) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.80f, stiffness = 380f),
            )
        } else {
            progress.animateTo(0f, tween(durationMillis = 130, easing = SheetEaseOut))
            currentOnFinishedExit()
        }
    }

    // Stay enabled while the overlay is mounted (including its 130 ms exit) so Back cannot leak
    // through to the parent RexModalWindow or Activity while pointers are blocked.
    BackHandler(enabled = true) {
        if (!currentExpanded) return@BackHandler
        val handler = currentOnBack
        if (handler != null) handler() else currentOnDismiss()
    }

    DisposableEffect(overlay, entryId) {
        overlay.put(entryId) {
            val centered = currentAlignment == PopoverAlignment.Center
            LiveGlassPopoverOverlay(
                anchor = { currentReadAnchor() },
                minWidth = currentMinWidth,
                maxWidth = currentMaxWidth,
                alignment = currentAlignment,
                anchorGap = currentAnchorGap,
                dimScale = currentDimScale,
                style = currentStyle,
                dismissLabel = currentDismissLabel,
                interactive = currentExpanded,
                scale = { lerp(if (centered) 0.88f else 0.55f, 1f, progress.value) },
                alpha = { (progress.value * 1.35f).coerceIn(0f, 1f) },
                scrimAlpha = { progress.value.coerceIn(0f, 1f) },
                shiftYDp = { lerp(if (centered) -6f else -10f, 0f, progress.value) },
                onDismiss = { currentOnDismiss() },
                content = { currentContent() },
            )
        }
        onDispose {
            overlay.remove(entryId)
            if (currentExpanded) currentOnDismiss()
        }
    }
}

internal data class PopoverPlacement(val x: Int, val y: Int, val opensUp: Boolean, val alignLeft: Boolean) {
    companion object {
        fun compute(
            anchorLeft: Float?,
            anchorTop: Float?,
            anchorRight: Float?,
            anchorBottom: Float?,
            menuWidth: Int,
            menuHeight: Int,
            rootWidth: Int,
            rootHeight: Int,
            safeLeft: Int,
            safeTop: Int,
            safeRightInset: Int,
            safeBottomInset: Int,
            alignment: PopoverAlignment = PopoverAlignment.Start,
            isRtl: Boolean = false,
        ): PopoverPlacement {
            val alignLeft = when (alignment) {
                PopoverAlignment.Start -> !isRtl
                PopoverAlignment.End -> isRtl
                PopoverAlignment.Center -> false
            }
            val maxRightX = maxOf(safeLeft, rootWidth - safeRightInset - menuWidth)
            val maxBottom = (rootHeight - safeBottomInset).coerceAtLeast(safeTop)
            val maxY = maxOf(safeTop, maxBottom - menuHeight)
            if (anchorLeft == null || anchorTop == null || anchorRight == null || anchorBottom == null) {
                return PopoverPlacement(x = safeLeft, y = safeTop, opensUp = false, alignLeft = alignLeft)
            }
            val rawX = when {
                alignment == PopoverAlignment.Center -> ((anchorLeft + anchorRight - menuWidth) * 0.5f).roundToInt()
                alignLeft -> anchorLeft.roundToInt()
                else -> (anchorRight - menuWidth).roundToInt()
            }
            val x = rawX.coerceIn(safeLeft, maxRightX)
            val anchorTopPx = anchorTop.roundToInt()
            val anchorBottomPx = anchorBottom.roundToInt()
            val fitsBelow = anchorBottomPx + menuHeight <= maxBottom
            val opensUp = if (fitsBelow) {
                false
            } else {
                val spaceBelow = maxBottom - anchorBottomPx
                val spaceAbove = anchorTopPx - safeTop
                spaceAbove >= spaceBelow
            }
            val rawY = if (opensUp) anchorTopPx - menuHeight else anchorBottomPx
            val y = rawY.coerceIn(safeTop, maxY)
            return PopoverPlacement(x = x, y = y, opensUp = opensUp, alignLeft = alignLeft)
        }
    }
}

private val POPOVER_MIN_WIDTH = 148.dp
private val POPOVER_SIDE_BUDGET_MIN = 220.dp

@Composable
private fun LiveGlassPopoverOverlay(
    anchor: () -> Rect?,
    minWidth: Dp,
    maxWidth: Dp,
    alignment: PopoverAlignment,
    anchorGap: Dp,
    dimScale: Float,
    style: GlassPopoverStyle,
    dismissLabel: String?,
    interactive: Boolean,
    scale: () -> Float,
    alpha: () -> Float,
    scrimAlpha: () -> Float,
    shiftYDp: () -> Float,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val dark = Colors.isDark
    val scrimColor = Colors.scrim
    val dismissInteraction = remember { MutableInteractionSource() }
    val systemBars = WindowInsets.systemBars
    val displayCutout = WindowInsets.displayCutout
    val ime = WindowInsets.ime
    val resolvedSurface = style.surfaceColor ?: Colors.glassPopover
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val origin = coords.positionInRoot()
                if (overlayOrigin != origin) overlayOrigin = origin
            }
            .then(
                if (dimScale > 0f) {
                    Modifier.drawBehind {
                        drawRect(scrimColor.copy(alpha = scrimColor.alpha * dimScale * scrimAlpha()))
                    }
                } else {
                    Modifier
                },
            )
            .blockPointersWhen(!interactive)
            .then(
                if (interactive) {
                    Modifier.clickable(
                        interactionSource = dismissInteraction,
                        indication = null,
                        onClickLabel = dismissLabel,
                        onClick = onDismiss,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Layout(
            content = {
                Box(
                    Modifier
                        .widthIn(min = minWidth, max = maxWidth)
                        .liquidGlass(
                            shape = style.shape,
                            elevation = if (dark) 22.dp else 18.dp,
                            blurRadius = style.blurRadius,
                            refractionHeight = style.refractionHeight,
                            refractionAmount = style.refractionAmount,
                            surfaceColor = resolvedSurface,
                        )
                        .consumeTaps(),
                ) {
                    content()
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, boxConstraints ->
            val marginPx = 12.dp.roundToPx()
            val gapPx = anchorGap.roundToPx()
            val safeLeftPx = maxOf(
                systemBars.getLeft(this, layoutDirection),
                displayCutout.getLeft(this, layoutDirection),
            ) + marginPx
            val safeRightInsetPx = maxOf(
                systemBars.getRight(this, layoutDirection),
                displayCutout.getRight(this, layoutDirection),
            ) + marginPx
            val safeTopPx = maxOf(
                systemBars.getTop(this),
                displayCutout.getTop(this),
            ) + marginPx
            val safeBottomInsetPx = maxOf(
                systemBars.getBottom(this),
                ime.getBottom(this),
            ) + marginPx
            val rootW = boxConstraints.maxWidth
            val rootH = boxConstraints.maxHeight
            val availWidth = (rootW - safeLeftPx - safeRightInsetPx).coerceAtLeast(0)
            val maxBottomPx = (rootH - safeBottomInsetPx).coerceAtLeast(safeTopPx)
            val maxMenuHeight = (maxBottomPx - safeTopPx).coerceAtLeast(0)
            val anchorRect = anchor()?.translate(-overlayOrigin.x, -overlayOrigin.y)
            val measuredMaxH = if (anchorRect != null) {
                val spaceAbove = (anchorRect.top - gapPx - safeTopPx).toInt().coerceAtLeast(0)
                val spaceBelow = (maxBottomPx - anchorRect.bottom - gapPx).toInt().coerceAtLeast(0)
                val bestSide = maxOf(spaceAbove, spaceBelow)
                if (bestSide >= POPOVER_SIDE_BUDGET_MIN.roundToPx()) {
                    bestSide.coerceAtMost(maxMenuHeight)
                } else {
                    maxMenuHeight
                }
            } else {
                maxMenuHeight
            }
            val loose = boxConstraints.copy(
                minWidth = 0,
                minHeight = 0,
                maxWidth = availWidth,
                maxHeight = measuredMaxH,
            )
            val placeable = measurables.first().measure(loose)
            val placement = PopoverPlacement.compute(
                anchorLeft = anchorRect?.left,
                anchorTop = anchorRect?.let { it.top - gapPx },
                anchorRight = anchorRect?.right,
                anchorBottom = anchorRect?.let { it.bottom + gapPx },
                menuWidth = placeable.width,
                menuHeight = placeable.height,
                rootWidth = rootW,
                rootHeight = rootH,
                safeLeft = safeLeftPx,
                safeTop = safeTopPx,
                safeRightInset = safeRightInsetPx,
                safeBottomInset = safeBottomInsetPx,
                alignment = alignment,
                isRtl = isRtl,
            )
            val origin = TransformOrigin(
                pivotFractionX = when {
                    alignment == PopoverAlignment.Center -> 0.5f
                    placement.alignLeft -> 0.12f
                    else -> 0.88f
                },
                pivotFractionY = if (placement.opensUp) 0.94f else 0.06f,
            )
            layout(rootW, rootH) {
                placeable.placeWithLayer(placement.x, placement.y) {
                    val s = scale()
                    scaleX = s
                    scaleY = s
                    val dy = shiftYDp().dp.toPx()
                    translationY = if (placement.opensUp) -dy else dy
                    this.alpha = alpha()
                    transformOrigin = origin
                }
            }
        }
    }
}

/** Native iOS 26 segmented capsule control shared across form sheets (TailscaleDialog). */
@Composable
internal fun <T> GlassSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = Colors.isDark
    Row(
        modifier
            .clip(CircleShape)
            .background(Colors.key)
            .padding(horizontal = 2.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((value, title) in options) {
            val active = selected == value
            val interaction = remember(value) { MutableInteractionSource() }
            val pillColor = animateColorAsState(
                targetValue = if (active) {
                    if (dark) Color(0x28FFFFFF) else Colors.surface
                } else {
                    Color.Transparent
                },
                animationSpec = tween(150),
                label = "glassSegmentBg",
            )
            val textColor = animateColorAsState(
                targetValue = if (active) Colors.ink else Colors.muted,
                animationSpec = tween(150),
                label = "glassSegmentText",
            )
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = active,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = { onSelect(value) },
                    )
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .glassPressScale(interaction, pressedScale = 0.96f)
                        .heightIn(min = 40.dp)
                        .then(
                            if (active && !dark) {
                                Modifier.shadow(
                                    elevation = 4.dp,
                                    shape = CircleShape,
                                    clip = false,
                                    ambientColor = Colors.shadow,
                                    spotColor = Colors.shadow,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .clip(CircleShape)
                        .drawBehind { drawRect(pillColor.value) }
                        .indication(interaction, LocalIndication.current)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        color = { textColor.value },
                        fontSize = TextStyles.subhead,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Standalone tactile capsule text action with damped spring press scale. */
@Composable
internal fun GlassTextButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .glassPressScale(interaction, pressedScale = 0.95f)
            .heightIn(min = 48.dp)
            .clip(CapsuleShape)
            .clickable(
                interactionSource = interaction,
                indication = GlassPressIndication,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private val PopoverItemShape = RoundedCornerShape(Radius.card)

@Composable
internal fun GlassPopoverRow(
    interaction: MutableInteractionSource,
    modifier: Modifier = Modifier,
    minHeight: Dp = 48.dp,
    pressedScale: Float = 0.96f,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = pressedScale)
            .heightIn(min = minHeight)
            .clip(PopoverItemShape)
            .then(modifier),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Tactile action row inside [GlassDropdownMenu]. */
@Composable
internal fun GlassPopoverAction(
    label: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    color: Color = Colors.ink,
) {
    val interaction = remember { MutableInteractionSource() }
    GlassPopoverRow(
        interaction = interaction,
        modifier = Modifier
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
    ) {
        Glyph(icon, color, size = 19.dp)
        Spacer(Modifier.size(12.dp))
        Text(
            label,
            color = color,
            fontSize = TextStyles.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Radio-selectable option row inside [GlassDropdownMenu]. */
@Composable
internal fun GlassPopoverOption(label: String, @DrawableRes icon: Int, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tint = if (selected) Colors.accent else Colors.ink
    GlassPopoverRow(
        interaction = interaction,
        modifier = Modifier
            .background(if (selected) Colors.keyOn else Color.Transparent)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Glyph(icon, tint, size = 20.dp)
        Spacer(Modifier.size(10.dp))
        Text(
            label,
            color = tint,
            fontSize = TextStyles.subhead,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.size(6.dp))
            Glyph(R.drawable.ic_check, Colors.accent, size = 18.dp)
        }
    }
}
