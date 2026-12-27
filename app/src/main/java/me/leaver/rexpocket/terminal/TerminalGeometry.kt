package me.leaver.rexpocket.terminal

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Crisp geometric rendering for Unicode Block Elements (U+2580..U+259F), light/heavy straight
 * Box Drawing (U+2500..U+257F), and modern SGR underline styles (single, double, curly, dotted, dashed).
 */
internal class TerminalGeometry(private val density: Float) {
    private val curlyPath = Path()
    private val dashEffect = DashPathEffect(floatArrayOf(max(3f, 4f * density), max(2f, 2f * density)), 0f)
    private val dotEffect = DashPathEffect(floatArrayOf(max(1f, 1.25f * density), max(2f, 2f * density)), 0f)

    fun drawUnderline(
        canvas: Canvas,
        paint: Paint,
        style: Int,
        color: Int,
        left: Float,
        right: Float,
        top: Float,
        baseline: Float,
        cellHeight: Float,
    ) {
        if (style == TerminalFrame.UNDERLINE_NONE || right <= left) return
        val thickness = max(1f, density).roundToInt().toFloat()
        val y = (top + baseline + thickness + 1f).coerceAtMost(top + cellHeight - thickness)
        paint.color = color
        paint.strokeWidth = thickness
        paint.style = Paint.Style.STROKE
        paint.pathEffect = null
        when (style) {
            TerminalFrame.UNDERLINE_SINGLE -> canvas.drawLine(left, y, right, y, paint)

            TerminalFrame.UNDERLINE_DOUBLE -> {
                val gap = max(2f, thickness * 2f)
                val y1 = (y - gap * 0.5f).coerceAtLeast(top + baseline)
                val y2 = (y + gap * 0.5f).coerceAtMost(top + cellHeight - thickness * 0.5f)
                canvas.drawLine(left, y1, right, y1, paint)
                canvas.drawLine(left, y2, right, y2, paint)
            }

            TerminalFrame.UNDERLINE_CURLY -> {
                val amp = max(1.2f, thickness * 1.1f)
                val halfWave = max(3f, 2.5f * density)
                curlyPath.rewind()
                curlyPath.moveTo(left, y)
                var x = left
                var up = true
                while (x < right) {
                    val next = (x + halfWave).coerceAtMost(right)
                    val mid = (x + next) * 0.5f
                    val frac = (next - x) / halfWave
                    val cy = if (up) y - amp * frac else y + amp * frac
                    curlyPath.quadTo(mid, cy, next, y)
                    x = next
                    up = !up
                }
                canvas.drawPath(curlyPath, paint)
            }

            TerminalFrame.UNDERLINE_DOTTED -> {
                paint.pathEffect = dotEffect
                canvas.drawLine(left, y, right, y, paint)
                paint.pathEffect = null
            }

            TerminalFrame.UNDERLINE_DASHED -> {
                paint.pathEffect = dashEffect
                canvas.drawLine(left, y, right, y, paint)
                paint.pathEffect = null
            }
        }
        paint.style = Paint.Style.FILL
    }

    /**
     * Draws a Unicode block element (U+2580..U+259F) or light/heavy straight box-drawing character
     * (U+2500..U+257F) snapped to pixel boundaries so adjacent cells join without seams.
     * Double/dashed/rounded box-drawing glyphs fall back to the font.
     */
    fun drawBoxOrBlock(
        canvas: Canvas,
        fill: Paint,
        cp: Int,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        color: Int,
    ): Boolean {
        val x0 = left.roundToInt().toFloat()
        val y0 = top.roundToInt().toFloat()
        val x1 = (left + width).roundToInt().toFloat()
        val y1 = (top + height).roundToInt().toFloat()
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0f || h <= 0f) return false
        fill.color = color
        if (cp in 0x2580..0x259F) return drawBlockElement(canvas, fill, cp, x0, y0, x1, y1, w, h)
        if (cp in 0x2500..0x257F) return drawBoxElement(canvas, fill, cp, x0, y0, x1, y1, w, h)
        return false
    }

    private fun drawBlockElement(
        canvas: Canvas,
        fill: Paint,
        cp: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        w: Float,
        h: Float,
    ): Boolean {
        val mx = (x0 + w * 0.5f).roundToInt().toFloat()
        val my = (y0 + h * 0.5f).roundToInt().toFloat()
        when (cp) {
            0x2580 -> canvas.drawRect(x0, y0, x1, my, fill)

            // upper half
            in 0x2581..0x2587 -> {
                val frac = (cp - 0x2580) / 8f
                canvas.drawRect(x0, (y1 - h * frac).roundToInt().toFloat(), x1, y1, fill)
            }

            0x2588 -> canvas.drawRect(x0, y0, x1, y1, fill)

            // full block
            in 0x2589..0x258F -> {
                val frac = (0x2590 - cp) / 8f
                canvas.drawRect(x0, y0, (x0 + w * frac).roundToInt().toFloat(), y1, fill)
            }

            0x2590 -> canvas.drawRect(mx, y0, x1, y1, fill)

            // right half
            0x2591, 0x2592, 0x2593 -> {
                val prev = fill.alpha
                fill.alpha = (
                    (
                        prev * when (cp) {
                            0x2591 -> 64
                            0x2592 -> 128
                            else -> 192
                        }
                        ) / 255
                    )
                canvas.drawRect(x0, y0, x1, y1, fill)
                fill.alpha = prev
            }

            0x2594 -> canvas.drawRect(x0, y0, x1, (y0 + h / 8f).roundToInt().toFloat(), fill)

            // upper 1/8
            0x2595 -> canvas.drawRect((x1 - w / 8f).roundToInt().toFloat(), y0, x1, y1, fill)

            // right 1/8
            in 0x2596..0x259F -> {
                val mask = QUADRANT_MASKS[cp - 0x2596]
                if (mask and 1 != 0) canvas.drawRect(x0, y0, mx, my, fill) // UL
                if (mask and 2 != 0) canvas.drawRect(mx, y0, x1, my, fill) // UR
                if (mask and 4 != 0) canvas.drawRect(x0, my, mx, y1, fill) // LL
                if (mask and 8 != 0) canvas.drawRect(mx, my, x1, y1, fill) // LR
            }

            else -> return false
        }
        return true
    }

    private fun drawBoxElement(
        canvas: Canvas,
        fill: Paint,
        cp: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        w: Float,
        h: Float,
    ): Boolean {
        val light = max(1f, density.roundToInt().toFloat())
        val heavy = light * 2f
        val cx = (x0 + w * 0.5f).roundToInt().toFloat()
        val cy = (y0 + h * 0.5f).roundToInt().toFloat()

        // Simple light/heavy 4-arm straight box drawing characters (encoded 2 bits/arm: 0=none, 1=light, 2=heavy).
        val arms = when (cp) {
            0x2500 -> arms(l = 1, r = 1)
            0x2501 -> arms(l = 2, r = 2)
            0x2502 -> arms(u = 1, d = 1)
            0x2503 -> arms(u = 2, d = 2)
            0x250C -> arms(r = 1, d = 1)
            0x250D -> arms(r = 2, d = 1)
            0x250E -> arms(r = 1, d = 2)
            0x250F -> arms(r = 2, d = 2)
            0x2510 -> arms(l = 1, d = 1)
            0x2511 -> arms(l = 2, d = 1)
            0x2512 -> arms(l = 1, d = 2)
            0x2513 -> arms(l = 2, d = 2)
            0x2514 -> arms(u = 1, r = 1)
            0x2515 -> arms(u = 1, r = 2)
            0x2516 -> arms(u = 2, r = 1)
            0x2517 -> arms(u = 2, r = 2)
            0x2518 -> arms(u = 1, l = 1)
            0x2519 -> arms(u = 1, l = 2)
            0x251A -> arms(u = 2, l = 1)
            0x251B -> arms(u = 2, l = 2)
            0x251C -> arms(u = 1, d = 1, r = 1)
            0x251D -> arms(u = 1, d = 1, r = 2)
            0x2520 -> arms(u = 2, d = 2, r = 1)
            0x2523 -> arms(u = 2, d = 2, r = 2)
            0x2524 -> arms(u = 1, d = 1, l = 1)
            0x2525 -> arms(u = 1, d = 1, l = 2)
            0x2528 -> arms(u = 2, d = 2, l = 1)
            0x252B -> arms(u = 2, d = 2, l = 2)
            0x252C -> arms(l = 1, r = 1, d = 1)
            0x252F -> arms(l = 2, r = 2, d = 1)
            0x2530 -> arms(l = 1, r = 1, d = 2)
            0x2533 -> arms(l = 2, r = 2, d = 2)
            0x2534 -> arms(l = 1, r = 1, u = 1)
            0x2537 -> arms(l = 2, r = 2, u = 1)
            0x2538 -> arms(l = 1, r = 1, u = 2)
            0x253B -> arms(l = 2, r = 2, u = 2)
            0x253C -> arms(l = 1, r = 1, u = 1, d = 1)
            0x253F -> arms(l = 2, r = 2, u = 1, d = 1)
            0x2542 -> arms(l = 1, r = 1, u = 2, d = 2)
            0x254B -> arms(l = 2, r = 2, u = 2, d = 2)
            0x2574 -> arms(l = 1)
            0x2575 -> arms(u = 1)
            0x2576 -> arms(r = 1)
            0x2577 -> arms(d = 1)
            0x2578 -> arms(l = 2)
            0x2579 -> arms(u = 2)
            0x257A -> arms(r = 2)
            0x257B -> arms(d = 2)
            else -> return false
        }
        val u = (arms ushr 0) and 3
        val d = (arms ushr 2) and 3
        val l = (arms ushr 4) and 3
        val r = (arms ushr 6) and 3
        val halfV = if (u == 2 || d == 2) light else light * 0.5f
        val halfH = if (l == 2 || r == 2) light else light * 0.5f
        if (u > 0) {
            val t = if (u == 2) heavy else light
            canvas.drawRect(cx - t * 0.5f, y0, cx + t * 0.5f, cy + halfH, fill)
        }
        if (d > 0) {
            val t = if (d == 2) heavy else light
            canvas.drawRect(cx - t * 0.5f, cy - halfH, cx + t * 0.5f, y1, fill)
        }
        if (l > 0) {
            val t = if (l == 2) heavy else light
            canvas.drawRect(x0, cy - t * 0.5f, cx + halfV, cy + t * 0.5f, fill)
        }
        if (r > 0) {
            val t = if (r == 2) heavy else light
            canvas.drawRect(cx - halfV, cy - t * 0.5f, x1, cy + t * 0.5f, fill)
        }
        return true
    }

    private companion object {
        val QUADRANT_MASKS = intArrayOf(4, 8, 1, 13, 9, 7, 11, 2, 6, 14)
        fun arms(u: Int = 0, d: Int = 0, l: Int = 0, r: Int = 0): Int = u or (d shl 2) or (l shl 4) or (r shl 6)
    }
}
