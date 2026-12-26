package com.bitchat.android.services.routing

import android.util.Log
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.util.AppConstants
import java.util.concurrent.ConcurrentHashMap

/**
 * The messages that wait in memory, by conversation, within the limits on number and age.
 * Call it only while holding the router's monitor.
 */
internal class OutboxQueue(
    private val scopeResolver: PeerScopeResolver,
    private val reachability: PeerReachability,
    private val cancellations: DispatchCancellations,
    private val handshakes: HandshakeRetries,
    private val currentMesh: () -> MeshService
) {
    // conversationID -> queued/unacknowledged messages, oldest first
    private val outbox = ConcurrentHashMap<String, MutableList<QueuedMessage>>()

    fun isNotEmptyLocked(): Boolean = outbox.isNotEmpty()

    fun sizeLocked(): Int = outbox.values.sumOf { it.size }

    fun conversationIDsLocked(): List<String> = outbox.keys.toList()

    fun conversationIDsLocked(scopes: Set<String>): List<String> =
        outbox.keys.toList().filter { scopeResolver.bucketMatchesPeer(it, scopes) }

    /** The live queue, oldest first. Call [removeIfEmptyLocked] after removing from it. */
    fun messagesLocked(conversationID: String): MutableList<QueuedMessage>? = outbox[conversationID]

    fun putLocked(conversationID: String, entry: QueuedMessage) {
        val queue = outbox.getOrPut(conversationID) { mutableListOf() }
        val existingIndex = queue.indexOfFirst { it.messageID == entry.messageID }
        if (existingIndex >= 0) {
            queue[existingIndex] = entry
        } else {
            queue.add(entry)
        }
    }

    fun removeIfEmptyLocked(conversationID: String, queue: MutableList<QueuedMessage>) {
        if (queue.isEmpty()) {
            outbox.remove(conversationID, queue)
            handshakes.removeLocked(conversationID)
        }
    }

    /** Removes everything queued for the peer with these [scopes] and returns the message count. */
    fun removeAllLocked(scopes: Set<String>): Int {
        var removedCount = 0
        for (bucketKey in outbox.keys.toList()) {
            if (!scopeResolver.bucketMatchesPeer(bucketKey, scopes)) continue
            val removed = outbox.remove(bucketKey)
            if (removed != null) {
                removedCount += removed.size
            }
            handshakes.removeLocked(bucketKey)
        }
        handshakes.removeAllLocked { scopeResolver.bucketMatchesPeer(it, scopes) }
        return removedCount
    }

    /** Removes one message of the peer with these [scopes]. Returns whether it was queued. */
    fun removeMessageLocked(messageID: String, scopes: Set<String>): Boolean {
        var removed = false
        for (bucketKey in outbox.keys.toList()) {
            if (!scopeResolver.bucketMatchesPeer(bucketKey, scopes)) continue
            val queue = outbox[bucketKey] ?: continue
            val before = queue.size
            queue.removeAll { it.messageID == messageID }
            if (queue.size != before) {
                removed = true
            }
            removeIfEmptyLocked(bucketKey, queue)
        }
        return removed
    }

    fun clearLocked() {
        outbox.clear()
        handshakes.clearLocked()
    }

    fun mergeDurableEntriesLocked(
        entries: List<PersistedOutboxEntry>,
        nowMs: Long,
        preLoadAcks: List<Pair<String, Set<String>>>,
        preLoadCancelledScopes: List<Set<String>>,
        effects: MutableList<RouterSideEffect>
    ): Boolean {
        var mutated = false
        for (persisted in entries) {
            val alreadyInMemory = outbox[persisted.conversationID]
                ?.any { it.messageID == persisted.messageID } == true
            if (alreadyInMemory) continue

            if (reachability.isPeerBlocked(persisted.conversationID, currentMesh())) {
                mutated = true
                continue
            }
            if (preLoadCancelledScopes.any { scopes ->
                    scopeResolver.bucketMatchesPeer(persisted.conversationID, scopes)
                }
            ) {
                mutated = true
                continue
            }
            if (preLoadAcks.any { (ackId, scopes) ->
                    ackId == persisted.messageID && scopeResolver.bucketMatchesPeer(persisted.conversationID, scopes)
                }
            ) {
                mutated = true
                continue
            }
            val queued = QueuedMessage(
                content = persisted.content,
                nickname = persisted.nickname,
                messageID = persisted.messageID,
                enqueuedAtMs = persisted.enqueuedAtMs,
                sendAttempts = persisted.sendAttempts,
                lastAttemptAtMs = persisted.lastAttemptAtMs,
                lastSentViaNostr = persisted.lastSentViaNostr
            )
            if (OutboxRetryPolicy.isExpired(queued, nowMs)) {
                Log.w(TAG, "Expiring persisted PM on startup for ${persisted.conversationID.take(16)}… msg_id=${persisted.messageID.take(8)}…")
                effects.add(
                    RouterSideEffect.NotifyExpired(
                        persisted.messageID,
                        cancellations.captureDispatchGuardLocked(persisted.conversationID)
                    )
                )
                mutated = true
                continue
            }
            val queue = outbox.getOrPut(persisted.conversationID) { mutableListOf() }
            queue.add(queued)
            queue.sortBy { it.enqueuedAtMs }
        }
        if (enforceCapsLocked(effects)) {
            mutated = true
        }
        return mutated
    }

    fun enforceCapsLocked(effects: MutableList<RouterSideEffect>): Boolean {
        var evictedAny = false
        for (conversationID in outbox.keys.toList()) {
            val queue = outbox[conversationID] ?: continue
            val guard = if (queue.size > OUTBOX_MAX_PER_PEER) cancellations.captureDispatchGuardLocked(conversationID) else null
            while (queue.size > OUTBOX_MAX_PER_PEER) {
                val evicted = queue.removeAt(0)
                Log.w(TAG, "Outbox full for ${conversationID.take(16)}…; evicting oldest msg_id=${evicted.messageID.take(8)}…")
                effects.add(RouterSideEffect.NotifyExpired(evicted.messageID, guard!!))
                evictedAny = true
            }
            removeIfEmptyLocked(conversationID, queue)
        }

        var total = outbox.values.sumOf { it.size }
        while (total > OUTBOX_MAX_TOTAL) {
            var oldestConv: String? = null
            var oldestEntry: QueuedMessage? = null
            for ((conv, queue) in outbox) {
                val candidate = queue.firstOrNull() ?: continue
                val current = oldestEntry
                if (current == null ||
                    candidate.enqueuedAtMs < current.enqueuedAtMs ||
                    (candidate.enqueuedAtMs == current.enqueuedAtMs && conv < (oldestConv ?: ""))
                ) {
                    oldestConv = conv
                    oldestEntry = candidate
                }
            }
            val targetConv = oldestConv ?: break
            val targetQueue = outbox[targetConv] ?: break
            val evicted = targetQueue.removeAt(0)
            removeIfEmptyLocked(targetConv, targetQueue)
            total--
            evictedAny = true
            Log.w(TAG, "Global outbox cap ($OUTBOX_MAX_TOTAL) reached; evicting oldest msg_id=${evicted.messageID.take(8)}…")
            effects.add(
                RouterSideEffect.NotifyExpired(
                    evicted.messageID,
                    cancellations.captureDispatchGuardLocked(targetConv)
                )
            )
        }
        return evictedAny
    }

    fun expireOldEntriesLocked(
        conversationID: String,
        nowMs: Long,
        effects: MutableList<RouterSideEffect>
    ): Boolean {
        val queued = outbox[conversationID] ?: return false
        var expiredAny = false
        val guard = cancellations.captureDispatchGuardLocked(conversationID)
        val iterator = queued.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (OutboxRetryPolicy.isExpired(entry, nowMs)) {
                Log.w(TAG, "Expiring queued PM for ${conversationID.take(16)}… msg_id=${entry.messageID.take(8)}…")
                iterator.remove()
                effects.add(RouterSideEffect.NotifyExpired(entry.messageID, guard))
                expiredAny = true
            }
        }
        removeIfEmptyLocked(conversationID, queued)
        return expiredAny
    }

    fun snapshotEntriesLocked(): List<PersistedOutboxEntry> {
        val list = ArrayList<PersistedOutboxEntry>()
        for ((conversationID, queue) in outbox) {
            for (entry in queue) {
                list.add(
                    PersistedOutboxEntry(
                        conversationID = conversationID,
                        content = entry.content,
                        nickname = entry.nickname,
                        messageID = entry.messageID,
                        enqueuedAtMs = entry.enqueuedAtMs,
                        sendAttempts = entry.sendAttempts,
                        lastAttemptAtMs = entry.lastAttemptAtMs,
                        lastSentViaNostr = entry.lastSentViaNostr
                    )
                )
            }
        }
        return list
    }

    private companion object {
        const val TAG = "MessageRouter"
        const val OUTBOX_MAX_PER_PEER = AppConstants.Router.OUTBOX_MAX_PER_PEER
        const val OUTBOX_MAX_TOTAL = AppConstants.Router.OUTBOX_MAX_TOTAL
    }
}
