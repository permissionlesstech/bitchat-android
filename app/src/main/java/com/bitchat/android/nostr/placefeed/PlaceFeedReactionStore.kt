package com.bitchat.android.nostr.placefeed

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MAX_TRACKED_REACTION_TARGETS = 1_000
private const val MAX_TRACKED_REACTION_EVENTS = 2_000

/** What one kind-7 event stands for: who reacted to which note, and with what. */
internal data class PlaceFeedReactionMeta(
    val targetId: String,
    val emoji: String,
    val actorPubkey: String
)

/**
 * Reactions on the loaded notes: who reacted with what, the events behind each reaction so a
 * deletion can be matched, and the counts shown. Confined to the manager's (main) thread.
 */
internal class PlaceFeedReactionStore(
    private val notes: PlaceFeedNoteStore,
    private val ownKeys: PlaceFeedOwnKeys
) {

    private val _reactionsByPostId = MutableStateFlow<Map<String, List<PlaceFeedReaction>>>(emptyMap())
    val reactionsByPostId: StateFlow<Map<String, List<PlaceFeedReaction>>> = _reactionsByPostId.asStateFlow()

    private val reactionEventIds = mutableSetOf<String>()
    private val reactionActorsByTarget = mutableMapOf<String, MutableMap<String, MutableSet<String>>>()
    private val reactionEmojiOrderByTarget = mutableMapOf<String, MutableList<String>>()
    private val ownReactionEventIds = mutableMapOf<String, String>()
    private val reactionMetaByEventId = mutableMapOf<String, PlaceFeedReactionMeta>()
    private var nextReactionOrphanSweepAt = MAX_TRACKED_REACTION_TARGETS

    /** The notes that have reactions, loaded or not. */
    val targetIds: Set<String> get() = reactionActorsByTarget.keys

    /** The tracked reaction events, oldest first. */
    val eventIds: Set<String> get() = reactionMetaByEventId.keys

    fun hasSeen(eventId: String): Boolean = eventId in reactionEventIds

    fun metaOf(eventId: String): PlaceFeedReactionMeta? = reactionMetaByEventId[eventId]

    fun actorsOf(targetId: String, emoji: String): Set<String> =
        reactionActorsByTarget[targetId]?.get(emoji).orEmpty()

    fun apply(
        targetId: String,
        emoji: String,
        actorPubkey: String,
        eventId: String
    ): Boolean {
        val normTarget = targetId.lowercase()
        val normActor = actorPubkey.lowercase()

        if (normTarget !in reactionActorsByTarget && reactionActorsByTarget.size >= nextReactionOrphanSweepAt) {
            val orphans = reactionActorsByTarget.keys.filter { !notes.isLoaded(it) }
            if (orphans.isEmpty()) {
                nextReactionOrphanSweepAt = reactionActorsByTarget.size + 250
            } else {
                val updatedPublished = _reactionsByPostId.value.toMutableMap()
                for (key in orphans.take(maxOf(1, reactionActorsByTarget.size / 4))) {
                    reactionActorsByTarget.remove(key)
                    reactionEmojiOrderByTarget.remove(key)
                    updatedPublished.remove(key)
                }
                _reactionsByPostId.value = updatedPublished
                nextReactionOrphanSweepAt = maxOf(MAX_TRACKED_REACTION_TARGETS, reactionActorsByTarget.size)
            }
        }

        reactionMetaByEventId[eventId] = PlaceFeedReactionMeta(normTarget, emoji, normActor)
        val byEmoji = reactionActorsByTarget.getOrPut(normTarget) { mutableMapOf() }
        val actors = byEmoji.getOrPut(emoji) { mutableSetOf() }
        val inserted = actors.add(normActor)

        if (ownKeys.isOwn(normActor)) {
            ownReactionEventIds[targetKey(normTarget, emoji)] = eventId
        }
        if (!inserted) return false

        val order = reactionEmojiOrderByTarget.getOrPut(normTarget) { mutableListOf() }
        if (emoji !in order) order.add(emoji)
        rebuildAggregatedReactions(normTarget)
        return true
    }

    fun remove(targetId: String, emoji: String, actorPubkey: String) {
        val normTarget = targetId.lowercase()
        val normActor = actorPubkey.lowercase()
        val byEmoji = reactionActorsByTarget[normTarget] ?: return
        val actors = byEmoji[emoji] ?: return
        if (!actors.remove(normActor)) return
        if (actors.isEmpty()) byEmoji.remove(emoji)
        if (byEmoji.isEmpty()) reactionActorsByTarget.remove(normTarget)
        rebuildAggregatedReactions(normTarget)
    }

    /**
     * Every event of ours, signed by [actorPubkey], behind the reaction [emoji] on [targetId]. A
     * retraction must cover them all (e.g. removed and re-added earlier), or a surviving one would
     * bring it back on the next load.
     */
    fun ownEventIds(targetId: String, emoji: String, actorPubkey: String): Set<String> {
        val eventIds = LinkedHashSet<String>()
        ownReactionEventIds[targetKey(targetId, emoji)]?.let { eventIds.add(it) }
        // Also look in the metadata: our stored reaction may have arrived before our keys resolved.
        reactionMetaByEventId.entries
            .filter { (_, meta) ->
                meta.targetId == targetId && meta.emoji == emoji &&
                    meta.actorPubkey == actorPubkey
            }
            .mapTo(eventIds) { it.key }
        return eventIds
    }

    /** Forgets one of our own events once its deletion is out; the reaction shown stays. */
    fun forgetOwnEvent(eventId: String, targetId: String, emoji: String) {
        val key = targetKey(targetId, emoji)
        reactionMetaByEventId.remove(eventId)
        if (ownReactionEventIds[key] == eventId) {
            ownReactionEventIds.remove(key)
        }
    }

    /** Removes our reaction [emoji] on [targetId] once none of its events is left. */
    fun removeOwn(targetId: String, emoji: String, actorPubkey: String) {
        ownReactionEventIds.remove(targetKey(targetId, emoji))
        remove(targetId, emoji, actorPubkey)
    }

    /** Takes back the reaction behind the deleted event [eventId], which stood for [reaction]. */
    fun retractEvent(eventId: String, reaction: PlaceFeedReactionMeta) {
        reactionMetaByEventId.remove(eventId)
        // The same author may have another undeleted event for this emoji (removed and
        // re-added): keep them shown while any such event remains.
        val otherBacking = reactionMetaByEventId.entries.firstOrNull { it.value == reaction }?.key
        if (otherBacking == null) {
            remove(reaction.targetId, reaction.emoji, reaction.actorPubkey)
        }
        val ownKey = targetKey(reaction.targetId, reaction.emoji)
        if (ownReactionEventIds[ownKey] == eventId) {
            if (otherBacking != null) ownReactionEventIds[ownKey] = otherBacking
            else ownReactionEventIds.remove(ownKey)
        }
    }

    /** Our own stored reactions may have arrived before our keys resolved: marks them as ours. */
    fun onOwnKeysResolved() {
        for ((eventId, meta) in reactionMetaByEventId) {
            if (ownKeys.isOwn(meta.actorPubkey)) {
                ownReactionEventIds.getOrPut(targetKey(meta.targetId, meta.emoji)) { eventId }
            }
        }
        rebuildAllAggregatedReactions()
    }

    private fun rebuildAggregatedReactions(targetId: String) {
        val byEmoji = reactionActorsByTarget[targetId]
        val updated = _reactionsByPostId.value.toMutableMap()
        if (byEmoji.isNullOrEmpty()) {
            updated.remove(targetId)
            _reactionsByPostId.value = updated
            return
        }

        val ownPlace = ownKeys.placePubkey.value
        val ownPublic = ownKeys.publicPubkey.value
        val ownCells = ownKeys.cellPubkeys.value
        val order = reactionEmojiOrderByTarget[targetId] ?: byEmoji.keys.toList()
        val aggregated = ArrayList<PlaceFeedReaction>(order.size)
        for (emoji in order) {
            val actors = byEmoji[emoji] ?: continue
            if (actors.isEmpty()) continue
            val includesMe = (ownPlace != null && ownPlace in actors) ||
                (ownPublic != null && ownPublic in actors) ||
                (ownCells.isNotEmpty() && actors.any { it in ownCells })
            aggregated.add(
                PlaceFeedReaction(
                    emoji = emoji,
                    count = actors.size,
                    includesCurrentUser = includesMe
                )
            )
        }
        if (aggregated.isEmpty()) {
            updated.remove(targetId)
        } else {
            updated[targetId] = aggregated
        }
        _reactionsByPostId.value = updated
    }

    private fun rebuildAllAggregatedReactions() {
        if (reactionActorsByTarget.isEmpty()) return
        for (targetId in reactionActorsByTarget.keys.toList()) {
            rebuildAggregatedReactions(targetId)
        }
    }

    /** Drops everything about notes that are no longer loaded. */
    fun dropTargets(evictedTargetIds: Set<String>) {
        if (evictedTargetIds.isEmpty()) return
        val updatedPublished = _reactionsByPostId.value.toMutableMap()
        for (id in evictedTargetIds) {
            reactionActorsByTarget.remove(id)
            reactionEmojiOrderByTarget.remove(id)
            updatedPublished.remove(id)
        }
        _reactionsByPostId.value = updatedPublished
        if (reactionActorsByTarget.size < MAX_TRACKED_REACTION_TARGETS) {
            nextReactionOrphanSweepAt = MAX_TRACKED_REACTION_TARGETS
        }
        reactionMetaByEventId.entries.removeAll { it.value.targetId in evictedTargetIds }
        ownReactionEventIds.entries.removeAll { (key, _) ->
            val sep = key.indexOf('\u0000')
            sep > 0 && key.substring(0, sep) in evictedTargetIds
        }
    }

    /**
     * Tracks a reaction event id, bounding the id set and its metadata together. Metadata is
     * only dropped along with the displayed count it backs: otherwise a later NIP-09 retraction
     * of a still-shown reaction could not be matched and the count would never go down.
     */
    fun recordEventId(id: String) {
        reactionEventIds.add(id)
        if (reactionEventIds.size <= MAX_TRACKED_REACTION_EVENTS) return

        val ownIds = ownReactionEventIds.values.toSet()
        // Reactions on posts no longer shown are not displayed: drop them first.
        val evict = reactionMetaByEventId.entries
            .filter { (eventId, meta) -> eventId !in ownIds && !notes.isLoaded(meta.targetId) }
            .mapTo(mutableListOf()) { it.key }
        // Still over the cap (a reaction flood on shown posts): evict the oldest others too.
        var remaining = reactionMetaByEventId.size - evict.size
        if (remaining > MAX_TRACKED_REACTION_EVENTS) {
            val evictSet = evict.toHashSet()
            for (eventId in reactionMetaByEventId.keys) {
                if (remaining <= MAX_TRACKED_REACTION_EVENTS / 2) break
                if (eventId in ownIds || eventId in evictSet) continue
                evict.add(eventId)
                remaining--
            }
        }
        // How many tracked events back each displayed (target, emoji, actor) entry.
        val backing = HashMap<PlaceFeedReactionMeta, Int>()
        for (meta in reactionMetaByEventId.values) backing.merge(meta, 1, Int::plus)
        val touchedTargets = mutableSetOf<String>()
        for (eventId in evict) {
            val meta = reactionMetaByEventId.remove(eventId) ?: continue
            val left = (backing[meta] ?: 1) - 1
            backing[meta] = left
            if (left <= 0) {
                reactionActorsByTarget[meta.targetId]?.get(meta.emoji)?.remove(meta.actorPubkey)
                touchedTargets.add(meta.targetId)
            }
        }
        for (targetId in touchedTargets) {
            val byEmoji = reactionActorsByTarget[targetId] ?: continue
            byEmoji.entries.removeAll { it.value.isEmpty() }
            if (byEmoji.isEmpty()) reactionActorsByTarget.remove(targetId)
            rebuildAggregatedReactions(targetId)
        }
        reactionEventIds.retainAll(reactionMetaByEventId.keys + ownIds)
        reactionEventIds.add(id)
    }

    fun clear() {
        _reactionsByPostId.value = emptyMap()
        reactionEventIds.clear()
        reactionActorsByTarget.clear()
        reactionEmojiOrderByTarget.clear()
        ownReactionEventIds.clear()
        reactionMetaByEventId.clear()
        nextReactionOrphanSweepAt = MAX_TRACKED_REACTION_TARGETS
    }

    companion object {
        fun targetKey(targetId: String, emoji: String): String =
            "$targetId\u0000$emoji"
    }
}
