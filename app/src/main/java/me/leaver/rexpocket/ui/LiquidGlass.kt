package me.leaver.rexpocket.ui

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.WindowCompat
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.RuntimeShaderCache
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.terminal.TerminalView

/**
 * Non-Material Apple iOS 26 Liquid Glass rendering & controls powered by Kyant0's `backdrop`
 * engine (`io.github.kyant0:backdrop`):
 * - API 33+ (Android 13+): real-time `drawBackdrop` pipeline with Apple `vibrancy()`, Gaussian
 *   `blur()`, physical SDF curved-glass `lens()` refraction + RGB chromatic aberration, AGSL
 *   angle-lit `Highlight`, and soft outer `Shadow`.
 * - Pure Compose screens (Home, Tab Grid) use `rememberLayerBackdrop` + `Modifier.layerBackdrop`.
 * - Live native [TerminalView] uses [TerminalBackdrop], which replays [TerminalView]'s existing
 *   hardware `RenderNode` directly into Kyant0's `drawBackdrop` without wrapping `AndroidView` in
 *   an offscreen `GraphicsLayer` — preserving native 120Hz cursor style and 530ms cursor blinking.
 * - Sheets and dialogs use Android 12+ cross-window `FLAG_BLUR_BEHIND` with edge-to-edge windows.
 */

private val GLASS_BLUR_RADIUS = 4.5.dp
private val GLASS_REFRACT_HEIGHT = 14.dp
private val GLASS_REFRACT_AMOUNT = 26.dp

/** Subtle gel-like spring press scale (inspired by Apple iOS 26 tactile glass controls). */
@Composable
internal fun Modifier.glassPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.96f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 480f),
        label = "glassPressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Liquid Glass press light replacing Material's ink ripple: a clean luminous bloom lights the glass
 * under the finger while one soft light wave runs out from the touch point and fades smoothly.
 * Zero dark/black troughs so holding never looks muddy. Drawn beneath content so glyphs stay crisp.
 */
internal object GlassPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        GlassPressNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private const val GLASS_WAVE_MS = 560

private class GlassPressNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val glow = Animatable(0f)
    private val wave = Animatable(1f)
    private var origin = Offset.Zero

    override fun onAttach() {
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            glow.snapTo(0f)
            wave.snapTo(1f)
            var glowJob: Job? = null
            var waveJob: Job? = null
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        origin = interaction.pressPosition
                        glowJob?.cancel()
                        glowJob = launch { glow.animateTo(1f, tween(durationMillis = 100, easing = SheetEaseOut)) }
                        waveJob?.cancel()
                        waveJob = launch {
                            wave.snapTo(0f)
                            wave.animateTo(1f, tween(GLASS_WAVE_MS, easing = SheetEaseOut))
                        }
                    }

                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        glowJob?.cancel()
                        glowJob = launch { glow.animateTo(0f, tween(durationMillis = 240, easing = SheetEaseOut)) }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val g = glow.value
        val w = wave.value
        if (g > 0.002f || w < 1f) {
            val palette = currentValueOf(LocalPalette)
            drawLiquidPressLight(origin, g, w, palette)
        }
        drawContent()
    }
}

private fun DrawScope.drawLiquidPressLight(origin: Offset, glow: Float, wave: Float, palette: Palette) {
    val dark = palette.dark
    val reach = farthestCornerDistance(origin, size.width, size.height).coerceAtLeast(1f)
    val darkLight = palette.ink
    val clearLight = darkLight.copy(alpha = 0f)
    val clearWhite = Color.White.copy(alpha = 0f)
    if (glow > 0.002f) {
        if (dark) {
            drawRect(darkLight.copy(alpha = 0.055f * glow), blendMode = BlendMode.Plus)
            drawRect(
                Brush.radialGradient(
                    0f to darkLight.copy(alpha = 0.22f * glow),
                    0.45f to darkLight.copy(alpha = 0.07f * glow),
                    1f to clearLight,
                    center = origin,
                    radius = minOf(reach * 0.85f, 84.dp.toPx()),
                ),
                blendMode = BlendMode.Plus,
            )
        } else {
            // Soft mist-sage glass wash + crisp white specular under the finger.
            drawRect(palette.muted.copy(alpha = 0.06f * glow))
            drawRect(
                Brush.radialGradient(
                    0f to Color.White.copy(alpha = 0.58f * glow),
                    0.5f to Color.White.copy(alpha = 0.18f * glow),
                    1f to clearWhite,
                    center = origin,
                    radius = minOf(reach * 0.85f, 76.dp.toPx()),
                ),
            )
        }
    }
    if (wave < 1f) {
        val band = 22.dp.toPx()
        val front = band * 0.5f + reach * wave
        val outer = front + band
        val fade = (1f - wave) * (1f - wave)
        if (fade > 0.002f) {
            if (dark) {
                val peak = darkLight.copy(alpha = 0.26f * fade)
                drawRect(
                    Brush.radialGradient(
                        ((front - band) / outer).coerceAtLeast(0f) to clearLight,
                        (front / outer) to peak,
                        1f to clearLight,
                        center = origin,
                        radius = outer,
                    ),
                    blendMode = BlendMode.Plus,
                )
            } else {
                val prism = Color(0xFF9EB0AA)
                val clearPrism = prism.copy(alpha = 0f)
                drawRect(
                    Brush.radialGradient(
                        ((front - band) / outer).coerceAtLeast(0f) to clearPrism,
                        ((front - band * 0.35f) / outer).coerceAtLeast(0f) to prism.copy(alpha = 0.14f * fade),
                        (front / outer) to Color.White.copy(alpha = 0.52f * fade),
                        1f to clearWhite,
                        center = origin,
                        radius = outer,
                    ),
                )
            }
        }
    }
}

private fun farthestCornerDistance(p: Offset, width: Float, height: Float): Float {
    val dx = maxOf(p.x, width - p.x)
    val dy = maxOf(p.y, height - p.y)
    return sqrt(dx * dx + dy * dy)
}

/** How a floating glass surface answers a finger. */
internal enum class GlassTouch {
    /** Static glass. */
    None,

    /** A refractive wave runs through the glass from each touch (a group of keys). */
    Ripple,

    /** Ripple, and the glass swells under the finger, leans after it and springs back (one action). */
    Lift,
}

private val GLASS_LIFT = 8.dp
private val GLASS_STRETCH = 6.dp
private val GLASS_WAVE_BAND = 12.dp
private val GLASS_WAVE_AMPLITUDE = 4.dp
private const val GLASS_FOLLOW = 0.12f
private val LiftInSpring = spring<Float>(dampingRatio = 0.6f, stiffness = 520f)
private val LiftOutSpring = spring<Float>(dampingRatio = 0.45f, stiffness = 300f)
private val DragOutSpring =
    spring(dampingRatio = 0.5f, stiffness = 300f, visibilityThreshold = Offset.VisibilityThreshold)

/** Touch state of one interactive glass surface: press swell, finger drag, and the running wave. */
@Stable
private class LiquidTouchState(private val scope: CoroutineScope) {
    val press = Animatable(0f)
    private val drag = Animatable(Offset.Zero, Offset.VectorConverter)
    val wave = Animatable(1f)
    var origin by mutableStateOf(Offset.Zero)
        private set
    private var anchor = Offset.Zero
    private var liveDrag by mutableStateOf(Offset.Zero)
    private var dragging by mutableStateOf(false)
    private var dragJob: Job? = null

    val dragOffset: Offset get() = if (dragging) liveDrag else drag.value

    fun down(position: Offset, lift: Boolean) {
        origin = position
        scope.launch {
            wave.snapTo(0f)
            wave.animateTo(1f, tween(GLASS_WAVE_MS, easing = LinearOutSlowInEasing))
        }
        if (!lift) return
        anchor = position
        dragJob?.cancel()
        liveDrag = Offset.Zero
        dragging = true
        scope.launch { press.animateTo(1f, LiftInSpring) }
    }

    fun move(position: Offset) {
        liveDrag = position - anchor
    }

    fun release() {
        val start = liveDrag
        dragJob?.cancel()
        scope.launch { press.animateTo(0f, LiftOutSpring) }
        dragJob = scope.launch {
            drag.snapTo(start)
            dragging = false
            drag.animateTo(Offset.Zero, DragOutSpring)
        }
    }
}

/** Observes (never consumes) touches, so the controls inside keep their own clicks and scrolls. */
private fun Modifier.liquidTouchInput(state: LiquidTouchState, lift: Boolean): Modifier =
    pointerInput(state, lift) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.down(down.position, lift)
            if (!lift) return@awaitEachGesture
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    state.move(change.position)
                }
            } finally {
                state.release()
            }
        }
    }

/** Swell under the finger, rubber-band lean after it, and stretch along the drag. */
private fun GraphicsLayerScope.liquidLift(state: LiquidTouchState) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val p = state.press.value
    val o = state.dragOffset
    val minSide = minOf(w, h)
    val maxSide = maxOf(w, h)
    val liftPx = GLASS_LIFT.toPx()
    val swell = 1f + p * minOf(liftPx / minSide, 4f * liftPx / maxSide)
    val reach = minSide * 0.25f
    translationX = reach * tanh(GLASS_FOLLOW * o.x / reach)
    translationY = reach * tanh(GLASS_FOLLOW * o.y / reach)
    val stretchPx = GLASS_STRETCH.toPx()
    val sx = stretchPx * tanh(abs(o.x) / minSide) / w
    val sy = stretchPx * tanh(abs(o.y) / minSide) / h
    scaleX = swell + sx - 0.5f * sy
    scaleY = swell + sy - 0.5f * sx
}

private const val LIQUID_WAVE_SHADER = """
uniform shader content;
uniform float2 origin;
uniform float radius;
uniform float band;
uniform float amplitude;

half4 main(float2 coord) {
    float2 delta = coord - origin;
    float dist = length(delta);
    float x = (dist - radius) / band;
    if (abs(x) > 2.5 || dist < 0.001) return content.eval(coord);
    float crest = sin(x * 3.14159265) * exp(-x * x);
    return content.eval(coord - (delta / dist) * crest * amplitude);
}
"""

/** One refractive ring that bends what is behind the glass as it runs out from the touch. */
private fun BackdropEffectScope.liquidWave(state: LiquidTouchState) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val t = state.wave.value
    if (t >= 1f) return
    val o = state.origin
    val band = GLASS_WAVE_BAND.toPx()
    val shader = obtainRuntimeShader("RexLiquidWave", LIQUID_WAVE_SHADER)
    shader.setFloatUniform("origin", o.x + padding, o.y + padding)
    shader.setFloatUniform("radius", band + farthestCornerDistance(o, size.width, size.height) * t)
    shader.setFloatUniform("band", band)
    shader.setFloatUniform("amplitude", GLASS_WAVE_AMPLITUDE.toPx() * (1f - t))
    effect(android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content"))
}

private const val RIM_NORMAL_SKSL = """
float2 rimNormal(float2 p, float2 halfSize, float r) {
    float2 c = abs(p) - (halfSize - float2(r));
    if (c.x >= 0.0 || c.y >= 0.0) return sign(p) * normalize(max(c, 0.0) + 0.00001);
    float gx = step(c.y, c.x);
    return sign(p) * float2(gx, 1.0 - gx);
}
"""

private const val LIQUID_RIM_SHADER = """
uniform float2 size;
uniform float radius;
layout(color) uniform half4 color;
uniform float2 light;
uniform float falloff;
uniform float bounce;
""" + RIM_NORMAL_SKSL + """
half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float r = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float d = dot(rimNormal(coord - halfSize, halfSize, r), light);
    float key = pow(max(d, 0.0), falloff);
    float back = pow(max(-d, 0.0), falloff) * bounce;
    return color * (key + back);
}
"""

private fun Outline.cornerRadius(): Float = when (this) {
    is Outline.Rounded -> roundRect.topLeftCornerRadius.x
    is Outline.Rectangle -> 0f
    is Outline.Generic -> error("Liquid glass lighting needs a rounded-rect shape")
}

/**
 * One key light above and to the left of the screen: the rim facing it catches a bright specular
 * line, the far rim only a faint internal reflection ([bounce]) - unlike a symmetric 45° rim, which
 * lights the long edges of a capsule evenly and reads as an outline.
 */
private data class LiquidRimStyle(
    override val color: Color,
    override val blendMode: BlendMode,
    private val bounce: Float,
    private val falloff: Float = 2f,
) : HighlightStyle {
    override fun DrawScope.createShader(shape: Shape, runtimeShaderCache: RuntimeShaderCache): Shader {
        // HighlightNode already applies style.color.alpha via paint.color, so the shader outputs
        // opaque premultiplied color modulated only by the directional rim intensity.
        val opaque = color.copy(alpha = 1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val radius = shape.createOutline(size, layoutDirection, this).cornerRadius()
            val shader = runtimeShaderCache.obtainRuntimeShader("RexLiquidRim", LIQUID_RIM_SHADER)
            shader.setFloatUniform("size", size.width, size.height)
            shader.setFloatUniform("radius", radius)
            shader.setColorUniform("color", opaque.toArgb())
            shader.setFloatUniform("light", RIM_LIGHT.x, RIM_LIGHT.y)
            shader.setFloatUniform("falloff", falloff)
            shader.setFloatUniform("bounce", bounce)
            return shader
        }
        return LinearGradient(
            0f, 0f, size.width, size.height,
            intArrayOf(opaque.toArgb(), Color.Transparent.toArgb(), opaque.copy(alpha = bounce).toArgb()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
}

/** Unit vector toward the key light (y down): from above, a little to the left. */
private val RIM_LIGHT = Offset(-0.5f, -0.866f)

internal val CapsuleShape = RoundedCornerShape(50)
internal val ProminentTopSheenBrush = Brush.verticalGradient(
    0.0f to Color(0x18FFFFFF),
    0.45f to Color.Transparent,
    1.0f to Color.Transparent,
)
internal val ProminentRimBrush = Brush.verticalGradient(
    0.0f to Color(0x4DFFFFFF),
    1.0f to Color(0x0DFFFFFF),
)

private val ChromeRimDark = LiquidRimStyle(
    color = Color.White.copy(alpha = 0.62f),
    blendMode = BlendMode.Plus,
    bounce = 0.32f,
)
private val ChromeRimLight = LiquidRimStyle(
    color = Color.White,
    blendMode = BlendMode.SrcOver,
    bounce = 0.5f,
)

private const val LIQUID_VOLUME_SHADER = """
uniform float2 size;
uniform float radius;
uniform float2 light;
layout(color) uniform half4 lit;
layout(color) uniform half4 caustic;
""" + RIM_NORMAL_SKSL + """
half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float r = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float d = dot(rimNormal(coord - halfSize, halfSize, r), light);
    float key = pow(max(d, 0.0), 2.0);
    float exitLight = pow(max(-d, 0.0), 2.0);
    return half4(lit.rgb * lit.a, lit.a) * key + half4(caustic.rgb * caustic.a, caustic.a) * exitLight;
}
"""

private val GLASS_VOLUME_BAND = 4.dp

private fun volumeGradient(width: Float, height: Float, lit: Color, caustic: Color): LinearGradient =
    LinearGradient(
        0f, 0f, width, height,
        intArrayOf(lit.toArgb(), Color.Transparent.toArgb(), caustic.toArgb()),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )

/**
 * Light passing through the glass's thickness, never shading it: a whisper of glow under the rim
 * facing the key light, and a brighter caustic crescent where that light leaves the glass on the far
 * inner edge - how clear glass reads as a floating lens. No dark bands (those read as an opaque,
 * embossed plate). Place it after a clip to [shape]; [press] (0..1) brightens it while held.
 * API 31+ only (blurred stroke on a hardware canvas).
 */
@Composable
private fun Modifier.glassVolume(shape: Shape, dark: Boolean, press: () -> Float): Modifier {
    // Skia caches the compiled RuntimeEffect; keeping one RuntimeShader per modifier instance
    // avoids reallocating across recompositions or resizes and preserves uniform state so idle
    // frames make zero uniform updates or SkShader snapshots.
    val runtime = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.graphics.RuntimeShader(LIQUID_VOLUME_SHADER)
        } else {
            null
        }
    }
    return this.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val uniformRadius = if (outline is Outline.Rounded && outline.roundRect.isSimple) {
            outline.roundRect.topLeftCornerRadius.x
        } else {
            Float.NaN
        }
        val path = if (outline is Outline.Rectangle || !uniformRadius.isNaN()) {
            null
        } else {
            androidx.compose.ui.graphics.Path().apply { addOutline(outline) }.asAndroidPath()
        }
        val radius = outline.cornerRadius()
        val band = GLASS_VOLUME_BAND.toPx()
        val lit = Color.White.copy(alpha = if (dark) 0.06f else 0.30f)
        val caustic = Color.White.copy(alpha = if (dark) 0.14f else 0.55f)
        val litArgb = lit.toArgb()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = band * 2f
            maskFilter = android.graphics.BlurMaskFilter(band * 1.2f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        var cachedAlpha = caustic.alpha
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtime != null) {
            runtime.setFloatUniform("size", size.width, size.height)
            runtime.setFloatUniform("radius", radius)
            runtime.setFloatUniform("light", RIM_LIGHT.x, RIM_LIGHT.y)
            runtime.setColorUniform("lit", litArgb)
            runtime.setColorUniform("caustic", caustic.toArgb())
            paint.shader = runtime
        } else {
            paint.shader = volumeGradient(size.width, size.height, lit, caustic)
        }
        onDrawBehind {
            val alphaNow = (caustic.alpha * (1f + 0.6f * press())).coerceIn(0f, 1f)
            if (alphaNow != cachedAlpha) {
                cachedAlpha = alphaNow
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtime != null) {
                    runtime.setColorUniform("caustic", caustic.copy(alpha = alphaNow).toArgb())
                    paint.shader = runtime
                } else {
                    paint.shader = volumeGradient(size.width, size.height, lit, caustic.copy(alpha = alphaNow))
                }
            }
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                when {
                    !uniformRadius.isNaN() -> native.drawRoundRect(0f, 0f, size.width, size.height, uniformRadius, uniformRadius, paint)
                    outline is Outline.Rectangle -> native.drawRect(0f, 0f, size.width, size.height, paint)
                    path != null -> native.drawPath(path, paint)
                }
            }
        }
    }
}

/**
 * Liquid Glass orb for controls that sit on an already-frosted sheet (Back, Close, Cancel, Confirm):
 * the same key-lit rim, inner volume, soft floating shadow and [GlassTouch.Lift] physics as floating
 * chrome, over a transparent backdrop - it never samples or blurs what is behind it, so a sheet
 * never stacks glass on glass. API 31+; callers keep a static fallback below that.
 */
@Composable
internal fun Modifier.glassOrb(
    fill: () -> Color,
    shadowColor: Color,
    shadowAlpha: Float,
    lift: Boolean,
): Modifier {
    val dark = Colors.isDark
    val shape = CircleShape
    val touchState = if (lift) {
        val touchScope = rememberCoroutineScope()
        remember(touchScope) { LiquidTouchState(touchScope) }
    } else {
        null
    }
    val clear = rememberCanvasBackdrop {}
    val currentFill = rememberUpdatedState(fill)
    val rim = if (dark) ChromeRimDark else ChromeRimLight
    return this
        .then(if (touchState != null) Modifier.liquidTouchInput(touchState, lift = true) else Modifier)
        .drawBackdrop(
            backdrop = clear,
            shape = { shape },
            effects = {},
            highlight = {
                val p = touchState?.press?.value ?: 0f
                Highlight(
                    width = 0.6.dp,
                    blurRadius = 0.35.dp,
                    alpha = ((if (dark) 0.85f else 0.72f) * (1f + 0.5f * p)).coerceAtMost(1f),
                    style = rim,
                )
            },
            shadow = {
                Shadow(
                    radius = if (dark) 16.dp else 14.dp,
                    offset = DpOffset(0.dp, 5.dp),
                    color = shadowColor,
                    alpha = shadowAlpha,
                )
            },
            innerShadow = { null },
            layerBlock = if (touchState != null) {
                { liquidLift(touchState) }
            } else {
                null
            },
            onDrawSurface = { drawRect(currentFill.value()) },
        )
        .clip(shape)
        .glassVolume(shape, dark) { touchState?.press?.value ?: 0f }
}

/** Active Kyant0 [Backdrop] sampled by floating Liquid Glass controls in the current window. */
internal val LocalGlassBackdrop = compositionLocalOf<Backdrop?> { null }

/**
 * In-window overlay registry hosted by [RexModalSheet] so floating popovers ([GlassDropdownMenu])
 * render inside the same Compose window over the sheet's live [LayerBackdrop] — unlocking real-time
 * Kyant0 blur, curved-edge refraction, chromatic dispersion, and smooth spring open/close morphs.
 */
@Stable
internal class SheetOverlayState {
    internal class Entry(val id: Any, content: @Composable () -> Unit) {
        var content by mutableStateOf(content)
    }

    val entries = mutableStateListOf<Entry>()

    fun put(id: Any, content: @Composable () -> Unit) {
        val existing = entries.firstOrNull { it.id == id }
        if (existing != null) {
            existing.content = content
        } else {
            entries.add(Entry(id, content))
        }
    }

    fun remove(id: Any) {
        entries.removeAll { it.id == id }
    }
}

internal val LocalSheetOverlay = compositionLocalOf<SheetOverlayState?> { null }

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
    var terminalView by mutableStateOf<TerminalView?>(null)
    var terminalCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    var gridVersion by mutableLongStateOf(0L)

    /** Optional snapshot-state reader (e.g. IME insets) observed in lockstep with terminal translationY. */
    var observeTransform: (Density.() -> Unit)? = null

    private val inverseScope = BackdropLayerScope()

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
        withTransform({
            if (layerBlock != null) {
                val pillSize = Size(pillCoords.size.width.toFloat(), pillCoords.size.height.toFloat())
                inverseScope.reset(pillSize, density)
                inverseScope.layerBlock()
                val sx = inverseScope.scaleX
                val sy = inverseScope.scaleY
                if (sx != 0f && sy != 0f && (sx != 1f || sy != 1f)) {
                    scale(scaleX = 1f / sx, scaleY = 1f / sy, pivot = Offset.Zero)
                }
                if (inverseScope.rotationZ != 0f) {
                    rotate(degrees = -inverseScope.rotationZ, pivot = Offset.Zero)
                }
            }
            val offset = termCoords.localPositionOf(pillCoords, Offset.Zero)
            translate(left = -offset.x, top = -offset.y)
        }) {
            drawIntoCanvas { canvas ->
                view.drawGridForBackdrop(canvas.nativeCanvas)
            }
        }
    }
}

/** Reusable [GraphicsLayerScope] for evaluating a glass control's `layerBlock` inverse transform. */
private class BackdropLayerScope : GraphicsLayerScope {
    override var size: Size = Size.Unspecified
    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 1f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = DefaultCameraDistance
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false

    fun reset(size: Size, density: Density) {
        this.size = size
        this.density = density.density
        this.fontScale = density.fontScale
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = DefaultCameraDistance
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
    }
}

@Composable
internal fun rememberTerminalBackdrop(baseColor: Color): TerminalBackdrop {
    val backdrop = remember { TerminalBackdrop(baseColor) }
    SideEffect { backdrop.baseColor = baseColor }
    return backdrop
}

/**
 * Outer-only soft drop shadow for translucent Liquid Glass sheets and alert dialogs.
 * Android's [Modifier.shadow] casts an elevation shadow across the interior with a spot-shadow
 * cutout seam that bleeds through semi-transparent fills on bright backgrounds; clipping out
 * [shape] keeps the frosted interior optically uniform.
 */
internal fun Modifier.outerGlassShadow(
    shape: Shape,
    dark: Boolean,
): Modifier = this then OuterGlassShadowElement(shape, dark)

private data class OuterGlassShadowElement(
    val shape: Shape,
    val dark: Boolean,
) : ModifierNodeElement<OuterGlassShadowNode>() {
    override fun create() = OuterGlassShadowNode(shape, dark)

    override fun update(node: OuterGlassShadowNode) {
        node.update(shape, dark)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "outerGlassShadow"
        properties["shape"] = shape
        properties["dark"] = dark
    }
}

private class OuterGlassShadowNode(
    private var shape: Shape,
    private var dark: Boolean,
) : Modifier.Node(), DrawModifierNode {
    private var lastSize = Size.Unspecified
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastDensity = Float.NaN
    private var lastPaintDark: Boolean? = null
    private var lastPaintDensity = Float.NaN
    private var dirty = true

    private val cachedPath = android.graphics.Path()
    private val cachedPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    private var cachedRounded = false
    private var cachedRx = 0f
    private var cachedRy = 0f
    private var cachedDyPx = 0f

    fun update(shape: Shape, dark: Boolean) {
        if (this.shape != shape || this.dark != dark) {
            this.shape = shape
            this.dark = dark
            dirty = true
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        if (lastPaintDark != dark || lastPaintDensity != density) {
            val radiusPx = (if (dark) 24.dp else 18.dp).toPx()
            cachedDyPx = 6.dp.toPx()
            val shadowColor = if (dark) Color(0x5204060B) else Color(0x1A0E1A16)
            cachedPaint.color = shadowColor.toArgb()
            cachedPaint.maskFilter = android.graphics.BlurMaskFilter(radiusPx, android.graphics.BlurMaskFilter.Blur.NORMAL)
            lastPaintDark = dark
            lastPaintDensity = density
        }
        if (dirty || size != lastSize || layoutDirection != lastLayoutDirection || density != lastDensity) {
            cachedPath.rewind()
            val outline = shape.createOutline(size, layoutDirection, this)
            val rounded = outline as? Outline.Rounded
            val rr = rounded?.roundRect
            val simple = rr != null &&
                rr.topLeftCornerRadius == rr.topRightCornerRadius &&
                rr.topLeftCornerRadius == rr.bottomRightCornerRadius &&
                rr.topLeftCornerRadius == rr.bottomLeftCornerRadius
            cachedRounded = simple
            if (simple) {
                cachedRx = rr.topLeftCornerRadius.x
                cachedRy = rr.topLeftCornerRadius.y
                cachedPath.addRoundRect(0f, 0f, size.width, size.height, cachedRx, cachedRy, android.graphics.Path.Direction.CW)
            } else if (rr != null) {
                cachedPath.addRoundRect(
                    0f,
                    0f,
                    size.width,
                    size.height,
                    floatArrayOf(
                        rr.topLeftCornerRadius.x,
                        rr.topLeftCornerRadius.y,
                        rr.topRightCornerRadius.x,
                        rr.topRightCornerRadius.y,
                        rr.bottomRightCornerRadius.x,
                        rr.bottomRightCornerRadius.y,
                        rr.bottomLeftCornerRadius.x,
                        rr.bottomLeftCornerRadius.y,
                    ),
                    android.graphics.Path.Direction.CW,
                )
            } else {
                cachedPath.set(androidx.compose.ui.graphics.Path().apply { addOutline(outline) }.asAndroidPath())
            }
            lastSize = size
            lastLayoutDirection = layoutDirection
            lastDensity = density
            dirty = false
        }
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.clipOutPath(cachedPath)
            native.translate(0f, cachedDyPx)
            if (cachedRounded) {
                native.drawRoundRect(0f, 0f, size.width, size.height, cachedRx, cachedRy, cachedPaint)
            } else {
                native.drawPath(cachedPath, cachedPaint)
            }
            native.restore()
        }
        drawContent()
    }
}

/** Directional optical rim shared by modal sheets and alert dialogs. */
internal fun glassSheetRimBrush(dark: Boolean): Brush = Brush.linearGradient(
    0.0f to if (dark) Color(0x2EFFFFFF) else Color(0xB3FFFFFF),
    0.45f to if (dark) Color(0x0CFFFFFF) else Color(0x100E1A16),
    1.0f to if (dark) Color(0x18FFFFFF) else Color(0x140E1A16),
)

/** Subtle internal top-to-bottom glass surface sheen for static fallback surfaces. */
internal fun glassSheenBrush(dark: Boolean): Brush = Brush.verticalGradient(
    0.0f to if (dark) Color(0x1CFFFFFF) else Color(0x33FFFFFF),
    0.34f to Color.Transparent,
    0.78f to Color.Transparent,
    1.0f to if (dark) Color(0x10FFFFFF) else Color(0x080E1A16),
)

/**
 * Floating Apple iOS 26 Liquid Glass surface powered by Kyant0's [drawBackdrop]:
 * - Real-time `vibrancy()`, optical `blur()`, SDF curved-glass `lens()` with chromatic
 *   aberration, a key-lit [LiquidRimStyle] `Highlight`, and wide soft outer `Shadow`.
 * - [touch] makes the glass answer a finger: a refractive wave from the touch point, and for
 *   [GlassTouch.Lift] a springy swell that leans after the finger with deeper refraction.
 * - Falls back smoothly on API < 31 with crisp frosted glass and subtle specular rim.
 */
@Composable
internal fun Modifier.liquidGlass(
    shape: Shape = CircleShape,
    elevation: Dp = 16.dp,
    blurRadius: Dp = GLASS_BLUR_RADIUS,
    refractionHeight: Dp = GLASS_REFRACT_HEIGHT,
    refractionAmount: Dp = GLASS_REFRACT_AMOUNT,
    chromaticAberration: Boolean = true,
    surfaceColor: Color? = null,
    touch: GlassTouch = GlassTouch.None,
): Modifier {
    val dark = Colors.isDark
    val lift = touch == GlassTouch.Lift
    val liveBackdrop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocalGlassBackdrop.current else null
    val touchState = if (lift || (touch != GlassTouch.None && liveBackdrop != null)) {
        val touchScope = rememberCoroutineScope()
        remember(touchScope) { LiquidTouchState(touchScope) }
    } else {
        null
    }
    val touchInput = if (touchState != null) Modifier.liquidTouchInput(touchState, lift) else Modifier
    if (liveBackdrop == null) {
        // API 28–30 or popups without a live backdrop: render a crisp high-opacity frosted pill
        // without running GPU blur/lens refraction over a flat solid color.
        val fill = surfaceColor?.takeIf { it.alpha >= 0.90f } ?: Colors.glassFillSolid
        val rim = remember(dark) { glassSheetRimBrush(dark) }
        val sheen = remember(dark) { glassSheenBrush(dark) }
        return this
            .then(touchInput)
            .then(if (lift && touchState != null) Modifier.graphicsLayer { liquidLift(touchState) } else Modifier)
            .then(
                if (elevation > 0.dp) {
                    Modifier.shadow(
                        elevation = maxOf(elevation, 10.dp),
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
            .border(0.5.dp, rim, shape)
    }
    val tint = surfaceColor ?: Colors.glassFill
    val shadowAlpha = if (dark) 0.48f else 0.11f
    val shadowColor = Color.Black
    val highlightStyle: HighlightStyle = if (dark) ChromeRimDark else ChromeRimLight

    val currentTint = rememberUpdatedState(tint)
    return this
        .then(touchInput)
        .drawBackdrop(
            backdrop = liveBackdrop,
            shape = { shape },
            effects = {
                val p = touchState?.press?.value ?: 0f
                vibrancy()
                blur(blurRadius.toPx())
                lens(
                    refractionHeight = refractionHeight.toPx() * (1f + 0.25f * p),
                    refractionAmount = refractionAmount.toPx() * (1f + 0.5f * p),
                    depthEffect = true,
                    chromaticAberration = chromaticAberration,
                )
                if (touchState != null) liquidWave(touchState)
            },
            highlight = {
                val p = touchState?.press?.value ?: 0f
                Highlight(
                    width = 0.6.dp,
                    blurRadius = 0.35.dp,
                    alpha = ((if (dark) 0.85f else 0.72f) * (1f + 0.5f * p)).coerceAtMost(1f),
                    style = highlightStyle,
                )
            },
            shadow = {
                if (elevation > 0.dp) {
                    Shadow(
                        radius = maxOf(elevation, if (dark) 18.dp else 16.dp),
                        offset = DpOffset(0.dp, if (dark) 5.dp else 4.dp),
                        color = shadowColor,
                        alpha = shadowAlpha,
                    )
                } else {
                    null
                }
            },
            innerShadow = { null },
            layerBlock = if (lift && touchState != null) {
                { liquidLift(touchState) }
            } else {
                null
            },
            onDrawSurface = {
                drawRect(currentTint.value)
            },
        )
        .clip(shape)
        .border(0.5.dp, if (dark) Color(0x0DFFFFFF) else Color(0x100E1A16), shape)
        .glassVolume(shape, dark) { touchState?.press?.value ?: 0f }
}

/**
 * Translucent Liquid Glass card surface for grouped lists, settings sections, search bars, and tiles:
 * - Outside modal sheets/dialogs: renders a frosted card with [outerGlassShadow] and directional hairline rim.
 * - Inside modal sheets/dialogs (where cross-window blur is already active behind the sheet): renders a
 *   clean flat frosted card with a whisper-thin hairline so grouped rows sit crisply on glass.
 */
@Composable
internal fun Modifier.glassCard(
    shape: Shape = RoundedCornerShape(Radius.card),
    surfaceColor: Color? = null,
): Modifier {
    val dark = Colors.isDark
    val tint = surfaceColor ?: Colors.cardGlass
    val insideSheet = LocalSheetOverlay.current != null ||
        LocalInAlertDialog.current ||
        LocalModalWindowBlur.current != null
    if (!insideSheet) {
        val rim = remember(dark) { glassSheetRimBrush(dark) }
        return this
            .outerGlassShadow(shape = shape, dark = dark)
            .clip(shape)
            .background(tint)
            .border(0.5.dp, rim, shape)
    }
    val sheetCardFill = surfaceColor ?: Colors.sheetCard
    val borderColor = if (dark) Color(0x0DFFFFFF) else Color(0x0E0E1A16)
    return this
        .clip(shape)
        .background(sheetCardFill)
        .border(0.5.dp, borderColor, shape)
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
 * Applies edge-to-edge layout and Android 12+ system-composited blur behind the enclosing Dialog
 * window. Pass [enabled] from a single [rememberCrossWindowBlurEnabled] call to avoid duplicate
 * listeners.
 */
@Composable
internal fun ApplyWindowBlur(
    enabled: Boolean,
    blurRadius: Dp = 24.dp,
    imeAware: Boolean = false,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }.roundToInt().coerceAtLeast(1)
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null) {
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
            if (params.windowAnimations != 0) {
                params.windowAnimations = 0
                changed = true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (params.fitInsetsTypes != 0) {
                    params.fitInsetsTypes = 0
                    changed = true
                }
                if (params.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                    params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    changed = true
                }
            } else if (params.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                changed = true
            }
            if (changed) window.attributes = params
        }
        onDispose {}
    }
    val softInputMode = dialogSoftInputMode(imeAware)
    LaunchedEffect(view, softInputMode) { applyDialogSoftInputMode(view, softInputMode) }
    DisposableEffect(view, enabled, radiusPx) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val params = window.attributes
            var changed = false
            if (enabled) {
                if (params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND == 0) {
                    params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    changed = true
                }
                if (params.blurBehindRadius != radiusPx) {
                    params.blurBehindRadius = radiusPx
                    changed = true
                }
            } else if (params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0) {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                changed = true
            }
            if (changed) window.attributes = params
        }
        onDispose {}
    }
}

// ---- Non-Material Apple Liquid Glass Controls ------------------------------------------------

/** Apple-style translucent capsule toggle replacing Material Switch. */
@Composable
internal fun GlassSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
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
    var dragging by remember { mutableStateOf(false) }
    val thumbSize = 26.dp
    val density = LocalDensity.current
    val thumbPx = with(density) { thumbSize.toPx() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val thumbScaleX by animateFloatAsState(
        targetValue = if (dragging) 1.18f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 480f),
        label = "glassSliderThumbX",
    )
    val thumbScaleY by animateFloatAsState(
        targetValue = if (dragging) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 480f),
        label = "glassSliderThumbY",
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
            .pointerInput(valueRange, steps, isRtl) {
                detectTapGestures { offset -> currentOnChange(valueForX(offset.x)) }
            }
            .pointerInput(valueRange, steps, isRtl) {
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
                    .clip(CircleShape)
                    .background(Colors.accent),
            )
        }
        // Luminous tactile liquid thumb
        val offsetPx = ((trackWidthPx - thumbPx).coerceAtLeast(0f) * fraction).roundToInt()
        Box(
            Modifier
                .offset { IntOffset(offsetPx, 0) }
                .graphicsLayer {
                    scaleX = thumbScaleX
                    scaleY = thumbScaleY
                }
                .size(thumbSize)
                .shadow(
                    elevation = if (dragging) 10.dp else 6.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Colors.shadow,
                    spotColor = Colors.shadow,
                )
                .clip(CircleShape)
                .background(Color.White)
                .border(0.5.dp, if (Colors.isDark) Color(0x20FFFFFF) else Color(0x140E1A16), CircleShape),
        )
    }
}

/** Apple-style circular selection badge replacing Material Checkbox & RadioButton. */
@Composable
internal fun GlassSelectionCircle(
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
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

/**
 * Apple iOS 26 floating Liquid Glass popover menu replacing Material DropdownMenu.
 * - Inside [RexModalSheet]: renders in-window over the sheet's live [LayerBackdrop] with real-time
 *   Kyant0 blur, curved-edge lens refraction, chromatic dispersion, and a bouncy liquid droplet
 *   bloom/contract animation anchored directly to the trigger control.
 * - Outside sheets: falls back cleanly to a Compose [Popup] with frosted glass styling.
 */
@Composable
internal fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    alignment: Alignment = Alignment.TopEnd,
    minWidth: Dp = 164.dp,
    maxWidth: Dp = 248.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val overlay = LocalSheetOverlay.current
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentContent by rememberUpdatedState(content)
    val currentAlignment by rememberUpdatedState(alignment)
    val currentMinWidth by rememberUpdatedState(minWidth)
    val currentMaxWidth by rememberUpdatedState(maxWidth)
    val currentExpanded by rememberUpdatedState(expanded)

    if (overlay != null) {
        val anchorRef = remember { arrayOfNulls<Rect>(1) }
        var mounted by remember { mutableStateOf(expanded) }
        var liveAnchor by remember { mutableStateOf<Rect?>(null) }

        // Capture the parent anchor Box's coordinates in the enclosing window root without triggering
        // recomposition while closed during scrolling; publish to snapshot state only while mounted
        // so rotation, window resize, or IME animations reposition open popovers immediately.
        Box(
            Modifier.onGloballyPositioned { coords ->
                val rect = coords.parentLayoutCoordinates?.boundsInRoot()
                anchorRef[0] = rect
                if (mounted && liveAnchor != rect) liveAnchor = rect
            },
        )
        val entryId = remember { Any() }
        val scale = remember { Animatable(0.36f) }
        val alpha = remember { Animatable(0f) }
        val shiftY = remember { Animatable(-12f) }

        LaunchedEffect(expanded) {
            if (expanded) {
                liveAnchor = anchorRef[0]
                mounted = true
                scale.snapTo(0.36f)
                alpha.snapTo(0f)
                shiftY.snapTo(-12f)
                launch {
                    scale.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
                    )
                }
                launch {
                    alpha.animateTo(1f, tween(durationMillis = 130))
                }
                launch {
                    shiftY.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(dampingRatio = 0.76f, stiffness = 380f),
                    )
                }
            } else if (mounted) {
                val j1 = launch { scale.animateTo(0.58f, tween(durationMillis = 130)) }
                val j2 = launch { alpha.animateTo(0f, tween(durationMillis = 110)) }
                val j3 = launch { shiftY.animateTo(-8f, tween(durationMillis = 130)) }
                j1.join()
                j2.join()
                j3.join()
                mounted = false
            }
        }

        BackHandler(enabled = mounted) { if (currentExpanded) currentOnDismiss() }

        DisposableEffect(overlay, entryId, mounted) {
            if (mounted) {
                overlay.put(entryId) {
                    LiveGlassPopoverOverlay(
                        anchor = { liveAnchor ?: anchorRef[0] },
                        alignment = currentAlignment,
                        minWidth = currentMinWidth,
                        maxWidth = currentMaxWidth,
                        interactive = currentExpanded,
                        scale = { scale.value },
                        alpha = { alpha.value },
                        shiftYDp = { shiftY.value },
                        onDismiss = { currentOnDismiss() },
                        content = { currentContent() },
                    )
                }
                onDispose { overlay.remove(entryId) }
            } else {
                onDispose {}
            }
        }
        return
    }

    if (!expanded) return
    Popup(
        alignment = alignment,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true),
    ) {
        val scale = remember { Animatable(0.42f) }
        val alpha = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            launch { scale.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 360f)) }
            launch { alpha.animateTo(1f, tween(durationMillis = 130)) }
        }
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val alignStart = alignment == Alignment.TopStart ||
                alignment == Alignment.CenterStart ||
                alignment == Alignment.BottomStart
        val alignLeft = if (alignStart) !isRtl else isRtl
        val origin = if (alignLeft) TransformOrigin(0f, 0f) else TransformOrigin(1f, 0f)
        CompositionLocalProvider(LocalGlassBackdrop provides null) {
            Box(
                Modifier
                    .padding(14.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                        this.alpha = alpha.value
                        transformOrigin = origin
                    },
            ) {
                Column(
                    Modifier
                        .widthIn(min = minWidth, max = maxWidth)
                        .liquidGlass(shape = RoundedCornerShape(22.dp), elevation = 18.dp)
                        .padding(vertical = 6.dp),
                    content = content,
                )
            }
        }
    }
}

internal data class PopoverPlacement(
    val x: Int,
    val y: Int,
    val opensUp: Boolean,
    val alignLeft: Boolean,
) {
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
            alignStart: Boolean,
            isRtl: Boolean,
        ): PopoverPlacement {
            val alignLeft = if (alignStart) !isRtl else isRtl
            val maxRightX = maxOf(safeLeft, rootWidth - safeRightInset - menuWidth)
            val maxBottom = (rootHeight - safeBottomInset).coerceAtLeast(safeTop)
            val maxY = maxOf(safeTop, maxBottom - menuHeight)
            if (anchorLeft == null || anchorTop == null || anchorRight == null || anchorBottom == null) {
                return PopoverPlacement(x = safeLeft, y = safeTop, opensUp = false, alignLeft = alignLeft)
            }
            val rawX = if (alignLeft) anchorLeft.roundToInt() else (anchorRight - menuWidth).roundToInt()
            val x = rawX.coerceIn(safeLeft, maxRightX)
            val anchorTopPx = anchorTop.roundToInt()
            val anchorBottomPx = anchorBottom.roundToInt()
            val fitsBelow = anchorTopPx + menuHeight <= maxBottom
            val opensUp = if (fitsBelow) {
                false
            } else {
                val spaceBelow = maxBottom - anchorTopPx
                val spaceAbove = anchorBottomPx - safeTop
                spaceAbove >= spaceBelow
            }
            val rawY = if (opensUp) anchorBottomPx - menuHeight else anchorTopPx
            val y = rawY.coerceIn(safeTop, maxY)
            return PopoverPlacement(x = x, y = y, opensUp = opensUp, alignLeft = alignLeft)
        }
    }
}

@Composable
private fun LiveGlassPopoverOverlay(
    anchor: () -> Rect?,
    alignment: Alignment,
    minWidth: Dp,
    maxWidth: Dp,
    interactive: Boolean,
    scale: () -> Float,
    alpha: () -> Float,
    shiftYDp: () -> Float,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = Colors.isDark
    val dismissInteraction = remember { MutableInteractionSource() }
    val systemBars = WindowInsets.systemBars
    val displayCutout = WindowInsets.displayCutout
    val statusBars = WindowInsets.statusBars
    val navigationBars = WindowInsets.navigationBars
    val ime = WindowInsets.ime
    val popoverTint = Colors.glassPopover
    val menuShape = RoundedCornerShape(22.dp)
    val alignStart = alignment == Alignment.TopStart ||
            alignment == Alignment.CenterStart ||
            alignment == Alignment.BottomStart
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Box(
        Modifier
            .fillMaxSize()
            .blockPointersWhen(!interactive)
            .then(
                if (interactive) {
                    Modifier.clickable(
                        interactionSource = dismissInteraction,
                        indication = null,
                        onClick = onDismiss,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Layout(
            content = {
                Column(
                    Modifier
                        .widthIn(min = minWidth, max = maxWidth)
                        .liquidGlass(
                            shape = menuShape,
                            elevation = if (dark) 22.dp else 20.dp,
                            blurRadius = 10.dp,
                            refractionHeight = 16.dp,
                            refractionAmount = 32.dp,
                            chromaticAberration = true,
                            surfaceColor = popoverTint,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .padding(vertical = 6.dp),
                    content = content,
                )
            },
            modifier = Modifier.fillMaxSize(),
        ) { measurables, boxConstraints ->
            val marginPx = 12.dp.roundToPx()
            val safeLeftPx = maxOf(
                systemBars.getLeft(this, layoutDirection),
                displayCutout.getLeft(this, layoutDirection),
            ) + marginPx
            val safeRightInsetPx = maxOf(
                systemBars.getRight(this, layoutDirection),
                displayCutout.getRight(this, layoutDirection),
            ) + marginPx
            val safeTopPx = maxOf(
                statusBars.getTop(this),
                displayCutout.getTop(this),
            ) + marginPx
            val safeBottomInsetPx = maxOf(
                navigationBars.getBottom(this),
                ime.getBottom(this),
            ) + marginPx
            val rootW = boxConstraints.maxWidth
            val rootH = boxConstraints.maxHeight
            val maxBottomPx = (rootH - safeBottomInsetPx).coerceAtLeast(safeTopPx)
            val loose = boxConstraints.copy(
                minWidth = 0,
                minHeight = 0,
                maxWidth = (rootW - safeLeftPx - safeRightInsetPx).coerceAtLeast(0),
                maxHeight = (maxBottomPx - safeTopPx).coerceAtLeast(0),
            )
            val placeable = measurables.first().measure(loose)
            val anchorRect = anchor()
            val placement = PopoverPlacement.compute(
                anchorLeft = anchorRect?.left,
                anchorTop = anchorRect?.top,
                anchorRight = anchorRect?.right,
                anchorBottom = anchorRect?.bottom,
                menuWidth = placeable.width,
                menuHeight = placeable.height,
                rootWidth = rootW,
                rootHeight = rootH,
                safeLeft = safeLeftPx,
                safeTop = safeTopPx,
                safeRightInset = safeRightInsetPx,
                safeBottomInset = safeBottomInsetPx,
                alignStart = alignStart,
                isRtl = isRtl,
            )
            val origin = TransformOrigin(
                pivotFractionX = if (placement.alignLeft) 0.12f else 0.88f,
                pivotFractionY = if (placement.opensUp) 0.92f else 0.08f,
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
            val textColor by animateColorAsState(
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
                    androidx.compose.material3.Text(
                        title,
                        color = textColor,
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

private enum class DialogButtonRole { None, Dismiss, Confirm, Destructive }

private val LocalDialogButtonRole = compositionLocalOf { DialogButtonRole.None }

/** True inside [RexAlertDialog] so shared [Field] switches to a recessed tonal capsule well. */
internal val LocalInAlertDialog = compositionLocalOf { false }

/**
 * Apple iOS 26 capsule button:
 * - Inside [RexAlertDialog]: full-width `48.dp` concentric capsule — solid [Colors.accentFill]
 *   (or [Colors.dangerFill] when destructive) with white [Colors.onAccent] ink for confirm,
 *   muted translucent accent ghost when disabled, and quiet [Colors.key] tonal pill for dismiss.
 * - Standalone (`DialogButtonRole.None`): tactile capsule action with damped spring press scale.
 */
@Composable
internal fun GlassTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val role = LocalDialogButtonRole.current
    val shape = CapsuleShape
    val interaction = remember { MutableInteractionSource() }
    if (role == DialogButtonRole.None) {
        Box(
            modifier
                .then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.95f) else Modifier)
                .heightIn(min = 48.dp)
                .clip(shape)
                .clickable(
                    interactionSource = interaction,
                    indication = GlassPressIndication,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
        return
    }
    val dark = Colors.isDark
    val isConfirm = role == DialogButtonRole.Confirm
    val isDestructive = role == DialogButtonRole.Destructive
    val isProminent = (isConfirm || isDestructive) && enabled
    val accentBase = if (isDestructive) Colors.danger else Colors.accent
    val solidFill = if (isDestructive) Colors.dangerFill else Colors.accentFill
    val pillFill = when {
        isProminent -> solidFill
        isConfirm || isDestructive -> accentBase.copy(alpha = if (dark) 0.16f else 0.11f)
        !enabled -> Colors.key.copy(alpha = Colors.key.alpha * 0.55f)
        else -> Colors.key
    }
    val contentTint = when {
        isProminent -> Colors.onAccent
        isConfirm || isDestructive -> accentBase.copy(alpha = if (dark) 0.48f else 0.45f)
        !enabled -> Colors.muted.copy(alpha = 0.6f)
        else -> Colors.ink
    }
    Box(
        modifier
            .then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.96f) else Modifier)
            .fillMaxWidth()
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .then(
                if (isProminent) {
                    Modifier.shadow(
                        elevation = if (dark) 10.dp else 8.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = accentBase.copy(alpha = if (dark) 0.42f else 0.28f),
                        spotColor = accentBase.copy(alpha = if (dark) 0.42f else 0.28f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(pillFill)
            .then(
                if (isProminent) {
                    Modifier.background(ProminentTopSheenBrush)
                } else {
                    Modifier
                },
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
        CompositionLocalProvider(
            LocalContentColor provides contentTint,
            LocalTextStyle provides LocalTextStyle.current.copy(
                color = contentTint,
                fontWeight = if (isConfirm || isDestructive) FontWeight.SemiBold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
        ) {
            content()
        }
    }
}

/** Non-null inside an enclosing [RexModalWindow]; value is whether cross-window blur is active. */
internal val LocalModalWindowBlur = compositionLocalOf<Boolean?> { null }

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
        // Compose's Dialog.SideEffect calls DialogWrapper.updateParameters() on every recomposition
        // and resets softInputMode; keep this directly in Dialog's scope so it cannot be skipped.
        SideEffect { applyDialogSoftInputMode(view, softInputMode) }
        SystemBarAppearance(systemBarsDark)
        val blurActive = rememberCrossWindowBlurEnabled()
        ApplyWindowBlur(
            enabled = blurActive,
            blurRadius = blurRadius,
            imeAware = imeAware,
        )
        CompositionLocalProvider(LocalModalWindowBlur provides blurActive) {
            content()
        }
    }
}

/** Reuses an enclosing [RexModalWindow] if present, otherwise opens one for [content]. */
@Composable
internal fun HostedModalWindow(
    onDismissRequest: () -> Unit,
    blurRadius: Dp = 32.dp,
    imeAware: Boolean = false,
    systemBarsDark: Boolean = LocalWindowSystemBarsDark.current,
    content: @Composable (blurActive: Boolean) -> Unit,
) {
    val hostedBlur = LocalModalWindowBlur.current
    if (hostedBlur != null) {
        content(hostedBlur)
    } else {
        RexModalWindow(
            onDismissRequest = onDismissRequest,
            blurRadius = blurRadius,
            imeAware = imeAware,
            systemBarsDark = systemBarsDark,
        ) {
            content(LocalModalWindowBlur.current == true)
        }
    }
}

/**
 * Unified non-Material Apple iOS 26 Liquid Glass alert dialog:
 * - Edge-to-edge full-screen raw [Dialog] with 32 dp cross-window blur behind a light translucent
 *   scrim (no platform black dim or landscape status-bar strips).
 * - Concentric corners (`14 dp` inset + `24 dp` capsule radius = `38 dp`), razor-thin optical rim,
 *   gentle overshoot spring entrance (`0.92 -> 1.0`), centered title and scrollable body, and
 *   equal-width 50/50 `48 dp` full-capsule buttons (no glass-on-glass double borders).
 */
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

@Composable
internal fun RexAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    destructive: Boolean = false,
    imeAware: Boolean = false,
) {
    val shape = RoundedCornerShape(Radius.dialog)
    val scale = remember { Animatable(0.93f) }
    val alpha = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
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

    HostedModalWindow(onDismissRequest = ::dismissAnimated, blurRadius = 32.dp, imeAware = imeAware) { blurActive ->
        val dark = Colors.isDark
        val fill = if (blurActive) Colors.glassAlert else Colors.glassSheetOpaque
        val rim = remember(dark) { glassSheetRimBrush(dark) }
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
                    .outerGlassShadow(shape = shape, dark = dark)
                    .clip(shape)
                    .background(fill)
                    .border(0.5.dp, rim, shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(start = 14.dp, end = 14.dp, top = 23.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (title != null) {
                    CompositionLocalProvider(
                        LocalContentColor provides Colors.ink,
                        LocalTextStyle provides TextStyle(
                            color = Colors.ink,
                            fontSize = TextStyles.body,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        ),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) { title() }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (text != null) {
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
                        ) { text() }
                    }
                    Spacer(Modifier.height(20.dp))
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (dismissButton != null) {
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            CompositionLocalProvider(LocalDialogButtonRole provides DialogButtonRole.Dismiss) {
                                dismissButton()
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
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
