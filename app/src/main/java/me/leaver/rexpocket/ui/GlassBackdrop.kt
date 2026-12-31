package me.leaver.rexpocket.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import me.leaver.rexpocket.terminal.TerminalView

/** Active Kyant0 [Backdrop] sampled by floating Liquid Glass controls in the current window. */
internal val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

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

internal val LocalSheetOverlay = staticCompositionLocalOf<SheetOverlayState?> { null }

@Composable
internal fun SheetOverlayHost(overlay: SheetOverlayState, backdrop: Backdrop?) {
    if (overlay.entries.isEmpty()) return
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        overlay.entries.forEach { entry ->
            key(entry.id) { entry.content() }
        }
    }
}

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

/**
 * Custom Kyant0 [Backdrop] that feeds [TerminalView]'s hardware-cached `RenderNode` directly into
 * floating `drawBackdrop` controls without wrapping `AndroidView(TerminalView)` in an offscreen
 * `GraphicsLayer`. Cursor blinking and PTY streaming stay 100% native while terminal text and
 * graphics genuinely blur, refract, and chromatically disperse behind floating glass bars.
 */
@Stable
internal class TerminalBackdrop(initialBaseColor: Color) : Backdrop {
    private class PaneSurface(val view: TerminalView, var coordinates: LayoutCoordinates? = null)

    var baseColor by mutableStateOf(initialBaseColor)
    var gridVersion by mutableLongStateOf(0L)

    /** Optional snapshot-state reader (e.g. IME insets) observed in lockstep with terminal translationY. */
    var observeTransform: (Density.() -> Unit)? = null

    private val paneSurfaces = LinkedHashMap<String, PaneSurface>()
    private val inverseScope = BackdropLayerScope()
    private val sampledPills =
        java.util.WeakHashMap<LayoutCoordinates, MutableLongState>()

    override val isCoordinatesDependent: Boolean = true

    fun registerPane(key: String, view: TerminalView) {
        val existing = paneSurfaces[key]
        if (existing != null && existing.view === view) return
        paneSurfaces[key] = PaneSurface(view, existing?.coordinates)
        gridVersion += 1L
    }

    fun updatePaneCoordinates(key: String, view: TerminalView, coordinates: LayoutCoordinates) {
        val existing = paneSurfaces[key]
        if (existing != null && existing.view === view) {
            existing.coordinates = coordinates
        } else {
            paneSurfaces[key] = PaneSurface(view, coordinates)
        }
    }

    fun unregisterPane(key: String, view: TerminalView) {
        if (paneSurfaces[key]?.view === view) {
            paneSurfaces.remove(key)
            gridVersion += 1L
        }
    }

    fun notifyGridUpdated() {
        gridVersion += 1L
    }

    /** Bumps only the sampled glass controls whose vertical bounds intersect [dirtyTopPx]..[dirtyBottomPx]. */
    fun notifyGridUpdated(key: String, dirtyTopPx: Float, dirtyBottomPx: Float) {
        if (dirtyTopPx > dirtyBottomPx) return
        val termCoords = paneSurfaces[key]?.coordinates
        if (termCoords == null || !termCoords.isAttached || sampledPills.isEmpty()) {
            gridVersion += 1L
            return
        }
        val iter = sampledPills.entries.iterator()
        while (iter.hasNext()) {
            val (pill, pillVersion) = iter.next()
            if (!pill.isAttached) {
                iter.remove()
                continue
            }
            if (pill.size.width <= 0 || pill.size.height <= 0) continue
            val offset = try {
                termCoords.localPositionOf(pill, Offset.Zero)
            } catch (_: IllegalArgumentException) {
                pill.positionInWindow() - termCoords.positionInWindow()
            }
            val pillTop = offset.y - BACKDROP_HALO_PX
            val pillBottom = offset.y + pill.size.height + BACKDROP_HALO_PX
            if (dirtyBottomPx >= pillTop && dirtyTopPx <= pillBottom) {
                pillVersion.longValue += 1L
            }
        }
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        // Subscribe to full updates (IME lift, theme change) plus this pill's own dirty-span version
        // (never 530ms cursor blink, and never dirty rows that only intersect other pills).
        @Suppress("UNUSED_VARIABLE")
        val version = gridVersion
        val pillCoords = coordinates
        if (pillCoords != null && pillCoords.isAttached) {
            val pillVersion = sampledPills.getOrPut(pillCoords) { mutableLongStateOf(0L) }

            @Suppress("UNUSED_VARIABLE")
            val localVersion = pillVersion.longValue
        }
        observeTransform?.invoke(density)
        drawRect(baseColor)
        if (pillCoords == null || !pillCoords.isAttached || paneSurfaces.isEmpty()) return
        val clipEach = paneSurfaces.size > 1
        for (surface in paneSurfaces.values) {
            val termCoords = surface.coordinates ?: continue
            if (!termCoords.isAttached) continue
            drawPaneSurface(density, pillCoords, termCoords, surface.view, layerBlock, clipToPane = clipEach)
        }
    }

    private fun DrawScope.drawPaneSurface(
        density: Density,
        pillCoords: LayoutCoordinates,
        termCoords: LayoutCoordinates,
        view: TerminalView,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        clipToPane: Boolean,
    ) {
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
            }
            val offset = try {
                termCoords.localPositionOf(pillCoords, Offset.Zero)
            } catch (_: IllegalArgumentException) {
                pillCoords.positionInWindow() - termCoords.positionInWindow()
            }
            translate(left = -offset.x, top = -offset.y)
        }) {
            if (clipToPane && view.width > 0 && view.height > 0) {
                clipRect(0f, 0f, view.width.toFloat(), view.height.toFloat()) {
                    drawIntoCanvas { canvas ->
                        view.drawGridForBackdrop(canvas.nativeCanvas)
                    }
                }
            } else {
                drawIntoCanvas { canvas ->
                    view.drawGridForBackdrop(canvas.nativeCanvas)
                }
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

/** Generous pixel margin covering blur radius + curved lens refraction around floating glass chrome. */
private const val BACKDROP_HALO_PX = 48f
