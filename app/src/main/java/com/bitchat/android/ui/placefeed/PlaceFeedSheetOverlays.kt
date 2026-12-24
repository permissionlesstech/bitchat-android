package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.PhotoCaption

/** What is open over the sheet's pages: a confirmation or a photo. */
@Stable
internal class PlaceFeedSheetOverlays {
    /** The key to block, and the name it is shown under. */
    var pendingBlock by mutableStateOf<Pair<String, String>?>(null)
    var pendingDelete by mutableStateOf<PlaceFeedPost?>(null)

    /** The photo shown full screen, and its post, whose other loaded photos are a swipe away. */
    var openPhoto by mutableStateOf<Pair<PlaceFeedPost, PlaceFeedPhoto>?>(null)
}

@Composable
internal fun PlaceFeedSheetOverlayHost(
    overlays: PlaceFeedSheetOverlays,
    isOwn: (pubkey: String) -> Boolean,
    onBlock: (pubkey: String) -> Unit,
    onDelete: (PlaceFeedPost) -> Unit
) {
    overlays.openPhoto?.let { (post, photo) ->
        val photos = remember(photo) { loadedPhotosOf(post, photo) }
        FullScreenPhotoViewer(
            photos = remember(photos) {
                val caption = PhotoCaption(
                    sender = post.shortAuthorName.takeUnless { isOwn(post.pubkey) },
                    sentAtMs = post.createdAtSeconds * 1000
                )
                photos.map { it.forViewer(caption) }
            },
            initialIndex = photos.indexOf(photo),
            onClose = { overlays.openPhoto = null }
        )
    }

    overlays.pendingBlock?.let { (pubkey, label) ->
        PaperAlertDialog(
            onDismissRequest = { overlays.pendingBlock = null },
            title = stringResource(R.string.place_feed_block_confirm_title, label),
            text = stringResource(R.string.place_feed_block_confirm_body),
            confirm = PaperDialogAction(
                text = stringResource(R.string.place_feed_action_block),
                style = PaperButtonStyle.Destructive,
                onClick = {
                    onBlock(pubkey)
                }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { overlays.pendingBlock = null }
            )
        )
    }

    overlays.pendingDelete?.let { post ->
        PaperAlertDialog(
            onDismissRequest = { overlays.pendingDelete = null },
            title = stringResource(
                if (post.isReply) R.string.place_feed_delete_reply_title else R.string.place_feed_delete_post_title
            ),
            text = stringResource(R.string.place_feed_delete_body),
            confirm = PaperDialogAction(
                text = stringResource(R.string.place_feed_action_delete),
                style = PaperButtonStyle.Destructive,
                onClick = {
                    onDelete(post)
                }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { overlays.pendingDelete = null }
            )
        )
    }
}
