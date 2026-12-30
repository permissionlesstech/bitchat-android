package com.bitchat.android.features.voice

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Plays live bursts as they arrive. Only the newest one is heard, and it holds the speaker until it
 * has played out its buffered audio. Guarded by [lock].
 */
internal class LiveBurstPlayer(
    private val lock: Any,
    private val level: MutableStateFlow<Float>,
    private val createPlayer: (onLevel: (Float) -> Unit, onFinished: () -> Unit) -> LivePlaybackHandle,
    private val onPlayedOut: () -> Unit
) {
    @Volatile private var activePlayer: LivePlaybackHandle? = null

    val isBusy: Boolean get() = activePlayer != null

    /** Cuts off the burst playing now and gives the speaker to a new one. */
    fun takeOver(): LivePlaybackHandle {
        activePlayer?.stop()
        lateinit var created: LivePlaybackHandle
        // Only the newest player may drive the level; a superseded one finishing late
        // must not zero the meter under the voice now playing.
        val onLevel: (Float) -> Unit = { value ->
            if (activePlayer === created) level.value = value
        }
        val onFinished: () -> Unit = {
            synchronized(lock) {
                if (activePlayer === created) {
                    activePlayer = null
                    onPlayedOut()
                }
            }
        }
        created = createPlayer(onLevel, onFinished)
        return created.also { activePlayer = it }
    }

    fun stop() {
        activePlayer?.stop()
        activePlayer = null
    }
}
