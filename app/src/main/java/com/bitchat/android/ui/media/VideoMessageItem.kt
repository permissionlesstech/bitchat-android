package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.video.LiveVideoStreamInfo
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.text.SimpleDateFormat

/** Proportions assumed until the stream or the file says otherwise: the camera's own 3:4. */
private const val DEFAULT_ASPECT = 3f / 4f

/** The picture's corners follow those of the card it is matted in, as a photo's do. */
private val PictureShape = RoundedCornerShape(17.dp)

/**
 * Chat row for a video message. While the sender is live it shows the decoded stream with a
 * LIVE badge and opens the full-screen live viewer; afterwards it is an ordinary video with a
 * poster frame, play button and duration that opens the full-screen player.
 */
@Composable
fun VideoMessageItem(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true
) {
    val context = LocalContext.current
    val live by remember(context) { LiveVideoManager.getInstance(context) }.live.collectAsState()
    val stream = live[message.id]
    var showViewer by rememberSaveable(message.id) { mutableStateOf(false) }

    MediaBubbleShell(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = meshService.myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = { onMessageLongPress?.invoke(message) },
        modifier = modifier,
        contentPadding = PaddingValues(5.dp),
    ) {
        val open = { showViewer = true }
        val longPress = { onMessageLongPress?.invoke(message); Unit }
        if (stream != null) {
            LiveVideoCard(message.id, stream, onOpen = open, onLongPress = longPress)
        } else {
            VideoCard(message, currentUserNickname, onOpen = open, onLongPress = longPress, onCancelTransfer = onCancelTransfer)
        }
    }

    if (showViewer) {
        VideoViewer(
            messageID = message.id,
            path = message.content.trim(),
            senderNickname = message.sender,
            onClose = { showViewer = false }
        )
    }
}

/**
 * Chooses the live viewer while the stream is live. A stream that ends while watched stays on
 * an "ended" card offering the replay, rather than cutting away mid-sentence.
 */
@Composable
fun VideoViewer(messageID: String, path: String, senderNickname: String, onClose: () -> Unit) {
    val isLive = isLiveVideo(messageID)
    val openedLive = remember { isLive }
    var replayRequested by remember { mutableStateOf(false) }
    if (isLive || (openedLive && !replayRequested)) {
        FullScreenLiveVideoViewer(
            messageID = messageID,
            senderNickname = senderNickname,
            ended = !isLive,
            onReplay = { replayRequested = true },
            onClose = onClose
        )
    } else {
        FullScreenVideoPlayer(path = path, title = senderNickname, onClose = onClose)
    }
}

/** Whether the video of this message is still being streamed to us. */
@Composable
internal fun isLiveVideo(messageID: String): Boolean {
    val context = LocalContext.current
    val live by remember(context) { LiveVideoManager.getInstance(context) }.live.collectAsState()
    return messageID in live
}

/** One frame for every state of a video, sized by the picture's proportions alone. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PictureFrame(
    width: Int,
    height: Int,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val aspect = (width.toFloat() / height).takeIf { it.isFinite() && it > 0f } ?: DEFAULT_ASPECT
    Box(
        modifier = Modifier
            .widthIn(max = 264.dp)
            .heightIn(max = 360.dp)
            .aspectRatio(aspect)
            .clip(PictureShape)
            .background(LocalPaperPalette.current.sunken)
            .combinedClickable(onClick = onOpen, onLongClick = onLongPress),
        content = content
    )
}

@Composable
private fun LiveVideoCard(messageID: String, stream: LiveVideoStreamInfo, onOpen: () -> Unit, onLongPress: () -> Unit) {
    PictureFrame(stream.width, stream.height, onOpen, onLongPress) {
        LiveVideoFrameView(messageID = messageID, modifier = Modifier.matchParentSize())
        LiveBadge(
            startedAtMs = stream.startedAtMs,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
        )
        PicturePill(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
        ) { SignalBars(stream) }
        if (stream.reconnecting || stream.frozen) {
            PicturePill(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(8.dp)
            ) {
                Text(
                    text = stringResource(if (stream.reconnecting) R.string.video_reconnecting else R.string.video_weak_signal),
                    style = MaterialTheme.typography.labelMedium,
                    color = ViewerContent
                )
            }
        }
    }
}

@Composable
private fun VideoCard(
    message: BitchatMessage,
    currentUserNickname: String,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onCancelTransfer: ((BitchatMessage) -> Unit)?
) {
    val palette = LocalPaperPalette.current
    val preview = rememberVideoPreview(message.content.trim())
    val sending = (message.deliveryStatus as? DeliveryStatus.PartiallyDelivered)
        ?.takeIf { message.sender == currentUserNickname }
    val progress = sending?.let { if (it.total > 0) it.reached.toFloat() / it.total else 0f }
    PictureFrame(preview?.width ?: 0, preview?.height ?: 0, onOpen, onLongPress) {
        val thumbnail = preview?.thumbnail
        if (thumbnail != null) {
            Image(
                bitmap = remember(thumbnail) { thumbnail.asImageBitmap() },
                contentDescription = stringResource(R.string.cd_video),
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(48.dp)
                .background(palette.ink.copy(alpha = 0.82f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.cd_play_video),
                tint = palette.onInk,
                modifier = Modifier.size(26.dp)
            )
        }
        if (progress != null && progress < 1f) {
            PaperProgressBar(
                fraction = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(10.dp),
                // On the picture, not on the page: white in both themes.
                color = ViewerContent,
                trackColor = ViewerContent.copy(alpha = 0.3f)
            )
        } else if (preview != null && preview.durationMs > 0) {
            PicturePill(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
            ) {
                Text(text = formatVideoDuration(preview.durationMs), style = PaperType.monoLabel, color = ViewerContent)
            }
        }
        if (sending != null) {
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_cancel),
                onClick = { onCancelTransfer?.invoke(message) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                size = 30.dp,
                iconSize = 15.dp,
                filled = true,
                container = palette.ink.copy(alpha = 0.82f),
                tint = palette.onInk
            )
        }
    }
}
