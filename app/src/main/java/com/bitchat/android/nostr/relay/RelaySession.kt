package com.bitchat.android.nostr.relay

import android.content.Context
import android.util.Log
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorCircuits
import com.bitchat.android.nostr.dm.DirectMessageRelays
import com.bitchat.android.nostr.dm.PendingGiftWraps
import com.bitchat.android.nostr.geohash.GeohashRelays
import com.bitchat.android.nostr.relay.NostrRelayManager.Relay
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/**
 * Wires the parts of the relay layer together and runs what involves all of them: connecting,
 * disconnecting, losing access to the live location, and the panic wipe.
 */
internal class RelaySession(
    webSocketFactory: () -> WebSocket.Factory,
    private val scope: CoroutineScope,
    monotonicClockMs: () -> Long,
    awaitTorRoute: suspend (Long) -> Boolean,
    torCircuits: Flow<TorCircuits>,
    tryTorCircuit: suspend (host: String, port: Int) -> Unit,
    backgroundStateFlow: StateFlow<Boolean>?,
    closestRelaysForGeohash: (String, Int) -> List<String>,
    ephemeralUplinkIdleTimeoutMs: Long
) {
    private companion object {
        const val TAG = "NostrRelayManager"
        const val MAX_QUEUED_EVENTS = 500
    }

    private val sessionLock = Any()
    private val panicReconnectWithheld = AtomicBoolean(false)

    // Shared by several parts below
    private val state = RelaySessionState()
    private val appEnvironment = RelayAppEnvironment(backgroundStateFlow)
    private val relaysList = mutableListOf<Relay>()
    val activeSubscriptions = ConcurrentHashMap<String, SubscriptionInfo>() // subscription ID -> info
    // Bounded per-relay delivery queue for reconnect reliability.
    val messageQueue = NostrPendingEventQueue(MAX_QUEUED_EVENTS, monotonicClockMs)
    private val publishConfirmations = NostrPublishConfirmations()
    private val eventDeduplicator = NostrEventDeduplicator.getInstance()
    private val liveLocationJobs = LiveLocationConnectionJobs()

    val leases = RelayLeaseRegistry()
    val sockets = RelaySockets()
    val statuses = RelayStatusList(relaysList, monotonicClockMs)
    val connector = RelayConnector(
        webSocketFactory, awaitTorRoute, scope, state, leases, sockets, statuses, liveLocationJobs, SocketEvents()
    )
    private val reconnects = RelayReconnectScheduler(
        relaysList, scope, monotonicClockMs, state, appEnvironment, leases, sockets, statuses, connector,
        liveLocationJobs, activeSubscriptions
    )
    private val torProbe = TorRelayProbe(
        relaysList, scope, state, appEnvironment, leases, sockets, connector, reconnects, tryTorCircuit
    )
    private val connectivity = RelayConnectivityMonitor(scope, state, appEnvironment, reconnects)
    val releaser = UnusedRelayReleaser(leases, sockets, statuses, reconnects, activeSubscriptions)
    val geohashRelays = GeohashRelays(leases, connector, releaser, closestRelaysForGeohash)
    val ephemeralUplinks = EphemeralRelayUplinks(
        scope, leases, messageQueue, statuses, connector, releaser, closestRelaysForGeohash,
        ephemeralUplinkIdleTimeoutMs
    )
    val publisher = RelayPublisher(
        scope, monotonicClockMs, sockets, statuses, messageQueue, ephemeralUplinks
    )
    val directMessages = DirectMessageRelays(
        scope, leases, messageQueue, connector, releaser, publisher, publishConfirmations
    )
    val subscriptions = RelaySubscriptions(
        activeSubscriptions, scope, state, leases, sockets, statuses, connector, reconnects
    )
    val subscriptionValidator = RelaySubscriptionValidator(
        activeSubscriptions, scope, state, appEnvironment, sockets, subscriptions
    )
    private val inbound = RelayInboundDispatcher(
        scope, activeSubscriptions, subscriptions, sockets, statuses, publishConfirmations, eventDeduplicator
    )

    init {
        try {
            relaysList.addAll(DEFAULT_RELAYS.map { Relay(it) })
            leases.nonLiveRelayUrls.addAll(DEFAULT_RELAYS)
            statuses.updateRelaysList()
            statuses.updateConnectionStatus()
            LiveLocationPrivacyGate.addRevocationListener(::revokeLiveLocationAccess)
            scope.launch {
                ArtiTorManager.getInstance().routeChanges.collect {
                    resetAllConnections()
                }
            }
            scope.launch { torProbe.followTorHealth(torCircuits) }
            if (backgroundStateFlow != null) {
                connectivity.ensureBackgroundObserverRegistered()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize NostrRelayManager: ${e.message}", e)
            // Initialize with empty list as fallback
            statuses.publishNothing()
        }
    }

    private inner class SocketEvents : RelaySocketEvents {
        override fun onOpen(relayUrl: String, webSocket: WebSocket) {
            reconnects.cancelReconnect(relayUrl)
            reconnects.unthrottle(relayUrl)
            statuses.updateRelayStatus(relayUrl, true)

            // Restore all active subscriptions for this relay
            subscriptions.restoreSubscriptionsForRelay(relayUrl, webSocket)

            publisher.sendPendingEvents(relayUrl, webSocket)
        }

        override fun onMessage(relayUrl: String, message: String) =
            inbound.handleMessage(message, relayUrl)

        override fun onDisconnected(relayUrl: String, error: Throwable, liveLocationToken: Long?) {
            publishConfirmations.onRelayGone(relayUrl)
            sockets.subscriptions.remove(relayUrl)
            reconnects.onConnectionLost(relayUrl, error, liveLocationToken)
        }

        override fun onConnectFailed(relayUrl: String, error: Throwable, liveLocationToken: Long?) =
            reconnects.onConnectionLost(relayUrl, error, liveLocationToken)
    }

    /** Lets the relays follow network changes and the app moving to the background. */
    fun attach(context: Context) {
        appEnvironment.appContext = context.applicationContext
        connectivity.ensureNetworkCallbackRegistered()
        connectivity.ensureBackgroundObserverRegistered()
    }

    /**
     * Connect to all configured relays
     */
    fun connect() {
        state.desiredConnected.set(true)
        connectivity.ensureNetworkCallbackRegistered()
        val relayUrls = statuses.relayUrls()
        Log.i(TAG, "Connecting to ${relayUrls.size} Nostr relays")
        connector.connectAll(relayUrls)

        // Start periodic subscription validation
        subscriptionValidator.startSubscriptionValidation()
    }

    /**
     * Disconnect from all relays
     */
    fun disconnect() {
        Log.i(TAG, "Disconnecting from all Nostr relays")
        state.desiredConnected.set(false)

        // Stop subscription validation
        subscriptionValidator.stopSubscriptionValidation()
        reconnects.cancelAll()
        liveLocationJobs.cancelAll()
        torProbe.cancelOpenRelayTries()

        sockets.closeAll()
        publishConfirmations.failAll()

        // Preserve logical subscriptions for controlled resets, but forget per-socket state.
        sockets.subscriptions.clear()
        synchronized(relaysList) {
            relaysList.forEach {
                it.isConnected = false
                it.nextReconnectTime = null
            }
        }
        statuses.updateRelaysList()
        statuses.updateConnectionStatus()
    }

    /**
     * Manually retry connection to a specific relay
     */
    fun retryConnection(relayUrl: String) {
        val relay = synchronized(relaysList) { relaysList.find { it.url == relayUrl } } ?: return
        state.desiredConnected.set(true)
        val (allowed, liveToken) = leases.authorizeRelayConnection(relayUrl)
        if (!allowed) return

        // Reset reconnection attempts
        synchronized(relaysList) {
            relay.reconnectAttempts = 0
            relay.nextReconnectTime = null
        }

        // Disconnect if connected
        reconnects.cancel(relayUrl)
        sockets.connections.remove(relayUrl)?.close(1000, "Manual retry")

        // Attempt immediate reconnection
        connector.launchConnect(scope, relayUrl, liveToken)
    }

    /**
     * Reset all relay connections
     * This will automatically restore all subscriptions when reconnected
     */
    fun resetAllConnections() {
        synchronized(sessionLock) {
            val shouldReconnect = state.desiredConnected.get()
            disconnect()

            // Reset all relay states
            synchronized(relaysList) {
                relaysList.forEach { relay ->
                    relay.reconnectAttempts = 0
                    relay.nextReconnectTime = null
                    relay.lastError = null
                }
            }

            // Reconnect only when connectivity was desired before the controlled reset.
            if (shouldReconnect) connect()
        }
    }

    fun reconnectDisconnectedRelays(resetBackoff: Boolean) =
        reconnects.reconnectDisconnectedRelays(resetBackoff)

    private fun revokeLiveLocationAccess() {
        liveLocationJobs.cancelAll()
        subscriptions.revokeLiveLocation()
        messageQueue.removeLiveLocationEvents()

        val liveOnlyRelayUrls = leases.revokeLiveLocation(messageQueue)
        liveOnlyRelayUrls.forEach { relayUrl ->
            reconnects.unthrottle(relayUrl)
            sockets.connections.remove(relayUrl)?.cancel()
            sockets.subscriptions.remove(relayUrl)
            reconnects.cancelReconnect(relayUrl)
        }
        statuses.remove(liveOnlyRelayUrls)
        leases.clearLiveLocationRelays()
        statuses.updateRelaysList()
        statuses.updateConnectionStatus()
        reconnects.wakeDegradedBackgroundRelays()
    }

    /**
     * Clear all subscription tracking, message handlers, routing caches, and queued messages.
     * Intended for panic/reset flows prior to reconnecting and re-subscribing from scratch.
     */
    fun clearAllSubscriptions() {
        try {
            subscriptions.clear()

            // Clear routing caches (per-geohash relay selections)
            leases.clearGeohashRoutes()

            // Clear any queued messages waiting to be sent
            messageQueue.clear()

            Log.i(TAG, "Cleared all Nostr subscriptions and routing caches")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear subscriptions: ${e.message}")
        }
    }

    fun clearDeduplicationCache() {
        eventDeduplicator.clear()
    }

    /**
     * Clear all subscription tracking, deduplication cache, message queue, and connections for panic mode.
     *
     * When [reconnect] is true and connectivity was desired, comes back online from scratch on the
     * default relays. Pass false to stay offline when the wipe could not be confirmed.
     */
    fun clearAllOnPanic(reconnect: Boolean) {
        synchronized(sessionLock) {
            try {
                val wantedConnected = state.desiredConnected.get() || panicReconnectWithheld.get()
                clearAllSubscriptions()
                clearDeduplicationCache()
                PendingGiftWraps.clear()
                disconnect()
                forgetSessionRelays()
                // Remembered so a retried wipe that is confirmed can still come back online.
                panicReconnectWithheld.set(wantedConnected && !reconnect)
                if (wantedConnected && reconnect) {
                    connect()
                }
                Log.w(TAG, "🚨 Cleared NostrRelayManager subscriptions, cache, and connections for panic mode")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear NostrRelayManager on panic: ${e.message}")
            }
        }
    }

    /**
     * Drop every relay the wiped session added. Geohash-selected relays are chosen by proximity,
     * so reconnecting to them would tie the fresh identity to the previous session's locations.
     */
    private fun forgetSessionRelays() {
        leases.forgetSession()
        synchronized(relaysList) {
            relaysList.clear()
            relaysList.addAll(DEFAULT_RELAYS.map { Relay(it) })
        }
        statuses.updateRelaysList()
        statuses.updateConnectionStatus()
    }
}
