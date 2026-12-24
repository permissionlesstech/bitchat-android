package com.bitchat.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.reactions.trackReactionHold
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.replies.SwipeToReply
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.bitchat.android.model.PeerIdentity

@Composable
fun MessagesList(
    /** The conversation as stored, reaction messages included. */
    timeline: List<BitchatMessage>,
    currentUserNickname: String,
    meshService: MeshService,
    modifier: Modifier = Modifier,
    mentionPeerIdentities: Map<String, PeerIdentity>? = null,
    /**
     * Extra inset on top of the list's own gutters.
     *
     * The chat screen's bars are translucent and the list scrolls underneath them, so the caller
     * has to reserve room for their heights here rather than by shrinking the viewport.
     */
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * Identity of the conversation being shown — a channel, a geohash, a peer.
     *
     * Everything below that is per-conversation state is keyed on this. Without it, switching
     * channels reused the previous conversation's scroll offset, follow flag and seen-message set,
     * so the new channel opened at a stale position and then animated itself into place.
     */
    conversationKey: Any? = null,
    /** A private group, where each member's reactions count on their own. */
    isGroupConversation: Boolean = false,
    forceScrollToBottom: Boolean = false,
    onScrolledUpChanged: ((Boolean) -> Unit)? = null,
    /** How many messages came in below the newest one the reader has had on screen. */
    onUnseenCountChanged: ((Int) -> Unit)? = null,
    onNicknameClick: ((String) -> Unit)? = null,
    onCancelTransfer: ((BitchatMessage) -> Unit)? = null,
    /** Sends one of the user's own failed messages again. */
    onRetryFailed: ((BitchatMessage) -> Unit)? = null,
    onImageClick: ((String, List<String>, Int) -> Unit)? = null,
    /**
     * Opened by a long press on a message or a status line. The caller draws it with
     * [com.bitchat.android.ui.reactions.ReactionPickerHost].
     */
    reactionPicker: ReactionPickerState? = null,
    onToggleReaction: ((BitchatMessage, String) -> Unit)? = null,
    /** Starts a reply, by dragging a message to the left. */
    onReply: ((BitchatMessage) -> Unit)? = null,
    /** How this user's language names photos, voice notes and files in a quote. */
    replyLabels: ReplyPreviewLabels = ReplyPreviewLabels.ENGLISH
) {
    // Reactions travel as messages; only the messages people wrote are shown as rows.
    val myPeerID = meshService.myPeerID
    val reactionAggregator = remember(conversationKey) { ReactionAggregator() }
    val shown = remember(reactionAggregator, timeline, myPeerID, isGroupConversation) {
        reactionAggregator.timeline(
            timeline,
            isOwn = { it.isFromSelf(myPeerID) },
            isGroup = isGroupConversation
        )
    }
    val messages = shown.messages
    val reactions = shown.summary
    if (reactionPicker != null) {
        SideEffect {
            reactionPicker.summary = reactions
            reactionPicker.refresh(messages)
        }
        DisposableEffect(reactionPicker, conversationKey) {
            onDispose { reactionPicker.dismiss() }
        }
    }

    VoiceNotesStayInConversation(conversationKey, messages)

    val resolvedMentionPeerIdentities = mentionPeerIdentities
        ?: rememberMentionPeerIdentities(messages, conversationKey = conversationKey)

    // Spam let through by the debug bypass; empty unless that debug setting is on.
    val spamFlags by SpamFilter.shared.flagged.collectAsState()

    // A fresh scroll position per conversation. Sharing one state meant a switch inherited the
    // previous channel's offset and then had to correct itself, which is what the jump was.
    //
    // Passing the key as an *input* rather than as `key =` is deliberate: it discards the saved
    // offset on every switch, so a conversation always opens on its newest message instead of
    // wherever the reader happened to be some time ago, with unseen messages below them.
    val listState = rememberSaveable(conversationKey, saver = LazyListState.Saver) {
        LazyListState()
    }

    // Track if this is the first time messages are being loaded.
    // Saved across Navigation 3 back-stack disposition so returning from a full-screen
    // destination restores the reader's exact scroll offset instead of jumping back to bottom.
    var hasScrolledToInitialPosition by rememberSaveable(conversationKey) { mutableStateOf(false) }
    var followIncomingMessages by rememberSaveable(conversationKey) { mutableStateOf(true) }
    var lastHandledForceScroll by rememberSaveable(conversationKey) { mutableStateOf(forceScrollToBottom) }
    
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
    
    // Track whether the viewport is near the latest messages and which message anchors it.
    // Falls back to listState.firstVisibleItemIndex (restored immediately by LazyListState.Saver)
    // so the pre-layout frame after returning from another destination never falsely reports "at latest".
    // LazyColumn preserves the anchor key when new items are prepended at index 0, so a burst of
    // >3 messages can shift firstVisibleIndex past 2 before scrollToItem(0) runs without the
    // anchor key changing. Distinguishing that data-prepend shift from any user scroll away
    // (touch drag, fling, mouse wheel, keyboard, or semantics scrollToIndex) keeps follow sticky
    // through message floods without breaking non-touch scroll-away (#568).
    val isAtLatest by remember(listState) {
        derivedStateOf {
            val firstVisibleIndex = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index
                ?: listState.firstVisibleItemIndex
            firstVisibleIndex <= 2
        }
    }
    val firstVisibleAnchorKey by remember(listState) {
        derivedStateOf {
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            val firstIndex = listState.firstVisibleItemIndex
            visibleItems.firstOrNull { it.index == firstIndex }?.key
                ?: visibleItems.firstOrNull()?.key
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
    
    // Saved like the scroll position, so what came in while another screen was open counts too.
    var lastSeenID by rememberSaveable(conversationKey) { mutableStateOf<String?>(null) }
    val countedMessages = remember(conversationKey) { arrayOf(emptyList<BitchatMessage>()) }
    LaunchedEffect(conversationKey, messages, firstVisibleAnchorKey) {
        lastSeenID = lastSeenStillThere(before = countedMessages[0], now = messages, lastSeenID)
        countedMessages[0] = messages
        val newestOnScreen = firstVisibleAnchorKey as? String
        if (newestOnScreen != null && isNewer(messages, newestOnScreen, lastSeenID)) lastSeenID = newestOnScreen
        onUnseenCountChanged?.invoke(
            countUnseenBelow(messages, lastSeenID) { it.isFromSelf(myPeerID) }
        )
    }

    // Force scroll to bottom only when explicitly toggled after mount (never on initial remount).
    LaunchedEffect(forceScrollToBottom) {
        if (forceScrollToBottom != lastHandledForceScroll) {
            lastHandledForceScroll = forceScrollToBottom
            if (messages.isNotEmpty()) {
                // With reverseLayout=true and reversed data, latest is at index 0
                followIncomingMessages = true
                listState.followToLatest()
            }
        }
    }
    
    // Recomputed only when the list actually gains or loses a message, and synchronously, so the
    // arriving item can read its cue during the same composition pass in which it first appears.
    // Reset per conversation, so a switch adopts the incoming messages silently instead of
    // treating a whole channel's backlog as brand-new arrivals and sliding each one in.
    val arrivalTracker = remember(conversationKey) { MessageArrivalTracker() }
    val enteringIds = remember(conversationKey, messages.size, messages.lastOrNull()?.id) {
        arrivalTracker.arrivals(messages)
    }

    IncomingMessageAccessibilityAnnouncer(
        messages = messages,
        enteringIds = enteringIds,
        myPeerId = myPeerID,
        enabled = followIncomingMessages,
    )

    // Placement animation exists to soften insertions and removals. But *any* relayout moves every
    // item — the keyboard opening behind a bottom sheet, that sheet closing again, the composer
    // growing a line — and animating those made the whole conversation lurch. So it is armed only
    // briefly around a genuine change to the list, and is otherwise off, letting items track the
    // viewport exactly.
    //
    // Derived during composition: an effect would arm it one frame after the change, by when the
    // rows have already been laid out in their new places.
    // Keyed on the newest message as well as the count: at the retention cap every arrival evicts
    // the oldest message, so the count alone stops changing.
    val listShape = messages.size to messages.lastOrNull()?.id
    var settledShape by remember(conversationKey) { mutableStateOf(listShape) }
    val placementArmed = listShape != settledShape
    LaunchedEffect(conversationKey, listShape) {
        delay((PlacementArmWindowMs * motionTimeScale()).toLong())
        settledShape = listShape
    }

    // Whether the reader rests on the newest message, so that an arrival can push the rest up.
    // Decided once per change of the list.
    val risesInPlace = remember(conversationKey, listShape) {
        Snapshot.withoutReadObservation {
            followIncomingMessages && reactionPicker?.target == null && listState.isAtRestOnLatest()
        }
    }
    // LazyColumn otherwise holds on to the row it showed first, which leaves the arrival out of view
    // below it. Asked for before the new list is measured, and without a change of position, this
    // keeps its item animations running; scrolling afterwards would cancel them all.
    val pinnedShape = remember(conversationKey) { arrayOf<Any>(listShape) }
    SideEffect {
        if (pinnedShape[0] != listShape) {
            pinnedShape[0] = listShape
            if (risesInPlace) listState.requestScrollToItem(0)
        }
    }

    // Tapping a quote scrolls to the message it quotes and lights it up briefly, as on iOS.
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val highlightColor = LocalPaperPalette.current.link
    var highlightedID by remember(conversationKey) { mutableStateOf<String?>(null) }
    val highlight = remember(conversationKey) { Animatable(0f) }
    var jump by remember(conversationKey) { mutableStateOf<Job?>(null) }
    val showQuoted: (BitchatMessage, ShownQuote) -> Unit = { reply, shown ->
        val target = QuotedReplies.findQuoted(messages, reply, shown.quote, replyLabels)
        val index = target?.let { found -> messages.indexOfFirst { it.id == found.id } } ?: -1
        if (target == null || index < 0) {
            android.widget.Toast.makeText(
                context,
                R.string.reply_original_not_loaded,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        } else {
            jump?.cancel()
            jump = coroutineScope.launch {
                followIncomingMessages = false
                // A third of the way up rather than at the bottom edge, where the composer sits.
                val lift = listState.layoutInfo.viewportSize.height / 3
                listState.animateScrollToItem(messages.lastIndex - index, scrollOffset = -lift)
                highlightedID = target.id
                highlight.snapTo(1f)
                delay(QuoteHighlightHoldMs)
                highlight.animateTo(0f, tween(QuoteHighlightFadeMs))
                highlightedID = null
            }
        }
    }

    val imageGallery = remember(messages) {
        buildImageGalleryPaths(messages)
    }
    // Photos further up take their final shape before they are scrolled to, newest first.
    LaunchedEffect(imageGallery) {
        withContext(Dispatchers.IO) {
            imageGallery.asReversed().take(PremeasuredPhotos).forEach { path ->
                ensureActive()
                ImageBoundsCache.read(path)
            }
        }
    }
    // Resolved when the list measures, so a change in the caller's padding (the composer above
    // the main chat growing) re-measures the list without recomposing it.
    val transcriptPadding = remember(contentPadding) { transcriptPadding(contentPadding) }
    val pickerModifier = if (reactionPicker != null) {
        // The list rises while a message near the composer is held, so its menu fits below it.
        val lift by animateFloatAsState(
            targetValue = if (reactionPicker.target != null) reactionPicker.lift else 0f,
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "reactionPickerLift"
        )
        val density = LocalDensity.current
        Modifier
            .onGloballyPositioned { list ->
                val origin = list.positionInRoot()
                with(density) {
                    reactionPicker.viewport = Rect(
                        left = origin.x,
                        top = origin.y + contentPadding.calculateTopPadding().toPx(),
                        right = origin.x + list.size.width,
                        bottom = origin.y + list.size.height - contentPadding.calculateBottomPadding().toPx()
                    )
                }
            }
            .trackReactionHold(reactionPicker)
            // The dimmed area ends where the list does, so lifted messages must not leave it.
            .clipToBounds()
            .offset {
                reactionPicker.appliedLift = lift.roundToInt().toFloat()
                IntOffset(0, -lift.roundToInt())
            }
    } else {
        Modifier
    }
    LazyColumn(
        state = listState,
        contentPadding = transcriptPadding,
        // Spacing is owned by each item. The exported transcript uses a consistent 8.dp rhythm;
        // a new speaker gets additional separation from the visible sender row's top inset.
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier = modifier.then(pickerModifier),
        reverseLayout = true
    ) {
        val reversed = messages.asReversed()
        itemsIndexed(
            items = reversed,
            key = { _, message -> message.id },
            // Lets a scrolled-off photo row be reused for the next photo, not for a line of text.
            contentType = { _, message -> messageRowContentType(message) }
        ) { reversedIndex, message ->
            // reverseLayout renders index 0 at the bottom, so the chronological predecessor of
            // this row lives at a *higher* original index offset. Resolve against the original
            // list rather than the reversed view to keep the grouping logic readable.
            val originalIndex = messages.lastIndex - reversedIndex
            val previous = messages.getOrNull(originalIndex - 1)
            val next = messages.getOrNull(originalIndex + 1)
            val newDay = startsNewDay(previous, message)
            // A day break always starts a new run, so the name shows again under the divider.
            val isGrouped = !newDay && MessageGrouping.shouldGroup(previous, message)
            val endsRun = next == null || startsNewDay(message, next) ||
                !MessageGrouping.shouldGroup(message, next)

            // The time label moves on to an arrival by the same sender, as part of its movement.
            val handsOnTime = !endsRun && risesInPlace && placementArmed && next?.id in enteringIds

            // Decided once per item instance, so an item recycling back into view during a scroll
            // never re-animates. Items that are not arriving skip the animation machinery
            // entirely: no Animatable, no coroutine, and no extra render layer per row.
            val arrivedWith = remember(message.id) {
                enteringIds.takeIf { risesInPlace && placementArmed && message.id in it }
            }
            val entryModifier = if (arrivedWith != null) {
                val entry = remember(message.id) { Animatable(0f) }
                LaunchedEffect(message.id) { entry.animateTo(1f, MessageEntrySpec) }
                // A draw-time transform only: no measure, no layout, and no recomposition of the
                // message content on any frame of the animation.
                Modifier.graphicsLayer {
                    val progress = entry.value
                    if (progress < 1f) {
                        // Everything that arrived together starts below the edge as one block.
                        val block = listState.layoutInfo.visibleItemsInfo.sumOf { item ->
                            if (item.key in arrivedWith) item.size else 0
                        }
                        alpha = (progress / ArrivalOpaqueAt).coerceIn(0f, 1f)
                        translationY = (1f - progress) * block
                    }
                }
            } else {
                Modifier
            }

            val topSpacing = MessageGrouping.topSpacingFor(
                isGrouped = isGrouped,
                // The rule of a new day brings its own room.
                isFirstInList = originalIndex == 0 || newDay,
            )
            // Derived, so opening the picker recomposes the one row it belongs to.
            val isPicking by remember(reactionPicker, message.id) {
                derivedStateOf { reactionPicker?.target?.id == message.id }
            }
            val pickedRowModifier = if (isPicking) {
                val density = LocalDensity.current
                Modifier.onGloballyPositioned { row ->
                    val top = row.positionInRoot() + Offset(0f, with(density) { topSpacing.toPx() })
                    val end = row.positionInRoot() + Offset(row.size.width.toFloat(), row.size.height.toFloat())
                    reactionPicker?.rowBounds = Rect(top, end)
                }
            } else {
                Modifier
            }

            // Only replies pay for the search, and only while their row is composed.
            val shownQuote = remember(message.id, message.content, messages, replyLabels) {
                if (message.type != BitchatMessageType.Message) null
                else MessageReplyCodec.parse(message.content)?.let { quote ->
                    ShownQuote(quote, QuotedReplies.findQuoted(messages, message, quote, replyLabels))
                }
            }
            val highlightModifier = if (highlightedID == message.id) {
                Modifier.drawBehind {
                    val top = topSpacing.toPx() / 2
                    drawRoundRect(
                        color = highlightColor.copy(alpha = QuoteHighlightAlpha * highlight.value),
                        topLeft = Offset(-8.dp.toPx(), top),
                        size = Size(size.width + 16.dp.toPx(), size.height - top),
                        cornerRadius = CornerRadius(10.dp.toPx())
                    )
                }
            } else {
                Modifier
            }

            Column(
                modifier = Modifier
                    // Animates the shift when a neighbour is inserted or removed: this is what
                    // makes the conversation glide up instead of jumping.
                    .animateItem(
                        // Entry fade is handled by entryModifier, together with the slide, so the
                        // two cannot drift out of step.
                        fadeInSpec = null,
                        placementSpec = if (placementArmed) MessagePlacementSpec else null,
                        fadeOutSpec = MessageFadeOutSpec
                    )
                    .riseWithList(enabled = handsOnTime, spec = MessageEntrySpec)
                    .then(entryModifier)
            ) {
            if (newDay) {
                PaperDayDivider(date = message.timestamp)
            }
            SwipeToReply(
                enabled = onReply != null && QuotedReplies.canReply(message),
                onReply = { onReply?.invoke(message) }
            ) {
                MessageItem(
                    message = message,
                    endsRun = endsRun,
                    handsOnTime = handsOnTime,
                    namesSpeaker = isGroupConversation || !message.isPrivate,
                    shownQuote = shownQuote,
                    onQuoteClick = { shownQuote?.let { showQuoted(message, it) } },
                    currentUserNickname = currentUserNickname,
                    meshService = meshService,
                    mentionPeerIdentities = resolvedMentionPeerIdentities,
                    showSender = !isGrouped,
                    spamVerdict = spamFlags[message.id],
                    reactions = reactions.byMessageID[message.id].orEmpty(),
                    onToggleReaction = { emoji -> onToggleReaction?.invoke(message, emoji) },
                    topSpacing = topSpacing,
                    onNicknameClick = onNicknameClick,
                    // Null where nothing would open: a press that knocks must lead somewhere.
                    onMessageLongPress = reactionPicker?.let { picker ->
                        { pressed ->
                            picker.open(
                                message = pressed,
                                alignEnd = pressed.isFromSelf(myPeerID)
                            )
                        }
                    },
                    onCancelTransfer = onCancelTransfer,
                    onRetryFailed = onRetryFailed,
                    onImageClick = onImageClick,
                    imageGallery = imageGallery,
                    modifier = Modifier
                        .then(pickedRowModifier)
                        .then(highlightModifier)
                )
            }
            }
        }
    }
}

/** How long a message shown from a quote stays fully lit before fading, together ~1.8 s as on iOS. */
private const val QuoteHighlightHoldMs = 900L
private const val QuoteHighlightFadeMs = 900
private const val QuoteHighlightAlpha = 0.16f

/** Rows of one kind share a layout, so the list can reuse a scrolled-off row for the next. */
private fun messageRowContentType(message: BitchatMessage): Any =
    if (message.isAppNotice) MessageAuthor.App else message.type

/**
 * The caller's padding plus the transcript's own. Wider side gutters than the old 12.dp: the
 * redesign trades a little line length for a much calmer edge, and long monospace lines were
 * running into the screen bezel.
 */
private fun transcriptPadding(outer: PaddingValues): PaddingValues = object : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        ChatVisualTokens.TranscriptHorizontalPadding + outer.calculateLeftPadding(layoutDirection)
    override fun calculateTopPadding(): Dp = 8.dp + outer.calculateTopPadding()
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        ChatVisualTokens.TranscriptHorizontalPadding + outer.calculateRightPadding(layoutDirection)
    override fun calculateBottomPadding(): Dp = 12.dp + outer.calculateBottomPadding()
}
