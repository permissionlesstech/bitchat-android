package com.bitchat.android

import com.bitchat.android.onboarding.WipeIncompleteScreen
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.ConversationInfoScreen
import com.bitchat.android.navigation.AppForegroundEffect
import com.bitchat.android.navigation.ConversationPages
import com.bitchat.android.navigation.ConversationRoute
import com.bitchat.android.navigation.LaunchIntentHandler
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.button.catchQuickTaps
import com.bitchat.android.navigation.ConversationInfoRoute
import com.bitchat.android.ui.ProfileScreen
import com.bitchat.android.navigation.ProfileRoute
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.navigation.AboutRoute
import com.bitchat.android.navigation.BitchatNavDisplay
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.DebugSettingsRoute
import com.bitchat.android.navigation.LocationChannelsRoute
import com.bitchat.android.navigation.MeshPeerListRoute
import com.bitchat.android.navigation.StartupErrorRoute
import com.bitchat.android.navigation.WelcomeRoute
import com.bitchat.android.navigation.LaunchIntentPolicy
import com.bitchat.android.navigation.PlaceFeedRoute
import com.bitchat.android.navigation.PrivateChatRoute
import com.bitchat.android.ui.rememberBlockedPeople
import com.bitchat.android.ui.SharedMediaScreen
import com.bitchat.android.navigation.SharedMediaRoute
import com.bitchat.android.navigation.ScreenTransitions
import com.bitchat.android.navigation.SecurityVerificationRoute
import com.bitchat.android.navigation.SessionDialogs
import com.bitchat.android.navigation.VerificationRoute
import com.bitchat.android.navigation.WalkieTalkieRoute
import com.bitchat.android.navigation.rootRouteFor
import com.bitchat.android.navigation.sheetEntry
import com.bitchat.android.navigation.toRoute
import com.bitchat.android.navigation.toWalkieTarget
import com.bitchat.android.onboarding.AppPhase
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.StartupErrorScreen
import com.bitchat.android.onboarding.FirstHopScreen
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.service.AppShutdownCoordinator
import com.bitchat.android.service.ForegroundServiceStartRetry
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.AboutSheet
import com.bitchat.android.ui.ChatScreen
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.LocationChannelsSheet
import com.bitchat.android.ui.MeshPeerListSheet
import com.bitchat.android.ui.OrientationAwareActivity
import com.bitchat.android.ui.PrivateChatSheet
import com.bitchat.android.ui.SecurityVerificationSheet
import com.bitchat.android.ui.VerificationSheet
import com.bitchat.android.ui.debug.DebugSettingsSheet
import com.bitchat.android.ui.placefeed.PlaceFeedSheetPresenter
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.util.AppConstants
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : OrientationAwareActivity() {

    // All @Inject fields MUST remain dagger.Lazy so Hilt's super.onCreate() injection never
    // opens identity storage, encrypted preferences, or transports before StartupWipe confirms
    // that no incomplete panic wipe requires fail-closed recovery.
    @Inject lateinit var shutdownCoordinator: Lazy<AppShutdownCoordinator>
    @Inject lateinit var processRestarter: Lazy<ProcessRestarter>
    @Inject lateinit var panicCleanups: Lazy<Set<@JvmSuppressWildcards PanicCleanup>>
    @Inject lateinit var sessionProvider: Lazy<MainActivitySession>

    private var session: MainActivitySession? = null
    private var launchIntents: LaunchIntentHandler? = null
    private val lazyChatViewModel = viewModels<ChatViewModel>()
    private val chatViewModel by lazyChatViewModel
    private val accessPrompts: AccessPromptsViewModel by viewModels()

    private val foregroundServiceStartRetry by lazy {
        ForegroundServiceStartRetry(lifecycle) {
            MeshForegroundService.start(applicationContext)
        }
    }

    private val forceFinishReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AppConstants.UI.ACTION_FORCE_FINISH) {
                Log.i(TAG, "Received force finish broadcast, closing UI")
                finishAffinity()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }

        val filter = IntentFilter(AppConstants.UI.ACTION_FORCE_FINISH)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                forceFinishReceiver,
                filter,
                AppConstants.UI.PERMISSION_FORCE_FINISH,
                null,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(
                forceFinishReceiver,
                filter,
                AppConstants.UI.PERMISSION_FORCE_FINISH,
                null
            )
        }

        if (intent.getBooleanExtra("ACTION_QUIT_APP", false)) {
            Log.d(TAG, "Quit request received in onCreate, finishing activity")
            finish()
            return
        }

        if (StartupWipe.isIncompleteOnLaunch) {
            enableEdgeToEdge()
            setContent {
                var isRetrying by remember { mutableStateOf(false) }
                BitchatTheme {
                    WipeIncompleteScreen(
                        isRetrying = isRetrying,
                        onRetryWipe = {
                            if (isRetrying) return@WipeIncompleteScreen
                            isRetrying = true
                            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val result = StartupWipe.finishPendingWipe(applicationContext)
                                if (result.markerClear) {
                                    val cleanupsConfirmed = StartupWipe.replayCleanups(panicCleanups.get())
                                    if (!cleanupsConfirmed) {
                                        PanicOutcome.record(applicationContext, PanicOutcome.INCOMPLETE)
                                    }
                                }
                                processRestarter.get().restart(reopenOnlyIfInFront = false)
                            }
                        }
                    )
                }
            }
            return
        }

        if (shutdownCoordinator.get().reopenAfterShutdown()) {
            // Keep a minimal foreground Activity window alive while AppShutdownCoordinator finishes
            // flushing conversations and launches ProcessRestartActivity so Android 10+ BAL does
            // not block the restart; ProcessRestartActivity terminates this PID immediately.
            enableEdgeToEdge()
            setContent {
                BitchatTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {}
                }
            }
            return
        }

        enableEdgeToEdge()
        lifecycle.addObserver(foregroundServiceStartRetry)

        val activeSession = sessionProvider.get()
        session = activeSession
        val startupGate = activeSession.startupGate
        val readiness = activeSession.readiness
        val navigator = activeSession.navigator
        val launchIntentState = activeSession.launchIntentState
        val privateChatSession = activeSession.privateChatSession
        val chatSessionStartup = activeSession.chatSessionStartup
        val liveVoiceManager = activeSession.liveVoiceManager
        val liveVideoManager = activeSession.liveVideoManager
        val welcomeHistory = activeSession.welcomeHistory
        val pages = ConversationPages(navigator, lazyChatViewModel) { isChangingConfigurations }
        val launchIntents = LaunchIntentHandler(
            state = launchIntentState,
            navigator = navigator,
            pages = pages,
            notificationManager = activeSession.notificationManager,
            chatViewModel = lazyChatViewModel
        )
        this.launchIntents = launchIntents

        val staleSavedScreens = StartupWipe.takeStaleSavedScreens(this)
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        launchIntentState.onCreateIntent(
            intent = intent,
            hasSavedInstanceState = savedInstanceState != null,
            launchedFromHistory = launchedFromHistory,
            staleSavedScreens = staleSavedScreens
        )

        foregroundServiceStartRetry.requestStart()
        startupGate.setForegroundServiceRequester(foregroundServiceStartRetry::requestStart)
        startupGate.startIfNeeded()

        val initialRoot = rootRouteFor(startupGate.phase.value, welcomeHistory.isDue.value)
        if (navigator.backStack.isEmpty()) {
            val savedStack = if (staleSavedScreens) null else {
                savedInstanceState?.getStringArrayList(KEY_NAV_BACK_STACK)
            }
            if (!navigator.restore(savedStack)) {
                navigator.initializeIfEmpty(initialRoot)
            }
        }
        if (navigator.root != initialRoot) {
            navigator.switchRoot(initialRoot)
        }

        navigator.onUserNavigation = privateChatSession::cancelPendingOpen
        privateChatSession.onNavigateToPrivateChat = { conversationID ->
            runOnUiThread {
                if (navigator.root == ChatRoute) {
                    navigator.goTo(PrivateChatRoute(conversationID))
                }
            }
        }
        privateChatSession.onClosePrivateChat = { conversationID ->
            runOnUiThread {
                navigator.removeMatching { route ->
                    val routeConversationID = when (route) {
                        is ConversationRoute -> route.conversationID
                        is SecurityVerificationRoute -> route.conversationID
                        is WalkieTalkieRoute -> route.peerID
                        else -> null
                    }
                    routeConversationID != null &&
                        privateChatSession.isSameConversation(routeConversationID, conversationID)
                }
            }
        }

        setContent {
            BitchatTheme {
                val phase by startupGate.phase.collectAsState()
                val welcomeDue by welcomeHistory.isDue.collectAsState()
                var showPanicConfirmation by remember { mutableStateOf(false) }
                val avatarTaps = remember { QuickTaps() }
                var composerResetGeneration by remember { mutableIntStateOf(0) }

                LaunchedEffect(Unit) {
                    chatSessionStartup.start()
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
                    liveVoiceManager = liveVoiceManager,
                    liveVideoManager = liveVideoManager
                )

                val currentChannel by chatViewModel.currentChannel.collectAsState()
                val selectedLocationChannel by chatViewModel.selectedLocationChannel.collectAsState()
                val connectedPeers by chatViewModel.connectedPeers.collectAsState()
                val topRoute = navigator.top
                LaunchedEffect(topRoute) {
                    val placeFeedFocused = topRoute == PlaceFeedRoute
                    activeSession.notificationManager.setPlaceFeedVisible(placeFeedFocused)
                    if (placeFeedFocused) {
                        activeSession.notificationManager.clearPlaceFeedNotifications()
                    }
                }
                LaunchedEffect(topRoute, currentChannel, selectedLocationChannel, connectedPeers) {
                    when {
                        // The profile of someone whose chat is not open.
                        topRoute is ConversationRoute && !navigator.isChatOpen(topRoute.conversationID) ->
                            liveVoiceManager.clearVisibleConversation()
                        topRoute is ConversationRoute &&
                            GroupIds.isGroup(topRoute.conversationID) ->
                            liveVoiceManager.showGroup(topRoute.conversationID)
                        topRoute is ConversationRoute -> {
                            val meshPeerID = ContactDirectory.resolve(topRoute.conversationID).meshPeerID
                                ?: topRoute.conversationID
                            liveVoiceManager.showDirectMessage(meshPeerID)
                            liveVideoManager.showDirectMessage(meshPeerID)
                        }
                        topRoute is WalkieTalkieRoute -> {
                            if (topRoute.peerID != null && GroupIds.isGroup(topRoute.peerID)) {
                                liveVoiceManager.showGroup(topRoute.peerID)
                            } else if (topRoute.peerID != null) {
                                val meshPeerID = topRoute.meshPeerID
                                    ?: ContactDirectory.resolve(topRoute.peerID).meshPeerID
                                    ?: topRoute.peerID
                                liveVoiceManager.showDirectMessage(meshPeerID)
                                liveVideoManager.showDirectMessage(meshPeerID)
                            } else {
                                liveVoiceManager.showPublicMesh()
                                liveVideoManager.showPublicMesh()
                            }
                        }
                        topRoute == ChatRoute &&
                            currentChannel == null &&
                            selectedLocationChannel is ChannelID.Mesh -> {
                            liveVoiceManager.showPublicMesh()
                            liveVideoManager.showPublicMesh()
                        }
                        else -> {
                            liveVoiceManager.clearVisibleConversation()
                            liveVideoManager.clearVisibleConversation()
                        }
                    }
                }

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
                        onExit = { moveTaskToBack(true) },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        entry<StartupErrorRoute>(metadata = ScreenTransitions.rootMetadata()) {
                            val initError by startupGate.initError.collectAsState()
                            val retrying by startupGate.retrying.collectAsState()
                            StartupErrorScreen(
                                errorMessage = initError?.let { stringResource(it) }.orEmpty(),
                                retrying = retrying,
                                onRetry = startupGate::retry
                            )
                        }

                        entry<WelcomeRoute>(metadata = ScreenTransitions.rootMetadata()) {
                            BitchatScreenContainer {
                                FirstHopScreen(
                                    modifier = Modifier.fillMaxSize(),
                                    onFinish = finish@{ nickname, turnOnNearby ->
                                        // A second tap while the welcome fades out must not ask twice.
                                        if (!welcomeHistory.isDue.value) return@finish
                                        nickname.trim().takeIf { it.isNotEmpty() }?.let(chatViewModel::setNickname)
                                        // Chat asks, so that the answer lands where the user does.
                                        if (turnOnNearby) accessPrompts.requestNearby()
                                        welcomeHistory.finish()
                                    }
                                )
                            }
                        }

                        entry<ChatRoute>(metadata = ScreenTransitions.rootMetadata()) {
                            ChatScreen(
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onOpenPeerList = { navigator.goTo(MeshPeerListRoute) },
                                onOpenProfile = { navigator.goTo(ProfileRoute) },
                                onOpenLocationChannels = { navigator.goTo(LocationChannelsRoute) },
                                onOpenWalkieTalkie = { navigator.goTo(WalkieTalkieRoute()) },
                                onOpenPerson = { navigator.goTo(ConversationInfoRoute(it)) },
                                avatarTaps = avatarTaps,
                                composerResetGeneration = composerResetGeneration
                            )
                        }

                        entry<MeshPeerListRoute> {
                            MeshPeerListSheet(
                                isPresented = true,
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(MeshPeerListRoute) },
                                onShowVerification = { navigator.goTo(VerificationRoute()) }
                            )
                        }

                        entry<PrivateChatRoute> { route ->
                            PrivateChatSheet(
                                isPresented = true,
                                peerID = route.conversationID,
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = {
                                    chatViewModel.endPrivateChatIfShowing(route.conversationID)
                                    navigator.remove(route)
                                },
                                onLeft = { pages.endChatUnlessStillOpen(route) },
                                onOpenInfo = { navigator.goTo(ConversationInfoRoute(route.conversationID)) },
                                onOpenMember = { pages.openMember(it) },
                                onShowSecurityVerification = { convId ->
                                    navigator.goTo(SecurityVerificationRoute(convId))
                                },
                                onOpenWalkieTalkie = { target ->
                                    navigator.goTo(target.toRoute())
                                }
                            )
                        }

                        entry<ConversationInfoRoute> { route ->
                            ConversationInfoScreen(
                                peerID = route.conversationID,
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { pages.endChatUnlessStillOpen(route) },
                                onVerify = {
                                    navigator.goTo(SecurityVerificationRoute(route.conversationID))
                                },
                                onOpenChat = { pages.openChatFromPage(it) },
                                onOpenMember = { pages.openMember(it) },
                                onOpenWalkieTalkie = { target -> navigator.goTo(target.toRoute()) },
                                onShowSharedMedia = {
                                    navigator.goTo(SharedMediaRoute(route.conversationID))
                                }
                            )
                            pages.ResumeChatEffect(route)
                        }

                        entry<SharedMediaRoute> { route ->
                            SharedMediaScreen(
                                conversationID = route.conversationID,
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { pages.endChatUnlessStillOpen(route) }
                            )
                            pages.ResumeChatEffect(route)
                        }

                        entry<ProfileRoute> {
                            ProfileScreen(
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(ProfileRoute) },
                                onScan = { navigator.goTo(VerificationRoute(scans = true)) },
                                onOpenSettings = { navigator.goTo(AboutRoute) }
                            )
                        }

                        entry<AboutRoute> {
                            AboutSheet(
                                isPresented = true,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(AboutRoute) },
                                onShowDebug = { navigator.goTo(DebugSettingsRoute) },
                                onEraseEverything = { showPanicConfirmation = true },
                                blockedPeople = rememberBlockedPeople(chatViewModel),
                                onUnblock = chatViewModel::unblock
                            )
                        }

                        entry<DebugSettingsRoute> {
                            DebugSettingsSheet(
                                isPresented = true,
                                onDismiss = { navigator.remove(DebugSettingsRoute) },
                                meshService = chatViewModel.meshService
                            )
                        }

                        entry<LocationChannelsRoute> {
                            LocationChannelsSheet(
                                isPresented = true,
                                onDismiss = { navigator.remove(LocationChannelsRoute) },
                                onOpenPlaceFeed = { navigator.goTo(PlaceFeedRoute) },
                                viewModel = chatViewModel
                            )
                        }

                        entry<PlaceFeedRoute> {
                            PlaceFeedSheetPresenter(
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(PlaceFeedRoute) }
                            )
                        }

                        entry<VerificationRoute> { route ->
                            DisposableEffect(Unit) {
                                // Not when the page is only rebuilt, or a code opened from another
                                // app has just replaced it: how that scan goes is still to be said.
                                onDispose {
                                    if (navigator.backStack.none { it is VerificationRoute }) {
                                        chatViewModel.clearQrScan()
                                    }
                                }
                            }
                            VerificationSheet(
                                isPresented = true,
                                onDismiss = { navigator.remove(route) },
                                viewModel = chatViewModel,
                                targetPeerID = route.peerID,
                                startsScanning = route.scans
                            )
                        }

                        sheetEntry<SecurityVerificationRoute> { route ->
                            SecurityVerificationSheet(
                                isPresented = true,
                                onDismiss = { navigator.remove(route) },
                                viewModel = chatViewModel,
                                peerIDOverride = route.conversationID
                            )
                        }

                        sheetEntry<WalkieTalkieRoute> { route ->
                            if (route.peerID == null &&
                                (currentChannel != null || selectedLocationChannel !is ChannelID.Mesh)
                            ) {
                                LaunchedEffect(route, currentChannel, selectedLocationChannel) {
                                    navigator.remove(route)
                                }
                                return@sheetEntry
                            }
                            com.bitchat.android.ui.walkie.WalkieTalkieContent(
                                initialTarget = route.toWalkieTarget(),
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(route) }
                            )
                        }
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
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readiness.radioChanges().collect { startupGate.onRadiosChanged() }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WifiAwareController.running.collect { running ->
                    if (running && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        activeSession.meshAccess.unified.delegate = activeSession.chatMeshDelegate
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val navigator = session?.navigator ?: return
        if (navigator.backStack.isNotEmpty()) {
            outState.putStringArrayList(KEY_NAV_BACK_STACK, navigator.snapshot())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        if (intent.getBooleanExtra("ACTION_QUIT_APP", false)) {
            Log.d(TAG, "Quit request received, finishing activity")
            finish()
            return
        }

        if (StartupWipe.isIncompleteOnLaunch) return

        if (shutdownCoordinator.get().reopenAfterShutdown()) {
            // Keep the existing foreground Activity window alive so Android 10+ BAL allows
            // AppShutdownCoordinator to launch ProcessRestartActivity once flush completes.
            return
        }

        val activeSession = session ?: return
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (launchedFromHistory) return
        activeSession.launchIntentState.onNewIntent(intent, launchedFromHistory = false)
        // Otherwise it stays pending until the root effect can deliver it.
        // The root must have switched to chat too: right after the welcome it follows a frame later.
        val canDeliver = LaunchIntentPolicy.canDeliver(
            activeSession.startupGate.phase.value,
            activeSession.welcomeHistory.isDue.value
        ) && activeSession.navigator.root == ChatRoute
        if (canDeliver) {
            launchIntents?.deliverPending()
        }
    }

    override fun onResume() {
        super.onResume()
        if (StartupWipe.isIncompleteOnLaunch) return
        val activeSession = session ?: return
        activeSession.notificationManager.setAppBackgroundState(false)
        activeSession.startupGate.onResumed()
        if (activeSession.startupGate.phase.value == AppPhase.READY) {
            try {
                activeSession.meshAccess.unified.delegate = activeSession.chatMeshDelegate
            } catch (_: Exception) { }
        }
    }

    override fun onPause() {
        super.onPause()
        if (StartupWipe.isIncompleteOnLaunch) return
        val activeSession = session ?: return
        activeSession.startupGate.onPaused()
        activeSession.notificationManager.setAppBackgroundState(true)
        try {
            activeSession.meshAccess.unified.delegate = null
        } catch (_: Exception) { }
    }

    override fun onDestroy() {
        session?.let { activeSession ->
            activeSession.notificationManager.setPlaceFeedVisible(false)
            activeSession.navigator.onUserNavigation = null
            // Its screen could no longer be pushed, so the open would be left half done.
            activeSession.privateChatSession.cancelPendingOpen()
            activeSession.privateChatSession.onNavigateToPrivateChat = null
            activeSession.privateChatSession.onClosePrivateChat = null
            activeSession.startupGate.setForegroundServiceRequester(null)
        }
        session = null
        launchIntents = null
        try {
            unregisterReceiver(forceFinishReceiver)
        } catch (_: Exception) { }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_NAV_BACK_STACK = "nav_back_stack"
    }
}
