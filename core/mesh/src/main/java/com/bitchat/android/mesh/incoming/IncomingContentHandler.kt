package com.bitchat.android.mesh.incoming

import android.content.Context
import android.util.Log
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import java.util.Date
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** Turns MESSAGE and FILE_TRANSFER packets sent outside a Noise session into chat messages. */
internal class IncomingContentHandler(
    private val myPeerID: String,
    private val appContext: Context,
    private val currentDelegate: () -> MessageHandlerDelegate?,
    private val clockMs: () -> Long
) {
    private val delegate: MessageHandlerDelegate? get() = currentDelegate()

    fun handle(routed: RoutedPacket): Boolean {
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
     * Handle broadcast message with freshness and verification enforcement
     */
    private fun handleBroadcastMessage(routed: RoutedPacket): Boolean {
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
            val isFileTransfer = MessageType.fromValue(packet.type) == MessageType.FILE_TRANSFER
            val file = BitchatFilePacket.decode(packet.payload)
            if (file != null) {

                val savedPath = FileUtils.saveIncomingFile(appContext, file)
                val message = BitchatMessage(
                    id = PacketIdUtil.computeIdHex(packet).uppercase(),
                    sender = senderDisplayName,
                    content = savedPath,
                    type = FileUtils.messageTypeForMime(file.mimeType),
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
    private fun handlePrivateMessage(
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
                !NoisePeerIdentity.matchesClaimedPeerID(peerID, noisePublicKey)
            ) {
                Log.w(TAG, "Dropping directed FILE_TRANSFER without bound Noise key for ${peerID.take(8)}")
                return false
            }
            if (activeDelegate.isPrivateMediaPinned(noisePublicKey)) {
                Log.w(TAG, "Dropping directed raw FILE_TRANSFER from HSTS-pinned peer ${peerID.take(8)}")
                return false
            }

            val file = BitchatFilePacket.decode(packet.payload)
            if (file == null) {
                Log.w(TAG, "FILE_TRANSFER decode failed (private) from ${peerID.take(8)} payloadSize=${packet.payload.size}")
                return false
            }

            val savedPath = FileUtils.saveIncomingFile(appContext, file)
            val message = BitchatMessage(
                id = UUID.randomUUID().toString().uppercase(),
                sender = activeDelegate.getPeerNickname(peerID) ?: "unknown",
                content = savedPath,
                type = FileUtils.messageTypeForMime(file.mimeType),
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

    private companion object {
        const val TAG = "MessageHandler"
    }
}
