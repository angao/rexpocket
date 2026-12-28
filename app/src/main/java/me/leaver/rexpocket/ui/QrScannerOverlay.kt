package me.leaver.rexpocket.ui

import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PairingLink
import me.leaver.rexpocket.core.PairingLinkParser
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

private const val QR_LOG_TAG = "RexPocketQR"
private val ScannerPreviewShape = RoundedCornerShape(24.dp)

internal enum class CameraPermission { Granted, Denied, PermanentlyDenied }

/**
 * Embedded Liquid Glass QR scanner page shown inside the "Connect to Remote Host" bottom sheet:
 * back chevron + "Pair via QR Code" header, a 1:1 square rounded camera preview, and a quiet
 * footer pill for pasting a `rex://pair` link directly from the clipboard.
 */
@Composable
internal fun QrScannerSheetContent(
    cameraPermission: CameraPermission,
    onRequestCameraPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onBack: () -> Unit,
    onScanned: (PairingLink) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnScanned by rememberUpdatedState(onScanned)
    var cameraError by remember(cameraPermission) { mutableStateOf(false) }
    var invalidNotice by remember { mutableStateOf(false) }
    val delivered = remember { AtomicBoolean(false) }

    LaunchedEffect(invalidNotice) {
        if (invalidNotice) {
            delay(2_200.milliseconds)
            invalidNotice = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SheetTopBar(
            title = stringResource(R.string.connect_host_pair_qr),
            titleHorizontalPadding = 56.dp,
            leading = {
                SheetGlassCircleButton(
                    icon = R.drawable.ic_back,
                    spoken = stringResource(R.string.action_back),
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            },
        )

        Spacer(Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(ScannerPreviewShape)
                .background(Colors.dialogWell)
                .border(0.5.dp, Colors.edge, ScannerPreviewShape),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraPermission == CameraPermission.Granted && !cameraError) {
                val previewView = remember(context) {
                    PreviewView(context).apply {
                        // COMPATIBLE (TextureView) clips cleanly inside rounded Compose sheets.
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                }
                DisposableEffect(lifecycleOwner, previewView) {
                    val analysisExecutor = Executors.newSingleThreadExecutor()
                    val future = ProcessCameraProvider.getInstance(context)
                    val mainExecutor = ContextCompat.getMainExecutor(context)
                    var boundProvider: ProcessCameraProvider? = null
                    var boundAnalysis: ImageAnalysis? = null
                    val disposed = AtomicBoolean(false)
                    val decoder = QrFrameDecoder()
                    var lastAnalyzeMs = 0L
                    val listener = Runnable {
                        if (disposed.get()) return@Runnable
                        try {
                            val provider = future.get()
                            if (disposed.get()) return@Runnable
                            boundProvider = provider
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            boundAnalysis = analysis
                            analysis.setAnalyzer(analysisExecutor) { image ->
                                try {
                                    if (disposed.get() || delivered.get()) return@setAnalyzer
                                    val nowMs = SystemClock.uptimeMillis()
                                    if (lastAnalyzeMs != 0L && nowMs - lastAnalyzeMs < QR_ANALYZE_INTERVAL_MS) {
                                        return@setAnalyzer
                                    }
                                    lastAnalyzeMs = nowMs
                                    val raw = decoder.decode(image) ?: return@setAnalyzer
                                    if (disposed.get()) return@setAnalyzer
                                    val parsed = PairingLinkParser.parse(raw)
                                    if (parsed != null) {
                                        if (!disposed.get() && delivered.compareAndSet(false, true)) {
                                            mainExecutor.execute {
                                                if (!disposed.get()) currentOnScanned(parsed)
                                            }
                                        }
                                    } else {
                                        mainExecutor.execute {
                                            if (!disposed.get()) invalidNotice = true
                                        }
                                    }
                                } catch (e: Exception) {
                                    Log.w(QR_LOG_TAG, "Skipping malformed camera frame", e)
                                } finally {
                                    image.close()
                                }
                            }
                            provider.unbindAll()
                            provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis,
                            )
                        } catch (e: Exception) {
                            Log.e(QR_LOG_TAG, "Could not bind camera preview", e)
                            if (!disposed.get()) cameraError = true
                        }
                    }
                    future.addListener(listener, mainExecutor)
                    onDispose {
                        disposed.set(true)
                        runCatching { boundAnalysis?.clearAnalyzer() }
                        runCatching { boundProvider?.unbindAll() }
                        analysisExecutor.shutdown()
                    }
                }
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Glyph(R.drawable.ic_qr_scan, Colors.muted, size = 36.dp)
                    Text(
                        text = stringResource(
                            if (cameraPermission != CameraPermission.Granted) {
                                R.string.qr_scanner_camera_denied
                            } else {
                                R.string.qr_scanner_camera_unavailable
                            },
                        ),
                        color = Colors.muted,
                        fontSize = TextStyles.body,
                        textAlign = TextAlign.Center,
                    )
                    when (cameraPermission) {
                        CameraPermission.Granted -> Unit

                        CameraPermission.PermanentlyDenied -> FooterPillButton(
                            label = stringResource(R.string.qr_scanner_open_settings),
                            icon = R.drawable.ic_settings,
                            onClick = onOpenAppSettings,
                        )

                        CameraPermission.Denied -> FooterPillButton(
                            label = stringResource(R.string.action_retry),
                            icon = R.drawable.ic_qr_scan,
                            onClick = onRequestCameraPermission,
                        )
                    }
                }
            }

            if (invalidNotice) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(14.dp)
                        .clip(CapsuleShape)
                        .background(Colors.dangerFill)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = stringResource(R.string.qr_scanner_not_pair),
                        color = Colors.onDangerFill,
                        fontSize = TextStyles.label,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        FooterPillButton(
            label = stringResource(R.string.qr_scanner_paste),
            icon = R.drawable.ic_paste,
            onClick = {
                val clip = clipboard(context)?.trim().orEmpty()
                if (clip.isEmpty()) {
                    toast(context, R.string.toast_clipboard_empty)
                    return@FooterPillButton
                }
                val parsed = PairingLinkParser.parse(clip)
                if (parsed != null) {
                    if (delivered.compareAndSet(false, true)) {
                        currentOnScanned(parsed)
                    }
                } else {
                    toast(context, R.string.pairing_link_invalid)
                }
            },
        )
    }
}

@Composable
private fun FooterPillButton(label: String, icon: Int, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .glassPressScale(interaction, pressedScale = 0.96f)
            .heightIn(min = 40.dp)
            .clip(CapsuleShape)
            .background(Colors.sheetCard)
            .border(0.5.dp, Colors.edge, CapsuleShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, Colors.ink, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = Colors.ink,
            fontSize = TextStyles.label,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** Pure-JVM ZXing QR decoder over CameraX YUV_420_888 luminance plane. */
private class QrFrameDecoder {
    private val reader = QRCodeReader()
    private val fastHints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
        put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
    }
    private val thoroughHints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
        put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
        put(DecodeHintType.TRY_HARDER, true)
    }
    private var frameCount = 0
    private var yBuffer = ByteArray(0)
    private var rowBuffer = ByteArray(0)

    fun decode(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val needed = width * height
        if (yBuffer.size < needed) yBuffer = ByteArray(needed)

        val buf = plane.buffer
        buf.rewind()
        if (rowStride == width) {
            if (buf.remaining() < needed) return null
            buf.get(yBuffer, 0, needed)
        } else {
            if (rowBuffer.size < rowStride) rowBuffer = ByteArray(rowStride)
            var dst = 0
            for (y in 0 until height) {
                val remaining = buf.remaining()
                val toRead = minOf(rowStride, remaining)
                if (toRead < width) return null
                buf.get(rowBuffer, 0, toRead)
                System.arraycopy(rowBuffer, 0, yBuffer, dst, width)
                dst += width
            }
        }

        val source = PlanarYUVLuminanceSource(yBuffer, width, height, 0, 0, width, height, false)
        // Always try fast normal + inverted passes first so both light and dark-theme terminal QR
        // codes lock on the first frame; reuse the binarized bitmaps for staggered TRY_HARDER passes.
        val normalBitmap = BinaryBitmap(HybridBinarizer(source))
        tryDecode(normalBitmap, fastHints)?.let { return it }
        val invertedBitmap = BinaryBitmap(HybridBinarizer(source.invert()))
        tryDecode(invertedBitmap, fastHints)?.let { return it }
        return when (frameCount++ % 3) {
            0 -> tryDecode(normalBitmap, thoroughHints)
            1 -> tryDecode(invertedBitmap, thoroughHints)
            else -> tryDecode(BinaryBitmap(GlobalHistogramBinarizer(source)), thoroughHints)
        }
    }

    private fun tryDecode(bitmap: BinaryBitmap, hints: Map<DecodeHintType, Any>): String? = try {
        reader.decode(bitmap, hints).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}

private const val QR_ANALYZE_INTERVAL_MS = 150L
