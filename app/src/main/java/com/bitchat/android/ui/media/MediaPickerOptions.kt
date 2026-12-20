package com.bitchat.android.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.ui.theme.LocalBitchatPalette

/** Size of the paper circle that opens the picker. */
private val TriggerSize = 40.dp

/** Space between the trigger and the card that rises above it; also room for the card's shadow. */
private val MenuGap = 8.dp

/**
 * Media picker that offers image and file options.
 *
 * A paper circle with a plus; tapping it raises a small floating card of attachment tiles above
 * it. Tapping a tile picks it, tapping anywhere else puts the card away.
 */
@Composable
fun MediaPickerOptions(
    modifier: Modifier = Modifier,
    onImagePick: (() -> Unit)? = null,
    onFilePick: (() -> Unit)? = null
) {
    var showOptions by remember { mutableStateOf(false) }
    val density = LocalDensity.current

    Box(modifier = modifier) {
        PaperIconButton(
            icon = Icons.Filled.Add,
            contentDescription = stringResource(R.string.cd_pick_media),
            onClick = { showOptions = !showOptions },
            size = TriggerSize,
            iconSize = 20.dp,
        )

        if (showOptions) {
            // Bottom-aligned with the trigger and lifted by its height, so the card opens upward.
            // The card keeps a margin inside the popup so its shadow is not clipped; the offset
            // takes that margin back horizontally, and it doubles as the gap above the trigger.
            val lift = with(density) { TriggerSize.roundToPx() }
            val margin = with(density) { MenuGap.roundToPx() }
            Popup(
                alignment = Alignment.BottomStart,
                offset = IntOffset(-margin, -lift),
                onDismissRequest = { showOptions = false },
                properties = PopupProperties(focusable = true),
            ) {
                PaperCard(
                    shape = PaperShapes.CardSmall,
                    elevation = PaperElevation.Floating,
                    contentPadding = PaddingValues(6.dp),
                    modifier = Modifier.padding(MenuGap),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        onImagePick?.let { imagePick ->
                            AttachmentTile(
                                icon = Icons.Outlined.Image,
                                label = stringResource(R.string.media_type_image),
                                onClick = {
                                    showOptions = false
                                    imagePick()
                                }
                            )
                        }
                        onFilePick?.let { filePick ->
                            AttachmentTile(
                                icon = Icons.AutoMirrored.Outlined.InsertDriveFile,
                                label = stringResource(R.string.media_type_file),
                                onClick = {
                                    showOptions = false
                                    filePick()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One attachment kind: a glyph in a soft well over a short sans label, 72dp across. */
@Composable
private fun AttachmentTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val palette = LocalBitchatPalette.current
    Column(
        modifier = Modifier
            .widthIn(min = 72.dp)
            .heightIn(min = 72.dp)
            .clip(PaperShapes.Well)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PaperRowIcon(icon = icon)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}
