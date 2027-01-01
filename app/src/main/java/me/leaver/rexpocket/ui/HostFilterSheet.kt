package me.leaver.rexpocket.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.data.SavedHost

@Composable
internal fun hostFilterLabel(mode: HostFilterMode): String = stringResource(
    when (mode) {
        HostFilterMode.All -> R.string.host_filter_all
        HostFilterMode.Online -> R.string.host_filter_online
        HostFilterMode.Selected -> R.string.host_filter_selected
    },
)

@Composable
internal fun HostFilterSheet(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    filter: HostFilter,
    onMode: (HostFilterMode) -> Unit,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ActionSheet(onDismiss = onDismiss, title = stringResource(R.string.host_filter_title)) {
        Group(icons = false, selectable = true) {
            HostFilterMode.entries.forEach { mode ->
                SheetListRow(
                    title = hostFilterLabel(mode),
                    modifier = Modifier.selectable(
                        selected = filter.mode == mode,
                        role = Role.RadioButton,
                        onClick = { onMode(mode) },
                    ),
                ) {
                    GlassSelectionCircle(selected = filter.mode == mode)
                }
            }
        }
        Group(label = stringResource(R.string.host_filter_choose), icons = false) {
            hosts.forEach { host ->
                val state = hostStates[host.id]
                SheetListRow(
                    title = host.label,
                    subtitle = if (state == null) {
                        stringResource(R.string.host_not_connected)
                    } else {
                        phaseText(state)
                    },
                    modifier = Modifier.toggleable(
                        value = filter.isSelected(host.id),
                        role = Role.Checkbox,
                        onValueChange = { onToggle(host.id) },
                    ),
                ) {
                    GlassSelectionCircle(selected = filter.isSelected(host.id))
                }
            }
        }
        SheetFooter(stringResource(R.string.host_filter_hint), verticalPadding = Space.m)
    }
}
