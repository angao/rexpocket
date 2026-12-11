package me.leaver.rexpocket.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.SshKeyPair
import me.leaver.rexpocket.core.SshKeySummary
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey

private sealed interface SshKeysRoute {
    data object List : SshKeysRoute
    data object Import : SshKeysRoute
    data class Detail(val keyId: String) : SshKeysRoute
}

@Composable
internal fun SshKeysSheet(
    keys: List<SavedSshKey>,
    hosts: List<SavedHost>,
    onSave: (SavedSshKey) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var route by remember { mutableStateOf<SshKeysRoute>(SshKeysRoute.List) }
    var generateOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<SavedSshKey?>(null) }

    BackHandler(enabled = route != SshKeysRoute.List) { route = SshKeysRoute.List }

    val detailKey = (route as? SshKeysRoute.Detail)?.let { detail ->
        keys.firstOrNull { it.id == detail.keyId }
    }
    LaunchedEffect(route, detailKey) {
        if (route is SshKeysRoute.Detail && detailKey == null) route = SshKeysRoute.List
    }

    val headerTitle = when (route) {
        SshKeysRoute.List -> stringResource(R.string.ssh_keys_title)
        SshKeysRoute.Import -> stringResource(R.string.ssh_key_import)
        is SshKeysRoute.Detail -> detailKey?.label ?: stringResource(R.string.ssh_keys_title)
    }

    ActionSheet(onDismiss = onDismiss) {
        SshKeysHeader(
            title = headerTitle,
            showBack = route != SshKeysRoute.List,
            onBack = { route = SshKeysRoute.List },
            onClose = { close {} },
        )

        when (route) {
            SshKeysRoute.List -> SshKeysListContent(
                keys = keys,
                hosts = hosts,
                onGenerate = { generateOpen = true },
                onImport = { route = SshKeysRoute.Import },
                onOpen = { route = SshKeysRoute.Detail(it.id) },
                onRequestDelete = { confirmDelete = it },
            )

            SshKeysRoute.Import -> SshKeyImportContent(
                onImported = { saved ->
                    onSave(saved)
                    route = SshKeysRoute.Detail(saved.id)
                },
            )

            is SshKeysRoute.Detail -> {
                if (detailKey != null) {
                    SshKeyDetailContent(
                        savedKey = detailKey,
                        usedBy = hosts.filter { it.sshKeyId == detailKey.id },
                        onSave = onSave,
                        onRequestDelete = { confirmDelete = detailKey },
                    )
                }
            }
        }
    }

    if (generateOpen) {
        GenerateSshKeyDialog(
            onDismiss = { generateOpen = false },
            onGenerated = { saved ->
                onSave(saved)
                generateOpen = false
                route = SshKeysRoute.Detail(saved.id)
            },
        )
    }

    val deleting = confirmDelete
    if (deleting != null) {
        val affectedHosts = hosts.filter { it.sshKeyId == deleting.id }
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = Colors.surface,
            title = { Text(stringResource(R.string.ssh_key_delete_title, deleting.label), color = Colors.ink) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ssh_key_delete_body), color = Colors.muted)
                    if (affectedHosts.isNotEmpty()) {
                        Text(
                            stringResource(R.string.ssh_key_delete_affected, affectedHosts.joinToString(", ") { it.label }),
                            color = Colors.amber,
                            fontSize = TextStyles.label,
                            lineHeight = labelLeading,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = null
                        onDelete(deleting.id)
                        if (route is SshKeysRoute.Detail && (route as SshKeysRoute.Detail).keyId == deleting.id) {
                            route = SshKeysRoute.List
                        }
                    },
                ) {
                    Text(stringResource(R.string.action_delete), color = Colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.action_cancel), color = Colors.muted)
                }
            },
        )
    }
}

@Composable
private fun SheetScope.SshKeysListContent(
    keys: List<SavedSshKey>,
    hosts: List<SavedHost>,
    onGenerate: () -> Unit,
    onImport: () -> Unit,
    onOpen: (SavedSshKey) -> Unit,
    onRequestDelete: (SavedSshKey) -> Unit,
) {
    Group(icons = false) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onGenerate)
                .padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_add, tint = Colors.accent, size = 20.dp)
            Spacer(Modifier.width(Space.m))
            Text(
                stringResource(R.string.ssh_key_generate),
                color = Colors.accent,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.Medium,
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onImport)
                .padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_attach_file, tint = Colors.muted, size = 20.dp)
            Spacer(Modifier.width(Space.m))
            Text(
                stringResource(R.string.ssh_key_import),
                color = Colors.ink,
                fontSize = TextStyles.body,
            )
        }
    }
    if (keys.isNotEmpty()) {
        val protectedLabel = stringResource(R.string.ssh_key_protected)
        val summaries = rememberSshKeySummaries(keys)
        Group(icons = false) {
            for (key in keys) {
                key(key.id) {
                    val summary = summaries[key.id]
                    val hostCount = hosts.count { it.sshKeyId == key.id }
                    val usageLabel = when (hostCount) {
                        0 -> null
                        1 -> stringResource(R.string.ssh_key_used_by_one)
                        else -> stringResource(R.string.ssh_key_used_by_count, hostCount)
                    }
                    val subtitle = sshKeyMetaLabel(
                        summary = summary,
                        protectedLabel = if (key.passphrase.isNotEmpty()) protectedLabel else null,
                        usageLabel = usageLabel,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 60.dp)
                                .clickable(role = Role.Button) { onOpen(key) }
                                .padding(start = Space.l, end = Space.xs, top = 10.dp, bottom = 10.dp),
                        ) {
                            Text(
                                key.label,
                                color = Colors.ink,
                                fontSize = TextStyles.body,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    subtitle,
                                    color = Colors.muted,
                                    fontSize = TextStyles.label,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        RoundButton(
                            icon = R.drawable.ic_delete,
                            spoken = stringResource(R.string.action_delete),
                            onClick = { onRequestDelete(key) },
                            tint = Colors.muted,
                            iconSize = 18.dp,
                            modifier = Modifier.padding(end = Space.xs),
                        )
                    }
                }
            }
        }
    } else {
        Text(
            stringResource(R.string.ssh_keys_empty),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
        )
    }
    Spacer(Modifier.height(Space.m))
}

@Composable
private fun SshKeyImportContent(
    onImported: (SavedSshKey) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var privateKey by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var inspection by remember { mutableStateOf<SshKeySummary?>(null) }
    var inspecting by remember { mutableStateOf(false) }
    val defaultName = stringResource(R.string.ssh_key_name_placeholder)

    // Debounce and verify passphrases off the main thread because encrypted OpenSSH keys run bcrypt KDF.
    LaunchedEffect(privateKey, passphrase) {
        if (privateKey.isBlank()) {
            inspection = null
            inspecting = false
            return@LaunchedEffect
        }
        inspecting = true
        delay(SSH_KEY_INSPECT_DEBOUNCE_MS)
        val parsed = withContext(Dispatchers.Default) {
            SshKeyPair.inspect(privateKey, passphrase, verifyPassphrase = true)
        }
        inspection = parsed
        inspecting = false
    }

    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val key = readSshKeyFile(context, uri)
            if (key.isNullOrBlank()) {
                toast(context, context.getString(R.string.ssh_key_unreadable))
            } else {
                privateKey = key
            }
        }
    }

    val current = inspection
    val canSave = !inspecting && current != null && current.passphraseValid && !current.publicKey.isNullOrBlank()
    Spacer(Modifier.height(Space.s))
    Field(
        hint = stringResource(R.string.ssh_key_name),
        value = label,
        placeholder = defaultName,
        onChange = { label = it },
    )
    Spacer(Modifier.height(Space.m))
    Field(
        hint = stringResource(R.string.ssh_private_key),
        value = privateKey,
        password = true,
        singleLine = false,
        minLines = 3,
        onChange = { privateKey = it },
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { pickKey.launch(arrayOf("*/*")) }) {
            Text(stringResource(R.string.ssh_key_file), color = Colors.accent)
        }
        val fp = current?.fingerprint
        if (current != null && !fp.isNullOrBlank()) {
            Text(
                "${current.algorithm} · ${shortFingerprint(fp)}",
                color = Colors.ok,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Field(
        hint = stringResource(R.string.ssh_passphrase),
        value = passphrase,
        password = true,
        onChange = { passphrase = it },
    )
    if (!inspecting && privateKey.isNotBlank() && current == null) {
        Spacer(Modifier.height(Space.s))
        Text(stringResource(R.string.ssh_key_invalid), color = Colors.danger, fontSize = TextStyles.label)
    } else if (!inspecting && current != null && !current.passphraseValid) {
        Spacer(Modifier.height(Space.s))
        Text(stringResource(R.string.ssh_key_passphrase_invalid), color = Colors.amber, fontSize = TextStyles.label)
    }
    Spacer(Modifier.height(Space.l))
    PrimaryButton(
        label = stringResource(R.string.action_save),
        enabled = canSave,
    ) {
        onImported(
            SavedSshKey(
                id = HostStore.newId(),
                label = label.trim().ifBlank { defaultName },
                privateKey = privateKey,
                passphrase = passphrase,
            ),
        )
    }
    Spacer(Modifier.height(Space.m))
}

@Composable
private fun SheetScope.SshKeyDetailContent(
    savedKey: SavedSshKey,
    usedBy: List<SavedHost>,
    onSave: (SavedSshKey) -> Unit,
    onRequestDelete: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var label by remember(savedKey.id, savedKey.label) { mutableStateOf(savedKey.label) }
    var confirmRegenerate by remember { mutableStateOf(false) }
    var regenPassphrase by remember { mutableStateOf("") }
    var regenerating by remember { mutableStateOf(false) }

    val summary = rememberSshKeySummary(savedKey.privateKey, savedKey.passphrase, comment = savedKey.label)

    Spacer(Modifier.height(Space.s))
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            Field(
                hint = stringResource(R.string.ssh_key_name),
                value = label,
                onChange = { label = it },
            )
        }
        val trimmed = label.trim()
        if (trimmed.isNotBlank() && trimmed != savedKey.label) {
            TextButton(onClick = { onSave(savedKey.copy(label = trimmed)) }) {
                Text(stringResource(R.string.action_save), color = Colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    val statusParts = listOfNotNull(
        if (savedKey.passphrase.isNotEmpty()) stringResource(R.string.ssh_key_protected) else null,
        if (usedBy.isNotEmpty()) stringResource(R.string.ssh_key_regenerate_affected, usedBy.joinToString(", ") { it.label }) else null,
    )
    if (statusParts.isNotEmpty()) {
        Spacer(Modifier.height(Space.s))
        Text(
            statusParts.joinToString(" · "),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
        )
    }
    Spacer(Modifier.height(Space.m))
    SshKeyMaterialCards(
        publicKey = summary?.publicKey,
        privateKey = savedKey.privateKey,
        algorithm = summary?.algorithm,
        fingerprint = summary?.fingerprint,
    )
    Group {
        SheetItem(
            label = stringResource(R.string.ssh_key_regenerate),
            icon = R.drawable.ic_swap,
            keepOpen = true,
            onClick = {
                regenPassphrase = ""
                confirmRegenerate = true
            },
        )
        SheetItem(
            label = stringResource(R.string.action_delete),
            color = Colors.danger,
            icon = R.drawable.ic_delete,
            keepOpen = true,
            onClick = onRequestDelete,
        )
    }
    Spacer(Modifier.height(Space.m))

    if (confirmRegenerate) {
        val effectiveLabel = label.trim().ifBlank { savedKey.label }
        AlertDialog(
            onDismissRequest = { if (!regenerating) confirmRegenerate = false },
            containerColor = Colors.surface,
            title = { Text(stringResource(R.string.ssh_key_regenerate_title, effectiveLabel), color = Colors.ink) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.ssh_key_regenerate_body), color = Colors.muted)
                    if (usedBy.isNotEmpty()) {
                        Text(
                            stringResource(R.string.ssh_key_regenerate_affected, usedBy.joinToString(", ") { it.label }),
                            color = Colors.amber,
                            fontSize = TextStyles.label,
                            lineHeight = labelLeading,
                        )
                    }
                    Field(
                        hint = stringResource(R.string.ssh_key_passphrase_optional),
                        value = regenPassphrase,
                        password = true,
                        onChange = { regenPassphrase = it },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !regenerating,
                    onClick = {
                        regenerating = true
                        val secret = regenPassphrase
                        scope.launch {
                            val generated = withContext(Dispatchers.Default) {
                                runCatching {
                                    SshKeyPair.generateEd25519(comment = effectiveLabel, passphrase = secret)
                                }.getOrNull()
                            }
                            regenerating = false
                            confirmRegenerate = false
                            if (generated == null) {
                                toast(context, context.getString(R.string.ssh_key_generate_failed))
                                return@launch
                            }
                            onSave(
                                savedKey.copy(
                                    label = effectiveLabel,
                                    privateKey = generated.privateKey,
                                    passphrase = secret,
                                ),
                            )
                            toast(context, context.getString(R.string.ssh_key_regenerated))
                        }
                    },
                ) {
                    Text(
                        stringResource(if (regenerating) R.string.ssh_key_generating else R.string.ssh_key_regenerate),
                        color = Colors.accent,
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !regenerating, onClick = { confirmRegenerate = false }) {
                    Text(stringResource(R.string.action_cancel), color = Colors.muted)
                }
            },
        )
    }
}

/**
 * Interactive public-key and private-key cards shared between the key library detail sheet and the
 * host editor. Tapping either card opens a copy menu; copying the private key requires explicit
 * confirmation and uses Android's sensitive-clipboard flag with automatic clearing.
 */
@Composable
internal fun SshKeyMaterialCards(
    publicKey: String?,
    privateKey: String,
    algorithm: String? = null,
    fingerprint: String? = null,
    showPrivateKey: Boolean = true,
) {
    val context = LocalContext.current
    var publicMenuOpen by remember { mutableStateOf(false) }
    var privateMenuOpen by remember { mutableStateOf(false) }
    var confirmCopyPrivate by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        if (!publicKey.isNullOrBlank()) {
            Box {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.card))
                        .background(Colors.surface)
                        .border(1.dp, Colors.line, RoundedCornerShape(Radius.card))
                        .clickable(role = Role.Button) { publicMenuOpen = true }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.ssh_key_public),
                            color = Colors.ink,
                            fontSize = TextStyles.subhead,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.ssh_key_tap_to_copy),
                            color = Colors.accent,
                            fontSize = TextStyles.label,
                        )
                    }
                    if (!fingerprint.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            listOfNotNull(algorithm, fingerprint).joinToString(" · "),
                            color = Colors.muted,
                            fontSize = TextStyles.label,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        publicKey,
                        color = Colors.ink,
                        fontSize = TextStyles.label,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = labelLeading,
                    )
                }
                DropdownMenu(
                    expanded = publicMenuOpen,
                    onDismissRequest = { publicMenuOpen = false },
                    containerColor = Colors.surface,
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ssh_key_copy_public), color = Colors.ink) },
                        leadingIcon = { Glyph(R.drawable.ic_copy, Colors.accent, size = 18.dp) },
                        onClick = {
                            publicMenuOpen = false
                            clipboardSet(context, publicKey)
                            toast(context, context.getString(R.string.ssh_key_public_copied))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ssh_key_copy_install_cmd), color = Colors.ink) },
                        leadingIcon = { Glyph(R.drawable.ic_command, Colors.muted, size = 18.dp) },
                        onClick = {
                            publicMenuOpen = false
                            clipboardSet(context, authorizedKeysInstallCommand(publicKey))
                            toast(context, context.getString(R.string.ssh_key_install_cmd_copied))
                        },
                    )
                }
            }
        }

        if (showPrivateKey && privateKey.isNotBlank()) {
            Box {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.card))
                        .background(Colors.surface)
                        .border(1.dp, Colors.line, RoundedCornerShape(Radius.card))
                        .clickable(role = Role.Button) { privateMenuOpen = true }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.ssh_key_private),
                            color = Colors.ink,
                            fontSize = TextStyles.subhead,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.ssh_key_tap_to_copy),
                            color = Colors.muted,
                            fontSize = TextStyles.label,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.ssh_key_private_masked),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "••••••••••••••••••••••••••••",
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
                DropdownMenu(
                    expanded = privateMenuOpen,
                    onDismissRequest = { privateMenuOpen = false },
                    containerColor = Colors.surface,
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ssh_key_copy_private), color = Colors.ink) },
                        leadingIcon = { Glyph(R.drawable.ic_copy, Colors.amber, size = 18.dp) },
                        onClick = {
                            privateMenuOpen = false
                            confirmCopyPrivate = true
                        },
                    )
                }
            }
        }
    }

    if (confirmCopyPrivate) {
        AlertDialog(
            onDismissRequest = { confirmCopyPrivate = false },
            containerColor = Colors.surface,
            title = { Text(stringResource(R.string.ssh_key_copy_private_title), color = Colors.ink) },
            text = { Text(stringResource(R.string.ssh_key_copy_private_body), color = Colors.muted) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmCopyPrivate = false
                        clipboardSetSensitiveWithAutoClear(context, privateKey)
                        toast(context, context.getString(R.string.ssh_key_private_copied))
                    },
                ) {
                    Text(stringResource(R.string.ssh_key_copy_private), color = Colors.amber)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCopyPrivate = false }) {
                    Text(stringResource(R.string.action_cancel), color = Colors.muted)
                }
            },
        )
    }
}

/** Dialog for generating a reusable Ed25519 key pair, shared by [SshKeysSheet] and [HostDialog]. */
@Composable
internal fun GenerateSshKeyDialog(
    initialName: String = "",
    onDismiss: () -> Unit,
    onGenerated: (SavedSshKey) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultName = stringResource(R.string.ssh_key_name_placeholder)
    var label by remember { mutableStateOf(initialName) }
    var passphrase by remember { mutableStateOf("") }
    var generating by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!generating) onDismiss() },
        containerColor = Colors.surface,
        title = { Text(stringResource(R.string.ssh_key_generate), color = Colors.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(
                    hint = stringResource(R.string.ssh_key_name),
                    value = label,
                    autoFocus = true,
                    placeholder = defaultName,
                    onChange = { label = it },
                )
                Field(
                    hint = stringResource(R.string.ssh_key_passphrase_optional),
                    value = passphrase,
                    password = true,
                    onChange = { passphrase = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !generating,
                onClick = {
                    generating = true
                    val name = label.trim().ifBlank { defaultName }
                    val secret = passphrase
                    scope.launch {
                        val generated = withContext(Dispatchers.Default) {
                            runCatching { SshKeyPair.generateEd25519(comment = name, passphrase = secret) }.getOrNull()
                        }
                        generating = false
                        if (generated == null) {
                            toast(context, context.getString(R.string.ssh_key_generate_failed))
                            return@launch
                        }
                        val saved = SavedSshKey(
                            id = HostStore.newId(),
                            label = name,
                            privateKey = generated.privateKey,
                            passphrase = secret,
                        )
                        toast(context, context.getString(R.string.ssh_key_generated))
                        onGenerated(saved)
                    }
                },
            ) {
                Text(
                    stringResource(if (generating) R.string.ssh_key_generating else R.string.ssh_key_generate_action),
                    color = Colors.accent,
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !generating, onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = Colors.muted)
            }
        },
    )
}

@Composable
private fun SshKeysHeader(
    title: String,
    showBack: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 4.dp),
    ) {
        if (showBack) {
            RoundButton(
                R.drawable.ic_back,
                stringResource(R.string.action_back),
                onBack,
                plate = Colors.key,
                size = 38.dp,
                iconSize = 20.dp,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
        Text(
            title,
            color = Colors.ink,
            fontSize = TextStyles.title,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 44.dp),
        )
        RoundButton(
            R.drawable.ic_close,
            stringResource(R.string.action_close),
            onClose,
            plate = Colors.key,
            size = 38.dp,
            iconSize = 20.dp,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

internal const val MAX_SSH_KEY_FILE_BYTES = 64 * 1024
private const val SSH_KEY_INSPECT_DEBOUNCE_MS = 250L

@Composable
internal fun rememberSshKeySummaries(keys: List<SavedSshKey>): Map<String, SshKeySummary?> {
    val summaries by produceState<Map<String, SshKeySummary?>>(initialValue = emptyMap(), keys) {
        value = withContext(Dispatchers.Default) {
            keys.associate { key ->
                key.id to SshKeyPair.inspect(key.privateKey, key.passphrase, comment = key.label)
            }
        }
    }
    return summaries
}

@Composable
internal fun rememberSshKeySummary(
    privateKey: String,
    passphrase: String = "",
    comment: String = "",
    debounceMs: Long = 0L,
): SshKeySummary? {
    val summary by produceState<SshKeySummary?>(
        initialValue = null,
        privateKey,
        passphrase,
        comment,
        debounceMs,
    ) {
        if (privateKey.isBlank()) {
            value = null
            return@produceState
        }
        if (debounceMs > 0L) delay(debounceMs)
        value = withContext(Dispatchers.Default) {
            SshKeyPair.inspect(privateKey, passphrase, comment = comment)
        }
    }
    return summary
}

/** Reads an SSH private key file up to [maxBytes] so picking an unrelated large file cannot OOM. */
internal fun readBoundedSshKey(input: InputStream, maxBytes: Int = MAX_SSH_KEY_FILE_BYTES): String? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name()).takeIf { it.isNotBlank() }
}

internal suspend fun readSshKeyFile(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { readBoundedSshKey(it) }
    }.getOrNull()
}

internal fun sshKeyMetaLabel(
    summary: SshKeySummary?,
    protectedLabel: String? = null,
    usageLabel: String? = null,
): String = listOfNotNull(
    summary?.algorithm,
    summary?.fingerprint?.let(::shortFingerprint),
    protectedLabel,
    usageLabel,
).joinToString(" · ")

internal fun authorizedKeysInstallCommand(publicKey: String): String {
    val escaped = publicKey.trim().replace("'", "'\"'\"'")
    return "mkdir -p ~/.ssh && chmod 700 ~/.ssh && printf '%s\\n' '$escaped' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys"
}

internal fun shortFingerprint(fingerprint: String): String =
    if (fingerprint.length <= 20) fingerprint else fingerprint.take(19) + "…"
