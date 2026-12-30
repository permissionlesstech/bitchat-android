package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedOrganizer
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedTrustResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The open feed as this user sees it: without [blocked] authors, and with [trust] filled in. */
internal class PlaceFeedReaderView(
    val feed: PlaceFeedManagerState,
    val blocked: Set<String>,
    val trust: Map<String, PlaceFeedAuthorTrust>
) {
    fun trustOf(pubkey: String) = trust[pubkey.lowercase()] ?: PlaceFeedAuthorTrust.NONE

    fun visibleReplies(rootId: String): List<PlaceFeedPost> =
        feed.repliesByRoot[rootId.lowercase()].orEmpty().filter { it.pubkey.lowercase() !in blocked }

    fun metaFor(post: PlaceFeedPost, parentAuthor: String?) = PlaceFeedPostMeta(
        isOwn = feed.isOwn(post.pubkey),
        trust = trustOf(post.pubkey),
        replyCount = if (post.isReply) 0 else visibleReplies(post.id).size,
        reactions = feed.reactionsByPost[post.id.lowercase()].orEmpty(),
        parentAuthor = parentAuthor
    )
}

/** What is known about each author in the feed, looked up off the main thread as they appear. */
@Composable
internal fun rememberAuthorTrust(feed: PlaceFeedManagerState): Map<String, PlaceFeedAuthorTrust> {
    val appContext = LocalContext.current.applicationContext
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
    return trustCache.toMap()
}

/** The posts to list, sorted, filtered and searched as [reading] says. */
@Composable
internal fun rememberVisiblePosts(view: PlaceFeedReaderView, reading: PlaceFeedReadState): List<PlaceFeedPost> {
    val feed = view.feed
    return remember(
        feed.posts,
        reading.sort,
        reading.filter,
        reading.searchText,
        view.blocked,
        feed.repliesByRoot,
        feed.reactionsByPost,
        view.trust
    ) {
        PlaceFeedOrganizer.organize(
            posts = feed.posts,
            sort = reading.sort,
            filter = reading.filter,
            query = reading.searchText,
            blockedPubkeys = view.blocked,
            replyCount = { id -> view.visibleReplies(id).size },
            reactionCount = { id -> feed.reactionsByPost[id.lowercase()].orEmpty().sumOf { it.count } },
            isTrusted = { post -> view.trustOf(post.pubkey).isTrusted }
        )
    }
}
