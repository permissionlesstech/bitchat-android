package com.bitchat.android.ui

import android.app.Application
import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.lang.reflect.Proxy
import java.nio.Buffer
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QRCodeAnalyzerRobolectricTest {

    @Test
    fun `decodes dense verification URL, ISO-8859-1, and UTF-8 payloads and closes frame before callback`() {
        val verifyUrl = "bitchat://verify?v=1&noise=${"a".repeat(64)}&sign=${"b".repeat(64)}" +
            "&nick=TestPeer&ts=1700000000&nonce=AAAAAAAAAAAAAAAAAAAAAA&sig=${"c".repeat(128)}" +
            "&npub=npub1${"q".repeat(58)}"
        val latin1Payload = "bitchat:caf\u00E9"
        val utf8Payload = "bitchat:\u65E5\u672C\u8A9E"
        val cases = listOf(
            qrImage(verifyUrl, scale = 4),
            qrImage(latin1Payload, scale = 6),
            qrImage(utf8Payload, scale = 6, encodeHints = mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.CHARACTER_SET to "UTF-8"))
        )
        var closed = false
        val closedBeforeCallback = mutableListOf<Boolean>()
        val decoded = mutableListOf<String>()
        val analyzer = QRCodeAnalyzer { text ->
            closedBeforeCallback.add(closed)
            decoded.add(text)
        }

        for (image in cases) {
            closed = false
            analyzer.analyze(imageProxy({ closed = true }) { image })
            assertTrue(closed)
        }

        assertEquals(listOf(true, true, true), closedBeforeCallback)
        assertEquals(listOf(verifyUrl, latin1Payload, utf8Payload), decoded)
    }

    @Test
    fun `decodes low-contrast QR frame`() {
        val payload = "bitchat:low-contrast"
        val matrix = encodeMatrix(payload)
        val scale = 6
        val size = matrix.width * scale
        // Dynamic range of 24 triggers HybridBinarizer's low-contrast fallback (max - min <= 24)
        // while staying separated across GlobalHistogramBinarizer's 8-level luminance buckets.
        val image = yuvImage(size, size) { x, y -> if (matrix[x / scale, y / scale]) 96 else 120 }

        var closed = false
        val decoded = mutableListOf<String>()
        QRCodeAnalyzer { decoded.add(it) }.analyze(imageProxy({ closed = true }) { image })

        assertTrue(closed)
        assertEquals(listOf(payload), decoded)
    }

    @Test
    fun `decodes padded rowStride and interleaved pixelStride without moving buffer position`() {
        val stridePayload = "bitchat:stride-test"
        val strideMatrix = encodeMatrix(stridePayload)
        val scale = 6
        val size = strideMatrix.width * scale
        val padded = yuvImage(size, size, rowStride = size + 37, initialPosition = 17) { x, y ->
            if (strideMatrix[x / scale, y / scale]) 0 else 255
        }
        val strideBuffer = padded.planes[0].buffer

        val interleavedPayload = "bitchat:pixel-stride"
        val interleavedMatrix = encodeMatrix(interleavedPayload)
        val interleavedSize = interleavedMatrix.width * scale
        val interleaved = yuvImage(
            interleavedSize,
            interleavedSize,
            rowStride = interleavedSize * 2 + 13,
            pixelStride = 2
        ) { x, y -> if (interleavedMatrix[x / scale, y / scale]) 0 else 255 }

        val decoded = mutableListOf<String>()
        val analyzer = QRCodeAnalyzer { decoded.add(it) }
        for (frame in listOf(padded, interleaved)) {
            var closed = false
            analyzer.analyze(imageProxy({ closed = true }) { frame })
            assertTrue(closed)
        }

        assertEquals(17, strideBuffer.position())
        assertEquals(listOf(stridePayload, interleavedPayload), decoded)
    }

    @Test
    fun `enforces cropRect boundaries and clamps out-of-bounds cropRect`() {
        val payload = "bitchat:crop-test"
        val matrix = encodeMatrix(payload)
        val scale = 6
        val qrSize = matrix.width * scale
        val offsetX = 24
        val offsetY = 32
        val pixelAt: (Int, Int) -> Int = { x, y ->
            val lx = x - offsetX
            val ly = y - offsetY
            if (lx in 0 until qrSize && ly in 0 until qrSize) {
                if (matrix[lx / scale, ly / scale]) 0 else 255
            } else {
                255
            }
        }
        val insideCrop = yuvImage(
            width = qrSize + 64,
            height = qrSize + 80,
            cropRect = Rect(offsetX, offsetY, offsetX + qrSize, offsetY + qrSize),
            pixelAt = pixelAt
        )
        val outsideCrop = yuvImage(
            width = qrSize + 64,
            height = qrSize + 80,
            cropRect = Rect(0, 0, offsetX, qrSize + 80),
            pixelAt = pixelAt
        )
        val clamped = qrImage(payload, scale = scale, cropRect = Rect(-10, -20, qrSize + 30, qrSize + 40))

        val decoded = mutableListOf<String>()
        val analyzer = QRCodeAnalyzer { decoded.add(it) }
        for (image in listOf(insideCrop, outsideCrop, clamped)) {
            var closed = false
            analyzer.analyze(imageProxy({ closed = true }) { image })
            assertTrue(closed)
        }

        assertEquals(listOf(payload, payload), decoded)
    }

    @Test
    fun `decodes rotated QR frames across all quarter turns`() {
        val payload = "bitchat:rotated-test"
        val matrix = encodeMatrix(payload)
        val scale = 6
        val size = matrix.width * scale
        val max = matrix.width - 1
        val decoded = mutableListOf<String>()
        val analyzer = QRCodeAnalyzer { decoded.add(it) }

        for (degrees in listOf(0, 90, 180, 270)) {
            val image = yuvImage(size, size) { x, y ->
                val mx = x / scale
                val my = y / scale
                val black = when (degrees) {
                    90 -> matrix[my, max - mx]
                    180 -> matrix[max - mx, max - my]
                    270 -> matrix[max - my, mx]
                    else -> matrix[mx, my]
                }
                if (black) 0 else 255
            }
            var closed = false
            analyzer.analyze(imageProxy({ closed = true }) { image })
            assertTrue(closed)
        }

        assertEquals(List(4) { payload }, decoded)
    }

    @Test
    fun `closes frame without emitting on invalid inputs, blank codes, or closed-frame errors`() {
        val decoded = mutableListOf<String>()
        val analyzer = QRCodeAnalyzer { decoded.add(it) }
        val invalidFrames = listOf(
            null,
            mockImage(64, 64, ImageFormat.JPEG, Rect(0, 0, 64, 64), ByteBuffer.allocate(4096), 64, 1),
            mock<Image>().also {
                whenever(it.format).thenReturn(ImageFormat.YUV_420_888)
                whenever(it.width).thenReturn(64)
                whenever(it.height).thenReturn(64)
                whenever(it.planes).thenReturn(emptyArray())
            },
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(10, 10, 10, 40), ByteBuffer.allocate(4096), 64, 1),
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(40, 10, 10, 40), ByteBuffer.allocate(4096), 64, 1),
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(0, 0, 64, 64), ByteBuffer.allocate(4096), 64, 0),
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(0, 0, 64, 64), ByteBuffer.allocate(4096), -1, 1),
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(0, 0, 64, 64), ByteBuffer.allocate(4096), 32, 1),
            mockImage(64, 64, ImageFormat.YUV_420_888, Rect(0, 0, 64, 64), ByteBuffer.allocate(64 * 64 - 1), 64, 1),
            yuvImage(width = 160, height = 160) { _, _ -> 255 },
            qrImage("   ", scale = 6)
        )

        for (image in invalidFrames) {
            var closed = false
            analyzer.analyze(imageProxy({ closed = true }) { image })
            assertTrue(closed)
        }

        var closedOnThrow = false
        analyzer.analyze(imageProxy({ closedOnThrow = true }) { throw IllegalStateException("frame closed") })

        assertTrue(closedOnThrow)
        assertTrue(decoded.isEmpty())
    }

    private fun encodeMatrix(
        content: String,
        hints: Map<EncodeHintType, Any> = mapOf(EncodeHintType.MARGIN to 4)
    ) = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)

    private fun qrImage(
        content: String,
        scale: Int,
        cropRect: Rect? = null,
        encodeHints: Map<EncodeHintType, Any> = mapOf(EncodeHintType.MARGIN to 4)
    ): Image {
        val matrix = encodeMatrix(content, encodeHints)
        val size = matrix.width * scale
        return yuvImage(size, size, cropRect ?: Rect(0, 0, size, size)) { x, y ->
            if (matrix[x / scale, y / scale]) 0 else 255
        }
    }

    private fun yuvImage(
        width: Int,
        height: Int,
        cropRect: Rect = Rect(0, 0, width, height),
        rowStride: Int = width,
        pixelStride: Int = 1,
        initialPosition: Int = 0,
        pixelAt: (x: Int, y: Int) -> Int
    ): Image {
        val yBytes = ByteArray((height - 1) * rowStride + (width - 1) * pixelStride + 1) { 0x55 }
        for (y in 0 until height) {
            for (x in 0 until width) {
                yBytes[y * rowStride + x * pixelStride] = pixelAt(x, y).toByte()
            }
        }
        val buffer = ByteBuffer.wrap(yBytes)
        if (initialPosition > 0) (buffer as Buffer).position(initialPosition)
        return mockImage(width, height, ImageFormat.YUV_420_888, cropRect, buffer, rowStride, pixelStride)
    }

    private fun mockImage(
        width: Int,
        height: Int,
        format: Int,
        cropRect: Rect,
        yBuffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int
    ): Image {
        val plane = mock<Image.Plane>()
        whenever(plane.buffer).thenReturn(yBuffer)
        whenever(plane.rowStride).thenReturn(rowStride)
        whenever(plane.pixelStride).thenReturn(pixelStride)
        return mock<Image>().also {
            whenever(it.format).thenReturn(format)
            whenever(it.width).thenReturn(width)
            whenever(it.height).thenReturn(height)
            whenever(it.cropRect).thenReturn(cropRect)
            whenever(it.planes).thenReturn(arrayOf(plane))
        }
    }

    private fun imageProxy(onClose: () -> Unit, getImage: () -> Image?): ImageProxy =
        Proxy.newProxyInstance(
            ImageProxy::class.java.classLoader,
            arrayOf(ImageProxy::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getImage" -> getImage()
                "close" -> {
                    onClose()
                    null
                }
                else -> error("Unexpected frame access: ${method.name}")
            }
        } as ImageProxy
}
