package com.bitchat.android.mesh

import com.bitchat.android.noise.NoiseHandshakeRecoveryRequest

/**
 * Consumes a handshake recovery request raised after a retry-owning handshake timed out. The
 * single retry is sent only while the peer is still reachable; otherwise the request is
 * cancelled so a departed peer is not handshaken with again.
 */
internal class NoiseHandshakeRecoveryDispatcher(
    private val isPeerReachable: (String) -> Boolean,
    private val prepare: (NoiseHandshakeRecoveryRequest) -> ByteArray?,
    private val cancel: (NoiseHandshakeRecoveryRequest) -> Unit,
    private val sendHandshake: (peerID: String, message: ByteArray) -> Unit
) {
    fun handle(request: NoiseHandshakeRecoveryRequest) {
        if (!isPeerReachable(request.peerID)) {
            cancel(request)
            return
        }
        val message = prepare(request) ?: return
        sendHandshake(request.peerID, message)
    }
}
