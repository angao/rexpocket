package me.leaver.rexpocket.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.HostAddress
import me.leaver.rexpocket.core.HostAddressParser
import me.leaver.rexpocket.core.TailnetRoute
import me.leaver.rexpocket.core.TailscaleMode
import me.leaver.rexpocket.core.tailnetRoute
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
import me.leaver.rexpocket.data.TailscaleSettings

/**
 * Adding a host is an address and an optional alias. The port, the scheme and whether the address
 * has to go through the built-in Tailscale node all follow from the address, and the line under the
 * field says what the app made of it - or, while there is nothing to make of it yet, what can be
 * typed there. `ssh://user@host` adds the account: Rex is then reached through that machine's SSH
 * daemon, with a password or a private key.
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }
    var generateKeyOpen by remember { mutableStateOf(false) }
    var address by remember {
        mutableStateOf(initial?.let(::formatHostAddress) ?: "")
    }
    var sshUser by remember { mutableStateOf(initial?.sshUser.orEmpty()) }
    var password by remember { mutableStateOf(initial?.sshPassword.orEmpty()) }
    var selectedKeyId by remember { mutableStateOf(initial?.sshKeyId.orEmpty()) }
    var privateKey by remember { mutableStateOf(initial?.sshPrivateKey.orEmpty()) }
    var passphrase by remember { mutableStateOf(initial?.sshPassphrase.orEmpty()) }
    var customInlineKey by remember {
        mutableStateOf(initial?.sshKeyId.isNullOrEmpty() && !initial?.sshPrivateKey.isNullOrEmpty())
    }
    var useKey by remember {
        mutableStateOf(!initial?.sshKeyId.isNullOrEmpty() || !initial?.sshPrivateKey.isNullOrEmpty())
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
    val hasKeyCredential = if (customInlineKey) privateKey.isNotBlank() else selectedKey != null
    val identityReady = !ssh || (user.isNotBlank() && (!useKey || hasKeyCredential))
    val canSave = parsed != null && identityReady

    fun savedHost(viaTailscale: Boolean): SavedHost? {
        val hostAddress = parsed ?: return null
        return asSavedHost(
            initial = initial,
            label = label,
            parsed = hostAddress,
            viaTailscale = viaTailscale,
            sshUser = user,
            sshPassword = if (!useKey) password else "",
            sshKeyId = if (useKey && !customInlineKey) selectedKeyId else "",
            sshPrivateKey = if (useKey && customInlineKey) privateKey else "",
            sshPassphrase = if (useKey && customInlineKey) passphrase else "",
            sshHostKey = pinned,
        )
    }

    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val key = readSshKeyFile(context, uri)
            if (key.isNullOrBlank()) {
                toast(context, R.string.ssh_key_unreadable)
            } else {
                privateKey = key
                customInlineKey = true
                useKey = true
            }
        }
    }

    RexAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial == null) stringResource(R.string.action_add_host) else stringResource(R.string.action_edit_host),
                color = Colors.ink,
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Field(
                    stringResource(R.string.field_address),
                    address,
                    placeholder = if (initial == null) ADDRESS_EXAMPLES[exampleIndex] else stringResource(R.string.field_address_placeholder),
                ) { address = it }
                if (duplicateHost != null) {
                    Text(
                        stringResource(R.string.host_already_saved, duplicateHost.label),
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                    )
                }
                if (parsed != null) {
                    Text(
                        listOfNotNull(
                            if (ssh && user.isNotBlank()) "$user@${parsed.host}:${parsed.port}" else "${parsed.host}:${parsed.port}",
                            stringResource(if (ssh) R.string.host_transport_ssh else if (parsed.plaintext) R.string.host_transport_plain else R.string.host_transport_tls),
                            when {
                                !parsed.viaTailscale -> null
                                tailscale.mode == TailscaleMode.External -> stringResource(R.string.tailscale_host_external)
                                else -> stringResource(R.string.tailscale_title)
                            },
                        ).joinToString(" · "),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                    )
                } else {
                    // Nothing was typed yet, or what was typed is not an address: say what can be.
                    if (address.isNotBlank()) {
                        Text(
                            stringResource(R.string.host_address_invalid),
                            color = Colors.danger,
                            fontSize = TextStyles.label
                        )
                    }
                    Text(
                        stringResource(R.string.host_address_hint),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        lineHeight = labelLeading,
                    )
                }
                Field(
                    stringResource(R.string.field_alias),
                    label,
                    placeholder = stringResource(R.string.field_name_optional),
                ) { label = it }
                if (ssh) {
                    Text(stringResource(R.string.ssh_address_hint), color = Colors.muted, fontSize = TextStyles.label)
                    Field(stringResource(R.string.ssh_user), sshUser) { sshUser = it }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlassTextButton(onClick = { useKey = false }) {
                            Text(
                                stringResource(R.string.ssh_auth_password),
                                color = if (!useKey) Colors.accent else Colors.muted,
                                fontWeight = if (!useKey) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                        GlassTextButton(onClick = { useKey = true }) {
                            Text(
                                stringResource(R.string.ssh_auth_key),
                                color = if (useKey) Colors.accent else Colors.muted,
                                fontWeight = if (useKey) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                    if (useKey) {
                        if (!customInlineKey) {
                            val keySummaries = rememberSshKeySummaries(sshKeys)
                            if (sshKeys.isNotEmpty()) {
                                val protectedLabel = stringResource(R.string.ssh_key_protected)
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (key in sshKeys) {
                                        key(key.id) {
                                            val active = key.id == selectedKeyId
                                            val keySummary = keySummaries[key.id]
                                            Row(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(Radius.chip))
                                                    .background(if (active) Colors.keyOn else Colors.key)
                                                    .border(
                                                        1.dp,
                                                        if (active) Colors.accent else Colors.line,
                                                        RoundedCornerShape(Radius.chip),
                                                    )
                                                    .clickable(role = Role.RadioButton) {
                                                        selectedKeyId = key.id
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        key.label,
                                                        color = Colors.ink,
                                                        fontSize = TextStyles.subhead,
                                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    val meta = sshKeyMetaLabel(
                                                        summary = keySummary,
                                                        protectedLabel = if (key.passphrase.isNotEmpty()) protectedLabel else null,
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
                                                    Spacer(Modifier.width(8.dp))
                                                    Glyph(R.drawable.ic_check, Colors.accent, size = 18.dp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (selectedKeyId.isNotBlank() && selectedKey == null) {
                                Text(
                                    stringResource(R.string.ssh_key_missing),
                                    color = Colors.amber,
                                    fontSize = TextStyles.label
                                )
                            }
                            if (selectedKey != null) {
                                val selectedSummary = keySummaries[selectedKey.id]
                                SshKeyMaterialCards(
                                    publicKey = selectedSummary?.publicKey,
                                    privateKey = selectedKey.privateKey,
                                    algorithm = selectedSummary?.algorithm,
                                    fingerprint = selectedSummary?.fingerprint,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                GlassTextButton(onClick = { generateKeyOpen = true }) {
                                    Text(stringResource(R.string.ssh_key_generate), color = Colors.accent)
                                }
                                if (onManageSshKeys != null) {
                                    GlassTextButton(onClick = onManageSshKeys) {
                                        Text(stringResource(R.string.ssh_key_manage), color = Colors.muted)
                                    }
                                }
                            }
                            GlassTextButton(onClick = { customInlineKey = true }) {
                                Text(stringResource(R.string.ssh_key_custom_inline), color = Colors.muted)
                            }
                        } else {
                            if (sshKeys.isNotEmpty() || selectedKeyId.isNotBlank()) {
                                GlassTextButton(onClick = { customInlineKey = false }) {
                                    Text(stringResource(R.string.ssh_keys_title), color = Colors.accent)
                                }
                            } else {
                                GlassTextButton(onClick = { generateKeyOpen = true }) {
                                    Text(stringResource(R.string.ssh_key_generate), color = Colors.accent)
                                }
                            }
                            Field(
                                stringResource(R.string.ssh_private_key),
                                privateKey,
                                password = true,
                                singleLine = false,
                                minLines = 3
                            ) { privateKey = it }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                GlassTextButton(onClick = { pickKey.launch(arrayOf("*/*")) }) {
                                    Text(stringResource(R.string.ssh_key_file), color = Colors.accent)
                                }
                                if (privateKey.isNotBlank()) {
                                    Text(
                                        stringResource(R.string.ssh_key_loaded),
                                        color = Colors.ok,
                                        fontSize = TextStyles.label
                                    )
                                }
                            }
                            Field(stringResource(R.string.ssh_passphrase), passphrase, password = true) {
                                passphrase = it
                            }
                            val inlineSummary = rememberSshKeySummary(privateKey, passphrase, debounceMs = 250L)
                            if (!inlineSummary?.publicKey.isNullOrBlank()) {
                                SshKeyMaterialCards(
                                    publicKey = inlineSummary.publicKey,
                                    privateKey = privateKey,
                                    algorithm = inlineSummary.algorithm,
                                    fingerprint = inlineSummary.fingerprint,
                                    showPrivateKey = false,
                                )
                            }
                        }
                    } else {
                        Field(stringResource(R.string.ssh_password), password, password = true) { password = it }
                    }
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
                            fontSize = TextStyles.label
                        )
                    }
                }
                if (parsed != null && tailnetRoute(
                        parsed.viaTailscale,
                        tailscale.mode,
                        tailscale.enabled
                    ) == TailnetRoute.NeedsBuiltInJoin
                ) {
                    Text(
                        stringResource(R.string.tailscale_need_join_host),
                        color = Colors.amber,
                        fontSize = TextStyles.label,
                        modifier = Modifier.clickable {
                            savedHost(viaTailscale = true)?.let(onSave)
                            onJoinTailnet()
                        },
                    )
                }
                if (parsed?.plaintext == true && !ssh) {
                    Text(
                        stringResource(R.string.field_plaintext_warning),
                        color = Colors.amber,
                        fontSize = TextStyles.label
                    )
                }
            }
        },
        confirmButton = {
            // Nothing to save until the address says where to connect and how to get in.
            GlassTextButton(
                enabled = canSave,
                onClick = {
                    val hostAddress = parsed ?: return@GlassTextButton
                    savedHost(viaTailscale = hostAddress.viaTailscale)?.let(onSave)
                },
            ) {
                Text(
                    stringResource(R.string.action_save),
                    color = if (canSave) Colors.accent else Colors.muted,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        neutralButton = onDelete?.let {
            {
                GlassTextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(R.string.action_delete), color = Colors.danger)
                }
            }
        },
        dismissButton = {
            GlassTextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = Colors.muted)
            }
        },
    )
    if (generateKeyOpen) {
        GenerateSshKeyDialog(
            initialName = label.trim().ifBlank { parsed?.host.orEmpty() },
            onDismiss = { generateKeyOpen = false },
            onGenerated = { generated ->
                onSaveSshKey(generated)
                selectedKeyId = generated.id
                customInlineKey = false
                useKey = true
                generateKeyOpen = false
            },
        )
    }
    if (confirmDelete && onDelete != null && initial != null) {
        RexAlertDialog(
            onDismissRequest = { confirmDelete = false },
            destructive = true,
            alert = true,
            title = { Text(stringResource(R.string.confirm_delete_host, initial.label), color = Colors.ink) },
            text = { Text(stringResource(R.string.confirm_delete_host_body), color = Colors.muted) },
            confirmButton = {
                GlassTextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = Colors.danger,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                GlassTextButton(onClick = { confirmDelete = false }) {
                    Text(
                        stringResource(R.string.action_cancel),
                        color = Colors.ink,
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
        )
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
)

private val ADDRESS_EXAMPLES = listOf(
    "studio.local:7297",
    "studio.tail1234.ts.net",
    "ssh://you@studio.local",
    "192.168.1.20:7297",
)
