package com.bitchat.android.ui.chat

import com.bitchat.android.chat.timelineComposerKey
import com.bitchat.android.ui.ComposerProblem
import com.bitchat.android.ui.composer.CommandContext
import com.bitchat.android.ui.composer.CommandSuggestionsBox
import com.bitchat.android.ui.composer.ComposerAttachmentCard
import com.bitchat.android.ui.composer.ComposerPanel
import com.bitchat.android.ui.composer.ComposerProblemCard
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ComposerUnavailableCard
import com.bitchat.android.ui.composer.ComposerWaitingCard
import com.bitchat.android.ui.composer.MentionSuggestionsBox
import com.bitchat.android.ui.composer.MessageInput
import com.bitchat.android.ui.composer.ReachKind
import com.bitchat.android.ui.composer.ShownAttachment
import com.bitchat.android.ui.composer.appendMention
import com.bitchat.android.ui.composer.completeMention
import com.bitchat.android.ui.composer.filterMentionCandidates
import com.bitchat.android.ui.composer.mentionQueryAt
import com.bitchat.android.ui.composer.suggestCommands
import com.bitchat.android.ui.groups.ConfirmationDialog
import com.bitchat.android.ui.isUnannouncedNickname
import com.bitchat.android.ui.message.MessageUserActions
import com.bitchat.android.ui.message.MessagesList
import com.bitchat.android.ui.message.ScrollToLatestButton
import com.bitchat.android.ui.message.messageMenuActions
import com.bitchat.android.ui.people.PrivateChatSheet
import com.bitchat.android.ui.readableContentWidth
import com.bitchat.android.ui.rememberMentionPeerIdentities
import com.bitchat.android.ui.settings.AboutSheet
import com.bitchat.android.ui.settings.PasswordPromptDialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.chat.CommandSuggestion
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.chat.disambiguatedGeohashDisplayName
import com.bitchat.android.chat.disambiguatedMeshDisplayName
import com.bitchat.android.chat.duplicateGeohashBaseNames
import com.bitchat.android.chat.duplicateMeshBaseNames
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.core.ui.component.sheet.HeaderFadeClearance
import com.bitchat.android.core.ui.component.sheet.headerFade
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.ui.theme.LocalPaperPalette
import android.os.Build
import com.bitchat.android.core.ui.component.paper.PaperIcons
// [Goose] Bridge file share events to ViewModel via dispatcher is installed in ChatScreen composition
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.notices.NoticeStrip
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.media.rememberAttachmentPicker
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState

/**
 * Main ChatScreen - REFACTORED to use component-based architecture
 * This is now a coordinator that orchestrates the following UI components:
 * - ChatHeader: App bar, navigation, peer counter
 * - MessageComponents: Message display and formatting
 * - InputComponents: Message input and command suggestions
 * - SidebarComponents: Navigation drawer with channels and people
 * - AboutSheet: App info and password prompts
 * - ChatUIUtils: Utility functions for formatting and colors
 */
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    noticesViewModel: NoticesViewModel,
    onOpenPeerList: () -> Unit = { viewModel.showMeshPeerList() },
    onOpenPeople: () -> Unit = onOpenPeerList,
    onOpenProfile: () -> Unit = {},
    onOpenLocationChannels: () -> Unit = {},
    onOpenNotices: () -> Unit = {},
    onOpenWalkieTalkie: () -> Unit = {},
    /** Opens the profile of whoever wrote a message. */
    onOpenPerson: (conversationID: String) -> Unit = {},
    /** Three quick taps on our avatar ask to erase everything. */
    avatarTaps: QuickTaps = remember { QuickTaps() },
    composerResetGeneration: Int = 0
) {
    val colorScheme = MaterialTheme.colorScheme
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val hasUnreadChannels by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val channelMessages by viewModel.channelMessages.collectAsStateWithLifecycle()
    val privateChatSheetPeer by viewModel.privateChatSheetPeer.collectAsStateWithLifecycle()

    val sessionDrafts = viewModel.timelineDrafts
    val drafts = rememberSaveable(saver = sessionDrafts.saver()) { sessionDrafts }
    var lastComposerResetGeneration by rememberSaveable { mutableIntStateOf(composerResetGeneration) }
    if (composerResetGeneration != lastComposerResetGeneration) {
        lastComposerResetGeneration = composerResetGeneration
        drafts.clear()
    }
    var showFullScreenImageViewer by remember { mutableStateOf(false) }
    var viewerPhotos by remember { mutableStateOf(emptyList<ViewerPhoto>()) }
    var initialViewerIndex by remember { mutableStateOf(0) }
    var forceScrollToBottom by remember { mutableStateOf(false) }
    val timelineReports = remember { TimelineReports() }
    val reactionPicker = rememberReactionPickerState()
    var blocking by remember { mutableStateOf<MessageUserActions?>(null) }
    val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
    val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    val protectedChannels by viewModel.passwordProtectedChannels.collectAsStateWithLifecycle()

    val isConnected by viewModel.isConnected.collectAsStateWithLifecycle()

    // Get location channel info for timeline switching
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()

    // Determine what messages to show based on current context (unified timelines)
    // Legacy private chat timeline removed - private chats now exclusively use PrivateChatSheet
    val displayMessages = when {
        currentChannel != null -> channelMessages[currentChannel] ?: emptyList()
        else -> {
            val locationChannel = selectedLocationChannel
            if (locationChannel is com.bitchat.android.geohash.ChannelID.Location) {
                val geokey = "geo:${locationChannel.channel.geohash}"
                channelMessages[geokey] ?: emptyList()
            } else {
                messages // Mesh timeline
            }
        }
    }

    // Identity of the timeline on screen, derived exactly like displayMessages above. Drives the
    // per-conversation scroll position and animation state in MessagesList.
    val conversationKey = when {
        currentChannel != null -> "channel:$currentChannel"
        else -> {
            val locationChannel = selectedLocationChannel
            if (locationChannel is com.bitchat.android.geohash.ChannelID.Location) {
                "geo:${locationChannel.channel.geohash}"
            } else {
                "mesh"
            }
        }
    }

    val latestConversationKey by rememberUpdatedState(conversationKey)

    val composerKey = com.bitchat.android.chat.timelineComposerKey(conversationKey)
    val replyTarget = replyTargets[composerKey]
    val messageText = drafts[composerKey]

    fun reply(message: com.bitchat.android.model.BitchatMessage) {
        com.bitchat.android.ui.replies.QuotedReplies.target(message, replyLabels)
            ?.let { viewModel.startReply(composerKey, it) }
    }

    // Unwind chat-local overlays (image viewer, reaction picker, reply bar, classic #channel)
    // before Navigation 3 exits the root ChatRoute.
    BackHandler(
        enabled = showFullScreenImageViewer ||
            reactionPicker.target != null ||
            replyTarget != null ||
            currentChannel != null
    ) {
        when {
            showFullScreenImageViewer -> showFullScreenImageViewer = false
            reactionPicker.target != null -> reactionPicker.dismiss()
            replyTarget != null -> viewModel.cancelReply(composerKey)
            currentChannel != null -> viewModel.switchToChannel(null)
        }
    }
    val repliedTo = replyTarget?.let { target -> displayMessages.lastOrNull { it.id == target.messageID } }
    val replyAccent = com.bitchat.android.ui.replies.quoteAccentColor(
        quoted = repliedTo,
        isOwn = repliedTo?.let(viewModel::isOwnMessage) == true
    )

    val knownMentionPeers = remember(
        currentChannel,
        selectedLocationChannel,
        connectedPeers,
        peerNicknames,
        geohashPeople,
    ) {
        if (
            currentChannel == null && selectedLocationChannel is ChannelID.Location
        ) {
            val duplicateNames = duplicateGeohashBaseNames(geohashPeople)
            geohashPeople.mapNotNull { person ->
                if (isUnannouncedNickname(person.displayName)) return@mapNotNull null
                val displayName = disambiguatedGeohashDisplayName(person, duplicateNames)
                displayName to PeerIdentity.nostr(person.id)
            }
        } else {
            val duplicateNames = duplicateMeshBaseNames(peerNicknames)
            connectedPeers.mapNotNull { peerID ->
                peerNicknames[peerID]?.let { displayName ->
                    disambiguatedMeshDisplayName(peerID, displayName, duplicateNames) to
                        PeerIdentity.mesh(peerID)
                }
            }
        }
    }
    val mentionPeerIdentities = rememberMentionPeerIdentities(
        displayMessages, knownMentionPeers, conversationKey
    )

    // Nearby chat is offered right where its messages would be: a card while the timeline is empty,
    // a slim banner once there is something to read or the user has said "not now".
    val access by accessPrompts.state.collectAsStateWithLifecycle()
    val nearbySwitch = rememberNearbySwitch(accessPrompts, access.nearby)
    // The welcome ended on "Turn on mesh chat": ask right away, over the card that explains it.
    val nearbyRequested by accessPrompts.nearbyRequested.collectAsStateWithLifecycle()
    LaunchedEffect(nearbyRequested) {
        if (nearbyRequested && accessPrompts.takeNearbyRequest() && access.nearby != NearbyStatus.READY) {
            nearbySwitch.turnOn()
        }
    }
    val nearbyMissing = access.nearby != NearbyStatus.READY &&
        (currentChannel != null || selectedLocationChannel !is ChannelID.Location)
    val showNearbyBanner = nearbyMissing && (access.nearbyMinimized || displayMessages.isNotEmpty())
    val showNearbyCard = nearbyMissing && !showNearbyBanner
    LifecycleResumeEffect(accessPrompts) {
        accessPrompts.refresh()
        onPauseOrDispose { }
    }
    // Held through the exit animation, when the status already reads as resolved.
    var shownNearbyStatus by remember { mutableStateOf(access.nearby) }
    if (nearbyMissing) shownNearbyStatus = access.nearby

    // Notices that were not seen yet are announced in the chat they belong to, the nearby one.
    val notices by noticesViewModel.state.collectAsStateWithLifecycle()
    val showNoticeStrip = notices.new.isNotEmpty() &&
        currentChannel == null && selectedLocationChannel !is ChannelID.Location
    // Held through the exit animation, when they have already been seen.
    var shownNotices by remember { mutableStateOf(notices.new) }
    if (notices.new.isNotEmpty()) shownNotices = notices.new

    // Determine whether to show media buttons (only hide in geohash location chats)
    val showMediaButtons = when {
        currentChannel != null -> true
        else -> selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location
    }

    val attachments by viewModel.attachments.collectAsStateWithLifecycle()
    // One chosen for the mesh waits there while a location channel, which takes none, is open.
    val attachment = attachments[attachmentChat(null, currentChannel)].takeIf { showMediaButtons }

    fun sendText() {
        val text = drafts.take(composerKey).trim()
        if (text.isEmpty()) return
        forceScrollToBottom = !forceScrollToBottom
        viewModel.sendComposerMessage(composerKey, text)
    }

    /**
     * Sends the attachment and then the text typed with it. Both belong to this conversation, also
     * if another one is open by the time the text can follow.
     */
    fun sendAttachmentAndText() {
        val text = drafts.take(composerKey).trim()
        val reply = if (text.isEmpty()) null else viewModel.takeReply(composerKey)
        val timeline = viewModel.currentPublicTimeline()
        viewModel.sendAttachment(null, currentChannel) {
            forceScrollToBottom = !forceScrollToBottom
            if (text.isNotEmpty()) {
                viewModel.sendComposerMessage(composerKey, text, timeline, reply)
            }
        }
    }

    // Use WindowInsets to handle keyboard properly
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background) // Extend background to fill entire screen including status bar
    ) {
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        // Measured, since the header grows with the text size.
        var headerHeight by remember { mutableStateOf(ChatHeaderHeight) }
        val statusBarHeight = WindowInsets.pageTop.asPaddingValues().calculateTopPadding()
        var bannersHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current

        // Main content area that responds to keyboard/window insets
        ConversationScaffold(
            topContentPadding = statusBarHeight + headerHeight + bannersHeight + HeaderFadeClearance,
            modifier = Modifier
                .fillMaxSize()
                .readableContentWidth()
                .then(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // Android 11+: Handle both IME and navigation bar insets in Compose
                        Modifier.windowInsetsPadding(
                            WindowInsets.ime.union(WindowInsets.navigationBars)
                        )
                    } else {
                        // Android 10 and below: Window is resized by the system (adjustResize),
                        // so only account for the navigation bar.
                        Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    }
                ),
            composer = {
                Column {
                    BackgroundActivityPrompt(accessPrompts)
                    MentionPrompt(
                        viewModel = accessPrompts,
                        conversationKey = conversationKey,
                        messages = displayMessages,
                        myPeerID = viewModel.meshServiceFacade.myPeerID,
                        nickname = nickname,
                        busy = messageText.text.isNotBlank() || attachment != null,
                        isOffered = currentChannel == null
                    )
                    ChatInputSection(
                        messageText = messageText,
                        onMessageTextChange = { newText: TextFieldValue -> drafts[composerKey] = newText },
                        onSend = {
                            if (attachment == null) sendText() else sendAttachmentAndText()
                        },
                        onSendVoiceNote = { peer, channel, path ->
                            viewModel.sendVoiceNote(peer, channel, path) {
                                forceScrollToBottom = !forceScrollToBottom
                            }
                        },
                        onStreamEnded = { peer, channel, path ->
                            viewModel.sendStreamRecording(peer, channel, path) {
                                forceScrollToBottom = !forceScrollToBottom
                            }
                        },
                        attachment = attachment,
                        onAttach = viewModel::attach,
                        onRemoveAttachment = { viewModel.removeAttachment(null, currentChannel) },
                        recorderFactory = viewModel::createVoiceRecorder,
                        videoActions = viewModel.videoComposerActions,
                        commandContext = CommandContext(
                            isChannel = currentChannel != null,
                            isLocation = currentChannel == null && selectedLocationChannel is ChannelID.Location
                        ),
                        mentionCandidates = viewModel::publicMentionCandidates,
                        mentionPeerIdentities = mentionPeerIdentities,
                        selectedPrivatePeer = null,
                        currentChannel = currentChannel,
                        nickname = nickname,
                        colorScheme = colorScheme,
                        showMediaButtons = showMediaButtons,
                        reach = publicReach(currentChannel, selectedLocationChannel, bridgeUiState),
                        onNearbyOnlyChange = if (bridgeUiState.enabled) viewModel::setBridgeNearbyOnly else null,
                        sendingUnavailable = if (currentChannel != null && currentChannel in protectedChannels) {
                            stringResource(R.string.composer_channel_protected)
                        } else null,
                        // Live voice belongs to the Bluetooth mesh, so the walkie-talkie is offered only there.
                        onOpenWalkieTalkie = if (
                            currentChannel == null && selectedLocationChannel is ChannelID.Mesh
                        ) {
                            {
                                focusManager.clearFocus()
                                onOpenWalkieTalkie()
                            }
                        } else null,
                        replyTarget = replyTarget,
                        replyAccent = replyAccent,
                        onCancelReply = { viewModel.cancelReply(composerKey) }
                    )
                            }
            },
            messages = { listPadding ->
                val isMesh = currentChannel == null && selectedLocationChannel !is ChannelID.Location
                val isAlone = isMesh && connectedPeers.none { it != viewModel.myPeerID }
                EmptyConversation(
                    isVisible = !showNearbyCard && !displayMessages.hasVisibleMessages(),
                    title = stringResource(
                        if (isAlone) R.string.chat_empty_mesh else R.string.chat_empty
                    ),
                    text = if (isAlone) stringResource(R.string.chat_empty_mesh_next) else null,
                    contentPadding = listPadding,
                    action = if (isAlone) {
                        {
                            PaperButton(
                                text = stringResource(R.string.chat_empty_mesh_channels),
                                onClick = {
                                    focusManager.clearFocus()
                                    onOpenLocationChannels()
                                },
                                style = PaperButtonStyle.Tonal,
                                compact = true
                            )
                        }
                    } else {
                        null
                    },
                    // Two, because the one that fades out goes on drawing its own.
                    leading = if (isAlone) {
                        { EmptyChatIcon(PaperIcons.Mesh) }
                    } else {
                        { EmptyChatIcon(PaperIcons.MessageCircle) }
                    }
                )
                // One conversation gives way to another like their headers do.
                PaperSwap(conversationKey) { shownKey ->
                    // The one on its way out keeps its messages, and no longer answers.
                    val isCurrent = shownKey == conversationKey
                    val held = remember { arrayOf(displayMessages to mentionPeerIdentities) }
                    if (isCurrent) held[0] = displayMessages to mentionPeerIdentities
                    val (timeline, identities) = held[0]
                    // A finger that was already down stays with the list it touched.
                    val isOpen = { shownKey == latestConversationKey }
                    DisposableEffect(shownKey) { onDispose { timelineReports.forget(shownKey) } }
                    MessagesList(
                        timeline = timeline,
                        currentUserNickname = nickname,
                        meshService = viewModel.meshServiceFacade,
                        mentionPeerIdentities = identities,
                        modifier = Modifier.fillMaxSize(),
                        conversationKey = shownKey,
                        replyLabels = replyLabels,
                        contentPadding = listPadding,
                        forceScrollToBottom = forceScrollToBottom,
                        onScrolledUpChanged = { timelineReports.onScrolledUp(shownKey, it) },
                        onUnseenCountChanged = { timelineReports.onUnseen(shownKey, it) },
                        onNicknameClick = nickname@{ fullSenderName ->
                            if (!isOpen()) return@nickname
                            // The suffix tells people of the same name apart only in a location channel.
                            val isLocation = viewModel.selectedLocationChannel.value is ChannelID.Location
                            val (baseName, suffix) = splitSuffix(fullSenderName)
                            drafts[composerKey] = appendMention(
                                messageText,
                                if (isLocation) baseName + suffix else baseName
                            )
                        },
                        onReply = { if (isOpen()) reply(it) },
                        reactionPicker = reactionPicker.takeIf { isCurrent },
                        onToggleReaction = { message, emoji -> if (isOpen()) viewModel.toggleReaction(message, emoji) },
                        onCancelTransfer = { msg ->
                            viewModel.cancelMediaSend(msg.id)
                        },
                        onRetryFailed = viewModel::retryFailedPublicMedia,
                        onImageClick = { _, allImagePaths, initialIndex ->
                            viewerPhotos = viewerPhotosOf(timeline, allImagePaths, viewModel::isOwnMessage)
                            initialViewerIndex = initialIndex
                            showFullScreenImageViewer = true
                        }
                    )
                }
                // Above the list, which would otherwise take its touches and hide it from TalkBack.
                Box(
                    modifier = Modifier.fillMaxSize().padding(listPadding),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showNearbyCard,
                        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                        exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                    ) {
                        NearbyCard(
                            status = shownNearbyStatus,
                            nearbySwitch = nearbySwitch,
                            onNotNow = { accessPrompts.onDeclined(AccessPrompt.NEARBY) },
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                }
            },
            scrollToBottom = {
                ScrollToLatestButton(
                    isVisible = timelineReports.isScrolledUp(conversationKey),
                    unseenCount = timelineReports.unseenCount(conversationKey),
                    onClick = { forceScrollToBottom = !forceScrollToBottom }
                )
            },
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                // Above the header's fade, which begins below them.
                .zIndex(2f)
                .padding(top = statusBarHeight + headerHeight)
                .readableContentWidth()
                .onSizeChanged { bannersHeight = with(density) { it.height.toDp() } }
        ) {
            val enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically()
            val exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
            AnimatedVisibility(visible = showNearbyBanner, enter = enter, exit = exit) {
                NearbyBanner(status = shownNearbyStatus, nearbySwitch = nearbySwitch)
            }
            AnimatedVisibility(visible = showNoticeStrip, enter = enter, exit = exit) {
                NoticeStrip(
                    new = shownNotices,
                    onOpen = {
                        focusManager.clearFocus()
                        onOpenNotices()
                    }
                )
            }
        }

        // Floating header - positioned absolutely at top, ignores keyboard
        ChatFloatingHeader(
            currentChannel = currentChannel,
            nickname = nickname,
            viewModel = viewModel,
            colorScheme = colorScheme,
            onMessagesClick = {
                focusManager.clearFocus()
                onOpenPeerList()
            },
            onProfileClick = {
                focusManager.clearFocus()
                onOpenProfile()
            },
            avatarTaps = avatarTaps,
            onLocationChannelsClick = {
                focusManager.clearFocus()
                onOpenLocationChannels()
            },
            onPeopleClick = {
                focusManager.clearFocus()
                onOpenPeople()
            },
            bannersHeight = bannersHeight,
            modifier = Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
        )

        ReactionPickerHost(
            state = reactionPicker,
            menuActions = { message ->
                messageMenuActions(
                    message,
                    viewModel,
                    onBlock = { blocking = it },
                    onReply = ::reply,
                    profileOf = { MessageUserActions(viewModel, it).profile(onOpenPerson) }
                )
            },
            onReact = { message, emoji -> viewModel.toggleReaction(message, emoji) }
        )
    }

    blocking?.let { author ->
        ConfirmationDialog(
            title = stringResource(R.string.person_block_title, author.nickname),
            text = stringResource(R.string.person_block_text),
            confirm = R.string.person_block,
            onConfirm = author::block,
            onDismiss = { blocking = null }
        )
    }

    // Full-screen image viewer - separate from other sheets to allow image browsing without navigation
    if (showFullScreenImageViewer) {
        FullScreenPhotoViewer(
            photos = viewerPhotos,
            initialIndex = initialViewerIndex,
            onClose = { showFullScreenImageViewer = false }
        )
    }
}

/**
 * What each timeline on screen tells the button that leads to its newest message. Kept apart, since
 * two are there while one conversation gives way to another, and either may be the one that stays.
 */
@Stable
internal class TimelineReports {
    private val scrolledUp = mutableStateMapOf<String, Boolean>()
    private val unseen = mutableStateMapOf<String, Int>()

    fun isScrolledUp(conversation: String): Boolean = scrolledUp[conversation] == true

    fun unseenCount(conversation: String): Int = unseen[conversation] ?: 0

    fun onScrolledUp(conversation: String, isUp: Boolean) {
        scrolledUp[conversation] = isUp
    }

    fun onUnseen(conversation: String, count: Int) {
        unseen[conversation] = count
    }

    fun forget(conversation: String) {
        scrolledUp.remove(conversation)
        unseen.remove(conversation)
    }
}

@Composable
private fun EmptyChatIcon(icon: ImageVector) {
    PaperHeroIcon(icon = icon, tint = LocalPaperPalette.current.inkMuted, size = PaperEmptyIconSize)
}

/** Who reads what is written in the main chat: a #channel, a location channel, or everyone nearby. */
@Composable
private fun publicReach(channel: String?, location: ChannelID?, bridge: BridgeUiState): ComposerReach = when {
    channel != null -> ComposerReach(
        kind = ReachKind.Channel,
        title = RtlBidiHelper.isolateLtr("#${channel.removePrefix("#")}"),
        detail = stringResource(R.string.bridge_scope_nearby_only)
    )
    location is ChannelID.Location -> ComposerReach(
        kind = ReachKind.LocationChannel,
        title = RtlBidiHelper.isolateLtr("#${location.channel.geohash}"),
        detail = stringResource(R.string.offline_reachable_via_nostr)
    )
    bridge.enabled && !bridge.nearbyOnly -> ComposerReach(
        kind = ReachKind.Bridged,
        title = stringResource(R.string.about_mesh_bridge_title),
        detail = stringResource(R.string.bridge_scope_bridged_hint)
    )
    else -> ComposerReach(ReachKind.Nearby, stringResource(R.string.bridge_scope_nearby_only))
}

@Composable
internal fun ChatInputSection(
    messageText: TextFieldValue,
    onMessageTextChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendVoiceNote: (String?, String?, String) -> Unit,
    /** Gets the chat the camera was opened in, which may no longer be this one. */
    /** Gets the recording of a live stream once it is over. */
    onStreamEnded: (peerID: String?, channel: String?, path: String) -> Unit = { _, _, _ -> },
    commandContext: CommandContext,
    /** The names an `@` can complete to in this chat, best first. Asked for while one is typed. */
    mentionCandidates: () -> List<String>,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    selectedPrivatePeer: String?,
    currentChannel: String?,
    nickname: String,
    colorScheme: ColorScheme,
    showMediaButtons: Boolean,
    recorderFactory: ((String?, String?) -> com.bitchat.android.features.voice.VoiceRecorder)? = null,
    videoActions: com.bitchat.android.ui.media.VideoComposerActions? = null,
    /** Who gets what is typed here, and how far it goes. */
    reach: ComposerReach? = null,
    onNearbyOnlyChange: ((Boolean) -> Unit)? = null,
    /** Why nothing can be sent here, although commands still work. */
    sendingUnavailable: String? = null,
    onOpenWalkieTalkie: (() -> Unit)? = null,
    isPrivatePeerTalking: Boolean = false,
    /** The photo, video or file waiting to be sent with the text. */
    attachment: ComposerAttachment? = null,
    /** Gets the chat it was chosen in, which may no longer be this one. */
    onAttach: (peerID: String?, channel: String?, ComposerAttachment) -> Unit = { _, _, _ -> },
    onRemoveAttachment: () -> Unit = {},
    /** The person or group in a private chat, to say who gets the attachment. */
    recipientName: String? = null,
    /** Files travel over the mesh only, so not to groups or to people out of range. */
    canSendFiles: Boolean = true,
    /** A photo, video, voice note or file for [recipientName] waits for a secure connection. */
    isMediaWaiting: Boolean = false,
    /** The message being replied to, shown above the field until it is sent or cancelled. */
    replyTarget: com.bitchat.android.model.ReplyTarget? = null,
    replyAccent: androidx.compose.ui.graphics.Color = colorScheme.primary,
    onCancelReply: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val activePublicTalker by remember(context) {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context).activePublicTalker
    }.collectAsState()

    var problem by remember { mutableStateOf<ComposerProblem?>(null) }
    LaunchedEffect(problem) {
        delay(ProblemShownMs)
        problem = null
    }
    val attachmentPicker = rememberAttachmentPicker(
        peerID = selectedPrivatePeer,
        channel = currentChannel,
        onProblem = { problem = it },
        onReady = onAttach
    )

    val attachmentRecipient = (recipientName ?: currentChannel)
        ?.let { stringResource(R.string.attachment_to, it) }
        ?: stringResource(R.string.attachment_to_nearby)

    // Suggestions belong to text typed here. Anything else that fills the field, such as a draft
    // or clearing it after sending, shows none.
    var typedText by remember { mutableStateOf<String?>(null) }
    fun type(value: TextFieldValue) {
        typedText = value.text
        onMessageTextChange(value)
    }
    val isTyping = typedText == messageText.text
    val mentionQuery = if (isTyping) mentionQueryAt(messageText) else null
    val currentMentionCandidates by rememberUpdatedState(mentionCandidates)
    // Rows can still be tapped while they close, so a tap goes by the text of that moment.
    val currentText by rememberUpdatedState(messageText)
    val mentionSuggestions = remember(mentionQuery) {
        mentionQuery?.let { filterMentionCandidates(currentMentionCandidates(), it.text) }.orEmpty()
    }
    val commandSuggestions = remember(isTyping, messageText.text, commandContext) {
        if (isTyping) suggestCommands(messageText.text, commandContext) else emptyList()
    }

    Column(
        // Soft Paper: no rule. The composer floats on its own card and the transcript fades out
        // under it, so the bar never reads as a separate strip.
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to colorScheme.background.copy(alpha = 0f),
                    0.4f to colorScheme.background.copy(alpha = BarBackgroundAlpha),
                    // Solid from behind the field down, so no line of an older message shows below it.
                    0.55f to colorScheme.background,
                    1f to colorScheme.background,
                )
            )
    ) {

        // Weighted, so the field below is measured first: with little room above the keyboard the
        // lists give way (they scroll) and the composer keeps its full height.
        Column(modifier = Modifier.weight(1f, fill = false)) {
            // Command suggestions box. Opens and closes like the mention picker below, rather than
            // popping in at full height and moving the whole conversation in one frame.
            var retainedCommandSuggestions by remember { mutableStateOf(emptyList<CommandSuggestion>()) }
            LaunchedEffect(commandSuggestions) {
                if (commandSuggestions.isNotEmpty()) {
                    retainedCommandSuggestions = commandSuggestions
                }
            }
            val commandPanelVisible = commandSuggestions.isNotEmpty()
            AnimatedVisibility(
                visible = commandPanelVisible,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    expandVertically(
                        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                        expandFrom = Alignment.Bottom
                    ),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                    shrinkVertically(
                        animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
                        shrinkTowards = Alignment.Bottom
                    )
            ) {
                CommandSuggestionsBox(
                    suggestions = commandSuggestions.ifEmpty { retainedCommandSuggestions },
                    onSuggestionClick = { suggestion ->
                        if (currentText.text.startsWith("/")) {
                            val text = "${suggestion.command} "
                            type(TextFieldValue(text, TextRange(text.length)))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                )
            }
            // Retain the final populated list while the picker exits. Without this snapshot the panel
            // would empty and snap shut before its shrink/fade animation had a frame to run.
            var retainedMentionSuggestions by remember { mutableStateOf(emptyList<String>()) }
            LaunchedEffect(mentionSuggestions) {
                if (mentionSuggestions.isNotEmpty()) {
                    retainedMentionSuggestions = mentionSuggestions
                }
            }
            val mentionPickerVisible = mentionSuggestions.isNotEmpty()
            val displayedMentionSuggestions = mentionSuggestions.ifEmpty {
                retainedMentionSuggestions
            }

            AnimatedVisibility(
                visible = mentionPickerVisible,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    expandVertically(
                        animationSpec = tween(
                            BitchatMotion.STANDARD_MS,
                            easing = FastOutSlowInEasing
                        ),
                        expandFrom = Alignment.Bottom
                    ),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                    shrinkVertically(
                        animationSpec = tween(
                            BitchatMotion.QUICK_MS,
                            easing = FastOutSlowInEasing
                        ),
                        shrinkTowards = Alignment.Bottom
                    )
            ) {
                Column {
                    MentionSuggestionsBox(
                        suggestions = displayedMentionSuggestions,
                        mentionPeerIdentities = mentionPeerIdentities,
                        onSuggestionClick = { nickname ->
                            mentionQueryAt(currentText)?.let {
                                type(completeMention(currentText, it, nickname))
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                    )
                }
            }
            // In here too, so on a short screen the photo shrinks and the field does not.
            ComposerPanel(
                ShownAttachment(attachment, attachmentPicker.preparing).takeIf { attachment != null || attachmentPicker.isPreparing }
            ) {
                ComposerAttachmentCard(
                    shown = it,
                    recipient = attachmentRecipient,
                    onRemove = onRemoveAttachment
                )
            }
        }
        ComposerPanel(recipientName.orEmpty().takeIf { isMediaWaiting }) { ComposerWaitingCard(it) }
        ComposerPanel(sendingUnavailable) { ComposerUnavailableCard(it) }
        ComposerPanel(problem) { ComposerProblemCard(it) }
        // Kept through the exit animation, which would otherwise have nothing left to show.
        var shownReply by remember { mutableStateOf(replyTarget) }
        if (replyTarget != null && replyTarget != shownReply) shownReply = replyTarget
        AnimatedVisibility(
            visible = replyTarget != null,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                expandVertically(
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Bottom
                ),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                shrinkVertically(
                    animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Bottom
                )
        ) {
            shownReply?.let { target ->
                com.bitchat.android.ui.replies.ReplyComposerBanner(
                    sender = target.sender,
                    snippet = target.snippet,
                    accent = replyAccent,
                    onCancel = onCancelReply,
                )
            }
        }
        MessageInput(
            value = messageText,
            onValueChange = ::type,
            focusRequestKey = replyTarget?.messageID,
            onSend = onSend,
            onSendVoiceNote = onSendVoiceNote,
            onStreamEnded = onStreamEnded,
            onAttach = onAttach,
            attachmentPicker = attachmentPicker,
            attachmentRecipient = attachmentRecipient,
            canSendFiles = canSendFiles,
            hasAttachment = attachment != null,
            onProblem = { problem = it },
            selectedPrivatePeer = selectedPrivatePeer,
            currentChannel = currentChannel,
            nickname = nickname,
            showMediaButtons = showMediaButtons,
            mentionPeerIdentities = mentionPeerIdentities,
            recorderFactory = recorderFactory,
            videoActions = videoActions,
            activePublicTalker = activePublicTalker,
            reach = reach,
            onNearbyOnlyChange = onNearbyOnlyChange,
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            isPrivatePeerTalking = isPrivatePeerTalking,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Long enough to read the line and to reach for its button. */
private const val ProblemShownMs = 8_000L

/**
 * Opacity shared by both bars.
 *
 * Slight, so the conversation scrolling underneath stays faintly perceptible and the chrome reads
 * as sitting over the content rather than boxing it in — without ever costing legibility.
 */
private const val BarBackgroundAlpha = 0.88f

/** The header of the chat, over the messages, which fade out behind it. */
@Composable
private fun ChatFloatingHeader(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    colorScheme: ColorScheme,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit,
    onPeopleClick: () -> Unit,
    /** What stands between the header and the messages. */
    bannersHeight: Dp,
    /** For the header alone, without the status bar above it. */
    modifier: Modifier = Modifier
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(1f)
            // From the top of the transparent status bar, so the system bar reads as part of
            // the app and nothing shows through behind the clock.
            .headerFade(colorScheme.background, below = bannersHeight)
            // A tap beside the buttons must not reach the message behind them.
            .pointerInput(Unit) {}
            .windowInsetsPadding(WindowInsets.pageTop) // Extend into status bar area
            .readableContentWidth()
            .then(modifier)
    ) {
        // No TopAppBar: it silently injects a 4.dp horizontal pad plus a 12.dp title inset and
        // applies its own minimum heights, which made the header's spacing impossible to specify
        // exactly. Height and edge insets belong to each header variant, so that a conversation
        // header rendered here and one rendered in a sheet are laid out identically.
        ChatHeaderContent(
            currentChannel = currentChannel,
            nickname = nickname,
            viewModel = viewModel,
            onBackClick = { viewModel.switchToChannel(null) },
            onMessagesClick = onMessagesClick,
            onProfileClick = onProfileClick,
            avatarTaps = avatarTaps,
            onLocationChannelsClick = onLocationChannelsClick,
            onPeopleClick = onPeopleClick
        )
    }
}

/**
 * Shows the channel password dialog for as long as the prompt state asks for it. The typed
 * password lives only while the prompt is open.
 */
@Composable
internal fun ChannelPasswordPrompt(
    showPrompt: StateFlow<Boolean>,
    promptChannel: StateFlow<String?>,
    onSubmit: (channel: String, password: String) -> Boolean,
    onDismiss: () -> Unit,
    dialog: @Composable (
        show: Boolean,
        channelName: String?,
        passwordInput: String,
        onPasswordChange: (String) -> Unit,
        onConfirm: () -> Unit,
        onDismiss: () -> Unit
    ) -> Unit = { show, channelName, passwordInput, onPasswordChange, onConfirm, dismiss ->
        PasswordPromptDialog(show, channelName, passwordInput, onPasswordChange, onConfirm, dismiss)
    }
) {
    val show by showPrompt.collectAsStateWithLifecycle()
    val channel by promptChannel.collectAsStateWithLifecycle()
    var passwordInput by remember(show, channel) { mutableStateOf("") }

    dialog(
        show,
        channel,
        passwordInput,
        { passwordInput = it },
        {
            val target = channel
            if (target != null && passwordInput.isNotEmpty() && onSubmit(target, passwordInput)) {
                onDismiss()
            }
        },
        onDismiss
    )
}
