package com.bitchat.android.mesh

import android.content.Context
import android.util.Log
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.mesh.incoming.LiveVideoIngress
import com.bitchat.android.mesh.peer.mergeTransportPeerInfo
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Feature-facing mesh service that hides local transport selection from the rest of the app.
 *
 * BLE remains the canonical origin for broadcast packets when it is enabled so existing BLE mesh
 * behavior and bridge semantics stay intact. Addressed Noise traffic is routed over whichever
 * local transport already has the peer/session, falling back to a connected transport handshake.
 */
class UnifiedMeshService(
    private val context: Context,
    private val bluetooth: BluetoothMeshService
) : MeshService, BluetoothMeshDelegate {

    companion object {
        private const val TAG = "UnifiedMeshService"
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val powerManager = PowerManager.getInstance(context.applicationContext)
    private var announcementJob: Job? = null
    private val transports = MeshTransports(bluetooth, ::wifiService)
    private val liveMedia = LiveMediaTransport(transports)

    init {
        // Viewers answer the streamer over whichever transport this service would stream on.
        LiveVideoIngress.feedback = { streamerPeerID, isPrivate, payload ->
            sendVideoFeedback(streamerPeerID, isPrivate, payload)
        }
    }

    override val myPeerID: String
        get() = bluetooth.myPeerID

    @Volatile
    override var delegate: MeshDelegate? = null
        set(value) {
            // The transports let go first: while one still sees a screen it does not notify, and
            // what it delivers has to reach that screen.
            if (value == null) {
                try { bluetooth.delegate = null } catch (_: Exception) { }
                try { WifiAwareController.getService()?.delegate = null } catch (_: Exception) { }
            }
            field = value
            refreshDelegates()
        }

    fun refreshDelegates() {
        try { bluetooth.delegate = if (delegate != null) this else null } catch (_: Exception) { }
        try { wifiService()?.delegate = if (delegate != null) this else null } catch (_: Exception) { }
    }

    override fun startServices() {
        if (isBleEnabled()) {
            try { bluetooth.startServices() } catch (e: Exception) {
                Log.w(TAG, "Failed to start BLE transport: ${e.message}")
            }
        } else {
            try { bluetooth.setBleTransportEnabled(false) } catch (_: Exception) { }
        }
        try { WifiAwareController.startIfPossible() } catch (e: Exception) {
            Log.w(TAG, "Failed to start Wi-Fi Aware transport: ${e.message}")
        }
        startAnnouncementScheduler()
        refreshDelegates()
    }

    override fun stopServices() {
        announcementJob?.cancel()
        announcementJob = null
        try { bluetooth.stopServices() } catch (_: Exception) { }
        try { WifiAwareController.stop() } catch (_: Exception) { }
    }

    private fun startAnnouncementScheduler() {
        if (announcementJob?.isActive == true) return
        announcementJob = serviceScope.launch {
            powerManager.profile
                .map { profile ->
                    profile.meshAnnouncementIntervalMs to profile.hasDirectPeers
                }
                .distinctUntilChanged()
                .collectLatest { (intervalMs, hasRecipients) ->
                    if (!hasRecipients) return@collectLatest
                    // Connection-specific paths already send an immediate announce. Begin the
                    // periodic cadence after the configured interval to avoid a transition burst.
                    while (isActive) {
                        delay(intervalMs)
                        if (powerManager.profile.value.hasDirectPeers) sendBroadcastAnnounce()
                    }
                }
            }
    }

    override fun sendMessage(content: String, mentions: List<String>, channel: String?, timestampMs: Long) {
        when {
            isBleEnabled() -> bluetooth.sendMessage(content, mentions, channel, timestampMs)
            else -> wifiService()?.sendMessage(content, mentions, channel, timestampMs)
        }
    }

    override fun sendPrivateMessage(
        content: String,
        recipientPeerID: String,
        recipientNickname: String,
        messageID: String?
    ) {
        when {
            isBleReady(recipientPeerID) -> bluetooth.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)
            isWifiReady(recipientPeerID) -> wifiService()?.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)
            isBleConnected(recipientPeerID) || (isBleEnabled() && !isWifiConnected(recipientPeerID)) ->
                bluetooth.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)
            else -> wifiService()?.sendPrivateMessage(content, recipientPeerID, recipientNickname, messageID)
        }
    }

    override fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String) {
        when {
            isBleReady(recipientPeerID) -> bluetooth.sendReadReceipt(messageID, recipientPeerID, readerNickname)
            isWifiReady(recipientPeerID) -> wifiService()?.sendReadReceipt(messageID, recipientPeerID, readerNickname)
        }
    }

    override fun sendFavoriteNotification(peerID: String, isFavorite: Boolean) {
        val myNpub = try {
            com.bitchat.android.nostr.protocol.NostrIdentityBridge.getCurrentNostrIdentity(context)?.npub
        } catch (_: Exception) {
            null
        }
        val nickname = getPeerNicknames()[peerID] ?: peerID
        if (!hasEstablishedSession(peerID)) return
        val content = FriendInviteSupport.meshFavoriteControl(context, this, peerID, isFavorite, myNpub)
        sendPrivateMessage(content, peerID, nickname, java.util.UUID.randomUUID().toString())
    }

    override fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        when {
            isBleReady(peerID) -> bluetooth.sendVerifyChallenge(peerID, noiseKeyHex, nonceA)
            isWifiReady(peerID) -> wifiService()?.sendVerifyChallenge(peerID, noiseKeyHex, nonceA)
        }
    }

    override fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray) {
        when {
            isBleReady(peerID) -> bluetooth.sendVerifyResponse(peerID, noiseKeyHex, nonceA)
            isWifiReady(peerID) -> wifiService()?.sendVerifyResponse(peerID, noiseKeyHex, nonceA)
        }
    }

    override fun sendGroupInvite(payload: ByteArray, recipientPeerID: String) {
        when {
            isBleReady(recipientPeerID) -> bluetooth.sendGroupInvite(payload, recipientPeerID)
            isWifiReady(recipientPeerID) ->
                wifiService()?.sendGroupInvite(payload, recipientPeerID)
        }
    }

    override fun sendGroupKeyUpdate(payload: ByteArray, recipientPeerID: String) {
        when {
            isBleReady(recipientPeerID) ->
                bluetooth.sendGroupKeyUpdate(payload, recipientPeerID)
            isWifiReady(recipientPeerID) ->
                wifiService()?.sendGroupKeyUpdate(payload, recipientPeerID)
        }
    }

    override fun broadcastGroupMessage(payload: ByteArray, recordForGossip: Boolean) {
        when {
            isBleEnabled() -> bluetooth.broadcastGroupMessage(payload, recordForGossip)
            else -> wifiService()?.broadcastGroupMessage(payload, recordForGossip)
        }
    }

    override fun broadcastCrewBeacon(payload: ByteArray, senderID: ByteArray) {
        if (isBleEnabled()) {
            bluetooth.broadcastCrewBeacon(payload, senderID)
        } else {
            wifiService()?.broadcastCrewBeacon(payload, senderID)
        }
    }

    override fun sendBoardPayload(payload: ByteArray): Boolean {
        // Without a transport the notice is still kept, and spreads once there is one.
        val wifi = if (isBleEnabled()) null else wifiService()
        return wifi?.sendBoardPayload(payload) ?: bluetooth.sendBoardPayload(payload)
    }

    override fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String?): Boolean {
        if (recipientPeerID != null) {
            return when {
                isBleConnected(recipientPeerID) || (isBleEnabled() && !isWifiConnected(recipientPeerID)) ->
                    bluetooth.sendNostrCarrier(payload, recipientPeerID)
                else -> wifiService()?.sendNostrCarrier(payload, recipientPeerID) == true
            }
        }
        return when {
            isBleEnabled() -> bluetooth.sendNostrCarrier(payload, null)
            else -> wifiService()?.sendNostrCarrier(payload, null) == true
        }
    }

    override fun sendFileBroadcast(file: BitchatFilePacket) {
        when {
            isBleEnabled() -> bluetooth.sendFileBroadcast(file)
            else -> wifiService()?.sendFileBroadcast(file)
                // There is no mesh at all to keep it, so it has to be sent again.
                ?: file.encode()?.let { TransferProgressManager.fail(MeshPacketUtils.sha256Hex(it)) }
        }
    }

    override fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket) {
        when {
            isBleReady(recipientPeerID) -> bluetooth.sendFilePrivate(recipientPeerID, file)
            isWifiReady(recipientPeerID) -> wifiService()?.sendFilePrivate(recipientPeerID, file)
            isBleConnected(recipientPeerID) || (isBleEnabled() && !isWifiConnected(recipientPeerID)) ->
                bluetooth.sendFilePrivate(recipientPeerID, file)
            else -> wifiService()?.sendFilePrivate(recipientPeerID, file)
        }
    }

    override fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) =
        liveMedia.sendVoiceFrame(recipientPeerID, payload)

    override fun liveSendBacklog(): Int = liveSendBacklog(null)

    override fun liveSendBacklog(recipientPeerID: String?): Int = liveMedia.sendBacklog(recipientPeerID)

    override fun liveSendPacketBudget(recipientPeerID: String?): Int = liveMedia.sendPacketBudget(recipientPeerID)

    override fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) =
        liveMedia.sendVideoFrame(recipientPeerID, payload)

    override fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) =
        liveMedia.sendVideoFeedback(streamerPeerID, isPrivate, payload)

    override fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation {
        return when {
            isBleReady(recipientPeerID) -> bluetooth.prepareFilePrivate(
                recipientPeerID,
                file,
                transferId,
                allowLegacyFallback
            )
            isWifiReady(recipientPeerID) -> wifiService()?.prepareFilePrivate(
                recipientPeerID,
                file,
                transferId,
                allowLegacyFallback
            ) ?: PrivateMediaPreparation.Rejected("Wi-Fi Aware transport is unavailable")
            isBleConnected(recipientPeerID) || (isBleEnabled() && !isWifiConnected(recipientPeerID)) ->
                bluetooth.prepareFilePrivate(
                    recipientPeerID,
                    file,
                    transferId,
                    allowLegacyFallback
                )
            else -> wifiService()?.prepareFilePrivate(
                recipientPeerID,
                file,
                transferId,
                allowLegacyFallback
            ) ?: PrivateMediaPreparation.Rejected("No local transport is available for this peer")
        }
    }

    override fun cancelFileTransfer(transferId: String): Boolean {
        val bleCancelled = try { bluetooth.cancelFileTransfer(transferId) } catch (_: Exception) { false }
        val wifiCancelled = try { wifiService()?.cancelFileTransfer(transferId) == true } catch (_: Exception) { false }
        return bleCancelled || wifiCancelled
    }

    override fun sendBroadcastAnnounce() {
        if (isBleEnabled()) {
            try { bluetooth.sendBroadcastAnnounce() } catch (_: Exception) { }
        }
        try { wifiService()?.sendBroadcastAnnounce() } catch (_: Exception) { }
    }

    override fun sendAnnouncementToPeer(peerID: String) {
        when {
            isBleConnected(peerID) || (isBleEnabled() && !isWifiConnected(peerID)) -> bluetooth.sendAnnouncementToPeer(peerID)
            else -> wifiService()?.sendAnnouncementToPeer(peerID)
        }
    }

    override fun getPeerNicknames(): Map<String, String> {
        val merged = linkedMapOf<String, String>()
        try { merged.putAll(wifiService()?.getPeerNicknames().orEmpty()) } catch (_: Exception) { }
        try { merged.putAll(bluetooth.getPeerNicknames()) } catch (_: Exception) { }
        return merged
    }

    override fun getPeerRSSI(): Map<String, Int> {
        val merged = linkedMapOf<String, Int>()
        try { merged.putAll(wifiService()?.getPeerRSSI().orEmpty()) } catch (_: Exception) { }
        try { merged.putAll(bluetooth.getPeerRSSI()) } catch (_: Exception) { }
        return merged
    }

    override fun getActivePeerCount(): Int = mergedPeerIDs().filter { it != myPeerID }.distinct().size

    override fun hasEstablishedSession(peerID: String): Boolean = isBleReady(peerID) || isWifiReady(peerID)

    override fun getSessionState(peerID: String): NoiseSession.NoiseSessionState {
        val bleState = try { bluetooth.getSessionState(peerID) } catch (_: Exception) { NoiseSession.NoiseSessionState.Uninitialized }
        val wifiState = try { wifiService()?.getSessionState(peerID) } catch (_: Exception) { null }
        return when {
            bleState is NoiseSession.NoiseSessionState.Established -> bleState
            wifiState is NoiseSession.NoiseSessionState.Established -> wifiState
            bleState is NoiseSession.NoiseSessionState.Handshaking -> bleState
            wifiState is NoiseSession.NoiseSessionState.Handshaking -> wifiState
            bleState !is NoiseSession.NoiseSessionState.Uninitialized -> bleState
            wifiState != null -> wifiState
            else -> bleState
        }
    }

    override fun initiateNoiseHandshake(peerID: String) {
        when {
            isWifiConnected(peerID) -> wifiService()?.initiateNoiseHandshake(peerID)
            isBleConnected(peerID) -> bluetooth.initiateNoiseHandshake(peerID)
            isBleEnabled() -> bluetooth.initiateNoiseHandshake(peerID)
            else -> wifiService()?.initiateNoiseHandshake(peerID)
        }
    }

    override fun getPeerFingerprint(peerID: String): String? {
        return try { bluetooth.getPeerFingerprint(peerID) } catch (_: Exception) { null }
            ?: try { wifiService()?.getPeerFingerprint(peerID) } catch (_: Exception) { null }
    }

    override fun getPeerInfo(peerID: String): PeerInfo? {
        val ble = try { bluetooth.getPeerInfo(peerID) } catch (_: Exception) { null }
        val wifi = try { wifiService()?.getPeerInfo(peerID) } catch (_: Exception) { null }
        val (primary, secondary) = when {
            ble?.isConnected == true && transports.hasEstablishedSessionOnBluetooth(peerID) -> ble to wifi
            wifi?.isConnected == true && wifiService()?.hasEstablishedSession(peerID) == true -> wifi to ble
            ble?.isConnected == true -> ble to wifi
            wifi?.isConnected == true -> wifi to ble
            else -> (ble ?: wifi) to (if (ble != null) wifi else null)
        }
        return mergeTransportPeerInfo(primary, secondary)
    }

    override fun getHistoricalPeerInfo(peerID: String): PeerInfo? =
        try { bluetooth.getHistoricalPeerInfo(peerID) } catch (_: Exception) { null }
            ?: try { wifiService()?.getHistoricalPeerInfo(peerID) } catch (_: Exception) { null }

    override fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean {
        val bleUpdated = try {
            bluetooth.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified)
        } catch (_: Exception) {
            false
        }
        val wifiUpdated = try {
            wifiService()?.updatePeerInfo(peerID, nickname, noisePublicKey, signingPublicKey, isVerified) == true
        } catch (_: Exception) {
            false
        }
        return bleUpdated || wifiUpdated
    }

    override fun getIdentityFingerprint(): String = bluetooth.getIdentityFingerprint()

    override fun getStaticNoisePublicKey(): ByteArray? {
        return bluetooth.getStaticNoisePublicKey() ?: wifiService()?.getStaticNoisePublicKey()
    }

    override fun getSigningPublicKey(): ByteArray? =
        bluetooth.getSigningPublicKey() ?: wifiService()?.getSigningPublicKey()

    override fun signData(data: ByteArray): ByteArray? =
        bluetooth.signData(data) ?: wifiService()?.signData(data)

    override fun shouldShowEncryptionIcon(peerID: String): Boolean = hasEstablishedSession(peerID)

    override fun getEncryptedPeers(): List<String> {
        val encrypted = linkedSetOf<String>()
        try { encrypted.addAll(bluetooth.getEncryptedPeers()) } catch (_: Exception) { }
        try { encrypted.addAll(wifiService()?.getEncryptedPeers().orEmpty()) } catch (_: Exception) { }
        mergedPeerIDs().filterTo(encrypted) { hasEstablishedSession(it) }
        return encrypted.toList()
    }

    override fun getDeviceAddressForPeer(peerID: String): String? {
        return try { bluetooth.getDeviceAddressForPeer(peerID) } catch (_: Exception) { null }
            ?: try { wifiService()?.getDeviceAddressForPeer(peerID) } catch (_: Exception) { null }
    }

    override fun getDeviceAddressToPeerMapping(): Map<String, String> {
        val merged = linkedMapOf<String, String>()
        try { merged.putAll(wifiService()?.getDeviceAddressToPeerMapping().orEmpty()) } catch (_: Exception) { }
        try { merged.putAll(bluetooth.getDeviceAddressToPeerMapping()) } catch (_: Exception) { }
        return merged
    }

    override fun printDeviceAddressesForPeers(): String {
        return buildString {
            appendLine(bluetooth.printDeviceAddressesForPeers())
            wifiService()?.let {
                appendLine()
                appendLine(it.printDeviceAddressesForPeers())
            }
        }
    }

    override fun getDebugStatus(): String {
        return buildString {
            appendLine("=== Unified Mesh Service Debug Status ===")
            appendLine("My Peer ID: $myPeerID")
            appendLine("Merged Peers: ${mergedPeerIDs().joinToString(", ")}")
            appendLine()
            appendLine(bluetooth.getDebugStatus())
            wifiService()?.let {
                appendLine()
                appendLine(it.getDebugStatus())
            }
        }
    }

    override fun clearAllInternalData() {
        announcementJob?.cancel()
        announcementJob = null
        delegate = null
        try { WifiAwareController.stopForPanic() } catch (_: Exception) { }
        try { bluetooth.clearAllInternalData() } catch (_: Exception) { }
        try { com.bitchat.android.service.MeshServiceHolder.clearForPanic() } catch (_: Exception) { }
    }

    override fun clearAllEncryptionData(): Boolean {
        val bluetoothCleared = try { bluetooth.clearAllEncryptionData() } catch (_: Exception) { false }
        val wifiCleared = try { wifiService()?.clearAllEncryptionData() ?: true } catch (_: Exception) { false }
        return bluetoothCleared && wifiCleared
    }

    override fun didReceiveMessage(message: BitchatMessage) {
        delegate?.didReceiveMessage(message)
    }

    override fun didUpdatePeerList(peers: List<String>) {
        delegate?.didUpdatePeerList(mergedPeerIDs().ifEmpty { peers.distinct() })
    }

    override fun didReceiveChannelLeave(channel: String, fromPeer: String) {
        delegate?.didReceiveChannelLeave(channel, fromPeer)
    }

    override fun didReceiveDeliveryAck(messageID: String, recipientPeerID: String) {
        delegate?.didReceiveDeliveryAck(messageID, recipientPeerID)
    }

    override fun didReceiveReadReceipt(messageID: String, recipientPeerID: String) {
        delegate?.didReceiveReadReceipt(messageID, recipientPeerID)
    }

    override fun didReceiveVerifyChallenge(peerID: String, payload: ByteArray, timestampMs: Long) {
        delegate?.didReceiveVerifyChallenge(peerID, payload, timestampMs)
    }

    override fun didReceiveVerifyResponse(peerID: String, payload: ByteArray, timestampMs: Long) {
        delegate?.didReceiveVerifyResponse(peerID, payload, timestampMs)
    }

    override fun didResolvePrivateMediaPolicy(peerID: String) {
        delegate?.didResolvePrivateMediaPolicy(peerID)
    }

    override fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String? {
        return delegate?.decryptChannelMessage(encryptedContent, channel)
    }

    override fun getNickname(): String? = delegate?.getNickname()

    override fun isFavorite(peerID: String): Boolean = delegate?.isFavorite(peerID) ?: false

    private fun mergedPeerIDs(): List<String> {
        val ids = linkedSetOf<String>()
        try { ids.addAll(com.bitchat.android.conversations.AppStateStore.peers.value) } catch (_: Exception) { }
        try { ids.addAll(bluetooth.getPeerNicknames().keys) } catch (_: Exception) { }
        try { ids.addAll(wifiService()?.getPeerNicknames()?.keys.orEmpty()) } catch (_: Exception) { }
        return ids.toList()
    }

    private fun wifiService(): MeshService? {
        return try {
            WifiAwareController.getService()?.also { service ->
                if (delegate != null && service.delegate !== this) {
                    service.delegate = this
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isBleEnabled(): Boolean = transports.isBleEnabled()

    private fun isBleConnected(peerID: String): Boolean = transports.isBleConnected(peerID)

    private fun isWifiConnected(peerID: String): Boolean = transports.isWifiConnected(peerID)

    private fun isBleReady(peerID: String): Boolean = transports.isBleReady(peerID)

    private fun isWifiReady(peerID: String): Boolean = transports.isWifiReady(peerID)
}
