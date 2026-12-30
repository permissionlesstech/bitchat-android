package com.bitchat.android.features.video

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Needs the device's own codecs. The picture and the sound are a test card and a tone. */
class ClipTrimInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "clip-trim-test")
    private lateinit var clip: File

    @Before
    fun recordFiveSeconds() {
        directory.mkdirs()
        val capture = LiveVideoCapture(directory, target = null, LiveVideoQuality.CLIP, audioEnabled = true, synthetic = true)
        assertNotNull(capture.start())
        while (capture.elapsedMs() < 5_000L) SystemClock.sleep(20L)
        clip = capture.stop(canceled = false)!!
    }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun aMovedEndKeepsThePictureAsItWasRecorded() {
        val cut = VideoTranscoder.trim(context, clip, File(directory, "end.mp4"), startMs = 0L, endMs = 3_000L)!!
        assertLength(3_000L, cut)
        assertEquals(videoSampleSizes(clip).take(10), videoSampleSizes(cut).take(10))
    }

    @Test
    fun aMovedStartBeginsWithThePictureThatWasOnScreen() {
        // Keyframes are two seconds apart, so this has none to begin with.
        val cut = VideoTranscoder.trim(context, clip, File(directory, "start.mp4"), startMs = 1_300L, endMs = 4_300L)!!
        assertLength(3_000L, cut)
        assertTrue(cut.length() <= LiveVideoLimits.MAX_VIDEO_FILE_BYTES)

        val expected = frame(clip, 1_300L)
        val near = difference(expected, frame(cut, 0L))
        val far = difference(expected, frame(clip, 3_300L))
        assertTrue("$near is not much closer than $far", near < far / 2)
    }

    private fun assertLength(expectedMs: Long, file: File) {
        for (mime in listOf("video/", "audio/")) {
            val length = trackDurationMs(file, mime)
            assertTrue("$mime lasts $length ms", length in expectedMs - 200L..expectedMs + 200L)
        }
    }

    private fun <T> withTrack(file: File, mime: String, block: (MediaExtractor, MediaFormat) -> T): T {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        try {
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(mime)
            }
            extractor.selectTrack(track)
            return block(extractor, extractor.getTrackFormat(track))
        } finally {
            extractor.release()
        }
    }

    private fun trackDurationMs(file: File, mime: String): Long =
        withTrack(file, mime) { _, format -> format.getLong(MediaFormat.KEY_DURATION) / 1_000L }

    private fun videoSampleSizes(file: File): List<Long> = withTrack(file, "video/") { extractor, _ ->
        buildList {
            while (extractor.sampleTime >= 0L) {
                add(extractor.sampleSize)
                extractor.advance()
            }
        }
    }

    private fun frame(file: File, atMs: Long): IntArray {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val bitmap = retriever.getFrameAtTime(atMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)!!
            return IntArray(bitmap.width * bitmap.height).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            }
        } finally {
            retriever.release()
        }
    }

    private fun difference(a: IntArray, b: IntArray): Long {
        assertEquals(a.size, b.size)
        return a.indices.sumOf { kotlin.math.abs((a[it] shr 8 and 0xFF) - (b[it] shr 8 and 0xFF)).toLong() }
    }
}
