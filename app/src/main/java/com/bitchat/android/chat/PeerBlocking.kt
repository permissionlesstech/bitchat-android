package com.bitchat.android.chat

import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.language.AppStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.dm.AccountNostrConversations
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.routing.MessageRouterAccess

/**
 * Blocks people by the fingerprint of their mesh identity, and tells who is blocked by that or by
 * one of the Nostr keys they write with.
 */
internal class PeerBlocking(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val dataManager: DataManager,
    private val strings: AppStrings,
    private val fingerprintManager: PeerFingerprintManager,
    private val routerAccess: MessageRouterAccess
) {
    fun isPeerBlocked(peerID: String): Boolean {
        val fingerprint = resolvePeerFingerprint(peerID)
        if (fingerprint != null && dataManager.isUserBlocked(fingerprint)) {
            return true
        }
        return nostrPubkeysOf(peerID).any { dataManager.isGeohashUserBlocked(it) }
    }

    /** Every Nostr key, in lowercase hex, that [peerID] is known to write with. */
    fun nostrPubkeysOf(peerID: String): Set<String> {
        val resolution = runCatching { ContactDirectory.resolve(peerID) }.getOrNull()
        return buildSet {
            ContactIdentityResolver.nostrPubkeyHex(peerID)?.let { add(it.lowercase()) }
            runCatching { AccountNostrConversations.pubkeyHex(peerID) }.getOrNull()
                ?.let { add(it.lowercase()) }
            resolution?.nostrPubkey?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?.let { add(it.lowercase()) }
            GeohashAliasRegistry.get(peerID)?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?.let { add(it.lowercase()) }
        }
    }

    /** Whether we know an identity of [peerID] that a block could hold on to. */
    fun canBlock(peerID: String): Boolean =
        resolvePeerFingerprint(peerID) != null || nostrPubkeysOf(peerID).isNotEmpty()

    private fun resolvePeerFingerprint(peerID: String): String? {
        return fingerprintManager.getFingerprintForPeer(peerID)
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(
                ContactDirectory.canonicalConversationId(peerID)
            )
            ?: runCatching { ContactDirectory.resolve(peerID).noisePublicKey }.getOrNull()?.let {
                ContactIdentityResolver.fingerprintHex(it)
            }
            ?: ContactDirectory.noiseKeyOfAbsentPeer(peerID)?.let(ContactIdentityResolver::fingerprintHex)
            ?: if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                ContactIdentityResolver.bytesFromHex(peerID)?.let {
                    ContactIdentityResolver.fingerprintHex(it)
                }
            } else {
                null
            }
    }

    /** Set [announces] to false where the screen itself shows that the person is blocked. */
    fun blockPeer(peerID: String, meshService: MeshService, announces: Boolean = true): Boolean {
        val fingerprint = resolvePeerFingerprint(peerID)
        if (fingerprint != null) {
            dataManager.addBlockedUser(fingerprint)
            messageManager.removeBlockedPublicMessages()
            runCatching { routerAccess.current?.cancelOutboxFor(peerID) }
            runCatching {
                val gossip = com.bitchat.android.service.MeshServiceHolder.sharedGossipSyncManager
                gossip?.removePublicMessagesFrom(peerID)
                val resolvedMeshPeerID = ContactDirectory.resolve(peerID).meshPeerID
                if (resolvedMeshPeerID != null && !resolvedMeshPeerID.equals(peerID, ignoreCase = true)) {
                    gossip?.removePublicMessagesFrom(resolvedMeshPeerID)
                }
                if (fingerprint.length >= 16) {
                    val deterministicPeerID = fingerprint.take(16).lowercase()
                    if (!deterministicPeerID.equals(peerID, ignoreCase = true) &&
                        !deterministicPeerID.equals(resolvedMeshPeerID, ignoreCase = true)
                    ) {
                        gossip?.removePublicMessagesFrom(deterministicPeerID)
                    }
                }
            }

            if (announces) {
                val peerNickname = getPeerNickname(peerID, meshService)
                replyToCommand(strings.get(R.string.cmd_blocked, peerNickname))
            }

            // End private chat if currently in one with this peer
            val selectedPeer = state.getSelectedPrivateChatPeerValue()
            if (selectedPeer != null && (selectedPeer == peerID ||
                    ContactDirectory.canonicalConversationId(selectedPeer)
                        .equals(ContactDirectory.canonicalConversationId(peerID), ignoreCase = true))
            ) {
                state.setSelectedPrivateChatPeer(null)
            }

            return true
        }
        return false
    }

    fun unblockPeer(peerID: String, meshService: MeshService, announces: Boolean = true): Boolean {
        val fingerprint = resolvePeerFingerprint(peerID)
        if (fingerprint != null && dataManager.isUserBlocked(fingerprint)) {
            dataManager.removeBlockedUser(fingerprint)

            if (announces) {
                val peerNickname = getPeerNickname(peerID, meshService)
                replyToCommand(strings.get(R.string.cmd_unblocked, peerNickname))
            }
            return true
        }
        return false
    }

    /** Blocks whoever goes by [targetName] with [block], which gets their peer ID, and says so. */
    fun blockPeerByNickname(
        targetName: String,
        meshService: MeshService,
        block: (String) -> Boolean
    ): Boolean {
        val peerID = getPeerIDForNickname(targetName, meshService)
        if (peerID == null) {
            replyToCommand(strings.get(R.string.group_user_not_found, targetName))
            return false
        }
        val nickname = getPeerNickname(peerID, meshService)
        if (!block(peerID)) return false
        replyToCommand(strings.get(R.string.cmd_blocked, nickname))
        return true
    }

    /** The reverse of [blockPeerByNickname]; [unblock] returns false if there was no block. */
    fun unblockPeerByNickname(
        targetName: String,
        meshService: MeshService,
        unblock: (String) -> Boolean
    ): Boolean {
        val peerID = getPeerIDForNickname(targetName, meshService)
        if (peerID == null) {
            replyToCommand(strings.get(R.string.group_user_not_found, targetName))
            return false
        }
        val nickname = getPeerNickname(peerID, meshService)
        if (!unblock(peerID)) {
            replyToCommand(strings.get(R.string.cmd_not_blocked, targetName))
            return false
        }
        replyToCommand(strings.get(R.string.cmd_unblocked, nickname))
        return true
    }

    fun listBlockedUsers(): String {
        val blockedCount = dataManager.blockedUsers.size
        return if (blockedCount == 0) {
            strings.get(R.string.place_feed_settings_blocked_empty)
        } else {
            strings.get(R.string.cmd_blocked_count, blockedCount)
        }
    }

    private fun replyToCommand(text: String) = messageManager.addSystemMessageToActiveTimeline(text)
}
