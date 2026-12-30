package com.bitchat.android.sync

/**
 * Caps repeated sends of an unannounced MESSAGE (e.g. legacy v1 archive lacking sender ANNOUNCE)
 * to the same requester so missing keys cannot trigger a 6-hour retransmit storm.
 */
internal class UnannouncedMessageLimiter {
    private val unannouncedServeCounts = LinkedHashMap<Pair<String, String>, Int>()
    private val unannouncedSenderByKey = HashMap<Pair<String, String>, String>()

    fun tryConsume(
        requesterKey: String,
        packetId: String,
        senderKey: String
    ): Boolean = synchronized(unannouncedServeCounts) {
        val key = requesterKey to packetId
        val count = unannouncedServeCounts[key] ?: 0
        if (count >= MAX_UNANNOUNCED_MESSAGE_RETRIES) {
            return false
        }
        unannouncedServeCounts.remove(key)
        unannouncedServeCounts[key] = count + 1
        unannouncedSenderByKey[key] = senderKey
        while (unannouncedServeCounts.size > MAX_UNANNOUNCED_TRACKING_ENTRIES) {
            val oldest = unannouncedServeCounts.entries.iterator()
            if (oldest.hasNext()) {
                val removedKey = oldest.next().key
                oldest.remove()
                unannouncedSenderByKey.remove(removedKey)
            } else {
                break
            }
        }
        true
    }

    /** Lifts the cap for a sender whose announcement has arrived. */
    fun forgetSender(senderKey: String) {
        synchronized(unannouncedServeCounts) {
            if (unannouncedSenderByKey.isEmpty()) return
            val it = unannouncedSenderByKey.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value == senderKey) {
                    unannouncedServeCounts.remove(entry.key)
                    it.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(unannouncedServeCounts) {
            unannouncedServeCounts.clear()
            unannouncedSenderByKey.clear()
        }
    }

    private companion object {
        const val MAX_UNANNOUNCED_MESSAGE_RETRIES: Int = 2
        const val MAX_UNANNOUNCED_TRACKING_ENTRIES: Int = 2_048
    }
}
