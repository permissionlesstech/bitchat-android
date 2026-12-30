package com.bitchat.android.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.bitchat.android.MainActivitySession
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.AppPhase
import com.bitchat.android.onboarding.FirstHopScreen
import com.bitchat.android.onboarding.StartupErrorScreen
import com.bitchat.android.ui.chat.ChatScreen
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.PrivateChatSheet
import com.bitchat.android.ui.debug.DebugSettingsSheet
import com.bitchat.android.ui.geohash.LocationChannelsSheet
import com.bitchat.android.ui.invite.AddFriendSheet
import com.bitchat.android.ui.notices.NoticesScreen
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.ui.people.ConversationInfoScreen
import com.bitchat.android.ui.people.MeshPeerListSheet
import com.bitchat.android.ui.people.ProfileScreen
import com.bitchat.android.ui.people.SharedMediaScreen
import com.bitchat.android.ui.people.rememberBlockedPeople
import com.bitchat.android.ui.placefeed.PlaceFeedSheetPresenter
import com.bitchat.android.ui.settings.AboutSheet
import com.bitchat.android.ui.verification.SecurityVerificationSheet
import com.bitchat.android.ui.verification.VerificationSheet
import com.bitchat.android.ui.walkie.WalkieTalkieContent

/**
 * The screen behind every [AppRoute], wired to the others.
 *
 * The view models stay lazy so that each is created by the first screen that needs it: the welcome
 * and the startup error do without [accessPrompts], which starts watching for peers at once.
 */
internal class AppDestinations(
    session: MainActivitySession,
    private val pages: ConversationPages,
    chatViewModel: Lazy<ChatViewModel>,
    accessPrompts: Lazy<AccessPromptsViewModel>,
    noticesViewModel: Lazy<NoticesViewModel>
) {
    private val navigator = session.navigator
    private val startupGate = session.startupGate
    private val welcomeHistory = session.welcomeHistory
    private val chatViewModel by chatViewModel
    private val accessPrompts by accessPrompts
    private val noticesViewModel by noticesViewModel

    /** Registers all of them. What is passed as a function is read by the screen that shows it. */
    fun registerIn(
        scope: EntryProviderScope<NavKey>,
        avatarTaps: QuickTaps,
        composerResetGeneration: () -> Int,
        currentChannel: () -> String?,
        selectedLocationChannel: () -> ChannelID?,
        onEraseEverything: () -> Unit
    ) = with(scope) {
        startupEntries()
        chatEntries(avatarTaps, composerResetGeneration)
        conversationEntries()
        profileAndSettingsEntries(onEraseEverything)
        locationEntries()
        verificationEntries()
        walkieTalkieEntry(currentChannel, selectedLocationChannel)
    }

    private fun EntryProviderScope<NavKey>.startupEntries() {
        entry<StartupErrorRoute>(metadata = ScreenTransitions.rootMetadata()) {
            val initError by startupGate.initError.collectAsState()
            val retrying by startupGate.retrying.collectAsState()
            val phase by startupGate.phase.collectAsState()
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
    }

    private fun EntryProviderScope<NavKey>.chatEntries(
        avatarTaps: QuickTaps,
        composerResetGeneration: () -> Int
    ) {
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
                composerResetGeneration = composerResetGeneration()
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
    }

    private fun EntryProviderScope<NavKey>.conversationEntries() {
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
    }

    private fun EntryProviderScope<NavKey>.profileAndSettingsEntries(onEraseEverything: () -> Unit) {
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
                onEraseEverything = onEraseEverything,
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
    }

    private fun EntryProviderScope<NavKey>.locationEntries() {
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
    }

    private fun EntryProviderScope<NavKey>.verificationEntries() {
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
    }

    private fun EntryProviderScope<NavKey>.walkieTalkieEntry(
        currentChannel: () -> String?,
        selectedLocationChannel: () -> ChannelID?
    ) {
        sheetEntry<WalkieTalkieRoute> { route ->
            val hasLeftMesh = route.peerID == null &&
                (currentChannel() != null || selectedLocationChannel() !is ChannelID.Mesh)
            if (hasLeftMesh) {
                LaunchedEffect(route, currentChannel(), selectedLocationChannel()) {
                    navigator.remove(route)
                }
            }
            // What was on screen stays in the sheet while that slides away.
            val wasShown = remember(route) { !hasLeftMesh }
            if (!wasShown) return@sheetEntry
            WalkieTalkieContent(
                initialTarget = route.toWalkieTarget(),
                viewModel = chatViewModel,
                accessPrompts = accessPrompts,
                onDismiss = { navigator.remove(route) }
            )
        }
    }
}
