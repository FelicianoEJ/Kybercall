package net.felicianoej.kybercall.ui.components

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.nio.charset.StandardCharsets

/**
 * ZXing QR code encoder & CameraX YUV scanner supporting:
 * - UTF-8 text URIs (`kybercall://pair?...` and `kybercall-net://profile?...`)
 * - Binary Signal Safety Number QR payloads (`ISO_8859_1` byte mode, matching Signal's spec)
 */
object QrCodeUtils {

    fun encodeTextToBitmap(text: String, sizePx: Int = 720): Bitmap? {
        if (text.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN to 2,
            )
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            bitMatrixToBitmap(matrix)
        }.getOrNull()
    }

    /** Encodes raw binary Safety Number bytes using ISO-8859-1 byte preservation. */
    fun encodeBytesToBitmap(bytes: ByteArray, sizePx: Int = 720): Bitmap? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val rawString = String(bytes, StandardCharsets.ISO_8859_1)
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "ISO-8859-1",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 2,
            )
            val matrix = QRCodeWriter().encode(rawString, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            bitMatrixToBitmap(matrix)
        }.getOrNull()
    }

    /** Attempts to decode a QR code from a CameraX `YUV_420_888` frame (does not close [image]). */
    fun decodeQrFromImageProxy(image: ImageProxy): DecodedQr? {
        val yPlane = image.planes.firstOrNull() ?: return null
        val buffer = yPlane.buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)

        val source = PlanarYUVLuminanceSource(
            data,
            yPlane.rowStride,
            image.height,
            0,
            0,
            image.width,
            image.height,
            false
        )
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.CHARACTER_SET to "ISO-8859-1",
                )
            )
        }
        return runCatching {
            val result = reader.decodeWithState(bitmap)
            DecodedQr(
                text = result.text,
                rawIsoBytes = result.text.toByteArray(StandardCharsets.ISO_8859_1),
            )
        }.getOrNull()
    }

    private fun bitMatrixToBitmap(matrix: com.google.zxing.common.BitMatrix): Bitmap {
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }
}

data class DecodedQr(
    val text: String,
    val rawIsoBytes: ByteArray,
)
