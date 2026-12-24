package com.bitchat.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.chat.isFromSomeoneElse
import com.bitchat.android.chat.session.MessageSender
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.ui.theme.LocalPaperPalette

/** A chat with one person or a private group. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateChatSheet(
    isPresented: Boolean,
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit,
    /** Opens the overview of the group or the person. */
    onOpenInfo: () -> Unit,
    /** Opens the profile of a group member. */
    onOpenMember: (GroupMember) -> Unit = {},
    onShowSecurityVerification: (String) -> Unit = { viewModel.showSecurityVerificationSheet() },
    onOpenWalkieTalkie: (com.bitchat.android.ui.walkie.WalkieTarget) -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
    val isGroupConversation = GroupIds.isGroup(peerID)
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    var showCrewRadar by rememberSaveable(peerID) { mutableStateOf(false) }
    val pendingCrewRadarPeer by viewModel.pendingCrewRadarPeer.collectAsStateWithLifecycle()
    LaunchedEffect(peerID, pendingCrewRadarPeer) {
        if (viewModel.consumePendingCrewRadar(peerID)) {
            showCrewRadar = true
        }
    }
    if (isPresented && showCrewRadar && group != null) {
        CrewRadarSheet(
            group = group,
            myFingerprint = myFingerprint,
            accessPrompts = accessPrompts,
            onDismiss = { showCrewRadar = false }
        )
    }

    // Someone in the group asking for help shows here too, not only on the radar.
    val crewAlerts = if (isPresented && group != null) {
        rememberCrewAlerts(group, myFingerprint)
    } else {
        emptyList()
    }

    // Start private chat when screen opens and release ownership cleanly when popped.
    LaunchedEffect(peerID) {
        viewModel.startPrivateChat(peerID)
    }
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(peerID) {
        onDispose { currentOnLeft() }
    }

    val person = rememberConversationPerson(peerID, viewModel)
    val titleText = when {
        group != null -> group.name
        isGroupConversation -> stringResource(R.string.private_group)
        else -> person.title
    }

    val loadedConversationID by viewModel.loadedConversationID.collectAsStateWithLifecycle()
    val selectedConversationID by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val openTimeline = remember(peerID) { OpenTimeline() }
    val timeline = openTimeline.update(
        live = privateChats[person.conversationID] ?: privateChats[peerID] ?: emptyList(),
        isLoaded = loadedConversationID?.let { viewModel.isSameConversation(it, peerID) } == true,
        isSelected = selectedConversationID != null
    )
    val messages = timeline.orEmpty()

    // A name in the text has the colour its owner has in this chat.
    val knownMentionPeers = remember(group, person.name, person.identity) {
        group?.members?.map { it.nickname to PeerIdentity.fingerprint(it.fingerprint) }
            ?: listOf(person.name to person.identity)
    }
    val mentionPeerIdentities = rememberMentionPeerIdentities(messages, knownMentionPeers, "dm:$peerID")

    val conversationAvatar: @Composable () -> Unit = {
        if (group != null) {
            GroupAvatar(
                name = group.name,
                color = person.color,
                members = groupAvatarMembers(group.members, myFingerprint, palette),
                size = 40.dp
            )
        } else {
            ConversationPersonAvatar(person)
        }
    }
    // Live voice runs over Noise sessions on the mesh: with one person, or each group member.
    val walkieTarget = when {
        isGroupConversation -> group?.let {
            com.bitchat.android.ui.walkie.WalkieTarget.Group(it.peerID, it.name)
        }
        person.isReachedOverNostr -> null
        else -> com.bitchat.android.ui.walkie.WalkieTarget.Direct(
            peerID = peerID,
            meshPeerID = person.meshPeerID ?: peerID,
            displayName = person.name
        )
    }
    if (isPresented && group != null) {
        LaunchedEffect(group.peerID, group.members, connectedPeers) {
            viewModel.prepareGroupLiveVoice(group.peerID)
        }
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val context = LocalContext.current
    val liveTalkers by remember(context) {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context).activeTalkers
    }.collectAsStateWithLifecycle()

    if (isPresented) {
        BitchatScreenContainer(
            modifier = Modifier.imePadding()
        ) {
            val reactionPicker = rememberReactionPickerState()
            val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
            val composerKey = com.bitchat.android.chat.privateComposerKey(peerID)
            val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
            val replyTarget = replyTargets[composerKey]
            fun reply(message: BitchatMessage) {
                com.bitchat.android.ui.replies.QuotedReplies.target(message, replyLabels)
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
                    topContentPadding = headerHeight + ConversationHeaderFadeHeight,
                    modifier = Modifier.fillMaxSize(),
                    composer = {
                        Column {
                            val myPeerID = viewModel.meshServiceFacade.myPeerID
                            val isOwnMessage = remember(myPeerID) {
                                { message: BitchatMessage -> message.isFromSelf(myPeerID) }
                            }
                            val repliedTo = replyTarget?.let { target ->
                                messages.lastOrNull { it.id == target.messageID }
                            }
                            key(peerID) {
                                val busy = draft.value.text.isNotBlank() || attachment != null
                                if (isGroupConversation) {
                                    // Groups are joined by being added, so opening one is the first moment.
                                    NotificationPrompt(
                                        viewModel = accessPrompts,
                                        moment = AccessPrompt.GROUP_MESSAGES,
                                        text = stringResource(R.string.prompt_notifications_group, group?.name.orEmpty()),
                                        relevant = group != null,
                                        busy = busy
                                    )
                                } else {
                                    val awaitingReply = remember(messages, isOwnMessage) { messages.any(isOwnMessage) }
                                    val wroteToUs = remember(messages, isOwnMessage) {
                                        messages.any { it.isFromSomeoneElse(isOwnMessage) }
                                    }
                                    NotificationPrompt(
                                        viewModel = accessPrompts,
                                        moment = AccessPrompt.PRIVATE_MESSAGES,
                                        text = stringResource(
                                            if (awaitingReply) R.string.prompt_notifications
                                            else R.string.prompt_notifications_messages,
                                            person.name
                                        ),
                                        relevant = awaitingReply || wroteToUs,
                                        busy = busy
                                    )
                                }
                            }
                            ChatInputSection(
                                messageText = draft.value,
                                onMessageTextChange = draft::edit,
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
                                onRemoveAttachment = { viewModel.removeAttachment(peerID, null) },
                                recipientName = group?.name ?: person.name,
                                // Groups and people out of range get media from a server, which takes
                                // photos and voice notes only.
                                canSendFiles = group == null && person.isConnected,
                                isMediaWaiting = waitingMediaID
                                    ?.let { viewModel.isSameConversation(it, peerID) } == true,
                                recorderFactory = viewModel::createVoiceRecorder,
                                videoActions = viewModel.videoComposerActions,
                                commandContext = CommandContext(
                                    isPrivate = true,
                                    isLocation = person.isNostrPeer
                                ),
                                mentionCandidates = {
                                    viewModel.privateMentionCandidates(
                                        peerID = peerID,
                                        partnerName = splitSuffix(person.name).first,
                                        isLocationContact = person.isLocationContact
                                    )
                                },
                                mentionPeerIdentities = mentionPeerIdentities,
                                selectedPrivatePeer = peerID,
                                currentChannel = null,
                                nickname = nickname,
                                colorScheme = colorScheme,
                                showMediaButtons = acceptsMedia,
                                onOpenWalkieTalkie = walkieTarget?.let { target ->
                                    {
                                        focusManager.clearFocus()
                                        onOpenWalkieTalkie(target)
                                    }
                                },
                                isPrivatePeerTalking = walkieTarget != null &&
                                    com.bitchat.android.ui.walkie.WalkieTalkieRules
                                        .talkerFor(walkieTarget, liveTalkers) != null,
                                replyTarget = replyTarget,
                                replyAccent = com.bitchat.android.ui.replies.quoteAccentColor(
                                    quoted = repliedTo,
                                    isOwn = repliedTo?.let(isOwnMessage) == true
                                ),
                                onCancelReply = { viewModel.cancelReply(composerKey) }
                            )
                        }
                    },
                    messages = { listPadding ->
                        if (timeline != null && !timeline.hasVisibleMessages()) {
                            EmptyConversation(
                                title = titleText,
                                text = stringResource(R.string.chat_empty_private),
                                contentPadding = listPadding,
                                leading = conversationAvatar
                            )
                        }
                        if (timeline != null) {
                            MessagesList(
                                timeline = timeline,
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
                                    if (MessageSender.isCrewCheckIn(msg, peerID)) showCrewRadar = true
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

                // Header. Built from the same tokens as the main chat header rather than a
                // TopAppBar, so moving between the timeline and a conversation does not shift the
                // bar's height, insets or type.
                Column(modifier = Modifier.align(Alignment.TopCenter)) {
                    Column(Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } }) {
                        Surface(color = palette.paper) {
                            val isPage = LocalPresentation.current == Presentation.Page
                            val dismiss = LocalSheetDismiss.current
                            ConversationHeader(
                                navigation = if (isPage) {
                                    { BackButton(onClick = onDismiss, modifier = Modifier.padding(end = 2.dp)) }
                                } else {
                                    null
                                },
                                leading = conversationAvatar,
                                title = titleText,
                                subtitle = when {
                                    group != null -> pluralStringResource(
                                        R.plurals.group_member_count, group.members.size, group.members.size
                                    )
                                    isGroupConversation -> null
                                    // The same words as on their profile.
                                    else -> person.reachability
                                },
                                onTitleClick = {
                                    focusManager.clearFocus()
                                    onOpenInfo()
                                },
                                onTitleClickLabel = stringResource(
                                    if (isGroupConversation) R.string.group_info else R.string.profile_title
                                )
                            ) {
                                if (group != null) {
                                    ConversationHeaderAction(
                                        onClick = { showCrewRadar = true },
                                        contentDescription = stringResource(R.string.cd_crew_radar)
                                    ) {
                                        // Red with a dot while someone asks for help.
                                        val alerting = crewAlerts.isNotEmpty()
                                        Box {
                                            Icon(
                                                imageVector = PaperIcons.Radar,
                                                contentDescription = null,
                                                modifier = Modifier.size(HeaderIconSize),
                                                tint = if (alerting) palette.accentRed else palette.ink
                                            )
                                            if (alerting) {
                                                PaperDot(
                                                    color = palette.accentRed,
                                                    size = 7.dp,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .offset(x = 3.dp, y = (-3).dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                // A chat is encrypted unless this says otherwise.
                                if (!isGroupConversation && person.hasFailedSession) {
                                    ConversationHeaderAction(
                                        onClick = { onShowSecurityVerification(peerID) },
                                        contentDescription = stringResource(R.string.cd_handshake_failed)
                                    ) {
                                        Icon(
                                            imageVector = PaperIcons.LockOpen,
                                            contentDescription = null,
                                            modifier = Modifier.size(HeaderIconSize),
                                            tint = palette.accentRed
                                        )
                                    }
                                }

                                if (!isPage) {
                                    CloseButton(onClick = { dismiss?.invoke() ?: onDismiss() })
                                }
                            }
                        }
                        CrewAlertBar(alerts = crewAlerts, onOpen = { showCrewRadar = true })
                    }
                    ConversationHeaderFade()
                }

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
    }
}
