package com.bitchat.android.groups

import com.bitchat.android.R
import com.bitchat.android.model.BitchatMessage
import java.util.Date

/**
 * Opens incoming group messages. Ones that cannot be opened yet wait briefly for an invite or a
 * new key, and the group's admins are asked for that key.
 */
internal class GroupInbox(
    private val store: GroupStore,
    private val environment: GroupEnvironment,
    private val onRouteLearned: () -> Unit
) {
    private class Waiting(
        val conversationID: String,
        val epoch: Long,
        val payload: ByteArray,
        val expiresAtMs: Long
    )

    /** One shared queue for groups we may be about to join, and one for each group we are in. */
    private val awaitingInvite = ArrayDeque<Waiting>()
    private val awaitingKey = mutableMapOf<String, ArrayDeque<Waiting>>()
    private val lastKeySyncMs = mutableMapOf<Pair<String, String>, Long>()

    fun onMessage(payload: ByteArray, viaNostr: Boolean) {
        val envelope = GroupMessageEnvelope.decode(payload) ?: return
        val conversationID = GroupIds.peerID(envelope.groupID)
        val waiting = Waiting(
            conversationID, envelope.epoch, payload, environment.nowMs + WAIT_MS
        )
        val record = store.record(conversationID)
        if (record == null) {
            // On the mesh everyone relays everyone's messages. Only a message addressed to us
            // can mean that an invite is on its way.
            val departedEpoch = store.departedEpoch(conversationID) ?: 0
            if (viaNostr && envelope.epoch > departedEpoch) awaitingInvite.enqueue(waiting)
            return
        }
        if (envelope.epoch < record.group.epoch) return
        if (envelope.epoch > record.group.epoch) return waitForKey(waiting, record)
        val plaintext = try {
            GroupCrypto.openMessage(envelope, record.key.bytes)
        } catch (_: GroupCryptoException.DecryptionFailed) {
            // Two admins rotated at once and we hold the key that lost.
            return waitForKey(waiting, record)
        } catch (_: GroupCryptoException) {
            return
        }
        deliver(plaintext, record)
    }

    /** Retries what can be opened now that a state was accepted. */
    fun onStateAccepted(conversationID: String) {
        lastKeySyncMs.keys.removeAll { it.first == conversationID }
        val epoch = store.group(conversationID)?.epoch ?: return
        val ready = mutableListOf<Waiting>()
        awaitingInvite.removeAll { it.conversationID == conversationID && ready.add(it) }
        awaitingKey.remove(conversationID)?.let { queue ->
            val (later, now) = queue.partition { it.epoch > epoch }
            ready += now
            if (later.isNotEmpty()) awaitingKey[conversationID] = ArrayDeque(later)
        }
        ready.filter { it.epoch == epoch && it.expiresAtMs > environment.nowMs }
            .forEach { onMessage(it.payload, viaNostr = false) }
    }

    /** Asks an admin who just came into range for keys we are missing. */
    fun onPeerConnected(fingerprint: String) {
        awaitingKey.toMap().forEach { (conversationID, queue) ->
            queue.removeExpired()
            val record = store.record(conversationID) ?: return@forEach
            val newest = queue.maxOfOrNull { it.epoch } ?: return@forEach
            if (record.group.isAdmin(fingerprint)) {
                requestKey(record, newest, fingerprint, ignoreCooldown = true)
            }
        }
    }

    fun removeGroup(conversationID: String) {
        awaitingKey.remove(conversationID)
        awaitingInvite.removeAll { it.conversationID == conversationID }
        lastKeySyncMs.keys.removeAll { it.first == conversationID }
    }

    fun clear() {
        awaitingInvite.clear()
        awaitingKey.clear()
        lastKeySyncMs.clear()
    }

    private fun deliver(plaintext: GroupMessagePlaintext, record: GroupRecord) {
        val group = record.group
        // Holding the group key does not make someone the author of a message.
        val member = group.memberWithSigningKey(plaintext.senderSigningKey) ?: return
        if (member.fingerprint == environment.myFingerprint()) return
        if (environment.isBlocked(member.fingerprint)) return
        learnRoute(plaintext, member, record)

        val nowMs = environment.nowMs
        if (plaintext.timestampMs !in 0..nowMs + MAX_CLOCK_SKEW_MS) return
        // iOS Crew Mode sends location updates as messages without text.
        if (plaintext.content.isBlank()) return

        val timestampMs = minOf(plaintext.timestampMs, nowMs)
        val sender = member.nickname.ifBlank { plaintext.senderNickname }
        val isNew = environment.appendMessage(
            group.peerID,
            BitchatMessage(
                id = plaintext.messageID,
                sender = sender,
                content = plaintext.content,
                timestamp = Date(timestampMs),
                isPrivate = true,
                recipientNickname = group.name,
                senderPeerID = member.fingerprint.take(16)
            )
        )
        if (isNew && !environment.isViewing(group.peerID) &&
            nowMs - timestampMs <= NOTIFICATION_WINDOW_MS
        ) {
            environment.notify(
                group.peerID,
                environment.text(R.string.group_notification_title, sender, group.name),
                plaintext.content
            )
        }
    }

    private fun learnRoute(
        plaintext: GroupMessagePlaintext,
        member: GroupMember,
        record: GroupRecord
    ) {
        val pubkeyHex = plaintext.senderNostrPubkeyHex ?: return
        val belongsToSomeoneElse = record.group.members.any {
            it.fingerprint != member.fingerprint &&
                environment.favoriteNostrPubkeyHex(it.fingerprint) == pubkeyHex
        }
        if (belongsToSomeoneElse) return
        if (store.recordVerifiedRoute(record.group.peerID, member, pubkeyHex)) onRouteLearned()
    }

    private fun waitForKey(waiting: Waiting, record: GroupRecord) {
        awaitingKey.getOrPut(waiting.conversationID, ::ArrayDeque).enqueue(waiting)
        val ownFingerprint = environment.myFingerprint()
        record.group.allAdmins.filter { it != ownFingerprint }.forEach { admin ->
            requestKey(record, waiting.epoch, admin, ignoreCooldown = false)
        }
    }

    private fun requestKey(
        record: GroupRecord,
        observedEpoch: Long,
        admin: String,
        ignoreCooldown: Boolean
    ) {
        val group = record.group
        val ownFingerprint = environment.myFingerprint() ?: return
        if (environment.isBlocked(admin)) return
        val nowMs = environment.nowMs
        val target = group.peerID to admin
        val lastMs = lastKeySyncMs[target]
        if (!ignoreCooldown && lastMs != null && nowMs - lastMs < KEY_SYNC_COOLDOWN_MS) return

        val peerID = environment.connectedPeerID(admin)
        // Once a session is up, onPeerConnected asks again.
        if (peerID == null) environment.requestSession(admin)
        val pubkeyHex = group.member(admin)
            ?.let(environment::nostrPubkeyHex)
            ?.takeIf { environment.isNostrConnected }
        if (peerID == null && pubkeyHex == null) return

        val request = GroupKeySyncRequest.makeSigned(
            group.groupID, group.epoch, observedEpoch, ownFingerprint, nowMs, environment::sign
        )?.encode() ?: return
        lastKeySyncMs[target] = nowMs
        peerID?.let { environment.sendState(request, PendingState.KEY_UPDATE, it) }
        pubkeyHex?.let {
            environment.sendStateViaNostr(request, PendingState.KEY_UPDATE, it) {}
        }
    }

    private fun ArrayDeque<Waiting>.enqueue(waiting: Waiting) {
        removeExpired()
        if (waiting.payload.size > MAX_WAITING_BYTES) return
        if (any { it.payload.contentEquals(waiting.payload) }) return
        if (size >= MAX_WAITING) removeFirst()
        // Group IDs are readable on the mesh, so strangers can send messages that end up here.
        val queued = awaitingInvite.asSequence() + awaitingKey.values.asSequence().flatten()
        if (queued.sumOf { it.payload.size } + waiting.payload.size > MAX_TOTAL_WAITING_BYTES) return
        addLast(waiting)
    }

    private fun ArrayDeque<Waiting>.removeExpired() {
        val nowMs = environment.nowMs
        removeAll { it.expiresAtMs <= nowMs }
    }

    companion object {
        const val MAX_WAITING = 32
        private const val MAX_WAITING_BYTES = 64 * 1024
        private const val MAX_TOTAL_WAITING_BYTES = 4 * 1024 * 1024
        private const val WAIT_MS = 60_000L
        private const val KEY_SYNC_COOLDOWN_MS = 10_000L
        private const val MAX_CLOCK_SKEW_MS = 120_000L
        private const val NOTIFICATION_WINDOW_MS = 24 * 60 * 60 * 1000L
    }
}
