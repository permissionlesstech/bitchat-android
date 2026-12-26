package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.BlockedSenders
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.services.NicknameProvider
import com.bitchat.android.sync.GossipArchiveRestoreCoordinator
import com.bitchat.android.sync.GossipMessageArchive
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The phone's gossip manager, which all its transports share. It keeps public messages on disk
 * and admits them again only after checking who signed them.
 */
internal fun createPhoneGossipManager(
    context: Context,
    myPeerID: String,
    scope: CoroutineScope,
    encryptionService: EncryptionService,
    peers: MeshGossipSource.Peers,
    screenNickname: () -> String?
): GossipSyncManager {
    val powerProfile = PowerManager.getInstance(context).profile
    return GossipSyncManager(
        myPeerID = myPeerID,
        scope = scope,
        configProvider = DebugGossipConfig,
        hasPeersProvider = {
            peers.peerManager.getActivePeerCount() > 0 || AppStateStore.directPeers.value.isNotEmpty()
        },
        syncIntervalProvider = { GossipSyncManager.recommendedSyncIntervalMs(powerProfile.value) },
        syncIntervalFlow = powerProfile
            .map { GossipSyncManager.recommendedSyncIntervalMs(it) }
            .distinctUntilChanged(),
        archive = GossipMessageArchive(context),
        archiveRestoreHandler = GossipArchiveRestoreCoordinator(
            myPeerID = myPeerID,
            peerManager = peers.peerManager,
            localSigningPublicKeyProvider = { encryptionService.getSigningPublicKey() },
            localNicknameProvider = {
                AppStateStore.nickname.value.ifBlank {
                    try {
                        NicknameProvider.getNickname(context, myPeerID)
                    } catch (_: Exception) {
                        screenNickname() ?: myPeerID
                    }
                }
            },
            verifyEd25519 = encryptionService::verifyEd25519Signature,
            authenticatedSigningKeyProvider = peers.authenticatedSigningKey,
            blockedFingerprintsProvider = {
                BlockedSenders.fingerprints(context)
            }
        ),
        boardPacketsProvider = { MeshBoardTraffic.store?.syncCandidates().orEmpty() }
    )
}

/** Gossip limits that the debug screen can change. */
private object DebugGossipConfig : GossipSyncManager.ConfigProvider {
    override fun seenCapacity(): Int =
        try { DebugPreferenceManager.getSeenPacketCapacity(500) } catch (_: Exception) { 500 }

    override fun gcsMaxBytes(): Int =
        try { DebugPreferenceManager.getGcsMaxFilterBytes(400) } catch (_: Exception) { 400 }

    override fun gcsTargetFpr(): Double =
        try { DebugPreferenceManager.getGcsFprPercent(1.0) / 100.0 } catch (_: Exception) { 0.01 }
}
