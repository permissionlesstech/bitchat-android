package com.bitchat.android.ui.chat

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.core.ui.readableContentWidth
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.composer.appendMention
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.message.MessageUserActions
import com.bitchat.android.ui.message.MessagesList
import com.bitchat.android.ui.message.ScrollToLatestButton
import com.bitchat.android.ui.message.messageMenuActions
import com.bitchat.android.ui.message.rememberMentionPeerIdentities
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.quoteAccentColor
import com.bitchat.android.ui.replies.rememberReplyPreviewLabels
import com.bitchat.android.chat.timelineComposerKey
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.chat.splitSuffix

/**
 * The public chat: one timeline at a time (the mesh, a location channel or a `#channel`) with its
 * header and composer, and what opens on top of it.
 */
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    noticesViewModel: NoticesViewModel,
    onOpenPeerList: () -> Unit = { viewModel.showMeshPeerList() },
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
    val channelMessages by viewModel.channelMessages.collectAsStateWithLifecycle()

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
    val replyLabels = rememberReplyPreviewLabels()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()

    val timeline = ChatTimeline(currentChannel, selectedLocationChannel)
    val displayMessages = timeline.messages(mesh = messages, channelMessages = channelMessages)

    val composerKey = timelineComposerKey(timeline.key)
    val replyTarget = replyTargets[composerKey]
    val messageText = drafts[composerKey]

    fun reply(message: BitchatMessage) {
        QuotedReplies.target(message, replyLabels)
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
    val replyAccent = quoteAccentColor(
        quoted = repliedTo,
        isOwn = repliedTo?.let(viewModel::isOwnMessage) == true
    )

    val mentionPeerIdentities = rememberMentionPeerIdentities(
        displayMessages,
        rememberKnownMentionPeers(timeline, connectedPeers, peerNicknames, geohashPeople),
        timeline.key
    )
    val nearbyOffer = rememberNearbyOffer(accessPrompts, timeline, hasMessages = displayMessages.isNotEmpty())
    val notices by noticesViewModel.state.collectAsStateWithLifecycle()

    // Use WindowInsets to handle keyboard properly
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background) // Extend background to fill entire screen including status bar
    ) {
        val focusManager = LocalFocusManager.current
        val headerHeight = ChatHeaderHeight
        val statusBarHeight = WindowInsets.pageTop.asPaddingValues().calculateTopPadding()
        var bannersHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current

        // Main content area that responds to keyboard/window insets
        ConversationScaffold(
            topContentPadding = statusBarHeight + headerHeight + bannersHeight + ConversationHeaderFadeHeight,
            modifier = Modifier
                .fillMaxSize()
                .readableContentWidth()
                .aboveKeyboard(),
            composer = {
                ChatComposer(
                    viewModel = viewModel,
                    accessPrompts = accessPrompts,
                    timeline = timeline,
                    messages = displayMessages,
                    drafts = drafts,
                    composerKey = composerKey,
                    nickname = nickname,
                    mentionPeerIdentities = mentionPeerIdentities,
                    replyTarget = replyTarget,
                    replyAccent = replyAccent,
                    onSending = { forceScrollToBottom = !forceScrollToBottom },
                    onOpenWalkieTalkie = {
                        focusManager.clearFocus()
                        onOpenWalkieTalkie()
                    }
                )
            },
            messages = { listPadding ->
                if (!nearbyOffer.showsCard && !displayMessages.hasVisibleMessages()) {
                    EmptyTimeline(
                        isAlone = timeline.isMesh && connectedPeers.none { it != viewModel.myPeerID },
                        contentPadding = listPadding,
                        onOpenLocationChannels = {
                            focusManager.clearFocus()
                            onOpenLocationChannels()
                        }
                    )
                }
                MessagesList(
                    timeline = displayMessages,
                    currentUserNickname = nickname,
                    meshService = viewModel.meshServiceFacade,
                    mentionPeerIdentities = mentionPeerIdentities,
                    modifier = Modifier.fillMaxSize(),
                    conversationKey = timeline.key,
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
                NearbyOfferCard(
                    offer = nearbyOffer,
                    contentPadding = listPadding,
                    onNotNow = { accessPrompts.onDeclined(AccessPrompt.NEARBY) }
                )
            },
            scrollToBottom = {
                ScrollToLatestButton(
                    isVisible = isScrolledUp,
                    unseenCount = unseenCount,
                    onClick = { forceScrollToBottom = !forceScrollToBottom }
                )
            },
        )

        ChatBanners(
            nearbyOffer = nearbyOffer,
            timeline = timeline,
            newNotices = notices.new,
            onOpenNotices = {
                focusManager.clearFocus()
                onOpenNotices()
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = statusBarHeight + headerHeight)
                .readableContentWidth()
                .onSizeChanged { bannersHeight = with(density) { it.height.toDp() } }
        )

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
private fun Modifier.aboveKeyboard(): Modifier = windowInsetsPadding(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        // Android 11+: Handle both IME and navigation bar insets in Compose
        WindowInsets.ime.union(WindowInsets.navigationBars)
    } else {
        // Android 10 and below: Window is resized by the system (adjustResize),
        // so only account for the navigation bar.
        WindowInsets.navigationBars
    }
)

/** Says that nobody has written yet, and leads elsewhere while nobody is around to do so. */
@Composable
private fun EmptyTimeline(isAlone: Boolean, contentPadding: PaddingValues, onOpenLocationChannels: () -> Unit) {
    EmptyConversation(
        title = stringResource(
            if (isAlone) R.string.chat_empty_mesh else R.string.chat_empty
        ),
        text = if (isAlone) stringResource(R.string.chat_empty_mesh_next) else null,
        contentPadding = contentPadding,
        action = if (isAlone) {
            {
                PaperButton(
                    text = stringResource(R.string.chat_empty_mesh_channels),
                    onClick = onOpenLocationChannels,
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
