package me.leaver.rexpocket.ui

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material3.Text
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
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.data.TailscaleSettings
import me.leaver.rexpocket.net.TailscaleStatus

/** Tailscale's backend state in the app's own words; empty while nothing is running. */
@Composable
internal fun tailnetState(status: TailscaleStatus): String = when (status.backendState) {
    "" -> ""
    "Running" -> stringResource(R.string.tailscale_state_running)
    "Starting" -> stringResource(R.string.tailscale_state_starting)
    "NeedsLogin" -> stringResource(R.string.tailscale_state_needs_login)
    "NeedsMachineAuth" -> stringResource(R.string.tailscale_state_needs_approval)
    "Stopped", "NoState" -> stringResource(R.string.tailscale_state_stopped)
    else -> status.text.ifBlank { status.backendState }
}

@Composable
internal fun TailscaleDialog(
    initial: TailscaleSettings,
    status: TailscaleStatus,
    error: String?,
    onDismiss: () -> Unit,
    onJoin: (String) -> Unit,
    onUseExternal: () -> Unit,
    onLeave: () -> Unit,
) {
    ActionSheet(onDismiss = onDismiss, imeAware = true) {
        TailscaleEditor(
            initial = initial,
            status = status,
            error = error,
            onCancel = onDismiss,
            onJoin = onJoin,
            onUseExternal = onUseExternal,
            onLeave = onLeave,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SheetScope.TailscaleEditor(
    initial: TailscaleSettings,
    status: TailscaleStatus,
    error: String?,
    onCancel: () -> Unit,
    onJoin: (String) -> Unit,
    onUseExternal: () -> Unit,
    onLeave: () -> Unit,
) {
    val context = LocalContext.current
    var mode by remember(initial.mode) { mutableStateOf(initial.mode) }
    var hostname by remember(initial.hostname) { mutableStateOf(initial.hostname) }
    val state = tailnetState(status)
    val builtInJoined = initial.mode == TailscaleMode.BuiltIn && initial.enabled
    val confirmLabel = stringResource(
        if (mode == TailscaleMode.BuiltIn && !builtInJoined) R.string.tailscale_join else R.string.action_save,
    )
    SheetActionHeader(
        title = stringResource(R.string.tailscale_title),
        canConfirm = true,
        onCancel = onCancel,
        onConfirm = { if (mode == TailscaleMode.BuiltIn) onJoin(hostname) else onUseExternal() },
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
            onChange = { hostname = it },
        )
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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
            Text(
                stringResource(R.string.tailscale_hint),
                color = Colors.muted,
                fontSize = TextStyles.label,
                lineHeight = labelLeading,
            )
        }
        if (builtInJoined) {
            Spacer(Modifier.height(16.dp))
            SheetDangerCapsule(
                label = stringResource(R.string.tailscale_leave),
                icon = R.drawable.ic_close,
                onClick = onLeave,
            )
        }
    } else {
        Text(
            stringResource(R.string.tailscale_external_hint),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}
