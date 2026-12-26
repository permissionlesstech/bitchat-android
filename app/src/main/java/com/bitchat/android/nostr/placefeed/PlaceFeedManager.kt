package com.bitchat.android.nostr.placefeed

import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-class Place Feed manager for Bitchat Android, achieving wire and behavioral parity
 * with iOS `LocationNotesManager` + `LocationNotesManager+Publishing`.
 *
 * Manages a single geohash-scoped subscription (`kinds = [1, 7, 5]` across center + optional
 * 8 neighbors), NIP-10 threaded replies, NIP-25 emoji reactions, NIP-09 deletions (including
 * out-of-order backfill suppression), NIP-40 expiration pruning, NIP-13 PoW validation/mining,
 * and dual posting identity posture.
 */
class PlaceFeedManager internal constructor(
    initialDependencies: PlaceFeedDependencies? = null,
    scopeOverride: CoroutineScope? = null,
    private val registerLiveLocationListener: Boolean = true
) {

    companion object {
        /** Highest NIP-13 difficulty Place Feed mines (matches the settings steps). */
        const val MAX_POW_DIFFICULTY = 20

        @Volatile
        private var INSTANCE: PlaceFeedManager? = null

        fun getInstance(): PlaceFeedManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PlaceFeedManager().also { INSTANCE = it }
            }
        }

        fun tryGetInstance(): PlaceFeedManager? = INSTANCE
    }

    private val scope: CoroutineScope = scopeOverride ?: CoroutineScope(
        (initialDependencies?.mainDispatcher ?: Dispatchers.Main.immediate) + SupervisorJob()
    )

    private val session = PlaceFeedSession(initialDependencies)
    private val timeline = PlaceFeedTimelineStore()
    private val gatewayForwarder = PlaceFeedGatewayForwarder(timeline)
    private val expiryPruner = PlaceFeedExpiryPruner(scope, session, timeline)
    private val ingestor =
        PlaceFeedIngestor(scope, session, timeline, gatewayForwarder, expiryPruner, ::stopAndClearTarget)
    private val subscriptions =
        PlaceFeedSubscriptions(scope, session, timeline, ingestor, refresh = { refresh() })
    private val eventSender = PlaceFeedEventSender(scope, gatewayForwarder)
    private val postPublisher =
        PlaceFeedPostPublisher(session, timeline, eventSender, expiryPruner, ::stopAndClearTarget)
    private val reactionPublisher =
        PlaceFeedReactionPublisher(session, timeline, eventSender, ::stopAndClearTarget)

    // Published StateFlows for Compose UI
    val target: StateFlow<PlaceFeedTarget?> = session.target.asStateFlow()
    val posts: StateFlow<List<PlaceFeedPost>> = timeline.notes.posts
    val repliesByRootId: StateFlow<Map<String, List<PlaceFeedPost>>> = timeline.notes.repliesByRootId
    val reactionsByPostId: StateFlow<Map<String, List<PlaceFeedReaction>>> = timeline.reactions.reactionsByPostId
    val state: StateFlow<PlaceFeedState> = session.state.asStateFlow()
    val initialLoadComplete: StateFlow<Boolean> = session.initialLoadComplete.asStateFlow()
    val error: StateFlow<PlaceFeedError?> = session.error.asStateFlow()
    val isSending: StateFlow<Boolean> = session.isSending.asStateFlow()
    val ownPlacePubkey: StateFlow<String?> = timeline.ownKeys.placePubkey
    val ownPublicPubkey: StateFlow<String?> = timeline.ownKeys.publicPubkey

    /** Our per-cell persona pubkeys (lowercase hex -> cell) around the open place. */
    val ownCellPubkeys: StateFlow<Map<String, String>> = timeline.ownKeys.cellPubkeys

    private var relayObserverJob: Job? = null

    /** Test hook: whether a reaction toggle is still being published (repeat taps are ignored meanwhile). */
    @androidx.annotation.VisibleForTesting
    internal fun hasReactionInFlight(): Boolean = reactionPublisher.hasInFlight()

    init {
        if (registerLiveLocationListener) {
            LiveLocationPrivacyGate.addRevocationListener(::onLiveLocationRevoked)
        }
    }

    fun initialize(dependencies: PlaceFeedDependencies) {
        session.dependencies = dependencies
        startRelayObserver(dependencies)
    }

    private fun startRelayObserver(deps: PlaceFeedDependencies) {
        relayObserverJob?.cancel()
        relayObserverJob = scope.launch {
            var previouslyConnected = false
            deps.relayConnectedFlow().collect { connected ->
                if (connected && !previouslyConnected) {
                    val currentState = session.state.value
                    if (currentState == PlaceFeedState.CONNECTING || currentState == PlaceFeedState.LOADING) {
                        if (session.target.value != null) {
                            refresh()
                        }
                    }
                }
                previouslyConnected = connected
            }
        }
    }

    private fun onLiveLocationRevoked() {
        val currentTarget = session.target.value ?: return
        if (currentTarget.isLiveDerived) {
            scope.launch {
                stopAndClearTarget()
            }
        }
    }

    /**
     * Opens the Place Feed for [geohash]. Must only be called after an explicit user action
     * (opening the Place Feed sheet from the top bar or selecting a place inside it).
     */
    fun openPlace(
        geohash: String,
        locationName: String? = null,
        isLiveDerived: Boolean = false,
        isTeleported: Boolean = false
    ) {
        val deps = session.dependencies ?: run {
            session.error.value = PlaceFeedError.NO_RELAYS
            return
        }
        val normalized = geohash.trim().lowercase()
        if (!PlaceFeedValidation.isValidGeohash(normalized)) {
            deps.logWarn("Rejected invalid Place Feed geohash")
            return
        }

        val token: Long? = if (isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        val newTarget = PlaceFeedTarget(
            geohash = normalized,
            locationName = locationName,
            isLiveDerived = isLiveDerived,
            isTeleported = isTeleported
        )

        val currentTarget = session.target.value
        val includeNeighbors = deps.includeNeighborCells()
        val desiredCells = computeGeohashCells(normalized, includeNeighbors)

        val tokenStillValid = !isLiveDerived || (session.activeLiveLocationToken != null && deps.acceptsLiveLocationToken(session.activeLiveLocationToken!!))
        val hasActiveSession = subscriptions.isSubscribed ||
            (session.isPlaceOpen && session.activeRelays.isEmpty() &&
                deps.closestRelays(normalized).isEmpty())
        // Reuse only when the provenance matches too: a live-derived session's subscriptions carry
        // the live-location token and are dropped on revocation, which must not hit a place the
        // user picked explicitly (and vice versa).
        if (currentTarget?.geohash == normalized &&
            currentTarget.isLiveDerived == isLiveDerived &&
            session.subscribedGeohashList == desiredCells &&
            hasActiveSession &&
            tokenStillValid
        ) {
            session.target.value = newTarget
            return
        }

        subscriptions.cancel()
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        if (currentTarget?.geohash != normalized) {
            // A different place: in-flight publishes for the old place must not land here, and
            // the old place's persona key must not be mistaken for ours while the new one loads.
            session.generation++
            timeline.ownKeys.clearPersonas()
            session.isSending.value = false
        }
        session.activeLiveLocationToken = token
        session.target.value = newTarget
        clearTimelineData()
        resolveOwnIdentities(deps, normalized)
        subscriptions.open(deps, normalized, desiredCells, token)
    }

    /**
     * Closes active relay subscriptions when the Place Feed sheet is dismissed while keeping
     * the last target metadata clean.
     */
    fun close() {
        session.closePlace()
        subscriptions.cancel()
        session.state.value = PlaceFeedState.IDLE
        session.error.value = null
    }

    /**
     * Returns the canonical lowercase geohash cells currently open in Place Feed (center plus
     * neighbors when enabled), or an empty set when Place Feed is closed or live-location consent
     * has been revoked. Thread-safe for cross-dispatcher reads from `BridgeRuntime`.
     */
    fun activeGatewayGeohashes(): Set<String> = session.activeGatewayGeohashes()

    /**
     * Injects a Place Feed event (`kind 1`, `7`, `5`) received over an Internet Gateway carrier
     * (`FROM_GATEWAY` or accepted local `TO_GATEWAY`) through the exact same validation, dedup,
     * expiration, and deletion pipeline as relay-received events.
     *
     * Safe to call from any thread. No-op when Place Feed is closed, when live-location consent
     * has been revoked, or when [geohash] does not match the active Place Feed cells.
     */
    fun injectGatewayEvent(
        event: NostrEvent,
        geohash: String,
        signatureAlreadyVerified: Boolean = false
    ) {
        ingestor.injectGatewayEvent(event, geohash, signatureAlreadyVerified)
    }

    /**
     * Refreshes the active place feed (pull-to-refresh, retry, or settings change like neighbor cells).
     *
     * With [preserveTimeline] (pull-to-refresh) the posts already shown stay in place while the
     * subscription is re-requested; relays re-send the backlog and the existing id sets drop the
     * duplicates. The timeline is still cleared whenever the subscribed cells would change.
     * Either way [initialLoadComplete] goes false and returns true at end-of-stored-events, on the
     * bounded fallback, or immediately when no relay can be reached.
     */
    fun refresh(preserveTimeline: Boolean = false) {
        val deps = session.dependencies ?: return
        val current = session.target.value ?: return
        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        subscriptions.cancel()
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        session.activeLiveLocationToken = token
        val cells = computeGeohashCells(current.geohash, deps.includeNeighborCells())
        if (!preserveTimeline || cells != session.subscribedGeohashList) {
            clearTimelineData()
        }
        resolveOwnIdentities(deps, current.geohash)
        subscriptions.open(deps, current.geohash, cells, token)
    }

    fun clearError() {
        session.error.value = null
    }

    // MARK: - Queries

    fun repliesForRoot(rootId: String): List<PlaceFeedPost> =
        repliesByRootId.value[rootId.lowercase()] ?: emptyList()

    fun replyCount(rootId: String): Int =
        repliesByRootId.value[rootId.lowercase()]?.size ?: 0

    fun reactionsForPost(postId: String): List<PlaceFeedReaction> =
        reactionsByPostId.value[postId.lowercase()] ?: emptyList()

    fun totalReactionCount(postId: String): Int =
        reactionsForPost(postId).sumOf { it.count }

    fun isOwnPubkey(pubkeyHex: String): Boolean = timeline.ownKeys.isOwn(pubkeyHex)

    fun isOwnPost(post: PlaceFeedPost): Boolean = isOwnPubkey(post.pubkey)

    // MARK: - Publishing (Posts, NIP-10 Replies, NIP-25 Reactions, NIP-09 Deletions)

    /**
     * Publishes a kind-1 Place Feed post or NIP-10 reply.
     * Returns true if publishing was accepted and dispatched.
     */
    fun sendPost(
        content: String,
        nickname: String?,
        expiresAtSeconds: Long? = null,
        urgent: Boolean = false,
        teleported: Boolean = session.target.value?.isTeleported ?: false,
        replyTo: NostrProtocol.ThreadReference? = null,
        identityMode: PostingIdentityMode = PlaceFeedPreferences.postingIdentityMode.value,
        attachments: List<NostrProtocol.MediaAttachment> = emptyList(),
        powDifficulty: Int? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        postPublisher.sendPost(
            content = content,
            nickname = nickname,
            expiresAtSeconds = expiresAtSeconds,
            urgent = urgent,
            teleported = teleported,
            replyTo = replyTo,
            identityMode = identityMode,
            attachments = attachments,
            powDifficulty = powDifficulty,
            onComplete = onComplete
        )
    }

    /**
     * Toggles a NIP-25 emoji reaction on [post].
     * Adding publishes kind-7; removing removes locally and emits geohash-tagged NIP-09 kind-5.
     */
    fun toggleReaction(emoji: String, post: PlaceFeedPost) {
        reactionPublisher.toggleReaction(emoji, post)
    }

    /**
     * Emits a NIP-09 kind-5 deletion for one of our own posts or replies and removes it locally.
     */
    fun deletePost(post: PlaceFeedPost) {
        postPublisher.deletePost(post)
    }

    /**
     * Drops posts and replies whose NIP-40 expiration timestamp has passed. Their ids are
     * remembered, so relay replays cannot resurrect them.
     */
    fun pruneExpiredPosts() {
        expiryPruner.prune()
    }

    /**
     * Panic-wipe hook: cancels subscriptions, stops timers, wipes all in-memory posts/replies/
     * reactions/deletions/identity caches, clears Place Feed preferences and media cache.
     */
    fun resetForPanic() {
        // Abandon in-flight posts, reactions and deletions (including PoW mining) so nothing
        // signed with a pre-panic key is published or written back after the wipe.
        session.generation++
        eventSender.cancelAll()
        reactionPublisher.clearInFlight()
        session.isSending.value = false
        stopAndClearTarget()
        timeline.deletions.clear()
        timeline.ownKeys.clear()
        PlaceFeedPreferences.clearAll()
        PlaceFeedMediaService.clearCache()
    }

    private fun resolveOwnIdentities(deps: PlaceFeedDependencies, geohash: String) {
        scope.launch {
            // Center plus all 8 neighbors, regardless of the neighbor-cells setting: our own
            // replies and reactions can live in any adjacent cell.
            val cells = computeGeohashCells(geohash, includeNeighbors = true)
            val (cellPubs, publicPub) = withContext(deps.ioDispatcher) {
                val byPubkey = LinkedHashMap<String, String>()
                // Center first, so it wins if two cells ever map to the same key.
                for (cell in cells) {
                    runCatching { deps.deriveIdentity(cell).publicKeyHex.lowercase() }
                        .getOrNull()?.let { byPubkey.putIfAbsent(it, cell) }
                }
                val pub = runCatching { deps.publicIdentity()?.publicKeyHex?.lowercase() }.getOrNull()
                byPubkey to pub
            }
            if (session.target.value?.geohash == geohash) {
                timeline.ownKeys.setResolved(cellPubs, publicPub, centerGeohash = geohash)
                timeline.reactions.onOwnKeysResolved()
            }
        }
    }

    private fun computeGeohashCells(center: String, includeNeighbors: Boolean): List<String> {
        if (!includeNeighbors) return listOf(center)
        val neighbors = runCatching { Geohash.neighborsSamePrecision(center) }.getOrDefault(emptySet())
        return (listOf(center) + neighbors.map { it.lowercase() }).distinct()
    }

    private fun clearTimelineData() {
        expiryPruner.cancel()
        timeline.clear()
        gatewayForwarder.clear()
        session.initialLoadComplete.value = false
        session.error.value = null
    }

    private fun stopAndClearTarget() {
        session.generation++
        session.isSending.value = false
        session.closePlace()
        subscriptions.cancel()
        session.clearTarget()
        clearTimelineData()
        session.state.value = PlaceFeedState.IDLE
    }
}
