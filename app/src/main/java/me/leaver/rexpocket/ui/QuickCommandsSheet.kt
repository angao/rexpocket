package me.leaver.rexpocket.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf<QuickCommand?>(null) }
    fun closeEditor() {
        keyboard?.hide()
        editing = null
    }

    ActionSheet(onDismiss = onDismiss, imeAware = true, scrollKey = editing?.id) {
        BackHandler(enabled = editing != null) { closeEditor() }
        AnimatedContent(
            targetState = editing,
            contentKey = { it != null },
            transitionSpec = { sheetPageTransition(forward = targetState != null) },
            label = "quickCommandsMode",
        ) { target ->
            Column(Modifier.fillMaxWidth()) {
                if (target != null) {
                    QuickCommandsEditor(
                        initial = target,
                        isNew = commands.none { it.id == target.id },
                        onCancel = ::closeEditor,
                        onSave = { saved ->
                            onSave(saved)
                            closeEditor()
                        },
                    )
                } else {
                    val dismiss = LocalSheetDismiss.current
                    SheetHeader(
                        title = stringResource(R.string.quick_commands_title),
                        onClose = { if (dismiss != null) dismiss() else close {} },
                    )
                    QuickCommandsList(
                        commands = commands,
                        onEdit = { editing = it },
                        onDelete = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SheetScope.QuickCommandsEditor(
    initial: QuickCommand,
    isNew: Boolean,
    onCancel: () -> Unit,
    onSave: (QuickCommand) -> Unit,
) {
    val initialIsNew = remember(initial.id) { isNew }
    var label by remember(initial.id) { mutableStateOf(initial.label) }
    var command by remember(initial.id) { mutableStateOf(initial.command) }
    var submit by remember(initial.id) { mutableStateOf(initial.submit) }
    val canSave = command.isNotBlank()

    SheetActionHeader(
        title = stringResource(if (initialIsNew) R.string.quick_command_add else R.string.quick_command_edit),
        canConfirm = canSave,
        onCancel = onCancel,
        onConfirm = {
            val trimmedCommand = command.trimEnd('\r', '\n')
            val resolvedLabel = label.trim().ifEmpty { QuickCommand.defaultLabel(trimmedCommand) }
            onSave(QuickCommand(initial.id, resolvedLabel, trimmedCommand, submit))
        },
    )
    Spacer(Modifier.height(Space.m))
    Field(
        hint = stringResource(R.string.quick_command_label),
        value = label,
        placeholder = stringResource(R.string.quick_command_label_placeholder),
        onChange = { label = it },
    )
    Spacer(Modifier.height(Space.l))
    Field(
        hint = stringResource(R.string.quick_command_body),
        value = command,
        autoFocus = initialIsNew,
        singleLine = false,
        minLines = 2,
        placeholder = stringResource(R.string.quick_command_body_placeholder),
        onChange = { command = it },
    )
    Spacer(Modifier.height(Space.xs))
    Group(icons = false) {
        SheetSwitchRow(
            label = stringResource(R.string.quick_command_submit),
            subtitle = stringResource(R.string.quick_command_submit_hint),
            checked = submit,
            onCheckedChange = { submit = it },
        )
    }
}

@Composable
internal fun SheetScope.QuickCommandsList(
    commands: List<QuickCommand>,
    onEdit: (QuickCommand) -> Unit,
    onDelete: (String) -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<Pair<QuickCommand, AnchorBounds>?>(null) }

    Group {
        SheetItem(
            label = stringResource(R.string.quick_command_add),
            color = Colors.accent,
            icon = R.drawable.ic_add,
            keepOpen = true,
            onClick = {
                onEdit(QuickCommand(id = HostStore.newId(), label = "", command = "", submit = true))
            },
        )
    }
    if (commands.isNotEmpty()) {
        Group(icons = false) {
            for (cmd in commands) {
                key(cmd.id) {
                    QuickCommandRow(
                        cmd = cmd,
                        onTap = { onEdit(cmd) },
                        onRequestDelete = { anchor -> pendingDelete = cmd to anchor },
                    )
                }
            }
        }
    } else {
        SheetFooter(stringResource(R.string.quick_commands_empty), verticalPadding = Space.m)
    }

    pendingDelete?.let { (cmd, anchor) ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_delete_quick_command, cmd.label),
            body = stringResource(R.string.confirm_delete_quick_command_body),
            confirmLabel = stringResource(R.string.action_delete),
            destructive = true,
            anchor = anchor,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                onDelete(cmd.id)
            },
        )
    }
}

@Composable
private fun QuickCommandRow(
    cmd: QuickCommand,
    onTap: () -> Unit,
    onRequestDelete: (AnchorBounds) -> Unit,
) {
    val deleteAnchor = rememberAnchorBounds()
    val deleteSpoken = stringResource(R.string.quick_command_delete, cmd.label)

    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onTap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = 64.dp)
                .padding(start = Space.l, end = Space.xs, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.Center,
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
            spoken = deleteSpoken,
            onClick = { onRequestDelete(deleteAnchor) },
            tint = Colors.muted,
            iconSize = 18.dp,
            modifier = Modifier
                .popoverAnchor(deleteAnchor)
                .padding(end = Space.xs),
        )
    }
}
