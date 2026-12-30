package com.bitchat.android.services.routing

import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.services.routing.MessageRouter.RouteResult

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
    private class NewMessage(
        val content: String,
        val toPeerID: String,
        val nickname: String,
        val messageID: String,
        val effects: MutableList<RouterSideEffect>
    ) {
        /** For the log. */
        val shortID: String get() = "${messageID.take(8)}…"

        fun unsent(nowMs: Long) = QueuedMessage(
            content = content,
            nickname = nickname,
            messageID = messageID,
            enqueuedAtMs = nowMs
        )
    }

    /** @property connectedMeshPeer has a mesh link to us, but perhaps no Noise session */
    private class Conversation(
        val id: String,
        val connectedMeshPeer: String?,
        val mesh: MeshService,
        val nowMs: Long
    )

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

        val message = NewMessage(content, toPeerID, recipientNickname, messageID, effects)
        // A nostr_<16hex> conversation is a geohash DM iff it has a recorded source geohash.
        val sourceGeohash = GeohashConversationRegistry.get(toPeerID)
        return if (sourceGeohash != null) {
            planGeohashDmLocked(message, sourceGeohash, currentMesh)
        } else {
            planContactDmLocked(message, currentMesh)
        }
    }

    private fun planGeohashDmLocked(
        message: NewMessage,
        sourceGeohash: String,
        currentMesh: MeshService
    ): RouteResult {
        val toPeerID = message.toPeerID
        val recipientHex = GeohashAliasRegistry.get(toPeerID)
            ?: return RouteResult.DROPPED
        if (reachability.isPeerBlocked(recipientHex, currentMesh)) {
            Log.d(TAG, "Dropping geohash PM for blocked recipient ${toPeerID.take(12)}… id=${message.shortID}")
            outbox.cancelOutboxForLocked(toPeerID)
            outbox.cancelOutboxForLocked(recipientHex)
            return RouteResult.DROPPED
        }
        Log.d(TAG, "Routing PM via Nostr (geohash) to alias ${toPeerID.take(12)}… id=${message.shortID}")
        val guard = cancellations.captureDispatchGuardLocked(toPeerID, recipientHex)
        message.effects.add(
            RouterSideEffect.SendGeohashNostr(message.content, recipientHex, message.messageID, sourceGeohash, guard)
        )
        return RouteResult.NOSTR
    }

    private fun planContactDmLocked(message: NewMessage, currentMesh: MeshService): RouteResult {
        val toPeerID = message.toPeerID
        val now = clock()
        val resolution = ContactDirectory.resolve(toPeerID)
        val conversationID = resolution.conversationID
        if (reachability.isPeerBlocked(conversationID, currentMesh)) {
            Log.d(TAG, "Dropping PM for blocked peer ${conversationID.take(16)}… msg_id=${message.shortID}")
            outbox.cancelOutboxForLocked(conversationID)
            return RouteResult.DROPPED
        }
        val meshTarget = resolution.meshPeerID ?: toPeerID.takeIf { ContactIdentityResolver.isMeshPeerId(it) }
        val nostrTarget = resolution.noiseKeyHex ?: toPeerID
        val conversation = Conversation(
            id = conversationID,
            connectedMeshPeer = meshTarget?.takeIf { reachability.isConnected(currentMesh, it) },
            mesh = currentMesh,
            nowMs = now
        )
        if (meshTarget != null && reachability.isReady(currentMesh, meshTarget)) {
            return planMeshLocked(message, conversation, meshTarget)
        }
        return when (val route = NostrRouteResolver.resolveNostrRoute(toPeerID, conversationID, nostrTarget)) {
            is NostrRoute.StandardNip17Plaintext -> planPlainNip17Locked(message, conversation, route)
            is NostrRoute.BitChatAcked -> planAckedNostrLocked(message, conversation, route)
            is NostrRoute.AccountBitChat -> planAccountNostrLocked(message, conversation, route)
            NostrRoute.None -> planWithoutRouteLocked(message, conversation)
        }
    }

    private fun planMeshLocked(
        message: NewMessage,
        conversation: Conversation,
        meshTarget: String
    ): RouteResult {
        Log.d(TAG, "Routing PM via mesh to $meshTarget msg_id=${message.shortID}")
        // Commit outbox entry BEFORE dispatching so fast ACKs always find it and
        // concurrent cancelOutboxFor()/clearAllAndWipe() cannot be raced by a late enqueue.
        outbox.enqueueLocked(
            conversation.id,
            message.unsent(conversation.nowMs).copy(sendAttempts = 1, lastAttemptAtMs = conversation.nowMs),
            message.effects
        )
        val guard = cancellations.captureDispatchGuardLocked(conversation.id, message.toPeerID, meshTarget)
        message.effects.add(
            RouterSideEffect.SendMesh(
                conversation.mesh, message.content, meshTarget, message.nickname, message.messageID, guard
            )
        )
        return RouteResult.MESH
    }

    private fun planPlainNip17Locked(
        message: NewMessage,
        conversation: Conversation,
        route: NostrRoute.StandardNip17Plaintext
    ): RouteResult {
        // Plain NIP-17 peers never send BitChat DELIVERED ACKs, and oversized payloads
        // must be refused immediately regardless of relay connectivity.
        if (!NostrProtocol.fitsStandardNip17Plaintext(message.content)) {
            Log.w(TAG, "Dropped oversized plain NIP-17 message id=${message.shortID}")
            return RouteResult.DROPPED
        }
        if (!reachability.isNostrReady()) {
            Log.d(TAG, "Queued plain NIP-17 PM for ${conversation.id.take(16)}… (relays offline) msg_id=${message.shortID}")
            return queueUntilReachableLocked(message, conversation)
        }
        Log.d(TAG, "Routing plain NIP-17 PM via Nostr to ${conversation.id.take(32)}… msg_id=${message.shortID}")
        val guard = cancellations.captureDispatchGuardLocked(
            conversation.id,
            message.toPeerID,
            route.target,
            route.accountPubkeyHex.orEmpty()
        )
        message.effects.add(
            RouterSideEffect.SendStandardNip17(route, message.content, message.nickname, message.messageID, guard)
        )
        return RouteResult.NOSTR
    }

    private fun planAckedNostrLocked(
        message: NewMessage,
        conversation: Conversation,
        route: NostrRoute.BitChatAcked
    ): RouteResult {
        if (!reachability.isNostrReady()) {
            Log.d(TAG, "Queued mutual-favorite PM for ${conversation.id.take(16)}… (relays offline) msg_id=${message.shortID}")
            return queueUntilReachableLocked(message, conversation)
        }
        Log.d(TAG, "Routing PM via Nostr to ${conversation.id.take(32)}… msg_id=${message.shortID}")
        outbox.enqueueLocked(
            conversation.id,
            message.unsent(conversation.nowMs).copy(
                sendAttempts = 1,
                lastAttemptAtMs = conversation.nowMs,
                lastSentViaNostr = true
            ),
            message.effects
        )
        val guard = cancellations.captureDispatchGuardLocked(conversation.id, message.toPeerID, route.target)
        message.effects.add(
            RouterSideEffect.SendBitChatNostr(message.content, route.target, message.nickname, message.messageID, guard)
        )
        return RouteResult.NOSTR
    }

    private fun planAccountNostrLocked(
        message: NewMessage,
        conversation: Conversation,
        route: NostrRoute.AccountBitChat
    ): RouteResult {
        if (!reachability.isNostrReady()) {
            Log.d(TAG, "Queued account DM for ${conversation.id.take(16)}… (relays offline) msg_id=${message.shortID}")
            return queueUntilReachableLocked(message, conversation)
        }
        Log.d(TAG, "Routing account DM via Nostr to ${route.accountPubkeyHex.take(16)}… msg_id=${message.shortID}")
        val guard = cancellations.captureDispatchGuardLocked(
            conversation.id,
            message.toPeerID,
            route.accountPubkeyHex
        )
        message.effects.add(
            RouterSideEffect.SendAccountNostr(message.content, route.accountPubkeyHex, message.messageID, guard)
        )
        return RouteResult.NOSTR
    }

    private fun planWithoutRouteLocked(message: NewMessage, conversation: Conversation): RouteResult {
        Log.d(TAG, "Queued PM for ${conversation.id} (no mesh, no Nostr mapping) msg_id=${message.shortID}")
        Log.d(TAG, "Initiating noise handshake after queueing PM for ${conversation.id.take(16)}…")
        return queueUntilReachableLocked(message, conversation)
    }

    /** A peer that is in range but has no session can take the message after a handshake. */
    private fun queueUntilReachableLocked(message: NewMessage, conversation: Conversation): RouteResult {
        outbox.enqueueLocked(conversation.id, message.unsent(conversation.nowMs), message.effects)
        conversation.connectedMeshPeer?.let { meshPeer ->
            handshakes.kickHandshakeLocked(
                conversationID = conversation.id,
                meshTarget = meshPeer,
                service = conversation.mesh,
                immediate = true,
                nowMs = conversation.nowMs,
                effects = message.effects
            )
        }
        return RouteResult.QUEUED
    }

    private companion object {
        const val TAG = "MessageRouter"
    }
}
