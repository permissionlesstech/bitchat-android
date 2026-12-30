package com.bitchat.android.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.chat.privateComposerKey
import com.bitchat.android.chat.session.MessageSender
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.core.ui.component.sheet.HeaderFadeClearance
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.composer.appendMention
import com.bitchat.android.ui.crew.CrewAlertBarHeight
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.message.MessagesList
import com.bitchat.android.ui.message.ScrollToLatestButton
import com.bitchat.android.ui.message.messageMenuActions
import com.bitchat.android.ui.people.ConversationPerson
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.rememberReplyPreviewLabels
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * What a private chat shows: its messages, the header over them, the message field below them, and
 * the menus and photos that open on top.
 */
@Composable
internal fun PrivateChatPage(
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    /** The group this chat belongs to: null with one person, and while the groups still load. */
    group: BitchatGroup?,
    isGroupConversation: Boolean,
    person: ConversationPerson,
    title: String,
    avatar: @Composable () -> Unit,
    /** The messages, or null until they are loaded. */
    timeline: List<BitchatMessage>?,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    crewAlerts: List<CrewMemberPin>,
    /** Whom live voice reaches here, or null when it does not. */
    walkieTarget: WalkieTarget?,
    onDismiss: () -> Unit,
    /** Opens the overview of the group or the person. */
    onOpenInfo: () -> Unit,
    /** Opens the profile of a group member. */
    onOpenMember: (GroupMember) -> Unit,
    onOpenCrewRadar: () -> Unit,
    onVerifySecurity: () -> Unit,
    onOpenWalkieTalkie: (WalkieTarget) -> Unit
) {
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val messages = timeline.orEmpty()
    val focusManager = LocalFocusManager.current
    val openWalkieTalkie: (() -> Unit)? = walkieTarget?.let { target ->
        {
            focusManager.clearFocus()
            onOpenWalkieTalkie(target)
        }
    }
    val context = LocalContext.current
    val liveTalkers by remember(context) {
        LiveVoiceManager.getInstance(context).activeTalkers
    }.collectAsStateWithLifecycle()

    val reactionPicker = rememberReactionPickerState()
    val replyLabels = rememberReplyPreviewLabels()
    val composerKey = privateComposerKey(peerID)
    val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
    val replyTarget = replyTargets[composerKey]
    fun reply(message: BitchatMessage) {
        QuotedReplies.target(message, replyLabels)
            ?.let { viewModel.startReply(composerKey, it) }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        // Saved, as the list remembers which value it has acted on.
        var forceScrollToBottom by rememberSaveable { mutableStateOf(false) }
        var isScrolledUp by remember { mutableStateOf(false) }
        var unseenCount by remember { mutableIntStateOf(0) }
        var viewedPhotos by remember { mutableStateOf<Pair<List<ViewerPhoto>, Int>?>(null) }
        val draft = remember {
            PrivateDraftField(
                peerID = peerID,
                load = viewModel::conversationDraft,
                save = viewModel::setConversationDraft,
                canonicalize = ContactDirectory::canonicalConversationId
            )
        }
        LaunchedEffect(peerID) {
            draft.show(peerID)
            viewModel.conversationDrafts.collect { draft.refresh() }
        }

        val acceptsMedia = if (isGroupConversation) group != null else person.acceptsMedia
        val attachments by viewModel.attachments.collectAsStateWithLifecycle()
        val attachment = attachments[remember(peerID, person) { attachmentChat(peerID, null) }]
            .takeIf { acceptsMedia }
        val waitingMediaID by viewModel.waitingMediaConversationID.collectAsStateWithLifecycle()

        fun sendText() {
            val text = draft.take().trim()
            if (text.isEmpty()) return
            viewModel.sendPrivateChatSheetComposerMessage(peerID, text) { accepted ->
                if (accepted) forceScrollToBottom = !forceScrollToBottom
            }
        }

        /** Sends the attachment and then the text typed with it, whoever is on screen then. */
        fun sendAttachmentAndText() {
            val text = draft.take().trim()
            val reply = if (text.isEmpty()) null else viewModel.takeReply(composerKey)
            viewModel.sendAttachment(peerID, null) {
                forceScrollToBottom = !forceScrollToBottom
                if (text.isNotEmpty()) {
                    viewModel.sendPrivateChatSheetComposerMessage(peerID, text, reply)
                }
            }
        }

        // Measured, since the header and the alert bar grow with the text size.
        var headerHeight by remember {
            mutableStateOf(ChatHeaderHeight + if (crewAlerts.isNotEmpty()) CrewAlertBarHeight else 0.dp)
        }
        val density = LocalDensity.current
        ConversationScaffold(
            topContentPadding = headerHeight + HeaderFadeClearance,
            modifier = Modifier.fillMaxSize(),
            composer = {
                PrivateChatComposer(
                    peerID = peerID,
                    viewModel = viewModel,
                    accessPrompts = accessPrompts,
                    group = group,
                    isGroupConversation = isGroupConversation,
                    person = person,
                    messages = messages,
                    nickname = nickname,
                    draft = draft,
                    attachment = attachment,
                    acceptsMedia = acceptsMedia,
                    isMediaWaiting = waitingMediaID
                        ?.let { viewModel.isSameConversation(it, peerID) } == true,
                    replyTarget = replyTarget,
                    mentionPeerIdentities = mentionPeerIdentities,
                    isPeerTalking = walkieTarget != null &&
                        WalkieTalkieRules.talkerFor(walkieTarget, liveTalkers) != null,
                    onSend = {
                        if (attachment == null) sendText() else sendAttachmentAndText()
                    },
                    onVoiceSent = { forceScrollToBottom = !forceScrollToBottom },
                    onOpenWalkieTalkie = openWalkieTalkie
                )
            },
            messages = { listPadding ->
                EmptyConversation(
                    isVisible = timeline != null && !timeline.hasVisibleMessages(),
                    title = title,
                    text = stringResource(R.string.chat_empty_private),
                    contentPadding = listPadding,
                    leading = avatar
                )
                // Here at once, unless the page opened before the history was read.
                AnimatedVisibility(
                    visible = timeline != null,
                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS))
                ) {
                    MessagesList(
                        timeline = messages,
                        currentUserNickname = nickname,
                        meshService = viewModel.meshServiceFacade,
                        modifier = Modifier.fillMaxSize(),
                        conversationKey = "dm:$peerID",
                        isGroupConversation = isGroupConversation,
                        replyLabels = replyLabels,
                        contentPadding = listPadding,
                        forceScrollToBottom = forceScrollToBottom,
                        onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                        onUnseenCountChanged = { unseenCount = it },
                        mentionPeerIdentities = mentionPeerIdentities,
                        onNicknameClick = { sender ->
                            draft.edit(appendMention(draft.value, splitSuffix(sender).first))
                        },
                        onReply = ::reply,
                        reactionPicker = reactionPicker,
                        // Plain NIP-17 clients would get BitChat's reaction text as a message.
                        onToggleReaction = if (person.isStandardNostrContact) null else { message, emoji ->
                            viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                        },
                        onCancelTransfer = { msg -> viewModel.cancelMediaSend(msg.id) },
                        onRetryFailed = { msg ->
                            // A check-in has to go out as one, with a fresh position.
                            if (MessageSender.isCrewCheckIn(msg, peerID)) onOpenCrewRadar()
                            else viewModel.retryFailedMessage(msg, peerID)
                        },
                        onImageClick = { _, paths, index ->
                            viewedPhotos =
                                viewerPhotosOf(messages, paths, viewModel::isOwnMessage) to index
                        }
                    )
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

        PrivateChatHeader(
            title = title,
            avatar = avatar,
            group = group,
            isGroupConversation = isGroupConversation,
            person = person,
            crewAlerts = crewAlerts,
            onDismiss = onDismiss,
            onOpenInfo = {
                focusManager.clearFocus()
                onOpenInfo()
            },
            onOpenCrewRadar = onOpenCrewRadar,
            onOpenWalkieTalkie = { openWalkieTalkie?.invoke() },
            onVerifySecurity = onVerifySecurity,
            onHeightChange = { headerHeight = it },
            modifier = Modifier.align(Alignment.TopCenter)
        )

        ReactionPickerHost(
            state = reactionPicker,
            menuActions = { message ->
                messageMenuActions(
                    message,
                    viewModel,
                    onBlock = null,
                    onReply = ::reply,
                    // The header leads to the one person of a private chat.
                    profileOf = { sent ->
                        group?.memberWhoSent(sent)?.let { member -> { onOpenMember(member) } }
                    }
                )
            },
            onReact = { message, emoji ->
                viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
            },
            reactionsEnabled = !person.isStandardNostrContact
        )

        viewedPhotos?.let { (photos, index) ->
            FullScreenPhotoViewer(
                photos = photos,
                initialIndex = index.coerceAtLeast(0),
                onClose = { viewedPhotos = null }
            )
        }
    }
}
