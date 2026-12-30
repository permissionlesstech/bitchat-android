package com.bitchat.android.ui

import androidx.activity.compose.LocalActivity
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.replies.SwipeToReply
import androidx.compose.runtime.snapshots.Snapshot
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperSwap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.draw.clipToBounds
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.view.accessibility.AccessibilityManager
import androidx.core.net.toUri
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.miniAppInvite
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.spam.SpamVerdict
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.reactions.trackReactionHold
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.replies.QuotedMessagePreview
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.miniapps.MiniAppInviteMessage
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.replies.quoteAccentColor
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.bitchat.android.features.media.ImageBoundsCache
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.PaperType
import java.text.SimpleDateFormat


// VoiceNotePlayer moved to com.bitchat.android.ui.media.VoiceNotePlayer

/**
 * Message display components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

/*
 * An arrival is one movement: the new message rises from behind the composer and pushes the
 * conversation up ahead of it. Both halves therefore share one spring. The rows above are moved by
 * LazyColumn's own placement animation, the new row by a graphics layer.
 */
private const val ArrivalDamping = Spring.DampingRatioNoBouncy
private const val ArrivalStiffness = 520f

private val MessageEntrySpec: AnimationSpec<Float> =
    spring(dampingRatio = ArrivalDamping, stiffness = ArrivalStiffness)

private val MessagePlacementSpec: FiniteAnimationSpec<IntOffset> = spring(
    dampingRatio = ArrivalDamping,
    stiffness = ArrivalStiffness,
    visibilityThreshold = IntOffset.VisibilityThreshold
)

/** The new message is fully opaque by this much of its way, before it has cleared the composer. */
private const val ArrivalOpaqueAt = 0.4f

/** Further from the newest message than this, following jumps there rather than scrolling past all. */
private const val MaxAnimatedFollowDistance = 12

/** Fewer than [ImageBoundsCache] holds, so that measuring them never pushes out one another. */
private const val PremeasuredPhotos = 256

/** Removals are not worth dwelling on. */
private val MessageFadeOutSpec: FiniteAnimationSpec<Float> = tween(BitchatMotion.QUICK_MS)

/**
 * How long placement animation stays armed after the list gains or loses a message.
 *
 * Comfortably longer than [MessagePlacementSpec] takes to settle, so an arrival's push is never cut
 * short. Stretched with the system's animation speed.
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
    var previous: List<BitchatMessage> = emptyList()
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
    val before = previous
    previous = messages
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
    val unseen = messages.filter { known.add(it.id) }
    // A live voice note takes another ID once its recording is here. It is on screen already.
    val gone = if (unseen.isEmpty()) emptySet() else {
        val ids = messages.mapTo(HashSet(messages.size)) { it.id }
        before.filter { it.id !in ids }.mapTo(HashSet()) { it.senderPeerID to it.timestamp }
    }
    val added = unseen.filter { it.senderPeerID == null || (it.senderPeerID to it.timestamp) !in gone }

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

/**
 * Which row of the list each message has.
 *
 * That is its ID, except for media that takes another one while it is on screen, as a live voice
 * note does once its recording is here: it stays the row it was instead of being replaced by a
 * new one.
 */
internal class MessageRowKeys {
    /** The rows of media by who sent it when, which stays the same. */
    private var mediaRows = emptyMap<Pair<String, Long>, String>()
    private var rows = emptyMap<String, String>()

    fun update(messages: List<BitchatMessage>) {
        val media = HashMap<Pair<String, Long>, String>()
        val renamed = HashMap<String, String>()
        var ids: Set<String>? = null
        messages.forEach { message ->
            val sender = message.senderPeerID
            if (message.type == BitchatMessageType.Message || sender == null) return@forEach
            val origin = sender to message.timestamp.time
            if (origin in media) return@forEach
            val row = mediaRows[origin]
            val isRenamed = row != null && row != message.id &&
                row !in (ids ?: messages.mapTo(HashSet()) { it.id }.also { ids = it })
            if (isRenamed) renamed[message.id] = row
            media[origin] = if (isRenamed) row else message.id
        }
        mediaRows = media
        rows = renamed
    }

    fun keyOf(message: BitchatMessage): String = rows[message.id] ?: message.id

    fun messageIDOf(key: String): String = rows.entries.firstOrNull { it.value == key }?.key ?: key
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

/** Silences a voice note once its conversation is left, or the message itself is gone. */
@Composable
private fun VoiceNotesStayInConversation(conversationKey: Any?, messages: List<BitchatMessage>) {
    val context = LocalContext.current
    val playback = remember(context) { VoiceNotePlayback.getInstance(context) }
    val activity = LocalActivity.current
    // Two conversations can be on screen, one below a sheet, so only the note's own may stop it.
    val playing = playback.playing
    var ownNote by remember(conversationKey) { mutableStateOf<String?>(null) }
    DisposableEffect(playback, conversationKey) {
        playback.retryUnplayable()
        onDispose {
            if (activity?.isChangingConfigurations != true && playback.playing == ownNote) playback.pause()
        }
    }
    LaunchedEffect(conversationKey, messages, playing) {
        val isHere = playing != null &&
            messages.any { it.type == BitchatMessageType.Audio && it.content.trim() == playing }
        if (isHere) ownNote = playing
        else if (playing != null && playing == ownNote) playback.forget(playing)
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

    val rowKeys = remember(conversationKey) { MessageRowKeys() }
    remember(rowKeys, messages) { rowKeys.update(messages) }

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
        val newestOnScreen = (firstVisibleAnchorKey as? String)?.let(rowKeys::messageIDOf)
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
    val listShape = messages.size to messages.lastOrNull()?.let(rowKeys::keyOf)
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
                // One that is still lit goes out on the way.
                val goesOut = launch {
                    if (highlight.value > 0f) highlight.animateTo(0f, tween(BitchatMotion.QUICK_MS))
                }
                // A third of the way up rather than at the bottom edge, where the composer sits.
                val lift = listState.layoutInfo.viewportSize.height / 3
                listState.animateScrollToItem(messages.lastIndex - index, scrollOffset = -lift)
                goesOut.join()
                highlightedID = target.id
                highlight.animateTo(1f, tween(BitchatMotion.QUICK_MS))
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
            key = { _, message -> rowKeys.keyOf(message) },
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
            val rowKey = rowKeys.keyOf(message)
            val arrivedWith = remember(rowKey) {
                enteringIds.takeIf { risesInPlace && placementArmed && message.id in it }
            }
            val entryModifier = if (arrivedWith != null) {
                val entry = remember(rowKey) { Animatable(0f) }
                LaunchedEffect(rowKey) { entry.animateTo(1f, MessageEntrySpec) }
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

            // Eased, as the message before this one can go away while it is on screen.
            val topSpacing by animateDpAsState(
                MessageGrouping.topSpacingFor(
                    isGrouped = isGrouped,
                    // The rule of a new day brings its own room.
                    isFirstInList = originalIndex == 0 || newDay,
                ),
                RunChangeSpec,
                label = "topSpacing",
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
            val showsDay = needsDayDivider(previous, message, System.currentTimeMillis())
            AnimatedRowSlot(if (showsDay) ({ PaperDayDivider(date = message.timestamp) }) else null)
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

private fun LazyListState.isAtRestOnLatest(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0 && !isScrollInProgress

/** Brings the newest message into view: gliding from nearby, at once from far up. */
private suspend fun LazyListState.followToLatest() {
    // A scroll that goes nowhere would still cut short the movement of an arrival.
    if (isAtRestOnLatest()) return
    if (firstVisibleItemIndex <= MaxAnimatedFollowDistance) glideToLatest() else scrollToItem(0)
}

/**
 * Glides to the newest message in one movement, on the spring of an arrival.
 *
 * `animateScrollToItem` heads for a guessed distance while the message is still out of view, brakes
 * there, and only then sets off for the rest. This aims anew on every frame and keeps its speed, so
 * a wrong guess, or another message on the way, bends the movement instead of interrupting it.
 */
private suspend fun LazyListState.glideToLatest() {
    val timeScale = motionTimeScale()
    if (timeScale <= 0f) {
        scrollToItem(0)
        return
    }
    val spring = FloatSpringSpec(ArrivalDamping, ArrivalStiffness)
    scroll {
        var velocity = 0f
        var lastFrame = withFrameNanos { it }
        while (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0) {
            val frame = withFrameNanos { it }
            val elapsed = ((frame - lastFrame) / timeScale).toLong()
            lastFrame = frame
            val distance = distanceToLatest()
            val left = spring.getValueFromNanos(elapsed, distance, 0f, velocity)
            velocity = spring.getVelocityFromNanos(elapsed, distance, 0f, velocity)
            // The newest message is at the start of the reversed list. The last pixel is not eased.
            val step = if (left < 1f) distance else distance - left
            if (step > 0f && scrollBy(-step) == 0f) break
        }
    }
}

/** How much slower than designed the system plays animations; 0 when they are turned off. */
private suspend fun motionTimeScale(): Float =
    currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f

/** Exact once the newest message is in view; until then its unseen neighbours count as average. */
private fun LazyListState.distanceToLatest(): Float {
    val visible = layoutInfo.visibleItemsInfo
    val averageSize = if (visible.isEmpty()) 0f else visible.sumOf { it.size }.toFloat() / visible.size
    return firstVisibleItemIndex * averageSize + firstVisibleItemScrollOffset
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
    /** Whether this is the last message of its author's run (meta label sits under it). */
    endsRun: Boolean = true,
    /** See [PaperRowContext.handsOnTime]. */
    handsOnTime: Boolean = false,
    /** False in a chat with one person, where the header already says who writes. */
    namesSpeaker: Boolean = true,
    /** The quote at the top of a reply, or null for any other message. */
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    showSender: Boolean = true,
    /** Set when the spam filter's debug bypass let this message through; tints the row red. */
    spamVerdict: SpamVerdict? = null,
    reactions: List<MessageReaction> = emptyList(),
    onToggleReaction: ((String) -> Unit)? = null,
    topSpacing: Dp = 0.dp,
    onNicknameClick: ((String) -> Unit)? = null,
    onMessageLongPress: ((BitchatMessage) -> Unit)? = null,
    onCancelTransfer: ((BitchatMessage) -> Unit)? = null,
    onRetryFailed: ((BitchatMessage) -> Unit)? = null,
    onImageClick: ((String, List<String>, Int) -> Unit)? = null,
    imageGallery: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val timeFormatter = rememberMessageTimeFormatter()
    val spamModifier = if (spamVerdict != null) {
        Modifier
            .background(colorScheme.error.copy(alpha = 0.18f), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
    } else {
        Modifier
    }

    val latestToggleReaction by rememberUpdatedState(onToggleReaction)
    val latestRetry by rememberUpdatedState(onRetryFailed)
    val canRetry = onRetryFailed != null
    val latestMessage by rememberUpdatedState(message)
    val rowContext = remember(endsRun, handsOnTime, namesSpeaker, reactions, canRetry) {
        PaperRowContext(
            endsRun = endsRun,
            handsOnTime = handsOnTime,
            namesSpeaker = namesSpeaker,
            reactions = reactions,
            onToggleReaction = { emoji -> latestToggleReaction?.invoke(emoji) },
            onRetryFailed = if (canRetry) ({
                // The label can still be pressed while it fades out, which must not send it twice.
                if (latestMessage.deliveryStatus is DeliveryStatus.Failed) latestRetry?.invoke(latestMessage)
            }) else null,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topSpacing)
            .then(spamModifier),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        CompositionLocalProvider(LocalPaperRowContext provides rowContext) {
            MessageTextWithClickableNicknames(
                message = message,
                shownQuote = shownQuote,
                onQuoteClick = onQuoteClick,
                currentUserNickname = currentUserNickname,
                meshService = meshService,
                mentionPeerIdentities = mentionPeerIdentities,
                timeFormatter = timeFormatter,
                showSender = showSender,
                onNicknameClick = onNicknameClick,
                onMessageLongPress = onMessageLongPress,
                onCancelTransfer = onCancelTransfer,
                onImageClick = onImageClick,
                imageGallery = imageGallery,
                modifier = Modifier.fillMaxWidth()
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
    shownQuote: ShownQuote?,
    onQuoteClick: () -> Unit,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    timeFormatter: SimpleDateFormat,
    showSender: Boolean,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    imageGallery: List<String> = emptyList(),
    modifier: Modifier = Modifier
) {
    if (message.type != BitchatMessageType.Message) {
        com.bitchat.android.ui.media.MediaMessageItem(
            message = message,
            myPeerID = meshService.myPeerID,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            onCancelTransfer = onCancelTransfer,
            onImageClick = onImageClick,
            galleryPaths = imageGallery,
            modifier = modifier
        )
        return
    }

    val miniApp = remember(message) { message.miniAppInvite }
    if (miniApp != null) {
        MiniAppInviteMessage(
            message = message,
            invite = miniApp,
            myPeerID = meshService.myPeerID,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier
        )
        return
    }

    val cashuTokens = remember(message.content) {
        CashuTokenDecoder.extractTokens(message.content)
    }
    if (cashuTokens.isNotEmpty() && !message.isAppNotice) {
        CashuMessageContent(
            message = message,
            tokens = cashuTokens,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier
        )
        return
    }

    val line: @Composable (BitchatMessage, String) -> Unit = { shown, text ->
        PaperSystemLine(
            message = shown,
            text = text,
            timeFormatter = timeFormatter,
            onLongPress = onMessageLongPress?.let { { it(message) } },
            modifier = modifier,
        )
    }
    val bubble: @Composable (BitchatMessage) -> Unit = { shown ->
        TextMessageLayout(
            message = shown,
            shownQuote = shownQuote,
            onQuoteClick = onQuoteClick,
            currentUserNickname = currentUserNickname,
            meshService = meshService,
            mentionPeerIdentities = mentionPeerIdentities,
            timeFormatter = timeFormatter,
            showSender = showSender,
            onNicknameClick = onNicknameClick,
            onMessageLongPress = onMessageLongPress,
            modifier = modifier,
        )
    }
    val actionLine = remember(message) { actionLineOf(message) }
    when {
        message.isAppNotice -> line(message, message.content)
        // An action that failed turns into a bubble, which is where a failure is shown and retried.
        actionLine != null -> PaperSwap(
            state = message,
            contentKey = { it.deliveryStatus is DeliveryStatus.Failed },
        ) { shown -> if (shown.deliveryStatus is DeliveryStatus.Failed) bubble(shown) else line(shown, actionLine) }
        else -> bubble(message)
    }
}

@Composable
internal fun TextMessageLayout(
    message: BitchatMessage,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    shownQuote: ShownQuote? = null,
    onQuoteClick: () -> Unit = {},
    bodyContent: String = shownQuote?.quote?.body ?: message.content,
) {
    val myPeerId = meshService.myPeerID
    val displayMessage = remember(message, bodyContent) {
        if (bodyContent == message.content) message else message.copy(content = bodyContent)
    }
    val isSelf = message.isFromSelf(myPeerId)
    val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
        {
            val quoted = shown.quoted
            QuotedMessagePreview(
                quote = shown.quote,
                accent = quoteAccentColor(
                    quoted = quoted,
                    // Of a message that is not here, only the name in the quote is known.
                    isOwn = quoted?.isFromSelf(myPeerId)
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
    )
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
    // A few emoji alone need no card. A reply keeps it for its quote, a failed send for its frame.
    val emojiSize = remember(displayMessage.content) { emojiOnlySize(displayMessage.content) }
    val isBareEmoji = emojiSize != null && quoteBlock == null
    // Matches PaperMessageFrame: a failed send sits on a plain card, so its text uses card colours.
    // So do bare emoji, which lie on the paper: some are drawn in the colour of the text.
    val onInk = isSelf && !isBareEmoji
    val failedFraction = failedFraction(message, isSelf)
    val style = remember(palette, onInk, failedFraction) { paperBubbleStyle(palette, onInk, failedFraction) }
    val cardPresence = if (isBareEmoji) failedFraction else 1f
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
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
        card = hasBody || quoteBlock != null,
        cardOnlyOnceFailed = isBareEmoji,
        below = below,
    ) {
        // A payment with no words has no card: an empty padded column would push its ticket down.
        if (hasBody || quoteBlock != null) Column(
            modifier = Modifier.padding(
                horizontal = lerp(4.dp, ChatVisualTokens.BubblePaddingHorizontal, cardPresence),
                vertical = lerp(0.dp, ChatVisualTokens.BubblePaddingVertical, cardPresence),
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
                    // The words take the press before the card around them does.
                    onLongPress = onLongPress,
                    softWrap = true,
                    overflow = TextOverflow.Visible,
                    // Each message reads in the direction of its own language, not the app's.
                    style = MessageBodyTextStyle.copy(
                        color = style.content,
                        textDirection = TextDirection.Content,
                    ).let { if (emojiSize == null) it else it.copy(fontSize = emojiSize, lineHeight = emojiSize * 1.25f) },
                )
            }
        }
    }
}

@Composable
private fun CashuMessageContent(
    message: BitchatMessage,
    tokens: List<String>,
    shownQuote: ShownQuote?,
    onQuoteClick: () -> Unit,
    currentUserNickname: String,
    meshService: MeshService,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    timeFormatter: SimpleDateFormat,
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
    val myPeerId = meshService.myPeerID
    val isSelf = message.isFromSelf(myPeerId)
    val displayMessage = remember(message, remainingText) { message.copy(content = remainingText) }
    val quoteBlock: (@Composable () -> Unit)? = shownQuote?.let { shown ->
        {
            val quoted = shown.quoted
            QuotedMessagePreview(
                quote = shown.quote,
                accent = quoteAccentColor(
                    quoted = quoted,
                    // Of a message that is not here, only the name in the quote is known.
                    isOwn = quoted?.isFromSelf(myPeerId)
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
    val primaryLabel = listOfNotNull(info?.displayAmount?.let(RtlBidiHelper::isolateLtr), info?.mintHost)
        .joinToString(" · ")
        .ifEmpty { stringResource(R.string.cashu_pay_via) }
    var showMenu by remember(token) { mutableStateOf(false) }
    var showNoWallet by remember(token) { mutableStateOf(false) }
    val redeem = { showNoWallet = !openInCashuWallet(token, context::startActivity) }
    val copyToken = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Cashu token", token))
    }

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
            Row(modifier = Modifier.weight(1f, fill = false)) {
                val mintHost = info?.mintHost
                val amount = info?.displayAmount?.let(RtlBidiHelper::isolateLtr)
                val style = MaterialTheme.typography.labelLarge
                if (amount != null || mintHost == null) {
                    Text(
                        text = when {
                            amount == null -> primaryLabel
                            mintHost == null -> amount
                            else -> "$amount · "
                        },
                        style = style,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // The ₿ can come from a taller fallback font, which moves the line down.
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                if (mintHost != null) {
                    CashuMintHost(
                        host = mintHost,
                        style = style,
                        color = palette.ink,
                        modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                    )
                }
            }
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
                        imageVector = PaperIcons.Close,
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
                .widthIn(min = 220.dp, max = 300.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f))
                .height(IntrinsicSize.Min)
                .paperSurface(palette = palette, shape = PaperShapes.CardSmall, elevation = PaperElevation.Raised)
                .combinedClickable(
                    onClick = onClick ?: redeem,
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
                    text = info?.displayAmount?.let(RtlBidiHelper::isolateLtr) ?: "🥜",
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
                CashuMintHost(
                    host = info?.mintHost,
                    style = PaperType.monoValue,
                    color = palette.inkMuted,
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
                    color = palette.link,
                    // Wraps with large text; the ticket is measured by its content and grows.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PaperDropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
            actions = listOf(
                PaperMenuAction(
                    title = stringResource(R.string.cashu_copy_token),
                    icon = PaperIcons.Copy,
                    onClick = copyToken
                ),
                PaperMenuAction(
                    title = stringResource(R.string.cashu_redeem_wallet),
                    icon = PaperIcons.Download,
                    onClick = redeem
                )
            )
        )
        if (showNoWallet) {
            PaperAlertDialog(
                onDismissRequest = { showNoWallet = false },
                title = stringResource(R.string.cashu_no_wallet_title),
                text = stringResource(R.string.cashu_no_wallet_message),
                confirm = PaperDialogAction(
                    text = stringResource(R.string.cashu_copy_token),
                    onClick = {
                        showNoWallet = false
                        copyToken()
                    }
                ),
                dismiss = PaperDialogAction(
                    text = stringResource(R.string.cancel),
                    onClick = { showNoWallet = false },
                    style = PaperButtonStyle.Text
                )
            )
        }
    }
}

/**
 * The mint of a token on one line. The end of a host name says who owns it, so a name that is too
 * long loses its start: anybody can put a trusted name in front of their own.
 */
@Composable
private fun CashuMintHost(
    host: String?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = host ?: stringResource(R.string.cashu_pay_via),
        style = if (host == null) style else style.copy(textDirection = TextDirection.Ltr),
        color = color,
        maxLines = 1,
        overflow = if (host == null) TextOverflow.Ellipsis else TextOverflow.StartEllipsis,
        modifier = modifier,
    )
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

/** Opens [token] in a wallet app. Returns false if none is installed that can take it. */
internal fun openInCashuWallet(token: String, startActivity: (Intent) -> Unit): Boolean {
    val wallet = CashuTokenDecoder.walletUri(token) ?: return false
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, wallet.toUri()))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/**
 * The mark of a delivery state. Each has a shape of its own, so that it reads without its colour:
 * a clock while the message is on its way out, one check once it left, two once it arrived. Read
 * is the only one in colour. [DeliveryStatus.Failed] has a label of its own in the transcript.
 */
private fun deliveryIcon(status: DeliveryStatus): ImageVector = when (status) {
    is DeliveryStatus.Read, is DeliveryStatus.Delivered -> PaperIcons.CheckCheck
    is DeliveryStatus.Sent -> PaperIcons.Check
    is DeliveryStatus.Failed -> PaperIcons.CircleAlert
    is DeliveryStatus.Sending, is DeliveryStatus.PartiallyDelivered -> PaperIcons.Clock
}

/** Acknowledgement progress ordering, used to fire the pop only when the state advances. */
private fun deliveryCheckRank(status: DeliveryStatus): Int = when (status) {
    is DeliveryStatus.Read -> 3
    is DeliveryStatus.Delivered -> 2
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
    myPeerId: String,
): BitchatMessage? {
    if (enteringIds.isEmpty()) return null
    return messages
        .asReversed()
        .filter { it.id in enteringIds && !it.isFromSelf(myPeerId) }
        .maxByOrNull { it.timestamp.time }
}

@Composable
private fun IncomingMessageAccessibilityAnnouncer(
    messages: List<BitchatMessage>,
    enteringIds: Set<String>,
    myPeerId: String,
    enabled: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val target = remember(messages, enteringIds, myPeerId) {
        selectIncomingAnnouncementTarget(
            messages = messages,
            enteringIds = enteringIds,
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
        BitchatMessageType.Message -> message.miniAppInvite?.let {
            getStringOrFallback(context, R.string.mini_app_preview, it.name, it.name)
        } ?: message.content.replace('\n', ' ').trim().take(120)
        BitchatMessageType.Audio ->
            getStringOrFallback(context, R.string.a11y_incoming_voice_message, "Voice message")
        BitchatMessageType.Image ->
            getStringOrFallback(context, R.string.cd_image, "Image")
        BitchatMessageType.Video ->
            getStringOrFallback(context, R.string.cd_video, "Video")
        BitchatMessageType.File ->
            getStringOrFallback(context, R.string.cd_file, "File")
    }.ifBlank { "…" }
}

/** What a person is called when nobody told us their name. */
internal fun unknownPersonLabel(context: Context): String =
    getStringOrFallback(context, R.string.unknown, "Unknown")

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
    val palette = LocalPaperPalette.current
    val color by animatePaperColorAsState(
        targetValue = when (status) {
            is DeliveryStatus.Read -> palette.accentGreen
            is DeliveryStatus.Failed -> palette.accentRed
            else -> palette.inkFaint
        },
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "deliveryColor",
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

    Crossfade(
        targetState = deliveryIcon(status),
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "deliveryIcon",
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = statusDescription }
            // Grows with the time beside it. All states are equally wide, so a change moves nothing.
            .size(with(LocalDensity.current) { DeliveryIconSize.toDp() })
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
    ) { Icon(imageVector = it, contentDescription = null, tint = color, modifier = Modifier.fillMaxSize()) }
}

private val DeliveryIconSize = 15.sp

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
