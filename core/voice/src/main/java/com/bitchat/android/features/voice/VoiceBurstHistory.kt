package com.bitchat.android.features.voice

import java.io.File
import java.util.Date

private const val FINISHED_TTL_MS = 10 * 60 * 1_000L

/** A burst that is over, kept for the finalized note that may still replace its row. */
internal class FinishedVoiceBurst(
    val key: VoiceBurstKey,
    val messageID: String,
    val nickname: String,
    val file: File,
    val timestamp: Date,
    val isComplete: Boolean
) {
    val expiresAtMs: Long = System.currentTimeMillis() + FINISHED_TTL_MS
}

/**
 * Remembers for a while which bursts have ended and which were heard, so that no copy plays twice.
 * Guarded by the lock of [LiveVoiceManager].
 */
internal class VoiceBurstHistory {
    private val finishedBursts = linkedMapOf<VoiceBurstKey, FinishedVoiceBurst>()
    private val playedBursts = linkedMapOf<VoiceBurstKey, Long>()

    fun finished(key: VoiceBurstKey): FinishedVoiceBurst? = finishedBursts[key]

    fun addFinished(burst: FinishedVoiceBurst) {
        finishedBursts[burst.key] = burst
    }

    fun removeFinished(key: VoiceBurstKey): FinishedVoiceBurst? = finishedBursts.remove(key)

    fun wasPlayed(key: VoiceBurstKey): Boolean = key in playedBursts

    fun recordPlayed(key: VoiceBurstKey) {
        prunePlayed()
        while (playedBursts.size >= PLAYED_CAP) {
            val oldest = playedBursts.minByOrNull { it.value }?.key ?: break
            playedBursts.remove(oldest)
        }
        playedBursts[key] = System.currentTimeMillis() + FINISHED_TTL_MS
    }

    fun prunePlayed() {
        val now = System.currentTimeMillis()
        playedBursts.entries.removeAll { it.value <= now }
        while (playedBursts.size > PLAYED_CAP) {
            val oldest = playedBursts.minByOrNull { it.value }?.key ?: break
            playedBursts.remove(oldest)
        }
    }

    fun pruneFinished() {
        val now = System.currentTimeMillis()
        finishedBursts.entries.removeAll { it.value.expiresAtMs <= now }
        while (finishedBursts.size >= FINISHED_CAP) {
            val oldest = finishedBursts.minByOrNull { it.value.expiresAtMs }?.key ?: break
            finishedBursts.remove(oldest)
        }
    }

    fun forgetGroup(conversationID: String) {
        finishedBursts.keys.removeAll { it.isInGroup(conversationID) }
        playedBursts.keys.removeAll { it.isInGroup(conversationID) }
    }

    fun clear() {
        finishedBursts.clear()
        playedBursts.clear()
    }

    private companion object {
        const val FINISHED_CAP = 32
        const val PLAYED_CAP = 64
    }
}
