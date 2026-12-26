package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_MISSING_TARGET_FETCH = 100
private const val MAX_MISSING_TARGETS_PER_SESSION = 300
private const val LIVE_MISSING_TARGET_SWEEP_DELAY_MS = 2_000L
private const val MISSING_TARGET_FETCH_TIMEOUT_MS = 15_000L

/** Fetches posts by id that loaded replies and reactions refer to but no backlog contained. */
internal class PlaceFeedMissingPosts(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession,
    private val pool: PlaceFeedSubscriptionPool,
    timeline: PlaceFeedTimelineStore
) {
    private val notes = timeline.notes
    private val reactions = timeline.reactions
    private val deletions = timeline.deletions

    /** One-shot by-id fetches -> ids still outstanding. */
    private val missingTargetFetches = mutableMapOf<String, MutableSet<String>>()
    /** By-id fetches triggered by live post-EOSE replies/reactions (eligible for historical gateway forward). */
    private val liveMissingTargetSubIds = mutableSetOf<String>()
    private val missingTargetTimeouts = mutableMapOf<String, Job>()
    /** Ids already asked for by id this session: later backlogs only add newly missing ones. */
    private val missingTargetsRequested = mutableSetOf<String>()
    private var liveMissingTargetSweepJob: Job? = null

    /** Whether [subId] fetches posts for a live reply or reaction rather than for the backlog. */
    fun isLiveSweep(subId: String): Boolean = subId in liveMissingTargetSubIds

    /** The place is subscribed anew: every missing id may be asked for again. */
    fun resetBudget() {
        missingTargetsRequested.clear()
    }

    /**
     * At each posts or engagement EOSE (one per relay): fetch thread roots and reacted-to posts
     * that are referenced but fell outside the backlogs (e.g. the latest posts are all replies to
     * older ones). Only ids not yet requested this session are fetched, within a session budget,
     * so a relay that answers late still gets its missing roots looked up.
     */
    fun request(
        deps: PlaceFeedDependencies,
        relays: List<String>,
        isLiveSweep: Boolean = false
    ) {
        val budget = MAX_MISSING_TARGETS_PER_SESSION - missingTargetsRequested.size
        if (budget <= 0) return
        val inbound = pool.inboundChannel ?: return
        val center = session.target.value?.geohash ?: return
        val missing = LinkedHashSet<String>()
        for (rootId in notes.repliesByRootId.value.keys) {
            if (!notes.hasSeen(rootId) && !deletions.isDeleted(rootId)) missing.add(rootId)
        }
        for (targetId in reactions.targetIds) {
            if (!notes.hasSeen(targetId) && !deletions.isDeleted(targetId)) missing.add(targetId)
        }
        val ids = missing
            .filter { it !in missingTargetsRequested }
            .filter { it.length == 64 && NostrProtocol.isValidHexIdentifier(it) }
            .take(minOf(MAX_MISSING_TARGET_FETCH, budget))
        if (ids.isEmpty()) return
        missingTargetsRequested.addAll(ids)
        val subId = pool.newAuxSubscription()
        missingTargetFetches[subId] = ids.toMutableSet()
        if (isLiveSweep) {
            liveMissingTargetSubIds.add(subId)
        }
        try {
            pool.subscribeInto(
                deps, inbound, center, relays, session.activeLiveLocationToken, subId,
                NostrFilter.placeFeedNotesById(ids)
            )
        } catch (e: Exception) {
            deps.logWarn("Failed to request missing Place Feed posts: ${e.message}")
            missingTargetsRequested.removeAll(ids.toSet())
            finishMissingTargetFetch(subId)
            return
        }
        // EOSE arrives once per relay, and a fast relay without the posts must not end the fetch
        // for the others: close when every id has arrived, or after a bounded wait.
        missingTargetTimeouts[subId] = scope.launch {
            delay(MISSING_TARGET_FETCH_TIMEOUT_MS)
            finishMissingTargetFetch(subId)
        }
    }

    /**
     * After the backlog, no further EOSE may come: a live reply or reaction that points at a
     * post outside the loaded window gets a debounced sweep (same per-session budget and
     * already-requested filter as the EOSE sweeps).
     */
    fun scheduleLiveSweep(deps: PlaceFeedDependencies, event: NostrEvent) {
        if (!session.initialLoadComplete.value || pool.postsSubscriptionId == null) return
        val refersElsewhere = event.kind == NostrKind.REACTION ||
            (event.kind == NostrKind.TEXT_NOTE && event.tags.any { it.firstOrNull() == "e" })
        if (!refersElsewhere) return
        if (liveMissingTargetSweepJob?.isActive == true) return
        val subId = pool.postsSubscriptionId
        val relays = session.activeRelays
        liveMissingTargetSweepJob = scope.launch {
            delay(LIVE_MISSING_TARGET_SWEEP_DELAY_MS)
            if (pool.postsSubscriptionId == subId) request(deps, relays, isLiveSweep = true)
        }
    }

    fun onArrived(subId: String, eventId: String) {
        val outstanding = missingTargetFetches[subId] ?: return
        outstanding.remove(eventId.lowercase())
        if (outstanding.isEmpty()) finishMissingTargetFetch(subId)
    }

    private fun finishMissingTargetFetch(subId: String) {
        missingTargetFetches.remove(subId) ?: return
        liveMissingTargetSubIds.remove(subId)
        missingTargetTimeouts.remove(subId)?.cancel()
        pool.close(subId)
    }

    fun cancel() {
        missingTargetFetches.clear()
        liveMissingTargetSubIds.clear()
        missingTargetsRequested.clear()
        liveMissingTargetSweepJob?.cancel()
        liveMissingTargetSweepJob = null
        missingTargetTimeouts.values.forEach { it.cancel() }
        missingTargetTimeouts.clear()
    }
}
