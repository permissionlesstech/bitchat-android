package com.bitchat.android

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import com.bitchat.android.language.LocalizedApplication
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorAppBackground
import com.bitchat.android.nostr.RelayDirectory
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.TransportToggles
import com.bitchat.android.ui.theme.ThemePreferenceManager
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Main application class for bitchat Android
 */
@HiltAndroidApp
class BitchatApplication : LocalizedApplication() {

    @Inject lateinit var powerManager: Lazy<PowerManager>
    @Inject lateinit var torAppBackground: Lazy<TorAppBackground>
    @Inject lateinit var torManager: Lazy<ArtiTorManager>
    @Inject lateinit var debugSettingsManager: Lazy<DebugSettingsManager>
    @Inject lateinit var transportToggles: Lazy<TransportToggles>
    @Inject lateinit var panicCleanups: Lazy<Set<@JvmSuppressWildcards PanicCleanup>>

    override fun onCreate() {
        val restartHelper = isRestartHelperProcess()
        // Must execute BEFORE super.onCreate() / Hilt injection / Tor / Nostr / SQLite / FGS.
        // Skipped in the lightweight `:restart` helper process, which only hosts ProcessRestartActivity.
        val pendingWipe = if (restartHelper) null else StartupWipe.finishPendingWipe(this)
        super.onCreate()

        if (restartHelper) {
            return
        }

        if (StartupWipe.isIncompleteOnLaunch) {
            // Fail-closed: do not initialize identity, databases, Tor, Nostr, or transports.
            // MainActivity displays WipeIncompleteScreen so the user can retry without a crash loop.
            return
        }

        if (pendingWipe?.foundPending == true) {
            val cleanupsConfirmed = StartupWipe.replayCleanups(panicCleanups.get())
            if (!cleanupsConfirmed) {
                PanicOutcome.record(this, PanicOutcome.INCOMPLETE)
            }
        }

        // Start the single process-wide power policy before transport components are constructed.
        powerManager.get().start()

        // Bind :core:tor's background-state port to PowerManager before Tor initializes.
        ArtiTorManager.setAppBackgroundProvider(torAppBackground.get())

        // Bind :core:mesh's debug transport toggle port to phone-owned transports.
        debugSettingsManager.get().setTransportToggles(transportToggles.get())

        // Registers the live video player with the shared mesh ingress before any packet arrives.
        com.bitchat.android.features.video.LiveVideoManager.getInstance(this)

        // Initialize Tor first so any early network goes over Tor
        try {
            torManager.get().init(this)
        } catch (_: Exception){}

        // Initialize relay directory (loads assets/nostr_relays.csv)
        RelayDirectory.initialize(this)

        // Initialize PlaceFeedManager dependencies early so Place Feed subscriptions can start immediately
        try { com.bitchat.android.nostr.placefeed.PlaceFeedInitializer.initialize(this) } catch (_: Exception) { }

        // Initialize favorites persistence early so MessageRouter/NostrTransport can use it on startup
        try {
            com.bitchat.android.favorites.FavoritesPersistenceService.initialize(this)
            com.bitchat.android.invite.FriendInviteSupport.installMeshVerifier()
        } catch (_: Exception) { }

        // Initialize the encrypted Nostr peer interop store before GeohashConversationRegistry and
        // conversation restoration so legacy nostr_<16hex> ownership is unambiguous on startup.
        try { com.bitchat.android.nostr.NostrPeerInteropStore.shared.initialize(this) } catch (_: Exception) { }
        try { com.bitchat.android.nostr.GeohashConversationRegistry.initialize(this) } catch (_: Exception) { }

        // Initialize ContactDirectory before persistence and preferences load on the background
        // worker so cached mesh Noise keys resolve even before MeshForegroundService starts.
        com.bitchat.android.services.ContactDirectory.initialize(this) {
            com.bitchat.android.service.MeshServiceHolder.unifiedMeshService
        }

        // Restore private conversations before background transports can deliver new messages.
        // AppStateStore merges any in-flight arrivals by message ID, so startup cannot replace
        // newer transport state with an older database snapshot.
        try {
            com.bitchat.android.services.AppStateStore.initializeConversationPersistence(
                context = this,
                legacyGeohashPreferenceAliases = {
                    if (!com.bitchat.android.nostr.NostrPeerInteropStore.shared.isAccountOwnershipLoaded()) {
                        null
                    } else {
                        com.bitchat.android.services.ConversationListPreferences
                            .getInstance(this)
                            .startupLegacyGeohashAliases
                    }
                },
                onLegacyGeohashRetired = { legacyID ->
                    runCatching {
                        com.bitchat.android.service.notifications.NotificationManager
                            .retireLegacyConversationNotification(this, legacyID)
                    }
                }
            )
        } catch (_: Exception) { }

        // Warm up Nostr identity to ensure npub is available for favorite notifications
        try {
            com.bitchat.android.nostr.NostrIdentityBridge.getCurrentNostrIdentity(this)
        } catch (_: Exception) { }

        // Restore the spam filter toggle before transports start admitting public messages
        com.bitchat.android.spam.SpamFilterPreferences.init(this)

        // Initialize theme preference
        ThemePreferenceManager.init(this)

        // Initialize visual theme style (Paper vs Matrix)
        com.bitchat.android.ui.theme.ChatUiModeManager.init(this)

        // Initialize debug preference manager (persists debug toggles)
        try { com.bitchat.android.diagnostics.DebugPreferenceManager.init(this) } catch (_: Exception) { }

        // Initialize Wi‑Fi Aware controller with persisted default
        try {
            val enabled = com.bitchat.android.diagnostics.DebugPreferenceManager.getWifiAwareEnabled(false)
            com.bitchat.android.wifiaware.WifiAwareController.initialize(this, enabled)
        } catch (_: Exception) { }

        // Keeps notices from the mesh board, must be there before any transport delivers or syncs them
        com.bitchat.android.board.MeshBoardTraffic.store = com.bitchat.android.board.BoardStore.open(this)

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

    private fun isRestartHelperProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            val pid = Process.myPid()
            (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.runningAppProcesses
                ?.firstOrNull { it.pid == pid }
                ?.processName
        }
        return isRestartHelperProcessName(processName)
    }

    internal companion object {
        fun isRestartHelperProcessName(processName: String?): Boolean =
            processName?.endsWith(":restart") == true
    }
}
