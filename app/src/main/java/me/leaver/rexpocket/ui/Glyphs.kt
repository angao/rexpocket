package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.HostIcon

// The marks and the round controls that carry them. Icons are Material Symbols Rounded, the
// platform's own set, as vector drawables in res/drawable: one grid, one weight, one corner, so a
// back arrow, a chevron and a keyboard read as one family at every size.

/** Drawable resource for each selectable [HostIcon]. */
@get:DrawableRes
internal val HostIcon.drawableRes: Int
    get() = when (this) {
        HostIcon.Globe -> R.drawable.ic_host_globe
        HostIcon.Cloud -> R.drawable.ic_host_cloud
        HostIcon.Server -> R.drawable.ic_host_server
        HostIcon.MacBook -> R.drawable.ic_host_macbook
        HostIcon.MacMini -> R.drawable.ic_host_mac_mini
        HostIcon.MacStudio -> R.drawable.ic_host_mac_studio
        HostIcon.Desktop -> R.drawable.ic_host
    }

/** Display label resource for each selectable [HostIcon]. */
@get:StringRes
internal val HostIcon.labelRes: Int
    get() = when (this) {
        HostIcon.Globe -> R.string.host_icon_globe
        HostIcon.Cloud -> R.string.host_icon_cloud
        HostIcon.Server -> R.string.host_icon_server
        HostIcon.MacBook -> R.string.host_icon_macbook
        HostIcon.MacMini -> R.string.host_icon_mac_mini
        HostIcon.MacStudio -> R.string.host_icon_mac_studio
        HostIcon.Desktop -> R.string.host_icon_desktop
    }

/** One icon, tinted; the control around it says what it does. */
@Composable
internal fun Glyph(@DrawableRes id: Int, tint: Color, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    Icon(painterResource(id), contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/**
 * A round control: a [plate] of [size], the icon in it, and a touch target of at least 48 dp
 * however small the plate is drawn. Without a plate it is the platform's plain icon button.
 */
@Composable
internal fun RoundButton(
    @DrawableRes icon: Int,
    spoken: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    plate: Color? = null,
    floating: Boolean = false,
    tint: Color = Colors.ink,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .minimumInteractiveComponentSize()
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
                .then(
                    if (plate != null && !floating) Modifier.glassPressScale(
                        interaction,
                        pressedScale = 0.93f
                    ) else Modifier
                )
                .size(size)
                .then(
                    if (floating) {
                        Modifier.floating(touch = if (enabled) GlassTouch.Lift else GlassTouch.None)
                    } else {
                        Modifier.clip(CircleShape)
                    },
                )
                .then(if (plate != null) Modifier.background(plate) else Modifier)
                .indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, tint, size = iconSize)
        }
    }
}

/**
 * Sidebar toggle shared between the expanded sidebar header and the collapsed terminal top bar:
 * floating circular Liquid Glass in the top bar (matching the flanking More button), and a quiet
 * borderless circular tonal button inside the sidebar header.
 */
@Composable
internal fun SidebarToggleButton(
    collapsed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoken = stringResource(if (collapsed) R.string.action_show_sidebar else R.string.action_hide_sidebar)
    if (collapsed) {
        RoundButton(
            icon = R.drawable.ic_sidebar_open,
            spoken = spoken,
            onClick = onClick,
            modifier = modifier,
            floating = true,
            size = 50.dp,
            iconSize = 22.dp,
        )
    } else {
        RoundButton(
            icon = R.drawable.ic_sidebar_close,
            spoken = spoken,
            onClick = onClick,
            modifier = modifier,
            plate = Colors.key,
            tint = Colors.muted,
            size = 36.dp,
            iconSize = 18.dp,
        )
    }
}

/**
 * The Liquid Glass surface of a control that floats over content - a pill, dock, or circle.
 * Uses real-time blurred & refracted backdrop sampling on API 33+ when a [LocalGlassBackdrop] is
 * provided, with directional specular bevel rims and soft depth shadows in both light and dark modes.
 * [touch] says how it answers a finger: [GlassTouch.Lift] for a single action, [GlassTouch.Ripple]
 * for a group of keys.
 */
@Composable
internal fun Modifier.floating(shape: Shape = CircleShape, touch: GlassTouch = GlassTouch.None): Modifier =
    this.liquidGlass(shape = shape, touch = touch)

/**
 * A terminal prompt on a rounded plate that follows the current appearance. The prompt is drawn
 * so it sits optically centred at every size.
 */
@Composable
internal fun TerminalTile(modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val shape = RoundedCornerShape(size * 0.27f)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Colors.badge)
            .background(ProminentTopSheenBrush)
            .border(0.5.dp, if (Colors.isDark) Color(0x14FFFFFF) else Color(0x1C0E1A16), shape),
        contentAlignment = Alignment.Center,
    ) {
        val badgeInk = Colors.badgeInk
        Box(
            Modifier
                .size(size * 0.5f)
                .drawWithCache {
                    val w = this.size.width
                    val h = this.size.height
                    val strokePx = (w * 0.12f).coerceAtLeast(1.5.dp.toPx())
                    val stroke = Stroke(strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val chevron = Path().apply {
                        moveTo(w * 0.12f, h * 0.24f)
                        lineTo(w * 0.42f, h * 0.5f)
                        lineTo(w * 0.12f, h * 0.76f)
                    }
                    val lineStart = Offset(w * 0.54f, h * 0.78f)
                    val lineEnd = Offset(w * 0.9f, h * 0.78f)
                    onDrawBehind {
                        drawPath(chevron, badgeInk, style = stroke)
                        drawLine(badgeInk, lineStart, lineEnd, strokePx, cap = StrokeCap.Round)
                    }
                },
        )
    }
}

/** A status dot; with a [ring] it is cut out of what it sits on, as a badge on a tile is. */
@Composable
internal fun Dot(color: Color, size: Dp, modifier: Modifier = Modifier, ring: Color? = null) {
    if (ring == null) {
        Box(modifier.size(size).clip(CircleShape).background(color))
    } else {
        Box(
            modifier.size(size + 4.dp).clip(CircleShape).background(ring).padding(2.dp).clip(CircleShape)
                .background(color)
        )
    }
}
