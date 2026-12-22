package com.bitchat.android.ui.media

import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.LocalPaperPalette
import java.io.File
import java.text.SimpleDateFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface FileHeaderState {
    data object Loading : FileHeaderState
    data object Missing : FileHeaderState
    data class Ready(val packet: BitchatFilePacket) : FileHeaderState
}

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
    val haptic = LocalHapticFeedback.current
    // Read file metadata off the main thread; the bytes themselves load only when the viewer opens.
    val headerState by produceState<FileHeaderState>(initialValue = FileHeaderState.Loading, key1 = path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = File(path)
                if (file.isFile) {
                    FileHeaderState.Ready(
                        BitchatFilePacket(
                            fileName = file.name,
                            fileSize = file.length(),
                            mimeType = FileUtils.getMimeTypeFromExtension(file.name),
                            content = ByteArray(0),
                        )
                    )
                } else {
                    FileHeaderState.Missing
                }
            }.getOrDefault(FileHeaderState.Missing)
        }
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
        if (headerState == FileHeaderState.Missing) {
            Text(
                text = stringResource(R.string.file_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPaperBubbleStyle.current?.muted ?: LocalPaperPalette.current.inkMuted,
            )
        } else {
            val bubble = LocalPaperBubbleStyle.current
            val palette = LocalPaperPalette.current
            val packet = (headerState as? FileHeaderState.Ready)?.packet ?: remember(path) {
                val name = File(path).name.ifBlank { path }
                BitchatFilePacket(
                    fileName = name,
                    fileSize = 0L,
                    mimeType = FileUtils.getMimeTypeFromExtension(name),
                    content = ByteArray(0),
                )
            }
            // The same card before and after the file's details are read, so what was opened from
            // it in the meantime stays open.
            FileMessageItem(
                packet = packet,
                contentPath = path,
                onFileClick = {},
                sendProgress = sendProgress,
                framed = false,
                onLongClick = onMessageLongPress?.let {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        it(message)
                    }
                },
                trailing = if (showCancel) {
                    {
                        PaperIconButton(
                            icon = PaperIcons.Close,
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
