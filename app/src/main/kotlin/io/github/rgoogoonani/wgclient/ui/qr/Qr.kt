package io.github.rgoogoonani.wgclient.ui.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.QRCode
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Qr {
    /**
     * QR image for [text], or null when it does not fit in a QR code. Takes a moment.
     *
     * In some dense codes scanners built on ZXing (this one, WireGuard's and
     * many more) take a part of the data for one of the three corners and read
     * nothing: 1 to 7 % of configs, depending on their keys. Another mask
     * draws the same data with other dots, so the first readable one is used.
     */
    fun encode(text: String, size: Int = 720): ImageBitmap? = try {
        val codes = (listOf(null) + (0 until QRCode.NUM_MASK_PATTERNS)).asSequence().map { pixels(text, size, it) }
        val px = codes.firstOrNull { scan(RGBLuminanceSource(size, size, it)) == text } ?: codes.first()
        Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
    } catch (_: WriterException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun pixels(text: String, size: Int, mask: Int?): IntArray {
        val options = mutableMapOf<EncodeHintType, Any>(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        if (mask != null) options[EncodeHintType.QR_MASK_PATTERN] = mask
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, options)
        return IntArray(size * size) { i -> if (m.get(i % size, i / size)) BLACK else WHITE }
    }

    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    fun decode(source: LuminanceSource): String? = scan(source) ?: scan(source.invert())

    private fun scan(source: LuminanceSource): String? =
        runCatching { MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)), hints).text }.getOrNull()

    /**
     * Tries every set of three possible corners instead of the best one only.
     * Too slow for the camera, where the next frame is another chance anyway.
     */
    private fun scanThoroughly(source: LuminanceSource): String? =
        runCatching { QRCodeMultiReader().decodeMultiple(BinaryBitmap(HybridBinarizer(source)), hints).first().text }.getOrNull()

    /** Reads a QR code from a picture (e.g. a screenshot someone sent). */
    fun decodeImage(context: Context, uri: Uri): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val source = RGBLuminanceSource(bmp.width, bmp.height, px)
        decode(source) ?: scanThoroughly(source) ?: scanThoroughly(source.invert())
    }.getOrNull()

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}

/** Camera preview that reports the first QR code it reads. */
@Composable
fun QrCamera(onResult: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val callback by rememberUpdatedState(onResult)
    val done = remember { AtomicBoolean(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }

    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            val p = runCatching { future.get() }.getOrNull() ?: return@addListener
            provider = p
            val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
            // AmneziaWG configs make very dense codes; the default 640x480 can't tell their dots apart.
            val sharp = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(sharp)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { image ->
                val text = image.use { decodeFrame(it) }
                if (text != null && done.compareAndSet(false, true)) {
                    ContextCompat.getMainExecutor(context).execute { callback(text) }
                }
            }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            provider?.unbindAll()
            executor.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}

private fun decodeFrame(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buf = plane.buffer
    val data = ByteArray(buf.remaining()).also { buf.get(it) }
    val stride = plane.rowStride
    val source = PlanarYUVLuminanceSource(data, stride, image.height, 0, 0, image.width, image.height, false)
    return Qr.decode(source)
}
