package com.bitchat.android.features.voice

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class)
class VoiceSpeakerRobolectricTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val audio = shadowOf(application.getSystemService(AudioManager::class.java))
    private var losses = 0

    private fun removeHeadphones() {
        application.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the speaker is lost when the headphones go`() {
        VoiceSpeaker.take(application) { losses++ }

        removeHeadphones()

        assertEquals(1, losses)
    }

    @Test
    fun `the speaker is lost when another sound takes over`() {
        VoiceSpeaker.take(application) { losses++ }

        audio.lastAudioFocusRequest.listener
            .onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        assertEquals(1, losses)
    }

    @Test
    fun `nothing is heard of it after letting go`() {
        VoiceSpeaker.take(application) { losses++ }()

        removeHeadphones()

        assertEquals(0, losses)
        assertNotNull(audio.lastAbandonedAudioFocusRequest)
    }
}
