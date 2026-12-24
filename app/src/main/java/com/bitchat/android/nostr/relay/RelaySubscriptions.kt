package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrRequest
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/**
 * Opens and closes subscriptions on the relays, and opens them again after a reconnect.
 *
 * [activeSubscriptions] is what should be open; [RelaySockets.subscriptions] is what each relay was
 * told on its current socket.
 */
internal class RelaySubscriptions(
    private val activeSubscriptions: ConcurrentMap<String, SubscriptionInfo>,
    private val scope: CoroutineScope,
    private val state: RelaySessionState,
    private val leases: RelayLeaseRegistry,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val connector: RelayConnector,
    private val reconnects: RelayReconnectScheduler
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    private val messageHandlers = ConcurrentHashMap<String, (NostrEvent) -> Unit>()

    fun handlerFor(id: String): ((NostrEvent) -> Unit)? = messageHandlers[id]

    fun subscribe(subscriptionInfo: SubscriptionInfo) {
        runNetworkAction(subscriptionInfo.liveLocationToken) {
            activeSubscriptions[subscriptionInfo.id] = subscriptionInfo
            messageHandlers[subscriptionInfo.id] = subscriptionInfo.handler
            reconnects.wakeDegradedBackgroundRelays()
            sendSubscriptionToRelays(subscriptionInfo)
        }
    }

    fun setOriginGeohash(subscriptionId: String, geohash: String) {
        activeSubscriptions[subscriptionId]?.let { subscription ->
            activeSubscriptions[subscriptionId] =
                subscription.copy(originGeohash = geohash)
        }
    }

    /**
     * Send a subscription to the appropriate relays
     */
    private fun sendSubscriptionToRelays(subscriptionInfo: SubscriptionInfo) {
        if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return
        if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return
        val message = sockets.encode(
            NostrRequest.Subscribe(subscriptionInfo.id, listOf(subscriptionInfo.filter))
        )

        scope.launch {
            if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return@launch
            if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@launch
            // A concurrent view can shrink between Collection.size and iterator.next.
            // Build by iteration instead of Kotlin's size-based toList fast paths.
            val targetRelays = subscriptionInfo.targetRelayUrls?.toList()
                ?: buildList { sockets.connections.keys.forEach { add(it) } }

            targetRelays.forEach { relayUrl ->
                if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@launch
                val webSocket = sockets.connections[relayUrl]
                if (webSocket != null) {
                    try {
                        var success = false
                        var unsubscribedConcurrently = false
                        runNetworkAction(subscriptionInfo.liveLocationToken) {
                            if (sockets.connections[relayUrl] !== webSocket ||
                                !activeSubscriptions.containsKey(subscriptionInfo.id)
                            ) {
                                unsubscribedConcurrently = !activeSubscriptions.containsKey(subscriptionInfo.id)
                                return@runNetworkAction
                            }
                            success = sockets.sendOnCurrentRoute(relayUrl, webSocket, message)
                            if (success) {
                                sockets.subscriptions.compute(relayUrl) { _, current ->
                                    (current ?: emptySet()) + subscriptionInfo.id
                                }
                                if (!activeSubscriptions.containsKey(subscriptionInfo.id)) {
                                    unsubscribedConcurrently = true
                                    closeIfRecorded(relayUrl, webSocket, subscriptionInfo.id)
                                }
                            }
                        }
                        if (unsubscribedConcurrently) return@launch
                        if (!success && sockets.connections[relayUrl] === webSocket) {
                            Log.w(TAG, "Failed to send subscription: WebSocket send failed")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to send subscription")
                    }
                }
            }

            if (sockets.connections.isEmpty()) {
                Log.w(TAG, "⚠️ No relay connections available for subscription, will retry on reconnection")
            }
        }
    }

    /**
     * Restore all active subscriptions for a specific relay that just reconnected
     */
    fun restoreSubscriptionsForRelay(relayUrl: String, webSocket: WebSocket) {
        val subscriptionsToRestore = activeSubscriptions.values.filter { subscriptionInfo ->
            // Include subscription if it targets all relays or specifically targets this relay
            isNetworkActionAllowed(subscriptionInfo.liveLocationToken) &&
                (subscriptionInfo.targetRelayUrls == null ||
                    subscriptionInfo.targetRelayUrls.contains(relayUrl))
        }

        if (subscriptionsToRestore.isEmpty()) {
            return
        }

        subscriptionsToRestore.forEach { subscriptionInfo ->
            if (!activeSubscriptions.containsKey(subscriptionInfo.id)) return@forEach
            try {
                val message = sockets.encode(
                    NostrRequest.Subscribe(subscriptionInfo.id, listOf(subscriptionInfo.filter))
                )

                var success = false
                runNetworkAction(subscriptionInfo.liveLocationToken) {
                    if (sockets.connections[relayUrl] !== webSocket ||
                        !activeSubscriptions.containsKey(subscriptionInfo.id)
                    ) {
                        return@runNetworkAction
                    }
                    success = sockets.sendOnCurrentRoute(relayUrl, webSocket, message)
                    if (success) {
                        sockets.subscriptions.compute(relayUrl) { _, current ->
                            (current ?: emptySet()) + subscriptionInfo.id
                        }
                        if (!activeSubscriptions.containsKey(subscriptionInfo.id)) {
                            closeIfRecorded(relayUrl, webSocket, subscriptionInfo.id)
                        }
                    }
                }
                if (!success &&
                    sockets.connections[relayUrl] === webSocket &&
                    activeSubscriptions.containsKey(subscriptionInfo.id)
                ) {
                    Log.w(TAG, "Failed to restore subscription: WebSocket send failed")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to restore subscription")
            }
        }
    }

    /** Undoes a subscription that was cancelled while it was being sent. */
    private fun closeIfRecorded(relayUrl: String, webSocket: WebSocket, subscriptionId: String) {
        if (forgetOnRelay(relayUrl, subscriptionId)) {
            runCatching {
                webSocket.send(sockets.encode(NostrRequest.Close(subscriptionId)))
            }
        }
    }

    /** Returns whether the relay had been told about the subscription. */
    private fun forgetOnRelay(relayUrl: String, subscriptionId: String): Boolean {
        var removed = false
        sockets.subscriptions.computeIfPresent(relayUrl) { _, current ->
            if (subscriptionId in current) {
                removed = true
                current - subscriptionId
            } else {
                current
            }
        }
        return removed
    }

    fun unsubscribe(id: String) {
        // Remove from persistent tracking
        val subscriptionInfo = activeSubscriptions.remove(id)
        messageHandlers.remove(id)

        if (subscriptionInfo == null) {
            return
        }

        if (subscriptionInfo.liveLocationToken != null &&
            !isNetworkActionAllowed(subscriptionInfo.liveLocationToken)
        ) {
            closeSubscriptionsOnConnectedRelays(setOf(id))
            sockets.subscriptions.replaceAll { _, ids -> ids - id }
            return
        }

        val message = sockets.encode(NostrRequest.Close(id))

        scope.launch {
            if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                closeSubscriptionsOnConnectedRelays(setOf(id))
                sockets.subscriptions.replaceAll { _, ids -> ids - id }
                return@launch
            }
            sockets.connections.forEach { (relayUrl, webSocket) ->
                if (forgetOnRelay(relayUrl, id)) {
                    try {
                        val sentViaLiveGuard = runNetworkAction(subscriptionInfo.liveLocationToken) {
                            sockets.sendOnCurrentRoute(relayUrl, webSocket, message)
                        }
                        if (!sentViaLiveGuard) {
                            // Live location was revoked concurrently after activeSubscriptions.remove(id);
                            // send opaque CLOSE directly so the relay stops streaming.
                            val closeQueued = runCatching { webSocket.send(message) }.getOrDefault(false)
                            if (!closeQueued) {
                                sockets.connections.remove(relayUrl, webSocket)
                                sockets.subscriptions.remove(relayUrl)
                                webSocket.cancel()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to unsubscribe from relay")
                    }
                }
            }
        }
    }

    fun unsubscribeOwner(owner: String) {
        activeSubscriptions.values
            .filter { it.owner == owner }
            .map { it.id }
            .forEach(::unsubscribe)
    }

    /** Ends every subscription that depends on the live location. */
    fun revokeLiveLocation() {
        val liveSubscriptionIds = activeSubscriptions.values
            .filter { it.liveLocationToken != null }
            .mapTo(mutableSetOf()) { it.id }
        closeSubscriptionsOnConnectedRelays(liveSubscriptionIds)
        liveSubscriptionIds.forEach { id ->
            activeSubscriptions.remove(id)
            messageHandlers.remove(id)
        }
        sockets.subscriptions.replaceAll { _, ids -> ids - liveSubscriptionIds }
    }

    /** Forgets all subscriptions without telling the relays. */
    fun clear() {
        activeSubscriptions.clear()
        messageHandlers.clear()
        sockets.subscriptions.clear()
    }

    /**
     * Privacy teardown is allowed to bypass an already-revoked token solely to stop
     * server-side delivery. Live subscription IDs are opaque, so CLOSE carries no
     * geohash. If a CLOSE cannot be queued, fail closed by dropping that socket.
     */
    private fun closeSubscriptionsOnConnectedRelays(subscriptionIds: Set<String>) {
        if (subscriptionIds.isEmpty()) return

        val closeTargets = NostrLiveSubscriptionPrivacy.closeTargets(
            liveSubscriptionIds = subscriptionIds,
            subscriptionsByRelay = sockets.subscriptions,
        )
        closeTargets.forEach { (relayUrl, relaySubscriptionIds) ->
            val webSocket = sockets.connections[relayUrl] ?: return@forEach
            for (subscriptionId in relaySubscriptionIds) {
                val message = sockets.encode(NostrRequest.Close(subscriptionId))
                val closeQueued = runCatching { sockets.sendOnCurrentRoute(relayUrl, webSocket, message) }
                    .getOrDefault(false)
                if (!closeQueued) {
                    sockets.connections.remove(relayUrl, webSocket)
                    sockets.subscriptions.remove(relayUrl)
                    webSocket.cancel()
                    statuses.updateRelayStatus(
                        relayUrl,
                        isConnected = false,
                        error = IllegalStateException("Failed to close revoked subscription")
                    )
                    if (state.desiredConnected.get() && relayUrl in leases.nonLiveRelayUrls) {
                        connector.launchConnect(scope, relayUrl, liveLocationToken = null)
                    }
                    break
                }
            }
        }
    }
}
