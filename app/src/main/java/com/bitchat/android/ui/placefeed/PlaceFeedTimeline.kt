package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.SearchField
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft

/**
 * Per-render bundle of the things every post row needs. Built once by the sheet so the sub-views
 * do not each re-derive trust, ownership or reaction state.
 */
internal class PlaceFeedUi(
    val nowSeconds: Long,
    val autoLoadMedia: Boolean,
    val isSending: Boolean,
    val isMining: Boolean,
    val metaFor: (post: PlaceFeedPost, parentAuthor: String?) -> PlaceFeedPostMeta,
    val actionsFor: (post: PlaceFeedPost, onReply: (() -> Unit)?, openThread: Boolean) -> PlaceFeedPostActions
)

/** Feed-level read state hoisted to the sheet so it survives trips into a thread or settings. */
internal class PlaceFeedQuery(
    val sort: PlaceFeedSort,
    val onSortChange: (PlaceFeedSort) -> Unit,
    val filter: PlaceFeedFilter,
    val onFilterChange: (PlaceFeedFilter) -> Unit,
    val text: String,
    val onTextChange: (String) -> Unit
)

/**
 * The feed timeline: place title (tap to switch place), filter rail, posts, and the docked
 * composer.
 *
 * Layout is fixed from the first frame: rail on top, composer at the bottom, and a full-width
 * weighted body between them. Only the body's content changes, and it cross-fades in place, so
 * opening the sheet never shifts anything.
 */
@Composable
internal fun PlaceFeedTimeline(
    place: PlaceFeedTarget?,
    opening: Boolean,
    state: PlaceFeedState,
    initialLoadComplete: Boolean,
    error: PlaceFeedError?,
    isOnline: Boolean,
    visiblePosts: List<PlaceFeedPost>,
    totalPosts: Int,
    query: PlaceFeedQuery,
    ui: PlaceFeedUi,
    draft: PlaceFeedDraft,
    onSend: () -> Unit,
    onOpenThread: (PlaceFeedPost) -> Unit,
    onOpenPicker: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onPullRefresh: () -> Unit,
    onDismissError: () -> Unit,
    onClose: () -> Unit,
    noPlaceContent: @Composable () -> Unit
) {
    var searchOpen by rememberSaveable { mutableStateOf(query.text.isNotEmpty()) }
    // Focus (and the keyboard) only follows a tap on the search icon, never a return to the feed.
    var focusSearch by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val showFeed = place != null || opening

    Column(modifier = Modifier.fillMaxSize()) {
        TimelineTopBar(
            place = place,
            opening = opening,
            showFeed = showFeed,
            searchOpen = searchOpen,
            hasQuery = query.text.isNotEmpty(),
            onToggleSearch = {
                searchOpen = !searchOpen
                focusSearch = searchOpen
                if (!searchOpen) query.onTextChange("")
            },
            onOpenPicker = onOpenPicker,
            onOpenSettings = onOpenSettings,
            onClose = onClose
        )

        // The feed keeps showing its last state while it gives way to the picker.
        val feed = lastShown(
            ShownFeed(
                place, opening, state, initialLoadComplete, error, isOnline, visiblePosts, totalPosts, draft
            ).takeIf { showFeed }
        )
        PaperSwap(
            state = showFeed,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { isFeed ->
            Column(modifier = Modifier.fillMaxSize()) {
                if (isFeed && feed != null) {
                    FeedContent(
                        feed = feed,
                        query = query,
                        ui = ui,
                        listState = listState,
                        searchOpen = searchOpen,
                        focusSearch = focusSearch,
                        onSearchClosed = { searchOpen = false },
                        onSend = onSend,
                        onOpenThread = onOpenThread,
                        onRetry = onRetry,
                        refreshing = refreshing,
                        onPullRefresh = onPullRefresh,
                        onDismissError = onDismissError
                    )
                } else {
                    noPlaceContent()
                }
            }
        }
    }
}

/** What the feed of one place has to show. */
private class ShownFeed(
    val place: PlaceFeedTarget?,
    val opening: Boolean,
    val state: PlaceFeedState,
    val initialLoadComplete: Boolean,
    val error: PlaceFeedError?,
    val isOnline: Boolean,
    val visiblePosts: List<PlaceFeedPost>,
    val totalPosts: Int,
    val draft: PlaceFeedDraft
)

/** Everything below the top bar once there is a place: search, filter rail, posts and composer. */
@Composable
private fun ColumnScope.FeedContent(
    feed: ShownFeed,
    query: PlaceFeedQuery,
    ui: PlaceFeedUi,
    listState: LazyListState,
    searchOpen: Boolean,
    focusSearch: Boolean,
    onSearchClosed: () -> Unit,
    onSend: () -> Unit,
    onOpenThread: (PlaceFeedPost) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onPullRefresh: () -> Unit,
    onDismissError: () -> Unit
) {
    TimelineSearch(visible = searchOpen, focus = focusSearch, query = query)

    FeedRail(query = query)

    val body = rememberFeedBody(
        opening = feed.opening,
        state = feed.state,
        initialLoadComplete = feed.initialLoadComplete,
        isOnline = feed.isOnline,
        hasVisiblePosts = feed.visiblePosts.isNotEmpty(),
        hasAnyPosts = feed.totalPosts > 0,
        refreshing = refreshing
    )

    val busy = (feed.state == PlaceFeedState.CONNECTING || !feed.initialLoadComplete) && !refreshing
    FeedBusyLine(visible = busy && body == FeedBody.POSTS)

    val arranged = rememberArrangedItems(feed.visiblePosts) { posts -> posts.map { it.id } }
    PullableFeed(
        body = body,
        refreshing = refreshing,
        pullEnabled = feed.place != null && !feed.opening,
        onPullRefresh = onPullRefresh,
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
    ) { shown ->
        if (shown == FeedBody.POSTS) {
            FeedPosts(posts = arranged, ui = ui, listState = listState, onOpenThread = onOpenThread)
        } else {
            FeedNotice(
                body = shown,
                onRetry = onRetry,
                onClearFilters = {
                    query.onFilterChange(PlaceFeedFilter.ALL)
                    query.onTextChange("")
                    onSearchClosed()
                }
            )
        }
    }

    PlaceFeedComposer(
        draft = feed.draft,
        placeholder = stringResource(R.string.place_feed_composer_placeholder),
        isSending = ui.isSending,
        isMining = ui.isMining,
        onSend = onSend,
        reach = placeReach(feed.place?.geohash, isReply = false),
        // The body already says it when no relay can be reached.
        error = feed.error.takeUnless { it == PlaceFeedError.NO_RELAYS && body != FeedBody.POSTS },
        onDismissError = onDismissError
    )
}

/** The place's title, with search (once there is a feed to search) and settings. */
@Composable
private fun TimelineTopBar(
    place: PlaceFeedTarget?,
    opening: Boolean,
    showFeed: Boolean,
    searchOpen: Boolean,
    hasQuery: Boolean,
    onToggleSearch: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit
) {
    BitchatSheetTopBar(
        onClose = onClose,
        title = {
            PlaceTitle(
                place = place,
                locating = opening && place == null,
                onClick = if (place != null) onOpenPicker else null
            )
        },
        actions = {
            PaperIsland {
                PaperReveal(showFeed, style = PaperRevealStyle.Inline) {
                    PaperIslandAction(
                        icon = if (searchOpen) PaperIcons.Close else PaperIcons.Search,
                        contentDescription = stringResource(
                            if (searchOpen) R.string.close_plain else R.string.place_feed_search
                        ),
                        // Ink while a search is open or still narrowing the feed.
                        active = searchOpen || hasQuery,
                        onClick = onToggleSearch
                    )
                }
                PaperIslandAction(
                    icon = PaperIcons.Settings,
                    contentDescription = stringResource(R.string.place_feed_settings_title),
                    onClick = onOpenSettings
                )
            }
        }
    )
}

@Composable
private fun ColumnScope.TimelineSearch(visible: Boolean, focus: Boolean, query: PlaceFeedQuery) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(focus) { if (focus) focusRequester.requestFocus() }
        SearchField(
            query = query.text,
            onQueryChange = { query.onTextChange(it.take(64)) },
            placeholder = stringResource(R.string.place_feed_search_placeholder),
            modifier = Modifier
                .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 4.dp, bottom = 6.dp)
                .focusRequester(focusRequester)
        )
    }
}
