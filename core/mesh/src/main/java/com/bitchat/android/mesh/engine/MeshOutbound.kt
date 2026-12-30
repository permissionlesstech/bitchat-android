package com.bitchat.android.mesh.engine

import android.content.Context
import android.util.Log
import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.BridgeOutboundPolicy
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.MeshCrewBeacons
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.RetryingControlPacketSender
import com.bitchat.android.mesh.SecurityManager
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Sends what the user and the app originate: messages, files, receipts and group traffic. */
internal class MeshOutbound(
    private val context: Context,
    private val scope: CoroutineScope,
    private val myPeerID: String,
    private val maxTtl: UByte,
    private val encryptionService: EncryptionService,
    private val securityManager: SecurityManager,
    private val packets: MeshPacketFactory,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    private val handshakes: MeshHandshakes,
    private val nickname: () -> String?,
    private val recordForGossip: (BitchatPacket) -> Unit,
    private val isTerminated: () -> Boolean,
    /** True when somebody else delivers the receipt, as for geohash conversations. */
    private val interceptReadReceipt: (messageID: String, recipientPeerID: String) -> Boolean,
    private val onReadReceiptSent: (messageID: String) -> Unit
) {
    private val readReceipts = RetryingControlPacketSender(scope)

    fun publicMessage(content: String, channel: String?, timestampMs: Long) {
        if (content.isEmpty()) return
        val policyAtSend = if (channel == null) {
            MeshBridgeTraffic.handler?.captureOutboundPolicy() ?: BridgeOutboundPolicy.DENIED
        } else {
            BridgeOutboundPolicy.DENIED
        }
        scope.launch {
            val packet = signer.sign(
                packets.broadcast(
                    MessageType.MESSAGE,
                    content.toByteArray(Charsets.UTF_8),
                    timestampMs = timestampMs
                )
            )
            dispatcher.broadcast(RoutedPacket(packet))
            recordForGossip(packet)
            if (policyAtSend == BridgeOutboundPolicy.ALLOWED && !isTerminated()) {
                MeshBridgeTraffic.handler?.onOutgoingPublicMeshMessage(
                    content = content,
                    senderPeerID = myPeerID,
                    timestampMs = timestampMs,
                    nickname = nickname(),
                    policyAtSend = policyAtSend
                )
            }
        }
    }

    fun publicFile(file: BitchatFilePacket) {
        try {
            val payload = file.encode() ?: run {
                Log.e(TAG, "Failed to encode public file")
                return
            }
            scope.launch {
                // Files need version 2 for its 4-byte payload length.
                val packet = signer.sign(packets.broadcast(MessageType.FILE_TRANSFER, payload, version = 2u))
                // The hash of the payload identifies the transfer to whoever shows its progress.
                dispatcher.broadcast(RoutedPacket(packet, transferId = MeshPacketUtils.sha256Hex(payload)))
                recordForGossip(packet)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Sending a public file failed (size=${file.fileSize}): ${e.message}", e)
        }
    }

    /** Without a Noise session this starts a handshake instead; the caller queues and retries. */
    fun privateMessage(content: String, recipientPeerID: String, messageID: String?) {
        if (content.isEmpty() || recipientPeerID.isEmpty()) return
        scope.launch {
            if (!encryptionService.hasEstablishedSession(recipientPeerID)) {
                handshakes.initiate(recipientPeerID)
                return@launch
            }
            try {
                val message = PrivateMessagePacket(
                    messageID = messageID ?: UUID.randomUUID().toString(),
                    content = content
                ).encode() ?: run {
                    Log.e(TAG, "Failed to encode private message")
                    return@launch
                }
                sendEncrypted(NoisePayload(NoisePayloadType.PRIVATE_MESSAGE, message), recipientPeerID)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to encrypt private message for $recipientPeerID: ${e.message}")
            }
        }
    }

    fun readReceipt(messageID: String, recipientPeerID: String) {
        scope.launch {
            if (isTerminated()) return@launch
            if (interceptReadReceipt(messageID, recipientPeerID)) return@launch
            try {
                val packet = encryptedPacket(
                    NoisePayload(NoisePayloadType.READ_RECEIPT, messageID.toByteArray(Charsets.UTF_8)),
                    recipientPeerID
                )
                readReceipts.enqueue(
                    key = "$recipientPeerID:$messageID",
                    sendAttempt = { attempt ->
                        val accepted = dispatcher.broadcastAndReport(RoutedPacket(packet))
                        Log.d(
                            TAG,
                            "Read receipt attempt $attempt accepted=$accepted " +
                                "peer=${recipientPeerID.take(8)} message=${messageID.take(8)}"
                        )
                        accepted
                    },
                    onComplete = { accepted ->
                        if (accepted && !isTerminated()) {
                            try {
                                SeenMessageStore.getInstance(context.applicationContext)
                                    .markReadReceiptSent(messageID)
                            } catch (_: Exception) { }
                            onReadReceiptSent(messageID)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send read receipt to $recipientPeerID: ${e.message}")
            }
        }
    }

    fun noisePayload(type: NoisePayloadType, data: ByteArray, recipientPeerID: String) {
        scope.launch {
            try {
                sendEncrypted(NoisePayload(type, data), recipientPeerID)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send $type to $recipientPeerID: ${e.message}")
            }
        }
    }

    /**
     * Sends this peer's capabilities and signing key inside [session]. False when the session
     * moved on or the packet could not be signed.
     */
    fun authenticatedPeerState(
        peerID: String,
        state: AuthenticatedPeerState,
        session: AuthenticatedNoiseSession
    ): Boolean {
        val ciphertext = securityManager.encryptForPeer(
            NoisePayload(NoisePayloadType.PEER_STATE, state.encode()).encode(),
            peerID,
            session
        ) ?: return false
        val packet = signer.sign(
            packets.addressed(
                MessageType.NOISE_ENCRYPTED,
                peerID,
                ciphertext,
                version = MeshPacketFactory.versionFor(ciphertext)
            )
        )
        if (packet.signature?.size != ED25519_SIGNATURE_SIZE) return false
        dispatcher.broadcast(RoutedPacket(packet))
        return true
    }

    /**
     * The outer packet is unsigned on purpose: the Ed25519 signature inside the ciphertext
     * proves the author.
     */
    fun groupMessage(payload: ByteArray, recordForGossip: Boolean) {
        if (payload.isEmpty()) return
        scope.launch {
            val packet = packets.broadcast(
                MessageType.GROUP_MESSAGE,
                payload,
                version = MeshPacketFactory.versionFor(payload)
            )
            dispatcher.broadcast(RoutedPacket(packet))
            if (recordForGossip) recordForGossip(packet)
        }
    }

    /** Unsigned and without our ID, so that only the crew can tell whose it is. */
    fun crewBeacon(payload: ByteArray, senderID: ByteArray) {
        val packet = MeshCrewBeacons.createPacket(payload, senderID, System.currentTimeMillis())
        scope.launch { dispatcher.broadcast(RoutedPacket(packet)) }
    }

    /** See [com.bitchat.android.mesh.MeshService.sendBoardPayload]. */
    fun boardPayload(payload: ByteArray): Boolean {
        val packet = signer.sign(
            MeshBoardTraffic.createPacket(payload, MeshPacketUtils.hexStringToByteArray(myPeerID), maxTtl)
        )
        if (!MeshBoardTraffic.receive(packet, System.currentTimeMillis())) return false
        scope.launch { dispatcher.broadcast(RoutedPacket(packet)) }
        return true
    }

    /**
     * Sends a `NOSTR_CARRIER` packet to one gateway or bridge, or to everyone when
     * [recipientPeerID] is null. The outer packet is unsigned on purpose: the Schnorr signature
     * of the Nostr event inside proves the author.
     */
    fun nostrCarrier(payload: ByteArray, recipientPeerID: String?): Boolean {
        if (payload.isEmpty()) return false
        if (recipientPeerID != null &&
            runCatching { MeshPacketUtils.hexStringToByteArray(recipientPeerID) }.isFailure
        ) {
            return false
        }
        scope.launch {
            val version = MeshPacketFactory.versionFor(payload)
            val packet = if (recipientPeerID == null) {
                packets.broadcast(MessageType.NOSTR_CARRIER, payload, version)
            } else {
                packets.addressed(MessageType.NOSTR_CARRIER, recipientPeerID, payload, version)
            }
            dispatcher.broadcast(RoutedPacket(packet))
        }
        return true
    }

    private fun sendEncrypted(payload: NoisePayload, recipientPeerID: String) {
        dispatcher.broadcast(RoutedPacket(encryptedPacket(payload, recipientPeerID)))
    }

    private fun encryptedPacket(payload: NoisePayload, recipientPeerID: String): BitchatPacket {
        val ciphertext = encryptionService.encrypt(payload.encode(), recipientPeerID)
        return signer.sign(packets.addressed(MessageType.NOISE_ENCRYPTED, recipientPeerID, ciphertext))
    }

    private companion object {
        const val TAG = "MeshOutbound"
        const val ED25519_SIGNATURE_SIZE = 64
    }
}
