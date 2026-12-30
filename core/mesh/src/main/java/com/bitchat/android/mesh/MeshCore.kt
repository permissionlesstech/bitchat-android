package com.bitchat.android.mesh

import android.content.Context
import android.util.Log
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.VerificationService
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.mesh.engine.DirectPeers
import com.bitchat.android.mesh.engine.LiveFrameSender
import com.bitchat.android.mesh.engine.MeshAnnouncer
import com.bitchat.android.mesh.engine.MeshDispatcher
import com.bitchat.android.mesh.engine.MeshHandshakes
import com.bitchat.android.mesh.engine.MeshLifecycle
import com.bitchat.android.mesh.engine.MeshMessageEvents
import com.bitchat.android.mesh.engine.MeshOutbound
import com.bitchat.android.mesh.engine.MeshPacketFactory
import com.bitchat.android.mesh.engine.MeshPacketRouter
import com.bitchat.android.mesh.engine.MeshPacketSigner
import com.bitchat.android.mesh.engine.MeshPeerEvents
import com.bitchat.android.mesh.engine.ObservedDirectPeers
import com.bitchat.android.mesh.engine.PrivateMediaSender
import com.bitchat.android.mesh.engine.ReportedDirectPeers
import com.bitchat.android.mesh.incoming.MessageHandler
import com.bitchat.android.mesh.peer.AuthenticatedPeerStateCoordinator
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.mesh.peer.SecureAuthenticatedPeerStateStore
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The mesh engine every transport runs on: it wires peers, security, message handling, gossip and
 * sending together, and leaves only the radio to the [transport]. What a transport does
 * differently is stated in its [hooks] and [policy].
 */
class MeshCore(
    context: Context,
    private val scope: CoroutineScope,
    private val transport: MeshTransport,
    private val encryptionService: EncryptionService,
    val myPeerID: String,
    maxTtl: UByte,
    gossip: MeshGossipSource,
    hooks: MeshHooks = MeshHooks(),
    policy: MeshPolicy = MeshPolicy(),
    /** Features this device can actually serve; the watch supports fewer than the phone. */
    localCapabilities: PeerCapabilities = PeerCapabilities.LOCAL_SUPPORTED
) {
    /** The screen, while there is one. Set on the main thread and read on every other. */
    @Volatile
    var delegate: MeshDelegate? = null

    private val lifecycle = MeshLifecycle()

    /** True between [startCore] and [stopCore]. */
    val isActive: Boolean get() = lifecycle.isActive

    /** True once the mesh was ended for good; it cannot be started again. */
    val isTerminated: Boolean get() = lifecycle.isTerminated

    private val peerManager = PeerManager()
    val fragmentManager = FragmentManager()
    private val securityManager = SecurityManager(encryptionService, myPeerID)
    private val messageHandler = MessageHandler(myPeerID, context.applicationContext)
    private val packetProcessor = PacketProcessor(myPeerID)

    private val reportedPeers = ReportedDirectPeers()
    private val directPeers: DirectPeers = policy.hasDirectLink
        ?.let { ObservedDirectPeers(it, peerManager) { isActive } }
        ?: reportedPeers

    private val packets = MeshPacketFactory(myPeerID, maxTtl)
    private val signer = MeshPacketSigner(myPeerID, encryptionService)
    private val dispatcher = MeshDispatcher(transport, isTerminated = { isTerminated })
    private val announcedNickname = {
        hooks.announcementNicknameProvider?.invoke() ?: delegate?.getNickname()
    }

    private val peerState: AuthenticatedPeerStateCoordinator by lazy {
        AuthenticatedPeerStateCoordinator(
            scope = scope,
            authenticatedSessionProvider = encryptionService::getAuthenticatedSession,
            withAuthenticatedSession = encryptionService::withAuthenticatedSession,
            store = peerStateStore,
            localStateProvider = {
                AuthenticatedPeerState(
                    MeshBridgeTraffic.effectiveCapabilities(localCapabilities),
                    requireNotNull(encryptionService.getSigningPublicKey())
                )
            },
            applyAuthenticatedState = peerManager::applyAuthenticatedPeerState,
            sendState = outbound::authenticatedPeerState,
            onResolution = { peerID ->
                delegate?.didResolvePrivateMediaPolicy(peerID)
                MeshGroupTraffic.handler?.onPeerReady(peerID)
            }
        )
    }
    private val peerStateStore = SecureAuthenticatedPeerStateStore(context)

    private val handshakes = MeshHandshakes(
        scope = scope,
        encryptionService = encryptionService,
        packets = packets,
        signer = signer,
        dispatcher = dispatcher,
        directPeers = directPeers,
        isPeerReachable = ::isPeerReachable,
        startInline = policy.startHandshakesInline
    )
    private val announcer = MeshAnnouncer(
        myPeerID = myPeerID,
        transportID = transport.id,
        localCapabilities = localCapabilities,
        encryptionService = encryptionService,
        peerManager = peerManager,
        directPeers = directPeers,
        packets = packets,
        signer = signer,
        dispatcher = dispatcher,
        nickname = announcedNickname,
        recordForGossip = ::recordForGossip
    )
    private val outbound = MeshOutbound(
        context = context,
        scope = scope,
        myPeerID = myPeerID,
        maxTtl = maxTtl,
        encryptionService = encryptionService,
        securityManager = securityManager,
        packets = packets,
        signer = signer,
        dispatcher = dispatcher,
        handshakes = handshakes,
        nickname = announcedNickname,
        recordForGossip = ::recordForGossip,
        isTerminated = { isTerminated },
        interceptReadReceipt = { messageID, peerID ->
            hooks.readReceiptInterceptor?.invoke(messageID, peerID) == true
        },
        onReadReceiptSent = { messageID -> hooks.onReadReceiptSent?.invoke(messageID) }
    )
    private val privateMedia = PrivateMediaSender(
        myPeerID = myPeerID,
        maxTtl = maxTtl,
        encryptionService = encryptionService,
        peerState = { peerState },
        signer = signer,
        dispatcher = dispatcher,
        fragmentManager = fragmentManager,
        canSend = ::canSend
    )
    private val leavePayload = { hooks.leavePayloadProvider?.invoke() ?: byteArrayOf() }

    private val ownsGossip = gossip is MeshGossipSource.Owned
    val gossipSyncManager: GossipSyncManager = when (gossip) {
        is MeshGossipSource.Shared -> gossip.manager
        is MeshGossipSource.Built -> gossip.create(
            MeshGossipSource.Peers(peerManager) { key -> peerState.persistedSigningKeyFor(key) }
        )
        is MeshGossipSource.Owned -> createGossipManager(context, gossip.config)
    }

    private val liveFrames = LiveFrameSender(
        scope, encryptionService, packets, signer, dispatcher, directPeers, maxTtl
    )

    init {
        messageHandler.packetProcessor = packetProcessor
        peerManager.isPeerDirectlyConnected = directPeers::isLinked
        val peerEvents = MeshPeerEvents(
            transportID = transport.id,
            scope = scope,
            peerManager = peerManager,
            encryptionService = encryptionService,
            peerState = { peerState },
            gossip = { gossipSyncManager },
            directPeers = directPeers,
            announcer = announcer,
            handshakes = handshakes,
            hooks = hooks,
            delegate = { delegate },
            showsPeers = { isActive || !policy.hidePeersWhileInactive }
        )
        peerManager.delegate = peerEvents
        securityManager.delegate = peerEvents
        messageHandler.delegate = MeshMessageEvents(
            transportID = transport.id,
            peerManager = peerManager,
            securityManager = securityManager,
            encryptionService = encryptionService,
            peerState = { peerState },
            gossip = { gossipSyncManager },
            signer = signer,
            dispatcher = dispatcher,
            handshakes = handshakes,
            hooks = hooks,
            delegate = { delegate }
        )
        packetProcessor.delegate = MeshPacketRouter(
            peerManager = peerManager,
            securityManager = securityManager,
            messageHandler = messageHandler,
            fragmentManager = fragmentManager,
            gossip = { gossipSyncManager },
            announcer = announcer,
            dispatcher = dispatcher,
            hooks = hooks,
            recordForGossip = ::recordForGossip
        )
        encryptionService.onHandshakeRecoveryRequired = handshakes::recover
        if (ownsGossip) gossipSyncManager.delegate = OwnGossipTraffic()
    }

    // Lifecycle

    fun startCore() {
        if (lifecycle.start() && ownsGossip) gossipSyncManager.start()
    }

    fun stopCore() {
        if (!lifecycle.stop()) return
        directPeers.clear()
        if (ownsGossip) gossipSyncManager.stop()
    }

    /**
     * Ends this mesh for good: nothing is received, sent or recorded for gossip afterwards.
     * [atomically] runs before anything can be recorded.
     */
    fun terminate(atomically: () -> Unit = {}) = lifecycle.terminate(atomically)

    /** Releases every part, even when one of them fails. */
    fun shutdown() {
        directPeers.clear()
        release("peers") { peerManager.shutdown() }
        release("fragments") { fragmentManager.shutdown() }
        release("security") { securityManager.shutdown() }
        release("message handler") { messageHandler.shutdown() }
        release("packet processor") { packetProcessor.shutdown() }
    }

    /**
     * Panic teardown without any goodbye: closes gossip recording, stops the workers, clears what
     * is in memory, and wipes the gossip archive before an owned manager stops, because stopping
     * writes the archive.
     */
    fun stopForPanic(
        /** Runs once packets are no longer processed, before the parts shut down. */
        stopRadio: () -> Unit = {},
        /** Runs once the parts shut down, before their data is cleared. */
        endSessions: () -> Unit = {}
    ) {
        terminate { delegate = null }
        encryptionService.onHandshakeRecoveryRequired = null
        encryptionService.onSessionEstablished = null
        directPeers.clear()
        release("packet processor") { packetProcessor.shutdown() }
        release("radio") { stopRadio() }
        release("peers") { peerManager.shutdown() }
        release("fragments") { fragmentManager.shutdown() }
        release("security") { securityManager.shutdown() }
        release("message handler") { messageHandler.shutdown() }
        release("sessions") { endSessions() }
        release("fragment data") { fragmentManager.clearAllFragments() }
        release("security data") { securityManager.clearAllData() }
        release("peer data") { peerManager.clearAllPeers() }
        release("fingerprints") { peerManager.clearAllFingerprints() }
        release("gossip archive") { gossipSyncManager.clear(wipeArchive = true) }
        if (ownsGossip) release("gossip") { gossipSyncManager.stop() }
    }

    private inline fun release(part: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "Could not release $part: ${e.javaClass.simpleName}")
        }
    }

    // Packets from the radio and from the other transports

    fun processIncoming(
        packet: BitchatPacket,
        peerID: String?,
        relayAddress: String?,
        ingressLinkID: String? = null
    ) {
        if (isTerminated) return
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
        dispatcher.broadcastOnThisTransport(packet)
    }

    fun sendFromBridgeAndReport(packet: RoutedPacket): Boolean =
        dispatcher.broadcastOnThisTransport(packet)

    /** Routes and signs a packet that somebody else sends, such as the shared gossip manager. */
    fun signForBroadcast(packet: BitchatPacket): BitchatPacket = signer.sign(packet)

    private fun recordForGossip(packet: BitchatPacket) {
        try {
            lifecycle.whileAlive { gossipSyncManager.onPublicPacketSeen(packet) }
        } catch (_: Exception) { }
    }

    // Messages

    fun sendMessage(
        content: String,
        mentions: List<String> = emptyList(),
        channel: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) = outbound.publicMessage(content, channel, timestampMs)

    fun sendPrivateMessage(
        content: String,
        recipientPeerID: String,
        recipientNickname: String,
        messageID: String? = null
    ) = outbound.privateMessage(content, recipientPeerID, messageID)

    fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String) =
        outbound.readReceipt(messageID, recipientPeerID)

    fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray) =
        outbound.noisePayload(
            NoisePayloadType.VERIFY_CHALLENGE,
            VerificationService.buildVerifyChallenge(noiseKeyHex, nonceA),
            peerID
        )

    fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        val response = VerificationService.buildVerifyResponse(noiseKeyHex, nonceA) ?: return
        outbound.noisePayload(NoisePayloadType.VERIFY_RESPONSE, response, peerID)
    }

    fun sendGroupInvite(payload: ByteArray, recipientPeerID: String) =
        outbound.noisePayload(NoisePayloadType.GROUP_INVITE, payload, recipientPeerID)

    fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String) =
        outbound.noisePayload(NoisePayloadType.GROUP_KEY_UPDATE, payload, recipientPeerID)

    fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean = true) =
        outbound.groupMessage(payload, recordForGossip)

    fun broadcastCrewBeacon(payload: ByteArray, senderID: ByteArray) =
        outbound.crewBeacon(payload, senderID)

    fun sendBoardPayload(payload: ByteArray): Boolean = outbound.boardPayload(payload)

    fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String? = null): Boolean =
        outbound.nostrCarrier(payload, recipientPeerID)

    // Files and live media

    fun sendFileBroadcast(file: BitchatFilePacket) = outbound.publicFile(file)

    /** Sends only what can be encrypted; a legacy peer needs the consent the caller can ask for. */
    fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket) {
        val payload = file.encode() ?: return
        val prepared = prepareFilePrivate(
            recipientPeerID,
            file,
            MeshPacketUtils.sha256Hex(payload),
            allowLegacyFallback = false
        )
        when (prepared) {
            is PrivateMediaPreparation.Ready -> prepared.transfer.commit()
            is PrivateMediaPreparation.RequiresLegacyConsent ->
                Log.w(TAG, "Private media requires explicit one-shot legacy consent")
            PrivateMediaPreparation.NeedsHandshake -> {
                Log.d(TAG, "Private media needs a Noise handshake; initiating without sending")
                initiateNoiseHandshake(recipientPeerID)
            }
            PrivateMediaPreparation.AwaitingPeerState -> Unit
            is PrivateMediaPreparation.Rejected -> Log.w(TAG, "Private media blocked: ${prepared.reason}")
        }
    }

    fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation =
        privateMedia.prepare(recipientPeerID, file, transferId, allowLegacyFallback)

    fun cancelFileTransfer(transferId: String): Boolean = transport.cancelTransfer(transferId)

    fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) =
        liveFrames.send(recipientPeerID, payload, isVideo = false)

    fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) =
        liveFrames.send(recipientPeerID, payload, isVideo = true)

    fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) =
        liveFrames.sendVideoFeedback(streamerPeerID, isPrivate, payload)

    fun liveSendBacklog(): Int = liveFrames.backlog

    // Presence

    fun sendBroadcastAnnounce() {
        scope.launch { announcer.announce() }
    }

    fun sendAnnouncementToPeer(peerID: String) = announcer.announceTo(peerID)

    fun sendLeaveAnnouncement() = announcer.leave(leavePayload())

    // Peers

    fun getPeerNicknames(): Map<String, String> = peerManager.getAllPeerNicknames()

    fun getPeerNickname(peerID: String): String? = peerManager.getPeerNickname(peerID)

    fun getPeerRSSI(): Map<String, Int> = peerManager.getAllPeerRSSI()

    fun updatePeerRSSI(peerID: String, rssi: Int) = peerManager.updatePeerRSSI(peerID, rssi)

    fun getPeerInfo(peerID: String): PeerInfo? = peerManager.getPeerInfo(peerID)

    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = peerManager.getHistoricalPeerInfo(peerID)

    fun getPeerFingerprint(peerID: String): String? = peerManager.getFingerprintForPeer(peerID)

    fun getActivePeerCount(): Int =
        try { peerManager.getActivePeerCount() } catch (_: Exception) { 0 }

    fun addOrUpdatePeer(peerID: String, nickname: String): Boolean =
        peerManager.addOrUpdatePeer(peerID, nickname)

    fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean = peerManager.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified)

    fun removePeer(peerID: String) {
        directPeers.forget(peerID)
        peerManager.removePeer(peerID)
    }

    /** Reports that a link to [peerID] came up or went away. */
    fun setDirectConnection(peerID: String, isDirect: Boolean) {
        reportedPeers.set(peerID, isDirect)
        peerManager.refreshPeerList()
    }

    fun refreshPeerList() {
        try { peerManager.refreshPeerList() } catch (_: Exception) { }
    }

    // Noise sessions and identity

    /** Whether a handshake with [peerID] could reach it now. */
    fun isPeerReachable(peerID: String): Boolean = canSend() && peerManager.isPeerActive(peerID)

    /** Asks for the termination too: a start that raced with it can leave the engine active. */
    private fun canSend(): Boolean = isActive && !isTerminated && transport.isEnabled

    fun initiateNoiseHandshake(peerID: String) = handshakes.initiate(peerID)

    /** Sends a handshake message made elsewhere. False when no transport took it. */
    fun sendNoiseHandshake(peerID: String, message: ByteArray): Boolean = handshakes.send(peerID, message)

    fun hasEstablishedSession(peerID: String): Boolean = encryptionService.hasEstablishedSession(peerID)

    fun getSessionState(peerID: String): NoiseSession.NoiseSessionState =
        encryptionService.getSessionState(peerID)

    fun shouldShowEncryptionIcon(peerID: String): Boolean = encryptionService.hasEstablishedSession(peerID)

    fun getEncryptedPeers(): List<String> = emptyList()

    fun getIdentityFingerprint(): String = encryptionService.getIdentityFingerprint()

    fun getStaticNoisePublicKey(): ByteArray? = encryptionService.getStaticPublicKey()

    fun getSigningPublicKey(): ByteArray? = encryptionService.getSigningPublicKey()?.copyOf()

    fun signData(data: ByteArray): ByteArray? = encryptionService.signData(data)

    fun clearAllEncryptionData(): Boolean = encryptionService.clearPersistentIdentity()

    // Diagnostics

    fun getDeviceAddressForPeer(peerID: String): String? = transport.getDeviceAddressForPeer(peerID)

    fun getDeviceAddressToPeerMapping(): Map<String, String> = transport.getDeviceAddressToPeerMapping()

    fun getDebugInfoWithDeviceAddresses(deviceMap: Map<String, String>): String =
        peerManager.getDebugInfoWithDeviceAddresses(deviceMap)

    fun getDebugStatus(
        transportInfo: String,
        deviceMap: Map<String, String>,
        extraLines: List<String> = emptyList(),
        title: String? = null
    ): String = buildString {
        appendLine("=== ${title ?: "${transport.id} Mesh Debug Status"} ===")
        appendLine("My Peer ID: $myPeerID")
        extraLines.forEach { appendLine(it) }
        appendLine(transportInfo)
        appendLine(peerManager.getDebugInfo(deviceMap))
        appendLine(peerManager.getFingerprintDebugInfo())
        appendLine(fragmentManager.getDebugInfo())
        appendLine(securityManager.getDebugInfo())
        appendLine(messageHandler.getDebugInfo())
        appendLine(packetProcessor.getDebugInfo())
    }

    // Gossip run by this core

    private fun createGossipManager(
        context: Context,
        config: GossipSyncManager.ConfigProvider
    ): GossipSyncManager {
        val powerProfile = PowerManager.getInstance(context).profile
        return GossipSyncManager(
            myPeerID = myPeerID,
            scope = scope,
            configProvider = config,
            hasPeersProvider = {
                peerManager.getActivePeerCount() > 0 ||
                    directPeers.hasAny() ||
                    AppStateStore.directPeers.value.isNotEmpty()
            },
            syncIntervalProvider = { GossipSyncManager.recommendedSyncIntervalMs(powerProfile.value) },
            syncIntervalFlow = powerProfile
                .map { GossipSyncManager.recommendedSyncIntervalMs(it) }
                .distinctUntilChanged()
        )
    }

    private inner class OwnGossipTraffic : GossipSyncManager.Delegate {
        override fun sendPacket(packet: BitchatPacket) {
            dispatcher.broadcast(RoutedPacket(packet))
        }

        override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) =
            dispatcher.sendToPeer(peerID, packet)

        override suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) =
            dispatcher.sendBulkToPeer(peerID, packet)

        override fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket = signer.sign(packet)
    }

    private companion object {
        const val TAG = "MeshCore"
    }
}
