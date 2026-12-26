package com.bitchat.android.mesh.engine

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.MeshDelegate
import com.bitchat.android.mesh.MeshHooks
import com.bitchat.android.mesh.SecurityManagerDelegate
import com.bitchat.android.mesh.peer.AuthenticatedPeerStateCoordinator
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.mesh.peer.PeerManagerDelegate
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Peers coming, going and proving who they are. */
internal class MeshPeerEvents(
    private val transportID: String,
    private val scope: CoroutineScope,
    private val peerManager: PeerManager,
    private val encryptionService: EncryptionService,
    private val peerState: () -> AuthenticatedPeerStateCoordinator,
    private val gossip: () -> GossipSyncManager,
    private val directPeers: DirectPeers,
    private val announcer: MeshAnnouncer,
    private val handshakes: MeshHandshakes,
    private val hooks: MeshHooks,
    private val delegate: () -> MeshDelegate?,
    private val showsPeers: () -> Boolean
) : PeerManagerDelegate, SecurityManagerDelegate {

    override fun onPeerListUpdated(peerIDs: List<String>) {
        val shown = if (showsPeers()) peerIDs else emptyList()
        try { AppStateStore.setTransportPeers(transportID, shown) } catch (_: Exception) { }
        announcer.publishDirectPeers()
        try { hooks.onPeerListUpdated?.invoke(shown) } catch (_: Exception) { }
        delegate()?.didUpdatePeerList(shown)
    }

    override fun onPeerRemoved(peerID: String) {
        hooks.onPeerRemoved?.invoke(peerID)
        val refresh = directPeers.forget(peerID)
        peerState().clear(peerID)
        try { gossip().removeAnnouncementForPeer(peerID) } catch (_: Exception) { }
        try { encryptionService.removePeer(peerID) } catch (_: Exception) { }
        if (refresh) {
            try { peerManager.refreshPeerList() } catch (_: Exception) { }
        }
    }

    override fun onKeyExchangeCompleted(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        authenticatedSessionToken: ByteArray,
        directRelayAddress: String?,
        ingressLinkID: String?
    ) {
        peerState().onSessionAuthenticated(peerID, authenticatedRemoteStaticKey, authenticatedSessionToken)
        hooks.onKeyExchangeCompleted?.invoke(peerID, directRelayAddress, ingressLinkID)
        scope.launch {
            delay(ANNOUNCE_AFTER_HANDSHAKE_MS)
            announcer.announceTo(peerID)
        }
    }

    override fun sendHandshakeResponse(peerID: String, response: ByteArray) =
        handshakes.respond(peerID, response)

    override fun getPeerInfo(peerID: String): PeerInfo? = peerManager.getPeerInfo(peerID)

    override fun getHistoricalPeerInfo(peerID: String): PeerInfo? =
        peerManager.getHistoricalPeerInfo(peerID)

    override fun onHistoricalPeerMessageVerified(peerID: String) {
        peerManager.promoteHistoricalPeer(peerID)
    }

    override fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? =
        peerState().persistedSigningKeyFor(noisePublicKey)

    private companion object {
        const val ANNOUNCE_AFTER_HANDSHAKE_MS = 100L
    }
}
