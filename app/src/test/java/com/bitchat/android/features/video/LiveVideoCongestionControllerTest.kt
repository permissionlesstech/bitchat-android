package com.bitchat.android.features.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVideoCongestionControllerTest {
    @Test
    fun growingQueueBacksOffThenRecoversGradually() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000)
        controller.onBacklog(20, 0)
        assertEquals(48_000, controller.bitrate)
        // Rate-limited: a second high sample inside a second does not compound.
        controller.onBacklog(20, 500)
        assertEquals(48_000, controller.bitrate)
        controller.onBacklog(20, 1_000)
        assertEquals(38_400, controller.bitrate)

        // Calm queue: nothing for two seconds, then one step per second, capped at the preset.
        var now = 2_000L
        controller.onBacklog(0, now)
        assertEquals(38_400, controller.bitrate)
        repeat(20) {
            now += 1_000
            controller.onBacklog(0, now)
        }
        assertEquals(60_000, controller.bitrate)
    }

    @Test
    fun deepQueueSkipsVideoAndResumesWithAKeyframe() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000)
        val deep = controller.onBacklog(80, 0)
        assertTrue(deep.skipVideo)
        assertFalse(deep.requestKeyframe)
        assertTrue(controller.onBacklog(30, 250).skipVideo)
        val drained = controller.onBacklog(2, 500)
        assertFalse(drained.skipVideo)
        assertTrue(drained.requestKeyframe)
        assertFalse(controller.onBacklog(2, 750).requestKeyframe)
        assertEquals(1, controller.skipEpisodes)
    }

    @Test
    fun deepQueueCutsOnceOnEntryThenOncePerSecond() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000)
        controller.onBacklog(80, 0)
        assertEquals(36_000, controller.bitrate)
        // Still deep a quarter second later: the queue has had no time to react to the cut.
        controller.onBacklog(80, 250)
        assertEquals(36_000, controller.bitrate)
        controller.onBacklog(80, 1_000)
        assertEquals(28_800, controller.bitrate)
    }

    @Test
    fun bitrateNeverDropsBelowTheFloor() {
        val controller = LiveVideoCongestionController(maxBitrate = 20_000)
        var now = 0L
        repeat(80) {
            controller.onBacklog(100, now)
            now += 250
        }
        assertEquals(6_000, controller.bitrate)
    }

    @Test
    fun congestionShedsParityAndFpsThenRestoresOnRecovery() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000)
        val first = controller.onBacklog(20, 0)
        assertEquals(0.5, first.parityScale, 0.001)
        assertEquals(1.0, first.fpsScale, 0.001)

        // Below 70 % of the preset, half the pictures at twice the bits each look better.
        val second = controller.onBacklog(20, 1_000)
        assertEquals(0.0, second.parityScale, 0.001)
        assertEquals(0.5, second.fpsScale, 0.001)

        var now = 2_000L
        controller.onBacklog(0, now)
        repeat(8) {
            now += 1_000L
            controller.onBacklog(0, now)
        }
        assertEquals(1.0, controller.parityScale, 0.001)
        assertEquals(1.0, controller.fpsScale, 0.001)
    }

    @Test
    fun watermarkUpdatePreservesAdaptedBitrateFpsAndParity() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, highWater = 12, skipWater = 36)
        controller.onBacklog(20, 0)
        controller.onBacklog(20, 1_000)
        val adaptedBitrate = controller.bitrate
        val adaptedFps = controller.fpsScale
        val adaptedParity = controller.parityScale
        assertTrue(adaptedBitrate < 60_000)
        assertTrue(adaptedFps < 1.0)
        assertEquals(0.0, adaptedParity, 0.001)

        // Updating watermarks on a peer-count/transport budget change must keep adapted state.
        controller.updateWatermarks(highWater = 8, skipWater = 24)
        assertEquals(adaptedBitrate, controller.bitrate)
        assertEquals(adaptedFps, controller.fpsScale, 0.001)
        assertEquals(adaptedParity, controller.parityScale, 0.001)
    }

    @Test
    fun highPresetDefaultFloorBacksDownToBleFriendlyBitrate() {
        val controller = LiveVideoCongestionController(maxBitrate = LiveVideoQuality.HIGH.videoBitrate)
        var now = 0L
        repeat(160) {
            controller.onBacklog(100, now)
            now += 250
        }
        assertEquals(12_000, controller.bitrate)
    }

    @Test
    fun bitrateNeverAsksForMoreThanThePacketRateCarries() {
        val quality = LiveVideoQuality.HIGH
        val controller = LiveVideoCongestionController(
            maxBitrate = quality.videoBitrate,
            initialPacketRate = 48,
            maxPacketRate = 192,
            otherBitrate = quality.audioBitrate,
            parityRatio = quality.fec.parityRatio
        )
        // 48 packets of ~280 bytes a second, less parity and sound, is far below the preset.
        val decision = controller.onBacklog(0, 0)
        assertEquals(48.0, decision.packetRate, 0.001)
        assertTrue("bitrate ${decision.bitrate}", decision.bitrate in 60_000..80_000)
    }

    @Test
    fun viewerDelayBacksOffEvenWhenTheLocalQueueIsEmpty() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, initialPacketRate = 48, maxPacketRate = 192)
        val before = controller.onBacklog(0, 0)
        controller.onFeedback("viewer", queueDelayMs = 500, received = 40, expected = 40, nowMs = 100)
        val after = controller.onBacklog(0, 250)
        assertTrue(after.bitrate < before.bitrate)
        assertTrue(after.packetRate < before.packetRate)
        assertFalse(after.skipVideo)
    }

    @Test
    fun packetRateClimbsOnlyWhileViewersConfirmThePathIsCalm() {
        val silent = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 48, maxPacketRate = 192)
        val confirmed = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 48, maxPacketRate = 192)
        var now = 0L
        repeat(40) {
            if (now % 1_000L == 0L) confirmed.onFeedback("viewer", 20, 40, 40, now)
            silent.onBacklog(0, now)
            confirmed.onBacklog(0, now)
            now += 250
        }
        assertEquals(48.0, silent.packetRate, 0.001)
        assertTrue("rate ${confirmed.packetRate}", confirmed.packetRate > 80.0)
        assertTrue(confirmed.bitrate > silent.bitrate)

        // The viewer goes quiet: the higher rate is no longer vouched for.
        repeat(20) {
            confirmed.onBacklog(0, now)
            now += 250
        }
        assertEquals(48.0, confirmed.packetRate, 0.001)
    }

    @Test
    fun packetRateStopsAtItsCeiling() {
        val controller = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 48, maxPacketRate = 96)
        var now = 0L
        repeat(200) {
            if (now % 1_000L == 0L) controller.onFeedback("viewer", 10, 40, 40, now)
            controller.onBacklog(0, now)
            now += 250
        }
        assertEquals(96.0, controller.packetRate, 0.001)
    }

    @Test
    fun queueThatIsAlreadyDrainingIsNotCutAgain() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, initialPacketRate = 48, maxPacketRate = 192)
        controller.onFeedback("viewer", 900, 40, 40, 0)
        controller.onBacklog(0, 0)
        val afterFirstCut = controller.bitrate
        assertTrue(afterFirstCut < 60_000)

        // The hidden queue empties over the next seconds; cutting on every report on the way
        // down would drive the stream to its floor for nothing.
        controller.onFeedback("viewer", 700, 40, 40, 1_000)
        controller.onBacklog(0, 1_000)
        controller.onFeedback("viewer", 500, 40, 40, 2_000)
        controller.onBacklog(0, 2_000)
        assertEquals(afterFirstCut, controller.bitrate)

        // It stops falling while still high: the rate is still too much.
        controller.onFeedback("viewer", 500, 40, 40, 3_000)
        controller.onBacklog(0, 3_000)
        controller.onFeedback("viewer", 500, 40, 40, 4_000)
        controller.onBacklog(0, 4_000)
        assertTrue(controller.bitrate < afterFirstCut)
    }

    @Test
    fun severeViewerDelaySkipsVideoUntilTheQueueDrains() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, initialPacketRate = 48, maxPacketRate = 192)
        controller.onFeedback("viewer", 2_000, 40, 40, 0)
        assertTrue(controller.onBacklog(0, 0).skipVideo)
        controller.onFeedback("viewer", 600, 40, 40, 1_000)
        assertTrue(controller.onBacklog(0, 1_000).skipVideo)
        controller.onFeedback("viewer", 40, 40, 40, 2_000)
        val drained = controller.onBacklog(0, 2_000)
        assertFalse(drained.skipVideo)
        assertTrue(drained.requestKeyframe)
    }

    @Test
    fun slowestViewerDecides() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, initialPacketRate = 48, maxPacketRate = 192)
        controller.onFeedback("near", 20, 40, 40, 0)
        controller.onFeedback("far", 600, 40, 40, 100)
        controller.onFeedback("near", 20, 40, 40, 200)
        controller.onBacklog(0, 250)
        assertEquals(600, controller.reportedDelayMs)
        assertTrue(controller.bitrate < 60_000)
    }

    @Test
    fun reportedLossKeepsParityWhileBackingOff() {
        val controller = LiveVideoCongestionController(maxBitrate = 60_000, initialPacketRate = 48, maxPacketRate = 192)
        controller.onFeedback("viewer", 400, received = 90, expected = 100, nowMs = 0)
        val decision = controller.onBacklog(0, 0)
        assertTrue(decision.bitrate < 60_000)
        assertEquals(1.0, decision.parityScale, 0.001)
    }

    @Test
    fun queueAtTheViewerDropsThePacketRateBelowWhatTheViewerReceived() {
        val controller = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 150, maxPacketRate = 200)
        // The path carries 60 packets a second; the sender offers 150, and a queue stands.
        controller.onFeedback("viewer", 50, received = 60, expected = 60, nowMs = 0)
        controller.onBacklog(0, 0)
        controller.onFeedback("viewer", 500, received = 60, expected = 150, nowMs = 1_000)
        val decision = controller.onBacklog(0, 1_000)
        // Not 150 x 0.8 = 120, which would keep the queue growing, but under the 60 that arrive.
        assertEquals(75.0, decision.packetRate, 0.01)
        controller.onFeedback("viewer", 500, received = 60, expected = 75, nowMs = 2_000)
        assertEquals(51.0, controller.onBacklog(0, 2_000).packetRate, 0.01)
    }

    @Test
    fun deliveredRateNeverMoreThanHalvesThePacketRateAtOnce() {
        val controller = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 100, maxPacketRate = 200)
        controller.onFeedback("behind-a-relay", 50, received = 10, expected = 100, nowMs = 0)
        controller.onBacklog(0, 0)
        controller.onFeedback("behind-a-relay", 500, received = 10, expected = 100, nowMs = 1_000)
        assertEquals(50.0, controller.onBacklog(0, 1_000).packetRate, 0.01)
    }

    @Test
    fun packetRateDoesNotClimbWhileTheStreamLeavesItUnused() {
        val controller = LiveVideoCongestionController(maxBitrate = 18_000, initialPacketRate = 48, maxPacketRate = 192)
        for (now in 0L..10_000L step 250L) {
            if (now % 1_000L == 0L) controller.onFeedback("viewer", 10, 16, 16, now)
            // A small stream: 16 packets a second of the 48 it may send.
            controller.onBacklog(0, now, sentPacketRate = 16.0)
        }
        assertEquals(48.0, controller.packetRate, 0.01)
        // Once it sends close to its rate, the rate climbs.
        for (now in 10_250L..14_000L step 250L) {
            if (now % 1_000L == 0L) controller.onFeedback("viewer", 10, 45, 45, now)
            controller.onBacklog(0, now, sentPacketRate = 45.0)
        }
        assertTrue(controller.packetRate > 48.0)
    }

    @Test
    fun packetRateStopsClimbingOnceAQueueStartsToShow() {
        val controller = LiveVideoCongestionController(maxBitrate = 360_000, initialPacketRate = 48, maxPacketRate = 192)
        for (now in 0L..6_000L step 250L) {
            if (now % 1_000L == 0L) controller.onFeedback("viewer", 90, 48, 48, now)
            controller.onBacklog(0, now)
        }
        // 90 ms is not yet a reason to back off, and no longer a reason to send more.
        assertEquals(48.0, controller.packetRate, 0.01)
        assertEquals(1.0, controller.parityScale, 0.0)
    }

    @Test
    fun lossWithoutAQueueAddsParityAtOnceAndTakesItBackSlowly() {
        val controller = LiveVideoCongestionController(maxBitrate = 18_000, initialPacketRate = 48, maxPacketRate = 192)
        controller.onFeedback("viewer", 20, received = 95, expected = 100, nowMs = 0)
        assertEquals(1.75, controller.onBacklog(0, 0).parityScale, 0.001)
        // Heavier loss, more parity, up to the limit.
        controller.onFeedback("viewer", 20, received = 70, expected = 100, nowMs = 1_000)
        assertEquals(LiveVideoFecPolicy.MAX_PARITY_SCALE, controller.onBacklog(0, 1_000).parityScale, 0.001)
        // The loss stops: parity comes down a step every three seconds, not all at once.
        var now = 1_000L
        repeat(3) {
            now += 1_000
            controller.onFeedback("viewer", 20, 100, 100, now)
            controller.onBacklog(0, now)
        }
        assertEquals(2.25, controller.parityScale, 0.001)
        repeat(30) {
            now += 1_000
            controller.onFeedback("viewer", 20, 100, 100, now)
            controller.onBacklog(0, now)
        }
        assertEquals(1.0, controller.parityScale, 0.001)
    }

    @Test
    fun lossBehindAQueueDoesNotAddParity() {
        val controller = LiveVideoCongestionController(maxBitrate = 18_000, initialPacketRate = 48, maxPacketRate = 192)
        // Packets dropped because the path is full: more packets would make it worse.
        controller.onFeedback("viewer", 600, received = 80, expected = 100, nowMs = 0)
        assertEquals(1.0, controller.onBacklog(0, 0).parityScale, 0.001)
    }
}
