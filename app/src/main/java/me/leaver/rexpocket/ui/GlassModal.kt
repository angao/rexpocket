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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R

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
private fun ApplyWindowBlur(enabled: Boolean, blurRadius: Dp, softInputMode: Int) {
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
    DisposableEffect(view, enabled, radiusPx, softInputMode) {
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
            if (params.softInputMode != softInputMode) {
                params.softInputMode = softInputMode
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

private enum class DialogButtonRole { Dismiss, Confirm, Destructive }

/** True inside [ConfirmDialog] so shared [Field] switches to a recessed tonal capsule well. */
internal val LocalInAlertDialog = staticCompositionLocalOf { false }


/**
 * Full-width `48.dp` concentric capsule button inside [ConfirmDialog]: solid [Colors.accentFill]
 * (or [Colors.dangerFill] when destructive) with white [Colors.onAccent] ink for confirm, muted
 * translucent accent ghost when disabled, and quiet [Colors.key] tonal pill for dismiss.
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
    val isConfirm = role == DialogButtonRole.Confirm
    val isDestructive = role == DialogButtonRole.Destructive
    val isProminent = (isConfirm || isDestructive) && enabled
    val accentBase = if (isDestructive) Colors.danger else Colors.accent
    val solidFill = if (isDestructive) Colors.dangerFill else Colors.accentFill
    val pillFill = when {
        isProminent -> solidFill.copy(alpha = if (dark) 0.84f else 0.88f)
        isConfirm || isDestructive -> accentBase.copy(alpha = if (dark) 0.16f else 0.11f)
        else -> Colors.glassOrb
    }
    val shadowColor = when {
        isProminent -> accentBase.copy(alpha = if (dark) 0.40f else 0.26f)
        else -> Color.Black.copy(alpha = if (dark) 0.28f else 0.10f)
    }
    val contentTint = when {
        isProminent -> Colors.onAccent
        isConfirm || isDestructive -> accentBase.copy(alpha = if (dark) 0.48f else 0.45f)
        else -> Colors.ink
    }
    Box(
        modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .glassOrb(
                fill = { pillFill },
                shadowColor = shadowColor,
                lift = enabled,
                shape = CapsuleShape,
            )
            .clickable(
                interactionSource = interaction,
                indication = GlassPressIndication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = contentTint,
            fontWeight = if (isConfirm || isDestructive) FontWeight.SemiBold else FontWeight.Medium,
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
        ApplyWindowBlur(enabled = blurActive, blurRadius = blurRadius, softInputMode = softInputMode)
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

/**
 * Unified non-Material Apple iOS 26 Liquid Glass alert dialog:
 * - Edge-to-edge full-screen raw [Dialog] with 32 dp cross-window blur behind a light translucent
 *   scrim (no platform black dim or landscape status-bar strips).
 * - Concentric corners (`14 dp` inset + `24 dp` capsule radius = `38 dp`), razor-thin optical rim,
 *   gentle overshoot spring entrance (`0.93 -> 1.0`), centered title and scrollable body, and
 *   equal-width 50/50 `48 dp` full-capsule buttons (no glass-on-glass double borders).
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
    imeAware: Boolean = false,
    confirmEnabled: Boolean = true,
    dismissLabel: String = stringResource(R.string.action_cancel),
) {
    ConfirmDialog(
        title = title,
        confirmLabel = confirmLabel,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        destructive = destructive,
        imeAware = imeAware,
        confirmEnabled = confirmEnabled,
        dismissLabel = dismissLabel,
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
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(Radius.dialog)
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
        launch {
            scale.animateTo(1f, spring(dampingRatio = 0.80f, stiffness = 360f))
        }
        launch {
            alpha.animateTo(1f, tween(200, easing = SheetEaseOut))
        }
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
                    drawRect(scrimColor.copy(alpha = scrimColor.alpha * alpha.value))
                }
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = ::dismissAnimated,
                )
                .systemBarsPadding()
                .displayCutoutPadding()
                .then(if (imeAware) Modifier.imePadding() else Modifier)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .widthIn(min = 288.dp, max = 340.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                    }
                    .outerGlassShadow(shape = shape, dark = dark, cached = true)
                    .clip(shape)
                    .background(fill)
                    .border(0.5.dp, rim, shape)
                    .consumeTaps()
                    .padding(start = 14.dp, end = 14.dp, top = 23.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        color = Colors.ink,
                        fontSize = TextStyles.body,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(
                    LocalInAlertDialog provides true,
                    LocalContentColor provides Colors.muted,
                    LocalTextStyle provides TextStyle(
                        color = Colors.muted,
                        fontSize = TextStyles.subhead,
                        lineHeight = labelLeading,
                        textAlign = TextAlign.Center,
                    ),
                ) {
                    Box(
                        Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) { content() }
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DialogActionButton(
                        label = dismissLabel,
                        role = DialogButtonRole.Dismiss,
                        onClick = ::dismissAnimated,
                        modifier = Modifier.weight(1f),
                    )
                    DialogActionButton(
                        label = confirmLabel,
                        role = if (destructive) DialogButtonRole.Destructive else DialogButtonRole.Confirm,
                        enabled = confirmEnabled,
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
