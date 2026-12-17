package com.bitchat.android.ui.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.foundation.clickable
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

    Column(modifier = modifier.fillMaxWidth(0.8f)) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showDialog = true },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // File icon
            Icon(
                imageVector = Icons.Filled.Description,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_file),
                tint = getFileIconColor(packet.fileName),
                modifier = Modifier.size(32.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // File name
                    Text(
                        text = packet.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                // File details
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = FileUtils.formatFileSize(packet.fileSize),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // File type indicator
                    FileTypeBadge(mimeType = packet.mimeType)
                }
            }
        }
    }

    if (loadFailed) {
        Text(
            text = stringResource(com.bitchat.android.R.string.file_unavailable),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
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

/**
 * Small badge showing file type
 */
@Composable
private fun FileTypeBadge(mimeType: String) {
    val (text, color) = when {
        mimeType.startsWith("application/pdf") -> "PDF" to Color(0xFFDC2626)
        mimeType.startsWith("text/") -> "TXT" to Color(0xFF059669)
        mimeType.startsWith("image/") -> "IMG" to Color(0xFF7C3AED)
        mimeType.startsWith("audio/") -> "AUD" to Color(0xFFEA580C)
        mimeType.startsWith("video/") -> "VID" to Color(0xFF2563EB)
        mimeType.contains("document") -> "DOC" to Color(0xFF1D4ED8)
        mimeType.contains("zip") || mimeType.contains("rar") -> "ZIP" to Color(0xFF7C2D12)
        else -> "FILE" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
    )
}

/**
 * Get appropriate icon color based on file extension
 */
private fun getFileIconColor(fileName: String): Color {
    val extension = fileName.substringAfterLast(".", "").lowercase()
    return when (extension) {
        "pdf" -> Color(0xFFDC2626) // Red
        "doc", "docx" -> Color(0xFF1D4ED8) // Blue
        "xls", "xlsx" -> Color(0xFF059669) // Green
        "ppt", "pptx" -> Color(0xFFEA580C) // Orange
        "txt", "json", "xml" -> Color(0xFF7C3AED) // Purple
        "jpg", "png", "gif", "webp" -> Color(0xFF2563EB) // Blue
        "mp3", "wav", "m4a" -> Color(0xFFEA580C) // Orange
        "mp4", "avi", "mov" -> Color(0xFFDC2626) // Red
        "zip", "rar", "7z" -> Color(0xFF7C2D12) // Brown
        else -> Color(0xFF6B7280) // Gray
    }
}
