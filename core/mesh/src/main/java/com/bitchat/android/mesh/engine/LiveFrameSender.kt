package com.bitchat.android.mesh.engine

import android.util.Log
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.AppConstants
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Live voice and live video share one best-effort, drop-when-full send queue. */
internal class LiveFrameSender(
    scope: CoroutineScope,
    private val encryptionService: EncryptionService,
    private val packets: MeshPacketFactory,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    private val directPeers: DirectPeers,
    private val maxTtl: UByte
) {
    private class Frame(val recipientPeerID: String?, val payload: ByteArray, val isVideo: Boolean) {
        val broadcastType get() = if (isVideo) MessageType.VIDEO_FRAME else MessageType.VOICE_FRAME
        val noiseType get() = if (isVideo) NoisePayloadType.VIDEO_FRAME else NoisePayloadType.VOICE_FRAME
    }

    private val queue = Channel<Frame>(capacity = 512)
    private val depth = AtomicInteger(0)

    /** Frames waiting to be sent. */
    val backlog: Int get() = depth.get().coerceAtLeast(0)

    init {
        scope.launch {
            for (frame in queue) {
                depth.decrementAndGet()
                dispatch(frame)
            }
        }
    }

    /** Queues a frame for one peer, or for everyone when [recipientPeerID] is null. */
    fun send(recipientPeerID: String?, payload: ByteArray, isVideo: Boolean) {
        if (payload.isEmpty()) return
        if (queue.trySend(Frame(recipientPeerID, payload.copyOf(), isVideo)).isSuccess) {
            depth.incrementAndGet()
        }
    }

    private fun dispatch(frame: Frame) {
        try {
            val ttl = if (frame.isVideo) AppConstants.LIVE_VIDEO_TTL_HOPS else maxTtl
            val recipientPeerID = frame.recipientPeerID
            if (recipientPeerID == null) {
                val packet = packets.broadcast(frame.broadcastType, frame.payload, ttl = ttl)
                dispatcher.broadcast(RoutedPacket(signer.sign(packet), liveMedia = true))
                return
            }
            if (!encryptionService.hasEstablishedSession(recipientPeerID)) return
            val ciphertext = encryptionService.encrypt(
                NoisePayload(frame.noiseType, frame.payload).encode(),
                recipientPeerID
            )
            // Noise already authenticates private live media, so the outer signature is left out.
            val packet = packets.addressed(MessageType.NOISE_ENCRYPTED, recipientPeerID, ciphertext, ttl = ttl)
            val routed = RoutedPacket(packet, liveMedia = true)
            if (directPeers.isLinked(recipientPeerID)) {
                dispatcher.broadcastOnThisTransport(routed)
            } else {
                dispatcher.broadcast(routed)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Live frame send failed: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "LiveFrameSender"
    }
}
