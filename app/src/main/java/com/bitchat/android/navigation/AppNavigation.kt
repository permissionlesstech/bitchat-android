package com.bitchat.android.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.bitchat.android.MainActivitySession
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.button.catchQuickTaps
import com.bitchat.android.ui.chat.ChatViewModel

/**
 * The whole app once a session may run: the screens on the back stack, the dialogs above them, and
 * what follows from which of them is on top.
 */
@Composable
internal fun AppNavigation(
    session: MainActivitySession,
    chatViewModel: ChatViewModel,
    destinations: AppDestinations,
    launchIntents: LaunchIntentHandler,
    visibility: ActivityVisibility,
    onExit: () -> Unit
) {
    val navigator = session.navigator
    val phase by session.startupGate.phase.collectAsState()
    val welcomeDue by session.welcomeHistory.isDue.collectAsState()
    var showPanicConfirmation by remember { mutableStateOf(false) }
    val avatarTaps = remember { QuickTaps() }
    var composerResetGeneration by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        session.chatSessionStartup.start()
    }

    // Keep the Navigation 3 root synchronized with AppStartupGate.phase and the welcome.
    LaunchedEffect(phase, welcomeDue) {
        val desiredRoot = rootRouteFor(phase, welcomeDue)
        if (navigator.root != desiredRoot) {
            navigator.switchRoot(desiredRoot)
        }
        if (LaunchIntentPolicy.canDeliver(phase, welcomeDue)) {
            launchIntents.deliverPending()
        }
    }

    AppForegroundEffect(
        liveVoiceManager = session.liveVoiceManager,
        liveVideoManager = session.liveVideoManager
    )

    val currentChannel by chatViewModel.currentChannel.collectAsState()
    val selectedLocationChannel by chatViewModel.selectedLocationChannel.collectAsState()
    val connectedPeers by chatViewModel.connectedPeers.collectAsState()
    val topRoute = navigator.top
    VisiblePrivateChatEffect(topRoute, visibility, chatViewModel)
    PublicScreenNotificationsEffect(
        topRoute = topRoute,
        currentChannel = currentChannel,
        selectedLocationChannel = selectedLocationChannel,
        notificationManager = session.notificationManager
    )
    VisibleConversationEffect(
        navigator = navigator,
        topRoute = topRoute,
        currentChannel = currentChannel,
        selectedLocationChannel = selectedLocationChannel,
        connectedPeers = connectedPeers,
        liveVoiceManager = session.liveVoiceManager,
        liveVideoManager = session.liveVideoManager
    )

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .catchQuickTaps(avatarTaps) {
                // The first of the three has opened it.
                navigator.remove(ProfileRoute)
                showPanicConfirmation = true
            },
        color = MaterialTheme.colorScheme.background
    ) {
        BitchatNavDisplay(
            navigator = navigator,
            onExit = onExit,
            modifier = Modifier.fillMaxSize()
        ) {
            destinations.registerIn(
                scope = this,
                avatarTaps = avatarTaps,
                composerResetGeneration = { composerResetGeneration },
                currentChannel = { currentChannel },
                selectedLocationChannel = { selectedLocationChannel },
                onEraseEverything = { showPanicConfirmation = true }
            )
        }

        if (navigator.root == ChatRoute) {
            SessionDialogs(
                showPasswordPrompt = chatViewModel.showPasswordPrompt,
                passwordPromptChannel = chatViewModel.passwordPromptChannel,
                onSubmitChannelPassword = { ch, pw -> chatViewModel.joinChannel(ch, pw) },
                onDismissPasswordPrompt = chatViewModel::hidePasswordPrompt,
                legacyPrivateMediaConsent = chatViewModel.legacyPrivateMediaConsent,
                onApproveLegacyPrivateMedia = chatViewModel::approveLegacyPrivateMedia,
                onCancelLegacyPrivateMedia = chatViewModel::cancelLegacyPrivateMedia,
                showPanicConfirmation = showPanicConfirmation,
                onConfirmPanic = {
                    showPanicConfirmation = false
                    // Also started from the settings; nothing of the old identity
                    // may stay on screen.
                    navigator.popTo(ChatRoute)
                    composerResetGeneration++
                    chatViewModel.panicClearAllData()
                },
                onDismissPanicConfirmation = { showPanicConfirmation = false }
            )
        }
    }
}
