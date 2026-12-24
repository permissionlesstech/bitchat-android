package com.bitchat.android.wifiaware

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/** The connecting side of a data path: follows a publisher's offer and opens a socket to it. */
internal class WifiAwareClientDataPath(
    private val myPeerID: String,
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
    /**
     * Handles a "server ready" message from a publishing peer and initiates a client connection.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun handleServerReady(
        peerHandle: PeerHandle,
        payload: ByteArray
    ) {
        if (!WifiAwareDiscoveryMessages.hasServerReadyPort(payload)) {
            return
        }

        val peerId = resolveServerReadyPeerId(peerHandle, payload) ?: return
        if (peerId == myPeerID) return
        if (roles.amIServerFor(peerId)) return
        if (connectionTracker.peerSockets.containsKey(peerId)) {
            return
        }
        val cancelledServerOffers = connectionTracker.cancelPendingServerDataPaths(peerId)
        if (cancelledServerOffers.isNotEmpty()) {
            val cancelled = cancelledServerOffers.joinToString(", ") { it.take(8) }
            Log.d(TAG, "CLIENT: preempted pending server offer(s) for $cancelled to connect ${peerId.take(8)}")
        }
        if (connectionTracker.hasPendingDataPathRequest(peerId)) {
            return
        }
        if (!connectionTracker.addPendingConnection(peerId)) {
            return
        }

        val port = WifiAwareDiscoveryMessages.serverReadyPort(payload)

        val subSession = sessions.subscribe ?: run {
            Log.d(TAG, "CLIENT: subscribe session missing for server-ready from ${peerId.take(8)}")
            connectionTracker.removePendingConnection(peerId)
            return
        }
        val spec = WifiAwareNetworkSpecifier.Builder(subSession, peerHandle)
            .setPskPassphrase(WifiAwareDataPathRequest.PSK)
            .build()
        val req = WifiAwareDataPathRequest.build(spec)
        val cb = ConnectCallback(peerHandle, peerId, port)

        connectionTracker.addNetworkCallback(peerId, cb)
        try {
            cm.requestNetwork(req, cb, WifiAwareDataPathRequest.TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "CLIENT: ConnectivityManager.requestNetwork threw exception", e)
            connectionTracker.disconnect(peerId)
        }
    }

    private fun resolveServerReadyPeerId(peerHandle: PeerHandle, payload: ByteArray): String? {
        val advertisedPeerId = WifiAwareDiscoveryMessages.serverReadyPeerId(payload)
        val mappedPeerId = directory.peerIdOf(peerHandle)?.takeIf { it.isNotBlank() }
        val peerId = advertisedPeerId ?: mappedPeerId
        if (peerId == null) {
            return null
        }

        directory.setPeerId(peerHandle, peerId)
        directory.setSubscribeHandle(peerId, peerHandle)
        directory.rememberDiscovered(peerId)
        return peerId
    }

    /** Use scoped IPv6 if interface name is available */
    private fun withScope(addr: Inet6Address, iface: String?): Inet6Address {
        if (iface == null || addr.scopeId != 0) return addr
        return try {
            Inet6Address.getByAddress(null, addr.address, NetworkInterface.getByName(iface))
        } catch (e: Exception) {
            addr
        }
    }

    private fun connectAwareClientSocket(
        network: Network,
        scopedAddr: Inet6Address,
        port: Int,
        peerId: String
    ): Socket {
        var lastFailure: IOException? = null
        for (attempt in 1..CLIENT_SOCKET_ATTEMPTS) {
            val delayMs = if (attempt == 1) CLIENT_SOCKET_READY_DELAY_MS else CLIENT_SOCKET_RETRY_DELAY_MS
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted before Wi-Fi Aware socket connect")
                }
            }

            var sock: Socket? = null
            try {
                sock = network.socketFactory.createSocket()
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.connect(InetSocketAddress(scopedAddr, port), CLIENT_CONNECT_TIMEOUT_MS)
                return sock
            } catch (e: IOException) {
                lastFailure = e
                try { sock?.close() } catch (_: Exception) { }
                if (attempt < CLIENT_SOCKET_ATTEMPTS) {
                    Log.d(TAG, "CLIENT: socket attempt $attempt/$CLIENT_SOCKET_ATTEMPTS failed for ${peerId.take(8)}: ${e.message}")
                }
            }
        }

        throw lastFailure ?: IOException("Wi-Fi Aware socket connect failed without an exception")
    }

    /** Connects to the peer once the network is up and its address is known. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private inner class ConnectCallback(
        private val peerHandle: PeerHandle,
        private val peerId: String,
        /** The port of the offer, for networks that do not state one. */
        private val port: Int
    ) : ConnectivityManager.NetworkCallback() {
        @Volatile private var activeSocket: SyncedSocket? = null
        private val connectStarted = AtomicBoolean(false)

        override fun onAvailable(network: Network) {
            // Do not bind process for Aware; use per-socket binding instead
        }

        override fun onUnavailable() {
            Log.e(TAG, "CLIENT: failed to acquire Aware network for ${peerId.take(8)}")
            roles.onClientFailed(peerId)
            peerCleanup.handleNetworkFailure(peerId)
        }

        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
            if (connectionTracker.peerSockets.containsKey(peerId)) return
            val info = (nc.transportInfo as? WifiAwareNetworkInfo) ?: return
            val addr = info.peerIpv6Addr as? Inet6Address ?: return
            val connectPort = if (info.port > 0) info.port else port
            // onCapabilitiesChanged can fire multiple times; only connect once
            if (!connectStarted.compareAndSet(false, true)) return

            val lp = cm.getLinkProperties(network)
            val iface = lp?.interfaceName

            // Offload the blocking connect() off the callback thread.
            listenerExec.execute {
                try {
                    val sock = connectAwareClientSocket(network, withScope(addr, iface), connectPort, peerId)
                    Log.i(TAG, "Connected to ${peerId.take(8)} (client)")

                    val synced = SyncedSocket(sock)
                    activeSocket = synced
                    connectionTracker.onClientConnected(peerId, synced)
                    publishSnapshot()
                    roles.onClientConnected(peerId)
                    linkStarter.start(synced, peerId) { msgId ->
                        sessions.subscribe?.sendMessage(peerHandle, msgId, ByteArray(0))
                    }
                } catch (ioe: IOException) {
                    Log.e(TAG, "CLIENT: socket connect failed to ${peerId.take(8)}", ioe)
                    roles.onClientFailed(peerId)
                    peerCleanup.handleNetworkFailure(peerId)
                }
            }
        }

        override fun onLost(network: Network) {
            peerCleanup.handlePeerDisconnection(peerId, activeSocket)
            Log.i(TAG, "Disconnected from ${peerId.take(8)} (client: network lost)")
        }
    }

    private companion object {
        const val TAG = "WifiAwareClientDataPath"
        const val CLIENT_CONNECT_TIMEOUT_MS = 7_000
        const val CLIENT_SOCKET_READY_DELAY_MS = 750L
        const val CLIENT_SOCKET_RETRY_DELAY_MS = 750L
        const val CLIENT_SOCKET_ATTEMPTS = 3
    }
}
