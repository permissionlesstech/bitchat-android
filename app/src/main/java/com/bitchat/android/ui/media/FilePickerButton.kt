package com.bitchat.android.ui.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.features.file.FileUtils

@Composable
fun FilePickerButton(
    modifier: Modifier = Modifier,
    onFileReady: (String) -> Unit
) {
    val context = LocalContext.current

    // Use SAF - supports all file types
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            // Persist temporary read permission so we can copy
            try { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            val path = FileUtils.copyFileForSending(context, uri)
            if (!path.isNullOrBlank()) onFileReady(path)
        }
    }

    // Same round tonal disc as the composer's other secondary buttons; the touch target is 44 dp.
    CircleIconButton(
        icon = Icons.Filled.AttachFile,
        contentDescription = stringResource(R.string.cd_pick_file),
        // Allow any MIME type; user asked to choose between image or file at higher level UI
        onClick = { filePicker.launch(arrayOf("*/*")) },
        modifier = modifier,
        size = 40.dp,
        iconSize = 22.dp,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
