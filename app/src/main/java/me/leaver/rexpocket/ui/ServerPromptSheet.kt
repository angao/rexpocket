package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PromptKind
import me.leaver.rexpocket.core.PromptReply
import me.leaver.rexpocket.core.ServerPrompt

/**
 * Liquid Glass bottom sheet for Rex `rex.ui.input` and `rex.ui.pick` prompts
 * (`client_prompt_requested`), such as Leaf's document browser, agent selector,
 * reader font picker, and voice picker.
 */
@Composable
internal fun ServerPromptSheet(
    prompt: ServerPrompt,
    actionTitle: String?,
    hostLabel: String?,
    onReply: (PromptReply) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val answered = remember(prompt.callId) { MutableRef(false) }
    var text by remember(prompt.callId) { mutableStateOf(prompt.value) }
    var selected by remember(prompt.callId) {
        mutableStateOf<Set<String>>(prompt.items.filter { it.selected }.mapTo(LinkedHashSet()) { it.id })
    }

    fun finish(reply: PromptReply) {
        if (answered.value) return
        answered.value = true
        keyboard?.hide()
        onReply(reply)
    }

    fun submitSelection() {
        val ordered = prompt.items.mapNotNull { item -> item.id.takeIf { it in selected } }
        finish(PromptReply.Items(ordered))
    }

    LaunchedEffect(prompt.callId) {
        focus.requestFocus()
        if (prompt.kind == PromptKind.Input) keyboard?.show()
    }

    val indexedItems = remember(prompt.callId, prompt.items) {
        val seen = HashMap.newHashMap<String, Int>(prompt.items.size)
        prompt.items.map { item ->
            val count = seen.getOrDefault(item.id, 0)
            seen[item.id] = count + 1
            val key: Any = "${item.id}\u0000$count"
            key to item
        }
    }
    val needle = text.trim()
    val filtered = remember(indexedItems, prompt.kind, needle) {
        if (prompt.kind != PromptKind.Pick) {
            emptyList()
        } else if (needle.isEmpty()) {
            indexedItems
        } else {
            indexedItems.filter { (_, item) ->
                item.title.contains(needle, ignoreCase = true) ||
                    item.subtitle?.contains(needle, ignoreCase = true) == true ||
                    item.detail?.contains(needle, ignoreCase = true) == true ||
                    item.id.contains(needle, ignoreCase = true)
            }
        }
    }

    val headerSubtitle = remember(actionTitle, hostLabel) {
        listOfNotNull(
            actionTitle?.takeIf { it.isNotBlank() },
            hostLabel?.takeIf { it.isNotBlank() },
        ).joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    RexModalSheet(onDismissRequest = { finish(PromptReply.Cancelled) }, imeAware = true) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 20.dp, bottom = 14.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val dismiss = LocalSheetDismiss.current
                SheetGlassCircleButton(
                    icon = R.drawable.ic_close,
                    spoken = stringResource(R.string.action_cancel),
                    onClick = { if (dismiss != null) dismiss() else finish(PromptReply.Cancelled) },
                    state = SheetOrbState.Muted,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 4.dp)) {
                    if (prompt.title.isNotEmpty()) {
                        Text(
                            prompt.title,
                            color = Colors.ink,
                            fontSize = TextStyles.title,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (headerSubtitle != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            headerSubtitle,
                            color = Colors.muted,
                            fontSize = TextStyles.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Input or filter field.
            val placeholder = prompt.placeholder ?: stringResource(
                if (prompt.kind == PromptKind.Input) {
                    R.string.prompt_input_placeholder
                } else {
                    R.string.prompt_filter_placeholder
                },
            )
            val submitFromKeyboard: () -> Unit = {
                when {
                    prompt.kind == PromptKind.Input -> finish(PromptReply.Text(text))
                    prompt.allowOther && text.trim().isNotEmpty() -> finish(PromptReply.Text(text.trim()))
                    !prompt.multiple && filtered.size == 1 -> finish(PromptReply.Items(listOf(filtered[0].second.id)))
                    prompt.multiple -> submitSelection()
                }
            }
            SheetSearchBar(
                value = text,
                onValueChange = { text = it },
                placeholder = placeholder,
                icon = if (prompt.kind == PromptKind.Pick) R.drawable.ic_search else R.drawable.ic_edit,
                focusRequester = focus,
                imeAction = ImeAction.Done,
                onDone = submitFromKeyboard,
            )

            Spacer(Modifier.height(10.dp))

            when (prompt.kind) {
                PromptKind.Input -> {
                    val confirmLabel = prompt.confirm
                        ?: if (text.isNotEmpty()) {
                            stringResource(R.string.prompt_use_text, text)
                        } else {
                            stringResource(R.string.prompt_submit)
                        }
                    SheetCapsuleButton(
                        label = confirmLabel,
                        icon = R.drawable.ic_return,
                        color = Colors.accent,
                    ) {
                        finish(PromptReply.Text(text))
                    }
                }

                PromptKind.Pick -> {
                    if (prompt.allowOther && text.trim().isNotEmpty()) {
                        val trimmed = text.trim()
                        val otherLabel = prompt.confirm ?: stringResource(R.string.prompt_use_text, trimmed)
                        SheetCapsuleButton(
                            label = otherLabel,
                            icon = R.drawable.ic_return,
                            color = Colors.accent,
                        ) {
                            finish(PromptReply.Text(trimmed))
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (filtered.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(
                                    if (prompt.items.isEmpty()) {
                                        R.string.prompt_empty
                                    } else {
                                        R.string.search_none
                                    },
                                ),
                                color = Colors.muted,
                                fontSize = TextStyles.subhead,
                            )
                        }
                    } else {
                        val listState = rememberLazyListState()
                        Box(
                            Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                                .glassCard(),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScrollEdgeFade(
                                        canScrollBackward = { listState.canScrollBackward },
                                        canScrollForward = { listState.canScrollForward },
                                    ),
                            ) {
                                itemsIndexed(
                                    items = filtered,
                                    key = { _, entry -> entry.first },
                                    contentType = { _, _ -> "prompt_item" },
                                ) { index, (_, item) ->
                                    if (index > 0) SheetInsetDivider()
                                    val isChecked = item.id in selected
                                    val onSelect = {
                                        if (prompt.multiple) {
                                            selected = LinkedHashSet(selected).apply {
                                                if (!add(item.id)) remove(item.id)
                                            }
                                        } else {
                                            finish(PromptReply.Items(listOf(item.id)))
                                        }
                                    }
                                    SheetListRow(
                                        title = item.title,
                                        subtitle = item.subtitle,
                                        detail = item.detail,
                                        modifier = if (prompt.multiple) {
                                            Modifier.toggleable(
                                                value = isChecked,
                                                role = Role.Checkbox,
                                                onValueChange = { onSelect() },
                                            )
                                        } else {
                                            Modifier.clickable(role = Role.Button, onClick = onSelect)
                                        },
                                    ) {
                                        if (prompt.multiple) {
                                            GlassSelectionCircle(selected = isChecked)
                                        } else {
                                            Glyph(promptIconRes(item.icon), Colors.muted, size = 24.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (prompt.multiple) {
                        Spacer(Modifier.height(10.dp))
                        val confirmLabel = prompt.confirm
                            ?: stringResource(R.string.prompt_confirm_count, selected.size)
                        SheetCapsuleButton(
                            label = confirmLabel,
                            icon = R.drawable.ic_return,
                            color = Colors.accent,
                            onClick = { submitSelection() },
                        )
                    }
                }
            }
        }
    }
}

@DrawableRes
private fun promptIconRes(name: String?): Int = when (name?.lowercase()) {
    "document" -> R.drawable.ic_compose
    "folder" -> R.drawable.ic_sessions
    "branch" -> R.drawable.ic_swap
    "terminal" -> R.drawable.ic_command
    "code" -> R.drawable.ic_build
    "server" -> R.drawable.ic_host
    "database" -> R.drawable.ic_sessions
    "package" -> R.drawable.ic_build
    "globe" -> R.drawable.ic_open_in_new
    "link" -> R.drawable.ic_open_in_new
    "person" -> R.drawable.ic_info
    "tag" -> R.drawable.ic_filter
    "clock" -> R.drawable.ic_info
    "star" -> R.drawable.ic_bolt
    "gear" -> R.drawable.ic_settings
    "plus" -> R.drawable.ic_add
    else -> R.drawable.ic_chevron_right
}
