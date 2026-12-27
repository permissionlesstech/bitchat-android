
package com.bitchat.android.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothStatusCodes
import android.os.Build
import android.os.DeadObjectException
import android.util.Log
import com.bitchat.android.features.video.VideoBurstPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.util.LinkedList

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
    private val fragmentManager: FragmentManager?,
    private val myPeerID: String,
    private val onDeadLink: ((deviceAddress: String, linkID: String) -> Unit)? = null
) {
    
    companion object {
        private const val TAG = "BluetoothPacketBroadcaster"
        private const val MAX_PENDING_SENDS_PER_LINK = 256
        /** Conservative per-link cap for queued live media so chat/Noise/control never starve. */
        const val MAX_PENDING_LIVE_SENDS_PER_LINK = 32
        private const val MAX_PENDING_BYTES_PER_LINK = 1_048_576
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
        private const val SEND_RETRY_DELAY_MS = 15L
        private const val MAX_START_RETRY_DELAY_MS = 250L
        private const val MAX_CALLBACK_RETRIES = 3
        /**
         * If one BLE role for a peer has observed a direct ANNOUNCE more than this much more
         * recently than the other (e.g. after a peer restart or RPA rotation), prefer the fresher
         * link over the stale role even when preferClient/server is requested.
         */
        private const val STALE_PREFERRED_LINK_GAP_MS = 30_000L
    }

    // Optional nickname resolver injected by higher layer (peerID -> nickname?)
    private var nicknameResolver: ((String) -> String?)? = null

    fun setNicknameResolver(resolver: (String) -> String?) {
        nicknameResolver = resolver
    }
    
    /**
     * Debug logging helper - can be easily removed/disabled for production
     */
    private fun logPacketRelay(
        typeName: String,
        senderPeerID: String,
        senderNick: String?,
        incomingPeer: String?,
        incomingAddr: String?,
        toPeer: String?,
        toDeviceAddress: String,
        ttl: UByte,
        packetVersion: UByte = 1u,
        routeInfo: String? = null
    ) {
        try {
            val manager = com.bitchat.android.diagnostics.DebugSettingsManager.getInstance()
            val verbose = manager.verboseLoggingEnabled.value
            val toNick = if (verbose) toPeer?.let { nicknameResolver?.invoke(it) } else null
            // Always log outgoing for the actual transmission target
            manager.logOutgoing(
                packetType = typeName,
                toPeerID = toPeer,
                toNickname = toNick,
                toDeviceAddress = toDeviceAddress,
                previousHopPeerID = incomingPeer,
                packetVersion = packetVersion,
                routeInfo = routeInfo
            )
            // Keep the verbose relay message for human readability
            if (verbose) {
                val fromNick = incomingPeer?.let { nicknameResolver?.invoke(it) }
                manager.logPacketRelayDetailed(
                    packetType = typeName,
                    senderPeerID = senderPeerID,
                    senderNickname = senderNick,
                    fromPeerID = incomingPeer,
                    fromNickname = fromNick,
                    fromDeviceAddress = incomingAddr,
                    toPeerID = toPeer,
                    toNickname = toNick,
                    toDeviceAddress = toDeviceAddress,
                    ttl = ttl,
                    isRelay = true,
                    packetVersion = packetVersion,
                    routeInfo = routeInfo
                )
            }
        } catch (_: Exception) { 
            // Silently ignore debug logging failures
        }
    }
    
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

    private enum class SendDirection { CLIENT_WRITE, SERVER_NOTIFICATION }

    private data class SendKey(
        val deviceAddress: String,
        val linkID: String,
        val direction: SendDirection
    )

    private data class PendingSend(
        val data: ByteArray,
        val device: BluetoothDevice,
        val gatt: BluetoothGatt? = null,
        val gattServer: BluetoothGattServer? = null,
        val characteristic: BluetoothGattCharacteristic,
        var callbackFailures: Int = 0,
        var startRetries: Int = 0,
        /** Live media only: a send still queued past this instant is stale and dropped (0 = none). */
        val deadlineNs: Long = 0L,
        /** Live media only: what a full queue gives up first, lowest first. */
        val livePriority: Int = VideoBurstPacket.PRIORITY_MEDIA
    ) {
        val isLive: Boolean get() = deadlineNs != 0L
    }

    private class LinkSendState {
        val pending = LinkedList<PendingSend>()
        var pendingBytes = 0
        var pendingLiveSends = 0
        var inFlight = false
        var retryScheduled = false

        /** Number of [pending] sends, for [awaitSendRoom]. Zero once the link's queue is dropped. */
        val backlog = MutableStateFlow(0)
    }

    private val sendLock = Any()
    @Volatile var expiredLiveSends: Int = 0
        private set
    private val pendingActorRequests = java.util.concurrent.atomic.AtomicInteger(0)
    private val completedSends = java.util.concurrent.atomic.AtomicLong()
    private val completedBytes = java.util.concurrent.atomic.AtomicLong()
    private val completedNotifications = java.util.concurrent.atomic.AtomicLong()

    /** Diagnostics: sends the platform has completed, their bytes, and live sends dropped as stale. */
    fun sendCounters(): LongArray = longArrayOf(
        completedSends.get(), completedBytes.get(), expiredLiveSends.toLong(), completedNotifications.get()
    )
    private val sendStates = mutableMapOf<SendKey, LinkSendState>()

    /** Drops a link's queue. Call with [sendLock] held. */
    private fun dropSendState(key: SendKey) {
        sendStates.remove(key)?.backlog?.value = 0
    }

    /**
     * Suspends until one more frame that is not urgent may follow the ones before it to this peer:
     * for the air time it needs, and while the link that [sendPacketToPeer] would use still has a
     * backlog. Returns at once if there is no link, and ends the wait when the link goes away.
     */
    private suspend fun awaitSendRoom(targetPeerID: String) {
        if (sendKeyForPeer(targetPeerID) == null) return
        delay(BULK_FRAME_INTERVAL_MS)
        while (true) {
            val key = sendKeyForPeer(targetPeerID) ?: return
            val backlog = synchronized(sendLock) { sendStates[key]?.backlog } ?: return
            if (backlog.value < BULK_SEND_BACKLOG) return
            backlog.first { it < BULK_SEND_BACKLOG }
        }
    }

    private fun sendKeyForPeer(targetPeerID: String): SendKey? {
        val client = findClientTargetForPeer(targetPeerID)
        val server = findServerTargetForPeer(targetPeerID)
        return if (isClientFirst(client, server, preferClient = false)) {
            client?.let { SendKey(it.device.address, it.linkID, SendDirection.CLIENT_WRITE) }
        } else {
            server?.let { SendKey(it.device.address, it.linkID, SendDirection.SERVER_NOTIFICATION) }
        }
    }

    /** Which of a peer's two links goes first: the preferred one, unless the other is far fresher. */
    private fun isClientFirst(
        client: BluetoothConnectionTracker.DeviceConnection?,
        server: BluetoothConnectionTracker.DeviceConnection?,
        preferClient: Boolean
    ): Boolean = when {
        client == null -> false
        server == null -> true
        preferClient -> client.freshnessAt + STALE_PREFERRED_LINK_GAP_MS >= server.freshnessAt
        else -> client.freshnessAt > server.freshnessAt + STALE_PREFERRED_LINK_GAP_MS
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
        if (!hasPeerConnection(targetPeerID)) return false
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
        if (!hasPeerConnection(targetPeerID)) return false
        return fragmentingSender.sendPaced(
            routed,
            "BLE peer ${targetPeerID.take(8)}",
            awaitRoom = { awaitSendRoom(targetPeerID) }
        ) { packet ->
            sendSinglePacketToPeer(packet, targetPeerID, gattServer, characteristic)
        }
    }

    private enum class StartOutcome { ACCEPTED, RETRYABLE_FAILURE, FATAL_FAILURE }

    private data class RelayLogContext(
        val typeName: String,
        val senderPeerID: String,
        val senderNick: String?,
        val incomingPeer: String?,
        val incomingAddr: String?,
        val ttl: UByte,
        val packetVersion: UByte,
        val routeInfo: String?
    )

    private fun Throwable.isDeadObject(): Boolean =
        this is DeadObjectException || cause is DeadObjectException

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
            return@send writeToDeviceConn(currentLink, data)
        }
        if (!currentLink.isSubscribed) return@send false
        notifyDeviceConn(currentLink, data, gattServer, characteristic)
    }

    private fun matchesPeer(
        conn: BluetoothConnectionTracker.DeviceConnection,
        targetPeerID: String
    ): Boolean =
        conn.observedPeerID == targetPeerID ||
            (conn.observedPeerID == null &&
                connectionTracker.getObservedPeerForAddress(conn.device.address) == targetPeerID)

    private fun findServerTargetForPeer(targetPeerID: String): BluetoothConnectionTracker.DeviceConnection? =
        connectionTracker.getSubscribedServerConnections()
            .filter { matchesPeer(it, targetPeerID) }
            .maxByOrNull { it.freshnessAt }

    private fun findClientTargetForPeer(targetPeerID: String): BluetoothConnectionTracker.DeviceConnection? =
        connectionTracker.getClientConnections()
            .filter { it.isReady && matchesPeer(it, targetPeerID) }
            .maxByOrNull { it.freshnessAt }

    private fun sendDirectToPeer(
        targetPeerID: String,
        data: ByteArray,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?,
        logCtx: RelayLogContext,
        preferClient: Boolean = false,
        deadlineNs: Long = 0L,
        livePriority: Int = VideoBurstPacket.PRIORITY_MEDIA
    ): Boolean {
        val clientTarget = findClientTargetForPeer(targetPeerID)
        val serverTarget = findServerTargetForPeer(targetPeerID)
        fun tryClient(): Boolean {
            val target = clientTarget ?: return false
            if (!writeToDeviceConn(target, data, deadlineNs, livePriority)) return false
            val addr = target.device.address
            val toPeer = target.observedPeerID ?: connectionTracker.getObservedPeerForAddress(addr)
            logPacketRelay(
                logCtx.typeName, logCtx.senderPeerID, logCtx.senderNick,
                logCtx.incomingPeer, logCtx.incomingAddr, toPeer, addr,
                logCtx.ttl, logCtx.packetVersion, logCtx.routeInfo
            )
            return true
        }
        fun tryServer(): Boolean {
            val target = serverTarget ?: return false
            if (!notifyDeviceConn(target, data, gattServer, characteristic, deadlineNs, livePriority)) return false
            val addr = target.device.address
            val toPeer = target.observedPeerID ?: connectionTracker.getObservedPeerForAddress(addr)
            logPacketRelay(
                logCtx.typeName, logCtx.senderPeerID, logCtx.senderNick,
                logCtx.incomingPeer, logCtx.incomingAddr, toPeer, addr,
                logCtx.ttl, logCtx.packetVersion, logCtx.routeInfo
            )
            return true
        }
        return if (isClientFirst(clientTarget, serverTarget, preferClient)) {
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
        val senderNick = nicknameResolver?.invoke(senderPeerID)
        val route = packet.route
        val routeInfo = if (!route.isNullOrEmpty()) "routed: ${route.size} hops" else null
        val logCtx = RelayLogContext(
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
            deadlineNs = deadlineNs,
            livePriority = livePriorityOf(routed)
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
                if (e is kotlinx.coroutines.CancellationException) throw e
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
        if (!hasPeerConnection(targetPeerID)) return false
        return fragmentingSender.send(routed, "BLE peer ${targetPeerID.take(8)}") { packet ->
            sendSinglePacketToPeer(packet, targetPeerID, gattServer, characteristic)
        }
    }

    private fun hasPeerConnection(targetPeerID: String): Boolean =
        findServerTargetForPeer(targetPeerID) != null || findClientTargetForPeer(targetPeerID) != null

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
        val senderNick = if (verbose) nicknameResolver?.invoke(senderPeerID) else null
        val route = packet.route
        val routeInfo = if (verbose && !route.isNullOrEmpty()) "routed: ${route.size} hops" else null
        val logCtx = RelayLogContext(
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
        // link, so send each live packet once per peer. Where a peer has both, the server link
        // (notifications) goes first: measured between phones it carried at least as much as
        // writes in every pairing. Other traffic keeps the redundant fan-out.
        val liveMedia = routed.liveMedia || MessageType.fromValue(packet.type).let {
            it == MessageType.VOICE_FRAME || it == MessageType.VIDEO_FRAME
        }
        val deadline = if (liveMedia) System.nanoTime() + LIVE_SEND_DEADLINE_NS else 0L
        val livePriority = livePriorityOf(routed)

        val recipient = packet.recipientID
        if (recipient != null && !recipient.contentEquals(SpecialRecipients.BROADCAST)) {
            val recipientID = recipient.toHexString()
            if (sendDirectToPeer(
                    recipientID,
                    data,
                    gattServer,
                    characteristic,
                    logCtx,
                    deadlineNs = deadline,
                    livePriority = livePriority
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
            val freshestClientByPeer = mutableMapOf<String, Long>()
            clientConnections.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                val address = deviceConn.device.address
                if (address == routed.relayAddress || matchesPeer(deviceConn, senderID)) return@forEach
                val peer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address) ?: return@forEach
                val prev = freshestClientByPeer[peer]
                if (prev == null || deviceConn.freshnessAt > prev) freshestClientByPeer[peer] = deviceConn.freshnessAt
            }
            subscribedServers.sortedByDescending { it.freshnessAt }.forEach { serverConn ->
                val address = serverConn.device.address
                if (address == routed.relayAddress || matchesPeer(serverConn, senderID)) return@forEach
                val peer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (peer != null && peer in servedPeers) return@forEach
                // Defer to a significantly fresher client link for the same peer so an orphaned
                // server connection from before a peer restart cannot shadow the live link.
                val clientFreshness = peer?.let { freshestClientByPeer[it] }
                if (clientFreshness != null && clientFreshness > serverConn.freshnessAt + STALE_PREFERRED_LINK_GAP_MS) {
                    return@forEach
                }
                if (prunable(peer)) {
                    prunedServers?.add(serverConn)
                    return@forEach
                }
                if (notifyDeviceConn(serverConn, data, gattServer, characteristic, deadline, livePriority)) {
                    accepted = true
                    sentAddresses += address
                    peer?.let(servedPeers::add)
                    logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
            clientConnections.sortedByDescending { it.freshnessAt }.forEach { deviceConn ->
                if (!deviceConn.isReady) return@forEach
                val address = deviceConn.device.address
                if (address == routed.relayAddress || matchesPeer(deviceConn, senderID)) return@forEach
                if (address in sentAddresses) return@forEach
                val peer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (peer != null && peer in servedPeers) return@forEach
                if (prunable(peer)) {
                    prunedClients?.add(deviceConn)
                    return@forEach
                }
                if (writeToDeviceConn(deviceConn, data, deadline, livePriority)) {
                    accepted = true
                    sentAddresses += address
                    peer?.let(servedPeers::add)
                    logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
        }

        // Send to server connections (devices connected to our GATT server)
        if (!liveMedia) subscribedServers.forEach { serverConn ->
            val address = serverConn.device.address
            if (address == routed.relayAddress || matchesPeer(serverConn, senderID)) {
                return@forEach
            }
            if (notifyDeviceConn(serverConn, data, gattServer, characteristic)) {
                accepted = true
                sentAddresses += address
                val toPeer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, toPeer, address, packet.ttl, packet.version, routeInfo)
            }
        }

        // If neighbor pruning suppressed every remaining forwarding path (for example, a direct
        // sender-viewer link dropped before mesh-graph announcements refreshed), keep relaying.
        if (!accepted && pruneOriginNeighbors) {
            prunedClients?.forEach { deviceConn ->
                val address = deviceConn.device.address
                val peer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (address in sentAddresses || (peer != null && peer in servedPeers)) return@forEach
                if (writeToDeviceConn(deviceConn, data, deadline, livePriority)) {
                    accepted = true
                    sentAddresses += address
                    peer?.let(servedPeers::add)
                    logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
                }
            }
            prunedServers?.forEach { serverConn ->
                val address = serverConn.device.address
                val peer = serverConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                if (address in sentAddresses || (peer != null && !servedPeers.add(peer))) return@forEach
                if (notifyDeviceConn(serverConn, data, gattServer, characteristic, deadline, livePriority)) {
                    accepted = true
                    sentAddresses += address
                    logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, peer, address, packet.ttl, packet.version, routeInfo)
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
            if (address == routed.relayAddress || matchesPeer(deviceConn, senderID)) {
                return@forEach
            }
            if (!isAnnounce && address in sentAddresses) {
                return@forEach
            }
            if (writeToDeviceConn(deviceConn, data)) {
                accepted = true
                val toPeer = deviceConn.observedPeerID ?: connectionTracker.getObservedPeerForAddress(address)
                logPacketRelay(typeName, senderPeerID, senderNick, incomingPeer, incomingAddr, toPeer, address, packet.ttl, packet.version, routeInfo)
            }
        }
        return accepted
    }

    /**
     * Send data to a single subscribed server link (server->client)
     */
    private fun notifyDeviceConn(
        deviceConn: BluetoothConnectionTracker.DeviceConnection,
        data: ByteArray,
        gattServer: BluetoothGattServer?,
        characteristic: BluetoothGattCharacteristic?,
        deadlineNs: Long = 0L,
        livePriority: Int = VideoBurstPacket.PRIORITY_MEDIA
    ): Boolean {
        val server = gattServer ?: return false
        val char = characteristic ?: return false
        if (deviceConn.isClient || !deviceConn.isSubscribed) return false
        return enqueueSend(
            SendKey(deviceConn.device.address, deviceConn.linkID, SendDirection.SERVER_NOTIFICATION),
            PendingSend(
                data, deviceConn.device, gattServer = server, characteristic = char,
                deadlineNs = deadlineNs, livePriority = livePriority
            )
        )
    }

    /**
     * Send data to a single device (client->server)
     */
    private fun writeToDeviceConn(
        deviceConn: BluetoothConnectionTracker.DeviceConnection, 
        data: ByteArray,
        deadlineNs: Long = 0L,
        livePriority: Int = VideoBurstPacket.PRIORITY_MEDIA
    ): Boolean {
        val gatt = deviceConn.gatt ?: return false
        val char = deviceConn.characteristic ?: return false
        return enqueueSend(
            SendKey(deviceConn.device.address, deviceConn.linkID, SendDirection.CLIENT_WRITE),
            PendingSend(
                data, deviceConn.device, gatt = gatt, characteristic = char,
                deadlineNs = deadlineNs, livePriority = livePriority
            )
        )
    }

    /** What a full link queue gives up first for this packet; public video says so in the clear. */
    private fun livePriorityOf(routed: RoutedPacket): Int = when {
        routed.livePriority >= 0 -> routed.livePriority
        routed.packet.type == MessageType.VIDEO_FRAME.value -> VideoBurstPacket.priorityOf(routed.packet.payload)
        else -> VideoBurstPacket.PRIORITY_MEDIA
    }

    /**
     * Makes room in a full live queue by giving up the oldest queued send that matters no more
     * than [incoming]: repair packets go before media, and control packets are never given up.
     * The head is left alone while it is in flight. Returns false when nothing may be dropped.
     */
    private fun dropLiveSendFor(state: LinkSendState, incoming: PendingSend): Boolean {
        if (incoming.livePriority >= VideoBurstPacket.PRIORITY_CONTROL) return true
        var victim: PendingSend? = null
        state.pending.forEachIndexed { index, queued ->
            if (!queued.isLive || (index == 0 && state.inFlight)) return@forEachIndexed
            if (queued.livePriority > incoming.livePriority) return@forEachIndexed
            val currentVictim = victim
            if (currentVictim == null || queued.livePriority < currentVictim.livePriority) victim = queued
        }
        val dropped = victim ?: return false
        state.pending.remove(dropped)
        state.pendingBytes -= dropped.data.size
        state.pendingLiveSends--
        return true
    }

    /** Deepest per-link GATT queue plus queued actor requests: drives live media congestion control. */
    fun deepestLinkBacklog(): Int = synchronized(sendLock) {
        (sendStates.values.maxOfOrNull { it.pending.size } ?: 0) + pendingActorRequests.get().coerceAtLeast(0)
    }

    /**
     * Android permits only one outstanding GATT operation per link. Queueing here mirrors the
     * readiness-driven iOS transport and prevents later voice frames from overwriting an operation
     * that the controller has not completed yet.
     */
    private fun enqueueSend(key: SendKey, request: PendingSend): Boolean {
        val startNow = synchronized(sendLock) {
            val state = sendStates.getOrPut(key, ::LinkSendState)
            if (request.isLive && state.pendingLiveSends >= MAX_PENDING_LIVE_SENDS_PER_LINK) {
                // A waiting packet is older than the new one, so it is the one to give up.
                expiredLiveSends++
                if (!dropLiveSendFor(state, request)) return false
            }
            if (
                state.pending.size >= MAX_PENDING_SENDS_PER_LINK ||
                state.pendingBytes + request.data.size > MAX_PENDING_BYTES_PER_LINK
            ) {
                Log.w(TAG, "BLE send queue full for ${key.direction}; rejecting ${request.data.size} bytes")
                return false
            }
            if (request.isLive) {
                state.pending.addLast(request)
                state.pendingLiveSends++
            } else if (state.pendingLiveSends == 0) {
                state.pending.addLast(request)
            } else {
                // Prioritize non-live traffic (chat, Noise handshakes, ANNOUNCE, control) ahead of
                // queued live media while keeping any in-flight head untouched and preserving FIFO
                // order among non-live packets.
                val iter = state.pending.listIterator()
                if (state.inFlight && iter.hasNext()) {
                    iter.next()
                }
                while (iter.hasNext()) {
                    if (iter.next().isLive) {
                        iter.previous()
                        break
                    }
                }
                iter.add(request)
            }
            state.pendingBytes += request.data.size
            state.backlog.value = state.pending.size
            if (!state.inFlight && !state.retryScheduled) {
                state.inFlight = true
                true
            } else {
                false
            }
        }
        return if (startNow) startHead(key) else true
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission", "ObsoleteSdkInt")
    private fun startHead(key: SendKey): Boolean {
        val request = synchronized(sendLock) {
            val state = sendStates[key] ?: return false
            // Live frames that waited past their deadline would only arrive stale: drop them so
            // the queue (and the stream's latency) drains instead of growing.
            val now = System.nanoTime()
            while (true) {
                val head = state.pending.peekFirst() ?: break
                if (head.deadlineNs == 0L || now <= head.deadlineNs) break
                state.pending.removeFirst()
                state.pendingBytes -= head.data.size
                if (head.isLive) state.pendingLiveSends--
                expiredLiveSends++
            }
            state.backlog.value = state.pending.size
            if (state.pending.isEmpty()) {
                state.inFlight = false
                dropSendState(key)
                return false
            }
            state.pending.peekFirst()
        } ?: return false
        val outcome = try {
            val accepted = when (key.direction) {
                SendDirection.CLIENT_WRITE -> {
                    val gatt = request.gatt
                    if (gatt == null) {
                        false
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(
                            request.characteristic,
                            request.data,
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        request.characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        request.characteristic.value = request.data
                        gatt.writeCharacteristic(request.characteristic)
                    }
                }
                SendDirection.SERVER_NOTIFICATION -> {
                    val server = request.gattServer
                    if (server == null) {
                        false
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        server.notifyCharacteristicChanged(
                            request.device,
                            request.characteristic,
                            false,
                            request.data
                        ) == BluetoothStatusCodes.SUCCESS
                    } else {
                        request.characteristic.value = request.data
                        server.notifyCharacteristicChanged(request.device, request.characteristic, false)
                    }
                }
            }
            if (accepted) StartOutcome.ACCEPTED else StartOutcome.RETRYABLE_FAILURE
        } catch (error: Throwable) {
            if (error.isDeadObject()) {
                Log.w(TAG, "BLE ${key.direction} binder dead; dropping pending sends: ${error.message}")
                StartOutcome.FATAL_FAILURE
            } else if (error is Exception) {
                Log.w(TAG, "BLE ${key.direction} failed to start: ${error.message}")
                StartOutcome.RETRYABLE_FAILURE
            } else {
                throw error
            }
        }
        return when (outcome) {
            StartOutcome.ACCEPTED -> true
            StartOutcome.RETRYABLE_FAILURE -> rejectStart(key)
            StartOutcome.FATAL_FAILURE -> {
                synchronized(sendLock) { dropSendState(key) }
                onDeadLink?.invoke(key.deviceAddress, key.linkID)
                false
            }
        }
    }

    private fun isLinkStillConnected(key: SendKey): Boolean {
        val current = connectionTracker.getDeviceConnection(key.deviceAddress, key.linkID) ?: return false
        return when (key.direction) {
            SendDirection.CLIENT_WRITE -> current.isClient && current.isReady
            SendDirection.SERVER_NOTIFICATION -> !current.isClient && current.isSubscribed
        }
    }

    private fun rejectStart(key: SendKey): Boolean {
        val linkAlive = isLinkStillConnected(key)
        var nextDelayMs = SEND_RETRY_DELAY_MS
        val schedule = synchronized(sendLock) {
            val state = sendStates[key] ?: return false
            state.inFlight = false
            val head = state.pending.peekFirst() ?: run {
                dropSendState(key)
                return false
            }
            if (!linkAlive) {
                Log.d(TAG, "BLE ${key.direction} link disconnected or replaced; clearing ${state.pending.size} pending sends")
                dropSendState(key)
                return false
            }
            head.startRetries++
            if (state.retryScheduled) {
                false
            } else {
                // Bounded exponential backoff (15ms -> 30ms -> 60ms -> 120ms -> 250ms) so transient
                // GATT busy never spins CPU and accepted file transfers are never silently dropped
                // while this link generation remains connected.
                val shift = (head.startRetries - 1).coerceAtMost(4)
                nextDelayMs = (SEND_RETRY_DELAY_MS shl shift).coerceAtMost(MAX_START_RETRY_DELAY_MS)
                state.retryScheduled = true
                true
            }
        }
        if (schedule) {
            connectionScope.launch {
                delay(nextDelayMs)
                val stillConnected = isLinkStillConnected(key)
                val retry = synchronized(sendLock) {
                    val state = sendStates[key] ?: return@synchronized false
                    state.retryScheduled = false
                    if (!stillConnected) {
                        dropSendState(key)
                        false
                    } else if (!state.inFlight && state.pending.isNotEmpty()) {
                        state.inFlight = true
                        true
                    } else false
                }
                if (retry) startHead(key)
            }
        }
        return linkAlive
    }

    fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) {
        completeSend(SendKey(deviceAddress, linkID, SendDirection.CLIENT_WRITE), status)
    }

    fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) {
        if (linkID == null) return
        completeSend(SendKey(deviceAddress, linkID, SendDirection.SERVER_NOTIFICATION), status)
    }

    private fun completeSend(key: SendKey, status: Int) {
        var retry = false
        val startNext = synchronized(sendLock) {
            val state = sendStates[key] ?: return
            val head = state.pending.peekFirst() ?: run {
                dropSendState(key)
                return
            }
            state.inFlight = false
            if (status != BluetoothGatt.GATT_SUCCESS && head.callbackFailures < MAX_CALLBACK_RETRIES) {
                head.callbackFailures++
                retry = true
                false
            } else {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.w(TAG, "BLE ${key.direction} failed with status $status after retries")
                }
                state.pending.removeFirst()
                state.pendingBytes -= head.data.size
                if (head.isLive) state.pendingLiveSends--
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    completedSends.incrementAndGet()
                    completedBytes.addAndGet(head.data.size.toLong())
                    if (key.direction == SendDirection.SERVER_NOTIFICATION) completedNotifications.incrementAndGet()
                }
                state.backlog.value = state.pending.size
                if (state.pending.isEmpty()) {
                    dropSendState(key)
                    false
                } else {
                    state.inFlight = true
                    true
                }
            }
        }
        if (retry) {
            rejectStart(key)
        } else if (startNext) {
            if (isLinkStillConnected(key)) {
                startHead(key)
            } else {
                synchronized(sendLock) { dropSendState(key) }
            }
        }
    }

    fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
        synchronized(sendLock) {
            dropSendState(SendKey(deviceAddress, linkID, SendDirection.SERVER_NOTIFICATION))
        }
    }

    fun onLinkDisconnected(deviceAddress: String, linkID: String?) {
        synchronized(sendLock) {
            sendStates.keys
                .filter { it.deviceAddress == deviceAddress && (linkID == null || it.linkID == linkID) }
                .forEach(::dropSendState)
        }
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
        synchronized(sendLock) { sendStates.keys.toList().forEach(::dropSendState) }
        // Close the actor gracefully
        broadcasterActor.close()

        // Cancel the broadcaster scope
        broadcasterScope.cancel()
    }
} 
