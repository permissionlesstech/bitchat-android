package com.bitchat.android.mesh.engine

import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.PreparedPrivateMediaTransfer
import com.bitchat.android.mesh.PrivateMediaBuildOutcome
import com.bitchat.android.mesh.PrivateMediaEncryptionResult
import com.bitchat.android.mesh.PrivateMediaPreparation
import com.bitchat.android.mesh.PrivateMediaSecurityController
import com.bitchat.android.mesh.PrivateMediaTransferPreparer
import com.bitchat.android.mesh.peer.AuthenticatedPeerStateCoordinator
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoiseSessionError

/** Encrypts and signs files for one peer, and holds them until the caller commits. */
internal class PrivateMediaSender(
    myPeerID: String,
    maxTtl: UByte,
    private val encryptionService: EncryptionService,
    private val peerState: () -> AuthenticatedPeerStateCoordinator,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    fragmentManager: FragmentManager,
    private val canSend: () -> Boolean
) {
    private val security by lazy {
        PrivateMediaSecurityController(
            authenticatedSessionProvider = encryptionService::getAuthenticatedSession,
            peerStateStatusProvider = peerState()::status,
            isPrivateMediaPinned = peerState()::isPrivateMediaPinned
        )
    }

    private val preparer by lazy {
        PrivateMediaTransferPreparer(
            senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
            ttl = maxTtl,
            policyProvider = security::sendPolicy,
            encrypt = ::encrypt,
            finalizeRoutedAndSigned = signer::signOrNull,
            fragment = fragmentManager::createFragments
        )
    }

    fun prepare(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation {
        val outcome = preparer.prepare(
            recipientPeerID = recipientPeerID,
            recipientID = MeshPacketUtils.hexStringToByteArray(recipientPeerID),
            file = file,
            allowLegacyFallback = allowLegacyFallback
        )
        return when (outcome) {
            is PrivateMediaBuildOutcome.RequiresLegacyConsent ->
                PrivateMediaPreparation.RequiresLegacyConsent(outcome.warning)
            PrivateMediaBuildOutcome.NeedsHandshake -> PrivateMediaPreparation.NeedsHandshake
            PrivateMediaBuildOutcome.AwaitingPeerState -> PrivateMediaPreparation.AwaitingPeerState
            is PrivateMediaBuildOutcome.Rejected ->
                PrivateMediaPreparation.Rejected(outcome.reason, outcome.cause)
            is PrivateMediaBuildOutcome.Ready -> {
                val built = outcome.built
                val routed = RoutedPacket(
                    packet = built.packet,
                    transferId = transferId,
                    preparedPackets = built.fragments
                )
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(transferId, built.wireMode, built.messageID) {
                        canSend() && dispatcher.broadcast(routed)
                    }
                )
            }
        }
    }

    private fun encrypt(
        plaintext: ByteArray,
        peerID: String,
        session: AuthenticatedNoiseSession
    ): PrivateMediaEncryptionResult = try {
        PrivateMediaEncryptionResult.Success(
            encryptionService.encryptForSession(plaintext, peerID, session)
        )
    } catch (_: NoiseSessionError.SessionGenerationChanged) {
        PrivateMediaEncryptionResult.GenerationChanged
    } catch (_: NoiseSessionError.SessionNotFound) {
        PrivateMediaEncryptionResult.GenerationChanged
    } catch (_: NoiseSessionError.SessionNotEstablished) {
        PrivateMediaEncryptionResult.GenerationChanged
    } catch (_: Exception) {
        PrivateMediaEncryptionResult.Failed
    }
}
