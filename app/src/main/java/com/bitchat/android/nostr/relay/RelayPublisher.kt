package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/** Sends events to relays, and queues them for relays that are not connected yet. */
internal class RelayPublisher(
    private val scope: CoroutineScope,
    private val monotonicClockMs: () -> Long,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val messageQueue: NostrPendingEventQueue,
    private val ephemeralUplinks: EphemeralRelayUplinks
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    fun sendEvent(
        event: NostrEvent,
        relayUrls: List<String>?,
        liveLocationToken: Long?,
        owner: String?,
        deliveryGuard: (() -> Boolean)?,
        queueWhenOffline: Boolean,
        ttlMs: Long?
    ): Boolean {
        val targetRelays = (relayUrls ?: statuses.relayUrls())
            .filter { it.isNotBlank() }
            .distinct()
        if (targetRelays.isEmpty()) return false
        if (deliveryGuard?.invoke() == false) return false

        if (!queueWhenOffline) {
            val targetSet = targetRelays.toSet()
            var dispatched = false
            val allowed = runNetworkAction(liveLocationToken) {
                if (deliveryGuard?.invoke() == false) return@runNetworkAction
                val connectedTargets = connectedSockets(targetSet)
                if (connectedTargets.isEmpty()) return@runNetworkAction
                dispatched = true
                scope.launch {
                    if (!isNetworkActionAllowed(liveLocationToken) || deliveryGuard?.invoke() == false) {
                        return@launch
                    }
                    connectedTargets.forEach { (relayUrl, webSocket) ->
                        if (deliveryGuard?.invoke() == false) return@launch
                        if (sockets.connections[relayUrl] === webSocket) {
                            if (sendToRelay(event, webSocket, relayUrl, liveLocationToken, deliveryGuard)) {
                                ephemeralUplinks.onEphemeralRelayDelivered(relayUrl)
                            }
                        }
                    }
                }
            }
            return allowed && dispatched
        }

        val expiresAtMonoMs = ttlMs?.let { monotonicClockMs() + it }
        var enqueued = false
        val allowed = runNetworkAction(liveLocationToken) {
            if (deliveryGuard?.invoke() == false) return@runNetworkAction
            val queueId = messageQueue.enqueue(
                event = event,
                relayUrls = targetRelays,
                liveLocationToken = liveLocationToken,
                owner = owner,
                deliveryGuard = deliveryGuard,
                expiresAtMonoMs = expiresAtMonoMs
            ) ?: return@runNetworkAction
            enqueued = true
            scope.launch {
                if (!isNetworkActionAllowed(liveLocationToken) || deliveryGuard?.invoke() == false) {
                    messageQueue.remove(queueId)
                    return@launch
                }
                targetRelays.forEach { relayUrl ->
                    if (deliveryGuard?.invoke() == false) {
                        messageQueue.remove(queueId)
                        return@launch
                    }
                    val webSocket = sockets.connections[relayUrl]
                    if (webSocket != null) {
                        if (sendToRelay(event, webSocket, relayUrl, liveLocationToken, deliveryGuard)) {
                            messageQueue.markDelivered(queueId, relayUrl)
                            ephemeralUplinks.onEphemeralRelayDelivered(relayUrl)
                        } else if (deliveryGuard?.invoke() == false) {
                            messageQueue.remove(queueId)
                            return@launch
                        }
                    }
                }
            }
        }
        return allowed && enqueued
    }

    /** The relays of [relayUrls] that are connected, with their current socket. */
    fun connectedSockets(relayUrls: Set<String>): List<Pair<String, WebSocket>> =
        statuses.relays.value
            .filter { it.isConnected && it.url in relayUrls }
            .mapNotNull { relay -> sockets.connections[relay.url]?.let { relay.url to it } }

    /** Process only events still pending for this relay, outside the queue lock. */
    fun sendPendingEvents(relayUrl: String, webSocket: WebSocket) {
        val queuedForRelay = messageQueue.pendingForRelay(relayUrl)
        queuedForRelay.forEach { delivery ->
            if (!isNetworkActionAllowed(delivery.liveLocationToken) ||
                delivery.deliveryGuard?.invoke() == false
            ) {
                messageQueue.remove(delivery.queueId)
                return@forEach
            }
            if (sendToRelay(
                    delivery.event,
                    webSocket,
                    relayUrl,
                    delivery.liveLocationToken,
                    delivery.deliveryGuard
                )
            ) {
                messageQueue.markDelivered(delivery.queueId, relayUrl)
                ephemeralUplinks.onEphemeralRelayDelivered(relayUrl)
            } else if (delivery.deliveryGuard?.invoke() == false) {
                messageQueue.remove(delivery.queueId)
            }
        }
    }

    fun sendToRelay(
        event: NostrEvent,
        webSocket: WebSocket,
        relayUrl: String,
        liveLocationToken: Long? = null,
        deliveryGuard: (() -> Boolean)? = null
    ): Boolean {
        if (!isNetworkActionAllowed(liveLocationToken)) return false
        if (deliveryGuard?.invoke() == false) return false
        return try {
            val message = sockets.encode(NostrRequest.Event(event))

            var success = false
            runNetworkAction(liveLocationToken) {
                if (deliveryGuard?.invoke() == false) return@runNetworkAction
                success = sockets.sendOnCurrentRoute(relayUrl, webSocket, message)
            }
            if (success) {
                statuses.countSentEvent(relayUrl)
                true
            } else {
                if (deliveryGuard?.invoke() != false) {
                    Log.e(TAG, "Failed to send event: WebSocket send failed")
                }
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send event")
            false
        }
    }
}
