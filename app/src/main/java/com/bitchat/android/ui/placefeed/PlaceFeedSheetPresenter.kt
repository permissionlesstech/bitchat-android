package com.bitchat.android.ui.placefeed

import androidx.activity.compose.BackHandler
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
import com.bitchat.android.core.ui.component.sheet.pageTop
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.rememberIsOnline
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedOrganizer
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedTrustResolver
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/**
 * The Place Feed, end to end. Opened only from the Place Feed button in the top bar.
 *
 * Lifecycle is explicit: the relay subscription starts when this sheet resolves a place (never
 * passively from the chat screen) and is closed when the sheet leaves composition, so nothing
 * keeps listening in the background.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceFeedSheetPresenter(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val manager = remember { PlaceFeedManager.getInstance() }
    val sources = rememberPlaceFeedPlaceSources(viewModel)
    val locationAvailable = sources.locationAvailable
    val feed = rememberPlaceFeedManagerState(manager)
    val isOnline = rememberIsOnline()
    val isMining by PoWPreferenceManager.isMining.collectAsStateWithLifecycle()
    val autoLoadMedia by PlaceFeedPreferences.autoLoadMedia.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val blockVersion by DataManager.blockListVersionFlow.collectAsStateWithLifecycle()
    val blocked = remember(blockVersion) { viewModel.getBlockedNostrPubkeys() }

    // Resolved during the first composition (not in an effect) so the very first frame already
    // shows the feed rather than flashing the place picker.
    val selection = remember { PlaceFeedPlaceSelection(sources.startingPlace(locationAvailable), locationAvailable) }
    val place = selection.place

    // Read state, seeded from the defaults in settings.
    var sort by remember { mutableStateOf(PlaceFeedPreferences.defaultSort.value) }
    var filter by remember { mutableStateOf(PlaceFeedPreferences.defaultFilter.value) }
    var searchText by remember { mutableStateOf("") }

    val navigator = remember { PlaceFeedNavigator(clearError = manager::clearError) }

    // Without a place there is no composer, so those drafts are never seen.
    val drafts = remember(place) { place?.let(PlaceFeedDraftStore::of) ?: PlaceFeedDrafts() }
    val feedDraft = drafts.feed
    // Changing a default in settings applies to the open feed draft too. Only the change: a draft
    // that was found here again keeps the identity it was written under.
    LaunchedEffect(feedDraft) {
        PlaceFeedPreferences.postingIdentityMode.drop(1).collect { feedDraft.identityMode = it }
    }
    LaunchedEffect(feedDraft) {
        PlaceFeedPreferences.defaultExpiry.drop(1).collect { feedDraft.expiry = it }
    }
    val currentRoute = navigator.currentRoute
    val threadRootId = (currentRoute as? PlaceFeedRoute.Thread)?.rootId

    val pullRefresh = rememberPlaceFeedPullRefresh(manager)
    val overlays = remember { PlaceFeedSheetOverlays() }

    PlaceFeedPlaceEffects(selection, sources, manager, feed, pullRefresh, onPlaceLost = navigator::popToFeed)

    // --- Derived data --------------------------------------------------------------------------

    val trustCache = remember { mutableStateMapOf<String, PlaceFeedAuthorTrust>() }
    val authorKeys = remember(feed.posts, feed.repliesByRoot) {
        buildSet {
            feed.posts.forEach { add(it.pubkey.lowercase()) }
            feed.repliesByRoot.values.forEach { list -> list.forEach { add(it.pubkey.lowercase()) } }
        }
    }
    LaunchedEffect(authorKeys) {
        val missing = authorKeys.filterNot { it in trustCache }
        if (missing.isEmpty()) return@LaunchedEffect
        val resolved = withContext(Dispatchers.IO) {
            missing.associateWith { PlaceFeedTrustResolver.trustForPubkey(appContext, it) }
        }
        trustCache.putAll(resolved)
    }
    val trustSnapshot = trustCache.toMap()
    fun trustOf(pubkey: String) = trustSnapshot[pubkey.lowercase()] ?: PlaceFeedAuthorTrust.NONE

    fun visibleReplies(rootId: String): List<PlaceFeedPost> =
        feed.repliesByRoot[rootId.lowercase()].orEmpty().filter { it.pubkey.lowercase() !in blocked }

    val unblockedTotal = remember(feed.posts, blocked) { feed.posts.count { it.pubkey.lowercase() !in blocked } }
    val visiblePosts = remember(feed.posts, sort, filter, searchText, blocked, feed.repliesByRoot, feed.reactionsByPost, trustSnapshot) {
        PlaceFeedOrganizer.organize(
            posts = feed.posts,
            sort = sort,
            filter = filter,
            query = searchText,
            blockedPubkeys = blocked,
            replyCount = { id -> visibleReplies(id).size },
            reactionCount = { id -> feed.reactionsByPost[id.lowercase()].orEmpty().sumOf { it.count } },
            isTrusted = { post -> trustOf(post.pubkey).isTrusted }
        )
    }

    val nowSeconds = rememberNowSeconds()
    val npubCopiedLabel = stringResource(R.string.place_feed_author_npub)

    val ui = PlaceFeedUi(
        nowSeconds = nowSeconds,
        autoLoadMedia = autoLoadMedia,
        isSending = feed.isSending,
        isMining = isMining && feed.isSending,
        metaFor = { post, parentAuthor ->
            PlaceFeedPostMeta(
                isOwn = feed.isOwn(post.pubkey),
                trust = trustOf(post.pubkey),
                replyCount = if (post.isReply) 0 else visibleReplies(post.id).size,
                reactions = feed.reactionsByPost[post.id.lowercase()].orEmpty(),
                parentAuthor = parentAuthor
            )
        },
        actionsFor = { post, onReply, openThread ->
            val own = feed.isOwn(post.pubkey)
            PlaceFeedPostActions(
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
    )

    fun sendFeedPost() {
        val draft = feedDraft
        manager.sendPost(
            content = draft.text,
            nickname = nickname,
            expiresAtSeconds = draft.expiry.expirationEpochSeconds(),
            identityMode = draft.identityMode,
            attachments = draft.attachments.toList(),
            onComplete = draft.clearOnceSent()
        )
    }

    fun sendReply(root: PlaceFeedPost, draft: PlaceFeedDraft, replyingTo: PlaceFeedPost?) {
        manager.sendPost(
            content = draft.text,
            nickname = nickname,
            expiresAtSeconds = draft.expiry.expirationEpochSeconds(),
            identityMode = draft.identityMode,
            attachments = draft.attachments.toList(),
            replyTo = NostrProtocol.ThreadReference(
                rootEventID = root.id,
                replyEventID = replyingTo?.id,
                replyAuthorPubkey = (replyingTo ?: root).pubkey
            ),
            onComplete = draft.clearOnceSent()
        )
    }

    fun choosePlace(newPlace: PlaceFeedTarget) {
        selection.choose(newPlace)
        navigator.popToFeed()
    }

    // "Use my location": permission, system location and the app toggle, re-synced on resume.
    val locationAccess = rememberPlaceFeedLocationAccess(sources.locationManager)

    val activeChannelPlace = remember(sources.selectedChannel, sources.locationNames, sources.bookmarkNames) {
        sources.activeChannelPlace()
    }

    val opening = selection.isOpening(feed.target)

    BitchatScreenContainer(
        modifier = Modifier.fillMaxSize(),
        applySystemBarInsets = false
    ) {
        val dismiss = onDismiss

        // System back walks the sub-view stack first; only the feed itself lets back close the screen.
        BackHandler(enabled = navigator.canGoBack) { navigator.pop() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.pageTop)
        ) {
            AnimatedContent(
                targetState = currentRoute,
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
                // A composer stays above the navigation bar; a plain list runs on behind it.
                val hasComposer = route == PlaceFeedRoute.Feed || route is PlaceFeedRoute.Thread
                Box(
                    Modifier.windowInsetsPadding(
                        if (hasComposer) WindowInsets.ime.union(WindowInsets.navigationBars) else WindowInsets.ime
                    )
                ) {
                    when (route) {
                        PlaceFeedRoute.Feed -> PlaceFeedTimeline(
                            place = place,
                            opening = opening,
                            state = feed.feedState,
                            initialLoadComplete = feed.initialLoadComplete,
                            error = feed.error,
                            isOnline = isOnline,
                            visiblePosts = visiblePosts,
                            totalPosts = unblockedTotal,
                            query = PlaceFeedQuery(
                                sort = sort,
                                onSortChange = { sort = it },
                                filter = filter,
                                onFilterChange = { filter = it },
                                text = searchText,
                                onTextChange = { searchText = it }
                            ),
                            ui = ui,
                            draft = feedDraft,
                            onSend = ::sendFeedPost,
                            onOpenThread = { navigator.push(PlaceFeedRoute.Thread(it.id)) },
                            onOpenPicker = { navigator.push(PlaceFeedRoute.PlacePicker) },
                            onOpenSettings = { navigator.push(PlaceFeedRoute.Settings) },
                            onRetry = { manager.refresh() },
                            refreshing = pullRefresh.refreshing,
                            onPullRefresh = pullRefresh::start,
                            onDismissError = { manager.clearError() },
                            onClose = dismiss,
                            noPlaceContent = {
                                PlaceFeedPlacePicker(
                                    current = null,
                                    activeChannel = activeChannelPlace,
                                    locationAvailable = locationAvailable,
                                    nearby = sources.availableChannels,
                                    locationNames = sources.locationNames,
                                    bookmarks = sources.bookmarks,
                                    bookmarkNames = sources.bookmarkNames,
                                    locationBlocker = locationAccess.blocker,
                                    onEnableLocation = locationAccess.request,
                                    onRetryLocation = sources.locationManager::refreshChannels,
                                    onPick = ::choosePlace,
                                    onBack = null,
                                    onClose = dismiss,
                                    embedded = true
                                )
                            }
                        )

                        is PlaceFeedRoute.Thread -> {
                            val root = feed.posts.firstOrNull { it.id.equals(route.rootId, ignoreCase = true) }
                                ?.takeIf { it.pubkey.lowercase() !in blocked }
                            // Looked up by this route's root (not the current route), so the view stays
                            // bound to its own draft while animating out.
                            val threadDraft = drafts.thread(route.rootId)
                            val replies = visibleReplies(route.rootId)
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
                                error = feed.error,
                                onDismissError = manager::clearError,
                                onReplyTargetChange = { threadDraft.replyTargetId = it?.id },
                                onSend = { root?.let { sendReply(it, threadDraft, replyTarget) } },
                                onBack = navigator::pop,
                                onClose = dismiss
                            )
                        }

                        PlaceFeedRoute.Settings -> PlaceFeedSettingsView(
                            blockedPubkeys = blocked.sorted(),
                            onUnblock = viewModel::unblockPlaceFeedAuthor,
                            onIncludeNeighborsChanged = { if (place != null) manager.refresh() },
                            onDefaultSortChanged = { sort = it },
                            onDefaultFilterChanged = { filter = it },
                            onBack = navigator::pop,
                            onClose = dismiss
                        )

                        is PlaceFeedRoute.Author -> {
                            val lower = route.pubkey.lowercase()
                            PlaceFeedAuthorView(
                                pubkey = route.pubkey,
                                nickname = route.nickname,
                                trust = trustOf(route.pubkey),
                                isOwn = feed.isOwn(route.pubkey),
                                isBlocked = lower in blocked,
                                postsHere = feed.posts.filter { it.pubkey.equals(lower, ignoreCase = true) },
                                nowSeconds = nowSeconds,
                                onCopyNpub = { copyToClipboard(context, npubCopiedLabel, it) },
                                onBlock = {
                                    val name = route.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"
                                    overlays.pendingBlock = route.pubkey to "@$name#${route.pubkey.takeLast(4).lowercase()}"
                                },
                                onUnblock = { viewModel.unblockPlaceFeedAuthor(route.pubkey) },
                                onOpenPost = { navigator.push(PlaceFeedRoute.Thread(it.id)) },
                                onBack = navigator::pop,
                                onClose = dismiss
                            )
                        }

                        PlaceFeedRoute.PlacePicker -> PlaceFeedPlacePicker(
                            current = place,
                            activeChannel = activeChannelPlace,
                            locationAvailable = locationAvailable,
                            nearby = sources.availableChannels,
                            locationNames = sources.locationNames,
                            bookmarks = sources.bookmarks,
                            bookmarkNames = sources.bookmarkNames,
                            locationBlocker = locationAccess.blocker,
                            onEnableLocation = locationAccess.request,
                            onRetryLocation = sources.locationManager::refreshChannels,
                            onPick = ::choosePlace,
                            onBack = navigator::pop,
                            onClose = dismiss
                        )
                    }
                }
            }
        }
    }

    PlaceFeedSheetOverlayHost(
        overlays = overlays,
        isOwn = feed::isOwn,
        onBlock = { pubkey ->
            viewModel.blockPlaceFeedAuthor(pubkey)
            overlays.pendingBlock = null
            // Whatever was open was about this author; land back on the feed.
            navigator.popToFeed()
        },
        onDelete = { post ->
            manager.deletePost(post)
            overlays.pendingDelete = null
            if (!post.isReply && (currentRoute as? PlaceFeedRoute.Thread)?.rootId == post.id) navigator.pop()
            threadRootId?.let { drafts.thread(it) }
                ?.takeIf { it.replyTargetId.equals(post.id, ignoreCase = true) }
                ?.replyTargetId = null
        }
    )
}
