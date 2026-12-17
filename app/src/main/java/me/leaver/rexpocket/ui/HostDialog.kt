package me.leaver.rexpocket.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.HostAddress
import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.core.TailnetRoute
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.tailnetRoute
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.TailscaleSettings

/**
 * Adding or editing a host in the iOS 26 Liquid Glass sheet layout: circular glass close (`×`)
 * and confirm (`✓`) buttons flanking the centered title, a quiet centered subtitle, bold section
 * headings over full-capsule frosted input pills, and an inline borderless `[ icon ↕ ]` selector
 * inside the alias capsule opening a live Liquid Glass popover menu.
 */
@Composable
internal fun HostDialog(
    initial: SavedHost?,
    tailscale: TailscaleSettings,
    existingHosts: List<SavedHost> = emptyList(),
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (SavedHost) -> Unit,
    onJoinTailnet: () -> Unit,
) {
    ActionSheet(onDismiss = onDismiss, imeAware = true) {
        HostEditor(
            initial = initial,
            tailscale = tailscale,
            existingHosts = existingHosts,
            onCancel = onDismiss,
            onDelete = onDelete,
            onSave = onSave,
            onJoinTailnet = { _ -> onJoinTailnet() },
        )
    }
}

internal data class HostEditorDraft(
    val label: String,
    val icon: HostIcon,
    val address: String,
    val sshUser: String,
    val password: String,
    val lastAppliedAddressUser: String?,
) {
    override fun toString(): String {
        val redactedPassword = if (password.isEmpty()) "" else "[REDACTED]"
        return "HostEditorDraft(label=$label, icon=$icon, address=$address, sshUser=$sshUser, password=$redactedPassword, lastAppliedAddressUser=$lastAppliedAddressUser)"
    }
}

@Composable
internal fun SheetScope.HostEditor(
    initial: SavedHost?,
    tailscale: TailscaleSettings,
    existingHosts: List<SavedHost> = emptyList(),
    initialDraft: HostEditorDraft? = null,
    onCancel: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (SavedHost) -> Unit,
    onJoinTailnet: (unsavedDraft: HostEditorDraft?) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val draftKey = initial?.id
    var label by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.label ?: initial?.label ?: "")
    }
    var icon by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.icon ?: initial?.icon ?: HostIcon.Desktop)
    }
    var iconPickerOpen by remember(draftKey) { mutableStateOf(false) }
    var confirmDelete by remember(draftKey) { mutableStateOf(false) }
    var address by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.address ?: initial?.let(::formatHostAddress) ?: "")
    }
    var sshUser by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.sshUser ?: initial?.sshUser.orEmpty())
    }
    var password by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.password ?: initial?.sshPassword.orEmpty())
    }
    var lastAppliedAddressUser by remember(draftKey, initialDraft) {
        mutableStateOf(
            if (initialDraft != null) initialDraft.lastAppliedAddressUser
            else initial?.let { HostAddressParser.parse(formatHostAddress(it))?.sshUser },
        )
    }
    val parsed = remember(address) { HostAddressParser.parse(address) }
    val ssh = parsed?.viaSsh == true
    val duplicateHost = remember(parsed, existingHosts, initial) {
        if (parsed == null) null
        else existingHosts.firstOrNull { existing ->
            existing.id != initial?.id &&
                    sameHostLiteral(existing.host, parsed.host) &&
                    existing.port == parsed.port &&
                    existing.viaSsh == parsed.viaSsh
        }
    }
    // Sync the username field whenever the address explicitly names a new one; direct edits in the
    // username field then take precedence until the address user changes again.
    LaunchedEffect(parsed?.sshUser) {
        val fromAddress = parsed?.sshUser?.takeIf { it.isNotBlank() }
        if (fromAddress != null && fromAddress != lastAppliedAddressUser) {
            sshUser = fromAddress
        }
        lastAppliedAddressUser = fromAddress
    }
    val user = sshUser.trim().ifBlank { parsed?.sshUser.orEmpty() }
    val sameSshHost = initial != null && initial.viaSsh && parsed != null &&
            sameHostLiteral(initial.host, parsed.host) && initial.port == parsed.port && initial.sshUser == user
    val pinned = if (sameSshHost) initial.sshHostKey else ""
    val identityReady = !ssh || user.isNotBlank()
    val canSave = parsed != null && identityReady

    fun savedHost(viaTailscale: Boolean): SavedHost? {
        val hostAddress = parsed ?: return null
        if (!identityReady) return null
        val keepKeyBinding = password.isEmpty()
        return asSavedHost(
            initial = initial,
            label = label,
            parsed = hostAddress,
            viaTailscale = viaTailscale,
            sshUser = user,
            sshPassword = password,
            sshKeyId = if (keepKeyBinding) initial?.sshKeyId.orEmpty() else "",
            sshPrivateKey = if (keepKeyBinding) initial?.sshPrivateKey.orEmpty() else "",
            sshPassphrase = if (keepKeyBinding) initial?.sshPassphrase.orEmpty() else "",
            sshHostKey = pinned,
            icon = icon,
        )
    }

    fun currentDraft(): HostEditorDraft = HostEditorDraft(
        label = label,
        icon = icon,
        address = address,
        sshUser = sshUser,
        password = password,
        lastAppliedAddressUser = lastAppliedAddressUser,
    )

    SheetActionHeader(
        title = if (initial == null) {
            stringResource(R.string.action_add_host)
        } else {
            stringResource(R.string.action_edit_host)
        },
        canConfirm = canSave,
        onCancel = onCancel,
        onConfirm = {
            val hostAddress = parsed ?: return@SheetActionHeader
            savedHost(viaTailscale = hostAddress.viaTailscale)?.let(onSave)
        },
    )

    Text(
        stringResource(R.string.host_address_hint),
        color = Colors.muted,
        fontSize = TextStyles.label,
        lineHeight = labelLeading,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )

    Spacer(Modifier.height(12.dp))
    AddressInputField(
        address = address,
        isNew = initial == null,
        onChange = { address = it },
    )

    val hasAddressFooter = parsed != null ||
            address.isNotBlank() ||
            duplicateHost != null ||
            (parsed?.plaintext == true && !ssh)
    if (hasAddressFooter) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (parsed != null) {
                Text(
                    listOfNotNull(
                        if (ssh && user.isNotBlank()) "$user@${parsed.host}:${parsed.port}" else "${parsed.host}:${parsed.port}",
                        stringResource(
                            if (ssh) R.string.host_transport_ssh
                            else if (parsed.plaintext) R.string.host_transport_plain
                            else R.string.host_transport_tls,
                        ),
                        when {
                            !parsed.viaTailscale -> null
                            tailscale.mode == TailscaleMode.External -> stringResource(R.string.tailscale_host_external)
                            else -> stringResource(R.string.tailscale_title)
                        },
                    ).joinToString(" · "),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                )
            } else if (address.isNotBlank()) {
                Text(
                    stringResource(R.string.host_address_invalid),
                    color = Colors.danger,
                    fontSize = TextStyles.label,
                )
            }
            if (duplicateHost != null) {
                Text(
                    stringResource(R.string.host_already_saved, duplicateHost.label),
                    color = Colors.amber,
                    fontSize = TextStyles.label,
                )
            }
            if (parsed != null && tailnetRoute(
                    parsed.viaTailscale,
                    tailscale.mode,
                    tailscale.enabled,
                ) == TailnetRoute.NeedsBuiltInJoin
            ) {
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(Radius.chip))
                        .clickable(role = Role.Button) {
                            val saved = savedHost(viaTailscale = true)
                            if (saved != null) {
                                onSave(saved)
                                onJoinTailnet(null)
                            } else {
                                onJoinTailnet(currentDraft())
                            }
                        }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        stringResource(R.string.tailscale_need_join_host),
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                    )
                }
            }
            if (parsed?.plaintext == true && !ssh) {
                Text(
                    stringResource(R.string.field_plaintext_warning),
                    color = Colors.amber,
                    fontSize = TextStyles.label,
                )
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    Field(
        hint = stringResource(R.string.field_alias),
        value = label,
        placeholder = stringResource(R.string.field_name_optional),
        leading = {
            HostIconInlineSelector(
                icon = icon,
                expanded = iconPickerOpen,
                onOpen = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    iconPickerOpen = true
                },
                onDismiss = { iconPickerOpen = false },
                onSelect = { picked ->
                    icon = picked
                    iconPickerOpen = false
                },
            )
        },
        onChange = { label = it },
    )

    if (ssh) {
        Spacer(Modifier.height(16.dp))
        Field(
            hint = stringResource(R.string.ssh_user),
            value = sshUser,
            onChange = { sshUser = it },
        )
        Spacer(Modifier.height(16.dp))
        Field(
            hint = stringResource(R.string.ssh_auth_password),
            value = password,
            password = true,
            placeholder = stringResource(R.string.ssh_password_placeholder),
            onChange = { password = it },
        )
        if (!identityReady) {
            Text(
                stringResource(R.string.ssh_user_required),
                color = Colors.amber,
                fontSize = TextStyles.label,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
    }

    if (onDelete != null) {
        Spacer(Modifier.height(16.dp))
        SheetDangerCapsule(
            label = stringResource(R.string.action_delete),
            icon = R.drawable.ic_delete,
            onClick = { confirmDelete = true },
        )
    }

    if (confirmDelete && onDelete != null && initial != null) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_delete_host, initial.label),
            body = stringResource(R.string.confirm_delete_host_body),
            confirmLabel = stringResource(R.string.action_delete),
            destructive = true,
            onDismiss = { confirmDelete = false },
            onConfirm = { confirmDelete = false; onDelete() },
        )
    }
}

@Composable
private fun AddressInputField(
    address: String,
    isNew: Boolean,
    onChange: (String) -> Unit,
) {
    var exampleIndex by remember { mutableIntStateOf(0) }
    if (isNew && address.isEmpty()) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(2_600)
                exampleIndex = (exampleIndex + 1) % ADDRESS_EXAMPLES.size
            }
        }
    }
    Field(
        hint = stringResource(R.string.field_address),
        value = address,
        autoFocus = isNew,
        placeholder = if (isNew) {
            ADDRESS_EXAMPLES[exampleIndex]
        } else {
            stringResource(R.string.field_address_placeholder)
        },
        onChange = onChange,
    )
}

/**
 * Borderless inline `[ icon ↕ ]` host icon selector sitting inside the Alias capsule, matching
 * iOS's Edit Host icon picker. Tapping opens an anchored live Liquid Glass popover menu.
 */
@Composable
private fun HostIconInlineSelector(
    icon: HostIcon,
    expanded: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (HostIcon) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    val bg by animateColorAsState(
        targetValue = if (expanded) Colors.keyOn else Color.Transparent,
        animationSpec = tween(140),
        label = "hostIconInlineBg",
    )
    val tint by animateColorAsState(
        targetValue = if (expanded) Colors.accent else Colors.ink,
        animationSpec = tween(140),
        label = "hostIconInlineTint",
    )
    val spoken = stringResource(R.string.host_icon_choose) + ": " + stringResource(icon.labelRes)
    Box {
        Box(
            Modifier
                .height(48.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onOpen,
                )
                .semantics { contentDescription = spoken },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .glassPressScale(interaction, pressedScale = 0.92f)
                    .height(36.dp)
                    .clip(shape)
                    .background(bg)
                    .indication(interaction, LocalIndication.current)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Glyph(icon.drawableRes, tint, size = 21.dp)
                Glyph(R.drawable.ic_unfold_more, if (expanded) Colors.accent else Colors.muted, size = 14.dp)
            }
        }
        GlassDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            alignment = Alignment.TopStart,
            minWidth = 148.dp,
            maxWidth = 176.dp,
        ) {
            Column(
                Modifier
                    .heightIn(max = 368.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (option in HostIcon.entries) {
                    val active = option == icon
                    val itemInteraction = remember(option) { MutableInteractionSource() }
                    val itemShape = RoundedCornerShape(14.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .glassPressScale(itemInteraction, pressedScale = 0.96f)
                            .heightIn(min = 48.dp)
                            .clip(itemShape)
                            .background(if (active) Colors.keyOn else Color.Transparent)
                            .selectable(
                                selected = active,
                                interactionSource = itemInteraction,
                                indication = LocalIndication.current,
                                role = Role.RadioButton,
                                onClick = { onSelect(option) },
                            )
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(
                            option.drawableRes,
                            if (active) Colors.accent else Colors.ink,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stringResource(option.labelRes),
                            color = if (active) Colors.accent else Colors.ink,
                            fontSize = TextStyles.subhead,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (active) {
                            Spacer(Modifier.width(6.dp))
                            Glyph(R.drawable.ic_check, Colors.accent, size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}

internal fun formatHostAddress(host: SavedHost): String {
    val hostText = if (host.host.contains(':') && !host.host.startsWith('[')) "[${host.host}]" else host.host
    return if (host.viaSsh) {
        "ssh://$hostText:${host.port}"
    } else {
        val scheme = if (host.plaintext) "ws" else "wss"
        "$scheme://$hostText:${host.port}"
    }
}

internal fun sameHostLiteral(a: String, b: String): Boolean =
    a.trim('[', ']').equals(b.trim('[', ']'), ignoreCase = true)

internal fun asSavedHost(
    initial: SavedHost?,
    label: String,
    parsed: HostAddress,
    viaTailscale: Boolean,
    sshUser: String = "",
    sshPassword: String = "",
    sshKeyId: String = "",
    sshPrivateKey: String = "",
    sshPassphrase: String = "",
    sshHostKey: String = "",
    icon: HostIcon = HostIcon.Desktop,
) = SavedHost(
    id = initial?.id ?: HostStore.newId(),
    label = label.trim().ifBlank { parsed.host },
    host = parsed.host,
    port = parsed.port,
    plaintext = parsed.plaintext,
    viaTailscale = viaTailscale,
    sshUser = if (parsed.viaSsh) sshUser.trim() else "",
    sshPassword = if (parsed.viaSsh) sshPassword else "",
    sshKeyId = if (parsed.viaSsh) sshKeyId else "",
    sshPrivateKey = if (parsed.viaSsh) sshPrivateKey else "",
    sshPassphrase = if (parsed.viaSsh) sshPassphrase else "",
    sshHostKey = if (parsed.viaSsh) sshHostKey else "",
    icon = icon,
)

private val ADDRESS_EXAMPLES = listOf(
    "studio.local:7297",
    "studio.tail1234.ts.net",
    "ssh://you@studio.local",
    "192.168.1.20:7297",
)
