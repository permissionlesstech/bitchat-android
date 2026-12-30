package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import java.util.Date
import java.util.UUID

/** Outcome of a single live Crew Mode pin dispatch. */
data class CrewPinDispatch(
    val accepted: Boolean,
    /** Whether at least one connected Nostr relay recipient was offered the pin. */
    val sentOverRelays: Boolean
) {
    companion object {
        val NOT_SENT = CrewPinDispatch(accepted = false, sentOverRelays = false)
    }
}

/**
 * Seals outgoing messages and keeps offering them until every member could have them.
 *
 * Crew Mode pins are the exception. A message with our coordinates goes out once, over the mesh
 * and to each member's relay, and is never written to the outbox: a location that arrives hours
 * late is wrong, and one kept on disk outlives its purpose.
 */
class GroupMessageDelivery(
    private val store: GroupStore,
    private val outbox: GroupOutbox,
    private val environment: GroupEnvironment,
    private val crewRadar: CrewRadarStore
) {
    private data class Delivery(val messageID: String, val fingerprint: String)

    /** A message sealed for a group, before it goes anywhere. */
    private class SealedMessage(
        val record: GroupRecord,
        val messageID: String,
        val timestampMs: Long,
        val payload: ByteArray,
        /** Fingerprints of the unblocked other members. */
        val others: List<String>,
        /** Whether the group has any member other than us, including blocked ones. */
        val hasOtherMembers: Boolean,
        /** False when empty or when a blocked member still holds this epoch's shared group key. */
        val canBroadcastOnMesh: Boolean,
        val isOnMesh: Boolean
    )

    private val inFlight = mutableSetOf<Delivery>()
    /** When each queued message was last repeated on the mesh, by conversation and message ID. */
    private val lastMeshResendMs = mutableMapOf<Pair<String, String>, Long>()
    private var nostrBinding: Pair<String, SignedNostrBinding>? = null
    private var retry: GroupEnvironment.Cancellable? = null
    private var connection = 0
    /**
     * Shown messages with our coordinates that wait for a relay to accept them. They are never
     * retried, so losing the relays decides them: not delivered.
     */
    private val awaitingRelays = mutableSetOf<String>()

    /** Returns whether the message was accepted into the chat (including as failed, so the composer clears). */
    fun send(content: String, conversationID: String): Boolean {
        if (content.isBlank()) return false
        if (content.codePointCount(0, content.length) > MAX_CONTENT_LENGTH) {
            environment.addGroupSystemMessage(
                conversationID, environment.text(GroupText.MESSAGE_TOO_LONG)
            )
            return false
        }
        val sealed = seal(conversationID, content, crew = null) ?: return false
        appendOwn(sealed, content, initialStatus(sealed))
        if (sealed.canBroadcastOnMesh) environment.broadcastMessage(sealed.payload)
        enqueue(sealed)
        return true
    }

    /**
     * Sends [content] for a message the conversation already shows, such as a voice note that had
     * to be uploaded first. Returns false, without a word to the user, if it cannot be sent.
     */
    fun sendPrepared(
        messageID: String,
        content: String,
        conversationID: String,
        walkiePtt: WalkiePttPayload? = null
    ): Boolean {
        val sealed = seal(
            conversationID,
            content,
            crew = null,
            walkiePtt = walkiePtt,
            reportsFailure = false,
            messageID = messageID
        ) ?: return false
        environment.setDeliveryStatus(messageID, initialStatus(sealed))
        if (sealed.canBroadcastOnMesh) environment.broadcastMessage(sealed.payload)
        enqueue(sealed)
        return true
    }

    /** Sends our pin without text. It updates the radar of each member and shows no message. */
    fun sendCrewLocation(
        conversationID: String,
        location: CrewLocationBeacon,
        viaRelays: Boolean = true
    ): Boolean = sendCrewLocationDetailed(conversationID, location, viaRelays).accepted

    fun sendCrewLocationDetailed(
        conversationID: String,
        location: CrewLocationBeacon,
        viaRelays: Boolean = true
    ): CrewPinDispatch {
        val crew = CrewTelemetry(location, checkIn = null)
        // Omit the 169-byte Nostr binding on frequent live pins so the packet stays under the
        // 512-byte BLE MTU and never fragments into cached gossip fragments.
        val sealed = seal(
            conversationID,
            "",
            crew,
            reportsFailure = false,
            includeNostrBinding = false
        ) ?: return CrewPinDispatch.NOT_SENT
        val relayTargets = if (viaRelays || !sealed.canBroadcastOnMesh) {
            relayRecipients(sealed)
        } else {
            emptyList()
        }
        val recipients = if (viaRelays) relayTargets else emptyList()
        if (!sealed.canBroadcastOnMesh && recipients.isEmpty()) {
            if (!sealed.hasOtherMembers) recordOwn(sealed, crew)
            val hasThrottledRelayRoute = !viaRelays && relayTargets.isNotEmpty()
            return CrewPinDispatch(
                accepted = !sealed.hasOtherMembers || hasThrottledRelayRoute,
                sentOverRelays = false
            )
        }
        recordOwn(sealed, crew)
        if (sealed.canBroadcastOnMesh) {
            environment.broadcastMessage(sealed.payload, recordForGossip = false)
        }
        sendOnceOverNostr(sealed, recipients, messageHasText = false)
        return CrewPinDispatch(accepted = true, sentOverRelays = recipients.isNotEmpty())
    }

    /**
     * Sends a check-in. Its text is what clients without Crew Mode show. A check-in that carries
     * our pin is sent once, like a pin; one without is queued like any message.
     */
    fun sendCrewCheckIn(
        conversationID: String,
        status: CrewCheckInStatus,
        location: CrewLocationBeacon?,
        viaRelays: Boolean = true
    ): Boolean {
        // As on iOS, the battery level travels only alongside a pin.
        val checkIn = CrewCheckInPayload(status, location?.batteryPercent)
        val text = status.fallbackText(checkIn.batteryPercent)
        val crew = CrewTelemetry(location, checkIn)
        // Omit the 169-byte Nostr binding on located check-ins as well so urgent SOS check-ins
        // with a pin stay under the 512-byte BLE MTU and do not fragment into peer gossip caches.
        val sealed = seal(
            conversationID,
            text,
            crew,
            includeNostrBinding = location == null
        ) ?: return false
        if (location == null) {
            val canSend = sealed.others.isNotEmpty() || !sealed.hasOtherMembers
            if (canSend) recordOwn(sealed, crew)
            appendOwn(sealed, text, initialStatus(sealed))
            if (sealed.canBroadcastOnMesh) environment.broadcastMessage(sealed.payload)
            enqueue(sealed)
            return canSend
        }
        val relayRecipients = if (viaRelays) relayRecipients(sealed) else emptyList()
        val hasRoute = sealed.isOnMesh || relayRecipients.isNotEmpty() || !sealed.hasOtherMembers
        if (hasRoute) {
            recordOwn(sealed, crew)
        }
        appendOwn(sealed, text, initialStatus(sealed, canUseRelays = relayRecipients.isNotEmpty()))
        if (sealed.canBroadcastOnMesh) {
            environment.broadcastMessage(sealed.payload, recordForGossip = false)
        }
        sendOnceOverNostr(sealed, relayRecipients, messageHasText = true)
        return hasRoute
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
            if (message.createdAtMs < sinceMs || !canBroadcastTo(message.conversationID)) return@forEach
            val id = message.conversationID to message.messageID
            val lastMs = lastMeshResendMs[id]
            if (lastMs != null && nowMs - lastMs < MESH_RESEND_INTERVAL_MS) return@forEach
            lastMeshResendMs[id] = nowMs
            environment.broadcastMessage(message.payload.bytes)
        }
    }

    fun onRelaysDisconnected() {
        connection += 1
        awaitingRelays.forEach { environment.setDeliveryStatus(it, notDelivered()) }
        awaitingRelays.clear()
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
        // The messages are being wiped, so there is nobody to report them to.
        awaitingRelays.clear()
        onRelaysDisconnected()
        lastMeshResendMs.clear()
        nostrBinding = null
    }

    /** Repeats messages that no member was near enough to hear. */
    private fun flushOverMesh() {
        val broadcastable = outbox.messages.filter {
            !it.sentOverMesh && canBroadcastTo(it.conversationID)
        }
        val audible = broadcastable.filterTo(HashSet()) { message ->
            message.waiting.keys.any { environment.connectedPeerID(it) != null }
        }
        // Whoever is in range without a session gets one, and is offered the messages then.
        broadcastable.filterNot { it in audible }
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
            val record = store.record(message.conversationID) ?: return@forEach
            message.waiting.keys.forEach { fingerprint ->
                if (environment.isMemberBlocked(record, fingerprint)) return@forEach
                val pubkeyHex = record.group.member(fingerprint)?.let(environment::nostrPubkeyHex)
                    ?: return@forEach
                if (!environment.isNostrRecipientAllowed(fingerprint, pubkeyHex)) return@forEach
                val delivery = Delivery(message.messageID, fingerprint)
                if (inFlight.add(delivery)) {
                    publish(message, pubkeyHex, delivery)
                }
            }
        }
    }

    private fun publish(message: OutboxMessage, pubkeyHex: String, delivery: Delivery) {
        val sentOn = connection
        environment.sendMessageViaNostr(
            payload = message.payload.bytes,
            pubkeyHex = pubkeyHex,
            conversationID = message.conversationID,
            recipientFingerprint = delivery.fingerprint
        ) { accepted ->
            if (sentOn != connection) return@sendMessageViaNostr
            inFlight.remove(delivery)
            if (!accepted && !environment.isRecipientAllowed(
                    store.record(message.conversationID), delivery.fingerprint, pubkeyHex
                )
            ) return@sendMessageViaNostr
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
            environment.setDeliveryStatus(it.messageID, notDelivered())
        }
    }

    private fun seal(
        conversationID: String,
        content: String,
        crew: CrewTelemetry?,
        walkiePtt: WalkiePttPayload? = null,
        reportsFailure: Boolean = true,
        includeNostrBinding: Boolean = true,
        messageID: String = UUID.randomUUID().toString().uppercase()
    ): SealedMessage? {
        val record = store.record(conversationID)
        val ownFingerprint = environment.myFingerprint()
        val signingKey = environment.mySigningKey()
        if (record == null || ownFingerprint == null || signingKey == null) {
            if (reportsFailure) {
                environment.addGroupSystemMessage(
                    conversationID, environment.text(GroupText.UNAVAILABLE)
                )
            }
            return null
        }
        val group = record.group
        val nowMs = environment.nowMs
        val payload = try {
            GroupCrypto.sealMessage(
                content = content,
                messageID = messageID,
                senderNickname = environment.nickname,
                senderSigningKey = signingKey,
                senderNostrBinding = if (includeNostrBinding) nostrBinding(signingKey) else null,
                timestampMs = nowMs,
                groupID = group.groupID,
                epoch = group.epoch,
                key = record.key.bytes,
                crew = crew,
                walkiePtt = walkiePtt,
                sign = environment::sign
            )
        } catch (_: GroupCryptoException) {
            if (reportsFailure) {
                environment.addGroupSystemMessage(
                    conversationID, environment.text(GroupText.SEND_FAILED)
                )
            }
            return null
        }
        val otherMembers = group.members.map { it.fingerprint }.filter { it != ownFingerprint }
        val others = otherMembers.filterNot { environment.isMemberBlocked(record, it) }
        val canBroadcastOnMesh = others.isNotEmpty() && others.size == otherMembers.size
        store.update(conversationID) { it.copy(isUnsolicited = false) }
        return SealedMessage(
            record,
            messageID,
            nowMs,
            payload,
            others,
            hasOtherMembers = otherMembers.isNotEmpty(),
            canBroadcastOnMesh = canBroadcastOnMesh,
            isOnMesh = canBroadcastOnMesh && others.any { environment.connectedPeerID(it) != null }
        )
    }

    /** True while no blocked member still holds this group's shared symmetric key. */
    private fun canBroadcastTo(conversationID: String): Boolean {
        val record = store.record(conversationID) ?: return false
        val ownFingerprint = environment.myFingerprint()
        return record.group.members.none {
            it.fingerprint != ownFingerprint && environment.isMemberBlocked(record, it.fingerprint)
        }
    }

    /** Sent once it reached the mesh. Otherwise relays decide, if there is any to use. */
    private fun initialStatus(
        sealed: SealedMessage,
        canUseRelays: Boolean = true
    ): DeliveryStatus = when {
        sealed.isOnMesh || !sealed.hasOtherMembers -> DeliveryStatus.Sent
        sealed.others.isNotEmpty() && canUseRelays -> DeliveryStatus.Sending
        else -> notDelivered()
    }

    private fun appendOwn(sealed: SealedMessage, content: String, status: DeliveryStatus) {
        environment.appendMessage(
            sealed.record.group.peerID,
            BitchatMessage(
                id = sealed.messageID,
                sender = environment.nickname,
                content = content,
                timestamp = Date(sealed.timestampMs),
                isPrivate = true,
                recipientNickname = sealed.record.group.name,
                senderPeerID = environment.myPeerID,
                deliveryStatus = status,
                author = MessageAuthor.Me
            )
        )
    }

    /** Our own radar shows what we sent, as the other members see it. */
    private fun recordOwn(sealed: SealedMessage, crew: CrewTelemetry) {
        val ownFingerprint = environment.myFingerprint() ?: return
        crewRadar.record(
            sealed.record.group.peerID,
            ownFingerprint,
            environment.nickname,
            crew,
            sealed.timestampMs
        )
    }

    private fun enqueue(sealed: SealedMessage) {
        if (sealed.others.isEmpty()) return
        reportDropped(
            outbox.add(
                OutboxMessage(
                    sealed.record.group.peerID,
                    sealed.messageID,
                    sealed.record.group.epoch,
                    SealedPayload(sealed.payload),
                    waiting = sealed.others.associateWith { 0 },
                    sentOverMesh = sealed.isOnMesh,
                    confirmedByRelay = false,
                    createdAtMs = sealed.timestampMs
                )
            )
        )
        flush()
    }

    /**
     * Offers a message with our coordinates to every relay route once, without retries. A shown
     * message counts as sent once one relay accepted it, and as failed if none did and nobody
     * was on the mesh.
     */
    private fun sendOnceOverNostr(
        sealed: SealedMessage,
        recipients: List<Pair<String, String>>,
        messageHasText: Boolean
    ) {
        if (recipients.isEmpty()) return
        val sentOn = connection
        // Only a shown message whose status still depends on the relays is reported.
        val reportsStatus = messageHasText && !sealed.isOnMesh
        if (reportsStatus) awaitingRelays += sealed.messageID
        var remaining = recipients.size
        val conversationID = sealed.record.group.peerID
        recipients.forEach { (fingerprint, pubkeyHex) ->
            environment.sendEphemeralMessageViaNostr(
                conversationID, sealed.payload, pubkeyHex, fingerprint
            ) { isAccepted ->
                if (sentOn != connection) return@sendEphemeralMessageViaNostr
                remaining -= 1
                if (!reportsStatus || sealed.messageID !in awaitingRelays) {
                    return@sendEphemeralMessageViaNostr
                }
                if (isAccepted) {
                    awaitingRelays -= sealed.messageID
                    environment.setDeliveryStatus(sealed.messageID, DeliveryStatus.Sent)
                } else if (remaining == 0) {
                    awaitingRelays -= sealed.messageID
                    environment.setDeliveryStatus(sealed.messageID, notDelivered())
                }
            }
        }
    }

    /** Recipient fingerprint and relay key pairs for unblocked other members, when relays are connected. */
    private fun relayRecipients(sealed: SealedMessage): List<Pair<String, String>> {
        if (!environment.isNostrConnected) return emptyList()
        return sealed.others.mapNotNull { fingerprint ->
            sealed.record.group.member(fingerprint)
                ?.let(environment::nostrPubkeyHex)
                ?.takeIf { environment.isNostrRecipientAllowed(fingerprint, it) }
                ?.let { fingerprint to it }
        }.distinctBy { it.second }
    }

    private fun notDelivered() =
        DeliveryStatus.Failed(environment.text(GroupText.MESSAGE_NOT_DELIVERED))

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
