package com.bitchat.android.mesh

import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.favorites.FavoriteControlMessage
import android.content.Context
import android.util.Log
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.sync.GossipSyncManager
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared mesh coordinator that wires all mesh-layer components and provides common APIs
 * for send/receive operations across transports.
 */
class MeshCore(
    private val context: Context,
    private val scope: CoroutineScope,
    private val transport: MeshTransport,
    private val encryptionService: EncryptionService,
    val myPeerID: String,
    private val maxTtl: UByte,
    sharedGossipManager: GossipSyncManager?,
    gossipConfigProvider: GossipSyncManager.ConfigProvider,
    private val hooks: Hooks = Hooks(),
    /** Features this device can actually serve; the watch supports fewer than the phone. */
    private val localCapabilities: PeerCapabilities = PeerCapabilities.LOCAL_SUPPORTED
) {
    data class Hooks(
        /**
         * Reflects a decoded message into transport-owned state before delegate dispatch.
         * Return false to suppress all downstream effects for a rejected message.
         */
        val onMessageReceived: ((BitchatMessage) -> Boolean)? = null,
        val onAnnounceProcessed: ((RoutedPacket, Boolean) -> Unit)? = null,
        val onPeerListUpdated: ((List<String>) -> Unit)? = null,
        val onDeliveryAckReceived: ((String, String) -> Unit)? = null,
        val onReadReceiptReceived: ((String, String) -> Unit)? = null,
        val readReceiptInterceptor: ((String, String) -> Boolean)? = null,
        val onReadReceiptSent: ((String) -> Unit)? = null,
        val announcementNicknameProvider: (() -> String?)? = null,
        val leavePayloadProvider: (() -> ByteArray)? = null,
        val onPeerFavoritedUs: ((conversationID: String, senderNickname: String, isMutual: Boolean) -> Unit)? = null,
        /** The chat line about a favorite in the user's language; English without it. */
        val favoriteNotice: ((FavoriteControlMessage, peerName: String, weFavoriteThem: Boolean) -> String)? = null
    )

    private val peerManager = PeerManager()
    val fragmentManager = FragmentManager()
    private val readReceiptRetrySender = RetryingControlPacketSender(scope)
    private val authenticatedPeerStateStore = SecureAuthenticatedPeerStateStore(context)
    private val authenticatedPeerState by lazy {
        AuthenticatedPeerStateCoordinator(
            scope = scope,
            authenticatedSessionProvider = encryptionService::getAuthenticatedSession,
            withAuthenticatedSession = encryptionService::withAuthenticatedSession,
            store = authenticatedPeerStateStore,
            localStateProvider = {
                AuthenticatedPeerState(
                    MeshGamesTraffic.effectiveCapabilities(
                        MeshBridgeTraffic.effectiveCapabilities(localCapabilities)
                    ),
                    requireNotNull(encryptionService.getSigningPublicKey())
                )
            },
            applyAuthenticatedState = peerManager::applyAuthenticatedPeerState,
            sendState = ::sendAuthenticatedPeerState,
            onResolution = { peerID ->
                delegate?.didResolvePrivateMediaPolicy(peerID)
                MeshGroupTraffic.handler?.onPeerReady(peerID)
                MeshGamesTraffic.handler?.onPeerReady(peerID)
            }
        )
    }
    private val privateMediaSecurity by lazy { PrivateMediaSecurityController(
        authenticatedSessionProvider = encryptionService::getAuthenticatedSession,
        peerStateStatusProvider = authenticatedPeerState::status,
        isPrivateMediaPinned = authenticatedPeerState::isPrivateMediaPinned
    ) }
    private val privateMediaPreparer by lazy {
        PrivateMediaTransferPreparer(
            senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            ttl = maxTtl,
            policyProvider = privateMediaSecurity::sendPolicy,
            encrypt = { plaintext, peerID, authenticatedSession ->
                try {
                    PrivateMediaEncryptionResult.Success(
                        encryptionService.encryptForSession(
                            plaintext,
                            peerID,
                            authenticatedSession
                        )
                    )
                } catch (_: com.bitchat.android.noise.NoiseSessionError.SessionGenerationChanged) {
                    PrivateMediaEncryptionResult.GenerationChanged
                } catch (_: com.bitchat.android.noise.NoiseSessionError.SessionNotFound) {
                    PrivateMediaEncryptionResult.GenerationChanged
                } catch (_: com.bitchat.android.noise.NoiseSessionError.SessionNotEstablished) {
                    PrivateMediaEncryptionResult.GenerationChanged
                } catch (_: Exception) {
                    PrivateMediaEncryptionResult.Failed
                }
            },
            finalizeRoutedAndSigned = ::routeAndSignPrivateMediaStrict,
            fragment = fragmentManager::createFragments
        )
    }
    private val securityManager = SecurityManager(encryptionService, myPeerID)
    private val messageHandler = MessageHandler(myPeerID, context.applicationContext)
    private val packetProcessor = PacketProcessor(myPeerID)
    /** Live voice and live video share one best-effort, drop-when-full send queue. */
    private data class LiveFrameRequest(
        val recipientPeerID: String?,
        val payload: ByteArray,
        val isVideo: Boolean,
        /** Public packet addressed to one peer (a viewer's report to the streamer); never encrypted. */
        val publicRecipient: String? = null
    )
    private val liveFrameQueue = Channel<LiveFrameRequest>(capacity = 512)
    private val liveFrameQueueDepth = java.util.concurrent.atomic.AtomicInteger(0)
    private val directPeers = ConcurrentHashMap.newKeySet<String>()
    private val handshakeRecovery = NoiseHandshakeRecoveryDispatcher(
        isPeerReachable = { peerID -> isActive && peerManager.isPeerActive(peerID) },
        prepare = encryptionService::prepareHandshakeRecovery,
        cancel = encryptionService::cancelHandshakeRecovery,
        sendHandshake = ::broadcastNoiseHandshake
    )

    val gossipSyncManager: GossipSyncManager =
        sharedGossipManager ?: GossipSyncManager(
            myPeerID = myPeerID,
            scope = scope,
            configProvider = gossipConfigProvider,
            hasPeersProvider = {
                peerManager.getActivePeerCount() > 0 ||
                    directPeers.isNotEmpty() ||
                    com.bitchat.android.services.AppStateStore.directPeers.value.isNotEmpty()
            },
            syncIntervalProvider = {
                GossipSyncManager.recommendedSyncIntervalMs(PowerManager.getInstance(context).profile.value)
            },
            syncIntervalFlow = PowerManager.getInstance(context).profile
                .map { GossipSyncManager.recommendedSyncIntervalMs(it) }
                .distinctUntilChanged()
        )
    private val ownsGossipManager: Boolean = sharedGossipManager == null

    var delegate: MeshDelegate? = null

    @Volatile
    private var isActive = false
    @Volatile
    private var terminated = false
    private val panicTeardownLock = Any()

    private fun recordPublicPacketForGossip(packet: BitchatPacket) {
        synchronized(panicTeardownLock) {
            if (terminated) return
            gossipSyncManager.onPublicPacketSeen(packet)
        }
    }

    init {
        scope.launch {
            for (request in liveFrameQueue) {
                liveFrameQueueDepth.decrementAndGet()
                dispatchLiveFrame(request)
            }
        }
        messageHandler.packetProcessor = packetProcessor
        peerManager.isPeerDirectlyConnected = { peerID -> directPeers.contains(peerID) }
        setupDelegates()
        // A handshake that owns a retry timed out: retry once while the peer is reachable.
        encryptionService.onHandshakeRecoveryRequired = { request ->
            scope.launch { handshakeRecovery.handle(request) }
        }

        if (sharedGossipManager == null) {
            gossipSyncManager.delegate = object : GossipSyncManager.Delegate {
                override fun sendPacket(packet: BitchatPacket) {
                    dispatchGlobal(RoutedPacket(packet))
                }

                override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                    transport.sendPacketToPeer(peerID, packet)
                    TransportBridgeService.sendToPeer(transport.id, peerID, packet)
                }

                override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
                    transport.sendBulkToPeer(peerID, packet)
                    TransportBridgeService.sendToPeer(transport.id, peerID, packet)
                }

                override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket {
                    return signPacketBeforeBroadcast(packet)
                }
            }
        }
    }

    fun startCore() {
        if (terminated || isActive) return
        isActive = true
        if (ownsGossipManager) {
            gossipSyncManager.start()
        }
    }

    fun stopCore() {
        if (!isActive) return
        isActive = false
        directPeers.clear()
        if (ownsGossipManager) {
            gossipSyncManager.stop()
        }
    }

    /**
     * Panic teardown: atomically closes gossip packet recording, shuts down packet processing
     * and managers synchronously, clears in-memory state, and wipes the gossip archive before
     * stopping any owned gossip manager.
     */
    fun stopForPanic() {
        synchronized(panicTeardownLock) {
            terminated = true
            isActive = false
            delegate = null
        }
        encryptionService.onHandshakeRecoveryRequired = null
        encryptionService.onSessionEstablished = null
        directPeers.clear()
        try { packetProcessor.shutdown() } catch (_: Exception) { }
        try { peerManager.shutdown() } catch (_: Exception) { }
        try { fragmentManager.shutdown() } catch (_: Exception) { }
        try { securityManager.shutdown() } catch (_: Exception) { }
        try { messageHandler.shutdown() } catch (_: Exception) { }
        try { fragmentManager.clearAllFragments() } catch (_: Exception) { }
        try { securityManager.clearAllData() } catch (_: Exception) { }
        try { peerManager.clearAllPeers() } catch (_: Exception) { }
        try { peerManager.clearAllFingerprints() } catch (_: Exception) { }
        try { gossipSyncManager.clear(wipeArchive = true) } catch (_: Exception) { }
        if (ownsGossipManager) {
            try { gossipSyncManager.stop() } catch (_: Exception) { }
        }
    }

    fun shutdown() {
        directPeers.clear()
        peerManager.shutdown()
        fragmentManager.shutdown()
        securityManager.shutdown()
        messageHandler.shutdown()
        packetProcessor.shutdown()
    }

    fun processIncoming(
        packet: BitchatPacket,
        peerID: String?,
        relayAddress: String?,
        ingressLinkID: String? = null
    ) {
        if (terminated) return
        packetProcessor.processPacket(
            RoutedPacket(
                packet = packet,
                peerID = peerID,
                relayAddress = relayAddress,
                ingressLinkID = ingressLinkID
            )
        )
    }

    fun sendFromBridge(packet: RoutedPacket) {
        transport.broadcastPacket(packet)
    }

    fun sendFromBridgeAndReport(packet: RoutedPacket): Boolean {
        return transport.broadcastPacket(packet)
    }

    private fun dispatchGlobal(routed: RoutedPacket) {
        transport.broadcastPacket(routed)
        TransportBridgeService.broadcast(transport.id, routed)
    }

    private suspend fun dispatchGlobalAndReport(routed: RoutedPacket): Boolean {
        val acceptedByLocalTransport = transport.broadcastPacket(routed)
        val acceptedByBridgedTransport =
            TransportBridgeService.broadcastAndReport(transport.id, routed)
        return acceptedByLocalTransport || acceptedByBridgedTransport
    }

    private fun setupDelegates() {
        peerManager.delegate = object : PeerManagerDelegate {
            override fun onPeerListUpdated(peerIDs: List<String>) {
                try { com.bitchat.android.services.AppStateStore.setTransportPeers(transport.id, peerIDs) } catch (_: Exception) { }
                publishDirectPeers()
                try { hooks.onPeerListUpdated?.invoke(peerIDs) } catch (_: Exception) { }
                delegate?.didUpdatePeerList(peerIDs)
            }

            override fun onPeerRemoved(peerID: String) {
                directPeers.remove(peerID)
                authenticatedPeerState.clear(peerID)
                try { gossipSyncManager.removeAnnouncementForPeer(peerID) } catch (_: Exception) { }
                try { encryptionService.removePeer(peerID) } catch (_: Exception) { }
                try { peerManager.refreshPeerList() } catch (_: Exception) { }
            }
        }

        securityManager.delegate = object : SecurityManagerDelegate {
            override fun onKeyExchangeCompleted(
                peerID: String,
                authenticatedRemoteStaticKey: ByteArray,
                authenticatedSessionToken: ByteArray,
                directRelayAddress: String?,
                ingressLinkID: String?
            ) {
                authenticatedPeerState.onSessionAuthenticated(
                    peerID,
                    authenticatedRemoteStaticKey,
                    authenticatedSessionToken
                )
                scope.launch {
                    delay(100)
                    sendAnnouncementToPeer(peerID)
                }
            }

            override fun sendHandshakeResponse(peerID: String, response: ByteArray) {
                val responsePacket = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOISE_HANDSHAKE.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = MeshPacketUtils.hexStringToByteArray(peerID),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = response,
                    ttl = maxTtl
                )
                val signedPacket = signPacketBeforeBroadcast(responsePacket)
                if (directPeers.contains(peerID)) {
                    transport.broadcastPacket(RoutedPacket(signedPacket))
                } else {
                    dispatchGlobal(RoutedPacket(signedPacket))
                }
            }

            override fun getPeerInfo(peerID: String): PeerInfo? = peerManager.getPeerInfo(peerID)

            override fun getHistoricalPeerInfo(peerID: String): PeerInfo? =
                peerManager.getHistoricalPeerInfo(peerID)

            override fun onHistoricalPeerMessageVerified(peerID: String) {
                peerManager.promoteHistoricalPeer(peerID)
            }

            override fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? =
                authenticatedPeerState.persistedSigningKeyFor(noisePublicKey)
        }

        messageHandler.delegate = object : MessageHandlerDelegate {
            override fun addOrUpdatePeer(peerID: String, nickname: String): Boolean {
                return peerManager.addOrUpdatePeer(peerID, nickname)
            }

            override fun removePeer(peerID: String) {
                peerManager.removePeer(peerID)
                gossipSyncManager.removeGroupMessagesFrom(peerID)
            }

            override fun updatePeerNickname(peerID: String, nickname: String) {
                peerManager.addOrUpdatePeer(peerID, nickname)
            }

            override fun getPeerNickname(peerID: String): String? {
                return peerManager.getPeerNickname(peerID)
            }

            override fun getNetworkSize(): Int {
                return peerManager.getActivePeerCount()
            }

            override fun getMyNickname(): String? {
                return delegate?.getNickname()
            }

            override fun getPeerInfo(peerID: String): PeerInfo? {
                return peerManager.getPeerInfo(peerID)
            }

            override fun getHistoricalPeerInfo(peerID: String): PeerInfo? {
                return peerManager.getHistoricalPeerInfo(peerID)
            }

            override fun recordHistoricalPeerFromVerifiedAnnouncement(
                peerID: String,
                nickname: String,
                noisePublicKey: ByteArray,
                signingPublicKey: ByteArray,
                announcedAtMs: Long,
                forceReplace: Boolean
            ): Boolean {
                return peerManager.recordHistoricalPeerFromVerifiedAnnouncement(
                    peerID = peerID,
                    nickname = nickname,
                    noisePublicKey = noisePublicKey,
                    signingPublicKey = signingPublicKey,
                    announcedAtMs = announcedAtMs,
                    forceReplace = forceReplace
                )
            }

            override fun updatePeerInfoFromVerifiedAnnouncement(
                peerID: String,
                nickname: String,
                noisePublicKey: ByteArray,
                signingPublicKey: ByteArray,
                isVerified: Boolean,
                capabilities: com.bitchat.android.model.PeerCapabilities?,
                bridgeGeohash: String?,
                announcementAtMs: Long
            ): Boolean {
                return peerManager.updatePeerInfoFromVerifiedAnnouncement(
                    peerID,
                    nickname,
                    noisePublicKey,
                    signingPublicKey,
                    isVerified,
                    capabilities,
                    bridgeGeohash,
                    announcementAtMs
                )
            }

            override fun sendPacket(packet: BitchatPacket) {
                val signedPacket = signPacketBeforeBroadcast(packet)
                dispatchGlobal(RoutedPacket(signedPacket))
            }

            override fun relayPacket(routed: RoutedPacket) {
                dispatchGlobal(routed)
            }

            override fun getBroadcastRecipient(): ByteArray {
                return SpecialRecipients.BROADCAST
            }

            override fun verifySignature(packet: BitchatPacket, peerID: String): Boolean {
                return securityManager.verifySignature(packet, peerID)
            }

            override fun encryptForPeer(data: ByteArray, recipientPeerID: String): ByteArray? {
                return securityManager.encryptForPeer(data, recipientPeerID)
            }

            override fun decryptFromPeer(
                encryptedData: ByteArray,
                senderPeerID: String
            ): com.bitchat.android.noise.NoiseDecryptionResult? {
                return securityManager.decryptFromPeer(encryptedData, senderPeerID)
            }

            override fun verifyEd25519Signature(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean {
                return encryptionService.verifyEd25519Signature(signature, data, publicKey)
            }

            override fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? =
                authenticatedPeerState.persistedSigningKeyFor(noisePublicKey)

            override fun hasNoiseSession(peerID: String): Boolean {
                return encryptionService.hasEstablishedSession(peerID)
            }

            override fun hasOtherTransportNoiseSession(peerID: String): Boolean =
                TransportBridgeService.hasOtherTransportSession(transport.id, peerID)

            override fun removeNoiseSession(peerID: String) {
                try {
                    encryptionService.removePeer(peerID)
                } catch (e: Exception) {
                    Log.w("MeshCore", "Failed to remove Noise session for $peerID: ${e.message}")
                }
            }

            override fun initiateNoiseHandshake(peerID: String) {
                this@MeshCore.initiateNoiseHandshake(peerID)
            }

            override fun onAuthenticatedPeerStateReceived(
                peerID: String,
                state: AuthenticatedPeerState,
                authenticatedSession: com.bitchat.android.noise.AuthenticatedNoiseSession
            ) {
                authenticatedPeerState.receive(peerID, state, authenticatedSession)
            }

            override fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String? {
                return delegate?.decryptChannelMessage(encryptedContent, channel)
            }

            override fun hasMessage(messageID: String): Boolean =
                com.bitchat.android.services.AppStateStore.hasSeenMessage(messageID)

            override fun onMessageReceived(message: BitchatMessage) {
                if (hooks.onMessageReceived?.invoke(message) == false) return
                delegate?.didReceiveMessage(message)
            }

            override fun onChannelLeave(channel: String, fromPeer: String) {
                delegate?.didReceiveChannelLeave(channel, fromPeer)
            }

            override fun onDeliveryAckReceived(messageID: String, peerID: String) {
                try { hooks.onDeliveryAckReceived?.invoke(messageID, peerID) } catch (_: Exception) { }
                try {
                    com.bitchat.android.services.AppStateStore.updatePrivateMessageStatus(
                        messageID,
                        com.bitchat.android.model.DeliveryStatus.Delivered(peerID, java.util.Date())
                    )
                } catch (_: Exception) { }
                delegate?.didReceiveDeliveryAck(messageID, peerID)
            }

            override fun onReadReceiptReceived(messageID: String, peerID: String) {
                try { hooks.onReadReceiptReceived?.invoke(messageID, peerID) } catch (_: Exception) { }
                try {
                    com.bitchat.android.services.AppStateStore.updatePrivateMessageStatus(
                        messageID,
                        com.bitchat.android.model.DeliveryStatus.Read(peerID, java.util.Date())
                    )
                } catch (_: Exception) { }
                delegate?.didReceiveReadReceipt(messageID, peerID)
            }

            override fun onVerifyChallengeReceived(peerID: String, payload: ByteArray, timestampMs: Long) {
                delegate?.didReceiveVerifyChallenge(peerID, payload, timestampMs)
            }

            override fun onVerifyResponseReceived(peerID: String, payload: ByteArray, timestampMs: Long) {
                delegate?.didReceiveVerifyResponse(peerID, payload, timestampMs)
            }

            override fun onGroupInviteReceived(
                peerID: String,
                authenticatedRemoteStaticKey: ByteArray,
                payload: ByteArray
            ) {
                MeshGroupTraffic.handler?.onGroupInvite(authenticatedRemoteStaticKey, payload)
            }

            override fun onGroupKeyUpdateReceived(
                peerID: String,
                authenticatedRemoteStaticKey: ByteArray,
                payload: ByteArray
            ) {
                MeshGroupTraffic.handler?.onGroupKeyUpdate(authenticatedRemoteStaticKey, payload)
            }

            override fun onGroupMessageReceived(payload: ByteArray, timestampMs: Long) {
                MeshGroupTraffic.handler?.onGroupMessage(payload)
            }

            override fun onGameSignalReceived(
                peerID: String,
                authenticatedRemoteStaticKey: ByteArray,
                payload: ByteArray,
                timestampMs: Long
            ) {
                MeshGamesTraffic.handler?.onGameSignal(
                    peerID,
                    authenticatedRemoteStaticKey,
                    payload,
                    timestampMs
                )
            }

            override fun favoriteNotice(
                control: FavoriteControlMessage,
                peerName: String,
                weFavoriteThem: Boolean
            ): String = hooks.favoriteNotice?.invoke(control, peerName, weFavoriteThem)
                ?: control.notice(peerName, weFavoriteThem)

            override fun onPeerFavoritedUs(
                conversationID: String,
                senderNickname: String,
                isMutual: Boolean
            ) {
                try { hooks.onPeerFavoritedUs?.invoke(conversationID, senderNickname, isMutual) } catch (_: Exception) { }
            }
        }

        packetProcessor.delegate = object : PacketProcessorDelegate {
            override fun validatePacketSecurity(packet: BitchatPacket, peerID: String): Boolean {
                return securityManager.validatePacket(packet, peerID)
            }

            override fun updatePeerLastSeen(peerID: String) {
                peerManager.updatePeerLastSeen(peerID)
            }

            override fun getPeerNickname(peerID: String): String? {
                return peerManager.getPeerNickname(peerID)
            }

            override fun getNetworkSize(): Int {
                return peerManager.getActivePeerCount()
            }

            override fun getBroadcastRecipient(): ByteArray {
                return SpecialRecipients.BROADCAST
            }

            override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean {
                return securityManager.handleNoiseHandshake(routed)
            }

            override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean {
                return messageHandler.handleNoiseEncrypted(routed)
            }

            override suspend fun handleAnnounce(routed: RoutedPacket): Boolean {
                when (val result = messageHandler.handleAnnounceWithResult(routed)) {
                    AnnounceHandlingResult.Rejected -> return false
                    AnnounceHandlingResult.HistoricalAccepted -> {
                        try { recordPublicPacketForGossip(routed.packet) } catch (_: Exception) { }
                        return false
                    }
                    is AnnounceHandlingResult.Accepted -> {
                        hooks.onAnnounceProcessed?.invoke(routed, result.isFirst)
                        try { recordPublicPacketForGossip(routed.packet) } catch (_: Exception) { }
                        return true
                    }
                }
            }

            override suspend fun handleMessage(routed: RoutedPacket) {
                val accepted = messageHandler.handleMessage(routed)
                if (!accepted) return
                try {
                    val pkt = routed.packet
                    val isBroadcast = BroadcastPacketPolicy.isBroadcast(pkt)
                    if (isBroadcast && (pkt.type == MessageType.MESSAGE.value || pkt.type == MessageType.FILE_TRANSFER.value)) {
                        recordPublicPacketForGossip(pkt)
                    }
                } catch (_: Exception) { }
            }

            override suspend fun handleGroupMessage(routed: RoutedPacket): Boolean {
                if (!messageHandler.handleGroupMessage(routed)) return false
                try { recordPublicPacketForGossip(routed.packet) } catch (_: Exception) { }
                return true
            }

            override suspend fun handleNostrCarrier(
                routed: RoutedPacket,
                directedToUs: Boolean
            ): Boolean = messageHandler.handleNostrCarrier(routed, directedToUs)

            override suspend fun handleNostrCarrierForRelay(
                routed: RoutedPacket
            ): Boolean = messageHandler.handleNostrCarrierForRelay(routed)

            override fun handleVoiceFrame(routed: RoutedPacket): Boolean =
                messageHandler.handlePublicVoiceFrame(routed)

            override fun handleVideoFrame(routed: RoutedPacket): Boolean =
                messageHandler.handlePublicVideoFrame(routed)

            override fun handleGameBroadcast(routed: RoutedPacket): Boolean =
                messageHandler.handleGameBroadcast(routed)

            override suspend fun handleLeave(routed: RoutedPacket) {
                messageHandler.handleLeave(routed)
            }

            override fun handleFragment(packet: BitchatPacket): BitchatPacket? {
                try {
                    if (BroadcastPacketPolicy.isBroadcast(packet) &&
                        packet.type == MessageType.FRAGMENT.value &&
                        BroadcastPacketPolicy.isFreshBroadcast(packet)
                    ) {
                        recordPublicPacketForGossip(packet)
                    }
                } catch (_: Exception) { }
                return fragmentManager.handleFragment(packet)
            }

            override fun sendAnnouncementToPeer(peerID: String) {
                this@MeshCore.sendAnnouncementToPeer(peerID)
            }

            override fun relayPacket(routed: RoutedPacket) {
                dispatchGlobal(routed)
            }

            override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean {
                val sent = transport.sendPacketToPeer(peerID, routed.packet)
                TransportBridgeService.sendToPeer(transport.id, peerID, routed.packet)
                return sent
            }

            override fun handleRequestSync(routed: RoutedPacket) {
                val fromPeer = routed.peerID ?: return
                val req = RequestSyncPacket.decode(routed.packet.payload) ?: return
                gossipSyncManager.handleRequestSync(fromPeer, req)
            }
        }
    }

    fun sendMessage(
        content: String,
        mentions: List<String> = emptyList(),
        channel: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (content.isEmpty()) return
        val policyAtSend = if (channel == null) {
            MeshBridgeTraffic.handler?.captureOutboundPolicy() ?: BridgeOutboundPolicy.DENIED
        } else {
            BridgeOutboundPolicy.DENIED
        }
        scope.launch {
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = timestampMs.toULong(),
                payload = content.toByteArray(Charsets.UTF_8),
                signature = null,
                ttl = maxTtl
            )
            val signedPacket = signPacketBeforeBroadcast(packet)
            dispatchGlobal(RoutedPacket(signedPacket))
            try { recordPublicPacketForGossip(signedPacket) } catch (_: Exception) { }
            if (channel == null && policyAtSend == BridgeOutboundPolicy.ALLOWED) {
                val nickname = hooks.announcementNicknameProvider?.invoke()
                    ?: delegate?.getNickname()
                MeshBridgeTraffic.handler?.onOutgoingPublicMeshMessage(
                    content = content,
                    senderPeerID = myPeerID,
                    timestampMs = timestampMs,
                    nickname = nickname,
                    policyAtSend = policyAtSend
                )
            }
        }
    }

    private fun sendAuthenticatedPeerState(
        peerID: String,
        state: AuthenticatedPeerState,
        authenticatedSession: com.bitchat.android.noise.AuthenticatedNoiseSession
    ): Boolean {
        val plaintext = NoisePayload(NoisePayloadType.PEER_STATE, state.encode()).encode()
        val ciphertext = securityManager.encryptForPeer(
            plaintext,
            peerID,
            authenticatedSession
        ) ?: return false
        val packet = BitchatPacket(
            version = if (ciphertext.size > 0xFFFF) 2u else 1u,
            type = MessageType.NOISE_ENCRYPTED.value,
            senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            recipientID = MeshPacketUtils.hexStringToByteArray(peerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = ciphertext,
            ttl = maxTtl
        )
        val signed = signPacketBeforeBroadcast(packet)
        if (signed.signature?.size != 64) return false
        dispatchGlobal(RoutedPacket(signed))
        return true
    }

    fun sendFileBroadcast(file: BitchatFilePacket) {
        try {
            val payload = file.encode() ?: return
            scope.launch {
                val packet = BitchatPacket(
                    version = 2u,
                    type = MessageType.FILE_TRANSFER.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = SpecialRecipients.BROADCAST,
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = payload,
                    signature = null,
                    ttl = maxTtl
                )
                val signed = signPacketBeforeBroadcast(packet)
                val transferId = MeshPacketUtils.sha256Hex(payload)
                dispatchGlobal(RoutedPacket(signed, transferId = transferId))
                try { recordPublicPacketForGossip(signed) } catch (_: Exception) { }
            }
        } catch (e: Exception) {
            Log.e("MeshCore", "sendFileBroadcast failed: ${e.message}", e)
        }
    }

    fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket) {
        val payload = file.encode() ?: return
        when (val prepared = prepareFilePrivate(
            recipientPeerID,
            file,
            MeshPacketUtils.sha256Hex(payload),
            allowLegacyFallback = false
        )) {
            is PrivateMediaPreparation.Ready -> prepared.transfer.commit()
            is PrivateMediaPreparation.RequiresLegacyConsent ->
                Log.w("MeshCore", "Private media requires explicit one-shot legacy consent")
            PrivateMediaPreparation.NeedsHandshake -> {
                Log.i("MeshCore", "Private media needs a Noise handshake; initiating without sending")
                initiateNoiseHandshake(recipientPeerID)
            }
            PrivateMediaPreparation.AwaitingPeerState -> Unit
            is PrivateMediaPreparation.Rejected ->
                Log.w("MeshCore", "Private media blocked: ${prepared.reason}")
        }
    }

    fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) {
        if (payload.isEmpty()) return
        if (liveFrameQueue.trySend(LiveFrameRequest(recipientPeerID, payload.copyOf(), isVideo = false)).isSuccess) {
            liveFrameQueueDepth.incrementAndGet()
        }
    }

    fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) {
        if (payload.isEmpty()) return
        if (liveFrameQueue.trySend(LiveFrameRequest(recipientPeerID, payload.copyOf(), isVideo = true)).isSuccess) {
            liveFrameQueueDepth.incrementAndGet()
        }
    }

    fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) {
        if (payload.isEmpty()) return
        val request = if (isPrivate) {
            LiveFrameRequest(streamerPeerID, payload.copyOf(), isVideo = true)
        } else {
            LiveFrameRequest(null, payload.copyOf(), isVideo = true, publicRecipient = streamerPeerID)
        }
        if (liveFrameQueue.trySend(request).isSuccess) liveFrameQueueDepth.incrementAndGet()
    }

    fun liveSendBacklog(): Int = liveFrameQueueDepth.get().coerceAtLeast(0)

    private fun dispatchLiveFrame(request: LiveFrameRequest) {
        try {
            val recipientPeerID = request.recipientPeerID
            // The transport cannot read an encrypted packet, so say here what a full queue may drop.
            val livePriority = if (request.isVideo) {
                com.bitchat.android.features.video.VideoBurstPacket.priorityOf(request.payload)
            } else {
                -1
            }
            if (recipientPeerID == null) {
                val packet = BitchatPacket(
                    version = 1u,
                    type = if (request.isVideo) MessageType.VIDEO_FRAME.value else MessageType.VOICE_FRAME.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = request.publicRecipient?.let { MeshPacketUtils.hexStringToByteArray(it) } ?: SpecialRecipients.BROADCAST,
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = request.payload,
                    ttl = if (request.isVideo) com.bitchat.android.util.AppConstants.LIVE_VIDEO_TTL_HOPS else maxTtl
                )
                dispatchGlobal(RoutedPacket(signPacketBeforeBroadcast(packet), liveMedia = true, livePriority = livePriority))
            } else {
                if (!encryptionService.hasEstablishedSession(recipientPeerID)) return
                val innerType = if (request.isVideo) NoisePayloadType.VIDEO_FRAME else NoisePayloadType.VOICE_FRAME
                val plaintext = NoisePayload(innerType, request.payload).encode()
                val ciphertext = encryptionService.encrypt(plaintext, recipientPeerID)
                // Noise AEAD already authenticates DM live media; skip redundant outer Ed25519 signature.
                val packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOISE_ENCRYPTED.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = ciphertext,
                    ttl = if (request.isVideo) com.bitchat.android.util.AppConstants.LIVE_VIDEO_TTL_HOPS else maxTtl
                )
                val routed = RoutedPacket(packet, liveMedia = true, livePriority = livePriority)
                // Never bridge locally-originated direct DM Noise ciphertexts to other transports:
                // each transport holds its own NoiseSessionManager, so bridging floods BLE and fails decrypt.
                if (directPeers.contains(recipientPeerID)) {
                    transport.broadcastPacket(routed)
                } else {
                    dispatchGlobal(routed)
                }
            }
        } catch (e: Exception) {
            Log.w("MeshCore", "Live frame send failed: ${e.message}")
        }
    }

    fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation {
        return when (val outcome = privateMediaPreparer.prepare(
            recipientPeerID = recipientPeerID,
            recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
            file = file,
            allowLegacyFallback = allowLegacyFallback
        )) {
            is PrivateMediaBuildOutcome.RequiresLegacyConsent ->
                PrivateMediaPreparation.RequiresLegacyConsent(outcome.warning)
            PrivateMediaBuildOutcome.NeedsHandshake ->
                PrivateMediaPreparation.NeedsHandshake
            PrivateMediaBuildOutcome.AwaitingPeerState ->
                PrivateMediaPreparation.AwaitingPeerState
            is PrivateMediaBuildOutcome.Rejected ->
                PrivateMediaPreparation.Rejected(outcome.reason, outcome.cause)
            is PrivateMediaBuildOutcome.Ready -> {
                val built = outcome.built
                val routed = RoutedPacket(
                    packet = built.packet,
                    transferId = transferId,
                    preparedPackets = built.fragments
                )
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(transferId, built.wireMode, built.messageID) {
                        if (!isActive) {
                            false
                        } else {
                            dispatchGlobal(routed)
                            true
                        }
                    }
                )
            }
        }
    }

    fun cancelFileTransfer(transferId: String): Boolean {
        return transport.cancelTransfer(transferId)
    }

    fun sendPrivateMessage(content: String, recipientPeerID: String, recipientNickname: String, messageID: String? = null) {
        if (content.isEmpty() || recipientPeerID.isEmpty()) return
        scope.launch {
            val finalMessageID = messageID ?: java.util.UUID.randomUUID().toString()

            if (encryptionService.hasEstablishedSession(recipientPeerID)) {
                try {
                    val privateMessage = PrivateMessagePacket(messageID = finalMessageID, content = content)
                    val tlvData = privateMessage.encode() ?: return@launch
                    val messagePayload = NoisePayload(
                        type = NoisePayloadType.PRIVATE_MESSAGE,
                        data = tlvData
                    )
                    val encrypted = encryptionService.encrypt(messagePayload.encode(), recipientPeerID)
                    val packet = BitchatPacket(
                        version = 1u,
                        type = MessageType.NOISE_ENCRYPTED.value,
                        senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                        recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
                        timestamp = System.currentTimeMillis().toULong(),
                        payload = encrypted,
                        signature = null,
                        ttl = maxTtl
                    )
                    val signedPacket = signPacketBeforeBroadcast(packet)
                    dispatchGlobal(RoutedPacket(signedPacket))
                } catch (e: Exception) {
                    Log.e("MeshCore", "Failed to encrypt private message: ${e.message}")
                }
            } else {
                initiateNoiseHandshake(recipientPeerID)
            }
        }
    }

    fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String) {
        scope.launch {
            if (hooks.readReceiptInterceptor?.invoke(messageID, recipientPeerID) == true) return@launch
            try {
                val payload = NoisePayload(
                    type = NoisePayloadType.READ_RECEIPT,
                    data = messageID.toByteArray(Charsets.UTF_8)
                ).encode()
                val enc = encryptionService.encrypt(payload, recipientPeerID)
                val packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOISE_ENCRYPTED.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = enc,
                    signature = null,
                    ttl = maxTtl
                )
                val signedPacket = signPacketBeforeBroadcast(packet)
                val retryKey = "$recipientPeerID:$messageID"
                readReceiptRetrySender.enqueue(
                    key = retryKey,
                    sendAttempt = {
                        dispatchGlobalAndReport(RoutedPacket(signedPacket))
                    },
                    onComplete = { accepted ->
                        if (accepted) {
                            try {
                                com.bitchat.android.services.SeenMessageStore
                                    .getInstance(context.applicationContext)
                                    .markReadReceiptSent(messageID)
                            } catch (_: Exception) { }
                            hooks.onReadReceiptSent?.invoke(messageID)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e("MeshCore", "Failed to send read receipt: ${e.message}")
            }
        }
    }

    fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        val payload = NoisePayload(
            type = NoisePayloadType.VERIFY_CHALLENGE,
            data = com.bitchat.android.services.VerificationService.buildVerifyChallenge(noiseKeyHex, nonceA)
        )
        sendNoisePayloadToPeer(payload, peerID)
    }

    fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        val tlv = com.bitchat.android.services.VerificationService.buildVerifyResponse(noiseKeyHex, nonceA) ?: return
        val payload = NoisePayload(
            type = NoisePayloadType.VERIFY_RESPONSE,
            data = tlv
        )
        sendNoisePayloadToPeer(payload, peerID)
    }

    fun sendGroupInvite(payload: ByteArray, recipientPeerID: String) {
        sendNoisePayloadToPeer(
            NoisePayload(NoisePayloadType.GROUP_INVITE, payload),
            recipientPeerID
        )
    }

    fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String) {
        sendNoisePayloadToPeer(
            NoisePayload(NoisePayloadType.GROUP_KEY_UPDATE, payload),
            recipientPeerID
        )
    }

    fun sendBoardPayload(payload: ByteArray): Boolean {
        val packet = signPacketBeforeBroadcast(
            MeshBoardTraffic.createPacket(payload, MeshPacketUtils.hexStringToByteArray(myPeerID), maxTtl)
        )
        if (!MeshBoardTraffic.receive(packet, System.currentTimeMillis())) return false
        scope.launch { dispatchGlobal(RoutedPacket(packet)) }
        return true
    }

    fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean = true) {
        if (payload.isEmpty()) return
        scope.launch {
            val packet = BitchatPacket(
                version = if (payload.size > 0xffff) 2u else 1u,
                type = MessageType.GROUP_MESSAGE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = maxTtl
            )
            dispatchGlobal(RoutedPacket(packet))
            if (recordForGossip) {
                try { recordPublicPacketForGossip(packet) } catch (_: Exception) { }
            }
        }
    }

    fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String? = null): Boolean {
        if (payload.isEmpty()) return false
        val recipientBytes = if (recipientPeerID != null) {
            runCatching { MeshPacketUtils.hexStringToByteArray(recipientPeerID) }.getOrNull()
                ?: return false
        } else {
            SpecialRecipients.BROADCAST
        }
        scope.launch {
            val packet = BitchatPacket(
                version = if (payload.size > 0xffff) 2u else 1u,
                type = MessageType.NOSTR_CARRIER.value,
                senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                recipientID = recipientBytes,
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = maxTtl
            )
            dispatchGlobal(RoutedPacket(packet))
        }
        return true
    }

    fun sendGameSignal(recipientPeerID: String, payload: ByteArray): Boolean {
        if (payload.isEmpty()) return false
        if (!encryptionService.hasEstablishedSession(recipientPeerID)) {
            initiateNoiseHandshake(recipientPeerID)
            return false
        }
        sendNoisePayloadToPeer(NoisePayload(NoisePayloadType.GAME_SIGNAL, payload), recipientPeerID)
        return true
    }

    fun sendGameBroadcast(payload: ByteArray): Boolean {
        if (payload.isEmpty() || payload.size > 4_096) return false
        scope.launch {
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.GAME_BROADCAST.value,
                senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = maxTtl
            )
            dispatchGlobal(RoutedPacket(signPacketBeforeBroadcast(packet)))
        }
        return true
    }

    private fun sendNoisePayloadToPeer(payload: NoisePayload, recipientPeerID: String) {
        scope.launch {
            try {
                val encrypted = encryptionService.encrypt(payload.encode(), recipientPeerID)
                val packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOISE_ENCRYPTED.value,
                    senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
                    recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = encrypted,
                    signature = null,
                    ttl = maxTtl
                )
                dispatchGlobal(RoutedPacket(signPacketBeforeBroadcast(packet)))
            } catch (e: Exception) {
                Log.e("MeshCore", "Failed to send Noise payload to $recipientPeerID: ${e.message}")
            }
        }
    }

    fun sendBroadcastAnnounce() {
        scope.launch {
            val nickname = hooks.announcementNicknameProvider?.invoke()
                ?: delegate?.getNickname()
                ?: myPeerID
            val staticKey = encryptionService.getStaticPublicKey() ?: run {
                Log.e("MeshCore", "No static public key available for announcement")
                return@launch
            }
            val signingKey = encryptionService.getSigningPublicKey() ?: run {
                Log.e("MeshCore", "No signing public key available for announcement")
                return@launch
            }
            val announcement = IdentityAnnouncement.forLocalPeer(
                nickname = nickname,
                noisePublicKey = staticKey,
                signingPublicKey = signingKey,
                capabilities = MeshGamesTraffic.effectiveCapabilities(
                    MeshBridgeTraffic.effectiveCapabilities(localCapabilities)
                ),
                bridgeGeohash = MeshBridgeTraffic.handler?.advertisedBridgeCell()
            )
            val tlvPayload = buildAnnouncementPayload(announcement, nickname) ?: return@launch
            val announcePacket = BitchatPacket(
                type = MessageType.ANNOUNCE.value,
                ttl = maxTtl,
                senderID = myPeerID,
                payload = tlvPayload
            )
            val signedPacket = signPacketBeforeBroadcast(announcePacket)
            dispatchGlobal(RoutedPacket(signedPacket))
            try { recordPublicPacketForGossip(signedPacket) } catch (_: Exception) { }
        }
    }

    fun sendAnnouncementToPeer(peerID: String) {
        if (peerManager.hasAnnouncedToPeer(peerID)) return
        val nickname = hooks.announcementNicknameProvider?.invoke()
            ?: delegate?.getNickname()
            ?: myPeerID
        val staticKey = encryptionService.getStaticPublicKey() ?: return
        val signingKey = encryptionService.getSigningPublicKey() ?: return
        val announcement = IdentityAnnouncement.forLocalPeer(
            nickname = nickname,
            noisePublicKey = staticKey,
            signingPublicKey = signingKey,
            capabilities = MeshGamesTraffic.effectiveCapabilities(
                MeshBridgeTraffic.effectiveCapabilities(localCapabilities)
            ),
            bridgeGeohash = MeshBridgeTraffic.handler?.advertisedBridgeCell()
        )
        val tlvPayload = buildAnnouncementPayload(announcement, nickname) ?: return
        val packet = BitchatPacket(
            type = MessageType.ANNOUNCE.value,
            ttl = maxTtl,
            senderID = myPeerID,
            payload = tlvPayload
        )
        val signedPacket = signPacketBeforeBroadcast(packet)
        dispatchGlobal(RoutedPacket(signedPacket))
        peerManager.markPeerAsAnnouncedTo(peerID)
        try { recordPublicPacketForGossip(signedPacket) } catch (_: Exception) { }
    }

    private fun buildAnnouncementPayload(announcement: IdentityAnnouncement, nickname: String): ByteArray? {
        var tlvPayload = announcement.encode() ?: return null
        val directPeersForGossip = getDirectPeerIDsForGossip()
        try {
            if (directPeersForGossip.isNotEmpty()) {
                tlvPayload += com.bitchat.android.services.meshgraph.GossipTLV.encodeNeighbors(directPeersForGossip)
            }
            com.bitchat.android.services.meshgraph.MeshGraphService.getInstance()
                .updateFromAnnouncement(myPeerID, nickname, directPeersForGossip, System.currentTimeMillis().toULong())
        } catch (_: Exception) { }
        return tlvPayload
    }

    /** Tell the app which peers have a link on this transport right now. */
    private fun publishDirectPeers(): Set<String> {
        val localDirect = directPeers.toSet()
        try { com.bitchat.android.services.AppStateStore.setTransportDirectPeers(transport.id, localDirect) } catch (_: Exception) { }
        return localDirect
    }

    private fun getDirectPeerIDsForGossip(): List<String> {
        return try {
            // Gossip the cross-transport union so a node connected via multiple transports
            // advertises a complete neighbor list.
            val localDirect = publishDirectPeers()
            val union = try {
                com.bitchat.android.services.AppStateStore.getDirectPeers().ifEmpty { localDirect }
            } catch (_: Exception) { localDirect }
            union.distinct().take(10)
        } catch (_: Exception) {
            directPeers.toList().take(10)
        }
    }

    fun sendLeaveAnnouncement() {
        val payload = hooks.leavePayloadProvider?.invoke() ?: byteArrayOf()
        val packet = BitchatPacket(
            type = MessageType.LEAVE.value,
            ttl = maxTtl,
            senderID = myPeerID,
            payload = payload
        )
        val signedPacket = signPacketBeforeBroadcast(packet)
        dispatchGlobal(RoutedPacket(signedPacket))
    }

    fun getPeerNicknames(): Map<String, String> = peerManager.getAllPeerNicknames()

    fun getPeerRSSI(): Map<String, Int> = peerManager.getAllPeerRSSI()

    fun getPeerNickname(peerID: String): String? = peerManager.getPeerNickname(peerID)

    fun addOrUpdatePeer(peerID: String, nickname: String): Boolean {
        return peerManager.addOrUpdatePeer(peerID, nickname)
    }

    fun removePeer(peerID: String) {
        directPeers.remove(peerID)
        peerManager.removePeer(peerID)
    }

    fun setDirectConnection(peerID: String, isDirect: Boolean) {
        if (isDirect) {
            directPeers.add(peerID)
        } else {
            directPeers.remove(peerID)
        }
        peerManager.refreshPeerList()
    }

    fun updatePeerRSSI(peerID: String, rssi: Int) {
        peerManager.updatePeerRSSI(peerID, rssi)
    }

    fun getDebugInfoWithDeviceAddresses(deviceMap: Map<String, String>): String {
        return peerManager.getDebugInfoWithDeviceAddresses(deviceMap)
    }

    fun getFingerprintDebugInfo(): String {
        return peerManager.getFingerprintDebugInfo()
    }

    fun hasEstablishedSession(peerID: String): Boolean {
        return encryptionService.hasEstablishedSession(peerID)
    }

    fun getSessionState(peerID: String): com.bitchat.android.noise.NoiseSession.NoiseSessionState {
        return encryptionService.getSessionState(peerID)
    }

    fun initiateNoiseHandshake(peerID: String) {
        scope.launch {
            try {
                // A timeout owns one automatic retry, as on iOS.
                val handshakeData = encryptionService.initiateHandshake(
                    peerID,
                    retryOnTimeout = true
                ) ?: return@launch
                broadcastNoiseHandshake(peerID, handshakeData)
            } catch (e: Exception) {
                Log.e("MeshCore", "Failed to initiate Noise handshake with $peerID: ${e.message}")
            }
        }
    }

    private fun broadcastNoiseHandshake(peerID: String, handshakeData: ByteArray) {
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.NOISE_HANDSHAKE.value,
            senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            recipientID = MeshPacketUtils.hexStringToByteArray(peerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = handshakeData,
            ttl = maxTtl
        )
        dispatchGlobal(RoutedPacket(signPacketBeforeBroadcast(packet)))
    }

    fun getPeerFingerprint(peerID: String): String? = peerManager.getFingerprintForPeer(peerID)

    fun getPeerInfo(peerID: String): PeerInfo? = peerManager.getPeerInfo(peerID)

    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = peerManager.getHistoricalPeerInfo(peerID)

    fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean = peerManager.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified)

    fun getIdentityFingerprint(): String = encryptionService.getIdentityFingerprint()

    fun getStaticNoisePublicKey(): ByteArray? = encryptionService.getStaticPublicKey()

    fun getSigningPublicKey(): ByteArray? =
        encryptionService.getSigningPublicKey()?.copyOf()

    fun signData(data: ByteArray): ByteArray? =
        encryptionService.signData(data)

    fun shouldShowEncryptionIcon(peerID: String): Boolean = encryptionService.hasEstablishedSession(peerID)

    fun getEncryptedPeers(): List<String> = emptyList()

    fun getActivePeerCount(): Int = try { peerManager.getActivePeerCount() } catch (_: Exception) { 0 }

    fun refreshPeerList() {
        try { peerManager.refreshPeerList() } catch (_: Exception) { }
    }

    fun getDeviceAddressForPeer(peerID: String): String? = transport.getDeviceAddressForPeer(peerID)

    fun getDeviceAddressToPeerMapping(): Map<String, String> = transport.getDeviceAddressToPeerMapping()

    fun getDebugStatus(
        transportInfo: String,
        deviceMap: Map<String, String>,
        extraLines: List<String> = emptyList(),
        title: String? = null
    ): String {
        return buildString {
            appendLine("=== ${title ?: "${transport.id} Mesh Debug Status"} ===")
            appendLine("My Peer ID: $myPeerID")
            if (extraLines.isNotEmpty()) {
                extraLines.forEach { appendLine(it) }
            }
            appendLine(transportInfo)
            appendLine(peerManager.getDebugInfo(deviceMap))
            appendLine(fragmentManager.getDebugInfo())
            appendLine(securityManager.getDebugInfo())
            appendLine(messageHandler.getDebugInfo())
            appendLine(packetProcessor.getDebugInfo())
        }
    }

    fun clearAllInternalData() {
        stopForPanic()
    }

    fun clearAllEncryptionData(): Boolean =
        encryptionService.clearPersistentIdentity()

    private fun applyRouteIfAvailable(packet: BitchatPacket): BitchatPacket {
        return try {
            val recipient = packet.recipientID
            if (recipient != null && !recipient.contentEquals(SpecialRecipients.BROADCAST)) {
                val destination = recipient.toHexString()
                val path = com.bitchat.android.services.meshgraph.RoutePlanner.shortestPath(
                    myPeerID,
                    destination
                )
                if (path != null && path.size >= 3) {
                    val intermediates = path.subList(1, path.size - 1)
                    packet.copy(
                        route = intermediates.map { MeshPacketUtils.hexStringToByteArray(it) },
                        version = 2u
                    )
                } else {
                    packet.copy(route = null)
                }
            } else {
                packet
            }
        } catch (_: Exception) {
            packet
        }
    }

    private fun routeAndSignPrivateMediaStrict(packet: BitchatPacket): BitchatPacket? {
        val routed = applyRouteIfAvailable(packet)
        val signingBytes = routed.toBinaryDataForSigning() ?: return null
        val signature = encryptionService.signData(signingBytes) ?: return null
        return routed.copy(signature = signature)
    }

    private fun signPacketBeforeBroadcast(packet: BitchatPacket): BitchatPacket {
        return try {
            val withRoute = applyRouteIfAvailable(packet)

            val packetDataForSigning = withRoute.toBinaryDataForSigning() ?: return withRoute
            val signature = encryptionService.signData(packetDataForSigning)
            if (signature != null) {
                withRoute.copy(signature = signature)
            } else {
                withRoute
            }
        } catch (_: Exception) {
            packet
        }
    }
}
