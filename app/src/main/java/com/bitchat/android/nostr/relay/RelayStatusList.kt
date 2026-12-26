package com.bitchat.android.nostr.relay

import com.bitchat.android.nostr.relay.NostrRelayManager.Relay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keeps the status of every relay in use and publishes snapshots of it.
 *
 * [relaysList] is guarded by itself. [RelayReconnectScheduler] and [TorRelayProbe] use the same
 * list and lock.
 */
internal class RelayStatusList(
    private val relaysList: MutableList<Relay>,
    private val monotonicClockMs: () -> Long
) {
    private val _relays = MutableStateFlow<List<Relay>>(emptyList())
    val relays: StateFlow<List<Relay>> = _relays.asStateFlow()

    private val _isConnected = MutableStateFlow<Boolean>(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun relayUrls(): List<String> = synchronized(relaysList) { relaysList.map { it.url } }

    fun getRelayStatuses(): List<Relay> {
        return synchronized(relaysList) { relaysList.map { it.copy() } }
    }

    fun isAnyRelayConnected(relayUrls: Collection<String>): Boolean {
        if (relayUrls.isEmpty()) return false
        val targetSet = relayUrls.toSet()
        return synchronized(relaysList) {
            relaysList.any { it.isConnected && it.url in targetSet }
        }
    }

    /** Ensure relays are tracked for UI/status. */
    fun addMissing(relayUrls: Set<String>) {
        var addedAny = false
        synchronized(relaysList) {
            relayUrls.forEach { url ->
                if (relaysList.none { it.url == url }) {
                    relaysList.add(Relay(url))
                    addedAny = true
                }
            }
        }
        if (addedAny) updateRelaysList()
    }

    /** Publishes nothing, so that callers can finish their own cleanup first. */
    fun remove(relayUrls: Set<String>) {
        synchronized(relaysList) {
            relaysList.removeAll { it.url in relayUrls }
        }
    }

    // Update relay stats without copying and re-emitting _relays on every event

    fun countSentEvent(relayUrl: String) {
        synchronized(relaysList) {
            relaysList.find { it.url == relayUrl }?.let { relay ->
                relay.messagesSent += 1
            }
        }
    }

    fun countReceivedEvent(relayUrl: String) {
        synchronized(relaysList) {
            relaysList.find { it.url == relayUrl }?.let { relay ->
                relay.messagesReceived += 1
            }
        }
    }

    fun updateRelayStatus(url: String, isConnected: Boolean, error: Throwable? = null) {
        synchronized(relaysList) {
            val relay = relaysList.find { it.url == url } ?: return

            relay.isConnected = isConnected
            relay.lastError = error

            if (isConnected) {
                relay.lastConnectedAt = System.currentTimeMillis()
                relay.lastConnectedMonoMs = monotonicClockMs()
                relay.nextReconnectTime = null
            } else {
                relay.lastDisconnectedAt = System.currentTimeMillis()
            }
        }

        updateRelaysList()
        updateConnectionStatus()
    }

    fun updateRelaysList() {
        _relays.value = synchronized(relaysList) { relaysList.map { it.copy() } }
    }

    fun updateConnectionStatus() {
        val connected = synchronized(relaysList) { relaysList.any { it.isConnected } }
        _isConnected.value = connected
    }

    fun publishNothing() {
        _relays.value = emptyList()
        _isConnected.value = false
    }
}
