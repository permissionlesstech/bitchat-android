package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.net.ArtiTorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** What [RelayConnector] reports. Sockets that were closed or replaced on purpose report nothing. */
internal interface RelaySocketEvents {
    fun onOpen(relayUrl: String, webSocket: WebSocket)
    fun onMessage(relayUrl: String, message: String)
    fun onDisconnected(relayUrl: String, error: Throwable, liveLocationToken: Long?)
    fun onConnectFailed(relayUrl: String, error: Throwable, liveLocationToken: Long?)
}

/**
 * Opens relay sockets, at most one per relay and only to relays that [RelayLeaseRegistry] allows.
 * Reconnecting after a failure is up to [RelayReconnectScheduler].
 */
internal class RelayConnector(
    private val webSocketFactory: () -> WebSocket.Factory,
    private val awaitTorRoute: suspend (Long) -> Boolean,
    private val scope: CoroutineScope,
    private val state: RelaySessionState,
    private val leases: RelayLeaseRegistry,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val liveLocationJobs: LiveLocationConnectionJobs,
    private val events: RelaySocketEvents
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    fun connectAll(relayUrls: List<String>) {
        scope.launch {
            relayUrls.forEach { url ->
                val (allowed, liveToken) = leases.authorizeRelayConnection(url)
                if (allowed) launchConnect(this, url, liveToken)
            }
        }
    }

    fun ensureConnectionsFor(
        relayUrls: Set<String>,
        liveLocationToken: Long? = null
    ) {
        if (!isNetworkActionAllowed(liveLocationToken)) return
        statuses.addMissing(relayUrls)

        if (!state.desiredConnected.get()) return
        val job = scope.launch {
            if (!state.desiredConnected.get() ||
                !isNetworkActionAllowed(liveLocationToken)
            ) return@launch
            relayUrls.forEach { relayUrl ->
                launch {
                    if (state.desiredConnected.get() &&
                        !sockets.connections.containsKey(relayUrl) &&
                        isNetworkActionAllowed(liveLocationToken)
                    ) {
                        connectToRelay(relayUrl, liveLocationToken)
                    }
                }
            }
        }
        liveLocationJobs.track(job, liveLocationToken)
    }

    fun launchConnect(parent: CoroutineScope, relayUrl: String, liveLocationToken: Long?) {
        val job = parent.launch { connectToRelay(relayUrl, liveLocationToken) }
        liveLocationJobs.track(job, liveLocationToken)
    }

    /**
     * Runs [action] if the relay may be contacted. Losing access to the live location cancels it
     * when the relay depends on that access. The job is registered before access is checked again,
     * so that a revocation at any moment is seen either by the check or by the job.
     */
    fun launchIfAllowed(
        parent: CoroutineScope,
        url: String,
        action: suspend (liveToken: Long?) -> Unit
    ) {
        val (allowed, liveToken) = leases.authorizeRelayConnection(url)
        if (!allowed) return
        val job = parent.launch(start = CoroutineStart.LAZY) {
            if (leases.authorizeRelayConnection(url, liveToken).first) action(liveToken)
        }
        liveLocationJobs.track(job, liveToken)
        job.start()
    }

    suspend fun connectToRelay(
        urlString: String,
        liveLocationToken: Long? = null
    ) {
        if (!state.desiredConnected.get()) return
        if (!state.networkAvailable.get()) return
        val (allowed, connectionToken) = leases.authorizeRelayConnection(urlString, liveLocationToken)
        if (!allowed) return
        // Skip if we already have a connection
        if (sockets.connections.containsKey(urlString)) {
            return
        }

        // When Tor mode is enabled but Arti is still bootstrapping, wait for the SOCKS route
        // instead of hammering an unbound localhost port and triggering failing reconnect storms.
        val ready = awaitTorRoute(30_000L)
        if (!state.desiredConnected.get() ||
            !state.networkAvailable.get() ||
            sockets.connections.containsKey(urlString)
        ) {
            return
        }
        val (stillAllowed, currentToken) = leases.authorizeRelayConnection(urlString, connectionToken)
        if (!stillAllowed) return
        if (!ready) {
            // Schedule normal backoff retry so slow Tor recovery never leaves relays permanently offline.
            handleConnectionCreationFailure(
                urlString,
                IllegalStateException("Tor SOCKS route not ready within 30s"),
                currentToken
            )
            return
        }

        try {
            val request = Request.Builder()
                .url(urlString)
                .build()

            val started = runNetworkAction(currentToken) {
                if (!leases.authorizeRelayConnection(urlString, currentToken).first) return@runNetworkAction
                val route = ArtiTorManager.getInstance().routeGeneration()
                // Resolved per connection to honor Tor
                val client = webSocketFactory()
                if (ArtiTorManager.getInstance().routeGeneration() != route) return@runNetworkAction
                val webSocket = client.newWebSocket(
                    request,
                    RelayWebSocketListener(urlString, currentToken)
                )
                sockets.socketRoutes[webSocket] = route
                val existing = sockets.connections.putIfAbsent(urlString, webSocket)
                when {
                    existing != null -> {
                        sockets.socketRoutes.remove(webSocket)
                        webSocket.close(1000, "Duplicate connection")
                    }
                    !state.desiredConnected.get() ||
                        !leases.authorizeRelayConnection(urlString, currentToken).first -> {
                        sockets.connections.remove(urlString, webSocket)
                        sockets.socketRoutes.remove(webSocket)
                        webSocket.cancel()
                    }
                    else -> retireIfRouteChanged(urlString, webSocket, currentToken)
                }
            }
            if (!started) return

        } catch (e: Exception) {
            Log.e(TAG, "Failed to create WebSocket connection")
            handleConnectionCreationFailure(urlString, e, currentToken)
        }
    }

    private fun retireIfRouteChanged(
        relayUrl: String,
        webSocket: WebSocket,
        liveLocationToken: Long?
    ): Boolean {
        if (sockets.isOnCurrentRoute(webSocket)) return false
        Log.w(TAG, "Dropped a relay socket of an earlier network route")
        sockets.socketRoutes.remove(webSocket)
        webSocket.cancel()
        if (sockets.connections.remove(relayUrl, webSocket)) {
            sockets.subscriptions.remove(relayUrl)
            statuses.updateRelayStatus(relayUrl, false)
            if (state.desiredConnected.get()) {
                launchConnect(scope, relayUrl, liveLocationToken)
            }
        }
        return true
    }

    private fun handleDisconnection(
        relayUrl: String,
        webSocket: WebSocket,
        error: Throwable,
        liveLocationToken: Long? = null
    ) {
        // Ignore callbacks from intentionally closed or replaced sockets. They must not remove a
        // newer socket or schedule a reconnect after a controlled disconnect/privacy revocation.
        if (!sockets.connections.remove(relayUrl, webSocket)) return
        events.onDisconnected(relayUrl, error, liveLocationToken)
    }

    private fun handleConnectionCreationFailure(
        relayUrl: String,
        error: Throwable,
        liveLocationToken: Long?
    ) {
        if (!state.desiredConnected.get()) return
        events.onConnectFailed(relayUrl, error, liveLocationToken)
    }

    /**
     * WebSocket listener for relay connections
     */
    private inner class RelayWebSocketListener(
        private val relayUrl: String,
        private val liveLocationToken: Long?
    ) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (retireIfRouteChanged(relayUrl, webSocket, liveLocationToken)) return
            if (!state.desiredConnected.get() ||
                sockets.connections[relayUrl] !== webSocket ||
                !isNetworkActionAllowed(liveLocationToken)
            ) {
                sockets.connections.remove(relayUrl, webSocket)
                sockets.socketRoutes.remove(webSocket)
                webSocket.close(1000, "Stale connection")
                return
            }
            events.onOpen(relayUrl, webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (retireIfRouteChanged(relayUrl, webSocket, liveLocationToken)) return
            if (sockets.connections[relayUrl] !== webSocket) return
            events.onMessage(relayUrl, text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Server-initiated close; onClosed will follow
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            sockets.socketRoutes.remove(webSocket)
            val error = Exception("WebSocket closed: $code $reason")
            handleDisconnection(relayUrl, webSocket, error, liveLocationToken)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            sockets.socketRoutes.remove(webSocket)
            Log.e(TAG, "Nostr WebSocket failure")
            handleDisconnection(relayUrl, webSocket, t, liveLocationToken)
        }
    }
}
