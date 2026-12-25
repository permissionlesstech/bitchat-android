package com.bitchat.android.features.video

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Needs the device's own codecs. The picture and the sound are a test card and a tone. */
class LiveRecordingInstrumentedTest {
    private companion object {
        const val LENGTH_MS = 26_000L
        const val FPS = 8
        const val CHUNK_MS = 20L
        const val WINDOW_MS = 20L
        const val QUIET_MS = 5_000L
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "live-recording-test")

    @Before
    fun setUp() {
        directory.mkdirs()
    }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun soundFromATimeThatHasNotComeYetIsLeftOut() {
        val file = record(listOf(2_000L to 3_000L)) { writer ->
            writer.writeAudio(ByteArray(6), 3_600_000_000L)
        }
        val frames = soundTimesUs(file)
        assertTrue("ends at ${frames.last()}", frames.last() / 1_000L in LENGTH_MS - 500L..LENGTH_MS)
        assertEquals(1, heard(file).size)
    }

    @Test
    fun soundStaysWithItsPicturesAcrossLongPauses() {
        // It starts late, pauses for longer than ten seconds and ends before the pictures do.
        val spoken = listOf(2_000L to 2_200L, 17_000L to 18_000L, 18_300L to 19_000L)
        val file = record(spoken)

        val frames = soundTimesUs(file)
        assertTrue("starts at ${frames.first()}", frames.first() < AacSilence.FRAME_US)
        assertTrue("ends at ${frames.last()}", frames.last() / 1_000L > LENGTH_MS - 500L)
        val longestStep = frames.zipWithNext { a, b -> b - a }.max()
        assertTrue("a hole of $longestStep us", longestStep < 2 * AacSilence.FRAME_US)

        val heard = heard(file)
        assertEquals("$heard", spoken.size, heard.size)
        spoken.zip(heard).forEach { (expected, actual) ->
            assertEquals("$heard", expected.first.toDouble(), actual.first.toDouble(), 200.0)
            // Whole: an encoder holds the last moments back until more sound follows.
            val spokenMs = expected.second - expected.first
            assertTrue("$heard", actual.second - actual.first in spokenMs - WINDOW_MS..spokenMs + 100L)
        }
    }

    /** [extra] runs one second into the recording. */
    private fun record(spoken: List<Pair<Long, Long>>, extra: (AsyncMp4Writer) -> Unit = {}): File {
        val file = File(directory, "recording.mp4")
        val writer = AsyncMp4Writer(file, includeAudio = true)
        val video = VideoEncoder(144, 192, FPS, 40_000, keyframeIntervalSeconds = 2)
        val pattern = SyntheticVideoPattern(144, 192)
        val recorder = LiveAudioRecorder(16_000) { frame, ptsUs -> writer.writeAudio(frame, ptsUs) }
        var formatSet = false
        var lastSpokenMs = 0L
        var resting = true
        fun drain(waitUs: Long) = video.drain(waitUs) { frame ->
            if (!formatSet) writer.setVideoFormat(video.outputFormat!!)
            formatSet = true
            writer.writeVideo(frame.annexB, frame.ptsUs, frame.keyframe)
        }
        val chunks = ArrayDeque(spoken.flatMap { (from, to) -> (from until to step CHUNK_MS).toList() })
        for (index in 0 until (LENGTH_MS * FPS / 1_000L).toInt()) {
            val ptsMs = index * 1_000L / FPS
            while (!video.encode(pattern.frame(index), ptsMs * 1_000L, timeoutUs = 10_000L)) drain(0L)
            drain(0L)
            while (chunks.isNotEmpty() && chunks.first() <= ptsMs) {
                lastSpokenMs = chunks.removeFirst()
                resting = false
                recorder.write(tone(lastSpokenMs))
            }
            if (!resting && ptsMs - lastSpokenMs >= QUIET_MS) {
                recorder.rest()
                resting = true
            }
            if (index == FPS) extra(writer)
        }
        video.signalEndOfStream()
        drain(1_000_000L)
        video.release()
        recorder.finish()
        assertTrue(writer.finish())
        return file
    }

    private fun tone(ptsMs: Long): LivePcmChunk {
        val from = ptsMs * LiveAudio.SAMPLES_PER_MS
        return LivePcmChunk(ptsMs, ShortArray((CHUNK_MS * LiveAudio.SAMPLES_PER_MS).toInt()) {
            (8_000 * sin(2 * PI * 440 * (from + it) / LiveAudio.SAMPLE_RATE)).toInt().toShort()
        })
    }

    private fun <T> withSound(file: File, block: (MediaExtractor, MediaFormat) -> T): T {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        try {
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            }
            extractor.selectTrack(track)
            return block(extractor, extractor.getTrackFormat(track))
        } finally {
            extractor.release()
        }
    }

    private fun soundTimesUs(file: File): List<Long> = withSound(file) { extractor, _ ->
        buildList {
            while (extractor.sampleTime >= 0L) {
                add(extractor.sampleTime)
                extractor.advance()
            }
        }
    }

    /** `start ms to end ms` of every stretch of [file] in which there is something to hear. */
    private fun heard(file: File): List<Pair<Long, Long>> {
        val loud = sortedSetOf<Long>()
        withSound(file) { extractor, format ->
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var ended = false
            while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
                val input = if (ended) -1 else decoder.dequeueInputBuffer(10_000L)
                if (input >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                    ended = size < 0
                    decoder.queueInputBuffer(
                        input, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0L),
                        if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    )
                    extractor.advance()
                }
                val output = decoder.dequeueOutputBuffer(info, 10_000L)
                if (output < 0) continue
                val buffer = decoder.getOutputBuffer(output)!!
                buffer.position(info.offset).limit(info.offset + info.size)
                val samples = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                for (index in 0 until info.size / 2) {
                    val atMs = info.presentationTimeUs / 1_000L + index / LiveAudio.SAMPLES_PER_MS
                    if (samples.get(index) > 4_000) loud += atMs / WINDOW_MS
                }
                decoder.releaseOutputBuffer(output, false)
            }
            decoder.release()
        }
        val stretches = ArrayList<Pair<Long, Long>>()
        for (window in loud) {
            val last = stretches.lastOrNull()
            if (last != null && last.second == window * WINDOW_MS) {
                stretches[stretches.lastIndex] = last.first to (window + 1) * WINDOW_MS
            } else {
                stretches += window * WINDOW_MS to (window + 1) * WINDOW_MS
            }
        }
        return stretches
    }
}
