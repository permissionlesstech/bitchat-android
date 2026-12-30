package com.bitchat.android.nostr

/**
 * Waits for relays to answer published events with a NIP-01 `OK`.
 *
 * Each event is reported exactly once: true as soon as one relay accepts it, false when every
 * relay it went to has refused it, gone away or stayed silent for too long.
 */
internal class NostrPublishConfirmations {
    /** One attempt to publish an event. The same event may be published again after it failed. */
    class Pending internal constructor(internal val relays: MutableSet<String>, internal val onResult: (Boolean) -> Unit) {
        internal val onceAccepted = mutableListOf<() -> Unit>()
    }

    private val pending = mutableMapOf<String, Pending>()

    fun expect(eventID: String, relayUrls: Set<String>, onResult: (Boolean) -> Unit): Pending {
        val attempt = Pending(relayUrls.toMutableSet(), onResult)
        synchronized(pending) { pending[eventID] = attempt }
        return attempt
    }

    fun onAnswer(eventID: String, relayUrl: String, accepted: Boolean) {
        val finished = synchronized(pending) {
            val entry = pending[eventID] ?: return
            if (!entry.relays.remove(relayUrl)) return
            if (!accepted && entry.relays.isNotEmpty()) return
            pending.remove(eventID)
            entry
        }
        finished.onResult(accepted)
        if (accepted) finished.onceAccepted.forEach { it() }
    }

    /**
     * [relayUrl] refused the event for now. [sendAgain] runs once another relay has accepted it, or
     * at once if nobody waits for an answer any more. It never runs if every relay fails, because
     * then the caller tries again.
     */
    fun onRefusedForNow(eventID: String, relayUrl: String, sendAgain: () -> Unit) {
        val isWaiting = synchronized(pending) { pending[eventID]?.onceAccepted?.add(sendAgain) == true }
        if (isWaiting) onAnswer(eventID, relayUrl, accepted = false) else sendAgain()
    }

    fun onRelayGone(relayUrl: String) {
        val eventIDs = synchronized(pending) { pending.keys.toList() }
        eventIDs.forEach { onAnswer(it, relayUrl, accepted = false) }
    }

    /** Only ends [attempt], as another one for the same event may be waiting by now. */
    fun onTimeout(eventID: String, attempt: Pending) {
        val isOurs = synchronized(pending) {
            (pending[eventID] === attempt).also { if (it) pending.remove(eventID) }
        }
        if (isOurs) attempt.onResult(false)
    }

    fun failAll() {
        val abandoned = synchronized(pending) { pending.values.toList().also { pending.clear() } }
        abandoned.forEach { it.onResult(false) }
    }
}
