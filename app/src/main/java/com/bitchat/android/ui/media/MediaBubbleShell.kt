package com.bitchat.android.ui.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.PaperMessageFrame
import com.bitchat.android.ui.theme.ChatVisualTokens
import java.text.SimpleDateFormat

/**
 * Shell for media messages: the same [PaperMessageFrame] as text, so the name line,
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
