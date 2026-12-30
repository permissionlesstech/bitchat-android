package com.bitchat.android.nostr

/**
 * The events a relay has not answered yet, so that one it refused for being too fast can be sent
 * again. Bounded: many relays never answer.
 */
internal class NostrUnansweredEvents(private val capacityPerRelay: Int = 200) {
    class Sent(
        val event: NostrEvent,
        val priority: RelayPriority,
        val liveLocationToken: Long?,
        val owner: String?,
        val deliveryGuard: (() -> Boolean)?,
        val expiresAtMonoMs: Long?,
        val attempt: Int
    )

    private val byRelay = mutableMapOf<String, LinkedHashMap<String, Sent>>()

    fun add(relayUrl: String, sent: Sent) {
        synchronized(byRelay) {
            val events = byRelay.getOrPut(relayUrl) { LinkedHashMap() }
            events.remove(sent.event.id)
            if (events.size >= capacityPerRelay) events.remove(events.keys.first())
            events[sent.event.id] = sent
        }
    }

    fun take(relayUrl: String, eventID: String): Sent? = synchronized(byRelay) { byRelay[relayUrl]?.remove(eventID) }

    fun removeRelay(relayUrl: String) {
        synchronized(byRelay) { byRelay.remove(relayUrl) }
    }

    fun removeByOwner(owner: String) {
        synchronized(byRelay) { byRelay.values.forEach { events -> events.values.removeAll { it.owner == owner } } }
    }

    /** Whoever sent it was told that it failed, and tries again. */
    fun removeEvent(eventID: String) {
        synchronized(byRelay) { byRelay.values.forEach { it.remove(eventID) } }
    }

    fun removeLiveLocationEvents() {
        synchronized(byRelay) { byRelay.values.forEach { events -> events.values.removeAll { it.liveLocationToken != null } } }
    }

    fun clear() {
        synchronized(byRelay) { byRelay.clear() }
    }
}
