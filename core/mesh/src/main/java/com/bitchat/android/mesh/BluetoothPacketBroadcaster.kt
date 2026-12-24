package com.bitchat.android.mesh

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.util.Log
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.flow.first

/**
 * Handles packet broadcasting to connected devices using actor pattern for serialization
 * 
 * In Bluetooth Low Energy (BLE):
 *
 * Peripheral (server):
 * Advertises.
 * Accepts connections.
 * Hosts a GATT server.
 * Remote devices read/write/subscribe to characteristics.
 *
 *  Central (client):
 * Scans.
 * Initiates connections.
 * Hosts a GATT client.
 * Reads/writes to the peripheral’s characteristics.
 */
class BluetoothPacketBroadcaster(
    private val connectionScope: CoroutineScope,
    private val connectionTracker: BluetoothConnectionTracker,
    fragmentManager: FragmentManager?,
    private val myPeerID: String,
    onDeadLink: ((deviceAddress: String, linkID: String) -> Unit)? = null
) {
    
    companion object {
        private const val TAG = "BluetoothPacketBroadcaster"
        const val MAX_PENDING_LIVE_SENDS_PER_LINK = BluetoothLinkSendQueue.MAX_PENDING_LIVE_SENDS_PER_LINK
        /** Live voice/video older than this in a link queue is dropped rather than sent late. */
        private const val LIVE_SEND_DEADLINE_NS = 1_500_000_000L

        /**
         * How many queued sends bulk traffic may leave ahead of live traffic. Enough to keep the
         * radio busy between two packets, few enough to clear in a fraction of a second.
         */
        private const val BULK_SEND_BACKLOG = 8

        /**
         * Air time budget for one bulk frame. Android takes about 100 packets per link before it
         * reports that it cannot keep up, which is many seconds of data on a crowded radio, and
         * nothing can overtake them. Bulk traffic must therefore stay below what a poor link carries.
         */
        private const val BULK_FRAME_INTERVAL_MS = 100L
    }

    private val relayLog = BluetoothRelayLog()
    private val peerLinks = BluetoothPeerLinkSelector(connectionTracker)
    private val sendQueue = BluetoothLinkSendQueue(connectionScope, connectionTracker, onDeadLink)

    fun setNicknameResolver(resolver: (String) -> String?) {
        relayLog.setNicknameResolver(resolver)
    }

    /** Live media dropped because it waited too long, or because too much of it was waiting. */
    val expiredLiveSends: Int get() = sendQueue.expiredLiveSends

    // Data class to hold broadcast request information
    private data class BroadcastRequest(
        val routed: RoutedPacket,
        val gattServer: BluetoothGattServer?,
        val characteristic: BluetoothGattCharacteristic?,
        val accepted: CompletableDeferred<Boolean>? = null
    )
    
    // Actor scope for the broadcaster
    private val broadcasterScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val fragmentingSender = FragmentingPacketSender(connectionScope, fragmentManager, TAG)

    private val pendingActorRequests = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Suspends until one more frame that is not urgent may follow the ones before it to this peer:
     * for the air time it needs, and while the link that [sendPacketToPeer] would use still has a
     * backlog. Returns at once if there is no link, and ends the wait when the link goes away.
     */
    private suspend fun awaitSendRoom(targetPeerID: String) {
        if (peerLinks.preferredLinkForPeer(targetPeerID) == null) return
        delay(BULK_FRAME_INTERVAL_MS)
        while (true) {
            val link = peerLinks.preferredLinkForPeer(targetPeerID) ?: return
            val backlog = sendQueue.backlogOf(link) ?: return
            if (backlog.value < BULK_SEND_BACKLOG) return
            backlog.first { it < BULK_SEND_BACKLOG }
        }
    }

    // SERIALIZATION: Actor to serialize all broadcast operations
    @OptIn(kotlinx.coroutines.ObsoleteCoroutinesApi::class)
    private val broadcasterActor = broadcasterScope.actor<BroadcastRequest>(
        capacity = 256
    ) {
        for (request in channel) {
            pendingActorRequests.decrementAndGet()
            val accepted = try {
                broadcastSinglePacketInternal(
                    request.routed,
                    request.gattServer,
                    request.characteristic
                )
            } catch (e: Exception) {
                Log.w(TAG, "Broadcast request failed: ${e.message}")
                false
            }
            request.accepted?.complete(accepted)
        }
    }
    
    fun broadcastPacket(
        routed: RoutedPacket,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        return fragmentingSender.send(routed, "BLE broadcast") { packet ->
            broadcastSinglePacket(packet, gattServer, characteristic)
            true
        }
    }

    fun cancelTransfer(transferId: String): Boolean {
        return fragmentingSender.cancelTransfer(transferId)
    }

    /**
     * Send a packet to a specific peer only, without broadcasting.
     * Returns true if a direct path was found and used.
     */
    fun sendPacketToPeer(
        routed: RoutedPacket,
        targetPeerID: String,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        if (!peerLinks.hasPeerConnection(targetPeerID)) return false
        return fragmentingSender.send(routed, "BLE peer ${targetPeerID.take(8)}") { packet ->
            sendSinglePacketToPeer(packet, targetPeerID, gattServer, characteristic)
        }
    }

    /**
     * [sendPacketToPeer] for traffic that is not urgent: every frame waits for its turn, and the
     * call returns once the last one is queued.
     */
    suspend fun sendBulkToPeer(
        routed: RoutedPacket,
        targetPeerID: String,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        if (!peerLinks.hasPeerConnection(targetPeerID)) return false
        return fragmentingSender.sendPaced(
            routed,
            "BLE peer ${targetPeerID.take(8)}",
            awaitRoom = { awaitSendRoom(targetPeerID) }
        ) { packet ->
            sendSinglePacketToPeer(packet, targetPeerID, gattServer, characteristic)
        }
    }

    fun sendPacketToLink(
        routed: RoutedPacket,
        deviceAddress: String,
        linkID: String,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean = fragmentingSender.send(routed, "BLE link $deviceAddress") { packet ->
        val data = packet.packet.toBinaryData(
            padding = BLEPacketPaddingPolicy.shouldPadForBLE(packet.packet.type)
        ) ?: return@send false
        val currentLink = connectionTracker.getDeviceConnection(deviceAddress, linkID)
            ?: return@send false
        if (currentLink.isClient) {
            return@send sendQueue.writeToDeviceConn(currentLink, data)
        }
        if (!currentLink.isSubscribed) return@send false
        sendQueue.notifyDeviceConn(currentLink, data, gattServer, characteristic)
    }

    private fun sendDirectToPeer(
        targetPeerID: String,
        data: ByteArray,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?,
        logCtx: BluetoothRelayLogContext,
        preferClient: Boolean = false,
        deadlineNs: Long = 0L
    ): Boolean {
        val clientTarget = peerLinks.findClientTargetForPeer(targetPeerID)
        val serverTarget = peerLinks.findServerTargetForPeer(targetPeerID)
        fun tryClient(): Boolean {
            val target = clientTarget ?: return false
            if (!sendQueue.writeToDeviceConn(target, data, deadlineNs)) return false
            val addr = target.device.address
            val toPeer = target.observedPeerID ?: connectionTracker.getObservedPeerForAddress(addr)
            relayLog.logPacketRelay(
                logCtx.typeName, logCtx.senderPeerID, logCtx.senderNick,
                logCtx.incomingPeer, logCtx.incomingAddr, toPeer, addr,
                logCtx.ttl, logCtx.packetVersion, logCtx.routeInfo
            )
            return true
        }
        fun tryServer(): Boolean {
            val target = serverTarget ?: return false
            if (!sendQueue.notifyDeviceConn(target, data, gattServer, characteristic, deadlineNs)) return false
            val addr = target.device.address
            val toPeer = target.observedPeerID ?: connectionTracker.getObservedPeerForAddress(addr)
            relayLog.logPacketRelay(
                logCtx.typeName, logCtx.senderPeerID, logCtx.senderNick,
                logCtx.incomingPeer, logCtx.incomingAddr, toPeer, addr,
                logCtx.ttl, logCtx.packetVersion, logCtx.routeInfo
            )
            return true
        }
        return if (peerLinks.isClientFirst(clientTarget, serverTarget, preferClient)) {
            tryClient() || tryServer()
        } else {
            tryServer() || tryClient()
        }
    }

    private fun sendSinglePacketToPeer(
        routed: RoutedPacket,
        targetPeerID: String,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        val packet = routed.packet
        // Live media skips 512-byte BLE padding to avoid wasting radio airtime on constant-rate streams.
        val padForBLE = !routed.liveMedia && BLEPacketPaddingPolicy.shouldPadForBLE(packet.type)
        val data = packet.toBinaryData(padding = padForBLE) ?: return false
        val typeName = MessageType.fromValue(packet.type)?.name ?: packet.type.toString()
        val senderPeerID = routed.peerID ?: packet.senderID.toHexString()
        val incomingAddr = routed.relayAddress
        val incomingPeer = incomingAddr?.let { connectionTracker.getObservedPeerForAddress(it) }
        val senderNick = relayLog.nicknameOf(senderPeerID)
        val route = packet.route
        val routeInfo = if (!route.isNullOrEmpty()) "routed: ${route.size} hops" else null
        val logCtx = BluetoothRelayLogContext(
            typeName = typeName,
            senderPeerID = senderPeerID,
            senderNick = senderNick,
            incomingPeer = incomingPeer,
            incomingAddr = incomingAddr,
            ttl = packet.ttl,
            packetVersion = packet.version,
            routeInfo = routeInfo
        )
        val liveMedia = routed.liveMedia || MessageType.fromValue(packet.type).let {
            it == MessageType.VOICE_FRAME || it == MessageType.VIDEO_FRAME
        }
        val deadlineNs = if (liveMedia) System.nanoTime() + LIVE_SEND_DEADLINE_NS else 0L
        return sendDirectToPeer(
            targetPeerID,
            data,
            gattServer,
            characteristic,
            logCtx,
            preferClient = liveMedia,
            deadlineNs = deadlineNs
        )
    }

    
    /**
     * Public entry point for broadcasting - submits request to actor for serialization
     */
    fun broadcastSinglePacket(
        routed: RoutedPacket,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ) {
        val request = BroadcastRequest(routed, gattServer, characteristic)
        pendingActorRequests.incrementAndGet()
        // Fast path: enqueue directly without spawning a coroutine per packet.
        if (broadcasterActor.trySend(request).isSuccess) return
        // Slow path: channel full or closed; suspend or fall back.
        broadcasterScope.launch {
            try {
                broadcasterActor.send(request)
            } catch (e: Exception) {
                pendingActorRequests.decrementAndGet()
                Log.w(TAG, "Failed to send broadcast request to actor: ${e.message}")
                // Fallback to direct processing if actor fails
                broadcastSinglePacketInternal(routed, gattServer, characteristic)
            }
        }
    }

    /**
     * Serializes a small control packet with normal BLE traffic and waits for the platform write
     * API to accept at least one notification/write.
     */
    suspend fun broadcastControlPacketAndAwaitAcceptance(
        routed: RoutedPacket,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        val accepted = CompletableDeferred<Boolean>()
        pendingActorRequests.incrementAndGet()
        return try {
            broadcasterActor.send(
                BroadcastRequest(routed, gattServer, characteristic, accepted)
            )
            accepted.await()
        } catch (e: CancellationException) {
            pendingActorRequests.decrementAndGet()
            throw e
        } catch (e: Exception) {
            pendingActorRequests.decrementAndGet()
            Log.w(TAG, "Failed to queue control packet: ${e.message}")
            broadcastSinglePacketInternal(routed, gattServer, characteristic)
        }
    }

    /**
     * Targeted send to a specific peer (by peerID) if directly connected.
     * Returns true if sent to at least one matching connection.
     */
    fun sendToPeer(
        targetPeerID: String,
        routed: RoutedPacket,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        if (!peerLinks.hasPeerConnection(targetPeerID)) return false
        return fragmentingSender.send(routed, "BLE peer ${targetPeerID.take(8)}") { packet ->
            sendSinglePacketToPeer(packet, targetPeerID, gattServer, characteristic)
        }
    }

    /**
     * Internal broadcast implementation - runs in serialized actor context
     */
    private suspend fun broadcastSinglePacketInternal(
        routed: RoutedPacket,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?
    ): Boolean {
        val packet = routed.packet
        // Live media skips 512-byte BLE padding to avoid wasting radio airtime on constant-rate streams.
        val padForBLE = !routed.liveMedia && BLEPacketPaddingPolicy.shouldPadForBLE(packet.type)
        val data = packet.toBinaryData(padding = padForBLE) ?: return false
        val typeName = MessageType.fromValue(packet.type)?.name ?: packet.type.toString()
        val packetSenderHex = packet.senderID.toHexString()
        val senderPeerID = routed.peerID ?: packetSenderHex
        val incomingAddr = routed.relayAddress
        val incomingPeer = incomingAddr?.let { connectionTracker.getObservedPeerForAddress(it) }
        val verbose = try {
            com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().verboseLoggingEnabled.value
        } catch (_: Exception) { false }
        val senderNick = if (verbose) relayLog.nicknameOf(senderPeerID) else null
        val route = packet.route
        val routeInfo = if (verbose && !route.isNullOrEmpty()) "routed: ${route.size} hops" else null
        val logCtx = BluetoothRelayLogContext(
            typeName = typeName,
            senderPeerID = senderPeerID,
            senderNick = senderNick,
            incomingPeer = incomingPeer,
            incomingAddr = incomingAddr,
            ttl = packet.ttl,
            packetVersion = packet.version,
            routeInfo = routeInfo
        )

        // Source Routing for Originating Packets
        // If we are the sender and a source route is defined, we must send ONLY to the first hop.
        if (packetSenderHex == myPeerID && !route.isNullOrEmpty()) {
            val firstHop = route[0].toHexString()
            if (sendDirectToPeer(firstHop, data, gattServer, characteristic, logCtx)) {
                return true
            }
            Log.d(TAG, "Source Routing: First hop $firstHop not connected. Falling back to standard broadcast logic.")
        }

        // Live voice/video saturate the radio: two phones usually share a client and a server
        // link, so send each live packet once per peer, over the client link where this side
        // controls the connection interval. Other traffic keeps the redundant fan-out.
        val liveMedia = routed.liveMedia || MessageType.fromValue(packet.type).let {
            it == MessageType.VOICE_FRAME || it == MessageType.VIDEO_FRAME
        }
        val deadline = if (liveMedia) System.nanoTime() + LIVE_SEND_DEADLINE_NS else 0L

        if (packet.recipientID != SpecialRecipients.BROADCAST) {
            val recipientID = packet.recipientID?.toHexString() ?: ""
            if (sendDirectToPeer(
                    recipientID,
                    data,
                    gattServer,
                    characteristic,
                    logCtx,
                    preferClient = liveMedia,
                    deadlineNs = deadline
                )
            ) {
                return true
            }
        }

        // Else, continue with broadcasting to all devices
        val subscribedServers = connectionTracker.getSubscribedServerConnections()
        val clientConnections = connectionTracker.getClientConnections()
        val isAnnounce = packet.type == MessageType.ANNOUNCE.value
        val sentAddresses = HashSet<String>()

        val senderID = packetSenderHex
        var accepted = false
        val servedPeers = mutableSetOf<String>()
        // Relaying live video to a neighbor that hears the origin directly only spends airtime
        // on a duplicate, so those neighbors are pruned (mesh graph from verified announcements).
        val pruneOriginNeighbors = MessageType.fromValue(packet.type) == MessageType.VIDEO_FRAME &&
            senderID != myPeerID
        fun prunable(peer: String?): Boolean = pruneOriginNeighbors && peer != null &&
            com.bitchat.android.services.meshgraph.MeshGraphService.getInstance().isConfirmedNeighbor(senderID, peer)
        val prunedClients = if (pruneOriginNeighbors) mutableListOf<BluetoothConnectionTracker.DeviceConnection>() else null
        val prunedServers = if (pruneOriginNeighbors) mutableListOf<BluetoothConnectionTracker.DeviceConnection>() else null
        if (liveMedia) {
            val freshestServerByPeer = mutableMapOf<String, Long>()
            subscribedServers.forEach { serverConn ->
                val address = serverConn.device.address
                if (address == routed.relayAddress || peerLinks.matchesPeer(serverConn, senderID)) return@forEach
                val peer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address) ?: return@forEach
                val prev = freshestServerByPeer[peer]
                if (prev == null || serverConn.freshnessAt > prev) {
                    freshestServerByPeer[peer] = serverConn.freshnessAt
                }
            }
            clientConnections.sortedByDescending { it.freshnessAt }.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                val address = deviceConn.device.address
                if (address == routed.relayAddress || peerLinks.matchesPeer(deviceConn, senderID)) return@forEach
                val peer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (peer != null && peer in servedPeers) return@forEach
                // Defer to a significantly fresher subscribed server link for the same peer so an
                // orphaned client connection from before a peer restart cannot shadow the live link.
                val serverFreshness = peer?.let { freshestServerByPeer[it] }
                if (serverFreshness != null && serverFreshness > deviceConn.freshnessAt + BluetoothPeerLinkSelector.STALE_PREFERRED_LINK_GAP_MS) {
                    return@forEach
                }
                if (prunable(peer)) {
                    prunedClients?.add(deviceConn)
                    return@forEach
                }
                if (sendQueue.writeToDeviceConn(deviceConn, data, deadline)) {
                    accepted = true
                    sentAddresses += address
                    peer?.let(servedPeers::add)
                    relayLog.logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
        }

        // Send to server connections (devices connected to our GATT server)
        val orderedServers = if (liveMedia) subscribedServers.sortedByDescending { it.freshnessAt } else subscribedServers
        orderedServers.forEach { serverConn ->
            val address = serverConn.device.address
            if (address == routed.relayAddress || peerLinks.matchesPeer(serverConn, senderID)) {
                return@forEach
            }
            if (liveMedia) {
                if (address in sentAddresses) return@forEach
                val peer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (prunable(peer)) {
                    prunedServers?.add(serverConn)
                    return@forEach
                }
                if (peer != null && !servedPeers.add(peer)) return@forEach
            }
            if (sendQueue.notifyDeviceConn(serverConn, data, gattServer, characteristic, deadline)) {
                accepted = true
                sentAddresses += address
                val toPeer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                relayLog.logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, toPeer, address, packet.ttl, packet.version, routeInfo)
            }
        }

        // If neighbor pruning suppressed every remaining forwarding path (for example, a direct
        // sender-viewer link dropped before mesh-graph announcements refreshed), keep relaying.
        if (!accepted && pruneOriginNeighbors) {
            prunedClients?.forEach { deviceConn ->
                val address = deviceConn.device.address
                val peer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (address in sentAddresses || (peer != null && peer in servedPeers)) return@forEach
                if (sendQueue.writeToDeviceConn(deviceConn, data, deadline)) {
                    accepted = true
                    sentAddresses += address
                    peer?.let(servedPeers::add)
                    relayLog.logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
            prunedServers?.forEach { serverConn ->
                val address = serverConn.device.address
                val peer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (address in sentAddresses || (peer != null && !servedPeers.add(peer))) return@forEach
                if (sendQueue.notifyDeviceConn(serverConn, data, gattServer, characteristic, deadline)) {
                    accepted = true
                    sentAddresses += address
                    relayLog.logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
        }

        // Send to client connections (GATT servers we are connected to).
        // Deduplicate non-ANNOUNCE broadcasts per address so dual-role peers do not receive
        // duplicate data/fragment traffic over the same physical BLE ACL, while ANNOUNCE still
        // warms peer observations across both directions.
        if (!liveMedia) clientConnections.forEach { deviceConn ->
            if (!deviceConn.isReady) return@forEach
            val address = deviceConn.device.address
            if (address == routed.relayAddress || peerLinks.matchesPeer(deviceConn, senderID)) {
                return@forEach
            }
            if (!isAnnounce && address in sentAddresses) {
                return@forEach
            }
            if (sendQueue.writeToDeviceConn(deviceConn, data)) {
                accepted = true
                val toPeer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                relayLog.logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, toPeer, address, packet.ttl, packet.version, routeInfo)
            }
        }
        return accepted
    }

    /** Deepest per-link GATT queue plus queued actor requests: drives live media congestion control. */
    fun deepestLinkBacklog(): Int =
        sendQueue.deepestBacklog() + pendingActorRequests.get().coerceAtLeast(0)

    fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) {
        sendQueue.onGattClientWriteComplete(deviceAddress, linkID, status)
    }

    fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) {
        sendQueue.onGattServerNotificationComplete(deviceAddress, linkID, status)
    }

    fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
        sendQueue.onServerLinkUnsubscribed(deviceAddress, linkID)
    }

    fun onLinkDisconnected(deviceAddress: String, linkID: String?) {
        sendQueue.onLinkDisconnected(deviceAddress, linkID)
    }

    /**
     * Get debug information
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("=== Packet Broadcaster Debug Info ===")
            appendLine("Broadcaster Scope Active: ${broadcasterScope.isActive}")
            appendLine("Actor Channel Closed: ${broadcasterActor.isClosedForSend}")
            appendLine("Connection Scope Active: ${connectionScope.isActive}")
        }
    }
    
    /**
     * Shutdown the broadcaster actor gracefully
     */
    fun shutdown() {
        sendQueue.dropAll()
        // Close the actor gracefully
        broadcasterActor.close()

        // Cancel the broadcaster scope
        broadcasterScope.cancel()
    }
} 
