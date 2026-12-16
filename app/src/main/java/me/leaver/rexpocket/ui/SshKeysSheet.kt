package me.leaver.rexpocket.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.GeneratedSshKey
import me.leaver.rexpocket.core.SshKeyPair
import me.leaver.rexpocket.core.SshKeySummary
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey

internal sealed interface SshKeysRoute {
    data object List : SshKeysRoute
    data object Import : SshKeysRoute
}

@Composable
internal fun sshKeysTitle(route: SshKeysRoute): String = when (route) {
    SshKeysRoute.List -> stringResource(R.string.ssh_keys_title)
    SshKeysRoute.Import -> stringResource(R.string.ssh_key_import)
}

@Composable
internal fun SheetScope.SshKeysBody(
    route: SshKeysRoute,
    onRouteChange: (SshKeysRoute) -> Unit,
    keys: List<SavedSshKey>,
    hosts: List<SavedHost>,
    onSave: (SavedSshKey) -> Unit,
    onDelete: (String) -> Unit,
    onForgetHostKey: (SavedHost) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultName = stringResource(R.string.ssh_key_name_placeholder)
    var generating by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<SavedSshKey?>(null) }
    var confirmForgetHost by remember { mutableStateOf<SavedHost?>(null) }

    AnimatedContent(
        targetState = route,
        transitionSpec = { sheetPageTransition(forward = targetState != SshKeysRoute.List) },
        label = "sshKeysRoute",
    ) { currentRoute ->
        Column(Modifier.fillMaxWidth()) {
            when (currentRoute) {
                SshKeysRoute.List -> SshKeyOverviewContent(
                    primaryKey = keys.firstOrNull(),
                    hosts = hosts,
                    generating = generating,
                    onGenerate = {
                        if (generating) return@SshKeyOverviewContent
                        generating = true
                        scope.launch {
                            val generated = generateEd25519OrToast(context, defaultName, "")
                            generating = false
                            if (generated == null) return@launch
                            onSave(SavedSshKey(HostStore.newId(), defaultName, generated.privateKey, ""))
                            toast(context, R.string.ssh_key_generated)
                        }
                    },
                    onImport = { onRouteChange(SshKeysRoute.Import) },
                    onRequestDelete = { confirmDelete = it },
                    onRequestForgetHost = { confirmForgetHost = it },
                )

                SshKeysRoute.Import -> SshKeyImportContent(
                    onImported = { saved ->
                        onSave(saved)
                        onRouteChange(SshKeysRoute.List)
                    },
                )
            }
        }
    }

    val deleting = confirmDelete
    if (deleting != null) {
        val isPrimary = keys.firstOrNull()?.id == deleting.id
        val affectedHosts = hosts.filter { it.sshKeyId == deleting.id || (isPrimary && it.usesDefaultSshKey()) }
        ConfirmDialog(
            title = stringResource(R.string.ssh_key_delete_title, deleting.label),
            confirmLabel = stringResource(R.string.ssh_key_remove),
            destructive = true,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                confirmDelete = null
                onDelete(deleting.id)
            },
        ) {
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
        }
    }

    val forgetting = confirmForgetHost
    if (forgetting != null) {
        ConfirmDialog(
            title = stringResource(R.string.ssh_trusted_host_forget_title, forgetting.label),
            body = stringResource(R.string.ssh_trusted_host_forget_body),
            confirmLabel = stringResource(R.string.ssh_trusted_host_forget_action),
            destructive = true,
            onDismiss = { confirmForgetHost = null },
            onConfirm = {
                confirmForgetHost = null
                onForgetHostKey(forgetting)
                toast(context, R.string.ssh_trusted_host_forgotten)
            },
        )
    }
}

@Composable
private fun SheetScope.SshKeyOverviewContent(
    primaryKey: SavedSshKey?,
    hosts: List<SavedHost>,
    generating: Boolean,
    onGenerate: () -> Unit,
    onImport: () -> Unit,
    onRequestDelete: (SavedSshKey) -> Unit,
    onRequestForgetHost: (SavedHost) -> Unit,
) {
    val context = LocalContext.current
    if (primaryKey != null) {
        val summary = rememberSshKeySummary(primaryKey.privateKey, primaryKey.passphrase, comment = primaryKey.label)
        val publicKey = summary?.publicKey
        val storedInLabel = buildString {
            append(stringResource(R.string.ssh_key_storage_keystore))
            if (primaryKey.passphrase.isNotEmpty()) {
                append(" · ")
                append(stringResource(R.string.ssh_key_protected))
            }
        }
        Group(icons = false) {
            if (!publicKey.isNullOrBlank()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(stringResource(R.string.ssh_key_public), color = Colors.ink, fontSize = TextStyles.body)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        publicKey,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = labelLeading,
                    )
                }
            }
            val algorithm = summary?.algorithm
            if (!algorithm.isNullOrBlank()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.ssh_key_type),
                        color = Colors.ink,
                        fontSize = TextStyles.body,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(algorithm, color = Colors.muted, fontSize = TextStyles.body, maxLines = 1)
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.ssh_key_stored_in),
                    color = Colors.ink,
                    fontSize = TextStyles.body,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    storedInLabel,
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val fingerprint = summary?.fingerprint
            if (!fingerprint.isNullOrBlank()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(stringResource(R.string.ssh_key_fingerprint), color = Colors.ink, fontSize = TextStyles.body)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        fingerprint,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!publicKey.isNullOrBlank()) {
                SheetItem(
                    label = stringResource(R.string.ssh_key_copy_public),
                    icon = R.drawable.ic_copy,
                    keepOpen = true,
                    onClick = {
                        clipboardSet(context, publicKey)
                        toast(context, R.string.ssh_key_public_copied)
                    },
                )
                SheetItem(
                    label = stringResource(R.string.ssh_key_share_public),
                    icon = R.drawable.ic_share,
                    keepOpen = true,
                    onClick = { shareText(context, publicKey) },
                )
            }
            SheetItem(
                label = stringResource(R.string.ssh_key_remove),
                icon = R.drawable.ic_delete,
                keepOpen = true,
                onClick = { onRequestDelete(primaryKey) },
            )
        }
        Text(
            stringResource(R.string.ssh_key_detail_footer),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
        )
    } else {
        Group {
            SheetItem(
                label = stringResource(if (generating) R.string.ssh_key_generating else R.string.ssh_key_generate),
                color = Colors.accent,
                icon = R.drawable.ic_add,
                keepOpen = true,
                onClick = onGenerate,
            )
            SheetItem(
                label = stringResource(R.string.ssh_key_import),
                icon = R.drawable.ic_attach_file,
                keepOpen = true,
                onClick = onImport,
            )
        }
        Text(
            stringResource(R.string.ssh_keys_empty),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
        )
    }

    val trustedHosts = hosts.filter { it.viaSsh && it.sshHostKey.isNotBlank() }
    if (trustedHosts.isNotEmpty()) {
        Group(label = stringResource(R.string.ssh_trusted_hosts_title), icons = false) {
            for (host in trustedHosts) {
                key(host.id) {
                    val hostTitle = if (host.label.equals(host.host, ignoreCase = true)) {
                        host.host
                    } else {
                        "${host.label} · ${host.host}"
                    }
                    TrustedHostSwipeRow(
                        hostTitle = hostTitle,
                        fingerprint = host.sshHostKey,
                        onForget = { onRequestForgetHost(host) },
                    )
                }
            }
        }
        Text(
            stringResource(R.string.ssh_trusted_hosts_footer),
            color = Colors.muted,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
        )
    }
    Spacer(Modifier.height(Space.m))
}

@Composable
private fun TrustedHostSwipeRow(
    hostTitle: String,
    fingerprint: String,
    onForget: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dir = if (isRtl) 1f else -1f
    val actionWidth = 88.dp
    val actionWidthPx = with(density) { actionWidth.toPx() }
    val fullSwipePx = with(density) { 148.dp.toPx() }
    val maxSwipePx = with(density) { 176.dp.toPx() }
    val offsetX = remember { Animatable(0f) }
    var revealed by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val currentOnForget by rememberUpdatedState(onForget)
    val dangerFill = Colors.dangerFill
    val forgetLabel = stringResource(R.string.ssh_trusted_host_forget_action)

    fun settle(open: Boolean) {
        revealed = open
        settleJob?.cancel()
        settleJob = scope.launch {
            offsetX.animateTo(
                targetValue = if (open) dir * actionWidthPx else 0f,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
            )
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .clipToBounds()
            .drawBehind {
                val exposed = (offsetX.value * dir).coerceAtLeast(0f)
                if (exposed > 0.5f) {
                    drawRect(
                        color = dangerFill,
                        topLeft = if (isRtl) Offset.Zero else Offset(size.width - exposed, 0f),
                        size = Size(exposed, size.height),
                    )
                }
            }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(forgetLabel) {
                        currentOnForget()
                        true
                    },
                )
            },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .graphicsLayer { translationX = offsetX.value }
                .pointerInput(isRtl, actionWidthPx, fullSwipePx, maxSwipePx) {
                    var dragX = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            settleJob?.cancel()
                            dragX = offsetX.value
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            val next = if (isRtl) {
                                (dragX + dragAmount).coerceIn(0f, maxSwipePx)
                            } else {
                                (dragX + dragAmount).coerceIn(-maxSwipePx, 0f)
                            }
                            if (next != dragX) {
                                dragX = next
                                change.consume()
                                scope.launch(start = CoroutineStart.UNDISPATCHED) { offsetX.snapTo(next) }
                            }
                        },
                        onDragCancel = { settle(open = false) },
                        onDragEnd = {
                            val exposed = dragX * dir
                            when {
                                exposed >= fullSwipePx -> {
                                    settle(open = false)
                                    currentOnForget()
                                }
                                exposed >= actionWidthPx * 0.45f -> settle(open = true)
                                else -> settle(open = false)
                            }
                        },
                    )
                }
                .then(
                    if (revealed) {
                        Modifier.clickable { settle(open = false) }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = Space.l, vertical = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                hostTitle,
                color = Colors.ink,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                fingerprint,
                color = Colors.muted,
                fontSize = TextStyles.label,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .matchParentSize(),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier
                    .width(actionWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        val exposed = (offsetX.value * dir).coerceAtLeast(0f)
                        val shift = (actionWidthPx - exposed).coerceAtLeast(0f)
                        translationX = if (isRtl) -shift else shift
                    }
                    .then(
                        if (revealed) {
                            Modifier.clickable(role = Role.Button) {
                                settle(open = false)
                                currentOnForget()
                            }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    forgetLabel,
                    color = Colors.onAccent,
                    fontSize = TextStyles.subhead,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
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
                toast(context, R.string.ssh_key_unreadable)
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
        GlassTextButton(onClick = { pickKey.launch(arrayOf("*/*")) }) {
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

private suspend fun generateEd25519OrToast(context: Context, comment: String, passphrase: String): GeneratedSshKey? {
    val generated = withContext(Dispatchers.Default) {
        runCatching { SshKeyPair.generateEd25519(comment = comment, passphrase = passphrase) }.getOrNull()
    }
    if (generated == null) toast(context, R.string.ssh_key_generate_failed)
    return generated
}

internal const val MAX_SSH_KEY_FILE_BYTES = 64 * 1024
private const val SSH_KEY_INSPECT_DEBOUNCE_MS = 250L

@Composable
internal fun rememberSshKeySummary(
    privateKey: String,
    passphrase: String = "",
    comment: String = "",
): SshKeySummary? {
    val summary by produceState<SshKeySummary?>(
        initialValue = null,
        privateKey,
        passphrase,
        comment,
    ) {
        if (privateKey.isBlank()) {
            value = null
            return@produceState
        }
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
