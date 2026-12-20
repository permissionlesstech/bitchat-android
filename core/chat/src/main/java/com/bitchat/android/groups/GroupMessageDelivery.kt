package com.bitchat.android.groups

import com.bitchat.android.core.chat.R
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import java.util.Date
import java.util.UUID

/** Seals outgoing messages and keeps offering them until every member could have them. */
internal class GroupMessageDelivery(
    private val store: GroupStore,
    private val outbox: GroupOutbox,
    private val environment: GroupEnvironment
) {
    private data class Delivery(val messageID: String, val fingerprint: String)

    private val inFlight = mutableSetOf<Delivery>()
    /** When each queued message was last repeated on the mesh, by conversation and message ID. */
    private val lastMeshResendMs = mutableMapOf<Pair<String, String>, Long>()
    private var nostrBinding: Pair<String, SignedNostrBinding>? = null
    private var retry: GroupEnvironment.Cancellable? = null
    private var connection = 0

    /** Returns whether the message was accepted, so that a refused draft can be kept. */
    fun send(content: String, conversationID: String): Boolean {
        if (content.isBlank() ||
            content.codePointCount(0, content.length) > MAX_CONTENT_LENGTH
        ) {
            return false
        }
        val record = store.record(conversationID)
        val ownFingerprint = environment.myFingerprint()
        val signingKey = environment.mySigningKey()
        if (record == null || ownFingerprint == null || signingKey == null) {
            environment.addGroupSystemMessage(
                conversationID, environment.text(R.string.group_unavailable)
            )
            return false
        }
        val group = record.group
        val messageID = UUID.randomUUID().toString().uppercase()
        val nowMs = environment.nowMs
        val payload = try {
            GroupCrypto.sealMessage(
                content = content,
                messageID = messageID,
                senderNickname = environment.nickname,
                senderSigningKey = signingKey,
                senderNostrBinding = nostrBinding(signingKey),
                timestampMs = nowMs,
                groupID = group.groupID,
                epoch = group.epoch,
                key = record.key.bytes,
                sign = environment::sign
            )
        } catch (_: GroupCryptoException) {
            environment.addGroupSystemMessage(
                conversationID, environment.text(R.string.group_send_failed)
            )
            return false
        }

        val others = group.members.map { it.fingerprint }.filter { it != ownFingerprint }
        val isOnMesh = others.any { environment.connectedPeerID(it) != null }
        store.update(conversationID) { it.copy(isUnsolicited = false) }
        environment.appendMessage(
            conversationID,
            BitchatMessage(
                id = messageID,
                sender = environment.nickname,
                content = content,
                timestamp = Date(nowMs),
                isPrivate = true,
                recipientNickname = group.name,
                senderPeerID = environment.myPeerID,
                deliveryStatus = if (isOnMesh || others.isEmpty()) DeliveryStatus.Sent
                else DeliveryStatus.Sending
            )
        )
        environment.broadcastMessage(payload)
        if (others.isNotEmpty()) {
            reportDropped(
                outbox.add(
                    OutboxMessage(
                        conversationID,
                        messageID,
                        group.epoch,
                        SealedPayload(payload),
                        waiting = others.associateWith { 0 },
                        sentOverMesh = isOnMesh,
                        confirmedByRelay = false,
                        createdAtMs = nowMs
                    )
                )
            )
            flush()
        }
        return true
    }

    fun flush() {
        if (!store.isReady || !outbox.load()) return
        reportDropped(outbox.prune(environment.nowMs, store::record))
        flushOverMesh()
        if (environment.isNostrConnected) flushOverNostr()
    }

    /**
     * A member came back into range, and what we sent before may not have reached them. Repeats
     * recent messages they still wait for. Gossip sync covers older ones.
     *
     * Every repeat floods the whole mesh, and links flap, so each message is repeated at most
     * once per [MESH_RESEND_INTERVAL_MS], however many members return.
     */
    fun onPeerConnected(fingerprint: String) {
        if (!store.isReady || !outbox.load()) return
        if (environment.connectedPeerID(fingerprint) == null) return
        val nowMs = environment.nowMs
        val sinceMs = nowMs - MESH_RESEND_WINDOW_MS
        lastMeshResendMs.values.removeAll { it < sinceMs }
        outbox.messages.forEach { message ->
            if (!message.sentOverMesh || fingerprint !in message.waiting) return@forEach
            if (message.createdAtMs < sinceMs) return@forEach
            val id = message.conversationID to message.messageID
            val lastMs = lastMeshResendMs[id]
            if (lastMs != null && nowMs - lastMs < MESH_RESEND_INTERVAL_MS) return@forEach
            lastMeshResendMs[id] = nowMs
            environment.broadcastMessage(message.payload.bytes)
        }
    }

    fun onRelaysDisconnected() {
        connection += 1
        inFlight.clear()
        retry?.cancel()
        retry = null
    }

    fun removeGroup(conversationID: String) {
        lastMeshResendMs.keys.removeAll { it.first == conversationID }
        outbox.removeGroup(conversationID)
    }

    /** A concurrent rotation won, so nobody can open what we sealed with the losing key. */
    fun discardSuperseded(conversationID: String) {
        reportDropped(outbox.removeGroup(conversationID))
    }

    fun forgetIdentity() {
        onRelaysDisconnected()
        lastMeshResendMs.clear()
        nostrBinding = null
    }

    /** Repeats messages that no member was near enough to hear. */
    private fun flushOverMesh() {
        val audible = outbox.messages.filterTo(HashSet()) { message ->
            !message.sentOverMesh &&
                message.waiting.keys.any { environment.connectedPeerID(it) != null }
        }
        // Whoever is in range without a session gets one, and is offered the messages then.
        outbox.messages.filterNot { it.sentOverMesh || it in audible }
            .flatMapTo(HashSet()) { it.waiting.keys }
            .forEach(environment::requestSession)
        audible.forEach { message ->
            environment.broadcastMessage(message.payload.bytes)
            environment.setDeliveryStatus(message.messageID, DeliveryStatus.Sent)
        }
        outbox.markSentOverMesh(audible)
    }

    private fun flushOverNostr() {
        outbox.messages.forEach { message ->
            val group = store.group(message.conversationID) ?: return@forEach
            message.waiting.keys.forEach { fingerprint ->
                val pubkeyHex = group.member(fingerprint)?.let(environment::nostrPubkeyHex)
                val delivery = Delivery(message.messageID, fingerprint)
                if (pubkeyHex != null && inFlight.add(delivery)) {
                    publish(message, pubkeyHex, delivery)
                }
            }
        }
    }

    private fun publish(message: OutboxMessage, pubkeyHex: String, delivery: Delivery) {
        val sentOn = connection
        environment.sendMessageViaNostr(message.payload.bytes, pubkeyHex) { accepted ->
            if (sentOn != connection) return@sendMessageViaNostr
            inFlight.remove(delivery)
            // Going offline must not use up attempts. The next connection flushes again.
            if (!accepted && !environment.isNostrConnected) return@sendMessageViaNostr
            val current = outbox.find(message.conversationID, message.messageID)
                ?: return@sendMessageViaNostr
            val updated = outbox.recordRelayResult(current, delivery.fingerprint, accepted)
            when {
                accepted ->
                    environment.setDeliveryStatus(message.messageID, DeliveryStatus.Sent)
                updated.waiting.isEmpty() -> reportDropped(listOf(updated))
                else -> scheduleRetry()
            }
        }
    }

    private fun scheduleRetry() {
        if (retry != null) return
        retry = environment.schedule(RETRY_MS) {
            retry = null
            flush()
        }
    }

    private fun reportDropped(messages: List<OutboxMessage>) {
        messages.filter { it.isUndelivered }.forEach {
            environment.setDeliveryStatus(
                it.messageID,
                DeliveryStatus.Failed(environment.text(R.string.group_message_not_delivered))
            )
        }
    }

    private fun nostrBinding(signingKey: ByteArray): SignedNostrBinding? {
        val identity = environment.myNostrIdentity() ?: return null
        val owner = signingKey.toHexKey() + identity.publicKeyHex
        nostrBinding?.let { (cachedOwner, binding) -> if (cachedOwner == owner) return binding }
        return GroupCrypto.makeNostrBinding(signingKey, identity, environment::sign)
            ?.also { nostrBinding = owner to it }
    }

    companion object {
        const val MAX_CONTENT_LENGTH = 60_000
        private const val RETRY_MS = 15_000L
        private const val MESH_RESEND_WINDOW_MS = 10 * 60 * 1000L
        private const val MESH_RESEND_INTERVAL_MS = 10_000L
    }
}
