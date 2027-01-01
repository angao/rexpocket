package me.leaver.rexpocket.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BuiltinKey
import me.leaver.rexpocket.core.CustomKeyAction
import me.leaver.rexpocket.core.KeyBarCategory
import me.leaver.rexpocket.core.KeyBarItem
import me.leaver.rexpocket.core.KeyModifiers
import me.leaver.rexpocket.core.Mod
import me.leaver.rexpocket.core.ShortcutSpecialKey
import me.leaver.rexpocket.core.defaultCustomTextLabel
import me.leaver.rexpocket.core.defaultKeyBarItems
import me.leaver.rexpocket.core.defaultShortcutLabel
import me.leaver.rexpocket.core.describeShortcutAction
import me.leaver.rexpocket.core.lastCodePointText
import me.leaver.rexpocket.core.moveItem
import me.leaver.rexpocket.core.removeById
import me.leaver.rexpocket.core.shortcutKeyDisplayName
import me.leaver.rexpocket.core.shortcutKeyPressForChar
import me.leaver.rexpocket.core.toggleBuiltin
import me.leaver.rexpocket.data.HostStore

// Key bar customizer and custom key editor hosted inside SettingsSheet.

private val ICON_ONLY_ARROW_KEYS = setOf(
    BuiltinKey.ArrowLeft,
    BuiltinKey.ArrowUp,
    BuiltinKey.ArrowDown,
    BuiltinKey.ArrowRight,
)

private val SHORTCUT_MODS = listOf(Mod.Ctrl, Mod.Alt, Mod.Shift)

@Composable
internal fun SheetScope.KeyBarCustomizerBody(
    items: List<KeyBarItem>,
    onChange: (List<KeyBarItem>) -> Unit,
    onEditCustom: (KeyBarItem.Custom) -> Unit,
    onReset: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
    val resetAnchor = rememberAnchorBounds()
    val activeBuiltins = remember(items) {
        items.mapNotNullTo(HashSet()) { (it as? KeyBarItem.Builtin)?.key }
    }
    val isDefault = remember(items) { items == defaultKeyBarItems() }
    val hasCustomKeys = remember(items) { items.any { it is KeyBarItem.Custom } }

    Spacer(Modifier.height(Space.s))
    KeyBarPreviewCard(items = items)

    Group {
        SheetItem(
            label = stringResource(R.string.keybar_custom_add),
            color = Colors.accent,
            icon = R.drawable.ic_add,
            keepOpen = true,
            onClick = {
                onEditCustom(
                    KeyBarItem.Custom(
                        id = HostStore.newId(),
                        label = "",
                        action = CustomKeyAction.Text(""),
                    ),
                )
            },
        )
        if (!isDefault) {
            SheetItem(
                label = stringResource(R.string.keybar_reset_defaults),
                color = if (hasCustomKeys) Colors.danger else Colors.ink,
                icon = R.drawable.ic_swap,
                keepOpen = true,
                modifier = Modifier.popoverAnchor(resetAnchor),
                onClick = {
                    if (hasCustomKeys) {
                        confirmReset = true
                    } else {
                        onReset()
                    }
                },
            )
        }
    }

    if (items.isNotEmpty()) {
        Group(label = stringResource(R.string.keybar_active_keys), icons = false) {
            items.forEachIndexed { index, item ->
                key(item.id) {
                    ActiveKeyRow(
                        item = item,
                        onMoveUp = if (index > 0) ({ onChange(items.moveItem(index, index - 1)) }) else null,
                        onMoveDown = if (index <
                            items.lastIndex
                        ) {
                            ({ onChange(items.moveItem(index, index + 1)) })
                        } else {
                            null
                        },
                        onRemove = { onChange(items.removeById(item.id)) },
                        onEdit = (item as? KeyBarItem.Custom)?.let { custom -> { onEditCustom(custom) } },
                    )
                }
            }
        }
    } else {
        Text(
            stringResource(R.string.keybar_empty_hint),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
        )
    }

    for (category in KeyBarCategory.entries) {
        val categoryKeys = remember(category) { BuiltinKey.entries.filter { it.category == category } }
        GroupCaption(categoryTitle(category))
        Box(
            Modifier
                .fillMaxWidth()
                .glassCard()
                .padding(Space.m),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                for (builtin in categoryKeys) {
                    LibraryKeyChip(
                        key = builtin,
                        active = builtin in activeBuiltins,
                        onClick = { onChange(items.toggleBuiltin(builtin)) },
                    )
                }
            }
        }
    }

    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.keybar_reset_confirm_title),
            body = stringResource(R.string.keybar_reset_confirm_body),
            confirmLabel = stringResource(R.string.keybar_reset_action),
            destructive = true,
            anchor = resetAnchor,
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                onReset()
            },
        )
    }
}

@Composable
private fun KeyBarPreviewCard(items: List<KeyBarItem>) {
    val scroll = rememberScrollState()
    Box(
        Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .height(46.dp)
                .glassCard()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = 0.88f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
                .padding(horizontal = if (items.isEmpty()) 16.dp else 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (items.isEmpty()) {
                Text(
                    stringResource(R.string.keybar_preview_empty),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1,
                )
            } else {
                Row(
                    Modifier.horizontalScroll(scroll),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (item in items) {
                        key(item.id) {
                            KeyCapBadge(item = item, height = 36.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyCapBadge(item: KeyBarItem, height: androidx.compose.ui.unit.Dp = 32.dp) {
    val icon = (item as? KeyBarItem.Builtin)?.let { builtinKeyIcon(it.key) }
    val text = when (item) {
        is KeyBarItem.Builtin -> builtinKeyCapLabel(item.key)
        is KeyBarItem.Custom -> item.label
    }
    Box(
        Modifier
            .height(height)
            .widthIn(min = 38.dp, max = 80.dp)
            .clip(RoundedCornerShape(Radius.chip))
            .background(Colors.key)
            .padding(horizontal = if (icon != null) 4.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Glyph(icon, Colors.ink, size = 18.dp)
        } else {
            Text(
                text,
                color = Colors.ink,
                fontSize = TextStyles.label,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActiveKeyRow(
    item: KeyBarItem,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onRemove: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val title = when (item) {
        is KeyBarItem.Builtin -> builtinKeyFullName(item.key)
        is KeyBarItem.Custom -> item.label
    }
    val subtitle = when (item) {
        is KeyBarItem.Builtin -> builtinKeyHint(item.key)

        is KeyBarItem.Custom -> when (val action = item.action) {
            is CustomKeyAction.Text -> action.text.replace('\n', ' ')
            is CustomKeyAction.Key -> describeShortcutAction(action)
        }
    }
    val monoSubtitle = item is KeyBarItem.Custom
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 64.dp else 56.dp)
            .then(if (onEdit != null) Modifier.clickable(role = Role.Button, onClick = onEdit) else Modifier)
            .padding(start = Space.l, end = Space.s, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KeyCapBadge(item = item)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = Colors.ink,
                    fontSize = TextStyles.body,
                    fontWeight = if (item is KeyBarItem.Custom) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (onEdit != null) {
                    Spacer(Modifier.width(6.dp))
                    Glyph(R.drawable.ic_edit, Colors.muted, size = 14.dp)
                }
            }
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    fontFamily = if (monoSubtitle) FontFamily.Monospace else FontFamily.Default,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(Space.xs))
        RowIconButton(
            icon = R.drawable.ic_arrow_up,
            spoken = stringResource(R.string.keybar_move_up, title),
            onClick = onMoveUp,
        )
        RowIconButton(
            icon = R.drawable.ic_arrow_down,
            spoken = stringResource(R.string.keybar_move_down, title),
            onClick = onMoveDown,
        )
        RowIconButton(
            icon = R.drawable.ic_close,
            spoken = stringResource(R.string.keybar_remove_key, title),
            onClick = onRemove,
        )
    }
}

@Composable
private fun RowIconButton(icon: Int, spoken: String, onClick: (() -> Unit)?) {
    RoundButton(
        icon = icon,
        spoken = spoken,
        onClick = onClick ?: {},
        tint = if (onClick != null) Colors.muted else Colors.muted.copy(alpha = 0.28f),
        iconSize = 18.dp,
        enabled = onClick != null,
    )
}

@Composable
private fun KeyToggleChip(
    interactionKey: Any,
    active: Boolean,
    bg: androidx.compose.ui.graphics.Color,
    role: Role,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescriptionText: String? = null,
    stateDescriptionText: String? = null,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val interaction = remember(interactionKey) { MutableInteractionSource() }
    Row(
        modifier
            .glassPressScale(interaction, pressedScale = 0.94f)
            .height(48.dp)
            .clip(RoundedCornerShape(Radius.chip))
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = role,
                onClick = onClick,
            )
            .semantics {
                selected = active
                if (contentDescriptionText != null) contentDescription = contentDescriptionText
                if (stateDescriptionText != null) stateDescription = stateDescriptionText
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content,
    )
}

@Composable
private fun LibraryKeyChip(key: BuiltinKey, active: Boolean, onClick: () -> Unit) {
    val icon = builtinKeyIcon(key)
    val capLabel = builtinKeyCapLabel(key)
    val tint = if (active) Colors.accent else Colors.ink
    val weight = if (active) FontWeight.SemiBold else FontWeight.Medium
    KeyToggleChip(
        interactionKey = key,
        active = active,
        bg = if (active) Colors.keyOn else Colors.key,
        role = Role.Checkbox,
        onClick = onClick,
        modifier = Modifier.widthIn(min = 48.dp),
        contentDescriptionText = builtinKeyFullName(key),
        stateDescriptionText = stringResource(if (active) R.string.keybar_visible else R.string.keybar_hidden),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Glyph(icon, tint, size = 18.dp)
                if (key !in ICON_ONLY_ARROW_KEYS) {
                    Spacer(Modifier.width(6.dp))
                    Text(capLabel, color = tint, fontSize = TextStyles.label, fontWeight = weight, maxLines = 1)
                }
            } else {
                Text(
                    capLabel,
                    color = tint,
                    fontSize = TextStyles.label,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = weight,
                    maxLines = 1,
                )
            }
        }
    }
}

private enum class CustomKeyMode { Text, Shortcut }

private sealed interface ShortcutTarget {
    data class Special(val key: ShortcutSpecialKey) : ShortcutTarget
    data class Character(val text: String) : ShortcutTarget
}

@Composable
internal fun CustomKeyEditor(
    initial: KeyBarItem.Custom,
    isNew: Boolean,
    onCancel: () -> Unit,
    onSave: (KeyBarItem.Custom) -> Unit,
    onDelete: () -> Unit,
) {
    val initialIsNew = remember(initial.id) { isNew }
    val initialKeyAction = initial.action as? CustomKeyAction.Key
    val initialTextAction = initial.action as? CustomKeyAction.Text

    var mode by remember(initial.id) {
        mutableStateOf(if (initialKeyAction != null) CustomKeyMode.Shortcut else CustomKeyMode.Text)
    }
    var label by remember(initial.id) { mutableStateOf(initial.label) }
    var textValue by remember(initial.id) { mutableStateOf(initialTextAction?.text.orEmpty()) }
    var shortcutMods by remember(initial.id) {
        mutableStateOf(initialKeyAction?.mods ?: setOf(Mod.Ctrl))
    }
    val initialTarget = initialKeyAction?.let { action ->
        ShortcutSpecialKey.fromCode(action.code)?.let { ShortcutTarget.Special(it) }
            ?: KeyModifiers().event(action.toKeyPress()).text.ifEmpty {
                action.code.removePrefix("key_").removePrefix("digit_")
            }.take(1).takeIf { it.isNotEmpty() }?.let { ShortcutTarget.Character(it) }
    }
    var shortcutTarget by remember(initial.id) { mutableStateOf(initialTarget) }

    val resolvedShortcutAction: CustomKeyAction.Key? = when (val target = shortcutTarget) {
        is ShortcutTarget.Special -> CustomKeyAction.Key(
            code = target.key.code,
            mods = shortcutMods,
            text = target.key.text,
            codepoint = target.key.codepoint,
        )

        is ShortcutTarget.Character -> target.text.takeIf { it.length == 1 }?.let { ch ->
            shortcutKeyPressForChar(ch[0])?.let { press ->
                CustomKeyAction.Key(
                    code = press.code,
                    mods = shortcutMods,
                    text = press.text,
                    codepoint = press.codepoint,
                    shifted = press.shifted,
                )
            }
        }

        null -> null
    }

    val defaultLabel = when (mode) {
        CustomKeyMode.Text -> if (textValue.isNotEmpty()) defaultCustomTextLabel(textValue) else ""

        CustomKeyMode.Shortcut -> resolvedShortcutAction?.let {
            defaultShortcutLabel(shortcutMods, shortcutKeyDisplayName(it))
        }.orEmpty()
    }
    val effectiveLabel = label.trim().ifEmpty { defaultLabel }
    val canSave = when (mode) {
        CustomKeyMode.Text -> textValue.isNotEmpty()
        CustomKeyMode.Shortcut -> resolvedShortcutAction != null
    }

    val initialMode = if (initialKeyAction != null) CustomKeyMode.Shortcut else CustomKeyMode.Text
    val initialText = initialTextAction?.text.orEmpty()
    val initialMods = initialKeyAction?.mods ?: setOf(Mod.Ctrl)
    val isDirty = mode != initialMode ||
        label != initial.label ||
        textValue != initialText ||
        shortcutMods != initialMods ||
        shortcutTarget != initialTarget
    val guardedCancel = rememberUnsavedDraftGuard(isDirty = isDirty, onCancel = onCancel)

    Column(Modifier.fillMaxWidth()) {
        SheetActionHeader(
            title = stringResource(if (initialIsNew) R.string.keybar_custom_add else R.string.keybar_custom_edit),
            canConfirm = canSave,
            onCancel = guardedCancel,
            onConfirm = {
                val action: CustomKeyAction = when (mode) {
                    CustomKeyMode.Text -> CustomKeyAction.Text(textValue)
                    CustomKeyMode.Shortcut -> resolvedShortcutAction ?: return@SheetActionHeader
                }
                onSave(KeyBarItem.Custom(id = initial.id, label = effectiveLabel, action = action))
            },
        )

        Spacer(Modifier.height(Space.m))

        GlassSegmentedControl(
            options = listOf(
                CustomKeyMode.Text to stringResource(R.string.keybar_custom_mode_text),
                CustomKeyMode.Shortcut to stringResource(R.string.keybar_custom_mode_shortcut),
            ),
            selected = mode,
            onSelect = { mode = it },
            modifier = Modifier.fillMaxWidth(),
        )

        if (effectiveLabel.isNotEmpty()) {
            Spacer(Modifier.height(Space.m))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .height(44.dp)
                        .widthIn(min = 48.dp, max = 96.dp)
                        .clip(RoundedCornerShape(Radius.chip))
                        .background(Colors.keyOn)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        effectiveLabel,
                        color = Colors.accent,
                        fontSize = TextStyles.label,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(Space.m))

        AnimatedContent(
            targetState = mode,
            transitionSpec = { sheetPageTransition(forward = targetState == CustomKeyMode.Shortcut) },
            label = "customKeyMode",
        ) { activeMode ->
            Column(Modifier.fillMaxWidth()) {
                when (activeMode) {
                    CustomKeyMode.Text -> {
                        Field(
                            hint = stringResource(R.string.keybar_custom_text_field),
                            value = textValue,
                            placeholder = stringResource(R.string.keybar_custom_text_placeholder),
                            clearable = true,
                            onChange = { textValue = it },
                        )
                    }

                    CustomKeyMode.Shortcut -> {
                        SectionHeading(stringResource(R.string.keybar_custom_modifiers))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                        ) {
                            for (mod in SHORTCUT_MODS) {
                                val active = mod in shortcutMods
                                val modName = when (mod) {
                                    Mod.Ctrl -> BuiltinKey.Ctrl.shortLabel
                                    Mod.Alt -> BuiltinKey.Alt.shortLabel
                                    Mod.Shift -> BuiltinKey.Shift.shortLabel
                                }
                                val modBg by animateColorAsState(
                                    targetValue = if (active) Colors.accentFill else Colors.key,
                                    animationSpec = tween(180),
                                    label = "customModBg",
                                )
                                val modInk by animateColorAsState(
                                    targetValue = if (active) Colors.onAccent else Colors.ink,
                                    animationSpec = tween(180),
                                    label = "customModInk",
                                )
                                KeyToggleChip(
                                    interactionKey = mod,
                                    active = active,
                                    bg = modBg,
                                    role = Role.Checkbox,
                                    onClick = { shortcutMods = if (active) shortcutMods - mod else shortcutMods + mod },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        modName,
                                        color = modInk,
                                        fontSize = TextStyles.subhead,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        val shortcutChar = (shortcutTarget as? ShortcutTarget.Character)?.text.orEmpty()
                        Spacer(Modifier.height(Space.l))
                        Field(
                            hint = stringResource(R.string.keybar_custom_key_field),
                            value = shortcutChar,
                            placeholder = stringResource(R.string.keybar_custom_key_placeholder),
                            clearable = true,
                            inputTransformation = InputTransformation {
                                val raw = asCharSequence().toString()
                                val trimmed = lastCodePointText(raw)
                                if (trimmed != raw) replace(0, length, trimmed)
                            },
                            onChange = { input ->
                                shortcutTarget = if (input.isNotEmpty()) ShortcutTarget.Character(input) else null
                            },
                        )
                        if (shortcutChar.isNotEmpty() && resolvedShortcutAction == null) {
                            Spacer(Modifier.height(Space.xs))
                            Text(
                                stringResource(R.string.keybar_custom_key_invalid),
                                color = Colors.danger,
                                fontSize = TextStyles.label,
                                modifier = Modifier.padding(horizontal = Space.l),
                            )
                        }

                        Spacer(Modifier.height(Space.l))
                        SectionHeading(stringResource(R.string.keybar_custom_special_keys))
                        Box(Modifier.fillMaxWidth().glassCard().padding(Space.m)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Space.s),
                                verticalArrangement = Arrangement.spacedBy(Space.s),
                            ) {
                                for (special in ShortcutSpecialKey.entries) {
                                    val active = (shortcutTarget as? ShortcutTarget.Special)?.key == special
                                    KeyToggleChip(
                                        interactionKey = special,
                                        active = active,
                                        bg = if (active) Colors.accentFill else Colors.key,
                                        role = Role.RadioButton,
                                        onClick = {
                                            shortcutTarget = if (active) null else ShortcutTarget.Special(special)
                                        },
                                        modifier = Modifier.widthIn(min = 48.dp),
                                    ) {
                                        Text(
                                            special.label,
                                            color = if (active) Colors.onAccent else Colors.ink,
                                            fontSize = TextStyles.label,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 10.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(Space.l))
        Field(
            hint = stringResource(R.string.keybar_custom_label_field),
            value = label,
            placeholder = defaultLabel.ifEmpty { stringResource(R.string.keybar_custom_label_placeholder) },
            clearable = true,
            onChange = { label = it },
        )

        if (!initialIsNew) {
            Spacer(Modifier.height(Space.l))
            SheetCapsuleButton(
                label = stringResource(R.string.keybar_custom_delete),
                icon = R.drawable.ic_delete,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun categoryTitle(category: KeyBarCategory): String = stringResource(
    when (category) {
        KeyBarCategory.Control -> R.string.keybar_category_control
        KeyBarCategory.Navigation -> R.string.keybar_category_navigation
        KeyBarCategory.Shortcuts -> R.string.keybar_category_shortcuts
        KeyBarCategory.Symbols -> R.string.keybar_category_symbols
        KeyBarCategory.Tools -> R.string.keybar_category_tools
    },
)

@Composable
private fun builtinKeyFullName(key: BuiltinKey): String = when (key) {
    BuiltinKey.ShiftTab -> stringResource(R.string.key_shift_tab)
    BuiltinKey.NewLine -> stringResource(R.string.key_newline)
    BuiltinKey.ArrowLeft -> stringResource(R.string.key_arrow_left_name)
    BuiltinKey.ArrowUp -> stringResource(R.string.key_arrow_up_name)
    BuiltinKey.ArrowDown -> stringResource(R.string.key_arrow_down_name)
    BuiltinKey.ArrowRight -> stringResource(R.string.key_arrow_right_name)
    BuiltinKey.Home -> stringResource(R.string.key_home)
    BuiltinKey.End -> stringResource(R.string.key_end)
    BuiltinKey.PageUp -> stringResource(R.string.key_page_up)
    BuiltinKey.PageDown -> stringResource(R.string.key_page_down)
    BuiltinKey.Delete -> stringResource(R.string.key_delete)
    else -> builtinKeyCapLabel(key)
}

@Composable
private fun builtinKeyHint(key: BuiltinKey): String? {
    val res = when (key) {
        BuiltinKey.Ctrl -> R.string.keybar_hint_ctrl
        BuiltinKey.CtrlC -> R.string.keybar_hint_ctrl_c
        BuiltinKey.Enter -> R.string.keybar_hint_enter
        BuiltinKey.CtrlA -> R.string.keybar_hint_ctrl_a
        BuiltinKey.CtrlW -> R.string.keybar_hint_ctrl_w
        BuiltinKey.CtrlE -> R.string.keybar_hint_ctrl_e
        else -> return null
    }
    return stringResource(res)
}
