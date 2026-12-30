package com.bitchat.android.features.video

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Needs the device's own codecs. The picture is a test card, and the microphone never opens. */
class MissingMicrophoneInstrumentedTest {
    private val directory = File(
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "missing-microphone-test"
    )

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun record(target: LiveVideoTarget?, quality: LiveVideoQuality): Pair<LiveVideoCapture, File> {
        val capture = LiveVideoCapture(
            directory, target, quality, audioEnabled = true, synthetic = true,
            microphone = { error("no microphone") }
        )
        assertNotNull(capture.start())
        assertFalse(capture.hasAudio)
        while (capture.elapsedMs() < 2_000L) SystemClock.sleep(20L)
        return capture to capture.stop(canceled = false)!!
    }

    private fun assertOnlyPictures(file: File) {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        try {
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertTrue(format.getString(MediaFormat.KEY_MIME)!!.startsWith("video/"))
            assertTrue(format.getLong(MediaFormat.KEY_DURATION) > 1_000_000L)
        } finally {
            extractor.release()
        }
    }

    @Test
    fun aClipIsRecordedWithoutSound() {
        val (_, file) = record(target = null, LiveVideoQuality.CLIP)
        assertOnlyPictures(file)
    }

    @Test
    fun aLiveStreamGoesOutWithoutSound() {
        val packets = AtomicInteger()
        val (capture, file) = record(LiveVideoTarget { packets.incrementAndGet() }, LiveVideoQuality.LOW)
        assertOnlyPictures(file)
        val stats = capture.stats()
        assertTrue(packets.get() > 0)
        assertTrue(stats.videoUnits > 0)
        assertEquals(LiveVideoAudioCodec.NONE, stats.audioCodec)
        assertEquals(0, stats.audioUnits)
    }
}
