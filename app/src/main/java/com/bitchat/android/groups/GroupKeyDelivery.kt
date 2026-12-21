package com.bitchat.android.groups

/**
 * Gets the current group state to every member who is owed it.
 *
 * A member stays owed, across restarts, until the state was sent over an authenticated mesh
 * session or a relay accepted it. Relay attempts back off separately for each member and state,
 * and start afresh after a reconnect.
 *
 * Nothing confirms delivery over the mesh. A link can drop while a state is on its way, and a
 * session can be replaced while it is being read. A member who then sees a message they cannot
 * open asks for the state until they have it, and each new request is answered. People who were
 * removed learn it the same way. As a shortcut, members who come back into range also get the
 * current state again over the mesh.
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

    private class Answers(val newestRequestMs: Long, val sentAtMs: List<Long>)

    private class RemovedMember(
        val member: GroupMember,
        val group: BitchatGroup,
        var notice: ByteArray?
    )

    private val inFlight = mutableMapOf<Recipient, Attempt>()
    /** People removed from groups we administer since the app started. Kept in memory only. */
    private val removed = LinkedHashMap<Recipient, RemovedMember>()
    /** When each member last got a state again on their return. */
    private val lastReplayMs = mutableMapOf<Recipient, Long>()
    /** The newest request answered for each person, and when recent answers were sent. */
    private val answered = mutableMapOf<Recipient, Answers>()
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
    }

    fun onRelaysDisconnected() {
        connection += 1
        inFlight.clear()
        retries.clear()
        timer?.cancel()
        timer = null
        timerAtMs = Long.MAX_VALUE
    }

    fun onRosterChanged(group: BitchatGroup) {
        removed.keys.removeAll { it.conversationID == group.peerID && group.isMember(it.fingerprint) }
    }

    fun removeGroup(conversationID: String) {
        inFlight.keys.removeAll { it.conversationID == conversationID }
        retries.keys.removeAll { it.conversationID == conversationID }
        removed.keys.removeAll { it.conversationID == conversationID }
        lastReplayMs.keys.removeAll { it.conversationID == conversationID }
        answered.keys.removeAll { it.conversationID == conversationID }
    }

    /**
     * Answers a member who saw a message they could not open. Each new request gets an answer,
     * because the previous answer may have been lost. Their senders control how many requests
     * they make, so answers are limited well above what members send on their own.
     */
    fun onKeySyncRequest(request: GroupKeySyncRequest, senderFingerprint: String) {
        if (senderFingerprint != request.requesterFingerprint) return
        val record = store.record(GroupIds.peerID(request.groupID)) ?: return
        if (environment.isBlocked(senderFingerprint) || !isAdmin(record)) return
        val recipient = Recipient(record.group.peerID, senderFingerprint)
        val member = record.group.member(senderFingerprint)
        if (member == null) {
            // Someone we removed who missed the notice. Resend only the frozen removal-epoch notice.
            val former = removed[recipient] ?: return
            if (request.verify(former.member.signingKey) && mayAnswer(recipient, request)) {
                val notice = former.notice
                    ?: signedState(former.group, REMOVAL_NOTICE_KEY)?.also { former.notice = it }
                    ?: return
                deliverRemovalNotice(former.member, notice)
            }
            return
        }
        if (request.currentEpoch > record.group.epoch) return
        if (!request.verify(member.signingKey) || !mayAnswer(recipient, request)) return
        val owed = store.update(record.group.peerID) {
            if (senderFingerprint in it.pending) it
            else it.copy(pending = it.pending + (senderFingerprint to PendingState.KEY_UPDATE))
        } ?: return
        send(owed, owed.pending.filterKeys { it == senderFingerprint })
    }

    /**
     * Tells a removed member that they are out. The notice is snapshotted once at the removal epoch
     * with the reserved removal-notice key and only the founder and signer (no other members or
     * Nostr routes), so retries never leak post-removal roster or routing changes and survive
     * transient signing failures.
     */
    fun notifyRemoved(member: GroupMember, record: GroupRecord) {
        val stripped = strippedRemovalGroup(record) ?: return
        val notice = signedState(stripped, REMOVAL_NOTICE_KEY)
        val recipient = Recipient(record.group.peerID, member.fingerprint)
        removed.remove(recipient)
        removed[recipient] = RemovedMember(member, stripped, notice)
        while (removed.size > MAX_REMEMBERED_REMOVALS) removed.remove(removed.keys.first())
        if (notice != null) deliverRemovalNotice(member, notice)
    }

    private fun strippedRemovalGroup(record: GroupRecord): BitchatGroup? {
        val ownFingerprint = environment.myFingerprint() ?: return null
        val creator = record.group.creator ?: return null
        val signer = record.group.member(ownFingerprint) ?: return null
        val minimalMembers = listOf(creator, signer)
            .distinctBy { it.fingerprint }
            .map { it.copy(nostrPubkeyHex = null) }
        return record.group.copy(
            members = minimalMembers,
            adminFingerprints = minimalMembers.map { it.fingerprint },
            crewModeEnabled = false
        )
    }

    private fun deliverRemovalNotice(member: GroupMember, notice: ByteArray) {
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
        val recipient = Recipient(record.group.peerID, fingerprint)
        val nowMs = environment.nowMs
        val lastMs = lastReplayMs[recipient]
        if (lastMs != null && nowMs - lastMs < REPLAY_INTERVAL_MS) return
        lastReplayMs[recipient] = nowMs
        val payload = signedState(record.group, record.key) ?: return
        environment.sendState(payload, PendingState.KEY_UPDATE, peerID)
    }

    /**
     * A request is new if it is newer than the last one answered. The same request can arrive
     * over the mesh and over Nostr.
     */
    private fun mayAnswer(recipient: Recipient, request: GroupKeySyncRequest): Boolean {
        val nowMs = environment.nowMs
        val previous = answered[recipient]
        if (previous != null && request.timestampMs <= previous.newestRequestMs) return false
        val recent = previous?.sentAtMs.orEmpty().filter { nowMs - it < ANSWER_WINDOW_MS }
        if (recent.size >= MAX_ANSWERS_PER_WINDOW) return false
        answered[recipient] = Answers(request.timestampMs, recent + nowMs)
        return true
    }

    private fun publish(payload: ByteArray, recipient: Recipient, attempt: Attempt) {
        inFlight[recipient] = attempt
        val sentOn = connection
        environment.sendStateViaNostr(
            payload = payload,
            kind = attempt.kind,
            pubkeyHex = attempt.pubkeyHex,
            conversationID = recipient.conversationID
        ) { accepted ->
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
        /**
         * Smallest non-zero key, reserved exclusively for removal notices so a frozen notice
         * always settles a same-epoch race against any active group key.
         */
        internal val REMOVAL_NOTICE_KEY = GroupKey(
            ByteArray(BitchatGroup.KEY_LENGTH).also { it[it.lastIndex] = 1 }
        )
        private const val MAX_REMEMBERED_REMOVALS = 256
        /** Links that flap must not repeat the state on every return. */
        private const val REPLAY_INTERVAL_MS = 10_000L
        /**
         * A member asks at most every 10 seconds for each admin, plus once when the admin comes
         * back into range. Six answers a minute leaves room for that and stops a flood.
         */
        private const val MAX_ANSWERS_PER_WINDOW = 6
        private const val ANSWER_WINDOW_MS = 60_000L
        private const val FIRST_RETRY_MS = 15_000L
        private const val MAX_RETRY_MS = 300_000L
    }
}
