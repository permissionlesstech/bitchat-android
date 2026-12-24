package com.bitchat.android.mesh.bluetooth

/** Finds the links that lead to a peer, and which of them to use. */
internal class BluetoothPeerLinkSelector(private val connectionTracker: BluetoothConnectionTracker) {
    fun observedPeerOf(conn: BluetoothConnectionTracker.DeviceConnection): String? =
        conn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(conn.device.address)

    fun matchesPeer(
        conn: BluetoothConnectionTracker.DeviceConnection,
        targetPeerID: String
    ): Boolean =
        conn.observedPeerID == targetPeerID ||
            (conn.observedPeerID == null &&
                connectionTracker.getObservedPeerForAddress(conn.device.address) == targetPeerID)

    fun findServerTargetForPeer(targetPeerID: String): BluetoothConnectionTracker.DeviceConnection? =
        connectionTracker.getSubscribedServerConnections()
            .filter { matchesPeer(it, targetPeerID) }
            .maxByOrNull { it.freshnessAt }

    fun findClientTargetForPeer(targetPeerID: String): BluetoothConnectionTracker.DeviceConnection? =
        connectionTracker.getClientConnections()
            .filter { it.isReady && matchesPeer(it, targetPeerID) }
            .maxByOrNull { it.freshnessAt }

    fun hasPeerConnection(targetPeerID: String): Boolean =
        findServerTargetForPeer(targetPeerID) != null || findClientTargetForPeer(targetPeerID) != null

    /** The link that a packet for this peer tries first, unless it is live media. */
    fun preferredLinkForPeer(targetPeerID: String): BluetoothConnectionTracker.DeviceConnection? {
        val client = findClientTargetForPeer(targetPeerID)
        val server = findServerTargetForPeer(targetPeerID)
        return if (isClientFirst(client, server, preferClient = false)) client else server
    }

    /** Which of a peer's two links goes first: the preferred one, unless the other is far fresher. */
    fun isClientFirst(
        client: BluetoothConnectionTracker.DeviceConnection?,
        server: BluetoothConnectionTracker.DeviceConnection?,
        preferClient: Boolean
    ): Boolean = when {
        client == null -> false
        server == null -> true
        preferClient -> client.freshnessAt + STALE_PREFERRED_LINK_GAP_MS >= server.freshnessAt
        else -> client.freshnessAt > server.freshnessAt + STALE_PREFERRED_LINK_GAP_MS
    }

    companion object {
        /**
         * If one BLE role for a peer has observed a direct ANNOUNCE more than this much more
         * recently than the other (e.g. after a peer restart or RPA rotation), prefer the fresher
         * link over the stale role even when preferClient/server is requested.
         */
        const val STALE_PREFERRED_LINK_GAP_MS = 30_000L
    }
}
