package com.bitchat.android.mesh

import com.bitchat.android.mesh.peer.DirectLinkAnnouncementPolicy
import com.bitchat.android.noise.NoiseSessionError

/**
 * Coordinates direct-link Noise authentication proofs and reconnect revalidation for a BLE mesh
 * service. Extracted from [BluetoothMeshService] so link-proof timing, cooldown reservation and
 * release, and disconnect/reset/removal wiring are directly unit-tested.
 */
class NoiseDirectLinkCoordinator(
    private val linkAuth: NoiseLinkAuthState = NoiseLinkAuthState(),
    private val isLinkCurrent: (relayAddress: String, linkID: String) -> Boolean,
    private val getObservedPeer: (relayAddress: String, linkID: String) -> String?,
    private val hasEstablishedSession: (peerID: String) -> Boolean,
    private val canInitiateHandshake: (peerID: String) -> Boolean,
    private val initiateReconnectHandshake: (peerID: String) -> ByteArray?,
    private val abandonReconnectHandshake: (peerID: String, message1: ByteArray) -> Unit,
    private val initiateFreshHandshake: (peerID: String) -> Unit,
    private val sendHandshake: (peerID: String, message: ByteArray) -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onRevalidateLog: (peerID: String) -> Unit = {},
    private val onRevalidateError: (peerID: String, error: Exception) -> Unit = { _, _ -> }
) {
    private fun isCurrentPeerLink(linkID: String, relayAddress: String, peerID: String): Boolean =
        isLinkCurrent(relayAddress, linkID) && getObservedPeer(relayAddress, linkID) == peerID

    private fun canMarkAuthenticatedLink(linkID: String, relayAddress: String, peerID: String): Boolean {
        if (!isLinkCurrent(relayAddress, linkID)) return false
        val observedPeer = getObservedPeer(relayAddress, linkID)
        return observedPeer == null || observedPeer == peerID
    }

    /**
     * Record the exact direct link a handshake completed on while that link is still current and
     * not observed for a different peer (allowing completion before the remote peer's delayed
     * ANNOUNCE arrives on a fresh GATT connection). Always retires link proofs belonging to the
     * replaced session generation.
     */
    fun onKeyExchangeCompleted(peerID: String, relayAddress: String?, linkID: String?) {
        linkAuth.retirePeerProofs(peerID)
        if (relayAddress == null || linkID == null) return
        if (!canMarkAuthenticatedLink(linkID, relayAddress, peerID)) return
        linkAuth.markAuthenticated(linkID, relayAddress, peerID)
    }

    /**
     * Revalidate a cached peer-level session when a verified direct ANNOUNCE arrives on a link
     * that no current handshake proof covers. Bounded to one committed attempt per link per
     * cooldown interval; skipped, deferred, or unsent attempts release the reservation.
     */
    fun onDirectAnnounce(observation: DirectLinkAnnouncementPolicy.Observation) {
        val peerID = observation.peerID
        val reservation = linkAuth.reserveRevalidation(
            linkID = observation.ingressLinkID,
            peerID = peerID,
            hasEstablishedSession = hasEstablishedSession(peerID),
            nowMs = nowMs(),
            isCurrentPeerLink = ::isCurrentPeerLink
        ) ?: return
        onRevalidateLog(peerID)
        val handshakeData = try {
            initiateReconnectHandshake(peerID)
        } catch (_: NoiseSessionError.SessionNotEstablished) {
            linkAuth.releaseRevalidation(reservation)
            if (canInitiateHandshake(peerID)) {
                initiateFreshHandshake(peerID)
            }
            return
        } catch (e: Exception) {
            linkAuth.releaseRevalidation(reservation)
            onRevalidateError(peerID, e)
            return
        }
        if (handshakeData == null) {
            linkAuth.releaseRevalidation(reservation)
            return
        }
        // The established session keeps working while the replacement runs, so its link proofs stay
        // valid until the replacement completes and [onKeyExchangeCompleted] retires them.
        if (!sendHandshake(peerID, handshakeData)) {
            abandonReconnectHandshake(peerID, handshakeData)
            linkAuth.releaseRevalidation(reservation)
        }
    }

    fun onLinkDisconnected(linkID: String) {
        linkAuth.retireLink(linkID)
    }

    fun onSessionRemoved(peerID: String) {
        linkAuth.retirePeerProofs(peerID)
    }

    fun onPeerRemoved(peerID: String) {
        linkAuth.retireLinks(peerID)
    }

    fun clearAll() {
        linkAuth.removeAll()
    }
}
