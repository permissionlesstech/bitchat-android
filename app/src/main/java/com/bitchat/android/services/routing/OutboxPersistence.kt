package com.bitchat.android.services.routing

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Keeps [outboxStore] in step with [queue]. While the Keystore is locked the stored messages cannot
 * be read, so it remembers what was acknowledged or cancelled until they can be merged.
 *
 * All Keystore and file work runs one after the other on [persistenceDispatcher], never on the
 * caller's thread. Functions that end in `Locked` need [monitor], which guards all the state here.
 */
internal class OutboxPersistence(
    private val monitor: Any,
    private val outboxStore: MessageOutboxStore,
    private val queue: OutboxQueue,
    private val cancellations: DispatchCancellations,
    private val effectExecutor: RouterEffectExecutor,
    private val outboxWakeup: SendChannel<Unit>,
    private val clock: () -> Long,
    persistenceDispatcher: CoroutineDispatcher
) {
    private sealed interface PersistenceOp {
        data class Load(val generation: Long) : PersistenceOp
        data class Save(val generation: Long) : PersistenceOp
        data class ReconcileDeferred(val generation: Long, val nowMs: Long) : PersistenceOp
        data class Wipe(val result: CompletableDeferred<Boolean>) : PersistenceOp
        data class Barrier(val done: CompletableDeferred<Unit>) : PersistenceOp
    }

    private val persistenceScope = CoroutineScope(persistenceDispatcher + SupervisorJob())
    private val persistenceOps = Channel<PersistenceOp>(Channel.UNLIMITED)
    private var initialLoadCompleted: Boolean = false
    private var deferredRecoveryActive: Boolean = false
    private var stateRevision: Long = 0L
    private var persistedRevision: Long = 0L
    private var persistenceFailureAttempts: Int = 0
    private var nextPersistenceRetryAtMs: Long = 0L
    private val pendingPreLoadAcks = mutableListOf<Pair<String, Set<String>>>()
    private val pendingPreLoadCancelledScopes = mutableListOf<Set<String>>()

    fun start() {
        startPersistenceWorker()
        persistenceOps.trySend(PersistenceOp.Load(cancellations.persistenceGeneration))
    }

    fun cancelForTesting() {
        persistenceScope.cancel()
    }

    /** Suspends until all previously queued persistence operations have finished on the I/O worker. */
    suspend fun awaitPersistenceIdle() {
        val done = CompletableDeferred<Unit>()
        if (persistenceOps.trySend(PersistenceOp.Barrier(done)).isSuccess) {
            done.await()
        }
    }

    /** Forgets everything that was loaded or waits to be saved, because the outbox was cleared. */
    fun resetLocked() {
        initialLoadCompleted = true
        deferredRecoveryActive = false
        stateRevision = 0L
        persistedRevision = 0L
        persistenceFailureAttempts = 0
        nextPersistenceRetryAtMs = 0L
        pendingPreLoadAcks.clear()
        pendingPreLoadCancelledScopes.clear()
    }

    fun requestWipe() {
        persistenceOps.trySend(PersistenceOp.Wipe(CompletableDeferred()))
    }

    /** Returns true only if the Keystore key and backing files were confirmed erased. */
    fun wipeBlocking(): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        if (!persistenceOps.trySend(PersistenceOp.Wipe(deferred)).isSuccess) {
            return runCatching { outboxStore.wipe() }.getOrDefault(false)
        }
        val wiped = runCatching { runBlocking { deferred.await() } }.getOrDefault(false)
        Log.d(TAG, "Panic-cleared MessageRouter outbox (wiped=$wiped)")
        return wiped
    }

    /** Whether something waits to be loaded or saved. */
    fun hasWorkLocked(): Boolean = outboxStore.isLoadDeferred || hasUnsavedChangesLocked()

    fun isRecoveringLocked(): Boolean = deferredRecoveryActive || outboxStore.isLoadDeferred

    fun recordCancellationLocked(scopes: Set<String>) {
        if (!initialLoadCompleted || deferredRecoveryActive) {
            pendingPreLoadCancelledScopes.add(scopes)
            if (outboxStore.isLoadDeferred) {
                outboxStore.recordPeerCancellation(scopes)
            }
        } else if (outboxStore.isLoadDeferred) {
            outboxStore.recordPeerCancellation(scopes)
        }
    }

    fun recordAcknowledgmentLocked(messageID: String, scopes: Set<String>) {
        if (!initialLoadCompleted || deferredRecoveryActive) {
            pendingPreLoadAcks.add(messageID to scopes)
            if (outboxStore.isLoadDeferred) {
                outboxStore.recordAcknowledgment(messageID, scopes)
            }
        } else if (outboxStore.isLoadDeferred) {
            outboxStore.recordAcknowledgment(messageID, scopes)
        }
    }

    fun persistOutboxLocked() {
        stateRevision++
        nextPersistenceRetryAtMs = 0L
        persistenceOps.trySend(PersistenceOp.Save(cancellations.persistenceGeneration))
    }

    /** Repeats a load or save that has not succeeded yet, once its backoff has passed. */
    fun retryLocked(nowMs: Long) {
        if (outboxStore.isLoadDeferred) {
            if (nowMs >= nextPersistenceRetryAtMs) {
                nextPersistenceRetryAtMs = nowMs + OutboxRetryPolicy.persistenceRetryBackoffMs(persistenceFailureAttempts + 1)
                persistenceOps.trySend(PersistenceOp.ReconcileDeferred(cancellations.persistenceGeneration, nowMs))
            }
        } else if (hasUnsavedChangesLocked() && nowMs >= nextPersistenceRetryAtMs) {
            nextPersistenceRetryAtMs = nowMs + OutboxRetryPolicy.persistenceRetryBackoffMs(persistenceFailureAttempts + 1)
            persistenceOps.trySend(PersistenceOp.Save(cancellations.persistenceGeneration))
        }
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

    private fun handleLoadOp(generation: Long) {
        if (synchronized(monitor) { generation != cancellations.persistenceGeneration }) return
        val loaded = outboxStore.load()
        var shouldSave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            if (generation != cancellations.persistenceGeneration) return
            initialLoadCompleted = true
            when (loaded) {
                is MessageOutboxStore.LoadResult.Data -> {
                    val hadPreLoadInMemory = queue.isNotEmptyLocked()
                    val acks = pendingPreLoadAcks.toList()
                    val cancelledScopes = pendingPreLoadCancelledScopes.toList()
                    pendingPreLoadAcks.clear()
                    pendingPreLoadCancelledScopes.clear()
                    val changed = queue.mergeDurableEntriesLocked(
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
                    if (queue.isNotEmptyLocked()) {
                        outboxWakeup.trySend(Unit)
                    }
                }
                MessageOutboxStore.LoadResult.Empty -> {
                    pendingPreLoadAcks.clear()
                    pendingPreLoadCancelledScopes.clear()
                    if (queue.isNotEmptyLocked()) {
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
        effectExecutor.executeSideEffects(effects)
        if (shouldSave) {
            handleSaveOp(generation)
        }
    }

    private fun handleSaveOp(generation: Long) {
        val (snapshot, rev) = synchronized(monitor) {
            if (generation != cancellations.persistenceGeneration) return
            queue.snapshotEntriesLocked() to stateRevision
        }
        val wasDeferred = outboxStore.isLoadDeferred
        val result = outboxStore.saveAndReconcile(snapshot)
        var needsResave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            if (generation != cancellations.persistenceGeneration) return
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
                    if (queue.mergeDurableEntriesLocked(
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
                    if (queue.isNotEmptyLocked()) {
                        outboxWakeup.trySend(Unit)
                    }
                }
            } else {
                persistenceFailureAttempts++
                nextPersistenceRetryAtMs = clock() + OutboxRetryPolicy.persistenceRetryBackoffMs(persistenceFailureAttempts)
                outboxWakeup.trySend(Unit)
            }
        }
        effectExecutor.executeSideEffects(effects)
        if (needsResave) {
            persistenceOps.trySend(PersistenceOp.Save(generation))
        }
    }

    private fun handleReconcileDeferredOp(generation: Long, nowMs: Long) {
        val (snapshot, rev) = synchronized(monitor) {
            if (generation != cancellations.persistenceGeneration) return
            if (!outboxStore.isLoadDeferred) return
            queue.snapshotEntriesLocked() to stateRevision
        }
        val reconciled = outboxStore.saveAndReconcile(snapshot)
        var needsResave = false
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            if (generation != cancellations.persistenceGeneration) return
            if (reconciled.saved) {
                if (rev > persistedRevision) persistedRevision = rev
                persistenceFailureAttempts = 0
                nextPersistenceRetryAtMs = 0L
                val acks = pendingPreLoadAcks.toList()
                val cancelledScopes = pendingPreLoadCancelledScopes.toList()
                pendingPreLoadAcks.clear()
                pendingPreLoadCancelledScopes.clear()
                deferredRecoveryActive = false
                if (queue.mergeDurableEntriesLocked(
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
                if (queue.isNotEmptyLocked()) {
                    outboxWakeup.trySend(Unit)
                }
            } else {
                persistenceFailureAttempts++
                nextPersistenceRetryAtMs = nowMs + OutboxRetryPolicy.persistenceRetryBackoffMs(persistenceFailureAttempts)
                outboxWakeup.trySend(Unit)
            }
        }
        effectExecutor.executeSideEffects(effects)
        if (needsResave) {
            persistenceOps.trySend(PersistenceOp.Save(generation))
        }
    }

    private fun hasUnsavedChangesLocked(): Boolean = stateRevision > persistedRevision

    private companion object {
        const val TAG = "MessageRouter"
    }
}
