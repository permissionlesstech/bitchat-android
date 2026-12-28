package com.bitchat.android.di

import android.content.Context
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.games.MeshGamesRuntime
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorAppBackground
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.onboarding.DeviceReadiness
import com.bitchat.android.onboarding.ReadinessSource
import com.bitchat.android.panic.AppProcessRestarter
import com.bitchat.android.panic.ClipboardPanicCleanup
import com.bitchat.android.panic.DebugBuffersPanicCleanup
import com.bitchat.android.panic.NotificationsPanicCleanup
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.ProcessRestarter
import dagger.multibindings.IntoSet
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.TransportToggles
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Standard Hilt [SingletonComponent] bindings for process-wide services and shared infrastructure.
 *
 * Uses standard Hilt scopes (no custom identity/session subcomponents) because every panic
 * terminates and restarts the process, guaranteeing one identity per process lifetime.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppBindingsModule {
    @Binds
    @Singleton
    abstract fun bindProcessRestarter(impl: AppProcessRestarter): ProcessRestarter

    @Binds
    @Singleton
    abstract fun bindReadinessSource(impl: DeviceReadiness): ReadinessSource

    @Binds
    @IntoSet
    abstract fun bindNotificationsPanicCleanup(impl: NotificationsPanicCleanup): PanicCleanup

    @Binds
    @IntoSet
    abstract fun bindClipboardPanicCleanup(impl: ClipboardPanicCleanup): PanicCleanup

    @Binds
    @IntoSet
    abstract fun bindDebugBuffersPanicCleanup(impl: DebugBuffersPanicCleanup): PanicCleanup
}

@Module
@InstallIn(SingletonComponent::class)
object AppProvidersModule {

    @Provides
    @Singleton
    fun providePowerManager(@ApplicationContext context: Context): PowerManager =
        PowerManager.getInstance(context)

    @Provides
    @Singleton
    fun provideTorAppBackground(powerManager: PowerManager): TorAppBackground =
        TorAppBackground {
            powerManager.profile
                .map { it.isBackground }
                .distinctUntilChanged()
        }

    @Provides
    @Singleton
    fun provideArtiTorManager(): ArtiTorManager = ArtiTorManager.getInstance()

    @Provides
    @Singleton
    fun provideNostrRelayManager(@ApplicationContext context: Context): NostrRelayManager =
        NostrRelayManager.getInstance(context)

    @Provides
    @Singleton
    fun provideDebugSettingsManager(): DebugSettingsManager = DebugSettingsManager.getInstance()

    @Provides
    @Singleton
    fun provideTransportToggles(): TransportToggles = object : TransportToggles {
        override fun setBleEnabled(enabled: Boolean) {
            MeshServiceHolder.meshService?.setBleTransportEnabled(enabled)
        }

        override fun setWifiAwareEnabled(enabled: Boolean) {
            WifiAwareController.setEnabled(enabled)
        }
    }

    @Provides
    @Singleton
    fun provideSeenMessageStore(@ApplicationContext context: Context): SeenMessageStore =
        SeenMessageStore.getInstance(context)

    @Provides
    @Singleton
    fun provideConversationListPreferences(@ApplicationContext context: Context): ConversationListPreferences =
        ConversationListPreferences.getInstance(context)

    @Provides
    @Singleton
    fun provideLocationChannelManager(@ApplicationContext context: Context): LocationChannelManager =
        LocationChannelManager.getInstance(context)

    @Provides
    @Singleton
    fun providePlaceFeedManager(): PlaceFeedManager = PlaceFeedManager.getInstance()

    @Provides
    @Singleton
    fun provideGeohashBookmarksStore(@ApplicationContext context: Context): GeohashBookmarksStore =
        GeohashBookmarksStore.getInstance(context)

    @Provides
    @Singleton
    fun provideLiveVoiceManager(@ApplicationContext context: Context): LiveVoiceManager =
        LiveVoiceManager.getInstance(context)

    @Provides
    @Singleton
    fun provideLiveVideoManager(@ApplicationContext context: Context): LiveVideoManager =
        LiveVideoManager.getInstance(context)

    @Provides
    @Singleton
    fun provideGroupRuntime(@ApplicationContext context: Context): GroupRuntime =
        GroupRuntime.getInstance(context)

    @Provides
    @Singleton
    fun provideBridgeRuntime(@ApplicationContext context: Context): BridgeRuntime =
        BridgeRuntime.getInstance(context)

    @Provides
    @Singleton
    fun provideMeshGamesRuntime(@ApplicationContext context: Context): MeshGamesRuntime =
        MeshGamesRuntime.getInstance(context)

    @Provides
    @Singleton
    fun provideRemoteMediaService(@ApplicationContext context: Context): RemoteMediaService =
        RemoteMediaService.getInstance(context)

    // Unscoped: always resolves the current active mesh from MeshServiceHolder.
    @Provides
    fun provideBluetoothMeshService(@ApplicationContext context: Context): BluetoothMeshService =
        MeshServiceHolder.getOrCreate(context)

    @Provides
    fun provideUnifiedMeshService(@ApplicationContext context: Context): MeshService =
        MeshServiceHolder.getUnifiedOrCreate(context)
}
