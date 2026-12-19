package com.bitchat.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.bitchat.android.feature.chat.R
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.launch

/**
 * A private conversation, a full-screen destination.
 *
 * [routeConversationID] is the id the route was opened with. The ViewModel
 * starts the chat and ends it when the entry leaves the stack, and follows
 * the conversation as it resolves to a contact. [onOpenPrivateChat] replaces
 * this chat with another, when `/msg` typed here selects one.
 */
@Composable
fun PrivateChatScreen(
    routeConversationID: String,
    onShowSecurityVerification: (conversationID: String) -> Unit,
    onOpenPrivateChat: (conversationID: String) -> Unit,
    onBack: () -> Unit
) {
    val viewModel = hiltViewModel<PrivateChatViewModel, PrivateChatViewModel.Factory>(
        creationCallback = { factory -> factory.create(routeConversationID) }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onAction = viewModel::onAction
    val colorScheme = MaterialTheme.colorScheme
    val peerID = uiState.conversationID
    val isNostrPeer = uiState.isNostrPeer
    val isNostrReachableFavorite = uiState.isNostrReachableFavorite
    val isFavorite = uiState.isFavorite
    val theyFavoritedUs = uiState.theyFavoritedUs
    val isGroupConversation = uiState.isGroup
    val group = uiState.group
    var showGroupInfo by remember(peerID) { mutableStateOf(false) }
    if (showGroupInfo && group != null) {
        GroupInfoSheet(group, hiltViewModel<GroupsViewModel>(), onDismiss = { showGroupInfo = false })
    }
    val reactionPicker = rememberReactionPickerState()
    val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
    val replyTarget by viewModel.replyTarget.collectAsStateWithLifecycle()

    // Live voice plays, and is read, only in the conversation on screen. Chat
    // leaves composition under this screen, so this one says so itself,
    // however it was reached: from chat, over the peer list, from a
    // notification or restored with the stack. Started rather than resumed:
    // the screen stays visible under the security sheet and while it slides,
    // when NavDisplay holds it at STARTED. Leaving releases only this screen's
    // claim, so a chat that replaced it, or chat showing the mesh, is left alone.
    val context = LocalContext.current
    val liveVoiceManager = remember(context) { context.chatScreenDependencies().liveVoiceManager() }
    val liveVoiceOwner = remember { Any() }
    LifecycleStartEffect(liveVoiceManager, peerID) {
        liveVoiceManager.claimDirectMessage(liveVoiceOwner, peerID)
        onStopOrDispose { liveVoiceManager.releaseVisible(liveVoiceOwner) }
    }

    // Celebrate being favorited: a springy wobble of the header star. Springs rather than
    // keyframed tweens, matching the app's press feedback, so the settle overshoots slightly.
    val starWobbleRotation = remember { Animatable(0f) }
    val starWobbleScale = remember { Animatable(1f) }
    var previousTheyFavoritedUs by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(theyFavoritedUs) {
        val wasFavoritedUs = previousTheyFavoritedUs
        previousTheyFavoritedUs = theyFavoritedUs
        if (theyFavoritedUs && wasFavoritedUs == false) {
            starWobbleRotation.snapTo(-16f)
            starWobbleScale.snapTo(1.35f)
            launch {
                starWobbleRotation.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.3f, stiffness = Spring.StiffnessMedium)
                )
            }
            launch {
                starWobbleScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessHigh
                    )
                )
            }
        }
    }

    val palette = LocalBitchatPalette.current
    // Three-state star: grey outline (no relation), orange outline (they favorited us),
    // filled orange (we favorited them, mutual or not).
    val favoriteStarTint by animateColorAsState(
        targetValue = when {
            isFavorite || theyFavoritedUs -> palette.accentOrange
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "favoriteStarTint"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.background)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            Spacer(modifier = Modifier.height(ChatHeaderHeight))

            HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)

            // Messages list
            var forceScrollToBottom by remember { mutableStateOf(false) }
            var isScrolledUp by remember { mutableStateOf(false) }

            // Input section state, declared here so a sent message can clear it. Not keyed by
            // the conversation ID: this composition only ever shows the route's conversation,
            // and its ID changing means it resolved to a contact while open, which must not
            // replace what is being typed or move the cursor.
            var messageText by remember {
                mutableStateOf(
                    androidx.compose.ui.text.input.TextFieldValue(
                        viewModel.draft(peerID)
                    )
                )
            }

            ObserveAsEvents(viewModel.events) { event ->
                when (event) {
                    PrivateChatEvent.MessageSent -> {
                        messageText = androidx.compose.ui.text.input.TextFieldValue("")
                        forceScrollToBottom = !forceScrollToBottom
                    }
                    PrivateChatEvent.Close -> onBack()
                    is PrivateChatEvent.OpenConversation -> onOpenPrivateChat(event.conversationID)
                }
            }

            MessagesList(
                timeline = uiState.messages,
                currentUserNickname = uiState.nickname,
                meshService = viewModel.mesh,
                spamFlagged = remember(context) { context.chatScreenDependencies().spamFilter().flagged },
                modifier = Modifier.weight(1f),
                // The route's ID, which stays the same when the conversation resolves to a
                // contact while open, so the list keeps its scroll position then.
                conversationKey = "dm:$routeConversationID",
                isGroupConversation = isGroupConversation,
                replyLabels = replyLabels,
                forceScrollToBottom = forceScrollToBottom,
                onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                onNicknameClick = { /* handle mention */ },
                reactionPicker = reactionPicker,
                onToggleReaction = { message, emoji ->
                    onAction(PrivateChatAction.ToggleReaction(message, emoji))
                },
                onCancelTransfer = { msg -> onAction(PrivateChatAction.CancelMediaSend(msg.id)) },
                onImageClick = { _, _, _ -> /* handle image click */ }
            )

            // Input section. No divider here: ChatInputSection draws its own fade and
            // hairline.
            ChatInputSection(
                modifier = Modifier.imePadding(),
                messageText = messageText,
                onMessageTextChange = { newText ->
                    messageText = newText
                    onAction(PrivateChatAction.ComposerTextChanged(newText.text))
                    // Do not update the shared suggestion state here: this screen
                    // renders its own popups as hidden, so an update only leaves
                    // a stale popup behind for the main composer.
                },
                onSend = {
                    if (messageText.text.trim().isNotEmpty()) {
                        onAction(PrivateChatAction.Send(messageText.text.trim()))
                    }
                },
                onSendVoiceNote = { peer, channel, path ->
                    onAction(PrivateChatAction.SendVoiceNote(peer, channel, path))
                },
                onSendImageNote = { peer, channel, path ->
                    onAction(PrivateChatAction.SendImageNote(peer, channel, path))
                },
                onSendFileNote = { peer, channel, path ->
                    onAction(PrivateChatAction.SendFileNote(peer, channel, path))
                },
                recorderFactory = viewModel::createVoiceRecorder,
                showCommandSuggestions = false,
                commandSuggestions = emptyList(),
                showMentionSuggestions = false,
                mentionSuggestions = emptyList(),
                onCommandSuggestionClick = { },
                onMentionSuggestionClick = { },
                selectedPrivatePeer = peerID,
                currentChannel = null,
                nickname = uiState.nickname,
                colorScheme = colorScheme,
                // No media in groups, and none to a throwaway geohash identity
                showMediaButtons = !isGroupConversation && !isNostrPeer,
                replyTarget = replyTarget,
                replyAccent = com.bitchat.android.ui.replies.quoteAccentColor(
                    quotedSender = replyTarget?.sender.orEmpty(),
                    quoted = replyTarget?.let { target ->
                        uiState.messages.lastOrNull { it.id == target.messageID }
                    },
                    isOwnName = replyTarget?.sender == uiState.nickname
                ),
                onCancelReply = { onAction(PrivateChatAction.CancelReply) }
            )
        }

        // Header. Built from the same tokens as the main chat header rather than a
        // TopAppBar, so moving between the timeline and a conversation does not shift the
        // bar's height, insets or type.
        Surface(
            modifier = Modifier.align(Alignment.TopCenter),
            color = colorScheme.background
        ) {
            ConversationHeader(
                leadingIconRes = if (isGroupConversation) {
                    R.drawable.ic_spec_people
                } else {
                    conversationTransportIcon(
                        isReachedOverInternet = isNostrPeer || isNostrReachableFavorite,
                        isWifiAware = uiState.isWifiAware,
                        isDirect = uiState.isDirect
                    )
                },
                leadingIconTint = colorScheme.primary,
                leadingContentDescription = when {
                    isGroupConversation -> stringResource(R.string.cd_group_chat)
                    isNostrPeer || isNostrReachableFavorite ->
                        stringResource(R.string.cd_nostr_reachable)
                    else -> null
                },
                title = if (isGroupConversation && group == null) {
                    stringResource(R.string.private_group)
                } else {
                    uiState.titleText
                },
                onBack = onBack
            ) {
                if (group != null) {
                    ConversationHeaderAction(
                        onClick = { showGroupInfo = true },
                        contentDescription = stringResource(R.string.group_info)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            modifier = Modifier.size(HeaderIconSize),
                            tint = colorScheme.onSurfaceVariant
                        )
                    }
                }
                // Favorites, verification and the Noise session belong to one peer.
                if (!isGroupConversation) {
                ConversationHeaderAction(
                    onClick = { onAction(PrivateChatAction.ToggleFavorite) },
                    contentDescription = if (isFavorite) {
                        stringResource(R.string.cd_remove_favorite)
                    } else {
                        stringResource(R.string.cd_add_favorite)
                    }
                ) {
                    Icon(
                        painter = painterResource(
                            if (isFavorite) {
                                R.drawable.ic_spec_star_filled
                            } else {
                                R.drawable.ic_spec_star
                            }
                        ),
                        contentDescription = null,
                        modifier = Modifier
                            .size(HeaderIconSize)
                            .graphicsLayer {
                                rotationZ = starWobbleRotation.value
                                scaleX = starWobbleScale.value
                                scaleY = starWobbleScale.value
                            },
                        tint = favoriteStarTint
                    )
                }

                if (uiState.isVerified) {
                    ConversationHeaderStatus {
                        Icon(
                            imageVector = Icons.Filled.Verified,
                            contentDescription = stringResource(
                                R.string.fingerprint_verified_label
                            ),
                            modifier = Modifier.size(HeaderIconSize),
                            tint = colorScheme.primary
                        )
                    }
                }

                // The lock sits at the trailing end: from right to left the security
                // cluster reads encryption, verification, then favorite.
                if (!isNostrPeer && !isNostrReachableFavorite) {
                    ConversationHeaderAction(
                        onClick = { onShowSecurityVerification(peerID) },
                        contentDescription = stringResource(R.string.verify_title)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            NoiseSessionIcon(
                                sessionState = uiState.sessionState,
                                modifier = Modifier.size(HeaderIconSize)
                            )
                        }
                    }
                }
                }
            }
        }

        ReactionPickerHost(
            state = reactionPicker,
            menuActions = { message ->
                // The actions on the author are already offered elsewhere in a private chat.
                messageMenuActions(
                    message,
                    myNickname = uiState.nickname,
                    onReply = { replied ->
                        com.bitchat.android.ui.replies.QuotedReplies.target(replied, replyLabels)
                            ?.let { onAction(PrivateChatAction.StartReply(it)) }
                    },
                )
            },
            onReact = { message, emoji ->
                onAction(PrivateChatAction.ToggleReaction(message, emoji))
            }
        )
    }
}
