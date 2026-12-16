package me.leaver.rexpocket.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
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
                    SheetHeader(
                        title = stringResource(R.string.quick_commands_title),
                        onClose = { close {} },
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
    var armedDeleteId by remember { mutableStateOf<String?>(null) }

    Group {
        SheetItem(
            label = stringResource(R.string.quick_command_add),
            color = Colors.accent,
            icon = R.drawable.ic_add,
            keepOpen = true,
            onClick = {
                armedDeleteId = null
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
                        armed = armedDeleteId == cmd.id,
                        onTap = {
                            if (armedDeleteId != null) {
                                armedDeleteId = null
                            } else {
                                onEdit(cmd)
                            }
                        },
                        onArmDelete = { armedDeleteId = cmd.id },
                        onConfirmDelete = {
                            armedDeleteId = null
                            onDelete(cmd.id)
                        },
                    )
                }
            }
        }
    } else {
        Text(
            stringResource(R.string.quick_commands_empty),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
        )
    }
}

@Composable
private fun QuickCommandRow(
    cmd: QuickCommand,
    armed: Boolean,
    onTap: () -> Unit,
    onArmDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
) {
    val reveal = animateFloatAsState(
        targetValue = if (armed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "quickCommandDeleteReveal",
    )
    val showTrash by remember(armed) {
        derivedStateOf { !armed || reveal.value < 0.99f }
    }
    val showDelete by remember(armed) {
        derivedStateOf { armed || reveal.value > 0.005f }
    }
    val actionWidth = 84.dp
    val deleteInteraction = remember { MutableInteractionSource() }
    val deleteSpoken = stringResource(R.string.quick_command_delete, cmd.label)

    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clipToBounds(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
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
            if (showTrash) {
                Box(
                    Modifier
                        .clipToBounds()
                        .layout { measurable, constraints ->
                            val frac = (1f - reveal.value.coerceIn(0f, 1f))
                            val targetW = (52.dp.toPx() * frac).roundToInt()
                            val placeable = measurable.measure(constraints)
                            layout(targetW, placeable.height) {
                                placeable.placeRelative(targetW - placeable.width, 0)
                            }
                        }
                        .graphicsLayer {
                            alpha = (1f - reveal.value.coerceIn(0f, 1f) * 1.6f).coerceIn(0f, 1f)
                        },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(Modifier.requiredWidth(52.dp), contentAlignment = Alignment.CenterEnd) {
                        RoundButton(
                            icon = R.drawable.ic_delete,
                            spoken = deleteSpoken,
                            onClick = onArmDelete,
                            tint = Colors.muted,
                            iconSize = 18.dp,
                            modifier = Modifier.padding(end = Space.xs),
                        )
                    }
                }
            }
        }
        if (showDelete) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val frac = reveal.value.coerceIn(0f, 1f)
                        val targetW = (actionWidth.toPx() * frac).roundToInt()
                        val placeable = measurable.measure(constraints.copy(minWidth = targetW, maxWidth = targetW))
                        layout(targetW, placeable.height) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                    .background(Colors.dangerFill)
                    .background(ProminentTopSheenBrush)
                    .clickable(
                        interactionSource = deleteInteraction,
                        indication = LocalIndication.current,
                        enabled = armed,
                        role = Role.Button,
                        onClick = onConfirmDelete,
                    )
                    .semantics { contentDescription = deleteSpoken },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .requiredWidth(actionWidth)
                        .glassPressScale(deleteInteraction, pressedScale = 0.94f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = Colors.onAccent,
                        fontSize = TextStyles.subhead,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
