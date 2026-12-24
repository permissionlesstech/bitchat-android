package com.bitchat.android.services

import android.util.Log
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.services.MessageRouter.RouteResult

/**
 * Decides which transport takes a new private message, and queues it if none can or if the peer
 * has to acknowledge it.
 */
internal class PrivateMessageRoutePlanner(
    private val outbox: MessageOutbox,
    private val handshakes: HandshakeRetries,
    private val cancellations: DispatchCancellations,
    private val reachability: PeerReachability,
    private val currentMesh: () -> MeshService,
    private val clock: () -> Long
) {
    /** Adds what has to be sent to [effects]. Call only while holding the router's monitor. */
    fun planLocked(
        content: String,
        toPeerID: String,
        recipientNickname: String,
        messageID: String,
        effects: MutableList<RouterSideEffect>
    ): RouteResult {
        val currentMesh = currentMesh()
        // Check block status BEFORE routing geohash DMs or committing outbox entries.
        if (reachability.isPeerBlocked(toPeerID, currentMesh)) {
            Log.d(TAG, "Dropping PM for blocked peer ${toPeerID.take(16)}… msg_id=${messageID.take(8)}…")
            outbox.cancelOutboxForLocked(toPeerID)
            return RouteResult.DROPPED
        }

        // A nostr_<16hex> conversation is a geohash DM iff it has a recorded source geohash.
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        return if (sourceGeohash != null) {
            val recipientHex = GeohashAliasRegistry.get(toPeerID)
                ?: return RouteResult.DROPPED
            if (reachability.isPeerBlocked(recipientHex, currentMesh)) {
                Log.d(TAG, "Dropping geohash PM for blocked recipient ${toPeerID.take(12)}… id=${messageID.take(8)}…")
                outbox.cancelOutboxForLocked(toPeerID)
                outbox.cancelOutboxForLocked(recipientHex)
                return RouteResult.DROPPED
            }
            Log.d(TAG, "Routing PM via Nostr (geohash) to alias ${toPeerID.take(12)}… id=${messageID.take(8)}…")
            val guard = cancellations.captureDispatchGuardLocked(toPeerID, recipientHex)
            effects.add(RouterSideEffect.SendGeohashNostr(content, recipientHex, messageID, sourceGeohash, guard))
            RouteResult.NOSTR
        } else {
            val now = clock()
            val resolution = ContactDirectory.resolve(toPeerID)
            val conversationID = resolution.conversationID
            if (reachability.isPeerBlocked(conversationID, currentMesh)) {
                Log.d(TAG, "Dropping PM for blocked peer ${conversationID.take(16)}… msg_id=${messageID.take(8)}…")
                outbox.cancelOutboxForLocked(conversationID)
                return RouteResult.DROPPED
            }
            val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
            val nostrTarget = resolution.noiseKeyHex ?: toPeerID
            val hasMesh = meshTarget?.let { reachability.isConnected(currentMesh, it) } == true
            if (meshTarget != null && reachability.isReady(currentMesh, meshTarget)) {
                Log.d(TAG, "Routing PM via mesh to $meshTarget msg_id=${messageID.take(8)}…")
                // Commit outbox entry BEFORE dispatching so fast ACKs always find it and
                // concurrent cancelOutboxFor()/clearAllAndWipe() cannot be raced by a late enqueue.
                outbox.enqueueLocked(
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
                val guard = cancellations.captureDispatchGuardLocked(conversationID, toPeerID, meshTarget)
                effects.add(RouterSideEffect.SendMesh(currentMesh, content, meshTarget, recipientNickname, messageID, guard))
                RouteResult.MESH
            } else {
                val nostrRoute = NostrRouteResolver.resolveNostrRoute(toPeerID, conversationID, nostrTarget)
                when (nostrRoute) {
                    is NostrRoute.StandardNip17Plaintext -> {
                        // Plain NIP-17 peers never send BitChat DELIVERED ACKs, and oversized payloads
                        // must be refused immediately regardless of relay connectivity.
                        if (!NostrProtocol.fitsStandardNip17Plaintext(content)) {
                            Log.w(TAG, "Dropped oversized plain NIP-17 message id=${messageID.take(8)}…")
                            RouteResult.DROPPED
                        } else if (reachability.isNostrReady()) {
                            Log.d(TAG, "Routing plain NIP-17 PM via Nostr to ${conversationID.take(32)}… msg_id=${messageID.take(8)}…")
                            val guard = cancellations.captureDispatchGuardLocked(
                                conversationID,
                                toPeerID,
                                nostrRoute.target,
                                nostrRoute.accountPubkeyHex.orEmpty()
                            )
                            effects.add(RouterSideEffect.SendStandardNip17(nostrRoute, content, recipientNickname, messageID, guard))
                            RouteResult.NOSTR
                        } else {
                            Log.d(TAG, "Queued plain NIP-17 PM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                            outbox.enqueueLocked(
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
                                handshakes.kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                            }
                            RouteResult.QUEUED
                        }
                    }
                    is NostrRoute.BitChatAcked -> {
                        if (reachability.isNostrReady()) {
                            Log.d(TAG, "Routing PM via Nostr to ${conversationID.take(32)}… msg_id=${messageID.take(8)}…")
                            outbox.enqueueLocked(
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
                            val guard = cancellations.captureDispatchGuardLocked(conversationID, toPeerID, nostrRoute.target)
                            effects.add(RouterSideEffect.SendBitChatNostr(content, nostrRoute.target, recipientNickname, messageID, guard))
                            RouteResult.NOSTR
                        } else {
                            Log.d(TAG, "Queued mutual-favorite PM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                            outbox.enqueueLocked(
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
                                handshakes.kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                            }
                            RouteResult.QUEUED
                        }
                    }
                    is NostrRoute.AccountBitChat -> {
                        if (reachability.isNostrReady()) {
                            Log.d(TAG, "Routing account DM via Nostr to ${nostrRoute.accountPubkeyHex.take(16)}… msg_id=${messageID.take(8)}…")
                            val guard = cancellations.captureDispatchGuardLocked(conversationID, toPeerID, nostrRoute.accountPubkeyHex)
                            effects.add(RouterSideEffect.SendAccountNostr(content, nostrRoute.accountPubkeyHex, messageID, guard))
                            RouteResult.NOSTR
                        } else {
                            Log.d(TAG, "Queued account DM for ${conversationID.take(16)}… (relays offline) msg_id=${messageID.take(8)}…")
                            outbox.enqueueLocked(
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
                                handshakes.kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                            }
                            RouteResult.QUEUED
                        }
                    }
                    NostrRoute.None -> {
                        Log.d(TAG, "Queued PM for $conversationID (no mesh, no Nostr mapping) msg_id=${messageID.take(8)}…")
                        outbox.enqueueLocked(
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
                            handshakes.kickHandshakeLocked(conversationID, meshTarget, currentMesh, immediate = true, nowMs = now, effects = effects)
                        }
                        RouteResult.QUEUED
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
