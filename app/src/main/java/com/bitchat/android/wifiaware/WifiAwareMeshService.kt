package com.bitchat.android.wifiaware

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.aware.WifiAwareManager
import android.util.Log
import androidx.annotation.RequiresPermission
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.FragmentingPacketSender
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.MeshGossipSource
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.NoiseBridgePolicy
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.mesh.PhoneMeshHooks
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.mesh.PrivateMediaPreparation
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.sync.GossipSyncManager
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Wi-Fi Aware mesh: runs the shared [MeshCore] over Aware data paths, and owns their
 * lifecycle.
 *
 * A session that ends on its own, or to refresh discovery, is cleaned up so that this instance
 * can start again. [stopServices] and [stopForPanic] end the instance for good.
 */
class WifiAwareMeshService(private val context: Context) : MeshService, TransportBridgeService.TransportLayer {

    companion object {
        private const val TAG = "WifiAwareMeshService"
        private const val MAX_TTL: UByte = 7u
        internal const val RECOVERY_RESTART_DELAY_MS = 500L
        private const val ATTACH_RETRY_BASE_MS = 3_000L
        private const val ATTACH_RETRY_MAX_MS = 60_000L

        /**
         * Delay before re-attaching after [consecutiveFailures] failed attaches in a row.
         *
         * A start counts as running until its attach is answered, so the controller's attempt
         * limit never trips on repeated attach failures. This keeps them off the radio instead.
         */
        internal fun attachRetryDelayMs(consecutiveFailures: Int): Long =
            (ATTACH_RETRY_BASE_MS shl (consecutiveFailures - 1).coerceIn(0, 5))
                .coerceAtMost(ATTACH_RETRY_MAX_MS)
    }

    private val encryptionService = EncryptionService(context)

    // Peer ID must match BluetoothMeshService: first 16 hex chars of identity fingerprint (8 bytes)
    override val myPeerID: String = encryptionService.getIdentityFingerprint().take(16)
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val powerManager = PowerManager.getInstance(context.applicationContext)

    private val phoneHooks = PhoneMeshHooks(
        context = context,
        myPeerID = myPeerID,
        isScreenAttached = { delegate != null },
        peerNickname = { meshCore.getPeerNickname(it) },
        peerFingerprint = ::getPeerFingerprint
    )

    private val awareManager = context.getSystemService(WifiAwareManager::class.java)
    private val listenerExec = Executors.newCachedThreadPool()
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val state = WifiAwareServiceState()
    private val sessions = WifiAwareSessions()
    private val directory = WifiAwarePeerDirectory(myPeerID, onChanged = ::publishControllerDebugSnapshot)
    private val roles = WifiAwarePeerRoles(myPeerID, sessions, directory)
    private val connectionTracker = WifiAwareConnectionTracker(serviceScope, cm)
    private val ingressLinks = WifiAwareIngressLinks(connectionTracker)
    private val wifiTransport = WifiAwareTransport(
        myPeerID = myPeerID,
        cm = cm,
        connectionTracker = connectionTracker,
        ingressLinks = ingressLinks,
        fragmentingSender = { fragmentingSender }
    )
    private val meshCore: MeshCore
    private val fragmentingSender: FragmentingPacketSender

    init {
        // Ensure BluetoothMeshService is initialized so we share its GossipSyncManager,
        // unless panic teardown is active (in which case we must never spawn a pre-panic BLE service).
        val shared = if (!state.isPanicSuspended()) {
            MeshServiceHolder.getOrCreateIfNotSuspended(context)
            MeshServiceHolder.sharedGossipSyncManager
        } else {
            null
        }
        encryptionService.onSessionEstablished = { peerID ->
            Log.d(TAG, "Wi-Fi Aware Noise session established with ${peerID.take(8)}")
            phoneHooks.onSessionEstablished(peerID)
        }
        meshCore = MeshCore(
            context = context.applicationContext,
            scope = serviceScope,
            transport = wifiTransport,
            encryptionService = encryptionService,
            myPeerID = myPeerID,
            maxTtl = MAX_TTL,
            gossip = shared?.let { MeshGossipSource.Shared(it) } ?: MeshGossipSource.Owned(
                object : GossipSyncManager.ConfigProvider {
                    override fun seenCapacity(): Int = 500
                    override fun gcsMaxBytes(): Int = 400
                    override fun gcsTargetFpr(): Double = 0.01
                }
            ),
            hooks = phoneHooks.create().copy(
                onAnnounceProcessed = { routed, _ -> ingress.onAnnounceProcessed(routed) },
                leavePayloadProvider = {
                    (delegate?.getNickname() ?: myPeerID).toByteArray(Charsets.UTF_8)
                }
            )
        )
        fragmentingSender = FragmentingPacketSender(serviceScope, meshCore.fragmentManager, TAG)
    }

    private val peerCleanup = WifiAwarePeerCleanup(
        scope = serviceScope,
        connectionTracker = connectionTracker,
        meshCore = meshCore,
        publishSnapshot = ::publishControllerDebugSnapshot
    )
    private val ingress = WifiAwareIngress(
        maxTtl = MAX_TTL,
        state = state,
        connectionTracker = connectionTracker,
        directory = directory,
        ingressLinks = ingressLinks,
        meshCore = meshCore,
        peerCleanup = peerCleanup,
        publishSnapshot = ::publishControllerDebugSnapshot
    )
    private val linkStarter = WifiAwareLinkStarter(
        myPeerID = myPeerID,
        scope = serviceScope,
        listenerExec = listenerExec,
        meshCore = meshCore,
        ingress = ingress,
        keepAlive = WifiAwareKeepAlive(serviceScope, powerManager, connectionTracker, peerCleanup)
    )
    private val serverDataPath = WifiAwareServerDataPath(
        myPeerID = myPeerID,
        state = state,
        sessions = sessions,
        directory = directory,
        roles = roles,
        connectionTracker = connectionTracker,
        cm = cm,
        listenerExec = listenerExec,
        linkStarter = linkStarter,
        peerCleanup = peerCleanup,
        publishSnapshot = ::publishControllerDebugSnapshot
    )
    private val clientDataPath = WifiAwareClientDataPath(
        myPeerID = myPeerID,
        sessions = sessions,
        directory = directory,
        roles = roles,
        connectionTracker = connectionTracker,
        cm = cm,
        listenerExec = listenerExec,
        linkStarter = linkStarter,
        peerCleanup = peerCleanup,
        publishSnapshot = ::publishControllerDebugSnapshot
    )
    private val attachment = WifiAwareAttachment(
        context = context,
        state = state,
        sessions = sessions,
        discovery = WifiAwareDiscovery(
            myPeerID = myPeerID,
            state = state,
            sessions = sessions,
            directory = directory,
            roles = roles,
            serverDataPath = serverDataPath,
            clientDataPath = clientDataPath,
            onSessionLost = { generation -> handleUnexpectedStop(generation) }
        ),
        onPermissionLost = ::handleDiscoveryPermissionLoss,
        onSessionLost = ::handleUnexpectedStop
    )
    private val maintenance = WifiAwareMaintenance(
        state = state,
        powerManager = powerManager,
        connectionTracker = connectionTracker,
        directory = directory,
        roles = roles,
        serverDataPath = serverDataPath,
        restartSession = { generation -> handleUnexpectedStop(generation) }
    )

    override var delegate: WifiAwareMeshDelegate? = null
        set(value) {
            field = value
            meshCore.delegate = value
            meshCore.refreshPeerList()
        }

    fun isRunning(): Boolean = state.isActive

    // Lifecycle

    /**
     * Starts Wi-Fi Aware services (publish + subscribe).
     *
     * Requires Wi-Fi state and location permissions. This method attaches to the
     * Aware session and initializes both the publisher (server role) and subscriber
     * (client role).
     */
    @SuppressLint("MissingPermission")
    @RequiresPermission(allOf = [
        Manifest.permission.ACCESS_WIFI_STATE,
        Manifest.permission.CHANGE_WIFI_STATE
    ])
    override fun startServices() {
        if (state.isPanicSuspended() || state.isActive) return
        if (!WifiAwareSupport.hasDiscoveryPermission(context)) {
            Log.i(TAG, "Wi-Fi Aware discovery permission unavailable; not starting")
            return
        }
        if (!WifiAwareController.enabled.value) {
            Log.i(TAG, "Wi-Fi Aware transport disabled by debug settings; not starting")
            return
        }
        val supportStatus = WifiAwareSupport.evaluate(context)
        if (!supportStatus.supported) {
            Log.i(TAG, "Wi-Fi Aware unsupported on this device; not starting (${supportStatus.reason})")
            return
        }
        if (!supportStatus.available) {
            Log.i(TAG, "Wi-Fi Aware unavailable right now; not starting (${supportStatus.reason})")
            return
        }
        val manager = awareManager
        if (manager == null || !manager.isAvailable) {
            Log.w(TAG, "Wi-Fi Aware manager unavailable; not starting")
            return
        }
        val generation = state.begin() ?: return
        val startTime = System.currentTimeMillis()
        directory.onDiscoveryStarted(startTime)
        maintenance.onDiscoveryStarted(startTime)
        Log.i(TAG, "Starting Wi-Fi Aware mesh with peer ID: $myPeerID")

        try {
            attachment.attach(manager, generation)
        } catch (_: SecurityException) {
            handleDiscoveryPermissionLoss(generation)
            return
        }
        if (!state.isCurrentSession(generation)) return

        // Register with cross-layer transport bridge
        TransportBridgeService.register(WifiAwareTransport.ID, this)

        meshCore.startCore()
        MeshServiceHolder.startSharedGossip(WifiAwareTransport.ID)
        serviceScope.launch { maintenance.run(generation) }
        connectionTracker.start()
    }

    /**
     * Stops the Wi-Fi Aware mesh services and cleans up sockets and sessions.
     */
    override fun stopServices() {
        val wasActive = state.end()
        Log.i(TAG, "Stopping Wi-Fi Aware mesh")

        // Unregister from bridge
        TransportBridgeService.unregister(WifiAwareTransport.ID)
        MeshServiceHolder.stopSharedGossip(WifiAwareTransport.ID)
        clearPublishedPeers()

        if (wasActive) {
            meshCore.sendLeaveAnnouncement()
        }

        serviceScope.launch {
            delay(200)
            if (state.isPanicStopped) return@launch

            meshCore.stopCore()
            connectionTracker.stop() // Handles socket closing and callback unregistration

            sessions.close()

            directory.clear()
            ingressLinks.clear()

            meshCore.shutdown()

            // Tear down listener threads; this instance is discarded after a full stop.
            try { listenerExec.shutdownNow() } catch (_: Exception) { }

            WifiAwareController.onServiceStopped(this@WifiAwareMeshService)
            serviceScope.cancel()
        }
    }

    private fun handleDiscoveryPermissionLoss(generation: Int) {
        Log.i(TAG, "Wi-Fi Aware discovery permission no longer available")
        handleUnexpectedStop(generation, restartDelayMs = null)
    }

    private fun handleUnexpectedStop(generation: Int, restartDelayMs: Long? = RECOVERY_RESTART_DELAY_MS) {
        if (!state.beginRecovery(generation)) return
        // Must follow the end of the session so a concurrent publish in the controller is either
        // refused or overwritten here. Must precede the restart requests made by callers.
        WifiAwareController.onServiceInterrupted(this)
        TransportBridgeService.unregister(WifiAwareTransport.ID)
        MeshServiceHolder.stopSharedGossip(WifiAwareTransport.ID)
        clearPublishedPeers()
        val oldSessions = sessions.snapshot()
        serviceScope.launch {
            try {
                try { meshCore.stopCore() } catch (_: Exception) { }
                try { connectionTracker.stop() } catch (_: Exception) { }
                oldSessions.close()
                if (state.isLastEndedSession(generation)) {
                    oldSessions.forget()
                    directory.clear()
                    ingressLinks.clear()
                }
            } finally {
                val retryDelayMs = state.finishRecovery(generation, restartDelayMs)
                // Permission loss alone does not retry. An eligible start requested during
                // cleanup still gets a turn through the controller after cleanup finishes.
                if (retryDelayMs != null && WifiAwareController.enabled.value &&
                    WifiAwareSupport.hasDiscoveryPermission(context)
                ) {
                    WifiAwareController.restartIfStillEnabled(retryDelayMs)
                }
            }
        }
    }

    /**
     * Immediate panic teardown: stops packet ingress, core managers, shared gossip, sockets,
     * and Wi-Fi Aware sessions synchronously without any leave-announcement delay window.
     */
    fun stopForPanic() {
        if (!state.endForPanic()) return
        Log.w(TAG, "Immediately stopping Wi-Fi Aware mesh for panic")
        delegate = null

        TransportBridgeService.unregister(WifiAwareTransport.ID)
        clearPublishedPeers()

        try { meshCore.stopForPanic() } catch (_: Exception) { }
        try { MeshServiceHolder.stopSharedGossipForPanic(WifiAwareTransport.ID) } catch (_: Exception) { }
        try { connectionTracker.stop() } catch (_: Exception) { }

        sessions.closeForPanic()

        directory.clear()
        ingressLinks.clear()

        try { listenerExec.shutdownNow() } catch (_: Exception) { }
        WifiAwareController.onServiceStopped(this)
        serviceScope.cancel()
    }

    override fun clearAllInternalData() {
        stopForPanic()
    }

    override fun clearAllEncryptionData(): Boolean =
        meshCore.clearAllEncryptionData()

    private fun clearPublishedPeers() {
        try { AppStateStore.clearTransportPeers(WifiAwareTransport.ID) } catch (_: Exception) { }
        try { AppStateStore.clearTransportDirectPeers(WifiAwareTransport.ID) } catch (_: Exception) { }
    }

    // Packets from the other transports

    override fun hasEstablishedNoiseSession(peerID: String): Boolean =
        hasEstablishedSession(peerID)

    override fun send(packet: RoutedPacket) {
        if (NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(packet.packet, myPeerID, wifiTransport::isDirectPeer)) return
        // Received from bridge (e.g. BLE) -> Send via Wi-Fi
        // Direct injection prevents routing loops (bridge handles source check)
        meshCore.sendFromBridge(packet)
    }

    override suspend fun sendAndReport(packet: RoutedPacket): Boolean {
        if (NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(packet.packet, myPeerID, wifiTransport::isDirectPeer)) return false
        return meshCore.sendFromBridgeAndReport(packet)
    }

    override fun sendToPeer(peerID: String, packet: BitchatPacket) {
        if (NoiseBridgePolicy.shouldDropBridgedLocalNoisePacket(packet, myPeerID, wifiTransport::isDirectPeer)) return
        wifiTransport.sendPacketToPeer(peerID, packet)
    }

    // Expose a public method so BLE can forward relays to Wi-Fi Aware
    fun broadcastRoutedPacket(routed: RoutedPacket) {
        wifiTransport.broadcastPacket(routed)
    }

    // Sending, peers and sessions: answered by the mesh engine

    /**
     * Sends a broadcast message to all peers.
     * @param content   Text content of the message
     * @param mentions  Optional list of mentioned peer IDs
     * @param channel   Optional channel name
     * @param timestampMs  Time carried on the wire
     */
    override fun sendMessage(content: String, mentions: List<String>, channel: String?, timestampMs: Long) {
        meshCore.sendMessage(content, mentions, channel, timestampMs)
    }

    /**
     * Sends a private encrypted message to a specific peer.
     *
     * @param content            The message text
     * @param recipientPeerID    Destination peer ID
     * @param recipientNickname  Recipient nickname
     * @param messageID          Optional message ID (UUID if null)
     */
    override fun sendPrivateMessage(content: String, recipientPeerID: String, recipientNickname: String, messageID: String?) {
        meshCore.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)
    }

    /**
     * Sends a read receipt for a specific message to the given peer over an established
     * Noise session. If no session exists, this will log an error.
     *
     * @param messageID        The ID of the message that was read.
     * @param recipientPeerID  The peer to notify.
     * @param readerNickname   Nickname of the reader (may be shown by the receiver).
     */
    override fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String) {
        meshCore.sendReadReceipt(messageID, recipientPeerID, readerNickname)
    }

    override fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        meshCore.sendVerifyChallenge(peerID, noiseKeyHex, nonceA)
    }

    override fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        meshCore.sendVerifyResponse(peerID, noiseKeyHex, nonceA)
    }

    override fun sendGroupInvite(payload: ByteArray, recipientPeerID: String) {
        meshCore.sendGroupInvite(payload, recipientPeerID)
    }

    override fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String) {
        meshCore.sendGroupKeyUpdate(payload, recipientPeerID)
    }

    override fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean) {
        meshCore.broadcastGroupMessage(payload, recordForGossip)
    }

    override fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String?): Boolean =
        meshCore.sendNostrCarrier(payload, recipientPeerID)

    /**
     * Broadcasts a file (TLV payload) to all peers. Uses protocol version 2 to support
     * large payloads and generates a deterministic transferId (sha256 of payload) for UI/state.
     *
     * @param file Encoded metadata and chunks descriptor of the file to send.
     */
    override fun sendFileBroadcast(file: BitchatFilePacket) {
        meshCore.sendFileBroadcast(file)
    }

    /**
     * Sends a file privately to a specific peer. If no Noise session is established,
     * a handshake will be initiated and the send is deferred/aborted for now.
     *
     * @param recipientPeerID Target peer.
     * @param file            Encoded metadata and chunks descriptor of the file to send.
     */
    override fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket) {
        meshCore.sendFilePrivate(recipientPeerID, file)
    }

    override fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) {
        meshCore.sendVoiceFrame(recipientPeerID, payload)
    }

    override fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) {
        meshCore.sendVideoFrame(recipientPeerID, payload)
    }

    override fun liveSendBacklog(): Int = meshCore.liveSendBacklog()

    override fun liveSendPacketBudget(recipientPeerID: String?): Int = 300

    override fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation = meshCore.prepareFilePrivate(
        recipientPeerID,
        file,
        transferId,
        allowLegacyFallback
    )

    /**
     * Attempts to cancel an in-flight file transfer identified by its transferId.
     *
     * @param transferId Deterministic id (usually sha256 of the file TLV).
     * @return true if a transfer with this id was found and cancellation was scheduled, false otherwise.
     */
    override fun cancelFileTransfer(transferId: String): Boolean {
        return meshCore.cancelFileTransfer(transferId)
    }

    /**
     * Broadcasts an ANNOUNCE packet to the entire mesh.
     */
    override fun sendBroadcastAnnounce() {
        meshCore.sendBroadcastAnnounce()
    }

    /**
     * Sends an ANNOUNCE packet to a specific peer.
     */
    override fun sendAnnouncementToPeer(peerID: String) {
        meshCore.sendAnnouncementToPeer(peerID)
    }

    /** @return Mapping of peer IDs to nicknames. */
    override fun getPeerNicknames(): Map<String, String> = meshCore.getPeerNicknames()

    /** @return Mapping of peer IDs to RSSI values. */
    override fun getPeerRSSI(): Map<String, Int> = meshCore.getPeerRSSI()

    /** @return current active peer count for status surfaces. */
    override fun getActivePeerCount(): Int = meshCore.getActivePeerCount()

    /**
     * @return true if a Noise session with the peer is fully established.
     */
    override fun hasEstablishedSession(peerID: String) = meshCore.hasEstablishedSession(peerID)

    /**
     * @return a human-readable Noise session state for the given peer (implementation-defined).
     */
    override fun getSessionState(peerID: String) = meshCore.getSessionState(peerID)

    /**
     * Triggers a Noise handshake with the given peer. Safe to call repeatedly; no-op if already handshaking/established.
     */
    override fun initiateNoiseHandshake(peerID: String) = meshCore.initiateNoiseHandshake(peerID)

    /**
     * @return the stored public-key fingerprint (hex) for a peer, if known.
     */
    override fun getPeerFingerprint(peerID: String): String? = meshCore.getPeerFingerprint(peerID)

    /**
     * Retrieves the full profile for a peer, including keys and verification state, if available.
     */
    override fun getPeerInfo(peerID: String): PeerInfo? = meshCore.getPeerInfo(peerID)

    override fun getHistoricalPeerInfo(peerID: String): PeerInfo? = meshCore.getHistoricalPeerInfo(peerID)

    /**
     * Updates local metadata for a peer and returns whether the change was applied.
     *
     * @param peerID           Target peer id.
     * @param nickname         Display name.
     * @param noisePublicKey   Peer’s Noise static public key.
     * @param signingPublicKey Peer’s Ed25519 signing public key.
     * @param isVerified       Whether this identity is verified by the user.
     * @return true if the record was updated or created, false otherwise.
     */
    override fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean = meshCore.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified)

    /**
     * @return the local device’s long-term identity fingerprint (hex).
     */
    override fun getIdentityFingerprint(): String = meshCore.getIdentityFingerprint()

    override fun getStaticNoisePublicKey(): ByteArray? = meshCore.getStaticNoisePublicKey()

    override fun getSigningPublicKey(): ByteArray? = meshCore.getSigningPublicKey()

    override fun signData(data: ByteArray): ByteArray? = meshCore.signData(data)

    /**
     * @return true if the UI should show an “encrypted” indicator for this peer.
     */
    override fun shouldShowEncryptionIcon(peerID: String) = meshCore.shouldShowEncryptionIcon(peerID)

    /**
     * @return a snapshot list of peers with established Noise sessions.
     */
    override fun getEncryptedPeers(): List<String> = meshCore.getEncryptedPeers()

    /**
     * @return the current IPv4/IPv6 address of a connected peer, if any.
     * Prefers the scoped IPv6 address format.
     */
    override fun getDeviceAddressForPeer(peerID: String): String? =
        meshCore.getDeviceAddressForPeer(peerID)

    /**
     * @return a mapping of peerID → connected device IP address for all active sockets.
     * Results are formatted as scoped addresses if applicable.
     */
    override fun getDeviceAddressToPeerMapping(): Map<String, String> =
        meshCore.getDeviceAddressToPeerMapping()

    /** Returns recently discovered peer IDs via Aware discovery (may not be connected). */
    fun getDiscoveredPeerIds(): Set<String> = directory.allPeerIds()

    private fun publishControllerDebugSnapshot() {
        try {
            WifiAwareController.publishDebugSnapshot(
                connected = getDeviceAddressToPeerMapping(),
                known = getPeerNicknames(),
                discovered = getDiscoveredPeerIds()
            )
        } catch (_: Exception) { }
    }

    /**
     * Utility for logs/UI: pretty-prints one peer-to-address mapping per line.
     */
    override fun printDeviceAddressesForPeers(): String =
        getDeviceAddressToPeerMapping().entries.joinToString("\n") { "${it.key} -> ${it.value}" }

    /**
     * @return A detailed string containing the debug status of all mesh components.
     */
    override fun getDebugStatus(): String {
        return meshCore.getDebugStatus(
            transportInfo = connectionTracker.getDebugInfo(),
            deviceMap = getDeviceAddressToPeerMapping(),
            extraLines = listOf("Peers: ${connectionTracker.peerSockets.keys}"),
            title = "Wi-Fi Aware Mesh Debug Status"
        )
    }
}
