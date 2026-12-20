package com.bitchat.android.di

import android.app.Application
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.scope.CurrentIdentity
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.LocationNotesInitializer
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.service.MeshTransportToggles
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.ui.NostrBackgroundEventProcessor
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The phone's start-up of its identity. Every object is asked for when its step runs, and
 * building this class touches none.
 *
 * It comes in two halves because `Application.onCreate` loads the process-wide preferences between
 * them: [startIdentityServices] reads the debug preferences. Each half runs once per process.
 */
@Singleton
class AppIdentityStartup @Inject constructor(
    private val application: Application,
    private val debugPreferences: Lazy<DebugPreferenceManager>,
    private val debugSettings: Lazy<DebugSettingsManager>,
    private val powPreferences: Lazy<PoWPreferenceManager>,
    @CurrentIdentity private val locationNotesInitializer: Provider<LocationNotesInitializer>,
    @CurrentIdentity private val favoritesPersistence: Provider<FavoritesPersistenceService>,
    @CurrentIdentity private val appStateStore: Provider<AppStateStore>,
    @CurrentIdentity private val nostrIdentityBridge: Provider<NostrIdentityBridge>,
    @CurrentIdentity private val wifiAwareController: Provider<WifiAwareController>,
    @CurrentIdentity private val meshTransportToggles: Provider<MeshTransportToggles>,
    @CurrentIdentity private val geohashAliases: Provider<GeohashAliasRegistry>,
    @CurrentIdentity private val geohashConversations: Provider<GeohashConversationRegistry>,
    @CurrentIdentity private val nostrBackgroundRuntime: Provider<NostrBackgroundRuntime>,
    @CurrentIdentity private val nostrTransport: Provider<NostrTransport>,
    @CurrentIdentity private val contactDirectory: Provider<ContactDirectory>,
    @CurrentIdentity private val peerFingerprints: Provider<PeerFingerprintManager>,
    @CurrentIdentity private val spamFilter: Provider<SpamFilter>,
    @CurrentIdentity private val seenMessageStore: Provider<SeenMessageStore>,
    @CurrentIdentity private val groupRuntime: Provider<GroupRuntime>,
) {

    /** The first half: what the identity has stored. */
    fun restoreIdentityState() {
        // Initialize LocationNotesManager dependencies early so sheet subscriptions can start immediately
        try { locationNotesInitializer.get().initialize(application) } catch (_: Exception) { }

        // Initialize favorites persistence early so MessageRouter/NostrTransport can use it on startup
        try {
            favoritesPersistence.get().initialize()
        } catch (_: Exception) { }

        // Restore private conversations before background transports can deliver new messages.
        // AppStateStore merges any in-flight arrivals by message ID, so startup cannot replace
        // newer transport state with an older database snapshot.
        try {
            appStateStore.get().initializeConversationPersistence(application)
        } catch (_: Exception) { }

        // Warm up Nostr identity to ensure npub is available for favorite notifications
        try {
            nostrIdentityBridge.get().getCurrentNostrIdentity(application)
        } catch (_: Exception) { }
    }

    /** The second half: what runs in the background for it. Needs the debug preferences loaded. */
    fun startIdentityServices() {
        // Initialize Wi‑Fi Aware controller with persisted default
        try {
            val enabled = debugPreferences.get().getWifiAwareEnabled(false)
            wifiAwareController.get().initialize(application, enabled)
        } catch (_: Exception) { }

        // Let the shared debug toggles reach this identity's transports
        debugSettings.get().transportToggles = meshTransportToggles.get()

        // Initialize Geohash Registries for persistence
        try {
            geohashAliases.get().initialize(application)
            geohashConversations.get().initialize(application)
        } catch (_: Exception) { }

        // Private groups must be listening before any transport delivers keys or messages
        try { groupRuntime.get().start() } catch (_: Exception) { }

        // Own relay connectivity, selected-channel subscriptions, and presence scheduling at the
        // identity level so closing the Activity does not disconnect Nostr.
        try {
            nostrBackgroundRuntime.get().initialize(application) { app, scope ->
                NostrBackgroundEventProcessor(
                    app,
                    scope,
                    nostrBackgroundRuntime.get().participants,
                    powPreferences.get(),
                    nostrTransport = nostrTransport.get(),
                    appStateStore = appStateStore.get(),
                    contactDirectory = contactDirectory.get(),
                    favorites = favoritesPersistence.get(),
                    peerFingerprints = peerFingerprints.get(),
                    geohashAliases = geohashAliases.get(),
                    geohashConversations = geohashConversations.get(),
                    nostrIdentity = nostrIdentityBridge.get(),
                    spamFilter = spamFilter.get(),
                    seenMessageStore = seenMessageStore.get(),
                    groups = groupRuntime.get(),
                )
            }
        } catch (_: Exception) { }
    }
}
