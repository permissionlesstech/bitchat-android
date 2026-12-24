package com.bitchat.android.ui.placefeed

import com.bitchat.android.ui.SearchField
import com.bitchat.android.ui.rememberIsTakingTooLong
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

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

/** What the area between the rail and the composer is showing. One at a time, cross-faded. */
private enum class FeedBody { LOADING, CONNECTING, OFFLINE, NO_RELAYS, EMPTY, FILTERED_EMPTY, POSTS }

/**
 * How long to hold the loading state once the first posts arrive before end-of-stored-events.
 * Relays deliver the backlog in a burst; revealing the list after the burst settles shows it in
 * one motion instead of growing it a card at a time.
 */
private const val BACKLOG_SETTLE_MS = 350L

/** How long "Connecting…" may last before the feed says that it isn't working. It keeps trying. */
private const val CONNECTING_PATIENCE_MS = 15_000L

/**
 * The feed timeline: place title (tap to switch place), filter rail, posts, and the docked
 * composer.
 *
 * Layout is fixed from the first frame: rail on top, composer at the bottom, and a full-width
 * weighted body between them. Only the body's content changes, and it cross-fades in place, so
 * opening the sheet never shifts anything.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    val palette = LocalPaperPalette.current
    var searchOpen by rememberSaveable { mutableStateOf(query.text.isNotEmpty()) }
    // Focus (and the keyboard) only follows a tap on the search icon, never a return to the feed.
    var focusSearch by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val showFeed = place != null || opening

    Column(modifier = Modifier.fillMaxSize()) {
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
                if (showFeed) {
                    PlaceFeedTopBarAction(
                        imageVector = if (searchOpen) PaperIcons.Close else PaperIcons.Search,
                        description = stringResource(
                            if (searchOpen) R.string.close_plain else R.string.place_feed_search
                        ),
                        // Ink while a search is open or still narrowing the feed.
                        active = searchOpen || query.text.isNotEmpty(),
                        onClick = {
                            searchOpen = !searchOpen
                            focusSearch = searchOpen
                            if (!searchOpen) query.onTextChange("")
                        }
                    )
                }
                PlaceFeedTopBarAction(
                    imageVector = PaperIcons.Settings,
                    description = stringResource(R.string.place_feed_settings_title),
                    onClick = onOpenSettings
                )
            }
        )

        if (!showFeed) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { noPlaceContent() }
            return@Column
        }

        AnimatedVisibility(
            visible = searchOpen,
            enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
                fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
                fadeOut(tween(BitchatMotion.QUICK_MS))
        ) {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(focusSearch) { if (focusSearch) focusRequester.requestFocus() }
            SearchField(
                query = query.text,
                onQueryChange = { query.onTextChange(it.take(64)) },
                placeholder = stringResource(R.string.place_feed_search_placeholder),
                modifier = Modifier
                    .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 4.dp, bottom = 6.dp)
                    .focusRequester(focusRequester)
            )
        }

        FeedRail(query = query)

        // Hold back a backlog that is still streaming in, so the list appears in one piece.
        val hasAnyPosts = totalPosts > 0
        var revealPosts by remember { mutableStateOf(initialLoadComplete && !opening) }
        LaunchedEffect(initialLoadComplete, hasAnyPosts, opening) {
            when {
                opening -> revealPosts = false
                initialLoadComplete -> revealPosts = true
                !hasAnyPosts -> revealPosts = false
                !revealPosts -> {
                    delay(BACKLOG_SETTLE_MS)
                    revealPosts = true
                }
            }
        }

        val isConnecting = state == PlaceFeedState.CONNECTING
        val isTakingTooLong = rememberIsTakingTooLong(isConnecting, CONNECTING_PATIENCE_MS)
        val computedBody = when {
            opening -> FeedBody.LOADING
            visiblePosts.isNotEmpty() -> if (revealPosts) FeedBody.POSTS else FeedBody.LOADING
            !isOnline && !hasAnyPosts -> FeedBody.OFFLINE
            state == PlaceFeedState.NO_RELAYS -> FeedBody.NO_RELAYS
            !initialLoadComplete || (hasAnyPosts && !revealPosts) -> FeedBody.LOADING
            isConnecting -> if (isTakingTooLong) FeedBody.NO_RELAYS else FeedBody.CONNECTING
            hasAnyPosts -> FeedBody.FILTERED_EMPTY
            else -> FeedBody.EMPTY
        }
        // A pull-to-refresh already shows its own spinner: keep the body that was pulled (an empty
        // or unreachable notice) in place instead of cross-fading to the loading notice under it.
        val settledBody = remember { SettledBody(computedBody) }
        val holdBody = refreshing && computedBody == FeedBody.LOADING && settledBody.value != FeedBody.POSTS
        val body = if (holdBody) settledBody.value else computedBody
        SideEffect { if (!holdBody) settledBody.value = computedBody }

        // Fixed 2.dp slot: a background refresh over visible posts shows a hairline here rather
        // than pushing the list down. A pull-to-refresh uses the pull indicator instead.
        val busy = (state == PlaceFeedState.CONNECTING || !initialLoadComplete) && !refreshing
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
        ) {
            if (busy && body == FeedBody.POSTS) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PlaceFeedHorizontalPadding)
                        .clip(PaperShapes.Pill),
                    color = palette.ink,
                    trackColor = Color.Transparent
                )
            }
        }

        val pullState = rememberPullToRefreshState()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pullToRefresh(
                    isRefreshing = refreshing,
                    state = pullState,
                    enabled = place != null && !opening,
                    onRefresh = onPullRefresh
                )
        ) {
            Crossfade(
                targetState = body,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                modifier = Modifier.fillMaxSize(),
                label = "placeFeedBody"
            ) { shown ->
                // Notices sit in a scroll container the size of the body so the pull gesture
                // reaches them too; the list scrolls on its own.
                PullableBody(scrollable = shown != FeedBody.POSTS) {
                    when (shown) {
                        FeedBody.LOADING -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_place_feed,
                            title = stringResource(R.string.place_feed_loading),
                            loading = true
                        )
                        FeedBody.CONNECTING -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_place_feed,
                            title = stringResource(R.string.place_feed_connecting_title),
                            loading = true,
                            action = { TextAction(stringResource(R.string.place_feed_retry), onRetry) }
                        )
                        // Nothing to retry: the posts load by themselves once there is a network.
                        FeedBody.OFFLINE -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_wifi_off,
                            title = stringResource(R.string.place_feed_offline_title),
                            body = stringResource(R.string.place_feed_offline_body)
                        )
                        FeedBody.NO_RELAYS -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_wifi_off,
                            title = stringResource(R.string.place_feed_no_relays_title),
                            body = stringResource(R.string.place_feed_no_relays_body),
                            action = { TextAction(stringResource(R.string.place_feed_retry), onRetry) }
                        )
                        FeedBody.FILTERED_EMPTY -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_eye_off,
                            title = stringResource(R.string.place_feed_filtered_empty_title),
                            action = {
                                TextAction(stringResource(R.string.place_feed_clear_filters)) {
                                    query.onFilterChange(PlaceFeedFilter.ALL)
                                    query.onTextChange("")
                                    searchOpen = false
                                }
                            }
                        )
                        FeedBody.EMPTY -> PaperEmptyState(
                            iconRes = R.drawable.ic_spec_place_feed,
                            title = stringResource(R.string.place_feed_empty_title),
                            body = stringResource(R.string.place_feed_empty_body)
                        )
                        FeedBody.POSTS -> LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = PlaceFeedHorizontalPadding,
                                end = PlaceFeedHorizontalPadding,
                                top = 8.dp,
                                bottom = 20.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(visiblePosts, key = { it.id }) { post ->
                                PlaceFeedPostCard(
                                    post = post,
                                    meta = ui.metaFor(post, null),
                                    actions = ui.actionsFor(post, { onOpenThread(post) }, true),
                                    nowSeconds = ui.nowSeconds,
                                    autoLoadMedia = ui.autoLoadMedia,
                                    modifier = Modifier.animateItem()
                                )
                            }
                        }
                    }
                }
            }
            // A white disc with an ink stroke: reads over the paper and over a card alike.
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                containerColor = palette.card,
                color = palette.ink,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        PlaceFeedComposer(
            draft = draft,
            placeholder = stringResource(R.string.place_feed_composer_placeholder),
            isSending = ui.isSending,
            isMining = ui.isMining,
            onSend = onSend,
            // The body already says it when no relay can be reached.
            error = error.takeUnless { it == PlaceFeedError.NO_RELAYS && body != FeedBody.POSTS },
            onDismissError = onDismissError
        )
    }
}

/** The body last shown outside a pull-to-refresh; a plain holder, read only while composing. */
private class SettledBody(var value: FeedBody)

/**
 * The body's frame. Non-list bodies get a vertical scroll container exactly the body's height,
 * centred, so a pull on an empty or unreachable notice reaches the pull-to-refresh modifier.
 */
@Composable
private fun PullableBody(scrollable: Boolean, content: @Composable () -> Unit) {
    if (!scrollable) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
        return
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(viewportHeight),
                contentAlignment = Alignment.Center
            ) { content() }
        }
    }
}
