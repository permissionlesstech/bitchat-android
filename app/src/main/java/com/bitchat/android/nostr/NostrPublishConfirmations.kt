package com.bitchat.android.nostr

/**
 * Waits for relays to answer published events with a NIP-01 `OK`.
 *
 * Each event is reported exactly once: true as soon as one relay accepts it, false when every
 * relay it went to has refused it, gone away or stayed silent for too long.
 */
internal class NostrPublishConfirmations {
    private class Pending(val relays: MutableSet<String>, val onResult: (Boolean) -> Unit)

    private val pending = mutableMapOf<String, Pending>()

    fun expect(eventID: String, relayUrls: Set<String>, onResult: (Boolean) -> Unit) {
        synchronized(pending) { pending[eventID] = Pending(relayUrls.toMutableSet(), onResult) }
    }

    /** Returns true if this made the event fail, so that its sender will try again. */
    fun onAnswer(eventID: String, relayUrl: String, accepted: Boolean): Boolean {
        val finished = synchronized(pending) {
            val entry = pending[eventID] ?: return false
            if (!entry.relays.remove(relayUrl)) return false
            if (!accepted && entry.relays.isNotEmpty()) return false
            pending.remove(eventID)
            entry
        }
        finished.onResult(accepted)
        return !accepted
    }

    fun onRelayGone(relayUrl: String) {
        val eventIDs = synchronized(pending) { pending.keys.toList() }
        eventIDs.forEach { onAnswer(it, relayUrl, accepted = false) }
    }

    fun onTimeout(eventID: String) {
        synchronized(pending) { pending.remove(eventID) }?.onResult?.invoke(false)
    }

    fun failAll() {
        val abandoned = synchronized(pending) { pending.values.toList().also { pending.clear() } }
        abandoned.forEach { it.onResult(false) }
    }
}
