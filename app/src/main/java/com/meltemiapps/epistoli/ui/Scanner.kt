package com.meltemiapps.epistoli.ui

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/** Reads a QR code out of a picture's brightness values. Everything happens on the phone. */
fun decodeQr(source: LuminanceSource): String? = try {
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
} catch (_: ReaderException) { null }

/** Camera QR scanner. Calls [onCode] once with the first code's text. */
@Composable
fun Scanner(modifier: Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(onCode)
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    LaunchedEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        var delivered = false
        val provider = ProcessCameraProvider.awaitInstance(context)
        val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
        // The codes are dense (a whole public key): the default 640 x 480 leaves too few pixels per square.
        val sharp = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(sharp).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val reader = CodeReader { text -> scope.launch { if (!delivered) { delivered = true; haptics.performHapticFeedback(HapticFeedbackType.Confirm); latest(text) } } }
        analysis.setAnalyzer(executor, reader)
        try {
            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            provider.bindToLifecycle(owner, selector, preview, analysis)
            awaitCancellation()
        } finally {
            provider.unbind(preview, analysis); analysis.clearAnalyzer(); executor.shutdown()
            // The camera library remembers the last preview and reader until the camera is used again. Neither may hold on to our closed screen.
            preview.surfaceProvider = null; reader.found = null
        }
    }
    AndroidView({ view }, modifier)
}

private class CodeReader(@Volatile var found: ((String) -> Unit)?) : ImageAnalysis.Analyzer {
    override fun analyze(image: ImageProxy) { image.use(::read)?.let { found?.invoke(it) } }
}

private fun read(image: ImageProxy): String? {
    val plane = image.planes[0]
    val row = plane.rowStride
    val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
    if (bytes.size < row * (image.height - 1) + image.width) return null
    val full = if (bytes.size < row * image.height) bytes.copyOf(row * image.height) else bytes
    return decodeQr(PlanarYUVLuminanceSource(full, row, image.height, 0, 0, image.width, image.height, false))
}
