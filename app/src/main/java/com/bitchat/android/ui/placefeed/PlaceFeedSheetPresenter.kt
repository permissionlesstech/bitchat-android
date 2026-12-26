package com.bitchat.android.ui.placefeed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.rememberIsOnline
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.drop
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft
import com.bitchat.android.nostr.placefeed.PlaceFeedDraftStore
import com.bitchat.android.nostr.placefeed.PlaceFeedDrafts

/**
 * The Place Feed, end to end. Opened only from the Place Feed button in the top bar.
 *
 * Lifecycle is explicit: the relay subscription starts when this sheet resolves a place (never
 * passively from the chat screen) and is closed when the sheet leaves composition, so nothing
 * keeps listening in the background.
 */
@Composable
fun PlaceFeedSheetPresenter(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    val sheet = rememberPlaceFeedSheetState(viewModel)
    val manager = sheet.manager
    val sources = sheet.sources
    val feed = sheet.feed
    val navigator = sheet.navigator
    val isOnline = rememberIsOnline()
    val isMining by PoWPreferenceManager.isMining.collectAsStateWithLifecycle()
    val autoLoadMedia by PlaceFeedPreferences.autoLoadMedia.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val blockVersion by DataManager.blockListVersionFlow.collectAsStateWithLifecycle()
    val blocked = remember(blockVersion) { viewModel.getBlockedNostrPubkeys() }

    val place = sheet.selection.place
    // Without a place there is no composer, so those drafts are never seen.
    val drafts = remember(place) { place?.let(PlaceFeedDraftStore::of) ?: PlaceFeedDrafts() }
    FollowChangedDraftDefaults(drafts.feed)

    PlaceFeedPlaceEffects(
        sheet.selection, sources, manager, feed, sheet.pullRefresh, onPlaceLost = navigator::popToFeed
    )

    val view = PlaceFeedReaderView(feed = feed, blocked = blocked, trust = rememberAuthorTrust(feed))
    val unblockedTotal = remember(feed.posts, blocked) { feed.posts.count { it.pubkey.lowercase() !in blocked } }
    val visiblePosts = rememberVisiblePosts(view, sheet.reading)
    val ui = placeFeedUi(sheet, view, autoLoadMedia = autoLoadMedia, isMining = isMining)

    // "Use my location": permission, system location and the app toggle, re-synced on resume.
    val locationAccess = rememberPlaceFeedLocationAccess(sources.locationManager)

    val activeChannelPlace = remember(sources.selectedChannel, sources.locationNames, sources.bookmarkNames) {
        sources.activeChannelPlace()
    }

    BitchatScreenContainer(
        modifier = Modifier.fillMaxSize(),
        applySystemBarInsets = false
    ) {
        // System back walks the sub-view stack first; only the feed itself lets back close the screen.
        BackHandler(enabled = navigator.canGoBack) { navigator.pop() }

        PlaceFeedPageHost(navigator) { route, isLeaving ->
            when (route) {
                PlaceFeedRoute.Feed -> PlaceFeedFeedPage(
                    sheet = sheet,
                    place = place,
                    isOnline = isOnline,
                    visiblePosts = visiblePosts,
                    totalPosts = unblockedTotal,
                    ui = ui,
                    draft = drafts.feed,
                    onSend = { manager.sendDraft(drafts.feed, nickname) },
                    onClose = onDismiss,
                    noPlaceContent = {
                        PlaceFeedPickerPage(
                            sheet = sheet,
                            current = null,
                            activeChannel = activeChannelPlace,
                            locationAccess = locationAccess,
                            onBack = null,
                            onClose = onDismiss,
                            embedded = true
                        )
                    }
                )

                is PlaceFeedRoute.Thread -> PlaceFeedThreadPage(
                    sheet = sheet,
                    view = view,
                    rootId = route.rootId,
                    isLeaving = isLeaving,
                    drafts = drafts,
                    ui = ui,
                    onSendReply = { root, draft, replyingTo ->
                        val thread = NostrProtocol.ThreadReference(
                            rootEventID = root.id,
                            replyEventID = replyingTo?.id,
                            replyAuthorPubkey = (replyingTo ?: root).pubkey
                        )
                        manager.sendDraft(draft, nickname, replyTo = thread)
                    },
                    onClose = onDismiss
                )

                PlaceFeedRoute.Settings -> PlaceFeedSettingsView(
                    blockedPubkeys = blocked.sorted(),
                    onUnblock = viewModel::unblockPlaceFeedAuthor,
                    onIncludeNeighborsChanged = { if (place != null) manager.refresh() },
                    onDefaultSortChanged = { sheet.reading.sort = it },
                    onDefaultFilterChanged = { sheet.reading.filter = it },
                    onBack = navigator::pop,
                    onClose = onDismiss
                )

                is PlaceFeedRoute.Author -> PlaceFeedAuthorPage(
                    sheet = sheet,
                    view = view,
                    route = route,
                    isLeaving = isLeaving,
                    nowSeconds = ui.nowSeconds,
                    onUnblock = { viewModel.unblockPlaceFeedAuthor(route.pubkey) },
                    onClose = onDismiss
                )

                PlaceFeedRoute.PlacePicker -> PlaceFeedPickerPage(
                    sheet = sheet,
                    current = place,
                    activeChannel = activeChannelPlace,
                    locationAccess = locationAccess,
                    onBack = navigator::pop,
                    onClose = onDismiss
                )
            }
        }
    }

    PlaceFeedSheetDialogs(sheet, drafts, onBlockAuthor = viewModel::blockPlaceFeedAuthor)
}

/**
 * Changing a default in settings applies to the open feed [draft] too. Only the change: a draft
 * that was found here again keeps the identity it was written under.
 */
@Composable
private fun FollowChangedDraftDefaults(draft: PlaceFeedDraft) {
    LaunchedEffect(draft) {
        PlaceFeedPreferences.postingIdentityMode.drop(1).collect { draft.identityMode = it }
    }
    LaunchedEffect(draft) {
        PlaceFeedPreferences.defaultExpiry.drop(1).collect { draft.expiry = it }
    }
}

/** Block and delete confirmations and the full screen photo, with what a confirmation leads to. */
@Composable
private fun PlaceFeedSheetDialogs(
    sheet: PlaceFeedSheetState,
    drafts: PlaceFeedDrafts,
    onBlockAuthor: (pubkey: String) -> Unit
) {
    val navigator = sheet.navigator
    val currentRoute = navigator.currentRoute
    val threadRootId = (currentRoute as? PlaceFeedRoute.Thread)?.rootId
    PlaceFeedSheetOverlayHost(
        overlays = sheet.overlays,
        isOwn = sheet.feed::isOwn,
        onBlock = { pubkey ->
            onBlockAuthor(pubkey)
            sheet.overlays.pendingBlock = null
            // Whatever was open was about this author; land back on the feed.
            navigator.popToFeed()
        },
        onDelete = { post ->
            sheet.manager.deletePost(post)
            sheet.overlays.pendingDelete = null
            if (!post.isReply && (currentRoute as? PlaceFeedRoute.Thread)?.rootId == post.id) navigator.pop()
            threadRootId?.let { drafts.thread(it) }
                ?.takeIf { it.replyTargetId.equals(post.id, ignoreCase = true) }
                ?.replyTargetId = null
        }
    )
}

@Composable
private fun placeFeedUi(
    sheet: PlaceFeedSheetState,
    view: PlaceFeedReaderView,
    autoLoadMedia: Boolean,
    isMining: Boolean
): PlaceFeedUi {
    val context = LocalContext.current
    val nowSeconds = rememberNowSeconds()
    val npubCopiedLabel = stringResource(R.string.place_feed_author_npub)
    return PlaceFeedUi(
        nowSeconds = nowSeconds,
        autoLoadMedia = autoLoadMedia,
        isSending = sheet.feed.isSending,
        isMining = isMining && sheet.feed.isSending,
        metaFor = view::metaFor,
        actionsFor = { post, onReply, openThread ->
            sheet.postActions(context, npubCopiedLabel, post, onReply, openThread)
        }
    )
}

private fun PlaceFeedManager.sendDraft(
    draft: PlaceFeedDraft,
    nickname: String,
    replyTo: NostrProtocol.ThreadReference? = null
) {
    sendPost(
        content = draft.text,
        nickname = nickname,
        expiresAtSeconds = draft.expiry.expirationEpochSeconds(),
        identityMode = draft.identityMode,
        attachments = draft.attachments.toList(),
        replyTo = replyTo,
        onComplete = draft.clearOnceSent()
    )
}
