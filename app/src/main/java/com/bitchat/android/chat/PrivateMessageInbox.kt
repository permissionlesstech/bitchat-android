package com.bitchat.android.chat

import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec

enum class PrivateMessageOrigin {
    MESH,
    NOSTR
}

/**
 * Files private messages that arrive into their conversations, and sends read receipts for them
 * once their chat is opened.
 */
internal class PrivateMessageInbox(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val isPeerBlocked: (peerID: String) -> Boolean,
    private val getMyPeerID: () -> String,
    private val trackUnreadMessages: Boolean,
    private val hasReadReceiptBeenSent: (messageID: String) -> Boolean,
    private val markMessageReadLocally: (messageID: String) -> Unit
) {
    private companion object {
        const val TAG = "PrivateMessageInbox"
    }

    // Track received private messages that need read receipts
    private val unreadReceivedMessages = mutableMapOf<String, MutableList<BitchatMessage>>()

    fun handleIncomingPrivateMessage(
        message: BitchatMessage,
        suppressUnread: Boolean,
        origin: PrivateMessageOrigin
    ) {
        val senderPeerID = message.senderPeerID
        if (senderPeerID != null) {
            val conversationID = ContactDirectory.canonicalConversationId(senderPeerID)
            // Mesh-origin private message: AppStateStore updates the list; avoid double-add here.
            if (!isPeerBlocked(senderPeerID)) {
                // Ensure chat exists
                messageManager.initializePrivateChat(conversationID)

                // Mesh messages are already reflected through AppStateStore by the mesh service.
                // Nostr messages originate here and must be added explicitly, even after their
                // sender alias has canonicalized to a contact_* conversation ID.
                if (origin == PrivateMessageOrigin.NOSTR) {
                    if (suppressUnread || !trackUnreadMessages) {
                        messageManager.addPrivateMessageNoUnread(conversationID, message)
                    } else {
                        messageManager.addPrivateMessage(conversationID, message)
                    }
                }

                // Track as unread for read receipt purposes if not focused
                if (trackUnreadMessages &&
                    !suppressUnread &&
                    !MessageReactionCodec.isReaction(message) &&
                    state.getSelectedPrivateChatPeerValue() != conversationID
                ) {
                    val unreadList = unreadReceivedMessages.getOrPut(conversationID) { mutableListOf() }
                    unreadList.add(message)
                    Log.d(TAG, "Queued unread from $conversationID (count=${unreadList.size})")
                    val currentUnread = state.getUnreadPrivateMessagesValue().toMutableSet()
                    currentUnread.add(conversationID)
                    state.setUnreadPrivateMessages(currentUnread)
                }
            }
            return
        }
        // Non-mesh path (e.g., Nostr): add to UI state using existing logic
        val inferredPeer = state.getSelectedPrivateChatPeerValue() ?: return
        if (suppressUnread) {
            messageManager.addPrivateMessageNoUnread(inferredPeer, message)
        } else {
            messageManager.addPrivateMessage(inferredPeer, message)
        }
    }

    /**
     * Durably records a message this account sent from another client (a NIP-17 self-copy) as
     * outgoing history. It is never counted as unread and never triggers receipts.
     *
     * The copy carries this device's peer ID, as messages sent from here do, so it stays on the
     * outgoing side after a nickname change.
     */
    suspend fun recordOutgoingCopyDurably(conversationID: String, message: BitchatMessage): Boolean {
        if (isPeerBlocked(conversationID)) return false
        messageManager.initializePrivateChat(conversationID)
        return messageManager.addPrivateMessageDurably(
            peerID = conversationID,
            message = message.copy(senderPeerID = getMyPeerID()),
            forceRead = true
        )
    }

    /**
     * Durable admission for transports that do not pass through the mesh admission pipeline.
     *
     * Nostr acknowledgements are emitted by the caller only after this returns true, which lets a
     * failed write be retried rather than silently acknowledging a message that was never saved.
     */
    suspend fun handleIncomingPrivateMessageDurably(
        message: BitchatMessage,
        suppressUnread: Boolean,
        origin: PrivateMessageOrigin
    ): Boolean {
        val senderPeerID = message.senderPeerID
        val conversationID = senderPeerID
            ?.let(ContactDirectory::canonicalConversationId)
            ?: state.getSelectedPrivateChatPeerValue()
            ?: return false

        if (senderPeerID != null && isPeerBlocked(senderPeerID)) return false
        messageManager.initializePrivateChat(conversationID)

        val shouldPersistHere = origin == PrivateMessageOrigin.NOSTR || senderPeerID == null
        if (shouldPersistHere) {
            val accepted = messageManager.addPrivateMessageDurably(
                peerID = conversationID,
                message = message,
                forceRead = suppressUnread || !trackUnreadMessages
            )
            if (!accepted) return false
        }

        if (
            senderPeerID != null &&
            trackUnreadMessages &&
            !suppressUnread &&
            !MessageReactionCodec.isReaction(message) &&
            state.getSelectedPrivateChatPeerValue() != conversationID
        ) {
            val unreadList = unreadReceivedMessages.getOrPut(conversationID) { mutableListOf() }
            unreadList.add(message)
            val currentUnread = state.getUnreadPrivateMessagesValue().toMutableSet()
            currentUnread.add(conversationID)
            state.setUnreadPrivateMessages(currentUnread)
        }
        return true
    }

    /**
     * Send read receipts for all unread messages from a specific peer
     * Called when the user focuses on a private chat
     */
    fun sendReadReceiptsForPeer(
        conversationID: String,
        meshPeerID: String?,
        meshService: MeshService
    ) {
        val canonicalConversationID = ContactDirectory.canonicalConversationId(conversationID)
        if (GroupIds.isGroup(canonicalConversationID)) {
            unreadReceivedMessages.remove(canonicalConversationID)
            messageManager.clearPrivateUnreadMessages(canonicalConversationID)
            return
        }

        // Collect candidate messages: all incoming messages from this peer in the conversation
        val chats = try { state.getPrivateChatsValue() } catch (_: Exception) { emptyMap<String, List<BitchatMessage>>() }
        val messages = chats[canonicalConversationID].orEmpty()

        if (messages.isEmpty()) {
            Log.d(TAG, "No messages found for conversation $canonicalConversationID to send read receipts")
        }

        val myNickname = state.getNicknameValue() ?: "unknown"
        val hasMesh = meshPeerID != null && try {
            meshService.getPeerInfo(meshPeerID)?.isConnected == true &&
                meshService.hasEstablishedSession(meshPeerID)
        } catch (_: Exception) {
            false
        }
        var sentCount = 0
        messages.forEach { msg ->
            val senderPeerID = msg.senderPeerID
            val isFromTarget = senderPeerID != null && (
                senderPeerID == meshPeerID ||
                    ContactDirectory.canonicalConversationId(senderPeerID) == canonicalConversationID
                )
            if (isFromTarget) {
                try {
                    markMessageReadLocally(msg.id)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to persist local read for message ${msg.id}: ${e.message}")
                }
            }
            if (isFromTarget && meshPeerID != null && !hasReadReceiptBeenSent(msg.id)) {
                try {
                    if (hasMesh) {
                        meshService.sendReadReceipt(msg.id, meshPeerID, myNickname)
                        sentCount += 1
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to send read receipt for message ${msg.id}: ${e.message}")
                }
            }
        }

        // Clear any locally tracked unread queue for this peer
        unreadReceivedMessages.remove(canonicalConversationID)
        // Also clear UI unread marker for this peer now that chat is focused/read
        try { messageManager.clearPrivateUnreadMessages(canonicalConversationID) } catch (_: Exception) { }
        Log.d(
            TAG,
            "Sent $sentCount read receipts for conversation $canonicalConversationID via mesh peer $meshPeerID"
        )
    }

    fun forgetUnread() {
        unreadReceivedMessages.clear()
    }
}
