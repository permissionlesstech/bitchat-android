package com.bitchat.android.services.routing

import android.util.Log
import kotlinx.coroutines.channels.SendChannel

/**
 * Adds and removes queued messages, and has every change saved.
 * Call it only while holding the router's monitor.
 */
internal class MessageOutbox(
    private val queue: OutboxQueue,
    private val scopeResolver: PeerScopeResolver,
    private val cancellations: DispatchCancellations,
    private val persistence: OutboxPersistence,
    private val outboxWakeup: SendChannel<Unit>
) {
    fun enqueueLocked(
        conversationID: String,
        entry: QueuedMessage,
        effects: MutableList<RouterSideEffect>
    ) {
        queue.putLocked(conversationID, entry)
        queue.enforceCapsLocked(effects)
        persistence.persistOutboxLocked()
        outboxWakeup.trySend(Unit)
    }

    fun cancelOutboxForLocked(peerID: String): Int {
        val scopes = scopeResolver.matchingPeerScopes(peerID)
        if (scopes.isEmpty()) return 0

        // Advance the scoped cancellation revision even when outbox is already empty so any
        // side effects collected before the monitor was released are invalidated before dispatch.
        cancellations.recordScopeCancellationLocked(scopes)

        persistence.recordCancellationLocked(scopes)
        val removedCount = queue.removeAllLocked(scopes)

        if (removedCount > 0) {
            persistence.persistOutboxLocked()
            Log.d(TAG, "Cancelled $removedCount outbox message(s) for ${peerID.take(16)}…")
        } else if (persistence.isRecoveringLocked()) {
            outboxWakeup.trySend(Unit)
        }
        return removedCount
    }

    fun acknowledgeLocked(messageID: String, peerID: String) {
        if (messageID.isEmpty()) return
        val scopes = scopeResolver.matchingPeerScopes(peerID)
        if (scopes.isEmpty()) return

        persistence.recordAcknowledgmentLocked(messageID, scopes)
        if (queue.removeMessageLocked(messageID, scopes)) {
            persistence.persistOutboxLocked()
        }
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
