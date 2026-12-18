package com.flix.sender

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.nio.ByteBuffer

/** One worker, one reusable luma buffer. Never queues frames or creates preview bitmaps. */
internal class PairingFrameDecoder {
    private var luma = ByteArray(0)
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.CHARACTER_SET to "UTF-8"))
    }

    fun decode(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): String? {
        if (luma.size != width * height) luma = ByteArray(width * height)
        val bytes = buffer.duplicate()
        val start = bytes.position()
        for (row in 0 until height) {
            val offset = start + row * rowStride
            if (pixelStride == 1) {
                bytes.position(offset)
                bytes.get(luma, row * width, width)
            } else {
                for (column in 0 until width) luma[row * width + column] = bytes.get(offset + column * pixelStride)
            }
        }
        // QR detection handles rotation; analyze the full sensor frame without a narrow crop.
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        for (image in listOf(source, source.invert())) {
            try {
                return reader.decodeWithState(BinaryBitmap(HybridBinarizer(image))).text
            } catch (_: com.google.zxing.ReaderException) {
                // No QR in this frame. CameraX supplies the latest frame next.
            } finally {
                reader.reset()
            }
        }
        return null
    }
}
