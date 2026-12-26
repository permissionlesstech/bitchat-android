package com.bitchat.android.features.video

import com.bitchat.android.mesh.incoming.LiveVideoIngress

/**
 * Tells the streamer how its packets fare: how long they queue on the way, how many are
 * lost, and whether pictures are stuck waiting for a keyframe. The streamer cannot see any
 * of that itself, and sets its rate by it.
 */
internal class LiveVideoFeedbackReporter(private val key: VideoStreamKey) {
    /** The stream's ID as it travels. */
    private var wireStreamID: ByteArray? = null
    private val queueDelay = LiveQueueDelayEstimator()
    private var sequence = 0
    private var lastReportMs = 0L
    private var reportedNeedsKeyframe = false
    private var receivedSinceReport = 0
    private var highestSequenceAtReport = -1L

    /** A packet the sender stamped [sentAtMs] arrived at [arrivalMs] on this phone's monotonic clock. */
    fun onPacket(streamID: ByteArray, sentAtMs: Long, arrivalMs: Long) {
        wireStreamID = streamID
        queueDelay.onPacket(sentAtMs, arrivalMs)
        receivedSinceReport++
    }

    /** Sends a report if it is time for one. [highestSequence] is the latest packet of the stream. */
    fun reportIfDue(nowMs: Long, needsKeyframe: Boolean, highestSequence: Long) {
        val send = LiveVideoIngress.feedback ?: return
        val streamID = wireStreamID ?: return
        val sinceLast = nowMs - lastReportMs
        // A picture just went missing for good: every moment until the streamer hears of it is
        // a moment the picture stands still.
        val urgent = needsKeyframe && !reportedNeedsKeyframe && sinceLast >= URGENT_INTERVAL_MS
        if (sinceLast < INTERVAL_MS && !urgent) return
        if (receivedSinceReport == 0) return
        val expected = if (highestSequenceAtReport < 0) {
            receivedSinceReport.toLong()
        } else {
            highestSequence - highestSequenceAtReport
        }.coerceIn(receivedSinceReport.toLong(), 0xFFFFL).toInt()
        val received = receivedSinceReport.coerceAtMost(expected)
        val troubled = needsKeyframe || received < expected * 95 / 100
        if (!key.isPrivate && !troubled && sinceLast < QUIET_INTERVAL_MS) {
            // Still worth a report at once when the queue is growing; that needs the estimate.
            val peek = queueDelay.peekDelayMs() ?: return
            if (peek < LiveVideoCongestionController.CALM_DELAY_MS) return
        }
        val delay = queueDelay.takeDelayMs() ?: return
        val feedback = VideoBurstPacket.Kind.Feedback(needsKeyframe, delay, received, expected)
        val encoded = VideoBurstPacket.create(streamID, sequence, feedback)?.encode() ?: return
        sequence = (sequence + 1) and 0xFFFF
        lastReportMs = nowMs
        reportedNeedsKeyframe = needsKeyframe
        receivedSinceReport = 0
        highestSequenceAtReport = highestSequence
        runCatching { send(key.peerID, key.isPrivate, encoded) }
    }

    private companion object {
        /** How often the viewer of a private stream reports to the streamer. */
        const val INTERVAL_MS = 1_000L
        /** Closest a report asking for a keyframe may follow the one before it. */
        const val URGENT_INTERVAL_MS = 200L
        /** A public stream may have many viewers, so one whose stream is fine reports less. */
        const val QUIET_INTERVAL_MS = 2_000L
    }
}
