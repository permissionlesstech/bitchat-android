package com.bitchat.android.ui.message

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.IntOffset
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.delay

/*
 * An arrival is one movement: the new message rises from behind the composer and pushes the
 * conversation up ahead of it. Both halves therefore share one spring. The rows above are moved by
 * LazyColumn's own placement animation, the new row by a graphics layer.
 */
internal const val ArrivalDamping = Spring.DampingRatioNoBouncy
internal const val ArrivalStiffness = 520f

internal val MessageEntrySpec: AnimationSpec<Float> =
    spring(dampingRatio = ArrivalDamping, stiffness = ArrivalStiffness)

internal val MessagePlacementSpec: FiniteAnimationSpec<IntOffset> = spring(
    dampingRatio = ArrivalDamping,
    stiffness = ArrivalStiffness,
    visibilityThreshold = IntOffset.VisibilityThreshold
)

/** The new message is fully opaque by this much of its way, before it has cleared the composer. */
internal const val ArrivalOpaqueAt = 0.4f

/** Removals are not worth dwelling on. */
internal val MessageFadeOutSpec: FiniteAnimationSpec<Float> = tween(BitchatMotion.QUICK_MS)

/**
 * How long placement animation stays armed after the list gains or loses a message.
 *
 * Comfortably longer than [MessagePlacementSpec] takes to settle, so an arrival's push is never cut
 * short. Stretched with the system's animation speed.
 */
internal const val PlacementArmWindowMs = 600L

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
 * Whether rows may animate to their places, armed only briefly around a genuine change of the list.
 *
 * Placement animation exists to soften insertions and removals. But *any* relayout moves every
 * item — the keyboard opening behind a bottom sheet, that sheet closing again, the composer
 * growing a line — and animating those made the whole conversation lurch. Off, items track the
 * viewport exactly.
 *
 * Derived during composition: an effect would arm it one frame after the change, by when the
 * rows have already been laid out in their new places.
 */
@Composable
internal fun rememberPlacementArmed(conversationKey: Any?, listShape: Any): Boolean {
    var settledShape by remember(conversationKey) { mutableStateOf(listShape) }
    val placementArmed = listShape != settledShape
    LaunchedEffect(conversationKey, listShape) {
        delay((PlacementArmWindowMs * motionTimeScale()).toLong())
        settledShape = listShape
    }
    return placementArmed
}

/**
 * Whether the reader rests on the newest message, so that an arrival can push the rest up.
 * Decided once per change of the list.
 */
@Composable
internal fun rememberRisesInPlace(
    conversationKey: Any?,
    listShape: Any,
    listState: LazyListState,
    following: State<Boolean>,
    reactionPicker: ReactionPickerState?,
): Boolean {
    val risesInPlace = remember(conversationKey, listShape) {
        Snapshot.withoutReadObservation {
            following.value && reactionPicker?.target == null && listState.isAtRestOnLatest()
        }
    }
    // LazyColumn otherwise holds on to the row it showed first, which leaves the arrival out of view
    // below it. Asked for before the new list is measured, and without a change of position, this
    // keeps its item animations running; scrolling afterwards would cancel them all.
    val pinnedShape = remember(conversationKey) { arrayOf(listShape) }
    SideEffect {
        if (pinnedShape[0] != listShape) {
            pinnedShape[0] = listShape
            if (risesInPlace) listState.requestScrollToItem(0)
        }
    }
    return risesInPlace
}
