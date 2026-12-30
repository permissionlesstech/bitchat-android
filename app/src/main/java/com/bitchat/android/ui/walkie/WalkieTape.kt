package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.exp

/** After the last sound the tape keeps scrolling this long, so it drains off screen, then rests. */
private const val RIVER_DRAIN_MS = 30_000L

/** Roughly how long a sound stays visible on the tape before it scrolls off the left edge. */
private const val RIVER_VISIBLE_MS = 12_000L

/** A discarded take shows as a grey ghost this long, then fades away over [GHOST_FADE_MS]. */
private const val GHOST_HOLD_MS = 900L
private const val GHOST_FADE_MS = 700

/** Level smoothing for the tape: quick to rise with a syllable, slower to fall after it. */
private const val ATTACK_MS = 30f
private const val RELEASE_MS = 140f

/** Each of your takes is its own voice on the tape, so a discarded one can fade on its own. */
private const val TAKE_VOICE_PREFIX = "self:"

/**
 * What the shared waveform is drawn from: one strip per channel, recorded only while it is tuned,
 * how each voice on it looks, and the fate of your own takes.
 */
internal class WalkieTape(private val scope: CoroutineScope) {
    private val rivers = HashMap<String, WalkieRiverBuffer>()
    private val riverStyles = HashMap<String, RiverVoiceStyle>()

    /** Thrown-away takes: grey ghosts fading out (1 to 0), then wiped from the tape. */
    private val ghosts = mutableStateMapOf<String, Float>()

    /** Takes with nothing to show for them: they fade as they are, then are wiped as well. */
    private val fading = mutableStateMapOf<String, Float>()

    /** The take on air now, or the last one until its outcome arrives. Not observable. */
    var currentTake: String? = null
        private set

    /** The frame the tape was last moved up to. */
    var frameMs by mutableLongStateOf(0L)
        private set

    fun riverOf(channelKey: String): WalkieRiverBuffer = rivers.getOrPut(channelKey) { WalkieRiverBuffer() }

    fun startTake(startedAtMs: Long) {
        currentTake = TAKE_VOICE_PREFIX + startedAtMs
    }

    /** Forgets the current take and returns it, so its outcome can be drawn onto the tape. */
    fun finishTake(): String? {
        val finished = currentTake
        currentTake = null
        return finished
    }

    fun discardTake(voice: String) {
        if (voice in ghosts) return
        ghosts[voice] = 1f
        scope.launch {
            delay(GHOST_HOLD_MS)
            animate(1f, 0f, animationSpec = tween(GHOST_FADE_MS)) { value, _ -> ghosts[voice] = value }
            wipe(voice)
            ghosts.remove(voice)
        }
    }

    fun eraseTake(voice: String) {
        if (voice in ghosts || voice in fading) return
        fading[voice] = 1f
        scope.launch {
            animate(1f, 0f, animationSpec = tween(BitchatMotion.STANDARD_MS)) { value, _ -> fading[voice] = value }
            wipe(voice)
            fading.remove(voice)
        }
    }

    private fun wipe(voice: String) {
        rivers.values.forEach { it.erase(it.voiceId(voice)) }
    }

    fun setStyle(voice: String, style: RiverVoiceStyle) {
        riverStyles[voice] = style
    }

    fun styleOf(voice: String, ghostColor: Color, youLabel: String): RiverVoiceStyle? {
        val fade = ghosts[voice]
        return if (fade != null) {
            RiverVoiceStyle(ghostColor, youLabel, ghost = true, alpha = fade)
        } else {
            riverStyles[voice]?.let { style -> fading[voice]?.let { style.copy(alpha = it) } ?: style }
        }
    }

    /** True while anything heard on [river] is still on screen. */
    fun isShowing(river: WalkieRiverBuffer): Boolean = !river.isQuiet(frameMs, RIVER_VISIBLE_MS)

    /**
     * Moves [river] along frame by frame, drawing your voice and the peer's while they are on (null
     * when silent). Unless it is [active], it rests once the last sound has drained off screen.
     */
    suspend fun record(
        river: WalkieRiverBuffer,
        active: Boolean,
        ownVoice: () -> String?,
        ownLevel: () -> Float,
        peerVoice: () -> String?,
        peerLevel: () -> Float
    ) {
        var self = 0f
        var peer = 0f
        var last = 0L
        var lastSelf: String? = null
        var lastVoice: String? = null
        while (currentCoroutineContext().isActive) {
            val now = withFrameMillis { it }
            val dt = if (last == 0L) 16f else (now - last).coerceIn(1L, 100L).toFloat()
            val selfVoice = ownVoice()
            val voice = peerVoice()
            self = smoothLevel(self, if (selfVoice != null) ownLevel() else 0f, dt)
            peer = smoothLevel(peer, if (voice != null) peerLevel() else 0f, dt)
            // A voice that was already on at the last frame covers every column since then.
            if (selfVoice != null) {
                val id = river.voiceId(selfVoice)
                if (selfVoice == lastSelf && last != 0L) river.recordSpan(last, now, id, self) else river.record(now, id, self)
            }
            if (voice != null) {
                val id = river.voiceId(voice)
                if (voice == lastVoice && last != 0L) river.recordSpan(last, now, id, peer) else river.record(now, id, peer)
            }
            river.advance(now)
            lastSelf = selfVoice
            lastVoice = voice
            last = now
            frameMs = now
            if (!active && river.isQuiet(now, RIVER_DRAIN_MS)) break
        }
    }

    private fun smoothLevel(current: Float, target: Float, dtMs: Float): Float {
        val tau = if (target > current) ATTACK_MS else RELEASE_MS
        return current + (target - current) * (1f - exp(-dtMs / tau))
    }
}
