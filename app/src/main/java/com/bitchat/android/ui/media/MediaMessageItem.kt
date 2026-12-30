package com.bitchat.android.ui.media

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.ui.message.PaperMessageFrame
import com.bitchat.android.ui.theme.BitchatMotion
import java.text.SimpleDateFormat

/**
 * A photo, video, voice note or file, in the same [PaperMessageFrame] as text, so the name line, run
 * shape, reactions and the mono time label match.
 *
 * One card for all of them, and for received media before and after it is downloaded: the card stays
 * and grows into what was loaded, instead of being replaced by one of another size.
 */
@Composable
internal fun MediaMessageItem(
    message: BitchatMessage,
    myPeerID: String,
    timeFormatter: SimpleDateFormat,
    showSender: Boolean,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    galleryPaths: List<String>,
    modifier: Modifier = Modifier,
) {
    val isRemote = remember(message.type, message.content) { message.remoteMedia != null }
    val onLongPress: (() -> Unit)? = onMessageLongPress?.let { { it(message) } }
    val onCancelSend: (() -> Unit)? =
        if (message.canCancelSend(myPeerID)) ({ onCancelTransfer?.invoke(message) }) else null
    PaperMessageFrame(
        message = message,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
    ) {
        AnimatedContent(
            targetState = isRemote,
            transitionSpec = {
                fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith
                    fadeOut(tween(BitchatMotion.QUICK_MS)) using
                    SizeTransform { _, _ -> tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing) }
            },
            label = "mediaLoaded",
        ) { showsRemote ->
            when {
                showsRemote -> RemoteMediaContent(message, onLongPress)
                message.type == BitchatMessageType.Image ->
                    ImageMessageContent(message, galleryPaths, onImageClick, onCancelSend, onLongPress)
                message.type == BitchatMessageType.Video ->
                    VideoMessageContent(message, myPeerID, onCancelSend, onLongPress)
                message.type == BitchatMessageType.Audio ->
                    AudioMessageContent(message, onCancelSend, onLongPress)
                else -> FileMessageContent(message, onCancelSend, onLongPress)
            }
        }
    }
}
