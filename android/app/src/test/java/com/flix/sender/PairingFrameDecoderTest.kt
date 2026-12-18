package com.flix.sender

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PairingFrameDecoderTest {
    @Test fun readsRotatedAndInvertedFramesWithPaddedCameraRows() {
        val payload = "flix-pair:test-camera-frame"
        val size = 336
        val code = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val decoder = PairingFrameDecoder()
        for (rotation in 0..3) for (inverted in listOf(false, true)) for (pixelStride in listOf(1, 2)) {
            val rowStride = size * pixelStride + 32
            val buffer = ByteBuffer.allocate(rowStride * size + 7)
            for (y in 0 until size) for (x in 0 until size) {
                val (sx, sy) = when (rotation) {
                    1 -> y to size - 1 - x
                    2 -> size - 1 - x to size - 1 - y
                    3 -> size - 1 - y to x
                    else -> x to y
                }
                val dark = code[sx, sy] xor inverted
                buffer.put(7 + y * rowStride + x * pixelStride, if (dark) 0 else 255.toByte())
            }
            buffer.position(7)
            assertEquals("rotation=$rotation inverted=$inverted stride=$pixelStride", payload,
                decoder.decode(buffer, size, size, rowStride, pixelStride))
            assertEquals("Must leave the camera buffer position unchanged", 7, buffer.position())
        }
    }

    @Test fun blankFramesDoNotPreventReadingTheNextQr() {
        val decoder = PairingFrameDecoder()
        val size = 336
        assertNull(decoder.decode(ByteBuffer.wrap(ByteArray(size * size) { 255.toByte() }), size, size, size, 1))
        val code = QRCodeWriter().encode("next frame", BarcodeFormat.QR_CODE, size, size)
        val pixels = ByteArray(size * size) { index -> if (code[index % size, index / size]) 0 else 255.toByte() }
        assertEquals("next frame", decoder.decode(ByteBuffer.wrap(pixels), size, size, size, 1))
    }
}
