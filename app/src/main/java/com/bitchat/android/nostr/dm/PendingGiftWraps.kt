package com.bitchat.android.nostr.dm

/**
 * Track gift-wraps we initiated for logging (bounded so unacknowledged/timed-out publishes
 * can never leak memory and cleared on panic wipe).
 */
internal object PendingGiftWraps {
    const val MAX_PENDING_GIFT_WRAP_IDS = 2_048
    private val pendingGiftWrapIDs = LinkedHashSet<String>()

    fun register(id: String) {
        synchronized(pendingGiftWrapIDs) {
            pendingGiftWrapIDs.remove(id)
            if (pendingGiftWrapIDs.size >= MAX_PENDING_GIFT_WRAP_IDS) {
                val iterator = pendingGiftWrapIDs.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            pendingGiftWrapIDs.add(id)
        }
    }

    fun consume(id: String): Boolean =
        synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.remove(id) }

    fun clear() {
        synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.clear() }
    }

    fun count(): Int =
        synchronized(pendingGiftWrapIDs) { pendingGiftWrapIDs.size }
}
