package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome
import com.bitchat.android.services.ContactDirectory
import java.util.*
import java.util.Collections

/**
 * Handles all message-related operations including deduplication and organization
 */
class MessageManager(private val state: ChatState) {
    private val mentionRegex = Regex("@([a-zA-Z0-9_]+)")
    private val channelRegex = Regex("#([a-zA-Z0-9_]+)")
    
    // Message deduplication for duplicate deliveries from multiple local transports.
    private val processedUIMessages = Collections.synchronizedSet(mutableSetOf<String>())
    private val recentSystemEvents = Collections.synchronizedMap(mutableMapOf<String, Long>())
    private val MESSAGE_DEDUP_TIMEOUT = com.bitchat.android.util.AppConstants.UI.MESSAGE_DEDUP_TIMEOUT_MS // 30 seconds
    private val SYSTEM_EVENT_DEDUP_TIMEOUT = com.bitchat.android.util.AppConstants.UI.SYSTEM_EVENT_DEDUP_TIMEOUT_MS // 5 seconds
    
    // MARK: - Public Message Management
    
    fun addMessage(message: BitchatMessage) {
        com.bitchat.android.services.AppStateStore.addPublicMessage(message)
        state.setMessages(com.bitchat.android.services.AppStateStore.publicMessages.value)
    }

    // Log a system message into the main chat (visible to user)
    fun addSystemMessage(text: String) {
        addMessage(BitchatMessage.appNotice(text))
    }
    
    /** Adds a system message to whichever conversation the user is currently looking at. */
    fun addSystemMessageToActiveTimeline(content: String) {
        addCommandReply(BitchatMessage.appNotice(content))
    }

    /** Local command feedback belongs to the conversation currently being viewed. */
    fun addCommandReply(message: BitchatMessage) {
        val peer = state.getSelectedPrivateChatPeerValue()
        val location = state.selectedLocationChannel.value
        val channel = state.getCurrentChannelValue()
        when {
            peer != null -> addPrivateMessageNoUnread(peer, message.copy(isPrivate = true))
            // Match ChatScreen: a named mesh channel is visible before a geohash selection.
            channel != null -> addChannelMessage(channel, message.copy(channel = channel))
            location is com.bitchat.android.geohash.ChannelID.Location ->
                addChannelMessage("geo:${location.channel.geohash}", message)
            else -> addMessage(message)
        }
    }

    fun clearMessages() {
        com.bitchat.android.services.AppStateStore.clearPublicTimelines()
        state.setMessages(emptyList())
        state.setChannelMessages(emptyMap())
    }

    /** `/clear` on mesh. Does not drop joined channel timelines. */
    fun clearMeshTimeline() {
        com.bitchat.android.services.AppStateStore.clearPublicMessages()
        state.setMessages(emptyList())
    }
    
    // MARK: - Channel Message Management
    
    fun addChannelMessage(channel: String, message: BitchatMessage) {
        com.bitchat.android.services.AppStateStore.addChannelMessage(channel, message)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
        
        // Update unread count if not currently viewing this channel
        // Consider both classic channels (state.currentChannel) and geohash location channel selection
        val viewingClassicChannel = state.getCurrentChannelValue() == channel
        val viewingGeohashChannel = try {
            if (channel.startsWith("geo:")) {
                val geo = channel.removePrefix("geo:")
                val selected = state.selectedLocationChannel.value
                selected is com.bitchat.android.geohash.ChannelID.Location && selected.channel.geohash.equals(geo, ignoreCase = true)
            } else false
        } catch (_: Exception) { false }

        if (!viewingClassicChannel && !viewingGeohashChannel && !MessageReactionCodec.isReaction(message)) {
            val currentUnread = state.getUnreadChannelMessagesValue().toMutableMap()
            currentUnread[channel] = (currentUnread[channel] ?: 0) + 1
            state.setUnreadChannelMessages(currentUnread)
        }
    }
    
    fun setChannelMessageWireID(channel: String, messageID: String, wireMessageID: String) {
        com.bitchat.android.services.AppStateStore
            .setChannelMessageWireID(channel, messageID, wireMessageID)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
    }

    fun clearChannelMessages(channel: String) {
        com.bitchat.android.services.AppStateStore.clearChannelMessages(channel)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
        clearChannelUnreadCount(channel)
    }
    
    fun removeChannelMessages(channel: String) {
        com.bitchat.android.services.AppStateStore.clearChannelMessages(channel, remove = true)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
        
        val updatedUnread = state.getUnreadChannelMessagesValue().toMutableMap()
        updatedUnread.remove(channel)
        state.setUnreadChannelMessages(updatedUnread)
    }
    
    fun clearChannelUnreadCount(channel: String) {
        val currentUnread = state.getUnreadChannelMessagesValue().toMutableMap()
        currentUnread.remove(channel)
        state.setUnreadChannelMessages(currentUnread)
    }
    
    // MARK: - Private Message Management

    fun addPrivateMessage(
        peerID: String,
        message: BitchatMessage,
        trackUnreadInUiState: Boolean = true
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val accepted = try {
            com.bitchat.android.services.AppStateStore.addPrivateMessage(
                conversationID,
                message
            )
        } catch (_: Exception) {
            false
        }
        if (!accepted) return
        publishAcceptedPrivateMessage(
            conversationID = conversationID,
            message = message,
            forceRead = false,
            trackUnreadInUiState = trackUnreadInUiState
        )
    }

    /**
     * Adds a private message only after its database transaction has completed.
     *
     * Outgoing sends and non-mesh transports use this path so the local echo is never shown or
     * transmitted unless it can survive an immediate process death.
     */
    suspend fun addPrivateMessageDurably(
        peerID: String,
        message: BitchatMessage,
        forceRead: Boolean = false,
        trackUnreadInUiState: Boolean = true
    ): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val accepted = try {
            com.bitchat.android.services.AppStateStore.addPrivateMessageDurably(
                peerID = conversationID,
                msg = message,
                forceRead = forceRead
            )
        } catch (_: Exception) {
            false
        }
        if (!accepted) return false
        publishAcceptedPrivateMessage(
            conversationID = conversationID,
            message = message,
            forceRead = forceRead,
            trackUnreadInUiState = trackUnreadInUiState
        )
        return true
    }

    private fun publishAcceptedPrivateMessage(
        conversationID: String,
        message: BitchatMessage,
        forceRead: Boolean,
        trackUnreadInUiState: Boolean = true
    ) {
        val currentPrivateChats = state.getPrivateChatsValue().toMutableMap()
        if (!currentPrivateChats.containsKey(conversationID)) {
            currentPrivateChats[conversationID] = mutableListOf()
        }
        
        val chatMessages = currentPrivateChats[conversationID]?.toMutableList() ?: mutableListOf()
        chatMessages.add(message)
        currentPrivateChats[conversationID] = chatMessages
        state.setPrivateChats(ContactDirectory.canonicalizePrivateChats(currentPrivateChats))
        
        // Mark as unread if not currently viewing this chat
        if (
            trackUnreadInUiState &&
            !forceRead &&
            !MessageReactionCodec.isReaction(message) &&
            !com.bitchat.android.services.AppStateStore.isViewingPrivateConversation(conversationID) &&
            message.author == MessageAuthor.Other
        ) {
            val currentUnread = state.getUnreadPrivateMessagesValue().toMutableSet()
            currentUnread.add(conversationID)
            state.setUnreadPrivateMessages(currentUnread)
        }
    }

    // Variant that does not mark unread (used when we know the message has been read already, e.g., persisted Nostr read store)
    fun addPrivateMessageNoUnread(peerID: String, message: BitchatMessage) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val accepted = try {
            com.bitchat.android.services.AppStateStore.addPrivateMessage(
                peerID = conversationID,
                msg = message,
                forceRead = true
            )
        } catch (_: Exception) {
            false
        }
        if (!accepted) return
        publishAcceptedPrivateMessage(conversationID, message, forceRead = true)
    }
    
    fun clearPrivateMessages(peerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        com.bitchat.android.services.AppStateStore.deletePrivateConversation(conversationID)
        val updatedChats = state.getPrivateChatsValue().toMutableMap()
        updatedChats.keys.removeAll { key ->
            ContactDirectory.canonicalConversationId(key)
                .equals(conversationID, ignoreCase = true)
        }
        state.setPrivateChats(updatedChats)
        clearPrivateUnreadMessages(conversationID)
    }
    
    fun initializePrivateChat(peerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (state.getPrivateChatsValue().containsKey(conversationID)) return
        
        val updatedChats = state.getPrivateChatsValue().toMutableMap()
        updatedChats[conversationID] = emptyList()
        state.setPrivateChats(updatedChats)
    }
    
    fun clearPrivateUnreadMessages(
        peerID: String,
        aliases: Set<String> = emptySet()
    ) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val updatedUnread = state.getUnreadPrivateMessagesValue().toMutableSet()
        val normalizedAliases = (aliases + peerID + conversationID)
            .mapTo(mutableSetOf()) { it.lowercase() }
        updatedUnread.removeAll { unreadID ->
            unreadID.lowercase() in normalizedAliases
        }
        state.setUnreadPrivateMessages(updatedUnread)
    }
    
    // MARK: - Message Deduplication
    
    /**
     * Generate a unique key for message deduplication
     */
    fun generateMessageKey(message: BitchatMessage): String {
        val senderKey = message.senderPeerID ?: message.sender
        val contentHash = message.content.hashCode()
        return "$senderKey-${message.timestamp.time}-$contentHash"
    }
    
    /**
     * Check if a message has already been processed
     */
    fun isMessageProcessed(messageKey: String): Boolean {
        return processedUIMessages.contains(messageKey)
    }
    
    /**
     * Mark a message as processed
     */
    fun markMessageProcessed(messageKey: String) {
        processedUIMessages.add(messageKey)
    }
    
    /**
     * Check if a system event is a duplicate within the timeout window
     */
    fun isDuplicateSystemEvent(eventType: String, peerID: String): Boolean {
        val now = System.currentTimeMillis()
        val eventKey = "$eventType-$peerID"
        val lastEvent = recentSystemEvents[eventKey]
        
        if (lastEvent != null && (now - lastEvent) < SYSTEM_EVENT_DEDUP_TIMEOUT) {
            return true // Duplicate event
        }
        
        recentSystemEvents[eventKey] = now
        return false
    }
    
    /**
     * Clean up old entries from deduplication caches
     */
    fun cleanupDeduplicationCaches() {
        val now = System.currentTimeMillis()
        
        // Clean up processed UI messages (remove entries older than 30 seconds)
        if (processedUIMessages.size > 1000) {
            processedUIMessages.clear()
        }
        
        // Clean up recent system events (remove entries older than timeout)
        recentSystemEvents.entries.removeAll { (_, timestamp) ->
            (now - timestamp) > SYSTEM_EVENT_DEDUP_TIMEOUT * 2
        }
    }
    
    // MARK: - Delivery Status Updates
    
    /**
     * A replayed receipt is the same state even when `Read`/`Delivered` carry
     * a new timestamp. Rewriting the chat list for that copies every thread
     * onto main during a cold-start backlog.
     */
    private fun isUnchangedDelivery(current: DeliveryStatus?, updated: DeliveryStatus?): Boolean {
        if (current === updated || current == updated) return true
        return when {
            current is DeliveryStatus.Read && updated is DeliveryStatus.Read -> true
            current is DeliveryStatus.Delivered && updated is DeliveryStatus.Delivered -> true
            else -> false
        }
    }

    /** Like [com.bitchat.android.services.AppStateStore.claimFailedPrivateMessage], and shows it. */
    fun claimFailedPrivateMessage(messageID: String): Boolean {
        if (!com.bitchat.android.services.AppStateStore.claimFailedPrivateMessage(messageID)) return false
        // Taken from the store as a whole: later updates are only stored if they change what the
        // screen has, so it must not lag behind.
        state.setPrivateChats(
            ContactDirectory.canonicalizePrivateChats(
                com.bitchat.android.services.AppStateStore.privateMessages.value
            )
        )
        return true
    }

    fun updateMessageDeliveryStatus(messageID: String, status: DeliveryStatus) {
        // Update in private chats. Copy a thread only when one of its messages
        // actually changes, so a no-op receipt does not rebuild the map.
        val updatedPrivateChats = state.getPrivateChatsValue().toMutableMap()
        var updated = false

        updatedPrivateChats.forEach { (peerID, messages) ->
            val messageIndex = messages.indexOfFirst { it.id == messageID }
            if (messageIndex >= 0) {
                val current = messages[messageIndex].deliveryStatus
                val finalStatus = if (current.canBecome(status)) status else current
                if (!isUnchangedDelivery(current, finalStatus)) {
                    val updatedMessages = messages.toMutableList()
                    updatedMessages[messageIndex] = updatedMessages[messageIndex].copy(deliveryStatus = finalStatus)
                    updatedPrivateChats[peerID] = updatedMessages
                    updated = true
                }
            }
        }
        
        if (updated) {
            state.setPrivateChats(updatedPrivateChats)
            // Keep process-wide store in sync to prevent snapshot overwrites resetting status
            try { com.bitchat.android.services.AppStateStore.updatePrivateMessageStatus(messageID, status) } catch (_: Exception) { }
        }
        
        // Update in main messages
        val updatedMessages = state.getMessagesValue().toMutableList()
        val messageIndex = updatedMessages.indexOfFirst { it.id == messageID }
        if (messageIndex >= 0) {
            val current = updatedMessages[messageIndex].deliveryStatus
            val finalStatus = if (current.canBecome(status)) status else current
            if (!isUnchangedDelivery(current, finalStatus)) {
                updatedMessages[messageIndex] = updatedMessages[messageIndex].copy(deliveryStatus = finalStatus)
                state.setMessages(updatedMessages)
                // The store too, or the next message to arrive would bring the old status back.
                com.bitchat.android.services.AppStateStore.setTimelineMessageStatus(messageID, finalStatus)
            }
        }

        // Update in channel messages
        val updatedChannelMessages = state.getChannelMessagesValue().toMutableMap()
        var channelUpdated = false
        updatedChannelMessages.forEach { (channel, messages) ->
            val channelMessageIndex = messages.indexOfFirst { it.id == messageID }
            if (channelMessageIndex >= 0) {
                val current = messages[channelMessageIndex].deliveryStatus
                val finalStatus = if (current.canBecome(status)) status else current
                if (!isUnchangedDelivery(current, finalStatus)) {
                    val channelMessagesList = messages.toMutableList()
                    channelMessagesList[channelMessageIndex] = channelMessagesList[channelMessageIndex].copy(deliveryStatus = finalStatus)
                    updatedChannelMessages[channel] = channelMessagesList
                    channelUpdated = true
                    com.bitchat.android.services.AppStateStore.setTimelineMessageStatus(messageID, finalStatus)
                }
            }
        }
        if (channelUpdated) {
            state.setChannelMessages(updatedChannelMessages)
        }
    }

    // Drop a blocked sender's messages from every geohash timeline
    fun removeGeohashMessagesFromSender(pubkeyHex: String) {
        com.bitchat.android.services.AppStateStore.removeGeohashMessagesFromSender(pubkeyHex)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
    }

    // Drop a blocked sender's bridged messages from the public #mesh timeline
    fun removeBridgedMessagesFromSender(pubkeyHex: String) {
        com.bitchat.android.services.AppStateStore.removeBridgedMessagesFromSender(pubkeyHex)
        state.setMessages(com.bitchat.android.services.AppStateStore.publicMessages.value)
    }

    /** Drop what people who are blocked by now said in the public #mesh timeline. */
    fun removeBlockedPublicMessages() {
        com.bitchat.android.services.AppStateStore.forgetBlockedPublicMessages()
        state.setMessages(com.bitchat.android.services.AppStateStore.publicMessages.value)
    }

    // Remove a message from all locations (main timeline, private chats, channels)
    fun removeMessageById(messageID: String) {
        // Main timeline
        run {
            val list = state.getMessagesValue().toMutableList()
            val idx = list.indexOfFirst { it.id == messageID }
            if (idx >= 0) {
                list.removeAt(idx)
                state.setMessages(list)
                com.bitchat.android.services.AppStateStore.removePublicMessage(messageID)
            }
        }
        // Private chats
        run {
            val chats = state.getPrivateChatsValue().toMutableMap()
            var changed = false
            chats.keys.toList().forEach { key ->
                val msgs = chats[key]?.toMutableList() ?: mutableListOf()
                val idx = msgs.indexOfFirst { it.id == messageID }
                if (idx >= 0) {
                    msgs.removeAt(idx)
                    chats[key] = msgs
                    changed = true
                }
            }
            if (changed) {
                state.setPrivateChats(chats.filterValues { it.isNotEmpty() })
                com.bitchat.android.services.AppStateStore.removePrivateMessage(messageID)
            }
        }
        // Channels
        run {
            val chans = state.getChannelMessagesValue().toMutableMap()
            var changed = false
            chans.keys.toList().forEach { ch ->
                val msgs = chans[ch]?.toMutableList() ?: mutableListOf()
                val idx = msgs.indexOfFirst { it.id == messageID }
                if (idx >= 0) {
                    msgs.removeAt(idx)
                    chans[ch] = msgs
                    changed = true
                }
            }
            if (changed) {
                state.setChannelMessages(chans)
                com.bitchat.android.services.AppStateStore.removeChannelMessage(messageID)
            }
        }
    }
    
    // MARK: - Utility Functions
    
    fun parseMentions(content: String, peerNicknames: Set<String>, currentNickname: String?): List<String> {
        val allNicknames = peerNicknames + (currentNickname ?: "")
        
        return mentionRegex.findAll(content)
            .map { it.groupValues[1] }
            .filter { allNicknames.contains(it) }
            .distinct()
            .toList()
    }
    
    fun parseChannels(content: String): List<String> {
        return channelRegex.findAll(content)
            .map { it.groupValues[0] } // Include the #
            .distinct()
            .toList()
    }
    
    // MARK: - Emergency Clear
    
    fun clearAllMessages() {
        state.setMessages(emptyList())
        state.setPrivateChats(emptyMap())
        state.setChannelMessages(emptyMap())
        state.setUnreadPrivateMessages(emptySet())
        state.setUnreadChannelMessages(emptyMap())
        processedUIMessages.clear()
        recentSystemEvents.clear()
    }
}
