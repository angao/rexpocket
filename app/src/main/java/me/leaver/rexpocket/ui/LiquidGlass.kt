package me.leaver.rexpocket.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withSave
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.RuntimeShaderCache
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Non-Material Apple iOS 26 Liquid Glass rendering & controls powered by Kyant0's `backdrop`
 * engine (`io.github.kyant0:backdrop`):
 * - Real-time `drawBackdrop` pipeline with Apple `vibrancy()`, Gaussian
 *   `blur()`, physical SDF curved-glass `lens()` refraction + RGB chromatic aberration, AGSL
 *   angle-lit `Highlight`, and soft outer `Shadow`.
 * - Pure Compose screens (Home, Tab Grid) use `rememberLayerBackdrop` + `Modifier.layerBackdrop`.
 * - Live native [TerminalView] uses [TerminalBackdrop], which replays [TerminalView]'s existing
 *   hardware `RenderNode` directly into Kyant0's `drawBackdrop` without wrapping `AndroidView` in
 *   an offscreen `GraphicsLayer` — preserving native 120Hz cursor style and 530ms cursor blinking.
 * - Sheets and dialogs use system cross-window `FLAG_BLUR_BEHIND` with edge-to-edge windows.
 */

private val GLASS_BLUR_RADIUS = 4.5.dp
private val GLASS_REFRACT_HEIGHT = 14.dp
private val GLASS_REFRACT_AMOUNT = 26.dp

internal val GLASS_PRESS_SPRING = spring<Float>(dampingRatio = 0.65f, stiffness = 480f)

/** Consumes taps without attaching clickable semantics (avoids bogus TalkBack actions on cards). */
internal fun Modifier.consumeTaps(): Modifier = pointerInput(Unit) { detectTapGestures {} }

/** Subtle gel-like spring press scale (inspired by Apple iOS 26 tactile glass controls). */
internal fun Modifier.glassPressScale(interactionSource: InteractionSource, pressedScale: Float = 0.96f): Modifier =
    this then GlassPressScaleElement(interactionSource, pressedScale)

private data class GlassPressScaleElement(val interactionSource: InteractionSource, val pressedScale: Float) :
    ModifierNodeElement<GlassPressScaleNode>() {
    override fun create() = GlassPressScaleNode(interactionSource, pressedScale)
    override fun update(node: GlassPressScaleNode) = node.update(interactionSource, pressedScale)
    override fun InspectorInfo.inspectableProperties() {
        name = "glassPressScale"
        properties["pressedScale"] = pressedScale
    }
}

private class GlassPressScaleNode(private var interactionSource: InteractionSource, private var pressedScale: Float) :
    Modifier.Node(),
    LayoutModifierNode {
    override val shouldAutoInvalidate: Boolean = false
    private val scale = Animatable(1f)
    private var pressCount = 0
    private var collectJob: Job? = null
    private var animJob: Job? = null

    override fun onAttach() {
        pressCount = 0
        startCollecting(resetScale = true)
    }

    fun update(interactionSource: InteractionSource, pressedScale: Float) {
        val sourceChanged = this.interactionSource != interactionSource
        val scaleChanged = this.pressedScale != pressedScale
        this.interactionSource = interactionSource
        this.pressedScale = pressedScale
        if (sourceChanged && isAttached) {
            pressCount = 0
            startCollecting(resetScale = false)
            animateTarget()
        } else if (scaleChanged && isAttached && pressCount > 0) {
            animateTarget()
        }
    }

    private fun startCollecting(resetScale: Boolean) {
        collectJob?.cancel()
        collectJob = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (resetScale) scale.snapTo(1f)
            interactionSource.interactions.collect { interaction ->
                val wasPressed = pressCount > 0
                when (interaction) {
                    is PressInteraction.Press -> pressCount++

                    is PressInteraction.Release, is PressInteraction.Cancel ->
                        pressCount =
                            (pressCount - 1).coerceAtLeast(0)
                }
                if ((pressCount > 0) != wasPressed) animateTarget()
            }
        }
    }

    private fun animateTarget() {
        val target = if (pressCount > 0) pressedScale else 1f
        animJob?.cancel()
        animJob = coroutineScope.launch { scale.animateTo(target, GLASS_PRESS_SPRING) }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val s = scale.value
                scaleX = s
                scaleY = s
            }
        }
    }
}

/**
 * Liquid Glass press light replacing Material's ink ripple: a clean luminous bloom lights the glass
 * under the finger while one soft light wave runs out from the touch point and fades smoothly.
 * Zero dark/black troughs so holding never looks muddy. Drawn beneath content so glyphs stay crisp.
 */
internal object GlassPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = GlassPressNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private const val GLASS_WAVE_MS = 560

private class GlassPressNode(private val interactionSource: InteractionSource) :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {
    private val glow = Animatable(0f)
    private val wave = Animatable(1f)
    private var origin = Offset.Zero
    private var cachedGlowBrush: Brush? = null
    private var cachedGlowOrigin = Offset.Unspecified
    private var cachedGlowRadius = -1f
    private var cachedGlowDark = false
    private var cachedGlowInk = Color.Unspecified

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
            val reach = farthestCornerDistance(origin, size.width, size.height).coerceAtLeast(1f)
            val glowBrush = if (g > 0.002f) {
                val radius = minOf(reach * 0.85f, (if (palette.dark) 84.dp else 76.dp).toPx())
                val ink = palette.ink
                if (cachedGlowBrush == null ||
                    cachedGlowOrigin != origin ||
                    cachedGlowRadius != radius ||
                    cachedGlowDark != palette.dark ||
                    cachedGlowInk != ink
                ) {
                    cachedGlowBrush = if (palette.dark) {
                        Brush.radialGradient(
                            0f to ink.copy(alpha = 0.22f),
                            0.45f to ink.copy(alpha = 0.07f),
                            1f to ink.copy(alpha = 0f),
                            center = origin,
                            radius = radius,
                        )
                    } else {
                        Brush.radialGradient(
                            0f to Color.White.copy(alpha = 0.58f),
                            0.5f to Color.White.copy(alpha = 0.18f),
                            1f to Color.White.copy(alpha = 0f),
                            center = origin,
                            radius = radius,
                        )
                    }
                    cachedGlowOrigin = origin
                    cachedGlowRadius = radius
                    cachedGlowDark = palette.dark
                    cachedGlowInk = ink
                }
                cachedGlowBrush
            } else {
                null
            }
            drawLiquidPressLight(origin, reach, g, w, palette, glowBrush)
        }
        drawContent()
    }
}

private fun DrawScope.drawLiquidPressLight(
    origin: Offset,
    reach: Float,
    glow: Float,
    wave: Float,
    palette: Palette,
    glowBrush: Brush?,
) {
    val dark = palette.dark
    val darkLight = palette.ink
    val clearLight = darkLight.copy(alpha = 0f)
    val clearWhite = Color.White.copy(alpha = 0f)
    if (glow > 0.002f && glowBrush != null) {
        if (dark) {
            drawRect(darkLight.copy(alpha = 0.055f * glow), blendMode = BlendMode.Plus)
            drawRect(glowBrush, alpha = glow, blendMode = BlendMode.Plus)
        } else {
            // Soft mist-sage glass wash + crisp white specular under the finger.
            drawRect(palette.muted.copy(alpha = 0.06f * glow))
            drawRect(glowBrush, alpha = glow)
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
    val wave = Animatable(1f)
    var origin by mutableStateOf(Offset.Zero)
        private set
    var dragOffset by mutableStateOf(Offset.Zero)
        private set
    private var anchor = Offset.Zero
    private var waveJob: Job? = null
    private var pressJob: Job? = null
    private var dragJob: Job? = null

    fun down(position: Offset, lift: Boolean, animateWave: Boolean) {
        origin = position
        if (animateWave) {
            waveJob?.cancel()
            waveJob = scope.launch {
                wave.snapTo(0f)
                wave.animateTo(1f, tween(GLASS_WAVE_MS, easing = LinearOutSlowInEasing))
            }
        }
        if (!lift) return
        anchor = position
        dragJob?.cancel()
        dragJob = null
        dragOffset = Offset.Zero
        pressJob?.cancel()
        pressJob = scope.launch { press.animateTo(1f, LiftInSpring) }
    }

    fun move(position: Offset) {
        dragOffset = position - anchor
    }

    fun release() {
        pressJob?.cancel()
        pressJob = scope.launch { press.animateTo(0f, LiftOutSpring) }
        val start = dragOffset
        dragJob?.cancel()
        if (start == Offset.Zero) {
            dragJob = null
            return
        }
        dragJob = scope.launch {
            animate(
                typeConverter = Offset.VectorConverter,
                initialValue = start,
                targetValue = Offset.Zero,
                animationSpec = DragOutSpring,
            ) { value, _ -> dragOffset = value }
        }
    }
}

/** Observes (never consumes) touches, so the controls inside keep their own clicks and scrolls. */
private fun Modifier.liquidTouchInput(
    state: LiquidTouchState,
    enabled: Boolean,
    lift: Boolean,
    animateWave: Boolean,
): Modifier = pointerInput(state, enabled, lift, animateWave) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        state.down(down.position, lift, animateWave)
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
    val p = state.press.value
    val o = state.dragOffset
    if (p == 0f && o == Offset.Zero) return
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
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
    val t = state.wave.value
    if (t >= 1f) return
    val o = state.origin
    val band = GLASS_WAVE_BAND.toPx()
    runtimeShaderEffect("RexLiquidWave", LIQUID_WAVE_SHADER, "content") {
        setFloatUniform("origin", o.x + padding, o.y + padding)
        setFloatUniform("radius", band + farthestCornerDistance(o, size.width, size.height) * t)
        setFloatUniform("band", band)
        setFloatUniform("amplitude", GLASS_WAVE_AMPLITUDE.toPx() * (1f - t))
    }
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
uniform float bounce;
""" + RIM_NORMAL_SKSL + """
half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float r = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float d = dot(rimNormal(coord - halfSize, halfSize, r), light);
    float key = pow(max(d, 0.0), 2.0);
    float back = pow(max(-d, 0.0), 2.0) * bounce;
    return color * (key + back);
}
"""

private fun Outline.cornerRadius(): Float = when (this) {
    is Outline.Rounded -> roundRect.topLeftCornerRadius.x
    is Outline.Rectangle -> 0f
    is Outline.Generic -> error("Liquid glass lighting needs a rounded-rect shape")
}

private fun configureRimShader(
    shader: RuntimeShader,
    width: Float,
    height: Float,
    radius: Float,
    color: Color,
    bounce: Float,
) {
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform("radius", radius)
    shader.setColorUniform("color", color.copy(alpha = 1f))
    shader.setFloatUniform("light", RIM_LIGHT.x, RIM_LIGHT.y)
    shader.setFloatUniform("bounce", bounce)
}

private fun configureRimShader(
    shader: android.graphics.RuntimeShader,
    width: Float,
    height: Float,
    radius: Float,
    color: Color,
    bounce: Float,
) {
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform("radius", radius)
    shader.setColorUniform("color", color.copy(alpha = 1f).toArgb())
    shader.setFloatUniform("light", RIM_LIGHT.x, RIM_LIGHT.y)
    shader.setFloatUniform("bounce", bounce)
}

private fun glassRimHighlightAlpha(dark: Boolean, press: Float): Float =
    ((if (dark) 0.68f else 0.72f) * (1f + 0.5f * press)).coerceAtMost(1f)

/**
 * One key light above and to the left of the screen: the rim facing it catches a bright specular
 * line, the far rim only a faint internal reflection ([bounce]) - unlike a symmetric 45° rim, which
 * lights the long edges of a capsule evenly and reads as an outline.
 */
private data class LiquidRimStyle(override val color: Color, override val blendMode: BlendMode, val bounce: Float) :
    HighlightStyle {
    override fun DrawScope.createShader(shape: Shape, runtimeShaderCache: RuntimeShaderCache): RuntimeShader {
        // HighlightNode already applies style.color.alpha via paint.color, so the shader outputs
        // opaque premultiplied color modulated only by the directional rim intensity.
        val radius = shape.createOutline(size, layoutDirection, this).cornerRadius()
        val shader = runtimeShaderCache.obtainRuntimeShader("RexLiquidRim", LIQUID_RIM_SHADER)
        configureRimShader(shader, size.width, size.height, radius, color, bounce)
        return shader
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

private val ChromeRimDark = LiquidRimStyle(
    color = Color.White.copy(alpha = 0.36f),
    blendMode = BlendMode.Plus,
    bounce = 0.22f,
)
private val ChromeRimLight = LiquidRimStyle(
    color = Color.White,
    blendMode = BlendMode.SrcOver,
    bounce = 0.5f,
)

private const val LIQUID_VOLUME_SHADER = """
uniform float2 size;
uniform float radius;
uniform float band;
uniform float2 light;
layout(color) uniform half4 lit;
layout(color) uniform half4 caustic;
""" + RIM_NORMAL_SKSL + """
half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 p = coord - halfSize;
    float r = min(radius, min(halfSize.x, halfSize.y));
    float2 q = abs(p) - (halfSize - float2(r));
    float depth = -(length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r);
    float width = band * 2.4;
    if (depth <= 0.0 || depth >= width) return half4(0.0);
    float t = 1.0 - depth / width;
    float edge = t * t * (3.0 - 2.0 * t);
    float nr = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float d = dot(rimNormal(p, halfSize, nr), light);
    float key = pow(max(d, 0.0), 2.0);
    float exitLight = pow(max(-d, 0.0), 2.0);
    half4 tint = half4(lit.rgb * lit.a, lit.a) * key + half4(caustic.rgb * caustic.a, caustic.a) * exitLight;
    return tint * edge;
}
"""

private val GLASS_VOLUME_BAND = 4.dp

/**
 * Light passing through the glass's thickness, never shading it: a whisper of glow under the rim
 * facing the key light, and a brighter caustic crescent where that light leaves the glass on the far
 * inner edge - how clear glass reads as a floating lens. No dark bands (those read as an opaque,
 * embossed plate). Place it after a clip to [shape]; [press] (0..1) brightens it while held.
 */
@Composable
private fun Modifier.glassVolume(
    shape: Shape,
    dark: Boolean,
    enabled: () -> Boolean = { true },
    press: () -> Float,
): Modifier {
    // Skia caches the compiled RuntimeEffect; keeping one RuntimeShader per modifier instance
    // avoids reallocating across recompositions or resizes and preserves uniform state so idle
    // frames make zero uniform updates or SkShader snapshots.
    val runtime = remember { android.graphics.RuntimeShader(LIQUID_VOLUME_SHADER) }
    val currentEnabled = rememberUpdatedState(enabled)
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
        val lit = Color.White.copy(alpha = if (dark) 0.03f else 0.30f)
        val caustic = Color.White.copy(alpha = if (dark) 0.06f else 0.55f)
        val litArgb = lit.toArgb()
        // Analytical SDF falloff inside the shader avoids BlurMaskFilter offscreen mask allocations;
        // stroking only the outer rim band keeps wide capsules from shading interior pixels.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = band * 4.8f
        }
        var cachedAlpha = caustic.alpha
        runtime.setFloatUniform("size", size.width, size.height)
        runtime.setFloatUniform("radius", radius)
        runtime.setFloatUniform("band", band)
        runtime.setFloatUniform("light", RIM_LIGHT.x, RIM_LIGHT.y)
        runtime.setColorUniform("lit", litArgb)
        runtime.setColorUniform("caustic", caustic.toArgb())
        paint.shader = runtime
        onDrawBehind {
            if (!currentEnabled.value()) return@onDrawBehind
            val alphaNow = (caustic.alpha * (1f + 0.6f * press())).coerceIn(0f, 1f)
            if (alphaNow != cachedAlpha) {
                cachedAlpha = alphaNow
                runtime.setColorUniform("caustic", caustic.copy(alpha = alphaNow).toArgb())
                paint.shader = runtime
            }
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                when {
                    !uniformRadius.isNaN() -> native.drawRoundRect(
                        0f,
                        0f,
                        size.width,
                        size.height,
                        uniformRadius,
                        uniformRadius,
                        paint,
                    )

                    outline is Outline.Rectangle -> native.drawRect(0f, 0f, size.width, size.height, paint)

                    path != null -> native.drawPath(path, paint)
                }
            }
        }
    }
}

@Composable
private fun rememberLiquidTouchState(): LiquidTouchState {
    val scope = rememberCoroutineScope()
    return remember(scope) { LiquidTouchState(scope) }
}

/**
 * Liquid Glass control surface for buttons sitting on an already-frosted sheet or dialog (Back,
 * Close, Cancel, Confirm, primary actions): the same key-lit rim, inner volume, soft floating
 * shadow and [GlassTouch.Lift] physics as floating chrome, drawn directly without [drawBackdrop]
 * or `emptyBackdrop` so it never allocates extra offscreen backdrop layers or stacks glass on glass.
 */
@Composable
internal fun Modifier.glassOrb(
    fill: () -> Color,
    shadowColor: Color,
    lift: Boolean,
    shape: Shape = CircleShape,
    tinted: Boolean = false,
): Modifier {
    val dark = Colors.isDark
    // Keep touch state and shader tree alive across lift/tinted toggles so state transitions
    // finish their spring release without reallocating RuntimeShaders or offscreen shadow layers.
    val touchState = rememberLiquidTouchState()
    val currentFill = rememberUpdatedState(fill)
    val currentTinted = rememberUpdatedState(tinted)
    val rim = if (dark) ChromeRimDark else ChromeRimLight
    val shadowRadius = if (dark) 16.dp else 14.dp
    val rimShader = remember { android.graphics.RuntimeShader(LIQUID_RIM_SHADER) }
    return this
        .liquidTouchInput(touchState, enabled = lift, lift = true, animateWave = false)
        .graphicsLayer { liquidLift(touchState) }
        .outerGlassShadow(
            shape = shape,
            dark = dark,
            radius = shadowRadius,
            offsetY = 5.dp,
            color = shadowColor,
        )
        .clip(shape)
        .drawBehind { drawRect(currentFill.value()) }
        .glassVolume(shape, dark, enabled = { !currentTinted.value }) { touchState.press.value }
        .drawWithCache {
            val radius = shape.createOutline(size, layoutDirection, this).cornerRadius()
            configureRimShader(rimShader, size.width, size.height, radius, rim.color, rim.bounce)
            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = ceil(0.6.dp.toPx().coerceAtMost(radius.coerceAtLeast(1f))) * 2f
                maskFilter = android.graphics.BlurMaskFilter(
                    0.35.dp.toPx(),
                    android.graphics.BlurMaskFilter.Blur.NORMAL,
                )
                blendMode = if (rim.blendMode == BlendMode.Plus) {
                    android.graphics.BlendMode.PLUS
                } else {
                    android.graphics.BlendMode.SRC_OVER
                }
                shader = rimShader
            }
            var cachedAlphaByte = -1
            onDrawWithContent {
                drawContent()
                if (radius > 0f) {
                    val p = touchState.press.value
                    val baseAlpha = if (currentTinted.value) {
                        ((if (dark) 0.24f else 0.28f) * (1f + 0.4f * p)).coerceAtMost(1f)
                    } else {
                        rim.color.alpha * glassRimHighlightAlpha(dark, p)
                    }
                    val alphaByte = (baseAlpha * 255f).roundToInt().coerceIn(0, 255)
                    if (alphaByte != cachedAlphaByte) {
                        cachedAlphaByte = alphaByte
                        rimPaint.alpha = alphaByte
                    }
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRoundRect(
                            0f,
                            0f,
                            size.width,
                            size.height,
                            radius,
                            radius,
                            rimPaint,
                        )
                    }
                }
            }
        }
}

/** Shared emerald-tinted [glassOrb] surface used by primary and active controls across the app. */
@Composable
internal fun Modifier.accentGlassOrb(
    enabled: Boolean = true,
    shape: Shape = CapsuleShape,
    fillAlpha: Float = 0.92f,
    baseFill: Color = Colors.accentFill,
): Modifier {
    val dark = Colors.isDark
    val fill = if (enabled) baseFill.copy(alpha = fillAlpha) else Colors.glassOrb
    val shadowColor = Color.Black.copy(
        alpha = if (dark) {
            0.34f
        } else if (enabled) {
            0.14f
        } else {
            0.10f
        },
    )
    return this.glassOrb(
        fill = { fill },
        shadowColor = shadowColor,
        lift = enabled,
        shape = shape,
        tinted = enabled,
    )
}

/**
 * Outer-only soft drop shadow for translucent Liquid Glass sheets and alert dialogs.
 * Android's [Modifier.shadow] casts an elevation shadow across the interior with a spot-shadow
 * cutout seam that bleeds through semi-transparent fills on bright backgrounds; clipping out
 * [shape] keeps the frosted interior optically uniform.
 */
private const val MAX_SHADOW_LAYER_PX = 4096

internal fun Modifier.outerGlassShadow(
    shape: Shape,
    dark: Boolean,
    radius: Dp = if (dark) 24.dp else 18.dp,
    offsetY: Dp = 6.dp,
    color: Color = if (dark) Color(0x5204060B) else Color(0x1A0E1A16),
): Modifier = this then OuterGlassShadowElement(shape, radius, offsetY, color)

private data class OuterGlassShadowElement(val shape: Shape, val radius: Dp, val offsetY: Dp, val color: Color) :
    ModifierNodeElement<OuterGlassShadowNode>() {
    override fun create() = OuterGlassShadowNode(shape, radius, offsetY, color)

    override fun update(node: OuterGlassShadowNode) {
        node.update(shape, radius, offsetY, color)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "outerGlassShadow"
        properties["shape"] = shape
        properties["radius"] = radius
        properties["offsetY"] = offsetY
        properties["color"] = color
    }
}

private class OuterGlassShadowNode(
    private var shape: Shape,
    private var radius: Dp,
    private var offsetY: Dp,
    private var color: Color,
) : Modifier.Node(),
    DrawModifierNode {
    private var lastSize = Size.Unspecified
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastDensity = Float.NaN
    private var lastPaintRadius = Dp.Unspecified
    private var lastPaintOffsetY = Dp.Unspecified
    private var lastPaintColor = Color.Unspecified
    private var dirty = true

    private val cachedPath = android.graphics.Path()
    private val cachedPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    private var cachedRounded = false
    private var cachedRx = 0f
    private var cachedRy = 0f
    private var cachedDyPx = 0f
    private var cachedPadPx = 0
    private var shadowLayer: GraphicsLayer? = null
    private var layerRecorded = false

    private fun ensureLayer(): GraphicsLayer? {
        if (!isAttached) return null
        return shadowLayer ?: requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }.also { shadowLayer = it }
    }

    private fun releaseLayer() {
        shadowLayer?.let { layer ->
            requireGraphicsContext().releaseGraphicsLayer(layer)
            shadowLayer = null
        }
        layerRecorded = false
    }

    private fun drawShadow(native: android.graphics.Canvas, contentW: Float, contentH: Float, offset: Float) {
        native.withSave {
            if (offset != 0f) translate(offset, offset)
            clipOutPath(cachedPath)
            translate(0f, cachedDyPx)
            if (cachedRounded) {
                drawRoundRect(0f, 0f, contentW, contentH, cachedRx, cachedRy, cachedPaint)
            } else {
                drawPath(cachedPath, cachedPaint)
            }
        }
    }

    override fun onAttach() {
        layerRecorded = false
        dirty = true
    }

    override fun onDetach() {
        releaseLayer()
    }

    fun update(shape: Shape, radius: Dp, offsetY: Dp, color: Color) {
        if (this.shape != shape || this.radius != radius || this.offsetY != offsetY || this.color != color) {
            this.shape = shape
            this.radius = radius
            this.offsetY = offsetY
            this.color = color
            dirty = true
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val densityChanged = density != lastDensity
        val paintChanged = lastPaintRadius != radius ||
            lastPaintOffsetY != offsetY ||
            lastPaintColor != color ||
            densityChanged
        if (paintChanged) {
            val radiusPx = radius.toPx()
            cachedDyPx = offsetY.toPx()
            cachedPadPx = ceil(radiusPx * 2f).toInt()
            cachedPaint.color = color.toArgb()
            cachedPaint.maskFilter =
                android.graphics.BlurMaskFilter(radiusPx, android.graphics.BlurMaskFilter.Blur.NORMAL)
            lastPaintRadius = radius
            lastPaintOffsetY = offsetY
            lastPaintColor = color
        }
        val geometryChanged = dirty || size != lastSize || layoutDirection != lastLayoutDirection || densityChanged
        if (geometryChanged) {
            cachedPath.rewind()
            val outline = shape.createOutline(size, layoutDirection, this)
            val rounded = outline as? Outline.Rounded
            val rr = rounded?.roundRect
            val simple = rr != null && rr.isSimple
            cachedRounded = simple
            if (simple) {
                cachedRx = rr.topLeftCornerRadius.x
                cachedRy = rr.topLeftCornerRadius.y
                cachedPath.addRoundRect(
                    0f,
                    0f,
                    size.width,
                    size.height,
                    cachedRx,
                    cachedRy,
                    android.graphics.Path.Direction.CW,
                )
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
        val contentW = size.width
        val contentH = size.height
        if (contentW > 0f && contentH > 0f) {
            val pad = cachedPadPx
            val layerW = ceil(contentW).toInt() + pad * 2
            val layerH = ceil(contentH).toInt() + pad * 2 + ceil(cachedDyPx).toInt()
            val layer = if (layerW <= MAX_SHADOW_LAYER_PX && layerH <= MAX_SHADOW_LAYER_PX) {
                ensureLayer()
            } else {
                releaseLayer()
                null
            }
            if (layer != null) {
                val padF = pad.toFloat()
                if (paintChanged || geometryChanged || !layerRecorded) {
                    layer.record(IntSize(layerW, layerH)) {
                        drawIntoCanvas { canvas -> drawShadow(canvas.nativeCanvas, contentW, contentH, padF) }
                    }
                    layerRecorded = true
                }
                translate(-padF, -padF) {
                    drawLayer(layer)
                }
            } else {
                drawIntoCanvas { canvas -> drawShadow(canvas.nativeCanvas, contentW, contentH, 0f) }
            }
        }
        drawContent()
    }
}

private val GlassSheetRimDark = Brush.linearGradient(
    0.0f to Color(0x1CFFFFFF),
    0.45f to Color(0x08FFFFFF),
    1.0f to Color(0x10FFFFFF),
)
private val GlassSheetRimLight = Brush.linearGradient(
    0.0f to Color(0xB3FFFFFF),
    0.45f to Color(0x100E1A16),
    1.0f to Color(0x140E1A16),
)
private val GlassSheenDark = Brush.verticalGradient(
    0.0f to Color(0x1CFFFFFF),
    0.34f to Color.Transparent,
    0.78f to Color.Transparent,
    1.0f to Color(0x10FFFFFF),
)
private val GlassSheenLight = Brush.verticalGradient(
    0.0f to Color(0x33FFFFFF),
    0.34f to Color.Transparent,
    0.78f to Color.Transparent,
    1.0f to Color(0x080E1A16),
)

/** Directional optical rim shared by modal sheets and alert dialogs. */
internal fun glassSheetRimBrush(dark: Boolean): Brush = if (dark) GlassSheetRimDark else GlassSheetRimLight

/**
 * Floating Apple iOS 26 Liquid Glass surface powered by Kyant0's [drawBackdrop]:
 * - Real-time `vibrancy()`, optical `blur()`, SDF curved-glass `lens()` with chromatic
 *   aberration, a key-lit [LiquidRimStyle] `Highlight`, and wide soft outer `Shadow`.
 * - [touch] makes the glass answer a finger: a refractive wave from the touch point, and for
 *   [GlassTouch.Lift] a springy swell that leans after the finger with deeper refraction.
 * - Without a [LocalGlassBackdrop] (e.g. popups), renders crisp frosted glass and a subtle rim.
 */
@Composable
internal fun Modifier.liquidGlass(
    shape: Shape = CircleShape,
    elevation: Dp = 16.dp,
    blurRadius: Dp = GLASS_BLUR_RADIUS,
    refractionHeight: Dp = GLASS_REFRACT_HEIGHT,
    refractionAmount: Dp = GLASS_REFRACT_AMOUNT,
    surfaceColor: Color? = null,
    touch: GlassTouch = GlassTouch.None,
): Modifier {
    val dark = Colors.isDark
    val lift = touch == GlassTouch.Lift
    val liveBackdrop = LocalGlassBackdrop.current
    val touchActive = lift || (touch != GlassTouch.None && liveBackdrop != null)
    val touchState = if (touchActive) rememberLiquidTouchState() else null
    if (liveBackdrop == null) {
        // Popups without a live backdrop: render a crisp high-opacity frosted pill without running
        // GPU blur/lens refraction over a flat solid color.
        val fill = surfaceColor ?: Colors.glassFillSolid
        val rim = glassSheetRimBrush(dark)
        val sheen = if (dark) GlassSheenDark else GlassSheenLight
        val interactive = if (touchState != null) {
            this
                .liquidTouchInput(touchState, enabled = true, lift = true, animateWave = false)
                .graphicsLayer { liquidLift(touchState) }
        } else {
            this
        }
        return interactive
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
    val currentTint = rememberUpdatedState(surfaceColor ?: Colors.glassFill)
    val rim = if (dark) ChromeRimDark else ChromeRimLight
    // backdrop 2.0.2 wraps shape in a fresh ShapeProvider without equals/hashCode on every call;
    // remembering the modifier keeps ShapeProvider and lambda identities stable across recompositions.
    val backdropModifier = remember(
        liveBackdrop,
        shape,
        elevation,
        blurRadius,
        refractionHeight,
        refractionAmount,
        dark,
        lift,
        touchState,
    ) {
        Modifier.drawBackdrop(
            backdrop = liveBackdrop,
            shape = { shape },
            effects = {
                val p = if (lift && touchState != null) touchState.press.value else 0f
                vibrancy()
                blur(blurRadius.toPx())
                lens(
                    refractionHeight = refractionHeight.toPx() * (1f + 0.25f * p),
                    refractionAmount = refractionAmount.toPx() * (1f + 0.5f * p),
                    depthEffect = true,
                    chromaticAberration = true,
                )
                if (touchState != null) liquidWave(touchState)
            },
            highlight = {
                val p = if (lift && touchState != null) touchState.press.value else 0f
                Highlight(
                    width = 0.6.dp,
                    blurRadius = 0.35.dp,
                    alpha = glassRimHighlightAlpha(dark, p),
                    style = rim,
                )
            },
            shadow = if (elevation > 0.dp) {
                {
                    Shadow(
                        radius = maxOf(elevation, if (dark) 18.dp else 16.dp),
                        offset = DpOffset(0.dp, if (dark) 5.dp else 4.dp),
                        color = Color.Black,
                        alpha = if (dark) 0.48f else 0.11f,
                    )
                }
            } else {
                null
            },
            layerBlock = if (lift && touchState != null) {
                { liquidLift(touchState) }
            } else {
                null
            },
            onDrawSurface = { drawRect(currentTint.value) },
        )
    }
    return this
        .then(
            if (touchState != null) {
                Modifier.liquidTouchInput(touchState, enabled = true, lift = lift, animateWave = true)
            } else {
                Modifier
            },
        )
        .then(backdropModifier)
        .border(0.5.dp, if (dark) Color(0x0DFFFFFF) else Color(0x100E1A16), shape)
        .glassVolume(shape, dark) { if (lift && touchState != null) touchState.press.value else 0f }
}

internal fun sheetCardBorderColor(dark: Boolean): Color = if (dark) Color(0x0DFFFFFF) else Color(0x0E0E1A16)

/**
 * Translucent Liquid Glass card surface for grouped lists, settings sections, search bars, and tiles:
 * - Outside modal sheets/dialogs: renders a frosted card with [outerGlassShadow] and directional hairline rim.
 * - Inside modal sheets/dialogs (where cross-window blur is already active behind the sheet): renders a
 *   clean flat frosted card with a whisper-thin hairline so grouped rows sit crisply on glass.
 */
private val DefaultCardShape = RoundedCornerShape(Radius.card)
private val DefaultSheetCardShape = RoundedCornerShape(Radius.groupCard)

@Composable
internal fun Modifier.glassCard(shape: Shape? = null, surfaceColor: Color? = null): Modifier {
    val dark = Colors.isDark
    val inActionSheet = LocalSheetOverlay.current != null
    val insideModal = inActionSheet || LocalModalWindowBlur.current != null
    if (!insideModal) {
        val tint = surfaceColor ?: Colors.cardGlass
        val resolvedShape = shape ?: DefaultCardShape
        val rim = glassSheetRimBrush(dark)
        return this
            .outerGlassShadow(shape = resolvedShape, dark = dark)
            .clip(resolvedShape)
            .background(tint)
            .border(0.5.dp, rim, resolvedShape)
    }
    val resolvedShape = shape ?: if (inActionSheet) DefaultSheetCardShape else DefaultCardShape
    val sheetCardFill = surfaceColor ?: Colors.sheetCard
    val borderColor = sheetCardBorderColor(dark)
    return this
        .clip(resolvedShape)
        .background(sheetCardFill)
        .border(0.5.dp, borderColor, resolvedShape)
}
