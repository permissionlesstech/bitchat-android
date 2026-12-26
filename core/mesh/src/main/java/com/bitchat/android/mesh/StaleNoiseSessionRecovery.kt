package com.bitchat.android.mesh

import android.util.Log
import com.bitchat.android.mesh.incoming.MessageHandlerDelegate
import com.bitchat.android.protocol.BitchatPacket
import java.util.concurrent.ConcurrentHashMap

/** Notices Noise sessions that no longer decrypt and replaces them with a new handshake. */
internal class StaleNoiseSessionRecovery(
    private val myPeerID: String,
    private val currentDelegate: () -> MessageHandlerDelegate?
) {
    private val delegate: MessageHandlerDelegate? get() = currentDelegate()

    // Consecutive decrypt failures per verified peer; repeated failures mean the established
    // session is stale (peer re-handshaked elsewhere).
    private val consecutiveDecryptFailures = ConcurrentHashMap<String, Int>()

    fun onDecrypted(peerID: String) {
        consecutiveDecryptFailures.remove(peerID)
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
    fun onDecryptFailed(peerID: String, packet: BitchatPacket) {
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

    private companion object {
        const val TAG = "MessageHandler"
        const val MAX_CONSECUTIVE_DECRYPT_FAILURES = 3
    }
}
