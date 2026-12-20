package com.bitchat.android.ui.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.launch
import java.io.File

/**
 * Dialog for a received file: a file-type tile, the name, size and type, and the actions.
 */
@Composable
fun FileViewerDialog(
    packet: BitchatFilePacket,
    onDismiss: () -> Unit,
    onSaveToDevice: (ByteArray, String) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val (typeIcon, typeColor) = fileTypeVisual(packet.mimeType)

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraLarge)
                .background(palette.card)
                .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            IconTile(
                icon = typeIcon,
                color = typeColor,
                size = 60.dp,
                iconTint = if (typeColor == colors.primary) colors.onPrimary else Color.White
            )

            Spacer(Modifier.height(16.dp))

            // The shipped strings carry a leading emoji; the tile above replaces it.
            Text(
                text = stringResource(R.string.file_viewer_title),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = packet.fileName,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${FileUtils.formatFileSize(packet.fileSize)} \u00B7 ${packet.mimeType}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = BitchatMonoFontFamily,
                color = palette.textTertiary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(Modifier.height(24.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BitchatPrimaryButton(
                    text = stringResource(R.string.file_viewer_open_save),
                    onClick = {
                        coroutineScope.launch {
                            // Try to save to Downloads first
                            try {
                                onSaveToDevice(packet.content, packet.fileName)
                                onDismiss()
                            } catch (e: Exception) {
                                // If save fails, try to open directly
                                tryOpenFile(context, packet)
                                onDismiss()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                BitchatTonalButton(
                    text = stringResource(R.string.close_plain),
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** Glyph and tile colour for a MIME type. */
@Composable
private fun fileTypeVisual(mimeType: String): Pair<ImageVector, Color> {
    val colors = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val mime = mimeType.lowercase()
    return when {
        mime.startsWith("application/pdf") -> Icons.Rounded.PictureAsPdf to palette.accentOrange
        mime.startsWith("image/") -> Icons.Rounded.Image to palette.accentPurple
        mime.startsWith("audio/") -> Icons.Rounded.AudioFile to palette.accentOrange
        mime.startsWith("video/") -> Icons.Rounded.VideoFile to palette.link
        mime.contains("zip") || mime.contains("rar") || mime.contains("compressed") ->
            Icons.Rounded.FolderZip to palette.textTertiary
        mime.startsWith("text/") || mime.contains("document") -> Icons.Rounded.Description to palette.link
        else -> Icons.AutoMirrored.Rounded.InsertDriveFile to colors.primary
    }
}

/**
 * Attempts to open a file using system viewers or save to device
 */
private fun tryOpenFile(context: Context, packet: BitchatFilePacket) {
    try {
        // First try to save to temp file and open
        val tempFile = File.createTempFile("bitchat_", ".${packet.fileName.substringAfterLast(".")}", context.cacheDir)
        tempFile.writeBytes(packet.content)
        tempFile.deleteOnExit()

        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            tempFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, packet.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // No app can handle this file type - just show a message
            // In a real app, you'd show a toast or snackbar
        }
    } catch (e: Exception) {
        // Handle any errors gracefully
    }
}
