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
import androidx.compose.runtime.key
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
import androidx.compose.ui.text.font.FontFamily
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
import me.leaver.rexpocket.data.SavedSshKey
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
    sshKeys: List<SavedSshKey> = emptyList(),
    onSaveSshKey: (SavedSshKey) -> Unit = {},
    onManageSshKeys: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (SavedHost) -> Unit,
    onJoinTailnet: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var icon by remember { mutableStateOf(initial?.icon ?: HostIcon.Desktop) }
    var iconPickerOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var generateKeyOpen by remember { mutableStateOf(false) }
    var address by remember {
        mutableStateOf(initial?.let(::formatHostAddress) ?: "")
    }
    var sshUser by remember { mutableStateOf(initial?.sshUser.orEmpty()) }
    var password by remember { mutableStateOf(initial?.sshPassword.orEmpty()) }
    var selectedKeyId by remember { mutableStateOf(initial?.sshKeyId.orEmpty()) }
    val legacyInlineKey = remember(initial) {
        initial?.takeIf { it.sshKeyId.isEmpty() && it.sshPrivateKey.isNotEmpty() }
    }
    var useKey by remember {
        mutableStateOf(!initial?.sshKeyId.isNullOrEmpty() || legacyInlineKey != null)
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
    var exampleIndex by remember { mutableIntStateOf(0) }
    if (initial == null && address.isEmpty()) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(2_600)
                exampleIndex = (exampleIndex + 1) % ADDRESS_EXAMPLES.size
            }
        }
    }
    // The account can be in the address or in its own field; the address wins when it names one.
    LaunchedEffect(parsed?.sshUser) {
        val fromAddress = parsed?.sshUser
        if (!fromAddress.isNullOrBlank() && fromAddress != sshUser) sshUser = fromAddress
    }
    val user = parsed?.sshUser?.takeIf { it.isNotBlank() } ?: sshUser.trim()
    val sameSshHost = initial != null && initial.viaSsh && parsed != null &&
        sameHostLiteral(initial.host, parsed.host) && initial.port == parsed.port && initial.sshUser == user
    val pinned = if (sameSshHost) initial.sshHostKey else ""
    val selectedKey = sshKeys.firstOrNull { it.id == selectedKeyId }
    val keepingLegacyInline = selectedKeyId.isEmpty() && legacyInlineKey != null
    val hasKeyCredential = selectedKey != null || keepingLegacyInline
    val identityReady = !ssh || (user.isNotBlank() && (!useKey || hasKeyCredential))
    val canSave = parsed != null && identityReady

    fun savedHost(viaTailscale: Boolean): SavedHost? {
        val hostAddress = parsed ?: return null
        if (!identityReady) return null
        return asSavedHost(
            initial = initial,
            label = label,
            parsed = hostAddress,
            viaTailscale = viaTailscale,
            sshUser = user,
            sshPassword = if (!useKey) password else "",
            sshKeyId = if (useKey && !keepingLegacyInline) selectedKeyId else "",
            sshPrivateKey = if (useKey && keepingLegacyInline) legacyInlineKey.sshPrivateKey else "",
            sshPassphrase = if (useKey && keepingLegacyInline) legacyInlineKey.sshPassphrase else "",
            sshHostKey = pinned,
            icon = icon,
        )
    }

    ActionSheet(onDismiss = onDismiss, imeAware = true) {
        SheetActionHeader(
            title = if (initial == null) {
                stringResource(R.string.action_add_host)
            } else {
                stringResource(R.string.action_edit_host)
            },
            canConfirm = canSave,
            onCancel = onDismiss,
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

        Spacer(Modifier.height(16.dp))
        Field(
            hint = stringResource(R.string.field_address),
            value = address,
            autoFocus = initial == null,
            placeholder = if (initial == null) {
                ADDRESS_EXAMPLES[exampleIndex]
            } else {
                stringResource(R.string.field_address_placeholder)
            },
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
                    Text(
                        stringResource(R.string.tailscale_need_join_host),
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                savedHost(viaTailscale = true)?.let(onSave)
                                onJoinTailnet()
                            }
                            .padding(vertical = 2.dp),
                    )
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

        Spacer(Modifier.height(18.dp))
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
            Spacer(Modifier.height(20.dp))
            GlassSegmentedControl(
                options = listOf(
                    false to stringResource(R.string.ssh_auth_password),
                    true to stringResource(R.string.ssh_auth_key),
                ),
                selected = useKey,
                onSelect = { useKey = it },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(16.dp))
            Field(
                hint = stringResource(R.string.ssh_user),
                value = sshUser,
                onChange = { sshUser = it },
            )

            if (!useKey) {
                Spacer(Modifier.height(14.dp))
                Field(
                    hint = stringResource(R.string.ssh_auth_password),
                    value = password,
                    password = true,
                    placeholder = stringResource(R.string.ssh_password_placeholder),
                    onChange = { password = it },
                )
            } else {
                val keySummaries = rememberSshKeySummaries(sshKeys)
                val protectedLabel = stringResource(R.string.ssh_key_protected)
                val hasSelectableKeys = legacyInlineKey != null || sshKeys.isNotEmpty()
                if (hasSelectableKeys) {
                    Group(
                        label = stringResource(R.string.ssh_keys_title),
                        icons = false,
                        selectable = true,
                    ) {
                        if (legacyInlineKey != null) {
                            val active = keepingLegacyInline
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp)
                                    .selectable(
                                        selected = active,
                                        role = Role.RadioButton,
                                        onClick = { selectedKeyId = "" },
                                    )
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.ssh_key_loaded),
                                    color = Colors.ink,
                                    fontSize = TextStyles.body,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (active) {
                                    Spacer(Modifier.width(12.dp))
                                    Glyph(R.drawable.ic_check, Colors.accent, size = 20.dp)
                                }
                            }
                        }
                        for (key in sshKeys) {
                            key(key.id) {
                                val active = key.id == selectedKeyId
                                val keySummary = keySummaries[key.id]
                                val meta = sshKeyMetaLabel(
                                    summary = keySummary,
                                    protectedLabel = if (key.passphrase.isNotEmpty()) protectedLabel else null,
                                )
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 54.dp)
                                        .selectable(
                                            selected = active,
                                            role = Role.RadioButton,
                                            onClick = { selectedKeyId = key.id },
                                        )
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            key.label,
                                            color = Colors.ink,
                                            fontSize = TextStyles.body,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (meta.isNotBlank()) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                meta,
                                                color = Colors.muted,
                                                fontSize = TextStyles.label,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (active) {
                                        Spacer(Modifier.width(12.dp))
                                        Glyph(R.drawable.ic_check, Colors.accent, size = 20.dp)
                                    }
                                }
                            }
                        }
                    }
                }
                Group(label = if (hasSelectableKeys) null else stringResource(R.string.ssh_keys_title)) {
                    SheetItem(
                        label = stringResource(R.string.ssh_key_generate),
                        color = Colors.accent,
                        icon = R.drawable.ic_add,
                        keepOpen = true,
                        onClick = { generateKeyOpen = true },
                    )
                    if (onManageSshKeys != null) {
                        SheetItem(
                            label = stringResource(R.string.ssh_key_manage),
                            icon = R.drawable.ic_key,
                            keepOpen = true,
                            onClick = onManageSshKeys,
                        )
                    }
                }
                if (selectedKeyId.isNotBlank() && selectedKey == null) {
                    Text(
                        stringResource(R.string.ssh_key_missing),
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                }
            }

            if (!identityReady || pinned.isNotBlank()) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!identityReady) {
                        Text(
                            stringResource(if (user.isBlank()) R.string.ssh_user_required else R.string.ssh_identity_required),
                            color = Colors.amber,
                            fontSize = TextStyles.label,
                        )
                    }
                    if (pinned.isNotBlank()) {
                        Text(
                            stringResource(R.string.ssh_host_key_trusted, pinned),
                            color = Colors.muted,
                            fontSize = TextStyles.label,
                        )
                    }
                }
            }
        }

        if (onDelete != null) {
            Spacer(Modifier.height(20.dp))
            SheetDangerCapsule(
                label = stringResource(R.string.action_delete),
                icon = R.drawable.ic_delete,
                onClick = { confirmDelete = true },
            )
        }

        Spacer(Modifier.height(6.dp))
    }

    if (generateKeyOpen) {
        GenerateSshKeyDialog(
            initialName = label.trim().ifBlank { parsed?.host.orEmpty() },
            onDismiss = { generateKeyOpen = false },
            onGenerated = { generated ->
                onSaveSshKey(generated)
                selectedKeyId = generated.id
                useKey = true
                generateKeyOpen = false
            },
        )
    }

    if (confirmDelete && onDelete != null && initial != null) {
        RexAlertDialog(
            onDismissRequest = { confirmDelete = false },
            destructive = true,
            title = { Text(stringResource(R.string.confirm_delete_host, initial.label), color = Colors.ink) },
            text = { Text(stringResource(R.string.confirm_delete_host_body), color = Colors.muted) },
            confirmButton = {
                GlassTextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                GlassTextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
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
            minWidth = 176.dp,
            maxWidth = 220.dp,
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
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(
                            option.drawableRes,
                            if (active) Colors.accent else Colors.ink,
                            size = 20.dp,
                        )
                        Spacer(Modifier.width(12.dp))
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
                            Spacer(Modifier.width(8.dp))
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
