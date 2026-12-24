package com.bitchat.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.media.rememberAttachmentPicker
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.delay
import com.bitchat.android.chat.CommandSuggestion
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.model.PeerIdentity

@Composable
fun ChatInputSection(
    messageText: TextFieldValue,
    onMessageTextChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    onSendVoiceNote: (String?, String?, String) -> Unit,
    /** Gets the chat the camera was opened in, which may no longer be this one. */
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
    recorderFactory: ((String?, String?) -> com.bitchat.android.features.voice.VoiceRecorder)? = null,
    videoActions: com.bitchat.android.ui.media.VideoComposerActions? = null,
    showBridgeScopeToggle: Boolean = false,
    bridgeNearbyOnly: Boolean = false,
    onBridgeNearbyOnlyChange: (Boolean) -> Unit = {},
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
    replyTarget: com.bitchat.android.model.ReplyTarget? = null,
    replyAccent: androidx.compose.ui.graphics.Color = colorScheme.primary,
    onCancelReply: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val activePublicTalker by remember(context) {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context).activePublicTalker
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
    val isTyping = typedText == messageText.text
    val mentionQuery = if (isTyping) mentionQueryAt(messageText) else null
    val currentMentionCandidates by rememberUpdatedState(mentionCandidates)
    // Rows can still be tapped while they close, so a tap goes by the text of that moment.
    val currentText by rememberUpdatedState(messageText)
    val mentionSuggestions = remember(mentionQuery) {
        mentionQuery?.let { filterMentionCandidates(currentMentionCandidates(), it.text) }.orEmpty()
    }
    val commandSuggestions = remember(isTyping, messageText.text, commandContext) {
        if (isTyping) suggestCommands(messageText.text, commandContext) else emptyList()
    }

    Column(
        // Soft Paper: no rule. The composer floats on its own card and the transcript fades out
        // under it, so the bar never reads as a separate strip.
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to colorScheme.background.copy(alpha = 0f),
                    0.4f to colorScheme.background.copy(alpha = BarBackgroundAlpha),
                    // Solid from behind the field down, so no line of an older message shows below it.
                    0.55f to colorScheme.background,
                    1f to colorScheme.background,
                )
            )
    ) {

        // Weighted, so the field below is measured first: with little room above the keyboard the
        // lists give way (they scroll) and the composer keeps its full height.
        Column(modifier = Modifier.weight(1f, fill = false)) {
            // Command suggestions box. Opens and closes like the mention picker below, rather than
            // popping in at full height and moving the whole conversation in one frame.
            var retainedCommandSuggestions by remember { mutableStateOf(emptyList<CommandSuggestion>()) }
            LaunchedEffect(commandSuggestions) {
                if (commandSuggestions.isNotEmpty()) {
                    retainedCommandSuggestions = commandSuggestions
                }
            }
            val commandPanelVisible = commandSuggestions.isNotEmpty()
            AnimatedVisibility(
                visible = commandPanelVisible,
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
                CommandSuggestionsBox(
                    suggestions = commandSuggestions.ifEmpty { retainedCommandSuggestions },
                    onSuggestionClick = { suggestion ->
                        if (currentText.text.startsWith("/")) {
                            val text = "${suggestion.command} "
                            type(TextFieldValue(text, TextRange(text.length)))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                )
            }
            // Retain the final populated list while the picker exits. Without this snapshot the panel
            // would empty and snap shut before its shrink/fade animation had a frame to run.
            var retainedMentionSuggestions by remember { mutableStateOf(emptyList<String>()) }
            LaunchedEffect(mentionSuggestions) {
                if (mentionSuggestions.isNotEmpty()) {
                    retainedMentionSuggestions = mentionSuggestions
                }
            }
            val mentionPickerVisible = mentionSuggestions.isNotEmpty()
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
                            mentionQueryAt(currentText)?.let {
                                type(completeMention(currentText, it, nickname))
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp)
                    )
                }
            }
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
        ComposerPanel(problem) { ComposerProblemCard(it) }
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
            showBridgeScopeToggle = showBridgeScopeToggle,
            bridgeNearbyOnly = bridgeNearbyOnly,
            onBridgeNearbyOnlyChange = onBridgeNearbyOnlyChange,
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            isPrivatePeerTalking = isPrivatePeerTalking,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Long enough to read the line and to reach for its button. */
private const val ProblemShownMs = 8_000L

/**
 * Opacity shared by both bars.
 *
 * Slight, so the conversation scrolling underneath stays faintly perceptible and the chrome reads
 * as sitting over the content rather than boxing it in — without ever costing legibility.
 */
private const val BarBackgroundAlpha = 0.88f
