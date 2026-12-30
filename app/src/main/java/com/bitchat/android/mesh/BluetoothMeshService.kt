package com.bitchat.android.mesh

import com.bitchat.android.service.TransportBridgeService
import android.content.Context
import android.util.Log
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.services.VerificationService
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.util.AppConstants
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The Bluetooth mesh: runs the shared [MeshCore] over BLE links, and owns their lifecycle.
 *
 * An instance is started once. After [stopServices], [dispose] or [stopForPanic] it cannot be
 * started again; [isReusable] tells its holder to create a new one.
 */
class BluetoothMeshService(private val context: Context) : TransportBridgeService.TransportLayer {
    private val debugManager by lazy {
        try { DebugSettingsManager.getInstance() } catch (_: Exception) { null }
    }

    private val encryptionService = EncryptionService(context)

    /** The first 16 hex digits of the persisted Noise identity fingerprint. */
    val myPeerID: String = encryptionService.getIdentityFingerprint().take(16)
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    var delegate: BluetoothMeshDelegate?
        get() = meshCore.delegate as BluetoothMeshDelegate?
        set(value) { meshCore.delegate = value }

    private val phoneHooks = PhoneMeshHooks(
        context = context,
        myPeerID = myPeerID,
        peerNickname = { meshCore.getPeerNickname(it) },
        peerFingerprint = ::getPeerFingerprint
    )
    private val meshCore: MeshCore = MeshCore(
        context = context,
        scope = serviceScope,
        transport = BleTransport(),
        encryptionService = encryptionService,
        myPeerID = myPeerID,
        maxTtl = MAX_TTL,
        gossip = MeshGossipSource.Built { peers ->
            createPhoneGossipManager(context, myPeerID, serviceScope, encryptionService, peers) {
                meshCore.delegate?.getNickname()
            }
        },
        hooks = phoneHooks.create().copy(
            onAnnounceProcessed = { routed, _ -> observeDirectAnnouncement(routed) },
            onPeerRemoved = { peerID ->
                noiseDirectLink.onPeerRemoved(peerID)
                // Nothing may be routed through a peer that is gone.
                try { MeshGraphService.getInstance().removePeer(peerID) } catch (_: Exception) { }
            },
            onKeyExchangeCompleted = { peerID, address, linkID ->
                noiseDirectLink.onKeyExchangeCompleted(peerID, address, linkID)
            },
            onSessionRemoved = { peerID -> noiseDirectLink.onSessionRemoved(peerID) },
            readReceiptInterceptor = ::sendGeohashReadReceipt
        ),
        policy = MeshPolicy(
            hidePeersWhileInactive = true,
            startHandshakesInline = true,
            hasDirectLink = { peerID -> connectionManager.hasObservedPeer(peerID) }
        )
    )
    internal val connectionManager =
        BluetoothConnectionManager(context, myPeerID, meshCore.fragmentManager)

    /** Proves which peer a direct link belongs to, and revalidates cached sessions on a new one. */
    private val noiseDirectLink = NoiseDirectLinkCoordinator(
        isLinkCurrent = connectionManager::isLinkCurrent,
        getObservedPeer = connectionManager::getObservedPeerForLink,
        hasEstablishedSession = encryptionService::hasEstablishedSession,
        canInitiateHandshake = meshCore::isPeerReachable,
        initiateReconnectHandshake = encryptionService::initiateReconnectHandshake,
        abandonReconnectHandshake = { peerID, message1 ->
            encryptionService.abandonReconnectHandshake(peerID, message1)
        },
        initiateFreshHandshake = meshCore::initiateNoiseHandshake,
        sendHandshake = meshCore::sendNoiseHandshake,
        onRevalidateLog = { peerID ->
            Log.i(TAG, "Revalidating cached Noise session on fresh direct link to ${peerID.take(8)}")
        },
        onRevalidateError = { peerID, e ->
            Log.w(TAG, "Failed to revalidate Noise session with ${peerID.take(8)}: ${e.message}")
        }
    )

    private val panicStopped = AtomicBoolean(false)
    private val lifecycleLock = Any()
    private var stopping = false
    private var disposed = false
    private val nicknameResolver: (String) -> String? = { peerID -> meshCore.getPeerNickname(peerID) }

    init {
        Log.i(TAG, "Initializing BluetoothMeshService for peer=$myPeerID")
        LiveMediaLinkBoost.applier = { high -> connectionManager.setLinkPriority(high) }
        VerificationService.configure(encryptionService)
        try {
            connectionManager.setNicknameResolver(nicknameResolver)
            debugManager?.setNicknameResolver(nicknameResolver)
        } catch (_: Exception) { }
        connectionManager.delegate = BluetoothLinkEvents(
            scope = serviceScope,
            meshCore = meshCore,
            connectionManager = connectionManager,
            noiseDirectLink = noiseDirectLink
        )
        encryptionService.onSessionEstablished = { peerID ->
            Log.d(TAG, "BLE Noise session established with ${peerID.take(8)}")
            phoneHooks.onSessionEstablished(peerID)
        }
        MeshServiceHolder.setGossipManager(meshCore.gossipSyncManager, meshCore::signForBroadcast)
        if (isBleTransportEnabled()) {
            TransportBridgeService.register(TRANSPORT_ID, this)
        }
    }

    // Lifecycle

    fun startServices() {
        if (meshCore.isActive) {
            Log.w(TAG, "Mesh service already active, ignoring duplicate start request")
            return
        }
        if (!isBleTransportEnabled()) {
            Log.i(TAG, "BLE transport disabled by debug settings; not starting mesh service")
            connectionManager.disableTransport()
            TransportBridgeService.unregister(TRANSPORT_ID)
            MeshServiceHolder.stopSharedGossip(TRANSPORT_ID)
            clearPublishedPeers()
            return
        }
        if (meshCore.isTerminated) {
            Log.e(TAG, "Mesh service instance was terminated; create a new instance instead of restarting")
            return
        }
        Log.i(TAG, "Starting Bluetooth mesh service with peer ID: $myPeerID")
        if (connectionManager.startServices()) {
            meshCore.startCore()
            TransportBridgeService.register(TRANSPORT_ID, this)
            MeshServiceHolder.startSharedGossip(TRANSPORT_ID)
        } else {
            Log.e(TAG, "Failed to start Bluetooth services")
        }
    }

    /** Applies the debug master transport toggle without destroying this mesh instance. */
    fun setBleTransportEnabled(enabled: Boolean) {
        if (enabled) startServices() else pauseServicesForTransportDisable()
    }

    private fun pauseServicesForTransportDisable() {
        Log.i(TAG, "Disabling BLE mesh transport")
        meshCore.stopCore()
        MeshServiceHolder.stopSharedGossip(TRANSPORT_ID)
        TransportBridgeService.unregister(TRANSPORT_ID)
        clearPublishedPeers()
        noiseDirectLink.clearAll()
        connectionManager.disableTransport()
        meshCore.refreshPeerList()
    }

    /**
     * Says goodbye and releases this mesh shortly after. Does nothing on an inactive mesh, which
     * may still be started later; [dispose] releases a mesh whether or not it ever started.
     */
    fun stopServices() {
        if (!meshCore.isActive) {
            Log.w(TAG, "Mesh service not active, ignoring stop request")
            return
        }
        Log.i(TAG, "Stopping Bluetooth mesh service")
        meshCore.stopCore()
        TransportBridgeService.unregister(TRANSPORT_ID)
        clearPublishedPeers()
        // Release ownership before a replacement instance can claim the same transport ID.
        release("shared gossip") { MeshServiceHolder.stopSharedGossip(TRANSPORT_ID) }
        release("leave") { meshCore.sendLeaveAnnouncement() }
        meshCore.terminate()
        synchronized(lifecycleLock) {
            if (disposed) return
            stopping = true
        }
        serviceScope.launch {
            try {
                delay(LEAVE_GRACE_MS)
            } finally {
                disposeNow()
            }
        }
    }

    /**
     * Releases the scope, links, debug resolver and encryption state of this mesh, even if it
     * never started because Bluetooth was off, a permission was missing or BLE was disabled.
     */
    fun dispose() {
        synchronized(lifecycleLock) {
            if (stopping) return
        }
        disposeNow()
    }

    private fun disposeNow() {
        synchronized(lifecycleLock) {
            if (disposed) return
            disposed = true
            stopping = false
        }
        meshCore.terminate()
        release("debug nickname resolver") { debugManager?.clearNicknameResolver(nicknameResolver) }
        release("connections") { connectionManager.stopServices() }
        release("mesh core") { meshCore.shutdown() }
        release("encryption") { encryptionService.shutdown() }
        serviceScope.cancel()
        Log.i(TAG, "BluetoothMeshService terminated and scope cancelled")
    }

    /** False once this instance was stopped, disposed or lost one of its scopes. */
    fun isReusable(): Boolean =
        !meshCore.isTerminated && serviceScope.isActive && connectionManager.isReusable()

    /**
     * Panic teardown without the goodbye of [stopServices]: ends ingress and workers at once, and
     * wipes the gossip archive before gossip stops, because stopping writes the archive.
     */
    fun stopForPanic() {
        if (!panicStopped.compareAndSet(false, true)) return
        Log.w(TAG, "Immediately stopping Bluetooth mesh service for panic")
        synchronized(lifecycleLock) {
            disposed = true
            stopping = false
        }
        meshCore.terminate {
            meshCore.delegate = null
            connectionManager.delegate = null
        }
        encryptionService.onSessionEstablished = null
        encryptionService.onHandshakeRecoveryRequired = null
        TransportBridgeService.unregister(TRANSPORT_ID)
        clearPublishedPeers()
        release("debug nickname resolver") { debugManager?.clearNicknameResolver(nicknameResolver) }

        meshCore.stopForPanic(
            stopRadio = { connectionManager.stopServices() },
            endSessions = {
                try { encryptionService.shutdown() } finally { noiseDirectLink.clearAll() }
            }
        )
        release("shared gossip") { MeshServiceHolder.stopSharedGossipForPanic(TRANSPORT_ID) }
        release("gossip") { meshCore.gossipSyncManager.stop() }
        serviceScope.cancel()
        Log.i(TAG, "BluetoothMeshService stopped for panic and scope cancelled")
    }

    fun clearAllInternalData() {
        Log.w(TAG, "Clearing all mesh service internal data")
        try {
            stopForPanic()
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing mesh service internal data: ${e.message}")
        }
    }

    /** Deletes the persisted identity, Ed25519 signing keys included. */
    fun clearAllEncryptionData(): Boolean {
        Log.w(TAG, "Clearing all encryption data")
        return try {
            meshCore.clearAllEncryptionData()
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing encryption data: ${e.message}")
            false
        }
    }

    private fun clearPublishedPeers() {
        try { AppStateStore.clearTransportPeers(TRANSPORT_ID) } catch (_: Exception) { }
        try { AppStateStore.clearTransportDirectPeers(TRANSPORT_ID) } catch (_: Exception) { }
    }

    private fun release(part: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Could not release $part: ${e.javaClass.simpleName}")
        }
    }

    // Packets from the other transports

    override fun hasEstablishedNoiseSession(peerID: String): Boolean = hasEstablishedSession(peerID)

    override fun send(packet: RoutedPacket) {
        if (!acceptsFromBridge(packet.packet)) return
        val isLiveVideo = packet.liveMedia || packet.packet.type == MessageType.VIDEO_FRAME.value
        // A high-rate Wi-Fi Aware stream must not overflow the GATT send queue.
        if (isLiveVideo && connectionManager.deepestLinkBacklog() >= MAX_BRIDGED_VIDEO_BACKLOG) return
        connectionManager.broadcastPacket(packet)
    }

    override suspend fun sendAndReport(packet: RoutedPacket): Boolean =
        acceptsFromBridge(packet.packet) &&
            connectionManager.broadcastControlPacketAndAwaitAcceptance(packet)

    override fun sendToPeer(peerID: String, packet: BitchatPacket) {
        if (acceptsFromBridge(packet)) connectionManager.sendPacketToPeer(peerID, packet)
    }

    override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
        if (acceptsFromBridge(packet)) connectionManager.sendBulkToPeer(peerID, packet)
    }

    private fun acceptsFromBridge(packet: BitchatPacket): Boolean =
        !meshCore.isTerminated && isBleTransportEnabled() && !NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(
            packet,
            myPeerID,
            connectionManager::hasObservedPeer
        )

    private fun isBleTransportEnabled(): Boolean {
        return try {
            DebugSettingsManager.getInstance().bleEnabled.value
        } catch (_: Exception) {
            try { DebugPreferenceManager.getBleEnabled(true) } catch (_: Exception) { true }
        }
    }

    /** Learns which peer is on the other end of the link a direct announcement came over. */
    private fun observeDirectAnnouncement(routed: RoutedPacket) {
        val observation = DirectLinkAnnouncementPolicy.observationFor(routed, MAX_TTL) ?: return
        val isCurrent = connectionManager.observePeerIfCurrent(
            observation.relayAddress,
            observation.ingressLinkID,
            observation.peerID
        )
        if (!isCurrent) {
            Log.d(TAG, "Ignoring ANNOUNCE from stale BLE link ${observation.relayAddress}")
            return
        }
        Log.d(TAG, "Observed direct BLE route ${observation.relayAddress} to ${observation.peerID}")
        meshCore.refreshPeerList()
        try {
            meshCore.gossipSyncManager.scheduleInitialSyncToPeer(observation.peerID, INITIAL_SYNC_DELAY_MS)
        } catch (_: Exception) { }
        noiseDirectLink.onDirectAnnounce(observation)
    }

    /** Receipts in a geohash conversation travel over Nostr. */
    private fun sendGeohashReadReceipt(messageID: String, recipientPeerID: String): Boolean {
        val router = runCatching { MessageRouter.tryGetInstance() }.getOrNull() ?: return false
        val isGeohashAlias = try {
            GeohashConversationRegistry.pubkey(recipientPeerID) != null
        } catch (_: Exception) {
            false
        }
        if (!isGeohashAlias) return false
        router.sendReadReceipt(ReadReceipt(messageID), recipientPeerID)
        return true
    }

    // Sending

    fun sendMessage(
        content: String,
        mentions: List<String> = emptyList(),
        channel: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) = meshCore.sendMessage(content, mentions, channel, timestampMs)

    fun sendPrivateMessage(
        content: String,
        recipientPeerID: String,
        recipientNickname: String,
        messageID: String? = null
    ) = meshCore.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)

    fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String) =
        meshCore.sendReadReceipt(messageID, recipientPeerID, readerNickname)

    fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray) =
        meshCore.sendVerifyChallenge(peerID, noiseKeyHex, nonceA)

    fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray) =
        meshCore.sendVerifyResponse(peerID, noiseKeyHex, nonceA)

    fun sendGroupInvite(payload: ByteArray, recipientPeerID: String) =
        meshCore.sendGroupInvite(payload, recipientPeerID)

    fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String) =
        meshCore.sendGroupKeyUpdate(payload, recipientPeerID)

    fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean = true) =
        meshCore.broadcastGroupMessage(payload, recordForGossip)

    fun broadcastCrewBeacon(payload: ByteArray, senderID: ByteArray) =
        meshCore.broadcastCrewBeacon(payload, senderID)

    fun sendBoardPayload(payload: ByteArray): Boolean = meshCore.sendBoardPayload(payload)

    fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String? = null): Boolean =
        meshCore.sendNostrCarrier(payload, recipientPeerID)

    fun sendFileBroadcast(file: BitchatFilePacket) = meshCore.sendFileBroadcast(file)

    fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket) =
        meshCore.sendFilePrivate(recipientPeerID, file)

    fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation =
        meshCore.prepareFilePrivate(recipientPeerID, file, transferId, allowLegacyFallback)

    fun cancelFileTransfer(transferId: String): Boolean = meshCore.cancelFileTransfer(transferId)

    fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) =
        meshCore.sendVoiceFrame(recipientPeerID, payload)

    fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) =
        meshCore.sendVideoFrame(recipientPeerID, payload)

    fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) =
        meshCore.sendVideoFeedback(streamerPeerID, isPrivate, payload)

    fun liveSendBacklog(): Int = connectionManager.deepestLinkBacklog() + meshCore.liveSendBacklog()

    /** Diagnostics: completed BLE sends, their bytes, and live sends dropped as stale. */
    fun bleSendCounters(): LongArray = connectionManager.sendCounters()

    fun liveSendPacketBudget(recipientPeerID: String?): Int =
        connectionManager.bleLivePacketBudget(isBroadcast = recipientPeerID == null)

    fun sendBroadcastAnnounce() = meshCore.sendBroadcastAnnounce()

    fun sendAnnouncementToPeer(peerID: String) = meshCore.sendAnnouncementToPeer(peerID)

    // Peers

    fun getPeerNicknames(): Map<String, String> = meshCore.getPeerNicknames()

    fun getPeerRSSI(): Map<String, Int> = meshCore.getPeerRSSI()

    fun getPeerFingerprint(peerID: String): String? = meshCore.getPeerFingerprint(peerID)

    fun getActivePeerCount(): Int = meshCore.getActivePeerCount()

    /** While the mesh is stopped, nobody is connected. */
    fun getPeerInfo(peerID: String): PeerInfo? {
        val info = meshCore.getPeerInfo(peerID) ?: return null
        return if (meshCore.isActive) info else info.copy(isConnected = false, isDirectConnection = false)
    }

    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = meshCore.getHistoricalPeerInfo(peerID)

    fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean = meshCore.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified)

    // Noise sessions and identity

    fun hasEstablishedSession(peerID: String): Boolean = meshCore.hasEstablishedSession(peerID)

    fun getSessionState(peerID: String): NoiseSession.NoiseSessionState = meshCore.getSessionState(peerID)

    fun initiateNoiseHandshake(peerID: String) = meshCore.initiateNoiseHandshake(peerID)

    fun shouldShowEncryptionIcon(peerID: String): Boolean = meshCore.shouldShowEncryptionIcon(peerID)

    fun getEncryptedPeers(): List<String> = meshCore.getEncryptedPeers()

    fun getIdentityFingerprint(): String = meshCore.getIdentityFingerprint()

    fun getStaticNoisePublicKey(): ByteArray? = meshCore.getStaticNoisePublicKey()

    fun getSigningPublicKey(): ByteArray? = meshCore.getSigningPublicKey()

    fun signData(data: ByteArray): ByteArray? = meshCore.signData(data)

    // Diagnostics

    fun getDeviceAddressForPeer(peerID: String): String? = meshCore.getDeviceAddressForPeer(peerID)

    fun getDeviceAddressToPeerMapping(): Map<String, String> = meshCore.getDeviceAddressToPeerMapping()

    fun printDeviceAddressesForPeers(): String =
        meshCore.getDebugInfoWithDeviceAddresses(connectionManager.getAddressPeerSnapshot())

    fun getDebugStatus(): String = meshCore.getDebugStatus(
        transportInfo = connectionManager.getDebugInfo(),
        deviceMap = connectionManager.getAddressPeerSnapshot(),
        title = "Bluetooth Mesh Service Debug Status"
    )

    private inner class BleTransport : MeshTransport {
        override val id: String = TRANSPORT_ID

        override val isEnabled: Boolean get() = isBleTransportEnabled()

        /** A packet BLE did not queue counts as not sent, and its sender may retry it. */
        override val bridgesUnsentPackets: Boolean get() = false

        override fun broadcastPacket(routed: RoutedPacket): Boolean =
            isEnabled && connectionManager.broadcastPacket(routed)

        /** Keeps receipts in order with other BLE traffic and lets them travel through the mesh. */
        override suspend fun broadcastControlPacket(routed: RoutedPacket): Boolean =
            connectionManager.broadcastControlPacketAndAwaitAcceptance(routed)

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean =
            connectionManager.sendPacketToPeer(peerID, packet)

        override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket): Boolean =
            connectionManager.sendBulkToPeer(peerID, packet)

        override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean =
            connectionManager.sendToPeer(peerID, routed)

        override fun cancelTransfer(transferId: String): Boolean =
            connectionManager.cancelTransfer(transferId)

        override fun getDeviceAddressForPeer(peerID: String): String? =
            connectionManager.getAddressForObservedPeer(peerID)

        override fun getDeviceAddressToPeerMapping(): Map<String, String> =
            connectionManager.getAddressPeerSnapshot()

        override fun getTransportDebugInfo(): String = connectionManager.getDebugInfo()
    }

    private companion object {
        const val TAG = "BluetoothMeshService"
        const val TRANSPORT_ID = "BLE"
        val MAX_TTL: UByte = AppConstants.MESSAGE_TTL_HOPS

        /** Time for the leave announcement to go out. */
        const val LEAVE_GRACE_MS = 200L
        const val INITIAL_SYNC_DELAY_MS = 1_000L
        const val MAX_BRIDGED_VIDEO_BACKLOG = 12
    }
}

/**
 * Delegate interface for BLE mesh callbacks. Extends the shared mesh delegate so
 * transport-agnostic facades can receive the same callback stream.
 */
interface BluetoothMeshDelegate : MeshDelegate {
    override fun didReceiveVerifyChallenge(peerID: String, payload: ByteArray, timestampMs: Long)
    override fun didReceiveVerifyResponse(peerID: String, payload: ByteArray, timestampMs: Long)
}
