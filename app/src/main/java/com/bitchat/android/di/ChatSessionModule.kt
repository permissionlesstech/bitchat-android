package com.bitchat.android.di

import android.app.Application
import android.content.Context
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
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.language.AppStrings
import com.bitchat.android.language.appStrings
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.conversations.AppStateStore
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ActivityRetainedComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ActivityRetainedScoped

/**
 * Standard Hilt [ActivityRetainedComponent] bindings for the active Activity's chat session.
 * Every screen-level `@HiltViewModel` injects exactly the session collaborators it needs
 * without prop-drilling a monolith ViewModel or using a service-locator wrapper.
 */
@Module
@InstallIn(ActivityRetainedComponent::class)
object ChatSessionModule {

    @Provides
    @ActivityRetainedScoped
    fun provideChatState(sessionScope: ChatSessionScope, appStateStore: AppStateStore): ChatState =
        ChatState(scope = sessionScope.scope, appStateStore = appStateStore)

    @Provides
    @ActivityRetainedScoped
    fun provideDataManager(@ApplicationContext context: Context): DataManager =
        DataManager(context)

    @Provides
    @ActivityRetainedScoped
    fun provideSecureIdentityStateManager(@ApplicationContext context: Context): SecureIdentityStateManager =
        SecureIdentityStateManager(context)

    @Provides
    @ActivityRetainedScoped
    fun provideMessageManager(state: ChatState, appStateStore: AppStateStore): MessageManager =
        MessageManager(state, appStateStore)

    @Provides
    @ActivityRetainedScoped
    fun provideAppStrings(application: Application): AppStrings = application.appStrings()

    @Provides
    @ActivityRetainedScoped
    fun provideChannelManager(
        state: ChatState,
        messageManager: MessageManager,
        dataManager: DataManager,
        sessionScope: ChatSessionScope,
        strings: AppStrings,
        locationChannelManager: Lazy<LocationChannelManager>
    ): ChannelManager = ChannelManager(
        state = state,
        messageManager = messageManager,
        dataManager = dataManager,
        coroutineScope = sessionScope.scope,
        strings = strings,
        onSwitchToMeshLocation = {
            runCatching { locationChannelManager.get().select(ChannelID.Mesh) }
        }
    )

    @Provides
    @ActivityRetainedScoped
    fun provideNoiseSessionDelegate(meshAccess: MeshAccess): NoiseSessionDelegate =
        object : NoiseSessionDelegate {
            override fun hasEstablishedSession(peerID: String): Boolean {
                return try {
                    val mesh = meshAccess.unified
                    mesh.getPeerInfo(peerID)?.isConnected == true &&
                        mesh.hasEstablishedSession(peerID)
                } catch (_: Exception) {
                    false
                }
            }

            override fun initiateHandshake(peerID: String) {
                meshAccess.unified.initiateNoiseHandshake(peerID)
            }

            override fun getMyPeerID(): String = meshAccess.myPeerID
        }

    @Provides
    @ActivityRetainedScoped
    fun providePrivateChatManager(
        state: ChatState,
        messageManager: MessageManager,
        dataManager: DataManager,
        noiseSessionDelegate: NoiseSessionDelegate,
        strings: AppStrings,
        routerAccess: MessageRouterAccess,
        favoritesAccess: FavoritesAccess,
        seenMessageStore: SeenMessageStore
    ): PrivateChatManager = PrivateChatManager(
        state = state,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = noiseSessionDelegate,
        strings = strings,
        routerAccess = routerAccess,
        favoritesAccess = favoritesAccess,
        hasReadReceiptBeenSent = { messageID ->
            seenMessageStore.hasReadReceiptBeenSent(messageID)
        },
        markMessageReadLocally = { messageID ->
            seenMessageStore.markReadLocally(messageID)
        }
    )

    @Provides
    @ActivityRetainedScoped
    fun provideCommandProcessor(
        state: ChatState,
        messageManager: MessageManager,
        channelManager: ChannelManager,
        privateChatManager: PrivateChatManager,
        strings: AppStrings,
        routerAccess: MessageRouterAccess,
        sessionScope: ChatSessionScope
    ): CommandProcessor = CommandProcessor(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = privateChatManager,
        strings = strings,
        routerAccess = routerAccess,
        coroutineScope = sessionScope.scope
    )

    @Provides
    @ActivityRetainedScoped
    fun provideNotificationManager(@ApplicationContext context: Context): NotificationManager =
        NotificationManager.create(context)

    @Provides
    @ActivityRetainedScoped
    fun provideVerificationHandler(
        @ApplicationContext context: Context,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        identityManager: SecureIdentityStateManager,
        state: ChatState,
        notificationManager: NotificationManager,
        messageManager: MessageManager,
        favoritesAccess: FavoritesAccess,
        appStateStore: AppStateStore
    ): VerificationHandler = VerificationHandler(
        context = context,
        scope = sessionScope.scope,
        getMeshService = { meshAccess.unified },
        identityManager = identityManager,
        state = state,
        notificationManager = notificationManager,
        messageManager = messageManager,
        favoritesAccess = favoritesAccess,
        appStateStore = appStateStore
    )

    @Provides
    @ActivityRetainedScoped
    fun provideMediaSendingManager(
        application: Application,
        state: ChatState,
        messageManager: MessageManager,
        channelManager: ChannelManager,
        sessionScope: ChatSessionScope,
        remoteMediaService: RemoteMediaService,
        appStateStore: AppStateStore,
        meshAccess: MeshAccess
    ): MediaSendingManager = MediaSendingManager(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        scope = sessionScope.scope,
        internetMedia = remoteMediaService,
        appStateStore = appStateStore,
        getString = application.appStrings()::get,
        getMeshService = { meshAccess.unified }
    )

    @Provides
    @ActivityRetainedScoped
    fun provideMeshDelegateHandler(
        application: Application,
        state: ChatState,
        messageManager: MessageManager,
        channelManager: ChannelManager,
        privateChatManager: PrivateChatManager,
        notificationManager: NotificationManager,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        routerAccess: MessageRouterAccess,
        appStateStore: AppStateStore,
        seenMessageStore: SeenMessageStore
    ): MeshDelegateHandler = MeshDelegateHandler(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = privateChatManager,
        notificationManager = notificationManager,
        coroutineScope = sessionScope.scope,
        onHapticFeedback = { ChatViewModelUtils.triggerHapticFeedback(application.applicationContext) },
        getMyPeerID = { meshAccess.myPeerID },
        getMeshService = { meshAccess.unified },
        strings = application.appStrings(),
        routerAccess = routerAccess,
        appStateStore = appStateStore,
        markMessageReadLocally = { messageID ->
            seenMessageStore.markReadLocally(messageID)
        }
    )
}
