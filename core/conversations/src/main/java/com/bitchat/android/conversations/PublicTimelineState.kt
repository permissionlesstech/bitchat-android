package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The public mesh timeline ("Nearby") and what is stored of it. The repository and whether it may
 * be written now are those of [privateState], as both share one database.
 *
 * Changes are made while holding [lock]. Functions named `Locked` expect the caller to hold it.
 */
internal class PublicTimelineState(
    private val lock: Any,
    private val ledger: MessageIdLedger,
    private val privateState: PrivateConversationState
) {
    // Public mesh timeline messages (non-channel)
    private val _publicMessages = MutableStateFlow<List<BitchatMessage>>(emptyList())
    val publicMessages: StateFlow<List<BitchatMessage>> = _publicMessages.asStateFlow()

    /** Restoring the public chat. Null until its history was asked for since the last [clearLocked]. */
    private class NearbyRestore {
        val done = CountDownLatch(1)
        var isCleared = false
        val removedIDs = mutableSetOf<String>()
    }

    @Volatile
    private var nearbyRestore: NearbyRestore? = null

    /** Rows that show a stream while it runs. What they refer to is still being written. */
    private val livePublicMessageIds = mutableSetOf<String>()

    /** Whether the user blocked the sender of a public message. The phone sets this. */
    @Volatile
    var isPublicSenderBlocked: (BitchatMessage) -> Boolean = { false }

    /** Null while a panic wipe forbids to store anything. */
    private val writableStore: NearbyStore?
        get() = if (privateState.writesSuspended) null else privateState.repository?.nearby

    /**
     * Shows a public message and keeps it for the next start. Returns false if it is a repetition
     * or its sender is blocked. [isLive] marks a stream that is still coming in, which is kept
     * once [upsertPublicMessage] brings the finished recording.
     */
    fun addPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean = synchronized(lock) {
        if (isBlocked(msg)) return false
        removeBridgedAliasesOfLocked(msg)
        if (isKnownPublicMessageLocked(msg)) return false
        val row = reconstructedRowOfLocked(msg)
        if (row != null) {
            // The whole recording takes the place of what the live stream left of it.
            rememberPublicMessageLocked(msg)
            forgetKeysLocked(setOf(msg.id))
            replacePublicRowLocked(
                msg.copy(id = row.id, timestamp = row.timestamp, sender = row.sender)
            )
            return false
        }
        rememberPublicMessageLocked(msg)
        appendToPublicTimeline(msg)
        if (isLive) {
            livePublicMessageIds.add(msg.id)
            writableStore?.reserve(msg.id)
        } else {
            recordNearbyLocked(msg)
        }
        true
    }

    private fun isBlocked(msg: BitchatMessage): Boolean =
        msg.author == MessageAuthor.Other && isPublicSenderBlocked(msg)

    /**
     * Whether a live stream must not show up in the public chat, because its sender is blocked, the
     * user cleared the chat while it ran, or its finished recording is already there. Whoever is
     * nearby may still want it passed on.
     */
    fun refusesPublicStream(senderPeerID: String, type: BitchatMessageType, streamID: String): Boolean =
        synchronized(lock) {
            ledger.hasPublicMessageKey(PublicMessageKeys.recording(senderPeerID, type, streamID)) ||
                isPublicSenderBlocked(
                    BitchatMessage(
                        sender = senderPeerID,
                        content = "",
                        type = type,
                        timestamp = Date(),
                        senderPeerID = senderPeerID
                    )
                )
        }

    private fun isKnownPublicMessageLocked(msg: BitchatMessage): Boolean {
        if (ledger.hasPublicMessage(msg.id)) return true
        if (PublicMessageKeys.content(msg)?.let(ledger::hasPublicMessageKey) == true) return true
        return msg.author == MessageAuthor.Other &&
            PublicMessageKeys.recording(msg)?.let(ledger::hasPublicMessageKey) == true
    }

    private fun rememberPublicMessageLocked(msg: BitchatMessage) {
        ledger.rememberPublicMessageID(msg.id)
        PublicMessageKeys.content(msg)?.let(ledger::rememberPublicMessageKey)
        // Packets of the stream may still come in after the finished recording, which has it all.
        if (!PublicMessageKeys.isReconstructed(msg)) {
            PublicMessageKeys.recording(msg)?.let(ledger::rememberPublicMessageKey)
        }
    }

    private fun reconstructedRowOfLocked(msg: BitchatMessage): BitchatMessage? {
        if (msg.author != MessageAuthor.Other || PublicMessageKeys.isReconstructed(msg)) return null
        val recording = PublicMessageKeys.recording(msg) ?: return null
        return _publicMessages.value.firstOrNull {
            it.id !in livePublicMessageIds && PublicMessageKeys.isReconstructed(it) &&
                PublicMessageKeys.recording(it) == recording
        }
    }

    // --- Stored public chat

    private fun recordNearbyLocked(msg: BitchatMessage) {
        // Notices of the app are about the moment they appear in, so they end with it.
        if (msg.isAppNotice) return
        writableStore?.record(msg, onEvicted = { evicted ->
            synchronized(lock) { dropPublicRowsLocked(evicted) }
        })
    }

    private fun forgetNearbyLocked(
        messageIDs: Set<String>,
        forgottenKeys: Set<String> = emptySet()
    ) {
        if (messageIDs.isEmpty()) return
        writableStore?.forget(messageIDs, forgottenKeys)
    }

    private fun forgetKeysLocked(keys: Set<String>) {
        writableStore?.forget(emptySet(), keys)
    }

    private fun dropPublicRowsLocked(messageIDs: Set<String>) {
        livePublicMessageIds.removeAll(messageIDs)
        messageIDs.forEach(ledger::releasePublicMessage)
        _publicMessages.value = _publicMessages.value.filterNot { it.id in messageIDs }
    }

    private fun replacePublicRowLocked(msg: BitchatMessage) {
        _publicMessages.value = _publicMessages.value.map { if (it.id == msg.id) msg else it }
        recordNearbyLocked(msg)
    }

    fun restoreNearbyHistory(repository: ConversationRepository) {
        val restore = synchronized(lock) {
            if (nearbyRestore != null) return
            NearbyRestore().also { nearbyRestore = it }
        }
        repository.nearby.load { snapshot ->
            try {
                applyNearbyHistory(restore, snapshot)
            } finally {
                restore.done.countDown()
            }
        }
    }

    private fun applyNearbyHistory(restore: NearbyRestore, snapshot: NearbySnapshot) {
        synchronized(lock) {
            if (nearbyRestore !== restore || privateState.writesSuspended) return
            snapshot.forgottenKeys.forEach {
                if (PublicMessageKeys.isDigest(it)) ledger.rememberPublicMessageKey(it)
                else ledger.rememberPublicMessageID(it)
            }
            // Not every transport waits for the history, so something forgotten may have come in.
            deletePublicRowsLocked(
                _publicMessages.value.filter { row ->
                    PublicMessageKeys.of(row).any { it in snapshot.forgottenKeys }
                }
            )
            if (restore.isCleared) {
                snapshot.messages.forEach(::rememberPublicMessageLocked)
                return
            }
            val (blocked, others) = snapshot.messages.partition(::isBlocked)
            deletePublicRowsLocked(blocked)
            showRestoredLocked(others.filterNot { it.id in restore.removedIDs })
        }
    }

    /** Puts [restored] ahead of what arrived in the meantime, without announcing any of it. */
    private fun showRestoredLocked(restored: List<BitchatMessage>) {
        val new = restored.filter { msg ->
            removeBridgedAliasesOfLocked(msg)
            !isKnownPublicMessageLocked(msg).also { isKnown ->
                if (!isKnown) rememberPublicMessageLocked(msg)
            }
        }
        if (new.isEmpty()) return
        val combined = new + _publicMessages.value
        val surplus = combined.dropLast(AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES)
        forgetNearbyLocked(
            surplus.mapTo(linkedSetOf()) { it.id },
            surplus.flatMapTo(linkedSetOf(), PublicMessageKeys::of)
        )
        ledger.releaseAllPublicMessages()
        _publicMessages.value =
            combined.drop(surplus.size).onEach { ledger.retainPublicMessage(it.id) }
    }

    /**
     * Waits until the stored public chat is back, so that a message a peer repeats right after
     * the start is recognised. Never call this on the main thread.
     */
    fun awaitNearbyHistory(timeoutMs: Long) {
        nearbyRestore?.done?.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Deletes what people sent whom the user has blocked by now. Unblocking does not undo this. */
    fun forgetBlockedPublicMessages() {
        synchronized(lock) {
            deletePublicRowsLocked(_publicMessages.value.filter(::isBlocked))
        }
    }

    /**
     * Takes over the messages of the sync archive, oldest first, without triggering notifications,
     * haptics, or mention alerts. The archive serves peers. It holds text only, so it stands in
     * for the history of the chat just once: on the first start after an update from a version
     * that did not store that history.
     */
    fun restorePublicMessages(restored: List<BitchatMessage>) {
        val messages = restored
            .filter { !it.isPrivate && it.channel == null }
            .sortedWith(compareBy<BitchatMessage> { it.timestamp.time }.thenBy { it.id })
        if (messages.isEmpty()) return
        val store = privateState.repository?.nearby
        synchronized(lock) {
            if (store == null) return showRestoredLocked(messages)
            if (privateState.writesSuspended) return
        }
        store?.importArchived(messages) { imported ->
            synchronized(lock) {
                if (!privateState.writesSuspended) showRestoredLocked(imported)
            }
        }
    }

    fun hasPublicMessageById(messageID: String): Boolean = synchronized(lock) {
        _publicMessages.value.any { it.id == messageID }
    }

    fun hasPublicRadioMessage(stableMessageID: String): Boolean = synchronized(lock) {
        _publicMessages.value.any { existing ->
            val senderPeerID = existing.senderPeerID
            !existing.isBridged &&
                senderPeerID?.length == 16 &&
                MeshMessageIdentity.stableID(
                    senderPeerID,
                    existing.timestamp.time,
                    existing.content
                ) == stableMessageID
        }
    }

    /** The radio copy of a message replaces the one that came over a bridge. */
    private fun removeBridgedAliasesOfLocked(msg: BitchatMessage) {
        if (msg.isBridged) return
        val sender = msg.senderPeerID?.takeIf { it.length == 16 } ?: return
        if (_publicMessages.value.none { it.isBridged }) return
        val radioStableId = MeshMessageIdentity.stableID(
            sender,
            msg.timestamp.time,
            msg.content
        )
        removePublicRowsLocked(
            _publicMessages.value.filter { it.isBridged && it.bridgeRadioMessageIdHint == radioStableId }
        )
    }

    /** Deletes [rows] for good: a peer that still has them cannot bring them back. */
    private fun deletePublicRowsLocked(rows: List<BitchatMessage>) {
        if (rows.isEmpty()) return
        rows.forEach(::rememberPublicMessageLocked)
        refuseStreamsOfLocked(rows)
        val ids = rows.mapTo(linkedSetOf()) { it.id }
        dropPublicRowsLocked(ids)
        forgetNearbyLocked(ids, rows.flatMapTo(linkedSetOf(), PublicMessageKeys::of))
    }

    /** A stream that is running loses its row, so its recording must not bring it back. */
    private fun refuseStreamsOfLocked(rows: List<BitchatMessage>) {
        rows.filter { it.id in livePublicMessageIds || PublicMessageKeys.isReconstructed(it) }
            .mapNotNull(PublicMessageKeys::recording)
            .forEach(ledger::rememberPublicMessageKey)
    }

    /** Removes [rows] from the chat and its history. They may arrive again. */
    private fun removePublicRowsLocked(rows: List<BitchatMessage>) {
        if (rows.isEmpty()) return
        val ids = rows.mapTo(linkedSetOf()) { it.id }
        dropPublicRowsLocked(ids)
        rows.forEach { row ->
            ledger.remove(row.id)
            PublicMessageKeys.of(row).forEach(ledger::forgetPublicMessageKey)
        }
        forgetNearbyLocked(ids)
    }

    /**
     * Replaces a live media row by ID, or appends it if the row was not admitted yet. Returns
     * false if the row is gone because the user cleared the chat, and with it this recording.
     */
    fun upsertPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean = synchronized(lock) {
        if (_publicMessages.value.none { it.id == msg.id }) return addPublicMessage(msg, isLive)
        if (isLive) {
            // A recording of the stream so far stays stored until the longer one is finished.
            livePublicMessageIds.add(msg.id)
            _publicMessages.value = _publicMessages.value.map { if (it.id == msg.id) msg else it }
        } else {
            livePublicMessageIds.remove(msg.id)
            replacePublicRowLocked(msg)
        }
        true
    }

    /**
     * Puts the recording that the sender finished into the row of their live stream, [rowID].
     * Returns false like [upsertPublicMessage].
     */
    fun absorbPublicRecording(rowID: String, msg: BitchatMessage): Boolean = synchronized(lock) {
        // Peers may still repeat the recording under its own ID.
        rememberPublicMessageLocked(msg)
        forgetKeysLocked(setOf(msg.id))
        upsertPublicMessage(msg.copy(id = rowID))
    }

    fun setMessageStatusLocked(messageID: String, status: DeliveryStatus?) {
        val row = _publicMessages.value.firstOrNull { it.id == messageID } ?: return
        _publicMessages.value = _publicMessages.value.withStatus(messageID, status)
        // Progress is not worth a write each time: after a restart it means failure anyway.
        if (row.deliveryStatus?.javaClass != status?.javaClass && messageID !in livePublicMessageIds) {
            recordNearbyLocked(row.copy(deliveryStatus = status))
        }
    }

    fun removePublicMessage(messageID: String) {
        synchronized(lock) {
            val row = _publicMessages.value.firstOrNull { it.id == messageID }
            if (row != null) return removePublicRowsLocked(listOf(row))
            val restore = nearbyRestore ?: return
            if (restore.done.count > 0) {
                restore.removedIDs.add(messageID)
                forgetNearbyLocked(setOf(messageID))
            }
        }
    }

    fun removeBridgedMessagesFromSender(pubkeyHex: String) {
        synchronized(lock) {
            deletePublicRowsLocked(
                _publicMessages.value.filter {
                    it.isBridged && it.senderNostrPubkey.equals(pubkeyHex, ignoreCase = true)
                }
            )
        }
    }

    /**
     * Clear the mesh timeline with its stored history and files. Joined channels stay, and so do
     * the replay dedup records, which are stored as long as peers may repeat a message.
     */
    fun clearPublicMessages() {
        synchronized(lock) {
            val rows = _publicMessages.value
            refuseStreamsOfLocked(rows)
            _publicMessages.value = emptyList()
            ledger.releaseAllPublicMessages()
            livePublicMessageIds.clear()
            nearbyRestore?.isCleared = true
            writableStore?.clear(
                rows.filterNot { it.isAppNotice }.flatMapTo(linkedSetOf(), PublicMessageKeys::of)
            )
        }
    }

    /** Forgets what is shown, but not what is stored. */
    fun clearLocked() {
        livePublicMessageIds.clear()
        nearbyRestore?.done?.countDown()
        nearbyRestore = null
        _publicMessages.value = emptyList()
    }

    private fun appendToPublicTimeline(message: BitchatMessage) {
        val messages = _publicMessages.value
        if (messages.size >= AppStateStore.MAX_PUBLIC_TIMELINE_MESSAGES) {
            val oldest = messages.first()
            ledger.releasePublicMessage(oldest.id)
            livePublicMessageIds.remove(oldest.id)
            forgetNearbyLocked(setOf(oldest.id), PublicMessageKeys.of(oldest))
        }
        ledger.retainPublicMessage(message.id)
        _publicMessages.value = appendWithinTimelineLimit(messages, message)
    }
}
