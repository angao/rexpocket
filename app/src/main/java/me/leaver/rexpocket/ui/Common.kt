package me.leaver.rexpocket.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.Trouble

// Shared UI primitives and platform helpers: buttons, fields, clipboard, links, and error text.

private val CardFieldShape = RoundedCornerShape(Radius.card)

/** The one action at the foot of a screen: full width, in the action colour, with tactile glass sheen. */
@Composable
internal fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = CapsuleShape
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.96f) else Modifier)
            .height(50.dp)
            .then(
                if (enabled) {
                    Modifier.shadow(
                        elevation = if (Colors.isDark) 12.dp else 10.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = Colors.accent.copy(alpha = if (Colors.isDark) 0.45f else 0.30f),
                        spotColor = Colors.accent.copy(alpha = if (Colors.isDark) 0.45f else 0.30f),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(if (enabled) Colors.accentFill else Colors.key)
            .then(
                if (enabled) {
                    Modifier
                        .background(ProminentTopSheenBrush)
                        .border(0.5.dp, ProminentRimBrush, shape)
                } else {
                    Modifier
                },
            )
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
 * composition and resyncing when [onChange] clamps or rejects an edit (e.g. single-key shortcut).
 */
@Composable
internal fun rememberSyncedTextFieldState(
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
    var lastEmitted by remember { mutableStateOf(value) }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .collect { current ->
                if (current != lastEmitted) {
                    lastEmitted = current
                    if (current != latestValue) {
                        latestOnChange(current)
                    }
                }
            }
    }
    // Wait until snapshotFlow has forwarded the user's edit through onChange before reconciling;
    // if onChange clamped or rejected the edit, value still differs from state.text.
    LaunchedEffect(value, lastEmitted) {
        val current = state.text.toString()
        if (current != value && current == lastEmitted) {
            state.edit {
                val prevSelection = selection
                replace(0, length, value)
                selection = if (current.isEmpty()) {
                    TextRange(value.length)
                } else {
                    TextRange(
                        prevSelection.start.coerceIn(0, value.length),
                        prevSelection.end.coerceIn(0, value.length),
                    )
                }
            }
            lastEmitted = value
        }
    }
    return state
}

/**
 * Unified Liquid Glass input field:
 * - Single-line uses a full-capsule (`RoundedCornerShape(50)`); multiline uses `Radius.card`.
 * - Inside [ConfirmDialog] ([LocalInAlertDialog]): renders as a recessed soft tonal well (`48 dp`)
 *   with subtle animated focus border so controls never stack glass-on-glass.
 * - On sheets: renders as a luminous frosted `glassCard` capsule (`50 dp`) matching [HostDialog].
 */
@Composable
internal fun Field(
    hint: String? = null,
    value: String,
    autoFocus: Boolean = false,
    password: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    /** What an empty field says inside the box, so it is clear what belongs in it. */
    placeholder: String? = null,
    leading: (@Composable () -> Unit)? = null,
    clearable: Boolean = false,
    imeAction: ImeAction = ImeAction.Default,
    onDone: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    // With autoFocus the field opens focused with its text selected, so a rename can be typed over.
    val state = rememberSyncedTextFieldState(value = value, onChange = onChange, selectAllOnInit = autoFocus)
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (autoFocus) {
        LaunchedEffect(Unit) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val inDialog = LocalInAlertDialog.current
    val shape = if (singleLine) CapsuleShape else CardFieldShape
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
    val showClear = clearable && singleLine && state.text.isNotEmpty()
    Column(Modifier.fillMaxWidth()) {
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
                val corner = ((if (singleLine) size.height * 0.5f else Radius.card.toPx()) - half).coerceAtLeast(0f)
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
                if (placeholder != null && state.text.isEmpty()) {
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
                if (password) {
                    BasicSecureTextField(
                        state = state,
                        textStyle = inputTextStyle,
                        cursorBrush = SolidColor(Colors.accent),
                        textObfuscationMode = TextObfuscationMode.Hidden,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = imeAction,
                        ),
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
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = imeAction,
                        ),
                        onKeyboardAction = keyboardAction,
                        modifier = fieldModifier,
                    )
                }
            }
            if (showClear) {
                RoundButton(
                    icon = R.drawable.ic_close,
                    spoken = stringResource(R.string.action_clear),
                    onClick = {
                        state.clearText()
                        onChange("")
                    },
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
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int = R.drawable.ic_search,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Default,
    onDone: (() -> Unit)? = null,
) {
    val state = rememberSyncedTextFieldState(value = value, onChange = onValueChange)
    Row(
        modifier
            .fillMaxWidth()
            .height(50.dp)
            .glassCard(CapsuleShape)
            .padding(start = 16.dp, end = if (value.isNotEmpty()) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Colors.muted, size = 20.dp)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = TextStyle(color = Colors.ink, fontSize = TextStyles.body),
                cursorBrush = SolidColor(Colors.accent),
                keyboardOptions = if (imeAction != ImeAction.Default) {
                    KeyboardOptions(imeAction = imeAction)
                } else {
                    KeyboardOptions.Default
                },
                onKeyboardAction = onDone?.let { done -> KeyboardActionHandler { done() } },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            )
        }
        if (value.isNotEmpty()) {
            RoundButton(
                R.drawable.ic_close,
                stringResource(R.string.action_clear),
                { onValueChange("") },
                tint = Colors.muted,
                size = 38.dp,
                iconSize = 18.dp,
            )
        }
    }
}

/**
 * Errors that survive a moment. A tailnet dial can fail once while the node comes up and be fine
 * 400 ms later; flashing that in red teaches the user to ignore the red.
 */
@Composable
internal fun rememberSettledProblem(phase: Phase, problem: Problem?): Problem? {
    var settled by remember { mutableStateOf<Problem?>(null) }
    LaunchedEffect(problem, phase) {
        if (problem == null) {
            settled = null
        } else if (phase == Phase.Failed) {
            settled = problem
        } else {
            delay(2_500.milliseconds)
            settled = problem
        }
    }
    return settled
}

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
internal fun phaseText(state: PocketState): String = when (state.phase) {
    Phase.Idle -> stringResource(R.string.status_idle)
    Phase.Connecting -> stringResource(R.string.status_connecting, state.endpointLabel)
    Phase.Live -> stringResource(if (state.resumed) R.string.status_resumed else R.string.status_live)
    Phase.Reconnecting -> stringResource(R.string.status_reconnecting)
    Phase.Failed -> stringResource(R.string.status_failed)
}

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

internal fun toast(context: Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

internal fun toast(context: Context, @StringRes resId: Int) {
    Toast.makeText(context, resId, Toast.LENGTH_SHORT).show()
}
