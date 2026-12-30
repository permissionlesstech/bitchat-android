package com.bitchat.android

import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.ConversationInfoScreen
import com.bitchat.android.navigation.ConversationRoute
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.button.catchQuickTaps
import com.bitchat.android.groups.GroupMember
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
import com.bitchat.android.ui.miniapps.MiniAppScreen
import com.bitchat.android.ui.miniapps.MiniAppsScreen
import com.bitchat.android.ui.notices.NoticesScreen
import com.bitchat.android.ui.notices.NoticesViewModel
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.invite.ChannelShare
import com.bitchat.android.invite.InviteLink
import com.bitchat.android.navigation.AboutRoute
import com.bitchat.android.navigation.AppNavigator
import com.bitchat.android.navigation.BitchatNavDisplay
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.DebugSettingsRoute
import com.bitchat.android.navigation.FriendInviteRoute
import com.bitchat.android.navigation.LocationChannelsRoute
import com.bitchat.android.navigation.MeshPeerListRoute
import com.bitchat.android.navigation.PeopleRoute
import com.bitchat.android.navigation.StartupErrorRoute
import com.bitchat.android.navigation.WelcomeRoute
import com.bitchat.android.navigation.LaunchIntentPolicy
import com.bitchat.android.navigation.NoticesRoute
import com.bitchat.android.navigation.PlaceFeedRoute
import com.bitchat.android.navigation.PrivateChatRoute
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.ui.rememberBlockedPeople
import com.bitchat.android.ui.SharedMediaScreen
import com.bitchat.android.navigation.MiniAppRoute
import com.bitchat.android.navigation.MiniAppsRoute
import com.bitchat.android.navigation.SharedMediaRoute
import com.bitchat.android.navigation.ScreenTransitions
import com.bitchat.android.navigation.SecurityVerificationRoute
import com.bitchat.android.navigation.SessionDialogs
import com.bitchat.android.navigation.VerificationRoute
import com.bitchat.android.navigation.WalkieTalkieRoute
import com.bitchat.android.navigation.rootRouteFor
import com.bitchat.android.navigation.sheetEntry
import com.bitchat.android.onboarding.AppPhase
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.StartupErrorScreen
import com.bitchat.android.onboarding.FirstHopScreen
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.panic.WipeIncompleteScreen
import com.bitchat.android.service.AppShutdownCoordinator
import com.bitchat.android.service.ForegroundServiceStartRetry
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.AboutSheet
import com.bitchat.android.ui.AddFriendSheet
import com.bitchat.android.ui.ChatScreen
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.LocationChannelsSheet
import com.bitchat.android.ui.MeshPeerListSheet
import com.bitchat.android.ui.geohashLevelForLength
import com.bitchat.android.service.notifications.NotificationFocusState
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.OrientationAwareActivity
import com.bitchat.android.ui.PrivateChatSheet
import com.bitchat.android.ui.SecurityVerificationSheet
import com.bitchat.android.ui.VerificationSheet
import com.bitchat.android.ui.debug.DebugSettingsSheet
import com.bitchat.android.ui.placefeed.PlaceFeedSheetPresenter
import com.bitchat.android.ui.session.MainActivitySession
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.ui.walkie.WalkieTarget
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
    private val visibilityOwner = Any()
    private val isActivityStarted = mutableStateOf(false)
    private val activityStartGeneration = mutableIntStateOf(0)
    private val chatViewModel: ChatViewModel by viewModels()
    private val accessPrompts: AccessPromptsViewModel by viewModels()
    private val noticesViewModel: NoticesViewModel by viewModels()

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
                        val pending = launchIntentState.consumePendingIntent()
                        if (pending != null) {
                            handleNotificationIntent(pending, navigator)
                            handleExternalUriIntent(pending, navigator)
                        }
                    }
                }

                AppForegroundEffect(
                    liveVoiceManager = liveVoiceManager,
                    liveVideoManager = liveVideoManager
                )

                val started = isActivityStarted.value
                val startGen = activityStartGeneration.intValue
                val currentChannel by chatViewModel.currentChannel.collectAsState()
                val selectedLocationChannel by chatViewModel.selectedLocationChannel.collectAsState()
                val selectedPrivateChatPeer by chatViewModel.selectedPrivateChatPeer.collectAsState()
                val loadedConversationID by chatViewModel.loadedConversationID.collectAsState()
                val connectedPeers by chatViewModel.connectedPeers.collectAsState()
                val topRoute = navigator.top
                val visiblePrivateChatID = if (started && selectedPrivateChatPeer != null) {
                    val routeConversationID = when (topRoute) {
                        is PrivateChatRoute -> topRoute.conversationID
                        is WalkieTalkieRoute -> topRoute.peerID
                        else -> null
                    }
                    if (
                        routeConversationID != null &&
                        chatViewModel.isSameConversation(selectedPrivateChatPeer!!, routeConversationID)
                    ) {
                        selectedPrivateChatPeer
                    } else {
                        null
                    }
                } else {
                    null
                }
                val visibleHistoryLoaded = visiblePrivateChatID != null &&
                    loadedConversationID != null &&
                    chatViewModel.isSameConversation(visiblePrivateChatID, loadedConversationID!!)
                LaunchedEffect(visiblePrivateChatID, visibleHistoryLoaded, startGen) {
                    chatViewModel.setVisiblePrivateChat(visiblePrivateChatID, visibilityOwner)
                }
                LaunchedEffect(topRoute, currentChannel, selectedLocationChannel) {
                    val placeFeedFocused = topRoute == PlaceFeedRoute
                    val publicTimelineFocused = topRoute == ChatRoute
                    activeSession.notificationManager.setPublicTimelineVisible(publicTimelineFocused)
                    activeSession.notificationManager.setPlaceFeedVisible(placeFeedFocused)
                    if (placeFeedFocused) {
                        activeSession.notificationManager.clearPlaceFeedNotifications()
                    } else if (publicTimelineFocused) {
                        val location = selectedLocationChannel
                        if (location is ChannelID.Location) {
                            activeSession.notificationManager.clearNotificationsForGeohash(
                                location.channel.geohash
                            )
                        } else if (currentChannel == null) {
                            activeSession.notificationManager.clearMeshMentionNotifications()
                        }
                    }
                }
                LaunchedEffect(topRoute, currentChannel, selectedLocationChannel, connectedPeers) {
                    when {
                        // The profile of someone whose chat is not open.
                        topRoute is ConversationRoute && !navigator.isChatOpen(topRoute.conversationID) -> {
                            liveVoiceManager.clearVisibleConversation()
                            liveVideoManager.clearVisibleConversation()
                        }
                        topRoute is ConversationRoute &&
                            GroupIds.isGroup(topRoute.conversationID) -> {
                            liveVoiceManager.showGroup(topRoute.conversationID)
                            liveVideoManager.clearVisibleConversation()
                        }
                        topRoute is ConversationRoute -> {
                            val meshPeerID = ContactDirectory.resolve(topRoute.conversationID).meshPeerID
                                ?: topRoute.conversationID
                            liveVoiceManager.showDirectMessage(meshPeerID)
                            liveVideoManager.showDirectMessage(meshPeerID)
                        }
                        topRoute is WalkieTalkieRoute -> {
                            if (topRoute.peerID != null && GroupIds.isGroup(topRoute.peerID)) {
                                liveVoiceManager.showGroup(topRoute.peerID)
                                liveVideoManager.clearVisibleConversation()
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
                            // A retry that worked clears both; this screen keeps them while it fades out.
                            var lastError by remember { mutableStateOf(initError) }
                            LaunchedEffect(initError) { initError?.let { lastError = it } }
                            StartupErrorScreen(
                                errorMessage = (initError ?: lastError)?.let { stringResource(it) }.orEmpty(),
                                retrying = retrying || phase == AppPhase.READY,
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
                                noticesViewModel = noticesViewModel,
                                onOpenPeerList = { navigator.goTo(MeshPeerListRoute) },
                                onOpenPeople = { navigator.goTo(PeopleRoute) },
                                onOpenProfile = { navigator.goTo(ProfileRoute) },
                                onOpenLocationChannels = { navigator.goTo(LocationChannelsRoute) },
                                onOpenNotices = { navigator.goTo(NoticesRoute) },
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
                                onShowVerification = { navigator.goTo(VerificationRoute()) },
                                onShowAddFriend = { navigator.goTo(FriendInviteRoute()) }
                            )
                        }

                        entry<PeopleRoute> {
                            MeshPeerListSheet(
                                isPresented = true,
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(PeopleRoute) },
                                onShowVerification = { navigator.goTo(VerificationRoute()) },
                                onShowAddFriend = { navigator.goTo(FriendInviteRoute()) },
                                startsAtPeople = true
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
                                onLeft = { endChatUnlessStillOpen(route, navigator) },
                                onOpenInfo = { navigator.goTo(ConversationInfoRoute(route.conversationID)) },
                                onOpenMember = { openMember(it, navigator) },
                                onShowSecurityVerification = { convId ->
                                    navigator.goTo(SecurityVerificationRoute(convId))
                                },
                                onOpenWalkieTalkie = { target ->
                                    navigator.goTo(target.toRoute())
                                },
                                onOpenMiniApps = { navigator.goTo(MiniAppsRoute(route.conversationID)) },
                                onOpenMiniApp = { invite, host ->
                                    navigator.goTo(MiniAppRoute(route.conversationID, invite, host))
                                }
                            )
                        }

                        entry<ConversationInfoRoute> { route ->
                            ConversationInfoScreen(
                                peerID = route.conversationID,
                                viewModel = chatViewModel,
                                accessPrompts = accessPrompts,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { endChatUnlessStillOpen(route, navigator) },
                                onVerify = {
                                    navigator.goTo(SecurityVerificationRoute(route.conversationID))
                                },
                                onOpenChat = { openChatFromPage(it, navigator) },
                                onOpenMember = { openMember(it, navigator) },
                                onOpenWalkieTalkie = { target -> navigator.goTo(target.toRoute()) },
                                onShowSharedMedia = {
                                    navigator.goTo(SharedMediaRoute(route.conversationID))
                                }
                            )
                            ResumeChatEffect(route, navigator)
                        }

                        entry<SharedMediaRoute> { route ->
                            SharedMediaScreen(
                                conversationID = route.conversationID,
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { endChatUnlessStillOpen(route, navigator) }
                            )
                            ResumeChatEffect(route, navigator)
                        }

                        entry<MiniAppsRoute> { route ->
                            MiniAppsScreen(
                                conversationID = route.conversationID,
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { endChatUnlessStillOpen(route, navigator) },
                                onOpen = { invite ->
                                    navigator.replaceIfTop(route, MiniAppRoute(route.conversationID, invite))
                                }
                            )
                            ResumeChatEffect(route, navigator)
                        }

                        entry<MiniAppRoute> { route ->
                            MiniAppScreen(
                                conversationID = route.conversationID,
                                inviteText = route.invite,
                                host = route.host,
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(route) },
                                onLeft = { endChatUnlessStillOpen(route, navigator) }
                            )
                            ResumeChatEffect(route, navigator)
                        }

                        entry<ProfileRoute> {
                            ProfileScreen(
                                viewModel = chatViewModel,
                                onDismiss = { navigator.remove(ProfileRoute) },
                                onScan = { navigator.goTo(VerificationRoute(scans = true)) },
                                onOpenSettings = { navigator.goTo(AboutRoute) },
                                onInviteFriends = { navigator.goTo(FriendInviteRoute()) }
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
                                onOpenNotices = { navigator.goTo(NoticesRoute) },
                                viewModel = chatViewModel,
                                noticesViewModel = noticesViewModel
                            )
                        }

                        entry<NoticesRoute> {
                            NoticesScreen(
                                viewModel = noticesViewModel,
                                onDismiss = { navigator.remove(NoticesRoute) }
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
                                startsScanning = route.scans,
                                onInviteScanned = { code ->
                                    navigator.remove(route)
                                    navigator.goTo(
                                        FriendInviteRoute(initialInput = code, opensAddTab = true)
                                    )
                                }
                            )
                        }

                        entry<FriendInviteRoute> { route ->
                            AddFriendSheet(
                                viewModel = chatViewModel,
                                initialInput = route.initialInput,
                                startsOnAddTab = route.opensAddTab,
                                onDismiss = { navigator.remove(route) },
                                onInviteAccepted = { conversationID ->
                                    // Remove before starting the pending open so navigator.onUserNavigation
                                    // does not cancel the newly started private-chat transition.
                                    navigator.remove(route)
                                    chatViewModel.showPrivateChatSheet(conversationID)
                                }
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
                            val hasLeftMesh = route.peerID == null &&
                                (currentChannel != null || selectedLocationChannel !is ChannelID.Mesh)
                            if (hasLeftMesh) {
                                LaunchedEffect(route, currentChannel, selectedLocationChannel) {
                                    navigator.remove(route)
                                }
                            }
                            // What was on screen stays in the sheet while that slides away.
                            val wasShown = remember(route) { !hasLeftMesh }
                            if (!wasShown) return@sheetEntry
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
            val pending = activeSession.launchIntentState.consumePendingIntent() ?: return
            handleNotificationIntent(pending, activeSession.navigator)
            handleExternalUriIntent(pending, activeSession.navigator)
        }
    }

    override fun onStart() {
        super.onStart()
        if (StartupWipe.isIncompleteOnLaunch) return
        isActivityStarted.value = true
        activityStartGeneration.intValue += 1
        NotificationFocusState.onActivityStarted(visibilityOwner)
        val activeSession = session ?: return
        activeSession.notificationManager.setAppBackgroundState(false)
    }

    override fun onStop() {
        if (!StartupWipe.isIncompleteOnLaunch) {
            isActivityStarted.value = false
            NotificationFocusState.onActivityStopped(visibilityOwner)
            session?.let { activeSession ->
                activeSession.notificationManager.setAppBackgroundState(true)
                activeSession.privateChatSession.clearVisibleConversation(visibilityOwner)
            }
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (StartupWipe.isIncompleteOnLaunch) return
        val activeSession = session ?: return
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
        try {
            activeSession.meshAccess.unified.delegate = null
        } catch (_: Exception) { }
    }

    override fun onDestroy() {
        NotificationFocusState.onActivityStopped(visibilityOwner)
        session?.let { activeSession ->
            activeSession.privateChatSession.clearVisibleConversation(visibilityOwner)
            activeSession.notificationManager.setPlaceFeedVisible(false)
            activeSession.navigator.onUserNavigation = null
            // Its screen could no longer be pushed, so the open would be left half done.
            activeSession.privateChatSession.cancelPendingOpen()
            activeSession.privateChatSession.onNavigateToPrivateChat = null
            activeSession.privateChatSession.onClosePrivateChat = null
            activeSession.startupGate.setForegroundServiceRequester(null)
        }
        session = null
        try {
            unregisterReceiver(forceFinishReceiver)
        } catch (_: Exception) { }
        super.onDestroy()
    }

    /** A chat and the pages about it are one conversation, which ends with the last of them. */
    private fun endChatUnlessStillOpen(left: ConversationRoute, navigator: AppNavigator) {
        // Turned, or in another language or text size: the same page is about to show again.
        if (isChangingConfigurations) return
        if (!navigator.staysInConversation(left)) {
            chatViewModel.endPrivateChatIfShowing(left.conversationID)
        }
    }

    /**
     * A page about a chat that is back in front makes that chat the active one again, which another
     * chat above it may have been. The chat itself does so when it shows.
     */
    @Composable
    private fun ResumeChatEffect(route: ConversationRoute, navigator: AppNavigator) {
        LaunchedEffect(route) {
            if (navigator.isChatOpen(route.conversationID)) {
                chatViewModel.resumePrivateChat(route.conversationID)
            }
        }
    }

    private fun openMember(member: GroupMember, navigator: AppNavigator) {
        val conversationID = ContactIdentityResolver
            .contactConversationIdForFingerprint(member.fingerprint) ?: return
        chatViewModel.rememberNameOf(member.fingerprint, member.nickname)
        navigator.goTo(ConversationInfoRoute(conversationID))
    }

    /** Goes back to a chat that is still open below, and opens it on top otherwise. */
    private fun openChatFromPage(conversationID: String, navigator: AppNavigator) {
        if (returnToOpenChat(conversationID, navigator)) return
        chatViewModel.showPrivateChatSheet(
            conversationID,
            onOpening = { navigator.popTo(PrivateChatRoute(conversationID)) }
        )
    }

    /** Goes back to a chat that is still open and loaded. Returns false if there is none. */
    private fun returnToOpenChat(conversationID: String, navigator: AppNavigator): Boolean {
        val isLoaded = chatViewModel.loadedConversationID.value
            ?.let { chatViewModel.isSameConversation(it, conversationID) } == true
        return isLoaded && navigator.popTo(PrivateChatRoute(conversationID))
    }

    private fun handleNotificationIntent(intent: Intent, navigator: AppNavigator) {
        val shouldOpenPrivateChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_PRIVATE_CHAT,
            false
        )
        val shouldOpenGeohashChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_GEOHASH_CHAT,
            false
        )
        val shouldOpenPlaceFeed = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_PLACE_FEED,
            false
        )

        when {
            shouldOpenPlaceFeed -> {
                if (navigator.popTo(ChatRoute)) {
                    navigator.goTo(PlaceFeedRoute)
                    session?.notificationManager?.clearPlaceFeedNotifications()
                }
            }
            shouldOpenPrivateChat -> {
                val peerID = intent.getStringExtra(NotificationManager.EXTRA_PEER_ID)
                val openCrewRadar = GroupIds.isGroup(peerID) &&
                    intent.getBooleanExtra(NotificationManager.EXTRA_OPEN_CREW_RADAR, false)
                if (peerID != null && openCrewRadar && returnToOpenChat(peerID, navigator)) {
                    // A call for help also notifies over its own chat. Closing that chat to open
                    // it again could end it on the way, and with it the request for the radar.
                    chatViewModel.showCrewRadar(peerID)
                    chatViewModel.clearNotificationsForSender(peerID)
                } else if (peerID != null && navigator.popTo(ChatRoute)) {
                    chatViewModel.showPrivateChatSheet(
                        peerID,
                        openCrewRadar = openCrewRadar,
                        onOpening = { navigator.goTo(MeshPeerListRoute) }
                    )
                    chatViewModel.clearNotificationsForSender(peerID)
                }
            }
            shouldOpenGeohashChat -> {
                val geohash = intent.getStringExtra(NotificationManager.EXTRA_GEOHASH)
                if (geohash != null && navigator.popTo(ChatRoute)) {
                    val level = when (geohash.length) {
                        7 -> GeohashChannelLevel.BLOCK
                        6 -> GeohashChannelLevel.NEIGHBORHOOD
                        5 -> GeohashChannelLevel.CITY
                        4 -> GeohashChannelLevel.PROVINCE
                        2 -> GeohashChannelLevel.REGION
                        else -> GeohashChannelLevel.CITY
                    }
                    val channelId = ChannelID.Location(GeohashChannel(level, geohash))
                    chatViewModel.selectLocationChannel(channelId)
                    chatViewModel.setCurrentGeohash(geohash)
                    chatViewModel.clearNotificationsForGeohash(geohash)
                }
            }
        }
    }

    private fun handleExternalUriIntent(intent: Intent, navigator: AppNavigator) {
        val uri = intent.data ?: return
        routeExternalDeepLink(
            rawUri = uri.toString(),
            scheme = uri.scheme,
            host = uri.host,
            navigator = navigator,
            onVerifyScan = chatViewModel::scanQR,
            onEndPrivateChat = chatViewModel::endPrivateChat,
            onSelectGeohash = { geohash ->
                val channel = GeohashChannel(geohashLevelForLength(geohash.length), geohash)
                chatViewModel.selectLocationChannel(ChannelID.Location(channel))
                chatViewModel.setCurrentGeohash(geohash)
                chatViewModel.clearNotificationsForGeohash(geohash)
            }
        )
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_NAV_BACK_STACK = "nav_back_stack"
    }
}

internal fun routeExternalDeepLink(
    rawUri: String,
    scheme: String?,
    host: String?,
    navigator: AppNavigator,
    onVerifyScan: (String) -> Unit,
    onEndPrivateChat: () -> Unit,
    onSelectGeohash: (String) -> Unit
): Boolean {
    if (scheme.equals("bitchat", ignoreCase = true) && host.equals("verify", ignoreCase = true)) {
        // Never push verification over the startup error or an uninitialized stack; always unwind
        // cleanly to ChatRoute first and pass peerID = null so stale private-chat selection
        // cannot bleed into an external verification deep link.
        if (!navigator.popTo(ChatRoute)) return false
        navigator.goTo(VerificationRoute(peerID = null))
        onVerifyScan(rawUri)
        return true
    }

    if (InviteLink.parse(rawUri) != null) {
        // External invites never auto-accept silently: unwind to ChatRoute and ask first (without
        // starting the camera scanner).
        if (!navigator.popTo(ChatRoute)) return false
        onEndPrivateChat()
        navigator.goTo(FriendInviteRoute(initialInput = rawUri, opensAddTab = true))
        return true
    }

    val geohash = ChannelShare.parseGeohashDeepLink(rawUri)
    if (geohash != null) {
        if (!navigator.popTo(ChatRoute)) return false
        onEndPrivateChat()
        onSelectGeohash(geohash)
        return true
    }

    return false
}

private fun WalkieTarget.toRoute(): WalkieTalkieRoute = when (this) {
    WalkieTarget.PublicMesh -> WalkieTalkieRoute()
    is WalkieTarget.Direct -> WalkieTalkieRoute(peerID, meshPeerID, displayName)
    is WalkieTarget.Group -> WalkieTalkieRoute(peerID = conversationID, displayName = name)
}

private fun WalkieTalkieRoute.toWalkieTarget(): WalkieTarget = when {
    peerID == null -> WalkieTarget.PublicMesh
    GroupIds.isGroup(peerID) -> WalkieTarget.Group(peerID, displayName.orEmpty())
    else -> WalkieTarget.Direct(peerID, meshPeerID ?: peerID, displayName.orEmpty())
}

@Composable
private fun AppForegroundEffect(
    liveVoiceManager: LiveVoiceManager,
    liveVideoManager: LiveVideoManager
) {
    val processLifecycleOwner = remember { ProcessLifecycleOwner.get() }
    DisposableEffect(processLifecycleOwner, liveVoiceManager, liveVideoManager) {
        val lifecycle = processLifecycleOwner.lifecycle
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(true)
                liveVideoManager.setAppForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(false)
                liveVideoManager.setAppForeground(false)
            }
        }
        lifecycle.addObserver(observer)
        val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        liveVoiceManager.setAppForeground(started)
        liveVideoManager.setAppForeground(started)
        onDispose {
            lifecycle.removeObserver(observer)
        }
    }
}
