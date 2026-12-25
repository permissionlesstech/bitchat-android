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
    fun bitrateNeverDropsBelowTheFloor() {
        val controller = LiveVideoCongestionController(maxBitrate = 20_000)
        var now = 0L
        repeat(30) {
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
        assertEquals(0.75, first.fpsScale, 0.001)

        val second = controller.onBacklog(20, 1_000)
        assertEquals(0.0, second.parityScale, 0.001)
        assertEquals(0.5, second.fpsScale, 0.001)

        var now = 2_000L
        controller.onBacklog(0, now)
        repeat(6) {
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
        repeat(30) {
            controller.onBacklog(100, now)
            now += 250
        }
        assertEquals(12_000, controller.bitrate)
    }
}
