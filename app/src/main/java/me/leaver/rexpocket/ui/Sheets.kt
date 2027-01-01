package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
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
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.terminal.TerminalLink
import kotlin.math.roundToInt

// Bottom sheets: the session switcher and the grouped action menus.

/**
 * Every session on this Rex, nothing more. Picking one opens it on the pane the phone showed
 * there last time; the tab bar and pane strip take over from there.
 */
@Composable
internal fun SessionSheet(state: PocketState, onDismiss: () -> Unit, onOpen: (String) -> Unit, onCreate: () -> Unit) {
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
                color = Colors.accent,
                icon = R.drawable.ic_add,
                onClick = onCreate,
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
                            color = Colors.accent,
                            icon = R.drawable.ic_bolt,
                            onClick = onOpenInLeaf,
                        )
                    }
                    SheetItem(stringResource(R.string.link_copy), icon = R.drawable.ic_copy, onClick = onCopy)
                }

                is TerminalLink.Web -> {
                    SheetItem(
                        stringResource(R.string.link_open),
                        color = Colors.accent,
                        icon = R.drawable.ic_open_in_new,
                        onClick = onOpen,
                    )
                    if (onOpenInLeaf != null) {
                        SheetItem(
                            stringResource(R.string.link_open_in_leaf),
                            icon = R.drawable.ic_bolt,
                            onClick = onOpenInLeaf,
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
 * - Raw [Dialog] with system cross-window blur behind the dimmed scrim (no Material
 *   ModalBottomSheet offset/border artifacts).
 * - Detached rounded glass card with dual-specular Fresnel rim, spring entrance, tap-outside and
 *   swipe-down-on-handle dismissal.
 */
internal val LocalSheetDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Coordinates dirty-form dismissal protection across scrim taps, pull-down gestures, and back
 * presses inside [RexModalSheet]. Active form editors register via [rememberUnsavedDraftGuard].
 */
@Stable
internal class SheetDismissGuard {
    private var interceptor: ((onConfirmed: () -> Unit) -> Boolean)? = null

    fun register(handler: (onConfirmed: () -> Unit) -> Boolean) {
        interceptor = handler
    }

    fun unregister(handler: (onConfirmed: () -> Unit) -> Boolean) {
        if (interceptor === handler) interceptor = null
    }

    /**
     * Returns true if dismissal may proceed immediately; otherwise triggers the registered discard
     * confirmation wired to [onConfirmed] and returns false.
     */
    fun allowDismiss(onConfirmed: () -> Unit): Boolean = interceptor?.invoke(onConfirmed) ?: true
}

internal val LocalSheetDismissGuard = staticCompositionLocalOf<SheetDismissGuard?> { null }

/**
 * Registers an unsaved-draft guard with the enclosing [RexModalSheet] and returns a guarded
 * cancel handler for the form's `×` button. When [isDirty] is false, all dismiss paths proceed
 * immediately without prompting.
 */
@Composable
internal fun rememberUnsavedDraftGuard(isDirty: Boolean, onCancel: () -> Unit): () -> Unit {
    val guard = LocalSheetDismissGuard.current
    val currentDirty by rememberUpdatedState(isDirty)
    val currentCancel by rememberUpdatedState(onCancel)
    var pendingDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }

    DisposableEffect(guard) {
        val handler: (onConfirmed: () -> Unit) -> Boolean = { onConfirmed ->
            if (currentDirty) {
                pendingDiscard = onConfirmed
                false
            } else {
                true
            }
        }
        guard?.register(handler)
        onDispose { guard?.unregister(handler) }
    }

    val confirmAction = pendingDiscard
    if (confirmAction != null) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_discard_title),
            body = stringResource(R.string.confirm_discard_body),
            confirmLabel = stringResource(R.string.action_discard),
            dismissLabel = stringResource(R.string.action_keep_editing),
            destructive = true,
            onDismiss = { pendingDiscard = null },
            onConfirm = {
                pendingDiscard = null
                confirmAction()
            },
        )
    }

    return {
        if (currentDirty) {
            pendingDiscard = currentCancel
        } else {
            currentCancel()
        }
    }
}

/**
 * Soft alpha fade along the top/bottom edges of a scrollable sheet list while content extends
 * beyond the viewport, matching [KeyBar]'s horizontal edge fade without repainting frosted glass.
 */
internal fun Modifier.verticalScrollEdgeFade(
    canScrollBackward: () -> Boolean,
    canScrollForward: () -> Boolean,
    fadeHeight: Dp = 20.dp,
): Modifier = drawWithCache {
    val fadePx = fadeHeight.toPx()
    val topBrush = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color.Black),
        startY = 0f,
        endY = fadePx,
    )
    val bottomBrush = Brush.verticalGradient(
        colors = listOf(Color.Black, Color.Transparent),
        startY = (size.height - fadePx).coerceAtLeast(0f),
        endY = size.height,
    )
    val layerPaint = Paint()
    onDrawWithContent {
        val fadeTop = canScrollBackward()
        val fadeBottom = canScrollForward()
        if (!fadeTop && !fadeBottom) {
            drawContent()
            return@onDrawWithContent
        }
        drawIntoCanvas { canvas ->
            canvas.saveLayer(size.toRect(), layerPaint)
            try {
                drawContent()
                val h = fadePx.coerceAtMost(size.height)
                if (fadeTop) {
                    drawRect(
                        brush = topBrush,
                        size = size.copy(height = h),
                        blendMode = BlendMode.DstIn,
                    )
                }
                if (fadeBottom) {
                    drawRect(
                        brush = bottomBrush,
                        topLeft = Offset(0f, (size.height - h).coerceAtLeast(0f)),
                        size = size.copy(height = h),
                        blendMode = BlendMode.DstIn,
                    )
                }
            } finally {
                canvas.restore()
            }
        }
    }
}

internal const val SHEET_THREE_QUARTER_HEIGHT = 0.75f

@Composable
private fun sheetMaxHeight(maxHeightFraction: Float): Dp {
    if (maxHeightFraction < 1f) {
        val windowHeightPx = LocalWindowInfo.current.containerSize.height
        if (windowHeightPx > 0) {
            return with(LocalDensity.current) {
                (windowHeightPx * maxHeightFraction).roundToInt().coerceAtLeast(0).toDp()
            }
        }
    }
    return Dp.Unspecified
}

@Composable
internal fun RexModalSheet(
    onDismissRequest: () -> Unit,
    imeAware: Boolean = false,
    maxHeightFraction: Float = 1f,
    content: @Composable () -> Unit,
) {
    val sheetShape = RoundedCornerShape(Radius.sheet)
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 100.dp.toPx() }
    val flingThresholdPx = with(density) { 900.dp.toPx() }
    val enterOffsetPx = with(density) { 76.dp.toPx() }
    val dragOffset = remember { Animatable(enterOffsetPx) }
    val visibility = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val dismissGuard = remember { SheetDismissGuard() }
    var dismissing by remember { mutableStateOf(false) }
    val userDragging = remember { MutableRef(false) }

    fun snapBack() {
        userDragging.value = false
        if (dismissing) return
        scope.launch {
            dragOffset.animateTo(0f, spring(dampingRatio = 0.84f, stiffness = 360f))
        }
    }

    fun dismissAnimated() {
        userDragging.value = false
        if (dismissing) return
        dismissing = true
        val startY = dragOffset.value.coerceAtLeast(0f)
        // Always travel downward from the current drag position (never bounce back upward when
        // released past dismissThresholdPx).
        val targetY = if (startY > enterOffsetPx) startY + enterOffsetPx else enterOffsetPx
        scope.launch {
            kotlinx.coroutines.coroutineScope {
                launch { dragOffset.animateTo(targetY, tween(160, easing = SheetEaseOut)) }
                launch { visibility.animateTo(0f, tween(150, easing = SheetEaseOut)) }
            }
            currentOnDismiss()
        }
    }

    fun attemptDismiss() {
        userDragging.value = false
        if (dismissing) return
        if (dismissGuard.allowDismiss(::dismissAnimated)) {
            dismissAnimated()
        } else {
            snapBack()
            scope.launch {
                visibility.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 360f))
            }
        }
    }

    fun settleDrag(offset: Float, velocityY: Float) {
        if (offset >= dismissThresholdPx || (offset > 0f && velocityY >= flingThresholdPx)) {
            attemptDismiss()
        } else {
            snapBack()
        }
    }

    fun snapDragOffset(target: Float) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dragOffset.snapTo(target)
        }
    }

    val sheetNestedScroll = remember(dismissThresholdPx, flingThresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!userDragging.value || dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                val current = dragOffset.value
                if (current > 0f && available.y < 0f) {
                    val next = (current + available.y).coerceAtLeast(0f)
                    snapDragOffset(next)
                    if (next == 0f) userDragging.value = false
                    return Offset(0f, next - current)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (dismissing || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y > 0f) {
                    userDragging.value = true
                    val next = (dragOffset.value + available.y).coerceAtLeast(0f)
                    snapDragOffset(next)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!userDragging.value || dismissing) return Velocity.Zero
                val current = dragOffset.value
                if (current <= 0f) {
                    userDragging.value = false
                    return Velocity.Zero
                }
                settleDrag(current, available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (userDragging.value && dragOffset.value > 0f && !dismissing) snapBack()
                return Velocity.Zero
            }
        }
    }

    LaunchedEffect(Unit) {
        launch {
            dragOffset.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 340f),
            )
        }
        launch {
            visibility.animateTo(
                targetValue = 1f,
                animationSpec = tween(220, easing = SheetEaseOut),
            )
        }
    }

    HostedModalWindow(onDismissRequest = ::attemptDismiss, imeAware = imeAware) { blurSupported ->
        val dark = Colors.isDark
        val containerFill = if (blurSupported) Colors.glassSheet else Colors.glassSheetOpaque
        val rim = glassSheetRimBrush(dark)
        val overlayState = remember { SheetOverlayState() }
        val hasOverlay = overlayState.entries.isNotEmpty()
        val sheetBackdrop = if (hasOverlay) {
            rememberGlassBackdrop(baseColor = containerFill.compositeOver(Colors.bg))
        } else {
            null
        }
        androidx.activity.compose.PredictiveBackHandler(enabled = !dismissing && !hasOverlay) { progress ->
            if (dismissing) return@PredictiveBackHandler
            try {
                progress.collect { event ->
                    val p = event.progress.coerceIn(0f, 1f)
                    dragOffset.snapTo(p * dismissThresholdPx * 0.9f)
                    visibility.snapTo(1f - 0.25f * p)
                }
                attemptDismiss()
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (!dismissing) {
                    snapBack()
                    scope.launch {
                        visibility.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 360f))
                    }
                }
            }
        }

        val navInsets = WindowInsets.navigationBars
        val imeInsets = WindowInsets.ime
        val maxHeight = sheetMaxHeight(maxHeightFraction)
        val scrimColor = Colors.scrim
        Box(Modifier.fillMaxSize().blockPointersWhen(dismissing)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (sheetBackdrop != null) Modifier.layerBackdrop(sheetBackdrop) else Modifier)
                    .drawBehind {
                        val dragFade = 1f - (dragOffset.value / (dismissThresholdPx * 3f)).coerceIn(0f, 0.45f)
                        drawRect(scrimColor.copy(alpha = scrimColor.alpha * visibility.value * dragFade))
                    }
                    .clickable(
                        interactionSource = scrimInteraction,
                        indication = null,
                        onClickLabel = stringResource(R.string.action_close),
                        onClick = ::attemptDismiss,
                    ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    Modifier
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 10.dp, end = 10.dp, top = 24.dp)
                        .layout { measurable, constraints ->
                            val navPx = navInsets.getBottom(this)
                            val baseGapPx = maxOf(navPx, 18.dp.roundToPx()) + 10.dp.roundToPx()
                            val bottomGapPx = if (imeAware) {
                                val imePx = imeInsets.getBottom(this)
                                maxOf(imePx + 12.dp.roundToPx(), baseGapPx)
                            } else {
                                baseGapPx
                            }
                            val innerMaxH = if (constraints.hasBoundedHeight) {
                                (constraints.maxHeight - bottomGapPx).coerceAtLeast(0)
                            } else {
                                constraints.maxHeight
                            }
                            val placeable = measurable.measure(
                                constraints.copy(
                                    minHeight = constraints.minHeight.coerceAtMost(innerMaxH),
                                    maxHeight = innerMaxH,
                                ),
                            )
                            layout(placeable.width, placeable.height + bottomGapPx) {
                                placeable.placeRelative(0, 0)
                            }
                        }
                        .widthIn(max = COLUMN_MAX)
                        .heightIn(max = maxHeight)
                        .fillMaxWidth()
                        .graphicsLayer {
                            val v = visibility.value
                            val s = lerp(0.965f, 1f, v)
                            translationY = dragOffset.value.coerceAtLeast(0f)
                            scaleX = s
                            scaleY = s
                            alpha = v
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        }
                        .outerGlassShadow(shape = sheetShape, dark = dark)
                        .clip(sheetShape)
                        .background(containerFill)
                        .border(0.5.dp, rim, sheetShape)
                        .nestedScroll(sheetNestedScroll)
                        .pointerInput(dismissThresholdPx, flingThresholdPx) {
                            var dragY = 0f
                            var dragging = false
                            val velocityTracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                            try {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        if (dismissing) return@detectVerticalDragGestures
                                        dragging = true
                                        dragY = dragOffset.value.coerceAtLeast(0f)
                                        snapDragOffset(dragY)
                                        velocityTracker.resetTracking()
                                    },
                                    onDragEnd = {
                                        dragging = false
                                        if (dismissing) return@detectVerticalDragGestures
                                        settleDrag(dragY, velocityTracker.calculateVelocity().y)
                                    },
                                    onDragCancel = {
                                        dragging = false
                                        snapBack()
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        if (dismissing) return@detectVerticalDragGestures
                                        change.consume()
                                        dragY = (dragY + dragAmount).coerceAtLeast(0f)
                                        velocityTracker.addPosition(
                                            change.uptimeMillis,
                                            Offset(0f, dragY),
                                        )
                                        snapDragOffset(dragY)
                                    },
                                )
                            } finally {
                                if (dragging && !dismissing) snapBack()
                            }
                        }
                        .consumeTaps(),
                ) {
                    // Reset LocalModalWindowBlur so dialogs stacked inside a sheet still open their own window.
                    CompositionLocalProvider(
                        LocalSheetOverlay provides overlayState,
                        LocalSheetDismiss provides ::dismissAnimated,
                        LocalSheetDismissGuard provides dismissGuard,
                        LocalModalWindowBlur provides null,
                    ) {
                        content()
                    }
                    // Visual grab handle centered within the top headroom; dragging works across
                    // the entire header and scrolled-to-top content via nestedScroll + card gesture.
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp)
                            .size(width = 38.dp, height = 4.dp)
                            .background(if (dark) Color(0x38FFFFFF) else Color(0x2E0E1A16), CircleShape),
                    )
                }
            }
            SheetOverlayHost(overlayState, sheetBackdrop)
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
    maxHeightFraction: Float = 1f,
    scrollKey: Any? = Unit,
    content: @Composable SheetScope.() -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val rows = remember {
        SheetScope { action ->
            currentOnDismiss()
            action()
        }
    }
    // Apply maxHeightFraction inside smoothSheetHeight so per-page cap changes animate instead
    // of changing the viewport constraint that SmoothSheetHeightNode snaps on.
    RexModalSheet(onDismissRequest = onDismiss, imeAware = imeAware) {
        val scrollState = rememberScrollState()
        val swipeController = remember { SwipeDismissController() }
        val maxHeight = sheetMaxHeight(maxHeightFraction)
        LaunchedEffect(scrollKey) {
            if (scrollState.value != 0) scrollState.scrollTo(0)
        }
        CompositionLocalProvider(LocalSwipeDismissController provides swipeController) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .dismissSwipeOnTapOutside(swipeController)
                    .smoothSheetHeight()
                    .heightIn(max = maxHeight)
                    .verticalScrollEdgeFade(
                        canScrollBackward = { scrollState.canScrollBackward },
                        canScrollForward = { scrollState.canScrollForward },
                    )
                    .graphicsLayer()
                    .verticalScroll(scrollState)
                    .padding(14.dp),
            ) {
                if (title != null) {
                    SheetHeader(title = title)
                }
                rows.content()
            }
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

/**
 * Smoothly animates [ActionSheet]'s viewport-clamped height across sub-page and editor transitions
 * in the layout phase (zero per-frame recomposition), while tracking window/IME height changes 1:1
 * without lag.
 */
private fun Modifier.smoothSheetHeight(): Modifier = this.clipToBounds() then SmoothSheetHeightElement

private data object SmoothSheetHeightElement : ModifierNodeElement<SmoothSheetHeightNode>() {
    override fun create() = SmoothSheetHeightNode()
    override fun update(node: SmoothSheetHeightNode) {}
    override fun InspectorInfo.inspectableProperties() {
        name = "smoothSheetHeight"
    }
}

private class SmoothSheetHeightNode :
    Modifier.Node(),
    LayoutModifierNode {
    override val shouldAutoInvalidate: Boolean = false
    private var anim: Animatable<Float, AnimationVector1D>? = null
    private var lastMaxHeight: Int = -1
    private var lastTargetHeight: Int = -1
    private var job: Job? = null

    override fun onDetach() {
        job?.cancel()
        anim = null
        lastMaxHeight = -1
        lastTargetHeight = -1
        job = null
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        if (isLookingAhead) {
            return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        }
        val target = placeable.height
        val maxH = constraints.maxHeight
        if (lastMaxHeight < 0 || maxH != lastMaxHeight) {
            // Initial measure or viewport/IME constraint change: track directly without launching
            // a snapTo coroutine or triggering a redundant re-measure pass per IME frame.
            job?.cancel()
            job = null
            anim = null
            lastMaxHeight = maxH
            lastTargetHeight = target
            return layout(placeable.width, target) { placeable.placeRelative(0, 0) }
        }
        val currentAnim = anim
        if (target != lastTargetHeight) {
            val startHeight = currentAnim?.value ?: lastTargetHeight.toFloat()
            val targetAnim = currentAnim ?: Animatable(startHeight).also { anim = it }
            lastTargetHeight = target
            job?.cancel()
            job = coroutineScope.launch {
                targetAnim.animateTo(targetValue = target.toFloat(), animationSpec = SheetHeightSpring)
            }
            val current = targetAnim.value.roundToInt().coerceIn(constraints.minHeight, maxH)
            return layout(placeable.width, current) { placeable.placeRelative(0, 0) }
        }
        val current = (currentAnim?.value?.roundToInt() ?: target).coerceIn(constraints.minHeight, maxH)
        return layout(placeable.width, current) { placeable.placeRelative(0, 0) }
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
internal enum class SheetOrbState { Neutral, Muted, Prominent, Disabled }

@Composable
internal fun SheetGlassCircleButton(
    @DrawableRes icon: Int,
    spoken: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: SheetOrbState = SheetOrbState.Neutral,
) {
    val dark = Colors.isDark
    val enabled = state != SheetOrbState.Disabled
    val prominent = state == SheetOrbState.Prominent
    val interaction = remember { MutableInteractionSource() }
    val bg = animateColorAsState(
        targetValue = if (prominent) Colors.accentFill.copy(alpha = 0.92f) else Colors.glassOrb,
        animationSpec = tween(160),
        label = "sheetGlassOrbBg",
    )
    val iconTint by animateColorAsState(
        targetValue = when (state) {
            SheetOrbState.Prominent -> Colors.onAccent
            SheetOrbState.Neutral -> Colors.ink
            SheetOrbState.Muted -> Colors.muted
            SheetOrbState.Disabled -> Colors.muted.copy(alpha = 0.65f)
        },
        animationSpec = tween(160),
        label = "sheetGlassOrbTint",
    )
    val shadowColor = when {
        prominent -> Color.Black.copy(alpha = if (dark) 0.34f else 0.14f)
        dark -> Color.Black.copy(alpha = 0.32f)
        else -> Color.Black.copy(alpha = 0.10f)
    }
    val orbModifier = Modifier.glassOrb(
        fill = { bg.value },
        shadowColor = shadowColor,
        lift = enabled,
        tinted = prominent,
    )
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
                .then(orbModifier)
                .indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, iconTint, size = 22.dp)
        }
    }
}

/** Multi-page sheet header: optional Liquid Glass back orb on the left and centred title. */
@Composable
internal fun SheetHeader(title: String, onBack: (() -> Unit)? = null) {
    val currentOnBack by rememberUpdatedState(onBack)
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp),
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
                (
                    fadeIn(tween(220, delayMillis = 30, easing = SheetEaseOut)) + slideInVertically(
                        animationSpec = tween(240, easing = SheetEaseOut),
                        initialOffsetY = { it / 6 },
                    )
                    ) togetherWith fadeOut(tween(130, easing = SheetEaseOut))
            },
            label = "sheetHeaderTitle",
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = if (onBack != null) 60.dp else 16.dp),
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
    }
}

/**
 * iOS 26 form sheet navigation bar: circular Liquid Glass `×` cancel orb on the left, centered title,
 * and circular `✓` confirm orb on the right (solid emerald glass when ready, neutral orb when disabled).
 */
@Composable
internal fun SheetActionHeader(
    title: String,
    canConfirm: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = stringResource(R.string.action_save),
) {
    Box(Modifier.fillMaxWidth().height(48.dp)) {
        SheetGlassCircleButton(
            icon = R.drawable.ic_close,
            spoken = stringResource(R.string.action_cancel),
            onClick = onCancel,
            state = SheetOrbState.Muted,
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
            state = if (canConfirm) SheetOrbState.Prominent else SheetOrbState.Disabled,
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

/** Full-capsule standalone action row (e.g. Delete host, Leave tailnet, prompt submit) inside sheets. */
@Composable
internal fun SheetCapsuleButton(
    label: String,
    @DrawableRes icon: Int,
    color: Color = Colors.danger,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.98f)
            .heightIn(min = 50.dp)
            .glassCard()
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, color, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = color,
            fontSize = TextStyles.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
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
    val inset = if (icons) 56.dp else 16.dp
    CompositionLocalProvider(LocalSelectableGroup provides selectable) {
        GroupRows(
            scope = this@Group,
            inset = inset,
            modifier = Modifier
                .fillMaxWidth()
                .glassCard()
                .then(if (selectable) Modifier.selectableGroup() else Modifier),
            content = content,
        )
    }
}

private class DividerOffsets {
    var ys = IntArray(8)
    var count = 0
    var linePx = 1f
    var onInvalidate: (() -> Unit)? = null

    fun ensure(size: Int) {
        if (ys.size < size) ys = IntArray(size)
    }
}

private data class GroupDividersElement(val offsets: DividerOffsets, val inset: Dp, val lineColor: Color) :
    ModifierNodeElement<GroupDividersNode>() {
    override fun create() = GroupDividersNode(offsets, inset, lineColor)
    override fun update(node: GroupDividersNode) = node.update(offsets, inset, lineColor)
    override fun InspectorInfo.inspectableProperties() {
        name = "groupDividers"
    }
}

private class GroupDividersNode(
    private var offsets: DividerOffsets,
    private var inset: Dp,
    private var lineColor: Color,
) : Modifier.Node(),
    DrawModifierNode {
    override val shouldAutoInvalidate: Boolean = false
    private val invalidator = { if (isAttached) invalidateDraw() }

    override fun onAttach() {
        offsets.onInvalidate = invalidator
    }

    override fun onDetach() {
        if (offsets.onInvalidate === invalidator) offsets.onInvalidate = null
    }

    fun update(offsets: DividerOffsets, inset: Dp, lineColor: Color) {
        if (this.offsets !== offsets) {
            if (this.offsets.onInvalidate === invalidator) this.offsets.onInvalidate = null
            this.offsets = offsets
            if (isAttached) offsets.onInvalidate = invalidator
        }
        val visualChanged = this.inset != inset || this.lineColor != lineColor
        this.inset = inset
        this.lineColor = lineColor
        if (visualChanged && isAttached) invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        val count = offsets.count
        if (count > 0) {
            val ys = offsets.ys
            val insetPx = inset.toPx()
            val linePx = offsets.linePx
            val left = if (layoutDirection == LayoutDirection.Rtl) 0f else insetPx
            val width = (size.width - insetPx).coerceAtLeast(0f)
            for (i in 0 until count) {
                drawRect(
                    color = lineColor,
                    topLeft = Offset(left, ys[i].toFloat()),
                    size = Size(width, linePx),
                )
            }
        }
        drawContent()
    }
}

/** Lays the rows of a group out with a hairline between each pair. */
@Composable
private fun GroupRows(
    scope: SheetScope,
    inset: Dp,
    modifier: Modifier = Modifier,
    content: @Composable SheetScope.() -> Unit,
) {
    val lineColor = Colors.line
    val offsets = remember { DividerOffsets() }
    Layout(
        content = { scope.content() },
        modifier = modifier then GroupDividersElement(offsets, inset, lineColor),
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val rows = measurables.map { it.measure(loose) }
        val line = 0.5.dp.roundToPx().coerceAtLeast(1)
        val dividerCount = (rows.size - 1).coerceAtLeast(0)
        offsets.ensure(dividerCount)
        var changed = offsets.count != dividerCount || offsets.linePx != line.toFloat()
        offsets.linePx = line.toFloat()
        var height = 0
        for (i in rows.indices) {
            if (i > 0) {
                if (offsets.ys[i - 1] != height) {
                    offsets.ys[i - 1] = height
                    changed = true
                }
                height += line
            }
            height += rows[i].height
        }
        offsets.count = dividerCount
        if (changed) offsets.onInvalidate?.invoke()
        layout(constraints.maxWidth, height) {
            var y = 0
            for (i in rows.indices) {
                if (i > 0) y += line
                rows[i].place(0, y)
                y += rows[i].height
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
    modifier: Modifier = Modifier,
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
        modifier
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

/** Muted explanatory footer placed below a grouped sheet section or empty state. */
@Composable
internal fun SheetFooter(text: String, verticalPadding: Dp = Space.s) {
    Text(
        text,
        color = Colors.muted,
        fontSize = TextStyles.label,
        lineHeight = labelLeading,
        modifier = Modifier.padding(horizontal = Space.l, vertical = verticalPadding),
    )
}

/** Switch row with optional multi-line subtitle and [GlassSwitch] toggle. */
@Composable
internal fun SheetSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 64.dp else 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = Space.l, vertical = if (subtitle != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = Colors.ink,
                fontSize = TextStyles.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = Colors.muted, fontSize = TextStyles.label, lineHeight = labelLeading)
            }
        }
        Spacer(Modifier.width(Space.m))
        GlassSwitch(checked = checked)
    }
}

/** 0.5 dp inset hairline separating rows with a 24 dp leading icon inside a glass card. */
@Composable
internal fun SheetInsetDivider() {
    Box(
        Modifier
            .padding(start = 56.dp)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(Colors.line),
    )
}

/** Two-line selectable/clickable row inside a searchable modal sheet (command palette, server prompts). */
@Composable
internal fun SheetListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    detail: String? = null,
    titleColor: Color = Colors.ink,
    subtitleMaxLines: Int = 1,
    leading: @Composable () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (!subtitle.isNullOrBlank()) 64.dp else 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = titleColor,
                fontSize = TextStyles.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(
                detail,
                color = Colors.muted,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
