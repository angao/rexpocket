package me.leaver.rexpocket.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.layout.onGloballyPositioned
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.SshKeyPair
import me.leaver.rexpocket.core.SshKeySummary
import me.leaver.rexpocket.data.SavedHost
import me.leaver.rexpocket.data.SavedSshKey
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.time.Duration.Companion.milliseconds

private sealed interface SshKeysConfirm {
    val anchor: AnchorBounds
    data class DeleteKey(val key: SavedSshKey, override val anchor: AnchorBounds) : SshKeysConfirm
    data class ForgetHost(val host: SavedHost, override val anchor: AnchorBounds) : SshKeysConfirm
}

@Composable
internal fun SheetScope.SshKeysBody(
    onImport: () -> Unit,
    sshKey: SavedSshKey?,
    hosts: List<SavedHost>,
    onSave: (SavedSshKey) -> Unit,
    onDelete: () -> Unit,
    onForgetHostKey: (SavedHost) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val defaultName = stringResource(R.string.ssh_key_name_placeholder)
    var generating by remember { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<SshKeysConfirm?>(null) }

    SshKeyOverviewContent(
        primaryKey = sshKey,
        hosts = hosts,
        generating = generating,
        onGenerate = {
            if (generating) return@SshKeyOverviewContent
            generating = true
            scope.launch {
                val generated = generateEd25519OrToast(context)
                generating = false
                if (generated == null) return@launch
                onSave(SavedSshKey(defaultName, generated, ""))
                toast(context, R.string.ssh_key_generated)
            }
        },
        onImport = onImport,
        onRequestDelete = { key, anchor -> pendingConfirm = SshKeysConfirm.DeleteKey(key, anchor) },
        onRequestForgetHost = { host, anchor -> pendingConfirm = SshKeysConfirm.ForgetHost(host, anchor) },
    )

    when (val confirm = pendingConfirm) {
        null -> Unit

        is SshKeysConfirm.DeleteKey -> {
            val affectedHosts = hosts.filter { it.viaSsh }
            ConfirmDialog(
                title = stringResource(R.string.ssh_key_delete_title, confirm.key.label),
                confirmLabel = stringResource(R.string.ssh_key_remove),
                destructive = true,
                anchor = confirm.anchor,
                onDismiss = { pendingConfirm = null },
                onConfirm = {
                    pendingConfirm = null
                    onDelete()
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ssh_key_delete_body), color = Colors.muted)
                    if (affectedHosts.isNotEmpty()) {
                        Text(
                            stringResource(
                                R.string.ssh_key_delete_affected,
                                affectedHosts.joinToString(", ") {
                                    it.label
                                },
                            ),
                            color = Colors.amber,
                            fontSize = TextStyles.label,
                            lineHeight = labelLeading,
                        )
                    }
                }
            }
        }

        is SshKeysConfirm.ForgetHost -> {
            ConfirmDialog(
                title = stringResource(R.string.ssh_trusted_host_forget_title, confirm.host.label),
                body = stringResource(R.string.ssh_trusted_host_forget_body),
                confirmLabel = stringResource(R.string.ssh_trusted_host_forget_action),
                destructive = true,
                anchor = confirm.anchor,
                onDismiss = { pendingConfirm = null },
                onConfirm = {
                    pendingConfirm = null
                    onForgetHostKey(confirm.host)
                    toast(context, R.string.ssh_trusted_host_forgotten)
                },
            )
        }
    }
}

@Composable
private fun SheetScope.SshKeyOverviewContent(
    primaryKey: SavedSshKey?,
    hosts: List<SavedHost>,
    generating: Boolean,
    onGenerate: () -> Unit,
    onImport: () -> Unit,
    onRequestDelete: (SavedSshKey, AnchorBounds) -> Unit,
    onRequestForgetHost: (SavedHost, AnchorBounds) -> Unit,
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
                SshKeyDetailRow(stringResource(R.string.ssh_key_type), algorithm)
            }
            SshKeyDetailRow(stringResource(R.string.ssh_key_stored_in), storedInLabel)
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
                    iconColor = Colors.iconTeal,
                    keepOpen = true,
                    onClick = {
                        clipboardSet(context, publicKey)
                        toast(context, R.string.ssh_key_public_copied)
                    },
                )
                SheetItem(
                    label = stringResource(R.string.ssh_key_share_public),
                    icon = R.drawable.ic_share,
                    iconColor = Colors.iconBlue,
                    keepOpen = true,
                    onClick = { shareText(context, publicKey) },
                )
            }
            val removeKeyAnchor = rememberAnchorBounds()
            SheetItem(
                label = stringResource(R.string.ssh_key_remove),
                color = Colors.danger,
                icon = R.drawable.ic_delete,
                keepOpen = true,
                modifier = Modifier.popoverAnchor(removeKeyAnchor),
                onClick = { onRequestDelete(primaryKey, removeKeyAnchor) },
            )
        }
        SheetFooter(stringResource(R.string.ssh_key_detail_footer))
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
                iconColor = Colors.amber,
                keepOpen = true,
                onClick = onImport,
            )
        }
        SheetFooter(stringResource(R.string.ssh_keys_empty))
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
                        onForget = { anchor -> onRequestForgetHost(host, anchor) },
                    )
                }
            }
        }
        SheetFooter(stringResource(R.string.ssh_trusted_hosts_footer))
    }
    Spacer(Modifier.height(Space.m))
}

@Composable
private fun TrustedHostSwipeRow(hostTitle: String, fingerprint: String, onForget: (anchor: AnchorBounds) -> Unit) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dir = if (isRtl) 1f else -1f
    val actionWidth = 88.dp
    val actionWidthPx = with(density) { actionWidth.toPx() }
    val fullSwipePx = with(density) { 148.dp.toPx() }
    val maxSwipePx = with(density) { 176.dp.toPx() }
    val offsetX = remember { Animatable(0f) }
    LaunchedEffect(dir, actionWidthPx) {
        offsetX.snapTo(0f)
    }
    val currentOnForget by rememberUpdatedState(onForget)
    val dangerFill = Colors.dangerFill
    val forgetLabel = stringResource(R.string.ssh_trusted_host_forget_action)

    fun settle(open: Boolean) {
        scope.launch {
            offsetX.animateTo(
                targetValue = if (open) dir * actionWidthPx else 0f,
                animationSpec = SwipeRevealSpring,
            )
        }
    }

    val swipeHandle = rememberSwipeDismissHandle(offsetX, dir) { settle(open = false) }
    val rowAnchor = swipeHandle.rowAnchor

    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned(swipeHandle::updateRowBounds)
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
                        currentOnForget(rowAnchor)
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
                .horizontalSwipeReveal(
                    enabled = true,
                    dir = dir,
                    maxSwipePx = maxSwipePx,
                    offsetX = offsetX,
                    scope = scope,
                    onDragStart = swipeHandle::closeOthers,
                    onDragCancel = { settle(open = false) },
                    onDragEnd = { exposed ->
                        when {
                            exposed >= fullSwipePx -> {
                                settle(open = false)
                                currentOnForget(rowAnchor)
                            }

                            exposed >= actionWidthPx * 0.45f -> settle(open = true)

                            else -> settle(open = false)
                        }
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

        val showAction by remember(dir) { derivedStateOf { offsetX.value * dir > 0.5f } }
        if (showAction) {
            DisposableEffect(swipeHandle) {
                onDispose(swipeHandle::clearActionsBounds)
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
                        .onGloballyPositioned(swipeHandle::updateActionsBounds)
                        .graphicsLayer {
                            val exposed = (offsetX.value * dir).coerceAtLeast(0f)
                            val shift = (actionWidthPx - exposed).coerceAtLeast(0f)
                            translationX = if (isRtl) -shift else shift
                        }
                        .clickable(
                            enabled = offsetX.targetValue * dir > 2f,
                            role = Role.Button,
                        ) {
                            settle(open = false)
                            currentOnForget(rowAnchor)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        forgetLabel,
                        color = Colors.onDangerFill,
                        fontSize = TextStyles.subhead,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SshKeyImportContent(onCancel: () -> Unit, onImported: (SavedSshKey) -> Unit) {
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
        delay(SSH_KEY_INSPECT_DEBOUNCE_MS.milliseconds)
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
    val isDirty = label.isNotBlank() || privateKey.isNotBlank() || passphrase.isNotBlank()
    val guardedCancel = rememberUnsavedDraftGuard(isDirty = isDirty, onCancel = onCancel)
    Column(Modifier.fillMaxWidth()) {
        SheetActionHeader(
            title = stringResource(R.string.ssh_key_import),
            canConfirm = canSave,
            onCancel = guardedCancel,
            onConfirm = {
                onImported(
                    SavedSshKey(
                        label = label.trim().ifBlank { defaultName },
                        privateKey = privateKey,
                        passphrase = passphrase,
                    ),
                )
            },
        )
        Spacer(Modifier.height(Space.m))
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
    }
}

private suspend fun generateEd25519OrToast(context: Context): String? {
    val generated = withContext(Dispatchers.Default) {
        runCatching { SshKeyPair.generateEd25519() }.getOrNull()
    }
    if (generated == null) toast(context, R.string.ssh_key_generate_failed)
    return generated
}

internal const val MAX_SSH_KEY_FILE_BYTES = 64 * 1024
private const val SSH_KEY_INSPECT_DEBOUNCE_MS = 250L

@Composable
private fun rememberSshKeySummary(privateKey: String, passphrase: String = "", comment: String = ""): SshKeySummary? {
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

private suspend fun readSshKeyFile(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { readBoundedSshKey(it) }
    }.getOrNull()
}

internal fun shortFingerprint(fingerprint: String): String =
    if (fingerprint.length <= 20) fingerprint else fingerprint.take(19) + "…"

@Composable
private fun SshKeyDetailRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Colors.ink, fontSize = TextStyles.body, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(value, color = Colors.muted, fontSize = TextStyles.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
