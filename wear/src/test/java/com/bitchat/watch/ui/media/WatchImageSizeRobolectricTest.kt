package com.bitchat.watch.ui.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.RenderNode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies watch image decoders stay within Android's SDK 33 100 MB RecordingCanvas draw limit.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE, instrumentedPackages = ["com.bitchat.watch.ui.media.sandbox"])
class WatchImageSizeRobolectricTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a 4096 square 16-bit image decodes safely for inline and viewer`() {
        val picture = syntheticPng(width = 4_096, height = 4_096, bitDepth = 16)

        val inline = decodeWatchInlineImage(picture.path)
        assertNotNull(inline)
        drawBitmap(inline!!)
        assertEquals(256 to 256, inline.width to inline.height)
        assertTrue("expected inline <= 1 MB, got ${inline.allocationByteCount}", inline.allocationByteCount <= 1_000_000)

        val viewer = decodeWatchViewerImage(picture.path)
        assertNotNull(viewer)
        drawBitmap(viewer!!)
        assertEquals(512 to 512, viewer.width to viewer.height)
        assertTrue("expected viewer <= 4 MB, got ${viewer.allocationByteCount}", viewer.allocationByteCount <= 4_000_000)
    }

    @Test
    fun `an oversized image header is rejected for inline and viewer`() {
        val picture = syntheticPng(width = 4_097, height = 100, bitDepth = 8)

        assertNull(decodeWatchInlineImage(picture.path))
        assertNull(decodeWatchViewerImage(picture.path))
    }

    private fun drawBitmap(bitmap: Bitmap) {
        val frame = RenderNode("frame").apply { setPosition(0, 0, 100, 100) }
        frame.beginRecording().drawBitmap(bitmap, 0f, 0f, null)
        frame.endRecording()
    }

    private fun syntheticPng(width: Int, height: Int, bitDepth: Byte): File {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val body = type.toByteArray() + data
            val crc = CRC32().apply { update(body) }.value.toInt()
            return ByteBuffer.allocate(8 + body.size).putInt(data.size).put(body).putInt(crc).array()
        }
        val header = ByteBuffer.allocate(13).putInt(width).putInt(height).put(bitDepth).put(PNG_RGB).array()
        val row = ByteArray(1 + width * 3 * bitDepth / 8)
        val pixels = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out, Deflater(Deflater.BEST_SPEED)).use { s -> repeat(height) { s.write(row) } }
        }.toByteArray()
        return folder.newFile("synthetic_${width}x${height}_${bitDepth}b.png").apply {
            writeBytes(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + chunk("IHDR", header) + chunk("IDAT", pixels) + chunk("IEND", byteArrayOf()))
        }
    }

    companion object {
        private const val PNG_RGB: Byte = 2

        @JvmStatic
        @BeforeClass
        fun initMockitoBeforeNativeGraphics() {
            // Initialize ByteBuddy before native PNG subsampling so later Mockito tests in the
            // same JVM process can still self-attach.
            mock<Runnable>()
        }
    }
}
