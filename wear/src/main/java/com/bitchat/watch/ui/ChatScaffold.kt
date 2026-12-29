package com.bitchat.watch.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.ui.MessageRuns
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.theme.ChatVisualTokens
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
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val transformationSpec = rememberTransformationSpec()
    val isScreenRound = LocalConfiguration.current.isScreenRound
    val headerClearance = with(LocalDensity.current) {
        maxOf(40.dp, 24.dp + (14f * 1.3f).sp.toDp() / 2 + 6.dp)
    }
    // Slide-to-cancel: while holding to record, the finger's position is tracked globally; the
    // overlay's mic button reports its bounds and becomes the cancel target when the
    // finger hovers it (with generous slack so the snap engages on approach).
    var cancelBounds by remember { mutableStateOf<Rect?>(null) }
    var fingerPos by remember { mutableStateOf(Offset.Zero) }
    var fingerActive by remember { mutableStateOf(false) }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val hoveringCancel = voice.isHolding && fingerActive &&
        cancelBounds?.inflate(CANCEL_HOVER_SLANT_PX)?.contains(fingerPos) == true

    // Magnetic attraction: as the finger approaches the target (but is not on it yet), the
    // button leans toward the finger and blushes red in proportion to the closeness;
    // only actually entering the activation zone snaps it into full cancel mode.
    val cancelCenter = cancelBounds?.center
    val proximity: Float
    val magnetPull: Offset
    if (fingerActive && cancelCenter != null) {
        val toFinger = fingerPos - cancelCenter
        val dist = toFinger.getDistance()
        proximity = ((MAGNET_OUTER_PX - dist) / (MAGNET_OUTER_PX - MAGNET_INNER_PX))
            .coerceIn(0f, 1f)
        magnetPull = if (dist > 1f) toFinger * (proximity * MAGNET_PULL_PX / dist)
        else Offset.Zero
    } else {
        proximity = 0f
        magnetPull = Offset.Zero
    }

    // Only messages that arrive while the thread is open animate in. Rows scrolled back into
    // view are recomposed from scratch by the lazy list and must not replay their entrance.
    val knownRows = remember { rowKeys.toHashSet() }
    val reduceMotion = LocalReduceMotion.current
    val fadeSpec = if (reduceMotion) null else tween<Float>(BitchatMotion.STANDARD_MS)
    // Rows glide only when one comes or goes. A row that grows, for its reactions say, does so over
    // time by itself, and the ones below have to keep up with it.
    var settledRows by remember { mutableStateOf(rowKeys) }
    val placementSpec =
        if (reduceMotion || rowKeys == settledRows) null
        else tween<IntOffset>(BitchatMotion.STANDARD_MS)
    LaunchedEffect(rowKeys) {
        if (rowKeys == settledRows) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(2 * BitchatMotion.STANDARD_MS)) { _, _ -> }
        settledRows = rowKeys
    }

    // Tactile tick each time the finger enters or leaves the cancel target.
    var hoverHapticState by remember { mutableStateOf(false) }
    LaunchedEffect(hoveringCancel, voice.isHolding) {
        if (!voice.isHolding) {
            hoverHapticState = false
        } else if (hoveringCancel != hoverHapticState) {
            WearHaptics.tick(context)
            hoverHapticState = hoveringCancel
        }
    }

    // Under the open recording view the chat is out of reach for screen readers as well.
    val covered = if (voice.isOpen) Modifier.clearAndSetSemantics { } else Modifier

    Box(
        modifier = modifier
            .fillMaxSize()
            // Push-to-talk release is tracked globally: while holding, lifting the finger
            // ANYWHERE on the screen stops — sending, or cancelling when hovering the
            // cancel target. On a 1.4" round screen it is too easy to drift off the small
            // mic button (the scrollable parent steals the pointer mid-drag), so the
            // button alone must not own the release.
            .pointerInput(voice) {
                awaitPointerEventScope {
                    var finger: PointerId? = null
                    var downAt = Offset.Zero
                    var hasMoved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (!voice.isHolding) {
                            fingerActive = false
                            // The finger that lands now may be the one that starts a recording.
                            event.changes.firstOrNull { it.changedToDown() }?.let {
                                finger = it.id
                                downAt = it.position
                                hasMoved = false
                            }
                            continue
                        }
                        // Only the finger that holds counts, not a palm on the edge.
                        val change = event.changes.firstOrNull { it.id == finger } ?: continue
                        if ((change.position - downAt).getDistance() > touchSlop) hasMoved = true
                        fingerPos = change.position
                        fingerActive = true
                        val cancel = cancelBounds
                            ?.inflate(CANCEL_HOVER_SLANT_PX)
                            ?.contains(change.position) == true
                        voice.cancelArmed = cancel
                        if (change.changedToUpIgnoreConsumed()) {
                            fingerActive = false
                            // Nothing below has seen the event yet: a lift that is already
                            // consumed means that the system took the touch away.
                            if (cancel || change.isConsumed) voice.cancel()
                            // A flick through the list that began on the microphone is no tap.
                            else voice.release(isTap = !hasMoved)
                        }
                    }
                }
            }
    ) {
        // The chat header owns the top of the display, so the app-wide TimeText stays hidden.
        ScreenScaffold(scrollState = columnState, modifier = covered, timeText = {}) { scaffoldPadding ->
            val layoutDirection = LocalLayoutDirection.current
            TransformingLazyColumn(
                state = columnState,
                // The crown does not turn what is covered.
                rotaryScrollableBehavior =
                    if (voice.isOpen) null else RotaryScrollableDefaults.behavior(columnState),
                // Keep the list full-screen and geometrically unclipped. Wear's transformation
                // spec curves rows along the round display; a soft destination-alpha mask then
                // makes them fully transparent at the physical edges instead of cutting glyphs.
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithCache {
                        val edgeMask = if (isScreenRound) {
                            // Fade toward the actual circular contour so glyphs become
                            // transparent before the panel can crop their left or right edge.
                            Brush.radialGradient(
                                0f to Color.Black,
                                CHAT_ROUND_EDGE_OPAQUE_STOP to Color.Black,
                                1f to Color.Transparent,
                                center = Offset(size.width / 2f, size.height / 2f),
                                radius = size.minDimension / 2f
                            )
                        } else {
                            val topOpaqueStop =
                                (CHAT_HEADER_EDGE_FADE.toPx() / size.height).coerceIn(0f, 1f)
                            val bottomOpaqueStop =
                                (1f - CHAT_ACTION_BAR_EDGE_FADE.toPx() / size.height)
                                    .coerceIn(topOpaqueStop, 1f)
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                topOpaqueStop to Color.Black,
                                bottomOpaqueStop to Color.Black,
                                1f to Color.Transparent
                            )
                        }
                        onDrawWithContent {
                            drawContent()
                            drawRect(
                                brush = edgeMask,
                                blendMode = BlendMode.DstIn
                            )
                        }
                    },
                // Arrangement.Bottom anchors short content to the bottom: the first message
                // starts just above the action bar and new messages push history upward.
                // The scroll range reserves resting space for the floating controls while the
                // full-screen viewport preserves autoscroll and the native transformation focal
                // point. Rows may travel behind the overlays only after they have begun the Wear
                // edge scale/fade treatment.
                verticalArrangement = Arrangement.Bottom,
                // Keep Wear Material's responsive horizontal inset while replacing its vertical
                // inset with the overlay clearances used before the shape fix. This avoids both
                // duplicated padding and a shortened list viewport.
                contentPadding = scaffoldPadding.withVerticalClearance(
                    layoutDirection = layoutDirection,
                    top = headerClearance,
                    bottom = CHAT_ACTION_BAR_CLEARANCE
                )
            ) {
                if (messages.isEmpty()) {
                    item(key = "empty") {
                        WearSwap(
                            state = emptyText,
                            modifier = Modifier
                                .animateItem(fadeSpec, placementSpec, fadeSpec)
                                .fillMaxWidth()
                                .padding(bottom = 48.dp)
                        ) {
                            Text(
                                text = it,
                                style = ChatVisualTokens.SystemActionStyle,
                                color = palette.inkFaint,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
                itemsIndexed(messages, key = { index, _ -> rowKeys[index] }) { index, message ->
                    val animateAppear = remember { knownRows.add(rowKeys[index]) }
                    MessageItem(
                        message = message,
                        reactions = reactions[message.id].orEmpty(),
                        myPeerID = myPeerID,
                        onOpenImage = onOpenImage,
                        startsRun = !MessageRuns.isContinuation(messages.getOrNull(index - 1), message),
                        animateAppear = animateAppear,
                        modifier = Modifier
                            // MessageItem fades in by itself, together with its slide.
                            .animateItem(null, placementSpec, fadeSpec)
                            .transformedHeight(this, transformationSpec)
                            .graphicsLayer {
                                with(transformationSpec) {
                                    applyContainerTransformation(scrollProgress)
                                }
                            }
                    )
                }
            }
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
            proximity = proximity,
            magnetPull = magnetPull,
            onCancelBounds = { cancelBounds = it }
        )
    }
}

// Extra finger slack (px, ~28dp at watch density) around the cancel target so the snap
// engages as the finger approaches, not only on exact contact.
private const val CANCEL_HOVER_SLANT_PX = 56f
private val CHAT_ACTION_BAR_CLEARANCE = 64.dp
private val CHAT_HEADER_EDGE_FADE = 36.dp
private val CHAT_ACTION_BAR_EDGE_FADE = 72.dp
private const val CHAT_ROUND_EDGE_OPAQUE_STOP = 0.86f
// Magnetic zone geometry (px at watch density): the button starts reacting at
// MAGNET_OUTER_PX from its center and fully blushes at MAGNET_INNER_PX (~the activation
// boundary); it leans toward the finger by up to MAGNET_PULL_PX.
private const val MAGNET_OUTER_PX = 170f
private const val MAGNET_INNER_PX = 104f
private const val MAGNET_PULL_PX = 22f
