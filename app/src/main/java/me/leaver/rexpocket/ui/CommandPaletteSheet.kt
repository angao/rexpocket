package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R

internal data class PaletteCommand(
    val group: String,
    val label: String,
    val subtitle: String? = null,
    val detail: String? = null,
    @DrawableRes val icon: Int,
    val danger: Boolean = false,
    val keywords: String = "",
    val onRun: () -> Unit,
)

/**
 * Liquid Glass command palette inspired by Rex iOS: instant search across terminal actions,
 * tabs, panes, and sessions without leaving the active pane.
 */
@Composable
internal fun CommandPaletteSheet(
    commands: List<PaletteCommand>,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }

    fun dismissAndRun(action: () -> Unit) {
        keyboard?.hide()
        onDismiss()
        action()
    }

    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }

    val needle = query.trim().lowercase()
    val filtered = remember(commands, needle) {
        if (needle.isEmpty()) {
            commands
        } else {
            commands.filter { cmd ->
                cmd.label.lowercase().contains(needle) ||
                        cmd.group.lowercase().contains(needle) ||
                        cmd.subtitle?.lowercase()?.contains(needle) == true ||
                        cmd.detail?.lowercase()?.contains(needle) == true ||
                        cmd.keywords.lowercase().contains(needle)
            }
        }
    }
    val grouped = remember(filtered) { filtered.groupBy { it.group }.entries.toList() }

    RexModalSheet(
        onDismissRequest = {
            keyboard?.hide()
            onDismiss()
        },
        imeAware = true,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 22.dp, bottom = 14.dp),
        ) {
            SheetSearchBar(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.command_palette_search),
                focusRequester = focus,
            )

            Spacer(Modifier.height(8.dp))

            if (grouped.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.search_none),
                        color = Colors.muted,
                        fontSize = TextStyles.subhead,
                    )
                }
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    items(
                        items = grouped,
                        key = { (groupName, _) -> groupName },
                        contentType = { "group" },
                    ) { (groupName, items) ->
                        GroupCaption(groupName)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .glassCard(),
                        ) {
                            items.forEachIndexed { index, cmd ->
                                if (index > 0) {
                                    Box(
                                        Modifier
                                            .padding(start = 56.dp)
                                            .fillMaxWidth()
                                            .height(0.5.dp)
                                            .background(Colors.line),
                                    )
                                }
                                PaletteRow(cmd) { dismissAndRun(cmd.onRun) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteRow(cmd: PaletteCommand, onClick: () -> Unit) {
    val ink = if (cmd.danger) Colors.danger else Colors.ink
    val iconTint = if (cmd.danger) Colors.danger else Colors.muted
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (!cmd.subtitle.isNullOrBlank()) 64.dp else 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(cmd.icon, iconTint, size = 24.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                cmd.label,
                color = ink,
                fontSize = TextStyles.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!cmd.subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    cmd.subtitle,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!cmd.detail.isNullOrBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(
                cmd.detail,
                color = Colors.muted,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
