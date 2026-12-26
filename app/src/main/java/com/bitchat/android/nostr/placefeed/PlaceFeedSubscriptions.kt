package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val NOTES_BACKLOG_LIMIT = 200
private const val ENGAGEMENT_BACKLOG_LIMIT = 500
private const val INITIAL_LOAD_FALLBACK_MS = 10_000L
private const val CONNECTIVITY_RETRY_MS = 4_000L

/**
 * Loads the open place from its relays and keeps it live: the posts and engagement
 * subscriptions, what follows from their events and end of stored events, and the retry while
 * no relay is connected.
 */
internal class PlaceFeedSubscriptions(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession,
    private val timeline: PlaceFeedTimelineStore,
    private val ingestor: PlaceFeedIngestor,
    private val refresh: () -> Unit
) {
    private val pool = PlaceFeedSubscriptionPool(scope, session)
    private val missingPosts = PlaceFeedMissingPosts(scope, session, pool, timeline)
    private val deletionWatch = PlaceFeedDeletionWatch(scope, session, pool, timeline)

    private var initialLoadFallbackJob: Job? = null
    private var connectivityRetryJob: Job? = null

    val isSubscribed: Boolean get() = pool.postsSubscriptionId != null

    /** Subscribes to [cells] and starts the initial load. */
    fun open(
        deps: PlaceFeedDependencies,
        centerGeohash: String,
        cells: List<String>,
        token: Long?
    ) {
        session.startLoading(cells, token)

        val relays = deps.closestRelays(centerGeohash)
        if (relays.isEmpty()) {
            session.activeRelays = emptyList()
            session.initialLoadComplete.value = true
            session.state.value = PlaceFeedState.NO_RELAYS
            session.error.value = PlaceFeedError.NO_RELAYS
            return
        }

        session.activeRelays = relays

        val subId = pool.newPostsSubscription()
        missingPosts.resetBudget()
        val inbound = pool.startInboundConsumer(
            deps,
            onEvent = { id, event -> onEvent(deps, id, event) },
            onEose = { id, eoseRelays -> onEose(deps, id, eoseRelays) }
        )

        try {
            // Posts and engagement are separate REQs, each with its own limit, so a burst of
            // reactions or deletions can never crowd every post out of the backlog.
            pool.subscribeInto(
                deps, inbound, centerGeohash, relays, token, subId,
                NostrFilter.placeFeedNotes(cells, NOTES_BACKLOG_LIMIT)
            )
            val engagementId = pool.newEngagementSubscription()
            pool.subscribeInto(
                deps, inbound, centerGeohash, relays, token, engagementId,
                NostrFilter.placeFeedEngagement(cells, ENGAGEMENT_BACKLOG_LIMIT)
            )
        } catch (e: Exception) {
            deps.logError("Failed to subscribe to Place Feed: ${e.message}")
            session.error.value = PlaceFeedError.NO_RELAYS
            session.initialLoadComplete.value = true
            session.state.value = PlaceFeedState.CONNECTING
            scheduleConnectivityRetry(deps, relays)
            return
        }

        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = scope.launch {
            delay(INITIAL_LOAD_FALLBACK_MS)
            if (pool.postsSubscriptionId == subId && !session.initialLoadComplete.value) {
                handleEose(deps, relays)
            }
        }
    }

    private fun onEvent(deps: PlaceFeedDependencies, subId: String, event: NostrEvent) {
        val isLiveMissingTarget = missingPosts.isLiveSweep(subId)
        ingestor.ingestVerifiedEvent(
            event,
            fromRelay = true,
            allowHistoricalGatewayForward = isLiveMissingTarget
        )
        missingPosts.onArrived(subId, event.id)
        missingPosts.scheduleLiveSweep(deps, event)
        if (event.kind != NostrKind.DELETION) deletionWatch.schedule(deps)
    }

    private fun onEose(deps: PlaceFeedDependencies, subId: String, relays: List<String>) {
        when (subId) {
            pool.postsSubscriptionId -> {
                handleEose(deps, relays)
                missingPosts.request(deps, relays)
                deletionWatch.schedule(deps)
            }
            pool.engagementSubscriptionId -> missingPosts.request(deps, relays)
            // By-id fetches close on arrival or timeout, never on one relay's EOSE.
            else -> Unit
        }
    }

    private fun handleEose(deps: PlaceFeedDependencies, relays: List<String>) {
        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = null
        session.initialLoadComplete.value = true
        if (session.state.value == PlaceFeedState.NO_RELAYS) return

        if (timeline.notes.posts.value.isEmpty() && !deps.anyRelayConnected(relays)) {
            session.state.value = PlaceFeedState.CONNECTING
            scheduleConnectivityRetry(deps, relays)
        } else if (session.state.value != PlaceFeedState.READY) {
            session.state.value = PlaceFeedState.READY
        }
    }

    private fun scheduleConnectivityRetry(deps: PlaceFeedDependencies, relays: List<String>) {
        connectivityRetryJob?.cancel()
        connectivityRetryJob = scope.launch {
            while (session.state.value == PlaceFeedState.CONNECTING) {
                delay(CONNECTIVITY_RETRY_MS)
                if (session.state.value != PlaceFeedState.CONNECTING) break
                if (deps.anyRelayConnected(relays)) {
                    refresh()
                    break
                }
            }
        }
    }

    /** Closes every subscription and stops every timer that belongs to them. */
    fun cancel() {
        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = null
        connectivityRetryJob?.cancel()
        connectivityRetryJob = null
        pool.closeAll()
        missingPosts.cancel()
        deletionWatch.cancel()
    }
}
