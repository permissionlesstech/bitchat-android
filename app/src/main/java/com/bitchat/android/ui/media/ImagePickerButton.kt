package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.ComposerActionSurface
import com.bitchat.android.ui.ComposerIconSize

/**
 * Composer camera button. A tap opens the media tray (live camera tile, gallery, go live);
 * a long-press skips the tray and opens the camera directly.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImagePickerButton(
    onOpenTray: () -> Unit,
    onOpenCamera: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // Shares the composer's button treatment so camera, microphone and send read as one set.
    ComposerActionSurface(
        isActive = isActive,
        isPressed = isPressed,
        modifier = modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onOpenTray,
            onLongClick = onOpenCamera
        )
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Camera,
            contentDescription = stringResource(R.string.cd_pick_media),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize)
        )
    }
}
