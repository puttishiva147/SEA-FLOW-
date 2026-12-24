package com.seaflow.shared.protocol

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Offline QR code encoding & multi-pass decoding backed by ZXing core.
 * Engineered specifically for scanning backlit TV displays from portrait Android phones:
 * - ISO standard 4-module quiet zone on encode
 * - Multi-pass decode: Hybrid -> GlobalHistogram -> 90deg rotated -> Inverted luminance
 */
object QrCodeGenerator {
    fun encodeToBitmap(
        content: String,
        sizePx: Int = 560,
        foregroundColor: Int = Color.rgb(17, 24, 39),
        backgroundColor: Int = Color.WHITE
    ): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 4,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            val offset = y * matrix.width
            for (x in 0 until matrix.width) {
                pixels[offset + x] = if (matrix.get(x, y)) foregroundColor else backgroundColor
            }
        }
        return Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
        }
    }

    /** Multi-pass decode from a Camera2 YUV_420_888 luminance (Y) plane buffer. */
    fun decodeFromYPlane(
        yData: ByteArray,
        width: Int,
        height: Int
    ): String? {
        if (yData.size < width * height || width <= 0 || height <= 0) return null
        val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.CHARACTER_SET to "UTF-8"
                )
            )
        }

        fun tryDecode(source: LuminanceSource): String? {
            return try {
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: Exception) {
                try {
                    reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
                } catch (_: Exception) {
                    null
                }
            } finally {
                reader.reset()
            }
        }

        // Pass 1: original orientation (Hybrid + GlobalHistogram)
        val base = PlanarYUVLuminanceSource(yData, width, height, 0, 0, width, height, false)
        tryDecode(base)?.let { return it }

        // Pass 2: 90-degree rotated (handles portrait UI with landscape camera sensor)
        val rotatedBytes = rotateYPlane90(yData, width, height)
        val rotated = PlanarYUVLuminanceSource(rotatedBytes, height, width, 0, 0, height, width, false)
        tryDecode(rotated)?.let { return it }

        // Pass 3: inverted luminance (handles dark-mode/glare reflections)
        tryDecode(base.invert())?.let { return it }
        tryDecode(rotated.invert())?.let { return it }

        return null
    }

    /** Pure-Kotlin 90-degree clockwise rotation of a single-channel luminance buffer. */
    fun rotateYPlane90(src: ByteArray, width: Int, height: Int): ByteArray {
        val dst = ByteArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            val dstX = height - 1 - y
            for (x in 0 until width) {
                dst[x * height + dstX] = src[rowOffset + x]
            }
        }
        return dst
    }
}
