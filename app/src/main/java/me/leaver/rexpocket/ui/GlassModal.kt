package me.leaver.rexpocket.ui

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import kotlin.math.roundToInt

/** Returns true when system cross-window blur is supported and enabled on this device. */
@Composable
private fun rememberCrossWindowBlurEnabled(): Boolean {
    val context = LocalContext.current
    val wm = remember(context) { context.getSystemService(WindowManager::class.java) } ?: return false
    var enabled by remember(wm) { mutableStateOf(wm.isCrossWindowBlurEnabled) }
    DisposableEffect(wm) {
        val listener = java.util.function.Consumer<Boolean> { enabled = it }
        wm.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        onDispose { wm.removeCrossWindowBlurEnabledListener(listener) }
    }
    return enabled
}

/**
 * Applies edge-to-edge layout, transparent system bars, zero default dialog elevation insets, and
 * system-composited blur behind the enclosing Dialog window in one attributes pass.
 */
@Composable
private fun ApplyWindowBlur(enabled: Boolean, blurRadius: Dp) {
    val view = LocalView.current
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }.roundToInt().coerceAtLeast(1)
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) {
            // Dialog windows do not inherit Activity.enableEdgeToEdge(); disable navigation bar
            // contrast enforcement so OEM ROMs never draw a dark strip behind gesture/button bars.
            window.isNavigationBarContrastEnforced = false
            // Sheets and dialogs paint their own outerGlassShadow; strip the default 32 dp dialog
            // elevation so the swapchain surface stays screen-sized instead of padded by surfaceInsets.
            window.setElevation(0f)
            window.decorView.elevation = 0f
            WindowCompat.setDecorFitsSystemWindows(window, false)
        }
        onDispose {}
    }
    DisposableEffect(view, enabled, radiusPx) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) {
            val params = window.attributes
            var changed = false
            var nextFlags = params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            nextFlags = if (enabled) {
                nextFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            } else {
                nextFlags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            }
            if (params.flags != nextFlags) {
                params.flags = nextFlags
                changed = true
            }
            if (params.dimAmount != 0f) {
                params.dimAmount = 0f
                changed = true
            }
            if (params.width != WindowManager.LayoutParams.MATCH_PARENT ||
                params.height != WindowManager.LayoutParams.MATCH_PARENT
            ) {
                params.width = WindowManager.LayoutParams.MATCH_PARENT
                params.height = WindowManager.LayoutParams.MATCH_PARENT
                changed = true
            }
            if (params.windowAnimations != 0) {
                params.windowAnimations = 0
                changed = true
            }
            if (params.fitInsetsTypes != 0) {
                params.fitInsetsTypes = 0
                changed = true
            }
            if (params.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                changed = true
            }
            if (enabled && params.blurBehindRadius != radiusPx) {
                params.blurBehindRadius = radiusPx
                changed = true
            }
            if (changed) window.attributes = params
        }
        onDispose {}
    }
}

/** True inside [ConfirmDialog] so shared [Field] switches to a recessed tonal capsule well. */
internal val LocalInAlertDialog = staticCompositionLocalOf { false }

private enum class DialogButtonRole { Dismiss, Confirm, Destructive }

/**
 * Concentric tonal capsule button inside [ConfirmDialog] (iOS 26 Liquid Glass alert style):
 * - Shadow-free, borderless neutral translucent capsule ([Colors.dialogAction]) with a subtle top
 *   and bottom inner-edge luminosity gradient so the control sits naturally inside the frosted card
 *   without outer shadows or stacked glass chrome.
 * - Action semantics are carried by the label color: [Colors.accent] for Confirm, [Colors.danger]
 *   for Destructive, and [Colors.ink] for Dismiss (all WCAG AA+ across light and dark alert fills).
 */
@Composable
private fun DialogActionButton(
    label: String,
    role: DialogButtonRole,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val dark = Colors.isDark
    val baseFill = Colors.dialogAction
    val fill = if (enabled) baseFill else baseFill.copy(alpha = baseFill.alpha * 0.55f)
    val textColor = when {
        !enabled -> Colors.muted.copy(alpha = 0.55f)
        role == DialogButtonRole.Confirm -> Colors.accent
        role == DialogButtonRole.Destructive -> Colors.danger
        else -> Colors.ink
    }
    val edgeTop = if (dark) {
        Color.White.copy(alpha = if (enabled) 0.055f else 0.025f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.16f else 0.08f)
    }
    val edgeBottom = if (dark) {
        Color.White.copy(alpha = if (enabled) 0.045f else 0.02f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.10f else 0.05f)
    }
    Box(
        modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 48.dp)
            .clip(CapsuleShape)
            .drawWithCache {
                val sheen = Brush.verticalGradient(
                    0.0f to edgeTop,
                    0.22f to Color.Transparent,
                    0.78f to Color.Transparent,
                    1.0f to edgeBottom,
                )
                onDrawBehind {
                    drawRect(fill)
                    drawRect(sheen)
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = GlassPressIndication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = textColor,
            fontSize = TextStyles.body,
            fontWeight = if (role == DialogButtonRole.Dismiss) FontWeight.Medium else FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

/** Non-null inside an enclosing [RexModalWindow]; value is whether cross-window blur is active. */
internal val LocalModalWindowBlur = staticCompositionLocalOf<Boolean?> { null }

private fun dialogSoftInputMode(imeAware: Boolean): Int = if (imeAware) {
    @Suppress("DEPRECATION")
    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
} else {
    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
}

private fun applyDialogSoftInputMode(view: android.view.View, softInputMode: Int) {
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val params = window.attributes
    if (params.softInputMode != softInputMode) {
        params.softInputMode = softInputMode
        window.attributes = params
    }
}

/**
 * Shared edge-to-edge full-screen [Dialog] host with cross-window blur and system-bar polarity
 * sync. Wrapping mutually exclusive sibling sheets/dialogs in one host avoids tearing down and
 * recreating the blurred window between transitions (e.g. sheet -> alert).
 */
@Composable
internal fun RexModalWindow(
    onDismissRequest: () -> Unit,
    blurRadius: Dp = 32.dp,
    imeAware: Boolean = false,
    systemBarsDark: Boolean = LocalWindowSystemBarsDark.current,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        val softInputMode = dialogSoftInputMode(imeAware)
        val blurActive = rememberCrossWindowBlurEnabled()
        ApplyWindowBlur(enabled = blurActive, blurRadius = blurRadius)
        // Compose's Dialog.SideEffect calls DialogWrapper.updateParameters() on every recomposition
        // and resets softInputMode; re-apply after ApplyWindowBlur only if it was overwritten.
        SideEffect { applyDialogSoftInputMode(view, softInputMode) }
        SystemBarAppearance(systemBarsDark)
        CompositionLocalProvider(LocalModalWindowBlur provides blurActive) {
            content()
        }
    }
}

/** Reuses an enclosing [RexModalWindow] if present, otherwise opens one for [content]. */
@Composable
internal fun HostedModalWindow(
    onDismissRequest: () -> Unit,
    imeAware: Boolean = false,
    content: @Composable (blurActive: Boolean) -> Unit,
) {
    val hostedBlur = LocalModalWindowBlur.current
    if (hostedBlur != null) {
        content(hostedBlur)
    } else {
        RexModalWindow(
            onDismissRequest = onDismissRequest,
            imeAware = imeAware,
        ) {
            content(LocalModalWindowBlur.current == true)
        }
    }
}

internal fun Modifier.blockPointersWhen(blocked: Boolean): Modifier = if (!blocked) {
    this
} else {
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
}

private val FloatingDialogShape = RoundedCornerShape(Radius.dialog)

/**
 * Quiet, non-intrusive Apple iOS 26 Liquid Glass floating confirmation & prompt card:
 * - Compact left-aligned typography with a single full-width calm tonal capsule action; tapping
 *   outside the card or pressing Back dismisses without cluttering the card with a Cancel button.
 * - When [anchor] and an in-window [SheetOverlayState] (`overlay` or [LocalSheetOverlay]) are
 *   available, blooms horizontally centered on the anchor over the live backdrop with deep frost
 *   and gentle scrim (no second [Dialog] window stacked on top of an open sheet).
 * - When no trigger anchor exists (e.g. SSH host-key, pairing, or update alerts), falls back to
 *   the same compact frosted card centered over cross-window blur.
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
    dismissLabel: String = stringResource(R.string.action_cancel),
    anchor: AnchorBounds? = null,
    overlay: SheetOverlayState? = null,
) {
    ConfirmDialog(
        title = title,
        confirmLabel = confirmLabel,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        destructive = destructive,
        dismissLabel = dismissLabel,
        anchor = anchor,
        overlay = overlay,
    ) {
        Text(body, color = Colors.muted)
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
    imeAware: Boolean = false,
    confirmEnabled: Boolean = true,
    dismissLabel: String = stringResource(R.string.action_cancel),
    anchor: AnchorBounds? = null,
    overlay: SheetOverlayState? = null,
    content: @Composable () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val resolvedOverlay = if (anchor != null) (overlay ?: LocalSheetOverlay.current) else null
    val confirmAction: () -> Unit = {
        if (imeAware) keyboard?.hide()
        onConfirm()
    }

    if (anchor != null && resolvedOverlay != null) {
        var expanded by remember { mutableStateOf(true) }
        val dismiss: () -> Unit = {
            if (imeAware) keyboard?.hide()
            expanded = false
        }
        GlassPopover(
            expanded = expanded,
            onDismissRequest = dismiss,
            overlay = resolvedOverlay,
            anchor = anchor,
            minWidth = 264.dp,
            maxWidth = 296.dp,
            alignment = PopoverAlignment.Center,
            anchorGap = 10.dp,
            dimScale = 0.45f,
            style = GlassPopoverStyle(
                blurRadius = 22.dp,
                refractionHeight = 10.dp,
                refractionAmount = 14.dp,
                surfaceColor = Colors.glassAlert,
                shape = FloatingDialogShape,
            ),
            dismissLabel = dismissLabel,
            onExitFinished = onDismiss,
        ) {
            ConfirmDialogBody(
                title = title,
                confirmLabel = confirmLabel,
                dismissLabel = null,
                destructive = destructive,
                confirmEnabled = confirmEnabled,
                onDismiss = dismiss,
                onConfirm = confirmAction,
                content = content,
            )
        }
    } else {
        CenteredConfirmDialog(
            title = title,
            confirmLabel = confirmLabel,
            dismissLabel = dismissLabel,
            destructive = destructive,
            imeAware = imeAware,
            confirmEnabled = confirmEnabled,
            onDismiss = {
                if (imeAware) keyboard?.hide()
                onDismiss()
            },
            onConfirm = confirmAction,
            content = content,
        )
    }
}

@Composable
private fun CenteredConfirmDialog(
    title: String,
    confirmLabel: String,
    dismissLabel: String,
    destructive: Boolean,
    imeAware: Boolean,
    confirmEnabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scale = remember { Animatable(0.93f) }
    val alpha = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var dismissing by remember { mutableStateOf(false) }

    fun dismissAnimated() {
        if (dismissing) return
        dismissing = true
        scope.launch {
            kotlinx.coroutines.coroutineScope {
                launch { scale.animateTo(0.94f, tween(140, easing = SheetEaseOut)) }
                launch { alpha.animateTo(0f, tween(130, easing = SheetEaseOut)) }
            }
            currentOnDismiss()
        }
    }

    LaunchedEffect(Unit) {
        launch { scale.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 360f)) }
        launch { alpha.animateTo(1f, tween(200, easing = SheetEaseOut)) }
    }

    BackHandler(enabled = LocalModalWindowBlur.current != null) { dismissAnimated() }

    HostedModalWindow(onDismissRequest = ::dismissAnimated, imeAware = imeAware) { blurActive ->
        val dark = Colors.isDark
        val fill = if (blurActive) Colors.glassAlert else Colors.glassSheetOpaque
        val rim = glassSheetRimBrush(dark)
        val scrimColor = Colors.scrim
        Box(
            Modifier
                .fillMaxSize()
                .blockPointersWhen(dismissing)
                .drawBehind {
                    drawRect(scrimColor.copy(alpha = scrimColor.alpha * 0.65f * alpha.value))
                }
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClickLabel = dismissLabel,
                    onClick = ::dismissAnimated,
                )
                .systemBarsPadding()
                .displayCutoutPadding()
                .then(if (imeAware) Modifier.imePadding() else Modifier)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .widthIn(min = 280.dp, max = 332.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                    }
                    .outerGlassShadow(shape = FloatingDialogShape, dark = dark)
                    .clip(FloatingDialogShape)
                    .background(fill)
                    .border(0.5.dp, rim, FloatingDialogShape)
                    .consumeTaps(),
            ) {
                ConfirmDialogBody(
                    title = title,
                    confirmLabel = confirmLabel,
                    dismissLabel = dismissLabel,
                    destructive = destructive,
                    confirmEnabled = confirmEnabled,
                    onDismiss = ::dismissAnimated,
                    onConfirm = onConfirm,
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun ConfirmDialogBody(
    title: String,
    confirmLabel: String,
    dismissLabel: String?,
    destructive: Boolean,
    confirmEnabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    val confirmRole = if (destructive) DialogButtonRole.Destructive else DialogButtonRole.Confirm
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 22.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            title,
            color = Colors.ink,
            fontSize = TextStyles.title,
            lineHeight = titleLeading,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Start,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(8.dp))
        CompositionLocalProvider(
            LocalInAlertDialog provides true,
            LocalContentColor provides Colors.muted,
            LocalTextStyle provides TextStyle(
                color = Colors.muted,
                fontSize = TextStyles.subhead,
                lineHeight = subheadLeading,
                textAlign = TextAlign.Start,
            ),
        ) {
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) { content() }
        }
        Spacer(Modifier.height(20.dp))
        if (dismissLabel != null) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogActionButton(
                    label = dismissLabel,
                    role = DialogButtonRole.Dismiss,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                DialogActionButton(
                    label = confirmLabel,
                    role = confirmRole,
                    enabled = confirmEnabled,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            DialogActionButton(
                label = confirmLabel,
                role = confirmRole,
                enabled = confirmEnabled,
                onClick = onConfirm,
            )
        }
    }
}
