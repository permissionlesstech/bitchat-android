package com.bitchat.android.nostr

import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NoiseSessionDelegate
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.NotificationTextUtils
import com.bitchat.android.language.appStrings
import com.bitchat.android.nostr.dm.NostrDirectMessageHandler
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.geohash.GeohashMessageHandler
import com.bitchat.android.nostr.geohash.GeohashParticipantStore
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.service.notifications.messagePreviewLabels
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.service.notifications.ChannelAttention
import com.bitchat.android.service.notifications.ChannelNotificationMatcher
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouterAccess
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Process-owned Nostr event processing.
 *
 * Relay subscriptions must remain useful when no Activity exists, so their handlers cannot be
 * borrowed from a ViewModel. This processor owns only application-scoped collaborators and writes
 * messages to [AppStateStore], which the next UI instance hydrates from.
 */
internal class NostrBackgroundEventProcessor(
    application: Application,
    parentScope: CoroutineScope,
    participantStore: GeohashParticipantStore = NostrBackgroundRuntime.participants,
    processingDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    signatureVerificationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    directMessageDecryptionDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
) {
    private val scope = CoroutineScope(
        parentScope.coroutineContext + processingDispatcher
    )
    private val state = ChatState(scope)
    private val dataManager = DataManager(application.applicationContext).apply {
        state.setNickname(loadNickname())
        loadBlockedUsers()
        loadGeohashBlockedUsers()
    }
    private val messageManager = MessageManager(state)
    private val geohashRepository = GeohashRepository(application, state, dataManager, scope, participantStore)
    private val privateChatManager = PrivateChatManager(
        state = state,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = object : NoiseSessionDelegate {
            override fun hasEstablishedSession(peerID: String): Boolean = false
            override fun initiateHandshake(peerID: String) = Unit
            override fun getMyPeerID(): String = ""
        },
        strings = application.appStrings(),
        routerAccess = MessageRouterAccess(application),
        favoritesAccess = FavoritesAccess(application),
        trackUnreadMessages = false
    )
    private val notifications by lazy {
        NotificationManager(
            application.applicationContext,
            NotificationManagerCompat.from(application.applicationContext)
        )
    }
    private val geohashMessageHandler = GeohashMessageHandler(
        application = application,
        repo = geohashRepository,
        scope = scope,
        dataManager = dataManager,
        addChannelMessage = AppStateStore::addChannelMessage,
        signatureVerificationDispatcher = signatureVerificationDispatcher,
        onChannelMessageAccepted = ::notifyGeohashAttentionIfNeeded
    )
    private val directMessageHandler = NostrDirectMessageHandler(
        application = application,
        state = state,
        privateChatManager = privateChatManager,
        updateDeliveryStatus = ::updateDeliveryStatus,
        scope = scope,
        repo = geohashRepository,
        dataManager = dataManager,
        decryptionDispatcher = directMessageDecryptionDispatcher,
        onGroupMessage = { GroupRuntime.getInstance(application).onNostrMessage(it) },
        onGroupState = { type, payload, senderPubkeyHex ->
            GroupRuntime.getInstance(application).onNostrState(type, payload, senderPubkeyHex)
        },
        onNotifyPrivateMessage = { conversationID, senderNickname, message ->
            notifications.syncFocusFromApp()
            notifications.showPrivateMessageNotification(
                senderPeerID = conversationID,
                senderNickname = senderNickname,
                messageContent = NotificationTextUtils.buildPrivateMessagePreview(
                    message,
                    application.messagePreviewLabels()
                )
            )
        },
        onNotifyFavorite = { conversationID, senderNickname, isMutual ->
            notifications.syncFocusFromApp()
            notifications.showFavoriteNotification(
                conversationID = conversationID,
                senderNickname = senderNickname,
                isMutual = isMutual
            )
        }
    )

    private val prefs = application.applicationContext.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
    @Volatile private var blockListsDirty = false
    @Volatile private var loadedBlockListGeneration = DataManager.blockListGeneration()
    private val prefsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.contains("blocked", ignoreCase = true)) {
            blockListsDirty = true
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsChangeListener)
        // Keep the headless state aligned with messages sent or received through other transports.
        // This preserves duplicate detection and focused-conversation behavior without retaining UI.
        scope.launch {
            AppStateStore.privateMessages.collect(state::setPrivateChats)
        }
        scope.launch {
            AppStateStore.nickname.collect(state::setNickname)
        }
        scope.launch {
            AppStateStore.selectedPrivateChatPeer.collect(state::setSelectedPrivateChatPeer)
        }
    }

    fun onAccountDm(event: NostrEvent, identity: NostrIdentity) {
        refreshBlockLists()
        directMessageHandler.onGiftWrap(event, "", identity)
    }

    fun onGeohashMessage(event: NostrEvent, geohash: String) {
        refreshBlockLists()
        geohashMessageHandler.onEvent(event, geohash)
    }

    fun onGeohashDm(event: NostrEvent, geohash: String, identity: NostrIdentity) {
        refreshBlockLists()
        directMessageHandler.onGiftWrap(event, geohash, identity)
    }

    fun conversationGeohash(conversationKey: String): String? =
        geohashRepository.getConversationGeohash(conversationKey)
            ?: GeohashConversationRegistry.get(conversationKey)

    fun displayNameForNostrPubkey(pubkeyHex: String): String =
        geohashRepository.displayNameForNostrPubkeyUI(pubkeyHex)

    fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String =
        geohashRepository.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)

    private fun updateDeliveryStatus(messageId: String, status: DeliveryStatus) {
        messageManager.updateMessageDeliveryStatus(messageId, status)
        // The headless state may not yet contain a just-sent UI message. Update the process store
        // unconditionally so a delivery/read receipt can never be lost during Activity handoff.
        AppStateStore.updatePrivateMessageStatus(messageId, status)
    }

    private fun notifyGeohashAttentionIfNeeded(
        geohash: String,
        message: BitchatMessage,
        myPubkeyHex: String
    ) {
        if (MessageReactionCodec.isReaction(message)) return
        // Skip historical backfill when opening/subscribing to a geohash channel.
        val ageMs = System.currentTimeMillis() - message.timestamp.time
        if (ageMs > GEOHASH_LIVE_NOTIFY_MAX_AGE_MS) return

        val myNickname = state.getNicknameValue().ifBlank { dataManager.loadNickname() }
        val attention = ChannelNotificationMatcher.classify(
            content = message.content,
            myNickname = myNickname,
            myPubkeySuffix = myPubkeyHex.takeLast(4)
        )
        if (attention == ChannelAttention.NONE) return

        notifications.syncFocusFromApp()
        notifications.showGeohashNotification(
            geohash = geohash,
            senderNickname = message.sender,
            messageContent = message.content,
            isMention = attention == ChannelAttention.MENTION,
            isReply = attention == ChannelAttention.REPLY
        )
    }

    private fun refreshBlockLists() {
        val currentGeneration = DataManager.blockListGeneration()
        if (!blockListsDirty && currentGeneration == loadedBlockListGeneration) return
        blockListsDirty = false
        loadedBlockListGeneration = currentGeneration
        dataManager.loadBlockedUsers()
        dataManager.loadGeohashBlockedUsers()
    }

    private companion object {
        private const val GEOHASH_LIVE_NOTIFY_MAX_AGE_MS = 2 * 60 * 1000L
    }
}
