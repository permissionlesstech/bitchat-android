package com.bitchat.android.features.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRecordingSoundTest {
    private companion object {
        const val CHUNK_MS = 20L
        const val FRAME = AacEncoder.SAMPLES_PER_FRAME
        const val HOUR_MS = 3_600_000L
    }

    private class Piece(val loud: Boolean, val count: Int, val ptsUs: Long) {
        val endUs: Long get() = ptsUs + count * 1_000_000L / LiveAudio.SAMPLE_RATE
    }

    private val pieces = ArrayList<Piece>()
    private val timeline: LiveAudioTimeline = LiveAudioTimeline(::encode)

    private fun encode(samples: ShortArray, count: Int, encoderUs: Long) {
        pieces += Piece(samples[0] != 0.toShort(), count, timeline.streamUs(encoderUs))
    }

    private fun chunk(ptsMs: Long) =
        LivePcmChunk(ptsMs, ShortArray((CHUNK_MS * LiveAudio.SAMPLES_PER_MS).toInt()) { 1_000 })

    private fun speak(fromMs: Long, toMs: Long) {
        for (ptsMs in fromMs until toMs step CHUNK_MS) timeline.write(chunk(ptsMs))
    }

    /** `start ms to end ms` of every uninterrupted stretch of sound that reached the encoder. */
    private fun sound(): List<Pair<Long, Long>> {
        val stretches = ArrayList<Pair<Long, Long>>()
        for (piece in pieces.filter { it.loud }) {
            val last = stretches.lastOrNull()
            if (last != null && last.second == piece.ptsUs) {
                stretches[stretches.lastIndex] = last.first to piece.endUs
            } else {
                stretches += piece.ptsUs to piece.endUs
            }
        }
        return stretches.map { it.first / 1_000L to it.second / 1_000L }
    }

    // Timeline

    @Test
    fun soundAfterALongPauseGoesWhereItWasSpoken() {
        speak(0, 1_000)
        speak(31_000, 32_000)
        assertEquals(listOf(0L to 1_000L, 31_000L to 32_000L), sound())
    }

    @Test
    fun everyOneOfSeveralLongPausesIsKept() {
        val spoken = listOf(500L to 1_500L, 13_000L to 13_020L, 60_000L to 61_000L, 61_200L to 62_000L, 700_000L to 700_100L)
        spoken.forEach { (from, to) -> speak(from, to) }
        assertEquals(spoken, sound())
    }

    @Test
    fun aShortPauseIsEncodedWhole() {
        speak(0, 200)
        speak(500, 700)
        assertEquals(listOf(0L to 200L, 500L to 700L), sound())
        assertTrue(pieces.zipWithNext().all { (a, b) -> a.endUs == b.ptsUs })
    }

    @Test
    fun aPauseCostsTheSameHoweverLongTheSenderSaysItWas() {
        for (pauseMs in longArrayOf(1_000, 30_000, HOUR_MS, 0xFFFF_FFFFL - 1_000)) {
            var encoded = 0
            val fresh = LiveAudioTimeline { _, count, _ -> encoded += count }
            fresh.write(chunk(0))
            fresh.write(chunk(pauseMs))
            assertTrue("$pauseMs ms", encoded <= 6 * FRAME)
            val lastUs = fresh.encoderUs - CHUNK_MS * 1_000L
            assertEquals(pauseMs, fresh.streamUs(lastUs) / 1_000L)
        }
    }

    @Test
    fun timeStampsJumpByWholeFramesBetweenWholeFrames() {
        speak(0, 1_020)
        speak(20_010, 20_100)
        speak(47_333, 47_400)
        var encoded = 0
        var jumps = 0
        pieces.zipWithNext { piece, next ->
            encoded += piece.count
            val jumpUs = next.ptsUs - piece.endUs
            if (jumpUs > 1) {
                jumps++
                assertEquals(0L, jumpUs % AacSilence.FRAME_US)
                assertEquals("samples left in the encoder", 0, encoded % FRAME)
            }
        }
        assertEquals(2, jumps)
    }

    @Test
    fun soundFromBeforeAJumpIsLeftOut() {
        speak(0, 100)
        speak(30_000, 30_100)
        speak(80, 200)
        speak(30_000, 30_100)
        speak(30_100, 30_200)
        assertEquals(listOf(0L to 100L, 30_000L to 30_200L), sound())
    }

    @Test
    fun onlyTheNewPartOfAnOverlappingChunkIsWritten() {
        speak(0, 100)
        timeline.write(LivePcmChunk(85, ShortArray(40 * LiveAudio.SAMPLES_PER_MS) { 1_000 }))
        assertEquals(listOf(0L to 125L), sound())
    }

    @Test
    fun framesTheEncoderHeldBackKeepTheTimeTheyWereSpokenAt() {
        fun frameTimes(heldBack: Int, stampErrorUs: Long): List<Long> {
            val inside = ArrayDeque<Long>()
            val times = ArrayList<Long>()
            lateinit var timeline: LiveAudioTimeline
            timeline = LiveAudioTimeline { _, _, encoderUs ->
                if (encoderUs % AacSilence.FRAME_US == 0L) inside += encoderUs
                while (inside.size > heldBack) times += timeline.streamUs(inside.removeFirst() - stampErrorUs) + stampErrorUs
            }
            for (ptsMs in longArrayOf(0, 30_000, 60_000)) timeline.write(chunk(ptsMs))
            timeline.rest()
            return times
        }
        val exact = frameTimes(heldBack = 0, stampErrorUs = 0)
        val late = frameTimes(heldBack = 2, stampErrorUs = 1)
        assertEquals(2, exact.zipWithNext().count { (a, b) -> b - a > AacSilence.FRAME_US })
        assertEquals(exact.dropLast(2), late)
    }

    @Test
    fun aRestPushesTheLastSoundOutAndMovesNothing() {
        speak(0, 1_010)
        val spoken = pieces.size
        timeline.rest()
        assertTrue(pieces.drop(spoken).sumOf { it.count } >= 3 * FRAME)
        speak(12_000, 12_100)
        assertEquals(listOf(0L to 1_020L, 12_000L to 12_100L), sound())
    }

    // Filling

    private var nowMs = 5_000L
    private val filled = ArrayList<Long>()
    private val silence = AacSilence({ nowMs }) { _, ptsUs -> filled += ptsUs }

    @Test
    fun aHoleIsFilledFrameByFrame() {
        silence.begin(0)
        silence.onSound(0)
        assertTrue(silence.fillTo(5 * AacSilence.FRAME_US))
        assertEquals((1L..4L).map { it * AacSilence.FRAME_US }, filled)
    }

    @Test
    fun framesThatFollowEachOtherNeedNoSilence() {
        silence.begin(0)
        // Rounded to milliseconds and back, as they come from the wire.
        for (index in 0L..50L) {
            val ptsUs = (index * AacSilence.FRAME_US + 700) / 1_000 * 1_000
            silence.fillTo(ptsUs)
            silence.onSound(ptsUs)
        }
        assertTrue(filled.isEmpty())
    }

    @Test
    fun soundThatStartsLateFollowsSilenceFromTheFirstPicture() {
        silence.begin(2_000_000)
        silence.begin(2_125_000)
        silence.fillTo(12_000_000)
        assertEquals(2_000_000L, filled.first())
        assertTrue(12_000_000L - filled.last() in AacSilence.FRAME_US / 2..2 * AacSilence.FRAME_US)
    }

    @Test
    fun anHourOfSilenceIsFilledOnceAnHourWentBy() {
        silence.begin(0)
        nowMs += HOUR_MS
        silence.fillTo(HOUR_MS * 1_000)
        assertEquals(HOUR_MS * 1_000 / AacSilence.FRAME_US, filled.size.toLong())
    }

    @Test
    fun aTimeStampTheSenderCannotHaveReachedYetFillsNothing() {
        silence.begin(0)
        nowMs += 1_000
        assertFalse(silence.fillTo(0xFFFF_FFFFL * 1_000))
        assertFalse(silence.fillTo(HOUR_MS * 1_000))
        assertTrue(filled.isEmpty())
        assertTrue(silence.fillTo(1_000_000))
        assertTrue(filled.isNotEmpty())
    }

    @Test
    fun soundFromBeforeTheFirstPictureHasNoPlace() {
        assertFalse(silence.fillTo(1_000_000))
        silence.begin(16_000_000)
        assertFalse(silence.fillTo(1_472_000))
        assertTrue(silence.fillTo(16_000_000))
        assertTrue(filled.isEmpty())
    }
}
