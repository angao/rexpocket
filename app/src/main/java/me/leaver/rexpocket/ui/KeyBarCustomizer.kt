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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import me.leaver.rexpocket.core.formatModsWire
import me.leaver.rexpocket.core.lastCodePointText
import me.leaver.rexpocket.core.moveItem
import me.leaver.rexpocket.core.removeById
import me.leaver.rexpocket.core.shortcutKeyDisplayName
import me.leaver.rexpocket.core.shortcutKeyPressForChar
import me.leaver.rexpocket.core.toggleBuiltin
import me.leaver.rexpocket.data.HostStore

// Key bar customizer and custom key editor hosted inside SettingsSheet.

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SheetScope.KeyBarCustomizerBody(
    items: List<KeyBarItem>,
    onChange: (List<KeyBarItem>) -> Unit,
    onEditCustom: (KeyBarItem.Custom) -> Unit,
    onReset: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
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
                onClick = {
                    if (hasCustomKeys) confirmReset = true else onReset()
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
                        canMoveUp = index > 0,
                        canMoveDown = index < items.lastIndex,
                        onMoveUp = { onChange(items.moveItem(index, index - 1)) },
                        onMoveDown = { onChange(items.moveItem(index, index + 1)) },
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
        Text(
            categoryTitle(category),
            color = Colors.muted,
            fontSize = TextStyles.label,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = Space.l, top = 18.dp, bottom = Space.s),
        )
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

    Spacer(Modifier.height(Space.m))

    if (confirmReset) {
        RexAlertDialog(
            onDismissRequest = { confirmReset = false },
            destructive = true,
            title = { Text(stringResource(R.string.keybar_reset_confirm_title)) },
            text = { Text(stringResource(R.string.keybar_reset_confirm_body)) },
            confirmButton = {
                GlassTextButton(
                    onClick = {
                        confirmReset = false
                        onReset()
                    },
                ) {
                    Text(stringResource(R.string.keybar_reset_action))
                }
            },
            dismissButton = {
                GlassTextButton(onClick = { confirmReset = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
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
                .glassCard(RoundedCornerShape(50))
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
private fun KeyCapBadge(
    item: KeyBarItem,
    height: androidx.compose.ui.unit.Dp = 32.dp,
) {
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
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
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
            .heightIn(min = 56.dp)
            .then(if (onEdit != null) Modifier.clickable(role = Role.Button, onClick = onEdit) else Modifier)
            .padding(start = Space.l, end = Space.s, top = 6.dp, bottom = 6.dp),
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
            enabled = canMoveUp,
            onClick = onMoveUp,
        )
        RowIconButton(
            icon = R.drawable.ic_arrow_down,
            spoken = stringResource(R.string.keybar_move_down, title),
            enabled = canMoveDown,
            onClick = onMoveDown,
        )
        RowIconButton(
            icon = R.drawable.ic_close,
            spoken = stringResource(R.string.keybar_remove_key, title),
            enabled = true,
            onClick = onRemove,
        )
    }
}

@Composable
private fun RowIconButton(
    icon: Int,
    spoken: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .width(36.dp)
            .height(48.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = if (enabled) LocalIndication.current else null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.then(if (enabled) Modifier.glassPressScale(interaction, pressedScale = 0.90f) else Modifier)) {
            Glyph(
                icon,
                if (enabled) Colors.muted else Colors.muted.copy(alpha = 0.28f),
                size = 18.dp,
            )
        }
    }
}

@Composable
private fun LibraryKeyChip(
    key: BuiltinKey,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember(key) { MutableInteractionSource() }
    val icon = builtinKeyIcon(key)
    val capLabel = builtinKeyCapLabel(key)
    val fullName = builtinKeyFullName(key)
    val showLabelBesideIcon = icon != null && key !in setOf(
        BuiltinKey.ArrowLeft,
        BuiltinKey.ArrowUp,
        BuiltinKey.ArrowDown,
        BuiltinKey.ArrowRight,
    )
    val stateText = stringResource(if (active) R.string.keybar_visible else R.string.keybar_hidden)
    val bg = if (active) Colors.keyOn else Colors.key
    val tint = if (active) Colors.accent else Colors.ink
    Row(
        Modifier
            .glassPressScale(interaction, pressedScale = 0.94f)
            .height(44.dp)
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(Radius.chip))
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Checkbox,
                onClick = onClick,
            )
            .semantics {
                contentDescription = fullName
                selected = active
                stateDescription = stateText
            }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Glyph(icon, tint, size = 18.dp)
            if (showLabelBesideIcon) {
                Spacer(Modifier.width(6.dp))
                Text(
                    capLabel,
                    color = tint,
                    fontSize = TextStyles.label,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        } else {
            Text(
                capLabel,
                color = tint,
                fontSize = TextStyles.label,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

private enum class CustomKeyMode { Text, Shortcut }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SheetScope.CustomKeyEditor(
    initial: KeyBarItem.Custom,
    isNew: Boolean,
    onCancel: () -> Unit,
    onSave: (KeyBarItem.Custom) -> Unit,
    onDelete: (() -> Unit)? = null,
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
        mutableStateOf(initialKeyAction?.modifierSet() ?: setOf(Mod.Ctrl))
    }
    var selectedSpecial by remember(initial.id) {
        mutableStateOf(initialKeyAction?.let { ShortcutSpecialKey.fromCode(it.code) })
    }
    var shortcutChar by remember(initial.id) {
        mutableStateOf(
            if (initialKeyAction != null && ShortcutSpecialKey.fromCode(initialKeyAction.code) == null) {
                KeyModifiers().event(initialKeyAction.toKeyPress()).text.ifEmpty {
                    initialKeyAction.code.removePrefix("key_").removePrefix("digit_")
                }.take(1)
            } else {
                ""
            },
        )
    }

    val resolvedShortcutAction: CustomKeyAction.Key? = when {
        selectedSpecial != null -> {
            val sp = selectedSpecial!!
            CustomKeyAction.Key(
                code = sp.code,
                mods = formatModsWire(shortcutMods),
                text = sp.text,
                codepoint = sp.codepoint,
            )
        }

        shortcutChar.length == 1 -> shortcutKeyPressForChar(shortcutChar[0])?.let { press ->
            CustomKeyAction.Key(
                code = press.code,
                mods = formatModsWire(shortcutMods),
                text = press.text,
                codepoint = press.codepoint,
                shifted = press.shifted,
            )
        }

        else -> null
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

    SheetActionHeader(
        title = stringResource(if (initialIsNew) R.string.keybar_custom_add else R.string.keybar_custom_edit),
        canConfirm = canSave,
        onCancel = onCancel,
        onConfirm = {
            val action: CustomKeyAction = when (mode) {
                CustomKeyMode.Text -> CustomKeyAction.Text(textValue)
                CustomKeyMode.Shortcut -> resolvedShortcutAction ?: return@SheetActionHeader
            }
            val finalLabel = label.trim().ifEmpty { defaultLabel }
            onSave(KeyBarItem.Custom(id = initial.id, label = finalLabel, action = action))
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
                    Spacer(Modifier.height(Space.m))
                    Field(
                        hint = stringResource(R.string.keybar_custom_label_field),
                        value = label,
                        placeholder = defaultLabel.ifEmpty { stringResource(R.string.keybar_custom_label_placeholder) },
                        clearable = true,
                        onChange = { label = it },
                    )
                }

                CustomKeyMode.Shortcut -> {
                    SectionHeading(stringResource(R.string.keybar_custom_modifiers))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Space.s),
                    ) {
                        for (mod in listOf(Mod.Ctrl, Mod.Alt, Mod.Shift)) {
                            val active = mod in shortcutMods
                            val interaction = remember(mod) { MutableInteractionSource() }
                            val modName = when (mod) {
                                Mod.Ctrl -> stringResource(R.string.key_ctrl)
                                Mod.Alt -> stringResource(R.string.key_alt)
                                Mod.Shift -> stringResource(R.string.key_shift)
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
                            Box(
                                Modifier
                                    .weight(1f)
                                    .glassPressScale(interaction, pressedScale = 0.94f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(Radius.chip))
                                    .background(modBg)
                                    .clickable(
                                        interactionSource = interaction,
                                        indication = LocalIndication.current,
                                        role = Role.Checkbox,
                                        onClick = {
                                            shortcutMods = if (active) shortcutMods - mod else shortcutMods + mod
                                        },
                                    )
                                    .semantics { selected = active },
                                contentAlignment = Alignment.Center,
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

                    Spacer(Modifier.height(Space.m))
                    Field(
                        hint = stringResource(R.string.keybar_custom_key_field),
                        value = shortcutChar,
                        placeholder = stringResource(R.string.keybar_custom_key_placeholder),
                        clearable = true,
                        onChange = { input ->
                            val trimmed = lastCodePointText(input)
                            shortcutChar = trimmed
                            if (trimmed.isNotEmpty()) selectedSpecial = null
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

                    Spacer(Modifier.height(Space.m))
                    SectionHeading(stringResource(R.string.keybar_custom_special_keys))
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
                            for (special in ShortcutSpecialKey.entries) {
                                val active = selectedSpecial == special
                                val interaction = remember(special) { MutableInteractionSource() }
                                val chipBg = if (active) Colors.accentFill else Colors.key
                                val chipInk = if (active) Colors.onAccent else Colors.ink
                                Box(
                                    Modifier
                                        .glassPressScale(interaction, pressedScale = 0.94f)
                                        .height(40.dp)
                                        .widthIn(min = 48.dp)
                                        .clip(RoundedCornerShape(Radius.chip))
                                        .background(chipBg)
                                        .clickable(
                                            interactionSource = interaction,
                                            indication = LocalIndication.current,
                                            role = Role.RadioButton,
                                            onClick = {
                                                selectedSpecial = if (active) null else special
                                                if (!active) shortcutChar = ""
                                            },
                                        )
                                        .semantics { selected = active }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        special.label,
                                        color = chipInk,
                                        fontSize = TextStyles.label,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(Space.m))
                    Field(
                        hint = stringResource(R.string.keybar_custom_label_field),
                        value = label,
                        placeholder = defaultLabel.ifEmpty { stringResource(R.string.keybar_custom_label_placeholder) },
                        clearable = true,
                        onChange = { label = it },
                    )
                }
            }
        }
    }

    if (!initialIsNew && onDelete != null) {
        Spacer(Modifier.height(Space.l))
        SheetDangerCapsule(
            label = stringResource(R.string.keybar_custom_delete),
            icon = R.drawable.ic_delete,
            onClick = onDelete,
        )
    }

    Spacer(Modifier.height(Space.s))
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
    BuiltinKey.Escape -> stringResource(R.string.key_escape)
    BuiltinKey.Tab -> stringResource(R.string.key_tab)
    BuiltinKey.Ctrl -> stringResource(R.string.key_ctrl)
    BuiltinKey.CtrlC -> stringResource(R.string.key_ctrl_c)
    BuiltinKey.Alt -> stringResource(R.string.key_alt)
    BuiltinKey.Shift -> stringResource(R.string.key_shift)
    BuiltinKey.Enter -> stringResource(R.string.action_enter)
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
    BuiltinKey.Paste -> stringResource(R.string.key_paste)
    BuiltinKey.Attach -> stringResource(R.string.upload_attach)
    else -> key.shortLabel
}

@Composable
private fun builtinKeyHint(key: BuiltinKey): String? = when (key) {
    BuiltinKey.Ctrl -> stringResource(R.string.keybar_hint_ctrl)
    BuiltinKey.CtrlC -> stringResource(R.string.keybar_hint_ctrl_c)
    BuiltinKey.Enter -> stringResource(R.string.keybar_hint_enter)
    BuiltinKey.CtrlD -> stringResource(R.string.keybar_hint_ctrl_d)
    BuiltinKey.CtrlZ -> stringResource(R.string.keybar_hint_ctrl_z)
    BuiltinKey.CtrlR -> stringResource(R.string.keybar_hint_ctrl_r)
    BuiltinKey.CtrlL -> stringResource(R.string.keybar_hint_ctrl_l)
    BuiltinKey.CtrlA -> stringResource(R.string.keybar_hint_ctrl_a)
    BuiltinKey.CtrlE -> stringResource(R.string.keybar_hint_ctrl_e)
    BuiltinKey.CtrlW -> stringResource(R.string.keybar_hint_ctrl_w)
    BuiltinKey.CtrlU -> stringResource(R.string.keybar_hint_ctrl_u)
    BuiltinKey.CtrlB -> stringResource(R.string.keybar_hint_ctrl_b)
    else -> null
}
