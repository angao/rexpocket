package me.leaver.rexpocket.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R

/** Moves the element at [fromIndex] to [toIndex], returning a new list when indices are valid and distinct. */
internal fun <T> List<T>.reorderItem(fromIndex: Int, toIndex: Int): List<T> {
    if (fromIndex == toIndex || fromIndex !in indices || toIndex !in indices) return this
    val copy = toMutableList()
    copy.add(toIndex, copy.removeAt(fromIndex))
    return copy
}

internal data class DragSwapStep(val targetIndex: Int, val adjustedOffsetY: Float)

/**
 * Resolves how far a dragged row at [currentIndex] with accumulated [offsetY] should swap across
 * adjacent rows whose pixel heights are given by [rowHeights]. Loops so fast drags across multiple
 * rows stay 1:1 under the pointer without lag.
 */
internal fun resolveDragSwap(currentIndex: Int, offsetY: Float, rowHeights: List<Int>): DragSwapStep {
    if (rowHeights.isEmpty() || currentIndex !in rowHeights.indices) {
        return DragSwapStep(currentIndex, offsetY)
    }
    var index = currentIndex
    var remaining = offsetY
    while (remaining > 0f && index < rowHeights.lastIndex) {
        val neighborHeight = rowHeights[index + 1].coerceAtLeast(1).toFloat()
        if (remaining <= neighborHeight * 0.5f) break
        remaining -= neighborHeight
        index++
    }
    while (remaining < 0f && index > 0) {
        val neighborHeight = rowHeights[index - 1].coerceAtLeast(1).toFloat()
        if (-remaining <= neighborHeight * 0.5f) break
        remaining += neighborHeight
        index--
    }
    if (index == 0 && remaining < 0f) remaining = 0f
    if (index == rowHeights.lastIndex && remaining > 0f) remaining = 0f
    return DragSwapStep(index, remaining)
}

/**
 * Grouped frosted sheet card whose rows can be vertically reordered via a leading drag handle,
 * with live haptic swap ticks, subtle lift feedback, spring drop settle, and TalkBack Move up/down
 * custom actions.
 */
@Composable
internal fun <T> SheetScope.ReorderableSheetGroup(
    items: List<T>,
    itemKey: (T) -> Any,
    dragHandleDescription: @Composable (T) -> String,
    moveUpLabel: @Composable (T) -> String,
    moveDownLabel: @Composable (T) -> String,
    onReorder: (List<T>) -> Unit,
    label: String? = null,
    onPreviewOrder: ((List<T>?) -> Unit)? = null,
    rowContent: @Composable RowScope.(item: T, canDrag: Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentItems by rememberUpdatedState(items)
    val currentOnReorder by rememberUpdatedState(onReorder)
    val currentOnPreviewOrder by rememberUpdatedState(onPreviewOrder)

    var draftOrder by remember { mutableStateOf<List<T>?>(null) }
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var elevatedKey by remember { mutableStateOf<Any?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val settleJob = remember { MutableRef<Job?>(null) }
    val rowHeights = remember { HashMap<Any, Int>() }

    val visibleItems = draftOrder ?: items
    val canDrag = visibleItems.size > 1

    Group(label = label, icons = false) {
        visibleItems.forEachIndexed { index, item ->
            val id = itemKey(item)
            key(id) {
                val isDragging = draggingKey == id
                val isElevated = elevatedKey == id
                val liftScale by animateFloatAsState(
                    targetValue = if (isDragging) 1.015f else 1f,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                    label = "dragRowScale",
                )
                val dragSurface = if (isDragging) Colors.keyOn else Color.Transparent
                val upLabel = moveUpLabel(item)
                val downLabel = moveDownLabel(item)
                val a11yActions = remember(index, visibleItems.size, upLabel, downLabel) {
                    buildList {
                        if (index > 0) {
                            add(
                                CustomAccessibilityAction(upLabel) {
                                    val list = currentItems
                                    val idx = list.indexOfFirst { itemKey(it) == id }
                                    if (idx > 0) {
                                        currentOnReorder(list.reorderItem(idx, idx - 1))
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                        if (index < visibleItems.lastIndex) {
                            add(
                                CustomAccessibilityAction(downLabel) {
                                    val list = currentItems
                                    val idx = list.indexOfFirst { itemKey(it) == id }
                                    if (idx in 0 until list.lastIndex) {
                                        currentOnReorder(list.reorderItem(idx, idx + 1))
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                    }
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .zIndex(if (isElevated) 1f else 0f)
                        .onSizeChanged { rowHeights[id] = it.height }
                        .graphicsLayer {
                            translationY = if (isElevated) dragOffsetY else 0f
                            scaleX = liftScale
                            scaleY = liftScale
                        }
                        .background(dragSurface)
                        .then(
                            if (a11yActions.isNotEmpty()) {
                                Modifier.semantics { customActions = a11yActions }
                            } else {
                                Modifier
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canDrag) {
                        val handleSpoken = dragHandleDescription(item)
                        Box(
                            Modifier
                                .size(48.dp)
                                .semantics { contentDescription = handleSpoken }
                                .pointerInput(id) {
                                    fun finishDrag() {
                                        if (draggingKey != id) return
                                        val finalOrder = draftOrder
                                        draggingKey = null
                                        draftOrder = null
                                        currentOnPreviewOrder?.invoke(null)
                                        if (finalOrder != null && finalOrder != currentItems) {
                                            currentOnReorder(finalOrder)
                                        }
                                        val startOffset = dragOffsetY
                                        settleJob.value?.cancel()
                                        if (startOffset == 0f) {
                                            settleJob.value = null
                                            if (elevatedKey == id) elevatedKey = null
                                        } else {
                                            settleJob.value = scope.launch {
                                                animate(
                                                    initialValue = startOffset,
                                                    targetValue = 0f,
                                                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 480f),
                                                ) { value, _ -> dragOffsetY = value }
                                                if (elevatedKey == id) elevatedKey = null
                                            }
                                        }
                                    }
                                    try {
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                settleJob.value?.cancel()
                                                settleJob.value = null
                                                draggingKey = id
                                                elevatedKey = id
                                                draftOrder = currentItems
                                                dragOffsetY = 0f
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            },
                                            onDragEnd = ::finishDrag,
                                            onDragCancel = ::finishDrag,
                                            onVerticalDrag = { change, dragAmount ->
                                                if (draggingKey != id) return@detectVerticalDragGestures
                                                change.consume()
                                                val list = draftOrder ?: return@detectVerticalDragGestures
                                                val currentIndex = list.indexOfFirst { itemKey(it) == id }
                                                if (currentIndex < 0) return@detectVerticalDragGestures
                                                val heights = list.map { rowHeights[itemKey(it)] ?: 1 }
                                                val step = resolveDragSwap(
                                                    currentIndex = currentIndex,
                                                    offsetY = dragOffsetY + dragAmount,
                                                    rowHeights = heights,
                                                )
                                                dragOffsetY = step.adjustedOffsetY
                                                if (step.targetIndex != currentIndex) {
                                                    val next = list.reorderItem(currentIndex, step.targetIndex)
                                                    draftOrder = next
                                                    currentOnPreviewOrder?.invoke(next)
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            },
                                        )
                                    } finally {
                                        if (draggingKey == id) finishDrag()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph(
                                R.drawable.ic_drag_handle,
                                if (isDragging) Colors.accent else Colors.muted,
                                size = 20.dp,
                            )
                        }
                    }
                    rowContent(item, canDrag)
                }
            }
        }
    }
}
