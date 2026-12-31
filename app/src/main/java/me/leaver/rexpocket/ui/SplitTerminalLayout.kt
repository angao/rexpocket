package me.leaver.rexpocket.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.LayoutNode
import me.leaver.rexpocket.core.MAX_SPLIT_RATIO
import me.leaver.rexpocket.core.MIN_SPLIT_RATIO
import me.leaver.rexpocket.core.SplitDirection
import kotlin.math.roundToInt
import android.view.PointerIcon as AndroidPointerIcon

private val SPLIT_DIVIDER_THICKNESS = 1.dp
private val SPLIT_HANDLE_TOUCH_SIZE = 28.dp
private val SPLIT_MIN_PANE_SIZE = 72.dp
private val FOCUS_BORDER_WIDTH = 1.5.dp

/**
 * Pure split ratio math for dragging a divider by [deltaPx] within [availablePx] of usable space.
 * Enforces both Rex's `[MIN_SPLIT_RATIO, MAX_SPLIT_RATIO]` bounds and a minimum pixel size per side
 * so panes remain readable on compact phone screens.
 */
internal fun computeSplitRatio(currentRatio: Float, deltaPx: Float, availablePx: Float, minPanePx: Float = 0f): Float {
    val clampedCurrent = currentRatio.coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)
    if (!availablePx.isFinite() || availablePx <= 0f || !deltaPx.isFinite()) return clampedCurrent
    val minFraction = if (minPanePx > 0f) {
        (minPanePx / availablePx).coerceIn(MIN_SPLIT_RATIO, 0.45f)
    } else {
        MIN_SPLIT_RATIO
    }
    val maxFraction = (1f - minFraction).coerceIn(0.55f, MAX_SPLIT_RATIO)
    return (clampedCurrent + deltaPx / availablePx).coerceIn(minFraction, maxFraction)
}

/**
 * Renders a tab's recursive [LayoutNode] split tree with live-resizable dividers between sibling
 * blocks. Each leaf stays keyed by its `blockId` so resizing or focusing never recreates native
 * [me.leaver.rexpocket.terminal.TerminalView] instances.
 */
@Composable
internal fun SplitTerminalLayout(
    layout: LayoutNode,
    focusedBlockId: String?,
    liveRatios: Map<String, Float>,
    canResize: Boolean,
    onRatioPreview: (splitId: String, ratio: Float) -> Unit,
    onRatioCancel: (splitId: String) -> Unit,
    onResizeSplit: (
        splitId: String,
        direction: SplitDirection,
        beforeBlockId: String,
        afterBlockId: String,
        ratio: Float,
    ) -> Unit,
    paneContent: @Composable (blockId: String, focused: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onFocusedPaneTopChanged: (Float) -> Unit = {},
) {
    val rootCoords = remember { MutableRef<LayoutCoordinates?>(null) }
    val currentOnFocusedTop by rememberUpdatedState(onFocusedPaneTopChanged)
    SplitNode(
        node = layout,
        focusedBlockId = focusedBlockId,
        liveRatios = liveRatios,
        canResize = canResize,
        multiPane = layout is LayoutNode.Split,
        rootCoords = rootCoords,
        onFocusedTopPx = { currentOnFocusedTop(it) },
        onRatioPreview = onRatioPreview,
        onRatioCancel = onRatioCancel,
        onResizeSplit = onResizeSplit,
        paneContent = paneContent,
        modifier = modifier.fillMaxSize().onGloballyPositioned { rootCoords.value = it },
    )
}

@Composable
private fun SplitNode(
    node: LayoutNode,
    focusedBlockId: String?,
    liveRatios: Map<String, Float>,
    canResize: Boolean,
    multiPane: Boolean,
    rootCoords: MutableRef<LayoutCoordinates?>,
    onFocusedTopPx: (Float) -> Unit,
    onRatioPreview: (splitId: String, ratio: Float) -> Unit,
    onRatioCancel: (splitId: String) -> Unit,
    onResizeSplit: (
        splitId: String,
        direction: SplitDirection,
        beforeBlockId: String,
        afterBlockId: String,
        ratio: Float,
    ) -> Unit,
    paneContent: @Composable (blockId: String, focused: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (node) {
        is LayoutNode.Leaf -> {
            key(node.blockId) {
                val isFocused = node.blockId == focusedBlockId
                val currentIsFocused by rememberUpdatedState(isFocused)
                val currentOnFocusedTop by rememberUpdatedState(onFocusedTopPx)
                val leafCoords = remember { MutableRef<LayoutCoordinates?>(null) }
                val accent = Colors.accent
                fun reportIfFocused() {
                    if (!currentIsFocused) return
                    val root = rootCoords.value ?: return
                    val leaf = leafCoords.value ?: return
                    if (!root.isAttached || !leaf.isAttached) return
                    val top = runCatching { root.localPositionOf(leaf, Offset.Zero).y }.getOrDefault(0f)
                    currentOnFocusedTop(top.coerceAtLeast(0f))
                }
                SideEffect { reportIfFocused() }
                val focusModifier = if (multiPane && isFocused) {
                    Modifier.drawWithContent {
                        drawContent()
                        val strokePx = FOCUS_BORDER_WIDTH.toPx()
                        val half = strokePx / 2f
                        drawRect(
                            color = accent.copy(alpha = 0.72f),
                            topLeft = Offset(half, half),
                            size = Size(
                                (size.width - strokePx).coerceAtLeast(0f),
                                (size.height - strokePx).coerceAtLeast(0f),
                            ),
                            style = Stroke(width = strokePx),
                        )
                    }
                } else {
                    Modifier
                }
                Box(
                    modifier
                        .onGloballyPositioned { coords ->
                            leafCoords.value = coords
                            reportIfFocused()
                        }
                        .then(focusModifier),
                ) {
                    paneContent(node.blockId, isFocused)
                }
            }
        }

        is LayoutNode.Split -> {
            val splitId = node.id
            val effectiveRatio = (liveRatios[splitId] ?: node.ratio).coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)
            var dragging by remember(splitId) { mutableStateOf(false) }
            var availableSpanPx by remember(splitId) { mutableIntStateOf(0) }
            val currentRatio by rememberUpdatedState(effectiveRatio)
            val currentAvailableSpanPx by rememberUpdatedState(availableSpanPx)
            val currentNode by rememberUpdatedState(node)
            val currentOnPreview by rememberUpdatedState(onRatioPreview)
            val currentOnCancel by rememberUpdatedState(onRatioCancel)
            val currentOnResize by rememberUpdatedState(onResizeSplit)
            val density = LocalDensity.current
            val haptics = LocalHapticFeedback.current
            val dividerThicknessPx = with(density) { SPLIT_DIVIDER_THICKNESS.roundToPx().coerceAtLeast(1) }
            val handleTouchPx = with(density) { SPLIT_HANDLE_TOUCH_SIZE.roundToPx() }
            val minPanePx = with(density) { SPLIT_MIN_PANE_SIZE.toPx() }
            val dividerColor by animateColorAsState(
                targetValue = if (dragging) Colors.accent else Colors.line,
                animationSpec = tween(120),
                label = "splitDividerColor",
            )

            Layout(
                content = {
                    SplitNode(
                        node = node.before,
                        focusedBlockId = focusedBlockId,
                        liveRatios = liveRatios,
                        canResize = canResize,
                        multiPane = true,
                        rootCoords = rootCoords,
                        onFocusedTopPx = onFocusedTopPx,
                        onRatioPreview = onRatioPreview,
                        onRatioCancel = onRatioCancel,
                        onResizeSplit = onResizeSplit,
                        paneContent = paneContent,
                    )
                    SplitNode(
                        node = node.after,
                        focusedBlockId = focusedBlockId,
                        liveRatios = liveRatios,
                        canResize = canResize,
                        multiPane = true,
                        rootCoords = rootCoords,
                        onFocusedTopPx = onFocusedTopPx,
                        onRatioPreview = onRatioPreview,
                        onRatioCancel = onRatioCancel,
                        onResizeSplit = onResizeSplit,
                        paneContent = paneContent,
                    )
                    Box(Modifier.background(dividerColor))
                    SplitResizeHandle(
                        direction = node.direction,
                        dragging = dragging,
                        enabled = canResize,
                        onDragStart = {
                            dragging = true
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnPreview(splitId, currentRatio)
                        },
                        onDragDeltaPx = { deltaPx ->
                            val next = computeSplitRatio(
                                currentRatio = currentRatio,
                                deltaPx = deltaPx,
                                availablePx = currentAvailableSpanPx.toFloat(),
                                minPanePx = minPanePx,
                            )
                            currentOnPreview(splitId, next)
                        },
                        onDragEnd = {
                            val finalRatio = currentRatio
                            dragging = false
                            val split = currentNode
                            currentOnResize(
                                splitId,
                                split.direction,
                                split.beforeBlockId,
                                split.afterBlockId,
                                finalRatio,
                            )
                        },
                        onDragCancel = {
                            dragging = false
                            currentOnCancel(splitId)
                        },
                        onReset = {
                            dragging = false
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            val split = currentNode
                            currentOnResize(
                                splitId,
                                split.direction,
                                split.beforeBlockId,
                                split.afterBlockId,
                                0.5f,
                            )
                        },
                    )
                },
                modifier = modifier,
            ) { measurables, constraints ->
                val totalW = constraints.maxWidth
                val totalH = constraints.maxHeight
                if (node.direction == SplitDirection.Horizontal) {
                    val divW = dividerThicknessPx.coerceAtMost(totalW)
                    val availW = (totalW - divW).coerceAtLeast(0)
                    if (availableSpanPx != availW) availableSpanPx = availW
                    val beforeW = (availW * effectiveRatio).roundToInt().coerceIn(0, availW)
                    val afterW = availW - beforeW
                    val beforePlaceable = measurables[0].measure(Constraints.fixed(beforeW, totalH))
                    val afterPlaceable = measurables[1].measure(Constraints.fixed(afterW, totalH))
                    val dividerPlaceable = measurables[2].measure(Constraints.fixed(divW, totalH))
                    val handleW = handleTouchPx.coerceAtMost(totalW)
                    val handlePlaceable = measurables[3].measure(Constraints.fixed(handleW, totalH))
                    val handleX = (beforeW + divW / 2 - handleW / 2).coerceIn(0, (totalW - handleW).coerceAtLeast(0))
                    layout(totalW, totalH) {
                        beforePlaceable.placeRelative(0, 0)
                        afterPlaceable.placeRelative(beforeW + divW, 0)
                        dividerPlaceable.placeRelative(beforeW, 0, zIndex = 1f)
                        handlePlaceable.placeRelative(handleX, 0, zIndex = 2f)
                    }
                } else {
                    val divH = dividerThicknessPx.coerceAtMost(totalH)
                    val availH = (totalH - divH).coerceAtLeast(0)
                    if (availableSpanPx != availH) availableSpanPx = availH
                    val beforeH = (availH * effectiveRatio).roundToInt().coerceIn(0, availH)
                    val afterH = availH - beforeH
                    val beforePlaceable = measurables[0].measure(Constraints.fixed(totalW, beforeH))
                    val afterPlaceable = measurables[1].measure(Constraints.fixed(totalW, afterH))
                    val dividerPlaceable = measurables[2].measure(Constraints.fixed(totalW, divH))
                    val handleH = handleTouchPx.coerceAtMost(totalH)
                    val handlePlaceable = measurables[3].measure(Constraints.fixed(totalW, handleH))
                    val handleY = (beforeH + divH / 2 - handleH / 2).coerceIn(0, (totalH - handleH).coerceAtLeast(0))
                    layout(totalW, totalH) {
                        beforePlaceable.placeRelative(0, 0)
                        afterPlaceable.placeRelative(0, beforeH + divH)
                        dividerPlaceable.placeRelative(0, beforeH, zIndex = 1f)
                        handlePlaceable.placeRelative(0, handleY, zIndex = 2f)
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitResizeHandle(
    direction: SplitDirection,
    dragging: Boolean,
    enabled: Boolean,
    onDragStart: () -> Unit,
    onDragDeltaPx: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    val description = stringResource(R.string.split_divider_description)
    val onDragStartState = rememberUpdatedState(onDragStart)
    val onDragDeltaState = rememberUpdatedState(onDragDeltaPx)
    val onDragEndState = rememberUpdatedState(onDragEnd)
    val onDragCancelState = rememberUpdatedState(onDragCancel)
    val onResetState = rememberUpdatedState(onReset)
    val isHorizontal = direction == SplitDirection.Horizontal
    val resizeIcon = remember(context, isHorizontal) {
        val type = if (isHorizontal) {
            AndroidPointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW
        } else {
            AndroidPointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
        }
        PointerIcon(AndroidPointerIcon.getSystemIcon(context, type))
    }
    val pillThickness by animateDpAsState(if (dragging) 5.dp else 3.dp, tween(120), label = "splitPillThickness")
    val pillLength by animateDpAsState(if (dragging) 44.dp else 28.dp, tween(120), label = "splitPillLength")
    val pillColor by animateColorAsState(
        targetValue = if (dragging) {
            Colors.accent
        } else if (Colors.isDark) {
            Color(0x47FFFFFF)
        } else {
            Colors.muted.copy(alpha = 0.38f)
        },
        animationSpec = tween(120),
        label = "splitPillColor",
    )

    val gestureModifier = if (enabled) {
        Modifier
            .pointerHoverIcon(resizeIcon)
            .pointerInput(isHorizontal, layoutDirection) {
                var active = false
                try {
                    if (isHorizontal) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                active = true
                                onDragStartState.value()
                            },
                            onDragEnd = {
                                active = false
                                onDragEndState.value()
                            },
                            onDragCancel = {
                                active = false
                                onDragCancelState.value()
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val signedPx =
                                    if (layoutDirection == LayoutDirection.Rtl) -dragAmount else dragAmount
                                onDragDeltaState.value(signedPx)
                            },
                        )
                    } else {
                        detectVerticalDragGestures(
                            onDragStart = {
                                active = true
                                onDragStartState.value()
                            },
                            onDragEnd = {
                                active = false
                                onDragEndState.value()
                            },
                            onDragCancel = {
                                active = false
                                onDragCancelState.value()
                            },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                onDragDeltaState.value(dragAmount)
                            },
                        )
                    }
                } finally {
                    if (active) {
                        active = false
                        onDragCancelState.value()
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onResetState.value() })
            }
    } else {
        Modifier
    }

    Box(
        modifier
            .semantics { contentDescription = description }
            .then(gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        val maxW = if (isHorizontal) 5.dp else 44.dp
        val maxH = if (isHorizontal) 44.dp else 5.dp
        Box(
            Modifier
                .size(width = maxW, height = maxH)
                .graphicsLayer {
                    scaleX = (if (isHorizontal) pillThickness else pillLength) / maxW
                    scaleY = (if (isHorizontal) pillLength else pillThickness) / maxH
                }
                .clip(CircleShape)
                .drawBehind { drawRect(pillColor) },
        )
    }
}
