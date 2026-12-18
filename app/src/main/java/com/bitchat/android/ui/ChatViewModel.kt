package com.bitchat.android.ui

import android.app.Application
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DeletedPrivateConversation
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.services.VerificationService
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.ui.reactions.emoji.clearEmojiPickerHistory
import com.bitchat.android.ui.session.ChatMeshDelegate
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.ChatSessionStartup
import com.bitchat.android.ui.session.ContactFavorites
import com.bitchat.android.ui.session.ConversationDirectory
import com.bitchat.android.ui.session.GeohashSession
import com.bitchat.android.ui.session.GroupChatSession
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.ui.session.PrivateChatSession
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.random.Random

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
    private val commandProcessor: CommandProcessor,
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
    private val groupRuntime: GroupRuntime,
    private val bridgeRuntime: BridgeRuntime,
    private val remoteMediaService: RemoteMediaService,
    private val locationChannelManager: Lazy<LocationChannelManager>,
    private val conversationListPreferences: ConversationListPreferences,
    private val seenMessageStore: SeenMessageStore,
    private val identityManager: SecureIdentityStateManager,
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
                hasReadReceiptBeenSent = { seenMessageStore.hasReadReceiptBeenSent(it) },
                markMessageReadLocally = { seenMessageStore.markReadLocally(it) }
            )
            val commandProcessor = CommandProcessor(
                state = state,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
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
                getString = application::getString,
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
                state = state,
                privateChatManager = privateChatManager,
                notificationManager = notificationManager,
                conversationListPreferences = conversationListPreferences,
                seenMessageStore = seenMessageStore,
                contactFavorites = contactFavorites,
                geohashSession = geohashSession,
                privateChatSession = privateChatSession,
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
                seenMessageStore = seenMessageStore,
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
            return ChatViewModel(
                application = application,
                state = state,
                dataManager = dataManager,
                messageManager = messageManager,
                channelManager = channelManager,
                privateChatManager = privateChatManager,
                commandProcessor = commandProcessor,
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
                groupRuntime = groupRuntime,
                bridgeRuntime = bridgeRuntime,
                remoteMediaService = remoteMediaService,
                locationChannelManager = locationChannelManagerLazy,
                conversationListPreferences = conversationListPreferences,
                seenMessageStore = seenMessageStore,
                identityManager = identityManager,
                meshAccess = meshAccess
            )
        }
    }

    init {
        chatSessionStartup.start()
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
    val unreadPrivateMessages: StateFlow<Set<String>> = state.unreadPrivateMessages
    internal val conversationStoreState = AppStateStore.conversationStoreState
    internal val conversations: StateFlow<List<ConversationSummary>> = conversationDirectory.conversations
    val groups: StateFlow<List<BitchatGroup>> = groupChatSession.groups
    val unseenGroupIDs: StateFlow<Set<String>> = groupChatSession.unseenGroupIDs
    val joinedChannels: StateFlow<Set<String>> = state.joinedChannels
    val currentChannel: StateFlow<String?> = state.currentChannel
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> = state.channelMessages
    val unreadChannelMessages: StateFlow<Map<String, Int>> = state.unreadChannelMessages
    val passwordProtectedChannels: StateFlow<Set<String>> = state.passwordProtectedChannels
    val showPasswordPrompt: StateFlow<Boolean> = state.showPasswordPrompt
    val passwordPromptChannel: StateFlow<String?> = state.passwordPromptChannel
    val hasUnreadChannels = state.hasUnreadChannels
    val hasUnreadPrivateMessages = state.hasUnreadPrivateMessages
    val showCommandSuggestions: StateFlow<Boolean> = state.showCommandSuggestions
    val commandSuggestions: StateFlow<List<CommandSuggestion>> = state.commandSuggestions
    val showMentionSuggestions: StateFlow<Boolean> = state.showMentionSuggestions
    val mentionSuggestions: StateFlow<List<String>> = state.mentionSuggestions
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

    fun setBridgeEnabled(enabled: Boolean) {
        bridgeRuntime.setEnabled(enabled)
    }

    fun setBridgeNearbyOnly(nearbyOnly: Boolean) {
        bridgeRuntime.setNearbyOnly(nearbyOnly)
    }

    // MARK: - Media & Voice
    fun sendVoiceNote(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) =
        mediaSendingManager.sendVoiceNote(toPeerIDOrNull, channelOrNull, filePath)

    fun createVoiceRecorder(toPeerIDOrNull: String?, channelOrNull: String?): VoiceRecorder {
        val context = getApplication<Application>().applicationContext
        return VoiceRecorder(context, liveVoiceTarget(toPeerIDOrNull, channelOrNull))
    }

    /**
     * Whether a hold to [toPeerIDOrNull] (or the public mesh, when null) would stream live right
     * now, rather than only sending a voice note on release.
     */
    fun canStreamLiveVoice(toPeerIDOrNull: String?): Boolean =
        liveVoiceTarget(toPeerIDOrNull, channelOrNull = null) != null

    private fun liveVoiceTarget(toPeerIDOrNull: String?, channelOrNull: String?): LiveVoiceTarget? {
        val context = getApplication<Application>().applicationContext
        if (!LiveVoicePreferences.isEnabled(context)) return null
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

    fun sendFileNote(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) =
        mediaSendingManager.sendFileNote(toPeerIDOrNull, channelOrNull, filePath)

    fun sendImageNote(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) =
        mediaSendingManager.sendImageNote(toPeerIDOrNull, channelOrNull, filePath)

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
    fun beginQRVerification(qr: VerificationService.VerificationQR): Boolean =
        verificationHandler.beginQRVerification(qr)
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

    fun findMessageById(messageID: String?): BitchatMessage? {
        if (messageID == null) return null
        state.messages.value.lastOrNull { it.id == messageID }?.let { return it }
        state.channelMessages.value.values.forEach { list ->
            list.lastOrNull { it.id == messageID }?.let { return it }
        }
        state.privateChats.value.values.forEach { list ->
            list.lastOrNull { it.id == messageID }?.let { return it }
        }
        return null
    }

    internal suspend fun deletePrivateConversation(peerOrConversationID: String): DeletedPrivateConversation? =
        conversationDirectory.deletePrivateConversation(peerOrConversationID)

    internal suspend fun restoreDeletedConversation(deletion: DeletedPrivateConversation): Boolean =
        conversationDirectory.restoreDeletedConversation(deletion)

    internal suspend fun setConversationRead(conversationID: String, isRead: Boolean): Boolean =
        conversationDirectory.setConversationRead(conversationID, isRead)

    internal fun toggleConversationPinned(conversationID: String) =
        conversationDirectory.toggleConversationPinned(conversationID)

    internal fun toggleConversationMuted(conversationID: String) =
        conversationDirectory.toggleConversationMuted(conversationID)

    internal fun conversationDraft(conversationID: String?): String =
        conversationDirectory.conversationDraft(conversationID)

    internal fun setConversationDraft(conversationID: String?, text: String) =
        conversationDirectory.setConversationDraft(conversationID, text)

    fun openLatestUnreadPrivateChat() {
        conversationDirectory.openLatestUnreadPrivateChat()
    }

    // MARK: - Messaging, Replies, Reactions, Autocomplete
    fun sendMessage(content: String, onAccepted: (Boolean) -> Unit = {}) =
        messageSender.sendMessage(content, onAccepted)

    fun startReply(composer: String, target: ReplyTarget) = messageSender.startReply(composer, target)
    fun cancelReply(composer: String) = messageSender.cancelReply(composer)

    fun sendComposerMessage(composer: String, text: String, onAccepted: (Boolean) -> Unit = {}) =
        messageSender.sendComposerMessage(composer, text, onAccepted)

    fun sendPrivateChatSheetComposerMessage(
        sheetPeerID: String,
        text: String,
        onAccepted: (Boolean) -> Unit = {}
    ) = messageSender.sendPrivateChatSheetComposerMessage(sheetPeerID, text, onAccepted)

    fun toggleReaction(message: BitchatMessage, emoji: String, conversationPeerID: String? = null) =
        messageSender.toggleReaction(message, emoji, conversationPeerID)

    fun sendPrivateChatSheetMessage(
        sheetPeerID: String,
        content: String,
        onAccepted: (Boolean) -> Unit = {}
    ) = messageSender.sendPrivateChatSheetMessage(sheetPeerID, content, onAccepted)

    fun updateCommandSuggestions(input: String) = commandProcessor.updateCommandSuggestions(input)
    fun clearSuggestions() = commandProcessor.clearSuggestions()
    fun selectCommandSuggestion(suggestion: CommandSuggestion): String =
        commandProcessor.selectCommandSuggestion(suggestion)
    fun updateMentionSuggestions(input: String) =
        messageSender.updateMentionSuggestions(input, ::isGeohashPubkeyBlocked)
    fun selectMentionSuggestion(nickname: String, currentText: String): String =
        commandProcessor.selectMentionSuggestion(nickname, currentText)

    // MARK: - Favorites & Peer Lookup
    fun getPeerIDForNickname(nickname: String): String? = contactFavorites.getPeerIDForNickname(nickname)
    fun toggleFavorite(peerID: String) = contactFavorites.toggleFavorite(peerID)
    fun isFavorite(peerID: String): Boolean = chatMeshDelegate.isFavorite(peerID)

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
    fun showPrivateChatSheet(peerID: String) = privateChatSession.showSheet(peerID)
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
    fun startGeohashDM(pubkeyHex: String) = geohashSession.startGeohashDM(pubkeyHex, privateChatSession::showSheet)
    fun startGeohashDMByNickname(nickname: String) =
        geohashSession.startGeohashDMByNickname(nickname, privateChatSession::showSheet)
    fun startGeohashDMByShortId(shortId: String) =
        geohashSession.startGeohashDMByShortId(shortId, privateChatSession::showSheet)
    fun selectLocationChannel(channel: ChannelID) = geohashSession.selectLocationChannel(channel)
    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) =
        geohashSession.blockUserInGeohash(targetNickname, pubkeyHex)

    /**
     * Block a bridged `#mesh` author by their authenticated Nostr pubkey so subsequent bridged and
     * geohash events from that sender are suppressed without touching local mesh peers.
     */
    fun blockBridgedUser(targetNickname: String, pubkeyHex: String) {
        val pubkey = pubkeyHex.trim().lowercase()
        if (pubkey.isEmpty()) return
        dataManager.addGeohashBlockedUser(pubkey)
        messageManager.removeBridgedMessagesFromSender(pubkey)
        messageManager.removeGeohashMessagesFromSender(pubkey)
        bridgeRuntime.onSenderBlocked(pubkey)
        messageManager.addSystemMessage("blocked $targetNickname")
    }

    fun getBlockedNostrPubkeys(): Set<String> =
        dataManager.geohashBlockedUsers.mapTo(HashSet()) { it.lowercase() }

    fun blockPlaceFeedAuthor(pubkeyHex: String) {
        val normalized = pubkeyHex.trim().lowercase()
        if (normalized.isEmpty()) return
        dataManager.addGeohashBlockedUser(normalized)
        messageManager.removeGeohashMessagesFromSender(normalized)
        messageManager.removeBridgedMessagesFromSender(normalized)
        bridgeRuntime.onSenderBlocked(normalized)
    }

    fun unblockPlaceFeedAuthor(pubkeyHex: String) {
        val normalized = pubkeyHex.trim().lowercase()
        if (normalized.isEmpty()) return
        dataManager.removeGeohashBlockedUser(normalized)
    }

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

    // MARK: - Emergency Clear (replaced by fail-closed SandboxWipe + restart in Stage 5)
    private var panicClearInProgress = false

    fun panicClearAllData() {
        if (panicClearInProgress) return
        panicClearInProgress = true
        viewModelScope.launch {
            try {
                performPanicClearAllData()
            } finally {
                panicClearInProgress = false
            }
        }
    }

    private suspend fun performPanicClearAllData() {
        Log.w(TAG, "🚨 PANIC MODE ACTIVATED - Clearing all sensitive data")
        runCatching { locationChannelManager.get().disableLocationServices() }
        groupRuntime.suspendForPanic()
        mediaSendingManager.clearPendingPrivateMediaConsent()

        chatSessionStartup.resetIdentityCache()
        runCatching { meshAccess.unified.clearAllInternalData() }
        val conversationsCleared = AppStateStore.panicClearPrivateConversations()

        remoteMediaService.cancelAll()

        AppStateStore.clear()
        messageManager.clearAllMessages()
        channelManager.clearAllChannels()
        privateChatManager.clearAllPrivateChats()
        dataManager.clearAllData()
        conversationListPreferences.clearAll()
        messageSender.clearAllReplies()

        var wipeComplete = true

        if (!groupRuntime.wipe()) {
            Log.e(TAG, "Private-group panic wipe could not be completed")
            wipeComplete = false
        }
        if (!bridgeRuntime.wipe()) {
            Log.e(TAG, "Mesh-bridge panic wipe could not be completed")
            wipeComplete = false
        }
        try { seenMessageStore.clear() } catch (_: Exception) { wipeComplete = false }
        try { MessageRouter.tryGetInstance()?.clearAll() } catch (_: Exception) { wipeComplete = false }
        SpamFilter.shared.reset()
        if (!clearEmojiPickerHistory(getApplication())) wipeComplete = false
        if (!clearAllCryptographicData()) wipeComplete = false

        notificationManager.clearAllNotifications(removeConversationShortcuts = true)
        if (!FileUtils.clearAllMedia(getApplication())) wipeComplete = false

        try {
            try {
                GeohashBookmarksStore.getInstance(getApplication()).clearAll()
            } catch (_: Exception) {
                wipeComplete = false
            }
            try {
                locationChannelManager.get().clearPersistedChannel()
            } catch (_: Exception) {
                wipeComplete = false
            }
            if (!geohashSession.panicReset(reconnectRelays = conversationsCleared)) wipeComplete = false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reset Nostr/geohash: ${e.message}")
            wipeComplete = false
        }

        val newNickname = "anon${Random.nextInt(1000, 9999)}"
        state.setNickname(newNickname)
        dataManager.saveNickname(newNickname)

        if (!conversationsCleared) {
            Log.e(TAG, "🚨 PANIC MODE INCOMPLETE - conversation database wipe failed")
            messageManager.addSystemMessage(
                getApplication<Application>().getString(R.string.system_panic_incomplete)
            )
            return
        }

        AppStateStore.resumePrivateConversationsAfterPanic()
        groupRuntime.resumeAfterPanic()
        recreateMeshServiceAfterPanic()

        val outcome = if (wipeComplete) {
            R.string.system_panic_completed
        } else {
            Log.e(TAG, "🚨 PANIC MODE INCOMPLETE - a wipe stage did not confirm")
            R.string.system_panic_incomplete
        }
        messageManager.addSystemMessage(getApplication<Application>().getString(outcome))
        Log.w(TAG, "🚨 PANIC MODE COMPLETED - New identity: ${meshAccess.myPeerID}")
    }

    private fun recreateMeshServiceAfterPanic() {
        val oldPeerID = meshAccess.myPeerID
        MeshServiceHolder.clear()
        val freshMeshService = MeshServiceHolder.getOrCreate(getApplication())
        val freshUnifiedMeshService = MeshServiceHolder.getUnifiedOrCreate(getApplication())
        meshAccess.replaceForPanic(freshMeshService, freshUnifiedMeshService)
        freshUnifiedMeshService.delegate = chatMeshDelegate
        freshUnifiedMeshService.startServices()
        freshUnifiedMeshService.sendBroadcastAnnounce()
        Log.d(TAG, "✅ Mesh service recreated. Old peerID: $oldPeerID, New peerID: ${meshAccess.myPeerID}")
    }

    private fun clearAllCryptographicData(): Boolean {
        var cleared = true
        try {
            if (!meshAccess.unified.clearAllEncryptionData()) cleared = false
            try {
                if (!identityManager.clearIdentityData()) cleared = false
                if (!identityManager.clearSecureValuesSynchronously("favorite_relationships", "favorite_peerid_index")) {
                    cleared = false
                }
            } catch (e: Exception) {
                Log.e(TAG, "❌ Failed to clear secure identity state: ${e.message}")
                cleared = false
            }
            try {
                FavoritesPersistenceService.shared.clearAllFavorites()
            } catch (_: Exception) {
                cleared = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Error clearing cryptographic data: ${e.message}")
            cleared = false
        }
        return cleared
    }
}
