package com.bitchat.android

import com.bitchat.android.chat.session.ChatMeshDelegate
import com.bitchat.android.chat.session.ChatSessionStartup
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.chat.session.PrivateChatSession
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.navigation.AppNavigator
import com.bitchat.android.navigation.LaunchIntentState
import com.bitchat.android.onboarding.AppStartupGate
import com.bitchat.android.onboarding.ReadinessSource
import com.bitchat.android.onboarding.WelcomeHistory
import com.bitchat.android.service.notifications.NotificationManager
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
    val launchIntentState: LaunchIntentState,
    val privateChatSession: PrivateChatSession,
    val chatSessionStartup: ChatSessionStartup,
    val liveVoiceManager: LiveVoiceManager,
    val liveVideoManager: LiveVideoManager,
    val notificationManager: NotificationManager,
    val welcomeHistory: WelcomeHistory
)
