package com.bitchat.android.groups

import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.miniapps.MiniAppFrame
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.model.ReactionHistory
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.service.notifications.NotificationTextUtils
import java.util.Date

/**
 * Opens incoming group messages. Ones that cannot be opened yet wait briefly for an invite or a
 * new key, and the group's admins are asked for that key.
 *
 * Nothing confirms delivery over the mesh, so a member who holds a message they cannot open is
 * the one who knows a state went missing. They keep asking, with growing pauses, until the key
 * arrives or the message expires.
 */
class GroupInbox(
    private val store: GroupStore,
    private val environment: GroupEnvironment,
    private val crewRadar: CrewRadarStore,
    private val onRouteLearned: () -> Unit
) {
    private class Waiting(
        val conversationID: String,
        val epoch: Long,
        val payload: ByteArray,
        val viaNostr: Boolean,
        val expiresAtMs: Long
    )

    /** One shared queue for groups we may be about to join, and one for each group we are in. */
    private val awaitingInvite = ArrayDeque<Waiting>()
    private val awaitingKey = mutableMapOf<String, ArrayDeque<Waiting>>()
    private val lastKeySyncMs = mutableMapOf<Pair<String, String>, Long>()
    /** When to ask the admins of each group again, and how many times we have asked. */
    private val keyRetries = mutableMapOf<String, KeyRetry>()
    /** Deduplicates textless check-ins that are not appended to the conversation history. */
    /** Conversation and message ID. */
    private val seenAppFrames = LinkedHashSet<Pair<String, String>>()
    private val seenTextlessCheckIns = mutableMapOf<String, ArrayDeque<String>>()
    private var retryTimer: GroupEnvironment.Cancellable? = null
    private var retryTimerAtMs = Long.MAX_VALUE

    private class KeyRetry(val attempt: Int, val atMs: Long)

    fun onMessage(payload: ByteArray, viaNostr: Boolean) {
        val envelope = GroupMessageEnvelope.decode(payload) ?: return
        val conversationID = GroupIds.peerID(envelope.groupID)
        val waiting = Waiting(
            conversationID, envelope.epoch, payload, viaNostr, environment.nowMs + WAIT_MS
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
        deliver(plaintext, record, viaNostr)
    }

    /** Retries what can be opened now that a state was accepted. */
    fun onStateAccepted(conversationID: String) {
        lastKeySyncMs.keys.removeAll { it.first == conversationID }
        keyRetries.remove(conversationID)
        val epoch = store.group(conversationID)?.epoch ?: return
        val ready = mutableListOf<Waiting>()
        awaitingInvite.removeAll { it.conversationID == conversationID && ready.add(it) }
        awaitingKey.remove(conversationID)?.let { queue ->
            val (later, now) = queue.partition { it.epoch > epoch }
            ready += now
            if (later.isNotEmpty()) awaitingKey[conversationID] = ArrayDeque(later)
        }
        ready.filter { it.epoch == epoch && it.expiresAtMs > environment.nowMs }
            .forEach { onMessage(it.payload, viaNostr = it.viaNostr) }
        // Messages for an even newer epoch still need asking about.
        awaitingKey[conversationID]?.let { scheduleKeyRetry(conversationID) }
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
        keyRetries.remove(conversationID)
        seenTextlessCheckIns.remove(conversationID)
    }

    fun clear() {
        seenAppFrames.clear()
        awaitingInvite.clear()
        awaitingKey.clear()
        lastKeySyncMs.clear()
        keyRetries.clear()
        seenTextlessCheckIns.clear()
        retryTimer?.cancel()
        retryTimer = null
        retryTimerAtMs = Long.MAX_VALUE
    }

    /**
     * Anyone nearby can record a packet and send it again later. What a mini app has said is numbered,
     * but that someone is gone, and what counts only for a moment, would seem to be true once more.
     */
    private fun isRepeated(plaintext: GroupMessagePlaintext, conversationID: String, frame: ByteArray): Boolean {
        if (!seenAppFrames.add(conversationID to plaintext.messageID)) return true
        if (seenAppFrames.size > MAX_SEEN_APP_FRAMES) seenAppFrames.remove(seenAppFrames.first())
        if (environment.nowMs - plaintext.timestampMs <= MAX_MOMENT_AGE_MS) return false
        val body = MiniAppFrame.decode(frame)?.body
        return body is MiniAppFrame.Body.Gone || body is MiniAppFrame.Body.Live
    }

    private fun deliver(plaintext: GroupMessagePlaintext, record: GroupRecord, viaNostr: Boolean) {
        val group = record.group
        // Holding the group key does not make someone the author of a message.
        val member = group.memberWithSigningKey(plaintext.senderSigningKey) ?: return
        if (member.fingerprint == environment.myFingerprint()) return
        if (environment.isBlocked(member.fingerprint)) return
        learnRoute(plaintext, member, record)

        val nowMs = environment.nowMs
        if (plaintext.timestampMs !in 0..nowMs + MAX_CLOCK_SKEW_MS) return
        plaintext.appFrame?.let {
            if (isRepeated(plaintext, group.peerID, it)) return
            return environment.onMiniAppFrame(group.peerID, member.fingerprint, it)
        }

        val timestampMs = minOf(plaintext.timestampMs, nowMs)
        val sender = PeerNickname.clean(member.nickname)
            ?: PeerNickname.orAnonymous(plaintext.senderNickname, member.fingerprint)
        val crew = plaintext.crew
        val isLatestCheckIn = crew != null &&
            crewRadar.record(group.peerID, member.fingerprint, sender, crew, timestampMs)
        // One that expired or was overtaken by a newer one says nothing about the member any more.
        val checkIn = crew?.checkIn?.takeIf { isLatestCheckIn }
        val notifyCheckIn = { latest: CrewCheckInPayload ->
            environment.notifyCrewCheckIn(
                conversationID = group.peerID,
                groupName = group.name,
                senderNickname = sender,
                senderFingerprint = member.fingerprint,
                checkIn = latest,
                hasLocation = crew?.location != null
            )
        }
        val withinNotifyWindow = nowMs - timestampMs <= NOTIFICATION_WINDOW_MS
        // A Crew Mode pin alone has no text and only updates the radar. A textless check-in still
        // alerts the crew while it is live on the radar so a minimal sender cannot drop a notice.
        if (plaintext.content.isBlank()) {
            if (checkIn != null && recordTextlessCheckIn(group.peerID, plaintext.messageID)) {
                notifyCheckIn(checkIn)
            }
            return
        }
        // Voice notes arrive as a reference to a file, whose text holds its key and is never shown.
        val type = RemoteMediaReference.messageTypeOf(plaintext.content)
        val message = BitchatMessage(
            id = plaintext.messageID,
            sender = sender,
            content = plaintext.content,
            type = type,
            timestamp = Date(timestampMs),
            isPrivate = true,
            recipientNickname = group.name,
            senderPeerID = member.fingerprint.take(BitchatGroup.SENDER_ID_LENGTH),
            // A reference keeps its shared ID once the content becomes a local path.
            wireMessageID = plaintext.messageID.takeIf { type != BitchatMessageType.Message }
        )
        val isFreshWalkieVoice = type == BitchatMessageType.Audio &&
            message.remoteMedia != null &&
            (nowMs - timestampMs) <= WALKIE_LIVE_MAX_AGE_MS &&
            when {
                plaintext.walkiePtt != null ->
                    plaintext.walkiePtt.isAutoplayPtt &&
                        plaintext.walkiePtt.durationMs <= WALKIE_MAX_AUTOPLAY_DURATION_MS
                plaintext.hasWalkiePttExtension -> false
                else -> LiveVoiceManager.burstIDFromVoiceFileName(message.mediaFileName) != null
            }
        val triggerInternetWalkie: ((BitchatMessage) -> Unit)? = if (isFreshWalkieVoice) {
            { targetMessage ->
                environment.onInternetWalkieVoice(
                    conversationID = group.peerID,
                    groupName = group.name,
                    message = targetMessage,
                    walkiePtt = plaintext.walkiePtt,
                    viaNostr = viaNostr,
                    isUnsolicitedGroup = record.isUnsolicited,
                    senderFingerprint = member.fingerprint
                )
            }
        } else {
            null
        }
        val absorbed = environment.absorbLiveVoice(
            group.peerID,
            message,
            onIncompleteRecovery = triggerInternetWalkie
        )
        val appended = !absorbed && environment.appendMessage(group.peerID, message)
        val isNew = absorbed || appended
        if (!absorbed && appended && triggerInternetWalkie != null) {
            triggerInternetWalkie(message)
        }
        if (!isNew) return
        if (checkIn != null) {
            notifyCheckIn(checkIn)
        } else if (!environment.isViewing(group.peerID) && withinNotifyWindow) {
            val text = notificationText(message, group.peerID) ?: return
            environment.notifyGroupMessage(group.peerID, group.name, sender, text)
        }
    }

    private fun recordTextlessCheckIn(conversationID: String, messageID: String): Boolean {
        val seen = seenTextlessCheckIns.getOrPut(conversationID, ::ArrayDeque)
        if (messageID in seen) return false
        if (seen.size >= MAX_SEEN_TEXTLESS_CHECK_INS) seen.removeFirst()
        seen.addLast(messageID)
        return true
    }

    /** What a notification says about [message], or null for a reaction taken back. */
    private fun notificationText(message: BitchatMessage, conversationID: String): String? {
        val conversation = environment.conversation(conversationID)
        val isOwn = { it: BitchatMessage -> it.isFromSelf(environment.myPeerID) }
        if (ReactionHistory.isRemoval(message, conversation, isOwn, isGroup = true)) return null
        return NotificationTextUtils.buildPrivateMessagePreview(message, environment.previewLabels)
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
        askAdmins(record, waiting.epoch)
        scheduleKeyRetry(waiting.conversationID)
    }

    private fun askAdmins(record: GroupRecord, observedEpoch: Long) {
        val ownFingerprint = environment.myFingerprint()
        record.group.allAdmins.filter { it != ownFingerprint }.forEach { admin ->
            requestKey(record, observedEpoch, admin, ignoreCooldown = false)
        }
    }

    /** The answer to a request can be lost like the state itself, so ask again later. */
    private fun scheduleKeyRetry(conversationID: String) {
        if (conversationID in keyRetries) return
        keyRetries[conversationID] = KeyRetry(0, environment.nowMs + FIRST_KEY_RETRY_MS)
        startRetryTimer()
    }

    private fun retryKeyRequests() {
        val nowMs = environment.nowMs
        keyRetries.toMap().forEach { (conversationID, retry) ->
            if (retry.atMs > nowMs) return@forEach
            val queue = awaitingKey[conversationID]?.apply { removeExpired() }
            val record = store.record(conversationID)
            val newest = queue?.maxOfOrNull { it.epoch }
            if (record == null || newest == null) {
                keyRetries.remove(conversationID)
                return@forEach
            }
            askAdmins(record, newest)
            val attempt = retry.attempt + 1
            keyRetries[conversationID] = KeyRetry(attempt, nowMs + (FIRST_KEY_RETRY_MS shl attempt))
        }
        startRetryTimer()
    }

    private fun startRetryTimer() {
        val atMs = keyRetries.values.minOfOrNull { it.atMs } ?: return
        if (retryTimer != null && retryTimerAtMs <= atMs) return
        retryTimer?.cancel()
        retryTimerAtMs = atMs
        retryTimer = environment.schedule((atMs - environment.nowMs).coerceAtLeast(0)) {
            retryTimer = null
            retryTimerAtMs = Long.MAX_VALUE
            retryKeyRequests()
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
            environment.sendStateViaNostr(request, PendingState.KEY_UPDATE, it, group.peerID) {}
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
        /** Doubles after each try, so a message waiting [WAIT_MS] asks again after 10 and 30 s. */
        private const val FIRST_KEY_RETRY_MS = 10_000L
        private const val MAX_CLOCK_SKEW_MS = 120_000L
        private const val MAX_SEEN_APP_FRAMES = 2_000
        private const val MAX_MOMENT_AGE_MS = 10 * 60 * 1_000L
        private const val NOTIFICATION_WINDOW_MS = 24 * 60 * 60 * 1000L
        internal const val WALKIE_LIVE_MAX_AGE_MS = 45_000L
        internal const val WALKIE_MAX_AUTOPLAY_DURATION_MS = 65_000L
        private const val MAX_SEEN_TEXTLESS_CHECK_INS = 64
    }
}
