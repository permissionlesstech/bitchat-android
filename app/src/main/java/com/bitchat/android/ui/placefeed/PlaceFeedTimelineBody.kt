package com.bitchat.android.ui.placefeed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.rememberIsTakingTooLong
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

/** What the area between the rail and the composer is showing. One at a time, cross-faded. */
internal enum class FeedBody { LOADING, CONNECTING, OFFLINE, NO_RELAYS, EMPTY, FILTERED_EMPTY, POSTS }

/**
 * How long to hold the loading state once the first posts arrive before end-of-stored-events.
 * Relays deliver the backlog in a burst; revealing the list after the burst settles shows it in
 * one motion instead of growing it a card at a time.
 */
private const val BACKLOG_SETTLE_MS = 350L

/** How long "Connecting…" may last before the feed says that it isn't working. It keeps trying. */
private const val CONNECTING_PATIENCE_MS = 15_000L

/** Which [FeedBody] to show, without flicker while posts stream in or a pull is running. */
@Composable
internal fun rememberFeedBody(
    opening: Boolean,
    state: PlaceFeedState,
    initialLoadComplete: Boolean,
    isOnline: Boolean,
    hasVisiblePosts: Boolean,
    hasAnyPosts: Boolean,
    refreshing: Boolean
): FeedBody {
    // Hold back a backlog that is still streaming in, so the list appears in one piece.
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
        hasVisiblePosts -> if (revealPosts) FeedBody.POSTS else FeedBody.LOADING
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
    return body
}

/** The body last shown outside a pull-to-refresh; a plain holder, read only while composing. */
private class SettledBody(var value: FeedBody)

/**
 * Fixed 2.dp slot: a background refresh over visible posts shows a hairline here rather than
 * pushing the list down. A pull-to-refresh uses the pull indicator instead.
 */
@Composable
internal fun FeedBusyLine(visible: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS))
        ) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PlaceFeedHorizontalPadding)
                    .clip(PaperShapes.Pill),
                color = LocalPaperPalette.current.ink,
                trackColor = Color.Transparent
            )
        }
    }
}

/** The feed's body area: cross-fades between bodies and takes the pull-to-refresh gesture. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PullableFeed(
    body: FeedBody,
    refreshing: Boolean,
    pullEnabled: Boolean,
    onPullRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (FeedBody) -> Unit
) {
    val palette = LocalPaperPalette.current
    val pullState = rememberPullToRefreshState()
    Box(
        modifier = modifier.pullToRefresh(
            isRefreshing = refreshing,
            state = pullState,
            enabled = pullEnabled,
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
                content(shown)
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
}

/** Says why there are no posts to show, and offers the way out when there is one. */
@Composable
internal fun FeedNotice(body: FeedBody, onRetry: () -> Unit, onClearFilters: () -> Unit) {
    when (body) {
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
                TextAction(stringResource(R.string.place_feed_clear_filters), onClearFilters)
            }
        )
        FeedBody.EMPTY -> PaperEmptyState(
            iconRes = R.drawable.ic_spec_place_feed,
            title = stringResource(R.string.place_feed_empty_title),
            body = stringResource(R.string.place_feed_empty_body)
        )
        // Not a notice: the posts are a list of their own.
        FeedBody.POSTS -> Unit
    }
}

@Composable
internal fun FeedPosts(
    posts: ArrangedItems<List<PlaceFeedPost>>,
    ui: PlaceFeedUi,
    listState: LazyListState,
    onOpenThread: (PlaceFeedPost) -> Unit
) {
    LazyColumn(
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
        items(posts.current, key = { it.id }) { post ->
            PlaceFeedPostCard(
                post = post,
                meta = ui.metaFor(post, null),
                actions = ui.actionsFor(post, { onOpenThread(post) }, true),
                nowSeconds = ui.nowSeconds,
                autoLoadMedia = ui.autoLoadMedia,
                modifier = itemMotion(posts)
            )
        }
    }
}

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
