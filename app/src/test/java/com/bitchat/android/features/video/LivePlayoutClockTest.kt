package com.bitchat.android.features.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlayoutClockTest {
    @Test
    fun nothingIsDueBeforeTheFirstUnit() {
        val clock = LivePlayoutClock(delayMs = 500)
        assertNull(clock.dueMs(0))
        assertNull(clock.ptsDueAt(1_000))
    }

    @Test
    fun unitsAreDueADelayAfterTheFastestTrip() {
        val clock = LivePlayoutClock(delayMs = 500)
        clock.observe(ptsMs = 0, arrivalMs = 10_080)
        clock.observe(ptsMs = 100, arrivalMs = 10_130) // the fastest trip: 10 030
        clock.observe(ptsMs = 200, arrivalMs = 10_400) // a slow packet does not move the clock
        assertEquals(10_030L + 300 + 500, clock.dueMs(300))
        assertEquals(300L, clock.ptsDueAt(10_830))
    }

    @Test
    fun evenSpacingAtTheSenderIsEvenSpacingAtTheViewerWhateverTheJitter() {
        val clock = LivePlayoutClock(delayMs = 400)
        val jitter = longArrayOf(40, 5, 120, 0, 75, 30, 200, 10)
        val due = jitter.mapIndexed { index, late ->
            clock.observe(ptsMs = index * 125L, arrivalMs = 50_000 + index * 125L + late)
            index
        }.map { clock.dueMs(it * 125L)!! }
        assertTrue(due.zipWithNext().all { (a, b) -> b - a == 125L })
    }

    @Test
    fun clockFollowsAPathThatGotSlowerForGood() {
        val clock = LivePlayoutClock(delayMs = 400, windowMs = 1_000)
        clock.observe(0, 1_000)
        // From now on every packet takes 300 ms longer.
        var pts = 100L
        while (pts <= 3_000L) {
            clock.observe(pts, 1_000 + pts + 300)
            pts += 100
        }
        assertEquals(1_300L + 3_100 + 400, clock.dueMs(3_100))
    }

    @Test
    fun repairWindowSetsTheDelay() {
        val clock = LivePlayoutClock()
        clock.delayMs = 600
        clock.observe(0, 2_000)
        assertEquals(2_600L, clock.dueMs(0))
    }

    @Test
    fun queueDelayIsHowMuchLaterThanTheFastestPacketsTheseArrived() {
        val estimator = LiveQueueDelayEstimator()
        // The two clocks are an hour apart; only the change counts.
        val skew = 3_600_000L
        estimator.onPacket(sentMs = 0, arrivalMs = skew + 20)
        estimator.onPacket(sentMs = 100, arrivalMs = skew + 125)
        assertEquals(0, estimator.takeDelayMs())
        // A queue builds: every packet of the interval is at least 400 ms later than before.
        estimator.onPacket(sentMs = 1_000, arrivalMs = skew + 1_480)
        estimator.onPacket(sentMs = 1_100, arrivalMs = skew + 1_520)
        assertEquals(400, estimator.peekDelayMs())
        assertEquals(400, estimator.takeDelayMs())
        assertNull(estimator.takeDelayMs())
    }

    @Test
    fun growingQueueIsReportedAsLongAsItIsNow() {
        val estimator = LiveQueueDelayEstimator()
        estimator.onPacket(0, 20)
        estimator.takeDelayMs()
        // Over one second the queue grows from 100 ms to 600 ms.
        for (step in 0..10) {
            val sent = 1_000L + step * 100
            estimator.onPacket(sent, sent + 20 + 100 + step * 50)
        }
        // The fastest of the last 300 ms, not the fastest of the whole second.
        assertEquals(500, estimator.takeDelayMs())
    }

    @Test
    fun oneSlowPacketAmongFastOnesIsNotAQueue() {
        val estimator = LiveQueueDelayEstimator()
        estimator.onPacket(0, 20)
        estimator.takeDelayMs()
        estimator.onPacket(1_000, 1_900)
        estimator.onPacket(1_100, 1_125)
        assertEquals(5, estimator.takeDelayMs())
    }

    @Test
    fun gateOpensForSpeechAndClosesAfterItsTail() {
        val gate = LiveAudioGate(hangoverFrames = 5, openingFrames = 3)
        // A quiet room, well past the opening frames.
        repeat(50) { gate.pass(40.0) }
        assertFalse(gate.pass(40.0))
        assertTrue(gate.pass(2_000.0))
        // The tail keeps word endings; then it closes again.
        repeat(5) { assertTrue(gate.pass(40.0)) }
        assertFalse(gate.pass(40.0))
    }

    @Test
    fun gatePassesTheOpeningWhateverItHears() {
        val gate = LiveAudioGate(hangoverFrames = 5, openingFrames = 10)
        repeat(10) { assertTrue(gate.pass(0.0)) }
    }

    @Test
    fun gateTreatsASteadyHumAsBackgroundButNotLoudSound() {
        val hum = LiveAudioGate(hangoverFrames = 5, openingFrames = 3)
        repeat(100) { hum.pass(300.0) }
        assertFalse(hum.pass(300.0))
        // Sound this loud is never background, however steady.
        val loud = LiveAudioGate(hangoverFrames = 5, openingFrames = 3)
        repeat(100) { loud.pass(6_000.0) }
        assertTrue(loud.pass(6_000.0))
    }

    @Test
    fun opusPacketLengthComesFromItsFirstByte() {
        // Config 9 (SILK wideband 20 ms), one frame.
        assertEquals(20_000L, OpusPackets.durationUs(byteArrayOf((9 shl 3).toByte(), 0)))
        // Config 11 (SILK wideband 60 ms), one frame.
        assertEquals(60_000L, OpusPackets.durationUs(byteArrayOf((11 shl 3).toByte(), 0)))
        // Config 9, two frames.
        assertEquals(40_000L, OpusPackets.durationUs(byteArrayOf(((9 shl 3) or 1).toByte(), 0)))
        // Config 31 (CELT 20 ms), three frames by count byte.
        assertEquals(60_000L, OpusPackets.durationUs(byteArrayOf(((31 shl 3) or 3).toByte(), 3)))
        assertEquals(0L, OpusPackets.durationUs(ByteArray(0)))
    }
}
