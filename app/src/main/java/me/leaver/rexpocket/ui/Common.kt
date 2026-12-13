package me.leaver.rexpocket.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.security.MessageDigest
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.Problem
import me.leaver.rexpocket.core.Trouble

// Shared UI primitives and platform helpers: buttons, fields, clipboard, links, and error text.

/** The one action at the foot of a screen: full width, in the action colour, with tactile glass sheen. */
@Composable
internal fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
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
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0x18FFFFFF),
                                0.45f to Color.Transparent,
                                1.0f to Color.Transparent,
                            ),
                        )
                        .border(
                            0.5.dp,
                            Brush.verticalGradient(
                                0.0f to Color(0x4DFFFFFF),
                                1.0f to Color(0x0DFFFFFF),
                            ),
                            shape,
                        )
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
 * Unified Liquid Glass input field:
 * - Single-line uses a full-capsule (`RoundedCornerShape(50)`); multiline uses `Radius.card`.
 * - Inside [RexAlertDialog] ([LocalInAlertDialog]): renders as a recessed soft tonal well (`48 dp`)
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
    var field by remember {
        mutableStateOf(
            TextFieldValue(
                value,
                if (autoFocus) TextRange(0, value.length) else TextRange(value.length),
            ),
        )
    }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    if (autoFocus) {
        LaunchedEffect(Unit) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    // Written outside composition: setting state while composing makes the field lose a tap's focus.
    // Keyed on both value and field.text so clamping/rejecting an edit in onChange resyncs the box.
    LaunchedEffect(value, field.text) {
        if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    }
    val inDialog = LocalInAlertDialog.current
    val shape = if (singleLine) RoundedCornerShape(50) else RoundedCornerShape(Radius.card)
    val focusBorder by animateColorAsState(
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
    val showClear = clearable && singleLine && field.text.isNotEmpty()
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
        val surfaceModifier = if (inDialog) {
            Modifier
                .clip(shape)
                .background(Colors.dialogWell)
                .border(if (focused) 1.dp else 0.5.dp, focusBorder, shape)
        } else {
            Modifier
                .glassCard(shape = shape)
                .then(
                    if (focusBorder.alpha > 0.001f) Modifier.border(1.dp, focusBorder, shape) else Modifier,
                )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (inDialog) 48.dp else 50.dp)
                .then(surfaceModifier)
                .pointerInput(Unit) {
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
                if (placeholder != null && field.text.isEmpty()) {
                    Text(
                        placeholder,
                        style = inputTextStyle.copy(color = Colors.muted),
                        maxLines = if (singleLine) 1 else minLines.coerceAtLeast(1),
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = field,
                    onValueChange = {
                        field = it
                        onChange(it.text)
                    },
                    textStyle = inputTextStyle,
                    cursorBrush = SolidColor(Colors.accent),
                    singleLine = singleLine,
                    minLines = minLines,
                    visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (password) KeyboardType.Password else KeyboardType.Text,
                        imeAction = imeAction,
                    ),
                    keyboardActions = if (onDone != null) {
                        KeyboardActions(onDone = { onDone() })
                    } else {
                        KeyboardActions.Default
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (showClear) {
                RoundButton(
                    icon = R.drawable.ic_close,
                    spoken = stringResource(R.string.action_clear),
                    onClick = {
                        field = TextFieldValue("")
                        onChange("")
                    },
                    tint = Colors.muted,
                    size = 32.dp,
                    iconSize = 16.dp,
                )
            }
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
            delay(2_500)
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
        toast(context, context.getString(copied))
    }
}

private const val SENSITIVE_CLIPBOARD_CLEAR_MS = 45_000L

private val sensitiveClipboardHandler by lazy { Handler(Looper.getMainLooper()) }
private var pendingSensitiveClear: Runnable? = null
private var pendingSensitiveDigest: ByteArray? = null
private var sensitiveClipExpiresAt: Long = 0L

internal fun clipboardSet(context: Context, text: String) {
    cancelPendingSensitiveClear()
    writeClipboard(context, text, sensitive = false)
}

private fun writeClipboard(context: Context, text: String, sensitive: Boolean) {
    val clip = context.getSystemService(ClipboardManager::class.java) ?: return
    val data = ClipData.newPlainText("rex", text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        data.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clip.setPrimaryClip(data)
}

/**
 * Copies sensitive material (such as an SSH private key) with Android's sensitive-clip flag and
 * clears the clipboard after [SENSITIVE_CLIPBOARD_CLEAR_MS] if the same value is still on it. Only
 * a SHA-256 digest is retained in memory so the plaintext secret is not pinned globally. On
 * Android 10+ the OS blocks clipboard reads without window focus, so
 * [clearExpiredSensitiveClipboard] finishes the cleanup as soon as the window regains input focus.
 */
internal fun clipboardSetSensitiveWithAutoClear(context: Context, text: String) {
    val appContext = context.applicationContext
    writeClipboard(appContext, text, sensitive = true)
    cancelPendingSensitiveClear()
    pendingSensitiveDigest = sha256(text)
    sensitiveClipExpiresAt = SystemClock.elapsedRealtime() + SENSITIVE_CLIPBOARD_CLEAR_MS
    val clear = Runnable {
        pendingSensitiveClear = null
        clearExpiredSensitiveClipboard(appContext)
    }
    pendingSensitiveClear = clear
    sensitiveClipboardHandler.postDelayed(clear, SENSITIVE_CLIPBOARD_CLEAR_MS)
}

private fun clearExpiredSensitiveClipboard(context: Context) {
    val expected = pendingSensitiveDigest ?: return
    if (SystemClock.elapsedRealtime() < sensitiveClipExpiresAt) return
    val appContext = context.applicationContext
    val clip = appContext.getSystemService(ClipboardManager::class.java) ?: return
    // On Android 10+, primaryClip returns null while unfocused; keep the pending digest so the
    // next window-focus transition clears it once clipboard access is allowed again.
    val primary = clip.primaryClip ?: return
    val current = primary.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(appContext)?.toString()
    val matches = current != null && MessageDigest.isEqual(sha256(current), expected)
    cancelPendingSensitiveClear()
    if (!matches) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        clip.clearPrimaryClip()
    } else {
        clip.setPrimaryClip(ClipData.newPlainText("", ""))
    }
}

private fun cancelPendingSensitiveClear() {
    pendingSensitiveClear?.let(sensitiveClipboardHandler::removeCallbacks)
    pendingSensitiveClear = null
    pendingSensitiveDigest?.fill(0)
    pendingSensitiveDigest = null
    sensitiveClipExpiresAt = 0L
}

private fun sha256(text: String): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

/**
 * Triggers deferred cleanup of an expired sensitive clipboard entry whenever the enclosing
 * Compose window (Activity, Dialog or ModalBottomSheet) regains input focus.
 */
@Composable
internal fun ClearExpiredClipboardOnFocus() {
    val context = LocalContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused) clearExpiredSensitiveClipboard(context)
    }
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
