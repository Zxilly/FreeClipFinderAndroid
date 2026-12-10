package dev.zxilly.freeclipfinder.ui.settings

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.Size
import android.view.WindowManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.data.PairingKeyExport
import dev.zxilly.freeclipfinder.protocol.PairingKeyTransfer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun PairingKeyExportDialog(export: PairingKeyExport, onDismiss: () -> Unit) {
    val qrBitmap = remember(export.payload) { renderQrBitmap(export.payload) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.key_export_title)) },
        text = {
            SecureDialogWindow()
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.key_export_summary, export.deviceCount, export.keyCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Surface(
                    color = Color.White,
                    shape = RoundedCornerShape(16.dp),
                    tonalElevation = 0.dp
                ) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = stringResource(R.string.key_export_title),
                        modifier = Modifier
                            .padding(14.dp)
                            .fillMaxWidth()
                            .sizeIn(maxWidth = 260.dp, maxHeight = 260.dp)
                            .aspectRatio(1f),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None
                    )
                }
                Text(
                    stringResource(R.string.key_export_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.key_export_close))
            }
        }
    )
}

@Composable
fun PairingKeyScannerDialog(onScanned: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var cameraError by remember { mutableStateOf<String?>(null) }
    var invalidHint by remember { mutableStateOf(false) }
    val delivered = remember { AtomicBoolean(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null
        providerFuture.addListener(
            {
                try {
                    val provider = providerFuture.get()
                    boundProvider = provider
                    val preview = Preview.Builder().build().apply {
                        surfaceProvider = previewView.surfaceProvider
                    }
                    val resolution = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()
                    val analyzer = QrFrameAnalyzer { raw ->
                        if (raw.trimStart('\r', '\n', '\t').startsWith(PairingKeyTransfer.PREFIX)) {
                            if (delivered.compareAndSet(false, true)) {
                                mainExecutor.execute { onScanned(raw) }
                            }
                        } else {
                            mainExecutor.execute { invalidHint = true }
                        }
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolution)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .apply { setAnalyzer(executor, analyzer) }
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                } catch (error: Exception) {
                    cameraError = error.localizedMessage ?: error.javaClass.simpleName
                }
            },
            mainExecutor
        )
        onDispose {
            boundProvider?.unbindAll()
            executor.shutdown()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black
        ) {
            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize()
                )
                ScannerReticle(Modifier.fillMaxSize())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .align(Alignment.TopCenter),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        stringResource(R.string.key_scan_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.cancel), color = Color.White)
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                        .align(Alignment.BottomCenter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val status = when {
                        cameraError != null -> stringResource(R.string.key_scan_camera_error, cameraError!!)
                        invalidHint -> stringResource(R.string.key_scan_invalid_qr)
                        else -> stringResource(R.string.key_scan_hint)
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (cameraError != null || invalidHint) MaterialTheme.colorScheme.errorContainer else Color.White,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun SecureDialogWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

@Composable
private fun ScannerReticle(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val frameSize = minOf(size.width, size.height) * 0.72f
        val left = (size.width - frameSize) / 2f
        val top = (size.height - frameSize) / 2f
        drawRoundRect(
            color = Color.White.copy(alpha = 0.9f),
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(frameSize, frameSize),
            cornerRadius = CornerRadius(24f, 24f),
            style = Stroke(width = 6f)
        )
    }
}

private fun renderQrBitmap(payload: String): ImageBitmap {
    val matrix = encodePairingKeyQrMatrix(payload)
    val width = matrix.width
    val height = matrix.height
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        val rowOffset = y * width
        for (x in 0 until width) {
            pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
        }
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    return bitmap.asImageBitmap()
}

internal fun encodePairingKeyQrMatrix(payload: String): com.google.zxing.common.BitMatrix {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
        EncodeHintType.MARGIN to 2
    )
    return QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
}

internal fun decodePairingKeyQrLuma(
    reader: QRCodeReader,
    yBytes: ByteArray,
    dataWidth: Int,
    width: Int,
    height: Int,
    hints: Map<DecodeHintType, Any>
): String? {
    val source = PlanarYUVLuminanceSource(
        yBytes,
        dataWidth,
        height,
        0,
        0,
        width,
        height,
        false
    )
    val global = BinaryBitmap(GlobalHistogramBinarizer(source))
    return decodeBitmap(reader, BinaryBitmap(HybridBinarizer(source)), hints)
        ?: decodeBitmap(reader, global, hints)
        // For a square-on QR, a false finder/alignment candidate can fail even
        // with a clean frame. Pure decoding can sample the axis-aligned image.
        ?: decodeBitmap(reader, global, hints + (DecodeHintType.PURE_BARCODE to true))
}

private fun decodeBitmap(reader: QRCodeReader, bitmap: BinaryBitmap, hints: Map<DecodeHintType, Any>): String? = try {
    reader.decode(bitmap, hints).text
} catch (_: ReaderException) {
    null
} finally {
    reader.reset()
}

private class QrFrameAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.ALSO_INVERTED to true
    )
    private var yBuffer = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val length = buffer.remaining()
            val width = image.width
            val height = image.height
            val dataWidth = maxOf(width, plane.rowStride)
            val required = maxOf(length, dataWidth * height)
            if (yBuffer.size < required) yBuffer = ByteArray(required)
            buffer.get(yBuffer, 0, length)
            val text = decodePairingKeyQrLuma(reader, yBuffer, dataWidth, width, height, hints)
            if (!text.isNullOrBlank()) onResult(text)
        } finally {
            image.close()
        }
    }
}
