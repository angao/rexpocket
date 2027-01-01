package me.leaver.rexpocket.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.HostAddress
import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.core.PairingLink
import me.leaver.rexpocket.core.PairingLinkParser
import me.leaver.rexpocket.core.TailnetRoute
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.tailnetRoute
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.TailscaleSettings
import kotlin.time.Duration.Companion.milliseconds

/**
 * Adding or editing a host in the iOS 26 Liquid Glass sheet layout: circular glass close (`×`)
 * and confirm (`✓`) buttons flanking the centered title, a quiet centered subtitle, bold section
 * headings over full-capsule frosted input pills, and an inline borderless `[ icon ↕ ]` selector
 * inside the alias capsule opening a live Liquid Glass popover menu.
 */
@Composable
internal fun HostEditorHost(
    initial: SavedHost?,
    initialDraft: HostEditorDraft?,
    onDismiss: () -> Unit,
    onJoinTailnet: (unsavedDraft: HostEditorDraft?) -> Unit,
) {
    val model = rexViewModel()
    val hosts by model.hosts.collectAsStateWithLifecycle()
    val tailscale by model.tailscale.collectAsStateWithLifecycle()
    HostEditor(
        initial = initial,
        tailscale = tailscale,
        existingHosts = hosts,
        initialDraft = initialDraft,
        onCancel = onDismiss,
        onSave = {
            model.saveHost(it)
            onDismiss()
        },
        onJoinTailnet = onJoinTailnet,
        onPair = { link, alias, pickedIcon ->
            model.startPairing(link, label = alias, icon = pickedIcon)
            onDismiss()
        },
    )
}

internal data class PendingHostEdit(val host: SavedHost?, val draft: HostEditorDraft? = null)

internal data class HostEditorDraft(
    val label: String,
    val icon: HostIcon?,
    val address: String,
    val sshUser: String,
    val lastAppliedAddressUser: String?,
)

@Composable
private fun HostEditor(
    initial: SavedHost?,
    tailscale: TailscaleSettings,
    existingHosts: List<SavedHost>,
    initialDraft: HostEditorDraft?,
    onCancel: () -> Unit,
    onSave: (SavedHost) -> Unit,
    onJoinTailnet: (unsavedDraft: HostEditorDraft?) -> Unit,
    onPair: (PairingLink, String, HostIcon?) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val draftKey = initial?.id
    val editingPaired = initial?.viaPairing == true
    var label by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.label ?: initial?.label ?: "")
    }
    var pickedIcon by remember(draftKey, initialDraft) {
        mutableStateOf(if (initialDraft != null) initialDraft.icon else initial?.icon)
    }
    val icon = pickedIcon ?: HostIcon.Desktop
    var iconPickerOpen by remember(draftKey) { mutableStateOf(false) }
    var address by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.address ?: initial?.let(::formatHostAddress) ?: "")
    }
    var sshUser by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.sshUser ?: initial?.sshUser.orEmpty())
    }
    var lastAppliedAddressUser by remember(draftKey, initialDraft) {
        mutableStateOf(initialDraft?.lastAppliedAddressUser)
    }
    val pairingLink = remember(address, initial) {
        if (initial != null) null else PairingLinkParser.parse(address)
    }
    val looksLikePair = remember(address, initial) {
        initial == null && PairingLinkParser.looksLikePairingLink(address)
    }
    val parsed = remember(address, editingPaired, looksLikePair) {
        if (editingPaired || looksLikePair) null else HostAddressParser.parse(address)
    }
    val ssh = parsed?.viaSsh == true
    val duplicateHost = remember(parsed, existingHosts, initial) {
        if (parsed == null) {
            null
        } else {
            existingHosts.firstOrNull { existing ->
                !existing.viaPairing &&
                    existing.id != initial?.id &&
                    sameHostLiteral(existing.host, parsed.host) &&
                    existing.port == parsed.port &&
                    existing.viaSsh == parsed.viaSsh
            }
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
    val canSave = if (initial != null && initial.viaPairing) {
        label.trim().ifBlank { initial.label } != initial.label || icon != initial.icon
    } else {
        pairingLink != null || (parsed != null && identityReady)
    }

    fun savedHost(): SavedHost? {
        if (initial != null && initial.viaPairing) {
            return initial.copy(
                label = label.trim().ifBlank { initial.label },
                icon = icon,
            )
        }
        val hostAddress = parsed ?: return null
        if (!identityReady) return null
        return asSavedHost(
            initial = initial,
            label = label,
            parsed = hostAddress,
            sshUser = user,
            sshHostKey = pinned,
            icon = icon,
        )
    }

    fun currentDraft(): HostEditorDraft = HostEditorDraft(
        label = label,
        icon = pickedIcon,
        address = address,
        sshUser = sshUser,
        lastAppliedAddressUser = lastAppliedAddressUser,
    )

    val initialLabel = initial?.label ?: ""
    val initialIcon = initial?.icon ?: HostIcon.Desktop
    val initialAddress = remember(initial) { initial?.let(::formatHostAddress) ?: "" }
    val initialSshUser = if (initial?.viaSsh == true) initial.sshUser else ""
    val isDirty = if (editingPaired) {
        label != initialLabel || icon != initialIcon
    } else {
        label != initialLabel ||
            icon != initialIcon ||
            address != initialAddress ||
            (ssh && sshUser != initialSshUser)
    }
    val guardedCancel = rememberUnsavedDraftGuard(isDirty = isDirty, onCancel = onCancel)

    Column(Modifier.fillMaxWidth()) {
        SheetActionHeader(
            title = if (initial == null) {
                stringResource(R.string.action_add_host)
            } else {
                stringResource(R.string.action_edit_host)
            },
            canConfirm = canSave,
            confirmLabel = if (pairingLink != null) {
                stringResource(R.string.pairing_action_pair)
            } else {
                stringResource(R.string.action_save)
            },
            onCancel = guardedCancel,
            onConfirm = {
                if (pairingLink != null) {
                    onPair(pairingLink, label, pickedIcon)
                } else {
                    savedHost()?.let(onSave)
                }
            },
        )

        Text(
            stringResource(if (editingPaired) R.string.pairing_edit_readonly else R.string.host_address_hint),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (editingPaired) {
            Spacer(Modifier.height(12.dp))
            SectionHeading(stringResource(R.string.host_connection_section))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .glassCard()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(R.drawable.ic_verified_user, Colors.muted, size = 21.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.pairing_connected_device),
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Spacer(Modifier.height(12.dp))
            AddressInputField(
                address = address,
                isNew = initial == null,
                onChange = { address = it },
            )

            val hasAddressFooter = parsed != null || pairingLink != null || address.isNotBlank()
            if (hasAddressFooter) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (pairingLink != null) {
                        Text(
                            stringResource(
                                R.string.pairing_link_detected,
                                pairingLink.name.ifBlank { "Rex" },
                            ),
                            color = Colors.accent,
                            fontSize = TextStyles.label,
                        )
                    } else if (looksLikePair) {
                        Text(
                            stringResource(R.string.pairing_link_invalid),
                            color = Colors.danger,
                            fontSize = TextStyles.label,
                        )
                    } else if (parsed != null) {
                        Text(
                            listOfNotNull(
                                if (ssh &&
                                    user.isNotBlank()
                                ) {
                                    "$user@${parsed.host}:${parsed.port}"
                                } else {
                                    "${parsed.host}:${parsed.port}"
                                },
                                stringResource(
                                    if (ssh) {
                                        R.string.host_transport_ssh
                                    } else if (parsed.plaintext) {
                                        R.string.host_transport_plain
                                    } else {
                                        R.string.host_transport_tls
                                    },
                                ),
                                when {
                                    !parsed.viaTailscale -> null

                                    tailscale.mode == TailscaleMode.External -> stringResource(
                                        R.string.tailscale_host_external,
                                    )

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
                                    val saved = savedHost()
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
        }

        Spacer(Modifier.height(16.dp))
        Field(
            hint = stringResource(if (editingPaired) R.string.host_details_section else R.string.field_alias),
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
                        pickedIcon = picked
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
            if (!identityReady) {
                Text(
                    stringResource(R.string.ssh_user_required),
                    color = Colors.amber,
                    fontSize = TextStyles.label,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun AddressInputField(address: String, isNew: Boolean, onChange: (String) -> Unit) {
    var exampleIndex by remember { mutableIntStateOf(0) }
    if (isNew && address.isEmpty()) {
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2_600.milliseconds)
                    exampleIndex = (exampleIndex + 1) % ADDRESS_EXAMPLES.size
                }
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
    val shape = CapsuleShape
    val bg = animateColorAsState(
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
                    .drawBehind { drawRect(bg.value) }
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
                    GlassPopoverOption(
                        label = stringResource(option.labelRes),
                        icon = option.drawableRes,
                        selected = option == icon,
                        onClick = { onSelect(option) },
                    )
                }
            }
        }
    }
}

internal fun formatHostAddress(
    host: SavedHost,
    includeUser: Boolean = false,
    omitDefaultSshPort: Boolean = false,
): String {
    if (host.viaPairing) return "rex://pair"
    val hostText = if (host.host.contains(':') && !host.host.startsWith('[')) "[${host.host}]" else host.host
    return if (host.viaSsh) {
        val userPrefix = if (includeUser && host.sshUser.isNotBlank()) "${host.sshUser}@" else ""
        val portSuffix = if (omitDefaultSshPort && host.port == 22) "" else ":${host.port}"
        "ssh://$userPrefix$hostText$portSuffix"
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
    sshUser: String = "",
    sshHostKey: String = "",
    icon: HostIcon = HostIcon.Desktop,
) = SavedHost(
    id = initial?.id ?: HostStore.newId(),
    label = label.trim().ifBlank { parsed.host },
    host = parsed.host,
    port = parsed.port,
    plaintext = parsed.plaintext,
    viaTailscale = parsed.viaTailscale,
    sshUser = if (parsed.viaSsh) sshUser.trim() else "",
    sshHostKey = if (parsed.viaSsh) sshHostKey else "",
    icon = icon,
)

private val ADDRESS_EXAMPLES = listOf(
    "studio.local:7297",
    "studio.tail1234.ts.net",
    "ssh://you@studio.local",
    "192.168.1.20:7297",
)
