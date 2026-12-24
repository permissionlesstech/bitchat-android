package com.bitchat.android.nostr.placefeed

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val EXPIRY_PRUNE_INTERVAL_MS = 60_000L

/** Removes expired posts and replies (NIP-40), on a timer that runs only while something can expire. */
internal class PlaceFeedExpiryPruner(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession,
    private val timeline: PlaceFeedTimelineStore
) {
    private var expiryPruneJob: Job? = null

    fun prune() {
        val deps = session.dependencies ?: return
        val evictedTargetIds = timeline.notes.removeExpired(deps.nowSeconds())
        disarmIfNotNeeded()
        timeline.reactions.dropTargets(evictedTargetIds)
    }

    fun arm() {
        if (expiryPruneJob?.isActive == true) return
        expiryPruneJob = scope.launch {
            while (true) {
                delay(EXPIRY_PRUNE_INTERVAL_MS)
                prune()
                if (!timeline.notes.hasAnyExpiring()) break
            }
        }
    }

    private fun disarmIfNotNeeded() {
        if (!timeline.notes.hasAnyExpiring()) {
            expiryPruneJob?.cancel()
            expiryPruneJob = null
        }
    }

    fun cancel() {
        expiryPruneJob?.cancel()
        expiryPruneJob = null
    }
}
