package com.bitchat.android.mesh

import android.util.Log
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.features.voice.VoiceBurstPacket
import kotlinx.coroutines.*
import java.util.*

sealed class AnnounceHandlingResult {
    data class Accepted(val isFirst: Boolean) : AnnounceHandlingResult()
    object HistoricalAccepted : AnnounceHandlingResult()
    object Rejected : AnnounceHandlingResult()
}

/**
 * Handles processing of different message types
 * Extracted from BluetoothMeshService for better separation of concerns
 */
class MessageHandler(private val myPeerID: String, private val appContext: android.content.Context) {
    
    companion object {
        private const val TAG = "MessageHandler"
        private const val ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS = 10 * 60 * 1000L
        private const val MAX_CONSECUTIVE_DECRYPT_FAILURES = 3
    }

    // Delegate for callbacks
    var delegate: MessageHandlerDelegate? = null

    // Reference to PacketProcessor for recursive packet handling
    var packetProcessor: PacketProcessor? = null

    // Injectable wall clock for deterministic freshness tests
    var clockMs: () -> Long = { System.currentTimeMillis() }

    // Coroutines
    private val handlerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Consecutive decrypt failures per verified peer; repeated failures mean the established
    // session is stale (peer re-handshaked elsewhere).
    private val consecutiveDecryptFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * Handle Noise encrypted transport message - SIMPLIFIED iOS-compatible version
     * Uses NoisePayloadType system exactly like iOS SimplifiedBluetoothService
     *
     * Returns false when the payload could not be decrypted, so callers can treat the
     * packet as not liveness-proving (no lastSeen refresh, no relay).
     */
    suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"

        // Skip our own messages
        if (peerID == myPeerID) return true

        // Check if this message is for us
        val recipientID = packet.recipientID?.toHexString()
        if (recipientID != myPeerID) {
            return true
        }

        try {
            // Decrypt the message using the Noise service
            val decryption = delegate?.decryptFromPeer(packet.payload, peerID)
            if (decryption == null) {
                Log.w(TAG, "Failed to decrypt Noise message from $peerID - may need handshake")
                registerDecryptFailure(peerID, packet)
                return false
            }
            consecutiveDecryptFailures.remove(peerID)
            val decryptedData = decryption.plaintext

            if (decryptedData.isEmpty()) {
                Log.w(TAG, "Decrypted data is empty from $peerID")
                return true
            }

            val noisePayload = com.bitchat.android.model.NoisePayload.decode(decryptedData)
            if (noisePayload == null) {
                Log.w(TAG, "Failed to parse NoisePayload from $peerID")
                return true
            }
            
            when (noisePayload.type) {
                com.bitchat.android.model.NoisePayloadType.PRIVATE_MESSAGE -> {
                    // Decode TLV private message exactly like iOS
                    val privateMessage = com.bitchat.android.model.PrivateMessagePacket.decode(noisePayload.data)
                    if (privateMessage != null) {
                        // Handle favorite/unfavorite notifications embedded as PMs
                        val pmContent = privateMessage.content
                        if (FavoriteControlMessage.parse(pmContent) != null) {
                            handleFavoriteNotificationFromMesh(pmContent, peerID)
                            // Acknowledge delivery for UX parity
                            sendDeliveryAck(privateMessage.messageID, peerID)
                            return true
                        }
                        
                        // Create BitchatMessage - preserve source packet timestamp
                        val type = com.bitchat.android.model.RemoteMediaReference
                            .messageTypeOf(privateMessage.content)
                        val message = BitchatMessage(
                            id = privateMessage.messageID,
                            sender = delegate?.getPeerNickname(peerID) ?: "Unknown",
                            content = privateMessage.content,
                            type = type,
                            timestamp = java.util.Date(packet.timestamp.toLong()),
                            isRelay = false,
                            originalSender = null,
                            isPrivate = true,
                            recipientNickname = delegate?.getMyNickname(),
                            senderPeerID = peerID,
                            mentions = null,
                            // A reference keeps its shared ID once the content becomes a local path.
                            wireMessageID = privateMessage.messageID
                                .takeIf { type != com.bitchat.android.model.BitchatMessageType.Message }
                        )
                        
                        // Notify delegate
                        delegate?.onMessageReceived(message)
                        
                        // Send delivery ACK exactly like iOS
                        sendDeliveryAck(privateMessage.messageID, peerID)
                    }
                }
                
                com.bitchat.android.model.NoisePayloadType.FILE_TRANSFER -> {
                    // Handle encrypted file transfer. Photos and voice notes get the ID the sender
                    // derives too (as on iOS); anything else a unique one.
                    val file = com.bitchat.android.model.BitchatFilePacket.decode(noisePayload.data)
                    if (file != null) {
                        Log.d(TAG, "Encrypted file from $peerID: ${file.fileSize} bytes")
                        val sharedId = privateMediaMessageID(
                            wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                            senderPeerID = peerID,
                            recipientPeerID = myPeerID,
                            fileName = file.fileName
                        )
                        if (sharedId != null && delegate?.hasMessage(sharedId) == true) {
                            // A resend of something already here: confirm it again, keep one copy.
                            sendDeliveryAck(sharedId, peerID)
                            return true
                        }
                        val uniqueMsgId = sharedId ?: java.util.UUID.randomUUID().toString().uppercase()
                        val savedPath = com.bitchat.android.features.file.FileUtils.saveIncomingFile(appContext, file)
                        val message = BitchatMessage(
                            id = uniqueMsgId,
                            sender = delegate?.getPeerNickname(peerID) ?: "Unknown",
                            content = savedPath,
                            type = com.bitchat.android.features.file.FileUtils.messageTypeForMime(file.mimeType),
                            timestamp = java.util.Date(packet.timestamp.toLong()),
                            isRelay = false,
                            isPrivate = true,
                            recipientNickname = delegate?.getMyNickname(),
                            senderPeerID = peerID
                        )

                        if (!LiveVoiceManager.getInstance(appContext).absorbFinalizedVoiceNote(message) &&
                            LiveVideoIngress.sink?.absorbFinalizedVideo(message) != true
                        ) {
                            delegate?.onMessageReceived(message)
                        }

                        // Send delivery ACK with generated message ID
                        sendDeliveryAck(uniqueMsgId, peerID)
                    } else {
                        Log.w(TAG, "Failed to decode encrypted file transfer from $peerID")
                    }
                }

                com.bitchat.android.model.NoisePayloadType.VOICE_FRAME -> {
                    return handlePrivateVoiceFrame(
                        peerID = peerID,
                        remoteStaticKey = decryption.authenticatedSession.remoteStaticKey,
                        payload = noisePayload.data,
                        timestampMs = packet.timestamp.toLong()
                    )
                }

                com.bitchat.android.model.NoisePayloadType.VIDEO_FRAME -> {
                    // Without a registered player (Wear OS) the frame is accepted and dropped.
                    return LiveVideoIngress.sink?.handleFrame(
                        peerID = peerID,
                        nickname = delegate?.getPeerNickname(peerID) ?: peerID,
                        isPrivate = true,
                        payload = noisePayload.data,
                        timestampMs = packet.timestamp.toLong()
                    ) ?: true
                }

                com.bitchat.android.model.NoisePayloadType.PEER_STATE -> {
                    val authenticatedState = AuthenticatedPeerState.decode(noisePayload.data)
                    if (authenticatedState == null) {
                        Log.w(TAG, "Dropping malformed authenticated peer state from ${peerID.take(8)}")
                    } else {
                        delegate?.onAuthenticatedPeerStateReceived(
                            peerID,
                            authenticatedState,
                            decryption.authenticatedSession
                        )
                    }
                }
                
                com.bitchat.android.model.NoisePayloadType.DELIVERED -> {
                    // Handle delivery ACK exactly like iOS
                    val messageID = String(noisePayload.data, Charsets.UTF_8)
                    Log.d(TAG, "Delivery ACK from $peerID for $messageID")
                    
                    // Simplified: Call delegate with messageID and peerID directly
                    delegate?.onDeliveryAckReceived(messageID, peerID)
                }
                
                com.bitchat.android.model.NoisePayloadType.READ_RECEIPT -> {
                    // Handle read receipt exactly like iOS
                    val messageID = String(noisePayload.data, Charsets.UTF_8)
                    Log.d(TAG, "Read receipt from $peerID for $messageID")
                    
                    // Simplified: Call delegate with messageID and peerID directly
                    delegate?.onReadReceiptReceived(messageID, peerID)
                }
                com.bitchat.android.model.NoisePayloadType.VERIFY_CHALLENGE -> {
                    delegate?.onVerifyChallengeReceived(peerID, noisePayload.data, packet.timestamp.toLong())
                }
                com.bitchat.android.model.NoisePayloadType.VERIFY_RESPONSE -> {
                    delegate?.onVerifyResponseReceived(peerID, noisePayload.data, packet.timestamp.toLong())
                }
                com.bitchat.android.model.NoisePayloadType.CASHU_OFFER,
                com.bitchat.android.model.NoisePayloadType.CASHU_TOKEN,
                com.bitchat.android.model.NoisePayloadType.CASHU_RECEIPT,
                com.bitchat.android.model.NoisePayloadType.CASHU_SELECT,
                com.bitchat.android.model.NoisePayloadType.CASHU_VERIFY -> {
                    delegate?.onCashuReceived(peerID, noisePayload.type, noisePayload.data, decryption.authenticatedSession)
                }
                com.bitchat.android.model.NoisePayloadType.GROUP_INVITE -> {
                    delegate?.onGroupInviteReceived(
                        peerID,
                        decryption.authenticatedSession.remoteStaticKey.copyOf(),
                        noisePayload.data
                    )
                }
                com.bitchat.android.model.NoisePayloadType.GROUP_KEY_UPDATE -> {
                    delegate?.onGroupKeyUpdateReceived(
                        peerID,
                        decryption.authenticatedSession.remoteStaticKey.copyOf(),
                        noisePayload.data
                    )
                }
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Error processing Noise encrypted message from $peerID: ${e.message}")
        }
        return true
    }

    /**
     * Handle a decrypt failure from a verified peer. Only packets from verified peers — and with
     * a valid Ed25519 signature whenever one is attached — may mutate Noise session state, so
     * unauthenticated or spoofed NOISE_ENCRYPTED frames cannot allocate handshakes or reset an
     * established session. Relayed/bridged frames (TTL < max) are also ignored when another local
     * transport already holds an established Noise session with [peerID].
     *
     * Without a session, the peer still holds one we lost, for example after a restart or a
     * handshake whose reply never arrived. Start a handshake, as iOS does; the session manager
     * ignores the request while one is already in progress.
     *
     * With an established session, repeated failures mean our keys are stale, so destroy the
     * session and start a fresh handshake; the peer's side will finish via the responder-candidate
     * path and evict its own stale session.
     */
    private fun registerDecryptFailure(peerID: String, packet: BitchatPacket) {
        if (peerID == "unknown" || peerID == myPeerID) return
        val peerInfo = delegate?.getPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) return
        val signature = packet.signature
        if (signature != null) {
            val signingPublicKey = peerInfo.signingPublicKey ?: return
            val signingData = packet.toBinaryDataForSigning() ?: return
            if (delegate?.verifyEd25519Signature(signature, signingData, signingPublicKey) != true) {
                Log.w(TAG, "Ignoring decrypt failure from $peerID with invalid packet signature")
                return
            }
        }
        if (packet.ttl < com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS &&
            delegate?.hasOtherTransportNoiseSession(peerID) == true
        ) {
            return
        }
        if (delegate?.hasNoiseSession(peerID) != true) {
            try { delegate?.initiateNoiseHandshake(peerID) } catch (e: Exception) {
                Log.w(TAG, "Failed to initiate handshake with $peerID: ${e.message}")
            }
            return
        }
        val failures = (consecutiveDecryptFailures[peerID] ?: 0) + 1
        if (failures >= MAX_CONSECUTIVE_DECRYPT_FAILURES) {
            consecutiveDecryptFailures.remove(peerID)
            Log.w(TAG, "Noise session with $peerID stale after $failures decrypt failures; resetting and re-handshaking")
            try { delegate?.removeNoiseSession(peerID) } catch (e: Exception) {
                Log.w(TAG, "Failed to reset Noise session for $peerID: ${e.message}")
            }
            try { delegate?.initiateNoiseHandshake(peerID) } catch (e: Exception) {
                Log.w(TAG, "Failed to re-initiate handshake with $peerID: ${e.message}")
            }
        } else {
            consecutiveDecryptFailures[peerID] = failures
        }
    }

    /** Returns false for packets that must be neither stored, relayed nor counted as liveness. */
    fun handleGroupMessage(
        routed: RoutedPacket,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val packet = routed.packet
        if (!GroupMessagePacketPolicy.isAcceptable(packet, nowMs)) return false
        delegate?.onGroupMessageReceived(packet.payload, packet.timestamp.toLong())
        return true
    }
    
    /**
     * Send delivery ACK for a received private message - exactly like iOS
     */
    private suspend fun sendDeliveryAck(messageID: String, senderPeerID: String) {
        try {
            // Create ACK payload: [type byte] + [message ID] - exactly like iOS
            val ackPayload = com.bitchat.android.model.NoisePayload(
                type = com.bitchat.android.model.NoisePayloadType.DELIVERED,
                data = messageID.toByteArray(Charsets.UTF_8)
            )
            
            // Encrypt the payload
            val encryptedPayload = delegate?.encryptForPeer(ackPayload.encode(), senderPeerID)
            if (encryptedPayload == null) {
                Log.w(TAG, "Failed to encrypt delivery ACK for $senderPeerID")
                return
            }
            
            // Create NOISE_ENCRYPTED packet exactly like iOS
                val packet = BitchatPacket(
                    version = 1u,
                    type = MessageType.NOISE_ENCRYPTED.value,
                    senderID = hexStringToByteArray(myPeerID),
                    recipientID = hexStringToByteArray(senderPeerID),
                    timestamp = System.currentTimeMillis().toULong(),
                    payload = encryptedPayload,
                    signature = null,
                    ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS // Same TTL as iOS messageTTL
                )
            
            delegate?.sendPacket(packet)
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send delivery ACK to $senderPeerID: ${e.message}")
        }
    }
    
    /**
     * Handle announce message with TLV decoding and signature verification - exactly like iOS
     */
    suspend fun handleAnnounce(routed: RoutedPacket): Boolean {
        return (handleAnnounceWithResult(routed) as? AnnounceHandlingResult.Accepted)?.isFirst ?: false
    }

    suspend fun handleAnnounceWithResult(routed: RoutedPacket): AnnounceHandlingResult {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"

        if (peerID == myPeerID) return AnnounceHandlingResult.Rejected

        // Peers use wall-clock packet timestamps; tolerate moderate device clock skew
        // during identity learning, or later signed messages cannot be verified.
        // Local sync responses (TTL = 0) may also carry historical key-bearing announcements
        // older than STALE_PEER_TIMEOUT_MS (up to 6 hours) so departed senders' public messages
        // can be verified without marking those peers online.
        if (packet.timestamp > Long.MAX_VALUE.toULong()) {
            return AnnounceHandlingResult.Rejected
        }
        val now = clockMs()
        val packetTs = packet.timestamp.toLong()
        val ageMs = now - packetTs
        val isHistoricalSyncAnnounce =
            packet.ttl == com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS &&
                ageMs > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS &&
                ageMs <= AnnouncementIdentityValidator.HISTORICAL_MAX_AGE_MS
        if (!isHistoricalSyncAnnounce) {
            val clockSkewMs = kotlin.math.abs(ageMs)
            if (clockSkewMs > ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS) {
                Log.w(TAG, "Ignoring ANNOUNCE from ${peerID.take(8)} with excessive clock skew (${clockSkewMs}ms > ${ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS}ms)")
                return AnnounceHandlingResult.Rejected
            }
        }
        
        val cached = packet.cachedVerifiedAnnouncement
        val announcement = if (
            cached != null &&
            cached.peerID == peerID &&
            cached.payloadRef === packet.payload &&
            cached.signatureRef === packet.signature &&
            cached.senderIDRef === packet.senderID &&
            cached.announcement is com.bitchat.android.model.IdentityAnnouncement
        ) {
            cached.announcement
        } else {
            AnnouncementIdentityValidator.verify(
                packet = packet,
                claimedPeerID = peerID,
                nowMs = now,
                allowHistorical = isHistoricalSyncAnnounce
            ) { signature, data, key ->
                delegate?.verifyEd25519Signature(signature, data, key) ?: false
            }
        }
        if (announcement == null) {
            Log.w(TAG, "Rejecting malformed, unbound, or invalidly signed ANNOUNCE from ${peerID.take(8)}")
            return AnnounceHandlingResult.Rejected
        }

        val persistedSigningKey = delegate?.getAuthenticatedSigningKey(announcement.noisePublicKey)
        if (persistedSigningKey != null &&
            !persistedSigningKey.contentEquals(announcement.signingPublicKey)
        ) {
            Log.w(TAG, "Rejecting ANNOUNCE Ed key that conflicts with authenticated peer state")
            return AnnounceHandlingResult.Rejected
        }
        val matchesAuthenticatedSigningKey = persistedSigningKey != null &&
            persistedSigningKey.contentEquals(announcement.signingPublicKey)

        var verified = true

        // Check for existing peer with different noise public key
        // If existing peer has a different noise public key, do not consider this verified
        val existingPeer = delegate?.getPeerInfo(peerID)
            ?: delegate?.getHistoricalPeerInfo(peerID)
        
        if (existingPeer != null && existingPeer.noisePublicKey != null && !existingPeer.noisePublicKey!!.contentEquals(announcement.noisePublicKey)) {
            Log.w(TAG, "Announce key mismatch for ${peerID.take(8)} - keeping unverified")
            verified = false
        }

        if (
            !matchesAuthenticatedSigningKey &&
            existingPeer?.signingPublicKey != null &&
            !existingPeer.signingPublicKey!!.contentEquals(announcement.signingPublicKey)
        ) {
            Log.w(
                TAG,
                "Rejecting signing-key replacement for ${peerID.take(8)} without authenticated peer-state proof"
            )
            verified = false
        }

        // Require verified announce; ignore otherwise (no backward compatibility)
        if (!verified) {
            return AnnounceHandlingResult.Rejected
        }
        
        // Extract nickname and public keys from TLV data
        val nickname = PeerNickname.orAnonymous(announcement.nickname, peerID)
        val noisePublicKey = announcement.noisePublicKey
        val signingPublicKey = announcement.signingPublicKey

        if (isHistoricalSyncAnnounce) {
            val recorded = delegate?.recordHistoricalPeerFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = nickname,
                noisePublicKey = noisePublicKey,
                signingPublicKey = signingPublicKey,
                announcedAtMs = packetTs,
                forceReplace = matchesAuthenticatedSigningKey
            ) ?: false
            if (!recorded) {
                return AnnounceHandlingResult.Rejected
            }
            Log.d(TAG, "Recorded historical signing key from sync announce for $peerID ($nickname)")
            return AnnounceHandlingResult.HistoricalAccepted
        }
        
        // Update peer info with verification status through new method
        val isFirstAnnounce = delegate?.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = nickname,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingPublicKey,
            isVerified = true,
            capabilities = announcement.capabilities,
            bridgeGeohash = announcement.bridgeGeohash,
            announcementAtMs = packetTs
        ) ?: false

        try {
            MeshBridgeTraffic.handler?.onVerifiedAnnouncement(peerID, announcement)
        } catch (_: Exception) { }

        // Update mesh graph from gossip neighbors (only if TLV present)
        try {
            val neighborsOrNull = com.bitchat.android.services.meshgraph.GossipTLV.decodeNeighborsFromAnnouncementPayload(packet.payload)
            com.bitchat.android.services.meshgraph.MeshGraphService.getInstance()
                .updateFromAnnouncement(peerID, nickname, neighborsOrNull, packet.timestamp)
        } catch (_: Exception) { }

        Log.d(TAG, "Verified announce from $peerID ($nickname)")
        return AnnounceHandlingResult.Accepted(isFirstAnnounce)
    }
    
    /** Validates and dispatches a `NOSTR_CARRIER` (0x28) payload to the bridge/gateway runtime. */
    suspend fun handleNostrCarrier(routed: RoutedPacket, directedToUs: Boolean): Boolean {
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return false
        val handler = MeshBridgeTraffic.handler
        // Builds without bridge/gateway (e.g. Wear OS) still relay valid broadcast carriers
        // after strict TLV framing, addressing-mode, and geohash checks.
        if (handler == null) {
            val carrier = com.bitchat.android.model.NostrCarrierPacket.decode(routed.packet.payload)
                ?: return false
            return !directedToUs && !carrier.direction.isDirected && carrier.hasValidGeohash()
        }
        return handler.onNostrCarrier(routed.packet.payload, peerID, directedToUs)
    }

    /**
     * Verifies a directed `NOSTR_CARRIER` (0x28) addressed to another peer before relaying.
     *
     * Phones run full structural, kind, geohash, freshness, tag-matching, and Schnorr signature
     * verification through the bounded runtime queue without depositing or injecting locally.
     * Builds without the Nostr/secp256k1 stack (Wear OS) fail closed on TLV framing, directed
     * addressing mode, and canonical geohash.
     */
    suspend fun handleNostrCarrierForRelay(routed: RoutedPacket): Boolean {
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return false
        val handler = MeshBridgeTraffic.handler
        if (handler == null) {
            val carrier = com.bitchat.android.model.NostrCarrierPacket.decode(routed.packet.payload)
                ?: return false
            return carrier.direction.isDirected && carrier.hasValidGeohash()
        }
        return handler.verifyDirectedNostrCarrierForRelay(routed.packet.payload, peerID)
    }

    /**
     * Handle broadcast or private message.
     * Returns false when the packet was rejected (e.g. stale/future broadcast or unverified sender).
     */
    suspend fun handleMessage(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"
        if (peerID == myPeerID) return false

        val recipientID = packet.recipientID?.takeIf { !it.contentEquals(delegate?.getBroadcastRecipient()) }

        return if (recipientID == null) {
            // BROADCAST MESSAGE
            handleBroadcastMessage(routed)
        } else if (recipientID.toHexString() == myPeerID) {
            // PRIVATE MESSAGE FOR US
            handlePrivateMessage(packet, peerID, delegate?.getPeerInfo(peerID))
        } else {
            true
        }
        // Message relay is now handled by centralized PacketRelayManager
    }

    /**
     * Ingest a push-to-talk frame from a Noise session. One that names a private group is played
     * there and nowhere else: without permission it is dropped, never shown as a direct message.
     */
    private fun handlePrivateVoiceFrame(
        peerID: String,
        remoteStaticKey: ByteArray,
        payload: ByteArray,
        timestampMs: Long
    ): Boolean {
        val groupID = (VoiceBurstPacket.decode(payload) ?: return false).groupID
        if (groupID != null) {
            val route = MeshGroupTraffic.handler?.groupVoiceRoute(remoteStaticKey, groupID)
                ?: return true
            return LiveVoiceManager.getInstance(appContext)
                .handleGroupFrame(peerID, route, payload, timestampMs)
        }
        return LiveVoiceManager.getInstance(appContext).handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            scope = LiveVoiceScope.DIRECT_MESSAGE,
            payload = payload,
            timestampMs = timestampMs
        )
    }

    /** Validate and ingest an ephemeral public push-to-talk frame. */
    fun handlePublicVoiceFrame(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return true
        val recipient = packet.recipientID
        if (recipient != null && !recipient.contentEquals(delegate?.getBroadcastRecipient())) return false
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ageMs = System.currentTimeMillis() - packet.timestamp.toLong()
        if (ageMs !in -30_000L..30_000L) return false
        val peerInfo = delegate?.getPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) return false
        return LiveVoiceManager.getInstance(appContext).handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            scope = LiveVoiceScope.PUBLIC_MESH,
            payload = packet.payload,
            timestampMs = packet.timestamp.toLong()
        )
    }
    
    /** Validate and ingest an ephemeral public live video packet (same rules as live voice). */
    fun handlePublicVideoFrame(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return true
        val recipient = packet.recipientID
        val isBroadcast = recipient == null || recipient.contentEquals(delegate?.getBroadcastRecipient())
        // Media goes to everyone; a viewer's report goes to the streamer and nobody else.
        val isFeedback = com.bitchat.android.features.video.VideoBurstPacket.isFeedback(packet.payload)
        if (isBroadcast == isFeedback) return false
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ageMs = System.currentTimeMillis() - packet.timestamp.toLong()
        if (ageMs !in -30_000L..30_000L) return false
        val peerInfo = delegate?.getPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) return false
        if (isFeedback && recipient?.toHexString() != myPeerID) {
            // Someone else's report passing through: relay it if it is well formed, never read it.
            return com.bitchat.android.features.video.VideoBurstPacket.decode(packet.payload) != null
        }
        val sink = LiveVideoIngress.sink
            // No local player: relay only structurally valid packets.
            ?: return com.bitchat.android.features.video.VideoBurstPacket.decode(packet.payload) != null
        return sink.handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            isPrivate = false,
            payload = packet.payload,
            timestampMs = packet.timestamp.toLong()
        )
    }

    /**
     * Handle broadcast message with freshness and verification enforcement
     */
    private suspend fun handleBroadcastMessage(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"

        // Enforce 6h MESSAGE / 15m FILE_TRANSFER broadcast age bounds with 2-minute future skew
        if (!BroadcastPacketPolicy.isFreshBroadcast(packet, clockMs())) {
            Log.w(TAG, "Dropping stale or future-dated broadcast packet type=${packet.type} from ${peerID.take(8)}")
            return false
        }
        
        // Enforce: only accept public messages from verified peers we know (live or historical 6h)
        val peerInfo = delegate?.getPeerInfo(peerID)
            ?: delegate?.getHistoricalPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) {
            Log.w(TAG, "Dropping public message from unverified peer ${peerID.take(8)}")
            return false
        }
        val senderDisplayName = delegate?.getPeerNickname(peerID)
            ?: peerInfo.nickname.takeIf { it.isNotBlank() }
            ?: "unknown"
        
        try {
            // Try file packet first (voice, image, etc.) and log outcome for FILE_TRANSFER
            val isFileTransfer = com.bitchat.android.protocol.MessageType.fromValue(packet.type) == com.bitchat.android.protocol.MessageType.FILE_TRANSFER
            val file = com.bitchat.android.model.BitchatFilePacket.decode(packet.payload)
            if (file != null) {

                val savedPath = com.bitchat.android.features.file.FileUtils.saveIncomingFile(appContext, file)
                val message = BitchatMessage(
                    id = PacketIdUtil.computeIdHex(packet).uppercase(),
                    sender = senderDisplayName,
                    content = savedPath,
                    type = com.bitchat.android.features.file.FileUtils.messageTypeForMime(file.mimeType),
                    senderPeerID = peerID,
                    timestamp = Date(packet.timestamp.toLong())
                )
                if (!LiveVoiceManager.getInstance(appContext).absorbFinalizedVoiceNote(message) &&
                    LiveVideoIngress.sink?.absorbFinalizedVideo(message) != true
                ) {
                    delegate?.onMessageReceived(message)
                }
                return true
            } else if (isFileTransfer) {
                Log.w(TAG, "FILE_TRANSFER decode failed (broadcast) from ${peerID.take(8)}")
            }

            // Fallback: plain text
            val content = String(packet.payload, Charsets.UTF_8)
            val message = BitchatMessage(
                id = PacketIdUtil.computeIdHex(packet).uppercase(),
                sender = senderDisplayName,
                content = content,
                senderPeerID = peerID,
                timestamp = Date(packet.timestamp.toLong())
            )
            delegate?.onMessageReceived(message)
            try {
                MeshBridgeTraffic.handler?.onAuthenticatedRadioMessage(
                    com.bitchat.android.model.MeshMessageIdentity.stableID(
                        peerID,
                        packet.timestamp.toLong(),
                        content
                    )
                )
            } catch (_: Exception) { }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process broadcast message: ${e.message}")
            return false
        }
    }
    
    /**
     * Handle legacy unencrypted directed private media addressed to us.
     *
     * Only signed, fresh `FILE_TRANSFER` (`0x22`) packets from unpinned peers are accepted during
     * the pre-0x20 migration window. Directed `MESSAGE` (`0x02`) packets and malformed file
     * payloads are rejected fail-closed so they cannot bypass HSTS pins or enter `#mesh`.
     */
    private suspend fun handlePrivateMessage(
        packet: BitchatPacket,
        peerID: String,
        peerInfo: PeerInfo?
    ): Boolean {
        return try {
            val activeDelegate = delegate ?: return false
            val isFileTransfer = MessageType.fromValue(packet.type) == MessageType.FILE_TRANSFER
            if (!isFileTransfer) {
                Log.w(TAG, "Dropping unencrypted directed packet type=${packet.type} from ${peerID.take(8)}")
                return false
            }
            if (packet.timestamp > Long.MAX_VALUE.toULong()) {
                Log.w(TAG, "Dropping invalid-timestamp directed FILE_TRANSFER from ${peerID.take(8)}")
                return false
            }
            val nowMs = clockMs()
            val packetTs = packet.timestamp.toLong()
            if (packetTs < nowMs - BroadcastPacketPolicy.SHORT_PACKET_MAX_AGE_MS ||
                packetTs > nowMs + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS
            ) {
                Log.w(TAG, "Dropping stale or future-dated directed FILE_TRANSFER from ${peerID.take(8)}")
                return false
            }
            val signatureIsValid = packet.signature != null &&
                activeDelegate.verifySignature(packet, peerID)
            if (!signatureIsValid) {
                Log.w(TAG, "Unsigned or invalid signed private file from $peerID")
                return false
            }
            val noisePublicKey = peerInfo?.noisePublicKey
            if (noisePublicKey == null ||
                !com.bitchat.android.noise.NoisePeerIdentity.matchesClaimedPeerID(peerID, noisePublicKey)
            ) {
                Log.w(TAG, "Dropping directed FILE_TRANSFER without bound Noise key for ${peerID.take(8)}")
                return false
            }
            if (activeDelegate.isPrivateMediaPinned(noisePublicKey)) {
                Log.w(TAG, "Dropping directed raw FILE_TRANSFER from HSTS-pinned peer ${peerID.take(8)}")
                return false
            }

            val file = com.bitchat.android.model.BitchatFilePacket.decode(packet.payload)
            if (file == null) {
                Log.w(TAG, "FILE_TRANSFER decode failed (private) from ${peerID.take(8)} payloadSize=${packet.payload.size}")
                return false
            }

            val savedPath = com.bitchat.android.features.file.FileUtils.saveIncomingFile(appContext, file)
            val message = BitchatMessage(
                id = java.util.UUID.randomUUID().toString().uppercase(),
                sender = activeDelegate.getPeerNickname(peerID) ?: "unknown",
                content = savedPath,
                type = com.bitchat.android.features.file.FileUtils.messageTypeForMime(file.mimeType),
                senderPeerID = peerID,
                timestamp = Date(packetTs),
                isPrivate = true,
                recipientNickname = activeDelegate.getMyNickname()
            )
            Log.d(TAG, "Saved incoming file to $savedPath")
            if (!LiveVoiceManager.getInstance(appContext).absorbFinalizedVoiceNote(message) &&
                LiveVideoIngress.sink?.absorbFinalizedVideo(message) != true
            ) {
                activeDelegate.onMessageReceived(message)
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process private message from $peerID: ${e.message}")
            false
        }
    }

    
    
    /**
     * Handle leave message
     */
    suspend fun handleLeave(routed: RoutedPacket) {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"
        val content = String(packet.payload, Charsets.UTF_8)
        
        if (content.startsWith("#")) {
            // Channel leave
            delegate?.onChannelLeave(content, peerID)
        } else {
            // Peer disconnect
            delegate?.removePeer(peerID)
        }
        
        // Leave message relay is now handled by centralized PacketRelayManager
    }
    
    /**
     * Get debug information
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("=== Message Handler Debug Info ===")
            appendLine("Handler Scope Active: ${handlerScope.isActive}")
            appendLine("My Peer ID: $myPeerID")
        }
    }
    
    /**
     * Convert hex string peer ID to binary data (8 bytes) - same as iOS implementation
     */
    private fun hexStringToByteArray(hexString: String): ByteArray {
        val result = ByteArray(8) { 0 } // Initialize with zeros, exactly 8 bytes
        var tempID = hexString
        var index = 0
        
        while (tempID.length >= 2 && index < 8) {
            val hexByte = tempID.substring(0, 2)
            val byte = hexByte.toIntOrNull(16)?.toByte()
            if (byte != null) {
                result[index] = byte
            }
            tempID = tempID.substring(2)
            index++
        }
        
        return result
    }

    /**
     * Shutdown the handler
     */
    fun shutdown() {
        handlerScope.cancel()
    }

    /**
     * Handle favorite/unfavorite notification received over mesh as a private message.
     * Content format: "[FAVORITED]:npub..." or "[UNFAVORITED]:npub..."
     */
    private fun handleFavoriteNotificationFromMesh(content: String, fromPeerID: String) {
        try {
            val control = FavoriteControlMessage.parse(content) ?: return

            val peerInfo = delegate?.getPeerInfo(fromPeerID)
            val noiseKey = peerInfo?.noisePublicKey
            if (noiseKey != null) {
                val favorites = com.bitchat.android.favorites.FavoritesPersistenceService.shared
                val validNpub = control.npub?.takeIf { candidateNpub ->
                    val isSigned = FavoriteControlMessage.hasSignedIdentityBundle(content)
                    if (isSigned && !FavoriteControlMessage.verifyAcceptanceBundle(content, noiseKey)) {
                        return@takeIf false
                    }
                    val candidateHex = com.bitchat.android.services.ContactIdentityResolver.nostrPubkeyHex(candidateNpub)
                        ?: return@takeIf false
                    val existingOwner = favorites.findNoiseKey(candidateNpub)
                    if (existingOwner != null && !existingOwner.contentEquals(noiseKey)) {
                        return@takeIf false
                    }
                    // The session and the signature together prove the pair. What is stored may come
                    // from somebody who claimed this Noise key over Nostr before we met its owner.
                    if (isSigned) return@takeIf true
                    val storedForPeer = favorites.findNostrPubkey(noiseKey)
                        ?.let { com.bitchat.android.services.ContactIdentityResolver.nostrPubkeyHex(it) }
                    storedForPeer == null || storedForPeer == candidateHex
                }
                // The session proves who favorited us, so that counts even if their npub does not.
                val changed = favorites.updatePeerFavoritedUs(noiseKey, control.isFavorite)
                if (validNpub != null) {
                    favorites.updateNostrPublicKey(noiseKey, validNpub)
                    favorites.updateNostrPublicKeyForPeerID(fromPeerID, validNpub)
                }
                // A repeated control (e.g. re-sent on reconnect) changes nothing worth announcing.
                if (!changed) return

                val rel = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
                val notice = delegate?.favoriteNotice(control, peerInfo.nickname, weFavoriteThem = rel?.isFavorite == true)
                    ?: return
                val sys = com.bitchat.android.model.BitchatMessage.appNotice(notice)
                delegate?.onMessageReceived(sys)

                // Mirror the notice into the private conversation so it's visible while chatting
                try {
                    val conversationID = com.bitchat.android.services.ContactDirectory
                        .canonicalConversationId(fromPeerID)
                    val sysPrivate = com.bitchat.android.model.BitchatMessage.appNotice(
                        content = notice,
                        isPrivate = true,
                        senderPeerID = conversationID
                    )
                    delegate?.onMessageReceived(sysPrivate)
                    if (control.isFavorite) {
                        delegate?.onPeerFavoritedUs(
                            conversationID = conversationID,
                            senderNickname = peerInfo.nickname,
                            isMutual = rel?.isFavorite == true
                        )
                    }
                } catch (_: Exception) {
                    // Best-effort; public notice already delivered
                }
            }
        } catch (_: Exception) {
            // Best-effort; ignore errors
        }
    }
}

/**
 * Delegate interface for message handler callbacks
 */
interface MessageHandlerDelegate {
    // Peer management
    fun addOrUpdatePeer(peerID: String, nickname: String): Boolean
    fun removePeer(peerID: String)
    fun getPeerNickname(peerID: String): String?
    fun getNetworkSize(): Int
    fun getMyNickname(): String?
    fun getPeerInfo(peerID: String): PeerInfo?
    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = null
    fun recordHistoricalPeerFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        announcedAtMs: Long,
        forceReplace: Boolean = false
    ): Boolean = false
    fun updatePeerInfoFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean,
        capabilities: com.bitchat.android.model.PeerCapabilities? = null,
        bridgeGeohash: String? = null,
        announcementAtMs: Long = System.currentTimeMillis()
    ): Boolean
    
    // Packet operations
    fun sendPacket(packet: BitchatPacket)
    fun relayPacket(routed: RoutedPacket)
    fun getBroadcastRecipient(): ByteArray
    
    // Cryptographic operations
    fun verifySignature(packet: BitchatPacket, peerID: String): Boolean
    fun encryptForPeer(data: ByteArray, recipientPeerID: String): ByteArray?
    fun decryptFromPeer(
        encryptedData: ByteArray,
        senderPeerID: String
    ): com.bitchat.android.noise.NoiseDecryptionResult?
    fun verifyEd25519Signature(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean
    fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? = null
    fun isPrivateMediaPinned(noisePublicKey: ByteArray): Boolean
    
    // Noise protocol operations
    fun hasNoiseSession(peerID: String): Boolean
    fun hasOtherTransportNoiseSession(peerID: String): Boolean = false
    fun initiateNoiseHandshake(peerID: String)
    fun removeNoiseSession(peerID: String) {}
    fun onAuthenticatedPeerStateReceived(
        peerID: String,
        state: AuthenticatedPeerState,
        authenticatedSession: com.bitchat.android.noise.AuthenticatedNoiseSession
    ) {}
    
    // Message operations
    fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String?

    /** Whether a message with this ID has already been received or sent here. */
    fun hasMessage(messageID: String): Boolean

    // Callbacks
    fun onMessageReceived(message: BitchatMessage)
    fun onChannelLeave(channel: String, fromPeer: String)
    fun onDeliveryAckReceived(messageID: String, peerID: String)
    fun onReadReceiptReceived(messageID: String, peerID: String)
    fun onVerifyChallengeReceived(peerID: String, payload: ByteArray, timestampMs: Long)
    fun onVerifyResponseReceived(peerID: String, payload: ByteArray, timestampMs: Long)
    /** [session] is the Noise session the payload arrived on (remote static key and handshake hash). */
    fun onCashuReceived(
        peerID: String,
        type: com.bitchat.android.model.NoisePayloadType,
        body: ByteArray,
        session: com.bitchat.android.noise.AuthenticatedNoiseSession
    ) {}
    fun onGroupInviteReceived(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        payload: ByteArray
    ) {}
    fun onGroupKeyUpdateReceived(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        payload: ByteArray
    ) {}
    fun onGroupMessageReceived(payload: ByteArray, timestampMs: Long) {}
    fun onPeerFavoritedUs(conversationID: String, senderNickname: String, isMutual: Boolean) {}
    /** The chat line that says [peerName] favorited us, or no longer does. */
    fun favoriteNotice(control: FavoriteControlMessage, peerName: String, weFavoriteThem: Boolean): String =
        control.notice(peerName, weFavoriteThem)
}
