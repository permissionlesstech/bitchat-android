package com.bitchat.android.ui

import android.os.Build
import com.bitchat.android.ui.theme.BitchatFontFamily
// [Goose] Bridge file share events to ViewModel via dispatcher is installed in ChatScreen composition

// [Goose] Installing FileShareDispatcher handler in ChatScreen to forward file sends to ViewModel


import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import com.bitchat.android.R
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.ui.media.FullScreenImageViewer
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
    onOpenPeerList: () -> Unit = { viewModel.showMeshPeerList() },
    onOpenAbout: () -> Unit = { viewModel.showAppInfo() },
    onOpenLocationChannels: () -> Unit = {},
    onOpenPlaceFeed: () -> Unit = {},
    onOpenWalkieTalkie: () -> Unit = {},
    onOpenChatUser: (nickname: String, messageID: String?) -> Unit = { _, _ -> },
    onRequestPanicConfirmation: () -> Unit = {},
    composerResetGeneration: Int = 0
) {
    val colorScheme = MaterialTheme.colorScheme
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val selectedPrivatePeer by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val hasUnreadChannels by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    val hasUnreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val channelMessages by viewModel.channelMessages.collectAsStateWithLifecycle()
    val showCommandSuggestions by viewModel.showCommandSuggestions.collectAsStateWithLifecycle()
    val commandSuggestions by viewModel.commandSuggestions.collectAsStateWithLifecycle()
    val showMentionSuggestions by viewModel.showMentionSuggestions.collectAsStateWithLifecycle()
    val mentionSuggestions by viewModel.mentionSuggestions.collectAsStateWithLifecycle()
    val privateChatSheetPeer by viewModel.privateChatSheetPeer.collectAsStateWithLifecycle()

    var messageText by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    var lastComposerResetGeneration by rememberSaveable { mutableIntStateOf(composerResetGeneration) }
    if (composerResetGeneration != lastComposerResetGeneration) {
        lastComposerResetGeneration = composerResetGeneration
        messageText = TextFieldValue("")
    }
    var showFullScreenImageViewer by remember { mutableStateOf(false) }
    var viewerImagePaths by remember { mutableStateOf(emptyList<String>()) }
    var initialViewerIndex by remember { mutableStateOf(0) }
    var forceScrollToBottom by remember { mutableStateOf(false) }
    var isScrolledUp by remember { mutableStateOf(false) }
    val reactionPicker = rememberReactionPickerState()
    val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
    val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()

    LaunchedEffect(selectedPrivatePeer) {
        if (selectedPrivatePeer != null) {
            messageText = TextFieldValue(
                viewModel.conversationDraft(selectedPrivatePeer)
            )
        }
    }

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

    val composerKey = com.bitchat.android.ui.replies.timelineComposerKey(conversationKey)
    val replyTarget = replyTargets[composerKey]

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
    val replyAccent = com.bitchat.android.ui.replies.quoteAccentColor(
        quotedSender = replyTarget?.sender.orEmpty(),
        quoted = replyTarget?.let { target -> displayMessages.lastOrNull { it.id == target.messageID } },
        isOwnName = replyTarget?.sender == nickname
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
    val nearbyMissing = access.nearby != NearbyStatus.READY &&
        (currentChannel != null || selectedLocationChannel !is ChannelID.Location)
    val showNearbyBanner = nearbyMissing && (access.nearbyMinimized || displayMessages.isNotEmpty())
    val showNearbyCard = nearbyMissing && !showNearbyBanner
    LifecycleResumeEffect(accessPrompts) {
        accessPrompts.refresh()
        onPauseOrDispose { }
    }

    // Determine whether to show media buttons (only hide in geohash location chats)
    val showMediaButtons = when {
        currentChannel != null -> true
        else -> selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location
    }

    // Use WindowInsets to handle keyboard properly
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background) // Extend background to fill entire screen including status bar
    ) {
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        val headerHeight = ChatHeaderHeight
        val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

        // Both bars are translucent and the conversation scrolls underneath them, so their
        // heights are reserved as list padding instead of as layout space. The composer's height
        // varies (suggestion rows, wrapped lines), so it is measured rather than assumed.
        var composerHeight by remember { mutableStateOf(0.dp) }
        var nearbyBannerHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current

        // Main content area that responds to keyboard/window insets
        Column(
            modifier = Modifier
                .fillMaxSize()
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
                )
        ) {
          Box(modifier = Modifier.weight(1f)) {
            // Messages area - takes up available space, will compress when keyboard appears
            MessagesList(
                timeline = displayMessages,
                currentUserNickname = nickname,
                meshService = viewModel.meshServiceFacade,
                mentionPeerIdentities = mentionPeerIdentities,
                modifier = Modifier.fillMaxSize(),
                conversationKey = conversationKey,
                replyLabels = replyLabels,
                contentPadding = PaddingValues(
                    top = statusBarHeight + headerHeight + nearbyBannerHeight,
                    bottom = composerHeight
                ),
                forceScrollToBottom = forceScrollToBottom,
                onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                onNicknameClick = { fullSenderName ->
                    // Single click - mention user in text input
                    val currentText = messageText.text

                    // Extract base nickname and hash suffix from full sender name
                    val (baseName, hashSuffix) = splitSuffix(fullSenderName)

                    // Check if we're in a geohash channel to include hash suffix
                    val selectedLocationChannel = viewModel.selectedLocationChannel.value
                    val mentionText = if (
                        selectedLocationChannel is ChannelID.Location &&
                        hashSuffix.isNotEmpty()
                    ) {
                        // In geohash chat - include the hash suffix from the full display name
                        "@$baseName$hashSuffix"
                    } else {
                        // Regular chat - just the base nickname
                        "@$baseName"
                    }

                    val newText = when {
                        currentText.isEmpty() -> "$mentionText "
                        currentText.endsWith(" ") -> "$currentText$mentionText "
                        else -> "$currentText $mentionText "
                    }

                    messageText = TextFieldValue(
                        text = newText,
                        selection = TextRange(newText.length)
                    )
                },
                reactionPicker = reactionPicker,
                onToggleReaction = { message, emoji -> viewModel.toggleReaction(message, emoji) },
                onMessageLongPress = { message ->
                    // Only system lines get here; people's messages open the reaction picker.
                    val (baseName, _) = splitSuffix(message.sender)
                    onOpenChatUser(baseName, message.id)
                },
                onCancelTransfer = { msg ->
                    viewModel.cancelMediaSend(msg.id)
                },
                onImageClick = { currentPath, allImagePaths, initialIndex ->
                    viewerImagePaths = allImagePaths
                    initialViewerIndex = initialIndex
                    showFullScreenImageViewer = true
                }
            )

            // Held through the exit animation, when the status already reads as resolved.
            var shownNearbyStatus by remember { mutableStateOf(access.nearby) }
            if (nearbyMissing) shownNearbyStatus = access.nearby

            androidx.compose.animation.AnimatedVisibility(
                visible = showNearbyCard,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = statusBarHeight + headerHeight, bottom = composerHeight),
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
            androidx.compose.animation.AnimatedVisibility(
                visible = showNearbyBanner,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusBarHeight + headerHeight)
                    .onSizeChanged { nearbyBannerHeight = with(density) { it.height.toDp() } },
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically()
            ) {
                NearbyBanner(status = shownNearbyStatus, nearbySwitch = nearbySwitch)
            }

            // Input area - overlays the bottom of the conversation
        // Bridge file share from lower-level input to ViewModel
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.bitchat.android.ui.events.FileShareDispatcher.setHandler { peer, channel, path ->
            viewModel.sendFileNote(peer, channel, path)
        }
    }

    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .onSizeChanged { size ->
                composerHeight = with(density) { size.height.toDp() }
            }
    ) {
    BackgroundActivityPrompt(accessPrompts)
    // Password and #channels do not notify about mentions.
    if (currentChannel == null) {
        MentionPrompt(
            viewModel = accessPrompts,
            conversationKey = conversationKey,
            messages = displayMessages,
            myPeerID = viewModel.meshServiceFacade.myPeerID,
            nickname = nickname,
            busy = messageText.text.isNotBlank()
        )
    }
    ChatInputSection(
        messageText = messageText,
        onMessageTextChange = { newText: TextFieldValue ->
            messageText = newText
            viewModel.setConversationDraft(selectedPrivatePeer, newText.text)
            viewModel.updateCommandSuggestions(newText.text)
            viewModel.updateMentionSuggestions(newText.text)
        },
        onSend = {
            if (messageText.text.trim().isNotEmpty()) {
                viewModel.sendComposerMessage(composerKey, messageText.text.trim()) { accepted ->
                    if (accepted) {
                        messageText = TextFieldValue("")
                        viewModel.setConversationDraft(selectedPrivatePeer, "")
                        // Clearing the field in code does not run onMessageTextChange,
                        // so the popups have to be dismissed here.
                        viewModel.clearSuggestions()
                        forceScrollToBottom = !forceScrollToBottom
                    }
                }
            }
        },
        onSendVoiceNote = { peer, onionOrChannel, path ->
            viewModel.sendVoiceNote(peer, onionOrChannel, path)
        },
        onSendImageNote = { peer, onionOrChannel, path ->
            viewModel.sendImageNote(peer, onionOrChannel, path)
        },
        onSendFileNote = { peer, onionOrChannel, path ->
            viewModel.sendFileNote(peer, onionOrChannel, path)
        },
        recorderFactory = viewModel::createVoiceRecorder,
        
        showCommandSuggestions = showCommandSuggestions,
        commandSuggestions = commandSuggestions,
        showMentionSuggestions = showMentionSuggestions,
        mentionSuggestions = mentionSuggestions,
        mentionPeerIdentities = mentionPeerIdentities,
        onCommandSuggestionClick = { suggestion: CommandSuggestion ->
                    val commandText = viewModel.selectCommandSuggestion(suggestion)
                    messageText = TextFieldValue(
                        text = commandText,
                        selection = TextRange(commandText.length)
                    )
                },
                onMentionSuggestionClick = { mention: String ->
                    // A retained callback may run before visibility has recomposed.
                    if (viewModel.showMentionSuggestions.value &&
                        mention in viewModel.mentionSuggestions.value) {
                        val mentionText = viewModel.selectMentionSuggestion(mention, messageText.text)
                        messageText = TextFieldValue(
                            text = mentionText,
                            selection = TextRange(mentionText.length)
                        )
                    }
                },
                selectedPrivatePeer = null,
                currentChannel = currentChannel,
                nickname = nickname,
                colorScheme = colorScheme,
                showMediaButtons = showMediaButtons,
                showBridgeScopeToggle = bridgeUiState.enabled &&
                    currentChannel == null &&
                    selectedLocationChannel !is com.bitchat.android.geohash.ChannelID.Location,
                bridgeNearbyOnly = bridgeUiState.nearbyOnly,
                onToggleBridgeNearbyOnly = {
                    viewModel.setBridgeNearbyOnly(!bridgeUiState.nearbyOnly)
                },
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
          }
        }

        // Floating header - positioned absolutely at top, ignores keyboard
        ChatFloatingHeader(
            selectedPrivatePeer = null,
            currentChannel = currentChannel,
            nickname = nickname,
            viewModel = viewModel,
            colorScheme = colorScheme,
            onSidebarToggle = {
                focusManager.clearFocus()
                onOpenPeerList()
            },
            onShowAppInfo = {
                focusManager.clearFocus()
                onOpenAbout()
            },
            onPanicClear = {
                focusManager.clearFocus()
                onRequestPanicConfirmation()
            },
            onLocationChannelsClick = {
                focusManager.clearFocus()
                onOpenLocationChannels()
            },
            onPlaceFeedClick = {
                focusManager.clearFocus()
                onOpenPlaceFeed()
            }
        )

        // Scroll-to-bottom floating button
        AnimatedVisibility(
            visible = isScrolledUp,
            // Short and eased: the button appears mid-scroll, so a slow entrance draws the eye
            // away from the messages the user is actually reading.
            enter = slideInVertically(
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                initialOffsetY = { it / 2 }
            ) + fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = slideOutVertically(
                animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
                targetOffsetY = { it / 2 }
            ) + fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = composerHeight + 8.dp)
                .zIndex(1.5f)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets.ime)
        ) {
            Surface(
                shape = CircleShape,
                color = colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, colorScheme.primary)
            ) {
                IconButton(onClick = { forceScrollToBottom = !forceScrollToBottom }) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDownward,
                        contentDescription = stringResource(com.bitchat.android.R.string.cd_scroll_to_bottom),
                        modifier = Modifier.size(22.dp),
                        tint = colorScheme.primary
                    )
                }
            }
        }

        ReactionPickerHost(
            state = reactionPicker,
            menuActions = { message ->
                messageMenuActions(
                    message,
                    viewModel,
                    aboutAuthor = true,
                    onReply = { replied ->
                        com.bitchat.android.ui.replies.QuotedReplies.target(replied, replyLabels)
                            ?.let { viewModel.startReply(composerKey, it) }
                    }
                )
            },
            onReact = { message, emoji -> viewModel.toggleReaction(message, emoji) }
        )
    }

    // Full-screen image viewer - separate from other sheets to allow image browsing without navigation
    if (showFullScreenImageViewer) {
        FullScreenImageViewer(
            imagePaths = viewerImagePaths,
            initialIndex = initialViewerIndex,
            onClose = { showFullScreenImageViewer = false }
        )
    }
}

@Composable
fun ChatInputSection(
    messageText: TextFieldValue,
    onMessageTextChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendVoiceNote: (String?, String?, String) -> Unit,
    onSendImageNote: (String?, String?, String) -> Unit,
    onSendFileNote: (String?, String?, String) -> Unit,
    showCommandSuggestions: Boolean,
    commandSuggestions: List<CommandSuggestion>,
    showMentionSuggestions: Boolean,
    mentionSuggestions: List<String>,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    onCommandSuggestionClick: (CommandSuggestion) -> Unit,
    onMentionSuggestionClick: (String) -> Unit,
    selectedPrivatePeer: String?,
    currentChannel: String?,
    nickname: String,
    colorScheme: ColorScheme,
    showMediaButtons: Boolean,
    showImageButton: Boolean = true,
    recorderFactory: ((String?, String?) -> com.bitchat.android.features.voice.VoiceRecorder)? = null,
    showBridgeScopeToggle: Boolean = false,
    bridgeNearbyOnly: Boolean = false,
    onToggleBridgeNearbyOnly: () -> Unit = {},
    onOpenWalkieTalkie: (() -> Unit)? = null,
    isPrivatePeerTalking: Boolean = false,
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
    Column(
        // Flat, slightly translucent screen background — the same treatment as the top bar, so the
        // two bars are visibly the same kind of surface. No gradient: a soft ramp here just looked
        // like a smudge above a crisp hairline. The rule is inside the background so the whole bar
        // is one surface with a top border, rather than a line floating over the conversation.
        modifier = modifier
            .fillMaxWidth()
            .background(colorScheme.background.copy(alpha = BarBackgroundAlpha))
    ) {
        // Hairline marking where chrome begins. Faint on purpose — it is a hint, not a border.
        HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)

        // Command suggestions box
        if (showCommandSuggestions && commandSuggestions.isNotEmpty()) {
            CommandSuggestionsBox(
                suggestions = commandSuggestions,
                onSuggestionClick = onCommandSuggestionClick,
                modifier = Modifier.fillMaxWidth()
            )
            HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)
        }
        // Retain the final populated list while the picker exits. The state layer clears
        // suggestions together with visibility; without this snapshot the panel would empty and
        // snap shut before its shrink/fade animation had a frame to run.
        var retainedMentionSuggestions by remember { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(mentionSuggestions) {
            if (mentionSuggestions.isNotEmpty()) {
                retainedMentionSuggestions = mentionSuggestions
            }
        }
        val mentionPickerVisible = showMentionSuggestions && mentionSuggestions.isNotEmpty()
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
                        if (mentionPickerVisible) onMentionSuggestionClick(nickname)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)
            }
        }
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
            onValueChange = onMessageTextChange,
            focusRequestKey = replyTarget?.messageID,
            onSend = onSend,
            onSendVoiceNote = onSendVoiceNote,
            onSendImageNote = onSendImageNote,
            onSendFileNote = onSendFileNote,
            selectedPrivatePeer = selectedPrivatePeer,
            currentChannel = currentChannel,
            nickname = nickname,
            showMediaButtons = showMediaButtons,
            showImageButton = showImageButton,
            mentionPeerIdentities = mentionPeerIdentities,
            recorderFactory = recorderFactory,
            activePublicTalker = activePublicTalker,
            showBridgeScopeToggle = showBridgeScopeToggle,
            bridgeNearbyOnly = bridgeNearbyOnly,
            onToggleBridgeNearbyOnly = onToggleBridgeNearbyOnly,
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            isPrivatePeerTalking = isPrivatePeerTalking,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Opacity shared by both bars.
 *
 * Slight, so the conversation scrolling underneath stays faintly perceptible and the chrome reads
 * as sitting over the content rather than boxing it in — without ever costing legibility.
 */
private const val BarBackgroundAlpha = 0.88f

/**
 * Fraction of the header that stays fully opaque, measured from the top.
 *
 * The header is the one place a gradient earns its keep: the status bar is transparent, so the
 * header has to be the true background colour where the two meet or the system bar stops looking
 * like part of the app. Everything below that stop matches the composer's flat translucency.
 */
private const val HeaderOpaqueStop = 0.72f
@Composable
private fun ChatFloatingHeader(
    selectedPrivatePeer: String?,
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    colorScheme: ColorScheme,
    onSidebarToggle: () -> Unit,
    onShowAppInfo: () -> Unit,
    onPanicClear: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    onPlaceFeedClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(1f)
            // Fully opaque where it meets the system status bar, fading to translucent at its
            // lower edge. The status bar itself is transparent, so anything less than opaque at
            // the top would let the wallpaper or a light system-bar scrim bleed through and the
            // header would stop reading as part of the app.
            .background(
                Brush.verticalGradient(
                    0f to colorScheme.background,
                    HeaderOpaqueStop to colorScheme.background,
                    1f to colorScheme.background.copy(alpha = BarBackgroundAlpha)
                )
            )
            .windowInsetsPadding(WindowInsets.statusBars) // Extend into status bar area
    ) {
        // No TopAppBar: it silently injects a 4.dp horizontal pad plus a 12.dp title inset and
        // applies its own minimum heights, which made the header's spacing impossible to specify
        // exactly. Height and edge insets belong to each header variant, so that a conversation
        // header rendered here and one rendered in a sheet are laid out identically.
        ChatHeaderContent(
            selectedPrivatePeer = selectedPrivatePeer,
            currentChannel = currentChannel,
            nickname = nickname,
            viewModel = viewModel,
            onBackClick = {
                when {
                    selectedPrivatePeer != null -> viewModel.endPrivateChat()
                    currentChannel != null -> viewModel.switchToChannel(null)
                }
            },
            onSidebarClick = onSidebarToggle,
            onTripleClick = onPanicClear,
            onShowAppInfo = onShowAppInfo,
            onLocationChannelsClick = onLocationChannelsClick,
            onPlaceFeedClick = onPlaceFeedClick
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
