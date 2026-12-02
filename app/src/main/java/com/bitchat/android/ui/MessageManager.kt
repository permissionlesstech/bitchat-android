package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.services.ContactDirectory
import java.util.*
import java.util.Collections

/**
 * Handles all message-related operations including deduplication and organization
 */
class MessageManager(private val state: ChatState) {
    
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
        val sys = BitchatMessage(
            sender = "system",
            content = text,
            timestamp = Date(),
            isRelay = false
        )
        addMessage(sys)
    }
    
    /** Adds a system message to whichever conversation the user is currently looking at. */
    fun addSystemMessageToActiveTimeline(content: String) {
        val message = BitchatMessage(
            sender = "system",
            content = content,
            timestamp = Date(),
            isRelay = false
        )
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        val selectedLocationChannel = state.selectedLocationChannel.value
        val channel = state.getCurrentChannelValue()
        when {
            selectedPeer != null -> {
                addPrivateMessageNoUnread(selectedPeer, message.copy(isPrivate = true))
            }
            selectedLocationChannel is com.bitchat.android.geohash.ChannelID.Location -> {
                addChannelMessage("geo:${selectedLocationChannel.channel.geohash}", message)
            }
            channel != null -> addChannelMessage(channel, message)
            else -> addMessage(message)
        }
    }

    fun clearMessages() {
        com.bitchat.android.services.AppStateStore.clearPublicTimelines()
        state.setMessages(emptyList())
        state.setChannelMessages(emptyMap())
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

        if (!viewingClassicChannel && !viewingGeohashChannel) {
            val currentUnread = state.getUnreadChannelMessagesValue().toMutableMap()
            currentUnread[channel] = (currentUnread[channel] ?: 0) + 1
            state.setUnreadChannelMessages(currentUnread)
        }
    }
    
    fun clearChannelMessages(channel: String) {
        com.bitchat.android.services.AppStateStore.clearChannelMessages(channel)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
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

    fun addPrivateMessage(peerID: String, message: BitchatMessage) {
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
        publishAcceptedPrivateMessage(conversationID, message, forceRead = false)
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
        forceRead: Boolean = false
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
        publishAcceptedPrivateMessage(conversationID, message, forceRead)
        return true
    }

    private fun publishAcceptedPrivateMessage(
        conversationID: String,
        message: BitchatMessage,
        forceRead: Boolean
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
        val selectedConversationID = state.getSelectedPrivateChatPeerValue()
            ?.let(ContactDirectory::canonicalConversationId)
        if (
            !forceRead &&
            selectedConversationID != conversationID &&
            message.sender != state.getNicknameValue()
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

    fun removePrivateChat(peerID: String) {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val updatedChats = state.getPrivateChatsValue().toMutableMap()
        updatedChats.remove(peerID)
        updatedChats.remove(conversationID)
        state.setPrivateChats(updatedChats)
        val unread = state.getUnreadPrivateMessagesValue().toMutableSet()
        unread.remove(peerID)
        unread.remove(conversationID)
        state.setUnreadPrivateMessages(unread)
        try {
            com.bitchat.android.services.AppStateStore.removePrivateConversation(conversationID)
        } catch (_: Exception) {
        }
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
    
    private fun statusPriority(status: DeliveryStatus?): Int = when (status) {
        null -> 0
        is DeliveryStatus.Sending -> 1
        is DeliveryStatus.Queued -> 2
        is DeliveryStatus.Sent -> 3
        is DeliveryStatus.PartiallyDelivered -> 4
        is DeliveryStatus.Delivered -> 5
        is DeliveryStatus.Read -> 6
        is DeliveryStatus.Failed -> 0
    }

    private fun chooseStatus(old: DeliveryStatus?, new: DeliveryStatus): DeliveryStatus? {
        // A send failure may replace an in-flight state, but never a confirmed delivery/read.
        return when {
            new is DeliveryStatus.Failed &&
                old !is DeliveryStatus.Delivered &&
                old !is DeliveryStatus.Read -> new
            old is DeliveryStatus.Failed -> new
            statusPriority(new) >= statusPriority(old) -> new
            else -> old
        }
    }

    fun updateMessageDeliveryStatus(messageID: String, status: DeliveryStatus) {
        // Update in private chats
        val updatedPrivateChats = state.getPrivateChatsValue().toMutableMap()
        var updated = false
        
        updatedPrivateChats.forEach { (peerID, messages) ->
            val updatedMessages = messages.toMutableList()
            val messageIndex = updatedMessages.indexOfFirst { it.id == messageID }
            if (messageIndex >= 0) {
                val current = updatedMessages[messageIndex].deliveryStatus
                val finalStatus = chooseStatus(current, status)
                if (finalStatus !== current) {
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
            val finalStatus = chooseStatus(current, status)
            if (finalStatus !== current) {
                updatedMessages[messageIndex] = updatedMessages[messageIndex].copy(deliveryStatus = finalStatus)
                state.setMessages(updatedMessages)
            }
        }
        
        // Update in channel messages
        val updatedChannelMessages = state.getChannelMessagesValue().toMutableMap()
        updatedChannelMessages.forEach { (channel, messages) ->
            val channelMessagesList = messages.toMutableList()
            val channelMessageIndex = channelMessagesList.indexOfFirst { it.id == messageID }
            if (channelMessageIndex >= 0) {
                val current = channelMessagesList[channelMessageIndex].deliveryStatus
                val finalStatus = chooseStatus(current, status)
                if (finalStatus !== current) {
                    channelMessagesList[channelMessageIndex] = channelMessagesList[channelMessageIndex].copy(deliveryStatus = finalStatus)
                    updatedChannelMessages[channel] = channelMessagesList
                }
            }
        }
        state.setChannelMessages(updatedChannelMessages)
    }

    // Drop a blocked sender's messages from every geohash timeline
    fun removeGeohashMessagesFromSender(pubkeyHex: String) {
        com.bitchat.android.services.AppStateStore.removeGeohashMessagesFromSender(pubkeyHex)
        state.setChannelMessages(com.bitchat.android.services.AppStateStore.channelMessages.value)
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
            if (changed) state.setChannelMessages(chans)
        }
    }
    
    // MARK: - Utility Functions
    
    fun parseMentions(content: String, peerNicknames: Set<String>, currentNickname: String?): List<String> {
        val mentionRegex = "@([a-zA-Z0-9_]+)".toRegex()
        val allNicknames = peerNicknames + (currentNickname ?: "")
        
        return mentionRegex.findAll(content)
            .map { it.groupValues[1] }
            .filter { allNicknames.contains(it) }
            .distinct()
            .toList()
    }
    
    fun parseChannels(content: String): List<String> {
        val channelRegex = "#([a-zA-Z0-9_]+)".toRegex()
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
