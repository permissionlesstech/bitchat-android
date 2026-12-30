package com.bitchat.android.ui.session

import android.app.Application
import com.bitchat.android.R
import com.bitchat.android.chess.ChessSessionManager
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.mesh.TransferProgressManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.ChatState
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.VerificationHandler
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.util.hexEncodedString
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Idempotent one-time bootstrap for a retained chat session: loads persisted UI state, wires
 * [AppStateStore] hydration, starts geohash/favorites/verification observers, and runs
 * foreground-aware peer session state syncing.
 */
@ActivityRetainedScoped
class ChatSessionStartup @Inject constructor(
    private val application: Application,
    private val state: ChatState,
    private val dataManager: DataManager,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val verificationHandler: VerificationHandler,
    private val mediaSendingManager: MediaSendingManager,
    private val geohashSession: GeohashSession,
    private val contactFavorites: ContactFavorites,
    private val conversationDirectory: ConversationDirectory,
    private val identityManager: SecureIdentityStateManager,
    private val debugSettingsManager: DebugSettingsManager,
    private val powerManager: PowerManager,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) {
    private val started = AtomicBoolean(false)
    private val chessSendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastCachedPeerIdentities: List<SecureIdentityStateManager.CachedPeerIdentity>? = null
    private var lastCachedPeerGeneration: Long = -1L

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val scope = sessionScope.scope

        ChessSessionManager.shared.attachContext(application)
        ChessSessionManager.shared.peerKeyResolver = ContactDirectory::canonicalConversationId
        sessionScope.addOnCleared {
            ChessSessionManager.shared.onSendWireMessage = { payload, peerKey ->
                sendChessWireAfterTeardown(payload, peerKey)
            }
        }

        loadPersistedState()
        announcePanicOutcomeIfPresent()
        ContactDirectory.initialize(application) { MeshServiceHolder.unifiedMeshService }
        AppStateStore.canonicalizePrivateChats()
        AppStateStore.reloadConversationPersistence(application)

        try {
            val router = MessageRouter.getInstance(application, meshAccess.unified)
            val expiredHandler: (String) -> Unit = { messageID ->
                scope.launch {
                    messageManager.updateMessageDeliveryStatus(
                        messageID,
                        DeliveryStatus.Failed(MessageRouter.EXPIRED_FAILURE_REASON)
                    )
                }
            }
            router.onMessageExpired = expiredHandler
            sessionScope.addOnCleared {
                val activeRouter = MessageRouter.tryGetInstance()
                if (activeRouter?.onMessageExpired === expiredHandler) {
                    activeRouter.onMessageExpired = null
                }
            }
        } catch (_: Exception) { }

        scope.launch {
            try {
                AppStateStore.peers.collect { peers ->
                    state.setConnectedPeers(peers)
                    state.setIsConnected(peers.isNotEmpty())
                }
            } catch (_: Exception) { }
        }
        scope.launch {
            try {
                AppStateStore.publicMessages.collect { msgs ->
                    state.setMessages(msgs)
                }
            } catch (_: Exception) { }
        }
        scope.launch {
            try {
                AppStateStore.privateMessages.collect { byPeer ->
                    state.setPrivateChats(
                        withContext(Dispatchers.IO) { ContactDirectory.canonicalizePrivateChats(byPeer) }
                    )
                }
            } catch (_: Exception) { }
        }
        scope.launch {
            try {
                AppStateStore.channelMessages.collect { byChannel ->
                    state.setChannelMessages(byChannel)
                }
            } catch (_: Exception) { }
        }
        scope.launch {
            TransferProgressManager.events.collect { evt ->
                mediaSendingManager.handleTransferProgressEvent(evt)
            }
        }
    }

    fun resetIdentityCache() {
        lastCachedPeerIdentities = null
        lastCachedPeerGeneration = -1L
    }

    private fun announcePanicOutcomeIfPresent() {
        val outcome = PanicOutcome.consume(application) ?: return
        val resId = when (outcome) {
            PanicOutcome.COMPLETE -> R.string.system_panic_completed
            PanicOutcome.INCOMPLETE -> R.string.system_panic_incomplete
        }
        runCatching {
            messageManager.addSystemMessage(application.getString(resId))
        }
    }

    private fun loadPersistedState() {
        val nickname = dataManager.loadNickname()
        state.setNickname(nickname)

        val (joinedChannels, protectedChannels) = channelManager.loadChannelData()
        state.setJoinedChannels(joinedChannels)
        state.setPasswordProtectedChannels(protectedChannels)

        joinedChannels.forEach { channel ->
            if (!state.getChannelMessagesValue().containsKey(channel)) {
                val updated = state.getChannelMessagesValue().toMutableMap()
                updated[channel] = emptyList()
                state.setChannelMessages(updated)
            }
        }

        dataManager.loadFavorites()
        state.setFavoritePeers(dataManager.favoritePeers.toSet())
        dataManager.loadBlockedUsers()
        dataManager.loadGeohashBlockedUsers()
        dataManager.logAllFavorites()
        contactFavorites.logCurrentFavoriteState()

        initializeSessionStateMonitoring()

        sessionScope.scope.launch {
            debugSettingsManager.debugMessages.collect { msgs ->
                if (debugSettingsManager.verboseLoggingEnabled.value) {
                    val selectedLocation = state.selectedLocationChannel.value
                    if (selectedLocation is ChannelID.Mesh) {
                        msgs.lastOrNull()?.let { dm ->
                            messageManager.addSystemMessage(dm.content)
                        }
                    }
                }
            }
        }

        geohashSession.initialize()
        FavoritesPersistenceService.initialize(application)
        contactFavorites.refreshPeerFavoritedUs()
        conversationDirectory.registerFavoritesListener()
        verificationHandler.loadVerifiedFingerprints()

        try {
            NostrTransport.getInstance(application).senderPeerID = meshAccess.myPeerID
        } catch (_: Exception) { }
    }

    private fun sendChessWireAfterTeardown(payload: String, peerKey: String) {
        chessSendScope.launch {
            val mesh = MeshServiceHolder.unifiedMeshService ?: meshAccess.unified
            val destination = ContactDirectory.canonicalConversationId(peerKey)
            val messageId = java.util.UUID.randomUUID().toString()
            val nickname = state.getNicknameValue()
            val message = BitchatMessage(
                id = messageId,
                sender = nickname,
                content = payload,
                timestamp = java.util.Date(),
                isRelay = false,
                isPrivate = true,
                senderPeerID = mesh.myPeerID,
                deliveryStatus = DeliveryStatus.Sending,
                author = MessageAuthor.Me
            )
            val admitted = messageManager.addPrivateMessageDurably(destination, message, forceRead = true)
            ChessSessionManager.shared.noteAdmission(payload, peerKey, admitted)
            if (!admitted) {
                messageManager.addPrivateMessage(
                    destination,
                    message.copy(deliveryStatus = DeliveryStatus.Failed("Message could not be sent"))
                )
                return@launch
            }
            val route = MessageRouter.getInstance(application, mesh).sendPrivate(
                payload,
                destination,
                "",
                messageId
            )
            if (route == MessageRouter.RouteResult.DROPPED) {
                messageManager.updateMessageDeliveryStatus(
                    messageId,
                    DeliveryStatus.Failed("Message could not be sent")
                )
            }
        }
    }

    private fun initializeSessionStateMonitoring() {
        sessionScope.scope.launch {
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
                updateReactiveStates()
                if (!hasPeers) return@collectLatest
                while (true) {
                    delay(2000)
                    updateReactiveStates()
                }
            }
        }
    }

    private suspend fun updateReactiveStates() {
        val mesh = meshAccess.unified
        val currentPeers = state.getConnectedPeersValue()

        val prevStates = state.getPeerSessionStatesValue()
        val sessionStates = if (currentPeers.isEmpty()) emptyMap() else currentPeers.associateWith { peerID ->
            sessionStateForPeer(peerID).toString()
        }
        if (sessionStates != prevStates) {
            state.setPeerSessionStates(sessionStates)
        }
        sessionStates.forEach { (peerID, newState) ->
            val old = prevStates[peerID]
            if (old != "established" && newState == "established") {
                MessageRouter.getInstance(application, mesh).onSessionEstablished(peerID)
            }
        }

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

        try {
            val directMap = if (currentPeers.isEmpty()) emptyMap() else currentPeers.associateWith { pid ->
                mesh.getPeerInfo(pid)?.isDirectConnection == true
            }
            state.setPeerDirect(directMap)
        } catch (_: Exception) { }

        currentPeers.forEach { peerID ->
            if (sessionStateForPeer(peerID) is NoiseSession.NoiseSessionState.Established) {
                verificationHandler.sendPendingVerificationIfNeeded(peerID)
            }
        }
    }

    private fun sessionStateForPeer(peerID: String): NoiseSession.NoiseSessionState {
        return try {
            meshAccess.unified.getSessionState(peerID)
        } catch (_: Exception) {
            NoiseSession.NoiseSessionState.Uninitialized
        }
    }
}
