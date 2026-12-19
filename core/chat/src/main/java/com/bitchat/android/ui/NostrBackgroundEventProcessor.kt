package com.bitchat.android.ui

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.GeohashMessageHandler
import com.bitchat.android.nostr.GeohashParticipantStore
import com.bitchat.android.nostr.GeohashRepository
import com.bitchat.android.nostr.NostrBackgroundEvents
import com.bitchat.android.nostr.NostrDirectMessageHandler
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.spam.SpamFilter
import javax.inject.Provider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Process-owned Nostr event processing.
 *
 * Relay subscriptions must remain useful when no Activity exists, so their handlers cannot be
 * borrowed from a ViewModel. This processor owns only collaborators that outlive any Activity and writes
 * messages to [AppStateStore], which the next UI instance hydrates from.
 */
class NostrBackgroundEventProcessor(
    application: Application,
    parentScope: CoroutineScope,
    participantStore: GeohashParticipantStore,
    powPreferences: PoWPreferenceManager,
    nostrTransport: NostrTransport,
    private val appStateStore: AppStateStore,
    private val contactDirectory: ContactDirectory,
    favorites: FavoritesPersistenceService,
    private val peerFingerprints: PeerFingerprintManager,
    private val geohashAliases: GeohashAliasRegistry,
    private val geohashConversations: GeohashConversationRegistry,
    private val nostrIdentity: NostrIdentityBridge,
    private val spamFilter: SpamFilter,
    seenMessageStore: SeenMessageStore,
    // This identity's private groups, which take their Nostr traffic from here.
    groups: GroupRuntime,
    processingDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    signatureVerificationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : NostrBackgroundEvents {
    // Every object here belongs to one identity. Its handlers stop with its scope, but one already
    // past its last suspension finishes, and that must reach this identity's objects and no later one.
    private val identityFavorites = Provider { favorites }
    private val scope = CoroutineScope(
        parentScope.coroutineContext + processingDispatcher
    )
    private val state = ChatState(scope, appStateStore)
    private val dataManager = DataManager(application.applicationContext).apply {
        state.setNickname(loadNickname())
        loadBlockedUsers()
        loadGeohashBlockedUsers()
    }
    private val messageManager = MessageManager(state, appStateStore, contactDirectory)
    private val geohashRepository = GeohashRepository(application, dataManager, scope, nostrIdentity, participantStore) {
        state.getNicknameValue()
    }
    private val privateChatManager = PrivateChatManager(
        state = state,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = object : NoiseSessionDelegate {
            override fun hasEstablishedSession(peerID: String): Boolean = false
            override fun initiateHandshake(peerID: String) = Unit
            override fun getMyPeerID(): String = ""
        },
        contactDirectory = contactDirectory,
        appStateStore = appStateStore,
        favorites = identityFavorites,
        peerFingerprints = peerFingerprints,
        trackUnreadMessages = false
    )
    private val geohashMessageHandler = GeohashMessageHandler(
        application = application,
        repo = geohashRepository,
        scope = scope,
        dataManager = dataManager,
        addChannelMessage = appStateStore::addChannelMessage,
        powPreferences = powPreferences,
        geohashAliases = geohashAliases,
        nostrIdentity = nostrIdentity,
        spamFilter = spamFilter,
        signatureVerificationDispatcher = signatureVerificationDispatcher,
    )
    private val directMessageHandler = NostrDirectMessageHandler(
        application = application,
        inbox = ChatPrivateMessageInbox(state, privateChatManager),
        updateDeliveryStatus = ::updateDeliveryStatus,
        scope = scope,
        repo = geohashRepository,
        dataManager = dataManager,
        nostrTransportProvider = { nostrTransport },
        seenStoreProvider = { seenMessageStore },
        geohashAliases = geohashAliases,
        geohashConversations = geohashConversations,
        contactDirectory = contactDirectory,
        favorites = identityFavorites,
        onGroupMessage = groups::onNostrMessage,
        onGroupState = groups::onNostrState,
    )

    // Reload the block lists only when they changed, not on every event. A save through any
    // DataManager bumps the generation; the listener also catches writes that bypass DataManager.
    // This cache lives and dies with this identity's processor, so a panic, which ends the
    // identity and the process, never carries it over: the next launch loads the wiped lists afresh.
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
        parentScope.coroutineContext[Job]?.invokeOnCompletion {
            prefs.unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
        }
        // Keep the headless state aligned with messages sent or received through other transports.
        // This preserves duplicate detection and focused-conversation behavior without retaining UI.
        scope.launch {
            appStateStore.privateMessages.collect(state::setPrivateChats)
        }
        scope.launch {
            appStateStore.nickname.collect(state::setNickname)
        }
        scope.launch {
            appStateStore.selectedPrivateChatPeer.collect(state::setSelectedPrivateChatPeer)
        }
    }

    override fun onAccountDm(event: NostrEvent, identity: NostrIdentity) {
        refreshBlockLists()
        directMessageHandler.onGiftWrap(event, "", identity)
    }

    override fun onGeohashMessage(event: NostrEvent, geohash: String) {
        refreshBlockLists()
        geohashMessageHandler.onEvent(event, geohash)
    }

    override fun onGeohashDm(event: NostrEvent, geohash: String, identity: NostrIdentity) {
        refreshBlockLists()
        directMessageHandler.onGiftWrap(event, geohash, identity)
    }

    override fun conversationGeohash(conversationKey: String): String? =
        geohashRepository.getConversationGeohash(conversationKey)
            ?: geohashConversations.get(conversationKey)

    override fun displayNameForNostrPubkey(pubkeyHex: String): String =
        geohashRepository.displayNameForNostrPubkeyUI(pubkeyHex)

    override fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String =
        geohashRepository.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)

    private fun updateDeliveryStatus(messageId: String, status: DeliveryStatus) {
        messageManager.updateMessageDeliveryStatus(messageId, status)
        // The headless state may not yet contain a just-sent UI message. Update the process store
        // unconditionally so a delivery/read receipt can never be lost during Activity handoff.
        appStateStore.updatePrivateMessageStatus(messageId, status)
    }

    private fun refreshBlockLists() {
        val currentGeneration = DataManager.blockListGeneration()
        if (!blockListsDirty && currentGeneration == loadedBlockListGeneration) return
        blockListsDirty = false
        loadedBlockListGeneration = currentGeneration
        dataManager.loadBlockedUsers()
        dataManager.loadGeohashBlockedUsers()
    }
}
