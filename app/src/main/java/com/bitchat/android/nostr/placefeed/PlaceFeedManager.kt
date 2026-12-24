package com.bitchat.android.nostr.placefeed

import android.util.Log
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrFilter
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrKind
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.PoWMiningFailedException
import com.bitchat.android.nostr.PoWPreferenceManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.LinkedHashMap
import java.util.UUID
import kotlin.math.abs

/** Live reply or reaction targeting one of the user's Place Feed posts. */
data class PlaceFeedEngagementEvent(
    val placeLabel: String,
    val senderNickname: String,
    val body: String,
    val isReaction: Boolean,
    val reactionText: String? = null
)

/**
 * Injectable dependencies for [PlaceFeedManager], mirroring iOS `LocationNotesDependencies`
 * so unit tests can run deterministically on the JVM without real relays or GPS.
 */
data class PlaceFeedDependencies(
    val relayLookup: (geohash: String, count: Int) -> List<String>,
    val subscribe: (
        centerGeohash: String,
        filter: NostrFilter,
        id: String,
        relayUrls: List<String>,
        liveLocationToken: Long?,
        handler: (NostrEvent) -> Unit,
        onEose: () -> Unit
    ) -> String,
    val unsubscribe: (id: String) -> Unit,
    val sendEvent: (event: NostrEvent, relayUrls: List<String>, liveLocationToken: Long?) -> Unit,
    val sendToDefaultRelays: (event: NostrEvent, liveLocationToken: Long?) -> Unit = { _, _ -> },
    /**
     * Opens connections to a cell's geo relays (keeping live-location gating) so events queued
     * for a neighboring cell's relays are actually delivered; the session only connects the center.
     */
    val connectRelaysForCell: (cell: String, liveLocationToken: Long?) -> Unit = { _, _ -> },
    val deriveIdentity: (geohash: String) -> NostrIdentity,
    val publicIdentity: () -> NostrIdentity? = { null },
    val anyRelayConnected: (relayUrls: List<String>) -> Boolean = { true },
    val relayConnectedFlow: () -> Flow<Boolean> = { emptyFlow() },
    /**
     * True when no Nostr relays are connected and a reachable mesh peer advertises
     * `PeerCapabilities.GATEWAY`, allowing offline Place Feed uplink without default-relay fallback.
     */
    val canUplinkViaMesh: () -> Boolean = { false },
    /**
     * Hands a locally signed Place Feed event (`kind 1`, `7`, `5`) to a nearby mesh gateway peer
     * over a `TO_GATEWAY` carrier when target geo relays are disconnected. Returns true only when
     * handed off to a gateway peer.
     */
    val uplinkViaMesh: suspend (event: NostrEvent, geohash: String, liveLocationToken: Long?) -> Boolean = { _, _, _ -> false },
    /**
     * Forwards a verified inbound relay Place Feed event (or locally published online event) to
     * the Internet Gateway engine for `FROM_GATEWAY` mesh rebroadcast when gateway mode is enabled.
     */
    val onRelayEventForGateway: (event: NostrEvent, geohash: String, liveLocationToken: Long?) -> Unit = { _, _, _ -> },
    val includeNeighborCells: () -> Boolean = { PlaceFeedPreferences.includeNeighborCells.value },
    val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    val verifySignature: (NostrEvent) -> Boolean = { it.isValidSignature() },
    val captureLiveLocationToken: () -> Long? = { LiveLocationPrivacyGate.captureToken() },
    val acceptsLiveLocationToken: (Long) -> Boolean = { LiveLocationPrivacyGate.accepts(it) },
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Where inbound Schnorr signatures are checked; kept off the main thread. */
    val verifyDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    val isPubkeyBlocked: (pubkeyHex: String) -> Boolean = { false },
    val onOwnPostEngagement: (PlaceFeedEngagementEvent) -> Unit = {},
    val logWarn: (String) -> Unit = { msg -> runCatching { Log.w("PlaceFeedManager", msg) } },
    val logError: (String) -> Unit = { msg -> runCatching { Log.e("PlaceFeedManager", msg) } }
)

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
        private const val GEO_RELAY_COUNT = 5
        /** Highest NIP-13 difficulty Place Feed mines (matches the settings steps). */
        const val MAX_POW_DIFFICULTY = 20
        private const val MAX_POSTS_IN_MEMORY = 500
        private const val MAX_REPLIES_PER_THREAD = 200
        private const val MAX_TRACKED_REPLY_THREADS = 500
        private const val MAX_TRACKED_REACTION_TARGETS = 1_000
        private const val MAX_TRACKED_REACTION_EVENTS = 2_000
        private const val MAX_TRACKED_DELETIONS = 2_000
        private const val MAX_DELETION_TAGS_PER_EVENT = 64
        private const val NOTES_BACKLOG_LIMIT = 200
        private const val ENGAGEMENT_BACKLOG_LIMIT = 500
        private const val MAX_MISSING_TARGET_FETCH = 100
        private const val MAX_MISSING_TARGETS_PER_SESSION = 300
        private const val LIVE_MISSING_TARGET_SWEEP_DELAY_MS = 2_000L
        private const val DELETION_WATCH_DELAY_MS = 3_000L
        private const val MAX_DELETION_WATCH_NOTES = 200
        private const val MAX_DELETION_WATCH_IDS = 250
        private const val MISSING_TARGET_FETCH_TIMEOUT_MS = 15_000L
        private const val MAX_REACTION_ID_RETRIES = 8
        private const val CLOCK_SKEW_ALLOWANCE_SECONDS = 300L
        private const val GATEWAY_BACKFILL_WINDOW_SECONDS = 15L * 60L
        private const val GATEWAY_CACHED_ROOT_MAX_AGE_SECONDS = 24L * 60L * 60L
        private const val INITIAL_LOAD_FALLBACK_MS = 10_000L
        private const val CONNECTIVITY_RETRY_MS = 4_000L
        private const val EXPIRY_PRUNE_INTERVAL_MS = 60_000L
        private const val LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS = 10L * 60L

        @Volatile
        private var INSTANCE: PlaceFeedManager? = null

        fun getInstance(): PlaceFeedManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: PlaceFeedManager().also { INSTANCE = it }
            }
        }

        fun tryGetInstance(): PlaceFeedManager? = INSTANCE

        internal fun reactionTargetKey(targetId: String, emoji: String): String =
            "$targetId\u0000$emoji"
    }

    private data class ReactionMeta(
        val targetId: String,
        val emoji: String,
        val actorPubkey: String
    )

    /** Atomic cross-thread snapshot read by `BridgeRuntime` for passive gateway injection. */
    private data class GatewaySessionSnapshot(
        val cells: Set<String> = emptySet(),
        val liveLocationToken: Long? = null
    )

    /** Signed top-level root event retained in-session so live replies/reactions can forward it to offline peers. */
    private data class CachedRootEvent(
        val event: NostrEvent,
        val geohash: String,
        val expiresAtSeconds: Long?
    )

    private var dependencies: PlaceFeedDependencies? = initialDependencies
    private val scope: CoroutineScope = scopeOverride ?: CoroutineScope(
        (initialDependencies?.mainDispatcher ?: Dispatchers.Main.immediate) + SupervisorJob()
    )

    // Published StateFlows for Compose UI
    private val _target = MutableStateFlow<PlaceFeedTarget?>(null)
    val target: StateFlow<PlaceFeedTarget?> = _target.asStateFlow()

    private val _posts = MutableStateFlow<List<PlaceFeedPost>>(emptyList())
    val posts: StateFlow<List<PlaceFeedPost>> = _posts.asStateFlow()

    private val _repliesByRootId = MutableStateFlow<Map<String, List<PlaceFeedPost>>>(emptyMap())
    val repliesByRootId: StateFlow<Map<String, List<PlaceFeedPost>>> = _repliesByRootId.asStateFlow()

    private val _reactionsByPostId = MutableStateFlow<Map<String, List<PlaceFeedReaction>>>(emptyMap())
    val reactionsByPostId: StateFlow<Map<String, List<PlaceFeedReaction>>> = _reactionsByPostId.asStateFlow()

    private val _state = MutableStateFlow(PlaceFeedState.IDLE)
    val state: StateFlow<PlaceFeedState> = _state.asStateFlow()

    private val _initialLoadComplete = MutableStateFlow(false)
    val initialLoadComplete: StateFlow<Boolean> = _initialLoadComplete.asStateFlow()

    private val _error = MutableStateFlow<PlaceFeedError?>(null)
    val error: StateFlow<PlaceFeedError?> = _error.asStateFlow()

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _ownPlacePubkey = MutableStateFlow<String?>(null)
    val ownPlacePubkey: StateFlow<String?> = _ownPlacePubkey.asStateFlow()

    private val _ownPublicPubkey = MutableStateFlow<String?>(null)
    val ownPublicPubkey: StateFlow<String?> = _ownPublicPubkey.asStateFlow()

    /**
     * Our per-cell persona pubkeys (lowercase hex -> cell) for the open place and its 8
     * neighbors. Content is signed with the persona of the cell it belongs to, so a reply or
     * reaction to a neighbor-cell post stays recognizably ours from either cell.
     */
    private val _ownCellPubkeys = MutableStateFlow<Map<String, String>>(emptyMap())
    val ownCellPubkeys: StateFlow<Map<String, String>> = _ownCellPubkeys.asStateFlow()

    val ownPlaceIdentitySuffix: String?
        get() = _ownPlacePubkey.value?.takeLast(4)?.lowercase()

    // Internal tracking state
    /** The posts subscription; its EOSE completes the initial load. */
    private var activeSubscriptionId: String? = null
    /** Engagement and one-shot missing-post subscriptions belonging to the same session. */
    private val auxSubscriptionIds = mutableSetOf<String>()
    /** One-shot by-id fetches -> ids still outstanding. */
    private val missingTargetFetches = mutableMapOf<String, MutableSet<String>>()
    /** By-id fetches triggered by live post-EOSE replies/reactions (eligible for historical gateway forward). */
    private val liveMissingTargetSubIds = mutableSetOf<String>()
    private val missingTargetTimeouts = mutableMapOf<String, Job>()
    /** Ids already asked for by id this session: later backlogs only add newly missing ones. */
    private val missingTargetsRequested = mutableSetOf<String>()
    private var engagementSubscriptionId: String? = null
    private var liveMissingTargetSweepJob: Job? = null
    /** `#e`-scoped deletion subscription covering what is loaded (deletions without a `g` tag). */
    private var deletionWatchSubscriptionId: String? = null
    private var deletionWatchIds: Set<String> = emptySet()
    private var deletionWatchJob: Job? = null
    private var activeLiveLocationToken: Long? = null
    private var activeRelays: List<String> = emptyList()
    private var validGeohashes: Set<String> = emptySet()
    private var subscribedGeohashList: List<String> = emptyList()
    private var isPlaceOpen: Boolean = false
    @Volatile
    private var gatewaySessionSnapshot: GatewaySessionSnapshot = GatewaySessionSnapshot()

    private val noteIds = mutableSetOf<String>()
    private val liveRootIds = mutableSetOf<String>()
    private val liveNoteIds = mutableSetOf<String>()
    private val cachedRootEventsById = createBoundedMap<String, CachedRootEvent>(MAX_POSTS_IN_MEMORY)
    private val forwardedGatewayRootIds = mutableSetOf<String>()

    private val reactionEventIds = mutableSetOf<String>()
    private val reactionActorsByTarget = mutableMapOf<String, MutableMap<String, MutableSet<String>>>()
    private val reactionEmojiOrderByTarget = mutableMapOf<String, MutableList<String>>()
    private val ownReactionEventIds = mutableMapOf<String, String>()
    private val reactionMetaByEventId = mutableMapOf<String, ReactionMeta>()

    private val deletedEventIds = createBoundedMap<String, Unit>(MAX_TRACKED_DELETIONS)
    private val pendingDeletionsByTargetId = createBoundedMap<String, MutableSet<String>>(MAX_TRACKED_DELETIONS)

    private var nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS
    private var nextReactionOrphanSweepAt = MAX_TRACKED_REACTION_TARGETS

    /** Inbound relay traffic for the active subscription, consumed in arrival order. */
    private sealed interface Inbound {
        val subId: String
        data class Event(override val subId: String, val event: NostrEvent) : Inbound
        data class Eose(override val subId: String, val relays: List<String>) : Inbound
    }
    private var inboundChannel: Channel<Inbound>? = null
    private var inboundJob: Job? = null

    /**
     * Bumped whenever the place changes, the target is cleared, or panic wipe runs. Publishing
     * coroutines capture it up front and abandon their work (without publishing or touching
     * state) once it no longer matches.
     */
    private var sessionGeneration = 0L
    private val inFlightJobs = mutableSetOf<Job>()
    private val inFlightReactionKeys = mutableSetOf<String>()

    /** Test hook: whether a reaction toggle is still being published (repeat taps are ignored meanwhile). */
    @androidx.annotation.VisibleForTesting
    internal fun hasReactionInFlight(): Boolean = inFlightReactionKeys.isNotEmpty()

    private var initialLoadFallbackJob: Job? = null
    private var connectivityRetryJob: Job? = null
    private var relayObserverJob: Job? = null
    private var expiryPruneJob: Job? = null

    init {
        if (registerLiveLocationListener) {
            LiveLocationPrivacyGate.addRevocationListener(::onLiveLocationRevoked)
        }
    }

    fun initialize(dependencies: PlaceFeedDependencies) {
        this.dependencies = dependencies
        startRelayObserver(dependencies)
    }

    private fun startRelayObserver(deps: PlaceFeedDependencies) {
        relayObserverJob?.cancel()
        relayObserverJob = scope.launch {
            var previouslyConnected = false
            deps.relayConnectedFlow().collect { connected ->
                if (connected && !previouslyConnected) {
                    val currentState = _state.value
                    if (currentState == PlaceFeedState.CONNECTING || currentState == PlaceFeedState.LOADING) {
                        if (_target.value != null) {
                            refresh()
                        }
                    }
                }
                previouslyConnected = connected
            }
        }
    }

    private fun onLiveLocationRevoked() {
        val currentTarget = _target.value ?: return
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
        val deps = dependencies ?: run {
            _error.value = PlaceFeedError.NO_RELAYS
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

        val currentTarget = _target.value
        val includeNeighbors = deps.includeNeighborCells()
        val desiredCells = computeGeohashCells(normalized, includeNeighbors)

        val tokenStillValid = !isLiveDerived || (activeLiveLocationToken != null && deps.acceptsLiveLocationToken(activeLiveLocationToken!!))
        val hasActiveSession = activeSubscriptionId != null ||
            (isPlaceOpen && activeRelays.isEmpty() &&
                runCatching { deps.relayLookup(normalized, GEO_RELAY_COUNT) }.getOrDefault(emptyList()).isEmpty())
        // Reuse only when the provenance matches too: a live-derived session's subscriptions carry
        // the live-location token and are dropped on revocation, which must not hit a place the
        // user picked explicitly (and vice versa).
        if (currentTarget?.geohash == normalized &&
            currentTarget.isLiveDerived == isLiveDerived &&
            subscribedGeohashList == desiredCells &&
            hasActiveSession &&
            tokenStillValid
        ) {
            _target.value = newTarget
            return
        }

        cancelSubscriptionOnly()
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        if (currentTarget?.geohash != normalized) {
            // A different place: in-flight publishes for the old place must not land here, and
            // the old place's persona key must not be mistaken for ours while the new one loads.
            sessionGeneration++
            _ownPlacePubkey.value = null
            _ownCellPubkeys.value = emptyMap()
            _isSending.value = false
        }
        activeLiveLocationToken = token
        _target.value = newTarget
        clearTimelineData()
        resolveOwnIdentities(deps, normalized)
        subscribeCurrentTarget(deps, normalized, desiredCells, token)
    }

    /**
     * Closes active relay subscriptions when the Place Feed sheet is dismissed while keeping
     * the last target metadata clean.
     */
    fun close() {
        isPlaceOpen = false
        gatewaySessionSnapshot = GatewaySessionSnapshot()
        cancelSubscriptionOnly()
        _state.value = PlaceFeedState.IDLE
        _error.value = null
    }

    /**
     * Returns the canonical lowercase geohash cells currently open in Place Feed (center plus
     * neighbors when enabled), or an empty set when Place Feed is closed or live-location consent
     * has been revoked. Thread-safe for cross-dispatcher reads from `BridgeRuntime`.
     */
    fun activeGatewayGeohashes(): Set<String> {
        val snapshot = gatewaySessionSnapshot
        if (snapshot.cells.isEmpty()) return emptySet()
        val token = snapshot.liveLocationToken
        if (token != null) {
            val deps = dependencies ?: return emptySet()
            if (!deps.acceptsLiveLocationToken(token)) return emptySet()
        }
        return snapshot.cells
    }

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
        val deps = dependencies ?: return
        val normalizedGeohash = geohash.trim().lowercase()
        if (normalizedGeohash.isEmpty()) return
        scope.launch {
            if (!isPlaceOpen || normalizedGeohash !in validGeohashes) return@launch
            val token = activeLiveLocationToken
            if (token != null && !deps.acceptsLiveLocationToken(token)) {
                stopAndClearTarget()
                return@launch
            }
            val generation = sessionGeneration
            if (!signatureAlreadyVerified) {
                val valid = withContext(deps.verifyDispatcher) {
                    runCatching { deps.verifySignature(event) }.getOrDefault(false)
                }
                if (!valid) {
                    deps.logWarn("Rejected gateway Place Feed event with invalid signature")
                    return@launch
                }
            }
            if (!isPlaceOpen || generation != sessionGeneration || normalizedGeohash !in validGeohashes) {
                return@launch
            }
            val postVerifyToken = activeLiveLocationToken
            if (postVerifyToken != null && !deps.acceptsLiveLocationToken(postVerifyToken)) {
                stopAndClearTarget()
                return@launch
            }
            val hasMatchingGeohash = event.tags.any { tag ->
                tag.size >= 2 && tag[0].equals("g", ignoreCase = true) &&
                    tag[1].lowercase() == normalizedGeohash
            }
            if (!hasMatchingGeohash) return@launch
            ingestVerifiedEvent(event, fromRelay = false)
        }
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
        val deps = dependencies ?: return
        val current = _target.value ?: return
        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        cancelSubscriptionOnly()
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        activeLiveLocationToken = token
        val cells = computeGeohashCells(current.geohash, deps.includeNeighborCells())
        if (!preserveTimeline || cells != subscribedGeohashList) {
            clearTimelineData()
        }
        resolveOwnIdentities(deps, current.geohash)
        subscribeCurrentTarget(deps, current.geohash, cells, token)
    }

    fun clearError() {
        _error.value = null
    }

    // MARK: - Queries

    fun repliesForRoot(rootId: String): List<PlaceFeedPost> =
        _repliesByRootId.value[rootId.lowercase()] ?: emptyList()

    fun replyCount(rootId: String): Int =
        _repliesByRootId.value[rootId.lowercase()]?.size ?: 0

    fun reactionsForPost(postId: String): List<PlaceFeedReaction> =
        _reactionsByPostId.value[postId.lowercase()] ?: emptyList()

    fun totalReactionCount(postId: String): Int =
        reactionsForPost(postId).sumOf { it.count }

    fun isOwnPubkey(pubkeyHex: String): Boolean {
        val lower = pubkeyHex.lowercase()
        val placeOwn = _ownPlacePubkey.value
        if (placeOwn != null && lower == placeOwn) return true
        val publicOwn = _ownPublicPubkey.value
        if (publicOwn != null && lower == publicOwn) return true
        return lower in _ownCellPubkeys.value
    }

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
        teleported: Boolean = _target.value?.isTeleported ?: false,
        replyTo: NostrProtocol.ThreadReference? = null,
        identityMode: PostingIdentityMode = PlaceFeedPreferences.postingIdentityMode.value,
        attachments: List<NostrProtocol.MediaAttachment> = emptyList(),
        powDifficulty: Int? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val deps = dependencies ?: run {
            _error.value = PlaceFeedError.NO_RELAYS
            onComplete?.invoke(false)
            return
        }
        val current = _target.value ?: run {
            _error.value = PlaceFeedError.NOT_POSTED
            onComplete?.invoke(false)
            return
        }
        val trimmed = content.trim()
        if (trimmed.isEmpty() || trimmed.length > PlaceFeedValidation.MAX_CONTENT_CHARS) {
            onComplete?.invoke(false)
            return
        }

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                onComplete?.invoke(false)
                return
            }
        } else {
            null
        }

        // A reply belongs to its thread's cell, not the viewer's center: readers of a
        // neighbor-cell thread subscribe by that cell's `g` tag.
        val postGeohash = replyTo?.let { threadGeohash(it) } ?: current.geohash
        val relays = relaysForTarget(deps, current.geohash, postGeohash)
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            _state.value = PlaceFeedState.NO_RELAYS
            _error.value = PlaceFeedError.NO_RELAYS
            onComplete?.invoke(false)
            return
        }

        _isSending.value = true
        _error.value = null
        val generation = sessionGeneration

        launchTracked {
            try {
                val identity = withContext(deps.ioDispatcher) {
                    when (identityMode) {
                        // Sign with the persona of the cell the post lands in (a reply's thread cell).
                        PostingIdentityMode.PLACE_PERSONA -> deps.deriveIdentity(postGeohash)
                        // Fail closed: never fall back to the place persona, which would then be
                        // mirrored to the default relays and recorded as our public key.
                        PostingIdentityMode.PUBLIC_IDENTITY -> deps.publicIdentity()
                    }
                }
                if (generation != sessionGeneration) {
                    onComplete?.invoke(false)
                    return@launchTracked
                }
                if (identity == null) {
                    deps.logWarn("Public identity unavailable; refusing to post")
                    _error.value = PlaceFeedError.NOT_POSTED
                    onComplete?.invoke(false)
                    return@launchTracked
                }
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    onComplete?.invoke(false)
                    return@launchTracked
                }

                when (identityMode) {
                    PostingIdentityMode.PLACE_PERSONA ->
                        rememberOwnCellPubkey(identity.publicKeyHex, postGeohash, current.geohash)
                    PostingIdentityMode.PUBLIC_IDENTITY -> _ownPublicPubkey.value = identity.publicKeyHex.lowercase()
                }

                // The PoW preference is shared with chat (0-32); Place Feed caps it at the highest
                // difficulty it offers so a post does not mine for minutes.
                val effectivePow = (powDifficulty ?: run {
                    val settings = PoWPreferenceManager.getCurrentSettings()
                    if (settings.enabled && settings.difficulty > 0) settings.difficulty else 0
                }).coerceIn(0, MAX_POW_DIFFICULTY)

                val event = NostrProtocol.createGeohashTextNote(
                    content = trimmed,
                    geohash = postGeohash,
                    senderIdentity = identity,
                    nickname = PlaceFeedValidation.sanitizeNickname(nickname),
                    expiresAtSeconds = expiresAtSeconds,
                    urgent = urgent,
                    replyTo = replyTo,
                    teleported = teleported,
                    attachments = attachments,
                    createdAtSeconds = deps.nowSeconds().toInt(),
                    powDifficulty = effectivePow
                )

                if (generation != sessionGeneration) {
                    onComplete?.invoke(false)
                    return@launchTracked
                }
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    onComplete?.invoke(false)
                    return@launchTracked
                }

                // Enqueue on the manager's (main) thread, right after the generation check, with
                // no suspension before relay enqueueing: panic wipe runs on the same thread, so a
                // post can never be queued after the wipe has cleared the relay queue. Mesh
                // gateway handoff may suspend, so re-check generation and live consent after.
                val mirrorToDefaults = identityMode == PostingIdentityMode.PUBLIC_IDENTITY && relays.isNotEmpty()
                val published = publishToCell(
                    deps, event, relays, token, cell = postGeohash, centerGeohash = current.geohash
                )
                if (generation != sessionGeneration) {
                    // Another place is open by now, but the post is out: its draft is done with.
                    onComplete?.invoke(published)
                    return@launchTracked
                }
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    onComplete?.invoke(published)
                    return@launchTracked
                }
                if (!published) {
                    _error.value = PlaceFeedError.NOT_POSTED
                    onComplete?.invoke(false)
                    return@launchTracked
                }
                if (mirrorToDefaults) {
                    deps.sendToDefaultRelays(event, token)
                }

                // Optimistic local echo
                val normalizedId = event.id.lowercase()
                val pow = NostrProtocol.validatedPoWDifficulty(event.id, event.tags)
                val normalizedRoot = replyTo?.rootEventID?.lowercase()
                val normalizedReply = replyTo?.replyEventID?.lowercase()?.takeIf { it != normalizedRoot }
                val echo = PlaceFeedPost(
                    id = normalizedId,
                    pubkey = event.pubkey.lowercase(),
                    content = trimmed,
                    createdAtSeconds = event.createdAt.toLong(),
                    nickname = PlaceFeedValidation.sanitizeNickname(nickname),
                    geohash = postGeohash,
                    expiresAtSeconds = expiresAtSeconds,
                    isUrgent = urgent,
                    rootEventId = normalizedRoot,
                    replyToEventId = normalizedReply,
                    powDifficulty = pow,
                    isTeleported = teleported,
                    attachments = attachments.take(NostrProtocol.MAX_ATTACHMENTS_PER_NOTE)
                )

                // An identical repost in the same second (no PoW, no expiry) has the same id: the
                // timeline is keyed by id, so never insert a second copy.
                if (normalizedId !in noteIds) {
                    recordNoteId(normalizedId)
                    if (echo.rootEventId != null) {
                        insertReplySorted(echo, echo.rootEventId)
                    } else {
                        cachedRootEventsById[normalizedId] = CachedRootEvent(
                            event = event,
                            geohash = postGeohash,
                            expiresAtSeconds = expiresAtSeconds
                        )
                        insertPostSorted(echo)
                        enforceMemoryCap()
                    }
                }
                if (echo.expiresAtSeconds != null) {
                    armExpiryPruneTimerIfNeeded()
                }
                _state.value = PlaceFeedState.READY
                _error.value = null
                onComplete?.invoke(true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                onComplete?.invoke(false)
                throw e
            } catch (e: PoWMiningFailedException) {
                deps.logWarn("Place Feed proof of work did not finish")
                // On another place by now, it would read as if something had failed there.
                if (generation == sessionGeneration) _error.value = PlaceFeedError.POW_TIMED_OUT
                onComplete?.invoke(false)
            } catch (e: Exception) {
                deps.logError("Failed to publish Place Feed post: ${e.message}")
                if (generation == sessionGeneration) _error.value = PlaceFeedError.NOT_POSTED
                onComplete?.invoke(false)
            } finally {
                if (generation == sessionGeneration) {
                    _isSending.value = false
                }
            }
        }
    }

    /**
     * Toggles a NIP-25 emoji reaction on [post].
     * Adding publishes kind-7; removing removes locally and emits geohash-tagged NIP-09 kind-5.
     */
    fun toggleReaction(emoji: String, post: PlaceFeedPost) {
        val deps = dependencies ?: return
        val current = _target.value ?: return
        val normalizedEmoji = NostrProtocol.normalizeReactionContent(emoji) ?: return

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        // Scope the reaction (and its retraction) to the post's own cell, not the viewer's
        // center: a neighbor-cell post's readers subscribe by that cell's `g` tag.
        val targetGeohash = post.geohash.ifEmpty { current.geohash }
        val relays = relaysForTarget(deps, current.geohash, targetGeohash)
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            _state.value = PlaceFeedState.NO_RELAYS
            _error.value = PlaceFeedError.NO_RELAYS
            return
        }

        val targetId = post.id.lowercase()
        val key = reactionTargetKey(targetId, normalizedEmoji)
        // A second tap while the first is still resolving keys would publish a duplicate
        // reaction whose event id we then lose track of (and could never delete).
        if (!inFlightReactionKeys.add(key)) return
        val generation = sessionGeneration

        launchTracked {
            try {
                // New reactions are signed with the persona of the post's cell.
                val placeIdentity = withContext(deps.ioDispatcher) {
                    deps.deriveIdentity(targetGeohash)
                }
                val publicIdentity = withContext(deps.ioDispatcher) {
                    runCatching { deps.publicIdentity() }.getOrNull()
                }
                if (generation != sessionGeneration) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }

                val ownPlaceHex = placeIdentity.publicKeyHex.lowercase()
                rememberOwnCellPubkey(ownPlaceHex, targetGeohash, current.geohash)
                val publicHex = publicIdentity?.publicKeyHex?.lowercase()
                publicHex?.let { _ownPublicPubkey.value = it }

                val actors = reactionActorsByTarget[targetId]?.get(normalizedEmoji).orEmpty()

                // Our existing reaction may be signed by any of our cell personas (e.g. reacted
                // while viewing a neighboring cell) or by the public key: retract with that key.
                val ownActor = when {
                    ownPlaceHex in actors -> ownPlaceHex
                    publicHex != null && publicHex in actors -> publicHex
                    else -> actors.firstOrNull { it in _ownCellPubkeys.value }
                }
                val existingSigner: Pair<String, NostrIdentity>? = when (ownActor) {
                    null -> null
                    ownPlaceHex -> ownPlaceHex to placeIdentity
                    publicHex -> publicIdentity?.let { ownActor to it }
                    else -> {
                        val cell = _ownCellPubkeys.value[ownActor]
                        val signer = cell?.let {
                            withContext(deps.ioDispatcher) { runCatching { deps.deriveIdentity(it) }.getOrNull() }
                        }
                        if (generation != sessionGeneration) return@launchTracked
                        signer?.takeIf { it.publicKeyHex.equals(ownActor, ignoreCase = true) }
                            ?.let { ownActor to it }
                    }
                }

                if (existingSigner != null) {
                    val (actorHex, signer) = existingSigner
                    // Fall back to the reaction metadata in case our own stored reaction arrived
                    // before our keys for this place resolved.
                    // Retract every event of ours behind this reaction (e.g. removed and re-added
                    // earlier), or a surviving one would bring it back on the next load.
                    val reactionEventIds = LinkedHashSet<String>()
                    ownReactionEventIds[key]?.let { reactionEventIds.add(it) }
                    reactionMetaByEventId.entries
                        .filter { (_, meta) ->
                            meta.targetId == targetId && meta.emoji == normalizedEmoji &&
                                meta.actorPubkey == actorHex
                        }
                        .mapTo(reactionEventIds) { it.key }
                    val signedWithPublicKey = publicIdentity != null &&
                        actorHex == publicIdentity.publicKeyHex.lowercase()
                    var allPublished = true
                    for (reactionEventId in reactionEventIds) {
                        val deletion = NostrProtocol.createDeleteEvent(
                            eventID = reactionEventId,
                            senderIdentity = signer,
                            geohash = targetGeohash,
                            createdAtSeconds = deps.nowSeconds().toInt()
                        )
                        if (generation != sessionGeneration) return@launchTracked
                        if (token != null && !deps.acceptsLiveLocationToken(token)) {
                            stopAndClearTarget()
                            return@launchTracked
                        }
                        val published = publishToCell(
                            deps, deletion, relays, token, cell = targetGeohash, centerGeohash = current.geohash
                        )
                        if (generation != sessionGeneration) return@launchTracked
                        if (token != null && !deps.acceptsLiveLocationToken(token)) {
                            stopAndClearTarget()
                            return@launchTracked
                        }
                        if (!published) {
                            allPublished = false
                            continue
                        }
                        if (signedWithPublicKey && relays.isNotEmpty()) {
                            deps.sendToDefaultRelays(deletion, token)
                        }
                        reactionMetaByEventId.remove(reactionEventId)
                        recordDeletedEventId(reactionEventId)
                        if (ownReactionEventIds[key] == reactionEventId) {
                            ownReactionEventIds.remove(key)
                        }
                    }
                    if (allPublished) {
                        ownReactionEventIds.remove(key)
                        removeReaction(targetId, normalizedEmoji, actorHex)
                    } else {
                        _error.value = PlaceFeedError.REACTION_FAILED
                    }
                } else {
                    // Re-adding within the same second as a retracted reaction would rebuild the
                    // exact same event (same id) that our deletion already covers: move the
                    // timestamp forward until the id is one no deletion of ours targets.
                    var createdAt = deps.nowSeconds().toInt()
                    var reactionEvent = NostrProtocol.createGeohashReactionEvent(
                        emoji = normalizedEmoji,
                        targetEventID = targetId,
                        targetAuthorPubkey = post.pubkey,
                        geohash = targetGeohash,
                        senderIdentity = placeIdentity,
                        createdAtSeconds = createdAt
                    )
                    var attempts = 0
                    while (reactionEvent.id.lowercase() in deletedEventIds && attempts < MAX_REACTION_ID_RETRIES) {
                        attempts++
                        createdAt++
                        reactionEvent = NostrProtocol.createGeohashReactionEvent(
                            emoji = normalizedEmoji,
                            targetEventID = targetId,
                            targetAuthorPubkey = post.pubkey,
                            geohash = targetGeohash,
                            senderIdentity = placeIdentity,
                            createdAtSeconds = createdAt
                        )
                    }
                    check(reactionEvent.id.lowercase() !in deletedEventIds) { "reaction toggled too fast" }
                    if (generation != sessionGeneration) return@launchTracked
                    if (token != null && !deps.acceptsLiveLocationToken(token)) {
                        stopAndClearTarget()
                        return@launchTracked
                    }
                    val published = publishToCell(
                        deps, reactionEvent, relays, token, cell = targetGeohash, centerGeohash = current.geohash
                    )
                    if (generation != sessionGeneration) return@launchTracked
                    if (token != null && !deps.acceptsLiveLocationToken(token)) {
                        stopAndClearTarget()
                        return@launchTracked
                    }
                    if (!published) {
                        _error.value = PlaceFeedError.REACTION_FAILED
                        return@launchTracked
                    }
                    val reactionId = reactionEvent.id.lowercase()
                    recordReactionEventId(reactionId)
                    applyReaction(
                        targetId = targetId,
                        emoji = normalizedEmoji,
                        actorPubkey = ownPlaceHex,
                        eventId = reactionId
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logError("Failed to toggle reaction: ${e.message}")
                _error.value = PlaceFeedError.REACTION_FAILED
            } finally {
                inFlightReactionKeys.remove(key)
            }
        }
    }

    /**
     * Emits a NIP-09 kind-5 deletion for one of our own posts or replies and removes it locally.
     */
    fun deletePost(post: PlaceFeedPost) {
        val deps = dependencies ?: return
        val current = _target.value ?: return
        if (!isOwnPost(post)) return

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        val relays = relaysForTarget(deps, current.geohash, post.geohash.ifEmpty { current.geohash })
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            _state.value = PlaceFeedState.NO_RELAYS
            _error.value = PlaceFeedError.NO_RELAYS
            return
        }

        val generation = sessionGeneration
        launchTracked {
            try {
                val usedPublicHandle = _ownPublicPubkey.value?.let { post.pubkey.equals(it, ignoreCase = true) } == true
                // Our post may be signed by any of our cell personas; derive the one that wrote it.
                val authorCell = _ownCellPubkeys.value[post.pubkey.lowercase()]
                    ?: post.geohash.ifEmpty { current.geohash }
                val identity = withContext(deps.ioDispatcher) {
                    if (usedPublicHandle) {
                        deps.publicIdentity()
                    } else {
                        deps.deriveIdentity(authorCell)
                    }
                }
                if (generation != sessionGeneration) return@launchTracked
                // Fail closed: a deletion signed by any other key would be ignored by relays.
                if (identity == null || !identity.publicKeyHex.equals(post.pubkey, ignoreCase = true)) {
                    deps.logWarn("Signing key for Place Feed deletion unavailable")
                    _error.value = PlaceFeedError.NOT_DELETED
                    return@launchTracked
                }
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }

                val targetGeohash = post.geohash.ifEmpty { current.geohash }
                val deletion = NostrProtocol.createDeleteEvent(
                    eventID = post.id,
                    senderIdentity = identity,
                    geohash = targetGeohash,
                    createdAtSeconds = deps.nowSeconds().toInt()
                )
                if (generation != sessionGeneration) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }
                val published = publishToCell(
                    deps, deletion, relays, token,
                    cell = post.geohash.ifEmpty { current.geohash },
                    centerGeohash = current.geohash
                )
                if (generation != sessionGeneration) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }
                if (!published) {
                    _error.value = PlaceFeedError.NOT_DELETED
                    return@launchTracked
                }
                if (usedPublicHandle && relays.isNotEmpty()) {
                    deps.sendToDefaultRelays(deletion, token)
                }

                val normalizedId = post.id.lowercase()
                recordDeletedEventId(normalizedId)
                removePostOrReplyLocally(normalizedId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logError("Failed to delete post: ${e.message}")
                _error.value = PlaceFeedError.NOT_DELETED
            }
        }
    }

    // MARK: - Inbound Event Processing

    /** Applies an event whose signature has already been verified. Main thread only. */
    private fun ingestVerifiedEvent(
        event: NostrEvent,
        fromRelay: Boolean = true,
        allowHistoricalGatewayForward: Boolean = false
    ) {
        val deps = dependencies ?: return
        val token = activeLiveLocationToken
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        val matchedCell = when (event.kind) {
            NostrKind.TEXT_NOTE -> ingestTextNote(event, deps)
            NostrKind.REACTION -> ingestReaction(event, deps)
            NostrKind.DELETION -> ingestDeletion(event)
            else -> null
        }

        if (fromRelay &&
            matchedCell != null &&
            shouldForwardToGateway(event, deps.nowSeconds(), allowHistoricalGatewayForward)
        ) {
            val currentToken = activeLiveLocationToken
            if (currentToken == null || deps.acceptsLiveLocationToken(currentToken)) {
                forwardToGatewayWithCachedRoot(deps, event, matchedCell, currentToken)
            }
        }
    }

    private fun shouldForwardToGateway(
        event: NostrEvent,
        nowSeconds: Long,
        allowHistoricalGatewayForward: Boolean
    ): Boolean {
        if (allowHistoricalGatewayForward) return true
        return abs(nowSeconds - event.createdAt.toLong()) <= GATEWAY_BACKFILL_WINDOW_SECONDS
    }

    /**
     * Forwards [event] to the Internet Gateway and, when [event] is a live reply or reaction
     * pointing at a cached top-level root post that was skipped during backfill (> 15 min old),
     * forwards that cached root once first (within the 24h gateway downlink window and NIP-40
     * expiration bounds) so offline peers do not receive orphan replies or reactions.
     */
    private fun forwardToGatewayWithCachedRoot(
        deps: PlaceFeedDependencies,
        event: NostrEvent,
        matchedCell: String,
        token: Long?
    ) {
        val nowSeconds = deps.nowSeconds()
        val referencedRootId = when (event.kind) {
            NostrKind.TEXT_NOTE -> NostrProtocol.parseThreadReference(event.tags)?.rootEventID?.lowercase()
            NostrKind.REACTION -> NostrProtocol.parseReactionTarget(event)?.targetEventID?.lowercase()
            else -> null
        }
        if (referencedRootId != null && referencedRootId !in forwardedGatewayRootIds) {
            val cached = cachedRootEventsById[referencedRootId]
            if (cached != null && referencedRootId !in deletedEventIds) {
                val notExpired = cached.expiresAtSeconds == null || cached.expiresAtSeconds > nowSeconds
                val ageDeltaSec = nowSeconds - cached.event.createdAt.toLong()
                val withinGatewayWindow = ageDeltaSec <= GATEWAY_CACHED_ROOT_MAX_AGE_SECONDS &&
                    ageDeltaSec >= -GATEWAY_BACKFILL_WINDOW_SECONDS
                if (notExpired && withinGatewayWindow && (token == null || deps.acceptsLiveLocationToken(token))) {
                    forwardedGatewayRootIds.add(referencedRootId)
                    runCatching { deps.onRelayEventForGateway(cached.event, cached.geohash, token) }
                        .onFailure { deps.logWarn("Failed to forward cached Place Feed root to gateway: ${it.message}") }
                }
            }
        }
        if (event.kind == NostrKind.TEXT_NOTE && referencedRootId == null) {
            forwardedGatewayRootIds.add(event.id.lowercase())
        }
        if (token == null || deps.acceptsLiveLocationToken(token)) {
            runCatching { deps.onRelayEventForGateway(event, matchedCell, token) }
                .onFailure { deps.logWarn("Failed to forward Place Feed event to gateway: ${it.message}") }
        }
    }

    private fun ingestTextNote(event: NostrEvent, deps: PlaceFeedDependencies): String? {
        val normalizedId = event.id.lowercase()
        val authorPubkey = event.pubkey.lowercase()
        if (normalizedId in noteIds || normalizedId in deletedEventIds) return null

        val pendingDeleters = pendingDeletionsByTargetId[normalizedId]
        if (pendingDeleters != null && authorPubkey in pendingDeleters) {
            pendingDeletionsByTargetId.remove(normalizedId)
            recordDeletedEventId(normalizedId)
            return null
        }

        if (event.content.length > PlaceFeedValidation.MAX_CONTENT_CHARS) return null

        // Single pass over tags; ignore untrusted ["t", "urgent"] on public Nostr events
        // so arbitrary remote authors cannot pin spam to the top of Place Feed.
        var matchedGeohash: String? = null
        var nick: String? = null
        var expiresAtSeconds: Long? = null
        var teleported = false

        for (tag in event.tags) {
            if (tag.size < 2) continue
            when (tag[0].lowercase()) {
                "g" -> if (matchedGeohash == null) {
                    val candidate = tag[1].lowercase()
                    if (candidate in validGeohashes) {
                        matchedGeohash = candidate
                    }
                }
                "n" -> if (nick == null) {
                    nick = PlaceFeedValidation.sanitizeNickname(tag[1])
                }
                "expiration" -> if (expiresAtSeconds == null) {
                    expiresAtSeconds = NostrProtocol.parseExpirationEpochSeconds(tag[1])
                }
                "t" -> if (tag[1].equals("teleport", ignoreCase = true)) {
                    teleported = true
                }
            }
        }

        val cell = matchedGeohash ?: return null
        val now = deps.nowSeconds()
        if (expiresAtSeconds != null && expiresAtSeconds <= now) return null

        recordNoteId(normalizedId)

        val clampedCreatedAt = minOf(event.createdAt.toLong(), now + CLOCK_SKEW_ALLOWANCE_SECONDS)
        val threadRef = NostrProtocol.parseThreadReference(event.tags)
        val powDifficulty = NostrProtocol.validatedPoWDifficulty(event.id, event.tags)
        val attachments = NostrProtocol.parseMediaAttachments(event.tags)

        val post = PlaceFeedPost(
            id = normalizedId,
            pubkey = authorPubkey,
            content = event.content,
            createdAtSeconds = clampedCreatedAt,
            nickname = nick,
            geohash = cell,
            expiresAtSeconds = expiresAtSeconds,
            isUrgent = false,
            rootEventId = threadRef?.rootEventID,
            replyToEventId = threadRef?.replyEventID,
            powDifficulty = powDifficulty,
            isTeleported = teleported,
            attachments = attachments
        )

        if (post.rootEventId != null) {
            insertReplySorted(post, post.rootEventId)
            notifyLiveReplyOnOwnPostIfNeeded(post, event.createdAt.toLong(), cell, deps)
        } else {
            cachedRootEventsById[normalizedId] = CachedRootEvent(
                event = event,
                geohash = cell,
                expiresAtSeconds = expiresAtSeconds
            )
            insertPostSorted(post)
            enforceMemoryCap()
        }

        if (post.expiresAtSeconds != null) {
            armExpiryPruneTimerIfNeeded()
        }
        if (_state.value != PlaceFeedState.READY) {
            _state.value = PlaceFeedState.READY
        }
        return cell
    }

    private fun ingestReaction(event: NostrEvent, deps: PlaceFeedDependencies): String? {
        val normalizedEventId = event.id.lowercase()
        val authorPubkey = event.pubkey.lowercase()
        if (normalizedEventId in reactionEventIds || normalizedEventId in deletedEventIds) return null

        val pendingDeleters = pendingDeletionsByTargetId[normalizedEventId]
        if (pendingDeleters != null && authorPubkey in pendingDeleters) {
            pendingDeletionsByTargetId.remove(normalizedEventId)
            recordDeletedEventId(normalizedEventId)
            return null
        }

        val matchedCell = event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("g", ignoreCase = true)) {
                tag[1].lowercase().takeIf { it in validGeohashes }
            } else {
                null
            }
        } ?: return null

        val parsed = NostrProtocol.parseReactionTarget(event) ?: return null
        recordReactionEventId(normalizedEventId)
        val applied = applyReaction(
            targetId = parsed.targetEventID,
            emoji = parsed.emoji,
            actorPubkey = authorPubkey,
            eventId = normalizedEventId
        )
        if (applied) {
            notifyLiveReactionOnOwnPostIfNeeded(
                event = event,
                targetId = parsed.targetEventID,
                emoji = parsed.emoji,
                authorPubkey = authorPubkey,
                cell = matchedCell,
                deps = deps
            )
        }
        return matchedCell
    }

    private fun ownPubkeys(): Set<String> = buildSet {
        _ownPlacePubkey.value?.lowercase()?.let(::add)
        _ownPublicPubkey.value?.lowercase()?.let(::add)
        _ownCellPubkeys.value.keys.forEach { add(it.lowercase()) }
    }

    private fun findLoadedNoteById(id: String): PlaceFeedPost? {
        val normalized = id.lowercase()
        _posts.value.firstOrNull { it.id == normalized }?.let { return it }
        for ((_, replies) in _repliesByRootId.value) {
            replies.firstOrNull { it.id == normalized }?.let { return it }
        }
        return null
    }

    private fun placeLabelFor(cell: String): String =
        _target.value?.locationName?.takeIf(String::isNotBlank)
            ?: "#${_target.value?.geohash ?: cell}"

    private fun notifyLiveReplyOnOwnPostIfNeeded(
        reply: PlaceFeedPost,
        rawCreatedAtSeconds: Long,
        cell: String,
        deps: PlaceFeedDependencies
    ) {
        if (!_initialLoadComplete.value) return
        if (abs(deps.nowSeconds() - rawCreatedAtSeconds) > LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS) return
        val mine = ownPubkeys()
        if (mine.isEmpty() || reply.pubkey in mine) return
        if (deps.isPubkeyBlocked(reply.pubkey)) return

        val parentId = reply.replyToEventId ?: reply.rootEventId ?: return
        val targetNote = findLoadedNoteById(parentId)
            ?: reply.rootEventId?.let(::findLoadedNoteById)
            ?: return
        if (targetNote.pubkey !in mine) return

        val senderName = reply.nickname?.takeIf(String::isNotBlank)
            ?: "anon#${reply.pubkey.takeLast(4)}"
        runCatching {
            deps.onOwnPostEngagement(
                PlaceFeedEngagementEvent(
                    placeLabel = placeLabelFor(cell),
                    senderNickname = senderName,
                    body = reply.content,
                    isReaction = false
                )
            )
        }
    }

    private fun notifyLiveReactionOnOwnPostIfNeeded(
        event: NostrEvent,
        targetId: String,
        emoji: String,
        authorPubkey: String,
        cell: String,
        deps: PlaceFeedDependencies
    ) {
        if (!_initialLoadComplete.value) return
        if (abs(deps.nowSeconds() - event.createdAt.toLong()) > LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS) return
        val mine = ownPubkeys()
        if (mine.isEmpty() || authorPubkey in mine) return
        if (deps.isPubkeyBlocked(authorPubkey)) return

        val targetNote = findLoadedNoteById(targetId) ?: return
        if (targetNote.pubkey !in mine) return

        val taggedNick = event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("n", ignoreCase = true)) {
                PlaceFeedValidation.sanitizeNickname(tag[1])
            } else {
                null
            }
        }
        val knownNick = taggedNick
            ?: _posts.value.firstOrNull { it.pubkey == authorPubkey }?.nickname?.takeIf(String::isNotBlank)
            ?: _repliesByRootId.value.values.asSequence().flatten()
                .firstOrNull { it.pubkey == authorPubkey }?.nickname?.takeIf(String::isNotBlank)
        val senderName = knownNick ?: "anon#${authorPubkey.takeLast(4)}"
        runCatching {
            deps.onOwnPostEngagement(
                PlaceFeedEngagementEvent(
                    placeLabel = placeLabelFor(cell),
                    senderNickname = senderName,
                    body = targetNote.content,
                    isReaction = true,
                    reactionText = emoji
                )
            )
        }
    }

    private fun ingestDeletion(event: NostrEvent): String? {
        val deleterPubkey = event.pubkey.lowercase()
        var processedTargets = 0
        var acceptedAny = false

        for (tag in event.tags) {
            if (tag.size < 2 || !tag[0].equals("e", ignoreCase = true)) continue
            if (processedTargets >= MAX_DELETION_TAGS_PER_EVENT) break
            val targetId = tag[1].trim().lowercase()
            if (targetId.length != 64 || !NostrProtocol.isValidHexIdentifier(targetId)) continue
            processedTargets++

            // 1. Retract a tracked kind-7 reaction if signed by the same author
            val reactionMeta = reactionMetaByEventId[targetId]
            if (reactionMeta != null) {
                if (reactionMeta.actorPubkey != deleterPubkey) continue
                acceptedAny = true
                recordDeletedEventId(targetId)
                reactionMetaByEventId.remove(targetId)
                // The same author may have another undeleted event for this emoji (removed and
                // re-added): keep them shown while any such event remains.
                val otherBacking = reactionMetaByEventId.entries.firstOrNull { it.value == reactionMeta }?.key
                if (otherBacking == null) {
                    removeReaction(reactionMeta.targetId, reactionMeta.emoji, reactionMeta.actorPubkey)
                }
                val ownKey = reactionTargetKey(reactionMeta.targetId, reactionMeta.emoji)
                if (ownReactionEventIds[ownKey] == targetId) {
                    if (otherBacking != null) ownReactionEventIds[ownKey] = otherBacking
                    else ownReactionEventIds.remove(ownKey)
                }
                continue
            }

            // 2. Remove a top-level post if signed by the same author
            val existingPost = _posts.value.firstOrNull { it.id == targetId }
            if (existingPost != null) {
                if (!existingPost.pubkey.equals(deleterPubkey, ignoreCase = true)) continue
                acceptedAny = true
                recordDeletedEventId(targetId)
                removePostOrReplyLocally(targetId)
                continue
            }

            // 3. Remove a reply if signed by the same author
            var matchedReply = false
            for ((_, thread) in _repliesByRootId.value) {
                val existingReply = thread.firstOrNull { it.id == targetId }
                if (existingReply != null) {
                    matchedReply = true
                    if (existingReply.pubkey.equals(deleterPubkey, ignoreCase = true)) {
                        acceptedAny = true
                        recordDeletedEventId(targetId)
                        removePostOrReplyLocally(targetId)
                    }
                    break
                }
            }
            if (matchedReply) continue

            // 4. Target has not arrived yet (descending relay backfill): record author-scoped pending deletion
            if (targetId !in deletedEventIds) {
                acceptedAny = true
                recordPendingDeletion(targetId, deleterPubkey)
            }
        }

        if (!acceptedAny) return null
        return event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("g", ignoreCase = true)) {
                tag[1].lowercase().takeIf { it in validGeohashes }
            } else {
                null
            }
        }
    }

    // MARK: - Expiry Pruning

    /**
     * Drops posts and replies whose NIP-40 expiration timestamp has passed.
     * Evicted IDs stay in [noteIds] so relay replays cannot resurrect them.
     */
    fun pruneExpiredPosts() {
        val deps = dependencies ?: return
        val now = deps.nowSeconds()
        val evictedTargetIds = mutableSetOf<String>()

        val currentPosts = _posts.value
        if (currentPosts.any { it.expiresAtSeconds != null && it.expiresAtSeconds <= now }) {
            val kept = ArrayList<PlaceFeedPost>(currentPosts.size)
            for (post in currentPosts) {
                if (post.expiresAtSeconds != null && post.expiresAtSeconds <= now) {
                    evictedTargetIds.add(post.id.lowercase())
                    liveRootIds.remove(post.id)
                    liveNoteIds.remove(post.id)
                    cachedRootEventsById.remove(post.id.lowercase())
                } else {
                    kept.add(post)
                }
            }
            _posts.value = kept
        }

        val currentReplies = _repliesByRootId.value
        var repliesChanged = false
        val updatedReplies = LinkedHashMap<String, List<PlaceFeedPost>>(currentReplies.size)

        for ((rootId, thread) in currentReplies) {
            if (rootId.lowercase() in evictedTargetIds) {
                for (reply in thread) {
                    evictedTargetIds.add(reply.id.lowercase())
                    liveNoteIds.remove(reply.id)
                }
                repliesChanged = true
                continue
            }
            if (thread.any { it.expiresAtSeconds != null && it.expiresAtSeconds <= now }) {
                val remaining = ArrayList<PlaceFeedPost>(thread.size)
                for (reply in thread) {
                    if (reply.expiresAtSeconds != null && reply.expiresAtSeconds <= now) {
                        evictedTargetIds.add(reply.id.lowercase())
                        liveNoteIds.remove(reply.id)
                    } else {
                        remaining.add(reply)
                    }
                }
                if (remaining.isNotEmpty()) {
                    updatedReplies[rootId] = remaining
                }
                repliesChanged = true
            } else {
                updatedReplies[rootId] = thread
            }
        }

        if (repliesChanged) {
            _repliesByRootId.value = updatedReplies
        }

        disarmExpiryPruneTimerIfNotNeeded()
        pruneReactionState(evictedTargetIds)
    }

    // MARK: - Panic Wipe

    /**
     * Panic-wipe hook: cancels subscriptions, stops timers, wipes all in-memory posts/replies/
     * reactions/deletions/identity caches, clears Place Feed preferences and media cache.
     */
    fun resetForPanic() {
        // Abandon in-flight posts, reactions and deletions (including PoW mining) so nothing
        // signed with a pre-panic key is published or written back after the wipe.
        sessionGeneration++
        inFlightJobs.toList().forEach { it.cancel() }
        inFlightJobs.clear()
        inFlightReactionKeys.clear()
        _isSending.value = false
        stopAndClearTarget()
        deletedEventIds.clear()
        pendingDeletionsByTargetId.clear()
        _ownPlacePubkey.value = null
        _ownPublicPubkey.value = null
        _ownCellPubkeys.value = emptyMap()
        PlaceFeedPreferences.clearAll()
        PlaceFeedMediaService.clearCache()
    }

    // MARK: - Internal Subscription & State Helpers

    private fun subscribeCurrentTarget(
        deps: PlaceFeedDependencies,
        centerGeohash: String,
        cells: List<String>,
        token: Long?
    ) {
        _state.value = PlaceFeedState.LOADING
        _initialLoadComplete.value = false
        _error.value = null
        subscribedGeohashList = cells
        validGeohashes = cells.toSet()
        isPlaceOpen = true
        gatewaySessionSnapshot = GatewaySessionSnapshot(cells = validGeohashes, liveLocationToken = token)

        val relays = runCatching { deps.relayLookup(centerGeohash, GEO_RELAY_COUNT) }.getOrDefault(emptyList())
        if (relays.isEmpty()) {
            activeRelays = emptyList()
            _initialLoadComplete.value = true
            _state.value = PlaceFeedState.NO_RELAYS
            _error.value = PlaceFeedError.NO_RELAYS
            return
        }

        activeRelays = relays

        // Opaque subscription IDs avoid echoing the geohash in NIP-01 REQ IDs.
        val subId = newSubscriptionId()
        activeSubscriptionId = subId
        missingTargetsRequested.clear()
        val inbound = startInboundConsumer(deps)

        try {
            // Posts and engagement are separate REQs, each with its own limit, so a burst of
            // reactions or deletions can never crowd every post out of the backlog.
            subscribeInto(
                deps, inbound, centerGeohash, relays, token, subId,
                NostrFilter.placeFeedNotes(cells, NOTES_BACKLOG_LIMIT)
            )
            val engagementId = newSubscriptionId()
            engagementSubscriptionId = engagementId
            auxSubscriptionIds.add(engagementId)
            subscribeInto(
                deps, inbound, centerGeohash, relays, token, engagementId,
                NostrFilter.placeFeedEngagement(cells, ENGAGEMENT_BACKLOG_LIMIT)
            )
        } catch (e: Exception) {
            deps.logError("Failed to subscribe to Place Feed: ${e.message}")
            _error.value = PlaceFeedError.NO_RELAYS
            _initialLoadComplete.value = true
            _state.value = PlaceFeedState.CONNECTING
            scheduleConnectivityRetry(deps, relays)
            return
        }

        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = scope.launch {
            delay(INITIAL_LOAD_FALLBACK_MS)
            if (activeSubscriptionId == subId && !_initialLoadComplete.value) {
                handleEose(deps, relays)
            }
        }
    }

    private fun newSubscriptionId(): String = "pfeed-${UUID.randomUUID().toString().take(12)}"

    private fun isLiveSubscription(subId: String): Boolean =
        subId == activeSubscriptionId || subId in auxSubscriptionIds

    private fun subscribeInto(
        deps: PlaceFeedDependencies,
        inbound: Channel<Inbound>,
        centerGeohash: String,
        relays: List<String>,
        token: Long?,
        subId: String,
        filter: NostrFilter
    ) {
        deps.subscribe(
            centerGeohash,
            filter,
            subId,
            relays,
            token,
            // May be called on a relay socket thread: only enqueue here. Events and EOSE share
            // one ordered queue so EOSE never overtakes events still being verified.
            { event -> inbound.trySend(Inbound.Event(subId, event)) },
            { inbound.trySend(Inbound.Eose(subId, relays)) }
        )
    }

    /**
     * At each posts or engagement EOSE (one per relay): fetch thread roots and reacted-to posts
     * that are referenced but fell outside the backlogs (e.g. the latest posts are all replies to
     * older ones). Only ids not yet requested this session are fetched, within a session budget,
     * so a relay that answers late still gets its missing roots looked up.
     */
    private fun requestMissingTargets(
        deps: PlaceFeedDependencies,
        relays: List<String>,
        isLiveSweep: Boolean = false
    ) {
        val budget = MAX_MISSING_TARGETS_PER_SESSION - missingTargetsRequested.size
        if (budget <= 0) return
        val inbound = inboundChannel ?: return
        val center = _target.value?.geohash ?: return
        val missing = LinkedHashSet<String>()
        for (rootId in _repliesByRootId.value.keys) {
            if (rootId !in noteIds && rootId !in deletedEventIds) missing.add(rootId)
        }
        for (targetId in reactionActorsByTarget.keys) {
            if (targetId !in noteIds && targetId !in deletedEventIds) missing.add(targetId)
        }
        val ids = missing
            .filter { it !in missingTargetsRequested }
            .filter { it.length == 64 && NostrProtocol.isValidHexIdentifier(it) }
            .take(minOf(MAX_MISSING_TARGET_FETCH, budget))
        if (ids.isEmpty()) return
        missingTargetsRequested.addAll(ids)
        val subId = newSubscriptionId()
        auxSubscriptionIds.add(subId)
        missingTargetFetches[subId] = ids.toMutableSet()
        if (isLiveSweep) {
            liveMissingTargetSubIds.add(subId)
        }
        try {
            subscribeInto(
                deps, inbound, center, relays, activeLiveLocationToken, subId,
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
    private fun scheduleLiveMissingTargetSweep(deps: PlaceFeedDependencies, event: NostrEvent) {
        if (!_initialLoadComplete.value || activeSubscriptionId == null) return
        val refersElsewhere = event.kind == NostrKind.REACTION ||
            (event.kind == NostrKind.TEXT_NOTE && event.tags.any { it.firstOrNull() == "e" })
        if (!refersElsewhere) return
        if (liveMissingTargetSweepJob?.isActive == true) return
        val subId = activeSubscriptionId
        val relays = activeRelays
        liveMissingTargetSweepJob = scope.launch {
            delay(LIVE_MISSING_TARGET_SWEEP_DELAY_MS)
            if (activeSubscriptionId == subId) requestMissingTargets(deps, relays, isLiveSweep = true)
        }
    }

    /**
     * Keeps a deletion subscription scoped by `#e` to the loaded posts, replies and reactions, so
     * an author's NIP-09 deletion sent from another client (no `g` tag) still removes them.
     * Bounded to [MAX_DELETION_WATCH_IDS] most recent ids and refreshed at most every
     * [DELETION_WATCH_DELAY_MS]; deletions still go through [ingestDeletion]'s author checks.
     */
    private fun scheduleDeletionWatch(deps: PlaceFeedDependencies) {
        if (!_initialLoadComplete.value || activeSubscriptionId == null) return
        if (deletionWatchJob?.isActive == true) return
        val subId = activeSubscriptionId
        deletionWatchJob = scope.launch {
            delay(DELETION_WATCH_DELAY_MS)
            if (activeSubscriptionId == subId) refreshDeletionWatch(deps)
        }
    }

    private fun refreshDeletionWatch(deps: PlaceFeedDependencies) {
        val inbound = inboundChannel ?: return
        val center = _target.value?.geohash ?: return
        val notes = (_posts.value + _repliesByRootId.value.values.flatten())
            .sortedByDescending { it.createdAtSeconds }
            .map { it.id }
            .take(MAX_DELETION_WATCH_NOTES)
        val reactions = reactionMetaByEventId.keys.toList().asReversed()
            .take(MAX_DELETION_WATCH_IDS - notes.size)
        val ids = (notes + reactions)
            .filter { it.length == 64 && NostrProtocol.isValidHexIdentifier(it) }
            .toSet()
        if (ids.isEmpty() || ids == deletionWatchIds) return
        val subId = newSubscriptionId()
        auxSubscriptionIds.add(subId)
        try {
            subscribeInto(
                deps, inbound, center, activeRelays, activeLiveLocationToken, subId,
                NostrFilter.placeFeedDeletionsFor(ids.toList())
            )
        } catch (e: Exception) {
            auxSubscriptionIds.remove(subId)
            deps.logWarn("Failed to watch Place Feed deletions: ${e.message}")
            return
        }
        // Open the new one before closing the old so no deletion slips through in between.
        deletionWatchSubscriptionId?.let { previous ->
            auxSubscriptionIds.remove(previous)
            runCatching { deps.unsubscribe(previous) }
        }
        deletionWatchSubscriptionId = subId
        deletionWatchIds = ids
    }

    private fun noteMissingTargetArrived(subId: String, eventId: String) {
        val outstanding = missingTargetFetches[subId] ?: return
        outstanding.remove(eventId.lowercase())
        if (outstanding.isEmpty()) finishMissingTargetFetch(subId)
    }

    private fun finishMissingTargetFetch(subId: String) {
        missingTargetFetches.remove(subId) ?: return
        liveMissingTargetSubIds.remove(subId)
        missingTargetTimeouts.remove(subId)?.cancel()
        auxSubscriptionIds.remove(subId)
        runCatching { dependencies?.unsubscribe?.invoke(subId) }
    }

    private fun startInboundConsumer(deps: PlaceFeedDependencies): Channel<Inbound> {
        stopInboundConsumer()
        val channel = Channel<Inbound>(Channel.UNLIMITED)
        inboundChannel = channel
        inboundJob = scope.launch {
            for (item in channel) {
                if (!isLiveSubscription(item.subId)) continue
                when (item) {
                    is Inbound.Event -> {
                        val valid = withContext(deps.verifyDispatcher) {
                            runCatching { deps.verifySignature(item.event) }.getOrDefault(false)
                        }
                        if (!valid) {
                            deps.logWarn("Rejected Place Feed event with invalid signature")
                            continue
                        }
                        if (isLiveSubscription(item.subId)) {
                            val isLiveMissingTarget = item.subId in liveMissingTargetSubIds
                            ingestVerifiedEvent(
                                item.event,
                                fromRelay = true,
                                allowHistoricalGatewayForward = isLiveMissingTarget
                            )
                            noteMissingTargetArrived(item.subId, item.event.id)
                            scheduleLiveMissingTargetSweep(deps, item.event)
                            if (item.event.kind != NostrKind.DELETION) scheduleDeletionWatch(deps)
                        }
                    }
                    is Inbound.Eose -> when (item.subId) {
                        activeSubscriptionId -> {
                            handleEose(deps, item.relays)
                            requestMissingTargets(deps, item.relays)
                            scheduleDeletionWatch(deps)
                        }
                        engagementSubscriptionId -> requestMissingTargets(deps, item.relays)
                        // By-id fetches close on arrival or timeout, never on one relay's EOSE.
                        else -> Unit
                    }
                }
            }
        }
        return channel
    }

    private fun stopInboundConsumer() {
        inboundChannel?.close()
        inboundChannel = null
        inboundJob?.cancel()
        inboundJob = null
    }

    /** Records our persona for [cell]; it is the displayed persona only for the center cell. */
    private fun rememberOwnCellPubkey(pubkeyHex: String, cell: String, centerGeohash: String) {
        val lower = pubkeyHex.lowercase()
        if (_ownCellPubkeys.value[lower] != cell) {
            _ownCellPubkeys.value = _ownCellPubkeys.value + (lower to cell)
        }
        if (cell == centerGeohash) _ownPlacePubkey.value = lower
    }

    /**
     * The cell of the thread [ref] replies into: the root post's cell, else the direct parent
     * reply's, else null when neither is loaded (the caller falls back to the viewer's center).
     */
    private fun threadGeohash(ref: NostrProtocol.ThreadReference): String? {
        val rootId = ref.rootEventID.lowercase()
        _posts.value.firstOrNull { it.id == rootId }?.geohash?.takeIf { it.isNotEmpty() }?.let { return it }
        val parentId = ref.replyEventID?.lowercase() ?: return null
        return _repliesByRootId.value[rootId]?.firstOrNull { it.id == parentId }
            ?.geohash?.takeIf { it.isNotEmpty() }
    }

    /**
     * Relays for an event about a post in [targetGeohash]: that cell's closest relays (where its
     * own readers look) plus the viewer's [centerGeohash] relays (where this feed subscribes).
     */
    /**
     * Sends [event] to [relays]. The session's subscription only connects the center cell's
     * relays, and sends queue for relays without a socket, so a neighboring [cell]'s relays are
     * connected first; its queued deliveries drain once they connect.
     */
    private suspend fun publishToCell(
        deps: PlaceFeedDependencies,
        event: NostrEvent,
        relays: List<String>,
        token: Long?,
        cell: String,
        centerGeohash: String
    ): Boolean {
        val hasRelays = relays.isNotEmpty()
        if (hasRelays) {
            if (cell != centerGeohash) {
                runCatching { deps.connectRelaysForCell(cell, token) }
                    .onFailure { deps.logWarn("Failed to connect Place Feed cell relays: ${it.message}") }
            }
            deps.sendEvent(event, relays, token)
        }
        val relayConnected = hasRelays && deps.anyRelayConnected(relays)
        if (!relayConnected) {
            val uplinked = if (token == null || deps.acceptsLiveLocationToken(token)) {
                runCatching { deps.uplinkViaMesh(event, cell, token) }
                    .onFailure { deps.logWarn("Failed to uplink Place Feed event via mesh gateway: ${it.message}") }
                    .getOrDefault(false)
            } else {
                false
            }
            return hasRelays || uplinked
        }
        if (token == null || deps.acceptsLiveLocationToken(token)) {
            // Our optimistic local echo records our own event ID before relays echo it back;
            // forward to the gateway so nearby offline peers in this place also receive it.
            forwardToGatewayWithCachedRoot(deps, event, cell, token)
        }
        return true
    }

    private fun relaysForTarget(
        deps: PlaceFeedDependencies,
        centerGeohash: String,
        targetGeohash: String
    ): List<String> {
        val center = runCatching { deps.relayLookup(centerGeohash, GEO_RELAY_COUNT) }.getOrDefault(emptyList())
        if (targetGeohash == centerGeohash) return center
        val target = runCatching { deps.relayLookup(targetGeohash, GEO_RELAY_COUNT) }.getOrDefault(emptyList())
        return (target + center).distinct()
    }

    /** Launches publishing work that panic wipe can cancel. */
    private fun launchTracked(block: suspend CoroutineScope.() -> Unit): Job {
        val job = scope.launch(block = block)
        inFlightJobs.add(job)
        job.invokeOnCompletion { scope.launch { inFlightJobs.remove(job) } }
        return job
    }

    private fun handleEose(deps: PlaceFeedDependencies, relays: List<String>) {
        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = null
        _initialLoadComplete.value = true
        if (_state.value == PlaceFeedState.NO_RELAYS) return

        if (_posts.value.isEmpty() && !deps.anyRelayConnected(relays)) {
            _state.value = PlaceFeedState.CONNECTING
            scheduleConnectivityRetry(deps, relays)
        } else if (_state.value != PlaceFeedState.READY) {
            _state.value = PlaceFeedState.READY
        }
    }

    private fun scheduleConnectivityRetry(deps: PlaceFeedDependencies, relays: List<String>) {
        connectivityRetryJob?.cancel()
        connectivityRetryJob = scope.launch {
            while (_state.value == PlaceFeedState.CONNECTING) {
                delay(CONNECTIVITY_RETRY_MS)
                if (_state.value != PlaceFeedState.CONNECTING) break
                if (deps.anyRelayConnected(relays)) {
                    refresh()
                    break
                }
            }
        }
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
            if (_target.value?.geohash == geohash) {
                _ownPlacePubkey.value = cellPubs.entries.firstOrNull()?.takeIf { it.value == geohash }?.key
                _ownCellPubkeys.value = cellPubs
                _ownPublicPubkey.value = publicPub
                // Our own stored reactions may have arrived before the keys resolved.
                for ((eventId, meta) in reactionMetaByEventId) {
                    if (isOwnPubkey(meta.actorPubkey)) {
                        ownReactionEventIds.getOrPut(reactionTargetKey(meta.targetId, meta.emoji)) { eventId }
                    }
                }
                rebuildAllAggregatedReactions()
            }
        }
    }

    private fun computeGeohashCells(center: String, includeNeighbors: Boolean): List<String> {
        if (!includeNeighbors) return listOf(center)
        val neighbors = runCatching { Geohash.neighborsSamePrecision(center) }.getOrDefault(emptySet())
        return (listOf(center) + neighbors.map { it.lowercase() }).distinct()
    }

    private fun insertPostSorted(post: PlaceFeedPost) {
        val current = _posts.value.toMutableList()
        var low = 0
        var high = current.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (current[mid].createdAtSeconds >= post.createdAtSeconds) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        current.add(low, post)
        _posts.value = current
        liveRootIds.add(post.id)
        liveNoteIds.add(post.id)
    }

    private fun insertReplySorted(reply: PlaceFeedPost, rootId: String) {
        val currentMap = _repliesByRootId.value.toMutableMap()
        if (rootId !in currentMap && currentMap.size >= nextReplyOrphanSweepAt) {
            val orphans = currentMap.keys.filter { it !in liveRootIds }
            if (orphans.isEmpty()) {
                nextReplyOrphanSweepAt = currentMap.size + 125
            } else {
                for (orphan in orphans.take(maxOf(1, currentMap.size / 4))) {
                    currentMap.remove(orphan)?.forEach { liveNoteIds.remove(it.id) }
                }
                nextReplyOrphanSweepAt = maxOf(MAX_TRACKED_REPLY_THREADS, currentMap.size)
            }
        }

        val thread = currentMap[rootId]?.toMutableList() ?: mutableListOf()
        var low = 0
        var high = thread.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (thread[mid].createdAtSeconds <= reply.createdAtSeconds) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        thread.add(low, reply)
        liveNoteIds.add(reply.id)
        if (thread.size > MAX_REPLIES_PER_THREAD) {
            val overflow = thread.size - MAX_REPLIES_PER_THREAD
            for (i in 0 until overflow) {
                liveNoteIds.remove(thread[i].id)
            }
            thread.subList(0, overflow).clear()
        }
        currentMap[rootId] = thread
        _repliesByRootId.value = currentMap
    }

    private fun removePostOrReplyLocally(targetId: String) {
        val currentPosts = _posts.value
        if (currentPosts.any { it.id == targetId }) {
            _posts.value = currentPosts.filterNot { it.id == targetId }
            liveRootIds.remove(targetId)
            liveNoteIds.remove(targetId)
            cachedRootEventsById.remove(targetId)
            return
        }

        val currentReplies = _repliesByRootId.value
        for ((rootId, thread) in currentReplies) {
            if (thread.any { it.id == targetId }) {
                val updatedMap = currentReplies.toMutableMap()
                val remaining = thread.filterNot { it.id == targetId }
                liveNoteIds.remove(targetId)
                if (remaining.isEmpty()) {
                    updatedMap.remove(rootId)
                } else {
                    updatedMap[rootId] = remaining
                }
                _repliesByRootId.value = updatedMap
                return
            }
        }
    }

    private fun applyReaction(
        targetId: String,
        emoji: String,
        actorPubkey: String,
        eventId: String
    ): Boolean {
        val normTarget = targetId.lowercase()
        val normActor = actorPubkey.lowercase()

        if (normTarget !in reactionActorsByTarget && reactionActorsByTarget.size >= nextReactionOrphanSweepAt) {
            val orphans = reactionActorsByTarget.keys.filter { it !in liveNoteIds }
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

        reactionMetaByEventId[eventId] = ReactionMeta(normTarget, emoji, normActor)
        val byEmoji = reactionActorsByTarget.getOrPut(normTarget) { mutableMapOf() }
        val actors = byEmoji.getOrPut(emoji) { mutableSetOf() }
        val inserted = actors.add(normActor)

        if (isOwnPubkey(normActor)) {
            ownReactionEventIds[reactionTargetKey(normTarget, emoji)] = eventId
        }
        if (!inserted) return false

        val order = reactionEmojiOrderByTarget.getOrPut(normTarget) { mutableListOf() }
        if (emoji !in order) order.add(emoji)
        rebuildAggregatedReactions(normTarget)
        return true
    }

    private fun removeReaction(targetId: String, emoji: String, actorPubkey: String) {
        val normTarget = targetId.lowercase()
        val normActor = actorPubkey.lowercase()
        val byEmoji = reactionActorsByTarget[normTarget] ?: return
        val actors = byEmoji[emoji] ?: return
        if (!actors.remove(normActor)) return
        if (actors.isEmpty()) byEmoji.remove(emoji)
        if (byEmoji.isEmpty()) reactionActorsByTarget.remove(normTarget)
        rebuildAggregatedReactions(normTarget)
    }

    private fun rebuildAggregatedReactions(targetId: String) {
        val byEmoji = reactionActorsByTarget[targetId]
        val updated = _reactionsByPostId.value.toMutableMap()
        if (byEmoji.isNullOrEmpty()) {
            updated.remove(targetId)
            _reactionsByPostId.value = updated
            return
        }

        val ownPlace = _ownPlacePubkey.value
        val ownPublic = _ownPublicPubkey.value
        val ownCells = _ownCellPubkeys.value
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

    private fun enforceMemoryCap() {
        val current = _posts.value
        if (current.size <= MAX_POSTS_IN_MEMORY) return

        val evicted = current.subList(MAX_POSTS_IN_MEMORY, current.size)
        val evictedTargetIds = mutableSetOf<String>()
        val updatedReplies = _repliesByRootId.value.toMutableMap()

        for (post in evicted) {
            val id = post.id.lowercase()
            evictedTargetIds.add(id)
            liveRootIds.remove(post.id)
            liveNoteIds.remove(post.id)
            cachedRootEventsById.remove(id)
            updatedReplies.remove(id)?.forEach { reply ->
                evictedTargetIds.add(reply.id.lowercase())
                liveNoteIds.remove(reply.id)
            }
        }
        if (updatedReplies.size < MAX_TRACKED_REPLY_THREADS) {
            nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS
        }
        _repliesByRootId.value = updatedReplies
        _posts.value = current.take(MAX_POSTS_IN_MEMORY)
        pruneReactionState(evictedTargetIds)
    }

    private fun pruneReactionState(evictedTargetIds: Set<String>) {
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

    private fun recordNoteId(id: String) {
        noteIds.add(id)
        val threshold = maxOf(MAX_POSTS_IN_MEMORY * 4, liveNoteIds.size + MAX_POSTS_IN_MEMORY * 2)
        if (noteIds.size > threshold) {
            noteIds.clear()
            noteIds.addAll(liveNoteIds)
            noteIds.add(id)
        }
    }

    /**
     * Tracks a reaction event id, bounding the id set and its metadata together. Metadata is
     * only dropped along with the displayed count it backs: otherwise a later NIP-09 retraction
     * of a still-shown reaction could not be matched and the count would never go down.
     */
    private fun recordReactionEventId(id: String) {
        reactionEventIds.add(id)
        if (reactionEventIds.size <= MAX_TRACKED_REACTION_EVENTS) return

        val ownIds = ownReactionEventIds.values.toSet()
        // Reactions on posts no longer shown are not displayed: drop them first.
        val evict = reactionMetaByEventId.entries
            .filter { (eventId, meta) -> eventId !in ownIds && meta.targetId !in liveNoteIds }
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
        val backing = HashMap<ReactionMeta, Int>()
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

    private fun recordDeletedEventId(id: String) {
        deletedEventIds[id] = Unit
    }

    private fun recordPendingDeletion(targetId: String, deleterPubkey: String) {
        val existing = pendingDeletionsByTargetId[targetId]
        if (existing != null) {
            if (existing.size < 8 || deleterPubkey in existing) {
                existing.add(deleterPubkey)
            }
        } else {
            pendingDeletionsByTargetId[targetId] = mutableSetOf(deleterPubkey)
        }
    }

    private fun hasAnyExpiringPost(): Boolean {
        if (_posts.value.any { it.expiresAtSeconds != null }) return true
        return _repliesByRootId.value.values.any { thread -> thread.any { it.expiresAtSeconds != null } }
    }

    private fun armExpiryPruneTimerIfNeeded() {
        if (expiryPruneJob?.isActive == true) return
        expiryPruneJob = scope.launch {
            while (true) {
                delay(EXPIRY_PRUNE_INTERVAL_MS)
                pruneExpiredPosts()
                if (!hasAnyExpiringPost()) break
            }
        }
    }

    private fun disarmExpiryPruneTimerIfNotNeeded() {
        if (!hasAnyExpiringPost()) {
            expiryPruneJob?.cancel()
            expiryPruneJob = null
        }
    }

    private fun cancelSubscriptionOnly() {
        initialLoadFallbackJob?.cancel()
        initialLoadFallbackJob = null
        connectivityRetryJob?.cancel()
        connectivityRetryJob = null
        stopInboundConsumer()
        activeSubscriptionId?.let { subId ->
            runCatching { dependencies?.unsubscribe?.invoke(subId) }
            activeSubscriptionId = null
        }
        for (subId in auxSubscriptionIds) {
            runCatching { dependencies?.unsubscribe?.invoke(subId) }
        }
        auxSubscriptionIds.clear()
        missingTargetFetches.clear()
        liveMissingTargetSubIds.clear()
        missingTargetsRequested.clear()
        engagementSubscriptionId = null
        liveMissingTargetSweepJob?.cancel()
        liveMissingTargetSweepJob = null
        deletionWatchJob?.cancel()
        deletionWatchJob = null
        deletionWatchSubscriptionId = null
        deletionWatchIds = emptySet()
        missingTargetTimeouts.values.forEach { it.cancel() }
        missingTargetTimeouts.clear()
    }

    private fun clearTimelineData() {
        expiryPruneJob?.cancel()
        expiryPruneJob = null
        _posts.value = emptyList()
        _repliesByRootId.value = emptyMap()
        _reactionsByPostId.value = emptyMap()
        noteIds.clear()
        liveRootIds.clear()
        liveNoteIds.clear()
        cachedRootEventsById.clear()
        forwardedGatewayRootIds.clear()
        reactionEventIds.clear()
        reactionActorsByTarget.clear()
        reactionEmojiOrderByTarget.clear()
        ownReactionEventIds.clear()
        reactionMetaByEventId.clear()
        nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS
        nextReactionOrphanSweepAt = MAX_TRACKED_REACTION_TARGETS
        _initialLoadComplete.value = false
        _error.value = null
    }

    private fun stopAndClearTarget() {
        sessionGeneration++
        _isSending.value = false
        isPlaceOpen = false
        gatewaySessionSnapshot = GatewaySessionSnapshot()
        cancelSubscriptionOnly()
        activeLiveLocationToken = null
        activeRelays = emptyList()
        validGeohashes = emptySet()
        subscribedGeohashList = emptyList()
        _target.value = null
        clearTimelineData()
        _state.value = PlaceFeedState.IDLE
    }

    private fun <K, V> createBoundedMap(maxSize: Int): LinkedHashMap<K, V> =
        object : LinkedHashMap<K, V>(16, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
                size > maxSize
        }
}
