package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val DELETION_WATCH_DELAY_MS = 3_000L
private const val MAX_DELETION_WATCH_NOTES = 200
private const val MAX_DELETION_WATCH_IDS = 250

/**
 * Keeps a deletion subscription scoped by `#e` to the loaded posts, replies and reactions, so
 * an author's NIP-09 deletion sent from another client (no `g` tag) still removes them.
 * Bounded to [MAX_DELETION_WATCH_IDS] most recent ids and refreshed at most every
 * [DELETION_WATCH_DELAY_MS]; deletions still go through [PlaceFeedIngestor]'s author checks.
 */
internal class PlaceFeedDeletionWatch(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession,
    private val pool: PlaceFeedSubscriptionPool,
    timeline: PlaceFeedTimelineStore
) {
    private val notes = timeline.notes
    private val reactions = timeline.reactions

    private var deletionWatchSubscriptionId: String? = null
    private var deletionWatchIds: Set<String> = emptySet()
    private var deletionWatchJob: Job? = null

    fun schedule(deps: PlaceFeedDependencies) {
        if (!session.initialLoadComplete.value || pool.postsSubscriptionId == null) return
        if (deletionWatchJob?.isActive == true) return
        val subId = pool.postsSubscriptionId
        deletionWatchJob = scope.launch {
            delay(DELETION_WATCH_DELAY_MS)
            if (pool.postsSubscriptionId == subId) refresh(deps)
        }
    }

    private fun refresh(deps: PlaceFeedDependencies) {
        val inbound = pool.inboundChannel ?: return
        val center = session.target.value?.geohash ?: return
        val noteIds = (notes.posts.value + notes.repliesByRootId.value.values.flatten())
            .sortedByDescending { it.createdAtSeconds }
            .map { it.id }
            .take(MAX_DELETION_WATCH_NOTES)
        val reactionIds = reactions.eventIds.toList().asReversed()
            .take(MAX_DELETION_WATCH_IDS - noteIds.size)
        val ids = (noteIds + reactionIds)
            .filter { it.length == 64 && NostrProtocol.isValidHexIdentifier(it) }
            .toSet()
        if (ids.isEmpty() || ids == deletionWatchIds) return
        val subId = pool.newAuxSubscription()
        try {
            pool.subscribeInto(
                deps, inbound, center, session.activeRelays, session.activeLiveLocationToken, subId,
                NostrFilter.placeFeedDeletionsFor(ids.toList())
            )
        } catch (e: Exception) {
            pool.forget(subId)
            deps.logWarn("Failed to watch Place Feed deletions: ${e.message}")
            return
        }
        // Open the new one before closing the old so no deletion slips through in between.
        deletionWatchSubscriptionId?.let { previous ->
            pool.forget(previous)
            runCatching { deps.unsubscribe(previous) }
        }
        deletionWatchSubscriptionId = subId
        deletionWatchIds = ids
    }

    fun cancel() {
        deletionWatchJob?.cancel()
        deletionWatchJob = null
        deletionWatchSubscriptionId = null
        deletionWatchIds = emptySet()
    }
}
