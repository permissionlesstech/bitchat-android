package com.bitchat.android.ui.media

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/** The phone's voice notes, from the row's button down to the system's player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceNoteHeadphonesRobolectricTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val note = "/synthetic/note.m4a"

    @After
    fun tearDown() = VoiceNotePlayback.setInstanceForTest(null)

    @Test
    fun `a note does not go on out loud when the headphones are unplugged`() {
        val players = mutableListOf<MediaPlayer>()
        ShadowMediaPlayer.setCreateListener { player, _ -> players += player }
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(note), ShadowMediaPlayer.MediaInfo(1_000, 0)
        )
        VoiceNotePlayback.setInstanceForTest(null)
        val playback = VoiceNotePlayback.getInstance(application)
        playback.toggle(note)
        // The note is opened on an I/O thread.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (players.none { it.isPlaying } && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue(players.single().isPlaying)

        application.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(playback.playing)
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(players.single()).state)
    }
}
