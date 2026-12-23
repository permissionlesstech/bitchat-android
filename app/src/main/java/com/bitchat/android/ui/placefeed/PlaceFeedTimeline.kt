package com.bitchat.android.ui.placefeed

import com.bitchat.android.ui.composerOutline
import com.bitchat.android.ui.ComposerTextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatFontFamily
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
private enum class FeedBody { LOADING, CONNECTING, NO_RELAYS, EMPTY, FILTERED_EMPTY, POSTS }

/**
 * How long to hold the loading state once the first posts arrive before end-of-stored-events.
 * Relays deliver the backlog in a burst; revealing the list after the burst settles shows it in
 * one motion instead of growing it a card at a time.
 */
private const val BACKLOG_SETTLE_MS = 350L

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
    errorMessage: String?,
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
            SearchField(value = query.text, onValueChange = query.onTextChange, requestFocus = focusSearch)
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

        val computedBody = when {
            opening -> FeedBody.LOADING
            visiblePosts.isNotEmpty() -> if (revealPosts) FeedBody.POSTS else FeedBody.LOADING
            state == PlaceFeedState.NO_RELAYS -> FeedBody.NO_RELAYS
            !initialLoadComplete || (hasAnyPosts && !revealPosts) -> FeedBody.LOADING
            state == PlaceFeedState.CONNECTING -> FeedBody.CONNECTING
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

        // Only over a list: the empty and error bodies already say what went wrong.
        AnimatedVisibility(
            visible = errorMessage != null && body == FeedBody.POSTS,
            enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
                fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
                fadeOut(tween(BitchatMotion.QUICK_MS))
        ) {
            ErrorBanner(message = errorMessage.orEmpty(), onDismiss = onDismissError)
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
            onSend = onSend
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

/**
 * Title slot: `#geohash ▾` over a one-line status. Tapping it opens the place picker.
 *
 * The geohash is the place's name here, so it is set as a machine value (mono) at title size; the
 * human part (the place name and whether it is nearby or teleported) sits underneath in the muted
 * sans. The pressed pill bleeds [TitlePillBleed] past the content on each side and is offset
 * back, so the title still starts where every other sheet's title does.
 */
@Composable
private fun PlaceTitle(
    place: PlaceFeedTarget?,
    locating: Boolean,
    onClick: (() -> Unit)?
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .offset(x = -TitlePillBleed)
            .clip(PaperShapes.Well)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_switch_place),
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = TitlePillBleed, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_spec_place_feed),
            contentDescription = null,
            tint = palette.ink,
            modifier = Modifier.size(24.dp)
        )
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = place?.let { RtlBidiHelper.isolateLtr("#${it.geohash}") } ?: stringResource(R.string.place_feed_title),
                    style = if (place != null) {
                        PlaceFeedTitleStyle.copy(fontFamily = BitchatFontFamily, letterSpacing = 0.sp)
                    } else {
                        PlaceFeedTitleStyle
                    },
                    fontSize = 18.sp,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (onClick != null) {
                    Icon(
                        imageVector = PaperIcons.ChevronDown,
                        contentDescription = null,
                        tint = palette.inkFaint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            val subtitle = when {
                place == null && locating -> stringResource(R.string.place_feed_scope_live)
                place == null -> stringResource(R.string.place_feed_choose_place)
                place.isLiveDerived -> place.locationName?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.place_feed_scope_live)
                else -> place.locationName?.takeIf { it.isNotBlank() }
            }
            // "teleported" is never the part that gets cut: a long place name gives way first.
            val teleported = place != null && !place.isLiveDerived
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                if (teleported) {
                    Text(
                        text = if (subtitle != null) {
                            " · " + stringResource(R.string.place_feed_scope_remote)
                        } else {
                            stringResource(R.string.place_feed_scope_remote)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/** How far the title's pressed pill extends past its content on each side. */
private val TitlePillBleed = 6.dp

/**
 * Filters scroll on the left, the sort toggle is pinned on the right. Edge fades appear only
 * while there is more to scroll, so a partly hidden chip always reads as "scroll for more"
 * rather than as something clipped by accident.
 *
 * The rail is taller than a chip so the white chips' soft shadows are not clipped.
 */
@Composable
private fun FeedRail(query: PlaceFeedQuery) {
    val scrollState = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = FeedRailHeight)
        ) {
            Row(
                modifier = Modifier
                    // Its own height, not the column's: the rail only grows for larger text.
                    .heightIn(min = FeedRailHeight)
                    .horizontalScroll(scrollState)
                    .padding(start = PlaceFeedHorizontalPadding, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlaceFeedFilter.entries.forEach { filter ->
                    PlaceFeedChip(
                        text = filter.label(),
                        selected = query.filter == filter,
                        onClick = { query.onFilterChange(filter) }
                    )
                }
            }
            EdgeFade(visible = scrollState.canScrollBackward, alignStart = true)
            EdgeFade(visible = scrollState.canScrollForward, alignStart = false)
        }
        val next = if (query.sort == PlaceFeedSort.LATEST) PlaceFeedSort.TOP else PlaceFeedSort.LATEST
        // The sort toggle is an action, not a filter: it sits flat on a sunken well.
        PlaceFeedChip(
            text = query.sort.label(),
            selected = false,
            icon = PaperIcons.ArrowUpDown,
            restingColor = LocalPaperPalette.current.sunken,
            role = Role.Button,
            onClickLabel = stringResource(R.string.place_feed_sort_toggle, next.label()),
            onClick = { query.onSortChange(next) },
            // Clear of the filters' fade, so a chip scrolling past never looks tucked under it.
            modifier = Modifier.padding(start = 6.dp, end = PlaceFeedHorizontalPadding)
        )
    }
}

private val FeedRailHeight = PlaceFeedChipHeight + 16.dp

@Composable
private fun BoxScope.EdgeFade(visible: Boolean, alignStart: Boolean) {
    // As tall as the rail, whatever its height, and never taller.
    Box(
        modifier = Modifier.matchParentSize(),
        contentAlignment = if (alignStart) Alignment.CenterStart else Alignment.CenterEnd
    ) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BitchatMotion.QUICK_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
    ) {
        val paper = LocalPaperPalette.current.paper
        // The gradient runs left to right whatever the layout direction is.
        val fadesFromLeft = alignStart != (LocalLayoutDirection.current == LayoutDirection.Rtl)
        val colors = if (fadesFromLeft) {
            listOf(paper, paper.copy(alpha = 0f))
        } else {
            listOf(paper.copy(alpha = 0f), paper)
        }
        Box(
            modifier = Modifier
                .width(28.dp)
                .fillMaxHeight()
                .background(Brush.horizontalGradient(colors))
        )
    }
    }
}

/** Search as a white pill lifted off the paper, matching the composer field. */
@Composable
private fun SearchField(value: String, onValueChange: (String) -> Unit, requestFocus: Boolean) {
    val palette = LocalPaperPalette.current
    val focusRequester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(requestFocus) { if (requestFocus) focusRequester.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.take(64)) },
        singleLine = true,
        textStyle = ComposerTextStyle.copy(color = palette.ink),
        cursorBrush = SolidColor(palette.action),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 4.dp, bottom = 6.dp)
            .heightIn(min = 44.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .paperCard(shape = PaperShapes.Pill)
            .composerOutline(isFocused = focused, shape = PaperShapes.Pill),
        decorationBox = { inner ->
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = PaperIcons.Search,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(
                            text = stringResource(R.string.place_feed_search_placeholder),
                            style = ComposerTextStyle,
                            color = palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // Clear of the cursor, which sits on the first letter's edge.
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                    inner()
                }
            }
        }
    )
}

/** A failure over a visible list: a small white card with a red dot, never a red slab. */
@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PlaceFeedHorizontalPadding, vertical = 6.dp)
            .paperCard(shape = PaperShapes.CardSmall)
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperDot(color = palette.accentRed)
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = palette.ink,
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .pressScaleClickable(onClick = onDismiss, onClickLabel = stringResource(R.string.dismiss)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = stringResource(R.string.dismiss),
                tint = palette.inkMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** Compact low-emphasis action for notices and rows: a Soft Paper tonal pill. */
@Composable
internal fun TextAction(text: String, onClick: () -> Unit) {
    PaperButton(
        text = text,
        onClick = onClick,
        style = PaperButtonStyle.Tonal,
        compact = true
    )
}
