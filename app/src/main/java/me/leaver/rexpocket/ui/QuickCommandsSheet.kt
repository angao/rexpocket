package me.leaver.rexpocket.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.QuickCommand

@Composable
internal fun QuickCommandsSheet(
    commands: List<QuickCommand>,
    onSave: (QuickCommand) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var editing by remember { mutableStateOf<QuickCommand?>(null) }

    val initial = editing
    if (initial != null) {
        var label by remember(initial.id) { mutableStateOf(initial.label) }
        var command by remember(initial.id) { mutableStateOf(initial.command) }
        var submit by remember(initial.id) { mutableStateOf(initial.submit) }
        val isNew = commands.none { it.id == initial.id }
        ActionSheet(
            onDismiss = { editing = null },
            title = stringResource(if (isNew) R.string.quick_command_add else R.string.quick_command_edit),
        ) {
            Spacer(Modifier.height(Space.s))
            Field(
                hint = stringResource(R.string.quick_command_label),
                value = label,
                placeholder = stringResource(R.string.quick_command_label_placeholder),
                onChange = { label = it },
            )
            Spacer(Modifier.height(Space.m))
            Field(
                hint = stringResource(R.string.quick_command_body),
                value = command,
                autoFocus = isNew,
                singleLine = false,
                minLines = 2,
                placeholder = stringResource(R.string.quick_command_body_placeholder),
                onChange = { command = it },
            )
            Spacer(Modifier.height(Space.m))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .toggleable(value = submit, role = Role.Switch, onValueChange = { submit = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.quick_command_submit),
                        color = Colors.ink,
                        fontSize = TextStyles.body,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.quick_command_submit_hint),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        lineHeight = labelLeading,
                    )
                }
                Spacer(Modifier.width(Space.m))
                Switch(
                    checked = submit,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Colors.onAccent,
                        checkedTrackColor = Colors.accent,
                        checkedBorderColor = Colors.clear,
                        uncheckedThumbColor = Colors.muted,
                        uncheckedTrackColor = Colors.key,
                        uncheckedBorderColor = Colors.line,
                    ),
                )
            }
            Spacer(Modifier.height(Space.l))
            PrimaryButton(
                label = stringResource(R.string.action_save),
                enabled = command.isNotBlank(),
            ) {
                val trimmedCommand = command.trimEnd('\r', '\n')
                val resolvedLabel = label.trim().ifEmpty { QuickCommand.defaultLabel(trimmedCommand) }
                onSave(QuickCommand(initial.id, resolvedLabel, trimmedCommand, submit))
                editing = null
            }
            Spacer(Modifier.height(Space.m))
        }
        return
    }

    ActionSheet(onDismiss = onDismiss, title = stringResource(R.string.quick_commands_title)) {
        Group(icons = false) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button) {
                        editing = QuickCommand(id = HostStore.newId(), label = "", command = "", submit = true)
                    }
                    .padding(horizontal = Space.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(R.drawable.ic_add, tint = Colors.accent, size = 20.dp)
                Spacer(Modifier.width(Space.m))
                Text(
                    stringResource(R.string.quick_command_add),
                    color = Colors.accent,
                    fontSize = TextStyles.body,
                    fontWeight = FontWeight.Medium,
                )
            }
            for (cmd in commands) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 58.dp)
                            .clickable(role = Role.Button) { editing = cmd }
                            .padding(start = Space.l, end = Space.xs, top = 10.dp, bottom = 10.dp),
                    ) {
                        Text(
                            cmd.label,
                            color = Colors.ink,
                            fontSize = TextStyles.body,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            cmd.command.replace('\n', ' '),
                            color = Colors.muted,
                            fontSize = TextStyles.label,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    RoundButton(
                        icon = R.drawable.ic_delete,
                        spoken = stringResource(R.string.quick_command_delete, cmd.label),
                        onClick = { onDelete(cmd.id) },
                        tint = Colors.muted,
                        iconSize = 18.dp,
                        modifier = Modifier.padding(end = Space.xs),
                    )
                }
            }
        }
        if (commands.isEmpty()) {
            Text(
                stringResource(R.string.quick_commands_empty),
                color = Colors.muted,
                fontSize = TextStyles.label,
                lineHeight = labelLeading,
                modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
            )
        }
        Spacer(Modifier.height(Space.m))
    }
}
