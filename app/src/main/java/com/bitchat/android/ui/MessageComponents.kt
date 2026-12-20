package com.bitchat.android.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.view.accessibility.AccessibilityManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hub
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.OwnMessages
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.spam.SpamVerdict
import com.bitchat.android.ui.media.FileMessageItem
import com.bitchat.android.ui.reactions.ReactionChips
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.reactions.trackReactionHold
import com.bitchat.android.ui.theme.BASE_FONT_SIZE
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatUiModeManager
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.replies.QuotedMessagePreview
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.replies.quoteAccentColor
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.PaperType
import java.text.SimpleDateFormat
import java.util.Locale


// VoiceNotePlayer moved to com.bitchat.android.ui.media.VoiceNotePlayer

/**
 * Message display components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

/** How far a newly arrived message travels up into place. */
private val MessageEntrySlide = 14.dp

/**
 * Entry motion for a new message: quick, with just enough damping to settle rather than snap.
 * Runs entirely on a graphics layer, so it costs a transform and nothing else.
 */
private val MessageEntrySpec: AnimationSpec<Float> =
    spring(dampingRatio = 0.85f, stiffness = 1200f)

/**
 * Motion for messages being pushed out of the way by an arrival. Softer than the entry so the
 * conversation glides up while the new message itself lands crisply.
 */
private val MessagePlacementSpec: FiniteAnimationSpec<IntOffset> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold
)

/** Removals are not worth dwelling on. */
private val MessageFadeOutSpec: FiniteAnimationSpec<Float> = tween(BitchatMotion.QUICK_MS)

/**
 * How long placement animation stays armed after the list gains or loses a message.
 *
 * Comfortably longer than [MessagePlacementSpec] takes to settle, so an arrival's push is never cut
 * short.
 */
private const val PlacementArmWindowMs = 600L

/**
 * Above this many simultaneous arrivals, entry animations are skipped.
 *
 * A history sync or a channel switch can append hundreds of messages in one frame. Animating each
 * would spend the entire frame budget on motion nobody asked to see, so a burst is adopted
 * silently and only conversational-pace arrivals animate.
 */
internal const val MaxAnimatedArrivals = 6

/**
 * Remembers which message ids have already been seen, so genuine arrivals can be told apart from
 * items merely scrolling back into view.
 *
 * This distinction is the whole reason the entry animation is usable: `LazyColumn` composes items
 * on demand, so animating on first composition would replay the animation for every old message
 * the user scrolled back to.
 */
internal class MessageArrivalTracker {
    val known = HashSet<String>()
    var seeded = false
    var previousSize = 0
    var previousFirstID: String? = null
    var previousLastID: String? = null
}

/**
 * Ids that should animate in on this composition pass.
 *
 * Deliberately computed during composition rather than in a `LaunchedEffect`: effects run *after*
 * the frame's composition, by which point a new message's item has already composed and would
 * have missed its cue.
 */
internal fun MessageArrivalTracker.arrivals(messages: List<BitchatMessage>): Set<String> {
    val oldSize = previousSize
    // Ordinary arrivals append to an unchanged timeline. Only inspect the new suffix in that case.
    // Replacements, clears, and retention trimming use the full reconciliation path below.
    val appended = seeded && oldSize > 0 && messages.size > oldSize &&
        messages.first().id == previousFirstID && messages[oldSize - 1].id == previousLastID
    previousSize = messages.size
    previousFirstID = messages.firstOrNull()?.id
    previousLastID = messages.lastOrNull()?.id

    if (!seeded) {
        // First load adopts everything silently. A whole screenful animating on open reads as a
        // glitch, not a flourish.
        messages.forEach { known.add(it.id) }
        seeded = true
        return emptySet()
    }

    if (appended) {
        val added = messages.subList(oldSize, messages.size).filter { known.add(it.id) }
        return if (added.size in 1..MaxAnimatedArrivals) {
            added.mapTo(HashSet(added.size)) { it.id }
        } else emptySet()
    }

    // A list with nothing in common with the last one is a different conversation, not a burst of
    // arrivals — /clear, or a switch the caller did not give us a distinct key for. Adopt it
    // silently rather than sliding in every message at once.
    val isWholesaleReplacement =
        messages.isNotEmpty() && known.isNotEmpty() && messages.none { it.id in known }

    // `HashSet.add` reports whether the id was new, so this both diffs and updates in one pass.
    val added = messages.filter { known.add(it.id) }

    if (known.size > messages.size) {
        // Messages disappeared (/clear, channel switch). Drop the stale ids so the set cannot
        // grow without bound and so re-added messages animate again.
        known.retainAll(messages.mapTo(HashSet(messages.size)) { it.id })
    }

    return when {
        isWholesaleReplacement -> emptySet()
        added.isEmpty() || added.size > MaxAnimatedArrivals -> emptySet()
        else -> added.mapTo(HashSet(added.size)) { it.id }
    }
}

/** Collects locally-available image paths for swipe navigation, excluding undownloaded remote media. */
internal fun buildImageGalleryPaths(messages: List<BitchatMessage>): List<String> =
    messages.mapNotNull { message ->
        if (message.type == BitchatMessageType.Image && message.remoteMedia == null) {
            message.content.trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }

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
    onNicknameClick: ((String) -> Unit)? = null,
    onMessageLongPress: ((BitchatMessage) -> Unit)? = null,
    onCancelTransfer: ((BitchatMessage) -> Unit)? = null,
    onImageClick: ((String, List<String>, Int) -> Unit)? = null,
    /**
     * Opened by a long press on a person's message, in place of [onMessageLongPress]. The caller
     * draws it with [com.bitchat.android.ui.reactions.ReactionPickerHost].
     */
    reactionPicker: ReactionPickerState? = null,
    onToggleReaction: ((BitchatMessage, String) -> Unit)? = null,
    /** How this user's language names photos, voice notes and files in a quote. */
    replyLabels: ReplyPreviewLabels = ReplyPreviewLabels.ENGLISH
) {
    // Reactions travel as messages; only the messages people wrote are shown as rows.
    val myPeerID = meshService.myPeerID
    val reactionAggregator = remember(conversationKey) { ReactionAggregator() }
    val shown = remember(
        reactionAggregator, timeline, myPeerID, currentUserNickname, isGroupConversation
    ) {
        // Group members can share a nickname, so only the peer ID marks this user's own messages.
        val ownNickname = currentUserNickname.takeUnless { isGroupConversation }
        reactionAggregator.timeline(
            timeline,
            OwnMessages.matcher(myPeerID, ownNickname),
            isGroupConversation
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

    val resolvedMentionPeerIdentities = mentionPeerIdentities
        ?: rememberMentionPeerIdentities(messages, conversationKey = conversationKey)

    // Collected once here so individual rows never subscribe to the preference flow; a mode
    // switch simply recomposes the list against the new layout.
    val bubbles by ChatUiModeManager.modeFlow.collectAsState()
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
            if (isFirstLoad || followIncomingMessages) {
                listState.scrollToItem(0)
                if (isFirstLoad) {
                    hasScrolledToInitialPosition = true
                }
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
    
    // Force scroll to bottom only when explicitly toggled after mount (never on initial remount).
    LaunchedEffect(forceScrollToBottom) {
        if (forceScrollToBottom != lastHandledForceScroll) {
            lastHandledForceScroll = forceScrollToBottom
            if (messages.isNotEmpty()) {
                // With reverseLayout=true and reversed data, latest is at index 0
                followIncomingMessages = true
                listState.scrollToItem(0)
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
        currentUserNickname = currentUserNickname,
        myPeerId = myPeerID,
        enabled = followIncomingMessages,
    )

    // Placement animation exists to soften insertions and removals. But *any* relayout moves every
    // item — the keyboard opening behind a bottom sheet, that sheet closing again, the composer
    // growing a line — and animating those made the whole conversation lurch. So it is armed only
    // briefly around a genuine change to the list, and is otherwise off, letting items track the
    // viewport exactly.
    var placementArmed by remember(conversationKey) { mutableStateOf(false) }
    // Keyed on the newest message as well as the count: at the retention cap every arrival evicts
    // the oldest message, so the count alone stops changing.
    var previousListShape by remember(conversationKey) { mutableStateOf<Pair<Int, String?>?>(null) }
    LaunchedEffect(conversationKey, messages.size, messages.lastOrNull()?.id) {
        val previous = previousListShape
        val current = messages.size to messages.lastOrNull()?.id
        previousListShape = current
        // Skip the first composition: the list settling into its initial padding is not a change
        // worth animating.
        if (previous == null || previous == current) return@LaunchedEffect
        placementArmed = true
        delay(PlacementArmWindowMs)
        placementArmed = false
    }

    // Tapping a quote scrolls to the message it quotes and lights it up briefly, as on iOS.
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val highlightColor = LocalPaperPalette.current.accentGreen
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
    // Resolved when the list measures, so a change in the caller's padding (the composer above
    // the main chat growing) re-measures the list without recomposing it.
    val transcriptPadding = remember(contentPadding) { transcriptPadding(contentPadding) }
    LazyColumn(
        state = listState,
        contentPadding = transcriptPadding,
        // Spacing is owned by each item. The exported transcript uses a consistent 8.dp rhythm;
        // a new speaker gets additional separation from the visible sender row's top inset.
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier = if (reactionPicker != null) modifier.trackReactionHold(reactionPicker) else modifier,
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

            // Decided once per item instance, so an item recycling back into view during a scroll
            // never re-animates. Items that are not arriving skip the animation machinery
            // entirely: no Animatable, no coroutine, and no extra render layer per row.
            val isArriving = remember(message.id) { message.id in enteringIds }
            val entryModifier = if (isArriving) {
                val entry = remember(message.id) { Animatable(0f) }
                LaunchedEffect(message.id) { entry.animateTo(1f, MessageEntrySpec) }
                // A draw-time transform only: no measure, no layout, and no recomposition of the
                // message content on any frame of the animation.
                Modifier.graphicsLayer {
                    val progress = entry.value
                    alpha = progress
                    translationY = (1f - progress) * MessageEntrySlide.toPx()
                }
            } else {
                Modifier
            }

            val topSpacing = MessageGrouping.topSpacingFor(
                isGrouped = isGrouped,
                isFirstInList = originalIndex == 0,
                paper = bubbles.isBubbles,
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
                    .then(entryModifier)
            ) {
            if (newDay && bubbles.isBubbles) {
                PaperDayDivider(date = message.timestamp)
            }
            MessageItem(
                message = message,
                messages = messages,
                endsRun = endsRun,
                shownQuote = shownQuote,
                onQuoteClick = { shownQuote?.let { showQuoted(message, it) } },
                currentUserNickname = currentUserNickname,
                meshService = meshService,
                mentionPeerIdentities = resolvedMentionPeerIdentities,
                showSender = !isGrouped,
                bubbles = bubbles.isBubbles,
                spamVerdict = spamFlags[message.id],
                reactions = reactions.byMessageID[message.id].orEmpty(),
                onToggleReaction = { emoji -> onToggleReaction?.invoke(message, emoji) },
                topSpacing = topSpacing,
                onNicknameClick = onNicknameClick,
                onMessageLongPress = { pressed ->
                    if (reactionPicker != null && pressed.sender != "system") {
                        reactionPicker.open(
                            message = pressed,
                            alignEnd = bubbles.isBubbles &&
                                pressed.isFromSelf(currentUserNickname, myPeerID)
                        )
                    } else {
                        onMessageLongPress?.invoke(pressed)
                    }
                },
                onCancelTransfer = onCancelTransfer,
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

/** How long a message shown from a quote stays fully lit before fading, together ~1.8 s as on iOS. */
private const val QuoteHighlightHoldMs = 900L
private const val QuoteHighlightFadeMs = 900
private const val QuoteHighlightAlpha = 0.16f

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageItem(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    messages: List<BitchatMessage> = emptyList(),
    /** Whether this is the last message of its author's run (Soft Paper shows the time under it). */
    endsRun: Boolean = true,
    /** The quote at the top of a reply, or null for any other message. */
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    showSender: Boolean = true,
    bubbles: Boolean = false,
    /** Set when the spam filter's debug bypass let this message through; tints the row red. */
    spamVerdict: SpamVerdict? = null,
    reactions: List<MessageReaction> = emptyList(),
    onToggleReaction: ((String) -> Unit)? = null,
    topSpacing: Dp = 0.dp,
    onNicknameClick: ((String) -> Unit)? = null,
    onMessageLongPress: ((BitchatMessage) -> Unit)? = null,
    onCancelTransfer: ((BitchatMessage) -> Unit)? = null,
    onImageClick: ((String, List<String>, Int) -> Unit)? = null,
    imageGallery: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val timeFormatter = remember { SimpleDateFormat(CHAT_TIMESTAMP_PATTERN, Locale.getDefault()) }
    val spamModifier = if (spamVerdict != null) {
        Modifier
            .background(colorScheme.error.copy(alpha = 0.18f), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
    } else {
        Modifier
    }

    val latestToggleReaction by rememberUpdatedState(onToggleReaction)
    val rowContext = remember(endsRun, bubbles, reactions) {
        PaperRowContext(
            endsRun = endsRun,
            reactions = if (bubbles) reactions else emptyList(),
            onToggleReaction = if (bubbles) {
                { emoji -> latestToggleReaction?.invoke(emoji) }
            } else {
                null
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topSpacing)
            .then(spamModifier),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            CompositionLocalProvider(LocalPaperRowContext provides rowContext) {
                // Provide a small end padding for own private messages so overlay doesn't cover text.
                // Bubble mode draws the status beneath the card instead, so no inset is needed.
                val endPad = if (!bubbles && message.isPrivate && message.sender == currentUserNickname) 16.dp else 0.dp
                MessageTextWithClickableNicknames(
                    message = message,
                    messages = messages,
                    shownQuote = shownQuote,
                    onQuoteClick = onQuoteClick,
                    currentUserNickname = currentUserNickname,
                    meshService = meshService,
                    mentionPeerIdentities = mentionPeerIdentities,
                    colorScheme = colorScheme,
                    timeFormatter = timeFormatter,
                    showSender = showSender,
                    bubbles = bubbles,
                    onNicknameClick = onNicknameClick,
                    onMessageLongPress = onMessageLongPress,
                    onCancelTransfer = onCancelTransfer,
                    onImageClick = onImageClick,
                    imageGallery = imageGallery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = endPad)
                )
            }

            // Delivery status for private messages (overlay, non-displacing) in the Matrix
            // transcript. Soft Paper shows it in the meta label under the card.
            if (!bubbles && message.isPrivate && message.sender == currentUserNickname) {
                message.deliveryStatus?.let { status ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 2.dp)
                    ) {
                        DeliveryStatusIcon(status = status)
                    }
                }
            }
        }

        if (!bubbles) {
            AnimatedRowSlot(
                if (reactions.isNotEmpty()) {
                    {
                        ReactionChips(
                            reactions = reactions,
                            onToggle = { emoji -> onToggleReaction?.invoke(emoji) },
                            overlapBubble = false,
                            alignEnd = false,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    null
                }
            )
        }

        // Link previews removed; links are now highlighted inline and clickable within the message text

        if (spamVerdict != null) {
            Text(
                text = "spam filter would hide this: ${spamVerdict.debugLabel()}",
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                color = colorScheme.error,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

private fun SpamVerdict.debugLabel(): String = when (this) {
    SpamVerdict.ALLOWED -> "allowed"
    SpamVerdict.MESSAGE_RATE -> "too many messages"
    SpamVerdict.CHARACTER_RATE -> "too many characters"
    SpamVerdict.LINK_RATE -> "too many links"
    SpamVerdict.REPEATED_MESSAGE -> "repeated message"
    SpamVerdict.REPEATED_ACROSS_USERS -> "same text from other users"
    SpamVerdict.REPEATED_CHARACTERS -> "repeated characters"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
    private fun MessageTextWithClickableNicknames(
        message: BitchatMessage,
        messages: List<BitchatMessage>,
        shownQuote: ShownQuote?,
        onQuoteClick: () -> Unit,
        currentUserNickname: String,
        meshService: MeshService,
        mentionPeerIdentities: Map<String, PeerIdentity>,
        colorScheme: ColorScheme,
        timeFormatter: SimpleDateFormat,
        showSender: Boolean,
        bubbles: Boolean = false,
        onNicknameClick: ((String) -> Unit)?,
        onMessageLongPress: ((BitchatMessage) -> Unit)?,
        onCancelTransfer: ((BitchatMessage) -> Unit)?,
        onImageClick: ((String, List<String>, Int) -> Unit)?,
        imageGallery: List<String> = emptyList(),
        modifier: Modifier = Modifier
    ) {
    val palette = LocalPaperPalette.current

    // Received media that has not been downloaded yet
    if (message.remoteMedia != null) {
        com.bitchat.android.ui.media.RemoteMediaMessageItem(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = meshService.myPeerID,
            colorScheme = colorScheme,
            timeFormatter = timeFormatter,
            showSender = showSender,
            bubbles = bubbles,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier
        )
        return
    }

    // Image special rendering
    if (message.type == BitchatMessageType.Image) {
        com.bitchat.android.ui.media.ImageMessageItem(
            message = message,
            messages = messages,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            colorScheme = colorScheme,
            timeFormatter = timeFormatter,
            showSender = showSender,
            bubbles = bubbles,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            onCancelTransfer = onCancelTransfer,
            onImageClick = onImageClick,
            galleryPaths = imageGallery,
            modifier = modifier
        )
        return
    }

    // Voice note special rendering
    if (message.type == BitchatMessageType.Audio) {
        com.bitchat.android.ui.media.AudioMessageItem(
            message = message,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            colorScheme = colorScheme,
            timeFormatter = timeFormatter,
            showSender = showSender,
            bubbles = bubbles,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            onCancelTransfer = onCancelTransfer,
            modifier = modifier
        )
        return
    }

    // File special rendering
    if (message.type == BitchatMessageType.File && bubbles) {
        com.bitchat.android.ui.media.PaperFileMessage(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = meshService.myPeerID,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            onCancelTransfer = onCancelTransfer,
            modifier = modifier,
        )
        return
    }
    if (message.type == BitchatMessageType.File) {
        val path = message.content.trim()
        // Derive sending progress if applicable
        val (overrideProgress, _) = when (val st = message.deliveryStatus) {
            is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> {
                if (st.total > 0 && st.reached < st.total) {
                    (st.reached.toFloat() / st.total.toFloat()) to null
                } else null to null
            }
            else -> null to null
        }
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start,
        ) {
            // Header: nickname + timestamp line above the file, identical styling to text messages
            val headerText = formatMessageHeaderAnnotatedString(
                message = message,
                currentUserNickname = currentUserNickname,
                myPeerID = meshService.myPeerID,
                palette = palette,
                contentColor = colorScheme.onSurface,
                timeFormatter = timeFormatter,
                includeSender = showSender
            )
            val haptic = LocalHapticFeedback.current
            AnnotatedClickableText(
                text = headerText,
                annotationTags = listOf("nickname_click"),
                onAnnotationClick = { tag, item ->
                    if (tag == "nickname_click" && onNicknameClick != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNicknameClick.invoke(item)
                        true
                    } else {
                        false
                    }
                },
                onLongPress = { onMessageLongPress?.invoke(message) },
                fontFamily = BitchatFontFamily,
                color = colorScheme.onSurface,
            )

            // Read name and size off the main thread; bytes load only when the viewer opens.
            val packet by produceState<com.bitchat.android.model.BitchatFilePacket?>(
                initialValue = remember(path) {
                    val name = java.io.File(path).name.ifBlank { path }
                    com.bitchat.android.model.BitchatFilePacket(
                        fileName = name,
                        fileSize = 0L,
                        mimeType = com.bitchat.android.features.file.FileUtils.getMimeTypeFromExtension(name),
                        content = ByteArray(0),
                    )
                },
                key1 = path,
            ) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = java.io.File(path)
                        if (file.isFile) {
                            com.bitchat.android.model.BitchatFilePacket(
                                fileName = file.name,
                                fileSize = file.length(),
                                mimeType = com.bitchat.android.features.file.FileUtils.getMimeTypeFromExtension(file.name),
                                content = ByteArray(0),
                            )
                        } else null
                    }.getOrNull()
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                val resolved = packet
                if (resolved != null) {
                    val showCancel = message.sender == currentUserNickname && (message.deliveryStatus is DeliveryStatus.PartiallyDelivered)
                    FileMessageItem(
                        packet = resolved,
                        contentPath = path,
                        sendProgress = overrideProgress,
                        onFileClick = {},
                        onLongClick = onMessageLongPress?.let {
                            {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                it(message)
                            }
                        },
                        trailing = if (showCancel) {
                            {
                                PaperIconButton(
                                    icon = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.cd_cancel),
                                    onClick = { onCancelTransfer?.invoke(message) },
                                    size = 30.dp,
                                    iconSize = 15.dp,
                                    elevated = false,
                                )
                            }
                        } else {
                            null
                        },
                    )
                } else {
                    Text(
                        text = stringResource(R.string.file_unavailable),
                        fontFamily = BitchatFontFamily,
                        color = palette.inkFaint
                    )
                }
            }
        }
        return
    }

    val cashuTokens = remember(message.content) {
        CashuTokenDecoder.extractTokens(message.content)
    }
    if (cashuTokens.isNotEmpty() && message.sender != "system") {
        CashuMessageContent(
            message = message,
            tokens = cashuTokens,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            colorScheme = colorScheme,
            timeFormatter = timeFormatter,
            bubbles = bubbles,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier
        )
        return
    }

    if (message.sender == "system" && bubbles) {
        PaperSystemLine(
            message = message,
            timeFormatter = timeFormatter,
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier,
        )
    } else if (message.sender == "system") {
        // Background narration: `// Tor started. Routing all chats…`
        val annotatedText = remember(message, colorScheme.onSurface) {
            formatSystemMessage(
                message = message,
                contentColor = colorScheme.onSurface,
                timeFormatter = timeFormatter
            )
        }

        val haptic = LocalHapticFeedback.current
        Text(
            text = annotatedText,
            modifier = modifier.pointerInput(message) {
                detectTapGestures(
                    onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMessageLongPress?.invoke(message)
                    }
                )
            },
            fontFamily = BitchatFontFamily,
            softWrap = true,
            overflow = TextOverflow.Visible,
            style = ChatVisualTokens.SystemActionStyle.copy(
                color = colorScheme.onSurface.copy(alpha = ChatVisualTokens.MutedTextAlpha),
            )
        )
    } else {
        TextMessageLayout(
            message = message,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            colorScheme = colorScheme,
            timeFormatter = timeFormatter,
            showSender = showSender,
            bubbles = bubbles,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier,
        )
    }
}

@Composable
internal fun TextMessageLayout(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    colorScheme: ColorScheme,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    bubbles: Boolean = false,
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    bodyContent: String = shownQuote?.quote?.body ?: message.content,
) {
    val palette = LocalPaperPalette.current
    val myPeerId = meshService.myPeerID
    val displayMessage = remember(message, bodyContent) {
        if (bodyContent == message.content) message else message.copy(content = bodyContent)
    }
    val senderText = remember(message, currentUserNickname, myPeerId, palette) {
        formatTextMessageSender(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = myPeerId,
            palette = palette,
        )
    }
    val isSelf = message.isFromSelf(currentUserNickname, myPeerId)
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val handleLongPress: () -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onMessageLongPress?.invoke(message)
    }
    val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
        {
            val quoted = shown.quoted
            QuotedMessagePreview(
                quote = shown.quote,
                accent = quoteAccentColor(
                    quotedSender = shown.quote.quotedSender,
                    quoted = quoted,
                    isOwnName = quoted?.isFromSelf(currentUserNickname, myPeerId)
                        ?: shown.quote.quotedSender.equals(currentUserNickname, ignoreCase = true)
                ),
                onClick = onQuoteClick,
                onLongPress = { onMessageLongPress?.invoke(message) },
            )
        }
    }

    if (bubbles) {
        PaperTextMessage(
            message = message,
            displayMessage = displayMessage,
            currentUserNickname = currentUserNickname,
            myPeerID = myPeerId,
            mentionPeerIdentities = mentionPeerIdentities,
            quoteBlock = quoteBlock,
            isSelf = isSelf,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            // PaperMessageFrame triggers the long-press haptic itself.
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier,
        )
        return
    }

    // Matrix transcript: the timestamp trails the body rather than occupying its own column.
    val bodyText = remember(
        displayMessage,
        currentUserNickname,
        palette,
        colorScheme.onSurface,
        colorScheme.secondary,
        mentionPeerIdentities,
        timeFormatter,
        bubbles,
        isSelf
    ) {
        formatTextMessageBody(
            message = displayMessage,
            currentUserNickname = currentUserNickname,
            palette = palette,
            contentColor = colorScheme.onSurface,
            linkColor = colorScheme.secondary,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            includeTimestamp = true,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MessageGrouping.SENDER_TO_BODY_SPACING),
    ) {
        if (showSender) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MessageGrouping.SENDER_TOP_PADDING),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (message.isBridged) {
                    Icon(
                        imageVector = Icons.Filled.Hub,
                        contentDescription = stringResource(R.string.cd_bridged_message),
                        tint = palette.accentPurple,
                        modifier = Modifier.size(13.dp)
                    )
                }
                AnnotatedClickableText(
                    text = senderText,
                    annotationTags = listOf("nickname_click"),
                    onAnnotationClick = { tag, item ->
                        if (tag == "nickname_click" && !isSelf && onNicknameClick != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onNicknameClick.invoke(item)
                            true
                        } else {
                            false
                        }
                    },
                    onLongPress = handleLongPress,
                    modifier = Modifier.weight(1f, fill = false),
                    fontFamily = BitchatFontFamily,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MessageSenderTextStyle.copy(
                        fontFamily = BitchatFontFamily,
                        fontSize = ChatVisualTokens.MatrixBodyFontSize,
                    ),
                )
            }
        }

        quoteBlock?.let { quote ->
            Box(Modifier.padding(top = 2.dp, bottom = 2.dp)) { quote() }
        }

        AnnotatedClickableText(
            text = bodyText,
            annotationTags = listOf("geohash_click", "url_click"),
            onAnnotationClick = { tag, item ->
                when (tag) {
                    "geohash_click" -> {
                        navigateToGeohash(context, item)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        true
                    }

                    "url_click" -> {
                        openMessageUrl(context, item)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        true
                    }

                    else -> false
                }
            },
            onLongPress = handleLongPress,
            fontFamily = BitchatFontFamily,
            softWrap = true,
            overflow = TextOverflow.Visible,
            style = ChatVisualTokens.MatrixBodyStyle.copy(color = colorScheme.onSurface),
        )
    }
}

/**
 * Soft Paper rendering of a text message: sans body on a white card (ink for the user's own),
 * no timestamp inside the card. Time and delivery state sit under the run in
 * [PaperMessageMeta], so short messages stay short.
 */
@Composable
private fun PaperTextMessage(
    message: BitchatMessage,
    displayMessage: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    quoteBlock: (@Composable () -> Unit)?,
    isSelf: Boolean,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    // Matches PaperMessageFrame: a failed send sits on a plain card, so its text uses card colours.
    val onInk = isSelf && message.deliveryStatus !is DeliveryStatus.Failed
    val style = remember(palette, onInk) { paperBubbleStyle(palette, onInk) }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val bodyText = remember(displayMessage, currentUserNickname, palette, style, mentionPeerIdentities) {
        formatTextMessageBody(
            message = displayMessage,
            currentUserNickname = currentUserNickname,
            palette = palette,
            contentColor = style.content,
            linkColor = style.link,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            includeTimestamp = false,
            onInk = style.isInk,
        )
    }
    val hasBody = bodyText.isNotBlank()
    PaperMessageFrame(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
        card = hasBody || quoteBlock != null,
        below = below,
    ) {
        // A payment with no words has no card: an empty padded column would push its ticket down.
        if (hasBody || quoteBlock != null) Column(
            modifier = Modifier.padding(
                horizontal = ChatVisualTokens.BubblePaddingHorizontal,
                vertical = ChatVisualTokens.BubblePaddingVertical,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            quoteBlock?.invoke()
            if (hasBody) {
                AnnotatedClickableText(
                    text = bodyText,
                    annotationTags = listOf("geohash_click", "url_click"),
                    onAnnotationClick = { tag, item ->
                        when (tag) {
                            "geohash_click" -> {
                                navigateToGeohash(context, item)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                true
                            }

                            "url_click" -> {
                                openMessageUrl(context, item)
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                true
                            }

                            else -> false
                        }
                    },
                    onLongPress = onLongPress,
                    softWrap = true,
                    overflow = TextOverflow.Visible,
                    style = MessageBodyTextStyle.copy(color = style.content),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CashuMessageContent(
    message: BitchatMessage,
    tokens: List<String>,
    shownQuote: ShownQuote?,
    onQuoteClick: () -> Unit,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    colorScheme: ColorScheme,
    timeFormatter: SimpleDateFormat,
    bubbles: Boolean = false,
    showSender: Boolean = true,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val remainingText = tokens.fold(shownQuote?.quote?.body ?: message.content) { text, token ->
        text.replace("cashu://$token", "", ignoreCase = true)
            .replace("cashu:$token", "", ignoreCase = true)
            .replace(token, "")
    }.trim()
    if (bubbles) {
        val myPeerId = meshService.myPeerID
        val isSelf = message.isFromSelf(currentUserNickname, myPeerId)
        val displayMessage = remember(message, remainingText) { message.copy(content = remainingText) }
        val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
            {
                val quoted = shown.quoted
                QuotedMessagePreview(
                    quote = shown.quote,
                    accent = quoteAccentColor(
                        quotedSender = shown.quote.quotedSender,
                        quoted = quoted,
                        isOwnName = quoted?.isFromSelf(currentUserNickname, myPeerId)
                            ?: shown.quote.quotedSender.equals(currentUserNickname, ignoreCase = true)
                    ),
                    onClick = onQuoteClick,
                    onLongPress = { onMessageLongPress?.invoke(message) },
                )
            }
        }
        PaperTextMessage(
            message = message,
            displayMessage = displayMessage,
            currentUserNickname = currentUserNickname,
            myPeerID = myPeerId,
            mentionPeerIdentities = mentionPeerIdentities,
            quoteBlock = quoteBlock,
            isSelf = isSelf,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier,
            below = {
                tokens.forEach { token ->
                    CashuPaymentChip(token, modifier = Modifier.padding(top = 6.dp))
                }
            },
        )
        return
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (remainingText.isBlank() && shownQuote == null) {
            val palette = LocalPaperPalette.current
            val headerText = formatMessageHeaderAnnotatedString(
                message = message,
                currentUserNickname = currentUserNickname,
                myPeerID = meshService.myPeerID,
                palette = palette,
                contentColor = colorScheme.onSurface,
                timeFormatter = timeFormatter,
                includeSender = showSender
            )
            val haptic = LocalHapticFeedback.current
            AnnotatedClickableText(
                text = headerText,
                annotationTags = listOf("nickname_click"),
                onAnnotationClick = { tag, item ->
                    if (tag == "nickname_click" && onNicknameClick != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNicknameClick.invoke(item)
                        true
                    } else {
                        false
                    }
                },
                onLongPress = { onMessageLongPress?.invoke(message) },
                fontFamily = BitchatFontFamily,
                color = colorScheme.onSurface,
            )
        } else {
            TextMessageLayout(
                message = message,
                currentUserNickname = currentUserNickname,
                meshService = meshService,
                mentionPeerIdentities = mentionPeerIdentities,
                colorScheme = colorScheme,
                timeFormatter = timeFormatter,
                showSender = showSender,
                bubbles = bubbles,
                onNicknameClick = onNicknameClick,
                onMessageLongPress = onMessageLongPress,
                shownQuote = shownQuote,
                onQuoteClick = onQuoteClick,
                bodyContent = remainingText,
            )
        }
        tokens.forEach { token -> CashuPaymentChip(token) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CashuPaymentChip(
    token: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    showActions: Boolean = true,
    onClear: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val info = remember(token) { CashuTokenDecoder.decode(token) }
    val primaryLabel = listOfNotNull(info?.displayAmount, info?.mintHost)
        .joinToString(" · ")
        .ifEmpty { stringResource(R.string.cashu_pay_via) }
    var showMenu by remember { mutableStateOf(false) }

    val palette = LocalPaperPalette.current
    val ticketLabel = stringResource(R.string.cashu_ticket_label)
    val paymentDescription = stringResource(R.string.cashu_payment_description)
    if (!showActions) {
        // Compact inline pill for the composer so narrow screens never clip the send button and
        // outgoing drafts never show receiver-only "Redeem in wallet" text.
        Row(
            modifier = modifier
                .paperSurface(palette = palette, shape = PaperShapes.Chip, color = palette.sunken, elevation = PaperElevation.Flat)
                .clickable(onClick = onClick ?: {})
                .padding(start = 12.dp, end = if (onClear != null) 6.dp else 12.dp, top = 6.dp, bottom = 6.dp)
                .semantics {
                    contentDescription = "$paymentDescription: $primaryLabel"
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MonoLabel(text = ticketLabel, color = palette.accentOrange)
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.labelLarge,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onClear != null) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = androidx.compose.ui.semantics.Role.Button,
                            onClick = onClear,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.clear),
                        tint = palette.inkMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        return
    }
    Box {
        Row(
            modifier = modifier
                .widthIn(min = 220.dp, max = 300.dp)
                .height(IntrinsicSize.Min)
                .paperSurface(palette = palette, shape = PaperShapes.CardSmall, elevation = PaperElevation.Raised)
                .combinedClickable(
                    onClick = onClick ?: { redeemCashu(context, token, preferWallet = true) },
                    onLongClick = { showMenu = true }
                )
                .semantics {
                    contentDescription = buildString {
                        append(paymentDescription)
                        append(": ")
                        append(primaryLabel)
                        info?.memo?.let { append(", $it") }
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Stub: the amount, on a warm tint, torn off along a dotted perforation.
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(palette.accentOrange.copy(alpha = if (palette.isDark) 0.16f else 0.10f))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                MonoLabel(text = ticketLabel, color = palette.accentOrange)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = info?.displayAmount ?: "🥜",
                    style = PaperType.title,
                    color = palette.ink,
                    maxLines = 1,
                )
            }
            CashuPerforation(color = palette.hairline)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = info?.mintHost ?: stringResource(R.string.cashu_pay_via),
                    style = PaperType.monoValue,
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                info?.memo?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = stringResource(R.string.cashu_redeem_wallet),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.accentGreen,
                    maxLines = 1,
                )
            }
        }
        PaperDropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cashu_copy_token)) },
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Cashu token", token))
                    showMenu = false
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cashu_redeem_wallet)) },
                onClick = {
                    showMenu = false
                    redeemCashu(context, token, preferWallet = true)
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cashu_redeem_web)) },
                onClick = {
                    showMenu = false
                    redeemCashu(context, token, preferWallet = false)
                }
            )
        }
    }
}

/** Vertical dotted rule between a ticket's stub and body. */
@Composable
private fun CashuPerforation(color: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxHeight()
            .width(1.dp)
    ) {
        val dash = 3.dp.toPx()
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(size.width / 2, 0f),
            end = androidx.compose.ui.geometry.Offset(size.width / 2, size.height),
            strokeWidth = size.width,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
        )
    }
}

private fun redeemCashu(context: Context, token: String, preferWallet: Boolean) {
    val wallet = CashuTokenDecoder.walletUri(token)
    val web = CashuTokenDecoder.webRedeemUri(token) ?: return
    if (preferWallet && wallet != null) {
        val walletIntent = Intent(Intent.ACTION_VIEW, Uri.parse(wallet))
        try {
            context.startActivity(walletIntent)
            return
        } catch (_: ActivityNotFoundException) {
            // No wallet registered for cashu:, so use the explicit web fallback.
        }
    }
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web))) }
}

/**
 * Per-check target colours for the delivery marker.
 *
 * Both checks always render — grey (disabled) until an acknowledgement turns them on — so a
 * status change recolours in place and never reflows text around it. Read receipts use the
 * app's primary green rather than a separate accent. [status] == null yields the all-grey
 * baseline used while a message is still being sent.
 */
private fun deliveryCheckColors(status: DeliveryStatus?, colorScheme: ColorScheme): Pair<Color, Color> {
    val grey = colorScheme.onSurface.copy(alpha = 0.35f)
    val green = colorScheme.secondary
    return when (status) {
        is DeliveryStatus.Read -> green to green
        is DeliveryStatus.Delivered -> green to grey
        is DeliveryStatus.PartiallyDelivered -> green to grey
        is DeliveryStatus.Failed -> colorScheme.error to colorScheme.error
        else -> grey to grey
    }
}

/** Acknowledgement progress ordering, used to fire the pop only when the state advances. */
private fun deliveryCheckRank(status: DeliveryStatus): Int = when (status) {
    is DeliveryStatus.Read -> 3
    is DeliveryStatus.Delivered -> 2
    is DeliveryStatus.PartiallyDelivered -> 2
    is DeliveryStatus.Failed -> 1
    else -> 0
}

@Composable
private fun deliveryStatusDescription(status: DeliveryStatus): String {
    // Subscribe to locale/configuration changes just like stringResource().
    LocalConfiguration.current
    val context = LocalContext.current
    return when (status) {
        DeliveryStatus.Sending ->
            getStringOrFallback(context, R.string.cd_delivery_sending, "Message sending")
        DeliveryStatus.Sent ->
            getStringOrFallback(context, R.string.cd_delivery_sent, "Message sent")
        is DeliveryStatus.Delivered ->
            getStringOrFallback(context, R.string.cd_delivery_delivered, "Message delivered")
        is DeliveryStatus.Read ->
            getStringOrFallback(context, R.string.cd_delivery_read, "Message read")
        is DeliveryStatus.Failed ->
            getStringOrFallback(context, R.string.cd_delivery_failed, "Message failed to send")
        is DeliveryStatus.PartiallyDelivered ->
            getStringOrFallback(
                context,
                R.string.cd_delivery_partial,
                "Message sending, ${status.reached} of ${status.total} parts delivered",
                status.reached,
                status.total,
            )
    }
}

internal fun selectIncomingAnnouncementTarget(
    messages: List<BitchatMessage>,
    enteringIds: Set<String>,
    currentUserNickname: String,
    myPeerId: String,
): BitchatMessage? {
    if (enteringIds.isEmpty()) return null
    return messages
        .asReversed()
        .filter { it.id in enteringIds && !it.isFromSelf(currentUserNickname, myPeerId) }
        .maxByOrNull { it.timestamp.time }
}

@Composable
private fun IncomingMessageAccessibilityAnnouncer(
    messages: List<BitchatMessage>,
    enteringIds: Set<String>,
    currentUserNickname: String,
    myPeerId: String,
    enabled: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val target = remember(messages, enteringIds, currentUserNickname, myPeerId) {
        selectIncomingAnnouncementTarget(
            messages = messages,
            enteringIds = enteringIds,
            currentUserNickname = currentUserNickname,
            myPeerId = myPeerId,
        )
    }
    val latestEnabled by rememberUpdatedState(enabled)
    LaunchedEffect(target?.id) {
        val message = target ?: return@LaunchedEffect
        if (!latestEnabled) return@LaunchedEffect
        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (accessibilityManager?.isEnabled != true) return@LaunchedEffect
        val preview = messagePreviewForAccessibility(context, message)
        val announcement = getStringOrFallback(
            context,
            R.string.a11y_incoming_message,
            "New message from ${message.sender}: $preview",
            message.sender,
            preview,
        )
        @Suppress("DEPRECATION")
        view.announceForAccessibility(announcement)
    }
}

private fun messagePreviewForAccessibility(context: Context, message: BitchatMessage): String {
    return when (message.type) {
        BitchatMessageType.Message ->
            message.content.replace('\n', ' ').trim().take(120)
        BitchatMessageType.Audio ->
            getStringOrFallback(context, R.string.a11y_incoming_voice_message, "Voice message")
        BitchatMessageType.Image ->
            getStringOrFallback(context, R.string.cd_image, "Image")
        BitchatMessageType.File ->
            getStringOrFallback(context, R.string.cd_file, "File")
    }.ifBlank { "…" }
}

private fun getStringOrFallback(
    context: Context,
    resId: Int,
    fallback: String,
    vararg formatArgs: Any,
): String = try {
    if (formatArgs.isEmpty()) {
        context.getString(resId)
    } else {
        context.getString(resId, *formatArgs)
    }
} catch (_: Resources.NotFoundException) {
    fallback
}

@Composable
fun DeliveryStatusIcon(status: DeliveryStatus) {
    val statusDescription = deliveryStatusDescription(status)
    val colorScheme = MaterialTheme.colorScheme
    val (firstTarget, secondTarget) = deliveryCheckColors(status, colorScheme)
    val first by animateColorAsState(
        targetValue = firstTarget,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "firstCheckColor",
    )
    val second by animateColorAsState(
        targetValue = secondTarget,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "secondCheckColor",
    )

    // Snappy micro pop when the state advances to (more) acknowledged while on screen. Keyed on
    // the rank, not the instance, because Delivered/Read carry timestamps that would retrigger it.
    // A row that scrolls into view already delivered must not pop: only a rise from the rank this
    // icon was first shown with does.
    val rank = deliveryCheckRank(status)
    var shownRank by remember { mutableIntStateOf(rank) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(rank) {
        val previous = shownRank
        shownRank = rank
        if (rank > previous && rank >= 2) {
            scale.snapTo(1.3f)
            scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 900f))
        }
    }

    // Two glyphs, so a colour change only redraws them instead of laying out new text each frame.
    Row(
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = statusDescription }
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
    ) {
        Text(text = "✓", fontSize = 10.sp, fontWeight = FontWeight.Normal, color = first)
        Text(text = "✓", fontSize = 10.sp, fontWeight = FontWeight.Normal, color = second)
    }
}

/** Rows of one kind share a layout, so the list can reuse a scrolled-off row for the next. */
private fun messageRowContentType(message: BitchatMessage): Any =
    if (message.sender == "system") "system" else message.type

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
