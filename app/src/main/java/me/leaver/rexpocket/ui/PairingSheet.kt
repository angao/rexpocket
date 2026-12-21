package me.leaver.rexpocket.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PairingLink
import me.leaver.rexpocket.net.PairingProgress

private enum class ConnectChooserStep { Choose, ScanQr }

/**
 * Floating bottom sheet shown when adding a remote host, matching Rex's two-step Liquid Glass
 * sheet: "Connect to Remote Host" chooser -> inline "Pair via QR Code" square camera scanner.
 */
@Composable
internal fun ConnectHostChooserSheet(
    onManual: () -> Unit,
    onScanned: (PairingLink) -> Unit,
    onRequestCameraPermission: ((Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    ActionSheet(onDismiss = onDismiss) {
        ConnectHostFlowContent(
            onManual = onManual,
            onScanned = onScanned,
            onRequestCameraPermission = onRequestCameraPermission,
        )
    }
}

@Composable
private fun ConnectHostFlowContent(
    onManual: () -> Unit,
    onScanned: (PairingLink) -> Unit,
    onRequestCameraPermission: ((Boolean) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    fun hasCameraPermissionNow(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    var step by remember { mutableStateOf(ConnectChooserStep.Choose) }
    var cameraPermission by remember {
        mutableStateOf(if (hasCameraPermissionNow()) CameraPermission.Granted else CameraPermission.Denied)
    }

    fun canShowCameraRationale(): Boolean {
        val activity = context.findActivity() ?: return false
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    }

    fun resolvePermission(granted: Boolean): CameraPermission = when {
        granted -> CameraPermission.Granted
        canShowCameraRationale() -> CameraPermission.Denied
        else -> CameraPermission.PermanentlyDenied
    }

    LifecycleResumeEffect(Unit) {
        if (hasCameraPermissionNow()) {
            cameraPermission = CameraPermission.Granted
        } else if (cameraPermission == CameraPermission.Granted) {
            cameraPermission = CameraPermission.Denied
        }
        onPauseOrDispose {}
    }

    fun requestCameraAndScan() {
        if (hasCameraPermissionNow()) {
            cameraPermission = CameraPermission.Granted
            step = ConnectChooserStep.ScanQr
        } else {
            onRequestCameraPermission { ok ->
                cameraPermission = resolvePermission(ok)
                step = ConnectChooserStep.ScanQr
            }
        }
    }

    BackHandler(enabled = step == ConnectChooserStep.ScanQr) {
        step = ConnectChooserStep.Choose
    }

    AnimatedContent(
        targetState = step,
        transitionSpec = {
            sheetPageTransition(forward = targetState == ConnectChooserStep.ScanQr)
        },
        label = "connectHostStep",
    ) { active ->
        when (active) {
            ConnectChooserStep.Choose -> ConnectHostChooserContent(
                onManual = onManual,
                onPairQr = ::requestCameraAndScan,
            )

            ConnectChooserStep.ScanQr -> QrScannerSheetContent(
                cameraPermission = cameraPermission,
                onRequestCameraPermission = {
                    onRequestCameraPermission { ok -> cameraPermission = resolvePermission(ok) }
                },
                onOpenAppSettings = { openAppSettings(context) },
                onBack = { step = ConnectChooserStep.Choose },
                onScanned = { link ->
                    if (step == ConnectChooserStep.ScanQr) onScanned(link)
                },
            )
        }
    }
}

@Composable
private fun ConnectHostChooserContent(
    onManual: () -> Unit,
    onPairQr: () -> Unit,
) {
    val manualInteraction = remember { MutableInteractionSource() }
    val qrInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.connect_host_title),
            color = Colors.ink,
            fontSize = TextStyles.title,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.connect_host_subtitle),
            color = Colors.muted,
            fontSize = TextStyles.body,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(22.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .glassPressScale(manualInteraction, pressedScale = 0.98f)
                .heightIn(min = 54.dp)
                .clip(CapsuleShape)
                .background(Colors.sheetCard)
                .border(0.5.dp, Colors.edge, CapsuleShape)
                .clickable(
                    interactionSource = manualInteraction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onManual,
                )
                .padding(horizontal = 20.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.connect_host_manual),
                color = Colors.ink,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .glassPressScale(qrInteraction, pressedScale = 0.98f)
                .heightIn(min = 54.dp)
                .clip(CapsuleShape)
                .background(Colors.accentFill)
                .clickable(
                    interactionSource = qrInteraction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onPairQr,
                )
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_qr_scan, Colors.onAccent, size = 20.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.connect_host_pair_qr),
                color = Colors.onAccent,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun ExternalPairingConfirmHost(model: RexViewModel) {
    val pending by model.pendingExternalPairing.collectAsStateWithLifecycle()
    val link = pending ?: return
    val name = link.name.ifBlank { "Rex" }
    ConfirmDialog(
        title = stringResource(R.string.pairing_external_confirm_title, name),
        body = stringResource(R.string.pairing_external_confirm_body, name),
        confirmLabel = stringResource(R.string.pairing_action_pair),
        onDismiss = model::dismissExternalPairing,
        onConfirm = model::confirmExternalPairing,
    )
}

@Composable
internal fun PairingSheetHost(model: RexViewModel) {
    val state by model.pairingUi.collectAsStateWithLifecycle()
    val active = state ?: return

    ActionSheet(onDismiss = model::dismissPairing) {
        val dismissSheet = LocalSheetDismiss.current ?: model::dismissPairing
        LaunchedEffect(active.progress) {
            if (active.progress is PairingProgress.Allowed) {
                delay(1_200)
                dismissSheet()
            }
        }
        PairingSheetContent(
            state = active,
            onDismiss = dismissSheet,
            onRetry = { model.startPairing(active.link, label = active.label, icon = active.icon) },
        )
    }
}

@Composable
private fun PairingSheetContent(
    state: PairingUiState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val label = state.label
    val progress = state.progress

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SheetTopBar(
            title = stringResource(R.string.pairing_title, label),
            titleHorizontalPadding = 56.dp,
            leading = {
                SheetGlassCircleButton(
                    icon = R.drawable.ic_close,
                    spoken = stringResource(R.string.action_close),
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            },
        )

        Spacer(Modifier.height(16.dp))

        when (progress) {
            PairingProgress.Connecting -> {
                PairingSpinner(modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.pairing_connecting),
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(24.dp))
                PairingDismissButton(R.string.action_cancel, onDismiss)
            }

            is PairingProgress.Waiting -> {
                val formattedCode = formatPairingCode(progress.code)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.groupCard))
                        .background(Colors.sheetCard)
                        .padding(vertical = 24.dp, horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = formattedCode,
                        color = Colors.ink,
                        fontSize = 36.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(letterSpacing = 4.sp),
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.pairing_waiting_hint, label),
                    color = Colors.muted,
                    fontSize = TextStyles.body,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(20.dp))
                PairingDismissButton(R.string.action_cancel, onDismiss)
            }

            is PairingProgress.Allowed -> {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Colors.ok.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(R.drawable.ic_check, Colors.ok, size = 28.dp)
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.pairing_allowed, label),
                    color = Colors.ink,
                    fontSize = TextStyles.body,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                SheetCapsuleButton(
                    label = stringResource(R.string.action_done),
                    icon = R.drawable.ic_check,
                    color = Colors.ok,
                    onClick = onDismiss,
                )
            }

            PairingProgress.Refused, PairingProgress.Closed -> {
                val isRefused = progress == PairingProgress.Refused
                PairingStatusText(
                    text = stringResource(if (isRefused) R.string.pairing_refused else R.string.pairing_closed, label),
                    color = if (isRefused) Colors.danger else Colors.amber,
                )
                Spacer(Modifier.height(16.dp))
                PairingDismissButton(R.string.action_close, onDismiss)
            }

            is PairingProgress.Failed -> {
                val message = when (progress.reason) {
                    "not_pairing" -> stringResource(R.string.pairing_failed_not_pairing)
                    "busy" -> stringResource(R.string.pairing_failed_busy, label)
                    else -> stringResource(
                        R.string.pairing_failed_generic,
                        progress.detail.ifBlank {
                            progress.reason.ifBlank { stringResource(R.string.error_operation_failed) }
                        },
                    )
                }
                PairingStatusText(text = message, color = Colors.danger)
                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (progress.reason != "not_pairing") {
                        SheetCapsuleButton(
                            label = stringResource(R.string.action_retry),
                            icon = R.drawable.ic_bolt,
                            color = Colors.accent,
                            onClick = onRetry,
                        )
                    }
                    PairingDismissButton(R.string.action_close, onDismiss)
                }
            }
        }
    }
}

@Composable
private fun PairingStatusText(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = TextStyles.body,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
    )
}

@Composable
private fun PairingDismissButton(@StringRes labelRes: Int, onDismiss: () -> Unit) {
    SheetCapsuleButton(
        label = stringResource(labelRes),
        icon = R.drawable.ic_close,
        color = Colors.ink,
        onClick = onDismiss,
    )
}

private fun formatPairingCode(code: String): String {
    val clean = code.trim()
    return if (clean.length == 6) "${clean.substring(0, 3)} ${clean.substring(3)}" else clean
}

@Composable
private fun PairingSpinner(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "pairingSpinner")
    val angle = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pairingSpinnerAngle",
    )
    val track = Colors.line
    val arc = Colors.accent
    Canvas(modifier = modifier) {
        val stroke = 3.dp.toPx()
        drawCircle(color = track, style = Stroke(width = stroke))
        drawArc(
            color = arc,
            startAngle = angle.value,
            sweepAngle = 100f,
            useCenter = false,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}
