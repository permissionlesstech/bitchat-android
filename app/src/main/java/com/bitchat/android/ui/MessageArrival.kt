package com.bitchat.android.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.BitchatMotion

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
