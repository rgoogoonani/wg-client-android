package io.github.rgoogoonani.wgclient

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import io.github.rgoogoonani.wgclient.ui.qr.Qr
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Whether a dense code can be read depends on the keys in it, so these try many. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QrTest {
    private val random = Random(11)
    private fun key() = Base64.getEncoder().encodeToString(random.nextBytes(32))
    private val configs = List(150) {
        """
        [Interface]
        PrivateKey = ${key()}
        Address = 10.9.1.2/32
        DNS = 1.1.1.1

        [Peer]
        PublicKey = ${key()}
        PresharedKey = ${key()}
        Endpoint = 10.0.2.2:51824
        AllowedIPs = 0.0.0.0/0
        """.trimIndent()
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    @Test
    fun otherAppsCanReadOurCodes() {
        val unreadable = configs.filter { text ->
            val b = Qr.encode(text)!!.asAndroidBitmap()
            // What most scanners use, without any help.
            runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, b.pixels())))).text }.getOrNull() != text
        }
        assertEquals(0, unreadable.size)
    }

    @Test
    fun picturesOfCodesFromElsewhereAreRead() {
        val f = File.createTempFile("code", ".png")
        val unreadable = configs.filter { text ->
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600, mapOf(EncodeHintType.MARGIN to 4))
            val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xFF000000.toInt() else -1 }
            val b = Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Qr.decodeImage(ApplicationProvider.getApplicationContext(), Uri.fromFile(f)) != text
        }
        assertEquals(0, unreadable.size)
    }

    @Test
    fun aConfigThatDoesNotFit() = assertNull(Qr.encode("x".repeat(3000)))
}
