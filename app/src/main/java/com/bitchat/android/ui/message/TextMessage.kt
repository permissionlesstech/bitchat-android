package com.bitchat.android.ui.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.composer.CashuPaymentChip
import com.bitchat.android.ui.replies.QuotedMessagePreview
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.replies.quoteAccentColor
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import java.text.SimpleDateFormat
import com.bitchat.android.model.PeerIdentity

@Composable
internal fun TextMessageLayout(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    bodyContent: String = shownQuote?.quote?.body ?: message.content,
) {
    val myPeerId = meshService.myPeerID
    val displayMessage = remember(message, bodyContent) {
        if (bodyContent == message.content) message else message.copy(content = bodyContent)
    }
    val isSelf = message.isFromSelf(myPeerId)
    val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
        {
            val quoted = shown.quoted
            QuotedMessagePreview(
                quote = shown.quote,
                accent = quoteAccentColor(
                    quoted = quoted,
                    // Of a message that is not here, only the name in the quote is known.
                    isOwn = quoted?.isFromSelf(myPeerId)
                        ?: shown.quote.quotedSender.equals(currentUserNickname, ignoreCase = true)
                ),
                onClick = onQuoteClick,
                onLongPress = { onMessageLongPress?.invoke(message) },
            )
        }
    }

    PaperTextMessage(
        message = message,
        displayMessage = displayMessage,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerId,
        mentionPeerIdentities = mentionPeerIdentities,
        quoteBlock = quoteBlock,
        isSelf = isSelf,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = { onMessageLongPress?.invoke(message) },
        modifier = modifier,
    )
}

/**
 * Soft Paper rendering of a text message: sans body on a white card (ink for the user's own),
 * no timestamp inside the card. Time and delivery state sit under the run in
 * [PaperMessageMeta], so short messages stay short.
 */
@Composable
private fun PaperTextMessage(
    message: BitchatMessage,
    displayMessage: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    quoteBlock: (@Composable () -> Unit)?,
    isSelf: Boolean,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    // A few emoji alone need no card. A reply keeps it for its quote, a failed send for its frame.
    val emojiSize = remember(displayMessage.content) { emojiOnlySize(displayMessage.content) }
    val isBareEmoji = emojiSize != null && quoteBlock == null &&
        message.deliveryStatus !is DeliveryStatus.Failed
    // Matches PaperMessageFrame: a failed send sits on a plain card, so its text uses card colours.
    // So do bare emoji, which lie on the paper: some are drawn in the colour of the text.
    val onInk = isSelf && !isBareEmoji && message.deliveryStatus !is DeliveryStatus.Failed
    val style = remember(palette, onInk) { paperBubbleStyle(palette, onInk) }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val bodyText = remember(displayMessage, currentUserNickname, palette, style, mentionPeerIdentities) {
        formatTextMessageBody(
            message = displayMessage,
            currentUserNickname = currentUserNickname,
            palette = palette,
            contentColor = style.content,
            linkColor = style.link,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
            onInk = style.isInk,
        )
    }
    val hasBody = bodyText.isNotBlank()
    PaperMessageFrame(
        message = message,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
        card = (hasBody || quoteBlock != null) && !isBareEmoji,
        below = below,
    ) {
        // A payment with no words has no card: an empty padded column would push its ticket down.
        if (hasBody || quoteBlock != null) Column(
            modifier = if (isBareEmoji) {
                Modifier.padding(horizontal = 4.dp)
            } else {
                Modifier.padding(
                    horizontal = ChatVisualTokens.BubblePaddingHorizontal,
                    vertical = ChatVisualTokens.BubblePaddingVertical,
                )
            },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            quoteBlock?.invoke()
            if (hasBody) {
                AnnotatedClickableText(
                    text = bodyText,
                    annotationTags = listOf("geohash_click", "url_click"),
                    onAnnotationClick = { tag, item ->
                        when (tag) {
                            "geohash_click" -> {
                                navigateToGeohash(context, item)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                true
                            }

                            "url_click" -> {
                                openMessageUrl(context, item)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                true
                            }

                            else -> false
                        }
                    },
                    // The words take the press before the card around them does.
                    onLongPress = onLongPress,
                    softWrap = true,
                    overflow = TextOverflow.Visible,
                    // Each message reads in the direction of its own language, not the app's.
                    style = MessageBodyTextStyle.copy(
                        color = style.content,
                        textDirection = TextDirection.Content,
                    ).let { if (emojiSize == null) it else it.copy(fontSize = emojiSize, lineHeight = emojiSize * 1.25f) },
                )
            }
        }
    }
}

@Composable
internal fun CashuMessageContent(
    message: BitchatMessage,
    tokens: List<String>,
    shownQuote: ShownQuote?,
    onQuoteClick: () -> Unit,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    timeFormatter: SimpleDateFormat,
    showSender: Boolean = true,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val remainingText = tokens.fold(shownQuote?.quote?.body ?: message.content) { text, token ->
        text.replace("cashu://$token", "", ignoreCase = true)
            .replace("cashu:$token", "", ignoreCase = true)
            .replace(token, "")
    }.trim()
    val myPeerId = meshService.myPeerID
    val isSelf = message.isFromSelf(myPeerId)
    val displayMessage = remember(message, remainingText) { message.copy(content = remainingText) }
    val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
        {
            val quoted = shown.quoted
            QuotedMessagePreview(
                quote = shown.quote,
                accent = quoteAccentColor(
                    quoted = quoted,
                    // Of a message that is not here, only the name in the quote is known.
                    isOwn = quoted?.isFromSelf(myPeerId)
                        ?: shown.quote.quotedSender.equals(currentUserNickname, ignoreCase = true)
                ),
                onClick = onQuoteClick,
                onLongPress = { onMessageLongPress?.invoke(message) },
            )
        }
    }
    PaperTextMessage(
        message = message,
        displayMessage = displayMessage,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerId,
        mentionPeerIdentities = mentionPeerIdentities,
        quoteBlock = quoteBlock,
        isSelf = isSelf,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = { onMessageLongPress?.invoke(message) },
        modifier = modifier,
        below = {
            tokens.forEach { token ->
                CashuPaymentChip(token, modifier = Modifier.padding(top = 6.dp))
            }
        },
    )
}
