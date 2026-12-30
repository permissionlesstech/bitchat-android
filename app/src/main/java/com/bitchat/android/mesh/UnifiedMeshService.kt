package com.bitchat.android.mesh

import android.content.Context
import android.util.Log
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerCapabilities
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
        private const val WIFI_LIVE_PACKET_BUDGET = 300
        private const val TAG = "UnifiedMeshService"
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val powerManager = PowerManager.getInstance(context.applicationContext)
    private var announcementJob: Job? = null

    init {
        // Viewers answer the streamer over whichever transport this service would stream on.
        LiveVideoIngress.feedback = { streamerPeerID, isPrivate, payload ->
            sendVideoFeedback(streamerPeerID, isPrivate, payload)
        }
    }

    override val myPeerID: String
        get() = bluetooth.myPeerID

    override var delegate: MeshDelegate? = null
        set(value) {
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
            com.bitchat.android.nostr.NostrIdentityBridge.getCurrentNostrIdentity(context)?.npub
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

    // Cashu nearby payments run over Bluetooth only, like the wallet app they interoperate with.
    override fun sendCashu(peerID: String, type: com.bitchat.android.model.NoisePayloadType, body: ByteArray) {
        if (hasEstablishedSessionOnBluetooth(peerID)) bluetooth.sendCashu(peerID, type, body)
    }

    override fun broadcastCashu(cancel: Boolean, payload: ByteArray) = bluetooth.broadcastCashu(cancel, payload)

    override fun getNoiseSession(peerID: String) = bluetooth.getNoiseSession(peerID)

    override fun startNoiseSession(peerID: String) = bluetooth.initiateNoiseHandshake(peerID)

    override fun resetNoiseSession(peerID: String) = bluetooth.resetNoiseSession(peerID)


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

    override fun sendVoiceFrame(recipientPeerID: String?, payload: ByteArray) {
        if (recipientPeerID == null) {
            when {
                isBleEnabled() -> bluetooth.sendVoiceFrame(null, payload)
                else -> wifiService()?.sendVoiceFrame(null, payload)
            }
            return
        }
        when {
            isBleReady(recipientPeerID) -> bluetooth.sendVoiceFrame(recipientPeerID, payload)
            isWifiReady(recipientPeerID) -> wifiService()?.sendVoiceFrame(recipientPeerID, payload)
            isBleConnected(recipientPeerID) || (isBleEnabled() && !isWifiConnected(recipientPeerID)) ->
                bluetooth.sendVoiceFrame(recipientPeerID, payload)
            else -> wifiService()?.sendVoiceFrame(recipientPeerID, payload)
        }
    }

    override fun liveSendBacklog(): Int = liveSendBacklog(null)

    override fun liveSendBacklog(recipientPeerID: String?): Int {
        return if (shouldUseWifiForLiveVideo(recipientPeerID)) {
            wifiService()?.liveSendBacklog(recipientPeerID) ?: 0
        } else if (isBleEnabled()) {
            bluetooth.liveSendBacklog()
        } else {
            wifiService()?.liveSendBacklog(recipientPeerID) ?: 0
        }
    }

    override fun liveSendPacketBudget(recipientPeerID: String?): Int {
        // Mirrors sendVideoFrame's route choice: prefer Wi-Fi Aware when ready (an order of magnitude more room).
        return if (shouldUseWifiForLiveVideo(recipientPeerID)) {
            WIFI_LIVE_PACKET_BUDGET
        } else if (isBleEnabled()) {
            bluetooth.liveSendPacketBudget(recipientPeerID)
        } else {
            WIFI_LIVE_PACKET_BUDGET
        }
    }

    override fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) {
        if (recipientPeerID == null) {
            when {
                shouldUseWifiForLiveVideo(null) -> wifiService()?.sendVideoFrame(null, payload)
                isBleEnabled() -> bluetooth.sendVideoFrame(null, payload)
                else -> wifiService()?.sendVideoFrame(null, payload)
            }
            return
        }
        when {
            isWifiReady(recipientPeerID) -> wifiService()?.sendVideoFrame(recipientPeerID, payload)
            isBleReady(recipientPeerID) -> bluetooth.sendVideoFrame(recipientPeerID, payload)
            isWifiConnected(recipientPeerID) -> wifiService()?.sendVideoFrame(recipientPeerID, payload)
            isBleConnected(recipientPeerID) || isBleEnabled() ->
                bluetooth.sendVideoFrame(recipientPeerID, payload)
            else -> wifiService()?.sendVideoFrame(recipientPeerID, payload)
        }
    }

    override fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) {
        if (isPrivate) {
            // The report rides the same Noise session the stream does.
            when {
                isWifiReady(streamerPeerID) -> wifiService()?.sendVideoFeedback(streamerPeerID, true, payload)
                isBleReady(streamerPeerID) -> bluetooth.sendVideoFeedback(streamerPeerID, true, payload)
                isWifiConnected(streamerPeerID) -> wifiService()?.sendVideoFeedback(streamerPeerID, true, payload)
                else -> bluetooth.sendVideoFeedback(streamerPeerID, true, payload)
            }
            return
        }
        when {
            shouldUseWifiForLiveVideo(null) -> wifiService()?.sendVideoFeedback(streamerPeerID, false, payload)
            isBleEnabled() -> bluetooth.sendVideoFeedback(streamerPeerID, false, payload)
            else -> wifiService()?.sendVideoFeedback(streamerPeerID, false, payload)
        }
    }

    private fun shouldUseWifiForLiveVideo(recipientPeerID: String?): Boolean {
        return if (recipientPeerID == null) {
            hasWifiConnectedPeers() || !isBleEnabled()
        } else {
            isWifiReady(recipientPeerID) || (!isBleReady(recipientPeerID) && isWifiConnected(recipientPeerID))
        }
    }

    private fun hasWifiConnectedPeers(): Boolean {
        return try {
            val wifi = wifiService() ?: return false
            wifi.getActivePeerCount() > 0
        } catch (_: Exception) {
            false
        }
    }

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

    override fun getActivePeerCount(): Int {
        return mergedPeerIDs().filter { it != myPeerID }.distinct().size
    }

    override fun hasEstablishedSession(peerID: String): Boolean {
        return isBleReady(peerID) || isWifiReady(peerID)
    }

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
            ble?.isConnected == true && hasEstablishedSessionOnBluetooth(peerID) -> ble to wifi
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

    override fun shouldShowEncryptionIcon(peerID: String): Boolean {
        return hasEstablishedSession(peerID)
    }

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

    override fun didReceiveCashu(
        peerID: String,
        type: com.bitchat.android.model.NoisePayloadType,
        body: ByteArray,
        session: com.bitchat.android.noise.AuthenticatedNoiseSession
    ) {
        delegate?.didReceiveCashu(peerID, type, body, session)
    }

    override fun didReceiveCashuBroadcast(peerID: String, cancel: Boolean, payload: ByteArray) {
        delegate?.didReceiveCashuBroadcast(peerID, cancel, payload)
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
        try { ids.addAll(com.bitchat.android.services.AppStateStore.peers.value) } catch (_: Exception) { }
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

    private fun isBleEnabled(): Boolean {
        return try {
            com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().bleEnabled.value
        } catch (_: Exception) {
            try { com.bitchat.android.diagnostics.DebugPreferenceManager.getBleEnabled(true) } catch (_: Exception) { true }
        }
    }

    private fun isBleConnected(peerID: String): Boolean {
        return try { bluetooth.getPeerInfo(peerID)?.isConnected == true } catch (_: Exception) { false }
    }

    private fun isWifiConnected(peerID: String): Boolean {
        return try { wifiService()?.getPeerInfo(peerID)?.isConnected == true } catch (_: Exception) { false }
    }

    private fun isBleReady(peerID: String): Boolean {
        return isBleConnected(peerID) && hasEstablishedSessionOnBluetooth(peerID)
    }

    private fun isWifiReady(peerID: String): Boolean {
        return try {
            val wifi = wifiService()
            wifi?.getPeerInfo(peerID)?.isConnected == true && wifi.hasEstablishedSession(peerID)
        } catch (_: Exception) {
            false
        }
    }

    private fun hasEstablishedSessionOnBluetooth(peerID: String): Boolean {
        return try { bluetooth.hasEstablishedSession(peerID) } catch (_: Exception) { false }
    }
}

/**
 * Reconciles peer state across BLE and Wi-Fi Aware when both transports know the same peer.
 *
 * [primary] keeps ownership of static/Noise-authenticated capabilities and connection preference.
 * When [secondary] is connected and holds a verified announcement proving the exact same Noise
 * and Ed25519 keys, fresher dynamic bridge/gateway state (GATEWAY | BRIDGE bits and TLV 0x06
 * rendezvous cell) is folded into the returned [PeerInfo] so neither transport silently hides
 * runtime bridge/gateway toggles.
 */
internal fun mergeTransportPeerInfo(primary: PeerInfo?, secondary: PeerInfo?): PeerInfo? {
    if (primary == null) return secondary
    if (secondary == null || !secondary.isConnected || !secondary.hasVerifiedAnnouncement) {
        return primary
    }
    val primaryNoise = primary.noisePublicKey
    val secondaryNoise = secondary.noisePublicKey
    val primarySigning = primary.signingPublicKey
    val secondarySigning = secondary.signingPublicKey
    val sameVerifiedIdentity =
        primaryNoise != null && secondaryNoise != null && primaryNoise.contentEquals(secondaryNoise) &&
            primarySigning != null && secondarySigning != null && primarySigning.contentEquals(secondarySigning)
    if (!sameVerifiedIdentity) return primary

    // Primary only has Noise PEER_STATE so far, while secondary already verified a matching ANNOUNCE.
    if (!primary.hasVerifiedAnnouncement) {
        val primaryCaps = primary.capabilities
        val secondaryCaps = secondary.capabilities
        val mergedCaps = when {
            primaryCaps == null && secondaryCaps == null -> null
            else -> (primaryCaps ?: PeerCapabilities.NONE)
                .withDynamicRuntimeFrom(secondaryCaps)
        }
        return primary.copy(
            nickname = if (primary.isVerifiedNickname) primary.nickname else secondary.nickname,
            isVerifiedNickname = primary.isVerifiedNickname || secondary.isVerifiedNickname,
            capabilities = mergedCaps,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementNoisePublicKey = secondary.verifiedAnnouncementNoisePublicKey?.copyOf(),
            bridgeGeohash = secondary.bridgeGeohash,
            verifiedAnnouncementAtMs = secondary.verifiedAnnouncementAtMs
        )
    }

    // Both transports have verified announcements for the same identity: prefer the fresher
    // announcement's dynamic runtime bridge/gateway bits and rendezvous cell (supports both ON and OFF).
    if (secondary.verifiedAnnouncementAtMs > primary.verifiedAnnouncementAtMs) {
        val primaryCaps = primary.capabilities
        val secondaryCaps = secondary.capabilities
        val mergedCaps = when {
            primaryCaps == null && secondaryCaps == null -> null
            else -> (primaryCaps ?: PeerCapabilities.NONE)
                .replacingDynamicRuntimeFrom(secondaryCaps)
        }
        return primary.copy(
            capabilities = mergedCaps,
            bridgeGeohash = secondary.bridgeGeohash,
            verifiedAnnouncementAtMs = secondary.verifiedAnnouncementAtMs
        )
    }

    // Equal/unset timestamps (e.g. legacy callers): preserve dynamic runtime bits and cell if primary lacks them.
    if (primary.verifiedAnnouncementAtMs == 0L && secondary.verifiedAnnouncementAtMs == 0L) {
        val primaryCaps = primary.capabilities
        val mergedCaps = primaryCaps?.withDynamicRuntimeFrom(secondary.capabilities)
            ?: secondary.capabilities
        val mergedCell = primary.bridgeGeohash ?: secondary.bridgeGeohash
        if (mergedCaps != primaryCaps || mergedCell != primary.bridgeGeohash) {
            return primary.copy(
                capabilities = mergedCaps,
                bridgeGeohash = mergedCell
            )
        }
    }

    return primary
}
