package com.bitchat.android.features.video

import org.junit.Assert.assertEquals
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
    private val timeline = LiveAudioTimeline { samples, count, ptsUs -> pieces += Piece(samples[0] != 0.toShort(), count, ptsUs) }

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
            pieces.clear()
            val fresh = LiveAudioTimeline { _, count, ptsUs -> pieces += Piece(false, count, ptsUs) }
            fresh.write(chunk(0))
            fresh.write(chunk(pauseMs))
            assertTrue("$pauseMs ms", pieces.sumOf { it.count } <= 8 * FRAME)
            assertEquals(pauseMs, pieces.last().ptsUs / 1_000L)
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
        speak(30_000, 30_060)
        speak(30_100, 30_200)
        assertEquals(listOf(0L to 100L, 30_000L to 30_200L), sound())
    }

    // Filling

    private var nowMs = 5_000L
    private val filled = ArrayList<Long>()
    private val silence = AacSilence({ nowMs }) { _, ptsUs -> filled += ptsUs }

    @Test
    fun aHoleIsFilledFrameByFrame() {
        silence.begin(0)
        silence.onSound(0)
        silence.fillTo(5 * AacSilence.FRAME_US)
        assertEquals((1L..4L).map { it * AacSilence.FRAME_US }, filled)
    }

    @Test
    fun framesThatFollowEachOtherNeedNoSilence() {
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
        silence.fillTo(0xFFFF_FFFFL * 1_000)
        silence.fillTo(HOUR_MS * 1_000)
        assertTrue(filled.isEmpty())
        silence.fillTo(1_000_000)
        assertTrue(filled.isNotEmpty())
    }
}
