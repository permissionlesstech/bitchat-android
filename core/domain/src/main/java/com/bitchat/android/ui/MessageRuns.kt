package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage

/**
 * What makes several messages one run: the same sender, in the same conversation, close in time.
 * The name stands only above the first message of a run.
 */
object MessageRuns {

    /**
     * Messages further apart than this always start a new run, even from the same sender:
     * a reply an hour later is a new thought, not a continuation.
     */
    const val WINDOW_MS: Long = 5 * 60 * 1000L

    /** Whether [current] goes on with the run of [previous], the message right before it in time. */
    fun isContinuation(previous: BitchatMessage?, current: BitchatMessage): Boolean {
        if (previous == null) return false
        // Folding a message into the app's own lines would attribute it to the app.
        if (previous.isAppNotice || current.isAppNotice) return false
        // Never group across the public/private boundary or between different channels.
        if (previous.isPrivate != current.isPrivate) return false
        if (previous.channel != current.channel) return false
        if (!isSameSender(previous, current)) return false

        val elapsed = current.timestamp.time - previous.timestamp.time
        return elapsed in 0..WINDOW_MS
    }

    /**
     * Identity comparison. Peer IDs are authoritative when both messages carry one, because two
     * different peers can share a nickname. Falls back to the display name (which includes the
     * `#abcd` suffix) when peer IDs are unavailable, e.g. for locally injected messages.
     */
    private fun isSameSender(previous: BitchatMessage, current: BitchatMessage): Boolean {
        val previousPeerID = previous.senderPeerID
        val currentPeerID = current.senderPeerID
        return if (previousPeerID != null && currentPeerID != null) {
            previousPeerID.equals(currentPeerID, ignoreCase = true)
        } else {
            previous.sender == current.sender
        }
    }
}
