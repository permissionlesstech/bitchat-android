package com.bitchat.android.mesh.incoming

import android.content.Context
import android.util.Log
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import java.util.Date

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
        val activePeer = delegate?.getPeerInfo(peerID)
        val senderNickname = activePeer?.nickname ?: delegate?.getPeerNickname(peerID)
        if (activePeer != null && senderNickname != null) {
            Log.d(TAG, "Received message from $senderNickname")
            delegate?.updatePeerNickname(peerID, senderNickname)
        }
        
        val recipientID = packet.recipientID?.takeIf { !it.contentEquals(delegate?.getBroadcastRecipient()) }
        
        return if (recipientID == null) {
            // BROADCAST MESSAGE
            handleBroadcastMessage(routed)
        } else if (recipientID.toHexString() == myPeerID) {
            // PRIVATE MESSAGE FOR US
            handlePrivateMessage(packet, peerID)
            true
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
     * Handle (decrypted) private message addressed to us
     */
    private fun handlePrivateMessage(packet: BitchatPacket, peerID: String) {
        try {
            val isFileTransfer = com.bitchat.android.protocol.MessageType.fromValue(packet.type) ==
                com.bitchat.android.protocol.MessageType.FILE_TRANSFER
            val signatureIsValid = packet.signature != null &&
                delegate?.verifySignature(packet, peerID) == true

            // Migration fallback is visible to relays, so sender authenticity
            // is mandatory. Never accept an unsigned directed raw file.
            if (isFileTransfer && !signatureIsValid) {
                Log.w(TAG, "Unsigned or invalid signed private file from $peerID")
                return
            }

            // Preserve prior behavior for other directed packet types: verify
            // a signature whenever one is present.
            if (!isFileTransfer && packet.signature != null && !signatureIsValid) {
                Log.w(TAG, "Invalid signature for private message from $peerID")
                return
            }

            // Try file packet first (voice, image, etc.) and log outcome for FILE_TRANSFER
            val file = com.bitchat.android.model.BitchatFilePacket.decode(packet.payload)
            if (file != null) {

                val savedPath = com.bitchat.android.features.file.FileUtils.saveIncomingFile(appContext, file)
                val message = BitchatMessage(
                    id = java.util.UUID.randomUUID().toString().uppercase(),
                    sender = delegate?.getPeerNickname(peerID) ?: "unknown",
                    content = savedPath,
                    type = com.bitchat.android.features.file.FileUtils.messageTypeForMime(file.mimeType),
                    senderPeerID = peerID,
                    timestamp = Date(packet.timestamp.toLong()),
                    isPrivate = true,
                    recipientNickname = delegate?.getMyNickname()
                )
                Log.d(TAG, "📄 Saved incoming file to $savedPath")
                if (!LiveVoiceManager.getInstance(appContext).absorbFinalizedVoiceNote(message) &&
                    LiveVideoIngress.sink?.absorbFinalizedVideo(message) != true
                ) {
                    delegate?.onMessageReceived(message)
                }
                return
            } else if (isFileTransfer) {
                Log.w(TAG, "⚠️ FILE_TRANSFER decode failed (private) from ${peerID.take(8)} payloadSize=${packet.payload.size}")
            }

            // Fallback: plain text
            val message = BitchatMessage(
                sender = delegate?.getPeerNickname(peerID) ?: "unknown",
                content = String(packet.payload, Charsets.UTF_8),
                senderPeerID = peerID,
                timestamp = Date(packet.timestamp.toLong())
            )
            delegate?.onMessageReceived(message)

        } catch (e: Exception) {
            Log.e(TAG, "Failed to process private message from $peerID: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "MessageHandler"
    }
}
