package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R

internal data class PaletteCommand(
    val group: String,
    val label: String,
    val subtitle: String? = null,
    val detail: String? = null,
    @DrawableRes val icon: Int,
    val keywords: String = "",
    val onRun: () -> Unit,
)

/**
 * Liquid Glass command palette inspired by Rex iOS: instant search across quick commands,
 * terminal actions, sessions, and server actions without leaving the active pane.
 */
@Composable
internal fun CommandPaletteSheet(commands: List<PaletteCommand>, onDismiss: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }

    fun dismissAndRun(action: () -> Unit) {
        keyboard?.hide()
        onDismiss()
        action()
    }

    val needle = query.trim()
    val filtered = remember(commands, needle) {
        if (needle.isEmpty()) {
            commands
        } else {
            commands.filter { cmd ->
                cmd.label.contains(needle, ignoreCase = true) ||
                    cmd.group.contains(needle, ignoreCase = true) ||
                    cmd.subtitle?.contains(needle, ignoreCase = true) == true ||
                    cmd.detail?.contains(needle, ignoreCase = true) == true ||
                    cmd.keywords.contains(needle, ignoreCase = true)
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
        maxHeightFraction = SHEET_THREE_QUARTER_HEIGHT,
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
                val listState = rememberLazyListState()
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScrollEdgeFade(
                            canScrollBackward = { listState.canScrollBackward },
                            canScrollForward = { listState.canScrollForward },
                        ),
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
                                if (index > 0) SheetInsetDivider()
                                SheetListRow(
                                    title = cmd.label,
                                    subtitle = cmd.subtitle,
                                    detail = cmd.detail,
                                    subtitleMaxLines = 2,
                                    modifier = Modifier.clickable(role = Role.Button) { dismissAndRun(cmd.onRun) },
                                ) {
                                    Glyph(cmd.icon, Colors.muted, size = 24.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
