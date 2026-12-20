package com.bitchat.android.ui.media

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.LocalBitchatPalette
import java.io.File
import java.text.SimpleDateFormat

/**
 * A file message in the Soft Paper transcript: a document row inside the speaker's card, with a
 * thin progress rule while it is going out and a cancel button for the sender.
 */
@Composable
fun PaperFileMessage(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val path = message.content.trim()
    // Name and size only: the bytes are read when the viewer opens, not during a scroll.
    val packet = remember(path) {
        runCatching {
            val file = File(path)
            if (file.isFile) {
                BitchatFilePacket(
                    fileName = file.name,
                    fileSize = file.length(),
                    mimeType = FileUtils.getMimeTypeFromExtension(file.name),
                    content = ByteArray(0),
                )
            } else {
                null
            }
        }.getOrNull()
    }
    val status = message.deliveryStatus
    val sendProgress = (status as? DeliveryStatus.PartiallyDelivered)
        ?.takeIf { it.total > 0 && it.reached < it.total }
        ?.let { it.reached.toFloat() / it.total }
    val showCancel = message.sender == currentUserNickname && status is DeliveryStatus.PartiallyDelivered

    MediaBubbleShell(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = { onMessageLongPress?.invoke(message) },
        modifier = modifier,
        contentPadding = PaddingValues(10.dp),
    ) {
        if (packet == null) {
            Text(
                text = stringResource(R.string.file_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPaperBubbleStyle.current?.muted ?: LocalBitchatPalette.current.inkMuted,
            )
        } else {
            val bubble = LocalPaperBubbleStyle.current
            val palette = LocalBitchatPalette.current
            FileMessageItem(
                packet = packet,
                contentPath = path,
                onFileClick = {},
                sendProgress = sendProgress,
                framed = false,
                trailing = if (showCancel) {
                    {
                        PaperIconButton(
                            icon = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.cd_cancel),
                            onClick = { onCancelTransfer?.invoke(message) },
                            size = 30.dp,
                            iconSize = 15.dp,
                            elevated = false,
                            filled = true,
                            container = bubble?.well ?: palette.sunken,
                            tint = bubble?.content ?: palette.ink,
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}
