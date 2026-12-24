package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.chat.TimelineDrafts
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.composer.CommandContext

/** Where the public chat is written, and what may ask for attention above it. */
@Composable
internal fun ChatComposer(
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    timeline: ChatTimeline,
    /** What [timeline] shows. */
    messages: List<BitchatMessage>,
    drafts: TimelineDrafts,
    composerKey: String,
    nickname: String,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    replyTarget: ReplyTarget?,
    replyAccent: Color,
    /** Called with everything that goes out, to scroll to where it will show up. */
    onSending: () -> Unit,
    onOpenWalkieTalkie: () -> Unit,
) {
    val messageText = drafts[composerKey]
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    // Location channels take text only.
    val showMediaButtons = !timeline.isLocation
    val attachments by viewModel.attachments.collectAsStateWithLifecycle()
    // One chosen for the mesh waits there while a location channel, which takes none, is open.
    val attachment = attachments[attachmentChat(null, timeline.channel)].takeIf { showMediaButtons }

    fun sendText() {
        val text = drafts.take(composerKey).trim()
        if (text.isEmpty()) return
        onSending()
        viewModel.sendComposerMessage(composerKey, text)
    }

    /**
     * Sends the attachment and then the text typed with it. Both belong to this conversation, also
     * if another one is open by the time the text can follow.
     */
    fun sendAttachmentAndText() {
        val text = drafts.take(composerKey).trim()
        val reply = if (text.isEmpty()) null else viewModel.takeReply(composerKey)
        val publicTimeline = viewModel.currentPublicTimeline()
        viewModel.sendAttachment(null, timeline.channel) {
            onSending()
            if (text.isNotEmpty()) {
                viewModel.sendComposerMessage(composerKey, text, publicTimeline, reply)
            }
        }
    }

    Column {
        BackgroundActivityPrompt(accessPrompts)
        // Password and #channels do not notify about mentions.
        if (timeline.channel == null) {
            MentionPrompt(
                viewModel = accessPrompts,
                conversationKey = timeline.key,
                messages = messages,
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
                viewModel.sendVoiceNote(peer, channel, path) { onSending() }
            },
            onStreamEnded = { peer, channel, path ->
                viewModel.sendStreamRecording(peer, channel, path) { onSending() }
            },
            attachment = attachment,
            onAttach = viewModel::attach,
            onRemoveAttachment = { viewModel.removeAttachment(null, timeline.channel) },
            recorderFactory = viewModel::createVoiceRecorder,
            videoActions = viewModel.videoComposerActions,
            commandContext = CommandContext(
                isChannel = timeline.channel != null,
                isLocation = timeline.isLocation
            ),
            mentionCandidates = viewModel::publicMentionCandidates,
            mentionPeerIdentities = mentionPeerIdentities,
            selectedPrivatePeer = null,
            currentChannel = timeline.channel,
            nickname = nickname,
            colorScheme = MaterialTheme.colorScheme,
            showMediaButtons = showMediaButtons,
            showBridgeScopeToggle = bridgeUiState.enabled && timeline.isMesh,
            bridgeNearbyOnly = bridgeUiState.nearbyOnly,
            onBridgeNearbyOnlyChange = viewModel::setBridgeNearbyOnly,
            // Live voice belongs to the Bluetooth mesh, so the walkie-talkie is offered only there.
            onOpenWalkieTalkie = onOpenWalkieTalkie.takeIf {
                timeline.channel == null && timeline.location is ChannelID.Mesh
            },
            replyTarget = replyTarget,
            replyAccent = replyAccent,
            onCancelReply = { viewModel.cancelReply(composerKey) }
        )
    }
}
