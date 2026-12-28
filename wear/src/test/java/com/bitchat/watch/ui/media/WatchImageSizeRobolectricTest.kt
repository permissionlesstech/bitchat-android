package com.bitchat.watch.ui.media

import android.app.Application
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.bitchat.watch.ui.WearMotionRule
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowDialog

/**
 * Verifies watch image composables handle large and oversized synthetic PNGs without exceeding
 * Android's SDK 33 100 MB RecordingCanvas draw limit.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
class WatchImageSizeRobolectricTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val ui = WearMotionRule()

    @Test
    fun `a 4096 square 16-bit image renders in chat`() {
        val picture = syntheticPng(width = 4_096, height = 4_096)
        val dispatcher = StandardTestDispatcher()
        lateinit var screen: View

        ui.show {
            screen = LocalView.current.rootView
            ImageMessageItem(picture.path, onOpen = {}, decodeDispatcher = dispatcher)
        }
        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(screen)

        assertTrue("image" in labels(screen))
        val inline = decodeWatchInlineImage(picture.path)
        assertNotNull(inline)
        assertEquals(256 to 256, inline!!.width to inline.height)
        assertTrue(
            "expected inline <= 1 MB, got ${inline.allocationByteCount}",
            inline.allocationByteCount <= 1_000_000,
        )
    }

    @Test
    fun `a 4096 square 16-bit image renders full screen`() {
        val picture = syntheticPng(width = 4_096, height = 4_096)
        val dispatcher = StandardTestDispatcher()

        ui.show { FullScreenImageViewer(picture.path, onClose = {}, decodeDispatcher = dispatcher) }
        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        val viewerView = ShadowDialog.getLatestDialog().window!!.decorView
        drawFrame(viewerView)

        assertTrue("Image" in labels(viewerView))
        val viewer = decodeWatchViewerImage(picture.path)
        assertNotNull(viewer)
        assertEquals(512 to 512, viewer!!.width to viewer.height)
        assertTrue(
            "expected viewer <= 4 MB, got ${viewer.allocationByteCount}",
            viewer.allocationByteCount <= 4_000_000,
        )
    }

    @Test
    fun `an image over 4096 pixels falls back to a file chip`() {
        val picture = syntheticPng(width = 4_097, height = 4_097)
        val dispatcher = StandardTestDispatcher()
        lateinit var screen: View

        ui.show {
            screen = LocalView.current.rootView
            ImageMessageItem(picture.path, onOpen = {}, decodeDispatcher = dispatcher)
        }
        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(screen)

        assertTrue(picture.name in labels(screen))
    }

    @Test
    fun `switching image path clears the previous image while loading`() {
        val valid = syntheticPng(width = 4_096, height = 4_096)
        val oversized = syntheticPng(width = 4_097, height = 4_097)
        val dispatcher = StandardTestDispatcher()
        var currentPath by mutableStateOf(valid.path)
        lateinit var screen: View

        ui.show {
            screen = LocalView.current.rootView
            ImageMessageItem(currentPath, onOpen = {}, decodeDispatcher = dispatcher)
        }
        assertFalse("image" in labels(screen))
        assertFalse(valid.name in labels(screen))

        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        assertTrue("image" in labels(screen))

        // Switch without advancing queued decode: key(path) must clear the previous image while loading.
        currentPath = oversized.path
        ui.frames(30)
        assertFalse("image" in labels(screen))
        assertFalse(oversized.name in labels(screen))

        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(screen)

        assertFalse("image" in labels(screen))
        assertTrue(oversized.name in labels(screen))
    }

    private fun drawFrame(view: View) {
        assertTrue(
            "expected laid-out view, got ${view.width}x${view.height}",
            view.width > 0 && view.height > 0,
        )
        val frame = RenderNode("frame").apply { setPosition(0, 0, view.width, view.height) }
        view.draw(frame.beginRecording())
        frame.endRecording()
    }

    private fun labels(view: View): List<String> = when (view) {
        is RootForTest -> view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).flatMap {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text }
        }
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun syntheticPng(width: Int, height: Int): File {
        val header = ByteBuffer.allocate(13).putInt(width).putInt(height).put(BIT_DEPTH).put(PNG_RGB)
        val row = ByteArray(1 + width * 3 * BIT_DEPTH / 8)
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels, Deflater(Deflater.BEST_SPEED)).use { stream ->
            repeat(height) { stream.write(row) }
        }
        return folder.newFile("synthetic_${width}x$height.png").apply {
            writeBytes(
                byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) +
                    pngChunk("IHDR", header.array()) +
                    pngChunk("IDAT", pixels.toByteArray()) +
                    pngChunk("IEND", byteArrayOf())
            )
        }
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val body = type.toByteArray() + data
        val checksum = CRC32().apply { update(body) }.value.toInt()
        return ByteBuffer.allocate(8 + body.size)
            .putInt(data.size).put(body).putInt(checksum).array()
    }

    companion object {
        private const val BIT_DEPTH: Byte = 16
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
