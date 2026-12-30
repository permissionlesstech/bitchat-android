package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.chat.isFromSomeoneElse
import com.bitchat.android.chat.privateComposerKey
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.composer.CommandContext
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ReachKind
import com.bitchat.android.ui.composer.personReach
import com.bitchat.android.ui.composer.rememberSteadyReach
import com.bitchat.android.ui.people.ConversationPerson
import com.bitchat.android.ui.replies.quoteAccentColor

/** The message field of a private chat, with the offer of notifications above it. */
@Composable
internal fun PrivateChatComposer(
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    /** The group this chat belongs to: null with one person, and while the groups still load. */
    group: BitchatGroup?,
    isGroupConversation: Boolean,
    person: ConversationPerson,
    messages: List<BitchatMessage>,
    nickname: String,
    draft: PrivateDraftField,
    attachment: ComposerAttachment?,
    acceptsMedia: Boolean,
    isMediaWaiting: Boolean,
    replyTarget: ReplyTarget?,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    isPeerTalking: Boolean,
    /** Sends what is in the field and attached to it. */
    onSend: () -> Unit,
    /** Called when a voice note or a recording is on its way. */
    onVoiceSent: () -> Unit,
    /** Null where live voice does not reach. */
    onOpenWalkieTalkie: (() -> Unit)?
) {
    val isNostrConnected by viewModel.isNostrConnected.collectAsStateWithLifecycle()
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
            onSend = onSend,
            onSendVoiceNote = { peer, channel, path ->
                viewModel.sendVoiceNote(peer, channel, path) { onVoiceSent() }
            },
            onStreamEnded = { peer, channel, path ->
                viewModel.sendStreamRecording(peer, channel, path) { onVoiceSent() }
            },
            attachment = attachment,
            onAttach = viewModel::attach,
            onRemoveAttachment = { viewModel.removeAttachment(peerID, null) },
            recipientName = group?.name ?: person.name,
            // Groups and people out of range get media from a server, which takes
            // photos and voice notes only.
            canSendFiles = group == null && person.isConnected,
            isMediaWaiting = isMediaWaiting,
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
            colorScheme = MaterialTheme.colorScheme,
            showMediaButtons = acceptsMedia,
            reach = privateReach(peerID, isGroupConversation, group, person, isNostrConnected),
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            isPrivatePeerTalking = isPeerTalking,
            replyTarget = replyTarget,
            replyAccent = quoteAccentColor(
                quoted = repliedTo,
                isOwn = repliedTo?.let(isOwnMessage) == true
            ),
            onCancelReply = { viewModel.cancelReply(privateComposerKey(peerID)) }
        )
    }
}

/** Who reads what is written in a private chat, and the way it goes there. */
@Composable
private fun privateReach(
    peerID: String,
    isGroup: Boolean,
    group: BitchatGroup?,
    person: ConversationPerson,
    isNostrConnected: Boolean
): ComposerReach {
    if (isGroup) {
        return ComposerReach(
            kind = ReachKind.Group,
            title = group?.name ?: stringResource(R.string.private_group),
            detail = group?.let {
                pluralStringResource(R.plurals.group_member_count, it.members.size, it.members.size)
            }
        )
    }
    val kind = personReach(
        isConnected = person.isConnected,
        isReachedOverNostr = person.isReachedOverNostr,
        sessionState = person.sessionState,
        canFallBackToNostr = person.hasNostrFallback && isNostrConnected
    )
    return rememberSteadyReach(
        conversation = peerID,
        reach = ComposerReach(
            kind = kind,
            title = person.title,
            detail = when (kind) {
                ReachKind.PersonUnprotected -> stringResource(R.string.cd_handshake_failed)
                ReachKind.PersonAway -> stringResource(R.string.composer_reach_waiting)
                ReachKind.PersonOverInternet -> stringResource(R.string.offline_reachable_via_nostr)
                else -> person.reachability
            }
        )
    )
}
