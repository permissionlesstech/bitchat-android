package com.bitchat.android.features.voice

import com.bitchat.android.model.BitchatMessage
import kotlinx.coroutines.Job
import java.io.File
import java.io.FileOutputStream
import java.util.TreeMap

/**
 * One live burst while it arrives: puts its packets in order, plays them and appends them to the
 * recording. Guarded by the lock of [LiveVoiceManager].
 */
internal class VoiceBurstAssembly(
    val key: VoiceBurstKey,
    val nickname: String,
    var message: BitchatMessage,
    var file: File,
    private val output: FileOutputStream,
    private val startedAtMs: Long,
    /** Null while the burst is not heard, and once it was silenced. */
    var player: LivePlaybackHandle?
) {
    private val buffered = TreeMap<Int, List<ByteArray>>()
    private var nextSequence = 1
    private var skippedPackets = 0
    var deliveredFrames = 0
        private set
    var deliveredPackets = 0
        private set
    var receivedBytes = 0
        private set
    var endTotalPackets: Int? = null
    /** The finalized group note, once it arrived while the stream was still coming in. */
    var note: BitchatMessage? = null
    /** Optional callback invoked if this assembly ends incomplete and restores [note]. */
    var onIncompleteRecovery: ((BitchatMessage) -> Unit)? = null
    /** The finished internet copy of this burst, played if the stream ends incomplete. */
    var downloadedNote: File? = null
    var idleJob: Job? = null
    var gapJob: Job? = null

    /** Packets wait here for one that is missing. */
    val hasGap: Boolean get() = buffered.isNotEmpty()

    val isFull: Boolean get() = buffered.size >= MAX_BUFFERED_PACKETS

    /** The sender said how long the burst is, and all of it was delivered or given up on. */
    val hasReachedEnd: Boolean get() = endTotalPackets?.let { nextSequence > it } == true

    val missingPackets: Int
        get() = endTotalPackets
            ?.let { total -> (total - deliveredPackets).coerceAtLeast(skippedPackets) }
            ?: skippedPackets

    /** Counts [size] more received bytes. Returns false once the burst is over its quota. */
    fun receive(size: Int): Boolean {
        receivedBytes += size
        val elapsedSeconds = ((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) / 1_000.0) + 2.0
        return receivedBytes <= MAX_BURST_BYTES &&
            receivedBytes <= (INBOUND_BYTES_PER_SECOND * elapsedSeconds).toInt()
    }

    fun isDuplicate(sequence: Int): Boolean = sequence < nextSequence || sequence in buffered

    fun buffer(sequence: Int, frames: List<ByteArray>) {
        buffered[sequence] = frames
    }

    /** Delivers every buffered packet up to the next missing one. */
    fun deliverInOrder() {
        while (true) {
            val frames = buffered.remove(nextSequence) ?: return
            frames.forEach { frame ->
                runCatching { output.write(AdtsFramer.frame(frame)) }
            }
            runCatching { output.flush() }
            deliveredFrames += frames.size
            deliveredPackets++
            player?.enqueue(frames)
            nextSequence = (nextSequence + 1) and 0xFFFF
            gapJob?.cancel()
            gapJob = null
        }
    }

    /** Gives up on the packets missing before the first buffered one. */
    fun skipGap() {
        val nextAvailableSequence = buffered.firstKey()
        val distance = (nextAvailableSequence - nextSequence) and 0xFFFF
        if (distance in 1..0x7FFF) skippedPackets += distance
        nextSequence = nextAvailableSequence
    }

    fun cancelTimers() {
        idleJob?.cancel()
        gapJob?.cancel()
    }

    fun closeRecording() {
        runCatching { output.close() }
    }

    private companion object {
        const val MAX_BURST_BYTES = 384 * 1_024
        const val INBOUND_BYTES_PER_SECOND = 6_000
        const val MAX_BUFFERED_PACKETS = 128
    }
}
