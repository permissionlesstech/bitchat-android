package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgeUiState
import com.bitchat.android.chat.TimelineDrafts
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.composer.CommandContext
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ReachKind
import com.bitchat.android.util.RtlBidiHelper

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
    val protectedChannels by viewModel.passwordProtectedChannels.collectAsStateWithLifecycle()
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
        MentionPrompt(
            viewModel = accessPrompts,
            conversationKey = timeline.key,
            messages = messages,
            myPeerID = viewModel.meshServiceFacade.myPeerID,
            nickname = nickname,
            busy = messageText.text.isNotBlank() || attachment != null,
            isOffered = timeline.channel == null
        )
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
            reach = publicReach(timeline, bridgeUiState),
            onNearbyOnlyChange = if (bridgeUiState.enabled) viewModel::setBridgeNearbyOnly else null,
            sendingUnavailable = if (timeline.channel != null && timeline.channel in protectedChannels) {
                stringResource(R.string.composer_channel_protected)
            } else null,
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

/** Who reads what is written in [timeline]: a #channel, a location channel, or everyone nearby. */
@Composable
private fun publicReach(timeline: ChatTimeline, bridge: BridgeUiState): ComposerReach = when {
    timeline.channel != null -> ComposerReach(
        kind = ReachKind.Channel,
        title = RtlBidiHelper.isolateLtr("#${timeline.channel.removePrefix("#")}"),
        detail = stringResource(R.string.bridge_scope_nearby_only)
    )
    timeline.location is ChannelID.Location -> ComposerReach(
        kind = ReachKind.LocationChannel,
        title = RtlBidiHelper.isolateLtr("#${timeline.location.channel.geohash}"),
        detail = stringResource(R.string.offline_reachable_via_nostr)
    )
    bridge.enabled && !bridge.nearbyOnly -> ComposerReach(
        kind = ReachKind.Bridged,
        title = stringResource(R.string.about_mesh_bridge_title),
        detail = stringResource(R.string.bridge_scope_bridged_hint)
    )
    else -> ComposerReach(ReachKind.Nearby, stringResource(R.string.bridge_scope_nearby_only))
}
