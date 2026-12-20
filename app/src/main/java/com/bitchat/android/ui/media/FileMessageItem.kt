package com.bitchat.android.ui.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modern chat-style file message display
 */
@Composable
fun FileMessageItem(
    packet: BitchatFilePacket,
    onFileClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPath: String? = null,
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

    // In a bubble the card is the bubble's content; elsewhere it carries its own surface.
    val bubble = com.bitchat.android.ui.LocalBubbleContent.current
    val palette = com.bitchat.android.ui.theme.LocalBitchatPalette.current
    val ownBubble = bubble != null && bubble.container == palette.bubbleOwn
    val textColor = bubble?.content ?: MaterialTheme.colorScheme.onSurface
    val mutedColor = bubble?.muted ?: MaterialTheme.colorScheme.onSurfaceVariant
    val (typeLabel, typeColor) = fileTypeBadge(packet.mimeType, packet.fileName)
    Column(modifier = modifier.widthIn(min = 200.dp, max = 280.dp)) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .then(
                    if (bubble == null) {
                        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    } else {
                        Modifier
                    }
                )
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { showDialog = true }
                .padding(if (bubble == null) 10.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Type tile: the format's colour, or a dark tile on a green own bubble.
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (ownBubble) textColor.copy(alpha = 0.14f) else typeColor.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Description,
                    contentDescription = stringResource(com.bitchat.android.R.string.cd_file),
                    tint = if (ownBubble) textColor else typeColor,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = packet.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${FileUtils.formatFileSize(packet.fileSize)} · $typeLabel",
                    style = com.bitchat.android.ui.theme.ChatVisualTokens.MetaStyle,
                    color = mutedColor,
                )
            }
        }

        if (loadFailed) {
            Text(
                text = stringResource(com.bitchat.android.R.string.file_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
            )
        }
    }

    val loadedPacket = dialogPacket
    if (showDialog && loadedPacket == null && !loadFailed) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        )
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

/** Short type label and its colour, from the MIME type with the extension as fallback. */
private fun fileTypeBadge(mimeType: String, fileName: String): Pair<String, Color> {
    val ext = fileName.substringAfterLast(".", "").lowercase()
    return when {
        mimeType.startsWith("application/pdf") || ext == "pdf" -> "PDF" to Color(0xFFFF6B5E)
        mimeType.startsWith("image/") -> "IMG" to Color(0xFFBF8CFF)
        mimeType.startsWith("audio/") -> "AUDIO" to Color(0xFFFF9F0A)
        mimeType.startsWith("video/") -> "VIDEO" to Color(0xFF5AC8FA)
        ext in setOf("doc", "docx", "odt", "rtf") || mimeType.contains("document") -> "DOC" to Color(0xFF5AC8FA)
        ext in setOf("xls", "xlsx", "csv", "ods") -> "SHEET" to Color(0xFF32D74B)
        ext in setOf("zip", "rar", "7z", "gz", "tar") || mimeType.contains("zip") -> "ZIP" to Color(0xFFD4A373)
        mimeType.startsWith("text/") || ext in setOf("txt", "json", "xml", "md") -> "TEXT" to Color(0xFF64D2FF)
        else -> (ext.uppercase().take(5).ifBlank { "FILE" }) to Color(0xFF8F9A93)
    }
}
