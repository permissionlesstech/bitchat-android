package com.bitchat.android

import android.app.Application
import com.bitchat.android.di.AppIdentityStartup
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.nostr.RelayDirectory
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.service.MeshServicePreferences
import com.bitchat.android.spam.SpamFilterPreferences
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.ui.theme.ThemePreferenceManager
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Main application class for bitchat Android
 */
@HiltAndroidApp
class BitchatApplication : Application() {

    // Lazy, so each is first touched where onCreate touches it: Hilt injects these fields inside
    // super.onCreate(), before the init calls below. That matters most for the stores that read
    // persisted state.
    @Inject lateinit var torManager: Lazy<ArtiTorManager>
    @Inject lateinit var relayDirectory: Lazy<RelayDirectory>
    @Inject lateinit var powerManager: Lazy<PowerManager>
    @Inject lateinit var identityStartup: Lazy<AppIdentityStartup>
    @Inject lateinit var spamFilterPreferences: Lazy<SpamFilterPreferences>
    @Inject lateinit var debugPreferences: Lazy<DebugPreferenceManager>
    @Inject lateinit var meshServicePreferences: Lazy<MeshServicePreferences>
    @Inject lateinit var panicCleanups: Lazy<Set<@JvmSuppressWildcards PanicCleanup>>

    override fun onCreate() {
        // A pending panic marker means a panic ended the last process. Wipe again before Hilt, which
        // injects inside super.onCreate(), or anything else reads storage. If the wipe cannot
        // confirm, the marker stays and IdentityHolder refuses to build: this launch stops at the
        // first thing that asks for the identity, and the next launch tries the wipe again.
        val pendingWipe = StartupWipe.finishPendingWipe(this)

        super.onCreate()

        // The panic may have died before it undid what it left outside the sandbox: notifications,
        // conversation shortcuts, the clipboard. Undo them now, before this launch posts anything,
        // and keep how the panic ended for the first chat session to say.
        if (pendingWipe.foundPending) StartupWipe.replayCleanups(panicCleanups.get(), pendingWipe, PanicOutcome(this))

        // Start the single process-wide power policy before transport components are constructed.
        powerManager.get().start()

        // Initialize Tor first so any early network goes over Tor
        try {
            val torProvider = torManager.get()
            torProvider.init(this)
        } catch (_: Exception){}

        // Initialize relay directory (loads assets/nostr_relays.csv)
        relayDirectory.get().initialize(this)

        // The identity's stored state: location notes, favorites, private conversations, Nostr identity
        identityStartup.get().restoreIdentityState()

        // Restore the spam filter toggle before transports start admitting public messages
        spamFilterPreferences.get().init(this)

        // Initialize theme preference
        ThemePreferenceManager.init(this)

        // Initialize chat UI mode (matrix transcript vs bubbles)
        com.bitchat.android.ui.theme.ChatUiModeManager.init(this)

        // Initialize debug preference manager (persists debug toggles)
        try { debugPreferences.get().init(this) } catch (_: Exception) { }

        // The identity's background work: Wi-Fi Aware, transport toggles, geohash registries, Nostr
        identityStartup.get().startIdentityServices()

        // Initialize mesh service preferences
        try { meshServicePreferences.get().init(this) } catch (_: Exception) { }

        // Proactively start the foreground service to keep mesh alive
        try { com.bitchat.android.service.MeshForegroundService.start(this) } catch (_: Exception) { }

        // TorManager already initialized above
    }
}
