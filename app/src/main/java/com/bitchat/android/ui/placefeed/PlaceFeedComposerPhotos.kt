package com.bitchat.android.ui.placefeed

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.CancellationException
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft

/** A picked photo waiting to be posted: a sunken pill with its caption as a mono label. */
@Composable
internal fun PendingAttachmentPill(
    label: String,
    sizeKb: Int?,
    removeEnabled: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .height(PlaceFeedChipHeight)
            .background(palette.sunken, PlaceFeedControlShape)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = PaperIcons.ImagePlus,
            contentDescription = null,
            tint = palette.ink,
            modifier = Modifier.size(14.dp)
        )
        MonoLabel(
            text = if (sizeKb != null) "$label · ${sizeKb} KB" else label,
            color = palette.inkMuted,
            modifier = Modifier.padding(start = 6.dp)
        )
        Box(
            modifier = Modifier
                .size(PlaceFeedChipHeight)
                .clip(CircleShape)
                .pressScaleClickable(
                    onClick = onRemove,
                    enabled = removeEnabled,
                    onClickLabel = stringResource(R.string.place_feed_photo_remove)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = stringResource(R.string.place_feed_photo_remove),
                tint = if (removeEnabled) palette.ink else palette.inkFaint,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

internal suspend fun uploadPhoto(context: Context, uri: Uri, draft: PlaceFeedDraft) {
    if (draft.attachments.size >= NostrProtocol.MAX_ATTACHMENTS_PER_NOTE) return
    draft.isUploading = true
    draft.uploadError = null
    try {
        val attachment = PlaceFeedMediaService.uploadImageUri(context, uri)
        if (draft.attachments.none { it.sha256Hex == attachment.sha256Hex }) {
            draft.attachments.add(attachment)
        }
    } catch (e: CancellationException) {
        // The page was left before the photo was up. The draft stays, so it has to say so.
        draft.uploadError = context.getString(R.string.place_feed_photo_upload_failed)
        throw e
    } catch (_: Exception) {
        draft.uploadError = context.getString(R.string.place_feed_photo_upload_failed)
    } finally {
        draft.isUploading = false
    }
}
