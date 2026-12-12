package me.leaver.rexpocket.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.WindowCompat
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.terminal.TerminalView

/**
 * Non-Material Apple iOS 26 Liquid Glass rendering & controls powered by Kyant0's `backdrop`
 * engine (`io.github.kyant0:backdrop`):
 * - API 33+ (Android 13+): real-time `drawBackdrop` pipeline with Apple `vibrancy()`, Gaussian
 *   `blur()`, physical SDF curved-glass `lens()` refraction + RGB chromatic aberration, AGSL
 *   angle-lit `Highlight`, `InnerShadow`, and soft outer `Shadow`.
 * - Pure Compose screens (Home, Tab Grid) use `rememberLayerBackdrop` + `Modifier.layerBackdrop`.
 * - Live native [TerminalView] uses [TerminalBackdrop], which replays [TerminalView]'s existing
 *   hardware `RenderNode` directly into Kyant0's `drawBackdrop` without wrapping `AndroidView` in
 *   an offscreen `GraphicsLayer` — preserving native 120Hz cursor style and 530ms cursor blinking.
 * - Sheets and dialogs use Android 12+ cross-window `FLAG_BLUR_BEHIND` with edge-to-edge windows.
 */

private val GLASS_BLUR_RADIUS = 6.dp
private val GLASS_REFRACT_HEIGHT = 12.dp
private val GLASS_REFRACT_AMOUNT = 22.dp
private val GLASS_CARD_BORDER = 0.65.dp

/** Subtle gel-like spring press scale (inspired by Apple iOS 26 tactile glass controls). */
@Composable
internal fun Modifier.glassPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow),
        label = "glassPressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Subtle Apple-style translucent press highlight replacing Material's expanding ink ripple. */
internal object GlassPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        GlassPressNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private class GlassPressNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode {
    private var pressed = false

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                val next = when (interaction) {
                    is PressInteraction.Press -> true
                    is PressInteraction.Release, is PressInteraction.Cancel -> false
                    else -> pressed
                }
                if (next != pressed) {
                    pressed = next
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (pressed) {
            drawRect(if (Colors.isDark) Color(0x1EFFFFFF) else Color(0x140F172A))
        }
    }
}

/** Active Kyant0 [Backdrop] sampled by floating Liquid Glass controls in the current window. */
internal val LocalGlassBackdrop = compositionLocalOf<Backdrop?> { null }

/** Optional Kyant0 [Backdrop] sampled by grouped glass cards (e.g. atmospheric Home canvas). */
internal val LocalCardBackdrop = compositionLocalOf<Backdrop?> { null }

/**
 * Allocates a Kyant0 [LayerBackdrop] that pre-fills [baseColor] before recording the Compose
 * subtree, eliminating premultiplied-alpha edge darkening on curved refraction borders.
 */
@Composable
internal fun rememberGlassBackdrop(baseColor: Color = Colors.bg): LayerBackdrop {
    val latestBase by rememberUpdatedState(baseColor)
    return rememberLayerBackdrop {
        drawRect(latestBase)
        drawContent()
    }
}

/** Records a pure-Compose subtree into [backdrop] via Kyant0's [Modifier.layerBackdrop]. */
internal fun Modifier.glassBackdropSource(backdrop: LayerBackdrop): Modifier =
    this.layerBackdrop(backdrop)

/**
 * Custom Kyant0 [Backdrop] that feeds [TerminalView]'s hardware-cached `RenderNode` directly into
 * floating `drawBackdrop` controls without wrapping `AndroidView(TerminalView)` in an offscreen
 * `GraphicsLayer`. Cursor blinking and PTY streaming stay 100% native while terminal text and
 * graphics genuinely blur, refract, and chromatically disperse behind floating glass bars.
 */
@Stable
internal class TerminalBackdrop(initialBaseColor: Color) : Backdrop {
    var baseColor by mutableStateOf(initialBaseColor)
    var terminalView: TerminalView? = null
    var terminalCoordinates: LayoutCoordinates? = null
    var gridVersion by mutableLongStateOf(0L)
    /** Optional snapshot-state reader (e.g. IME insets) observed in lockstep with terminal translationY. */
    var observeTransform: (Density.() -> Unit)? = null

    override val isCoordinatesDependent: Boolean = true

    fun notifyGridUpdated() {
        gridVersion += 1L
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        // Subscribe to grid updates, IME lift, and theme paper changes (never 530ms cursor blink).
        @Suppress("UNUSED_VARIABLE")
        val version = gridVersion
        observeTransform?.invoke(density)
        drawRect(baseColor)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pillCoords = coordinates ?: return
        val termCoords = terminalCoordinates ?: return
        val view = terminalView ?: return
        if (!pillCoords.isAttached || !termCoords.isAttached) return
        val offset = pillCoords.localPositionOf(termCoords, Offset.Zero)
        withTransform({ translate(left = offset.x, top = offset.y) }) {
            drawIntoCanvas { canvas ->
                view.drawGridForBackdrop(canvas.nativeCanvas)
            }
        }
    }
}

@Composable
internal fun rememberTerminalBackdrop(baseColor: Color): TerminalBackdrop {
    val backdrop = remember { TerminalBackdrop(baseColor) }
    backdrop.baseColor = baseColor
    return backdrop
}

/** Diagonal dual-specular glass bevel border: crisp top-left catchlight + subtle bottom-right counter-glow. */
internal fun glassRimBrush(): Brush = Brush.linearGradient(
    0.0f to Colors.glassSpecTop,
    0.42f to Colors.glassSpecMid,
    0.65f to Colors.glassSpecMid,
    1.0f to Colors.glassSpecBottom,
)

/** Subtle directional specular border shared by frosted cards, tiles, and preview frames. */
internal fun glassCardRimBrush(): Brush = Brush.verticalGradient(
    0.0f to Colors.glassCardBorderTop,
    0.35f to Colors.glassCardBorderBottom,
    1.0f to Colors.glassCardBorderBottom,
)

/** Subtle internal top-to-bottom glass surface sheen so even static surfaces feel dimensional. */
internal fun glassSheenBrush(dark: Boolean = Colors.isDark): Brush = Brush.verticalGradient(
    0.0f to if (dark) Color(0x26E6F0FF) else Color(0x6BFFFFFF),
    0.34f to Color.Transparent,
    0.76f to Color.Transparent,
    1.0f to if (dark) Color(0x18FFFFFF) else Color(0x140F172A),
)

/**
 * Floating Apple iOS 26 Liquid Glass surface powered by Kyant0's [drawBackdrop]:
 * - Real-time `vibrancy()`, Gaussian `blur()`, SDF curved-glass `lens()` with chromatic
 *   aberration, directional AGSL `Highlight`, `InnerShadow`, and soft outer `Shadow`.
 * - Falls back smoothly on API < 31 with translucent tinted glass and specular highlights.
 */
@Composable
internal fun Modifier.liquidGlass(
    shape: Shape = CircleShape,
    elevation: Dp = if (Colors.isDark) 12.dp else 8.dp,
    blurRadius: Dp = GLASS_BLUR_RADIUS,
    refractionHeight: Dp = GLASS_REFRACT_HEIGHT,
    refractionAmount: Dp = GLASS_REFRACT_AMOUNT,
    chromaticAberration: Boolean = true,
    surfaceColor: Color? = null,
): Modifier {
    val dark = Colors.isDark
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        // API 26–30 lacks RenderEffect blur: render a crisp high-opacity frosted pill so unblurred
        // content underneath never clashes with floating labels or icons.
        val fill = surfaceColor ?: Colors.glassFillSolid
        val rim = remember(dark) { glassRimBrush() }
        val sheen = remember(dark) { glassSheenBrush(dark) }
        return this
            .then(
                if (elevation > 0.dp) {
                    Modifier.shadow(
                        elevation = if (dark) elevation else maxOf(elevation, 8.dp),
                        shape = shape,
                        clip = false,
                        ambientColor = Colors.shadow,
                        spotColor = Colors.shadow,
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(fill)
            .background(sheen)
            .border(0.75.dp, rim, shape)
    }
    val fallbackBg = Colors.bg
    val fallbackBackdrop = rememberCanvasBackdrop { drawRect(fallbackBg) }
    val backdrop = LocalGlassBackdrop.current ?: fallbackBackdrop
    val tint = surfaceColor ?: Colors.glassFill
    val shadowAlpha = if (dark) 0.42f else 0.11f
    val shadowColor = if (dark) Color.Black else Color(0xFF0B1528)
    val highlightStyle: HighlightStyle = if (dark) {
        HighlightStyle.Default(
            color = Color.White.copy(alpha = 0.28f),
            angle = 45f,
            falloff = 1.2f,
        )
    } else {
        HighlightStyle.Plain(color = Color.White.copy(alpha = 0.80f))
    }

    return this
        .drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(blurRadius.toPx())
                lens(
                    refractionHeight = refractionHeight.toPx(),
                    refractionAmount = refractionAmount.toPx(),
                    depthEffect = true,
                    chromaticAberration = chromaticAberration,
                )
            },
            highlight = {
                Highlight(
                    width = if (dark) 0.5.dp else 0.75.dp,
                    blurRadius = 0.35.dp,
                    alpha = if (dark) 0.40f else 0.85f,
                    style = highlightStyle,
                )
            },
            shadow = {
                if (elevation > 0.dp) {
                    Shadow(
                        radius = if (dark) elevation else maxOf(elevation, 10.dp),
                        offset = DpOffset(0.dp, if (dark) elevation * 0.3f else 2.dp),
                        color = shadowColor,
                        alpha = shadowAlpha,
                    )
                } else {
                    null
                }
            },
            innerShadow = {
                if (dark) null
                else InnerShadow(
                    radius = 3.dp,
                    offset = DpOffset(0.dp, 0.dp),
                    color = Color.White,
                    alpha = 0.25f,
                )
            },
            onDrawSurface = {
                drawRect(tint)
            },
        )
        .clip(shape)
        .border(0.5.dp, if (dark) Color(0x18FFFFFF) else Color(0x180F172A), shape)
}

/**
 * Translucent Liquid Glass card surface for grouped lists, settings sections, search bars, and tiles:
 * - When [LocalCardBackdrop] is present (e.g. Home screen over atmospheric canvas): uses Kyant0's
 *   real `drawBackdrop` with `vibrancy()`, soft blur, subtle curved-edge bevel refraction, AGSL
 *   directional specular highlight, and inner top glow.
 * - Inside modal sheets (where cross-window blur is already active behind the sheet): renders
 *   crystal-clear translucent glass frost with directional sheen and specular rim so the blurred
 *   background glows cleanly through every section.
 */
@Composable
internal fun Modifier.glassCard(
    shape: Shape = RoundedCornerShape(Radius.card),
    surfaceColor: Color? = null,
): Modifier {
    val dark = Colors.isDark
    val tint = surfaceColor ?: Colors.cardGlass
    val cardBackdrop = LocalCardBackdrop.current
    if (cardBackdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val shadowColor = if (dark) Color.Black else Color(0xFF0B1528)
        return this
            .drawBackdrop(
                backdrop = cardBackdrop,
                shape = { shape },
                effects = {
                    vibrancy()
                    blur(12.dp.toPx())
                    lens(
                        refractionHeight = 10.dp.toPx(),
                        refractionAmount = 14.dp.toPx(),
                        depthEffect = false,
                        chromaticAberration = false,
                    )
                },
                highlight = {
                    Highlight(
                        width = if (dark) 0.5.dp else 0.7.dp,
                        blurRadius = 0.35.dp,
                        alpha = if (dark) 0.34f else 0.70f,
                        style = if (dark) {
                            HighlightStyle.Default(
                                color = Color.White.copy(alpha = 0.26f),
                                angle = 45f,
                                falloff = 1.2f,
                            )
                        } else {
                            HighlightStyle.Plain(color = Color.White.copy(alpha = 0.75f))
                        },
                    )
                },
                shadow = {
                    Shadow(
                        radius = if (dark) 10.dp else 12.dp,
                        offset = DpOffset(0.dp, if (dark) 3.dp else 3.dp),
                        color = shadowColor,
                        alpha = if (dark) 0.26f else 0.09f,
                    )
                },
                innerShadow = {
                    if (dark) null
                    else InnerShadow(
                        radius = 3.dp,
                        offset = DpOffset(0.dp, 0.dp),
                        color = Color.White,
                        alpha = 0.20f,
                    )
                },
                onDrawSurface = {
                    drawRect(tint)
                },
            )
            .clip(shape)
            .border(0.5.dp, if (dark) Color(0x14FFFFFF) else Color(0x140F172A), shape)
    }
    val border = remember(dark) { glassCardRimBrush() }
    val sheen = remember(dark) {
        Brush.verticalGradient(
            0.0f to if (dark) Color(0x0DE6F0FF) else Color(0x52FFFFFF),
            0.34f to Color.Transparent,
        )
    }
    return this
        .clip(shape)
        .background(tint)
        .background(sheen)
        .border(if (dark) 0.6.dp else GLASS_CARD_BORDER, border, shape)
}

/**
 * Atmospheric page canvas that gives translucent dark and light glass surfaces genuine depth and
 * luminance variation to refract and reflect, without introducing noisy patterns behind text.
 */
@Composable
internal fun Modifier.ambientCanvas(base: Color = Colors.bg): Modifier {
    val dark = Colors.isDark
    val topGlow = Colors.ambientTop
    val accentGlow = Colors.ambientAccent
    return this.drawWithCache {
        val w = size.width
        val h = size.height
        val scale = base.alpha.coerceIn(0.35f, 1f)
        val brushes = if (w > 0f && h > 0f) {
            val maxDim = maxOf(w, h)
            arrayOf(
                Brush.radialGradient(
                    colors = listOf(
                        topGlow.copy(alpha = (if (dark) 0.62f else 0.68f) * scale),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.18f, h * 0.08f),
                    radius = maxDim * 0.82f,
                ),
                Brush.radialGradient(
                    colors = listOf(
                        accentGlow.copy(alpha = (if (dark) 0.48f else 0.52f) * scale),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.86f, h * 0.48f),
                    radius = maxDim * 0.72f,
                ),
                Brush.radialGradient(
                    colors = listOf(
                        (if (dark) Color(0xFF123B5C) else Color(0xFFBFE8FF)).copy(
                            alpha = (if (dark) 0.42f else 0.48f) * scale,
                        ),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.50f, h * 0.94f),
                    radius = maxDim * 0.58f,
                ),
            )
        } else {
            emptyArray()
        }
        onDrawBehind {
            drawRect(base)
            for (brush in brushes) {
                drawRect(brush = brush)
            }
        }
    }
}

/** Returns true when Android 12+ cross-window blur is supported and enabled on this device. */
@Composable
internal fun rememberCrossWindowBlurEnabled(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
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
 * Applies Android 12+ system-composited blur behind the enclosing Dialog window.
 * Pass [enabled] from a single [rememberCrossWindowBlurEnabled] call to avoid duplicate listeners.
 * Set [fullScreen] on full-screen edge-to-edge overlays (sheets / tab grid) that supply their own
 * scrim and must span status/navigation bars without Compose Dialog's inset clipping.
 */
@Composable
internal fun ApplyWindowBlur(
    enabled: Boolean,
    blurRadius: Dp = 24.dp,
    fullScreen: Boolean = false,
    dimAmount: Float? = null,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }.roundToInt().coerceAtLeast(1)
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        if (fullScreen) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0f)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val params = window.attributes
            var changed = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (params.fitInsetsTypes != 0) {
                    params.fitInsetsTypes = 0
                    changed = true
                }
                if (params.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                    params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    changed = true
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (params.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                    params.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    changed = true
                }
            }
            if (changed) window.attributes = params
        } else if (dimAmount != null) {
            window.setDimAmount(dimAmount)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@SideEffect
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val params = window.attributes
            if (params.blurBehindRadius != radiusPx) {
                params.blurBehindRadius = radiusPx
                window.attributes = params
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }
}

// ---- Non-Material Apple Liquid Glass Controls ------------------------------------------------

/** Apple-style translucent capsule toggle replacing Material Switch. */
@Composable
internal fun GlassSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) Colors.ok else Colors.key,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "glassSwitchTrack",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "glassSwitchThumb",
    )
    Box(
        modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(CircleShape)
            .background(trackColor)
            .padding(2.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(26.dp)
                .shadow(
                    4.dp,
                    CircleShape,
                    clip = false,
                    ambientColor = Color(0x40000000),
                    spotColor = Color(0x40000000)
                )
                .clip(CircleShape)
                .background(Color.White),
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
    val thumbSize = 26.dp
    val density = LocalDensity.current
    val thumbPx = with(density) { thumbSize.toPx() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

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
            .height(40.dp)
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
            .pointerInput(valueRange, steps, isRtl) {
                detectTapGestures { offset -> currentOnChange(valueForX(offset.x)) }
            }
            .pointerInput(valueRange, steps, isRtl) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    currentOnChange(valueForX(change.position.x))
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
                .background(Colors.key),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Colors.accent),
            )
        }
        // Glossy glass thumb
        val offsetPx = ((trackWidthPx - thumbPx).coerceAtLeast(0f) * fraction).roundToInt()
        Box(
            Modifier
                .offset { IntOffset(offsetPx, 0) }
                .size(thumbSize)
                .shadow(6.dp, CircleShape, clip = false, ambientColor = Colors.shadow, spotColor = Colors.shadow)
                .clip(CircleShape)
                .background(Color.White)
                .border(0.75.dp, Color(0x40000000), CircleShape),
        )
    }
}

/** Apple-style circular selection badge replacing Material Checkbox & RadioButton. */
@Composable
internal fun GlassSelectionCircle(
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg by animateColorAsState(
        targetValue = if (selected) Colors.accent else Colors.clear,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "glassCheckBg",
    )
    Box(
        modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(bg)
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

/** Apple-style floating glass popover menu replacing Material DropdownMenu. */
@Composable
internal fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    Popup(
        alignment = Alignment.TopEnd,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
    ) {
        CompositionLocalProvider(LocalGlassBackdrop provides null) {
            // Outer inset gives the Popup window room to paint the soft shadow without clipping.
            Box(Modifier.padding(14.dp)) {
                Column(
                    Modifier
                        .widthIn(min = 180.dp, max = 280.dp)
                        .liquidGlass(shape = RoundedCornerShape(18.dp), elevation = 12.dp)
                        .padding(vertical = 6.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun GlassDropdownItem(
    label: String,
    icon: Int,
    iconTint: Color = Colors.muted,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, iconTint, size = 18.dp)
        Spacer(Modifier.width(10.dp))
        androidx.compose.material3.Text(
            label,
            color = Colors.ink,
            fontSize = TextStyles.subhead,
            fontWeight = FontWeight.Medium,
        )
    }
}

private enum class DialogButtonRole { None, Dismiss, Confirm, Destructive, AlertDismiss, AlertConfirm, AlertDestructive }

private val LocalDialogButtonRole = compositionLocalOf { DialogButtonRole.None }

/**
 * Apple iOS 26 dialog capsule button: borderless soft tonal pill inside [RexAlertDialog] (avoiding
 * glass-on-glass double rims) with tactile spring press scale.
 */
@Composable
internal fun GlassTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val role = LocalDialogButtonRole.current
    val shape = RoundedCornerShape(50)
    val interaction = remember { MutableInteractionSource() }
    if (role == DialogButtonRole.None) {
        Box(
            modifier
                .heightIn(min = 40.dp)
                .clip(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
        return
    }
    val dark = Colors.isDark
    val isAlertPill = role == DialogButtonRole.AlertDismiss ||
        role == DialogButtonRole.AlertConfirm ||
        role == DialogButtonRole.AlertDestructive
    val pillFill = when {
        !enabled -> Colors.key.copy(alpha = Colors.key.alpha * 0.45f)
        role == DialogButtonRole.Confirm || role == DialogButtonRole.AlertConfirm ->
            if (dark) Color(0x2E2E96FF) else Color(0x1A095EDB)
        else ->
            if (dark) Color(0x1AFFFFFF) else Color(0x140F172A)
    }
    Box(
        modifier
            .glassPressScale(interaction, pressedScale = 0.96f)
            .then(
                if (isAlertPill) Modifier.fillMaxWidth().height(48.dp)
                else Modifier.heightIn(min = 44.dp).widthIn(min = 96.dp),
            )
            .clip(shape)
            .background(pillFill)
            .clickable(
                interactionSource = interaction,
                indication = GlassPressIndication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = if (isAlertPill) 16.dp else 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * Unified non-Material Apple iOS 26 Liquid Glass alert dialog:
 * - Edge-to-edge full-screen raw [Dialog] with 32 dp cross-window blur behind a light translucent
 *   scrim (no platform black dim or landscape status-bar strips).
 * - Concentric corners (`14 dp` inset + `24 dp` capsule radius = `38 dp`), razor-thin optical rim,
 *   gentle overshoot spring entrance (`0.92 -> 1.0`), and borderless soft tonal capsule buttons
 *   (no glass-on-glass double borders).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RexAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    neutralButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
    alert: Boolean = false,
) {
    val shape = RoundedCornerShape(if (alert) 38.dp else 32.dp)
    val scale = remember { Animatable(0.92f) }
    val alpha = remember { Animatable(0f) }
    val scrimInteraction = remember { MutableInteractionSource() }

    LaunchedEffect(Unit) {
        launch {
            scale.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
        }
        launch {
            alpha.animateTo(1f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium))
        }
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
        val blurActive = rememberCrossWindowBlurEnabled()
        ApplyWindowBlur(enabled = blurActive, blurRadius = 32.dp, fullScreen = true)
        val dark = Colors.isDark
        val fill = if (blurActive) {
            if (dark) Color(0x9E14171F) else Color(0xB8FFFFFF)
        } else {
            Colors.glassSheetOpaque
        }
        val rimColor = if (dark) Color(0x26FFFFFF) else Color(0x14000000)
        Box(
            Modifier
                .fillMaxSize()
                .background(Colors.scrim)
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null,
                    onClick = onDismissRequest,
                )
                .systemBarsPadding()
                .displayCutoutPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .then(
                        if (alert) Modifier.widthIn(min = 288.dp, max = 320.dp).fillMaxWidth()
                        else Modifier.widthIn(min = 296.dp, max = 460.dp),
                    )
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                    }
                    .shadow(
                        elevation = if (dark) 26.dp else 18.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = Colors.shadow,
                        spotColor = Colors.shadow,
                    )
                    .clip(shape)
                    .background(fill)
                    .border(0.5.dp, rimColor, shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(
                        start = if (alert) 14.dp else 22.dp,
                        end = if (alert) 14.dp else 22.dp,
                        top = 23.dp,
                        bottom = if (alert) 14.dp else 18.dp,
                    ),
                horizontalAlignment = if (alert) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                if (title != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides Colors.ink,
                        LocalTextStyle provides TextStyle(
                            color = Colors.ink,
                            fontSize = if (alert) 17.sp else TextStyles.title,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = if (alert) TextAlign.Center else TextAlign.Start,
                        ),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = if (alert) 8.dp else 0.dp),
                            contentAlignment = if (alert) Alignment.Center else Alignment.CenterStart,
                        ) { title() }
                    }
                    Spacer(Modifier.height(if (alert) 8.dp else 10.dp))
                }
                if (text != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides Colors.muted,
                        LocalTextStyle provides TextStyle(
                            color = Colors.muted,
                            fontSize = TextStyles.subhead,
                            lineHeight = labelLeading,
                            textAlign = if (alert) TextAlign.Center else TextAlign.Start,
                        ),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = if (alert) 8.dp else 0.dp),
                            contentAlignment = if (alert) Alignment.Center else Alignment.CenterStart,
                        ) { text() }
                    }
                    Spacer(Modifier.height(if (alert) 20.dp else 22.dp))
                }
                if (alert) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (dismissButton != null) {
                            Box(Modifier.weight(1f)) {
                                CompositionLocalProvider(LocalDialogButtonRole provides DialogButtonRole.AlertDismiss) {
                                    dismissButton()
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            CompositionLocalProvider(
                                LocalDialogButtonRole provides if (destructive) DialogButtonRole.AlertDestructive else DialogButtonRole.AlertConfirm,
                            ) {
                                confirmButton()
                            }
                        }
                    }
                } else {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (neutralButton != null) {
                            CompositionLocalProvider(LocalDialogButtonRole provides DialogButtonRole.Dismiss) {
                                neutralButton()
                            }
                        }
                        if (dismissButton != null) {
                            CompositionLocalProvider(LocalDialogButtonRole provides DialogButtonRole.Dismiss) {
                                dismissButton()
                            }
                        }
                        CompositionLocalProvider(
                            LocalDialogButtonRole provides if (destructive) DialogButtonRole.Destructive else DialogButtonRole.Confirm,
                        ) {
                            confirmButton()
                        }
                    }
                }
            }
        }
    }
}
