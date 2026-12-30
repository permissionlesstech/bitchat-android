package com.bitchat.android.di

import android.app.Application
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.AppStrings
import com.bitchat.android.ui.appStrings
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.ChatViewModelUtils
import com.bitchat.android.ui.CommandProcessor
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.ui.MeshDelegateHandler
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.NoiseSessionDelegate
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.VerificationHandler
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.MeshAccess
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
    fun provideChatState(sessionScope: ChatSessionScope): ChatState =
        ChatState(scope = sessionScope.scope)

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
    fun provideMessageManager(state: ChatState): MessageManager =
        MessageManager(state)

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
        seenMessageStore: SeenMessageStore
    ): PrivateChatManager = PrivateChatManager(
        state = state,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = noiseSessionDelegate,
        strings = strings,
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
        sessionScope: ChatSessionScope
    ): CommandProcessor = CommandProcessor(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = privateChatManager,
        strings = strings,
        coroutineScope = sessionScope.scope
    )

    @Provides
    @ActivityRetainedScoped
    fun provideNotificationManager(@ApplicationContext context: Context): NotificationManager =
        NotificationManager(context, NotificationManagerCompat.from(context))

    @Provides
    @ActivityRetainedScoped
    fun provideVerificationHandler(
        @ApplicationContext context: Context,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        identityManager: SecureIdentityStateManager,
        dataManager: DataManager,
        privateChatManager: PrivateChatManager,
        state: ChatState,
        notificationManager: NotificationManager,
        messageManager: MessageManager
    ): VerificationHandler = VerificationHandler(
        context = context,
        scope = sessionScope.scope,
        getMeshService = { meshAccess.unified },
        identityManager = identityManager,
        state = state,
        notificationManager = notificationManager,
        messageManager = messageManager,
        isUserBlocked = dataManager::isUserBlocked,
        isPeerBlocked = privateChatManager::isPeerBlocked,
        isNostrPubkeyBlocked = dataManager::isGeohashUserBlocked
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
        meshAccess: MeshAccess
    ): MediaSendingManager = MediaSendingManager(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        scope = sessionScope.scope,
        internetMedia = remoteMediaService,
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
        markMessageReadLocally = { messageID ->
            seenMessageStore.markReadLocally(messageID)
        }
    )
}
