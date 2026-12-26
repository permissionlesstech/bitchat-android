package com.bitchat.android.mesh.engine

import android.util.Log
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.NoiseHandshakeRecoveryDispatcher
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.NoiseHandshakeRecoveryRequest
import com.bitchat.android.protocol.MessageType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Starts, answers and retries Noise handshakes. */
internal class MeshHandshakes(
    private val scope: CoroutineScope,
    private val encryptionService: EncryptionService,
    private val packets: MeshPacketFactory,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    private val directPeers: DirectPeers,
    isPeerReachable: (peerID: String) -> Boolean,
    /** Start on the calling thread instead of in [scope]. */
    private val startInline: Boolean
) {
    private val recovery = NoiseHandshakeRecoveryDispatcher(
        isPeerReachable = isPeerReachable,
        prepare = encryptionService::prepareHandshakeRecovery,
        cancel = encryptionService::cancelHandshakeRecovery,
        sendHandshake = { peerID, message -> send(peerID, message) }
    )

    fun initiate(peerID: String) {
        if (startInline) start(peerID) else scope.launch { start(peerID) }
    }

    /** False when no transport took the handshake. */
    fun send(peerID: String, message: ByteArray): Boolean =
        dispatcher.broadcast(handshakePacket(peerID, message))

    fun respond(peerID: String, response: ByteArray) {
        val routed = handshakePacket(peerID, response)
        if (directPeers.isLinked(peerID)) {
            dispatcher.broadcastOnThisTransport(routed)
        } else {
            dispatcher.broadcast(routed)
        }
    }

    /** Retries a handshake that timed out, off the session manager's sweep thread. */
    fun recover(request: NoiseHandshakeRecoveryRequest) {
        scope.launch { recovery.handle(request) }
    }

    private fun start(peerID: String) {
        try {
            // A timeout owns one automatic retry, as on iOS.
            val message = encryptionService.initiateHandshake(peerID, retryOnTimeout = true)
            if (message == null) {
                Log.w(TAG, "No Noise handshake to send to $peerID")
                return
            }
            send(peerID, message)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initiate Noise handshake with $peerID: ${e.message}")
        }
    }

    private fun handshakePacket(peerID: String, message: ByteArray) =
        RoutedPacket(signer.sign(packets.addressed(MessageType.NOISE_HANDSHAKE, peerID, message)))

    private companion object {
        const val TAG = "MeshHandshakes"
    }
}
