package me.leaver.rexpocket.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.net.TailscaleStatus
import me.leaver.rexpocket.net.defaultHostname
import me.leaver.rexpocket.net.normalizeControlUrl

/** Tailscale's backend state in the app's own words; empty while nothing is running. */
@Composable
internal fun tailnetState(status: TailscaleStatus): String = when (status.backendState) {
    "" -> ""
    "Running" -> stringResource(R.string.tailscale_state_running)
    "Starting" -> stringResource(R.string.tailscale_state_starting)
    "NeedsLogin" -> stringResource(R.string.tailscale_state_needs_login)
    "NeedsMachineAuth" -> stringResource(R.string.tailscale_state_needs_approval)
    "Stopped", "NoState" -> stringResource(R.string.tailscale_state_stopped)
    else -> status.backendState
}

@Composable
internal fun TailscaleEditorHost(onDismiss: () -> Unit) {
    val model = rexViewModel()
    val tailscale by model.tailscale.collectAsStateWithLifecycle()
    val tailscaleStatus by model.tailscaleStatus.collectAsStateWithLifecycle()
    val tailnetError by model.tailnetError.collectAsStateWithLifecycle()
    TailscaleEditor(
        initial = tailscale,
        status = tailscaleStatus,
        error = tailnetError,
        onCancel = onDismiss,
        onJoin = { name, controlUrl ->
            model.joinTailnet(name, controlUrl)
            onDismiss()
        },
        onUseExternal = {
            model.useExternalTailscale()
            onDismiss()
        },
        onLeave = {
            model.leaveTailnet()
            onDismiss()
        },
    )
}

@Composable
private fun TailscaleEditor(
    initial: TailscaleSettings,
    status: TailscaleStatus,
    error: String?,
    onCancel: () -> Unit,
    onJoin: (String, String) -> Unit,
    onUseExternal: () -> Unit,
    onLeave: () -> Unit,
) {
    val context = LocalContext.current
    val defaultNodeName = remember(context) { defaultHostname(context) }
    var mode by remember(initial.mode) { mutableStateOf(initial.mode) }
    var hostname by remember(initial.hostname) { mutableStateOf(initial.hostname) }
    var controlUrl by remember(initial.controlUrl) { mutableStateOf(initial.controlUrl) }
    val normalizedUrl = remember(controlUrl) { normalizeControlUrl(controlUrl) }
    val state = tailnetState(status)
    val builtInJoined = initial.mode == TailscaleMode.BuiltIn && initial.enabled
    val canConfirm = mode != TailscaleMode.BuiltIn || normalizedUrl != null
    val confirmLabel = stringResource(
        if (mode == TailscaleMode.BuiltIn && !builtInJoined) R.string.tailscale_join else R.string.action_save,
    )
    val isDirty = mode != initial.mode ||
        (mode == TailscaleMode.BuiltIn && (hostname != initial.hostname || controlUrl != initial.controlUrl))
    val guardedCancel = rememberUnsavedDraftGuard(isDirty = isDirty, onCancel = onCancel)
    Column(Modifier.fillMaxWidth()) {
        SheetActionHeader(
            title = stringResource(R.string.tailscale_title),
            canConfirm = canConfirm,
            onCancel = guardedCancel,
            onConfirm = {
                if (mode == TailscaleMode.BuiltIn) {
                    normalizedUrl?.let { onJoin(hostname, it) }
                } else {
                    onUseExternal()
                }
            },
            confirmLabel = confirmLabel,
        )

        Spacer(Modifier.height(12.dp))
        GlassSegmentedControl(
            options = listOf(
                TailscaleMode.BuiltIn to stringResource(R.string.tailscale_mode_built_in),
                TailscaleMode.External to stringResource(R.string.tailscale_mode_external),
            ),
            selected = mode,
            onSelect = { mode = it },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        if (mode == TailscaleMode.BuiltIn) {
            Field(
                hint = stringResource(R.string.tailscale_hostname),
                value = hostname,
                placeholder = defaultNodeName,
                onChange = { hostname = it },
            )
            Spacer(Modifier.height(10.dp))
            Field(
                hint = stringResource(R.string.tailscale_control_url),
                value = controlUrl,
                placeholder = "https://headscale.example.com",
                onChange = { controlUrl = it },
            )
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (controlUrl.isNotBlank() && normalizedUrl == null) {
                    Text(
                        stringResource(R.string.tailscale_control_url_invalid),
                        color = Colors.danger,
                        fontSize = TextStyles.label,
                    )
                }
                if (builtInJoined) {
                    Text(
                        listOfNotNull(
                            state.ifBlank { null },
                            status.networkName.ifBlank { null },
                        ).joinToString(" · ").ifBlank { stringResource(R.string.tailscale_state_starting) },
                        color = if (status.backendState == "Running") Colors.accent else Colors.amber,
                        fontSize = TextStyles.label,
                    )
                }
                error?.let { Text(it, color = Colors.danger, fontSize = TextStyles.label) }
                if (status.loginLinkRejected) {
                    Text(
                        stringResource(R.string.tailscale_login_link_rejected),
                        color = Colors.danger,
                        fontSize = TextStyles.label,
                    )
                }
                if (status.authUrl.isNotBlank()) {
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(Radius.chip))
                            .combinedClickable(
                                role = Role.Button,
                                onClick = {
                                    openLink(
                                        context,
                                        status.authUrl,
                                        copied = R.string.tailscale_login_copied,
                                    )
                                },
                                onLongClick = {
                                    clipboardSet(context, status.authUrl)
                                    toast(context, R.string.tailscale_login_copied)
                                },
                            )
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            status.authUrl,
                            color = Colors.accent,
                            fontSize = TextStyles.label,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        stringResource(R.string.tailscale_login_hint),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        lineHeight = labelLeading,
                    )
                }
                val hint = if (controlUrl.isBlank()) R.string.tailscale_hint else R.string.tailscale_headscale_hint
                Text(
                    stringResource(hint),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    lineHeight = labelLeading,
                )
            }
            if (builtInJoined) {
                Spacer(Modifier.height(16.dp))
                SheetCapsuleButton(
                    label = stringResource(R.string.tailscale_leave),
                    icon = R.drawable.ic_close,
                    onClick = onLeave,
                )
            }
        } else {
            SheetFooter(stringResource(R.string.tailscale_external_hint), verticalPadding = 0.dp)
        }
    }
}
