package com.bitchat.android.nostr.placefeed

private const val MAX_TRACKED_DELETIONS = 2_000

/**
 * Which events their author deleted (NIP-09), including deletions that arrived before the event
 * they target. Bounded; outlives the open place so a relay replay cannot bring a post back.
 */
internal class PlaceFeedDeletionStore {

    private val deletedEventIds = placeFeedBoundedMap<String, Unit>(MAX_TRACKED_DELETIONS)
    private val pendingDeletionsByTargetId = placeFeedBoundedMap<String, MutableSet<String>>(MAX_TRACKED_DELETIONS)

    fun isDeleted(id: String): Boolean = id in deletedEventIds

    fun recordDeleted(id: String) {
        deletedEventIds[id] = Unit
    }

    /** Records a deletion whose target has not arrived; it counts only for that author's event. */
    fun recordPending(targetId: String, deleterPubkey: String) {
        val existing = pendingDeletionsByTargetId[targetId]
        if (existing != null) {
            if (existing.size < 8 || deleterPubkey in existing) {
                existing.add(deleterPubkey)
            }
        } else {
            pendingDeletionsByTargetId[targetId] = mutableSetOf(deleterPubkey)
        }
    }

    /** Marks event [id] deleted if its author [authorPubkey] already asked for that before it arrived. */
    fun applyPending(id: String, authorPubkey: String): Boolean {
        val pendingDeleters = pendingDeletionsByTargetId[id]
        if (pendingDeleters != null && authorPubkey in pendingDeleters) {
            pendingDeletionsByTargetId.remove(id)
            recordDeleted(id)
            return true
        }
        return false
    }

    fun clear() {
        deletedEventIds.clear()
        pendingDeletionsByTargetId.clear()
    }
}

/** A map that drops its oldest entry once it holds more than [maxSize]. */
internal fun <K, V> placeFeedBoundedMap(maxSize: Int): LinkedHashMap<K, V> =
    object : LinkedHashMap<K, V>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > maxSize
    }
