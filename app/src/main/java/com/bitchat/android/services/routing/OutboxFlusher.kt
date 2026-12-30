package com.bitchat.android.services.routing

import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.channels.SendChannel

/**
 * Sends queued messages again when they are due or their peer can be reached, and restarts the
 * handshake with peers that have no session. All outbox changes happen under [monitor]; sending
 * and callbacks follow once it is released, to prevent lock-order inversions.
 */
internal class OutboxFlusher(
    private val monitor: Any,
    private val outbox: MessageOutbox,
    private val queue: OutboxQueue,
    private val handshakes: HandshakeRetries,
    private val persistence: OutboxPersistence,
    private val effectExecutor: RouterEffectExecutor,
    private val scopeResolver: PeerScopeResolver,
    private val cancellations: DispatchCancellations,
    private val reachability: PeerReachability,
    private val outboxWakeup: SendChannel<Unit>,
    private val currentMesh: () -> MeshService,
    private val clock: () -> Long
) {
    /** Sends due messages for one peer. */
    fun flushFor(peerID: String) {
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            flushOutboxForLocked(peerID, clock(), effects)
        }
        effectExecutor.executeSideEffects(effects)
    }

    /** Sends due messages for every conversation. */
    fun flushAll() {
        val now = clock()
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            queue.conversationIDsLocked().forEach { conversationID ->
                flushOutboxForLocked(conversationID, now, effects)
            }
        }
        effectExecutor.executeSideEffects(effects)
    }

    /**
     * One scheduler pass over the outbox: reconcile deferred load if needed, expire old or
     * exhausted entries, flush what is due, and re-initiate handshakes (with backoff) for
     * peers that are connected but have no established session yet.
     */
    fun tick(nowMs: Long) {
        val effects = mutableListOf<RouterSideEffect>()
        synchronized(monitor) {
            persistence.retryLocked(nowMs)

            val currentMesh = currentMesh()
            var anyExpired = false
            queue.conversationIDsLocked().forEach { conversationID ->
                if (reachability.isPeerBlocked(conversationID, currentMesh)) {
                    outbox.cancelOutboxForLocked(conversationID)
                    return@forEach
                }
                if (queue.expireOldEntriesLocked(conversationID, nowMs, effects)) {
                    anyExpired = true
                }
                val queued = queue.messagesLocked(conversationID) ?: return@forEach
                if (queued.isEmpty()) return@forEach

                val resolution = ContactDirectory.resolve(conversationID)
                val meshTarget = resolution.meshPeerID
                    ?: conversationID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
                val nostrTarget = resolution.noiseKeyHex ?: conversationID

                if (meshTarget != null && reachability.isReady(currentMesh, meshTarget)) {
                    if (queued.any { OutboxRetryPolicy.isDueForSend(it, nowMs, viaNostr = false) }) {
                        flushOutboxForLocked(conversationID, nowMs, effects)
                    }
                    return@forEach
                }
                val nostrRoute = NostrRouteResolver.resolveNostrRoute(conversationID, resolution.conversationID, nostrTarget)
                if (nostrRoute != NostrRoute.None && reachability.isNostrReady()) {
                    val hasWork = when (nostrRoute) {
                        is NostrRoute.StandardNip17Plaintext -> queued.any {
                            !NostrProtocol.fitsStandardNip17Plaintext(it.content) ||
                                OutboxRetryPolicy.isDueForSend(it, nowMs, viaNostr = true)
                        }
                        else -> queued.any { OutboxRetryPolicy.isDueForSend(it, nowMs, viaNostr = true) }
                    }
                    if (hasWork) {
                        flushOutboxForLocked(conversationID, nowMs, effects)
                        return@forEach
                    }
                }
                // Peer visible but no session: retry the handshake with backoff.
                if (meshTarget != null && reachability.isConnected(currentMesh, meshTarget) &&
                    queued.any { OutboxRetryPolicy.isDueForSend(it, nowMs, viaNostr = false) }
                ) {
                    handshakes.kickHandshakeLocked(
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
                persistence.persistOutboxLocked()
            }
        }
        effectExecutor.executeSideEffects(effects)
    }

    /** The mesh peer list changed. */
    fun onPeersUpdated(peers: List<String>) {
        val effects = mutableListOf<RouterSideEffect>()
        val now = clock()
        synchronized(monitor) {
            val currentMesh = currentMesh()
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
        effectExecutor.executeSideEffects(effects)
    }

    /** A session is up: flushes both the mesh peer ID and its Noise key alias. */
    fun onSessionEstablished(peerID: String) {
        val effects = mutableListOf<RouterSideEffect>()
        val now = clock()
        synchronized(monitor) {
            val currentMesh = currentMesh()
            handshakes.resetRetryLocked(peerID)
            flushOutboxForLocked(peerID, now, effects)
            val noiseHex = try {
                currentMesh.getPeerInfo(peerID)?.noisePublicKey?.let { ContactIdentityResolver.noiseKeyHex(it) }
            } catch (_: Exception) { null }
            noiseHex?.let {
                handshakes.resetRetryLocked(it)
                flushOutboxForLocked(it, now, effects)
            }
        }
        effectExecutor.executeSideEffects(effects)
    }

    private fun flushOutboxForLocked(
        peerID: String,
        nowMs: Long,
        effects: MutableList<RouterSideEffect>
    ) {
        val scopes = scopeResolver.matchingPeerScopes(peerID)
        val matchingBuckets = queue.conversationIDsLocked(scopes)
        if (matchingBuckets.isEmpty()) return

        val currentMesh = currentMesh()
        var mutated = false
        for (bucketKey in matchingBuckets) {
            if (reachability.isPeerBlocked(bucketKey, currentMesh)) {
                outbox.cancelOutboxForLocked(bucketKey)
                continue
            }
            if (queue.expireOldEntriesLocked(bucketKey, nowMs, effects)) {
                mutated = true
            }
            val queued = queue.messagesLocked(bucketKey) ?: continue
            if (queued.isEmpty()) continue

            val resolution = ContactDirectory.resolve(bucketKey)
            val meshTarget = resolution.meshPeerID
                ?: bucketKey.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
                ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
            val nostrTarget = resolution.noiseKeyHex ?: bucketKey
            val meshReady = meshTarget != null && reachability.isReady(currentMesh, meshTarget)

            if (meshReady && meshTarget != null) {
                val guard = cancellations.captureDispatchGuardLocked(bucketKey, meshTarget)
                var sentCount = 0
                for (i in queued.indices) {
                    val entry = queued[i]
                    if (!OutboxRetryPolicy.isDueForSend(entry, nowMs, viaNostr = false)) continue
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

            if (!reachability.isNostrReady()) continue
            val nostrRoute = NostrRouteResolver.resolveNostrRoute(bucketKey, resolution.conversationID, nostrTarget)
            when (nostrRoute) {
                NostrRoute.None -> continue
                is NostrRoute.StandardNip17Plaintext -> {
                    val guard = cancellations.captureDispatchGuardLocked(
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
                        if (!OutboxRetryPolicy.isDueForSend(entry, nowMs, viaNostr = true)) continue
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
                    queue.removeIfEmptyLocked(bucketKey, queued)
                    if (sentCount > 0) {
                        Log.d(TAG, "Flushed $sentCount plain NIP-17 outbox message(s) for ${bucketKey.take(16)}…")
                    }
                }
                is NostrRoute.BitChatAcked -> {
                    val guard = cancellations.captureDispatchGuardLocked(bucketKey, nostrRoute.target)
                    var sentCount = 0
                    for (i in queued.indices) {
                        val entry = queued[i]
                        if (!OutboxRetryPolicy.isDueForSend(entry, nowMs, viaNostr = true)) continue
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
                    val guard = cancellations.captureDispatchGuardLocked(bucketKey, nostrRoute.accountPubkeyHex)
                    var sentCount = 0
                    val iterator = queued.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (!OutboxRetryPolicy.isDueForSend(entry, nowMs, viaNostr = true)) continue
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
                    queue.removeIfEmptyLocked(bucketKey, queued)
                    if (sentCount > 0) {
                        Log.d(TAG, "Flushed $sentCount account DM outbox message(s) for ${bucketKey.take(16)}…")
                    }
                }
            }
        }
        if (mutated) {
            persistence.persistOutboxLocked()
            outboxWakeup.trySend(Unit)
        }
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
        if (reachability.isPeerBlocked(peerID, currentMesh)) {
            outbox.cancelOutboxForLocked(peerID)
            return
        }
        val scopes = scopeResolver.matchingPeerScopes(peerID)
        val matchingBuckets = queue.conversationIDsLocked(scopes)
        if (matchingBuckets.isEmpty()) return
        val hasDue = matchingBuckets.any { key ->
            queue.messagesLocked(key)?.any { OutboxRetryPolicy.isDueForSend(it, nowMs, viaNostr = false) } == true
        }
        if (!hasDue) return
        val conversationID = matchingBuckets.first()
        val resolution = ContactDirectory.resolve(conversationID)
        val meshTarget = resolution.meshPeerID
            ?: peerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
            ?: return
        if (reachability.isReady(currentMesh, meshTarget)) return
        if (!reachability.isConnected(currentMesh, meshTarget)) return
        Log.d(TAG, "Peer ${meshTarget.take(8)}… reappeared with pending PM(s); re-initiating handshake")
        handshakes.kickHandshakeLocked(
            conversationID = conversationID,
            meshTarget = meshTarget,
            service = currentMesh,
            immediate = true,
            nowMs = nowMs,
            effects = effects
        )
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
