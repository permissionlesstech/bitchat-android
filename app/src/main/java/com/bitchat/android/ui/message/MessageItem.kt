package com.bitchat.android.ui.message

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.chat.actionLineOf
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.spam.SpamVerdict
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.theme.BitchatFontFamily
import java.text.SimpleDateFormat
import com.bitchat.android.features.cashu.CashuTokenDecoder
import com.bitchat.android.model.PeerIdentity

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageItem(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    /** Whether this is the last message of its author's run (meta label sits under it). */
    endsRun: Boolean = true,
    /** See [PaperRowContext.handsOnTime]. */
    handsOnTime: Boolean = false,
    /** False in a chat with one person, where the header already says who writes. */
    namesSpeaker: Boolean = true,
    /** The quote at the top of a reply, or null for any other message. */
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    showSender: Boolean = true,
    /** Set when the spam filter's debug bypass let this message through; tints the row red. */
    spamVerdict: SpamVerdict? = null,
    reactions: List<MessageReaction> = emptyList(),
    onToggleReaction: ((String) -> Unit)? = null,
    topSpacing: Dp = 0.dp,
    onNicknameClick: ((String) -> Unit)? = null,
    onMessageLongPress: ((BitchatMessage) -> Unit)? = null,
    onCancelTransfer: ((BitchatMessage) -> Unit)? = null,
    onRetryFailed: ((BitchatMessage) -> Unit)? = null,
    onImageClick: ((String, List<String>, Int) -> Unit)? = null,
    imageGallery: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val timeFormatter = rememberMessageTimeFormatter()
    val spamModifier = if (spamVerdict != null) {
        Modifier
            .background(colorScheme.error.copy(alpha = 0.18f), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
    } else {
        Modifier
    }

    val latestToggleReaction by rememberUpdatedState(onToggleReaction)
    val latestRetry by rememberUpdatedState(onRetryFailed)
    val canRetry = onRetryFailed != null
    val latestMessage by rememberUpdatedState(message)
    val rowContext = remember(endsRun, handsOnTime, namesSpeaker, reactions, canRetry) {
        PaperRowContext(
            endsRun = endsRun,
            handsOnTime = handsOnTime,
            namesSpeaker = namesSpeaker,
            reactions = reactions,
            onToggleReaction = { emoji -> latestToggleReaction?.invoke(emoji) },
            onRetryFailed = if (canRetry) ({
                // The label can still be pressed while it fades out, which must not send it twice.
                if (latestMessage.deliveryStatus is DeliveryStatus.Failed) latestRetry?.invoke(latestMessage)
            }) else null,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topSpacing)
            .then(spamModifier),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        CompositionLocalProvider(LocalPaperRowContext provides rowContext) {
            MessageTextWithClickableNicknames(
                message = message,
                shownQuote = shownQuote,
                onQuoteClick = onQuoteClick,
                currentUserNickname = currentUserNickname,
                meshService = meshService,
                mentionPeerIdentities = mentionPeerIdentities,
                timeFormatter = timeFormatter,
                showSender = showSender,
                onNicknameClick = onNicknameClick,
                onMessageLongPress = onMessageLongPress,
                onCancelTransfer = onCancelTransfer,
                onImageClick = onImageClick,
                imageGallery = imageGallery,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Link previews removed; links are now highlighted inline and clickable within the message text

        if (spamVerdict != null) {
            Text(
                text = "spam filter would hide this: ${spamVerdict.debugLabel()}",
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                color = colorScheme.error,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

private fun SpamVerdict.debugLabel(): String = when (this) {
    SpamVerdict.ALLOWED -> "allowed"
    SpamVerdict.MESSAGE_RATE -> "too many messages"
    SpamVerdict.CHARACTER_RATE -> "too many characters"
    SpamVerdict.LINK_RATE -> "too many links"
    SpamVerdict.REPEATED_MESSAGE -> "repeated message"
    SpamVerdict.REPEATED_ACROSS_USERS -> "same text from other users"
    SpamVerdict.REPEATED_CHARACTERS -> "repeated characters"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageTextWithClickableNicknames(
    message: BitchatMessage,
    shownQuote: ShownQuote?,
    onQuoteClick: () -> Unit,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    timeFormatter: SimpleDateFormat,
    showSender: Boolean,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    imageGallery: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    if (message.type != BitchatMessageType.Message) {
        com.bitchat.android.ui.media.MediaMessageItem(
            message = message,
            myPeerID = meshService.myPeerID,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            onCancelTransfer = onCancelTransfer,
            onImageClick = onImageClick,
            galleryPaths = imageGallery,
            modifier = modifier
        )
        return
    }

    val cashuTokens = remember(message.content) {
        CashuTokenDecoder.extractTokens(message.content)
    }
    if (cashuTokens.isNotEmpty() && !message.isAppNotice) {
        CashuMessageContent(
            message = message,
            tokens = cashuTokens,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier
        )
        return
    }

    val line: @Composable (BitchatMessage, String) -> Unit = { shown, text ->
        PaperSystemLine(
            message = shown,
            text = text,
            timeFormatter = timeFormatter,
            onLongPress = onMessageLongPress?.let { { it(message) } },
            modifier = modifier,
        )
    }
    val bubble: @Composable (BitchatMessage) -> Unit = { shown ->
        TextMessageLayout(
            message = shown,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier,
        )
    }
    val actionLine = remember(message) { actionLineOf(message) }
    when {
        message.isAppNotice -> line(message, message.content)
        // An action that failed turns into a bubble, which is where a failure is shown and retried.
        actionLine != null -> PaperSwap(
            state = message,
            contentKey = { it.deliveryStatus is DeliveryStatus.Failed },
        ) { shown -> if (shown.deliveryStatus is DeliveryStatus.Failed) bubble(shown) else line(shown, actionLine) }
        else -> bubble(message)
    }
}
