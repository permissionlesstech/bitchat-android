package com.bitchat.android.services

import android.content.Context
import android.util.Log
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.nostr.NostrPeerWireMode
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Routes messages between local mesh transports and Nostr, matching iOS behavior,
 * backed by a Keystore-sealed persistent DM outbox that survives process death.
 */
class MessageRouter private constructor(
    private val context: Context,
    @Volatile private var mesh: MeshService,
    private val nostr: NostrTransport,
    private val outboxStore: MessageOutboxStore
) {
    enum class RouteResult {
        MESH,
        NOSTR,
        QUEUED,
        DROPPED
    }

    private data class QueuedMessage(
        val content: String,
        val nickname: String,
        val messageID: String,
        val enqueuedAtMs: Long,
        val sendAttempts: Int = 0,
        val lastAttemptAtMs: Long = 0L,
        val lastSentViaNostr: Boolean = false
    )

    private sealed interface NostrRoute {
        data object None : NostrRoute
        data class BitChatAcked(val target: String) : NostrRoute
        data class StandardNip17Plaintext(
            val target: String,
            val accountPubkeyHex: String?,
            val useFavoriteTransport: Boolean
        ) : NostrRoute
        data class AccountBitChat(val accountPubkeyHex: String) : NostrRoute
    }

    private data class ConversationRetry(
        val handshakeAttempts: Int,
        val nextHandshakeAttemptAtMs: Long
    )

    private data class DispatchGuard(
        val persistenceGeneration: Long,
        val cancellationRevision: Long,
        val conversationID: String,
        val scopes: Set<String>,
        val blockCheckIds: Set<String>
    )

    private sealed interface RouterSideEffect {
        val guard: DispatchGuard

        data class SendGeohashNostr(
            val content: String,
            val recipientHex: String,
            val messageID: String,
            val sourceGeohash: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class SendMesh(
            val service: MeshService,
            val content: String,
            val target: String,
            val nickname: String,
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class SendStandardNip17(
            val route: NostrRoute.StandardNip17Plaintext,
            val content: String,
            val nickname: String,
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class SendBitChatNostr(
            val content: String,
            val target: String,
            val nickname: String,
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class SendAccountNostr(
            val content: String,
            val accountPubkeyHex: String,
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class KickHandshake(
            val service: MeshService,
            val meshTarget: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class NotifySent(
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect

        data class NotifyExpired(
            val messageID: String,
            override val guard: DispatchGuard
        ) : RouterSideEffect
    }

    private sealed interface PersistenceOp {
        data class Load(val generation: Long) : PersistenceOp
        data class Save(val generation: Long) : PersistenceOp
        data class ReconcileDeferred(val generation: Long, val nowMs: Long) : PersistenceOp
        data class Wipe(val result: CompletableDeferred<Boolean>) : PersistenceOp
        data class Barrier(val done: CompletableDeferred<Unit>) : PersistenceOp
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    companion object {
        private const val TAG = "MessageRouter"
        private const val OUTBOX_TICK_MS = AppConstants.Router.OUTBOX_TICK_MS
        private const val OUTBOX_MESSAGE_TTL_MS = AppConstants.Router.OUTBOX_MESSAGE_TTL_MS
        private const val OUTBOX_MAX_PER_PEER = AppConstants.Router.OUTBOX_MAX_PER_PEER
        private const val OUTBOX_MAX_TOTAL = AppConstants.Router.OUTBOX_MAX_TOTAL
        private const val OUTBOX_MAX_SEND_ATTEMPTS = AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS
        private val OUTBOX_RETRY_BACKOFF_MS = AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS
        private val NOSTR_OUTBOX_RETRY_BACKOFF_MS = AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS
        private val HANDSHAKE_RETRY_BACKOFF_MS = AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS
        private const val MAX_CANCELLED_SCOPE_REVISIONS = 256
        internal const val EXPIRED_FAILURE_REASON = "Message expired before delivery"

        @Volatile private var INSTANCE: MessageRouter? = null
        internal var disableSchedulerForTesting = false
        internal var outboxStoreFactory: (Context) -> MessageOutboxStore = { MessageOutboxStore(it) }
        internal var nostrTransportFactory: (Context) -> NostrTransport = { NostrTransport.getInstance(it) }
        internal var nostrReadyProvider: (Context) -> Boolean = ::defaultIsNostrReady
        internal var nostrRelayConnectedFlowProvider: (Context) -> Flow<Boolean>? = ::defaultNostrRelayConnectedFlow
        internal var blockedPeerChecker: (Context, String, MeshService) -> Boolean = ::defaultIsPeerBlocked
        internal var defaultClock: () -> Long = { System.currentTimeMillis() }
        internal var persistenceDispatcherFactory: () -> CoroutineDispatcher = {
            Dispatchers.IO.limitedParallelism(1)
        }

        private fun defaultIsNostrReady(context: Context): Boolean = runCatching {
            NostrRelayManager.getInstance(context).isDirectMessageRelayConnected
        }.getOrDefault(false)

        private fun defaultNostrRelayConnectedFlow(context: Context): Flow<Boolean>? = runCatching {
            val relayManager = NostrRelayManager.getInstance(context)
            relayManager.relays
                .map(relayManager::isDirectMessageRelayConnected)
                .distinctUntilChanged()
        }.getOrNull()

        private fun defaultIsPeerBlocked(context: Context, peerID: String, mesh: MeshService): Boolean {
            return runCatching {
                val prefs = context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
                val blockedFingerprints = prefs.getStringSet("blocked_users", emptySet()).orEmpty()
                val blockedNostrPubkeys = prefs.getStringSet("geohash_blocked_users", emptySet()).orEmpty()
                if (blockedFingerprints.isEmpty() && blockedNostrPubkeys.isEmpty()) return false

                if (blockedFingerprints.isNotEmpty()) {
                    val resolution = runCatching { ContactDirectory.resolve(peerID) }.getOrNull()
                    val candidateFingerprints = buildSet {
                        runCatching { PeerFingerprintManager.getInstance().getFingerprintForPeer(peerID) }
                            .getOrNull()?.let { add(it.lowercase()) }
                        resolution?.conversationID?.let {
                            ContactIdentityResolver.fingerprintFromContactConversationId(it)
                        }?.let { add(it.lowercase()) }
                        ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
                            ?.let { add(it.lowercase()) }
                        resolution?.noisePublicKey?.let {
                            add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                        }
                        runCatching { mesh.getPeerInfo(peerID)?.noisePublicKey }.getOrNull()?.let {
                            add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                        }
                        if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                            ContactIdentityResolver.bytesFromHex(peerID)?.let {
                                add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                            }
                        }
                    }
                    if (candidateFingerprints.any { candidate ->
                            blockedFingerprints.any { it.equals(candidate, ignoreCase = true) }
                        }
                    ) {
                        return true
                    }
                }

                if (blockedNostrPubkeys.isNotEmpty()) {
                    val resolution = runCatching { ContactDirectory.resolve(peerID) }.getOrNull()
                    val accountPubkey = AccountNostrConversations.pubkeyHex(peerID)
                    val candidatePubkeys = buildSet {
                        ContactIdentityResolver.nostrPubkeyHex(peerID)?.let { add(it.lowercase()) }
                        accountPubkey?.let { add(it.lowercase()) }
                        resolution?.nostrPubkey?.let(ContactIdentityResolver::nostrPubkeyHex)
                            ?.let { add(it.lowercase()) }
                        if (accountPubkey == null) {
                            GeohashConversationRegistry.pubkey(peerID)
                                ?.let(ContactIdentityResolver::nostrPubkeyHex)
                                ?.let { add(it.lowercase()) }
                        }
                    }
                    if (candidatePubkeys.any { candidate ->
                            blockedNostrPubkeys.any { it.equals(candidate, ignoreCase = true) }
                        }
                    ) {
                        return true
                    }
                }
                false
            }.getOrDefault(false)
        }

        fun tryGetInstance(): MessageRouter? = INSTANCE

        fun getInstance(context: Context, mesh: MeshService): MessageRouter {
            val appContext = context.applicationContext
            val instance = INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    val nostr = nostrTransportFactory(appContext)
                    val store = outboxStoreFactory(appContext)
                    MessageRouter(appContext, mesh, nostr, store).also { created ->
                        // Register for favorites changes to flush outbox
                        try {
                            com.bitchat.android.favorites.FavoritesPersistenceService.shared.addListener(created.favoriteListener)
                        } catch (_: Exception) {}
                        INSTANCE = created
                    }
                }
            }
            // Always update mesh reference and sync peer ID under the router monitor, and make
            // sure the retry scheduler is running (it is stopped together with MeshForegroundService).
            synchronized(instance) {
                instance.mesh = mesh
                @Suppress("USELESS_ELVIS")
                val peerId: String? = mesh.myPeerID
                if (peerId != null) {
                    instance.nostr.senderPeerID = peerId
                }
            }
            instance.startOutboxScheduler()
            return instance
        }

        /**
         * Wipes the persistent outbox even if [MessageRouter] was never instantiated in this
         * process. Returns true only if the Keystore key and backing files were confirmed erased.
         */
        fun panicClear(context: Context): Boolean {
            val live = synchronized(this) { INSTANCE }
            return if (live != null) {
                live.clearAllAndWipe()
            } else {
                runCatching { NostrTransport.tryGetInstance()?.clearForPanic() }
                runCatching { outboxStoreFactory(context.applicationContext).wipe() }
                    .getOrDefault(false)
            }
        }

        internal fun resetForTesting() {
            val previous = INSTANCE
            previous?.let { router ->
                runCatching {
                    com.bitchat.android.favorites.FavoritesPersistenceService.shared
                        .removeListener(router.favoriteListener)
                }
            }
            previous?.relayObserverJob?.cancel()
            previous?.schedulerScope?.cancel()
            previous?.persistenceScope?.cancel()
            INSTANCE = null
            outboxStoreFactory = { MessageOutboxStore(it) }
            nostrTransportFactory = { NostrTransport.getInstance(it) }
            nostrReadyProvider = ::defaultIsNostrReady
            nostrRelayConnectedFlowProvider = ::defaultNostrRelayConnectedFlow
            blockedPeerChecker = ::defaultIsPeerBlocked
            defaultClock = { System.currentTimeMillis() }
            persistenceDispatcherFactory = { Dispatchers.IO.limitedParallelism(1) }
        }
    }

    // Outbox: conversationID -> queued/unacknowledged messages, oldest first
    private val outbox = ConcurrentHashMap<String, MutableList<QueuedMessage>>()

    // Per-conversation handshake retry state for queued messages
    private val retryState = ConcurrentHashMap<String, ConversationRetry>()

    private val schedulerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var schedulerJob: kotlinx.coroutines.Job? = null
    private var relayObserverJob: kotlinx.coroutines.Job? = null
    private val outboxWakeup = Channel<Unit>(Channel.CONFLATED)

    // All outbox Keystore/file I/O runs strictly serialized off the caller/main thread.
    private val persistenceDispatcher = persistenceDispatcherFactory()
    private val persistenceScope = CoroutineScope(persistenceDispatcher + SupervisorJob())
    private val persistenceOps = Channel<PersistenceOp>(Channel.UNLIMITED)
    private var persistenceGeneration: Long = 0L
    private var cancellationRevision: Long = 0L
    private var evictedCancellationRevision: Long = 0L
    private val cancelledScopeRevisions = ArrayDeque<Pair<Long, Set<String>>>()
    private var initialLoadCompleted: Boolean = false
    private var deferredRecoveryActive: Boolean = false
    private var stateRevision: Long = 0L
    private var persistedRevision: Long = 0L
    private var persistenceFailureAttempts: Int = 0
    private var nextPersistenceRetryAtMs: Long = 0L
    private val pendingPreLoadAcks = mutableListOf<Pair<String, Set<String>>>()
    private val pendingPreLoadCancelledScopes = mutableListOf<Set<String>>()

    // Injectable clock for tests
    internal var clock: () -> Long = defaultClock

    // Called with the messageID of queued messages that expired or were evicted
    @Volatile
    var onMessageExpired: ((String) -> Unit)? = null

    init {
        startPersistenceWorker()
        persistenceOps.trySend(PersistenceOp.Load(persistenceGeneration))
        startOutboxScheduler()
    }

    fun clearAll() {
        val deferred = CompletableDeferred<Boolean>()
        synchronized(this) {
            persistenceGeneration++
            cancellationRevision++
            evictedCancellationRevision = cancellationRevision
            cancelledScopeRevisions.clear()
            initialLoadCompleted = true
            deferredRecoveryActive = false
            stateRevision = 0L
            persistedRevision = 0L
            persistenceFailureAttempts = 0
            nextPersistenceRetryAtMs = 0L
            pendingPreLoadAcks.clear()
            pendingPreLoadCancelledScopes.clear()
            outbox.clear()
            retryState.clear()
        }
        persistenceOps.trySend(PersistenceOp.Wipe(deferred))
        Log.d(TAG, "Cleared all MessageRouter outbox messages and retry state")
    }

    internal fun clearAllAndWipe(): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        stopOutboxScheduler()
        synchronized(this) {
            persistenceGeneration++
            cancellationRevision++
            evictedCancellationRevision = cancellationRevision
            cancelledScopeRevisions.clear()
            initialLoadCompleted = true
            deferredRecoveryActive = false
            stateRevision = 0L
            persistedRevision = 0L
            persistenceFailureAttempts = 0
            nextPersistenceRetryAtMs = 0L
            pendingPreLoadAcks.clear()
            pendingPreLoadCancelledScopes.clear()
            outbox.clear()
            retryState.clear()
        }
        nostr.clearForPanic()
        if (!persistenceOps.trySend(PersistenceOp.Wipe(deferred)).isSuccess) {
            return runCatching { outboxStore.wipe() }.getOrDefault(false)
        }
        val wiped = runCatching { runBlocking { deferred.await() } }.getOrDefault(false)
        Log.d(TAG, "Panic-cleared MessageRouter outbox (wiped=$wiped)")
        return wiped
    }

    /** Suspends until all previously queued persistence operations have finished on the I/O worker. */
    suspend fun awaitPersistenceIdle() {
        val done = CompletableDeferred<Unit>()
        if (persistenceOps.trySend(PersistenceOp.Barrier(done)).isSuccess) {
            done.await()
        }
    }

    /** Waits until all previously queued persistence operations have finished on the I/O worker. */
    internal fun flushPersistenceForTesting() {
        runBlocking { awaitPersistenceIdle() }
    }

    private fun startPersistenceWorker() {
        persistenceScope.launch {
            for (op in persistenceOps) {
                when (op) {
                    is PersistenceOp.Load -> handleLoadOp(op.generation)
                    is PersistenceOp.Save -> handleSaveOp(op.generation)
                    is PersistenceOp.ReconcileDeferred -> handleReconcileDeferredOp(op.generation, op.nowMs)
                    is PersistenceOp.Wipe -> {
                        val wiped = runCatching { outboxStore.wipe() }.getOrDefault(false)
                        op.result.complete(wiped)
                    }
                    is PersistenceOp.Barrier -> op.done.complete(Unit)
                }
            }
        }
    }

    // Listener for favorites changes to flush outbox when npub mapping appears/changes
    private val favoriteListener = object : com.bitchat.android.favorites.FavoritesChangeListener {
        override fun onFavoriteChanged(noiseKeyHex: String) {
            flushOutboxFor(noiseKeyHex)
            ContactIdentityResolver.peerIdForNoiseKeyHex(noiseKeyHex)?.let { flushOutboxFor(it) }
        }

        override fun onAllCleared() {
        }
    }

    fun sendPrivate(content: String, toPeerID: String, recipientNickname: String, messageID: String): RouteResult {
        val effects = mutableListOf<RouterSideEffect>()
        val result: RouteResult = synchronized(this) {
            val currentMesh = mesh
            // Check block status BEFORE routing geohash DMs or committing outbox entries.
            if (isPeerBlocked(toPeerID, currentMesh)) {
                val peerLabel = if (ContactIdentityResolver.isGeohashDmConversationId(toPeerID)) {
                    ContactIdentityResolver.redactForLog(toPeerID)
                } else {
                    "${toPeerID.take(16)}…"
                }
                Log.d(TAG, "Dropping PM for blocked peer $peerLabel msg_id=${messageID.take(8)}…")
                cancelOutboxForLocked(toPeerID)
                return@synchronized RouteResult.DROPPED
            }

            // A conversation is a geohash DM iff it is nostr_geo_<geohash>_<64hex> or an unambiguous legacy nostr_<16hex> entry.
            val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
            if (sourceGeohash != null) {
                val recipientHex = GeohashConversationRegistry.pubkey(toPeerID)
                    ?: return@synchronized RouteResult.DROPPED
                if (isPeerBlocked(recipientHex, currentMesh)) {
                    Log.d(TAG, "Dropping geohash PM for blocked recipient id=${messageID.take(8)}…")
                    cancelOutboxForLocked(toPeerID)
                    cancelOutboxForLocked(recipientHex)
                    return@synchronized RouteResult.DROPPED
                }
                Log.d(TAG, "Routing PM via Nostr (geohash) id=${messageID.take(8)}…")
                val guard = DispatchGuard(
                    persistenceGeneration = persistenceGeneration,
                    cancellationRevision = cancellationRevision,
                    conversationID = toPeerID,
                    scopes = linkedSetOf(toPeerID.lowercase(), recipientHex.lowercase()),
                    blockCheckIds = linkedSetOf(toPeerID, recipientHex)
                )
                effects.add(RouterSideEffect.SendGeohashNostr(content, recipientHex, messageID, sourceGeohash, guard))
                RouteResult.NOSTR
            } else {
                val now = clock()
                val resolution = ContactDirectory.resolve(toPeerID)
                val conversationID = resolution.conversationID
                if (isPeerBlocked(conversationID, currentMesh)) {
                    Log.d(TAG, "Dropping PM for blocked peer ${conversationID.take(16)}… msg_id=${messageID.take(8)}…")
                    cancelOutboxForLocked(conversationID)
                    return@synchronized RouteResult.DROPPED
                }
                val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
                val nostrTarget = resolution.noiseKeyHex ?: toPeerID
                val hasMesh = meshTarget?.let { isConnected(currentMesh, it) } == true
                if (meshTarget != null && isReady(currentMesh, meshTarget)) {
                    Log.d(TAG, "Routing PM via mesh to $meshTarget msg_id=${messageID.take(8)}…")
                    // Commit outbox entry BEFORE dispatching so fast ACKs always find it and
                    // concurrent cancelOutboxFor()/clearAllAndWipe() cannot be raced by a late enqueue.
                    enqueueLocked(
                        conversationID,
                        QueuedMessage(
                            content = content,
                            nickname = recipientNickname,
                            messageID = messageID,
                            enqueuedAtMs = now,
                            sendAttempts = 1,
                            lastAttemptAtMs = now,
                            lastSentViaNostr = false
                        ),
                        effects
                    )
                    val guard = captureDispatchGuardLocked(conversationID, toPeerID, meshTarget)
                    effects.add(RouterSideEffect.SendMesh(currentMesh, content, meshTarget, recipientNickname, messageID, guard))
                    RouteResult.MESH
                } else {
                    val nostrRoute = resolveNostrRoute(toPeerID, conversationID, nostrTarget)
                    when (nostrRoute) {
                        is NostrRoute.StandardNip17Plaintext -> {
                            // Plain NIP-17 peers never send BitChat DELIVERED ACKs, and oversized payloads
                            // must be refused immediately regardless of relay connectivity.
                            if (!NostrProtocol.fitsStandardNip17Plaintext(content)) {
                                Log.w(TAG, "Dropped oversized plain NIP-17 message id=${messageID.take(8)}…")
                                RouteResult.DROPPED
                            } else if (isNostrReady()) {
                                Log.d(TAG, "Routing plain NIP-17 PM via Nostr to ${conversationID.take(32)}… msg_id=${messageID.take(8)}…")
                                val guard = captureDispatchGuardLocked(
                                    conversationID,
                                    toPeerID,
                                    nostrRoute.target,
                                    nostrRoute.accountPubkeyHex.orEmpty()
                                )
                                effects.add(RouterSideEffect.SendStandardNip17(nostrRoute, content, recipientNickname, messageID, guard))
                                RouteResult.NOSTR
                            } else {
                                Log.d(TAG, "Queued plain NIP-17 PM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                                enqueueLocked(
                                    conversationID,
                                    QueuedMessage(
                                        content = content,
                                        nickname = recipientNickname,
                                        messageID = messageID,
                                        enqueuedAtMs = now,
                                        sendAttempts = 0,
                                        lastAttemptAtMs = 0L,
                                        lastSentViaNostr = false
                                    ),
                                    effects
                                )
                                if (hasMesh && meshTarget != null) {
                                    kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                                }
                                RouteResult.QUEUED
                            }
                        }
                        is NostrRoute.BitChatAcked -> {
                            if (isNostrReady()) {
                                Log.d(TAG, "Routing PM via Nostr to ${conversationID.take(32)}… msg_id=${messageID.take(8)}…")
                                enqueueLocked(
                                    conversationID,
                                    QueuedMessage(
                                        content = content,
                                        nickname = recipientNickname,
                                        messageID = messageID,
                                        enqueuedAtMs = now,
                                        sendAttempts = 1,
                                        lastAttemptAtMs = now,
                                        lastSentViaNostr = true
                                    ),
                                    effects
                                )
                                val guard = captureDispatchGuardLocked(conversationID, toPeerID, nostrRoute.target)
                                effects.add(RouterSideEffect.SendBitChatNostr(content, nostrRoute.target, recipientNickname, messageID, guard))
                                RouteResult.NOSTR
                            } else {
                                Log.d(TAG, "Queued mutual-favorite PM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                                enqueueLocked(
                                    conversationID,
                                    QueuedMessage(
                                        content = content,
                                        nickname = recipientNickname,
                                        messageID = messageID,
                                        enqueuedAtMs = now,
                                        sendAttempts = 0,
                                        lastAttemptAtMs = 0L,
                                        lastSentViaNostr = false
                                    ),
                                    effects
                                )
                                if (hasMesh && meshTarget != null) {
                                    kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                                }
                                RouteResult.QUEUED
                            }
                        }
                        is NostrRoute.AccountBitChat -> {
                            if (isNostrReady()) {
                                Log.d(TAG, "Routing account DM via Nostr to ${nostrRoute.accountPubkeyHex.take(16)}… msg_id=${messageID.take(8)}…")
                                val guard = captureDispatchGuardLocked(conversationID, toPeerID, nostrRoute.accountPubkeyHex)
                                effects.add(RouterSideEffect.SendAccountNostr(content, nostrRoute.accountPubkeyHex, messageID, guard))
                                RouteResult.NOSTR
                            } else {
                                Log.d(TAG, "Queued account DM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                                enqueueLocked(
                                    conversationID,
                                    QueuedMessage(
                                        content = content,
                                        nickname = recipientNickname,
                                        messageID = messageID,
                                        enqueuedAtMs = now,
                                        sendAttempts = 0,
                                        lastAttemptAtMs = 0L,
                                        lastSentViaNostr = false
                                    ),
                                    effects
                                )
                                if (hasMesh && meshTarget != null) {
                                    kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                                }
                                RouteResult.QUEUED
                            }
                        }
                        NostrRoute.None -> {
                            Log.d(TAG, "Queued PM for ${ContactIdentityResolver.redactForLog(conversationID)} (no mesh, no Nostr mapping) msg_id=${messageID.take(8)}…")
                            enqueueLocked(
                                conversationID,
                                QueuedMessage(
                                    content = content,
                                    nickname = recipientNickname,
                                    messageID = messageID,
                                    enqueuedAtMs = now,
                                    sendAttempts = 0,
                                    lastAttemptAtMs = 0L,
                                    lastSentViaNostr = false
                                ),
                                effects
                            )
                            Log.d(TAG, "Initiating noise handshake after queueing PM for ${conversationID.take(16)}…")
                            if (hasMesh && meshTarget != null) {
                                kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                            }
                            RouteResult.QUEUED
                        }
                    }
                }
            }
        }

        val suppressedMessageIDs = executeSideEffects(effects)
        return if (messageID in suppressedMessageIDs) RouteResult.DROPPED else result
    }

    /**
     * Cancels all queued/unacknowledged outbox messages and handshake retry state for [peerID]
     * across all resolved conversation/alias scopes, and records peer-scoped cancellation
     * tombstones when Keystore load is deferred so cancelled messages cannot resurrect on recovery.
     */
    @Synchronized
    fun cancelOutboxFor(peerID: String): Int = cancelOutboxForLocked(peerID)

    private fun cancelOutboxForLocked(peerID: String): Int {
        val scopes = matchingPeerScopes(peerID, resolveNostrPubkey = true)
        if (scopes.isEmpty()) return 0

        // Advance the scoped cancellation revision even when outbox is already empty so any
        // side effects collected before the monitor was released are invalidated before dispatch.
        recordScopeCancellationLocked(scopes)

        if (!initialLoadCompleted || deferredRecoveryActive) {
            pendingPreLoadCancelledScopes.add(scopes)
            if (outboxStore.isLoadDeferred) {
                outboxStore.recordPeerCancellation(scopes)
            }
        } else if (outboxStore.isLoadDeferred) {
            outboxStore.recordPeerCancellation(scopes)
        }

        var removedCount = 0
        for (bucketKey in outbox.keys.toList()) {
            if (!bucketMatchesPeer(bucketKey, scopes)) continue
            val removed = outbox.remove(bucketKey)
            if (removed != null) {
                removedCount += removed.size
            }
            retryState.remove(bucketKey)
        }
        for (retryKey in retryState.keys.toList()) {
            if (bucketMatchesPeer(retryKey, scopes)) {
                retryState.remove(retryKey)
            }
        }

        if (removedCount > 0) {
            persistOutboxLocked()
            val peerLabel = if (ContactIdentityResolver.isGeohashDmConversationId(peerID)) {
                ContactIdentityResolver.redactForLog(peerID)
            } else {
                "${peerID.take(16)}…"
            }
            Log.d(TAG, "Cancelled $removedCount outbox message(s) for $peerLabel")
        } else if (deferredRecoveryActive || outboxStore.isLoadDeferred) {
            outboxWakeup.trySend(Unit)
        }
        return removedCount
    }

    /**
     * Marks a private message as acknowledged (via delivery ACK or read receipt) for [peerID],
     * removing it from the outbox only within that peer's resolved conversation/alias scope.
     */
    @Synchronized
    fun onMessageAcknowledged(messageID: String, peerID: String) {
        if (messageID.isEmpty()) return
        val scopes = matchingPeerScopes(peerID)
        if (scopes.isEmpty()) return

        if (!initialLoadCompleted || deferredRecoveryActive) {
            pendingPreLoadAcks.add(messageID to scopes)
            if (outboxStore.isLoadDeferred) {
                outboxStore.recordAcknowledgment(messageID, scopes)
            }
        } else if (outboxStore.isLoadDeferred) {
            outboxStore.recordAcknowledgment(messageID, scopes)
        }

        var removed = false
        for (bucketKey in outbox.keys.toList()) {
            if (!bucketMatchesPeer(bucketKey, scopes)) continue
            val queue = outbox[bucketKey] ?: continue
            val before = queue.size
            queue.removeAll { it.messageID == messageID }
            if (queue.size != before) {
                removed = true
            }
            if (queue.isEmpty()) {
                outbox.remove(bucketKey, queue)
                retryState.remove(bucketKey)
            }
        }
        if (removed) {
            persistOutboxLocked()
        }
    }

    /**
     * Whether BitChat private messages (including remote media references) reach this contact
     * through Nostr relays. False for geohash DMs and for standard NIP-17 plaintext peers so
     * BitChat-specific `[bitchat-media:v1:...]` envelopes never leak to external Nostr clients.
     */
    fun canReachOverInternet(peerID: String): Boolean {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        if (GeohashConversationRegistry.get(peerID) != null ||
            GeohashConversationRegistry.get(conversationID) != null
        ) {
            return false
        }
        if (isStandardNip17PlaintextPeer(peerID, conversationID)) return false
        return hasNostrRoute(conversationID)
    }

    /** Sends through Nostr even if the mesh is available. Returns false if there is no such route. */
    fun sendOverInternet(
        content: String,
        toPeerID: String,
        recipientNickname: String,
        messageID: String
    ): Boolean {
        if (!canReachOverInternet(toPeerID)) return false
        val nostrTarget = ContactDirectory.resolve(toPeerID).noiseKeyHex ?: toPeerID
        nostr.sendPrivateMessage(content, nostrTarget, recipientNickname, messageID)
        return true
    }

    fun sendReadReceipt(receipt: ReadReceipt, toPeerID: String) {
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        if (sourceGeohash != null) {
            val recipientHex = GeohashConversationRegistry.pubkey(toPeerID) ?: return
            val geoIdentity = runCatching { NostrIdentityBridge.deriveIdentity(sourceGeohash, context) }.getOrNull()
                ?: return
            nostr.sendReadReceiptGeohash(receipt.originalMessageID, recipientHex, geoIdentity)
            return
        }

        val resolution = ContactDirectory.resolve(toPeerID)
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        val nostrTarget = resolution.noiseKeyHex ?: toPeerID
        if (meshTarget != null && isReady(mesh, meshTarget)) {
            Log.d(TAG, "Routing READ via mesh to ${meshTarget.take(8)}… id=${receipt.originalMessageID.take(8)}…")
            mesh.sendReadReceipt(receipt.originalMessageID, meshTarget, mesh.getPeerNicknames()[meshTarget] ?: mesh.myPeerID)
        } else if (!isStandardNip17PlaintextPeer(toPeerID, resolution.conversationID)) {
            Log.d(TAG, "Routing READ via Nostr to ${toPeerID.take(8)}… id=${receipt.originalMessageID.take(8)}…")
            nostr.sendReadReceipt(receipt, nostrTarget)
        }
    }

    fun sendDeliveryAck(messageID: String, toPeerID: String) {
        // Mesh delivery ACKs are sent by the receiver automatically.
        // Only route via Nostr when mesh path isn't available or when this is a geohash DM.
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        if (sourceGeohash != null) {
            val recipientHex = GeohashConversationRegistry.pubkey(toPeerID) ?: return
            val geoIdentity = runCatching { NostrIdentityBridge.deriveIdentity(sourceGeohash, context) }.getOrNull()
                ?: return
            nostr.sendDeliveryAckGeohash(messageID, recipientHex, geoIdentity)
            return
        }
        val resolution = ContactDirectory.resolve(toPeerID)
        if (isStandardNip17PlaintextPeer(toPeerID, resolution.conversationID)) return
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        if (!(meshTarget != null && (mesh.getPeerInfo(meshTarget)?.isConnected == true) && mesh.hasEstablishedSession(meshTarget))) {
            nostr.sendDeliveryAck(messageID, resolution.noiseKeyHex ?: toPeerID)
        }
    }

    fun sendFavoriteNotification(
        toPeerID: String,
        isFavorite: Boolean,
        recipientNpubHint: String? = null,
        customFavoritePayload: String? = null
    ) {
        if (GeohashConversationRegistry.get(toPeerID) != null) return
        val resolution = ContactDirectory.resolve(toPeerID)
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        if (meshTarget != null && mesh.getPeerInfo(meshTarget)?.isConnected == true && mesh.hasEstablishedSession(meshTarget)) {
            val myNpub = try { com.bitchat.android.nostr.NostrIdentityBridge.getCurrentNostrIdentity(context)?.npub } catch (_: Exception) { null }
            val nickname = mesh.getPeerNicknames()[meshTarget] ?: meshTarget
            val content = FriendInviteSupport.meshFavoriteControl(context, mesh, meshTarget, isFavorite, myNpub)
            mesh.sendPrivateMessage(content, meshTarget, nickname, null)
        } else {
            nostr.sendFavoriteNotification(
                to = resolution.noiseKeyHex ?: toPeerID,
                isFavorite = isFavorite,
                customFavoritePayload = customFavoritePayload,
                recipientNpubHint = recipientNpubHint
            )
        }
    }

    // Flush due queued/unacknowledged messages for a specific peerID.
    // All outbox mutations happen under the router monitor, while network/transport and callback
    // side effects run strictly after releasing the monitor to prevent lock-order inversions.
    fun flushOutboxFor(peerID: String) {
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            flushOutboxForLocked(peerID, clock(), effects)
        }
        executeSideEffects(effects)
    }

    private fun flushOutboxForLocked(
        peerID: String,
        nowMs: Long,
        effects: MutableList<RouterSideEffect>
    ) {
        val scopes = matchingPeerScopes(peerID)
        val matchingBuckets = outbox.keys.toList().filter { bucketMatchesPeer(it, scopes) }
        if (matchingBuckets.isEmpty()) return

        val currentMesh = mesh
        var mutated = false
        for (bucketKey in matchingBuckets) {
            if (isPeerBlocked(bucketKey, currentMesh)) {
                cancelOutboxForLocked(bucketKey)
                continue
            }
            if (expireOldEntriesLocked(bucketKey, nowMs, effects)) {
                mutated = true
            }
            val queued = outbox[bucketKey] ?: continue
            if (queued.isEmpty()) continue

            val resolution = ContactDirectory.resolve(bucketKey)
            val meshTarget = resolution.meshPeerID
                ?: bucketKey.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
                ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
            val nostrTarget = resolution.noiseKeyHex ?: bucketKey
            val meshReady = meshTarget != null && isReady(currentMesh, meshTarget)

            if (meshReady && meshTarget != null) {
                val guard = captureDispatchGuardLocked(bucketKey, meshTarget)
                var sentCount = 0
                for (i in queued.indices) {
                    val entry = queued[i]
                    if (!isDueForSend(entry, nowMs, viaNostr = false)) continue
                    queued[i] = entry.copy(
                        sendAttempts = entry.sendAttempts + 1,
                        lastAttemptAtMs = nowMs,
                        lastSentViaNostr = false
                    )
                    effects.add(
                        RouterSideEffect.SendMesh(
                            service = currentMesh,
                            content = entry.content,
                            target = meshTarget,
                            nickname = entry.nickname,
                            messageID = entry.messageID,
                            guard = guard
                        )
                    )
                    sentCount++
                    mutated = true
                }
                if (sentCount > 0) {
                    Log.d(TAG, "Flushed $sentCount outbox message(s) via mesh for ${bucketKey.take(16)}…")
                }
                continue
            }

            if (!isNostrReady()) continue
            val nostrRoute = resolveNostrRoute(bucketKey, resolution.conversationID, nostrTarget)
            when (nostrRoute) {
                NostrRoute.None -> continue
                is NostrRoute.StandardNip17Plaintext -> {
                    val guard = captureDispatchGuardLocked(
                        bucketKey,
                        nostrRoute.target,
                        nostrRoute.accountPubkeyHex.orEmpty()
                    )
                    var sentCount = 0
                    val iterator = queued.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (!NostrProtocol.fitsStandardNip17Plaintext(entry.content)) {
                            Log.w(TAG, "Dropping oversized queued plain NIP-17 PM for ${bucketKey.take(16)}… msg_id=${entry.messageID.take(8)}…")
                            iterator.remove()
                            effects.add(RouterSideEffect.NotifyExpired(entry.messageID, guard))
                            mutated = true
                            continue
                        }
                        if (!isDueForSend(entry, nowMs, viaNostr = true)) continue
                        effects.add(
                            RouterSideEffect.SendStandardNip17(
                                route = nostrRoute,
                                content = entry.content,
                                nickname = entry.nickname,
                                messageID = entry.messageID,
                                guard = guard
                            )
                        )
                        effects.add(RouterSideEffect.NotifySent(entry.messageID, guard))
                        iterator.remove()
                        sentCount++
                        mutated = true
                    }
                    if (queued.isEmpty()) {
                        outbox.remove(bucketKey, queued)
                        retryState.remove(bucketKey)
                    }
                    if (sentCount > 0) {
                        Log.d(TAG, "Flushed $sentCount plain NIP-17 outbox message(s) for ${bucketKey.take(16)}…")
                    }
                }
                is NostrRoute.BitChatAcked -> {
                    val guard = captureDispatchGuardLocked(bucketKey, nostrRoute.target)
                    var sentCount = 0
                    for (i in queued.indices) {
                        val entry = queued[i]
                        if (!isDueForSend(entry, nowMs, viaNostr = true)) continue
                        queued[i] = entry.copy(
                            sendAttempts = entry.sendAttempts + 1,
                            lastAttemptAtMs = nowMs,
                            lastSentViaNostr = true
                        )
                        effects.add(
                            RouterSideEffect.SendBitChatNostr(
                                content = entry.content,
                                target = nostrRoute.target,
                                nickname = entry.nickname,
                                messageID = entry.messageID,
                                guard = guard
                            )
                        )
                        if (!entry.lastSentViaNostr) {
                            effects.add(RouterSideEffect.NotifySent(entry.messageID, guard))
                        }
                        sentCount++
                        mutated = true
                    }
                    if (sentCount > 0) {
                        Log.d(TAG, "Flushed $sentCount outbox message(s) via Nostr for ${bucketKey.take(16)}…")
                    }
                }
                is NostrRoute.AccountBitChat -> {
                    val guard = captureDispatchGuardLocked(bucketKey, nostrRoute.accountPubkeyHex)
                    var sentCount = 0
                    val iterator = queued.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (!isDueForSend(entry, nowMs, viaNostr = true)) continue
                        effects.add(
                            RouterSideEffect.SendAccountNostr(
                                content = entry.content,
                                accountPubkeyHex = nostrRoute.accountPubkeyHex,
                                messageID = entry.messageID,
                                guard = guard
                            )
                        )
                        effects.add(RouterSideEffect.NotifySent(entry.messageID, guard))
                        iterator.remove()
                        sentCount++
                        mutated = true
                    }
                    if (queued.isEmpty()) {
                        outbox.remove(bucketKey, queued)
                        retryState.remove(bucketKey)
                    }
                    if (sentCount > 0) {
                        Log.d(TAG, "Flushed $sentCount account DM outbox message(s) for ${bucketKey.take(16)}…")
                    }
                }
            }
        }
        if (mutated) {
            persistOutboxLocked()
            outboxWakeup.trySend(Unit)
        }
    }

    /**
     * Called when a Nostr DM relay connects. Flushes due queued Nostr DMs immediately rather than
     * waiting for the next scheduler tick.
     */
    fun onNostrConnected() {
        if (!isNostrReady()) return
        val now = clock()
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            outbox.keys.toList().forEach { conversationID ->
                flushOutboxForLocked(conversationID, now, effects)
            }
        }
        executeSideEffects(effects)
    }

    // Flush everything (rarely used)
    fun flushAllOutbox() {
        outbox.keys.toList().forEach { flushOutboxFor(it) }
    }

    @Synchronized
    internal fun pendingMessageCount(): Int = outbox.values.sumOf { it.size }

    private fun handleLoadOp(generation: Long) {
        if (synchronized(this) { generation != persistenceGeneration }) return
        val loaded = outboxStore.load()
        var shouldSave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            if (generation != persistenceGeneration) return
            initialLoadCompleted = true
            when (loaded) {
                is MessageOutboxStore.LoadResult.Data -> {
                    val hadPreLoadInMemory = outbox.isNotEmpty()
                    val acks = pendingPreLoadAcks.toList()
                    val cancelledScopes = pendingPreLoadCancelledScopes.toList()
                    pendingPreLoadAcks.clear()
                    pendingPreLoadCancelledScopes.clear()
                    val changed = mergeDurableEntriesLocked(
                        loaded.entries,
                        clock(),
                        acks,
                        cancelledScopes,
                        effects
                    )
                    if (changed || hadPreLoadInMemory) {
                        stateRevision++
                        nextPersistenceRetryAtMs = 0L
                        shouldSave = true
                    }
                    if (outbox.isNotEmpty()) {
                        outboxWakeup.trySend(Unit)
                    }
                }
                MessageOutboxStore.LoadResult.Empty -> {
                    pendingPreLoadAcks.clear()
                    pendingPreLoadCancelledScopes.clear()
                    if (outbox.isNotEmpty()) {
                        stateRevision++
                        nextPersistenceRetryAtMs = 0L
                        shouldSave = true
                    }
                }
                MessageOutboxStore.LoadResult.Unavailable -> {
                    Log.w(TAG, "Outbox store unavailable at startup; deferring load until Keystore recovers")
                    deferredRecoveryActive = true
                    pendingPreLoadAcks.forEach { (messageID, scopes) ->
                        outboxStore.recordAcknowledgment(messageID, scopes)
                    }
                    pendingPreLoadCancelledScopes.forEach { scopes ->
                        outboxStore.recordPeerCancellation(scopes)
                    }
                    outboxWakeup.trySend(Unit)
                }
            }
        }
        executeSideEffects(effects)
        if (shouldSave) {
            handleSaveOp(generation)
        }
    }

    private fun handleSaveOp(generation: Long) {
        val (snapshot, rev) = synchronized(this) {
            if (generation != persistenceGeneration) return
            snapshotEntriesLocked() to stateRevision
        }
        val wasDeferred = outboxStore.isLoadDeferred
        val result = outboxStore.saveAndReconcile(snapshot)
        var needsResave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            if (generation != persistenceGeneration) return
            if (result.saved) {
                if (rev > persistedRevision) persistedRevision = rev
                persistenceFailureAttempts = 0
                nextPersistenceRetryAtMs = 0L
                if (wasDeferred) {
                    val acks = pendingPreLoadAcks.toList()
                    val cancelledScopes = pendingPreLoadCancelledScopes.toList()
                    pendingPreLoadAcks.clear()
                    pendingPreLoadCancelledScopes.clear()
                    deferredRecoveryActive = false
                    if (mergeDurableEntriesLocked(
                            result.recoveredDurableEntries,
                            clock(),
                            acks,
                            cancelledScopes,
                            effects
                        )
                    ) {
                        stateRevision++
                        needsResave = true
                    }
                    if (outbox.isNotEmpty()) {
                        outboxWakeup.trySend(Unit)
                    }
                }
            } else {
                persistenceFailureAttempts++
                nextPersistenceRetryAtMs = clock() + persistenceRetryBackoffMs(persistenceFailureAttempts)
                outboxWakeup.trySend(Unit)
            }
        }
        executeSideEffects(effects)
        if (needsResave) {
            persistenceOps.trySend(PersistenceOp.Save(generation))
        }
    }

    private fun handleReconcileDeferredOp(generation: Long, nowMs: Long) {
        val (snapshot, rev) = synchronized(this) {
            if (generation != persistenceGeneration) return
            if (!outboxStore.isLoadDeferred) return
            snapshotEntriesLocked() to stateRevision
        }
        val reconciled = outboxStore.saveAndReconcile(snapshot)
        var needsResave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            if (generation != persistenceGeneration) return
            if (reconciled.saved) {
                if (rev > persistedRevision) persistedRevision = rev
                persistenceFailureAttempts = 0
                nextPersistenceRetryAtMs = 0L
                val acks = pendingPreLoadAcks.toList()
                val cancelledScopes = pendingPreLoadCancelledScopes.toList()
                pendingPreLoadAcks.clear()
                pendingPreLoadCancelledScopes.clear()
                deferredRecoveryActive = false
                if (mergeDurableEntriesLocked(
                        reconciled.recoveredDurableEntries,
                        nowMs,
                        acks,
                        cancelledScopes,
                        effects
                    )
                ) {
                    stateRevision++
                    needsResave = true
                }
                if (outbox.isNotEmpty()) {
                    outboxWakeup.trySend(Unit)
                }
            } else {
                persistenceFailureAttempts++
                nextPersistenceRetryAtMs = nowMs + persistenceRetryBackoffMs(persistenceFailureAttempts)
                outboxWakeup.trySend(Unit)
            }
        }
        executeSideEffects(effects)
        if (needsResave) {
            persistenceOps.trySend(PersistenceOp.Save(generation))
        }
    }

    private fun mergeDurableEntriesLocked(
        entries: List<PersistedOutboxEntry>,
        nowMs: Long,
        preLoadAcks: List<Pair<String, Set<String>>>,
        preLoadCancelledScopes: List<Set<String>> = emptyList(),
        effects: MutableList<RouterSideEffect>
    ): Boolean {
        var mutated = false
        for (persisted in entries) {
            val alreadyInMemory = outbox[persisted.conversationID]
                ?.any { it.messageID == persisted.messageID } == true
            if (alreadyInMemory) continue

            if (isPeerBlocked(persisted.conversationID)) {
                mutated = true
                continue
            }
            if (preLoadCancelledScopes.any { scopes ->
                    bucketMatchesPeer(persisted.conversationID, scopes)
                }
            ) {
                mutated = true
                continue
            }
            if (preLoadAcks.any { (ackId, scopes) ->
                    ackId == persisted.messageID && bucketMatchesPeer(persisted.conversationID, scopes)
                }
            ) {
                mutated = true
                continue
            }
            val queued = QueuedMessage(
                content = persisted.content,
                nickname = persisted.nickname,
                messageID = persisted.messageID,
                enqueuedAtMs = persisted.enqueuedAtMs,
                sendAttempts = persisted.sendAttempts,
                lastAttemptAtMs = persisted.lastAttemptAtMs,
                lastSentViaNostr = persisted.lastSentViaNostr
            )
            if (isExpired(queued, nowMs)) {
                Log.w(TAG, "Expiring persisted PM on startup for ${persisted.conversationID.take(16)}… msg_id=${persisted.messageID.take(8)}…")
                effects.add(
                    RouterSideEffect.NotifyExpired(
                        persisted.messageID,
                        captureDispatchGuardLocked(persisted.conversationID)
                    )
                )
                mutated = true
                continue
            }
            val queue = outbox.getOrPut(persisted.conversationID) { mutableListOf() }
            queue.add(queued)
            queue.sortBy { it.enqueuedAtMs }
        }
        if (enforceCapsLocked(effects)) {
            mutated = true
        }
        return mutated
    }

    private fun enqueueLocked(
        conversationID: String,
        entry: QueuedMessage,
        effects: MutableList<RouterSideEffect>
    ) {
        val queue = outbox.getOrPut(conversationID) { mutableListOf() }
        val existingIndex = queue.indexOfFirst { it.messageID == entry.messageID }
        if (existingIndex >= 0) {
            queue[existingIndex] = entry
        } else {
            queue.add(entry)
        }
        enforceCapsLocked(effects)
        persistOutboxLocked()
        outboxWakeup.trySend(Unit)
    }

    private fun enforceCapsLocked(effects: MutableList<RouterSideEffect>): Boolean {
        var evictedAny = false
        for (conversationID in outbox.keys.toList()) {
            val queue = outbox[conversationID] ?: continue
            val guard = if (queue.size > OUTBOX_MAX_PER_PEER) captureDispatchGuardLocked(conversationID) else null
            while (queue.size > OUTBOX_MAX_PER_PEER) {
                val evicted = queue.removeAt(0)
                Log.w(TAG, "Outbox full for ${conversationID.take(16)}…; evicting oldest msg_id=${evicted.messageID.take(8)}…")
                effects.add(RouterSideEffect.NotifyExpired(evicted.messageID, guard!!))
                evictedAny = true
            }
            if (queue.isEmpty()) {
                outbox.remove(conversationID, queue)
                retryState.remove(conversationID)
            }
        }

        var total = outbox.values.sumOf { it.size }
        while (total > OUTBOX_MAX_TOTAL) {
            var oldestConv: String? = null
            var oldestEntry: QueuedMessage? = null
            for ((conv, queue) in outbox) {
                val candidate = queue.firstOrNull() ?: continue
                val current = oldestEntry
                if (current == null ||
                    candidate.enqueuedAtMs < current.enqueuedAtMs ||
                    (candidate.enqueuedAtMs == current.enqueuedAtMs && conv < (oldestConv ?: ""))
                ) {
                    oldestConv = conv
                    oldestEntry = candidate
                }
            }
            val targetConv = oldestConv ?: break
            val targetQueue = outbox[targetConv] ?: break
            val evicted = targetQueue.removeAt(0)
            if (targetQueue.isEmpty()) {
                outbox.remove(targetConv, targetQueue)
                retryState.remove(targetConv)
            }
            total--
            evictedAny = true
            Log.w(TAG, "Global outbox cap ($OUTBOX_MAX_TOTAL) reached; evicting oldest msg_id=${evicted.messageID.take(8)}…")
            effects.add(
                RouterSideEffect.NotifyExpired(
                    evicted.messageID,
                    captureDispatchGuardLocked(targetConv)
                )
            )
        }
        return evictedAny
    }

    private fun persistOutboxLocked() {
        stateRevision++
        nextPersistenceRetryAtMs = 0L
        persistenceOps.trySend(PersistenceOp.Save(persistenceGeneration))
    }

    private fun hasUnsavedChangesLocked(): Boolean = stateRevision > persistedRevision

    private fun hasSchedulerWork(): Boolean = synchronized(this) {
        outbox.isNotEmpty() || outboxStore.isLoadDeferred || hasUnsavedChangesLocked()
    }

    private fun persistenceRetryBackoffMs(attempts: Int): Long {
        val index = (attempts - 1).coerceIn(0, HANDSHAKE_RETRY_BACKOFF_MS.lastIndex)
        return HANDSHAKE_RETRY_BACKOFF_MS[index]
    }

    private fun snapshotEntriesLocked(): List<PersistedOutboxEntry> {
        val list = ArrayList<PersistedOutboxEntry>()
        for ((conversationID, queue) in outbox) {
            for (entry in queue) {
                list.add(
                    PersistedOutboxEntry(
                        conversationID = conversationID,
                        content = entry.content,
                        nickname = entry.nickname,
                        messageID = entry.messageID,
                        enqueuedAtMs = entry.enqueuedAtMs,
                        sendAttempts = entry.sendAttempts,
                        lastAttemptAtMs = entry.lastAttemptAtMs,
                        lastSentViaNostr = entry.lastSentViaNostr
                    )
                )
            }
        }
        return list
    }

    private fun captureDispatchGuardLocked(
        conversationID: String,
        vararg extraIds: String
    ): DispatchGuard {
        val scopes = linkedSetOf<String>()
        val blockCheckIds = linkedSetOf<String>()
        if (conversationID.isNotBlank()) {
            scopes.addAll(matchingPeerScopes(conversationID))
            blockCheckIds.add(conversationID)
        }
        for (extra in extraIds) {
            if (extra.isNotBlank()) {
                scopes.addAll(matchingPeerScopes(extra))
                blockCheckIds.add(extra)
            }
        }
        return DispatchGuard(
            persistenceGeneration = persistenceGeneration,
            cancellationRevision = cancellationRevision,
            conversationID = conversationID,
            scopes = scopes,
            blockCheckIds = blockCheckIds
        )
    }

    private fun recordScopeCancellationLocked(scopes: Set<String>) {
        val rev = ++cancellationRevision
        cancelledScopeRevisions.addLast(rev to scopes)
        while (cancelledScopeRevisions.size > MAX_CANCELLED_SCOPE_REVISIONS) {
            val (oldestRev, _) = cancelledScopeRevisions.removeFirst()
            if (oldestRev > evictedCancellationRevision) {
                evictedCancellationRevision = oldestRev
            }
        }
    }

    private fun isDispatchCancelledLocked(guard: DispatchGuard): Boolean {
        if (guard.persistenceGeneration != persistenceGeneration) return true
        if (guard.cancellationRevision < evictedCancellationRevision) return true
        for ((rev, cancelledScopes) in cancelledScopeRevisions) {
            if (rev <= guard.cancellationRevision) continue
            if (cancelledScopes.any { it in guard.scopes } ||
                (guard.conversationID.isNotEmpty() && bucketMatchesPeer(guard.conversationID, cancelledScopes))
            ) {
                return true
            }
        }
        return false
    }

    private fun shouldDispatchSendEffect(
        guard: DispatchGuard,
        requiredQueuedMessageID: String? = null
    ): Boolean {
        val (cancelledOrAbsent, currentMesh) = synchronized(this) {
            val cancelled = isDispatchCancelledLocked(guard)
            val missingFromOutbox = requiredQueuedMessageID != null &&
                outbox[guard.conversationID]?.none { it.messageID == requiredQueuedMessageID } != false
            (cancelled || missingFromOutbox) to mesh
        }
        if (cancelledOrAbsent) return false
        return guard.blockCheckIds.none { isPeerBlocked(it, currentMesh) }
    }

    private fun executeSideEffects(effects: List<RouterSideEffect>): Set<String> {
        if (effects.isEmpty()) return emptySet()
        val suppressedMessageIDs = HashSet<String>()
        for (effect in effects) {
            when (effect) {
                is RouterSideEffect.SendGeohashNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendPrivateMessageGeohash(
                        effect.content,
                        effect.recipientHex,
                        effect.messageID,
                        effect.sourceGeohash
                    )
                }
                is RouterSideEffect.SendMesh -> {
                    if (!shouldDispatchSendEffect(effect.guard, requiredQueuedMessageID = effect.messageID)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    effect.service.sendPrivateMessage(
                        effect.content,
                        effect.target,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendStandardNip17 -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    sendStandardNip17Once(
                        effect.route,
                        effect.content,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendBitChatNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard, requiredQueuedMessageID = effect.messageID)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendPrivateMessage(
                        effect.content,
                        effect.target,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendAccountNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendAccountDirectMessage(
                        effect.content,
                        effect.accountPubkeyHex,
                        effect.messageID
                    )
                }
                is RouterSideEffect.KickHandshake -> {
                    if (!shouldDispatchSendEffect(effect.guard)) continue
                    try {
                        effect.service.initiateNoiseHandshake(effect.meshTarget)
                    } catch (_: Exception) { }
                }
                is RouterSideEffect.NotifySent -> {
                    if (effect.messageID in suppressedMessageIDs ||
                        synchronized(this) { isDispatchCancelledLocked(effect.guard) }
                    ) {
                        continue
                    }
                    notifySent(effect.messageID)
                }
                is RouterSideEffect.NotifyExpired -> {
                    if (synchronized(this) { isDispatchCancelledLocked(effect.guard) }) continue
                    notifyExpired(effect.messageID)
                }
            }
        }
        return suppressedMessageIDs
    }

    private fun notifySent(messageID: String) {
        try {
            AppStateStore.updatePrivateMessageStatus(
                messageID,
                DeliveryStatus.Sent
            )
        } catch (_: Exception) { }
    }

    private fun notifyExpired(messageID: String) {
        try {
            AppStateStore.updatePrivateMessageStatus(
                messageID,
                DeliveryStatus.Failed(EXPIRED_FAILURE_REASON)
            )
        } catch (_: Exception) { }
        try {
            onMessageExpired?.invoke(messageID)
        } catch (_: Exception) { }
    }

    private fun retryBackoffMs(sendAttempts: Int, useNostrBackoff: Boolean): Long {
        if (sendAttempts <= 0) return 0L
        val schedule = if (useNostrBackoff) NOSTR_OUTBOX_RETRY_BACKOFF_MS else OUTBOX_RETRY_BACKOFF_MS
        val index = (sendAttempts - 1).coerceIn(0, schedule.lastIndex)
        return schedule[index]
    }

    private fun isDueForSend(entry: QueuedMessage, nowMs: Long, viaNostr: Boolean): Boolean {
        if (entry.sendAttempts == 0) return true
        if (entry.sendAttempts >= OUTBOX_MAX_SEND_ATTEMPTS) return false
        val useNostrBackoff = viaNostr && entry.lastSentViaNostr
        return nowMs - entry.lastAttemptAtMs >= retryBackoffMs(entry.sendAttempts, useNostrBackoff)
    }

    private fun isExpired(entry: QueuedMessage, nowMs: Long): Boolean {
        if (nowMs - entry.enqueuedAtMs > OUTBOX_MESSAGE_TTL_MS) return true
        // Direct mesh retries expire after exhausting attempts + final ACK window; store-and-forward
        // Nostr messages remain eligible for late recipient ACKs until the full 24h outbox TTL.
        if (!entry.lastSentViaNostr &&
            entry.sendAttempts >= OUTBOX_MAX_SEND_ATTEMPTS &&
            nowMs - entry.lastAttemptAtMs >= retryBackoffMs(entry.sendAttempts, useNostrBackoff = false)
        ) {
            return true
        }
        return false
    }

    private fun matchingPeerScopes(
        peerID: String,
        resolveNostrPubkey: Boolean = false
    ): Set<String> {
        val scopes = linkedSetOf<String>()
        val trimmed = peerID.trim()
        if (trimmed.isNotEmpty()) scopes.add(trimmed.lowercase())
        if (trimmed.isNotEmpty() && GeohashConversationRegistry.get(trimmed) != null) {
            runCatching {
                val canonical = ContactDirectory.canonicalConversationId(trimmed)
                if (canonical.isNotEmpty()) scopes.add(canonical.lowercase())
            }
            return scopes
        }
        runCatching {
            val canonical = ContactDirectory.canonicalConversationId(trimmed)
            if (canonical.isNotEmpty()) scopes.add(canonical.lowercase())
            ContactDirectory.aliasesForConversation(trimmed).forEach {
                if (it.isNotBlank()) scopes.add(it.lowercase())
            }
            ContactDirectory.aliasesForConversation(canonical).forEach {
                if (it.isNotBlank()) scopes.add(it.lowercase())
            }
        }
        runCatching {
            mesh.getPeerInfo(trimmed)?.noisePublicKey?.let { key ->
                scopes.add(ContactIdentityResolver.noiseKeyHex(key).lowercase())
                scopes.add(ContactIdentityResolver.contactConversationIdForNoiseKey(key).lowercase())
                scopes.add(ContactIdentityResolver.peerIdForNoiseKey(key).lowercase())
            }
        }
        runCatching {
            AccountNostrConversations.pubkeyHex(trimmed, trimmed)
                ?.takeIf { it.isNotBlank() }
                ?.let { scopes.add(it.lowercase()) }
            resolveFavoriteNostrPubkey(trimmed)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?.takeIf { it.isNotBlank() }
                ?.let { scopes.add(it.lowercase()) }
            if (resolveNostrPubkey) {
                ContactIdentityResolver.nostrPubkeyHex(trimmed)?.let { pubHex ->
                    runCatching {
                        com.bitchat.android.favorites.FavoritesPersistenceService.shared.findNoiseKey(pubHex)
                    }.getOrNull()?.let { noiseKey ->
                        scopes.add(ContactIdentityResolver.noiseKeyHex(noiseKey).lowercase())
                        scopes.add(ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey).lowercase())
                        scopes.add(ContactIdentityResolver.peerIdForNoiseKey(noiseKey).lowercase())
                    }
                    scopes.addAll(AccountNostrConversations.accountAliasesForPubkey(pubHex))
                }
            }
        }
        // Derive deterministic 16-hex mesh peer IDs for offline contact_<fp> and 64-hex noise key
        // scopes so cancellations and deferred tombstones match 16-hex mesh buckets.
        val derived = mutableListOf<String>()
        for (scope in scopes) {
            ContactIdentityResolver.fingerprintFromContactConversationId(scope)?.let { fp ->
                if (fp.length >= 16) derived.add(fp.take(16))
            }
            if (ContactIdentityResolver.isNoiseKeyHex(scope)) {
                ContactIdentityResolver.peerIdForNoiseKeyHex(scope)?.let { derived.add(it.lowercase()) }
            }
        }
        scopes.addAll(derived)
        return scopes
    }

    private fun bucketMatchesPeer(bucketKey: String, peerScopes: Set<String>): Boolean {
        val normalized = bucketKey.trim().lowercase()
        if (normalized in peerScopes) return true
        ContactIdentityResolver.fingerprintFromContactConversationId(normalized)?.take(16)?.let {
            if (it in peerScopes) return true
        }
        val canonicalBucket = runCatching {
            ContactDirectory.canonicalConversationId(bucketKey).trim().lowercase()
        }.getOrNull()
        if (canonicalBucket != null) {
            if (canonicalBucket in peerScopes) return true
            ContactIdentityResolver.fingerprintFromContactConversationId(canonicalBucket)?.take(16)?.let {
                if (it in peerScopes) return true
            }
        }
        return false
    }

    /**
     * Schedule a Noise handshake initiation for a conversation with queued messages, applying
     * exponential backoff between attempts. [immediate] resets the backoff (peer just
     * appeared or a new message was queued). Kicks are suppressed while a previous
     * attempt is still inside its backoff window, so alias duplicates and frequent
     * peer-list updates cannot spam handshakes.
     */
    private fun kickHandshakeLocked(
        conversationID: String,
        meshTarget: String,
        service: MeshService,
        immediate: Boolean,
        nowMs: Long = clock(),
        effects: MutableList<RouterSideEffect>
    ) {
        val current = retryState[conversationID]
        if (current != null && nowMs < current.nextHandshakeAttemptAtMs) return
        val attempts = if (immediate) 0 else (current?.handshakeAttempts ?: 0)
        val backoff = HANDSHAKE_RETRY_BACKOFF_MS[attempts.coerceAtMost(HANDSHAKE_RETRY_BACKOFF_MS.size - 1)]
        retryState[conversationID] = ConversationRetry(
            handshakeAttempts = attempts + 1,
            nextHandshakeAttemptAtMs = nowMs + backoff
        )
        effects.add(
            RouterSideEffect.KickHandshake(
                service = service,
                meshTarget = meshTarget,
                guard = captureDispatchGuardLocked(conversationID, meshTarget)
            )
        )
        Log.d(TAG, "Handshake attempt ${attempts + 1} for ${conversationID.take(16)}…, next retry in ${backoff}ms")
    }

    @Synchronized
    private fun startOutboxScheduler() {
        if (disableSchedulerForTesting) return
        if (schedulerJob?.isActive != true) {
            schedulerJob = schedulerScope.launch {
                while (isActive) {
                    if (!hasSchedulerWork()) {
                        // Suspend with zero CPU wakeups until a message or dirty save is queued.
                        outboxWakeup.receive()
                        continue
                    }
                    withTimeoutOrNull(OUTBOX_TICK_MS) { outboxWakeup.receive() }
                    if (!hasSchedulerWork()) continue
                    try { tickOutbox() } catch (e: Exception) {
                        Log.w(TAG, "Outbox scheduler tick failed: ${e.message}")
                    }
                }
            }
        }
        startNostrRelayObserver()
    }

    @Synchronized
    private fun startNostrRelayObserver() {
        if (relayObserverJob?.isActive == true) return
        val connectedFlow = runCatching { nostrRelayConnectedFlowProvider(context) }.getOrNull() ?: return
        relayObserverJob = schedulerScope.launch {
            var wasConnected = false
            connectedFlow.distinctUntilChanged().collect { connected ->
                if (connected && !wasConnected) {
                    try {
                        onNostrConnected()
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to flush outbox on Nostr reconnect: ${e.message}")
                    }
                }
                wasConnected = connected
            }
        }
    }

    /**
     * Stop retrying while the mesh transports are down. Persistent network work must
     * follow the MeshForegroundService lifecycle; getInstance restarts the scheduler
     * and rebinds the mesh reference when the service comes back.
     */
    @Synchronized
    fun stopOutboxScheduler() {
        schedulerJob?.cancel()
        schedulerJob = null
        relayObserverJob?.cancel()
        relayObserverJob = null
    }

    internal val isSchedulerRunning: Boolean get() = schedulerJob?.isActive == true

    /**
     * One scheduler pass over the outbox: reconcile deferred load if needed, expire old or
     * exhausted entries, flush what is due, and re-initiate handshakes (with backoff) for
     * peers that are connected but have no established session yet.
     */
    internal fun tickOutbox(nowMs: Long = clock()) {
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(this) {
            if (outboxStore.isLoadDeferred) {
                if (nowMs >= nextPersistenceRetryAtMs) {
                    nextPersistenceRetryAtMs = nowMs + persistenceRetryBackoffMs(persistenceFailureAttempts + 1)
                    persistenceOps.trySend(PersistenceOp.ReconcileDeferred(persistenceGeneration, nowMs))
                }
            } else if (hasUnsavedChangesLocked() && nowMs >= nextPersistenceRetryAtMs) {
                nextPersistenceRetryAtMs = nowMs + persistenceRetryBackoffMs(persistenceFailureAttempts + 1)
                persistenceOps.trySend(PersistenceOp.Save(persistenceGeneration))
            }

            val currentMesh = mesh
            var anyExpired = false
            outbox.keys.toList().forEach { conversationID ->
                if (isPeerBlocked(conversationID, currentMesh)) {
                    cancelOutboxForLocked(conversationID)
                    return@forEach
                }
                if (expireOldEntriesLocked(conversationID, nowMs, effects)) {
                    anyExpired = true
                }
                val queued = outbox[conversationID] ?: return@forEach
                if (queued.isEmpty()) return@forEach

                val resolution = ContactDirectory.resolve(conversationID)
                val meshTarget = resolution.meshPeerID
                    ?: conversationID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
                val nostrTarget = resolution.noiseKeyHex ?: conversationID

                if (meshTarget != null && isReady(currentMesh, meshTarget)) {
                    if (queued.any { isDueForSend(it, nowMs, viaNostr = false) }) {
                        flushOutboxForLocked(conversationID, nowMs, effects)
                    }
                    return@forEach
                }
                val nostrRoute = resolveNostrRoute(conversationID, resolution.conversationID, nostrTarget)
                if (nostrRoute != NostrRoute.None && isNostrReady()) {
                    val hasWork = when (nostrRoute) {
                        is NostrRoute.StandardNip17Plaintext -> queued.any {
                            !NostrProtocol.fitsStandardNip17Plaintext(it.content) ||
                                isDueForSend(it, nowMs, viaNostr = true)
                        }
                        else -> queued.any { isDueForSend(it, nowMs, viaNostr = true) }
                    }
                    if (hasWork) {
                        flushOutboxForLocked(conversationID, nowMs, effects)
                        return@forEach
                    }
                }
                // Peer visible but no session: retry the handshake with backoff.
                if (meshTarget != null && isConnected(currentMesh, meshTarget) &&
                    queued.any { isDueForSend(it, nowMs, viaNostr = false) }
                ) {
                    kickHandshakeLocked(
                        conversationID = conversationID,
                        meshTarget = meshTarget,
                        service = currentMesh,
                        immediate = false,
                        nowMs = nowMs,
                        effects = effects
                    )
                }
            }
            if (anyExpired) {
                persistOutboxLocked()
            }
        }
        executeSideEffects(effects)
    }

    private fun expireOldEntriesLocked(
        conversationID: String,
        nowMs: Long,
        effects: MutableList<RouterSideEffect>
    ): Boolean {
        val queued = outbox[conversationID] ?: return false
        var expiredAny = false
        val guard = captureDispatchGuardLocked(conversationID)
        val iterator = queued.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (isExpired(entry, nowMs)) {
                Log.w(TAG, "Expiring queued PM for ${conversationID.take(16)}… msg_id=${entry.messageID.take(8)}…")
                iterator.remove()
                effects.add(RouterSideEffect.NotifyExpired(entry.messageID, guard))
                expiredAny = true
            }
        }
        if (queued.isEmpty()) {
            outbox.remove(conversationID, queued)
            retryState.remove(conversationID)
        }
        return expiredAny
    }

    private fun resolveAccountDmPubkey(conversationID: String, rawPeerID: String): String? =
        AccountNostrConversations.pubkeyHex(rawPeerID, conversationID)

    private fun isStandardNip17PlaintextPeer(peerID: String, conversationID: String): Boolean {
        if (AccountNostrConversations.isStandardNip17Plaintext(peerID, conversationID)) return true
        val favPubkeyHex = resolveFavoriteNostrPubkey(peerID)
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: resolveFavoriteNostrPubkey(conversationID)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return false
        return NostrPeerInteropStore.shared.mode(favPubkeyHex) == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT
    }

    private fun resolveNostrRoute(
        rawPeerID: String,
        conversationID: String,
        nostrTarget: String
    ): NostrRoute {
        val hasFavoriteRoute = hasNostrRoute(nostrTarget)
        val accountPubkey = resolveAccountDmPubkey(conversationID, rawPeerID)
        val isPlainNip17 = isStandardNip17PlaintextPeer(rawPeerID, conversationID)
        return when {
            isPlainNip17 && hasFavoriteRoute -> NostrRoute.StandardNip17Plaintext(
                target = nostrTarget,
                accountPubkeyHex = accountPubkey,
                useFavoriteTransport = true
            )
            isPlainNip17 && accountPubkey != null -> NostrRoute.StandardNip17Plaintext(
                target = nostrTarget,
                accountPubkeyHex = accountPubkey,
                useFavoriteTransport = false
            )
            hasFavoriteRoute -> NostrRoute.BitChatAcked(target = nostrTarget)
            accountPubkey != null -> NostrRoute.AccountBitChat(accountPubkeyHex = accountPubkey)
            else -> NostrRoute.None
        }
    }

    private fun sendStandardNip17Once(
        route: NostrRoute.StandardNip17Plaintext,
        content: String,
        recipientNickname: String,
        messageID: String
    ) {
        if (route.useFavoriteTransport) {
            nostr.sendPrivateMessage(content, route.target, recipientNickname, messageID)
        } else {
            val pubkeyHex = route.accountPubkeyHex ?: return
            nostr.sendAccountDirectMessage(content, pubkeyHex, messageID)
        }
    }

    private fun hasNostrRoute(peerID: String): Boolean =
        resolveFavoriteNostrPubkey(peerID) != null

    private fun resolveFavoriteNostrPubkey(peerID: String): String? {
        return try {
            val resolution = ContactDirectory.resolve(peerID)
            if (resolution.isMutualFavorite && resolution.nostrPubkey != null) {
                return resolution.nostrPubkey
            }
            val target = resolution.noiseKeyHex ?: peerID
            if (ContactIdentityResolver.isNoiseKeyHex(target)) {
                val noiseKey = ContactIdentityResolver.bytesFromHex(target) ?: return null
                val fav = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
                fav?.takeIf { it.isMutual }?.peerNostrPublicKey
            } else if (ContactIdentityResolver.isMeshPeerId(target)) {
                val fav = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(target)
                fav?.takeIf { it.isMutual }?.peerNostrPublicKey
            } else {
                null
            }
        } catch (_: Exception) { null }
    }

    private fun isNostrReady(): Boolean = runCatching {
        nostrReadyProvider(context)
    }.getOrDefault(false)

    private fun isPeerBlocked(peerID: String, currentMesh: MeshService = mesh): Boolean = runCatching {
        blockedPeerChecker(context, peerID, currentMesh)
    }.getOrDefault(false)

    private fun isConnected(service: MeshService, peerID: String): Boolean {
        return try {
            service.getPeerInfo(peerID)?.isConnected == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isReady(service: MeshService, peerID: String): Boolean {
        return try {
            service.getPeerInfo(peerID)?.isConnected == true &&
                service.hasEstablishedSession(peerID)
        } catch (_: Exception) {
            false
        }
    }

    // Called when mesh peer list changes; attempt to flush any matching outbox entries
    fun onPeersUpdated(peers: List<String>) {
        val effects = mutableListOf<RouterSideEffect>()
        val now = clock()
        synchronized(this) {
            val currentMesh = mesh
            peers.forEach { pid ->
                kickHandshakeIfPendingLocked(pid, now, currentMesh, effects)
                flushOutboxForLocked(pid, now, effects)
                val noiseHex = try {
                    currentMesh.getPeerInfo(pid)?.noisePublicKey?.let { ContactIdentityResolver.noiseKeyHex(it) }
                } catch (_: Exception) { null }
                noiseHex?.let {
                    kickHandshakeIfPendingLocked(it, now, currentMesh, effects)
                    flushOutboxForLocked(it, now, effects)
                }
            }
        }
        executeSideEffects(effects)
    }

    // Called when a Noise session becomes established; flush both the mesh peerID and its noiseHex alias
    fun onSessionEstablished(peerID: String) {
        val effects = mutableListOf<RouterSideEffect>()
        val now = clock()
        synchronized(this) {
            val currentMesh = mesh
            resetRetry(peerID)
            flushOutboxForLocked(peerID, now, effects)
            val noiseHex = try {
                currentMesh.getPeerInfo(peerID)?.noisePublicKey?.let { ContactIdentityResolver.noiseKeyHex(it) }
            } catch (_: Exception) { null }
            noiseHex?.let {
                resetRetry(it)
                flushOutboxForLocked(it, now, effects)
            }
        }
        executeSideEffects(effects)
    }

    /** Reset handshake backoff for a conversation whose session just came up. */
    private fun resetRetry(peerID: String) {
        retryState.remove(ContactDirectory.canonicalConversationId(peerID))
        retryState.remove(peerID)
    }

    /**
     * A peer (re)appeared: if we still owe them due queued messages and there is no working
     * session yet, restart the handshake immediately instead of waiting for the backoff.
     */
    private fun kickHandshakeIfPendingLocked(
        peerID: String,
        nowMs: Long,
        currentMesh: MeshService,
        effects: MutableList<RouterSideEffect>
    ) {
        if (isPeerBlocked(peerID, currentMesh)) {
            cancelOutboxForLocked(peerID)
            return
        }
        val scopes = matchingPeerScopes(peerID)
        val matchingBuckets = outbox.keys.toList().filter { bucketMatchesPeer(it, scopes) }
        if (matchingBuckets.isEmpty()) return
        val hasDue = matchingBuckets.any { key ->
            outbox[key]?.any { isDueForSend(it, nowMs, viaNostr = false) } == true
        }
        if (!hasDue) return
        val conversationID = matchingBuckets.first()
        val resolution = ContactDirectory.resolve(conversationID)
        val meshTarget = resolution.meshPeerID
            ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
            ?: return
        if (isReady(currentMesh, meshTarget)) return
        if (!isConnected(currentMesh, meshTarget)) return
        Log.d(TAG, "Peer ${meshTarget.take(8)}… reappeared with pending PM(s); re-initiating handshake")
        kickHandshakeLocked(
            conversationID = conversationID,
            meshTarget = meshTarget,
            service = currentMesh,
            immediate = true,
            nowMs = nowMs,
            effects = effects
        )
    }
}
