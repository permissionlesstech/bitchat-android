package com.bitchat.watch.ui.media

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceNotePlayerRobolectricTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val audio = shadowOf(application.getSystemService(AudioManager::class.java))
    private val note = "/synthetic/note.m4a"
    private val players = mutableListOf<MediaPlayer>()

    @Before
    fun setUp() {
        ShadowMediaPlayer.setCreateListener { player, _ -> players += player }
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(note), ShadowMediaPlayer.MediaInfo(1_000, 0)
        )
    }

    private fun player() = VoiceNotePlayer(application).apply { open(note) }

    @Test
    fun `a note pauses where it is when the headphones go`() {
        val player = player()
        player.toggle()
        assertTrue(player.isPlaying)
        shadowOf(players.single()).setCurrentPosition(400)

        application.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(player.isPlaying)
        assertFalse(players.single().isPlaying)
        assertEquals(400, player.positionMs)

        player.toggle()
        assertTrue(players.single().isPlaying)
        assertEquals(400, player.positionMs)
    }

    @Test
    fun `a note pauses when another one or another app takes over`() {
        val player = player()
        player.toggle()

        audio.lastAudioFocusRequest.listener
            .onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)

        assertFalse(player.isPlaying)
    }

    @Test
    fun `a note that cannot be opened does not take the speaker`() {
        val player = VoiceNotePlayer(application).apply { open("/synthetic/missing.m4a") }

        player.toggle()

        assertFalse(player.isPlaying)
        assertEquals(null, audio.lastAudioFocusRequest)
    }
}
