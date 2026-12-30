package com.bitchat.android.services.routing

import android.content.Context
import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.dm.NostrTransport
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.protocol.NostrIdentityBridge

/**
 * Sends what never enters the outbox: receipts, favorite notifications, and messages that are to go
 * over the internet only.
 */
internal class UnqueuedSender(
    private val context: Context,
    private val nostr: NostrTransport,
    private val reachability: PeerReachability,
    private val currentMesh: () -> MeshService
) {
    private val mesh: MeshService get() = currentMesh()

    fun canReachOverInternet(peerID: String): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (GeohashConversationRegistry.get(peerID) != null ||
            GeohashConversationRegistry.get(conversationID) != null
        ) {
            return false
        }
        if (NostrRouteResolver.isStandardNip17PlaintextPeer(peerID, conversationID)) return false
        return NostrRouteResolver.hasNostrRoute(conversationID)
    }

    /** Sends through Nostr even if the mesh is available. Returns false if there is no such route. */
    fun sendOverInternet(
        content: String,
        toPeerID: String,
        recipientNickname: String,
        messageID: String
    ): Boolean {
        if (!canReachOverInternet(toPeerID)) return false
        val nostrTarget = ContactDirectory.resolve(toPeerID).noiseKeyHex ?: toPeerID
        nostr.sendPrivateMessage(content, nostrTarget, recipientNickname, messageID)
        return true
    }

    fun sendReadReceipt(receipt: ReadReceipt, toPeerID: String) {
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        if (sourceGeohash != null) {
            val recipientHex = GeohashAliasRegistry.get(toPeerID) ?: return
            val geoIdentity = runCatching { NostrIdentityBridge.deriveIdentity(sourceGeohash, context) }.getOrNull()
                ?: return
            nostr.sendReadReceiptGeohash(receipt.originalMessageID, recipientHex, geoIdentity)
            return
        }

        val resolution = ContactDirectory.resolve(toPeerID)
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        val nostrTarget = resolution.noiseKeyHex ?: toPeerID
        if (meshTarget != null && reachability.isReady(mesh, meshTarget)) {
            Log.d(TAG, "Routing READ via mesh to ${meshTarget.take(8)}… id=${receipt.originalMessageID.take(8)}…")
            mesh.sendReadReceipt(receipt.originalMessageID, meshTarget, mesh.getPeerNicknames()[meshTarget] ?: mesh.myPeerID)
        } else if (!NostrRouteResolver.isStandardNip17PlaintextPeer(toPeerID, resolution.conversationID)) {
            Log.d(TAG, "Routing READ via Nostr to ${toPeerID.take(8)}… id=${receipt.originalMessageID.take(8)}…")
            nostr.sendReadReceipt(receipt, nostrTarget)
        }
    }

    fun sendDeliveryAck(messageID: String, toPeerID: String) {
        // Mesh delivery ACKs are sent by the receiver automatically.
        // Only route via Nostr when mesh path isn't available or when this is a geohash DM.
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        if (sourceGeohash != null) {
            val recipientHex = GeohashAliasRegistry.get(toPeerID) ?: return
            val geoIdentity = runCatching { NostrIdentityBridge.deriveIdentity(sourceGeohash, context) }.getOrNull()
                ?: return
            nostr.sendDeliveryAckGeohash(messageID, recipientHex, geoIdentity)
            return
        }
        val resolution = ContactDirectory.resolve(toPeerID)
        if (NostrRouteResolver.isStandardNip17PlaintextPeer(toPeerID, resolution.conversationID)) return
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        if (!(meshTarget != null && (mesh.getPeerInfo(meshTarget)?.isConnected == true) && mesh.hasEstablishedSession(meshTarget))) {
            nostr.sendDeliveryAck(messageID, resolution.noiseKeyHex ?: toPeerID)
        }
    }

    fun sendFavoriteNotification(
        toPeerID: String,
        isFavorite: Boolean,
        recipientNpubHint: String? = null,
        customFavoritePayload: String? = null
    ) {
        val resolution = ContactDirectory.resolve(toPeerID)
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        if (meshTarget != null && mesh.getPeerInfo(meshTarget)?.isConnected == true && mesh.hasEstablishedSession(meshTarget)) {
            val myNpub = try { NostrIdentityBridge.getCurrentNostrIdentity(context)?.npub } catch (_: Exception) { null }
            val nickname = mesh.getPeerNicknames()[meshTarget] ?: meshTarget
            val content = FriendInviteSupport.meshFavoriteControl(context, mesh, meshTarget, isFavorite, myNpub)
            mesh.sendPrivateMessage(content, meshTarget, nickname, null)
        } else {
            nostr.sendFavoriteNotification(
                to = resolution.noiseKeyHex ?: toPeerID,
                isFavorite = isFavorite,
                customFavoritePayload = customFavoritePayload,
                recipientNpubHint = recipientNpubHint
            )
        }
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
