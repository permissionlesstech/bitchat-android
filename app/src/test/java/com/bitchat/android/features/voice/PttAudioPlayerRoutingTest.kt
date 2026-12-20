package com.bitchat.android.features.voice

import android.media.AudioAttributes
import org.junit.Assert.assertEquals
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
}
