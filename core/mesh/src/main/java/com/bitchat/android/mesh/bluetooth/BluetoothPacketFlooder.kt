package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection
import com.bitchat.android.mesh.graph.MeshGraphService
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.toHexString

/** Sends a packet to every peer in reach, except the one who wrote it and the one it came from. */
internal class BluetoothPacketFlooder(
    private val myPeerID: String,
    private val connectionTracker: BluetoothConnectionTracker,
    private val peerLinks: BluetoothPeerLinkSelector,
    private val sendQueue: BluetoothLinkSendQueue,
    private val relayLog: BluetoothRelayLog
) {
    /** Returns whether at least one link accepted the packet. */
    fun flood(
        routed: RoutedPacket,
        data: ByteArray,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?,
        logCtx: BluetoothRelayLogContext,
        liveMedia: Boolean,
        deadlineNs: Long,
        livePriority: Int
    ): Boolean =
        Flood(routed, data, gattServer, characteristic, logCtx, liveMedia, deadlineNs, livePriority).send()

    /** One packet on its way to everyone, and whom it has reached so far. */
    private inner class Flood(
        private val routed: RoutedPacket,
        private val data: ByteArray,
        private val gattServer: BluetoothGattServer?,
        private val characteristic: BluetoothGattCharacteristic?,
        private val logCtx: BluetoothRelayLogContext,
        private val liveMedia: Boolean,
        private val deadlineNs: Long,
        private val livePriority: Int
    ) {
        private val subscribedServers = connectionTracker.getSubscribedServerConnections()
        private val clientConnections = connectionTracker.getClientConnections()
        private val senderID = routed.packet.senderID.toHexString()
        private val sentAddresses = HashSet<String>()
        private val servedPeers = mutableSetOf<String>()
        private var accepted = false

        // Relaying live video to a neighbor that hears the origin directly only spends airtime
        // on a duplicate, so those neighbors are pruned (mesh graph from verified announcements).
        private val pruneOriginNeighbors =
            MessageType.fromValue(routed.packet.type) == MessageType.VIDEO_FRAME && senderID != myPeerID
        private val prunedClients = mutableListOf<DeviceConnection>()
        private val prunedServers = mutableListOf<DeviceConnection>()

        fun send(): Boolean {
            if (liveMedia) {
                sendLiveToServers()
                sendLiveToClients()
            } else {
                sendToServers()
            }
            // If neighbor pruning suppressed every remaining forwarding path (for example, a direct
            // sender-viewer link dropped before mesh-graph announcements refreshed), keep relaying.
            if (!accepted && pruneOriginNeighbors) sendToPruned()
            if (!liveMedia) sendToClients()
            return accepted
        }

        private fun leadsBack(conn: DeviceConnection): Boolean =
            conn.device.address == routed.relayAddress || peerLinks.matchesPeer(conn, senderID)

        private fun prunable(peer: String?): Boolean = pruneOriginNeighbors && peer != null &&
            MeshGraphService.getInstance().isConfirmedNeighbor(senderID, peer)

        /** Server links go first for live media, and a peer reached over one is served. */
        private fun sendLiveToServers() {
            val freshestClientByPeer = freshestClientByPeer()
            subscribedServers.sortedByDescending { it.freshnessAt }.forEach { serverConn ->
                if (leadsBack(serverConn)) return@forEach
                val peer = peerLinks.observedPeerOf(serverConn)
                if (peer != null && peer in servedPeers) return@forEach
                // Defer to a significantly fresher client link for the same peer so an orphaned
                // server connection from before a peer restart cannot shadow the live link.
                val clientFreshness = peer?.let { freshestClientByPeer[it] }
                if (clientFreshness != null &&
                    clientFreshness > serverConn.freshnessAt + BluetoothPeerLinkSelector.STALE_PREFERRED_LINK_GAP_MS
                ) {
                    return@forEach
                }
                if (prunable(peer)) {
                    prunedServers.add(serverConn)
                    return@forEach
                }
                if (notifyServerLink(serverConn)) peer?.let(servedPeers::add)
            }
        }

        private fun freshestClientByPeer(): Map<String, Long> {
            val freshest = mutableMapOf<String, Long>()
            clientConnections.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                if (leadsBack(deviceConn)) return@forEach
                val peer = peerLinks.observedPeerOf(deviceConn) ?: return@forEach
                val prev = freshest[peer]
                if (prev == null || deviceConn.freshnessAt > prev) freshest[peer] = deviceConn.freshnessAt
            }
            return freshest
        }

        private fun sendLiveToClients() {
            clientConnections.sortedByDescending { it.freshnessAt }.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                if (leadsBack(deviceConn)) return@forEach
                if (deviceConn.device.address in sentAddresses) return@forEach
                val peer = peerLinks.observedPeerOf(deviceConn)
                if (peer != null && peer in servedPeers) return@forEach
                if (prunable(peer)) {
                    prunedClients.add(deviceConn)
                    return@forEach
                }
                writeLive(deviceConn, peer)
            }
        }

        private fun writeLive(deviceConn: DeviceConnection, peer: String?) {
            if (sendQueue.writeToDeviceConn(deviceConn, data, deadlineNs, livePriority)) {
                accepted = true
                sentAddresses += deviceConn.device.address
                peer?.let(servedPeers::add)
                relayLog.log(logCtx, toPeer = peer, toDeviceAddress = deviceConn.device.address)
            }
        }

        /** Send to server connections (devices connected to our GATT server) */
        private fun sendToServers() {
            subscribedServers.forEach { serverConn ->
                if (!leadsBack(serverConn)) notifyServerLink(serverConn)
            }
        }

        private fun notifyServerLink(serverConn: DeviceConnection): Boolean {
            if (!sendQueue.notifyDeviceConn(serverConn, data, gattServer, characteristic, deadlineNs, livePriority)) {
                return false
            }
            accepted = true
            sentAddresses += serverConn.device.address
            relayLog.log(
                logCtx,
                toPeer = peerLinks.observedPeerOf(serverConn),
                toDeviceAddress = serverConn.device.address
            )
            return true
        }

        private fun sendToPruned() {
            prunedClients.forEach { deviceConn ->
                val peer = peerLinks.observedPeerOf(deviceConn)
                if (deviceConn.device.address in sentAddresses || (peer != null && peer in servedPeers)) return@forEach
                writeLive(deviceConn, peer)
            }
            prunedServers.forEach { serverConn ->
                val peer = peerLinks.observedPeerOf(serverConn)
                if (serverConn.device.address in sentAddresses || (peer != null && !servedPeers.add(peer))) return@forEach
                notifyServerLink(serverConn)
            }
        }

        /**
         * Send to client connections (GATT servers we are connected to).
         * Deduplicate non-ANNOUNCE broadcasts per address so dual-role peers do not receive
         * duplicate data/fragment traffic over the same physical BLE ACL, while ANNOUNCE still
         * warms peer observations across both directions.
         */
        private fun sendToClients() {
            val isAnnounce = routed.packet.type == MessageType.ANNOUNCE.value
            clientConnections.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                if (leadsBack(deviceConn)) return@forEach
                val address = deviceConn.device.address
                if (!isAnnounce && address in sentAddresses) return@forEach
                if (sendQueue.writeToDeviceConn(deviceConn, data)) {
                    accepted = true
                    relayLog.log(logCtx, toPeer = peerLinks.observedPeerOf(deviceConn), toDeviceAddress = address)
                }
            }
        }
    }
}
