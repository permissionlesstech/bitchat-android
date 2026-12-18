package com.bitchat.android.groups

import java.security.SecureRandom

/**
 * Gets the current group state to every member who is owed it.
 *
 * A member stays owed, across restarts, until the state was sent over an authenticated mesh
 * session or a relay accepted it. Relay attempts back off separately for each member and state,
 * and start afresh after a reconnect.
 *
 * Nothing confirms delivery over the mesh. A link can drop while a state is on its way, and a
 * session can be stale after the other phone restarted. Whoever comes back into range therefore
 * gets the current state again, and people who were removed get their notice again.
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
    /** People removed from groups we administer since the app started. Kept in memory only. */
    private val removed = LinkedHashMap<Recipient, GroupMember>()
    /** When each recipient last got a state or removal notice they should already have. */
    private val lastResendMs = mutableMapOf<Recipient, Long>()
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
            if (!record.group.isMember(fingerprint)) return@forEach
            val kind = record.pending[fingerprint]
            if (kind != null) send(record, mapOf(fingerprint to kind))
            else replay(record, fingerprint)
        }
        removed.filterKeys { it.fingerprint == fingerprint }.forEach { (recipient, member) ->
            store.record(recipient.conversationID)?.let { resendRemovalNotice(member, it) }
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
        removed.keys.removeAll { it.conversationID == conversationID }
        lastResendMs.keys.removeAll { it.conversationID == conversationID }
    }

    /** Answers a member who saw a message they could not open. */
    fun onKeySyncRequest(request: GroupKeySyncRequest, senderFingerprint: String) {
        if (senderFingerprint != request.requesterFingerprint) return
        val record = store.record(GroupIds.peerID(request.groupID)) ?: return
        if (environment.isBlocked(senderFingerprint)) return
        val member = record.group.member(senderFingerprint)
        if (member == null) {
            // Someone we removed who missed the notice.
            val former = removed[Recipient(record.group.peerID, senderFingerprint)] ?: return
            if (request.verify(former.signingKey)) resendRemovalNotice(former, record)
            return
        }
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
        val recipient = Recipient(record.group.peerID, member.fingerprint)
        removed.remove(recipient)
        removed[recipient] = member
        while (removed.size > MAX_REMEMBERED_REMOVALS) removed.remove(removed.keys.first())
        sendRemovalNotice(member, record)
    }

    /**
     * Repeats a removal notice that may have been lost. Each one is a signature and a relay
     * event, and a removed member controls how often they reconnect or ask, so it is limited.
     */
    private fun resendRemovalNotice(member: GroupMember, record: GroupRecord) {
        if (!isAdmin(record) || record.group.isMember(member.fingerprint)) {
            removed.remove(Recipient(record.group.peerID, member.fingerprint))
            return
        }
        if (mayResend(Recipient(record.group.peerID, member.fingerprint))) {
            sendRemovalNotice(member, record)
        }
    }

    private fun sendRemovalNotice(member: GroupMember, record: GroupRecord) {
        if (!isAdmin(record) || record.group.isMember(member.fingerprint)) {
            removed.remove(Recipient(record.group.peerID, member.fingerprint))
            return
        }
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

    /** Sends a state the member should already have, over the mesh only. */
    private fun replay(record: GroupRecord, fingerprint: String) {
        if (!isAdmin(record) || fingerprint == environment.myFingerprint()) return
        val peerID = environment.connectedPeerID(fingerprint) ?: return
        if (!mayResend(Recipient(record.group.peerID, fingerprint))) return
        val payload = signedState(record.group, record.key) ?: return
        environment.sendState(payload, PendingState.KEY_UPDATE, peerID)
    }

    private fun mayResend(recipient: Recipient): Boolean {
        val nowMs = environment.nowMs
        val lastMs = lastResendMs[recipient]
        if (lastMs != null && nowMs - lastMs < RESEND_INTERVAL_MS) return false
        lastResendMs[recipient] = nowMs
        return true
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
        private const val MAX_REMEMBERED_REMOVALS = 256
        /** Links that flap must not repeat a state or removal notice on every return. */
        private const val RESEND_INTERVAL_MS = 10_000L
        private const val FIRST_RETRY_MS = 15_000L
        private const val MAX_RETRY_MS = 300_000L
    }
}
