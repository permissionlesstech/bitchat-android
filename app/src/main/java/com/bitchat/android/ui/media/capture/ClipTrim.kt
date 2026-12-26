package com.bitchat.android.ui.media.capture

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** What a finger on the timeline can hold. */
internal enum class ClipGrip { START, END, PLAYHEAD }

/** The part of a recorded clip that is kept, and where in it the playback is. */
@Stable
internal class ClipTrim(durationMs: Long) {
    val durationMs = durationMs.coerceAtLeast(1L)

    /** The ends cannot get closer than this. */
    val shortestMs = MIN_LENGTH_MS.coerceAtMost(this.durationMs)

    var startMs by mutableLongStateOf(0L)
        private set
    var endMs by mutableLongStateOf(this.durationMs)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set

    /** Whether the user wants it to play; it rests while something is [held]. */
    var playing by mutableStateOf(false)
        private set
    var held by mutableStateOf<ClipGrip?>(null)
        private set

    /** Counts what was moved by hand, which the player has to follow even while it plays. */
    var moves by mutableIntStateOf(0)
        private set

    val lengthMs: Long get() = endMs - startMs
    val isWhole: Boolean get() = startMs == 0L && endMs == durationMs

    fun hold(grip: ClipGrip) {
        held = grip
    }

    /** Lets go. After the end was moved, playback begins at the start instead of being over at once. */
    fun release() {
        if (held == ClipGrip.END) positionMs = startMs
        held = null
    }

    /**
     * Moves [grip] to [ms], or as far as it goes. The picture follows it. True when it was stopped by
     * the end of the clip or by the other grip.
     */
    fun move(grip: ClipGrip, ms: Long): Boolean {
        val allowed = when (grip) {
            ClipGrip.START -> 0L..endMs - shortestMs
            ClipGrip.END -> startMs + shortestMs..durationMs
            ClipGrip.PLAYHEAD -> startMs..endMs
        }
        val to = ms.coerceIn(allowed)
        when (grip) {
            ClipGrip.START -> startMs = to
            ClipGrip.END -> endMs = to
            ClipGrip.PLAYHEAD -> Unit
        }
        positionMs = to
        moves++
        return to == allowed.first || to == allowed.last
    }

    fun togglePlaying() {
        playing = !playing
        if (playing && positionMs >= endMs - END_TOLERANCE_MS) positionMs = startMs
    }

    fun pause() {
        playing = false
    }

    /** The player got to [ms]. False once that is past the end, from where it goes back to the start. */
    fun playedTo(ms: Long): Boolean {
        val goesOn = ms < endMs
        positionMs = if (goesOn) ms.coerceAtLeast(startMs) else startMs
        return goesOn
    }

    companion object {
        const val MIN_LENGTH_MS = 1_000L
        private const val END_TOLERANCE_MS = 60L
    }
}

/** Where things are on a timeline [width] wide, with a grip of [gripWidth] outside either end. */
internal class ClipTimelineScale(private val width: Float, private val gripWidth: Float, private val durationMs: Long) {
    private val track = (width - 2 * gripWidth).coerceAtLeast(1f)

    fun x(ms: Long): Float = gripWidth + track * ms / durationMs

    fun ms(x: Float): Long = ((x - gripWidth) / track * durationMs).toLong()

    /** What a finger landing at [x] takes hold of: a grip within [reach] of it, or else the playhead. */
    fun gripAt(x: Float, startMs: Long, endMs: Long, reach: Float): ClipGrip {
        val toStart = abs(x - (x(startMs) - gripWidth / 2))
        val toEnd = abs(x - (x(endMs) + gripWidth / 2))
        return when {
            minOf(toStart, toEnd) > reach -> ClipGrip.PLAYHEAD
            toStart <= toEnd -> ClipGrip.START
            else -> ClipGrip.END
        }
    }
}

internal const val CLIP_FRAME_COUNT = 10

/** Hands over [CLIP_FRAME_COUNT] pictures spread evenly over the clip, one by one as they are read. */
internal suspend fun loadClipFrames(path: String, durationMs: Long, onFrame: (ImageBitmap) -> Unit) {
    withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            for (index in 0 until CLIP_FRAME_COUNT) {
                ensureActive()
                val atUs = durationMs * 1_000L * index / CLIP_FRAME_COUNT
                val frame: Bitmap = retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                withContext(Dispatchers.Main) { onFrame(frame.asImageBitmap()) }
            }
        } catch (_: RuntimeException) {
            // The clip still plays and can be cut without its pictures on the timeline.
        } finally {
            runCatching { retriever.release() }
        }
    }
}

/** How long the clip at [path] is, or null when it cannot be read. */
internal fun readClipDurationMs(path: String): Long? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }
    } catch (_: RuntimeException) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}
