package com.bitchat.android.ui

import com.bitchat.android.di.ChatSessionScoped
import com.bitchat.android.di.SessionRouter
import com.bitchat.android.mesh.TransferProgressManager
import com.bitchat.android.services.AppStateStore
import android.content.Context
import android.util.Log
import com.bitchat.android.di.ChatSessionScope
import com.bitchat.android.core.chat.R
import com.bitchat.android.di.ChatSessionTeardown
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.MessageRouterHolder
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.util.hexEncodedString
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Starts the chat session and tears it down: loads the saved state, hydrates
 * [ChatState] from the identity's stores, and runs the peer-state poll that flushes the router outbox when a Noise session
 * establishes.
 *
 * Moved out of ChatViewModel unchanged and in the same order. It lives in the
 * session so the chat screen's ViewModel can be scoped to its navigation entry
 * without restarting the session each time it is created, and a new session
 * starts all of this again.
 */
@ChatSessionScoped
class ChatSessionStartup @Inject constructor(
    @ApplicationContext private val context: Context,
    @ChatSessionScope private val scope: CoroutineScope,
    private val teardown: ChatSessionTeardown,
    private val sessionMesh: ChatSessionMesh,
    // Provider for the reasons ChatViewModel gave: these were first resolved at the point of use,
    // and MessageRouter has to be re-resolved so it follows a mesh the foreground service replaced.
    private val seenMessageStoreProvider: Provider<SeenMessageStore>,
    private val nostrTransportProvider: Provider<NostrTransport>,
    @SessionRouter private val messageRouterProvider: Provider<MessageRouter>,
    // The identity's holder, for stopping: its peek builds no router and touches no mesh.
    private val messageRouterHolder: MessageRouterHolder,
    private val debugSettingsManager: DebugSettingsManager,
    private val state: ChatState,
    private val dataManager: DataManager,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val identityManagerProvider: Provider<SecureIdentityStateManager>,
    private val verificationHandler: VerificationHandler,
    private val mediaSendingManager: MediaSendingManager,
    private val geohashSession: GeohashSession,
    private val contactFavorites: ContactFavorites,
    private val conversationDirectory: ConversationDirectory,
    private val appStateStore: AppStateStore,
    private val contactDirectory: ContactDirectory,
    private val transferProgress: TransferProgressManager,
    private val favorites: FavoritesPersistenceService,
    private val powerManager: PowerManager,
    private val panicOutcome: PanicOutcome,
) {

    private companion object {
        const val TAG = "ChatSessionStartup"
    }

    private val mesh: MeshService
        get() = sessionMesh.unified

    private val seenMessageStore: SeenMessageStore get() = seenMessageStoreProvider.get()
    private val nostrTransport: NostrTransport get() = nostrTransportProvider.get()

    private var started = false

    /** The hook this session set on the identity's router, so [stop] takes back only its own. */
    private var expiryHook: ((String) -> Unit)? = null

    /**
     * Starts this session once; later calls, from a recreated ViewModel, do nothing. A session that
     * has already ended starts nothing, so reopening the app during a panic reads nothing back from
     * the identity being wiped.
     */
    fun start() {
        if (started) return
        started = true
        if (!scope.isActive) return
        Log.d(TAG, "Starting chat session")

        conversationDirectory.observePresenceWithDisconnectGrace()
        // Note: Mesh service delegate is now set by MainActivity
        loadAndInitialize()
        contactDirectory.initialize(context)
        appStateStore.canonicalizePrivateChats()
        conversationDirectory.observeDisplayNames()
        // Application startup performs the initial restore. Repeat it for every new UI owner
        // because a quick reopen can reuse a process whose in-memory state was cleared during
        // controlled shutdown.
        appStateStore.reloadConversationPersistence(context)
        announcePanicOutcome()
        // Mark queued private messages as failed when the router gives up on them
        try {
            val hook: (String) -> Unit = { messageID ->
                messageManager.updateMessageDeliveryStatus(
                    messageID,
                    com.bitchat.android.model.DeliveryStatus.Failed("Message expired before delivery")
                )
            }
            messageRouterProvider.get().onMessageExpired = hook
            expiryHook = hook
        } catch (_: Exception) { }
        // Hydrate UI state from AppStateStore to survive Activity recreation
        scope.launch {
            try { appStateStore.peers.collect { peers ->
                state.setConnectedPeers(peers)
                state.setIsConnected(peers.isNotEmpty())
            } } catch (_: Exception) { }
        }
        scope.launch {
            try { appStateStore.publicMessages.collect { msgs ->
                // Source of truth is AppStateStore; replace to avoid duplicate keys in LazyColumn
                state.setMessages(msgs)
            } } catch (_: Exception) { }
        }
        scope.launch {
            try {
                combine(
                    appStateStore.privateMessages,
                    appStateStore.unreadPrivateMessageCounts
                ) { byPeer, unreadCounts -> byPeer to unreadCounts }
                    .collect { (byPeer, unreadCounts) ->
                val (canonicalChats, unreadConversationIDs) = withContext(Dispatchers.IO) {
                    val canonical = contactDirectory.canonicalizePrivateChats(byPeer)
                    val unread = try {
                        val myNick = state.getNicknameValue().ifBlank { mesh.myPeerID }
                        canonical
                            .filterValues { messages ->
                                messages.any { message ->
                                    message.sender != myNick &&
                                        message.sender != "system" &&
                                        !appStateStore.isPrivateMessageRead(message.id) &&
                                        !seenMessageStore.hasBeenReadLocally(message.id)
                                }
                            }
                            .keys + unreadCounts
                                .filterValues { it > 0 }
                                .keys
                    } catch (_: Exception) {
                        state.getUnreadPrivateMessagesValue()
                    }
                    canonical to unread
                }
                state.setPrivateChats(canonicalChats)
                // Recompute unread set using SeenMessageStore for robustness across Activity recreation
                state.setUnreadPrivateMessages(unreadConversationIDs)
            } } catch (_: Exception) { }
        }
        scope.launch {
            try { appStateStore.channelMessages.collect { byChannel ->
                // Replace with store snapshot
                state.setChannelMessages(byChannel)
            } } catch (_: Exception) { }
        }
        // Subscribe to BLE transfer progress and reflect in message deliveryStatus
        scope.launch {
            transferProgress.events.collect { evt ->
                mediaSendingManager.handleTransferProgressEvent(evt)
            }
        }
        // Last, so that if the session has already ended, what this just started stops at once.
        teardown.register("ChatSessionStartup", ::stop)
    }

    /**
     * Says how a panic ended, in the first session after it. In a duress scenario "did it work?"
     * must not be a guess: the natural response to uncertainty is to trigger the wipe again. So
     * success is announced only when the process that followed the panic confirmed its wipe.
     */
    private fun announcePanicOutcome() {
        val confirmed = try {
            panicOutcome.take()
        } catch (e: Exception) {
            Log.e(TAG, "Could not read the panic's outcome: ${e.javaClass.simpleName}")
            false
        } ?: return
        val text = if (confirmed) R.string.system_panic_completed else R.string.system_panic_incomplete
        messageManager.addSystemMessage(context.getString(text))
    }

    /**
     * Every step runs, so a failing one leaves no listener or subscription behind.
     *
     * The router and the store belong to the identity, which outlives this session, and the next
     * session can have started before this one stops (a new Activity is running before the old
     * one is destroyed). So what the session left on them is taken back only while it is still
     * this session's: a hook or a selection the next session has put there stays.
     */
    private fun stop() {
        listOf(
            conversationDirectory::stopFavoriteTracking,
            geohashSession::shutdownUiSubscriptions,
            ::releaseSelectedPrivateChat,
            ::releaseExpiryHook,
        ).forEach { step ->
            try {
                step()
            } catch (e: Exception) {
                Log.e(TAG, "A stop step failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** The open chat this session reported to the store, unless another session has reported its own since. */
    private fun releaseSelectedPrivateChat() {
        if (appStateStore.selectedPrivateChatPeer.value == state.getSelectedPrivateChatPeerValue()) {
            appStateStore.setSelectedPrivateChatPeer(null)
        }
    }

    /**
     * The router keeps nothing of this session once it stops. The router is peeked, never
     * resolved: resolving attaches it to the identity's mesh, which would build a mesh for an
     * identity that is ending, or restart the outbox after the foreground service stopped it.
     */
    private fun releaseExpiryHook() {
        val hook = expiryHook ?: return
        expiryHook = null
        messageRouterHolder.peek()?.clearOnMessageExpired(hook)
    }

    private fun loadAndInitialize() {
        // Load nickname
        val nickname = dataManager.loadNickname()
        state.setNickname(nickname)

        // Load data
        val (joinedChannels, protectedChannels) = channelManager.loadChannelData()
        state.setJoinedChannels(joinedChannels)
        state.setPasswordProtectedChannels(protectedChannels)

        // Initialize channel messages
        joinedChannels.forEach { channel ->
            if (!state.getChannelMessagesValue().containsKey(channel)) {
                val updatedChannelMessages = state.getChannelMessagesValue().toMutableMap()
                updatedChannelMessages[channel] = emptyList()
                state.setChannelMessages(updatedChannelMessages)
            }
        }

        // Load other data
        dataManager.loadFavorites()
        state.setFavoritePeers(dataManager.favoritePeers.toSet())
        dataManager.loadBlockedUsers()
        dataManager.loadGeohashBlockedUsers()

        // Log all favorites at startup
        dataManager.logAllFavorites()
        contactFavorites.logCurrentFavoriteState()

        // Initialize session state monitoring
        initializeSessionStateMonitoring()

        // Bridge DebugSettingsManager -> Chat messages when verbose logging is on
        scope.launch {
            debugSettingsManager.debugMessages.collect { msgs ->
                if (debugSettingsManager.verboseLoggingEnabled.value) {
                    // Only show debug logs in the Mesh chat timeline to avoid leaking into geohash chats
                    val selectedLocation = state.selectedLocationChannel.value
                    if (selectedLocation is com.bitchat.android.geohash.ChannelID.Mesh) {
                        // Append only latest debug message as system message to avoid flooding
                        msgs.lastOrNull()?.let { dm ->
                            messageManager.addSystemMessage(dm.content)
                        }
                    }
                }
            }
        }

        // Initialize new geohash architecture
        geohashSession.initialize()

        // Initialize favorites persistence service
        favorites.initialize()

        // Reflect "they favorited us" changes into reactive UI state (drives star celebrations)
        conversationDirectory.startFavoriteTracking()

        // Load verified fingerprints from secure storage
        verificationHandler.loadVerifiedFingerprints()

        // Ensure NostrTransport knows our mesh peer ID for embedded packets
        try {
            nostrTransport.senderPeerID = mesh.myPeerID
        } catch (_: Exception) { }
    }

    private fun sessionStateForPeer(peerID: String): NoiseSession.NoiseSessionState {
        return try { mesh.getSessionState(peerID) } catch (_: Exception) { NoiseSession.NoiseSessionState.Uninitialized }
    }

    // What the poll last wrote to the identity cache, so an unchanged set is not written again.
    // Session-scoped: a panic ends the session, so the next one starts with nothing cached.
    private var lastCachedPeerIdentities: List<SecureIdentityStateManager.CachedPeerIdentity>? = null
    private var lastCachedPeerGeneration: Long = -1L

    /**
     * Initialize session state monitoring for reactive UI updates.
     * Pauses completely while the app is in the background (unless an unsent QR verification
     * challenge is waiting for a Noise handshake to finish) or when no peers are connected,
     * eliminating unnecessary main-thread wakeups and EncryptedSharedPreferences reads.
     */
    private fun initializeSessionStateMonitoring() {
        scope.launch {
            val isBackgroundFlow = powerManager.profile
                .map { it.isBackground }
                .distinctUntilChanged()
            val hasPeersFlow = state.connectedPeers
                .map { it.isNotEmpty() }
                .distinctUntilChanged()

            combine(
                isBackgroundFlow,
                hasPeersFlow,
                verificationHandler.hasUnsentPendingVerifications
            ) { isBackground, hasPeers, hasUnsentVerification ->
                Triple(!isBackground, hasPeers, hasUnsentVerification)
            }.distinctUntilChanged().collectLatest { (isForeground, hasPeers, hasUnsentVerification) ->
                if (!isForeground && !hasUnsentVerification) return@collectLatest
                // Sync once on foreground entry, peer-count transition, or pending QR verification.
                updateReactiveStates()
                if (!hasPeers) return@collectLatest
                while (true) {
                    delay(2000)
                    updateReactiveStates()
                }
            }
        }
    }

    /**
     * Update reactive states for all connected peers (session states, fingerprints, nicknames, RSSI)
     */
    private suspend fun updateReactiveStates() {
        val currentPeers = state.getConnectedPeersValue()

        // Update session states
        val prevStates = state.getPeerSessionStatesValue()
        val sessionStates = if (currentPeers.isEmpty()) emptyMap() else currentPeers.associateWith { peerID ->
            sessionStateForPeer(peerID).toString()
        }
        if (sessionStates != prevStates) {
            state.setPeerSessionStates(sessionStates)
        }
        // Detect new established sessions and flush router outbox for them and their noiseHex aliases
        sessionStates.forEach { (peerID, newState) ->
            val old = prevStates[peerID]
            if (old != "established" && newState == "established") {
                messageRouterProvider.get().onSessionEstablished(peerID)
            }
        }
        // Update fingerprint mappings from centralized manager
        val identityManager = identityManagerProvider.get()
        val cacheGeneration = identityManager.cacheGeneration()
        val fingerprints = privateChatManager.getAllPeerFingerprints()
        state.setPeerFingerprints(fingerprints)
        val identitiesToCache = fingerprints.map { (peerID, fingerprint) ->
            val info = try { mesh.getPeerInfo(peerID) } catch (_: Exception) { null }
            SecureIdentityStateManager.CachedPeerIdentity(
                peerID, fingerprint, info?.noisePublicKey?.hexEncodedString(), info?.nickname
            )
        }
        if (identitiesToCache.isEmpty()) {
            lastCachedPeerIdentities = null
            lastCachedPeerGeneration = cacheGeneration
        } else if (identitiesToCache != lastCachedPeerIdentities || cacheGeneration != lastCachedPeerGeneration) {
            withContext(Dispatchers.IO) {
                identityManager.cachePeerIdentities(identitiesToCache, cacheGeneration)
            }
            lastCachedPeerIdentities = identitiesToCache
            lastCachedPeerGeneration = cacheGeneration
        }

        state.setPeerNicknames(mesh.getPeerNicknames())

        state.setPeerRSSI(mesh.getPeerRSSI())

        // Update directness per peer (driven by PeerManager state)
        try {
            val directMap = if (currentPeers.isEmpty()) emptyMap() else currentPeers.associateWith { pid ->
                mesh.getPeerInfo(pid)?.isDirectConnection == true
            }
            state.setPeerDirect(directMap)
        } catch (_: Exception) { }

        // Flush any pending QR verification once a Noise session is established
        currentPeers.forEach { peerID ->
            if (sessionStateForPeer(peerID) is NoiseSession.NoiseSessionState.Established) {
                verificationHandler.sendPendingVerificationIfNeeded(peerID)
            }
        }
    }
}
