package com.bitchat.android.groups

import java.security.SecureRandom

/**
 * Gets the current group state to every member who is owed it.
 *
 * A member stays owed, across restarts, until the state was sent over an authenticated mesh
 * session or a relay accepted it. Relay attempts back off separately for each member and state,
 * and start afresh after a reconnect.
 */
internal class GroupKeyDelivery(
    private val store: GroupStore,
    private val environment: GroupEnvironment
) {
    private data class Recipient(val conversationID: String, val fingerprint: String)

    /** What exactly was sent. An answer about anything else is out of date. */
    private data class Attempt(
        val epoch: Long,
        val key: GroupKey,
        val kind: PendingState,
        val pubkeyHex: String
    )

    private class Retry(val attempt: Attempt, val failures: Int, val notBeforeMs: Long)

    private val inFlight = mutableMapOf<Recipient, Attempt>()
    private val retries = mutableMapOf<Recipient, Retry>()
    private var connection = 0
    private var timer: GroupEnvironment.Cancellable? = null
    private var timerAtMs = Long.MAX_VALUE

    /** Sends the state to everyone who is owed it, over every transport that works right now. */
    fun flush(conversationID: String? = null) {
        val records = conversationID?.let { listOfNotNull(store.record(it)) }
            ?: store.records.toList()
        records.forEach { record ->
            if (record.pending.isNotEmpty()) send(record, record.pending)
        }
    }

    fun onPeerConnected(fingerprint: String) {
        store.records.toList().forEach { record ->
            val kind = record.pending[fingerprint] ?: return@forEach
            send(record, mapOf(fingerprint to kind))
        }
    }

    fun onRelaysDisconnected() {
        connection += 1
        inFlight.clear()
        retries.clear()
        timer?.cancel()
        timer = null
        timerAtMs = Long.MAX_VALUE
    }

    fun removeGroup(conversationID: String) {
        inFlight.keys.removeAll { it.conversationID == conversationID }
        retries.keys.removeAll { it.conversationID == conversationID }
    }

    /** Answers a member who saw a message they could not open. */
    fun onKeySyncRequest(request: GroupKeySyncRequest, senderFingerprint: String) {
        if (senderFingerprint != request.requesterFingerprint) return
        val record = store.record(GroupIds.peerID(request.groupID)) ?: return
        val member = record.group.member(senderFingerprint) ?: return
        if (environment.isBlocked(senderFingerprint)) return
        if (!isAdmin(record) || request.currentEpoch > record.group.epoch) return
        if (!request.verify(member.signingKey)) return
        val owed = store.update(record.group.peerID) {
            if (senderFingerprint in it.pending) it
            else it.copy(pending = it.pending + (senderFingerprint to PendingState.KEY_UPDATE))
        } ?: return
        send(owed, owed.pending.filterKeys { it == senderFingerprint })
    }

    /**
     * Tells a removed member that they are out. The notice carries a random throwaway key: they
     * must be able to verify the roster without learning the new group key.
     */
    fun notifyRemoved(member: GroupMember, record: GroupRecord) {
        val throwaway = GroupKey(
            ByteArray(BitchatGroup.KEY_LENGTH).also(SecureRandom()::nextBytes)
        )
        val notice = signedState(record.group, throwaway) ?: return
        environment.connectedPeerID(member.fingerprint)?.let {
            environment.sendState(notice, PendingState.KEY_UPDATE, it)
        }
        environment.nostrPubkeyHex(member)?.let {
            environment.sendStateViaNostr(notice, PendingState.KEY_UPDATE, it) {}
        }
    }

    private fun send(record: GroupRecord, recipients: Map<String, PendingState>) {
        if (!isAdmin(record)) return
        val conversationID = record.group.peerID
        val payload by lazy(LazyThreadSafetyMode.NONE) { signedState(record.group, record.key) }
        val delivered = mutableSetOf<String>()
        recipients.forEach { (fingerprint, kind) ->
            val member = record.group.member(fingerprint) ?: return@forEach
            val peerID = environment.connectedPeerID(fingerprint)
            if (peerID == null) {
                environment.requestSession(fingerprint)
            } else {
                environment.sendState(payload ?: return, kind, peerID)
                delivered += fingerprint
            }
            val pubkeyHex = environment.nostrPubkeyHex(member) ?: return@forEach
            if (!environment.isNostrConnected) return@forEach
            val recipient = Recipient(conversationID, fingerprint)
            val attempt = Attempt(record.group.epoch, record.key, kind, pubkeyHex)
            if (mayPublish(recipient, attempt)) publish(payload ?: return, recipient, attempt)
        }
        clearPending(conversationID, delivered)
    }

    private fun publish(payload: ByteArray, recipient: Recipient, attempt: Attempt) {
        inFlight[recipient] = attempt
        val sentOn = connection
        environment.sendStateViaNostr(payload, attempt.kind, attempt.pubkeyHex) { accepted ->
            if (sentOn != connection || inFlight[recipient] != attempt) return@sendStateViaNostr
            inFlight.remove(recipient)
            if (!isStillOwed(recipient, attempt)) {
                retries.remove(recipient)
            } else if (accepted) {
                clearPending(recipient.conversationID, setOf(recipient.fingerprint))
            } else if (environment.isNostrConnected) {
                scheduleRetry(recipient, attempt)
            }
        }
    }

    private fun isStillOwed(recipient: Recipient, attempt: Attempt): Boolean {
        val record = store.record(recipient.conversationID) ?: return false
        return record.group.epoch == attempt.epoch &&
            record.key == attempt.key &&
            record.pending[recipient.fingerprint] == attempt.kind
    }

    private fun mayPublish(recipient: Recipient, attempt: Attempt): Boolean {
        if (inFlight[recipient] == attempt) return false
        val retry = retries[recipient] ?: return true
        if (retry.attempt != attempt) {
            retries.remove(recipient)
            return true
        }
        return retry.failures < MAX_ATTEMPTS && environment.nowMs >= retry.notBeforeMs
    }

    private fun scheduleRetry(recipient: Recipient, attempt: Attempt) {
        val failures = (retries[recipient]?.failures ?: 0) + 1
        val delayMs = (FIRST_RETRY_MS shl (failures - 1)).coerceAtMost(MAX_RETRY_MS)
        val retry = Retry(attempt, failures, environment.nowMs + delayMs)
        retries[recipient] = retry
        if (failures < MAX_ATTEMPTS) startTimer(retry.notBeforeMs)
    }

    private fun startTimer(atMs: Long) {
        if (timerAtMs <= atMs) return
        timer?.cancel()
        timerAtMs = atMs
        timer = environment.schedule((atMs - environment.nowMs).coerceAtLeast(0)) {
            timer = null
            timerAtMs = Long.MAX_VALUE
            flush()
            retries.values.filter { it.failures < MAX_ATTEMPTS && it.notBeforeMs > environment.nowMs }
                .minOfOrNull { it.notBeforeMs }
                ?.let(::startTimer)
        }
    }

    private fun clearPending(conversationID: String, fingerprints: Set<String>) {
        if (fingerprints.isEmpty()) return
        store.update(conversationID) { it.copy(pending = it.pending - fingerprints) }
        fingerprints.forEach { retries.remove(Recipient(conversationID, it)) }
    }

    private fun isAdmin(record: GroupRecord): Boolean =
        environment.myFingerprint()?.let(record.group::isAdmin) == true

    private fun signedState(group: BitchatGroup, key: GroupKey): ByteArray? {
        val ownFingerprint = environment.myFingerprint() ?: return null
        return GroupStatePayload
            .makeSigned(group, key.bytes, ownFingerprint, environment::sign)
            ?.encode()
    }

    companion object {
        const val MAX_ATTEMPTS = 8
        private const val FIRST_RETRY_MS = 15_000L
        private const val MAX_RETRY_MS = 300_000L
    }
}
