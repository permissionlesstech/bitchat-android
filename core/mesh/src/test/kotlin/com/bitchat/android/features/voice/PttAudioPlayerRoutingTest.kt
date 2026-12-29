package com.bitchat.android.features.voice

import android.media.AudioAttributes
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PttAudioPlayerRoutingTest {
    @Test
    fun liveVoicePlaysAloudLikeMediaRatherThanThroughTheEarpiece() {
        val attributes = PttAudioPlayer.playbackAttributes()

        // Voice-call usage routes to the earpiece when no headset is attached.
        assertEquals(AudioAttributes.USAGE_MEDIA, attributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, attributes.contentType)
    }

    @Test
    fun livePlayerReportsItFreedTheSpeakerWhetherItPlayedOutOrWasStopped() {
        val playedOut = CountDownLatch(1)
        PttAudioPlayer(onFinished = playedOut::countDown).finishAfterDrain()
        assertTrue(playedOut.await(5, TimeUnit.SECONDS))

        val stopped = CountDownLatch(1)
        PttAudioPlayer(onFinished = stopped::countDown).stop()
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun walkieFilePlayerMissingFileStillResetsLevelAndNotifiesFinished() {
        val latch = CountDownLatch(1)
        val lastLevel = AtomicReference(-1f)
        val completed = AtomicBoolean(true)
        val duration = AtomicLong(-1L)

        WalkieFilePlayer(
            file = File("/nonexistent/voice_0102030405060708.m4a"),
            onLevel = { lastLevel.set(it) },
            onFinished = { ok, ms ->
                completed.set(ok)
                duration.set(ms)
                latch.countDown()
            }
        )

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(0f, lastLevel.get(), 0.0001f)
        assertFalse(completed.get())
        assertEquals(0L, duration.get())
    }
}
