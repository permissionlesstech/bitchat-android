package com.bitchat.watch.ui.media

import android.content.Context
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.features.voice.VoiceSpeaker

/**
 * Plays the voice note of one row. It holds the [VoiceSpeaker] only while it is heard, so starting
 * another note pauses this one, and so does taking off the headphones. Main thread only.
 */
internal class VoiceNotePlayer(private val context: Context) {
    private val player = MediaPlayer()
    private var leaveSpeaker: (() -> Unit)? = null

    var isPlaying by mutableStateOf(false)
        private set

    /** 0 until the note is open, and if it cannot be played. */
    var durationMs by mutableIntStateOf(0)
        private set

    /** Where the note is, or 0 once it was heard to its end. */
    val positionMs: Int
        get() = if (hasEnded) 0 else runCatching { player.currentPosition }.getOrDefault(0)

    private var hasEnded = false

    fun open(path: String) {
        durationMs = runCatching {
            player.setAudioAttributes(VoiceSpeaker.Attributes)
            player.setDataSource(path)
            player.setOnCompletionListener {
                hasEnded = true
                stopped()
            }
            player.prepare()
            player.duration
        }.getOrDefault(0)
    }

    fun toggle() = if (isPlaying) pause() else play()

    private fun play() {
        if (durationMs <= 0) return
        hasEnded = false
        leaveSpeaker = VoiceSpeaker.take(context, onLost = ::pause)
        isPlaying = runCatching { player.start() }.isSuccess
        if (!isPlaying) stopped()
    }

    private fun pause() {
        runCatching { player.pause() }
        stopped()
    }

    private fun stopped() {
        isPlaying = false
        leaveSpeaker?.invoke()
        leaveSpeaker = null
    }

    fun release() {
        stopped()
        player.release()
    }
}
