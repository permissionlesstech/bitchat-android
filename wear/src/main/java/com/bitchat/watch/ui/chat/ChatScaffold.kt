package com.bitchat.watch.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ScreenScaffold
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.watch.ui.WearHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * The shared chat body for global chat and DM threads, following the classic messenger
 * pattern: a TransformingLazyColumn message list (native Wear center-scaling/fade, rotary,
 * scrollbar) with the header and action bar as floating overlays that get out of the way
 * while scrolling up into history and return on a deliberate reverse scroll; at the newest message
 * they are always visible.
 *
 * The list's contentPadding is CONSTANT and both overlays are layout-neutral, so showing or
 * hiding them never changes the scroll geometry. Earlier revisions animated the bottom
 * clearance and resized the header in the layout path, which shifted content under the
 * user's finger mid-gesture (felt as "resistance") and fed back into the dock detection.
 */
@Composable
fun ChatScaffold(
    /** The conversation as stored, reaction messages included. */
    timeline: List<BitchatMessage>,
    myPeerID: String,
    emptyText: String,
    voice: VoiceNoteController,
    onOpenImage: (String) -> Unit,
    header: @Composable (expanded: Boolean) -> Unit,
    actionBar: @Composable () -> Unit
) {
    // Reactions travel as messages; only the messages people wrote are shown as rows.
    val reactionAggregator = remember { ReactionAggregator() }
    val shown = remember(timeline, myPeerID) {
        reactionAggregator.timeline(timeline, isOwn = { it.isFromSelf(myPeerID) })
    }
    val messages = shown.messages
    val reactions = shown.summary
    val chatRowKeys = remember { ChatRowKeys() }
    val rowKeys = remember(messages) { chatRowKeys.of(messages) }
    val columnState = rememberTransformingLazyColumnState()

    // Haptics on incoming messages.
    val context = LocalContext.current
    var previousCount by remember { mutableStateOf(messages.size) }
    LaunchedEffect(messages.size) {
        if (messages.size > previousCount) {
            val last = messages.lastOrNull()
            if (last != null && last.senderPeerID != myPeerID) {
                WearHaptics.knock(context)
            }
        }
        previousCount = messages.size
    }

    // Follow intent is changed only by an actual user scroll away from the newest item or by
    // reaching the end again. A new item temporarily makes canScrollForward true before layout;
    // treating that transient range change as user intent breaks automatic following.
    var scrollIntent by remember { mutableStateOf(ChatScrollIntentState()) }
    val density = LocalDensity.current
    val scrollConnection = remember(columnState, density) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // Both Wear rotary and touch dispatch consumed movement here. Positive list
                // movement is toward newer messages. Layout changes never enter this path.
                scrollIntent = updatedChatScrollIntent(
                    current = scrollIntent,
                    deltaDp = -consumed.y / density.density,
                    isUserInput = source == NestedScrollSource.UserInput,
                    atNewest = !columnState.canScrollForward
                )
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(columnState) {
        snapshotFlow {
            !columnState.canScrollForward && !columnState.isScrollInProgress
        }.collect { atNewest ->
            if (atNewest) scrollIntent = ChatScrollIntentState()
        }
    }

    // Stick to bottom when the user has not intentionally moved into history. The conversation
    // opens there; only what arrives after that pushes it up.
    var hasOpened by remember { mutableStateOf(false) }
    var fitsDisplay by remember { mutableStateOf(false) }
    val reduceMotion = LocalReduceMotion.current
    LaunchedEffect(columnState, messages.size) {
        if (messages.isNotEmpty() && scrollIntent.followsNewest) {
            val expectedSingleMessageKey = rowKeys.singleOrNull()
            scrollToNewestAfterItemsMeasured(
                expectedItemCount = messages.size,
                expectedSingleMessageKey = expectedSingleMessageKey,
                measuredLayouts = snapshotFlow {
                    val layoutInfo = columnState.layoutInfo
                    MeasuredChatLayout(
                        itemCount = layoutInfo.totalItemsCount,
                        singleVisibleItemKey = if (expectedSingleMessageKey != null) {
                            layoutInfo.visibleItems.singleOrNull()?.key
                        } else {
                            null
                        }
                    )
                }
            ) {
                val eased = hasOpened && !reduceMotion
                val fitDisplay = fitsDisplay
                fitsDisplay = !columnState.canScrollForward && !columnState.canScrollBackward
                // The message that fills the display first moves the others up to the top edge.
                // A scroll would end that animation where it is, so it comes after.
                if (eased && fitDisplay && !fitsDisplay) {
                    animate(0f, 1f, animationSpec = tween(BitchatMotion.STANDARD_MS)) { _, _ -> }
                }
                // Do not seize the list from an active drag/crown gesture, or follow an
                // append whose measurement completed after the user entered history.
                var hasArrived = false
                while (!hasArrived) {
                    try {
                        followNewestWhenIdle(
                            scrolling = snapshotFlow { columnState.isScrollInProgress },
                            shouldFollow = { scrollIntent.followsNewest }
                        ) {
                            columnState.scrollToNewest(eased)
                            hasOpened = true
                        }
                        hasArrived = true
                    } catch (_: CancellationException) {
                        // A touch or the crown stopped the list on its way. It goes on once that
                        // lets go, unless the user has turned to older messages meanwhile.
                        currentCoroutineContext().ensureActive()
                        // What took over only starts to scroll now; until then it seems idle.
                        withFrameNanos { }
                    }
                }
            }
        }
    }

    ChatBody(
        messages = messages,
        rowKeys = rowKeys,
        reactions = reactions.byMessageID,
        myPeerID = myPeerID,
        emptyText = emptyText,
        voice = voice,
        onOpenImage = onOpenImage,
        columnState = columnState,
        controlsVisible = scrollIntent.controlsVisible,
        header = header,
        actionBar = actionBar,
        modifier = Modifier.fillMaxSize().nestedScroll(scrollConnection)
    )
}

internal data class MeasuredChatLayout(
    val itemCount: Int,
    val singleVisibleItemKey: Any?
)

internal data class ChatScrollIntentState(
    val followsNewest: Boolean = true,
    val controlsVisible: Boolean = true,
    val reversalDp: Float = 0f
)

internal fun updatedChatScrollIntent(
    current: ChatScrollIntentState,
    deltaDp: Float,
    isUserInput: Boolean,
    atNewest: Boolean
): ChatScrollIntentState {
    if (atNewest) return ChatScrollIntentState()
    if (!isUserInput || !deltaDp.isFinite() || deltaDp == 0f) return current
    // Hysteresis measures net travel opposite the current controls state, not the sum of
    // tiny back-and-forth movements. Keep it across discrete crown ticks and idle periods.
    val reversal = (current.reversalDp + if (current.controlsVisible) -deltaDp else deltaDp)
        .coerceAtLeast(0f)
    val threshold = if (current.controlsVisible) 12f else 24f
    val toggle = reversal >= threshold
    return current.copy(
        followsNewest = current.followsNewest && deltaDp >= 0f,
        controlsVisible = if (toggle) !current.controlsVisible else current.controlsVisible,
        reversalDp = if (toggle) 0f else reversal
    )
}

internal suspend fun scrollToNewestAfterItemsMeasured(
    expectedItemCount: Int,
    expectedSingleMessageKey: Any?,
    measuredLayouts: Flow<MeasuredChatLayout>,
    scrollToEnd: suspend () -> Unit
) {
    measuredLayouts.first { layout ->
        layout.itemCount >= expectedItemCount &&
            (expectedSingleMessageKey == null ||
                layout.singleVisibleItemKey == expectedSingleMessageKey)
    }
    scrollToEnd()
}

internal suspend fun followNewestWhenIdle(
    scrolling: Flow<Boolean>,
    shouldFollow: () -> Boolean,
    scrollToEnd: suspend () -> Unit
) {
    scrolling.first { !it }
    if (shouldFollow()) scrollToEnd()
}

/**
 * Scrolls to the end of the range, exactly: animateScrollToItem stops as soon as the item is
 * partially visible, which left the last message cropped.
 *
 * A drag or the crown takes the list over at any point of an [eased] scroll. More than a few new
 * messages at once are jumped to.
 */
internal suspend fun TransformingLazyColumnState.scrollToNewest(eased: Boolean) {
    // Nothing to do while all of it fits, and a scroll would cut short the rows making room.
    if (!canScrollForward) return
    scroll {
        val isNear = distanceToEnd().let { it != null && it > 0f }
        if (eased && isNear) {
            var left = 1f
            animate(0f, 1f, animationSpec = tween(BitchatMotion.EMPHASIZED_MS)) { progress, _ ->
                // Measured anew on each frame: rows change height as they travel up the display.
                scrollBy((distanceToEnd() ?: 0f) * (1f - (1f - progress) / left))
                left = 1f - progress
            }
        }
        // Not Float.MAX_VALUE: the list adds a row's offset to it as an Int, which overflows and
        // ends at the oldest message when that offset is negative.
        do {
            val moved = scrollBy(FAR_PX)
        } while (canScrollForward && moved > 0f)
    }
}

/** How far the end of the list is below its resting place, or null if too many rows are between. */
private fun TransformingLazyColumnState.distanceToEnd(): Float? {
    val info = layoutInfo
    val rows = info.visibleItems
    val last = rows.lastOrNull() ?: return null
    val hidden = info.totalItemsCount - 1 - last.index
    if (hidden > MAX_EASED_ROWS) return null
    // Rows not reached yet count as an average one; the next frames correct it.
    val average = rows.sumOf { it.transformedHeight } / rows.size
    val restingBottom = info.viewportSize.height - info.afterContentPadding
    return (last.offset + last.transformedHeight + hidden * average - restingBottom).toFloat()
}

private const val MAX_EASED_ROWS = 6
private const val FAR_PX = 1_000_000f

@Composable
private fun ChatBody(
    messages: List<BitchatMessage>,
    rowKeys: List<String>,
    reactions: Map<String, List<MessageReaction>>,
    myPeerID: String,
    emptyText: String,
    voice: VoiceNoteController,
    onOpenImage: (String) -> Unit,
    columnState: TransformingLazyColumnState,
    controlsVisible: Boolean,
    header: @Composable (expanded: Boolean) -> Unit,
    actionBar: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val slideToCancel = remember { SlideToCancel() }
    val hoveringCancel = voice.isHolding && slideToCancel.isHovering
    val magnet = slideToCancel.magnet()
    CancelTargetTicks(isHovering = hoveringCancel, isHolding = voice.isHolding)

    // Under the open recording view the chat is out of reach for screen readers as well.
    val covered = if (voice.isOpen) Modifier.clearAndSetSemantics { } else Modifier

    Box(
        modifier = modifier
            .fillMaxSize()
            .endsRecordingOnLift(voice, slideToCancel)
    ) {
        // The chat header owns the top of the display, so the app-wide TimeText stays hidden.
        ScreenScaffold(scrollState = columnState, modifier = covered, timeText = {}) { scaffoldPadding ->
            ChatMessageColumn(
                messages = messages,
                rowKeys = rowKeys,
                reactions = reactions,
                myPeerID = myPeerID,
                emptyText = emptyText,
                onOpenImage = onOpenImage,
                columnState = columnState,
                isCovered = voice.isOpen,
                scaffoldPadding = scaffoldPadding
            )
        }

        // The header stays put and shrinks to its dense form instead of disappearing;
        // as an overlay its size animation never touches the list's scroll geometry.
        Box(
            modifier = covered
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            header(controlsVisible)
        }

        AnimatedVisibility(
            visible = controlsVisible,
            modifier = covered.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(BitchatMotion.STANDARD_MS)
            ) + fadeIn(animationSpec = tween(BitchatMotion.STANDARD_MS)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(BitchatMotion.STANDARD_MS)
            ) + fadeOut(animationSpec = tween(BitchatMotion.STANDARD_MS))
        ) {
            Box(modifier = Modifier.padding(bottom = 10.dp)) {
                actionBar()
            }
        }

        VoiceRecordOverlay(
            voice = voice,
            hoveringCancel = hoveringCancel,
            proximity = magnet.proximity,
            magnetPull = magnet.pull,
            onCancelBounds = { slideToCancel.cancelBounds = it }
        )
    }
}
