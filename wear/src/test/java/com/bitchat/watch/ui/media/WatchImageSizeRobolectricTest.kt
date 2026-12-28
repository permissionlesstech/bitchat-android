package com.bitchat.watch.ui.media

import android.app.Application
import android.graphics.RenderNode
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import com.bitchat.android.features.media.ImageBounds
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.watch.ui.WearMotionRule
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.Shadows.shadowOf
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
        ui.frames(1)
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
        ui.frames(1)
        dispatcher.scheduler.runCurrent()
        ui.frames(30)
        assertTrue("image" in labels(screen))

        // Switch without advancing queued decode: remember(path) must clear the previous image while loading.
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

    @Test
    fun `loading reserves real aspect ratio before decode and skips cache when oversized`() {
        val wide = syntheticPng(width = 800, height = 400)
        val oversized = syntheticPng(width = 4_097, height = 1_000)
        assertNull(ImageBoundsCache.get(wide.path))
        assertNull(ImageBoundsCache.get(oversized.path))
        val harness = showMeasuredImage(wide.path)
        assertEquals(harness.width to harness.heightFor(4f / 3f), harness.size.width to harness.size.height)
        assertFalse("image" in labels(harness.screen))

        // Step 1 reads bounds off-main and reserves the clamped 1.8:1 aspect before pixel decode runs.
        harness.dispatcher.scheduler.runCurrent()
        ui.frames(30)
        assertFalse("image" in labels(harness.screen))
        assertEquals(ImageBounds(800, 400), ImageBoundsCache.get(wide.path))
        assertEquals(harness.width to harness.heightFor(1.8f), harness.size.width to harness.size.height)

        // Step 2 finishes pixel decode on the next dispatch.
        harness.dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(harness.screen)
        assertTrue("image" in labels(harness.screen))

        // Oversized inputs fall back without populating ImageBoundsCache.
        harness.path = oversized.path
        ui.frames(30)
        harness.dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(harness.screen)
        assertTrue(oversized.name in labels(harness.screen))
        assertNull(ImageBoundsCache.get(oversized.path))
    }

    @Test
    fun `fast cold decode finishes aspect easing before showing the image`() {
        val wide = syntheticPng(width = 800, height = 400)
        assertNull(ImageBoundsCache.get(wide.path))
        val harness = showMeasuredImage(wide.path)
        val initialHeight = harness.heightFor(4f / 3f)
        val finalHeight = harness.heightFor(1.8f)
        assertEquals(harness.width to initialHeight, harness.size.width to harness.size.height)
        assertFalse("image" in labels(harness.screen))

        // Complete both IO stages and their main continuations before advancing the frame clock.
        flushIoWithoutFrame(harness.dispatcher)
        flushIoWithoutFrame(harness.dispatcher)

        val frames = mutableListOf<Pair<IntSize, Boolean>>()
        repeat(30) {
            ui.frames(1)
            frames += harness.size to ("image" in labels(harness.screen))
        }

        assertTrue(
            "expected at least one intermediate loading frame before reveal, got $frames",
            frames.any { (size, shown) -> !shown && size.height != initialHeight && size.height != finalHeight },
        )
        val firstImageIndex = frames.indexOfFirst { it.second }
        assertTrue("expected image to appear within 30 frames", firstImageIndex >= 0)
        assertEquals(
            harness.width to finalHeight,
            frames[firstImageIndex].first.width to frames[firstImageIndex].first.height,
        )
        assertTrue(
            "expected size to remain fixed after reveal",
            frames.drop(firstImageIndex).all { (size, _) ->
                size.width == harness.width && size.height == finalHeight
            },
        )
    }

    @Test
    fun `warm cache hit starts at final dimensions and decodes in one dispatch`() {
        val wide = syntheticPng(width = 800, height = 400)
        ImageBoundsCache.put(wide.path, 800, 400)
        val harness = showMeasuredImage(wide.path)
        val finalSize = harness.width to harness.heightFor(1.8f)
        assertEquals(finalSize, harness.size.width to harness.size.height)
        assertFalse("image" in labels(harness.screen))

        harness.dispatcher.scheduler.runCurrent()
        ui.frames(30)
        drawFrame(harness.screen)
        assertTrue("image" in labels(harness.screen))
        assertEquals(finalSize, harness.size.width to harness.size.height)
    }

    @Test
    fun `reduced motion settles cold image without getting stuck loading`() {
        val wide = syntheticPng(width = 800, height = 400)
        assertNull(ImageBoundsCache.get(wide.path))
        val harness = showMeasuredImage(wide.path, reduceMotion = true)
        assertEquals(harness.width to harness.heightFor(4f / 3f), harness.size.width to harness.size.height)

        flushIoWithoutFrame(harness.dispatcher)
        flushIoWithoutFrame(harness.dispatcher)
        ui.frames(5)
        drawFrame(harness.screen)
        assertTrue("image" in labels(harness.screen))
        assertEquals(harness.width to harness.heightFor(1.8f), harness.size.width to harness.size.height)
    }

    @Test
    fun `switching path during aspect resize settles on the new image`() {
        val wide = syntheticPng(width = 800, height = 400)
        val portrait = syntheticPng(width = 400, height = 800)
        assertNull(ImageBoundsCache.get(wide.path))
        assertNull(ImageBoundsCache.get(portrait.path))
        val harness = showMeasuredImage(wide.path)
        flushIoWithoutFrame(harness.dispatcher)
        ui.frames(2)

        harness.path = portrait.path
        ui.frames(2)
        assertFalse("image" in labels(harness.screen))

        flushIoWithoutFrame(harness.dispatcher)
        flushIoWithoutFrame(harness.dispatcher)
        ui.frames(30)
        drawFrame(harness.screen)

        assertTrue("image" in labels(harness.screen))
        assertEquals(harness.width to harness.heightFor(0.6f), harness.size.width to harness.size.height)
    }

    @Test
    fun `switching path while loading eases from current aspect without snapping`() {
        val portrait = syntheticPng(width = 400, height = 800)
        val wide = syntheticPng(width = 800, height = 400)
        assertNull(ImageBoundsCache.get(portrait.path))
        assertNull(ImageBoundsCache.get(wide.path))
        val harness = showMeasuredImage(portrait.path)
        val portraitHeight = harness.heightFor(0.6f)
        val fallbackHeight = harness.heightFor(4f / 3f)

        // Prepare portrait bounds only (leave pixel decode queued) and settle the loading box.
        flushIoWithoutFrame(harness.dispatcher)
        ui.frames(30)
        assertFalse("image" in labels(harness.screen))
        assertEquals(harness.width to portraitHeight, harness.size.width to harness.size.height)

        // Switch to an uncached wide image without advancing IO; height must ease down instead of snapping to 4:3.
        harness.path = wide.path
        ui.frames(1)
        assertTrue(
            "expected height after 1 frame to stay above 4:3 fallback ($fallbackHeight), got ${harness.size.height}",
            harness.size.height > fallbackHeight,
        )

        val resizeHeights = mutableListOf(harness.size.height)
        repeat(15) {
            ui.frames(1)
            resizeHeights += harness.size.height
        }
        assertTrue(
            "expected at least one intermediate resize frame between $portraitHeight and $fallbackHeight, got $resizeHeights",
            resizeHeights.any { it in (fallbackHeight + 1) until portraitHeight },
        )

        flushIoWithoutFrame(harness.dispatcher)
        flushIoWithoutFrame(harness.dispatcher)
        ui.frames(30)
        drawFrame(harness.screen)

        assertTrue("image" in labels(harness.screen))
        assertEquals(harness.width to harness.heightFor(1.8f), harness.size.width to harness.size.height)
    }

    private class MeasuredImageHarness(
        initialPath: String,
        val dispatcher: TestDispatcher,
    ) {
        var path by mutableStateOf(initialPath)
        var size: IntSize = IntSize.Zero
        var width: Int = 0
        var topPadding: Int = 0
        lateinit var screen: View

        fun heightFor(aspect: Float): Int = (width / aspect).roundToInt() + topPadding
    }

    private fun showMeasuredImage(
        initialPath: String,
        reduceMotion: Boolean = false,
    ): MeasuredImageHarness {
        val harness = MeasuredImageHarness(initialPath, StandardTestDispatcher())
        ui.show {
            harness.screen = LocalView.current.rootView
            with(LocalDensity.current) {
                harness.width = 120.dp.roundToPx()
                harness.topPadding = 2.dp.roundToPx()
            }
            CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
                Box(Modifier.onSizeChanged { harness.size = it }) {
                    ImageMessageItem(harness.path, onOpen = {}, decodeDispatcher = harness.dispatcher)
                }
            }
        }
        return harness
    }

    private fun flushIoWithoutFrame(dispatcher: TestDispatcher) {
        dispatcher.scheduler.runCurrent()
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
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
