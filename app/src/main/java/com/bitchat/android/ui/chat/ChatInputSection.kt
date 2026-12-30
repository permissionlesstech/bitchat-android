package com.bitchat.android.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.ui.composer.CommandContext
import com.bitchat.android.ui.composer.CommandSuggestionsBox
import com.bitchat.android.ui.composer.ComposerAttachmentCard
import com.bitchat.android.ui.composer.ComposerPanel
import com.bitchat.android.ui.composer.ComposerProblem
import com.bitchat.android.ui.composer.ComposerProblemCard
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ComposerUnavailableCard
import com.bitchat.android.ui.composer.ComposerWaitingCard
import com.bitchat.android.ui.composer.MentionSuggestionsBox
import com.bitchat.android.ui.composer.MessageInput
import com.bitchat.android.ui.composer.ShownAttachment
import com.bitchat.android.ui.composer.completeMention
import com.bitchat.android.ui.composer.filterMentionCandidates
import com.bitchat.android.ui.composer.mentionQueryAt
import com.bitchat.android.ui.composer.suggestCommands
import com.bitchat.android.ui.media.VideoComposerActions
import com.bitchat.android.ui.media.rememberAttachmentPicker
import com.bitchat.android.ui.replies.ReplyComposerBanner
import kotlinx.coroutines.delay

@Composable
internal fun ChatInputSection(
    messageText: TextFieldValue,
    onMessageTextChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendVoiceNote: (String?, String?, String) -> Unit,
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
    recorderFactory: ((String?, String?) -> VoiceRecorder)? = null,
    videoActions: VideoComposerActions? = null,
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
    replyTarget: ReplyTarget? = null,
    replyAccent: Color = colorScheme.primary,
    onCancelReply: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activePublicTalker by remember(context) {
        LiveVoiceManager.getInstance(context).activePublicTalker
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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(composerBackdrop(colorScheme.background))
    ) {

        // Weighted, so the field below is measured first: with little room above the keyboard the
        // lists give way (they scroll) and the composer keeps its full height.
        Column(modifier = Modifier.weight(1f, fill = false)) {
            TypingSuggestions(
                text = messageText,
                isTyping = typedText == messageText.text,
                commandContext = commandContext,
                mentionCandidates = mentionCandidates,
                mentionPeerIdentities = mentionPeerIdentities,
                onComplete = { type(it) }
            )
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
        ComposerPanel(replyTarget) { target ->
            ReplyComposerBanner(
                sender = target.sender,
                snippet = target.snippet,
                accent = replyAccent,
                onCancel = onCancelReply,
            )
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

/**
 * Completes the command or the name being typed. Both lists open above the field, and keep their
 * last entries while they close: emptied, they would snap shut before the animation could run.
 */
@Composable
private fun TypingSuggestions(
    text: TextFieldValue,
    isTyping: Boolean,
    commandContext: CommandContext,
    mentionCandidates: () -> List<String>,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    onComplete: (TextFieldValue) -> Unit,
) {
    val mentionQuery = if (isTyping) mentionQueryAt(text) else null
    val currentMentionCandidates by rememberUpdatedState(mentionCandidates)
    // Rows can still be tapped while they close, so a tap goes by the text of that moment.
    val currentText by rememberUpdatedState(text)
    val mentionSuggestions = remember(mentionQuery) {
        mentionQuery?.let { filterMentionCandidates(currentMentionCandidates(), it.text) }.orEmpty()
    }
    val commandSuggestions = remember(isTyping, text.text, commandContext) {
        if (isTyping) suggestCommands(text.text, commandContext) else emptyList()
    }
    val listModifier = Modifier
        .fillMaxWidth()
        .padding(start = 12.dp, end = 12.dp, top = 8.dp)
    ComposerPanel(commandSuggestions.ifEmpty { null }) { suggestions ->
        CommandSuggestionsBox(
            suggestions = suggestions,
            onSuggestionClick = { suggestion ->
                if (currentText.text.startsWith("/")) {
                    val command = "${suggestion.command} "
                    onComplete(TextFieldValue(command, TextRange(command.length)))
                }
            },
            modifier = listModifier
        )
    }
    ComposerPanel(mentionSuggestions.ifEmpty { null }) { suggestions ->
        MentionSuggestionsBox(
            suggestions = suggestions,
            mentionPeerIdentities = mentionPeerIdentities,
            onSuggestionClick = { nickname ->
                mentionQueryAt(currentText)?.let {
                    onComplete(completeMention(currentText, it, nickname))
                }
            },
            modifier = listModifier
        )
    }
}

/**
 * Soft Paper: no rule. The composer floats on its own card and the transcript fades out under it,
 * so the bar never reads as a separate strip.
 */
private fun composerBackdrop(background: Color): Brush = Brush.verticalGradient(
    0f to background.copy(alpha = 0f),
    0.4f to background.copy(alpha = BarBackgroundAlpha),
    // Solid from behind the field down, so no line of an older message shows below it.
    0.55f to background,
    1f to background,
)

/** Long enough to read the line and to reach for its button. */
private const val ProblemShownMs = 8_000L

/**
 * Opacity shared by both bars.
 *
 * Slight, so the conversation scrolling underneath stays faintly perceptible and the chrome reads
 * as sitting over the content rather than boxing it in — without ever costing legibility.
 */
private const val BarBackgroundAlpha = 0.88f
