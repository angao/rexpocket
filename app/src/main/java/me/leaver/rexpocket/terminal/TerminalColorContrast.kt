package me.leaver.rexpocket.terminal

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Per-cell perceptual color adaptation for terminal rendering:
 *
 * 1. When a dark-themed remote TUI prints onto RexPocket's light terminal paper (detected by
 *    [shouldRemapDarkSurfaces], leaving intentional full-screen dark apps like dark-themed Neovim
 *    untouched), low-saturation dark background pills (inline code, fenced code blocks, callouts)
 *    are remapped onto a clean light-paper neutral ramp instead of rendering as jarring black
 *    patches.
 * 2. Foreground ink (normal and SGR 2 faint) is guaranteed legible contrast against each cell's
 *    effective background (WCAG 2.1 relative luminance): high-luminance neutrals on light surfaces
 *    invert lightness to preserve primary-vs-secondary hierarchy, chromatic pastels deepen along
 *    their hue to >= 4.5:1, and already-readable colors pass through untouched.
 */
internal object TerminalColorContrast {
    private const val LIGHT_SURFACE_LUMINANCE = 0.5f
    private const val CONTRAST_MIDPOINT_LUMINANCE = 0.179f
    private const val NEUTRAL_MAX_CHROMA = 28
    private const val DARK_SURFACE_MAX_LUMINANCE = 0.14f
    private const val DEFAULT_PAPER_MIN_RATIO = 0.10f
    private const val LIGHT_MIN_CONTRAST = 4.5f
    private const val LIGHT_FAINT_MIN_CONTRAST = 3.0f
    private const val DARK_MIN_CONTRAST = 2.0f
    private const val DARK_FAINT_MIN_CONTRAST = 1.6f
    private const val NEUTRAL_LIGHT_FG_MIN_LUMINANCE = 0.30f

    private val srgbToLinear = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    /** WCAG 2.1 relative luminance in `[0f, 1f]`. */
    fun relativeLuminance(argb: Int): Float {
        val r = srgbToLinear[(argb ushr 16) and 0xFF]
        val g = srgbToLinear[(argb ushr 8) and 0xFF]
        val b = srgbToLinear[argb and 0xFF]
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    /** WCAG 2.1 contrast ratio in `[1f, 21f]`. */
    fun contrastRatio(fgArgb: Int, bgArgb: Int): Float =
        contrastRatioFromLuminance(relativeLuminance(fgArgb), relativeLuminance(bgArgb))

    private fun contrastRatioFromLuminance(l1: Float, l2: Float): Float {
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    /**
     * Returns true when [frame] uses light terminal paper and enough default-paper cells are
     * visible that dark-neutral explicit background cells represent stray dark-mode pills/blocks
     * rather than an intentional full-screen dark TUI canvas.
     */
    fun shouldRemapDarkSurfaces(frame: TerminalFrame, rows: Int = frame.rows, columns: Int = frame.columns): Boolean {
        if (rows <= 0 || columns <= 0) return false
        if (relativeLuminance(frame.background) < LIGHT_SURFACE_LUMINANCE) return false
        val total = rows * columns
        val needed = max(1, (total * DEFAULT_PAPER_MIN_RATIO).toInt())
        var defaultCells = 0
        for (row in 0 until rows) {
            val rowData = frame.row(row)
            if (!rowData.hasBackground) {
                defaultCells += columns
                if (defaultCells >= needed) return true
                continue
            }
            val flagsArr = rowData.flags
            for (col in 0 until columns) {
                val f = flagsArr[col]
                if (f and TerminalFrame.FLAG_INVERSE == 0 && f and TerminalFrame.FLAG_BG_DEFAULT != 0) {
                    defaultCells++
                    if (defaultCells >= needed) return true
                }
            }
        }
        return false
    }

    /**
     * Remaps low-saturation dark explicit backgrounds (such as dark-mode inline code pills `#262B33`
     * or fenced code blocks `#161B22`) onto a subtle light-paper surface ramp when
     * [remapDarkNeutralBg] is active. Colored badges and already-light backgrounds are untouched.
     */
    fun adaptBackground(bgArgb: Int, remapDarkNeutralBg: Boolean): Int {
        if (!remapDarkNeutralBg) return bgArgb
        val r = (bgArgb ushr 16) and 0xFF
        val g = (bgArgb ushr 8) and 0xFF
        val b = bgArgb and 0xFF
        if (chroma(r, g, b) > NEUTRAL_MAX_CHROMA) return bgArgb
        if (relativeLuminance(bgArgb) > DARK_SURFACE_MAX_LUMINANCE) return bgArgb
        val lightness = (r + g + b) / (3f * 255f)
        val targetBase = (0.955f - lightness * 0.26f).coerceIn(0.84f, 0.955f) * 255f
        return tintNeutral(r, g, b, targetBase)
    }

    /**
     * Ensures [fgArgb] meets readable contrast against [effectiveBgArgb] (accounting for [faint]
     * alpha compositing when [faint] is true). Colors that already meet the threshold pass through
     * untouched.
     */
    fun adaptForeground(fgArgb: Int, effectiveBgArgb: Int, faint: Boolean, faintAlpha: Int = 150): Int {
        val bgLum = relativeLuminance(effectiveBgArgb)
        val lightBg = bgLum >= LIGHT_SURFACE_LUMINANCE
        val minContrast = when {
            lightBg && faint -> LIGHT_FAINT_MIN_CONTRAST
            lightBg -> LIGHT_MIN_CONTRAST
            faint -> DARK_FAINT_MIN_CONTRAST
            else -> DARK_MIN_CONTRAST
        }
        if (visibleContrast(fgArgb, effectiveBgArgb, bgLum, faint, faintAlpha) >= minContrast) return fgArgb

        if (bgLum > CONTRAST_MIDPOINT_LUMINANCE) {
            val r = (fgArgb ushr 16) and 0xFF
            val g = (fgArgb ushr 8) and 0xFF
            val b = fgArgb and 0xFF
            val start = if (lightBg && chroma(r, g, b) <= NEUTRAL_MAX_CHROMA &&
                relativeLuminance(fgArgb) > NEUTRAL_LIGHT_FG_MIN_LUMINANCE
            ) {
                val lightness = (r + g + b) / (3f * 255f)
                tintNeutral(r, g, b, (1.13f - lightness).coerceIn(0.12f, 0.42f) * 255f)
            } else {
                fgArgb
            }
            if (visibleContrast(start, effectiveBgArgb, bgLum, faint, faintAlpha) >= minContrast) return start
            return adjustToward(start, targetChannel = 0, effectiveBgArgb, bgLum, faint, faintAlpha, minContrast)
        }
        return adjustToward(fgArgb, targetChannel = 255, effectiveBgArgb, bgLum, faint, faintAlpha, minContrast)
    }

    private fun chroma(r: Int, g: Int, b: Int): Int = max(r, max(g, b)) - min(r, min(g, b))

    private fun packRgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun tintNeutral(r: Int, g: Int, b: Int, targetBase: Float): Int {
        val avg = (r + g + b) / 3f
        return packRgb(
            (targetBase + (r - avg) * 0.45f).roundToInt().coerceIn(0, 255),
            (targetBase + (g - avg) * 0.45f).roundToInt().coerceIn(0, 255),
            (targetBase + (b - avg) * 0.45f).roundToInt().coerceIn(0, 255),
        )
    }

    private fun adjustToward(
        fgArgb: Int,
        targetChannel: Int,
        effectiveBgArgb: Int,
        bgLum: Float,
        faint: Boolean,
        faintAlpha: Int,
        minContrast: Float,
    ): Int {
        val r = (fgArgb ushr 16) and 0xFF
        val g = (fgArgb ushr 8) and 0xFF
        val b = fgArgb and 0xFF
        var lo = 0f
        var hi = 1f
        var best = packRgb(targetChannel, targetChannel, targetChannel)
        repeat(8) {
            val mid = (lo + hi) * 0.5f
            val candidate = packRgb(
                (r + (targetChannel - r) * mid).roundToInt(),
                (g + (targetChannel - g) * mid).roundToInt(),
                (b + (targetChannel - b) * mid).roundToInt(),
            )
            if (visibleContrast(candidate, effectiveBgArgb, bgLum, faint, faintAlpha) >= minContrast) {
                best = candidate
                hi = mid
            } else {
                lo = mid
            }
        }
        return best
    }

    private fun visibleContrast(
        fgArgb: Int,
        effectiveBgArgb: Int,
        bgLum: Float,
        faint: Boolean,
        faintAlpha: Int,
    ): Float {
        val effectiveFg = if (faint) blendOver(fgArgb, effectiveBgArgb, faintAlpha) else fgArgb
        return contrastRatioFromLuminance(relativeLuminance(effectiveFg), bgLum)
    }

    private fun blendOver(fgArgb: Int, bgArgb: Int, alpha: Int): Int {
        val inv = 255 - alpha
        return packRgb(
            (((fgArgb ushr 16) and 0xFF) * alpha + ((bgArgb ushr 16) and 0xFF) * inv + 127) / 255,
            (((fgArgb ushr 8) and 0xFF) * alpha + ((bgArgb ushr 8) and 0xFF) * inv + 127) / 255,
            ((fgArgb and 0xFF) * alpha + (bgArgb and 0xFF) * inv + 127) / 255,
        )
    }
}
