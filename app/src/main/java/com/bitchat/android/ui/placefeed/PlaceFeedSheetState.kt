package com.bitchat.android.ui.placefeed

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.chat.ChatViewModel

/** How the feed is read: sorted, filtered and searched. Seeded from the defaults in settings. */
@Stable
internal class PlaceFeedReadState {
    var sort by mutableStateOf(PlaceFeedPreferences.defaultSort.value)
    var filter by mutableStateOf(PlaceFeedPreferences.defaultFilter.value)
    var searchText by mutableStateOf("")

    fun asQuery() = PlaceFeedQuery(
        sort = sort,
        onSortChange = { sort = it },
        filter = filter,
        onFilterChange = { filter = it },
        text = searchText,
        onTextChange = { searchText = it }
    )
}

/** What the sheet's pages share. Remembered once, so it lives exactly as long as the sheet. */
@Stable
internal class PlaceFeedSheetState(
    val manager: PlaceFeedManager,
    val sources: PlaceFeedPlaceSources,
    val feed: PlaceFeedManagerState,
    val selection: PlaceFeedPlaceSelection,
    val pullRefresh: PlaceFeedPullRefresh
) {
    val reading = PlaceFeedReadState()
    val navigator = PlaceFeedNavigator(clearError = manager::clearError)
    val overlays = PlaceFeedSheetOverlays()

    fun choosePlace(newPlace: PlaceFeedTarget) {
        selection.choose(newPlace)
        navigator.popToFeed()
    }

    /** What the taps on [post] do, wherever it is shown. */
    fun postActions(
        context: Context,
        npubCopiedLabel: String,
        post: PlaceFeedPost,
        onReply: (() -> Unit)?,
        openThread: Boolean
    ): PlaceFeedPostActions {
        val own = feed.isOwn(post.pubkey)
        return PlaceFeedPostActions(
            onOpenThread = if (openThread && !post.isReply) {
                { navigator.push(PlaceFeedRoute.Thread(post.id)) }
            } else {
                null
            },
            onReply = onReply,
            onOpenAuthor = { navigator.push(PlaceFeedRoute.Author(post.pubkey, post.nickname)) },
            onToggleReaction = { emoji -> manager.toggleReaction(emoji, post) },
            onDelete = if (own) ({ overlays.pendingDelete = post }) else null,
            onBlock = if (!own) ({ overlays.pendingBlock = post.pubkey to "@${post.displayName}" }) else null,
            onCopyText = { copyToClipboard(context, "post", post.content) },
            onOpenPhoto = { photo -> overlays.openPhoto = post to photo },
            onCopyNpub = { npubFor(post.pubkey)?.let { copyToClipboard(context, npubCopiedLabel, it) } }
        )
    }
}

@Composable
internal fun rememberPlaceFeedSheetState(viewModel: ChatViewModel): PlaceFeedSheetState {
    val manager = remember { PlaceFeedManager.getInstance() }
    val sources = rememberPlaceFeedPlaceSources(viewModel)
    val feed = rememberPlaceFeedManagerState(manager)
    val pullRefresh = rememberPlaceFeedPullRefresh(manager)
    return remember {
        // Resolved during the first composition (not in an effect) so the very first frame already
        // shows the feed rather than flashing the place picker.
        val locationAvailable = sources.locationAvailable
        val selection = PlaceFeedPlaceSelection(sources.startingPlace(locationAvailable), locationAvailable)
        PlaceFeedSheetState(manager, sources, feed, selection, pullRefresh)
    }
}
