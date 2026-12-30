package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.nostr.placefeed.PlaceFeedError
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.nostr.placefeed.PlaceFeedState
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget

/** What the manager has loaded and is doing. Each value is read where it is used. */
@Stable
internal class PlaceFeedManagerState(
    target: State<PlaceFeedTarget?>,
    posts: State<List<PlaceFeedPost>>,
    repliesByRoot: State<Map<String, List<PlaceFeedPost>>>,
    reactionsByPost: State<Map<String, List<PlaceFeedReaction>>>,
    feedState: State<PlaceFeedState>,
    initialLoadComplete: State<Boolean>,
    error: State<PlaceFeedError?>,
    isSending: State<Boolean>,
    ownPlacePubkey: State<String?>,
    ownPublicPubkey: State<String?>,
    ownCellPubkeys: State<Map<String, String>>
) {
    val target by target
    val posts by posts
    val repliesByRoot by repliesByRoot
    val reactionsByPost by reactionsByPost
    val feedState by feedState
    val initialLoadComplete by initialLoadComplete
    val error by error
    val isSending by isSending
    private val ownPlacePubkey by ownPlacePubkey
    private val ownPublicPubkey by ownPublicPubkey
    private val ownCellPubkeys by ownCellPubkeys

    fun isOwn(pubkey: String): Boolean {
        val lower = pubkey.lowercase()
        return lower == ownPlacePubkey || lower == ownPublicPubkey || lower in ownCellPubkeys
    }
}

@Composable
internal fun rememberPlaceFeedManagerState(manager: PlaceFeedManager): PlaceFeedManagerState {
    val target = manager.target.collectAsStateWithLifecycle()
    val posts = manager.posts.collectAsStateWithLifecycle()
    val repliesByRoot = manager.repliesByRootId.collectAsStateWithLifecycle()
    val reactionsByPost = manager.reactionsByPostId.collectAsStateWithLifecycle()
    val feedState = manager.state.collectAsStateWithLifecycle()
    val initialLoadComplete = manager.initialLoadComplete.collectAsStateWithLifecycle()
    val error = manager.error.collectAsStateWithLifecycle()
    val isSending = manager.isSending.collectAsStateWithLifecycle()
    val ownPlacePubkey = manager.ownPlacePubkey.collectAsStateWithLifecycle()
    val ownPublicPubkey = manager.ownPublicPubkey.collectAsStateWithLifecycle()
    val ownCellPubkeys = manager.ownCellPubkeys.collectAsStateWithLifecycle()
    return remember {
        PlaceFeedManagerState(
            target = target,
            posts = posts,
            repliesByRoot = repliesByRoot,
            reactionsByPost = reactionsByPost,
            feedState = feedState,
            initialLoadComplete = initialLoadComplete,
            error = error,
            isSending = isSending,
            ownPlacePubkey = ownPlacePubkey,
            ownPublicPubkey = ownPublicPubkey,
            ownCellPubkeys = ownCellPubkeys
        )
    }
}
