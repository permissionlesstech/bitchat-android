package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import com.bitchat.android.ui.mediaShape
import com.bitchat.android.ui.bubbleShape
import com.bitchat.android.ui.bubbleColors
import com.bitchat.android.ui.LocalBubbleRun
import com.bitchat.android.ui.LocalBubbleContent
import com.bitchat.android.ui.BubbleMeta
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.formatMessageHeaderAnnotatedString
import com.bitchat.android.ui.formatTextMessageSender
import com.bitchat.android.ui.isFromSelf
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import java.text.SimpleDateFormat

/**
 * Shell for media messages (photos, voice notes, files) in `ChatUiMode.Bubbles`.
 *
 * Framed media (voice, files) sit in a bubble shaped and coloured like a text bubble at the same
 * place in its run, with the time in the bubble's bottom corner. [frameless] media (photos) are
 * the bubble themselves: clipped to the run shape with the time on a frosted pill over the
 * picture. The author's name heads the first bubble of someone else's run in group
 * conversations. The shell is long-clickable so a media bubble always opens the message actions,
 * even where the media consumes touches (player controls).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaBubbleShell(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    frameless: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = LocalBitchatPalette.current
    val haptic = LocalHapticFeedback.current
    val isSelf = message.isFromSelf(currentUserNickname, myPeerID)
    val run = LocalBubbleRun.current
    val colors = bubbleColors(isSelf)
    val showName = showSender && !isSelf && run.showAuthor

    val senderLabel: @Composable () -> Unit = {
        val senderText = remember(message, currentUserNickname, myPeerID, palette) {
            formatTextMessageSender(
                message = message,
                currentUserNickname = currentUserNickname,
                myPeerID = myPeerID,
                palette = palette,
                atPrefix = false,
            )
        }
        AnnotatedClickableText(
            text = senderText,
            annotationTags = listOf("nickname_click"),
            onAnnotationClick = { tag, item ->
                if (tag == "nickname_click" && onNicknameClick != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNicknameClick.invoke(item)
                    true
                } else {
                    false
                }
            },
            onLongPress = { onLongPress?.invoke() },
            fontFamily = BitchatFontFamily,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MessageSenderTextStyle,
        )
    }
    val longPress = Modifier.combinedClickable(
        enabled = onLongPress != null,
        onClick = {},
        onLongClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onLongPress?.invoke()
        },
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start,
    ) {
        if (frameless) {
            if (showName) {
                Box(Modifier.padding(start = ChatVisualTokens.BubblePaddingHorizontal, bottom = 3.dp)) {
                    senderLabel()
                }
            }
            Box(modifier = Modifier.clip(mediaShape(isSelf, run)).then(longPress)) {
                content()
                BubbleMeta(
                    message = message,
                    isSelf = isSelf,
                    timeFormatter = timeFormatter,
                    overMedia = true,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                )
            }
            return@Column
        }

        Box(
            modifier = Modifier
                .clip(bubbleShape(isSelf, run))
                .background(colors.container)
                .then(longPress)
                .padding(
                    start = ChatVisualTokens.BubblePaddingHorizontal - 4.dp,
                    end = ChatVisualTokens.BubblePaddingHorizontal,
                    top = ChatVisualTokens.BubblePaddingVertical + 1.dp,
                    bottom = ChatVisualTokens.BubblePaddingVertical,
                )
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (showName) {
                    Box(Modifier.padding(start = 4.dp, bottom = 2.dp)) { senderLabel() }
                }
                CompositionLocalProvider(LocalBubbleContent provides colors) {
                    content()
                }
                BubbleMeta(
                    message = message,
                    isSelf = isSelf,
                    timeFormatter = timeFormatter,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

/**
 * Frame shared by all media messages: the tinted shell in bubble mode, or the flat header line
 * with the media below it in Matrix mode.
 */
@Composable
internal fun MediaMessageLayout(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    colorScheme: ColorScheme,
    timeFormatter: SimpleDateFormat,
    showSender: Boolean,
    bubbles: Boolean,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    frameless: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (bubbles) {
        MediaBubbleShell(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = myPeerID,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier,
            frameless = frameless,
            content = content,
        )
        return
    }

    val palette = LocalBitchatPalette.current
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        // Nickname and timestamp, styled like the header of a text message
        val headerText = formatMessageHeaderAnnotatedString(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = myPeerID,
            palette = palette,
            contentColor = colorScheme.onSurface,
            timeFormatter = timeFormatter,
            includeSender = showSender
        )
        AnnotatedClickableText(
            text = headerText,
            annotationTags = listOf("nickname_click"),
            onAnnotationClick = { tag, item ->
                if (tag == "nickname_click" && onNicknameClick != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNicknameClick.invoke(item)
                    true
                } else {
                    false
                }
            },
            onLongPress = { onMessageLongPress?.invoke(message) },
            fontFamily = BitchatFontFamily,
            color = colorScheme.onSurface,
        )
        content()
    }
}
