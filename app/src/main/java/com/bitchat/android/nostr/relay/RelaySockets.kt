package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.nostr.protocol.NostrRequest
import java.util.concurrent.ConcurrentHashMap
import okhttp3.WebSocket

/**
 * The current socket of each relay, the network route it was opened on, and the subscriptions the
 * relay was told about on it. Nothing is ever sent on a socket of an earlier route.
 */
internal class RelaySockets {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    val connections = ConcurrentHashMap<String, WebSocket>()
    val socketRoutes = ConcurrentHashMap<WebSocket, Long>()
    val subscriptions = ConcurrentHashMap<String, Set<String>>() // relay URL -> subscription IDs

    private val gson by lazy { NostrRequest.createGson() }

    fun encode(request: NostrRequest): String = gson.toJson(request, NostrRequest::class.java)

    fun isOnCurrentRoute(webSocket: WebSocket): Boolean =
        socketRoutes[webSocket] == ArtiTorManager.getInstance().routeGeneration()

    fun sendOnCurrentRoute(relayUrl: String, webSocket: WebSocket, message: String): Boolean {
        if (!isOnCurrentRoute(webSocket)) {
            Log.w(TAG, "Refused send on relay socket from earlier network route")
            connections.remove(relayUrl, webSocket)
            socketRoutes.remove(webSocket)
            subscriptions.remove(relayUrl)
            webSocket.cancel()
            return false
        }
        return webSocket.send(message)
    }

    /** Leaves [subscriptions] to the caller. */
    fun closeAll() {
        val sockets = buildList { connections.values.forEach { add(it) } }
        connections.clear()
        sockets.forEach { webSocket ->
            socketRoutes.remove(webSocket)
            webSocket.close(1000, "Manual disconnect")
        }
    }
}
