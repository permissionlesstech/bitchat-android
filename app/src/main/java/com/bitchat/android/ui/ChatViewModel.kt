package com.bitchat.android.ui

import com.bitchat.android.R
import com.bitchat.android.services.ContactIdentityResolver
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.bitchat.android.ui.session.ConversationDeletionNotice
import android.app.Application
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.features.voice.VoiceBurstPacket
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteAcceptResult
import com.bitchat.android.invite.GroupInvite
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.panic.PanicClear
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.services.VerificationService
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.ui.session.ChatMeshDelegate
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.ChatSessionStartup
import com.bitchat.android.ui.session.ContactFavorites
import com.bitchat.android.ui.session.ConversationDirectory
import com.bitchat.android.ui.session.GeohashSession
import com.bitchat.android.ui.session.GroupChatSession
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.ui.session.PublicTimeline
import com.bitchat.android.ui.session.PrivateChatSession
import com.bitchat.android.ui.walkie.WalkieRecordedClip
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import com.bitchat.android.services.DataManager
import com.bitchat.android.service.notifications.NotificationManager

/**
 * Slim Hilt-injected ViewModel facade for the main chat UI.
 * All session logic is decomposed into `@ActivityRetainedScoped` collaborators so every
 * destination can inject only what it needs without prop-drilling a monolith.
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    application: Application,
    private val state: ChatState,
    private val dataManager: DataManager,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    val privateChatManager: PrivateChatManager,
    private val notificationManager: NotificationManager,
    private val verificationHandler: VerificationHandler,
    private val mediaSendingManager: MediaSendingManager,
    private val geohashSession: GeohashSession,
    private val groupChatSession: GroupChatSession,
    private val privateChatSession: PrivateChatSession,
    private val contactFavorites: ContactFavorites,
    private val conversationDirectory: ConversationDirectory,
    private val messageSender: MessageSender,
    private val chatSessionStartup: ChatSessionStartup,
    private val chatMeshDelegate: ChatMeshDelegate,
    private val bridgeRuntime: BridgeRuntime,
    private val panicClear: PanicClear,
    private val meshAccess: MeshAccess
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "ChatViewModel"

        /**
         * Direct test constructor avoiding Hilt test-runner overhead in fast JVM/Robolectric tests.
         */
        fun createForTest(
            application: Application,
            bluetoothMeshService: BluetoothMeshService,
            unifiedMeshService: MeshService,
            scope: CoroutineScope
        ): ChatViewModel {
            val sessionScope = ChatSessionScope.forTest(scope)
            val meshAccess = MeshAccess.forTest(bluetoothMeshService, unifiedMeshService)
            val state = ChatState(scope = scope)
            val dataManager = DataManager(application.applicationContext)
            val identityManager = SecureIdentityStateManager(application.applicationContext)
            val seenMessageStore = SeenMessageStore.getInstance(application.applicationContext)
            val conversationListPreferences =
                ConversationListPreferences.getInstance(application.applicationContext)
            val locationChannelManagerLazy = Lazy {
                LocationChannelManager.getInstance(application.applicationContext)
            }
            val nostrRelayManager = NostrRelayManager.getInstance(application.applicationContext)
            val placeFeedManager = PlaceFeedManager.getInstance()
            val groupRuntime = GroupRuntime.getInstance(application.applicationContext)
            val bridgeRuntime = BridgeRuntime.getInstance(application.applicationContext)
            val remoteMediaService = RemoteMediaService.getInstance(application.applicationContext)
            val powerManager = PowerManager.getInstance(application.applicationContext)
            val debugSettingsManager = DebugSettingsManager.getInstance()

            val messageManager = MessageManager(state)
            val channelManager = ChannelManager(
                state = state,
                messageManager = messageManager,
                dataManager = dataManager,
                coroutineScope = scope,
                strings = application.appStrings(),
                onSwitchToMeshLocation = {
                    runCatching { locationChannelManagerLazy.get().select(ChannelID.Mesh) }
                }
            )
            val noiseDelegate = object : NoiseSessionDelegate {
                override fun hasEstablishedSession(peerID: String): Boolean = try {
                    val m = meshAccess.unified
                    m.getPeerInfo(peerID)?.isConnected == true && m.hasEstablishedSession(peerID)
                } catch (_: Exception) {
                    false
                }

                override fun initiateHandshake(peerID: String) {
                    meshAccess.unified.initiateNoiseHandshake(peerID)
                }

                override fun getMyPeerID(): String = meshAccess.myPeerID
            }
            val privateChatManager = PrivateChatManager(
                state = state,
                messageManager = messageManager,
                dataManager = dataManager,
                noiseSessionDelegate = noiseDelegate,
                strings = application.appStrings(),
                hasReadReceiptBeenSent = { seenMessageStore.hasReadReceiptBeenSent(it) },
                markMessageReadLocally = { seenMessageStore.markReadLocally(it) }
            )
            val commandProcessor = CommandProcessor(
                state = state,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                strings = application.appStrings(),
                coroutineScope = scope
            )
            val notificationManager = NotificationManager(
                application.applicationContext,
                NotificationManagerCompat.from(application.applicationContext)
            )
            val verificationHandler = VerificationHandler(
                context = application.applicationContext,
                scope = scope,
                getMeshService = { meshAccess.unified },
                identityManager = identityManager,
                state = state,
                notificationManager = notificationManager,
                messageManager = messageManager
            )
            val mediaSendingManager = MediaSendingManager(
                state = state,
                messageManager = messageManager,
                channelManager = channelManager,
                scope = scope,
                internetMedia = remoteMediaService,
                getString = application.appStrings()::get,
                getMeshService = { meshAccess.unified }
            )
            val meshDelegateHandler = MeshDelegateHandler(
                state = state,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                notificationManager = notificationManager,
                coroutineScope = scope,
                onHapticFeedback = {
                    ChatViewModelUtils.triggerHapticFeedback(application.applicationContext)
                },
                getMyPeerID = { meshAccess.myPeerID },
                getMeshService = { meshAccess.unified },
                strings = application.appStrings(),
                markMessageReadLocally = { seenMessageStore.markReadLocally(it) }
            )
            val geohashSession = GeohashSession(
                application = application,
                state = state,
                messageManager = messageManager,
                dataManager = dataManager,
                notificationManager = notificationManager,
                channelManager = channelManager,
                locationChannelManagerLazy = locationChannelManagerLazy,
                nostrRelayManager = nostrRelayManager,
                placeFeedManager = placeFeedManager,
                sessionScope = sessionScope
            )
            val groupChatSession = GroupChatSession(
                application = application,
                groupRuntime = groupRuntime,
                state = state,
                sessionScope = sessionScope
            )
            val privateChatSession = PrivateChatSession(
                application = application,
                state = state,
                privateChatManager = privateChatManager,
                notificationManager = notificationManager,
                geohashSession = geohashSession,
                groupRuntime = groupRuntime,
                meshAccess = meshAccess,
                sessionScope = sessionScope
            )
            val contactFavorites = ContactFavorites(
                application = application,
                state = state,
                dataManager = dataManager,
                privateChatManager = privateChatManager,
                identityManager = identityManager,
                meshAccess = meshAccess
            )
            val conversationDirectory = ConversationDirectory(
                application = application,
                state = state,
                privateChatManager = privateChatManager,
                notificationManager = notificationManager,
                conversationListPreferences = conversationListPreferences,
                seenMessageStore = seenMessageStore,
                contactFavorites = contactFavorites,
                privateChatSession = privateChatSession,
                groupRuntime = groupRuntime,
                meshAccess = meshAccess,
                sessionScope = sessionScope
            )
            val messageSender = MessageSender(
                application = application,
                state = state,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                commandProcessor = commandProcessor,
                geohashSession = geohashSession,
                groupChatSession = groupChatSession,
                privateChatSession = privateChatSession,
                contactFavorites = contactFavorites,
                mediaSendingManager = mediaSendingManager,
                conversationListPreferences = conversationListPreferences,
                meshAccess = meshAccess,
                sessionScope = sessionScope
            )
            val chatSessionStartup = ChatSessionStartup(
                application = application,
                state = state,
                dataManager = dataManager,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                verificationHandler = verificationHandler,
                mediaSendingManager = mediaSendingManager,
                geohashSession = geohashSession,
                contactFavorites = contactFavorites,
                conversationDirectory = conversationDirectory,
                identityManager = identityManager,
                debugSettingsManager = debugSettingsManager,
                powerManager = powerManager,
                meshAccess = meshAccess,
                sessionScope = sessionScope
            )
            val chatMeshDelegate = ChatMeshDelegate(
                meshDelegateHandler = meshDelegateHandler,
                verificationHandler = verificationHandler,
                mediaSendingManager = mediaSendingManager
            )
            val panicClear = PanicClear(
                application = application,
                locationChannelManager = locationChannelManagerLazy,
                groupRuntime = groupRuntime,
                bridgeRuntime = bridgeRuntime,
                mediaSendingManager = mediaSendingManager,
                remoteMediaService = remoteMediaService,
                liveVoiceManager = com.bitchat.android.features.voice.LiveVoiceManager.getInstance(application),
                liveVideoManager = com.bitchat.android.features.video.LiveVideoManager.getInstance(application),
                geohashSession = geohashSession,
                meshAccess = meshAccess,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                messageSender = messageSender,
                conversationDirectory = conversationDirectory,
                chatSessionStartup = chatSessionStartup,
                sessionScope = sessionScope,
                cleanups = emptySet(),
                restarter = ProcessRestarter {}
            )
            return ChatViewModel(
                application = application,
                state = state,
                dataManager = dataManager,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                notificationManager = notificationManager,
                verificationHandler = verificationHandler,
                mediaSendingManager = mediaSendingManager,
                geohashSession = geohashSession,
                groupChatSession = groupChatSession,
                privateChatSession = privateChatSession,
                contactFavorites = contactFavorites,
                conversationDirectory = conversationDirectory,
                messageSender = messageSender,
                chatSessionStartup = chatSessionStartup,
                chatMeshDelegate = chatMeshDelegate,
                bridgeRuntime = bridgeRuntime,
                panicClear = panicClear,
                meshAccess = meshAccess
            )
        }
    }

    init {
        chatSessionStartup.start()
        com.bitchat.android.chess.ChessSessionManager.shared.attachContext(application)
        com.bitchat.android.chess.ChessSessionManager.shared.peerKeyResolver =
            com.bitchat.android.services.ContactDirectory::canonicalConversationId
        com.bitchat.android.chess.ChessSessionManager.shared.onSendWireMessage = { payload, targetPeerKey ->
            messageSender.sendPrivateMessageWithoutSelecting(targetPeerKey, payload) { accepted ->
                com.bitchat.android.chess.ChessSessionManager.shared.noteAdmission(payload, targetPeerKey, accepted)
                if (!accepted) recordFailedChessSend(targetPeerKey, payload)
            }
        }
        viewModelScope.launch {
            com.bitchat.android.services.AppStateStore.conversationStoreState.first {
                it !is com.bitchat.android.services.ConversationStoreState.Loading
            }
            var loaded = com.bitchat.android.services.AppStateStore.loadAllPrivateConversationHistories()
            while (!loaded) {
                delay(1_000)
                loaded = com.bitchat.android.services.AppStateStore.loadAllPrivateConversationHistories()
            }
            restoreChessSessionsFromHistory()
        }
    }

    // MARK: - Transport access
    val meshService: BluetoothMeshService get() = meshAccess.bluetooth
    val meshServiceFacade: MeshService get() = meshAccess.unified
    val myPeerID: String get() = meshAccess.myPeerID

    fun getMeshPeerFingerprint(peerID: String): String? = meshAccess.unified.getPeerFingerprint(peerID)
    fun getMeshPeerInfo(peerID: String): PeerInfo? = meshAccess.unified.getPeerInfo(peerID)
    fun initiateMeshHandshake(peerID: String) = meshAccess.unified.initiateNoiseHandshake(peerID)
    fun getDebugStatus(): String = meshAccess.unified.getDebugStatus()

    // MARK: - Reactive UI state
    val messages: StateFlow<List<BitchatMessage>> = state.messages
    val connectedPeers: StateFlow<List<String>> = state.connectedPeers
    val nickname: StateFlow<String> = state.nickname
    val isConnected: StateFlow<Boolean> = state.isConnected
    val privateChats: StateFlow<Map<String, List<BitchatMessage>>> = state.privateChats
    val selectedPrivateChatPeer: StateFlow<String?> = state.selectedPrivateChatPeer
    internal val conversationStoreState = AppStateStore.conversationStoreState
    internal val conversations: StateFlow<List<ConversationSummary>> = conversationDirectory.conversations
    val groups: StateFlow<List<BitchatGroup>> = groupChatSession.groups
    val joinedChannels: StateFlow<Set<String>> = state.joinedChannels
    val currentChannel: StateFlow<String?> = state.currentChannel
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> = state.channelMessages
    val unreadChannelMessages: StateFlow<Map<String, Int>> = state.unreadChannelMessages
    val passwordProtectedChannels: StateFlow<Set<String>> = state.passwordProtectedChannels
    val showPasswordPrompt: StateFlow<Boolean> = state.showPasswordPrompt
    val passwordPromptChannel: StateFlow<String?> = state.passwordPromptChannel
    val hasUnreadChannels = state.hasUnreadChannels
    val favoritePeers: StateFlow<Set<String>> = state.favoritePeers
    val peerFavoritedUs: StateFlow<Set<String>> = state.peerFavoritedUs
    val peerSessionStates: StateFlow<Map<String, String>> = state.peerSessionStates
    val peerFingerprints: StateFlow<Map<String, String>> = state.peerFingerprints
    val peerNicknames: StateFlow<Map<String, String>> = state.peerNicknames
    val peerRSSI: StateFlow<Map<String, Int>> = state.peerRSSI
    val peerDirect: StateFlow<Map<String, Boolean>> = state.peerDirect
    val showAppInfo: StateFlow<Boolean> = state.showAppInfo
    val showMeshPeerList: StateFlow<Boolean> = state.showMeshPeerList
    val privateChatSheetPeer: StateFlow<String?> = state.privateChatSheetPeer
    val showVerificationSheet: StateFlow<Boolean> = state.showVerificationSheet
    val showSecurityVerificationSheet: StateFlow<Boolean> = state.showSecurityVerificationSheet
    val verifiedFingerprints = verificationHandler.verifiedFingerprints
    val legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?> =
        mediaSendingManager.legacyPrivateMediaConsent
    val selectedLocationChannel: StateFlow<ChannelID?> = state.selectedLocationChannel
    val isTeleported: StateFlow<Boolean> = state.isTeleported
    val geohashPeople: StateFlow<List<GeoPerson>> = state.geohashPeople
    val teleportedGeo: StateFlow<Set<String>> = state.teleportedGeo
    val geohashParticipantCounts: StateFlow<Map<String, Int>> = state.geohashParticipantCounts
    val replyTargets: StateFlow<Map<String, ReplyTarget>> = messageSender.replyTargets
    val bridgeUiState: StateFlow<BridgeUiState> = bridgeRuntime.uiState
    val isNostrConnected: StateFlow<Boolean> = run {
        val relays = NostrRelayManager.getInstance(getApplication())
        relays.relays
            .map(relays::isDirectMessageRelayConnected)
            .distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = relays.isDirectMessageRelayConnected
            )
    }

    fun setBridgeEnabled(enabled: Boolean) {
        bridgeRuntime.setEnabled(enabled)
    }

    fun setBridgeNearbyOnly(nearbyOnly: Boolean) {
        bridgeRuntime.setNearbyOnly(nearbyOnly)
    }

    // Tracks recent group voice recorders by burst ID so composer inline mic holds preserve exact
    // duration and whether BLE live frames were actually emitted during the hold. Bounded to 8
    // entries; each recorder holds only applicationContext once stopped.
    private val groupRecordersByBurstID = object : LinkedHashMap<String, VoiceRecorder>() {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, VoiceRecorder>?
        ): Boolean = size > 8
    }

    // MARK: - Media & Voice
    /** [onDone] runs once the voice note is on screen, or cannot be sent. */
    fun sendVoiceNote(
        toPeerIDOrNull: String?, channelOrNull: String?, filePath: String, onDone: () -> Unit = {}
    ) {
        val context = getApplication<Application>().applicationContext
        val walkieOptions = if (
            GroupIds.isGroup(toPeerIDOrNull) &&
            LiveVoicePreferences.isEnabled(context)
        ) {
            LiveVoiceManager.burstIDFromVoiceFileName(File(filePath).name)?.let { burstIDHex ->
                val recorder = synchronized(groupRecordersByBurstID) {
                    groupRecordersByBurstID.remove(burstIDHex)
                }
                WalkieMediaSendOptions(
                    walkiePtt = WalkiePttPayload.fromBurstIdHex(
                        burstIDHex,
                        durationMs = recorder?.lastDurationMs ?: 0L
                    ),
                    streamedLiveOverMesh = recorder?.streamedLiveOverMesh ?: false
                )
            }
        } else {
            null
        }
        mediaSendingManager.sendVoiceNote(toPeerIDOrNull, channelOrNull, filePath, walkieOptions, onDone)
    }

    fun sendWalkieVoiceClip(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        clip: WalkieRecordedClip
    ) {
        val context = getApplication<Application>().applicationContext
        val burstIDHex = clip.burstIDHex
        if (burstIDHex != null) {
            synchronized(groupRecordersByBurstID) { groupRecordersByBurstID.remove(burstIDHex) }
        }
        val walkieOptions = if (
            GroupIds.isGroup(toPeerIDOrNull) &&
            LiveVoicePreferences.isEnabled(context) &&
            burstIDHex != null
        ) {
            val ptt = WalkiePttPayload.fromBurstIdHex(burstIDHex, clip.durationMs)
            WalkieMediaSendOptions(
                walkiePtt = ptt,
                streamedLiveOverMesh = clip.streamedLiveOverMesh
            )
        } else {
            null
        }
        mediaSendingManager.sendVoiceNote(toPeerIDOrNull, channelOrNull, clip.filePath, walkieOptions)
    }

    /** What waits to be sent in each chat, by [attachmentChat]. */
    val attachments: StateFlow<Map<String, ComposerAttachment>> = mediaSendingManager.attachments
    val waitingMediaConversationID: StateFlow<String?> = mediaSendingManager.waitingConversationID

    fun attach(peerID: String?, channel: String?, attachment: ComposerAttachment) =
        mediaSendingManager.attach(peerID, channel, attachment)

    fun removeAttachment(peerID: String?, channel: String?) =
        mediaSendingManager.removeAttachment(peerID, channel)

    fun sendAttachment(peerID: String?, channel: String?, onDone: () -> Unit) =
        mediaSendingManager.sendAttachment(peerID, channel, onDone)

    fun retryFailedPublicMedia(message: BitchatMessage) =
        mediaSendingManager.retryFailedPublic(message)

    fun createVoiceRecorder(toPeerIDOrNull: String?, channelOrNull: String?): VoiceRecorder {
        val context = getApplication<Application>().applicationContext
        val liveTarget = liveVoiceTarget(toPeerIDOrNull, channelOrNull)
        val burstID = if (GroupIds.isGroup(toPeerIDOrNull) && LiveVoicePreferences.isEnabled(context)) {
            VoiceBurstPacket.makeBurstID()
        } else {
            null
        }
        return VoiceRecorder(context, liveTarget, burstID = burstID).also { recorder ->
            if (burstID != null) {
                val hex = VoiceBurstPacket.burstIDHex(burstID)
                synchronized(groupRecordersByBurstID) {
                    groupRecordersByBurstID[hex] = recorder
                }
            }
        }
    }

    /**
     * Whether a hold to [toPeerIDOrNull] (or the public mesh, when null) would stream live right
     * now, rather than only sending a voice note on release.
     */
    fun canStreamLiveVoice(toPeerIDOrNull: String?): Boolean =
        liveVoiceTarget(toPeerIDOrNull, channelOrNull = null) != null

    /** How many members of a private group would hear a hold live right now. */
    fun groupLiveListenerCount(conversationID: String): Int =
        groupChatSession.liveListenerCount(conversationID)

    /** How many members of a private group can be reached over Nostr right now. */
    fun groupInternetListenerCount(conversationID: String): Int =
        groupChatSession.internetListenerCount(conversationID)

    /** How many members of a private group are reachable only over Nostr right now. */
    fun groupInternetOnlyListenerCount(conversationID: String): Int =
        groupChatSession.internetOnlyListenerCount(conversationID)

    /** Whether at least one member of a private group can be reached over Nostr right now. */
    fun canReachWalkieOverInternet(conversationID: String): Boolean =
        groupChatSession.canReachWalkieOverInternet(conversationID)

    /** Opens the sessions that live voice to a private group needs. */
    fun prepareGroupLiveVoice(conversationID: String) =
        groupChatSession.prepareLiveVoice(conversationID)

    private fun liveVoiceTarget(toPeerIDOrNull: String?, channelOrNull: String?): LiveVoiceTarget? {
        val context = getApplication<Application>().applicationContext
        if (!LiveVoicePreferences.isEnabled(context)) return null
        if (GroupIds.isGroup(toPeerIDOrNull)) {
            return groupChatSession.liveVoiceTarget(requireNotNull(toPeerIDOrNull))
        }
        val mesh = meshAccess.unified
        val recipientPeerID = toPeerIDOrNull?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)?.meshPeerID
        }
        return when {
            toPeerIDOrNull != null && recipientPeerID != null && mesh.hasEstablishedSession(recipientPeerID) ->
                LiveVoiceTarget { payload -> mesh.sendVoiceFrame(recipientPeerID, payload) }
            toPeerIDOrNull == null && channelOrNull == null && mesh.getActivePeerCount() > 0 ->
                LiveVoiceTarget { payload -> mesh.sendVoiceFrame(null, payload) }
            else -> null
        }
    }

    /**
     * Live video uses the same routes as live voice: an established Noise session for a DM,
     * or the public mesh with at least one peer. Returns null when the conversation cannot
     * carry a live stream (location channels, or no route), in which case only clips apply.
     */
    fun createLiveVideoTarget(toPeerIDOrNull: String?, channelOrNull: String?): LiveVideoTarget? {
        val mesh = meshAccess.unified
        val recipientPeerID = toPeerIDOrNull?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)?.meshPeerID
        }
        return when {
            toPeerIDOrNull != null && recipientPeerID != null && mesh.hasEstablishedSession(recipientPeerID) ->
                LiveVideoTarget.of(
                    send = { payload -> mesh.sendVideoFrame(recipientPeerID, payload) },
                    backlog = { mesh.liveSendBacklog(recipientPeerID) },
                    packetBudget = { mesh.liveSendPacketBudget(recipientPeerID) },
                    peerID = recipientPeerID
                )
            toPeerIDOrNull == null && channelOrNull == null && mesh.getActivePeerCount() > 0 ->
                LiveVideoTarget.of(
                    send = { payload -> mesh.sendVideoFrame(null, payload) },
                    backlog = { mesh.liveSendBacklog(null) },
                    packetBudget = { mesh.liveSendPacketBudget(null) }
                )
            else -> null
        }
    }

    /** Sends the recording of a live stream that has ended to the conversation it was shown in. */
    internal fun sendStreamRecording(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        path: String,
        onDone: () -> Unit = {}
    ) = mediaSendingManager.sendStreamRecording(toPeerIDOrNull, channelOrNull, path, onDone)

    internal val videoComposerActions = com.bitchat.android.ui.media.VideoComposerActions(
        canSendVideo = { peer, _ -> mediaSendingManager.canSendVideo(peer) },
        createLiveTarget = ::createLiveVideoTarget
    )

    fun cancelMediaSend(messageId: String) = mediaSendingManager.cancelMediaSend(messageId)
    fun approveLegacyPrivateMedia(requestId: String) = mediaSendingManager.approveLegacyPrivateMedia(requestId)
    fun cancelLegacyPrivateMedia(requestId: String) = mediaSendingManager.cancelLegacyPrivateMedia(requestId)

    // MARK: - Identity & Verification
    fun getCurrentNpub(): String? = try {
        NostrIdentityBridge.getCurrentNostrIdentity(getApplication())?.npub
    } catch (_: Exception) {
        null
    }

    fun buildMyQRString(nickname: String, npub: String?): String =
        VerificationService.buildMyQRString(nickname, npub) ?: ""

    fun isPeerVerified(peerID: String, verifiedFingerprints: Set<String>): Boolean {
        if (peerID.startsWith("nostr_") || peerID.startsWith("nostr:")) return false
        val fingerprint = verificationHandler.getPeerFingerprintForDisplay(peerID)
        return fingerprint != null && verifiedFingerprints.contains(fingerprint)
    }

    fun isNoisePublicKeyVerified(noisePublicKey: ByteArray, verifiedFingerprints: Set<String>): Boolean {
        val fingerprint = verificationHandler.fingerprintFromNoiseBytes(noisePublicKey)
        return verifiedFingerprints.contains(fingerprint)
    }

    fun unverifyFingerprint(peerID: String) = verificationHandler.unverifyFingerprint(peerID)
    val qrScan: StateFlow<QrScan?> = verificationHandler.qrScan
    fun scanQR(code: String) = verificationHandler.scanQR(code)
    fun clearQrScan() = verificationHandler.clearQrScan()
    fun getPeerFingerprintForDisplay(peerID: String): String? =
        verificationHandler.getPeerFingerprintForDisplay(peerID)
    fun getMyFingerprint(): String = verificationHandler.getMyFingerprint()
    fun resolvePeerDisplayNameForFingerprint(peerID: String): String =
        verificationHandler.resolvePeerDisplayNameForFingerprint(peerID)
    fun verifyFingerprintValue(fingerprint: String) = verificationHandler.verifyFingerprintValue(fingerprint)
    fun unverifyFingerprintValue(fingerprint: String) = verificationHandler.unverifyFingerprintValue(fingerprint)

    // MARK: - Nickname & Channels
    fun setNickname(newNickname: String) {
        state.setNickname(newNickname)
        dataManager.saveNickname(newNickname)
        meshAccess.unified.sendBroadcastAnnounce()
    }

    fun joinChannel(channel: String, password: String? = null): Boolean =
        channelManager.joinChannel(channel, password, meshAccess.myPeerID)

    fun hidePasswordPrompt() = channelManager.hidePasswordPrompt()
    fun switchToChannel(channel: String?) = channelManager.switchToChannel(channel)

    fun leaveChannel(channel: String) {
        channelManager.leaveChannel(channel)
        meshAccess.unified.sendMessage("left $channel", emptyList(), null)
    }

    // MARK: - Private Groups
    fun sendGroupMessage(content: String, groupPeerID: String, onAccepted: (Boolean) -> Unit = {}) =
        groupChatSession.sendGroupMessage(content, groupPeerID, onAccepted)

    fun handleGroupCommand(arguments: List<String>, onResult: (String) -> Unit) =
        groupChatSession.handleGroupCommand(arguments, privateChatSession::openGroup, onResult)

    fun createGroup(name: String, invitees: List<String>, onResult: (GroupCommandResult) -> Unit) =
        groupChatSession.createGroup(name, invitees, privateChatSession::openGroup, onResult)

    fun changeGroup(
        change: suspend GroupRuntime.() -> GroupCommandResult,
        onResult: (GroupCommandResult) -> Unit
    ) = groupChatSession.changeGroup(change, onResult)

    suspend fun groupInviteCandidates() = groupChatSession.inviteCandidates()
    suspend fun groupMemberRoutes(groupPeerID: String) = groupChatSession.memberRoutes(groupPeerID)

    // MARK: - Private Chat & Conversations
    suspend fun startPrivateChat(peerID: String) {
        privateChatSession.start(peerID)
    }

    fun endPrivateChat() = privateChatSession.end()

    fun endPrivateChatIfShowing(peerID: String) = privateChatSession.end(expectedConversationID = peerID)

    fun setVisiblePrivateChat(peerID: String?, owner: Any) =
        privateChatSession.setVisibleConversation(peerID, owner)

    internal val deletionNotice: StateFlow<ConversationDeletionNotice?> =
        conversationDirectory.deletionNotice

    internal fun deleteConversationWithUndo(conversationID: String, displayName: String) =
        conversationDirectory.deleteWithUndo(conversationID, displayName)

    internal fun undoConversationDeletion(notice: ConversationDeletionNotice.Deleted) =
        conversationDirectory.undoDeletion(notice)

    internal fun dismissDeletionNotice(notice: ConversationDeletionNotice) =
        conversationDirectory.dismissDeletionNotice(notice)

    internal suspend fun setConversationRead(conversationID: String, isRead: Boolean): Boolean =
        conversationDirectory.setConversationRead(conversationID, isRead)

    internal fun toggleConversationPinned(conversationID: String) =
        conversationDirectory.toggleConversationPinned(conversationID)

    internal val mutedConversationIDs: StateFlow<Set<String>> =
        conversationDirectory.mutedConversationIDs

    internal fun isConversationMuted(conversationID: String): Boolean =
        conversationDirectory.isConversationMuted(conversationID)

    internal fun toggleConversationMuted(conversationID: String) =
        conversationDirectory.toggleConversationMuted(conversationID)

    internal val conversationDrafts: StateFlow<Map<String, String>> =
        conversationDirectory.conversationDrafts

    internal fun conversationDraft(conversationID: String?): String =
        conversationDirectory.conversationDraft(conversationID)

    internal fun setConversationDraft(conversationID: String?, text: String) =
        conversationDirectory.setConversationDraft(conversationID, text)

    // MARK: - Messaging, Replies, Reactions, Mentions
    fun sendMessage(content: String, onAccepted: (Boolean) -> Unit = {}) =
        messageSender.sendMessage(content, onAccepted)

    fun sendPrivateMessageToPeer(peerKey: String, content: String) {
        messageSender.sendPrivateMessageWithoutSelecting(peerKey, content) { accepted ->
            if (com.bitchat.android.chess.ChessWireMessage.isChessWireMessage(content)) {
                com.bitchat.android.chess.ChessSessionManager.shared.noteAdmission(content, peerKey, accepted)
                if (!accepted) recordFailedChessSend(peerKey, content)
            }
        }
    }

    private fun recordFailedChessSend(peerKey: String, content: String) {
        val message = BitchatMessage(
            sender = nickname.value,
            content = content,
            timestamp = java.util.Date(),
            isRelay = false,
            isPrivate = true,
            senderPeerID = myPeerID,
            deliveryStatus = com.bitchat.android.model.DeliveryStatus.Failed("Message could not be sent"),
            author = com.bitchat.android.model.MessageAuthor.Me
        )
        viewModelScope.launch {
            messageManager.addPrivateMessageDurably(peerKey, message, forceRead = true)
        }
    }

    private fun restoreChessSessionsFromHistory() {
        val names = AppStateStore.privateConversationDisplayNames.value
        val packets = AppStateStore.privateMessages.value.flatMap { (peerKey, messages) ->
            messages.mapNotNull { message ->
                if (!com.bitchat.android.chess.ChessWireMessage.isChessWireMessage(message.content)) {
                    return@mapNotNull null
                }
                val local = message.isFromSelf(myPeerID)
                com.bitchat.android.chess.ChessHistoricalPacket(
                    raw = message.content,
                    messageID = message.id,
                    peerKey = com.bitchat.android.services.ContactDirectory.canonicalConversationId(peerKey),
                    senderName = if (local) names[peerKey] ?: peerKey else message.sender,
                    isLocal = local,
                    timestampMs = message.timestamp.time,
                    arrivalSequence = com.bitchat.android.services.PrivateMessageArrivalOrder.sequenceOf(message.id) ?: 0L,
                    receivedAtMs = com.bitchat.android.services.PrivateMessageArrivalOrder.receivedAtOf(message.id)
                        ?: message.timestamp.time
                )
            }
        }
        com.bitchat.android.chess.ChessSessionManager.shared.restoreHistoricalPackets(packets)
    }

    fun startReply(composer: String, target: ReplyTarget) = messageSender.startReply(composer, target)
    fun cancelReply(composer: String) = messageSender.cancelReply(composer)
    fun takeReply(composer: String): ReplyTarget? = messageSender.takeReply(composer)

    internal val timelineDrafts: TimelineDrafts get() = messageSender.timelineDrafts

    fun currentPublicTimeline(): PublicTimeline = messageSender.currentPublicTimeline()

    fun sendComposerMessage(
        composer: String,
        text: String,
        timeline: PublicTimeline? = null,
        reply: ReplyTarget? = takeReply(composer),
        onAccepted: (Boolean) -> Unit = {}
    ) = messageSender.sendComposerMessage(composer, text, timeline, reply, onAccepted)

    fun sendPrivateChatSheetComposerMessage(
        sheetPeerID: String,
        text: String,
        reply: ReplyTarget? = takeReply(com.bitchat.android.ui.replies.privateComposerKey(sheetPeerID)),
        onAccepted: (Boolean) -> Unit = {}
    ) = messageSender.sendPrivateChatSheetComposerMessage(sheetPeerID, text, reply, onAccepted)

    fun retryFailedMessage(message: BitchatMessage, conversationPeerID: String) {
        if (com.bitchat.android.chess.ChessWireMessage.isChessWireMessage(message.content)) {
            viewModelScope.launch {
                val stored = messageManager.persistPrivateMessageAndWait(
                    conversationPeerID,
                    message,
                    forceRead = true
                )
                if (!stored) return@launch
                messageSender.retryFailedMessage(message, conversationPeerID)
            }
            return
        }
        messageSender.retryFailedMessage(message, conversationPeerID)
    }

    fun toggleReaction(message: BitchatMessage, emoji: String, conversationPeerID: String? = null) =
        messageSender.toggleReaction(message, emoji, conversationPeerID)

    fun sendPrivateChatSheetMessage(
        sheetPeerID: String,
        content: String,
        onAccepted: (Boolean) -> Unit = {}
    ) = messageSender.sendPrivateChatSheetMessage(sheetPeerID, content, onAccepted)

    /** Who can be mentioned in the public chat on screen. */
    internal fun publicMentionCandidates(): List<String> =
        if (state.getCurrentChannelValue() == null && selectedLocationChannel.value is ChannelID.Location) {
            geohashMentionCandidates(
                people = geohashPeople.value,
                myNickname = state.getNicknameValue(),
                isPubkeyBlocked = ::isGeohashPubkeyBlocked
            )
        } else {
            nearbyMentionCandidates() +
                bridgedMentionCandidates(bridgeUiState.value, ::isGeohashPubkeyBlocked)
        }

    /**
     * Who can be mentioned in a private chat: the members of a group, or [partnerName] and then
     * whoever is nearby. Nobody else is named in a chat with someone from a location channel.
     */
    internal fun privateMentionCandidates(
        peerID: String,
        partnerName: String,
        isLocationContact: Boolean
    ): List<String> = when {
        GroupIds.isGroup(peerID) -> groups.value.firstOrNull { it.peerID == peerID }
            ?.let { groupMentionCandidates(it, getMyFingerprint()) }
            .orEmpty()
        isLocationContact -> listOf(partnerName)
        else -> listOf(partnerName) + nearbyMentionCandidates()
    }

    private fun nearbyMentionCandidates(): List<String> = meshMentionCandidates(
        peerNicknames = meshServiceFacade.getPeerNicknames(),
        myPeerID = meshServiceFacade.myPeerID,
        isPeerBlocked = privateChatManager::isPeerBlocked
    )

    // MARK: - Favorites & Peer Lookup
    fun getPeerIDForNickname(nickname: String): String? = contactFavorites.getPeerIDForNickname(nickname)
    fun toggleFavorite(peerID: String) = contactFavorites.toggleFavorite(peerID)
    fun isFavorite(peerID: String): Boolean = chatMeshDelegate.isFavorite(peerID)
    internal fun canFavorite(peerID: String): Boolean = privateChatManager.canFavorite(peerID)
    internal fun canBlock(peerID: String): Boolean = privateChatManager.canBlock(peerID)
    suspend fun buildMyFriendInvite(): FriendInvite? = contactFavorites.buildMyFriendInvite()
    suspend fun buildGroupInvite(group: BitchatGroup): GroupInvite? = contactFavorites.buildGroupInvite(group)
    /** Goes through with it also if the page that asked is closed meanwhile. */
    suspend fun acceptInvite(rawText: String): FriendInviteAcceptResult = withContext(NonCancellable) {
        val result = contactFavorites.acceptInvite(rawText)
        val invite = (result as? FriendInviteAcceptResult.Accepted)?.invite as? GroupInvite
            ?: return@withContext result
        // The chat with the inviter opens next. Without this it would look as if we had joined.
        messageManager.addPrivateMessageNoUnread(
            result.conversationID,
            BitchatMessage.appNotice(
                content = getApplication<Application>().appStrings()
                    .get(R.string.group_invite_accepted, invite.groupName, invite.nickname),
                isPrivate = true,
                senderPeerID = result.conversationID
            )
        )
        result
    }

    // MARK: - Notifications & Sheet Visibility
    fun setCurrentPrivateChatPeer(peerID: String?) = notificationManager.setCurrentPrivateChatPeer(peerID)
    fun setCurrentGeohash(geohash: String?) = notificationManager.setCurrentGeohash(geohash)
    fun clearNotificationsForSender(peerID: String) = notificationManager.clearNotificationsForSender(peerID)
    fun clearNotificationsForGeohash(geohash: String) = notificationManager.clearNotificationsForGeohash(geohash)
    fun clearMeshMentionNotifications() = notificationManager.clearMeshMentionNotifications()

    fun showVerificationSheet() = state.setShowVerificationSheet(true)
    fun hideVerificationSheet() = state.setShowVerificationSheet(false)
    fun showSecurityVerificationSheet() = state.setShowSecurityVerificationSheet(true)
    fun hideSecurityVerificationSheet() = state.setShowSecurityVerificationSheet(false)
    fun showMeshPeerList() = state.setShowMeshPeerList(true)
    fun hideMeshPeerList() = state.setShowMeshPeerList(false)
    val pendingCrewRadarPeer: StateFlow<String?> = privateChatSession.pendingCrewRadarPeer

    /** The chat whose whole history is loaded; see [PrivateChatSession.loadedConversationID]. */
    val loadedConversationID: StateFlow<String?> = privateChatSession.loadedConversationID

    fun isSameConversation(first: String, second: String): Boolean =
        privateChatSession.isSameConversation(first, second)
    fun showPrivateChatSheet(
        peerID: String,
        openCrewRadar: Boolean = false,
        onOpening: () -> Unit = {}
    ) = privateChatSession.showSheet(peerID, openCrewRadar, onOpening)
    /** Makes a chat behind one of its pages the active one again; see [PrivateChatSession.resume]. */
    suspend fun resumePrivateChat(peerID: String) = privateChatSession.resume(peerID)

    /** See [VerificationHandler.rememberNameOf]. */
    fun rememberNameOf(fingerprint: String, nickname: String) =
        verificationHandler.rememberNameOf(fingerprint, nickname)

    internal fun isOwnMessage(message: BitchatMessage): Boolean =
        message.isFromSelf(myPeerID)

    /** The photos, videos and files of a private chat that are on this phone, the latest first. */
    internal suspend fun sharedMedia(conversationID: String): List<SharedMediaItem> =
        withContext(Dispatchers.IO) {
            sharedMediaIn(AppStateStore.privatePhotosAndFiles(conversationID), ::isOwnMessage).mapNotNull { item ->
                val file = File(item.path)
                if (file.isFile) item.copy(size = file.length()) else null
            }
        }
    fun cancelPendingChatOpen() = privateChatSession.cancelPendingOpen()
    fun showCrewRadar(peerID: String) = privateChatSession.showCrewRadar(peerID)
    fun consumePendingCrewRadar(peerID: String): Boolean =
        privateChatSession.consumePendingCrewRadar(peerID)
    fun hidePrivateChatSheet() = privateChatSession.hideSheet()
    fun showAppInfo() = state.setShowAppInfo(true)
    fun hideAppInfo() = state.setShowAppInfo(false)

    // MARK: - Geohash
    fun geohashParticipantCount(geohash: String): Int = geohashSession.geohashParticipantCount(geohash)
    fun beginGeohashSampling(
        liveLocationGeohashes: Collection<String>,
        userSelectedGeohashes: Collection<String>
    ) = geohashSession.beginGeohashSampling(liveLocationGeohashes, userSelectedGeohashes)
    fun endGeohashSampling() = geohashSession.endGeohashSampling()
    fun isPersonTeleported(pubkeyHex: String): Boolean = geohashSession.isPersonTeleported(pubkeyHex)
    fun startGeohashDM(pubkeyHex: String, onOpening: () -> Unit = {}) =
        geohashSession.startGeohashDM(pubkeyHex) { privateChatSession.showSheet(it, onOpening = onOpening) }
    fun startGeohashDMByNickname(nickname: String) =
        geohashSession.startGeohashDMByNickname(nickname, privateChatSession::showSheet)
    fun startGeohashDMByShortId(shortId: String) =
        geohashSession.startGeohashDMByShortId(shortId, privateChatSession::showSheet)
    /** Their conversation, for a page about them. It opens no chat. */
    internal fun findGeohashPerson(pubkeyHex: String, onFound: (conversationID: String) -> Unit) =
        geohashSession.startGeohashDM(pubkeyHex, onFound)
    internal fun findGeohashPersonByNickname(nickname: String, onFound: (conversationID: String) -> Unit) =
        geohashSession.startGeohashDMByNickname(nickname, onFound)
    internal fun findGeohashPersonByShortId(shortId: String, onFound: (conversationID: String) -> Unit) =
        geohashSession.startGeohashDMByShortId(shortId, onFound)
    fun selectLocationChannel(channel: ChannelID) = geohashSession.selectLocationChannel(channel)
    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) =
        geohashSession.blockUserInGeohash(targetNickname, pubkeyHex)

    /**
     * Block a bridged `#mesh` author by their authenticated Nostr pubkey so subsequent bridged and
     * geohash events from that sender are suppressed without touching local mesh peers.
     */
    fun blockBridgedUser(targetNickname: String, pubkeyHex: String) {
        if (pubkeyHex.isBlank()) return
        geohashSession.blockPubkey(pubkeyHex)
        messageManager.addSystemMessage(getApplication<Application>().appStrings().get(R.string.cmd_blocked, targetNickname))
    }

    /** Blocks whoever wrote from [peerID], also once they are gone, and says so in the chat. */
    internal fun blockMeshUser(targetNickname: String, peerID: String) {
        if (!blockConversation(peerID)) return
        messageManager.addSystemMessageToActiveTimeline(
            getApplication<Application>().appStrings().get(R.string.cmd_blocked, targetNickname)
        )
    }

    /**
     * Blocks the other side of a private conversation under every identity we know: the mesh
     * fingerprint and the Nostr keys they post with. Closes their chat. False when we know neither.
     */
    internal fun blockConversation(peerID: String): Boolean = privateChatSession.blockPerson(peerID)

    /** Lifts every block that [PrivateChatManager.isPeerBlocked] finds. */
    internal fun unblockConversation(peerID: String) {
        privateChatSession.unblockPerson(peerID)
    }

    internal fun isConversationBlocked(peerID: String): Boolean = privateChatManager.isPeerBlocked(peerID)

    /** Everyone behind the block lists, whichever identity they were blocked by. */
    internal suspend fun blockedPeople(): List<BlockedPerson> = withContext(Dispatchers.Default) {
        fun nameOf(conversationID: String?) = conversationID?.let(verificationHandler::knownPeerName)
        blockedPeopleFrom(
            fingerprints = dataManager.blockedUsers,
            pubkeys = dataManager.geohashBlockedUsers,
            pubkeysOf = { fingerprint ->
                ContactIdentityResolver.contactConversationIdForFingerprint(fingerprint)
                    ?.let(privateChatManager::nostrPubkeysOf)
                    .orEmpty()
            },
            nameOfFingerprint = {
                nameOf(ContactIdentityResolver.contactConversationIdForFingerprint(it))
            },
            nameOfPubkey = { pubkey ->
                nameOf("nostr_${pubkey.take(16)}")
                    ?: geohashSession.displayNameForNostrPubkeyUI(pubkey).takeUnless { it == "anon" }
            }
        )
    }

    internal fun unblock(person: BlockedPerson) {
        person.fingerprint
            ?.let(ContactIdentityResolver::contactConversationIdForFingerprint)
            ?.let(::unblockConversation)
        person.pubkey?.let(geohashSession::unblockPubkey)
    }

    fun getBlockedNostrPubkeys(): Set<String> =
        dataManager.geohashBlockedUsers.mapTo(HashSet()) { it.lowercase() }

    fun blockPlaceFeedAuthor(pubkeyHex: String) = geohashSession.blockPubkey(pubkeyHex)

    fun unblockPlaceFeedAuthor(pubkeyHex: String) = geohashSession.unblockPubkey(pubkeyHex)

    /** True when this Nostr pubkey is blocked for geohash/location chats. */
    fun isGeohashPubkeyBlocked(pubkeyHex: String): Boolean =
        dataManager.isGeohashUserBlocked(pubkeyHex.lowercase())
    fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String =
        geohashSession.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
    fun peerIdentityForMeshPeer(peerID: String): PeerIdentity = PeerIdentity.mesh(peerID)
    fun peerIdentityForNostrPubkey(pubkeyHex: String): PeerIdentity =
        geohashSession.peerIdentityForNostrPubkey(pubkeyHex)

    // MARK: - Back Navigation
    fun handleBackPressed(): Boolean {
        return when {
            state.getShowAppInfoValue() -> {
                hideAppInfo()
                true
            }
            state.getShowPasswordPromptValue() -> {
                state.setShowPasswordPrompt(false)
                state.setPasswordPromptChannel(null)
                true
            }
            state.getSelectedPrivateChatPeerValue() != null || state.getPrivateChatSheetPeerValue() != null -> {
                endPrivateChat()
                true
            }
            state.getCurrentChannelValue() != null -> {
                switchToChannel(null)
                true
            }
            else -> false
        }
    }

    // MARK: - Emergency Clear (Fail-closed SandboxWipe + fresh process restart)
    fun panicClearAllData() {
        panicClear.launch()
    }
}
