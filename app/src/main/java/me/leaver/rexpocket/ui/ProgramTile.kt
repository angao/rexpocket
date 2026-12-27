package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramMark
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.programInitial
import me.leaver.rexpocket.core.programMark
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The tile that says what runs in a pane, as the desktop's sidebar does: a light plate with the
// program's own mark for an agent or a tool the app knows, the terminal tile for a shell, and
// the program's initial for anything else. The shared plate keeps artwork legible on both
// themes without recoloring a product icon.

private val PlateTopSheenBrush = Brush.verticalGradient(
    0.0f to Color(0x40FFFFFF),
    0.5f to Color.Transparent,
)

/** The tile for [program], a name such as `pi` or `zsh`; null is a pane with nothing reported yet. */
@Composable
internal fun ProgramTile(program: String?, size: Dp = 36.dp, reportedApp: String? = null) {
    val mark = programMark(program, reportedApp)
    if (mark == ProgramMark.Shell) {
        TerminalTile(size = size)
        return
    }
    val icon = mark.drawableIcon()
    val shape = RoundedCornerShape(size * 0.27f)
    val fullBleed = icon?.fullBleed == true
    Box(
        Modifier.size(size).clip(shape)
            .then(
                if (fullBleed) {
                    Modifier
                } else {
                    Modifier
                        .background(Colors.tile)
                        .background(PlateTopSheenBrush)
                },
            )
            .border(0.5.dp, if (Colors.isDark) Color(0x14FFFFFF) else Color(0x1F0E1A16), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null -> Glyph(icon.id, Color.Unspecified, size = if (fullBleed) size else size * 0.62f)

            mark == ProgramMark.Other -> Text(
                programInitial(program),
                color = Colors.tileInk,
                fontSize = (size.value * 0.42f).sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            )

            else -> {
                val ink = Colors.tileInk
                val accent = mark.toolAccent()
                Box(Modifier.size(size * 0.62f).drawWithCache { cacheToolMark(mark, ink, accent) })
            }
        }
    }
}

/** The pane icons on a tab, staying within [size] so single- and multi-pane tabs share one keyline. */
@Composable
internal fun TabPaneIcons(window: WindowInfo?, state: PocketState, size: Dp, outline: Color) {
    @Composable
    fun paneTile(blockId: String?, tileSize: Dp) {
        ProgramTile(
            blockId?.let(state.programs::get),
            size = tileSize,
            reportedApp = blockId?.let { state.blockStatus[it]?.app },
        )
    }

    val focus = window?.focusedBlock()
    val others = window?.blocks.orEmpty().filter { it.id != focus?.id }.take(2)
    val panes = listOfNotNull(focus) + others
    if (panes.size < 2) {
        paneTile(focus?.id, size)
        return
    }

    // Stack back panes peeking directly above the focused front tile like a card deck while
    // keeping every layer (including front halo) strictly within [size] x [size].
    val peek = size * if (panes.size == 2) 0.14f else 0.10f
    val totalPeek = peek * (panes.size - 1)
    val halo = 1.dp
    val frontSize = (size - totalPeek - halo).coerceAtLeast(size * 0.5f)
    val backShade = if (Colors.isDark) Colors.scrim else Colors.line
    Box(Modifier.size(size), contentAlignment = Alignment.TopCenter) {
        for (index in panes.indices.reversed()) {
            val scale = 1f - index * 0.14f
            val tileSize = frontSize * scale
            val offsetY = totalPeek - peek * index
            val drawHalo = index < panes.lastIndex
            val tileShape = RoundedCornerShape(tileSize * 0.27f)
            val shadeModifier = if (index > 0) {
                Modifier.clip(tileShape).drawWithContent {
                    drawContent()
                    drawRect(backShade)
                }
            } else {
                Modifier
            }
            if (drawHalo) {
                val haloShape = RoundedCornerShape(tileSize * 0.27f + halo)
                Box(
                    Modifier
                        .offset(y = offsetY - halo)
                        .size(tileSize + halo * 2)
                        .background(outline, haloShape)
                        .padding(halo),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(shadeModifier) {
                        paneTile(panes[index].id, tileSize)
                    }
                }
            } else {
                Box(Modifier.offset(y = offsetY).then(shadeModifier)) {
                    paneTile(panes[index].id, tileSize)
                }
            }
        }
    }
}

private data class MarkIcon(@DrawableRes val id: Int, val fullBleed: Boolean = false)

// Exhaustive dispatch guarantees every ProgramMark maps to a drawable, a drawn tool mark, shell, or initial.
private fun ProgramMark.drawableIcon(): MarkIcon? = when (this) {
    ProgramMark.Pi -> MarkIcon(R.drawable.ic_agent_pi)

    ProgramMark.Claude -> MarkIcon(R.drawable.ic_agent_claude)

    ProgramMark.Codex -> MarkIcon(R.drawable.ic_agent_codex)

    ProgramMark.Gemini -> MarkIcon(R.drawable.ic_agent_gemini)

    ProgramMark.Cursor -> MarkIcon(R.drawable.ic_agent_cursor)

    ProgramMark.OpenCode -> MarkIcon(R.drawable.ic_agent_opencode)

    ProgramMark.Copilot -> MarkIcon(R.drawable.ic_agent_copilot)

    ProgramMark.Antigravity -> MarkIcon(R.drawable.ic_agent_antigravity)

    ProgramMark.Devin -> MarkIcon(R.drawable.ic_agent_devin)

    ProgramMark.Droid -> MarkIcon(R.drawable.ic_agent_droid, fullBleed = true)

    ProgramMark.OhMyPi -> MarkIcon(R.drawable.ic_agent_oh_my_pi)

    ProgramMark.Crush -> MarkIcon(R.drawable.ic_agent_crush)

    ProgramMark.Grok -> MarkIcon(R.drawable.ic_agent_grok)

    ProgramMark.Amp -> MarkIcon(R.drawable.ic_agent_amp)

    ProgramMark.Cline -> MarkIcon(R.drawable.ic_agent_cline)

    ProgramMark.Qoder -> MarkIcon(R.drawable.ic_agent_qoder)

    ProgramMark.Qwen -> MarkIcon(R.drawable.ic_agent_qwen)

    ProgramMark.Kimi -> MarkIcon(R.drawable.ic_agent_kimi)

    ProgramMark.Muse -> MarkIcon(R.drawable.ic_agent_muse)

    ProgramMark.CodeBuddy -> MarkIcon(R.drawable.ic_agent_codebuddy)

    ProgramMark.Trae -> MarkIcon(R.drawable.ic_agent_trae, fullBleed = true)

    ProgramMark.MiniMax -> MarkIcon(R.drawable.ic_agent_minimax)

    ProgramMark.Fx -> MarkIcon(R.drawable.ic_agent_fx)

    ProgramMark.Shell, ProgramMark.Other,
    ProgramMark.Vim, ProgramMark.Emacs, ProgramMark.Docker, ProgramMark.Node,
    ProgramMark.Python, ProgramMark.Git, ProgramMark.Ssh, ProgramMark.Top,
    -> null
}

/** The one colour a drawn tool mark may carry beside its ink; most carry none. */
private fun ProgramMark.toolAccent(): Color = when (this) {
    ProgramMark.Node -> Color(0xFF3C873A)
    ProgramMark.Python -> Color(0xFF3776AB)
    ProgramMark.Docker -> Color(0xFF1D63ED)
    ProgramMark.Git -> Color(0xFFF05032)
    ProgramMark.Vim -> Color(0xFF019733)
    else -> Color.Unspecified
}

/** Caches [mark] geometry in a square canvas on a 24-unit grid so redraws allocate nothing. */
private fun CacheDrawScope.cacheToolMark(mark: ProgramMark, ink: Color, accent: Color): DrawResult {
    val u = size.width / 24f
    val strokePx = 2f * u
    val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val tint = if (accent == Color.Unspecified) ink else accent
    return when (mark) {
        // The editor's V, on a green diamond's corner.
        ProgramMark.Vim -> {
            val diamond = Path().apply {
                moveTo(12f * u, 2.5f * u)
                lineTo(21.5f * u, 12f * u)
                lineTo(12f * u, 21.5f * u)
                lineTo(2.5f * u, 12f * u)
                close()
            }
            val vee = Path().apply {
                moveTo(8f * u, 8f * u)
                lineTo(12f * u, 16f * u)
                lineTo(16f * u, 8f * u)
            }
            onDrawBehind {
                drawPath(diamond, tint, style = stroke)
                drawPath(vee, ink, style = stroke)
            }
        }

        // An E in a ring.
        ProgramMark.Emacs -> {
            val center = p(12f, 12f)
            val radius = 9f * u
            val ePath = Path().apply {
                moveTo(15f * u, 8f * u)
                lineTo(9f * u, 8f * u)
                lineTo(9f * u, 16f * u)
                lineTo(15f * u, 16f * u)
            }
            val barStart = p(9f, 12f)
            val barEnd = p(13.5f, 12f)
            onDrawBehind {
                drawCircle(ink, radius, center, style = stroke)
                drawPath(ePath, ink, style = stroke)
                drawLine(ink, barStart, barEnd, strokePx, StrokeCap.Round)
            }
        }

        // Containers stacked on a hull.
        ProgramMark.Docker -> {
            val boxes = arrayOf(p(5f, 10f), p(9f, 10f), p(13f, 10f), p(9f, 6f))
            val boxSize = Size(3.2f * u, 3.2f * u)
            val boxCorner = CornerRadius(0.6f * u)
            val hull = Path().apply {
                moveTo(2.5f * u, 14.5f * u)
                lineTo(19f * u, 14.5f * u)
                quadraticTo(21f * u, 14.5f * u, 21.5f * u, 12.5f * u)
                moveTo(2.5f * u, 14.5f * u)
                quadraticTo(4f * u, 20f * u, 11f * u, 20f * u)
                quadraticTo(17f * u, 20f * u, 19f * u, 14.5f * u)
            }
            onDrawBehind {
                for (pos in boxes) drawRoundRect(tint, pos, boxSize, boxCorner)
                drawPath(hull, tint, style = stroke)
            }
        }

        // A hexagon.
        ProgramMark.Node -> {
            val hex = Path().apply {
                for (i in 0..5) {
                    val a = (PI / 6 + i * PI / 3).toFloat()
                    val x = 12f + cos(a) * 9f
                    val y = 12f + sin(a) * 9f
                    if (i == 0) moveTo(x * u, y * u) else lineTo(x * u, y * u)
                }
                close()
            }
            onDrawBehind { drawPath(hex, tint, style = stroke) }
        }

        // Two interlocking hooks.
        ProgramMark.Python -> {
            val hookA = Path().apply {
                moveTo(12f * u, 11f * u)
                lineTo(7f * u, 11f * u)
                quadraticTo(4f * u, 11f * u, 4f * u, 14f * u)
                lineTo(4f * u, 16f * u)
                quadraticTo(4f * u, 19f * u, 7f * u, 19f * u)
                lineTo(9f * u, 19f * u)
                moveTo(9f * u, 11f * u)
                lineTo(9f * u, 7f * u)
                quadraticTo(9f * u, 4f * u, 12f * u, 4f * u)
                lineTo(15f * u, 4f * u)
                quadraticTo(18f * u, 4f * u, 18f * u, 7f * u)
                lineTo(18f * u, 10f * u)
            }
            val hookB = Path().apply {
                moveTo(12f * u, 13f * u)
                lineTo(17f * u, 13f * u)
                quadraticTo(20f * u, 13f * u, 20f * u, 10f * u)
                moveTo(15f * u, 13f * u)
                lineTo(15f * u, 17f * u)
                quadraticTo(15f * u, 20f * u, 12f * u, 20f * u)
                lineTo(9f * u, 20f * u)
            }
            onDrawBehind {
                drawPath(hookA, tint, style = stroke)
                drawPath(hookB, ink, style = stroke)
            }
        }

        // A branch leaving its trunk.
        ProgramMark.Git -> {
            val trunkStart = p(7f, 4f)
            val trunkEnd = p(7f, 20f)
            val branch = Path().apply {
                moveTo(17f * u, 9f * u)
                quadraticTo(17f * u, 14f * u, 7f * u, 15f * u)
            }
            val r = 2.4f * u
            val head = p(17f, 7f)
            onDrawBehind {
                drawLine(tint, trunkStart, trunkEnd, strokePx, StrokeCap.Round)
                drawPath(branch, tint, style = stroke)
                drawCircle(tint, r, head, style = stroke)
                drawCircle(tint, r, trunkStart)
                drawCircle(tint, r, trunkEnd)
            }
        }

        // A remote machine: a screen with a prompt and a link.
        ProgramMark.Ssh -> {
            val screenPos = p(3f, 4f)
            val screenSize = Size(18f * u, 13f * u)
            val screenCorner = CornerRadius(2f * u)
            val prompt = Path().apply {
                moveTo(7f * u, 8.5f * u)
                lineTo(9.5f * u, 10.5f * u)
                lineTo(7f * u, 12.5f * u)
            }
            val stemStart = p(12f, 20f)
            val stemEnd = p(12f, 17f)
            val baseStart = p(8f, 20f)
            val baseEnd = p(16f, 20f)
            onDrawBehind {
                drawRoundRect(ink, screenPos, screenSize, screenCorner, style = stroke)
                drawPath(prompt, ink, style = stroke)
                drawLine(ink, stemStart, stemEnd, strokePx, StrokeCap.Round)
                drawLine(ink, baseStart, baseEnd, strokePx, StrokeCap.Round)
            }
        }

        // Bars of a meter.
        ProgramMark.Top -> {
            val b1s = p(6f, 19f)
            val b1e = p(6f, 13f)
            val b2s = p(10f, 19f)
            val b2e = p(10f, 7f)
            val b3s = p(14f, 19f)
            val b3e = p(14f, 10f)
            val b4s = p(18f, 19f)
            val b4e = p(18f, 5f)
            onDrawBehind {
                drawLine(ink, b1s, b1e, strokePx, StrokeCap.Round)
                drawLine(ink, b2s, b2e, strokePx, StrokeCap.Round)
                drawLine(ink, b3s, b3e, strokePx, StrokeCap.Round)
                drawLine(ink, b4s, b4e, strokePx, StrokeCap.Round)
            }
        }

        else -> error("Unhandled tool mark: $mark")
    }
}
