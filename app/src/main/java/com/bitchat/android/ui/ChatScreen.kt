package com.bitchat.android.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.chat.disambiguatedGeohashDisplayName
import com.bitchat.android.chat.disambiguatedMeshDisplayName
import com.bitchat.android.chat.duplicateGeohashBaseNames
import com.bitchat.android.chat.duplicateMeshBaseNames
import com.bitchat.android.chat.isUnannouncedNickname
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.model.PeerIdentity

/**
 * The public chat: one timeline at a time (the mesh, a location channel or a `#channel`) with its
 * header and composer, and what opens on top of it.
 */
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onOpenPeerList: () -> Unit = { viewModel.showMeshPeerList() },
    onOpenProfile: () -> Unit = {},
    onOpenLocationChannels: () -> Unit = {},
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
    val hasUnreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()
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
    var isScrolledUp by remember { mutableStateOf(false) }
    var unseenCount by remember { mutableIntStateOf(0) }
    val reactionPicker = rememberReactionPickerState()
    var blocking by remember { mutableStateOf<MessageUserActions?>(null) }
    val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
    val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()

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
    // The welcome ended on "Turn on nearby chat": ask right away, over the card that explains it.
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
        val headerHeight = ChatHeaderHeight
        val statusBarHeight = WindowInsets.pageTop.asPaddingValues().calculateTopPadding()
        var nearbyBannerHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current

        // Main content area that responds to keyboard/window insets
        ConversationScaffold(
            topContentPadding = statusBarHeight + headerHeight + nearbyBannerHeight + ConversationHeaderFadeHeight,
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
                    // Password and #channels do not notify about mentions.
                    if (currentChannel == null) {
                        MentionPrompt(
                            viewModel = accessPrompts,
                            conversationKey = conversationKey,
                            messages = displayMessages,
                            myPeerID = viewModel.meshServiceFacade.myPeerID,
                            nickname = nickname,
                            busy = messageText.text.isNotBlank() || attachment != null
                        )
                    }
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
                        showBridgeScopeToggle = bridgeUiState.enabled &&
                            currentChannel == null &&
                            selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location,
                        bridgeNearbyOnly = bridgeUiState.nearbyOnly,
                        onBridgeNearbyOnlyChange = viewModel::setBridgeNearbyOnly,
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
                if (!showNearbyCard && !displayMessages.hasVisibleMessages()) {
                    val isMesh = currentChannel == null && selectedLocationChannel !is ChannelID.Location
                    val isAlone = isMesh && connectedPeers.none { it != viewModel.myPeerID }
                    EmptyConversation(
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
                        }
                    ) {
                        PaperHeroIcon(
                            icon = if (isAlone) PaperIcons.Mesh else PaperIcons.MessageCircle,
                            tint = LocalPaperPalette.current.inkMuted,
                            size = PaperEmptyIconSize
                        )
                    }
                }
                MessagesList(
                    timeline = displayMessages,
                    currentUserNickname = nickname,
                    meshService = viewModel.meshServiceFacade,
                    mentionPeerIdentities = mentionPeerIdentities,
                    modifier = Modifier.fillMaxSize(),
                    conversationKey = conversationKey,
                    replyLabels = replyLabels,
                    contentPadding = listPadding,
                    forceScrollToBottom = forceScrollToBottom,
                    onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                    onUnseenCountChanged = { unseenCount = it },
                    onNicknameClick = { fullSenderName ->
                        // The suffix tells people of the same name apart only in a location channel.
                        val isLocation = viewModel.selectedLocationChannel.value is ChannelID.Location
                        val (baseName, suffix) = splitSuffix(fullSenderName)
                        drafts[composerKey] = appendMention(
                            messageText,
                            if (isLocation) baseName + suffix else baseName
                        )
                    },
                    onReply = ::reply,
                    reactionPicker = reactionPicker,
                    onToggleReaction = { message, emoji -> viewModel.toggleReaction(message, emoji) },
                    onCancelTransfer = { msg ->
                        viewModel.cancelMediaSend(msg.id)
                    },
                    onRetryFailed = viewModel::retryFailedPublicMedia,
                    onImageClick = { _, allImagePaths, initialIndex ->
                        viewerPhotos = viewerPhotosOf(displayMessages, allImagePaths, viewModel::isOwnMessage)
                        initialViewerIndex = initialIndex
                        showFullScreenImageViewer = true
                    }
                )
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
                    isVisible = isScrolledUp,
                    unseenCount = unseenCount,
                    onClick = { forceScrollToBottom = !forceScrollToBottom }
                )
            },
        )

        androidx.compose.animation.AnimatedVisibility(
            visible = showNearbyBanner,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = statusBarHeight + headerHeight)
                .readableContentWidth()
                .onSizeChanged { nearbyBannerHeight = with(density) { it.height.toDp() } },
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
        ) {
            NearbyBanner(status = shownNearbyStatus, nearbySwitch = nearbySwitch)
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
            }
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

@Composable
private fun ChatFloatingHeader(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    colorScheme: ColorScheme,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit
) {

    Column(modifier = Modifier.fillMaxWidth().zIndex(1f)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // Solid paper, extended under the transparent status bar so the system bar reads as
                // part of the app and no scrolled text shows through behind the title.
                .background(colorScheme.background)
                .windowInsetsPadding(WindowInsets.pageTop) // Extend into status bar area
                .readableContentWidth()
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
                onLocationChannelsClick = onLocationChannelsClick
            )
        }
        ConversationHeaderFade()
    }
}
