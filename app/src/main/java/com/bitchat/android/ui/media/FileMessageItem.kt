package com.bitchat.android.ui.media

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.ui.message.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatMessage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Text and progress stay clear of the card's round corners. */
private val FileCardPadding = 12.dp

private val LeadingSlotSize = 30.dp

/**
 * A document in its message card: its type, name and size. While it is going out, the button that
 * stops it takes the place of the type's icon and a thin progress rule lies along the lower edge.
 */
@Composable
internal fun FileMessageContent(
    message: BitchatMessage,
    onCancelSend: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    val path = message.content.trim()
    // Looked up off the main thread; null until then.
    val stored by produceState<StoredFile?>(initialValue = null, key1 = path) {
        value = withContext(Dispatchers.IO) {
            val file = File(path)
            StoredFile(isThere = file.isFile, sizeBytes = file.length())
        }
    }
    val file = stored
    if (file == null) {
        // Every row that scrolls in passes through here, and must not then fade into what it is.
        FileCard(message, path, sizeBytes = null, onCancelSend, onLongPress)
        return
    }
    PaperSwap(!file.isThere) { isGone ->
        if (isGone) {
            Text(
                text = stringResource(R.string.file_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPaperBubbleStyle.current?.muted ?: LocalPaperPalette.current.inkMuted,
                modifier = Modifier.padding(10.dp),
            )
        } else {
            // A file that is gone has no size to tell while its card fades out.
            FileCard(message, path, file.takeIf { it.isThere }?.sizeBytes, onCancelSend, onLongPress)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileCard(
    message: BitchatMessage,
    path: String,
    sizeBytes: Long?,
    onCancelSend: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    val bubble = LocalPaperBubbleStyle.current
    val content = bubble?.content ?: palette.ink
    val muted = bubble?.muted ?: palette.inkMuted
    val name = remember(path) { File(path).name.ifBlank { path } }
    val type = remember(name) { fileTypeLabel(name, FileUtils.getMimeTypeFromExtension(name)) }
    val sendProgress = message.sendProgress
    val sending = rememberSendProgress(sendProgress)
    Box(Modifier.widthIn(min = 224.dp, max = 304.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = sendProgress == null || onLongPress != null,
                    onClickLabel = if (sendProgress == null) stringResource(R.string.action_open) else null,
                    onClick = { if (sendProgress == null) openStoredFile(context, path) },
                    onLongClick = onLongPress,
                )
                .padding(FileCardPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Crossfade(
                targetState = onCancelSend != null,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                modifier = Modifier.size(LeadingSlotSize),
                label = "fileLeading",
            ) { showsCancel ->
                if (showsCancel) {
                    PaperIconButton(
                        icon = PaperIcons.Close,
                        contentDescription = stringResource(R.string.cd_cancel),
                        onClick = { onCancelSend?.invoke() },
                        size = LeadingSlotSize,
                        iconSize = 15.dp,
                        filled = true,
                        container = bubble?.well ?: palette.sunken,
                        tint = content,
                        // Presses just outside still count; asking for that room would grow the card.
                        enforceMinTouchTarget = false,
                    )
                } else {
                    PaperHeroIcon(
                        icon = PaperIcons.File,
                        tint = fileTypeColor(type, palette, onInk = bubble?.isInk == true, fallback = muted),
                        size = LeadingSlotSize,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = fileDetails(type, sizeBytes, sendProgress),
                    style = PaperType.monoValue,
                    color = muted,
                    maxLines = 1,
                )
            }
        }
        if (sending.isShown) {
            PaperProgressBar(
                fraction = sending.fraction,
                // On your own solid bubble the track has to come from the bubble, or the bar looks full.
                color = content,
                trackColor = bubble?.faint?.copy(alpha = 0.35f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = FileCardPadding + 2.dp, vertical = 5.dp)
                    .graphicsLayer { alpha = sending.presence },
            )
        }
    }
}

private data class StoredFile(val isThere: Boolean, val sizeBytes: Long)

private fun fileDetails(type: String, sizeBytes: Long?, sendProgress: Float?): String = when {
    sizeBytes == null -> type
    sendProgress != null ->
        "${FileUtils.formatFileSize((sizeBytes * sendProgress).toLong())} / ${FileUtils.formatFileSize(sizeBytes)}"
    else -> "$type · ${FileUtils.formatFileSize(sizeBytes)}"
}

/** Short uppercase type stamp: the extension when it is short, else a MIME family. */
internal fun fileTypeLabel(fileName: String, mimeType: String): String {
    val extension = fileName.substringAfterLast('.', "").takeIf { it.length in 1..4 && it != fileName }
    if (extension != null) return extension.uppercase()
    return when {
        mimeType.startsWith("application/pdf") -> "PDF"
        mimeType.startsWith("text/") -> "TXT"
        mimeType.startsWith("image/") -> "IMG"
        mimeType.startsWith("audio/") -> "AUD"
        mimeType.startsWith("video/") -> "VID"
        mimeType.contains("zip") -> "ZIP"
        else -> "FILE"
    }
}

/** Colour carries meaning only for the families people scan for; on solid ink cards stay high-contrast. */
private fun fileTypeColor(
    label: String,
    palette: PaperPalette,
    onInk: Boolean = false,
    fallback: Color = palette.inkMuted,
): Color = if (onInk) {
    fallback
} else {
    when (label) {
        "PDF", "MP4", "MOV", "VID" -> palette.accentRed
        "ZIP", "RAR", "7Z", "APK" -> palette.accentOrange
        "JPG", "JPEG", "PNG", "GIF", "WEBP", "IMG" -> palette.accentPurple
        "MP3", "WAV", "M4A", "OGG", "AUD" -> palette.link
        else -> fallback
    }
}
