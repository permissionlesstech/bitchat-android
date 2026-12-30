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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft
import com.bitchat.android.nostr.placefeed.PlaceFeedDraftStore
import com.bitchat.android.nostr.placefeed.PlaceFeedDrafts
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.rememberIsOnline
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedOrganizer
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedTrustResolver
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    val locationManager = remember { LocationChannelManager.getInstance(context) }
    val bookmarksStore = remember { GeohashBookmarksStore.getInstance(context) }

    // Location context (read-only unless the user taps "Enable location").
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val permissionState by locationManager.permissionState.collectAsStateWithLifecycle()
    val locationEnabled by locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()
    val availableChannels by locationManager.availableChannels.collectAsStateWithLifecycle()
    val locationNames by locationManager.locationNames.collectAsStateWithLifecycle()
    val isLoadingLocation by locationManager.isLoadingLocation.collectAsStateWithLifecycle()
    val bookmarks by bookmarksStore.bookmarks.collectAsStateWithLifecycle()
    val bookmarkNames by bookmarksStore.bookmarkNames.collectAsStateWithLifecycle()
    val locationAvailable = permissionState == LocationChannelManager.PermissionState.AUTHORIZED && locationEnabled

    // Feed state.
    val target by manager.target.collectAsStateWithLifecycle()
    val posts by manager.posts.collectAsStateWithLifecycle()
    val repliesByRoot by manager.repliesByRootId.collectAsStateWithLifecycle()
    val reactionsByPost by manager.reactionsByPostId.collectAsStateWithLifecycle()
    val feedState by manager.state.collectAsStateWithLifecycle()
    val initialLoadComplete by manager.initialLoadComplete.collectAsStateWithLifecycle()
    val error by manager.error.collectAsStateWithLifecycle()
    val isOnline = rememberIsOnline()
    val isSending by manager.isSending.collectAsStateWithLifecycle()
    val ownPlacePubkey by manager.ownPlacePubkey.collectAsStateWithLifecycle()
    val ownPublicPubkey by manager.ownPublicPubkey.collectAsStateWithLifecycle()
    val ownCellPubkeys by manager.ownCellPubkeys.collectAsStateWithLifecycle()
    val isMining by PoWPreferenceManager.isMining.collectAsStateWithLifecycle()
    val autoLoadMedia by PlaceFeedPreferences.autoLoadMedia.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val blockVersion by DataManager.blockListVersionFlow.collectAsStateWithLifecycle()
    val blocked = remember(blockVersion) { viewModel.getBlockedNostrPubkeys() }

    // The place this sheet is showing. Local, so a stale manager target from an earlier session
    // is never mistaken for a choice the user made now. Resolved during the first composition
    // (not in an effect) so the very first frame already shows the feed rather than flashing the
    // place picker.
    var place by remember {
        mutableStateOf(
            resolveInitialPlace(
                selectedChannel = selectedChannel,
                locationManager = locationManager,
                locationAvailable = locationAvailable,
                locationNames = locationNames,
                bookmarkNames = bookmarkNames,
                availableChannels = availableChannels
            )
        )
    }
    var userChosePlace by remember { mutableStateOf(false) }
    var sawTargetForPlace by remember { mutableStateOf(false) }
    // The geohash this sheet has actually opened on the manager. Until it matches [place], the
    // manager may still hold an earlier session's posts, so the feed shows its loading state.
    var openedGeohash by remember { mutableStateOf<String?>(null) }
    // Location is on but nearby cells have not arrived yet: show the feed loading rather than
    // flashing the picker for the moment the one-off refresh takes.
    var awaitingLocation by remember { mutableStateOf(place == null && locationAvailable) }

    // Read state, seeded from the defaults in settings.
    var sort by remember { mutableStateOf(PlaceFeedPreferences.defaultSort.value) }
    var filter by remember { mutableStateOf(PlaceFeedPreferences.defaultFilter.value) }
    var searchText by remember { mutableStateOf("") }

    // Navigation.
    val backStack = remember { mutableStateListOf<PlaceFeedRoute>(PlaceFeedRoute.Feed) }
    var navigatingBack by remember { mutableStateOf(false) }
    fun push(route: PlaceFeedRoute) {
        // What failed on one page is no news on the next.
        manager.clearError()
        navigatingBack = false
        backStack.add(route)
    }
    fun pop() {
        if (backStack.size > 1) {
            manager.clearError()
            navigatingBack = true
            backStack.removeAt(backStack.lastIndex)
        }
    }
    fun popToFeed() {
        navigatingBack = true
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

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
    val currentRoute = backStack.last()
    val threadRootId = (currentRoute as? PlaceFeedRoute.Thread)?.rootId

    // Pull-to-refresh: ends when the re-requested backlog completes (EOSE, the manager's bounded
    // fallback, or an immediate no-relay result), never later than PULL_REFRESH_TIMEOUT_MS.
    val refreshScope = rememberCoroutineScope()
    var pullRefreshing by remember { mutableStateOf(false) }
    var pullRefreshJob by remember { mutableStateOf<Job?>(null) }
    fun pullRefresh() {
        if (pullRefreshing) return
        pullRefreshing = true
        pullRefreshJob = refreshScope.launch {
            try {
                coroutineScope {
                    // Keep the indicator up long enough to read as an answer to the pull.
                    val minimumShown = launch { delay(PULL_REFRESH_MIN_SHOWN_MS) }
                    manager.refresh(preserveTimeline = true)
                    withTimeoutOrNull(PULL_REFRESH_TIMEOUT_MS) {
                        combine(manager.initialLoadComplete, manager.target) { loaded, current ->
                            loaded || current == null
                        }.first { it }
                    }
                    minimumShown.join()
                }
            } finally {
                pullRefreshing = false
            }
        }
    }

    // Confirmations.
    var pendingBlock by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingDelete by remember { mutableStateOf<PlaceFeedPost?>(null) }

    /** The photo shown full screen, and its post, whose other loaded photos are a swipe away. */
    var openPhoto by remember { mutableStateOf<Pair<PlaceFeedPost, PlaceFeedPhoto>?>(null) }

    // --- Lifecycle -----------------------------------------------------------------------------

    // Opening the sheet is the explicit user action that allows a one-off refresh of nearby cells.
    LaunchedEffect(Unit) {
        if (locationAvailable) locationManager.refreshChannels()
    }

    LaunchedEffect(awaitingLocation) {
        if (!awaitingLocation) return@LaunchedEffect
        withTimeoutOrNull(LOCATION_WAIT_MS) {
            snapshotFlow { isLoadingLocation }.first { it }
            snapshotFlow { isLoadingLocation }.first { !it }
        }
        awaitingLocation = false
    }

    // Resolve a starting place: the active location channel, else the building cell when location
    // is on. Otherwise the sheet asks the user to pick one.
    LaunchedEffect(selectedChannel, availableChannels, locationAvailable, userChosePlace) {
        if (userChosePlace || place != null) return@LaunchedEffect
        place = resolveInitialPlace(
            selectedChannel = selectedChannel,
            locationManager = locationManager,
            locationAvailable = locationAvailable,
            locationNames = locationNames,
            bookmarkNames = bookmarkNames,
            availableChannels = availableChannels
        )
    }

    LaunchedEffect(place) {
        // A pull on the previous place has nothing left to answer.
        pullRefreshJob?.cancel()
        val p = place ?: return@LaunchedEffect
        sawTargetForPlace = false
        manager.openPlace(
            geohash = p.geohash,
            locationName = p.locationName,
            isLiveDerived = p.isLiveDerived,
            isTeleported = p.isTeleported
        )
        // A live-derived place without a valid location token is refused by the manager.
        if (manager.target.value?.geohash != p.geohash) {
            place = null
            userChosePlace = true
        } else {
            openedGeohash = p.geohash
        }
    }

    // If live location is revoked mid-session the manager drops the target; follow it.
    LaunchedEffect(target, place) {
        val p = place ?: return@LaunchedEffect
        if (target?.geohash == p.geohash) {
            sawTargetForPlace = true
        } else if (target == null && sawTargetForPlace) {
            place = null
            userChosePlace = true
            popToFeed()
        }
    }

    DisposableEffect(manager) {
        onDispose { manager.close() }
    }

    // --- Derived data --------------------------------------------------------------------------

    val trustCache = remember { mutableStateMapOf<String, PlaceFeedAuthorTrust>() }
    val authorKeys = remember(posts, repliesByRoot) {
        buildSet {
            posts.forEach { add(it.pubkey.lowercase()) }
            repliesByRoot.values.forEach { list -> list.forEach { add(it.pubkey.lowercase()) } }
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
        repliesByRoot[rootId.lowercase()].orEmpty().filter { it.pubkey.lowercase() !in blocked }

    val unblockedTotal = remember(posts, blocked) { posts.count { it.pubkey.lowercase() !in blocked } }
    val visiblePosts = remember(posts, sort, filter, searchText, blocked, repliesByRoot, reactionsByPost, trustSnapshot) {
        PlaceFeedOrganizer.organize(
            posts = posts,
            sort = sort,
            filter = filter,
            query = searchText,
            blockedPubkeys = blocked,
            replyCount = { id -> visibleReplies(id).size },
            reactionCount = { id -> reactionsByPost[id.lowercase()].orEmpty().sumOf { it.count } },
            isTrusted = { post -> trustOf(post.pubkey).isTrusted }
        )
    }

    fun isOwn(pubkey: String): Boolean {
        val lower = pubkey.lowercase()
        return lower == ownPlacePubkey || lower == ownPublicPubkey || lower in ownCellPubkeys
    }

    val nowSeconds = rememberNowSeconds()
    val npubCopiedLabel = stringResource(R.string.place_feed_author_npub)

    val ui = PlaceFeedUi(
        nowSeconds = nowSeconds,
        autoLoadMedia = autoLoadMedia,
        isSending = isSending,
        isMining = isMining && isSending,
        metaFor = { post, parentAuthor ->
            PlaceFeedPostMeta(
                isOwn = isOwn(post.pubkey),
                trust = trustOf(post.pubkey),
                replyCount = if (post.isReply) 0 else visibleReplies(post.id).size,
                reactions = reactionsByPost[post.id.lowercase()].orEmpty(),
                parentAuthor = parentAuthor
            )
        },
        actionsFor = { post, onReply, openThread ->
            val own = isOwn(post.pubkey)
            PlaceFeedPostActions(
                onOpenThread = if (openThread && !post.isReply) {
                    { push(PlaceFeedRoute.Thread(post.id)) }
                } else {
                    null
                },
                onReply = onReply,
                onOpenAuthor = { push(PlaceFeedRoute.Author(post.pubkey, post.nickname)) },
                onToggleReaction = { emoji -> manager.toggleReaction(emoji, post) },
                onDelete = if (own) ({ pendingDelete = post }) else null,
                onBlock = if (!own) ({ pendingBlock = post.pubkey to "@${post.displayName}" }) else null,
                onCopyText = { copyToClipboard(context, "post", post.content) },
                onOpenPhoto = { photo -> openPhoto = post to photo },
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
        userChosePlace = true
        place = newPlace
        popToFeed()
    }

    // "Use my location": permission, system location and the app toggle, re-synced on resume.
    val locationAccess = rememberPlaceFeedLocationAccess(locationManager)

    val activeChannelPlace = remember(selectedChannel, locationNames, bookmarkNames) {
        (selectedChannel as? ChannelID.Location)?.let { location ->
            placeOf(location.channel, locationManager, locationNames, bookmarkNames)
        }
    }

    val opening = place?.let { p -> openedGeohash != p.geohash || target?.geohash != p.geohash }
        ?: (awaitingLocation && !userChosePlace)

    // --- UI ------------------------------------------------------------------------------------

    BitchatScreenContainer(
        modifier = Modifier.fillMaxSize(),
        applySystemBarInsets = false
    ) {
        val dismiss = onDismiss

        // System back walks the sub-view stack first; only the feed itself lets back close the screen.
        BackHandler(enabled = backStack.size > 1) { pop() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.pageTop)
        ) {
            AnimatedContent(
                targetState = currentRoute,
                transitionSpec = {
                    val direction = if (navigatingBack) -1 else 1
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
                val isLeaving = route != currentRoute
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
                            state = feedState,
                            initialLoadComplete = initialLoadComplete,
                            error = error,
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
                            onOpenThread = { push(PlaceFeedRoute.Thread(it.id)) },
                            onOpenPicker = { push(PlaceFeedRoute.PlacePicker) },
                            onOpenSettings = { push(PlaceFeedRoute.Settings) },
                            onRetry = { manager.refresh() },
                            refreshing = pullRefreshing,
                            onPullRefresh = ::pullRefresh,
                            onDismissError = { manager.clearError() },
                            onClose = dismiss,
                            noPlaceContent = {
                                PlaceFeedPlacePicker(
                                    current = null,
                                    activeChannel = activeChannelPlace,
                                    locationAvailable = locationAvailable,
                                    nearby = availableChannels,
                                    locationNames = locationNames,
                                    bookmarks = bookmarks,
                                    bookmarkNames = bookmarkNames,
                                    locationBlocker = locationAccess.blocker,
                                    onEnableLocation = locationAccess.request,
                                    onRetryLocation = locationManager::refreshChannels,
                                    onPick = ::choosePlace,
                                    onBack = null,
                                    onClose = dismiss,
                                    embedded = true
                                )
                            }
                        )

                        is PlaceFeedRoute.Thread -> {
                            val root = heldWhile(
                                isLeaving,
                                posts.firstOrNull { it.id.equals(route.rootId, ignoreCase = true) }
                                    ?.takeIf { it.pubkey.lowercase() !in blocked }
                            )
                            // Looked up by this route's root (not the current route), so the view stays
                            // bound to its own draft while animating out.
                            val threadDraft = drafts.thread(route.rootId)
                            val replies = heldWhile(isLeaving, visibleReplies(route.rootId))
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
                                error = error,
                                onDismissError = manager::clearError,
                                onReplyTargetChange = { threadDraft.replyTargetId = it?.id },
                                onSend = { if (!isLeaving) root?.let { sendReply(it, threadDraft, replyTarget) } },
                                onBack = ::pop,
                                onClose = dismiss
                            )
                        }

                        PlaceFeedRoute.Settings -> PlaceFeedSettingsView(
                            blockedPubkeys = blocked.sorted(),
                            onUnblock = viewModel::unblockPlaceFeedAuthor,
                            onIncludeNeighborsChanged = { if (place != null) manager.refresh() },
                            onDefaultSortChanged = { sort = it },
                            onDefaultFilterChanged = { filter = it },
                            onBack = ::pop,
                            onClose = dismiss
                        )

                        is PlaceFeedRoute.Author -> {
                            val lower = route.pubkey.lowercase()
                            PlaceFeedAuthorView(
                                pubkey = route.pubkey,
                                nickname = route.nickname,
                                trust = trustOf(route.pubkey),
                                isOwn = isOwn(route.pubkey),
                                isBlocked = heldWhile(isLeaving, lower in blocked),
                                postsHere = heldWhile(
                                    isLeaving,
                                    posts.filter { it.pubkey.equals(lower, ignoreCase = true) }
                                ),
                                nowSeconds = nowSeconds,
                                onCopyNpub = { copyToClipboard(context, npubCopiedLabel, it) },
                                onBlock = {
                                    val name = route.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"
                                    pendingBlock = route.pubkey to "@$name#${route.pubkey.takeLast(4).lowercase()}"
                                },
                                onUnblock = { viewModel.unblockPlaceFeedAuthor(route.pubkey) },
                                onOpenPost = { push(PlaceFeedRoute.Thread(it.id)) },
                                onBack = ::pop,
                                onClose = dismiss
                            )
                        }

                        PlaceFeedRoute.PlacePicker -> PlaceFeedPlacePicker(
                            current = place,
                            activeChannel = activeChannelPlace,
                            locationAvailable = locationAvailable,
                            nearby = availableChannels,
                            locationNames = locationNames,
                            bookmarks = bookmarks,
                            bookmarkNames = bookmarkNames,
                            locationBlocker = locationAccess.blocker,
                            onEnableLocation = locationAccess.request,
                            onRetryLocation = locationManager::refreshChannels,
                            onPick = ::choosePlace,
                            onBack = ::pop,
                            onClose = dismiss
                        )
                    }
                }
            }
        }
    }

    openPhoto?.let { (post, photo) ->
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
            onClose = { openPhoto = null }
        )
    }

    pendingBlock?.let { (pubkey, label) ->
        PaperAlertDialog(
            onDismissRequest = { pendingBlock = null },
            title = stringResource(R.string.place_feed_block_confirm_title, label),
            text = stringResource(R.string.place_feed_block_confirm_body),
            confirm = PaperDialogAction(
                text = stringResource(R.string.place_feed_action_block),
                style = PaperButtonStyle.Destructive,
                onClick = {
                    viewModel.blockPlaceFeedAuthor(pubkey)
                    pendingBlock = null
                    // Whatever was open was about this author; land back on the feed.
                    popToFeed()
                }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { pendingBlock = null }
            )
        )
    }

    pendingDelete?.let { post ->
        PaperAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = stringResource(
                if (post.isReply) R.string.place_feed_delete_reply_title else R.string.place_feed_delete_post_title
            ),
            text = stringResource(R.string.place_feed_delete_body),
            confirm = PaperDialogAction(
                text = stringResource(R.string.place_feed_action_delete),
                style = PaperButtonStyle.Destructive,
                onClick = {
                    manager.deletePost(post)
                    pendingDelete = null
                    if (!post.isReply && (currentRoute as? PlaceFeedRoute.Thread)?.rootId == post.id) pop()
                    threadRootId?.let { drafts.thread(it) }
                        ?.takeIf { it.replyTargetId.equals(post.id, ignoreCase = true) }
                        ?.replyTargetId = null
                }
            ),
            dismiss = PaperDialogAction(
                text = stringResource(android.R.string.cancel),
                style = PaperButtonStyle.Text,
                onClick = { pendingDelete = null }
            )
        )
    }
}

/** [value], or while [isHeld] the last one from before that. */
@Composable
private fun <T> heldWhile(isHeld: Boolean, value: T): T {
    val held = remember { mutableListOf(value) }
    if (!isHeld) held[0] = value
    return held[0]
}

/** How long the sheet waits for nearby cells before falling back to the place picker. */
private const val LOCATION_WAIT_MS = 4_000L

/** Upper bound on the pull indicator; the manager's own EOSE fallback normally ends it first. */
private const val PULL_REFRESH_TIMEOUT_MS = 12_000L

/** Shortest time the pull indicator stays up, so an instant answer does not flicker. */
private const val PULL_REFRESH_MIN_SHOWN_MS = 500L

/** The place of the selected location [channel], with its name if that is known. */
internal fun placeOf(
    channel: GeohashChannel,
    locationManager: LocationChannelManager,
    locationNames: Map<GeohashChannelLevel, String>,
    bookmarkNames: Map<String, String>
): PlaceFeedTarget {
    val live = locationManager.isSelectedChannelLiveDerived(channel)
    return PlaceFeedTarget(
        geohash = channel.geohash,
        locationName = if (live) locationNames[channel.level] else bookmarkNames[channel.geohash],
        isLiveDerived = live,
        isTeleported = !live
    )
}

private fun resolveInitialPlace(
    selectedChannel: ChannelID?,
    locationManager: LocationChannelManager,
    locationAvailable: Boolean,
    locationNames: Map<GeohashChannelLevel, String>,
    bookmarkNames: Map<String, String>,
    availableChannels: List<com.bitchat.android.geohash.GeohashChannel>
): PlaceFeedTarget? {
    if (selectedChannel is ChannelID.Location) {
        return placeOf(selectedChannel.channel, locationManager, locationNames, bookmarkNames)
    }
    if (!locationAvailable) return null
    val building = availableChannels.firstOrNull { it.level == GeohashChannelLevel.BUILDING } ?: return null
    return PlaceFeedTarget(
        geohash = building.geohash,
        locationName = locationNames[GeohashChannelLevel.BUILDING] ?: locationNames[GeohashChannelLevel.BLOCK],
        isLiveDerived = true,
        isTeleported = false
    )
}
