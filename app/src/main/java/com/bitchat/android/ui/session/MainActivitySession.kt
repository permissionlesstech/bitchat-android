package com.bitchat.android.ui.session

import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.navigation.AppNavigator
import com.bitchat.android.nostr.NearbyNotesController
import com.bitchat.android.onboarding.AppStartupGate
import com.bitchat.android.onboarding.ReadinessSource
import javax.inject.Inject

/**
 * Aggregates the session-scoped and singleton dependencies required by `MainActivity` once normal
 * startup is permitted.
 *
 * Injected via `dagger.Lazy<MainActivitySession>` so that Hilt's `super.onCreate()` injection
 * never instantiates identity stores, encrypted preferences, Keystore keys, or transports when
 * `MainActivity` must display the fail-closed `WipeIncompleteScreen` or finish immediately.
 */
class MainActivitySession @Inject constructor(
    val chatMeshDelegate: ChatMeshDelegate,
    val meshAccess: MeshAccess,
    val startupGate: AppStartupGate,
    val readiness: ReadinessSource,
    val navigator: AppNavigator,
    val privateChatSession: PrivateChatSession,
    val chatSessionStartup: ChatSessionStartup,
    val liveVoiceManager: LiveVoiceManager,
    val nearbyNotesController: NearbyNotesController
)
