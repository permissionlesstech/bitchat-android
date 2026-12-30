package com.bitchat.android.services.routing

import android.content.Context
import android.util.Log
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.dm.NostrTransport
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.services.BlockedPeerChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * Routes messages between local mesh transports and Nostr, matching iOS behavior,
 * backed by a Keystore-sealed persistent DM outbox that survives process death.
 *
 * The parts it is made of share one monitor, this object, which guards the outbox. Nothing is sent
 * and no listener is called while it is held.
 */
class MessageRouter private constructor(
    context: Context,
    @Volatile private var mesh: MeshService,
    private val nostr: NostrTransport,
    outboxStore: MessageOutboxStore
) {
    enum class RouteResult {
        MESH,
        NOSTR,
        QUEUED,
        DROPPED
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    companion object {
        private const val TAG = "MessageRouter"
        internal const val EXPIRED_FAILURE_REASON = "Message expired before delivery"

        @Volatile private var INSTANCE: MessageRouter? = null
        internal var disableSchedulerForTesting = false
        internal var outboxStoreFactory: (Context) -> MessageOutboxStore = { MessageOutboxStore(it) }
        internal var nostrTransportFactory: (Context) -> NostrTransport = { NostrTransport.getInstance(it) }
        internal var nostrReadyProvider: (Context) -> Boolean = ::defaultIsNostrReady
        internal var nostrRelayConnectedFlowProvider: (Context) -> Flow<Boolean>? = ::defaultNostrRelayConnectedFlow
        internal var blockedPeerChecker: (Context, String, MeshService) -> Boolean = BlockedPeerChecker::isPeerBlocked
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
            previous?.scheduler?.cancelForTesting()
            previous?.persistence?.cancelForTesting()
            INSTANCE = null
            outboxStoreFactory = { MessageOutboxStore(it) }
            nostrTransportFactory = { NostrTransport.getInstance(it) }
            nostrReadyProvider = ::defaultIsNostrReady
            nostrRelayConnectedFlowProvider = ::defaultNostrRelayConnectedFlow
            blockedPeerChecker = BlockedPeerChecker::isPeerBlocked
            defaultClock = { System.currentTimeMillis() }
            persistenceDispatcherFactory = { Dispatchers.IO.limitedParallelism(1) }
        }
    }

    // Injectable clock for tests
    internal var clock: () -> Long = defaultClock

    // Called with the messageID of queued messages that expired or were evicted
    @Volatile
    var onMessageExpired: ((String) -> Unit)? = null

    private val currentMesh: () -> MeshService = { mesh }
    private val currentTimeMs: () -> Long = { clock() }
    private val reachability = PeerReachability(
        nostrReadyProvider = { nostrReadyProvider(context) },
        blockedPeerChecker = { peerID, mesh -> blockedPeerChecker(context, peerID, mesh) }
    )
    private val scopeResolver = PeerScopeResolver(currentMesh)
    private val cancellations = DispatchCancellations(scopeResolver)
    private val handshakes = HandshakeRetries(cancellations)
    private val queue = OutboxQueue(scopeResolver, reachability, cancellations, handshakes, currentMesh)
    private val effectExecutor = RouterEffectExecutor(
        monitor = this,
        queue = queue,
        cancellations = cancellations,
        reachability = reachability,
        nostr = nostr,
        currentMesh = currentMesh,
        messageExpiredListener = { onMessageExpired }
    )
    private val outboxWakeup = Channel<Unit>(Channel.CONFLATED)
    private val persistence = OutboxPersistence(
        monitor = this,
        outboxStore = outboxStore,
        queue = queue,
        cancellations = cancellations,
        effectExecutor = effectExecutor,
        outboxWakeup = outboxWakeup,
        clock = currentTimeMs,
        persistenceDispatcher = persistenceDispatcherFactory()
    )
    private val outbox = MessageOutbox(queue, scopeResolver, cancellations, persistence, outboxWakeup)
    private val flusher = OutboxFlusher(
        monitor = this,
        outbox = outbox,
        queue = queue,
        handshakes = handshakes,
        persistence = persistence,
        effectExecutor = effectExecutor,
        scopeResolver = scopeResolver,
        cancellations = cancellations,
        reachability = reachability,
        outboxWakeup = outboxWakeup,
        currentMesh = currentMesh,
        clock = currentTimeMs
    )
    private val planner = PrivateMessageRoutePlanner(
        outbox = outbox,
        handshakes = handshakes,
        cancellations = cancellations,
        reachability = reachability,
        currentMesh = currentMesh,
        clock = currentTimeMs
    )
    private val unqueuedSender = UnqueuedSender(context, nostr, reachability, currentMesh)
    private val scheduler = OutboxScheduler(
        outboxWakeup = outboxWakeup,
        hasSchedulerWork = ::hasSchedulerWork,
        tickOutbox = { tickOutbox() },
        nostrRelayConnectedFlow = { nostrRelayConnectedFlowProvider(context) },
        onNostrConnected = ::onNostrConnected
    )

    // Listener for favorites changes to flush outbox when npub mapping appears/changes
    private val favoriteListener = object : com.bitchat.android.favorites.FavoritesChangeListener {
        override fun onFavoriteChanged(noiseKeyHex: String) {
            flushOutboxFor(noiseKeyHex)
            ContactIdentityResolver.peerIdForNoiseKeyHex(noiseKeyHex)?.let { flushOutboxFor(it) }
        }
    }

    init {
        persistence.start()
        startOutboxScheduler()
    }

    fun clearAll() {
        forgetOutbox()
        persistence.requestWipe()
        Log.d(TAG, "Cleared all MessageRouter outbox messages and retry state")
    }

    internal fun clearAllAndWipe(): Boolean {
        stopOutboxScheduler()
        forgetOutbox()
        nostr.clearForPanic()
        return persistence.wipeBlocking()
    }

    @Synchronized
    private fun forgetOutbox() {
        cancellations.invalidateAllLocked()
        persistence.resetLocked()
        queue.clearLocked()
    }

    /** Suspends until all previously queued persistence operations have finished on the I/O worker. */
    suspend fun awaitPersistenceIdle() = persistence.awaitPersistenceIdle()

    /** Waits until all previously queued persistence operations have finished on the I/O worker. */
    internal fun flushPersistenceForTesting() {
        runBlocking { awaitPersistenceIdle() }
    }

    fun sendPrivate(content: String, toPeerID: String, recipientNickname: String, messageID: String): RouteResult {
        val effects = mutableListOf<RouterSideEffect>()
        val result: RouteResult = synchronized(this) {
            planner.planLocked(content, toPeerID, recipientNickname, messageID, effects)
        }

        val suppressedMessageIDs = effectExecutor.executeSideEffects(effects)
        return if (messageID in suppressedMessageIDs) RouteResult.DROPPED else result
    }

    /**
     * Cancels all queued/unacknowledged outbox messages and handshake retry state for [peerID]
     * across all resolved conversation/alias scopes, and records peer-scoped cancellation
     * tombstones when Keystore load is deferred so cancelled messages cannot resurrect on recovery.
     */
    @Synchronized
    fun cancelOutboxFor(peerID: String): Int = outbox.cancelOutboxForLocked(peerID)

    /**
     * Marks a private message as acknowledged (via delivery ACK or read receipt) for [peerID],
     * removing it from the outbox only within that peer's resolved conversation/alias scope.
     */
    @Synchronized
    fun onMessageAcknowledged(messageID: String, peerID: String) {
        outbox.acknowledgeLocked(messageID, peerID)
    }

    /**
     * Whether BitChat private messages (including remote media references) reach this contact
     * through Nostr relays. False for geohash DMs and for standard NIP-17 plaintext peers so
     * BitChat-specific `[bitchat-media:v1:...]` envelopes never leak to external Nostr clients.
     */
    fun canReachOverInternet(peerID: String): Boolean = unqueuedSender.canReachOverInternet(peerID)

    /** Sends through Nostr even if the mesh is available. Returns false if there is no such route. */
    fun sendOverInternet(
        content: String,
        toPeerID: String,
        recipientNickname: String,
        messageID: String
    ): Boolean {
        return unqueuedSender.sendOverInternet(content, toPeerID, recipientNickname, messageID)
    }

    fun sendReadReceipt(receipt: ReadReceipt, toPeerID: String) =
        unqueuedSender.sendReadReceipt(receipt, toPeerID)

    fun sendDeliveryAck(messageID: String, toPeerID: String) =
        unqueuedSender.sendDeliveryAck(messageID, toPeerID)

    fun sendFavoriteNotification(
        toPeerID: String,
        isFavorite: Boolean,
        recipientNpubHint: String? = null,
        customFavoritePayload: String? = null
    ) = unqueuedSender.sendFavoriteNotification(toPeerID, isFavorite, recipientNpubHint, customFavoritePayload)

    /** Flushes due queued/unacknowledged messages for one peer. */
    fun flushOutboxFor(peerID: String) = flusher.flushFor(peerID)

    /**
     * Called when a Nostr DM relay connects. Flushes due queued Nostr DMs immediately rather than
     * waiting for the next scheduler tick.
     */
    fun onNostrConnected() {
        if (!reachability.isNostrReady()) return
        flusher.flushAll()
    }

    /** Called when the mesh peer list changes; attempts to flush any matching outbox entries. */
    fun onPeersUpdated(peers: List<String>) = flusher.onPeersUpdated(peers)

    /** Called when a Noise session becomes established. */
    fun onSessionEstablished(peerID: String) = flusher.onSessionEstablished(peerID)

    @Synchronized
    internal fun pendingMessageCount(): Int = queue.sizeLocked()

    private fun hasSchedulerWork(): Boolean = synchronized(this) {
        queue.isNotEmptyLocked() || persistence.hasWorkLocked()
    }

    @Synchronized
    private fun startOutboxScheduler() {
        if (disableSchedulerForTesting) return
        scheduler.startLocked()
    }

    /**
     * Stop retrying while the mesh transports are down. Persistent network work must
     * follow the MeshForegroundService lifecycle; getInstance restarts the scheduler
     * and rebinds the mesh reference when the service comes back.
     */
    @Synchronized
    fun stopOutboxScheduler() {
        scheduler.stopLocked()
    }

    internal val isSchedulerRunning: Boolean get() = scheduler.isRunning

    /** One scheduler pass over the outbox. */
    internal fun tickOutbox(nowMs: Long = clock()) = flusher.tick(nowMs)
}
