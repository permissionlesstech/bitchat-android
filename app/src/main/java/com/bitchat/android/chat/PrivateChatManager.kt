package com.bitchat.android.chat

import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.language.AppStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouterAccess
import java.util.Date

/**
 * Opens private chats and sends messages in them. Blocking, favorites and arriving messages have
 * classes of their own behind it: [PeerBlocking], [PeerFavorites] and [PrivateMessageInbox].
 */
class PrivateChatManager(
    private val state: ChatState,
    private val messageManager: MessageManager,
    dataManager: DataManager,
    private val noiseSessionDelegate: NoiseSessionDelegate,
    private val strings: AppStrings,
    routerAccess: MessageRouterAccess,
    private val favoritesAccess: FavoritesAccess,
    hasReadReceiptBeenSent: (messageID: String) -> Boolean = { false },
    markMessageReadLocally: (messageID: String) -> Unit = {}
) {

    companion object {
        private const val TAG = "PrivateChatManager"
    }

    private val fingerprintManager = PeerFingerprintManager.getInstance()

    private val blocking = PeerBlocking(
        state, messageManager, dataManager, strings, fingerprintManager, routerAccess
    )
    private val favorites = PeerFavorites(state, dataManager, fingerprintManager, favoritesAccess)
    private val inbox = PrivateMessageInbox(
        state = state,
        messageManager = messageManager,
        isPeerBlocked = blocking::isPeerBlocked,
        getMyPeerID = noiseSessionDelegate::getMyPeerID,
        hasReadReceiptBeenSent = hasReadReceiptBeenSent,
        markMessageReadLocally = markMessageReadLocally
    )

    // MARK: - Private Chat Lifecycle

    fun startPrivateChat(
        peerID: String,
        meshService: MeshService
    ): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val route = ContactDirectory.resolve(conversationID)
        val meshPeerID = route.meshPeerID ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }

        if (isPeerBlocked(peerID)) {
            val peerNickname = route.displayName ?: getPeerNickname(peerID, meshService)
            replyToCommand(strings.get(R.string.chat_blocked_person, peerNickname))
            return false
        }

        if (meshPeerID != null && meshService.getPeerInfo(meshPeerID)?.isConnected == true) {
            establishNoiseSessionIfNeeded(meshPeerID, meshService)
        }

        try {
            consolidateNostrTempConversationIfNeeded(conversationID, meshService)
        } catch (_: Exception) { }

        state.setSelectedPrivateChatPeer(conversationID)

        // Initialize chat if needed
        messageManager.initializePrivateChat(conversationID)

        return true
    }

    /**
     * Sends the read receipts that the person of the chat is owed now that it is on screen.
     */
    fun onConversationViewed(peerID: String, meshService: MeshService) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (GroupIds.isGroup(conversationID)) return

        val route = ContactDirectory.resolve(conversationID)
        val meshPeerID = route.meshPeerID ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        sendReadReceiptsForPeer(conversationID, meshPeerID, meshService)
    }

    fun endPrivateChat() {
        state.setSelectedPrivateChatPeer(null)
    }

    fun sendPrivateMessage(
        content: String,
        peerID: String,
        recipientNickname: String?,
        senderNickname: String?,
        myPeerID: String,
        onSendMessage: (String, String, String, String) -> Unit
    ): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (isPeerBlocked(peerID)) {
            replyToCommand(strings.get(R.string.chat_blocked_person, recipientNickname ?: strings.get(R.string.unknown)))
            return false
        }

        val message = BitchatMessage(
            sender = senderNickname ?: myPeerID,
            content = content,
            timestamp = Date(),
            isRelay = false,
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = myPeerID,
            deliveryStatus = DeliveryStatus.Sending,
            author = MessageAuthor.Me
        )

        messageManager.addPrivateMessage(conversationID, message)
        onSendMessage(content, conversationID, recipientNickname ?: "", message.id)

        return true
    }

    /**
     * Persists the local echo before handing the payload to a transport.
     *
     * A failed database write deliberately aborts the send: otherwise the remote peer could
     * receive a message that disappears from the sender's conversation after process death.
     */
    suspend fun sendPrivateMessageDurably(
        content: String,
        peerID: String,
        recipientNickname: String?,
        senderNickname: String?,
        myPeerID: String,
        onSendMessage: (String, String, String, String) -> Unit
    ): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (isPeerBlocked(peerID)) {
            replyToCommand(strings.get(R.string.chat_blocked_person, recipientNickname ?: strings.get(R.string.unknown)))
            return false
        }

        val message = BitchatMessage(
            sender = senderNickname ?: myPeerID,
            content = content,
            timestamp = Date(),
            isRelay = false,
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = myPeerID,
            deliveryStatus = DeliveryStatus.Sending,
            author = MessageAuthor.Me
        )

        if (!messageManager.addPrivateMessageDurably(conversationID, message, forceRead = true)) {
            replyToCommand(strings.get(R.string.media_not_sent))
            return false
        }
        onSendMessage(content, conversationID, recipientNickname ?: "", message.id)
        return true
    }

    private fun replyToCommand(text: String) = messageManager.addSystemMessageToActiveTimeline(text)

    // MARK: - Favorites

    fun canFavorite(peerID: String): Boolean = favorites.canFavorite(peerID)

    fun toggleFavorite(peerID: String) = favorites.toggleFavorite(peerID)

    fun isFavorite(peerID: String): Boolean = favorites.isFavorite(peerID)

    // MARK: - Block/Unblock Operations

    fun isPeerBlocked(peerID: String): Boolean = blocking.isPeerBlocked(peerID)

    /** Every Nostr key, in lowercase hex, that [peerID] is known to write with. */
    fun nostrPubkeysOf(peerID: String): Set<String> = blocking.nostrPubkeysOf(peerID)

    /** Whether we know an identity of [peerID] that a block could hold on to. */
    fun canBlock(peerID: String): Boolean = blocking.canBlock(peerID)

    /** Set [announces] to false where the screen itself shows that the person is blocked. */
    fun blockPeer(peerID: String, meshService: MeshService, announces: Boolean = true): Boolean =
        blocking.blockPeer(peerID, meshService, announces)

    fun unblockPeer(peerID: String, meshService: MeshService, announces: Boolean = true): Boolean =
        blocking.unblockPeer(peerID, meshService, announces)

    /** Blocks whoever goes by [targetName] with [block], which gets their peer ID, and says so. */
    fun blockPeerByNickname(
        targetName: String,
        meshService: MeshService,
        block: (String) -> Boolean
    ): Boolean = blocking.blockPeerByNickname(targetName, meshService, block)

    /** The reverse of [blockPeerByNickname]; [unblock] returns false if there was no block. */
    fun unblockPeerByNickname(
        targetName: String,
        meshService: MeshService,
        unblock: (String) -> Boolean
    ): Boolean = blocking.unblockPeerByNickname(targetName, meshService, unblock)

    fun listBlockedUsers(): String = blocking.listBlockedUsers()

    // MARK: - Message Handling

    fun handleIncomingPrivateMessage(message: BitchatMessage) {
        handleIncomingPrivateMessage(
            message = message,
            suppressUnread = false,
            origin = PrivateMessageOrigin.MESH
        )
    }

    fun handleIncomingPrivateMessage(
        message: BitchatMessage,
        suppressUnread: Boolean,
        origin: PrivateMessageOrigin = PrivateMessageOrigin.MESH
    ) = inbox.handleIncomingPrivateMessage(message, suppressUnread, origin)

    /** See [PrivateMessageInbox.recordOutgoingCopyDurably]. */
    suspend fun recordOutgoingCopyDurably(conversationID: String, message: BitchatMessage): Boolean =
        inbox.recordOutgoingCopyDurably(conversationID, message)

    /** See [PrivateMessageInbox.handleIncomingPrivateMessageDurably]. */
    suspend fun handleIncomingPrivateMessageDurably(
        message: BitchatMessage,
        suppressUnread: Boolean,
        origin: PrivateMessageOrigin
    ): Boolean = inbox.handleIncomingPrivateMessageDurably(message, suppressUnread, origin)

    /** See [PrivateMessageInbox.sendReadReceiptsForPeer]. */
    fun sendReadReceiptsForPeer(
        conversationID: String,
        meshPeerID: String?,
        meshService: MeshService
    ) = inbox.sendReadReceiptsForPeer(conversationID, meshPeerID, meshService)

    // MARK: - Noise Session Management

    /**
     * Establish Noise session if needed before starting private chat
     * Uses same lexicographical logic as MessageHandler.handleNoiseIdentityAnnouncement
     */
    private fun establishNoiseSessionIfNeeded(peerID: String, meshService: MeshService) {
        if (noiseSessionDelegate.hasEstablishedSession(peerID)) {
            Log.d(TAG, "Noise session already established with $peerID")
            return
        }

        Log.d(TAG, "No Noise session with $peerID, determining who should initiate handshake")

        val myPeerID = noiseSessionDelegate.getMyPeerID()

        // Use lexicographical comparison to decide who initiates (same logic as MessageHandler)
        if (myPeerID < peerID) {
            // We should initiate the handshake
            Log.d(
                TAG,
                "Our peer ID lexicographically < target peer ID, initiating Noise handshake with $peerID"
            )
            noiseSessionDelegate.initiateHandshake(peerID)
        } else {
            // They should initiate, we send identity announcement through standard announce
            Log.d(
                TAG,
                "Our peer ID lexicographically >= target peer ID, sending identity announcement to prompt handshake from $peerID"
            )
            meshService.sendAnnouncementToPeer(peerID)
            Log.d(TAG, "Sent identity announcement to $peerID – starting handshake now from our side")
            noiseSessionDelegate.initiateHandshake(peerID)
        }

    }

    // MARK: - Consolidation

    private fun consolidateNostrTempConversationIfNeeded(targetPeerID: String, meshService: MeshService) {
        val targetConversationID = ContactDirectory.canonicalConversationId(targetPeerID)
        if (ContactIdentityResolver.isNostrAlias(targetPeerID)) return

        val tryMergeKeys = mutableListOf<String>()
        val noiseKey = when {
            ContactIdentityResolver.isNoiseKeyHex(targetPeerID) ->
                ContactIdentityResolver.bytesFromHex(targetPeerID)
            ContactIdentityResolver.isMeshPeerId(targetPeerID) ->
                meshService.getPeerInfo(targetPeerID)?.noisePublicKey
            else -> null
        }

        if (noiseKey != null) {
            val noiseHex = ContactIdentityResolver.noiseKeyHex(noiseKey)
            if (!noiseHex.equals(targetPeerID, ignoreCase = true)) {
                tryMergeKeys.add(noiseHex)
            }
            try {
                favoritesAccess.current.findNostrPubkey(noiseKey)
                    ?.let { ContactIdentityResolver.nostrAliasForPubkey(it) }
                    ?.let { tryMergeKeys.add(it) }
            } catch (_: Exception) { }
        }

        if (tryMergeKeys.isNotEmpty()) {
            com.bitchat.android.services.ConversationAliasResolver.unifyChatsIntoPeer(
                state = state,
                targetPeerID = targetConversationID,
                keysToMerge = tryMergeKeys
            )
        }
    }

    // MARK: - Emergency Clear

    fun clearAllPrivateChats() {
        state.setSelectedPrivateChatPeer(null)

        // Clear fingerprints via centralized manager (only if needed for emergency clear)
        // Note: This will be handled by the parent PeerManager.clearAllPeers()
    }

    // MARK: - Public Getters

    fun getPeerFingerprint(peerID: String): String? {
        return fingerprintManager.getFingerprintForPeer(peerID)
    }

    fun getAllPeerFingerprints(): Map<String, String> {
        return fingerprintManager.getAllPeerFingerprints()
    }
}
