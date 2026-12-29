package com.bitchat.watch.ui

import android.os.SystemClock
import com.bitchat.android.features.voice.LiveVoiceTarget

/**
 * Keeps the first moments of a burst back, so that a tap on the microphone is never heard by
 * others. What was kept goes out in order with the first packet after [HOLD_BACK_MS]; a burst that
 * ends before that leaves nothing behind. Called from the one thread that sends the burst.
 */
internal class TapSafeLiveTarget(
    private val target: LiveVoiceTarget,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : LiveVoiceTarget {
    private val startedAt = now()
    private val kept = mutableListOf<ByteArray>()

    override val groupID: ByteArray? get() = target.groupID

    override fun send(packet: ByteArray) {
        kept += packet
        if (now() - startedAt < HOLD_BACK_MS) return
        kept.forEach(target::send)
        kept.clear()
    }

    companion object {
        /** Longer than a tap, and short enough not to be noticed as a delay. */
        const val HOLD_BACK_MS = 300L
    }
}
