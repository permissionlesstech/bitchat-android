package com.bitchat.android.conversations

import android.content.Context
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide in-memory state store that survives Activity recreation.
 * The foreground Mesh service updates this store; UI subscribes/hydrates from it.
 *
 * Each part below owns one kind of state and documents its functions. All of them lock this object,
 * so a change that touches several parts is still one step for everybody else.
 */
object AppStateStore {
    const val MAX_PUBLIC_TIMELINE_MESSAGES = 1_000
    const val MAX_RETAINED_CHANNEL_TIMELINES = 20

    private val ledger = MessageIdLedger()
    private val peerPresence = PeerPresenceState(lock = this)
    private val channelTimelines = ChannelTimelineState(lock = this, ledger)
    private val privateState = PrivateConversationState(lock = this)
    private val publicTimeline = PublicTimelineState(lock = this, ledger, privateState)
    private val privateIdentities = PrivateConversationIdentities(lock = this, privateState)
    private val privateRetention = PrivateMessageRetention(privateState)
    private val privateHistory =
        PrivateConversationHistory(lock = this, privateState, ledger, privateIdentities)
    private val privateIntake =
        PrivateMessageIntake(lock = this, privateState, ledger, privateIdentities, privateRetention)
    private val privateUpdates =
        PrivateMessageUpdates(lock = this, privateState, privateIdentities)
    private val privateDeletion = PrivateConversationDeletion(
        lock = this, privateState, ledger, privateIdentities, privateHistory, privateIntake
    )

    val directPeers: StateFlow<Set<String>> = peerPresence.directPeers

    // Connected peer IDs (mesh ephemeral IDs)
    val peers: StateFlow<List<String>> = peerPresence.peers

    // Public mesh timeline messages (non-channel)
    val publicMessages: StateFlow<List<BitchatMessage>> = publicTimeline.publicMessages

    // Channel messages by channel name
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> =
        channelTimelines.channelMessages

    // Private messages by peerID
    val privateMessages: StateFlow<Map<String, List<BitchatMessage>>> =
        privateState.messages.asStateFlow()
    val unreadPrivateMessageCounts: StateFlow<Map<String, Int>> =
        privateState.unreadCounts.asStateFlow()
    val privateConversationDisplayNames: StateFlow<Map<String, String>> =
        privateState.displayNames.asStateFlow()
    val selectedPrivateChatPeer: StateFlow<String?> = privateState.selectedPeer.asStateFlow()

    init {
        FavoritesPersistenceService.onContactsChanged = ::canonicalizePrivateChats
    }

    private val _nickname = MutableStateFlow("")
    val nickname: StateFlow<String> = _nickname.asStateFlow()

    fun setNickname(nickname: String) {
        _nickname.value = nickname
    }

    fun setSelectedPrivateChatPeer(peerID: String?) {
        privateState.selectedPeer.value = peerID
    }

    // --- Storage

    val conversationStoreState: StateFlow<ConversationStoreState>
        get() = privateState.repository?.storeState ?: EMPTY_CONVERSATION_STORE_STATE

    fun initializeConversationPersistence(context: Context) {
        val repository = ConversationRepository.getInstance(context.applicationContext)
        privateState.repository = repository
        publicTimeline.isPublicSenderBlocked = BlockedSenders(context.applicationContext)::sent
        repository.initialize(::restorePrivateConversations)
        restoreNearbyHistory(repository)
    }

    /**
     * Restores database state again for a newly created UI, even if Android reused this process
     * after a controlled shutdown cleared the process-wide state.
     */
    fun reloadConversationPersistence(context: Context) {
        val repository = ConversationRepository.getInstance(context.applicationContext)
        privateState.repository = repository
        repository.reload(::restorePrivateConversations)
        restoreNearbyHistory(repository)
    }

    fun setConversationRepositoryForTest(
        repository: ConversationRepository?,
        isPublicSenderBlocked: (BitchatMessage) -> Boolean = { false }
    ) {
        privateState.repository = repository
        publicTimeline.isPublicSenderBlocked = isPublicSenderBlocked
    }

    suspend fun awaitConversationPersistence() {
        privateState.repository?.awaitPendingWrites()
    }

    // --- Peers

    fun setPeers(ids: List<String>) = peerPresence.setPeers(ids)

    fun setTransportPeers(transportId: String, ids: List<String>) =
        peerPresence.setTransportPeers(transportId, ids)

    fun clearTransportPeers(transportId: String) = peerPresence.clearTransportPeers(transportId)

    fun setTransportDirectPeers(transportId: String, ids: Collection<String>) =
        peerPresence.setTransportDirectPeers(transportId, ids)

    fun clearTransportDirectPeers(transportId: String) =
        peerPresence.clearTransportDirectPeers(transportId)

    /** Union of direct peers across all transports. */
    fun getDirectPeers(): Set<String> = directPeers.value

    // --- Public mesh timeline

    fun addPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean =
        publicTimeline.addPublicMessage(msg, isLive)

    fun upsertPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean =
        publicTimeline.upsertPublicMessage(msg, isLive)

    fun refusesPublicStream(senderPeerID: String, type: BitchatMessageType, streamID: String): Boolean =
        publicTimeline.refusesPublicStream(senderPeerID, type, streamID)

    fun absorbPublicRecording(rowID: String, msg: BitchatMessage): Boolean =
        publicTimeline.absorbPublicRecording(rowID, msg)

    internal fun restoreNearbyHistory(repository: ConversationRepository) =
        publicTimeline.restoreNearbyHistory(repository)

    fun awaitNearbyHistory(timeoutMs: Long = 5_000L) = publicTimeline.awaitNearbyHistory(timeoutMs)

    fun restorePublicMessages(restored: List<BitchatMessage>) =
        publicTimeline.restorePublicMessages(restored)

    fun hasPublicMessageById(messageID: String): Boolean =
        publicTimeline.hasPublicMessageById(messageID)

    fun hasPublicRadioMessage(stableMessageID: String): Boolean =
        publicTimeline.hasPublicRadioMessage(stableMessageID)

    fun removePublicMessage(messageID: String) = publicTimeline.removePublicMessage(messageID)

    fun forgetBlockedPublicMessages() = publicTimeline.forgetBlockedPublicMessages()

    fun removeBridgedMessagesFromSender(pubkeyHex: String) =
        publicTimeline.removeBridgedMessagesFromSender(pubkeyHex)

    fun clearPublicMessages() = publicTimeline.clearPublicMessages()

    // --- Channel timelines

    fun addChannelMessage(channel: String, msg: BitchatMessage) =
        channelTimelines.addChannelMessage(channel, msg)

    fun setChannelMessageWireID(channel: String, messageID: String, wireMessageID: String) =
        channelTimelines.setChannelMessageWireID(channel, messageID, wireMessageID)

    fun removeChannelMessage(messageID: String) = channelTimelines.removeChannelMessage(messageID)

    fun removeGeohashMessagesFromSender(pubkeyHex: String) =
        channelTimelines.removeGeohashMessagesFromSender(pubkeyHex)

    fun clearChannelMessages(channel: String, remove: Boolean = false) =
        channelTimelines.clearChannelMessages(channel, remove)

    // --- Public and channel timelines

    /** Records how far a public or channel message of ours got, such as a photo on its way out. */
    fun setTimelineMessageStatus(messageID: String, status: DeliveryStatus?) {
        synchronized(this) {
            publicTimeline.setMessageStatusLocked(messageID, status)
            channelTimelines.setMessageStatusLocked(messageID, status)
        }
    }

    /** Deletes the file of a public [message] that was not let in, unless another one uses it. */
    fun discardRefusedMedia(message: BitchatMessage) {
        if (message.type !in MEDIA_MESSAGE_TYPES || isPublicMediaPath(message.content)) return
        privateState.repository?.nearby?.deleteUnusedMedia(message)
    }

    /** Whether a public message shows the file at [path], even if the system deleted it since. */
    fun isPublicMediaPath(path: String): Boolean =
        (sequenceOf(publicMessages.value) + channelMessages.value.values)
            .any { messages -> messages.any { it.content == path && it.type in MEDIA_MESSAGE_TYPES } }

    /** Clear visible ephemeral history while retaining the bounded recent replay window. */
    fun clearPublicTimelines() {
        synchronized(this) {
            publicTimeline.clearPublicMessages()
            channelTimelines.clearLocked()
        }
    }

    // --- Private messages

    fun hasSeenMessage(messageID: String): Boolean = synchronized(this) {
        messageID in ledger
    }

    fun addPrivateMessage(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean = false
    ): Boolean = privateIntake.addPrivateMessage(peerID, msg, forceRead)

    suspend fun addPrivateMessageDurably(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean = false
    ): Boolean = privateIntake.addPrivateMessageDurably(peerID, msg, forceRead)

    fun upsertPrivateMessage(peerID: String, msg: BitchatMessage, forceRead: Boolean = false) =
        privateIntake.upsertPrivateMessage(peerID, msg, forceRead)

    fun replacePrivateMessage(
        peerID: String,
        oldID: String,
        replacement: BitchatMessage,
        forceRead: Boolean = false
    ) = privateIntake.replacePrivateMessage(peerID, oldID, replacement, forceRead)

    fun updatePrivateMessageStatus(messageID: String, status: DeliveryStatus) =
        privateUpdates.updatePrivateMessageStatus(messageID, status)

    fun claimFailedPrivateMessage(messageID: String): Boolean =
        privateUpdates.claimFailedPrivateMessage(messageID)

    fun isFailedPrivateMessage(messageID: String): Boolean =
        privateUpdates.isFailedPrivateMessage(messageID)

    suspend fun replacePrivateMessageContent(messageID: String, content: String): Boolean =
        privateUpdates.replacePrivateMessageContent(messageID, content)

    fun markPrivateMessageRead(messageID: String) =
        privateUpdates.markPrivateMessageRead(messageID)

    fun isPrivateMessageRead(messageID: String): Boolean =
        privateUpdates.isPrivateMessageRead(messageID)

    fun removePrivateMessage(messageID: String) = privateUpdates.removePrivateMessage(messageID)

    // --- Private conversations

    fun privateThread(
        peerID: String,
        chats: Map<String, List<BitchatMessage>> = privateMessages.value
    ): List<BitchatMessage> = privateHistory.privateThread(peerID, chats)

    suspend fun privatePhotosAndFiles(conversationID: String): List<BitchatMessage> =
        privateHistory.privatePhotosAndFiles(conversationID)

    suspend fun loadPrivateConversationHistory(conversationID: String): Boolean =
        privateHistory.loadPrivateConversationHistory(conversationID)

    fun releasePrivateConversationHistory(conversationID: String) =
        privateHistory.releasePrivateConversationHistory(conversationID)

    fun restorePrivateConversations(snapshot: PersistedConversationSnapshot) =
        privateHistory.restorePrivateConversations(snapshot)

    suspend fun setPrivateConversationRead(conversationID: String, isRead: Boolean): Boolean =
        privateUpdates.setPrivateConversationRead(conversationID, isRead)

    fun unifyPrivateChatsIntoPeer(
        targetPeerID: String,
        keysToMerge: List<String>,
        canonicalizeAfterMerge: Boolean = true
    ) = privateIdentities.unifyPrivateChatsIntoPeer(targetPeerID, keysToMerge, canonicalizeAfterMerge)

    fun reconcilePeerConversations(peers: List<PeerConversationReconciler.PeerAliases>) =
        privateIdentities.reconcilePeerConversations(peers)

    fun canonicalizePrivateChats() = privateIdentities.canonicalizePrivateChats()

    fun updatePrivateConversationDisplayNames(peerNicknames: Map<String, String>) =
        privateIdentities.updatePrivateConversationDisplayNames(peerNicknames)

    fun deletePrivateConversation(peerOrConversationID: String): Set<String> =
        privateDeletion.deletePrivateConversation(peerOrConversationID)

    suspend fun deletePrivateConversationAndWait(
        peerOrConversationID: String
    ): DeletedPrivateConversation? =
        privateDeletion.deletePrivateConversationAndWait(peerOrConversationID)

    suspend fun restoreDeletedConversation(deletion: DeletedPrivateConversation): Boolean =
        privateDeletion.restoreDeletedConversation(deletion)

    fun finishConversationDeletion(deletion: DeletedPrivateConversation) =
        privateDeletion.finishConversationDeletion(deletion)

    // --- Wiping

    suspend fun panicClearPrivateConversations(): Boolean =
        privateState.panicClearPrivateConversations()

    fun resumePrivateConversationsAfterPanic() =
        privateState.resumePrivateConversationsAfterPanic()

    // Clear all in-memory state (used for full app shutdown)
    fun clear() {
        synchronized(this) {
            ledger.clear()
            privateState.startNewGenerationLocked()
            PrivateMessageArrivalOrder.clear()
            privateRetention.resetLocked()
            peerPresence.clearLocked()
            publicTimeline.clearLocked()
            privateState.clearConversationsLocked()
            channelTimelines.clearLocked()
            _nickname.value = ""
            privateState.selectedPeer.value = null
        }
    }
}

private val EMPTY_CONVERSATION_STORE_STATE =
    MutableStateFlow<ConversationStoreState>(ConversationStoreState.Ready).asStateFlow()
