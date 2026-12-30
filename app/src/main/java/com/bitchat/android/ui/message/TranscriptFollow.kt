package com.bitchat.android.ui.message

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.reactions.ReactionPickerState
import kotlinx.coroutines.flow.first

/*
 * The effects that keep a transcript on its newest message, or let the reader leave it. They share
 * one flag, whether the transcript is following, and take part in the recomposition of their caller
 * like the LaunchedEffects they consist of.
 */

/** Opens the conversation on its newest message, then moves along with new ones while following. */
@Composable
@NonRestartableComposable
internal fun FollowNewestMessage(
    conversationKey: Any?,
    messages: List<BitchatMessage>,
    listState: LazyListState,
    following: State<Boolean>,
    reactionPicker: ReactionPickerState?,
) {
    val followIncomingMessages by following
    // Track if this is the first time messages are being loaded.
    // Saved across Navigation 3 back-stack disposition so returning from a full-screen
    // destination restores the reader's exact scroll offset instead of jumping back to bottom.
    var hasScrolledToInitialPosition by rememberSaveable(conversationKey) { mutableStateOf(false) }

    // Smart scroll: auto-scroll to bottom for initial load, then follow unless user scrolls away.
    //
    // Keyed on the newest message as well as the count: a timeline at its retention cap evicts its
    // oldest message for every arrival, so its size stops changing while messages keep coming in.
    LaunchedEffect(conversationKey, messages.size, messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) {
            val isFirstLoad = !hasScrolledToInitialPosition
            // Moving the conversation would pull the message out from under the picker.
            if (!isFirstLoad && reactionPicker != null) {
                snapshotFlow { reactionPicker.target }.first { it == null }
            }
            if (isFirstLoad) {
                listState.scrollToItem(0)
                hasScrolledToInitialPosition = true
            } else if (followIncomingMessages) {
                listState.followToLatest()
            }
        }
    }
}

/** The key of the message that anchors the viewport, which is the newest one on screen. */
@Composable
internal fun rememberFirstVisibleAnchorKey(listState: LazyListState): State<Any?> = remember(listState) {
    derivedStateOf {
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val firstIndex = listState.firstVisibleItemIndex
        visibleItems.firstOrNull { it.index == firstIndex }?.key
            ?: visibleItems.firstOrNull()?.key
    }
}

/**
 * Stops following when the reader scrolls away from the latest messages, and starts again when they
 * are back.
 *
 * LazyColumn preserves the anchor key when new items are prepended at index 0, so a burst of
 * >3 messages can shift firstVisibleIndex past 2 before scrollToItem(0) runs without the
 * anchor key changing. Distinguishing that data-prepend shift from any user scroll away
 * (touch drag, fling, mouse wheel, keyboard, or semantics scrollToIndex) keeps follow sticky
 * through message floods without breaking non-touch scroll-away (#568).
 */
@Composable
@NonRestartableComposable
internal fun StopFollowingWhenScrolledAway(
    conversationKey: Any?,
    listState: LazyListState,
    anchorKey: State<Any?>,
    following: MutableState<Boolean>,
    onScrolledUpChanged: ((Boolean) -> Unit)?,
) {
    var followIncomingMessages by following
    val firstVisibleAnchorKey by anchorKey
    // Falls back to listState.firstVisibleItemIndex (restored immediately by LazyListState.Saver)
    // so the pre-layout frame after returning from another destination never falsely reports "at latest".
    val isAtLatest by remember(listState) {
        derivedStateOf {
            val firstVisibleIndex = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index
                ?: listState.firstVisibleItemIndex
            firstVisibleIndex <= 2
        }
    }
    var lastAtLatestAnchorKey by remember(conversationKey) { mutableStateOf<Any?>(null) }
    LaunchedEffect(conversationKey, isAtLatest, firstVisibleAnchorKey, listState.isScrollInProgress) {
        if (isAtLatest) {
            followIncomingMessages = true
            if (firstVisibleAnchorKey != null) {
                lastAtLatestAnchorKey = firstVisibleAnchorKey
            }
            onScrolledUpChanged?.invoke(false)
        } else {
            val shiftedByPrepend = followIncomingMessages &&
                !listState.isScrollInProgress &&
                firstVisibleAnchorKey != null &&
                firstVisibleAnchorKey == lastAtLatestAnchorKey
            if (!shiftedByPrepend) {
                followIncomingMessages = false
                onScrolledUpChanged?.invoke(true)
            }
        }
    }
}

/** Counts what came in below the newest message the reader has had on screen. */
@Composable
@NonRestartableComposable
internal fun CountUnseenMessages(
    conversationKey: Any?,
    messages: List<BitchatMessage>,
    rowKeys: MessageRowKeys,
    myPeerID: String,
    anchorKey: State<Any?>,
    onUnseenCountChanged: ((Int) -> Unit)?,
) {
    val firstVisibleAnchorKey by anchorKey
    // Saved like the scroll position, so what came in while another screen was open counts too.
    var lastSeenID by rememberSaveable(conversationKey) { mutableStateOf<String?>(null) }
    val countedMessages = remember(conversationKey) { arrayOf(emptyList<BitchatMessage>()) }
    LaunchedEffect(conversationKey, messages, firstVisibleAnchorKey) {
        lastSeenID = lastSeenStillThere(before = countedMessages[0], now = messages, lastSeenID)
        countedMessages[0] = messages
        val newestOnScreen = (firstVisibleAnchorKey as? String)?.let(rowKeys::messageIDOf)
        if (newestOnScreen != null && isNewer(messages, newestOnScreen, lastSeenID)) lastSeenID = newestOnScreen
        onUnseenCountChanged?.invoke(
            countUnseenBelow(messages, lastSeenID) { it.isFromSelf(myPeerID) }
        )
    }
}

/** Scrolls to the newest message only when explicitly toggled after mount (never on initial remount). */
@Composable
@NonRestartableComposable
internal fun ScrollToNewestWhenToggled(
    forceScrollToBottom: Boolean,
    conversationKey: Any?,
    messages: List<BitchatMessage>,
    listState: LazyListState,
    following: MutableState<Boolean>,
) {
    var lastHandledForceScroll by rememberSaveable(conversationKey) { mutableStateOf(forceScrollToBottom) }
    LaunchedEffect(forceScrollToBottom) {
        if (forceScrollToBottom != lastHandledForceScroll) {
            lastHandledForceScroll = forceScrollToBottom
            if (messages.isNotEmpty()) {
                // With reverseLayout=true and reversed data, latest is at index 0
                following.value = true
                listState.followToLatest()
            }
        }
    }
}
