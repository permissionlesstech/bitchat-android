package com.bitchat.android.features.video

import android.os.SystemClock

/**
 * Fills the holes in a recording's AAC track with silent frames.
 *
 * Players take the sound for their clock and play a track's frames back to back, so where frames
 * are missing they skip the pictures ahead to the next sound. A sender leaves out sound that
 * nobody would hear, and sound gets lost on the way, so a live stream is full of such holes.
 *
 * Time stamps are the sender's word, and a false one must not cost storage. So a recording is
 * filled no further than time went by here, plus [MAX_AHEAD_MS]. Sound beyond that has no place.
 */
internal class AacSilence(
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val write: (frame: ByteArray, ptsUs: Long) -> Unit
) {
    companion object {
        const val FRAME_US = AacEncoder.SAMPLES_PER_FRAME * 1_000_000L / AacEncoder.SAMPLE_RATE
        /** How far a stream may run ahead of this clock, as when its first packets came late. */
        const val MAX_AHEAD_MS = 30_000L
        /** One AAC-LC mono frame without any sound: a zero spectrum, the same at every bitrate. */
        private val FRAME = byteArrayOf(0x00, 0xC8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())
    }

    private var startUs = 0L
    private var startedMs = -1L
    private var endUs = 0L

    /** The recording begins at [ptsUs], with or without sound. Only the first call counts. */
    fun begin(ptsUs: Long) {
        if (startedMs >= 0) return
        startedMs = nowMs()
        startUs = ptsUs
        endUs = ptsUs
    }

    /**
     * Fills up to [ptsUs], to the nearest frame. False when sound at [ptsUs] has no place in the
     * recording: it is from before the first picture, or from a time that cannot have come yet.
     */
    fun fillTo(ptsUs: Long): Boolean {
        if (startedMs < 0 || ptsUs < startUs) return false
        if (ptsUs - startUs > (nowMs() - startedMs + MAX_AHEAD_MS) * 1_000L) return false
        while (ptsUs - endUs >= FRAME_US / 2) {
            write(FRAME, endUs)
            endUs += FRAME_US
        }
        return true
    }

    /** A frame of the stream's own sound was written at [ptsUs]. */
    fun onSound(ptsUs: Long) {
        endUs = maxOf(endUs, ptsUs + FRAME_US)
    }
}
