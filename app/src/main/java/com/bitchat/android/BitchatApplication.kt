package com.bitchat.android

import android.app.Application
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorAppBackground
import com.bitchat.android.nostr.RelayDirectory
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.ui.debug.TransportToggles
import com.bitchat.android.ui.theme.ThemePreferenceManager
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Main application class for bitchat Android
 */
class BitchatApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        // Start the single process-wide power policy before transport components are constructed.
        PowerManager.getInstance(this).start()

        // Bind :core:tor's background-state port to PowerManager before Tor initializes.
        ArtiTorManager.setAppBackgroundProvider(
            TorAppBackground { application ->
                PowerManager.getInstance(application).profile
                    .map { it.isBackground }
                    .distinctUntilChanged()
            }
        )

        // Bind :core:mesh's debug transport toggle port to phone-owned transports.
        DebugSettingsManager.getInstance().setTransportToggles(
            object : TransportToggles {
                override fun setBleEnabled(enabled: Boolean) {
                    MeshServiceHolder.meshService?.setBleTransportEnabled(enabled)
                }

                override fun setWifiAwareEnabled(enabled: Boolean) {
                    WifiAwareController.setEnabled(enabled)
                }
            }
        )

        // Initialize Tor first so any early network goes over Tor
        try {
            val torProvider = ArtiTorManager.getInstance()
            torProvider.init(this)
        } catch (_: Exception){}

        // Initialize relay directory (loads assets/nostr_relays.csv)
        RelayDirectory.initialize(this)

        // Initialize PlaceFeedManager dependencies early so Place Feed subscriptions can start immediately
        try { com.bitchat.android.nostr.placefeed.PlaceFeedInitializer.initialize(this) } catch (_: Exception) { }

        // Initialize favorites persistence early so MessageRouter/NostrTransport can use it on startup
        try {
            com.bitchat.android.favorites.FavoritesPersistenceService.initialize(this)
        } catch (_: Exception) { }

        // Restore private conversations before background transports can deliver new messages.
        // AppStateStore merges any in-flight arrivals by message ID, so startup cannot replace
        // newer transport state with an older database snapshot.
        try {
            com.bitchat.android.services.AppStateStore.initializeConversationPersistence(this)
        } catch (_: Exception) { }

        // Warm up Nostr identity to ensure npub is available for favorite notifications
        try {
            com.bitchat.android.nostr.NostrIdentityBridge.getCurrentNostrIdentity(this)
        } catch (_: Exception) { }

        // Restore the spam filter toggle before transports start admitting public messages
        com.bitchat.android.spam.SpamFilterPreferences.init(this)

        // Initialize theme preference
        ThemePreferenceManager.init(this)

        // Initialize chat UI mode (matrix transcript vs bubbles)
        com.bitchat.android.ui.theme.ChatUiModeManager.init(this)

        // Initialize debug preference manager (persists debug toggles)
        try { com.bitchat.android.ui.debug.DebugPreferenceManager.init(this) } catch (_: Exception) { }

        // Initialize Wi‑Fi Aware controller with persisted default
        try {
            val enabled = com.bitchat.android.ui.debug.DebugPreferenceManager.getWifiAwareEnabled(false)
            com.bitchat.android.wifiaware.WifiAwareController.initialize(this, enabled)
        } catch (_: Exception) { }

        // Initialize Geohash Registries and encrypted Nostr peer interop store for persistence
        try {
            com.bitchat.android.nostr.GeohashAliasRegistry.initialize(this)
            com.bitchat.android.nostr.GeohashConversationRegistry.initialize(this)
            com.bitchat.android.nostr.NostrPeerInteropStore.shared.initialize(this)
        } catch (_: Exception) { }

        // Private groups must be listening before any transport delivers keys or messages
        try { com.bitchat.android.groups.GroupRuntime.getInstance(this).start() } catch (_: Exception) { }

        // Mesh bridge & internet gateway listen for verified announces and 0x28 carriers
        try { com.bitchat.android.bridge.BridgeRuntime.getInstance(this).start() } catch (_: Exception) { }

        // Own relay connectivity, selected-channel subscriptions, and presence scheduling at the
        // process level so closing the Activity does not disconnect Nostr.
        try { com.bitchat.android.nostr.NostrBackgroundRuntime.initialize(this) } catch (_: Exception) { }

        // Initialize mesh service preferences
        try { com.bitchat.android.service.MeshServicePreferences.init(this) } catch (_: Exception) { }

        // Proactively start the foreground service to keep mesh alive
        try { com.bitchat.android.service.MeshForegroundService.start(this) } catch (_: Exception) { }

        // TorManager already initialized above
    }
}
