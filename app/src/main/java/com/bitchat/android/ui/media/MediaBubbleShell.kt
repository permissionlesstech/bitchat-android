package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.PaperMessageFrame
import com.bitchat.android.ui.formatMessageHeaderAnnotatedString
import com.bitchat.android.ui.formatTextMessageMetadata
import com.bitchat.android.ui.formatTextMessageSender
import com.bitchat.android.ui.isFromSelf
import com.bitchat.android.ui.peerIdentityForMessage
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import com.bitchat.android.ui.theme.colorForPeer
import java.text.SimpleDateFormat

/**
 * Soft Paper shell for media messages: the same [PaperMessageFrame] as text, so the name line,
 * run shape, reactions and the mono time label match. [contentPadding] is the inset between the
 * card edge and the media; photos use a thin mat, players a full text inset.
 */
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
    contentPadding: PaddingValues = PaddingValues(
        horizontal = ChatVisualTokens.BubblePaddingHorizontal - 3.dp,
        vertical = ChatVisualTokens.BubblePaddingVertical,
    ),
    content: @Composable () -> Unit,
) {
    PaperMessageFrame(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
    ) {
        Box(Modifier.padding(contentPadding)) { content() }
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
    bubblePadding: PaddingValues? = null,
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
            contentPadding = bubblePadding ?: PaddingValues(
                horizontal = ChatVisualTokens.BubblePaddingHorizontal - 3.dp,
                vertical = ChatVisualTokens.BubblePaddingVertical,
            ),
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
