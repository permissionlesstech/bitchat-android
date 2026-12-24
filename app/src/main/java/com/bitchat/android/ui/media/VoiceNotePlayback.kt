package com.bitchat.android.ui.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.features.voice.LiveVoiceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One voice note, open and ready to be heard. [MediaPlayer] in the app; a fake in tests. */
internal interface VoiceNoteSound {
    val positionMs: Int
    val durationMs: Int

    /** Completes at the end of the note, or with the error that cut it short. */
    val ended: Deferred<Unit>
    fun start()
    fun seekTo(positionMs: Int)
    fun release()
}

/** The phone's speaker, shared with every other app. */
internal fun interface VoiceNoteSpeaker {
    /** Asks other apps to be quiet. [onLost] runs when one of them takes the speaker back. */
    fun take(onLost: () -> Unit): () -> Unit
}

/**
 * Plays voice notes, one at a time.
 *
 * It belongs to no row of the conversation: a note keeps playing while its row is scrolled away,
 * and starting another one stops it. A stopped note remembers where it was. Used from the main
 * thread only.
 */
class VoiceNotePlayback internal constructor(
    private val scope: CoroutineScope,
    private val speaker: VoiceNoteSpeaker,
    private val open: suspend (path: String) -> VoiceNoteSound,
) {
    /** The note that is playing, by its file. */
    var playing: String? by mutableStateOf(null)
        private set

    private val positions = mutableStateMapOf<String, Float>()
    private val unplayable = mutableStateMapOf<String, Unit>()
    private var job: Job? = null
    private var sound: VoiceNoteSound? = null

    /** How much of the note at [path] has been heard, 0..1. */
    fun position(path: String): Float = positions[path] ?: 0f

    fun isUnplayable(path: String): Boolean = path in unplayable

    /** Gives notes that failed another chance, since the fault may have been the media service's. */
    fun retryUnplayable() = unplayable.clear()

    fun toggle(path: String) = if (playing == path) pause() else play(path)

    fun play(path: String) {
        if (playing == path) return
        val previous = job
        playing = path
        job = scope.launch {
            // The other note lets go of the speaker before this one asks for it.
            previous?.cancelAndJoin()
            playToEnd(path)
        }
    }

    /** Moves the note at [path] to [fraction] of its length, whether or not it is playing. */
    fun seek(path: String, fraction: Float) {
        positions[path] = fraction.coerceIn(0f, 1f)
        if (playing != path) return
        // A player that has just failed refuses to be moved; its error is on the way.
        runCatching { sound?.let { it.seekTo((position(path) * it.durationMs).toInt()) } }
    }

    fun pause() {
        job?.cancel()
        playing = null
    }

    /** The note at [path] is gone from the conversation. */
    fun forget(path: String) {
        if (playing == path) pause()
        positions.remove(path)
        unplayable.remove(path)
    }

    private suspend fun playToEnd(path: String) {
        var opened: VoiceNoteSound? = null
        var leaveSpeaker: (() -> Unit)? = null
        try {
            // A cancelled withContext throws away its result, and an open player with it.
            withContext(NonCancellable) { opened = open(path) }
            val current = checkNotNull(opened)
            currentCoroutineContext().ensureActive()
            sound = current
            leaveSpeaker = speaker.take(onLost = { if (playing == path) pause() })
            if (position(path) > 0f) current.seekTo((position(path) * current.durationMs).toInt())
            current.start()
            while (!current.ended.isCompleted) {
                positions[path] = current.positionMs.toFloat() / current.durationMs.coerceAtLeast(1)
                withTimeoutOrNull(PositionStepMs) { current.ended.join() }
            }
            current.ended.await()
            positions.remove(path)
            playing = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Opening is not interrupted, so it can also fail for a note that was already stopped.
            currentCoroutineContext().ensureActive()
            positions.remove(path)
            unplayable[path] = Unit
            playing = null
        } finally {
            if (sound === opened) sound = null
            runCatching { opened?.release() }
            leaveSpeaker?.invoke()
        }
    }

    companion object {
        private const val PositionStepMs = 100L

        @Volatile private var instance: VoiceNotePlayback? = null

        fun getInstance(context: Context): VoiceNotePlayback = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        @VisibleForTesting
        internal fun setInstanceForTest(playback: VoiceNotePlayback?) {
            instance = playback
        }

        private fun create(context: Context): VoiceNotePlayback {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val playback = VoiceNotePlayback(scope, systemSpeaker(context), ::openMediaPlayer)
            // Someone talking live on the walkie-talkie is not talked over.
            scope.launch {
                LiveVoiceManager.getInstance(context).playbackLevel.collect { if (it > 0f) playback.pause() }
            }
            return playback
        }
    }
}

private val SpeechAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

private fun systemSpeaker(context: Context) = VoiceNoteSpeaker { onLost ->
    val audio = context.getSystemService(AudioManager::class.java)
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(SpeechAttributes)
        .setOnAudioFocusChangeListener { change -> if (change < 0) onLost() }
        .build()
    audio?.requestAudioFocus(request)
    ({ audio?.abandonAudioFocusRequest(request) })
}

/** Opening a file is a call into the media server, so it stays off the main thread. */
private suspend fun openMediaPlayer(path: String): VoiceNoteSound = withContext(Dispatchers.IO) {
    val player = MediaPlayer()
    val end = CompletableDeferred<Unit>()
    try {
        player.setAudioAttributes(SpeechAttributes)
        player.setDataSource(path)
        // Made off a looper thread, the player reports back on the main one.
        player.setOnCompletionListener { end.complete(Unit) }
        player.setOnErrorListener { _, what, extra ->
            end.completeExceptionally(IllegalStateException("Voice note playback failed: $what/$extra"))
            true
        }
        player.prepare()
    } catch (error: Exception) {
        player.release()
        throw error
    }
    object : VoiceNoteSound {
        override val positionMs get() = player.currentPosition
        override val durationMs get() = player.duration
        override val ended = end
        override fun start() = player.start()
        override fun seekTo(positionMs: Int) = player.seekTo(positionMs)
        override fun release() = player.release()
    }
}
