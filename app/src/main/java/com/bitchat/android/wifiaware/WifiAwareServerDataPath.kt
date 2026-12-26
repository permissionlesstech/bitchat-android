package com.bitchat.android.wifiaware

import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.system.OsConstants
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/** The serving side of a data path: offers a port to a subscriber and accepts its one socket. */
internal class WifiAwareServerDataPath(
    private val myPeerID: String,
    private val state: WifiAwareServiceState,
    private val sessions: WifiAwareSessions,
    private val directory: WifiAwarePeerDirectory,
    private val roles: WifiAwarePeerRoles,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val cm: ConnectivityManager,
    private val listenerExec: ExecutorService,
    private val linkStarter: WifiAwareLinkStarter,
    private val peerCleanup: WifiAwarePeerCleanup,
    private val publishSnapshot: () -> Unit
) {
    @RequiresApi(Build.VERSION_CODES.Q)
    fun offerServerPathIfAppropriate(peerId: String, peerHandle: PeerHandle) {
        val pubSession = sessions.publish ?: return
        if (peerId.isBlank() || peerId == myPeerID || !roles.amIServerFor(peerId)) return
        if (!connectionTracker.isConnectionAttemptAllowed(peerId)) return

        handleSubscriberPing(pubSession, peerHandle)
    }

    /**
     * Handles subscriber ping: spawns a server socket and responds with connection info.
     *
     * @param pubSession The current publish discovery session
     * @param peerHandle The handle for the peer that pinged us
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun handleSubscriberPing(
        pubSession: PublishDiscoverySession,
        peerHandle: PeerHandle
    ) {
        val peerId = directory.peerIdOf(peerHandle) ?: return
        if (!roles.amIServerFor(peerId)) return

        if (connectionTracker.isConnected(peerId)) {
            return
        }
        if (connectionTracker.hasOpenServerSocket(peerId)) {
            return
        }
        if (connectionTracker.hasPendingDataPathRequest(peerId)) {
            return
        }
        if (!connectionTracker.addPendingConnection(peerId)) {
            return
        }

        val ss = openServerSocket() ?: run {
            peerCleanup.handleNetworkFailure(peerId)
            return
        }
        connectionTracker.addServerSocket(peerId, ss)
        val port = ss.localPort

        requestNetwork(pubSession, peerHandle, peerId, ss, port)
        sendServerReady(pubSession, peerHandle, peerId, port)
    }

    private fun openServerSocket(): ServerSocket? {
        val ss = ServerSocket()
        return try {
            ss.reuseAddress = true
            val anyIpv6 = Inet6Address.getByAddress(ByteArray(16))
            ss.bind(InetSocketAddress(anyIpv6, 0))
            ss
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind server socket", e)
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun requestNetwork(
        pubSession: PublishDiscoverySession,
        peerHandle: PeerHandle,
        peerId: String,
        ss: ServerSocket,
        port: Int
    ) {
        val spec = WifiAwareNetworkSpecifier.Builder(pubSession, peerHandle)
            .setPskPassphrase(WifiAwareDataPathRequest.PSK)
            .setPort(port)
            .setTransportProtocol(OsConstants.IPPROTO_TCP)
            .build()
        val req = WifiAwareDataPathRequest.build(spec)
        val cb = AcceptCallback(pubSession, peerHandle, peerId, ss)

        connectionTracker.addNetworkCallback(peerId, cb)
        try {
            // use requestNetwork with a timeout to trigger onUnavailable if it fails
            cm.requestNetwork(req, cb, WifiAwareDataPathRequest.TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "SERVER: ConnectivityManager.requestNetwork threw exception", e)
            connectionTracker.disconnect(peerId)
        }
    }

    private fun sendServerReady(
        pubSession: PublishDiscoverySession,
        peerHandle: PeerHandle,
        peerId: String,
        port: Int
    ) {
        val readyId = WifiAwareDiscoveryMessages.nextMessageId()
        val readyPayload = WifiAwareDiscoveryMessages.serverReady(port, myPeerID)
        Handler(Looper.getMainLooper()).post {
            try {
                pubSession.sendMessage(peerHandle, readyId, readyPayload)
            } catch (e: Exception) {
                Log.e(TAG, "PUBLISH: failed to send server-ready to ${peerId.take(8)}", e)
            }
        }
    }

    /** Accepts the socket of the peer once the network is up. */
    private inner class AcceptCallback(
        private val pubSession: PublishDiscoverySession,
        private val peerHandle: PeerHandle,
        private val peerId: String,
        private val ss: ServerSocket
    ) : ConnectivityManager.NetworkCallback() {
        @Volatile private var activeSocket: SyncedSocket? = null
        private val acceptStarted = AtomicBoolean(false)

        override fun onAvailable(network: Network) {
            // Only accept once per network request
            if (!acceptStarted.compareAndSet(false, true)) return
            // Offload the blocking accept() off the callback thread so we never stall
            // the (main-thread) ConnectivityManager callback dispatcher.
            listenerExec.execute {
                try {
                    try { ss.soTimeout = ACCEPT_TIMEOUT_MS } catch (_: Exception) {}
                    val client = ss.accept()
                    try { network.bindSocket(client) } catch (e: Exception) { Log.w(TAG, "Server bindSocket EPERM: ${e.message}") }
                    client.keepAlive = true
                    Log.i(TAG, "Connected to ${peerId.take(8)} (server)")
                    val synced = SyncedSocket(client)
                    activeSocket = synced
                    connectionTracker.onClientConnected(peerId, synced)
                    publishSnapshot()
                    // We only ever accept a single data socket per server request. Close the
                    // listening ServerSocket now so it can't block a future re-serve (its
                    // presence makes hasOpenServerSocket() true for the life of the process)
                    // and so we free the fd/port promptly.
                    connectionTracker.closeServerSocket(peerId)
                    linkStarter.start(synced, peerId) { msgId ->
                        pubSession.sendMessage(peerHandle, msgId, ByteArray(0))
                    }
                } catch (ioe: IOException) {
                    if (!ss.isClosed && state.isActive) {
                        Log.e(TAG, "SERVER: accept failed for ${peerId.take(8)}", ioe)
                        peerCleanup.handleNetworkFailure(peerId)
                    }
                }
            }
        }

        override fun onUnavailable() {
            Log.e(TAG, "SERVER: failed to acquire Aware network for ${peerId.take(8)}")
            peerCleanup.handleNetworkFailure(peerId)
        }

        override fun onLost(network: Network) {
            peerCleanup.handlePeerDisconnection(peerId, activeSocket)
            Log.i(TAG, "Disconnected from ${peerId.take(8)} (server: network lost)")
        }
    }

    private companion object {
        const val TAG = "WifiAwareServerDataPath"
        const val ACCEPT_TIMEOUT_MS = 30_000
    }
}
