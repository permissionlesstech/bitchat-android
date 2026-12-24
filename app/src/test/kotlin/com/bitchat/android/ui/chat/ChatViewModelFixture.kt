package com.bitchat.android.ui.chat

import android.app.Application
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.ChatViewModelUtils
import com.bitchat.android.chat.MeshDelegateHandler
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NoiseSessionDelegate
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.VerificationHandler
import com.bitchat.android.chat.command.CommandProcessor
import com.bitchat.android.chat.media.MediaSendingManager
import com.bitchat.android.chat.session.ChatMeshDelegate
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.ChatSessionStartup
import com.bitchat.android.chat.session.ContactFavorites
import com.bitchat.android.chat.session.ConversationDirectory
import com.bitchat.android.chat.session.GeohashSession
import com.bitchat.android.chat.session.GroupChatSession
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.chat.session.MessageSender
import com.bitchat.android.chat.session.PrivateChatSession
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.language.appStrings
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.panic.PanicClear
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.services.routing.MessageRouterAccess
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope

/** A real [ChatViewModel] with its whole session, built without the Hilt test runner to stay fast. */
internal fun createChatViewModelForTest(
    application: Application,
    bluetoothMeshService: BluetoothMeshService,
    unifiedMeshService: MeshService,
    scope: CoroutineScope
): ChatViewModel {
    val sessionScope = ChatSessionScope.forTest(scope)
    val meshAccess = MeshAccess.forTest(bluetoothMeshService, unifiedMeshService)
    val state = ChatState(scope = scope, appStateStore = AppStateStore)
    val routerAccess = MessageRouterAccess(application.applicationContext)
    val favoritesAccess = FavoritesAccess(application.applicationContext)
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

    val messageManager = MessageManager(state, AppStateStore)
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
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess,
        hasReadReceiptBeenSent = { seenMessageStore.hasReadReceiptBeenSent(it) },
        markMessageReadLocally = { seenMessageStore.markReadLocally(it) }
    )
    val commandProcessor = CommandProcessor(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = privateChatManager,
        strings = application.appStrings(),
        routerAccess = routerAccess,
        coroutineScope = scope
    )
    val notificationManager = NotificationManager.create(application.applicationContext)
    val verificationHandler = VerificationHandler(
        context = application.applicationContext,
        scope = scope,
        getMeshService = { meshAccess.unified },
        identityManager = identityManager,
        state = state,
        notificationManager = notificationManager,
        messageManager = messageManager,
        favoritesAccess = favoritesAccess,
        appStateStore = AppStateStore
    )
    val mediaSendingManager = MediaSendingManager(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        scope = scope,
        internetMedia = remoteMediaService,
        appStateStore = AppStateStore,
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
        routerAccess = routerAccess,
        appStateStore = AppStateStore,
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
        routerAccess = routerAccess,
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
        appStateStore = AppStateStore,
        sessionScope = sessionScope
    )
    val contactFavorites = ContactFavorites(
        state = state,
        dataManager = dataManager,
        privateChatManager = privateChatManager,
        identityManager = identityManager,
        meshAccess = meshAccess,
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess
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
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess,
        appStateStore = AppStateStore,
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
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess,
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
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess,
        appStateStore = AppStateStore,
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
        liveVoiceManager = LiveVoiceManager.getInstance(application),
        liveVideoManager = LiveVideoManager.getInstance(application),
        geohashSession = geohashSession,
        meshAccess = meshAccess,
        routerAccess = routerAccess,
        appStateStore = AppStateStore,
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
    val liveMediaRoutes = LiveMediaRoutes(
        application = application,
        groupChatSession = groupChatSession,
        meshAccess = meshAccess
    )
    return ChatViewModel(
        application = application,
        state = state,
        dataManager = dataManager,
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
        meshAccess = meshAccess,
        appStateStore = AppStateStore,
        liveMediaRoutes = liveMediaRoutes,
        voiceNoteSender = VoiceNoteSender(application, liveMediaRoutes, mediaSendingManager),
        mentionCandidates = MentionCandidates(
            state = state,
            dataManager = dataManager,
            privateChatManager = privateChatManager,
            verificationHandler = verificationHandler,
            groupChatSession = groupChatSession,
            bridgeRuntime = bridgeRuntime,
            meshAccess = meshAccess
        ),
        blockList = BlockList(
            application = application,
            dataManager = dataManager,
            messageManager = messageManager,
            privateChatManager = privateChatManager,
            verificationHandler = verificationHandler,
            geohashSession = geohashSession,
            privateChatSession = privateChatSession
        )
    )
}
