package com.bitchat.android.ui.placefeed

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft
import com.bitchat.android.nostr.placefeed.PlaceFeedDrafts

/** Shows the [navigator]'s current page, sliding the way the last move went. */
@Composable
internal fun PlaceFeedPageHost(
    navigator: PlaceFeedNavigator,
    page: @Composable (route: PlaceFeedRoute, isLeaving: Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.pageTop)
    ) {
        AnimatedContent(
            targetState = navigator.currentRoute,
            transitionSpec = {
                val direction = if (navigator.navigatingBack) -1 else 1
                (slideInHorizontally(tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing)) { it / 4 * direction } +
                    fadeIn(tween(BitchatMotion.STANDARD_MS)))
                    .togetherWith(
                        slideOutHorizontally(tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing)) { -it / 4 * direction } +
                            fadeOut(tween(BitchatMotion.QUICK_MS))
                    )
            },
            label = "placeFeedRoute"
        ) { route ->
            // A page on its way out keeps showing what it showed: blocking an author takes effect
            // at once and would empty the page about them while it slides away.
            val isLeaving = route != navigator.currentRoute
            // A composer stays above the navigation bar; a plain list runs on behind it.
            val hasComposer = route == PlaceFeedRoute.Feed || route is PlaceFeedRoute.Thread
            Box(
                Modifier.windowInsetsPadding(
                    if (hasComposer) WindowInsets.ime.union(WindowInsets.navigationBars) else WindowInsets.ime
                )
            ) {
                page(route, isLeaving)
            }
        }
    }
}

@Composable
internal fun PlaceFeedFeedPage(
    sheet: PlaceFeedSheetState,
    place: PlaceFeedTarget?,
    isOnline: Boolean,
    visiblePosts: List<PlaceFeedPost>,
    totalPosts: Int,
    ui: PlaceFeedUi,
    draft: PlaceFeedDraft,
    onSend: () -> Unit,
    onClose: () -> Unit,
    noPlaceContent: @Composable () -> Unit
) {
    val feed = sheet.feed
    val navigator = sheet.navigator
    PlaceFeedTimeline(
        place = place,
        opening = sheet.selection.isOpening(feed.target),
        state = feed.feedState,
        initialLoadComplete = feed.initialLoadComplete,
        error = feed.error,
        isOnline = isOnline,
        visiblePosts = visiblePosts,
        totalPosts = totalPosts,
        query = sheet.reading.asQuery(),
        ui = ui,
        draft = draft,
        onSend = onSend,
        onOpenThread = { navigator.push(PlaceFeedRoute.Thread(it.id)) },
        onOpenPicker = { navigator.push(PlaceFeedRoute.PlacePicker) },
        onOpenSettings = { navigator.push(PlaceFeedRoute.Settings) },
        onRetry = { sheet.manager.refresh() },
        refreshing = sheet.pullRefresh.refreshing,
        onPullRefresh = sheet.pullRefresh::start,
        onDismissError = { sheet.manager.clearError() },
        onClose = onClose,
        noPlaceContent = noPlaceContent
    )
}

@Composable
internal fun PlaceFeedThreadPage(
    sheet: PlaceFeedSheetState,
    view: PlaceFeedReaderView,
    rootId: String,
    isLeaving: Boolean,
    drafts: PlaceFeedDrafts,
    ui: PlaceFeedUi,
    onSendReply: (root: PlaceFeedPost, draft: PlaceFeedDraft, replyingTo: PlaceFeedPost?) -> Unit,
    onClose: () -> Unit
) {
    val root = heldWhile(
        isLeaving,
        sheet.feed.posts.firstOrNull { it.id.equals(rootId, ignoreCase = true) }
            ?.takeIf { it.pubkey.lowercase() !in view.blocked }
    )
    // Looked up by this route's root (not the current route), so the view stays
    // bound to its own draft while animating out.
    val threadDraft = drafts.thread(rootId)
    val replies = heldWhile(isLeaving, view.visibleReplies(rootId))
    // The chosen reply, if it is still in the thread; otherwise reply to the root.
    val replyTarget = threadDraft.replyTargetId?.let { id ->
        replies.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
    PlaceFeedThreadView(
        root = root,
        replies = replies,
        ui = ui,
        draft = threadDraft,
        replyTarget = replyTarget,
        error = sheet.feed.error,
        onDismissError = sheet.manager::clearError,
        onReplyTargetChange = { threadDraft.replyTargetId = it?.id },
        onSend = { if (!isLeaving) root?.let { onSendReply(it, threadDraft, replyTarget) } },
        onBack = sheet.navigator::pop,
        onClose = onClose
    )
}

@Composable
internal fun PlaceFeedAuthorPage(
    sheet: PlaceFeedSheetState,
    view: PlaceFeedReaderView,
    route: PlaceFeedRoute.Author,
    isLeaving: Boolean,
    nowSeconds: Long,
    onUnblock: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val npubCopiedLabel = stringResource(R.string.place_feed_author_npub)
    val lower = route.pubkey.lowercase()
    PlaceFeedAuthorView(
        pubkey = route.pubkey,
        nickname = route.nickname,
        trust = view.trustOf(route.pubkey),
        isOwn = sheet.feed.isOwn(route.pubkey),
        isBlocked = heldWhile(isLeaving, lower in view.blocked),
        postsHere = heldWhile(
            isLeaving,
            sheet.feed.posts.filter { it.pubkey.equals(lower, ignoreCase = true) }
        ),
        nowSeconds = nowSeconds,
        onCopyNpub = { copyToClipboard(context, npubCopiedLabel, it) },
        onBlock = {
            val name = route.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"
            sheet.overlays.pendingBlock = route.pubkey to "@$name#${route.pubkey.takeLast(4).lowercase()}"
        },
        onUnblock = onUnblock,
        onOpenPost = { sheet.navigator.push(PlaceFeedRoute.Thread(it.id)) },
        onBack = sheet.navigator::pop,
        onClose = onClose
    )
}

/** The place picker, as a page of its own or [embedded] in a feed that has no place yet. */
@Composable
internal fun PlaceFeedPickerPage(
    sheet: PlaceFeedSheetState,
    current: PlaceFeedTarget?,
    activeChannel: PlaceFeedTarget?,
    locationAccess: PlaceFeedLocationAccess,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    embedded: Boolean = false
) {
    val sources = sheet.sources
    PlaceFeedPlacePicker(
        current = current,
        activeChannel = activeChannel,
        locationAvailable = sources.locationAvailable,
        nearby = sources.availableChannels,
        locationNames = sources.locationNames,
        bookmarks = sources.bookmarks,
        bookmarkNames = sources.bookmarkNames,
        locationBlocker = locationAccess.blocker,
        onEnableLocation = locationAccess.request,
        onRetryLocation = sources.locationManager::refreshChannels,
        onPick = sheet::choosePlace,
        onBack = onBack,
        onClose = onClose,
        embedded = embedded
    )
}

/** [value], or while [isHeld] the last one from before that. */
@Composable
private fun <T> heldWhile(isHeld: Boolean, value: T): T {
    val held = remember { mutableListOf(value) }
    if (!isHeld) held[0] = value
    return held[0]
}
