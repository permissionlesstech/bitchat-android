package com.bitchat.android.ui.media

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.ui.theme.LocalPaperPalette
import java.io.File

/**
 * Dialog for the file stored at [path]: what it is, and a way to open or keep it.
 *
 * Soft Paper: a paper dialog with the file shown as a card-in-card (a glyph, the name in
 * sans, size and type as a whispered mono caption) and one ink action.
 */
@Composable
fun FileViewerDialog(
    path: String,
    fileSize: Long,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    val fileName = File(path).name
    val mimeType = FileUtils.getMimeTypeFromExtension(fileName)

    PaperAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.file_viewer_title).withoutLeadingSymbols(),
        confirm = PaperDialogAction(
            text = stringResource(R.string.file_viewer_open_save).withoutLeadingSymbols(),
            onClick = {
                openStoredFile(context, path, mimeType)
                onDismiss()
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
            PaperRowIcon(icon = PaperIcons.File)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                MonoLabel(
                    text = "${FileUtils.formatFileSize(fileSize)} · ${mimeType}",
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
 * Opens the file at [path] in another app. Where none can show it, offers the apps that can take
 * it instead, such as a file manager to save it with.
 */
private fun openStoredFile(context: Context, path: String, mimeType: String) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(path))
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            val send = Intent(Intent.ACTION_SEND)
                .setType(mimeType)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser hands on the permission only for what the clip data names.
            send.clipData = ClipData.newRawUri("", uri)
            context.startActivity(Intent.createChooser(send, null))
        }
    } catch (error: Exception) {
        Log.w("FileViewerDialog", "Unable to open file: ${error.javaClass.simpleName}")
        Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
    }
}
