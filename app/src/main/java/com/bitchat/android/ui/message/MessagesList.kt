package com.bitchat.android.ui.message

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.theme.ChatVisualTokens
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
    val following = rememberSaveable(conversationKey) { mutableStateOf(true) }
    FollowNewestMessage(conversationKey, messages, listState, following, reactionPicker)
    val anchorKey = rememberFirstVisibleAnchorKey(listState)
    StopFollowingWhenScrolledAway(conversationKey, listState, anchorKey, following, onScrolledUpChanged)
    CountUnseenMessages(conversationKey, messages, rowKeys, myPeerID, anchorKey, onUnseenCountChanged)
    ScrollToNewestWhenToggled(forceScrollToBottom, conversationKey, messages, listState, following)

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
        enabled = following.value,
    )

    // Keyed on the newest message as well as the count: at the retention cap every arrival evicts
    // the oldest message, so the count alone stops changing.
    val listShape = messages.size to messages.lastOrNull()?.let(rowKeys::keyOf)
    val placementArmed = rememberPlacementArmed(conversationKey, listShape)
    val risesInPlace = rememberRisesInPlace(conversationKey, listShape, listState, following, reactionPicker)

    val quoteHighlight = remember(conversationKey) { QuoteHighlight() }
    val showQuoted = rememberQuoteJump(messages, listState, following, quoteHighlight, replyLabels)
    val imageGallery = rememberImageGallery(messages)
    // Resolved when the list measures, so a change in the caller's padding (the composer above
    // the main chat growing) re-measures the list without recomposing it.
    val transcriptPadding = remember(contentPadding) { transcriptPadding(contentPadding) }
    LazyColumn(
        state = listState,
        contentPadding = transcriptPadding,
        // Spacing is owned by each item. The exported transcript uses a consistent 8.dp rhythm;
        // a new speaker gets additional separation from the visible sender row's top inset.
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier = modifier.hostsReactionPicker(reactionPicker, contentPadding),
        reverseLayout = true
    ) {
        val reversed = messages.asReversed()
        itemsIndexed(
            items = reversed,
            key = { _, message -> rowKeys.keyOf(message) },
            // Lets a scrolled-off photo row be reused for the next photo, not for a line of text.
            contentType = { _, message -> messageRowContentType(message) }
        ) { reversedIndex, message ->
            val place = placeInTranscript(messages, reversedIndex)
            // The time label moves on to an arrival by the same sender, as part of its movement.
            val handsOnTime = !place.endsRun && risesInPlace && placementArmed && place.next?.id in enteringIds
            // Eased, as the message before this one can go away while it is on screen.
            val topSpacing by animateDpAsState(place.topSpacing, RunChangeSpec, label = "topSpacing")
            val shownQuote = rememberShownQuote(message, messages, replyLabels)
            TranscriptRow(
                message = message,
                rowKey = rowKeys.keyOf(message),
                place = place,
                topSpacing = topSpacing,
                handsOnTime = handsOnTime,
                enteringIds = enteringIds,
                risesInPlace = risesInPlace,
                placementArmed = placementArmed,
                listState = listState,
                reactionPicker = reactionPicker,
                quoteHighlight = quoteHighlight,
                onReply = onReply,
            ) { rowModifier ->
                MessageItem(
                    message = message,
                    endsRun = place.endsRun,
                    handsOnTime = handsOnTime,
                    namesSpeaker = isGroupConversation || !message.isPrivate,
                    shownQuote = shownQuote,
                    onQuoteClick = { shownQuote?.let { showQuoted(message, it) } },
                    currentUserNickname = currentUserNickname,
                    meshService = meshService,
                    mentionPeerIdentities = resolvedMentionPeerIdentities,
                    showSender = !place.isGrouped,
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
                    modifier = rowModifier
                )
            }
        }
    }
}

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
