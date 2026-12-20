package com.bitchat.android.ui.media

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modern chat-style file message display
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileMessageItem(
    packet: BitchatFilePacket,
    onFileClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPath: String? = null,
    /** Fraction sent so far while the file is going out; null once it is delivered. */
    sendProgress: Float? = null,
    /** False when drawn inside a message card that already provides the paper. */
    framed: Boolean = true,
    /** Forwarded long-press so file cards inside bubbles still open the reaction/action menu. */
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var showDialog by remember { mutableStateOf(false) }
    val fileName = packet.fileName
    val fileSize = packet.fileSize
    val mimeType = packet.mimeType
    var dialogPacket by remember(fileName, fileSize, contentPath) { mutableStateOf<BitchatFilePacket?>(null) }
    var loadFailed by remember(fileName, fileSize, contentPath) { mutableStateOf(false) }
    // The display packet is rebuilt every composition with a fresh empty byte array, so keying
    // this effect on `packet` would cancel the read on every chat update.
    LaunchedEffect(showDialog, contentPath, fileName, fileSize, mimeType) {
        if (!showDialog) {
            dialogPacket = null
            return@LaunchedEffect
        }
        loadFailed = false
        val inline = packet.content
        if (inline.isNotEmpty() || contentPath.isNullOrBlank()) {
            dialogPacket = BitchatFilePacket(fileName, fileSize, mimeType, inline)
            return@LaunchedEffect
        }
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                val file = File(contentPath)
                if (!file.isFile) null else file.readBytes()
            }.getOrNull()
        }
        if (bytes == null) {
            loadFailed = true
            dialogPacket = null
            showDialog = false
        } else {
            dialogPacket = BitchatFilePacket(fileName, fileSize, mimeType, bytes)
        }
    }

    val palette = LocalPaperPalette.current
    val bubble = LocalPaperBubbleStyle.current
    val content = bubble?.content ?: palette.ink
    val muted = bubble?.muted ?: palette.inkMuted
    val well = bubble?.well ?: palette.sunken
    val ext = remember(fileName, mimeType) { fileTypeLabel(fileName, mimeType) }
    val openLabel = stringResource(com.bitchat.android.R.string.cd_file)

    Column(
        modifier = (
            if (framed) {
                modifier
                    .widthIn(min = 220.dp, max = 300.dp)
                    .paperSurface(palette, PaperShapes.CardSmall, elevation = PaperElevation.Raised)
            } else {
                modifier.widthIn(min = 200.dp, max = 280.dp)
            }
            )
            // Inside the surface, so its shadow is not clipped. Eases the card shorter when
            // sending ends: the progress bar leaves, and the name gets back the cancel button's room.
            .animateContentSize(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = sendProgress == null || onLongClick != null,
                    onClickLabel = if (sendProgress == null) openLabel else null,
                    onClick = { if (sendProgress == null) showDialog = true },
                    onLongClick = onLongClick,
                )
                .padding(if (framed) 12.dp else 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // A folded sheet with the type stamped on it.
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 46.dp)
                    .background(well, RoundedCornerShape(topStart = 6.dp, topEnd = 14.dp, bottomStart = 6.dp, bottomEnd = 6.dp)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    text = ext,
                    style = PaperType.monoLabel,
                    color = fileTypeColor(ext, palette, onInk = bubble?.isInk == true, fallback = muted),
                    modifier = Modifier.padding(bottom = 7.dp),
                    maxLines = 1,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = packet.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (sendProgress != null) {
                        "${FileUtils.formatFileSize((fileSize * sendProgress).toLong())} / ${FileUtils.formatFileSize(fileSize)}"
                    } else {
                        FileUtils.formatFileSize(fileSize)
                    },
                    style = PaperType.monoValue,
                    color = muted,
                    maxLines = 1,
                )
            }
            trailing?.invoke()
        }
        if (sendProgress != null) {
            PaperProgressBar(
                fraction = sendProgress,
                color = if (bubble?.isInk == true) palette.onInk else palette.accentGreen,
                modifier = Modifier.padding(start = if (framed) 12.dp else 2.dp, end = if (framed) 12.dp else 2.dp, bottom = if (framed) 12.dp else 4.dp, top = 2.dp),
            )
        }
        if (loadFailed) {
            Text(
                text = stringResource(com.bitchat.android.R.string.file_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = palette.accentRed,
                modifier = Modifier.padding(horizontal = if (framed) 12.dp else 2.dp, vertical = 4.dp),
            )
        }
    }

    val loadedPacket = dialogPacket
    if (showDialog && loadedPacket == null && !loadFailed) {
        PaperAlertDialog(
            onDismissRequest = { showDialog = false },
            title = packet.fileName,
            confirm = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                onClick = { showDialog = false },
                style = PaperButtonStyle.Secondary,
            ),
        ) {
            PaperProgressBar(fraction = null)
        }
    }
    if (showDialog && loadedPacket != null) {
        FileViewerDialog(
            packet = loadedPacket,
            onDismiss = { showDialog = false },
            onSaveToDevice = { content, fileName ->
                // In a real implementation, this would save to Downloads
                // For now, just log that file was "saved"
                android.util.Log.d("FileSharing", "Would save file: $fileName")
            }
        )
    }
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
        "MP3", "WAV", "M4A", "OGG", "AUD" -> palette.accentGreen
        else -> fallback
    }
}
