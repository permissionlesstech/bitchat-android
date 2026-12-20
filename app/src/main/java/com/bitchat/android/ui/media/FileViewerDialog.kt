package com.bitchat.android.ui.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.launch
import java.io.File

/**
 * Dialog for a received file: what it is, and a way to keep or open it.
 *
 * Soft Paper: a paper dialog with the file shown as a card-in-card (a glyph tile, the name in
 * sans, size and type as a whispered mono caption) and one ink action.
 */
@Composable
fun FileViewerDialog(
    packet: BitchatFilePacket,
    onDismiss: () -> Unit,
    onSaveToDevice: (ByteArray, String) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val palette = LocalBitchatPalette.current

    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.file_viewer_title).withoutLeadingSymbols(),
        confirm = PaperDialogAction(
            text = stringResource(R.string.file_viewer_open_save).withoutLeadingSymbols(),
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
            }
        ),
        dismiss = PaperDialogAction(
            text = stringResource(R.string.close_plain),
            onClick = onDismiss,
            style = PaperButtonStyle.Text
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.sunken, PaperShapes.CardSmall)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PaperRowIcon(
                icon = Icons.AutoMirrored.Outlined.InsertDriveFile,
                container = palette.card
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = packet.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                MonoLabel(
                    text = "${FileUtils.formatFileSize(packet.fileSize)} · ${packet.mimeType}",
                    maxLines = 2
                )
            }
        }
    }
}

/** Drops the decorative emoji the older strings lead with ("📎 File Received" → "File Received"). */
private fun String.withoutLeadingSymbols(): String =
    trimStart { !it.isLetterOrDigit() }.ifEmpty { this }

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
