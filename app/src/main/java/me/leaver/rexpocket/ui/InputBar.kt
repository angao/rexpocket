package me.leaver.rexpocket.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BuiltinKey
import me.leaver.rexpocket.core.CustomKeyAction
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.KeyModifiers
import me.leaver.rexpocket.core.KeyPress
import me.leaver.rexpocket.core.Latch
import me.leaver.rexpocket.core.Mod
import me.leaver.rexpocket.data.QuickCommand
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

// The bar under the terminal: the keys a phone keyboard does not have, in floating groups.

/**
 * The bar under the terminal: three floating capsules on the terminal's paper. The left holds
 * Command Palette and Compose Input; the center scrolls through terminal keys and symbols; the
 * right keeps the arrow stick and keyboard toggle in a fixed spot.
 *
 * The center pill starts with Esc, Tab, `ctrl`, C-c, optional Alt/Shift, Return, common symbols
 * (`/`, `-`, `|`, `~`), paste, and the file picker. C-c is red while the program works or waits.
 * `ctrl` applies to the next key, from this row or from the phone keyboard; a quick second tap
 * locks it on, and holding it opens the control-chord grid. Return held sends shift-Return for a
 * newline in an agent's prompt.
 *
 * The paperclip is the dock's way to send a file or an image: it opens the platform's picker, and
 * goes quiet while the file picked last is still on its way.
 */
@Composable
internal fun KeyBar(
    mods: KeyModifiers,
    /** True while the program in the pane works or waits: C-c is then the key that stops it. */
    busy: Boolean,
    imeUp: Boolean,
    composeOpen: Boolean,
    onCommandPalette: () -> Unit,
    onComposeToggle: () -> Unit,
    onMod: (Mod) -> Unit,
    onKey: (key: KeyPress, own: Set<Mod>) -> Unit,
    onText: (String) -> Unit,
    onPaste: () -> Unit,
    /** Null while an upload is running: a second file would only be dropped. */
    onAttach: (() -> Unit)?,
    onKeyboard: () -> Unit,
    items: List<KeyBarItem>,
) {
    val haptics = LocalHapticFeedback.current
    val scroll = rememberScrollState()
    Row(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(GROUP_GAP, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left utility capsule: Command Palette + Compose Input toggle (Android-native Material icons).
        Row(
            Modifier.height(
                BAR_HEIGHT,
            ).liquidGlass(CapsuleShape, touch = GlassTouch.Ripple).padding(horizontal = PILL_PAD),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Key(
                label = stringResource(R.string.command_palette),
                modifier = Modifier.width(SIDE_KEY_WIDTH),
                icon = R.drawable.ic_bolt,
            ) { onCommandPalette() }
            Key(
                label = stringResource(R.string.compose_toggle),
                modifier = Modifier.width(SIDE_KEY_WIDTH),
                color = if (composeOpen) Colors.accent else Colors.ink,
                plate = if (composeOpen) Colors.keyOn else Colors.clear,
                icon = R.drawable.ic_compose,
            ) { onComposeToggle() }
        }

        // Center scrollable key capsule: clusters tightly with side capsules when keys fit,
        // and expands to fill remaining space with horizontal scroll when overflowing.
        if (items.isNotEmpty()) {
            Box(
                Modifier
                    .weight(1f, fill = false)
                    .height(BAR_HEIGHT)
                    .liquidGlass(CapsuleShape, touch = GlassTouch.Ripple)
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = 0.88f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    ),
            ) {
                Row(
                    Modifier
                        .fillMaxHeight()
                        .drawWithCache {
                            val fadePx = 24.dp.toPx()
                            val leftBrush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, Color.Black),
                                startX = 0f,
                                endX = fadePx,
                            )
                            val rightBrush = Brush.horizontalGradient(
                                colors = listOf(Color.Black, Color.Transparent),
                                startX = (size.width - fadePx).coerceAtLeast(0f),
                                endX = size.width,
                            )
                            val layerPaint = Paint()
                            onDrawWithContent {
                                val fadeBackward = scroll.canScrollBackward
                                val fadeForward = scroll.canScrollForward
                                val rtl = layoutDirection == LayoutDirection.Rtl
                                val fadeLeft = if (rtl) fadeForward else fadeBackward
                                val fadeRight = if (rtl) fadeBackward else fadeForward
                                if (!fadeLeft && !fadeRight) {
                                    drawContent()
                                    return@onDrawWithContent
                                }
                                drawIntoCanvas { canvas ->
                                    canvas.saveLayer(size.toRect(), layerPaint)
                                    try {
                                        drawContent()
                                        if (fadeLeft) {
                                            drawRect(
                                                brush = leftBrush,
                                                size = size.copy(width = fadePx),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                        if (fadeRight) {
                                            drawRect(
                                                brush = rightBrush,
                                                topLeft = Offset(size.width - fadePx, 0f),
                                                size = size.copy(width = fadePx),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                    } finally {
                                        canvas.restore()
                                    }
                                }
                            }
                        }
                        .horizontalScroll(scroll)
                        .padding(horizontal = CENTER_PILL_PAD),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val keyMod = Modifier.widthIn(min = KEY_MIN_WIDTH, max = KEY_MAX_WIDTH).height(KEY_HEIGHT)
                    val fixedKey = Modifier.width(KEY_MIN_WIDTH).height(KEY_HEIGHT)
                    for (item in items) {
                        key(item.id) {
                            when (item) {
                                is KeyBarItem.Builtin -> when (val b = item.key) {
                                    BuiltinKey.Ctrl -> CtrlKey(
                                        latch = mods[Mod.Ctrl],
                                        modifier = keyMod,
                                        onTap = { onMod(Mod.Ctrl) },
                                    ) { letter ->
                                        onKey(
                                            KeyPress("key_$letter", letter.code, text = letter.toString()),
                                            setOf(Mod.Ctrl),
                                        )
                                    }

                                    else -> {
                                        val icon = builtinKeyIcon(b)
                                        val mod = b.modifier
                                        val latch = mod?.let { mods[it] }
                                        val modDesc = latch?.let { modState(it) }
                                        val baseMod = if (icon != null) fixedKey else keyMod
                                        Key(
                                            label = builtinKeyCapLabel(b),
                                            modifier = if (modDesc != null) {
                                                baseMod.semantics { stateDescription = modDesc }
                                            } else {
                                                baseMod
                                            },
                                            color = when {
                                                latch != null -> modInk(latch)
                                                b == BuiltinKey.CtrlC && busy -> Colors.danger
                                                b == BuiltinKey.Attach && onAttach == null -> Colors.muted
                                                else -> Colors.ink
                                            },
                                            plate = if (latch != null) modPlate(latch) else Colors.clear,
                                            icon = icon,
                                            onLongClick = if (b == BuiltinKey.Enter) {
                                                (
                                                    {
                                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        onKey(KeyPress("enter", 0), setOf(Mod.Shift))
                                                    }
                                                    )
                                            } else {
                                                null
                                            },
                                        ) {
                                            when {
                                                mod != null -> onMod(mod)
                                                b == BuiltinKey.Paste -> onPaste()
                                                b == BuiltinKey.Attach -> onAttach?.invoke()
                                                else -> onKey(b.press!!, b.ownMods)
                                            }
                                        }
                                    }
                                }

                                is KeyBarItem.Custom -> Key(
                                    label = item.label,
                                    modifier = keyMod,
                                ) {
                                    when (val action = item.action) {
                                        is CustomKeyAction.Text -> onText(action.text)
                                        is CustomKeyAction.Key -> onKey(action.toKeyPress(), action.mods)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Right control capsule: directional stick + keyboard toggle.
        Row(
            Modifier.height(
                BAR_HEIGHT,
            ).liquidGlass(CapsuleShape, touch = GlassTouch.Ripple).padding(horizontal = PILL_PAD),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArrowStick(
                modifier = Modifier.width(SIDE_KEY_WIDTH).height(KEY_HEIGHT),
                dismissKey = imeUp to composeOpen,
            ) { code -> onKey(KeyPress(code, 0), emptySet()) }
            Key(
                stringResource(R.string.key_keyboard),
                Modifier.width(SIDE_KEY_WIDTH),
                icon = if (imeUp) R.drawable.ic_keyboard_hide else R.drawable.ic_keyboard,
            ) { onKeyboard() }
        }
    }
}

internal fun builtinKeyIcon(key: BuiltinKey): Int? = when (key) {
    BuiltinKey.Tab -> R.drawable.ic_tab_key
    BuiltinKey.Shift -> R.drawable.ic_shift
    BuiltinKey.Enter -> R.drawable.ic_return
    BuiltinKey.ArrowLeft -> R.drawable.ic_arrow_left
    BuiltinKey.ArrowUp -> R.drawable.ic_arrow_up
    BuiltinKey.ArrowDown -> R.drawable.ic_arrow_down
    BuiltinKey.ArrowRight -> R.drawable.ic_arrow_right
    BuiltinKey.Paste -> R.drawable.ic_paste
    BuiltinKey.Attach -> R.drawable.ic_attach_file
    else -> null
}

@Composable
internal fun builtinKeyCapLabel(key: BuiltinKey): String = when (key) {
    BuiltinKey.Enter -> stringResource(R.string.action_enter)
    BuiltinKey.Paste -> stringResource(R.string.key_paste)
    BuiltinKey.Attach -> stringResource(R.string.upload_attach)
    else -> key.shortLabel
}

/**
 * Floating multiline compose bar above the key bar (aligned with Rex iOS's Compose Input):
 * lets users draft prompts with full Android IME, voice input, and multiline editing before
 * sending them cleanly to the active terminal or coding agent.
 */
@Composable
internal fun ComposeInputBar(
    targetName: String,
    draft: TextFieldState,
    onAttach: (() -> Unit)?,
    onSend: () -> Unit,
    focusRequester: FocusRequester,
    quickCommands: List<QuickCommand>,
    onQuickCommand: (QuickCommand) -> Unit,
) {
    val isEmpty by remember(draft) { derivedStateOf { draft.text.isEmpty() } }
    val canSend by remember(draft) { derivedStateOf { draft.text.isNotBlank() } }
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(top = 6.dp)
            .liquidGlass(RoundedCornerShape(Radius.card))
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
    ) {
        if (quickCommands.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (cmd in quickCommands) {
                    val chipShape = RoundedCornerShape(Radius.chip)
                    val chipInteraction = remember(cmd.id) { MutableInteractionSource() }
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .clickable(
                                interactionSource = chipInteraction,
                                indication = null,
                                role = Role.Button,
                            ) { onQuickCommand(cmd) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .glassPressScale(chipInteraction, pressedScale = 0.95f)
                                .clip(chipShape)
                                .background(Colors.key)
                                .indication(chipInteraction, LocalIndication.current)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                cmd.label,
                                color = Colors.ink,
                                fontSize = TextStyles.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp, max = 112.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (isEmpty) {
                Text(
                    stringResource(R.string.compose_hint, targetName),
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                state = draft,
                textStyle = TextStyle(color = Colors.ink, fontSize = TextStyles.body),
                cursorBrush = SolidColor(Colors.accent),
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            RoundButton(
                icon = R.drawable.ic_add,
                spoken = stringResource(R.string.upload_attach),
                onClick = onAttach ?: {},
                plate = Colors.key,
                tint = if (onAttach != null) Colors.ink else Colors.muted,
                size = 34.dp,
                iconSize = 20.dp,
                enabled = onAttach != null,
            )
            RoundButton(
                icon = R.drawable.ic_arrow_up,
                spoken = stringResource(R.string.compose_send),
                onClick = onSend,
                plate = if (canSend) Colors.accentFill else Colors.key,
                tint = if (canSend) Colors.onAccent else Colors.muted,
                size = 34.dp,
                iconSize = 20.dp,
                enabled = canSend,
            )
        }
    }
}

/**
 * The four arrows behind one key. A tap pins the arrow pad above it, four keys laid out as on a
 * desk keyboard, each sending its arrow on a tap and repeating while held; it stays until the key
 * is tapped again, so a menu can be walked one tap at a time.
 *
 * Pressed and slid, the key is a stick instead: the arrow goes once as the finger crosses into its
 * direction, and only once - back through the middle and out again sends the next. Pushed on out
 * to the rim, it repeats until the finger eases back. A slide across a diagonal keeps the arrow it
 * had a little longer, so the direction does not flicker between two.
 *
 * The stick's face shows above the bar while it is held, so the finger does not hide which way it
 * points. The gesture is the stick's own, so the bar and the pane never take it for a scroll.
 */
private enum class StickPhase { Idle, Pressed, Steering }

private val ARROW_KEYS = listOf(
    BuiltinKey.ArrowLeft,
    BuiltinKey.ArrowUp,
    BuiltinKey.ArrowDown,
    BuiltinKey.ArrowRight,
)

private fun aboveAnchorPositionProvider(
    edgePx: Int,
    gap: (IntRect) -> Int,
    flipBelow: Boolean = false,
    onPlaced: ((IntRect) -> Unit)? = null,
): PopupPositionProvider = object : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2)
            .coerceIn(edgePx, maxOf(edgePx, windowSize.width - popupContentSize.width - edgePx))
        val above = anchorBounds.top - popupContentSize.height - gap(anchorBounds)
        val y = if (flipBelow) {
            (if (above >= edgePx) above else anchorBounds.bottom + edgePx)
                .coerceIn(edgePx, maxOf(edgePx, windowSize.height - popupContentSize.height - edgePx))
        } else {
            above.coerceAtLeast(0)
        }
        return IntOffset(x, y).also { onPlaced?.invoke(IntRect(it, popupContentSize)) }
    }
}

@Composable
private fun ArrowStick(dismissKey: Any, modifier: Modifier = Modifier, onArrow: (String) -> Unit) {
    var phase by remember { mutableStateOf(StickPhase.Idle) }
    var steerDirection by remember { mutableStateOf<String?>(null) }
    var steerKnob by remember { mutableStateOf(Offset.Zero) }
    var pinned by remember { mutableStateOf(false) }
    LaunchedEffect(dismissKey) {
        pinned = false
    }
    val arrow by rememberUpdatedState(onArrow)
    val haptics = LocalHapticFeedback.current
    val config = LocalViewConfiguration.current
    val deadZone = with(LocalDensity.current) { STICK_DEAD_ZONE.toPx() }.coerceAtLeast(config.touchSlop)
    val label = stringResource(R.string.key_arrows)
    val pinnedState = stringResource(if (pinned) R.string.arrows_pinned else R.string.mod_off)
    val edge = with(LocalDensity.current) { POPUP_EDGE.roundToPx() }
    val above = remember(edge) {
        // Kept off the screen's edge, where the system's back gesture lives.
        aboveAnchorPositionProvider(edgePx = edge, gap = { it.height / 3 })
    }
    val active = phase != StickPhase.Idle || pinned
    Box(
        modifier.clip(CircleShape)
            .background(if (active) Colors.keyOn else Colors.clear)
            .semantics {
                contentDescription = label
                stateDescription = pinnedState
                role = Role.Button
                onClick {
                    pinned = !pinned
                    true
                }
                customActions = ARROW_KEYS.map { key ->
                    CustomAccessibilityAction(key.shortLabel) {
                        arrow(key.press!!.code)
                        true
                    }
                }
            }
            .pointerInput(deadZone) {
                coroutineScope {
                    awaitEachGesture {
                        // Taken before the parents see it, so a slide is the stick's, not a scroll.
                        val down = awaitFirstDown(pass = PointerEventPass.Initial)
                        down.consume()
                        phase = StickPhase.Pressed
                        var repeating: Job? = null
                        var tapped = false
                        try {
                            while (true) {
                                val change =
                                    awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                                        ?: break
                                change.consume()
                                if (!change.pressed) {
                                    // A press that never became a slide is a tap: it pins the pad,
                                    // or puts it away.
                                    val inside = change.position.x in 0f..size.width.toFloat() &&
                                        change.position.y in 0f..size.height.toFloat()
                                    tapped = phase != StickPhase.Steering && inside
                                    break
                                }
                                val delta = change.position - down.position
                                if (phase != StickPhase.Steering && delta.getDistance() < config.touchSlop) continue
                                val prevDir = if (phase == StickPhase.Steering) steerDirection else null
                                val next = stickDirection(delta, deadZone, prevDir)
                                steerDirection = next
                                steerKnob = delta
                                if (phase != StickPhase.Steering) phase = StickPhase.Steering
                                if (next != prevDir) {
                                    repeating?.cancel()
                                    repeating = null
                                    if (next == null) continue
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    arrow(next)
                                }
                                val current = next ?: continue
                                val atRim = stickRepeats(delta, deadZone)
                                if (atRim && repeating == null) {
                                    repeating = launch {
                                        delay(STICK_REPEAT_DELAY_MS.milliseconds)
                                        while (isActive) {
                                            arrow(current)
                                            delay(STICK_REPEAT_MS.milliseconds)
                                        }
                                    }
                                } else if (!atRim && repeating != null) {
                                    repeating.cancel()
                                    repeating = null
                                }
                            }
                        } finally {
                            repeating?.cancel()
                            phase = StickPhase.Idle
                            steerDirection = null
                            steerKnob = Offset.Zero
                        }
                        if (tapped) pinned = !pinned
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Glyph(R.drawable.ic_joystick, if (active) Colors.accent else Colors.ink, size = 22.dp)
        if (phase == StickPhase.Steering) {
            Popup(
                popupPositionProvider = above,
                properties = PopupProperties(focusable = false, clippingEnabled = false),
            ) {
                CompositionLocalProvider(LocalGlassBackdrop provides null) {
                    Box(Modifier.padding(10.dp)) {
                        StickFace(
                            direction = { steerDirection },
                            knob = { steerKnob },
                            deadZone = deadZone,
                        )
                    }
                }
            }
        } else if (pinned) {
            // Not focusable, so the phone keyboard stays up with it; it goes when the key is tapped.
            Popup(popupPositionProvider = above, properties = PopupProperties(focusable = false)) {
                CompositionLocalProvider(LocalGlassBackdrop provides null) {
                    Box(Modifier.padding(10.dp)) {
                        ArrowPad { code -> arrow(code) }
                    }
                }
            }
        }
    }
}

/** The pinned arrow pad: up over left, down and right, as the arrows sit on a desk keyboard. */
@Composable
private fun ArrowPad(onArrow: (String) -> Unit) {
    Column(
        Modifier.liquidGlass(
            shape = RoundedCornerShape(Radius.card),
            elevation = 8.dp,
        ).padding(PAD_INSET),
        verticalArrangement = Arrangement.spacedBy(PAD_GAP),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PadKey(BuiltinKey.ArrowUp, onArrow)
        Row(horizontalArrangement = Arrangement.spacedBy(PAD_GAP)) {
            PadKey(BuiltinKey.ArrowLeft, onArrow)
            PadKey(BuiltinKey.ArrowDown, onArrow)
            PadKey(BuiltinKey.ArrowRight, onArrow)
        }
    }
}

/**
 * One arrow of the pad: sent as the finger lands, and again and again once it has stayed down past
 * the repeat delay, until it lifts. Holding is deliberate here, so repeating is what it asks for.
 */
@Composable
private fun PadKey(key: BuiltinKey, onArrow: (String) -> Unit) {
    val code = key.press!!.code
    val icon = builtinKeyIcon(key)!!
    val label = key.shortLabel
    var pressed by remember { mutableStateOf(false) }
    val arrow by rememberUpdatedState(onArrow)
    val haptics = LocalHapticFeedback.current
    val pressScale = animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = GLASS_PRESS_SPRING,
        label = "padKeyScale",
    )
    Box(
        Modifier
            .graphicsLayer {
                val s = pressScale.value
                scaleX = s
                scaleY = s
            }
            .size(PAD_KEY).clip(RoundedCornerShape(Radius.chip))
            .background(if (pressed) Colors.keyOn else Colors.key)
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick {
                    arrow(code)
                    true
                }
            }
            .pointerInput(code) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        pressed = true
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        arrow(code)
                        val repeating = launch {
                            delay(STICK_REPEAT_DELAY_MS.milliseconds)
                            while (isActive) {
                                arrow(code)
                                delay(STICK_REPEAT_MS.milliseconds)
                            }
                        }
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                change.consume()
                                if (!change.pressed) break
                            }
                        } finally {
                            repeating.cancel()
                            pressed = false
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, if (pressed) Colors.accent else Colors.ink, size = 24.dp)
    }
}

/** The arrow a slide of [delta] points at, or null inside the middle. */
internal fun stickDirection(delta: Offset, deadZone: Float, previous: String?): String? {
    if (delta.getDistance() < deadZone) return null
    val x = abs(delta.x)
    val y = abs(delta.y)
    val horizontal = previous == "arrow_left" || previous == "arrow_right"
    val vertical = previous == "arrow_up" || previous == "arrow_down"
    val across = when {
        horizontal -> x >= y * STICK_HYSTERESIS
        vertical -> y < x * STICK_HYSTERESIS
        else -> x > y
    }
    return if (across) {
        if (delta.x < 0) "arrow_left" else "arrow_right"
    } else {
        if (delta.y < 0) "arrow_up" else "arrow_down"
    }
}

/** Whether a slide of [delta] has the stick out at its rim, where the arrow it points at repeats. */
internal fun stickRepeats(delta: Offset, deadZone: Float): Boolean = delta.getDistance() >= deadZone * STICK_RIM

/** The stick seen from above: a ring, the quarter it points at in the action colour, and the knob. */
@Composable
private fun StickFace(direction: () -> String?, knob: () -> Offset, deadZone: Float) {
    val edge = Colors.edge
    val lit = Colors.accent
    val ink = Colors.ink
    val density = LocalDensity.current
    val rimStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    Canvas(Modifier.size(STICK_FACE).liquidGlass(elevation = 8.dp)) {
        val currentDirection = direction()
        val currentKnob = knob()
        val r = size.minDimension / 2
        if (currentDirection != null) {
            val start = when (currentDirection) {
                "arrow_right" -> -45f
                "arrow_down" -> 45f
                "arrow_left" -> 135f
                else -> 225f
            }
            drawArc(lit.copy(alpha = 0.35f), startAngle = start, sweepAngle = 90f, useCenter = true)
        }
        drawCircle(edge, r * 0.36f)
        // The knob follows the finger out to the rim, where the arrow repeats; it turns the action
        // colour there, so a repeat is never a surprise.
        val distance = currentKnob.getDistance()
        val reach = r * 0.62f
        val rim = deadZone * STICK_RIM
        val travel = if (distance > 0f) currentKnob * (minOf(distance, rim) / rim * reach / distance) else Offset.Zero
        val repeating = currentDirection != null && distance >= rim
        drawCircle(edge, reach, style = rimStroke)
        drawCircle(
            if (repeating) {
                lit
            } else if (currentDirection != null) {
                lit.copy(alpha = 0.7f)
            } else {
                ink
            },
            r * 0.18f,
            center + travel,
        )
    }
}

/**
 * The control chords a shell and an agent use, behind a held `ctrl`: end of input, suspend, history
 * search, clear, line start and end, delete a word, delete to the line start, and a newline.
 * Interrupt is not here: C-c has a key of its own in the row.
 */
private val CTRL_CHORDS = listOf('d', 'z', 'r', 'l', 'a', 'e', 'w', 'u', 'j')

/** The bar's capsule and key dimensions (46 dp tall capsules, 42x40 dp center keys, 40x40 dp side keys). */
private val BAR_HEIGHT = 46.dp
private val KEY_HEIGHT = 40.dp
private val KEY_MIN_WIDTH = 42.dp
private val KEY_MAX_WIDTH = 94.dp
private val SIDE_KEY_WIDTH = 40.dp
private val PILL_PAD = 3.dp
private val CENTER_PILL_PAD = 7.dp
private val GROUP_GAP = 6.dp
private val KEY_PAD = 2.dp
private val KEY_TEXT_PAD = 7.dp

private val STICK_FACE = 96.dp
private val POPUP_EDGE = 12.dp

/** The pinned pad's keys: larger than the bar's, since they are aimed at one after another. */
private val PAD_KEY = 56.dp
private val PAD_GAP = 6.dp
private val PAD_INSET = 8.dp

/** How far the finger moves before the stick points anywhere. */
private val STICK_DEAD_ZONE = 14.dp

/**
 * How far out the rim is, in dead zones: about 45 dp, well past where a slide that only means to
 * pick a direction stops.
 */
internal const val STICK_RIM = 3.2f

/** How long the stick waits at the rim before the arrow repeats, and how often it does then. */
private const val STICK_REPEAT_DELAY_MS = 400L
private const val STICK_REPEAT_MS = 110L

/** How much more of the other axis a slide needs before the stick leaves the arrow it has. */
private const val STICK_HYSTERESIS = 0.85f

@Composable
private fun modState(latch: Latch): String = stringResource(
    when (latch) {
        Latch.Off -> R.string.mod_off
        Latch.Once -> R.string.mod_once
        Latch.Locked -> R.string.mod_locked
    },
)

@Composable
@ReadOnlyComposable
private fun modInk(latch: Latch): Color = when (latch) {
    Latch.Locked -> Colors.onAccent
    Latch.Once -> Colors.accent
    Latch.Off -> Colors.ink
}

@Composable
@ReadOnlyComposable
private fun modPlate(latch: Latch): Color = when (latch) {
    Latch.Locked -> Colors.accentFill
    Latch.Once -> Colors.keyOn
    Latch.Off -> Colors.clear
}

private class CtrlKeyBounds {
    var coords: LayoutCoordinates? = null
    var popup: IntRect = IntRect.Zero
}

/**
 * `ctrl`: a tap turns it on for the next key, like the other modifiers. Held, it opens a grid of the
 * control chords; sliding onto one and lifting sends it, lifting anywhere else sends nothing.
 */
@Composable
private fun CtrlKey(latch: Latch, onTap: () -> Unit, modifier: Modifier = Modifier, onChord: (Char) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    var highlighted by remember { mutableIntStateOf(-1) }
    val bounds = remember { CtrlKeyBounds() }
    val tap by rememberUpdatedState(onTap)
    val chord by rememberUpdatedState(onChord)
    val config = LocalViewConfiguration.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val pad = with(density) { CHORD_PAD.toPx() }
    val gap = with(density) { CHORD_GAP.toPx() }
    val state = modState(latch)
    val label = BuiltinKey.Ctrl.shortLabel
    val chordsLabel = stringResource(R.string.key_ctrl_chords)

    fun dismiss() {
        open = false
        highlighted = -1
    }

    fun choose(index: Int) {
        if (index in CTRL_CHORDS.indices) chord(CTRL_CHORDS[index])
        dismiss()
    }

    /** The chord under a point in window coordinates, or -1 off the grid. */
    fun hit(x: Float, y: Float): Int {
        val popup = bounds.popup
        val px = x - popup.left - pad
        val py = y - popup.top - pad
        val w = (popup.width - 2 * pad - 2 * gap) / 3
        val h = (popup.height - 2 * pad - 2 * gap) / 3
        if (w <= 0 || h <= 0 || px < 0 || py < 0) return -1
        val col = (px / (w + gap)).toInt()
        val row = (py / (h + gap)).toInt()
        val inside = col in 0..2 && row in 0..2 && px - col * (w + gap) < w && py - row * (h + gap) < h
        return if (inside) row * 3 + col else -1
    }

    val placement = remember(pad) {
        val edge = pad.toInt()
        aboveAnchorPositionProvider(
            edgePx = edge,
            gap = { edge },
            flipBelow = true,
            onPlaced = { bounds.popup = it },
        )
    }

    val pressScale = animateFloatAsState(
        targetValue = if (pressed && !open) 0.93f else 1f,
        animationSpec = GLASS_PRESS_SPRING,
        label = "ctrlKeyScale",
    )

    Box(
        modifier
            .height(KEY_HEIGHT)
            .onGloballyPositioned { bounds.coords = it }
            .semantics {
                contentDescription = label
                stateDescription = state
                role = Role.Button
                onClick {
                    tap()
                    true
                }
                onLongClick(label = chordsLabel) {
                    open = true
                    true
                }
            }
            .pointerInput(pad, gap) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    var held = false
                    var moved = false
                    var released = false
                    val deadline = android.os.SystemClock.uptimeMillis() + config.longPressTimeoutMillis
                    try {
                        while (!held) {
                            val remaining = deadline - android.os.SystemClock.uptimeMillis()
                            val event = if (remaining > 0L) {
                                withTimeoutOrNull(remaining) { awaitPointerEvent() }
                            } else {
                                null
                            }
                            if (event == null) {
                                held = true
                                open = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dx = abs(change.position.x - down.position.x)
                            val dy = abs(change.position.y - down.position.y)
                            if (dx > config.touchSlop || dy > config.touchSlop) {
                                // A drag before the hold is the row scrolling; let it have the gesture.
                                moved = true
                                break
                            }
                            if (!change.pressed) {
                                released = true
                                change.consume()
                                tap()
                                break
                            }
                        }
                        while (held) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            // Read live window bounds so ancestor graphicsLayer translations (IME
                            // dock lift or off-screen pre-mounting) are reflected without relayout.
                            val anchor = bounds.coords?.takeIf { it.isAttached }?.boundsInWindow() ?: Rect.Zero
                            val at = hit(change.position.x + anchor.left, change.position.y + anchor.top)
                            if (at != highlighted &&
                                at >= 0
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            highlighted = at
                            if (!change.pressed) {
                                released = true
                                choose(highlighted)
                                break
                            }
                        }
                    } finally {
                        pressed = false
                        // Cancelled mid-hold, such as by the sheet coming up: nothing is sent.
                        if (held && !released) dismiss()
                        if (moved) dismiss()
                    }
                }
            },
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    val s = pressScale.value
                    scaleX = s
                    scaleY = s
                }
                .clip(RoundedCornerShape(Radius.chip))
                .background(if (pressed || open) Colors.keyOn else modPlate(latch))
                .padding(horizontal = KEY_TEXT_PAD),
            contentAlignment = Alignment.Center,
        ) {
            KeyText(label, modInk(latch))
        }
        if (open) {
            Popup(
                popupPositionProvider = placement,
                onDismissRequest = { dismiss() },
                properties = PopupProperties(focusable = false, dismissOnClickOutside = true),
            ) {
                CompositionLocalProvider(LocalGlassBackdrop provides null) {
                    // Elevation is 0 here so Popup bounds stay pixel-identical to hit() geometry.
                    Column(
                        Modifier.width(CHORD_GRID_WIDTH)
                            .liquidGlass(shape = RoundedCornerShape(Radius.card), elevation = 0.dp)
                            .padding(CHORD_PAD)
                            .semantics { contentDescription = chordsLabel },
                        verticalArrangement = Arrangement.spacedBy(CHORD_GAP),
                    ) {
                        for (row in 0 until 3) {
                            Row(
                                Modifier.fillMaxWidth().height(KEY_HEIGHT),
                                horizontalArrangement = Arrangement.spacedBy(CHORD_GAP),
                            ) {
                                for (col in 0 until 3) {
                                    val index = row * 3 + col
                                    val on = index == highlighted
                                    val name = chordLabel(CTRL_CHORDS[index])
                                    Box(
                                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Radius.chip))
                                            .background(if (on) Colors.accentFill else Colors.key)
                                            .clickable(role = Role.Button) { choose(index) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        KeyText(name, if (on) Colors.onAccent else Colors.ink)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** C-r, as a terminal user writes the chord. */
private fun chordLabel(letter: Char): String = "C-$letter"

private val CHORD_PAD = 8.dp
private val CHORD_GAP = 4.dp
private val CHORD_GRID_WIDTH = 232.dp

/**
 * One key, flat in its group, lit while pressed. A key that has a platform mark - Tab, Return,
 * paste - shows the mark and speaks its [label]; a chord such as C-c is written out in monospace,
 * since that is how a terminal user reads it.
 */
@Composable
private fun Key(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = Colors.ink,
    plate: Color = Colors.clear,
    icon: Int? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .glassPressScale(interaction, pressedScale = 0.93f)
            .height(KEY_HEIGHT).clip(RoundedCornerShape(Radius.chip))
            .background(plate)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .then(if (icon != null) Modifier.semantics { contentDescription = label } else Modifier)
            .padding(horizontal = if (icon != null) KEY_PAD else KEY_TEXT_PAD),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Glyph(icon, color, size = 22.dp) else KeyText(label, color)
    }
}

@Composable
private fun KeyText(label: String, color: Color) {
    Text(
        label,
        color = color,
        fontSize = TextStyles.label,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
