package me.leaver.rexpocket.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.Trouble
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

// Shared UI primitives and platform helpers: buttons, fields, clipboard, links, and error text.

/** Lightweight non-snapshot mutable box for Compose `remember { ... }` side-channel references. */
internal class MutableRef<T>(var value: T)

private val DialogMultilineFieldShape = RoundedCornerShape(Radius.card)
private val SheetFieldShape = RoundedCornerShape(Radius.groupCard)

/** The one action at the foot of a screen: full width, tinted Liquid Glass capsule with lift physics. */
@Composable
internal fun PrimaryButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxWidth()
            .height(50.dp)
            .accentGlassOrb(enabled = enabled, shape = CapsuleShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) Colors.onAccent else Colors.muted,
            fontSize = TextStyles.body,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Bridges a controlled [value] / [onChange] pair to a [TextFieldState] while preserving IME
 * composition. Callers that need to clamp or reject edits (e.g. single-key shortcuts) must pass
 * an [InputTransformation] to [Field] rather than returning a modified value from [onChange].
 */
private val MultilineMaskTransformation = OutputTransformation {
    for (i in 0 until length) {
        if (charAt(i) != '\n' && charAt(i) != '\r') {
            replace(i, i + 1, "\u2022")
        }
    }
}

@Composable
private fun rememberSyncedTextFieldState(
    value: String,
    onChange: (String) -> Unit,
    selectAllOnInit: Boolean = false,
): TextFieldState {
    val state = remember {
        TextFieldState(
            initialText = value,
            initialSelection = if (selectAllOnInit) TextRange(0, value.length) else TextRange(value.length),
        )
    }
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onChange)
    val lastEmitted = remember { MutableRef(value) }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .collect { current ->
                if (current != lastEmitted.value) {
                    lastEmitted.value = current
                    if (current != latestValue) {
                        latestOnChange(current)
                    }
                }
            }
    }
    LaunchedEffect(value) {
        if (value != lastEmitted.value) {
            lastEmitted.value = value
            if (!state.text.contentEquals(value)) {
                state.edit {
                    val prevSelection = selection
                    val wasEmpty = length == 0
                    replace(0, length, value)
                    selection = if (wasEmpty) {
                        TextRange(value.length)
                    } else {
                        TextRange(
                            prevSelection.start.coerceIn(0, value.length),
                            prevSelection.end.coerceIn(0, value.length),
                        )
                    }
                }
            }
        }
    }
    return state
}

/**
 * Unified Liquid Glass input field:
 * - Inside [ConfirmDialog] ([LocalInAlertDialog]): renders as a recessed soft tonal well (`48 dp`,
 *   full-capsule when single-line, `Radius.card` when multiline) so controls never stack glass-on-glass.
 * - On sheets: renders as a luminous frosted `glassCard` (`50 dp`, `Radius.groupCard` = `24 dp` on all
 *   four corners) aligned with grouped settings cards.
 */
@Composable
internal fun Field(
    value: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    autoFocus: Boolean = false,
    password: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    /** What an empty field says inside the box, so it is clear what belongs in it. */
    placeholder: String? = null,
    leading: (@Composable () -> Unit)? = null,
    clearable: Boolean = false,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Default,
    inputTransformation: InputTransformation? = null,
    onDone: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    // With autoFocus the field opens focused with its text selected, so a rename can be typed over.
    val state = rememberSyncedTextFieldState(value = value, onChange = onChange, selectAllOnInit = autoFocus)
    var focused by remember { mutableStateOf(false) }
    val focus = focusRequester ?: remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (autoFocus) {
        LaunchedEffect(Unit) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val inDialog = LocalInAlertDialog.current
    val fieldRadius = if (inDialog) Radius.card else Radius.groupCard
    val useCapsule = inDialog && singleLine
    val shape = when {
        useCapsule -> CapsuleShape
        inDialog -> DialogMultilineFieldShape
        else -> SheetFieldShape
    }
    val focusBorder = animateColorAsState(
        targetValue = if (focused) {
            Colors.accent.copy(alpha = 0.72f)
        } else if (inDialog) {
            Colors.edge
        } else {
            Color.Transparent
        },
        animationSpec = tween(140),
        label = "fieldBorder",
    )
    val isEmpty by remember(state) { derivedStateOf { state.text.isEmpty() } }
    val showClear = clearable && singleLine && !isEmpty
    Column(modifier.fillMaxWidth()) {
        if (!hint.isNullOrBlank()) {
            if (inDialog) {
                Text(
                    hint,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                )
            } else {
                SectionHeading(hint)
            }
        }
        val baseSurface = if (inDialog) {
            Modifier
                .clip(shape)
                .background(Colors.dialogWell)
        } else {
            Modifier.glassCard(shape = shape)
        }
        val surfaceModifier = baseSurface.drawWithContent {
            drawContent()
            val borderColor = focusBorder.value
            if (borderColor.alpha > 0.001f) {
                val strokePx = (if (focused || !inDialog) 1.dp else 0.5.dp).toPx()
                val half = strokePx * 0.5f
                val corner = ((if (useCapsule) size.height * 0.5f else fieldRadius.toPx()) - half).coerceAtLeast(0f)
                drawRoundRect(
                    color = borderColor,
                    topLeft = Offset(half, half),
                    size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(corner, corner),
                    style = Stroke(width = strokePx),
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (inDialog) 48.dp else 50.dp)
                .then(surfaceModifier)
                .pointerInput(focus, keyboard) {
                    detectTapGestures {
                        focus.requestFocus()
                        keyboard?.show()
                    }
                }
                .padding(
                    start = if (leading != null) 10.dp else 18.dp,
                    end = if (showClear) 2.dp else 18.dp,
                    top = if (singleLine) 0.dp else 14.dp,
                    bottom = if (singleLine) 0.dp else 14.dp,
                ),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(8.dp))
            }
            val inputTextStyle = TextStyle(color = Colors.ink, fontSize = TextStyles.body)
            Box(
                Modifier.weight(1f),
                contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
            ) {
                if (placeholder != null && isEmpty) {
                    Text(
                        placeholder,
                        style = inputTextStyle.copy(color = Colors.muted),
                        maxLines = if (singleLine) 1 else minLines.coerceAtLeast(1),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val fieldModifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onFocusChanged { focused = it.isFocused }
                val keyboardAction = onDone?.let { done -> KeyboardActionHandler { done() } }
                if (password && singleLine) {
                    BasicSecureTextField(
                        state = state,
                        textStyle = inputTextStyle,
                        cursorBrush = SolidColor(Colors.accent),
                        textObfuscationMode = TextObfuscationMode.Hidden,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = imeAction,
                        ),
                        inputTransformation = inputTransformation,
                        onKeyboardAction = keyboardAction,
                        modifier = fieldModifier,
                    )
                } else {
                    BasicTextField(
                        state = state,
                        textStyle = inputTextStyle,
                        cursorBrush = SolidColor(Colors.accent),
                        lineLimits = if (singleLine) {
                            TextFieldLineLimits.SingleLine
                        } else {
                            TextFieldLineLimits.MultiLine(minHeightInLines = minLines)
                        },
                        outputTransformation = if (password) MultilineMaskTransformation else null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
                            autoCorrectEnabled = !password,
                            imeAction = imeAction,
                        ),
                        inputTransformation = inputTransformation,
                        onKeyboardAction = keyboardAction,
                        modifier = fieldModifier,
                    )
                }
            }
            if (showClear) {
                RoundButton(
                    icon = R.drawable.ic_close,
                    spoken = stringResource(R.string.action_clear),
                    onClick = { state.clearText() },
                    tint = Colors.muted,
                    size = 38.dp,
                    iconSize = 18.dp,
                )
            }
        }
    }
}

/**
 * Shared Liquid Glass search/filter capsule pill used across Settings, Command Palette, and
 * Server Prompt sheets.
 */
@Composable
internal fun SheetSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    @DrawableRes icon: Int = R.drawable.ic_search,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Default,
    onDone: (() -> Unit)? = null,
) {
    Field(
        value = value,
        placeholder = placeholder,
        leading = {
            Spacer(Modifier.width(6.dp))
            Glyph(icon, Colors.muted, size = 20.dp)
            Spacer(Modifier.width(2.dp))
        },
        clearable = true,
        focusRequester = focusRequester,
        imeAction = imeAction,
        onDone = onDone,
        onChange = onValueChange,
    )
}

/** Top-centered floating Liquid Glass undo pill shown briefly after closing a tab. */
@Composable
internal fun TabClosedUndoPill(visible: Boolean, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    val undoLabel = stringResource(R.string.action_undo)
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(180, easing = SheetEaseOut)) +
            scaleIn(initialScale = 0.88f, animationSpec = spring(dampingRatio = 0.80f, stiffness = 380f)) +
            slideInVertically(animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f)) { -it / 2 },
        exit = fadeOut(tween(150, easing = SheetEaseOut)) +
            scaleOut(targetScale = 0.92f, animationSpec = tween(150, easing = SheetEaseOut)) +
            slideOutVertically(animationSpec = tween(150, easing = SheetEaseOut)) { -it / 2 },
    ) {
        Row(
            Modifier
                .height(48.dp)
                .liquidGlass(CapsuleShape, touch = GlassTouch.Lift)
                .clickable(
                    role = Role.Button,
                    onClickLabel = undoLabel,
                    onClick = onUndo,
                )
                .padding(start = 18.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.tab_closed),
                color = Colors.ink,
                fontSize = TextStyles.subhead,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Colors.key),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.ic_undo, Colors.ink, size = 18.dp)
            }
        }
    }
}

/** Shared Liquid Glass rename sheet for sessions, tabs, and panes (`× / title / ✓` + single card). */
@Composable
internal fun RenameDialog(
    title: String,
    currentLabel: String,
    key: Any,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    placeholder: String? = null,
    allowBlank: Boolean = false,
) {
    var text by remember(key) { mutableStateOf(currentLabel) }
    val canConfirm = allowBlank || text.trim().isNotEmpty()
    val resolvedPlaceholder = placeholder?.takeIf { it.isNotBlank() } ?: stringResource(R.string.field_name)

    ActionSheet(onDismiss = onDismiss, imeAware = true) {
        val keyboard = LocalSoftwareKeyboardController.current
        val dismissSheet = LocalSheetDismiss.current ?: onDismiss
        val closeSheet: () -> Unit = {
            keyboard?.hide()
            dismissSheet()
        }
        val guardedCancel = rememberUnsavedDraftGuard(isDirty = text != currentLabel, onCancel = closeSheet)
        val submit: () -> Unit = {
            val trimmed = text.trim()
            if (allowBlank || trimmed.isNotEmpty()) {
                if (trimmed != currentLabel) onSave(trimmed)
                closeSheet()
            }
        }
        SheetActionHeader(
            title = title,
            canConfirm = canConfirm,
            onCancel = guardedCancel,
            onConfirm = submit,
        )
        Spacer(Modifier.height(Space.m))
        key(key) {
            Field(
                value = text,
                placeholder = resolvedPlaceholder,
                autoFocus = true,
                clearable = true,
                imeAction = ImeAction.Done,
                onDone = submit,
                onChange = { text = it },
            )
        }
        if (allowBlank) {
            Text(
                stringResource(R.string.rename_restore_default_hint),
                color = Colors.muted,
                fontSize = TextStyles.label,
                lineHeight = labelLeading,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * Resolves the currently visible connection problem without a 1-frame post-composition lag on
 * immediate recovery ([problem] == null / [Phase.Live]) or fatal failure ([Phase.Failed]).
 */
internal fun resolveSettledProblem(phase: Phase, problem: Problem?, delayedProblem: Problem?): Problem? = when {
    problem == null || phase == Phase.Live -> null
    phase == Phase.Failed -> problem
    else -> delayedProblem.takeIf { it == problem }
}

/**
 * Errors that survive a moment. A tailnet dial can fail once while the node comes up and be fine
 * 400 ms later; flashing that in red teaches the user to ignore the red.
 */
@Composable
internal fun rememberSettledProblem(phase: Phase, problem: Problem?): Problem? {
    var delayed by remember { mutableStateOf<Problem?>(null) }
    LaunchedEffect(problem, phase) {
        if (problem == null || phase == Phase.Live || phase == Phase.Failed) {
            delayed = null
        } else {
            delay(2_500.milliseconds)
            delayed = problem
        }
    }
    return resolveSettledProblem(phase, problem, delayed)
}

/** Whether transitioning from [displayed] to [actual] should wait briefly before showing in chrome. */
internal fun shouldDelayPhaseDisplay(displayed: Phase, actual: Phase): Boolean =
    displayed == Phase.Live && actual == Phase.Reconnecting

/**
 * Keeps a brief reconnect quiet in chrome: a drop that recovers within [RECONNECT_QUIET_MS]
 * should not flash "Reconnecting…" or amber status chrome on screen.
 */
@Composable
internal fun rememberSettledPhase(phase: Phase): Phase {
    var settled by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        if (shouldDelayPhaseDisplay(settled, phase)) {
            delay(RECONNECT_QUIET_MS.milliseconds)
            settled = phase
        } else {
            settled = phase
        }
    }
    return settled
}

private const val RECONNECT_QUIET_MS = 1_500L

/** What went wrong, in the app's words; Rex's own message only where it says something specific. */
@Composable
internal fun problemText(problem: Problem, endpoint: String): String = when (problem.trouble) {
    Trouble.Unreachable -> stringResource(R.string.problem_unreachable, endpoint)
    Trouble.TimedOut -> stringResource(R.string.problem_timed_out, endpoint)
    Trouble.Dropped -> stringResource(R.string.problem_dropped)
    Trouble.NotReady -> stringResource(R.string.problem_not_ready)
    Trouble.TailnetNotJoined -> stringResource(R.string.error_join_tailnet_first)
    Trouble.Tailnet -> stringResource(R.string.problem_tailnet, problem.detail.orEmpty())
    Trouble.Rejected -> stringResource(R.string.problem_rejected, problem.detail.orEmpty())
    Trouble.SshHostKeyUnknown -> stringResource(R.string.problem_ssh_host_key_unknown)
    Trouble.SshHostKeyChanged -> stringResource(R.string.problem_ssh_host_key_changed)
    Trouble.SshAuth -> stringResource(R.string.problem_ssh_auth, problem.detail.orEmpty())
    Trouble.SshCommand -> stringResource(R.string.problem_ssh_command, problem.detail.orEmpty())
    Trouble.Other -> problem.detail ?: stringResource(R.string.error_operation_failed)
}

@Composable
internal fun phaseText(phase: Phase, endpointLabel: String): String = when (phase) {
    Phase.Idle -> stringResource(R.string.status_idle)
    Phase.Connecting -> stringResource(R.string.status_connecting, endpointLabel)
    Phase.Live -> stringResource(R.string.status_live)
    Phase.Reconnecting -> stringResource(R.string.status_reconnecting)
    Phase.Failed -> stringResource(R.string.status_failed)
}

@Composable
internal fun phaseText(state: PocketState): String = phaseText(state.phase, state.endpointLabel)

internal fun clipboard(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java) ?: return null
    return clip.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}

/** Opens a link in the browser; a phone without one gets the link on the clipboard instead. */
internal fun openLink(context: Context, url: String, copied: Int = R.string.toast_link_copied) {
    val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }.isSuccess
    if (!opened) {
        clipboardSet(context, url)
        toast(context, copied)
    }
}

internal fun clipboardSet(context: Context, text: String) {
    val clip = context.getSystemService(ClipboardManager::class.java) ?: return
    clip.setPrimaryClip(ClipData.newPlainText("rex", text))
}

/** Offers [text] to another app through the platform's share sheet. */
internal fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

internal fun toast(context: Context, @StringRes resId: Int) {
    Toast.makeText(context, resId, Toast.LENGTH_SHORT).show()
}

internal fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        toast(context, R.string.error_operation_failed)
    }
}

/**
 * Lays out two labels side by side separated by [gap]. Both keep their natural width when they fit;
 * otherwise the shorter label is capped at half the available width and the longer keeps the rest.
 */
@Composable
internal fun TwoLabelRow(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 8.dp,
    fillWidth: Boolean = true,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
) {
    Layout(
        content = {
            leading()
            trailing()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        require(measurables.size == 2) { "TwoLabelRow requires exactly 2 children" }
        val leadM = measurables[0]
        val trailM = measurables[1]
        val gapPx = gap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead: Placeable
        val trail: Placeable
        if (!constraints.hasBoundedWidth) {
            lead = leadM.measure(loose)
            trail = trailM.measure(loose)
        } else {
            val avail = (constraints.maxWidth - gapPx).coerceAtLeast(0)
            val half = avail / 2
            val leadIntrinsic = leadM.maxIntrinsicWidth(constraints.maxHeight)
            val trailIntrinsic = trailM.maxIntrinsicWidth(constraints.maxHeight)
            if (leadIntrinsic <= trailIntrinsic) {
                lead = leadM.measure(loose.copy(maxWidth = half))
                trail = trailM.measure(loose.copy(maxWidth = (avail - lead.width).coerceAtLeast(0)))
            } else {
                trail = trailM.measure(loose.copy(maxWidth = half))
                lead = leadM.measure(loose.copy(maxWidth = (avail - trail.width).coerceAtLeast(0)))
            }
        }
        val width = if (fillWidth && constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (lead.width + gapPx + trail.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        val height = maxOf(lead.height, trail.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            lead.placeRelative(0, verticalAlignment.align(lead.height, height))
            val trailX = if (fillWidth) width - trail.width else lead.width + gapPx
            trail.placeRelative(trailX, verticalAlignment.align(trail.height, height))
        }
    }
}

/** Shared Liquid Glass preview card tinted to the active terminal theme paper. */
@Composable
internal fun TerminalPreviewSurface(
    termColors: TerminalThemeColors,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val previewTint = terminalPreviewTint(termColors.background, Colors.appIsDark)
    Column(
        modifier
            .fillMaxWidth()
            .glassCard(surfaceColor = previewTint)
            .padding(horizontal = Space.l, vertical = 14.dp),
        content = content,
    )
}

internal val SwipeRevealSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)

internal data class SwipeAction(
    @DrawableRes val icon: Int,
    val label: String,
    val fill: Color,
    val contentColor: Color,
    val onClick: (anchor: AnchorBounds) -> Unit,
)

private val SWIPE_ACTION_BUTTON_SIZE = 48.dp
private val SWIPE_ACTIONS_WIDTH = SWIPE_ACTION_BUTTON_SIZE * 2 + 10.dp + 12.dp + 2.dp
private val SWIPE_PILL_RADIUS = 36.dp

/** Coordinates open swipe-reveal rows within a screen or sheet so tapping outside closes them. */
@Stable
internal class SwipeDismissController {
    private class Entry(
        val offsetX: Animatable<Float, AnimationVector1D>,
        val dir: () -> Float,
        val rowBoundsInRoot: () -> Rect?,
        val actionsBoundsInRoot: () -> Rect?,
        val close: () -> Unit,
    ) {
        fun isOpen(): Boolean = offsetX.targetValue * dir() > 2f
    }

    private val entries = LinkedHashMap<Any, Entry>()

    val hasOpenSwipe: Boolean
        get() = entries.values.any { it.isOpen() }

    fun register(
        key: Any,
        offsetX: Animatable<Float, AnimationVector1D>,
        dir: () -> Float,
        rowBoundsInRoot: () -> Rect?,
        actionsBoundsInRoot: () -> Rect?,
        close: () -> Unit,
    ) {
        entries[key] = Entry(offsetX, dir, rowBoundsInRoot, actionsBoundsInRoot, close)
    }

    fun unregister(key: Any) {
        entries.remove(key)
    }

    fun isInsideOpenActions(rootPoint: Offset): Boolean =
        entries.values.any { it.isOpen() && it.actionsBoundsInRoot()?.contains(rootPoint) == true }

    fun isInsideOpenRow(rootPoint: Offset): Boolean =
        entries.values.any { it.isOpen() && it.rowBoundsInRoot()?.contains(rootPoint) == true }

    fun closeAll(exceptKey: Any? = null) {
        entries.forEach { (k, entry) ->
            if (k != exceptKey && entry.offsetX.targetValue != 0f) {
                entry.close()
            }
        }
    }
}

internal val LocalSwipeDismissController = compositionLocalOf<SwipeDismissController?> { null }

/** Closes any open swipe row registered in [controller] on tap outside its action buttons. */
@Composable
internal fun Modifier.dismissSwipeOnTapOutside(controller: SwipeDismissController): Modifier {
    val coordsRef = remember { MutableRef<LayoutCoordinates?>(null) }
    return this
        .onGloballyPositioned { coordsRef.value = it }
        .pointerInput(controller) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!controller.hasOpenSwipe) return@awaitEachGesture
                val coords = coordsRef.value?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val downRoot = coords.localToRoot(down.position)
                if (controller.isInsideOpenActions(downRoot)) return@awaitEachGesture

                val pointerId = down.id
                val startPos = down.position
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                    if (!change.pressed) {
                        change.consume()
                        controller.closeAll()
                        break
                    }
                    val delta = change.position - startPos
                    if (delta.getDistance() > touchSlop) {
                        val horizontalOnOpenRow =
                            controller.isInsideOpenRow(downRoot) && abs(delta.x) >= abs(delta.y)
                        if (!horizontalOnOpenRow) {
                            controller.closeAll()
                        }
                        break
                    }
                }
            }
        }
}

/** Handle returned by [rememberSwipeDismissHandle] for registering a swipe-reveal row. */
@Stable
internal class SwipeDismissHandle(
    private val controller: SwipeDismissController?,
    private val key: Any,
    private val rowCoordsRef: MutableRef<LayoutCoordinates?>,
    private val actionsCoordsRef: MutableRef<LayoutCoordinates?>,
) {
    fun closeOthers() {
        controller?.closeAll(exceptKey = key)
    }

    fun updateRowBounds(coords: LayoutCoordinates) {
        rowCoordsRef.value = coords
    }

    fun rowBounds(): Rect? = rowCoordsRef.value?.takeIf { it.isAttached }?.boundsInRoot()

    fun updateActionsBounds(coords: LayoutCoordinates) {
        actionsCoordsRef.value = coords
    }

    fun clearActionsBounds() {
        actionsCoordsRef.value = null
    }
}

/** Registers a swipe-reveal row with [LocalSwipeDismissController] and cleans up on disposal. */
@Composable
internal fun rememberSwipeDismissHandle(
    offsetX: Animatable<Float, AnimationVector1D>,
    dir: Float,
    onClose: () -> Unit,
): SwipeDismissHandle {
    val controller = LocalSwipeDismissController.current
    val key = remember { Any() }
    val rowCoordsRef = remember { MutableRef<LayoutCoordinates?>(null) }
    val actionsCoordsRef = remember { MutableRef<LayoutCoordinates?>(null) }
    val currentDir by rememberUpdatedState(dir)
    val currentClose by rememberUpdatedState(onClose)
    DisposableEffect(controller, offsetX) {
        controller?.register(
            key = key,
            offsetX = offsetX,
            dir = { currentDir },
            rowBoundsInRoot = { rowCoordsRef.value?.takeIf { it.isAttached }?.boundsInRoot() },
            actionsBoundsInRoot = { actionsCoordsRef.value?.takeIf { it.isAttached }?.boundsInRoot() },
            close = { currentClose() },
        )
        onDispose {
            rowCoordsRef.value = null
            actionsCoordsRef.value = null
            controller?.unregister(key)
        }
    }
    return remember(controller, key, rowCoordsRef, actionsCoordsRef) {
        SwipeDismissHandle(controller, key, rowCoordsRef, actionsCoordsRef)
    }
}

private fun swipeCornerRadius(split: Float, progress: Float, cardRadiusPx: Float, pillRadiusPx: Float): Float {
    val base = cardRadiusPx * split
    return base + (pillRadiusPx - base) * progress
}

private fun Path.setHorizontalRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    topRadius: Float,
    bottomRadius: Float,
) {
    rewind()
    addRoundRect(
        RoundRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            topLeftCornerRadius = CornerRadius(topRadius),
            topRightCornerRadius = CornerRadius(topRadius),
            bottomRightCornerRadius = CornerRadius(bottomRadius),
            bottomLeftCornerRadius = CornerRadius(bottomRadius),
        ),
    )
}

/**
 * Grouped card column whose rows support horizontal swipe-to-reveal with adjacent-row corner
 * splitting and fading hairlines.
 */
@SuppressLint("ModifierParameter")
@Composable
internal fun <T> SwipeableCardGroup(
    groupKey: Any,
    items: List<T>,
    itemId: (T) -> String,
    cardRadius: Dp,
    surfaceColor: Color,
    rimBrush: Brush,
    dividerStart: Dp,
    primaryAction: @Composable (T) -> SwipeAction,
    secondaryAction: @Composable (T) -> SwipeAction,
    restingContainerModifier: Modifier = Modifier,
    dividerEnd: Dp = 0.dp,
    swipeEnabled: Boolean = true,
    alwaysDetached: Boolean = false,
    maskActionsUnderRow: Boolean = false,
    rowEnabled: (T) -> Boolean = { true },
    content: @Composable (T) -> Unit,
) {
    val actionsWidthPx = with(LocalDensity.current) { SWIPE_ACTIONS_WIDTH.toPx() }
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val offsets = remember(groupKey) { mutableStateMapOf<String, Animatable<Float, AnimationVector1D>>() }
    val currentSwipeEnabled by rememberUpdatedState(swipeEnabled)
    val currentDir by rememberUpdatedState(dir)
    val currentActionsWidthPx by rememberUpdatedState(actionsWidthPx)

    fun progressOf(id: String): Float {
        val w = currentActionsWidthPx
        if (!currentSwipeEnabled || w <= 0f) return 0f
        val anim = offsets[id] ?: return 0f
        return (anim.value * currentDir / w).coerceIn(0f, 1f)
    }

    val detached by remember(groupKey, alwaysDetached) {
        derivedStateOf {
            alwaysDetached || (currentSwipeEnabled && offsets.values.any { it.value * currentDir > 0.5f })
        }
    }
    val lastIndex = items.lastIndex
    Column(if (detached) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().then(restingContainerModifier)) {
        items.forEachIndexed { index, item ->
            val id = itemId(item)
            key(id) {
                val offsetX = remember(groupKey, id) { Animatable(0f) }
                val prevId = if (index > 0) itemId(items[index - 1]) else null
                val nextId = if (index < lastIndex) itemId(items[index + 1]) else null
                val topSplit: () -> Float = {
                    if (prevId == null) 1f else maxOf(progressOf(id), progressOf(prevId))
                }
                val botSplit: () -> Float = {
                    if (nextId == null) 1f else maxOf(progressOf(id), progressOf(nextId))
                }
                if (index > 0) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .graphicsLayer { alpha = (1f - topSplit()).coerceIn(0f, 1f) }
                            .background(if (detached) surfaceColor else Color.Transparent)
                            .padding(start = dividerStart, end = dividerEnd)
                            .background(Colors.line),
                    )
                }
                DisposableEffect(groupKey, id, offsetX) {
                    offsets[id] = offsetX
                    onDispose { offsets.remove(id) }
                }
                SwipeableCardRow(
                    enabled = swipeEnabled && rowEnabled(item),
                    detached = detached,
                    cardRadius = cardRadius,
                    surfaceColor = surfaceColor,
                    rimBrush = rimBrush,
                    offsetX = offsetX,
                    actionsWidthPx = actionsWidthPx,
                    dir = dir,
                    topSplit = topSplit,
                    botSplit = botSplit,
                    primaryAction = primaryAction(item),
                    secondaryAction = secondaryAction(item),
                    maskActionsUnderRow = maskActionsUnderRow,
                ) {
                    content(item)
                }
            }
        }
    }
}

/**
 * Reveals two circular action buttons on the exposed canvas when swiping a grouped card row,
 * detaching the row into a full pill (matching all four visible corners) while neighboring rows
 * round their adjacent corners to [cardRadius].
 */
@Composable
private fun SwipeableCardRow(
    enabled: Boolean,
    detached: Boolean,
    cardRadius: Dp,
    surfaceColor: Color,
    rimBrush: Brush,
    offsetX: Animatable<Float, AnimationVector1D>,
    actionsWidthPx: Float,
    dir: Float,
    topSplit: () -> Float,
    botSplit: () -> Float,
    primaryAction: SwipeAction,
    secondaryAction: SwipeAction,
    maskActionsUnderRow: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentPrimary by rememberUpdatedState(primaryAction.onClick)
    val currentSecondary by rememberUpdatedState(secondaryAction.onClick)
    val currentTopSplit by rememberUpdatedState(topSplit)
    val currentBotSplit by rememberUpdatedState(botSplit)
    fun swipeProgress(): Float =
        if (enabled && actionsWidthPx > 0f) (offsetX.value * dir / actionsWidthPx).coerceIn(0f, 1f) else 0f

    LaunchedEffect(enabled, dir, actionsWidthPx, offsetX) {
        if (!enabled || offsetX.value * dir < 0f || abs(offsetX.value) > actionsWidthPx) {
            offsetX.snapTo(0f)
        }
    }

    fun settle(open: Boolean) {
        scope.launch {
            offsetX.animateTo(
                targetValue = if (open) dir * actionsWidthPx else 0f,
                animationSpec = SwipeRevealSpring,
            )
        }
    }

    val swipeHandle = rememberSwipeDismissHandle(offsetX, dir) { settle(false) }
    val rowAnchor = rememberAnchorBounds()
    val revealed by remember(enabled, dir, offsetX) { derivedStateOf { enabled && offsetX.value * dir > 0.5f } }
    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                swipeHandle.updateRowBounds(coords)
                rowAnchor.coords = coords
            }
            .semantics {
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction(primaryAction.label) {
                            currentPrimary(rowAnchor)
                            true
                        },
                        CustomAccessibilityAction(secondaryAction.label) {
                            currentSecondary(rowAnchor)
                            true
                        },
                    )
                }
            },
    ) {
        if (revealed) {
            DisposableEffect(swipeHandle) {
                onDispose(swipeHandle::clearActionsBounds)
            }
            val actionsRow: @Composable BoxScope.() -> Unit = {
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 2.dp)
                        .onGloballyPositioned(swipeHandle::updateActionsBounds)
                        .graphicsLayer {
                            val p =
                                if (actionsWidthPx > 0f) (offsetX.value * dir / actionsWidthPx).coerceIn(0f, 1f) else 0f
                            val s = 0.72f + 0.28f * p
                            scaleX = s
                            scaleY = s
                            alpha = (p * 1.4f).coerceIn(0f, 1f)
                        },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SwipeActionCircle(
                        icon = primaryAction.icon,
                        label = primaryAction.label,
                        fill = primaryAction.fill,
                        contentColor = primaryAction.contentColor,
                    ) {
                        settle(false)
                        currentPrimary(rowAnchor)
                    }
                    SwipeActionCircle(
                        icon = secondaryAction.icon,
                        label = secondaryAction.label,
                        fill = secondaryAction.fill,
                        contentColor = secondaryAction.contentColor,
                    ) {
                        settle(false)
                        currentSecondary(rowAnchor)
                    }
                }
            }
            if (maskActionsUnderRow) {
                Box(
                    Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val cardR = cardRadius.toPx()
                            val pillR = SWIPE_PILL_RADIUS.toPx()
                            val maskOutline = Path()
                            onDrawWithContent {
                                val progress = swipeProgress()
                                val topR = swipeCornerRadius(currentTopSplit(), progress, cardR, pillR)
                                val botR = swipeCornerRadius(currentBotSplit(), progress, cardR, pillR)
                                val tx = if (enabled) offsetX.value else 0f
                                val maskLeft = tx.coerceIn(0f, size.width)
                                val maskRight = (size.width + tx).coerceIn(maskLeft, size.width)
                                maskOutline.setHorizontalRoundRect(maskLeft, 0f, maskRight, size.height, topR, botR)
                                clipPath(maskOutline, clipOp = ClipOp.Difference) {
                                    this@onDrawWithContent.drawContent()
                                }
                            }
                        },
                    content = actionsRow,
                )
            } else {
                actionsRow()
            }
        }
        val surfaceModifier = if (detached) {
            Modifier
                .graphicsLayer { translationX = if (enabled) offsetX.value else 0f }
                .drawWithCache {
                    val strokePx = 0.5.dp.toPx()
                    val half = strokePx * 0.5f
                    val cardR = cardRadius.toPx()
                    val pillR = SWIPE_PILL_RADIUS.toPx()
                    val borderStroke = Stroke(width = strokePx)
                    val clipOutline = Path()
                    val strokeOutline = Path()
                    onDrawWithContent {
                        val progress = swipeProgress()
                        val top = currentTopSplit()
                        val bot = currentBotSplit()
                        val topR = swipeCornerRadius(top, progress, cardR, pillR)
                        val botR = swipeCornerRadius(bot, progress, cardR, pillR)
                        val tx = if (enabled) offsetX.value else 0f
                        val w = size.width
                        val h = size.height
                        val visLeft = (-tx).coerceIn(0f, w)
                        val visRight = (w - tx).coerceIn(visLeft, w)
                        if (topR > 0.1f || botR > 0.1f || visLeft > 0.1f || visRight < w - 0.1f) {
                            clipOutline.setHorizontalRoundRect(visLeft, 0f, visRight, h, topR, botR)
                            clipPath(clipOutline) {
                                drawRect(surfaceColor)
                                this@onDrawWithContent.drawContent()
                            }
                        } else {
                            drawRect(surfaceColor)
                            drawContent()
                        }
                        val strokeLeft = visLeft + half
                        val strokeRight = (visRight - half).coerceAtLeast(strokeLeft)
                        strokeOutline.setHorizontalRoundRect(
                            left = strokeLeft,
                            top = half,
                            right = strokeRight,
                            bottom = (h - half).coerceAtLeast(half),
                            topRadius = (topR - half).coerceAtLeast(0f),
                            bottomRadius = (botR - half).coerceAtLeast(0f),
                        )
                        // Skip shared horizontal edges between adjacent un-split rows so they stay one card.
                        clipRect(
                            top = if (top > 0.001f) 0f else strokePx,
                            bottom = if (bot > 0.001f) h else h - strokePx,
                        ) {
                            drawPath(strokeOutline, rimBrush, style = borderStroke)
                        }
                    }
                }
        } else {
            Modifier
        }
        Box(
            Modifier
                .fillMaxWidth()
                .then(surfaceModifier)
                .horizontalSwipeReveal(
                    enabled = enabled,
                    dir = dir,
                    maxSwipePx = actionsWidthPx,
                    offsetX = offsetX,
                    scope = scope,
                    onDragStart = swipeHandle::closeOthers,
                    onDragCancel = { settle(false) },
                    onDragEnd = { exposed -> settle(exposed >= actionsWidthPx * 0.45f) },
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun SwipeActionCircle(
    @DrawableRes icon: Int,
    label: String,
    fill: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(SWIPE_ACTION_BUTTON_SIZE)
            .glassPressScale(interaction, pressedScale = 0.92f)
            .clip(CircleShape)
            .background(fill)
            .indication(interaction, GlassPressIndication)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, contentColor, size = 20.dp)
    }
}

/** Shared horizontal swipe-to-reveal gesture clamp supporting both LTR (`dir = -1f`) and RTL (`dir = 1f`). */
@Composable
internal fun Modifier.horizontalSwipeReveal(
    enabled: Boolean,
    dir: Float,
    maxSwipePx: Float,
    offsetX: Animatable<Float, AnimationVector1D>,
    scope: CoroutineScope,
    onDragCancel: () -> Unit,
    onDragEnd: (exposedPx: Float) -> Unit,
    onDragStart: () -> Unit = {},
): Modifier {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    if (!enabled) return this
    return pointerInput(dir, maxSwipePx, offsetX) {
        var dragX = 0f
        detectHorizontalDragGestures(
            onDragStart = {
                currentOnDragStart()
                dragX = offsetX.value
            },
            onDragCancel = { currentOnDragCancel() },
            onDragEnd = { currentOnDragEnd(dragX * dir) },
            onHorizontalDrag = { change, dragAmount ->
                val next = dragX + dragAmount
                val clamped = if (dir > 0f) next.coerceIn(0f, maxSwipePx) else next.coerceIn(-maxSwipePx, 0f)
                if (clamped != dragX) {
                    change.consume()
                    dragX = clamped
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { offsetX.snapTo(clamped) }
                }
            },
        )
    }
}
