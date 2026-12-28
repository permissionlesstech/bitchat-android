package com.bitchat.android.features.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.RenderNode
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.media.VIEWER_MAX_BYTES
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.placefeed.PLACE_FEED_INLINE_MAX_DIMENSION
import com.bitchat.android.ui.placefeed.PlaceFeedPhoto
import com.bitchat.android.ui.placefeed.decodeSampled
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
 * Verifies phone image decode entry points stay within safe size and pixel-budget bounds on
 * SDK 34, where RecordingCanvas rejects bitmaps above 100 MB.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ImageDecodeBoundsRobolectricTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `tall 16-bit chat thumbnail stays drawable and within budget`() {
        val file = syntheticPngFile(width = 1_799, height = 7_300, bitDepth = 16)

        val thumbnail = ImageUtils.decodeChatThumbnail(file.path, cardWidthPx = 900)
        assertNotNull(thumbnail)
        drawBitmap(thumbnail!!)

        assertTrue(
            "expected <= 12 MiB, got ${thumbnail.allocationByteCount}",
            thumbnail.allocationByteCount <= 12 * 1024 * 1024,
        )
    }

    @Test
    fun `full screen viewer decodes 4096 square 16-bit PNG within draw limit`() {
        val file = syntheticPngFile(width = 4_096, height = 4_096, bitDepth = 16)

        val bitmap = ViewerPhoto(file.path).decode()
        assertNotNull(bitmap)
        drawBitmap(bitmap!!)

        assertTrue(
            "expected <= 48 MiB, got ${bitmap.allocationByteCount}",
            bitmap.allocationByteCount <= VIEWER_MAX_BYTES,
        )
    }

    @Test
    fun `place feed viewer decodes 5119 square 16-bit PNG within budget`() {
        val bytes = syntheticPngBytes(width = 5_119, height = 5_119, bitDepth = 16)
        val attachment = NostrProtocol.MediaAttachment(
            url = "https://example.invalid/photo.png",
            mimeType = "image/png",
            sha256Hex = "0".repeat(64),
        )

        val bitmap = PlaceFeedPhoto(attachment, bytes)
            .forViewer(PhotoCaption(sender = null, sentAtMs = 0L))
            .decode()
        assertNotNull(bitmap)
        drawBitmap(bitmap!!)

        assertTrue(
            "expected <= 48 MiB, got ${bitmap.allocationByteCount}",
            bitmap.allocationByteCount <= VIEWER_MAX_BYTES,
        )
    }

    @Test
    fun `place feed inline decode keeps 1280 target within viewer caps`() {
        val bytes = syntheticPngBytes(width = 3_000, height = 3_000, bitDepth = 8)

        val bitmap = decodeSampled(bytes = bytes, maxDimension = PLACE_FEED_INLINE_MAX_DIMENSION)
        assertNotNull(bitmap)
        drawBitmap(bitmap!!)

        assertEquals(1_500 to 1_500, bitmap.width to bitmap.height)
        assertTrue(
            "expected <= 48 MiB, got ${bitmap.allocationByteCount}",
            bitmap.allocationByteCount <= VIEWER_MAX_BYTES,
        )
    }

    @Test
    fun `standard 1080x1920 and 1080x2400 8-bit chat thumbnails stay at full resolution`() {
        for ((width, height) in listOf(1_080 to 1_920, 1_080 to 2_400)) {
            val file = syntheticPngFile(width = width, height = height, bitDepth = 8)

            val thumbnail = ImageUtils.decodeChatThumbnail(file.path, cardWidthPx = 900)
            assertNotNull(thumbnail)
            drawBitmap(thumbnail!!)

            assertEquals(width to height, thumbnail.width to thumbnail.height)
        }
    }

    @Test
    fun `chat thumbnail preserves bitmapInSampleSize when hard caps already pass`() {
        val file = syntheticPngFile(width = 1_920, height = 1_080, bitDepth = 8)

        val thumbnail = ImageUtils.decodeChatThumbnail(file.path, cardWidthPx = 400)
        assertNotNull(thumbnail)
        drawBitmap(thumbnail!!)

        assertEquals(480 to 270, thumbnail.width to thumbnail.height)
    }

    @Test
    fun `tall 8-bit chat thumbnail respects max decoded side`() {
        val file = syntheticPngFile(width = 1_080, height = 10_000, bitDepth = 8)

        val thumbnail = ImageUtils.decodeChatThumbnail(file.path, cardWidthPx = 900)
        assertNotNull(thumbnail)
        drawBitmap(thumbnail!!)

        assertTrue(
            "expected longest side <= 4096, got ${thumbnail.width}x${thumbnail.height}",
            maxOf(thumbnail.width, thumbnail.height) <= 4_096,
        )
        assertTrue(
            "expected <= 12 MiB, got ${thumbnail.allocationByteCount}",
            thumbnail.allocationByteCount <= 12 * 1024 * 1024,
        )
    }

    @Test
    fun `chat thumbnail rejects oversized header before caching bounds`() {
        val file = syntheticPngFile(width = 16_385, height = 100, bitDepth = 8)

        val thumbnail = ImageUtils.decodeChatThumbnail(file.path, cardWidthPx = 900)

        assertNull(thumbnail)
        assertNull(ImageBoundsCache.get(file.path))
    }

    private fun drawBitmap(bitmap: Bitmap) {
        val frame = RenderNode("frame").apply { setPosition(0, 0, 100, 100) }
        frame.beginRecording().drawBitmap(bitmap, 0f, 0f, null)
        frame.endRecording()
    }

    private fun syntheticPngFile(width: Int, height: Int, bitDepth: Byte): File =
        folder.newFile("synthetic_${width}x${height}_${bitDepth}b.png").apply {
            writeBytes(syntheticPngBytes(width, height, bitDepth))
        }

    private fun syntheticPngBytes(width: Int, height: Int, bitDepth: Byte): ByteArray {
        val header = ByteBuffer.allocate(13).putInt(width).putInt(height).put(bitDepth).put(PNG_RGB)
        val row = ByteArray(1 + width * 3 * bitDepth / 8)
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels, Deflater(Deflater.BEST_SPEED)).use { stream ->
            repeat(height) { stream.write(row) }
        }
        return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) +
            pngChunk("IHDR", header.array()) +
            pngChunk("IDAT", pixels.toByteArray()) +
            pngChunk("IEND", byteArrayOf())
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val body = type.toByteArray() + data
        val checksum = CRC32().apply { update(body) }.value.toInt()
        return ByteBuffer.allocate(8 + body.size)
            .putInt(data.size).put(body).putInt(checksum).array()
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
