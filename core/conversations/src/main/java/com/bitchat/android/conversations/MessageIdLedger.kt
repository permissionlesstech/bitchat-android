package com.bitchat.android.conversations

/**
 * The message IDs [AppStateStore] has taken in, so that a message arriving again, or over another
 * path, is not added twice. Not synchronized: callers hold the store's lock.
 */
internal class MessageIdLedger {
    private companion object {
        const val MAX_RECENT_PUBLIC_MESSAGE_IDS = 10_000
    }

    // Global de-dup set by message id to avoid duplicate keys in Compose lists
    private val seenMessageIds = mutableSetOf<String>()
    private val reservedPrivateMessageIds = mutableSetOf<String>()
    private val seenPublicMessageKeys = mutableSetOf<String>()
    private val retainedPublicMessageIds = mutableSetOf<String>()
    private val recentPublicMessageIds = linkedSetOf<String>()
    private val recentPublicMessageKeys = ArrayDeque<String>()

    operator fun contains(messageID: String): Boolean = messageID in seenMessageIds

    fun add(messageID: String) {
        seenMessageIds.add(messageID)
    }

    fun addAll(messageIDs: Set<String>) {
        seenMessageIds.addAll(messageIDs)
    }

    fun remove(messageID: String) {
        seenMessageIds.remove(messageID)
    }

    fun removeAll(messageIDs: Set<String>) {
        seenMessageIds.removeAll(messageIDs)
    }

    /** Claims a private message while it is being stored. Returns false if it is claimed already. */
    fun reserve(messageID: String): Boolean = reservedPrivateMessageIds.add(messageID)

    /** Returns false if the message was not claimed any more. */
    fun release(messageID: String): Boolean = reservedPrivateMessageIds.remove(messageID)

    /** Private messages that are stored or about to be, but have not been added yet. */
    fun reservedButNotAdded(): Set<String> = reservedPrivateMessageIds - seenMessageIds

    fun hasPublicMessage(messageID: String): Boolean =
        seenMessageIds.contains(messageID) || retainedPublicMessageIds.contains(messageID)

    fun hasPublicMessageKey(key: String): Boolean = seenPublicMessageKeys.contains(key)

    fun rememberPublicMessageID(id: String) {
        seenMessageIds.add(id)
        recentPublicMessageIds.add(id)
        if (recentPublicMessageIds.size > MAX_RECENT_PUBLIC_MESSAGE_IDS) {
            val oldest = recentPublicMessageIds.first()
            recentPublicMessageIds.remove(oldest)
            seenMessageIds.remove(oldest)
        }
    }

    fun rememberPublicMessageKey(key: String) {
        if (!seenPublicMessageKeys.add(key)) return
        recentPublicMessageKeys.addLast(key)
        if (recentPublicMessageKeys.size > MAX_RECENT_PUBLIC_MESSAGE_IDS) {
            seenPublicMessageKeys.remove(recentPublicMessageKeys.removeFirst())
        }
    }

    fun forgetPublicMessageKey(key: String) {
        seenPublicMessageKeys.remove(key)
    }

    /** Records that a message is on the public timeline, which outlasts the recent-ID window. */
    fun retainPublicMessage(messageID: String) {
        retainedPublicMessageIds.add(messageID)
    }

    fun releasePublicMessage(messageID: String) {
        retainedPublicMessageIds.remove(messageID)
    }

    fun releaseAllPublicMessages() {
        retainedPublicMessageIds.clear()
    }

    fun clear() {
        seenMessageIds.clear()
        reservedPrivateMessageIds.clear()
        seenPublicMessageKeys.clear()
        retainedPublicMessageIds.clear()
        recentPublicMessageIds.clear()
        recentPublicMessageKeys.clear()
    }
}
