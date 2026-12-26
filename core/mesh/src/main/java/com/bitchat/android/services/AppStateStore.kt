package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Process-wide in-memory state store that survives Activity recreation.
 * The foreground Mesh service updates this store; UI subscribes/hydrates from it.
 */
object AppStateStore {
    const val MAX_PUBLIC_TIMELINE_MESSAGES = 1_000
    const val MAX_RETAINED_CHANNEL_TIMELINES = 20
    private const val MAX_RECENT_PUBLIC_MESSAGE_IDS = 10_000
    // Global de-dup set by message id to avoid duplicate keys in Compose lists
    private val seenMessageIds = mutableSetOf<String>()
    private val reservedPrivateMessageIds = mutableSetOf<String>()
    private val restoredDuringReservationIds = mutableSetOf<String>()
    private val seenPublicMessageKeys = mutableSetOf<String>()
    private val retainedPublicMessageIds = mutableSetOf<String>()
    private val recentPublicMessageIds = linkedSetOf<String>()
    private val recentPublicMessageKeys = ArrayDeque<String>()
    private val peerIdsByTransport = mutableMapOf<String, Set<String>>()
    private var privateWritesSinceGlobalPrune = 0
    // Direct (single-hop) peer IDs per transport, used to gossip a unified neighbor set.
    private val directPeerIdsByTransport = mutableMapOf<String, Set<String>>()
    private val _directPeers = MutableStateFlow<Set<String>>(emptySet())
    val directPeers: StateFlow<Set<String>> = _directPeers.asStateFlow()
    // Connected peer IDs (mesh ephemeral IDs)
    private val _peers = MutableStateFlow<List<String>>(emptyList())
    val peers: StateFlow<List<String>> = _peers.asStateFlow()

    // Public mesh timeline messages (non-channel)
    private val _publicMessages = MutableStateFlow<List<BitchatMessage>>(emptyList())
    val publicMessages: StateFlow<List<BitchatMessage>> = _publicMessages.asStateFlow()

    // Private messages by peerID
    private val _privateMessages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())
    val privateMessages: StateFlow<Map<String, List<BitchatMessage>>> = _privateMessages.asStateFlow()
    private val _readPrivateMessageIDs = MutableStateFlow<Set<String>>(emptySet())
    val readPrivateMessageIDs: StateFlow<Set<String>> = _readPrivateMessageIDs.asStateFlow()
    private val _unreadPrivateMessageIDsByConversation =
        MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val unreadPrivateMessageIDsByConversation: StateFlow<Map<String, Set<String>>> =
        _unreadPrivateMessageIDsByConversation.asStateFlow()
    private val _unreadPrivateMessageCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadPrivateMessageCounts: StateFlow<Map<String, Int>> =
        _unreadPrivateMessageCounts.asStateFlow()
    private val _privateConversationDisplayNames =
        MutableStateFlow<Map<String, String>>(emptyMap())
    val privateConversationDisplayNames: StateFlow<Map<String, String>> =
        _privateConversationDisplayNames.asStateFlow()

    @Volatile
    private var conversationRepository: ConversationRepository? = null
    private var privateConversationWritesSuspended = false
    private var privateConversationGeneration = 0L
    private var readStateSeq = 0L
    private val lastMarkedAllReadSeq = mutableMapOf<String, Long>()

    /** Restoring the public chat. Null until its history was asked for since the last [clear]. */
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
    private var isPublicSenderBlocked: (BitchatMessage) -> Boolean = { false }

    private val _nickname = MutableStateFlow("")
    val nickname: StateFlow<String> = _nickname.asStateFlow()

    private val _selectedPrivateChatPeer = MutableStateFlow<String?>(null)
    val selectedPrivateChatPeer: StateFlow<String?> = _selectedPrivateChatPeer.asStateFlow()

    private val _visiblePrivateChatPeer = MutableStateFlow<String?>(null)
    val visiblePrivateChatPeer: StateFlow<String?> = _visiblePrivateChatPeer.asStateFlow()
    private var visiblePrivateChatOwner: Any? = null

    // Channel messages by channel name
    private val _channelMessages = MutableStateFlow<Map<String, List<BitchatMessage>>>(emptyMap())
    val channelMessages: StateFlow<Map<String, List<BitchatMessage>>> = _channelMessages.asStateFlow()

    fun setPeers(ids: List<String>) {
        synchronized(this) {
            _peers.value = ids.distinct()
        }
    }

    fun setNickname(nickname: String) {
        _nickname.value = nickname
    }

    fun setSelectedPrivateChatPeer(peerID: String?) {
        _selectedPrivateChatPeer.value = peerID
    }

    /**
     * Records which private or group thread is actively visible to the user in the foreground.
     *
     * When [markRead] is true, setting visibility and marking the conversation read happen under
     * the same lock so no concurrent arrival can fall into a gap between them.
     */
    fun setVisiblePrivateChatPeer(
        peerID: String?,
        owner: Any? = null,
        markRead: Boolean = false
    ) {
        synchronized(this) {
            if (peerID == null) {
                if (owner == null || visiblePrivateChatOwner === owner) {
                    _visiblePrivateChatPeer.value = null
                    visiblePrivateChatOwner = null
                }
                return
            }
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            _visiblePrivateChatPeer.value = canonicalID
            visiblePrivateChatOwner = owner
            if (markRead && !privateConversationWritesSuspended) {
                markPrivateConversationReadLocked(canonicalID)
            }
        }
    }

    fun clearVisiblePrivateChatPeer(owner: Any? = null, expectedPeerID: String? = null): Boolean =
        synchronized(this) {
            if (owner != null && visiblePrivateChatOwner !== owner) return false
            if (expectedPeerID != null) {
                val current = _visiblePrivateChatPeer.value ?: return false
                val expectedCanonical = ContactDirectory.canonicalConversationId(expectedPeerID)
                if (!ContactDirectory.canonicalConversationId(current)
                        .equals(expectedCanonical, ignoreCase = true)
                ) {
                    return false
                }
            }
            val hadVisible = _visiblePrivateChatPeer.value != null
            _visiblePrivateChatPeer.value = null
            visiblePrivateChatOwner = null
            hadVisible
        }

    fun isViewingPrivateConversation(conversationID: String): Boolean = synchronized(this) {
        isViewingPrivateConversationLocked(ContactDirectory.canonicalConversationId(conversationID))
    }

    private fun isViewingPrivateConversationLocked(canonicalConversationID: String): Boolean =
        _visiblePrivateChatPeer.value
            ?.let(ContactDirectory::canonicalConversationId)
            ?.equals(canonicalConversationID, ignoreCase = true) == true

    fun initializeConversationPersistence(context: Context) {
        val repository = ConversationRepository.getInstance(context.applicationContext)
        repository.onMessagesPruned = ::onPersistedMessagesPruned
        conversationRepository = repository
        isPublicSenderBlocked = BlockedSenders(context.applicationContext)::sent
        val captureSeq = synchronized(this) { readStateSeq }
        repository.initialize { snapshot -> restorePrivateConversations(snapshot, captureSeq) }
        restoreNearbyHistory(repository)
    }

    /**
     * Restores database state again for a newly created UI, even if Android reused this process
     * after a controlled shutdown cleared the process-wide state.
     */
    fun reloadConversationPersistence(context: Context) {
        val repository = ConversationRepository.getInstance(context.applicationContext)
        repository.onMessagesPruned = ::onPersistedMessagesPruned
        conversationRepository = repository
        val captureSeq = synchronized(this) { readStateSeq }
        repository.reload { snapshot -> restorePrivateConversations(snapshot, captureSeq) }
        restoreNearbyHistory(repository)
    }

    fun setConversationRepositoryForTest(
        repository: ConversationRepository?,
        isPublicSenderBlocked: (BitchatMessage) -> Boolean = { false }
    ) {
        repository?.onMessagesPruned = ::onPersistedMessagesPruned
        conversationRepository = repository
        this.isPublicSenderBlocked = isPublicSenderBlocked
    }

    suspend fun awaitConversationPersistence() {
        conversationRepository?.awaitPendingWrites()
    }

    suspend fun loadPrivateConversationHistory(conversationID: String): Boolean {
        val repository = conversationRepository ?: return false
        val captureSeq = synchronized(this) { readStateSeq }
        val snapshot = repository.loadConversationAndWait(
            ContactDirectory.canonicalConversationId(conversationID)
        ) ?: return false
        restorePrivateConversations(snapshot, captureSeq)
        return true
    }

    /**
     * Every photo, video and file of a private conversation in arrival order, whether or not its history
     * is loaded. What is in memory wins over what is stored, which may lag behind it.
     */
    suspend fun privatePhotosAndFiles(conversationID: String): List<BitchatMessage> {
        val stored = conversationRepository
            ?.loadPhotosAndFiles(ContactDirectory.canonicalConversationId(conversationID))
            .orEmpty()
        val live = privateThread(conversationID)
            .filter { it.type in SHARED_MEDIA_TYPES }
            .associateBy { it.id }
        val storedIDs = stored.mapTo(HashSet()) { it.id }
        return stored.map { live[it.id] ?: it } + live.values.filter { it.id !in storedIDs }
    }

    /**
     * Returns all private messages for [peerID] across both its raw peer ID and canonical
     * contact ID (e.g. `contact:<fingerprint>` for favorited peers), sorted in arrival order.
     */
    fun privateThread(
        peerID: String,
        chats: Map<String, List<BitchatMessage>> = _privateMessages.value
    ): List<BitchatMessage> {
        val canonicalID = ContactDirectory.canonicalConversationId(peerID)
        return chats.entries
            .filter { (key, _) ->
                key.equals(peerID, ignoreCase = true) ||
                    ContactDirectory.canonicalConversationId(key).equals(canonicalID, ignoreCase = true)
            }
            .flatMap { it.value }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<BitchatMessage> {
                    PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MAX_VALUE
                }.thenBy { it.timestamp.time }
            )
    }

    /**
     * Drops an opened conversation's full payloads from memory while retaining its summary row.
     * The complete bounded history remains encrypted in SQLite and is loaded again on demand.
     */
    fun releasePrivateConversationHistory(conversationID: String) {
        synchronized(this) {
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            val matching = _privateMessages.value.entries.filter { (id, _) ->
                ContactDirectory.canonicalConversationId(id)
                    .equals(canonicalID, ignoreCase = true)
            }
            val latest = matching
                .flatMap { it.value }
                .distinctBy { it.id }
                .maxWithOrNull(
                    compareBy<BitchatMessage> {
                        PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MIN_VALUE
                    }.thenBy { it.timestamp.time }
                )
                ?: return
            val compacted = _privateMessages.value.toMutableMap()
            matching.forEach { compacted.remove(it.key) }
            compacted[canonicalID] = listOf(latest)
            _privateMessages.value = compacted
        }
    }

    val conversationStoreState: StateFlow<ConversationStoreState>
        get() = conversationRepository?.storeState ?: EMPTY_CONVERSATION_STORE_STATE

    fun setTransportPeers(transportId: String, ids: List<String>) {
        synchronized(this) {
            peerIdsByTransport[transportId] = ids.toSet()
            publishTransportPeersLocked()
        }
    }

    fun clearTransportPeers(transportId: String) {
        synchronized(this) {
            peerIdsByTransport.remove(transportId)
            publishTransportPeersLocked()
        }
    }

    private fun publishTransportPeersLocked() {
        _peers.value = peerIdsByTransport.values
            .asSequence()
            .flatten()
            .distinct()
            .toList()
    }

    /**
     * Record the set of direct (single-hop) peers reachable over a given transport. Each transport
     * (BLE, Wi-Fi Aware, ...) only knows its own direct peers; [getDirectPeers] unions them so every
     * transport can gossip the same complete neighbor list under our shared node identity.
     */
    fun setTransportDirectPeers(transportId: String, ids: Collection<String>) {
        synchronized(this) {
            directPeerIdsByTransport[transportId] = ids.toSet()
            publishDirectPeersLocked()
        }
    }

    fun clearTransportDirectPeers(transportId: String) {
        synchronized(this) {
            directPeerIdsByTransport.remove(transportId)
            publishDirectPeersLocked()
        }
    }

    /** Union of direct peers across all transports. */
    fun getDirectPeers(): Set<String> = _directPeers.value

    private fun publishDirectPeersLocked() {
        _directPeers.value = directPeerIdsByTransport.values
            .asSequence()
            .flatten()
            .toSet()
    }

    /**
     * Shows a public message and keeps it for the next start. Returns false if it is a repetition
     * or its sender is blocked. [isLive] marks a stream that is still coming in, which is kept
     * once [upsertPublicMessage] brings the finished recording.
     */
    fun addPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean = synchronized(this) {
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
            if (!privateConversationWritesSuspended) conversationRepository?.reserveNearby(msg.id)
        } else {
            recordNearbyLocked(msg)
        }
        true
    }

    private fun isBlocked(msg: BitchatMessage): Boolean =
        msg.author == MessageAuthor.Other && isPublicSenderBlocked(msg)

    /**
     * Whether a live stream must not show up in the public chat, because its sender is blocked, the
     * user cleared the chat while it ran, or its finished recording is already there. Whoever is nearby may still want it passed on.
     */
    fun refusesPublicStream(senderPeerID: String, type: BitchatMessageType, streamID: String): Boolean =
        synchronized(this) {
            PublicMessageKeys.recording(senderPeerID, type, streamID) in seenPublicMessageKeys ||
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
        if (msg.id in seenMessageIds || msg.id in retainedPublicMessageIds) return true
        if (PublicMessageKeys.content(msg)?.let { it in seenPublicMessageKeys } == true) return true
        return msg.author == MessageAuthor.Other &&
            PublicMessageKeys.recording(msg)?.let { it in seenPublicMessageKeys } == true
    }

    private fun rememberPublicMessageLocked(msg: BitchatMessage) {
        rememberPublicMessageID(msg.id)
        PublicMessageKeys.content(msg)?.let(::rememberPublicMessageKey)
        // Packets of the stream may still come in after the finished recording, which has it all.
        if (!PublicMessageKeys.isReconstructed(msg)) {
            PublicMessageKeys.recording(msg)?.let(::rememberPublicMessageKey)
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

    // MARK: - Stored public chat

    private fun recordNearbyLocked(msg: BitchatMessage) {
        // Notices of the app are about the moment they appear in, so they end with it.
        if (msg.isAppNotice || privateConversationWritesSuspended) return
        conversationRepository?.recordNearby(msg, onEvicted = { evicted ->
            synchronized(this) { dropPublicRowsLocked(evicted) }
        })
    }

    private fun forgetNearbyLocked(
        messageIDs: Set<String>,
        forgottenKeys: Set<String> = emptySet()
    ) {
        if (messageIDs.isEmpty() || privateConversationWritesSuspended) return
        conversationRepository?.forgetNearby(messageIDs, forgottenKeys)
    }

    private fun forgetKeysLocked(keys: Set<String>) {
        if (!privateConversationWritesSuspended) conversationRepository?.forgetNearby(emptySet(), keys)
    }

    private fun dropPublicRowsLocked(messageIDs: Set<String>) {
        livePublicMessageIds.removeAll(messageIDs)
        retainedPublicMessageIds.removeAll(messageIDs)
        _publicMessages.value = _publicMessages.value.filterNot { it.id in messageIDs }
    }

    private fun replacePublicRowLocked(msg: BitchatMessage) {
        _publicMessages.value = _publicMessages.value.map { if (it.id == msg.id) msg else it }
        recordNearbyLocked(msg)
    }

    internal fun restoreNearbyHistory(repository: ConversationRepository) {
        val restore = synchronized(this) {
            if (nearbyRestore != null) return
            NearbyRestore().also { nearbyRestore = it }
        }
        repository.loadNearby { snapshot ->
            try {
                applyNearbyHistory(restore, snapshot)
            } finally {
                restore.done.countDown()
            }
        }
    }

    private fun applyNearbyHistory(restore: NearbyRestore, snapshot: NearbySnapshot) {
        synchronized(this) {
            if (nearbyRestore !== restore || privateConversationWritesSuspended) return
            snapshot.forgottenKeys.forEach {
                if (PublicMessageKeys.isDigest(it)) rememberPublicMessageKey(it) else rememberPublicMessageID(it)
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
        val surplus = combined.dropLast(MAX_PUBLIC_TIMELINE_MESSAGES)
        forgetNearbyLocked(surplus.mapTo(linkedSetOf()) { it.id }, surplus.flatMapTo(linkedSetOf(), PublicMessageKeys::of))
        retainedPublicMessageIds.clear()
        _publicMessages.value = combined.drop(surplus.size).onEach { retainedPublicMessageIds.add(it.id) }
    }

    /**
     * Waits until the stored public chat is back, so that a message a peer repeats right after
     * the start is recognised. Never call this on the main thread.
     */
    fun awaitNearbyHistory(timeoutMs: Long = 5_000L) {
        nearbyRestore?.done?.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Deletes what people sent whom the user has blocked by now. Unblocking does not undo this. */
    fun forgetBlockedPublicMessages() {
        synchronized(this) {
            deletePublicRowsLocked(_publicMessages.value.filter(::isBlocked))
        }
    }

    /** Deletes the file of a public [message] that was not let in, unless another one uses it. */
    fun discardRefusedMedia(message: BitchatMessage) {
        if (message.type !in MEDIA_MESSAGE_TYPES || isPublicMediaPath(message.content)) return
        conversationRepository?.deleteUnusedMedia(message)
    }

    /** Whether a public message shows the file at [path], even if the system deleted it since. */
    fun isPublicMediaPath(path: String): Boolean =
        (sequenceOf(_publicMessages.value) + _channelMessages.value.values)
            .any { messages -> messages.any { it.content == path && it.type in MEDIA_MESSAGE_TYPES } }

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
        val repository = conversationRepository
        synchronized(this) {
            if (repository == null) return showRestoredLocked(messages)
            if (privateConversationWritesSuspended) return
        }
        repository?.importNearby(messages) { imported ->
            synchronized(this) {
                if (!privateConversationWritesSuspended) showRestoredLocked(imported)
            }
        }
    }

    fun hasPublicMessageById(messageID: String): Boolean = synchronized(this) {
        _publicMessages.value.any { it.id == messageID }
    }

    fun hasPublicRadioMessage(stableMessageID: String): Boolean = synchronized(this) {
        _publicMessages.value.any { existing ->
            val senderPeerID = existing.senderPeerID
            !existing.isBridged &&
                senderPeerID?.length == 16 &&
                com.bitchat.android.model.MeshMessageIdentity.stableID(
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
        val radioStableId = com.bitchat.android.model.MeshMessageIdentity.stableID(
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
            .forEach(::rememberPublicMessageKey)
    }

    /** Removes [rows] from the chat and its history. They may arrive again. */
    private fun removePublicRowsLocked(rows: List<BitchatMessage>) {
        if (rows.isEmpty()) return
        val ids = rows.mapTo(linkedSetOf()) { it.id }
        dropPublicRowsLocked(ids)
        rows.forEach { row ->
            seenMessageIds.remove(row.id)
            seenPublicMessageKeys.removeAll(PublicMessageKeys.of(row))
        }
        forgetNearbyLocked(ids)
    }

    /**
     * Replaces a live media row by ID, or appends it if the row was not admitted yet. Returns
     * false if the row is gone because the user cleared the chat, and with it this recording.
     */
    fun upsertPublicMessage(msg: BitchatMessage, isLive: Boolean = false): Boolean = synchronized(this) {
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
    fun absorbPublicRecording(rowID: String, msg: BitchatMessage): Boolean = synchronized(this) {
        // Peers may still repeat the recording under its own ID.
        rememberPublicMessageLocked(msg)
        forgetKeysLocked(setOf(msg.id))
        upsertPublicMessage(msg.copy(id = rowID))
    }

    /** Records how far a public or channel message of ours got, such as a photo on its way out. */
    fun setTimelineMessageStatus(messageID: String, status: DeliveryStatus?) {
        fun List<BitchatMessage>.withStatus() =
            map { if (it.id == messageID) it.copy(deliveryStatus = status) else it }
        synchronized(this) {
            val row = _publicMessages.value.firstOrNull { it.id == messageID }
            if (row != null) {
                _publicMessages.value = _publicMessages.value.withStatus()
                // Progress is not worth a write each time: after a restart it means failure anyway.
                if (row.deliveryStatus?.javaClass != status?.javaClass && messageID !in livePublicMessageIds) {
                    recordNearbyLocked(row.copy(deliveryStatus = status))
                }
            }
            val channel = _channelMessages.value.entries
                .firstOrNull { (_, messages) -> messages.any { it.id == messageID } }
            if (channel != null) {
                _channelMessages.value += (channel.key to channel.value.withStatus())
            }
        }
    }

    fun removeChannelMessage(messageID: String) {
        synchronized(this) {
            val channel = _channelMessages.value.entries
                .firstOrNull { (_, messages) -> messages.any { it.id == messageID } } ?: return
            _channelMessages.value += (channel.key to channel.value.filterNot { it.id == messageID })
            seenMessageIds.remove(messageID)
        }
    }

    fun removePublicMessage(messageID: String) {
        synchronized(this) {
            val row = _publicMessages.value.firstOrNull { it.id == messageID }
            if (row != null) return removePublicRowsLocked(listOf(row))
            val restore = nearbyRestore ?: return
            if (restore.done.count > 0) {
                restore.removedIDs.add(messageID)
                forgetNearbyLocked(setOf(messageID))
            }
        }
    }

    fun addPrivateMessage(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean = false
    ): Boolean = synchronized(this) {
        addPrivateMessageLocked(peerID, msg, forceRead, persistAsynchronously = true)
    }

    /** Replace-or-append used by a live voice row as its partial file becomes final media. */
    fun upsertPrivateMessage(peerID: String, msg: BitchatMessage, forceRead: Boolean = false) {
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            val map = _privateMessages.value.toMutableMap()
            val matchingKey = map.keys.firstOrNull {
                ContactDirectory.canonicalConversationId(it).equals(canonicalID, ignoreCase = true)
            } ?: canonicalID
            val messages = map[matchingKey].orEmpty().toMutableList()
            val index = messages.indexOfFirst { it.id == msg.id }
            val contentChanged = index >= 0 && messages[index].content != msg.content
            if (index >= 0) {
                messages[index] = msg
            } else {
                messages += msg
                seenMessageIds.add(msg.id)
                PrivateMessageArrivalOrder.record(msg.id)
            }
            map[matchingKey] = messages
            _privateMessages.value = ContactDirectory.canonicalizePrivateChats(map)
            val isRead = forceRead ||
                msg.author != MessageAuthor.Other ||
                MessageReactionCodec.isReaction(msg) ||
                isViewingPrivateConversationLocked(canonicalID) ||
                (index >= 0 && msg.id in _readPrivateMessageIDs.value)
            if (isRead) {
                markMessageReadInMemoryLocked(msg.id)
            } else if (index < 0) {
                markMessageUnreadInMemoryLocked(canonicalID, msg.id)
            }
            conversationRepository?.upsertMessage(
                conversationID = canonicalID,
                aliases = privateConversationAliases(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = msg,
                isRead = isRead
            )
            // The stored row keeps the first content it was given, which for a live recording is the
            // partial file that is gone by now.
            if (contentChanged) conversationRepository?.replaceMessageContent(msg.id, msg.content)
        }
    }

    /**
     * Puts [replacement] where the message [oldID] was, so a message that learns its shared ID
     * keeps its place: a live voice note once the recording is final, or a sent photo once its
     * transfer has an ID. The read state carries over. Appends when [oldID] is not there.
     */
    fun replacePrivateMessage(
        peerID: String,
        oldID: String,
        replacement: BitchatMessage,
        forceRead: Boolean = false
    ) {
        if (oldID == replacement.id) return upsertPrivateMessage(peerID, replacement, forceRead)
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            val canonicalID = ContactDirectory.canonicalConversationId(peerID)
            val map = _privateMessages.value.toMutableMap()
            val matchingKey = map.keys.firstOrNull {
                ContactDirectory.canonicalConversationId(it).equals(canonicalID, ignoreCase = true)
            } ?: canonicalID
            val messages = map[matchingKey].orEmpty()
                .filterNot { it.id == replacement.id }
                .toMutableList()
            val index = messages.indexOfFirst { it.id == oldID }
            if (index >= 0) messages[index] = replacement else messages += replacement
            seenMessageIds.add(replacement.id)
            PrivateMessageArrivalOrder.transfer(oldID, replacement.id)
            map[matchingKey] = messages
            _privateMessages.value = ContactDirectory.canonicalizePrivateChats(map)
            val wasRead = oldID in _readPrivateMessageIDs.value
            val wasUnread = isMessageUnreadLocked(oldID)
            val isRead = forceRead ||
                wasRead ||
                replacement.author != MessageAuthor.Other ||
                MessageReactionCodec.isReaction(replacement) ||
                isViewingPrivateConversationLocked(canonicalID)
            removeMessageReadStateLocked(oldID)
            if (isRead) {
                markMessageReadInMemoryLocked(replacement.id)
            } else if (wasUnread || index < 0) {
                markMessageUnreadInMemoryLocked(canonicalID, replacement.id)
            }
            conversationRepository?.replaceMessage(
                oldMessageID = oldID,
                conversationID = canonicalID,
                aliases = privateConversationAliases(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = replacement,
                isRead = isRead
            )
        }
    }

    /**
     * Persists an incoming private message before it is admitted to UI, unread, haptic, or
     * notification state. Transport callbacks invoke this from their background worker.
     */
    suspend fun addPrivateMessageDurably(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean = false
    ): Boolean {
        val persistence = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            if (seenMessageIds.contains(msg.id) || !reservedPrivateMessageIds.add(msg.id)) {
                return false
            }
            privateMessagePersistence(peerID, msg, forceRead)
        }
        val repository = persistence.repository
        if (repository == null) {
            synchronized(this) {
                reservedPrivateMessageIds.remove(msg.id)
                restoredDuringReservationIds.remove(msg.id)
            }
            return false
        }
        var persisted = false
        try {
            persisted = repository.upsertMessageAndWait(
                conversationID = persistence.conversationID,
                aliases = persistence.aliases,
                displayName = persistence.displayName,
                message = msg,
                isRead = persistence.isRead
            )
            return synchronized(this) {
                val wasRestoredWhileReserved = restoredDuringReservationIds.remove(msg.id)
                reservedPrivateMessageIds.remove(msg.id)
                if (
                    !persisted ||
                    privateConversationWritesSuspended ||
                    persistence.generation != privateConversationGeneration
                ) {
                    return@synchronized false
                }
                val admitted = if (wasRestoredWhileReserved && seenMessageIds.contains(msg.id)) {
                    // A concurrent snapshot already restored this newly committed row into memory.
                    // Reconcile its read state against current visibility without double-adding.
                    val conversationID = ContactDirectory.canonicalConversationId(peerID)
                    val isRead = forceRead ||
                        msg.author != MessageAuthor.Other ||
                        MessageReactionCodec.isReaction(msg) ||
                        isViewingPrivateConversationLocked(conversationID)
                    if (isRead) {
                        markMessageReadInMemoryLocked(msg.id)
                    } else {
                        markMessageUnreadInMemoryLocked(conversationID, msg.id)
                    }
                    true
                } else {
                    if (seenMessageIds.contains(msg.id)) return@synchronized false
                    addPrivateMessageLocked(
                        peerID = peerID,
                        msg = msg,
                        forceRead = forceRead,
                        persistAsynchronously = false
                    )
                }
                // Reconcile both directions if visibility changed between DB write and admission,
                // including when a mark-all-read ran while the insert was in flight and the user
                // left before admission.
                if (admitted) {
                    val canonicalID = ContactDirectory.canonicalConversationId(peerID)
                    val markedAllReadInFlight =
                        (lastMarkedAllReadSeq[canonicalID.lowercase()] ?: 0L) >
                            persistence.markedAllReadSeq
                    if (!persistence.isRead && msg.id in _readPrivateMessageIDs.value) {
                        repository.markRead(msg.id)
                    } else if (
                        (persistence.isRead || markedAllReadInFlight) &&
                        isMessageUnreadLocked(msg.id)
                    ) {
                        repository.markUnread(msg.id)
                    }
                }
                admitted
            }
        } finally {
            synchronized(this) {
                reservedPrivateMessageIds.remove(msg.id)
                restoredDuringReservationIds.remove(msg.id)
            }
        }
    }

    private fun addPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean,
        persistAsynchronously: Boolean
    ): Boolean {
        if (privateConversationWritesSuspended) return false
        if (seenMessageIds.contains(msg.id)) return false
        seenMessageIds.add(msg.id)
        PrivateMessageArrivalOrder.record(msg.id)
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val map = _privateMessages.value.toMutableMap()
        val list = (map[conversationID] ?: emptyList()) + msg
        map[conversationID] = list
        _privateMessages.value = ContactDirectory.canonicalizePrivateChats(map)

        val isRead = forceRead ||
            msg.author != MessageAuthor.Other ||
            MessageReactionCodec.isReaction(msg) ||
            isViewingPrivateConversationLocked(conversationID)
        if (isRead) {
            markMessageReadInMemoryLocked(msg.id)
        } else {
            markMessageUnreadInMemoryLocked(conversationID, msg.id)
        }
        val aliases = privateConversationAliases(peerID, conversationID)
        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: msg.nameOfOtherPerson(conversationID)
        displayName
            ?.takeUnless {
                it.isBlank() || it.equals("Unknown", ignoreCase = true)
            }
            ?.let { updateConversationDisplayNameLocked(conversationID, it) }
        if (persistAsynchronously) {
            conversationRepository?.upsertMessage(
                conversationID = conversationID,
                aliases = aliases,
                displayName = displayName,
                message = msg,
                isRead = isRead
            )
        }
        prunePrivateMessagesLocked(conversationID)
        return true
    }

    private fun privateMessagePersistence(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean
    ): PendingPrivateMessagePersistence {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val existingMessages = _privateMessages.value[conversationID].orEmpty()
        val isRead = forceRead ||
            msg.author != MessageAuthor.Other ||
            MessageReactionCodec.isReaction(msg) ||
            isViewingPrivateConversationLocked(conversationID)
        val aliases = privateConversationAliases(peerID, conversationID)
        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: (existingMessages + msg).asReversed()
                .firstNotNullOfOrNull { it.nameOfOtherPerson(conversationID) }
        return PendingPrivateMessagePersistence(
            repository = conversationRepository,
            conversationID = conversationID,
            aliases = aliases,
            displayName = displayName,
            isRead = isRead,
            generation = privateConversationGeneration,
            markedAllReadSeq = lastMarkedAllReadSeq[conversationID.lowercase()] ?: 0L
        )
    }

    /**
     * The sender's name if they are who [conversationID] is with. A message of ours that an older
     * version stored does not say so, but it is filed under somebody else's ID.
     */
    private fun BitchatMessage.nameOfOtherPerson(conversationID: String): String? = sender.takeIf {
        it.isNotBlank() && author == MessageAuthor.Other && senderPeerID?.let { senderID ->
            ContactDirectory.canonicalConversationId(senderID)
                .equals(conversationID, ignoreCase = true)
        } != false
    }

    /**
     * Derive aliases from the routed conversation, never from the message author.
     *
     * For outgoing messages senderPeerID is our own ID, which is shared by every private chat.
     * Persisting it as an alias would merge otherwise unrelated conversation histories.
     */
    private fun privateConversationAliases(
        peerID: String,
        conversationID: String
    ): Set<String> = runCatching {
        ContactDirectory.aliasesForConversation(peerID) +
            ContactDirectory.aliasesForConversation(conversationID)
    }.getOrDefault(setOf(peerID, conversationID))

    fun hasSeenMessage(messageID: String): Boolean = synchronized(this) {
        messageID in seenMessageIds
    }

    fun updatePrivateMessageStatus(messageID: String, status: DeliveryStatus) {
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            val map = _privateMessages.value.toMutableMap()
            var changed = false
            map.keys.toList().forEach { peer ->
                val list = map[peer]?.toMutableList() ?: mutableListOf()
                val idx = list.indexOfFirst { it.id == messageID }
                if (idx >= 0) {
                    if (list[idx].deliveryStatus.canBecome(status)) {
                        list[idx] = list[idx].copy(deliveryStatus = status)
                        map[peer] = list
                        changed = true
                    }
                }
            }
            if (changed) {
                _privateMessages.value = map
            }
            // Full histories are unloaded after a chat closes, so the message may only exist in
            // SQLite. Always offer the update to the repository; it safely ignores unknown IDs
            // and enforces the same monotonic status rules as the in-memory path.
            conversationRepository?.updateDeliveryStatus(messageID, status)
        }
    }

    /**
     * Points a received media message at its downloaded file. Returns false if the change could not
     * be stored or the message no longer exists; the caller then still owns the file. Once stored,
     * the file belongs to the message even if this process's view of it was cleared meanwhile.
     */
    suspend fun replacePrivateMessageContent(messageID: String, content: String): Boolean {
        val (repository, generation) = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            conversationRepository to privateConversationGeneration
        }
        if (repository?.replaceMessageContentAndWait(messageID, content) != true) return false
        synchronized(this) {
            if (generation != privateConversationGeneration) return true
            _privateMessages.value = _privateMessages.value.mapValues { (_, messages) ->
                if (messages.none { it.id == messageID }) {
                    messages
                } else {
                    messages.map { if (it.id == messageID) it.copy(content = content) else it }
                }
            }
        }
        return true
    }

    fun unifyPrivateChatsIntoPeer(
        targetPeerID: String,
        keysToMerge: List<String>,
        canonicalizeAfterMerge: Boolean = true
    ) {
        if (keysToMerge.isEmpty()) return
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            val targetConversationID = ContactDirectory.canonicalConversationId(targetPeerID)
            val persistenceAliases = (keysToMerge + targetPeerID + targetConversationID)
                .flatMap { key ->
                    runCatching {
                        ContactDirectory.aliasesForConversation(key).toList()
                    }.getOrDefault(listOf(key))
                }
                .toSet()
            conversationRepository?.mergeAliases(targetConversationID, persistenceAliases)
            val map = _privateMessages.value.toMutableMap()
            val targetList = (map[targetConversationID] ?: emptyList()).toMutableList()
            val targetIds = targetList.map { it.id }.toMutableSet()
            var changed = false

            keysToMerge.distinct().forEach { key ->
                val canonicalKey = ContactDirectory.canonicalConversationId(key)
                if (canonicalKey == targetConversationID) {
                    val messages = map.remove(key)
                    if (messages != null) {
                        changed = true
                        messages.forEach { message ->
                            if (targetIds.add(message.id)) targetList.add(message)
                        }
                    }
                    return@forEach
                }
                if (key == targetConversationID) return@forEach
                val messages = map.remove(key) ?: return@forEach
                changed = true
                messages.forEach { message ->
                    if (targetIds.add(message.id)) {
                        targetList.add(message)
                    }
                }
            }

            if (changed) {
                if (targetList.isEmpty()) {
                    map.remove(targetConversationID)
                } else {
                    map[targetConversationID] = targetList
                }
                _privateMessages.value = map
            }
            if (canonicalizeAfterMerge) canonicalizePrivateConversationStateLocked()
        }
    }

    fun reconcilePeerConversations(peers: List<PeerConversationReconciler.PeerAliases>) {
        synchronized(this) {
            peers.forEach { peer ->
                unifyPrivateChatsIntoPeer(peer.conversationID, peer.aliases.toList(), canonicalizeAfterMerge = false)
            }
            canonicalizePrivateConversationStateLocked()
        }
    }

    fun canonicalizePrivateChats() {
        synchronized(this) {
            canonicalizePrivateConversationStateLocked()
        }
    }

    /**
     * Applies current peer announcements to retained conversations and persists the latest name
     * independently of message history. A nickname change must not require another message to
     * survive process death.
     */
    fun updatePrivateConversationDisplayNames(peerNicknames: Map<String, String>) {
        if (peerNicknames.isEmpty()) return
        synchronized(this) {
            if (privateConversationWritesSuspended || _privateMessages.value.isEmpty()) return
            canonicalizePrivateConversationStateLocked()
            val conversationIDs = _privateMessages.value.keys
                .mapTo(mutableSetOf()) { it.lowercase() }
            peerNicknames.forEach { (peerID, nickname) ->
                val usableName = nickname.takeUnless {
                    it.isBlank() || it.equals("Unknown", ignoreCase = true)
                } ?: return@forEach
                val canonicalID = ContactDirectory.canonicalConversationId(peerID)
                if (canonicalID.lowercase() !in conversationIDs) {
                    return@forEach
                }
                updateConversationDisplayNameLocked(canonicalID, usableName)
                val aliases = runCatching {
                    ContactDirectory.aliasesForConversation(peerID) +
                        ContactDirectory.aliasesForConversation(canonicalID)
                }.getOrDefault(setOf(peerID, canonicalID))
                conversationRepository?.updateConversationIdentity(
                    conversationID = canonicalID,
                    aliases = aliases,
                    displayName = usableName
                )
            }
        }
    }

    fun markPrivateMessageRead(messageID: String) {
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            if (messageID in _readPrivateMessageIDs.value && !isMessageUnreadLocked(messageID)) return
            canonicalizePrivateConversationStateLocked()
            markMessageReadInMemoryLocked(messageID)
            conversationRepository?.markRead(messageID)
        }
    }

    fun markPrivateConversationRead(conversationID: String) {
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            markPrivateConversationReadLocked(
                ContactDirectory.canonicalConversationId(conversationID)
            )
        }
    }

    fun isPrivateMessageRead(messageID: String): Boolean =
        messageID in _readPrivateMessageIDs.value

    suspend fun setPrivateConversationRead(
        conversationID: String,
        isRead: Boolean
    ): Boolean {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        if (isRead) {
            val pending = synchronized(this) {
                if (privateConversationWritesSuspended) return false
                markPrivateConversationReadLocked(canonicalID)
            }
            return pending?.await()?.success ?: true
        }
        val (captureSeq, generation, pending) = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            val repository = conversationRepository
            if (repository == null) {
                val targetID = pickMessageToMarkUnreadLocked(canonicalID) ?: return false
                markMessageUnreadInMemoryLocked(canonicalID, targetID)
                return true
            }
            Triple(
                readStateSeq,
                privateConversationGeneration,
                repository.enqueueSetConversationRead(canonicalID, false)
            )
        }
        val result = pending.await()
        if (!result.success) return false
        synchronized(this) {
            if (privateConversationWritesSuspended || generation != privateConversationGeneration) {
                return false
            }
            if ((lastMarkedAllReadSeq[canonicalID.lowercase()] ?: 0L) > captureSeq) {
                return true
            }
            result.affectedMessageID?.let { targetID ->
                markMessageUnreadInMemoryLocked(canonicalID, targetID)
            }
        }
        return true
    }

    private fun markPrivateConversationReadLocked(
        canonicalID: String
    ): kotlinx.coroutines.Deferred<ConversationReadResult>? {
        canonicalizePrivateConversationStateLocked()
        val messageIDs = linkedSetOf<String>()
        _privateMessages.value.forEach { (key, messages) ->
            if (ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            ) {
                messages.mapTo(messageIDs, BitchatMessage::id)
            }
        }
        val updatedUnread = linkedMapOf<String, Set<String>>()
        _unreadPrivateMessageIDsByConversation.value.forEach { (key, ids) ->
            if (ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            ) {
                messageIDs.addAll(ids)
            } else if (ids.isNotEmpty()) {
                updatedUnread[key] = ids
            }
        }
        _readPrivateMessageIDs.value = _readPrivateMessageIDs.value + messageIDs
        publishUnreadLocked(updatedUnread)
        lastMarkedAllReadSeq[canonicalID.lowercase()] = ++readStateSeq
        return conversationRepository?.enqueueSetConversationRead(canonicalID, true)
    }

    private fun pickMessageToMarkUnreadLocked(canonicalID: String): String? {
        val messages = _privateMessages.value
            .filterKeys { key ->
                ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            .values
            .flatten()
            .distinctBy(BitchatMessage::id)
            .let(PrivateMessageArrivalOrder::order)
        if (messages.isEmpty()) return null
        return messages.asReversed()
            .firstOrNull { it.author == MessageAuthor.Other && !MessageReactionCodec.isReaction(it) }
            ?.id
            ?: messages.last().id
    }

    private fun publishUnreadLocked(byConversation: Map<String, Set<String>>) {
        val cleaned = linkedMapOf<String, Set<String>>()
        byConversation.forEach { (conversationID, ids) ->
            if (ids.isNotEmpty()) {
                cleaned[conversationID] = ids.toSet()
            }
        }
        if (cleaned != _unreadPrivateMessageIDsByConversation.value) {
            _unreadPrivateMessageIDsByConversation.value = cleaned
            _unreadPrivateMessageCounts.value = cleaned.mapValues { it.value.size }
        } else if (cleaned.mapValues { it.value.size } != _unreadPrivateMessageCounts.value) {
            _unreadPrivateMessageCounts.value = cleaned.mapValues { it.value.size }
        }
    }

    private fun markMessageReadInMemoryLocked(messageID: String) {
        _readPrivateMessageIDs.value = _readPrivateMessageIDs.value + messageID
        removeUnreadMessageIDLocked(messageID)
    }

    private fun markMessageUnreadInMemoryLocked(conversationID: String, messageID: String) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        _readPrivateMessageIDs.value = _readPrivateMessageIDs.value - messageID
        val updated = linkedMapOf<String, MutableSet<String>>()
        _unreadPrivateMessageIDsByConversation.value.forEach { (key, ids) ->
            val remaining = ids - messageID
            if (remaining.isNotEmpty()) {
                updated.getOrPut(ContactDirectory.canonicalConversationId(key)) { linkedSetOf() }
                    .addAll(remaining)
            }
        }
        updated.getOrPut(canonicalID) { linkedSetOf() }.add(messageID)
        publishUnreadLocked(updated)
    }

    private fun removeMessageReadStateLocked(messageID: String) {
        _readPrivateMessageIDs.value = _readPrivateMessageIDs.value - messageID
        removeUnreadMessageIDLocked(messageID)
    }

    private fun removeUnreadMessageIDLocked(messageID: String) {
        var changed = false
        val updated = linkedMapOf<String, Set<String>>()
        _unreadPrivateMessageIDsByConversation.value.forEach { (key, ids) ->
            if (messageID in ids) {
                changed = true
                val remaining = ids - messageID
                if (remaining.isNotEmpty()) updated[key] = remaining
            } else if (ids.isNotEmpty()) {
                updated[key] = ids
            }
        }
        if (changed) publishUnreadLocked(updated)
    }

    private fun removeUnreadMessageIDsLocked(messageIDs: Set<String>) {
        if (messageIDs.isEmpty()) return
        var changed = false
        val updated = linkedMapOf<String, Set<String>>()
        _unreadPrivateMessageIDsByConversation.value.forEach { (key, ids) ->
            val remaining = ids - messageIDs
            if (remaining.size != ids.size) changed = true
            if (remaining.isNotEmpty()) updated[key] = remaining
        }
        if (changed) publishUnreadLocked(updated)
    }

    private fun isMessageUnreadLocked(messageID: String): Boolean =
        _unreadPrivateMessageIDsByConversation.value.values.any { messageID in it }

    private fun unreadMessageIDsForConversationLocked(canonicalID: String): Set<String> =
        _unreadPrivateMessageIDsByConversation.value.entries
            .filter { (key, _) ->
                ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            .flatMapTo(linkedSetOf()) { it.value }

    private fun onPersistedMessagesPruned(prunedMessageIDs: Set<String>) {
        if (prunedMessageIDs.isEmpty()) return
        synchronized(this) {
            _readPrivateMessageIDs.value = _readPrivateMessageIDs.value - prunedMessageIDs
            removeUnreadMessageIDsLocked(prunedMessageIDs)
        }
    }

    fun deletePrivateConversation(peerOrConversationID: String): Set<String> {
        synchronized(this) {
            val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
            val matchingKeys = _privateMessages.value.keys.filterTo(linkedSetOf()) { key ->
                ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            val aliases = (matchingKeys + peerOrConversationID + canonicalID)
                .flatMap { key ->
                    runCatching {
                        ContactDirectory.aliasesForConversation(key).toList()
                    }.getOrDefault(listOf(key))
                }
                .toSet()
            val messageIDs = matchingKeys
                .flatMapTo(linkedSetOf()) { _privateMessages.value[it].orEmpty().map { it.id } }

            // Queue the database deletion while holding the same lock used by addPrivateMessage.
            // A genuinely new arrival is therefore queued after the delete and starts a fresh chat.
            conversationRepository?.deleteConversation(canonicalID, aliases)

            val updated = _privateMessages.value.toMutableMap()
            matchingKeys.forEach(updated::remove)
            _privateMessages.value = updated
            removeConversationDisplayNamesLocked(canonicalID)
            val unreadForConversation = unreadMessageIDsForConversationLocked(canonicalID)
            _readPrivateMessageIDs.value =
                _readPrivateMessageIDs.value - messageIDs - unreadForConversation
            publishUnreadLocked(
                _unreadPrivateMessageIDsByConversation.value.filterKeys { key ->
                    !ContactDirectory.canonicalConversationId(key)
                        .equals(canonicalID, ignoreCase = true)
                }
            )
            if (
                _selectedPrivateChatPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(canonicalID, ignoreCase = true) == true
            ) {
                _selectedPrivateChatPeer.value = null
            }
            if (isViewingPrivateConversationLocked(canonicalID)) {
                _visiblePrivateChatPeer.value = null
                visiblePrivateChatOwner = null
            }
            return messageIDs
        }
    }

    /**
     * Deletes a conversation in a way [restoreDeletedConversation] can undo. The caller must call
     * [finishConversationDeletion] with the result once an undo is no longer offered.
     */
    suspend fun deletePrivateConversationAndWait(
        peerOrConversationID: String
    ): DeletedPrivateConversation? {
        loadPrivateConversationHistory(peerOrConversationID)
        val deletion = synchronized(this) {
            if (privateConversationWritesSuspended) return null
            buildDeletedConversationLocked(peerOrConversationID)
        }
        val repository = conversationRepository ?: return null
        if (
            !repository.deleteConversationKeepingMediaAndWait(
                deletion.conversationID,
                deletion.aliases,
                deletion.deletionID
            )
        ) {
            return null
        }
        synchronized(this) {
            val updated = _privateMessages.value.toMutableMap()
            updated.keys.toList().forEach { key ->
                if (
                    ContactDirectory.canonicalConversationId(key)
                        .equals(deletion.conversationID, ignoreCase = true)
                ) {
                    val remaining = updated[key].orEmpty().filterNot {
                        it.id in deletion.messageIDs
                    }
                    if (remaining.isEmpty()) updated.remove(key) else updated[key] = remaining
                }
            }
            _privateMessages.value = updated
            removeConversationDisplayNamesLocked(deletion.conversationID)
            _readPrivateMessageIDs.value =
                _readPrivateMessageIDs.value - deletion.messageIDs
            removeUnreadMessageIDsLocked(deletion.unreadMessageIDs + deletion.messageIDs)
            canonicalizePrivateConversationStateLocked()
            if (
                _selectedPrivateChatPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(deletion.conversationID, ignoreCase = true) == true
            ) {
                _selectedPrivateChatPeer.value = null
            }
            if (isViewingPrivateConversationLocked(deletion.conversationID)) {
                _visiblePrivateChatPeer.value = null
                visiblePrivateChatOwner = null
            }
        }
        return deletion
    }

    suspend fun restoreDeletedConversation(
        deletion: DeletedPrivateConversation
    ): Boolean {
        val repository = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            conversationRepository
        } ?: return false
        val restoredDisplayName =
            ContactDirectory.resolve(deletion.conversationID).displayName
                ?: deletion.displayName
        if (
            !repository.restoreConversationAndWait(
                conversationID = deletion.conversationID,
                aliases = deletion.aliases,
                displayName = restoredDisplayName,
                messages = deletion.messages,
                readMessageIDs = deletion.readMessageIDs
            )
        ) {
            return false
        }
        finishConversationDeletion(deletion)
        synchronized(this) {
            seenMessageIds.removeAll(deletion.messageIDs)
            deletion.messages.forEach { message ->
                addPrivateMessageLocked(
                    peerID = deletion.conversationID,
                    msg = message,
                    forceRead = message.id in deletion.readMessageIDs,
                    persistAsynchronously = false
                )
                if (message.id in deletion.unreadMessageIDs) {
                    markMessageUnreadInMemoryLocked(deletion.conversationID, message.id)
                }
            }
            restoredDisplayName?.let {
                updateConversationDisplayNameLocked(deletion.conversationID, it)
            }
        }
        return true
    }

    /**
     * Deletes the files [deletion] kept for an undo, unless something else, such as another
     * deletion that can still be undone, uses them.
     */
    fun finishConversationDeletion(deletion: DeletedPrivateConversation) {
        synchronized(this) {
            // A panic wipe takes the files itself, and nothing may touch the database after it.
            if (privateConversationWritesSuspended) return
            conversationRepository?.deletePendingMedia(deletion.deletionID)
        }
    }

    /**
     * Marks a failed private message as being sent again. Returns false if it is not failed any
     * more, because it arrived after all or another retry took it.
     */
    fun claimFailedPrivateMessage(messageID: String): Boolean = synchronized(this) {
        if (!isFailedPrivateMessage(messageID)) return false
        updatePrivateMessageStatus(messageID, DeliveryStatus.Sending)
        !isFailedPrivateMessage(messageID)
    }

    fun isFailedPrivateMessage(messageID: String): Boolean = _privateMessages.value.values
        .firstNotNullOfOrNull { messages -> messages.firstOrNull { it.id == messageID } }
        ?.deliveryStatus is DeliveryStatus.Failed

    private fun buildDeletedConversationLocked(
        peerOrConversationID: String
    ): DeletedPrivateConversation {
        val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
        val matchingKeys = _privateMessages.value.keys.filterTo(linkedSetOf()) { key ->
            ContactDirectory.canonicalConversationId(key)
                .equals(canonicalID, ignoreCase = true)
        }
        val aliases = (matchingKeys + peerOrConversationID + canonicalID)
            .flatMap { key ->
                runCatching {
                    ContactDirectory.aliasesForConversation(key).toList()
                }.getOrDefault(listOf(key))
            }
            .toSet()
        val messages = matchingKeys
            .flatMap { _privateMessages.value[it].orEmpty() }
            .distinctBy(BitchatMessage::id)
        val messageIDs = messages.mapTo(linkedSetOf(), BitchatMessage::id)
        val unreadIDs = unreadMessageIDsForConversationLocked(canonicalID)
        val readIDs = (_readPrivateMessageIDs.value.intersect(messageIDs)) - unreadIDs
        return DeletedPrivateConversation(
            conversationID = canonicalID,
            aliases = aliases,
            displayName = _privateConversationDisplayNames.value.entries
                .firstOrNull { (key, _) ->
                    ContactDirectory.canonicalConversationId(key)
                        .equals(canonicalID, ignoreCase = true)
                }
                ?.value
                ?: ContactDirectory.resolve(canonicalID).displayName,
            messages = messages,
            readMessageIDs = readIDs,
            unreadMessageCount = unreadIDs.size,
            unreadMessageIDs = unreadIDs
        )
    }

    fun removePrivateMessage(messageID: String) {
        synchronized(this) {
            val updated = _privateMessages.value.toMutableMap()
            var changed = false
            updated.keys.toList().forEach { conversationID ->
                val messages = updated[conversationID].orEmpty()
                if (messages.any { it.id == messageID }) {
                    val remaining = messages.filterNot { it.id == messageID }
                    if (remaining.isEmpty()) {
                        updated.remove(conversationID)
                    } else {
                        updated[conversationID] = remaining
                    }
                    changed = true
                }
            }
            if (!changed) return
            conversationRepository?.deleteMessage(messageID)
            _privateMessages.value = updated
            val retainedConversationIDs = updated.keys
                .mapTo(mutableSetOf()) {
                    ContactDirectory.canonicalConversationId(it).lowercase()
                }
            _privateConversationDisplayNames.value =
                _privateConversationDisplayNames.value.filterKeys {
                    ContactDirectory.canonicalConversationId(it).lowercase() in
                        retainedConversationIDs
                }
            removeMessageReadStateLocked(messageID)
        }
    }

    /**
     * Atomically hides all conversations, rejects in-flight transport deliveries, then waits for
     * every earlier database write and the panic wipe itself to finish.
     */
    suspend fun panicClearPrivateConversations(): Boolean {
        val repository = synchronized(this) {
            privateConversationWritesSuspended = true
            privateConversationGeneration += 1
            readStateSeq += 1
            lastMarkedAllReadSeq.clear()
            _privateMessages.value = emptyMap()
            _readPrivateMessageIDs.value = emptySet()
            _unreadPrivateMessageIDsByConversation.value = emptyMap()
            _unreadPrivateMessageCounts.value = emptyMap()
            _privateConversationDisplayNames.value = emptyMap()
            _selectedPrivateChatPeer.value = null
            _visiblePrivateChatPeer.value = null
            visiblePrivateChatOwner = null
            conversationRepository
        }
        return repository?.clearAllAndWait() ?: true
    }

    fun resumePrivateConversationsAfterPanic() {
        synchronized(this) {
            privateConversationWritesSuspended = false
        }
    }

    fun addChannelMessage(channel: String, msg: BitchatMessage) {
        synchronized(this) {
            if (seenMessageIds.contains(msg.id) ||
                _channelMessages.value[channel].orEmpty().any { it.id == msg.id }
            ) return
            rememberPublicMessageID(msg.id)
            val map = _channelMessages.value.toMutableMap()
            val list = appendPublicMessage(map.remove(channel).orEmpty(), msg)
            map[channel] = list
            while (map.size > MAX_RETAINED_CHANNEL_TIMELINES) map.remove(map.keys.first())
            _channelMessages.value = map
        }
    }

    /** Records the ID a published location-channel message is known by on other devices. */
    fun setChannelMessageWireID(channel: String, messageID: String, wireMessageID: String) {
        synchronized(this) {
            val messages = _channelMessages.value[channel] ?: return
            if (messages.none { it.id == messageID }) return
            _channelMessages.value = _channelMessages.value + (
                channel to messages.map {
                    if (it.id == messageID) it.copy(wireMessageID = wireMessageID) else it
                }
            )
        }
    }

    private fun appendPublicMessage(messages: List<BitchatMessage>, message: BitchatMessage) =
        buildList(minOf(MAX_PUBLIC_TIMELINE_MESSAGES, messages.size + 1)) {
            val start = (messages.size - MAX_PUBLIC_TIMELINE_MESSAGES + 1).coerceAtLeast(0)
            for (index in start until messages.size) add(messages[index])
            add(message)
        }

    private fun appendToPublicTimeline(message: BitchatMessage) {
        val messages = _publicMessages.value
        if (messages.size >= MAX_PUBLIC_TIMELINE_MESSAGES) {
            val oldest = messages.first()
            retainedPublicMessageIds.remove(oldest.id)
            livePublicMessageIds.remove(oldest.id)
            forgetNearbyLocked(setOf(oldest.id), PublicMessageKeys.of(oldest))
        }
        retainedPublicMessageIds.add(message.id)
        _publicMessages.value = appendPublicMessage(messages, message)
    }

    private fun rememberPublicMessageID(id: String) {
        seenMessageIds.add(id)
        recentPublicMessageIds.add(id)
        if (recentPublicMessageIds.size > MAX_RECENT_PUBLIC_MESSAGE_IDS) {
            val oldest = recentPublicMessageIds.first()
            recentPublicMessageIds.remove(oldest)
            seenMessageIds.remove(oldest)
        }
    }

    private fun rememberPublicMessageKey(key: String) {
        if (!seenPublicMessageKeys.add(key)) return
        recentPublicMessageKeys.addLast(key)
        if (recentPublicMessageKeys.size > MAX_RECENT_PUBLIC_MESSAGE_IDS) {
            seenPublicMessageKeys.remove(recentPublicMessageKeys.removeFirst())
        }
    }

    /**
     * Clear the mesh timeline with its stored history and files. Joined channels stay, and so do
     * the replay dedup records, which are stored as long as peers may repeat a message.
     */
    fun clearPublicMessages() {
        synchronized(this) {
            val rows = _publicMessages.value
            refuseStreamsOfLocked(rows)
            _publicMessages.value = emptyList()
            retainedPublicMessageIds.clear()
            livePublicMessageIds.clear()
            nearbyRestore?.isCleared = true
            if (!privateConversationWritesSuspended) {
                conversationRepository?.clearNearby(
                    rows.filterNot { it.isAppNotice }.flatMapTo(linkedSetOf(), PublicMessageKeys::of)
                )
            }
        }
    }

    /** Clear visible ephemeral history while retaining the bounded recent replay window. */
    fun clearPublicTimelines() {
        synchronized(this) {
            clearPublicMessages()
            _channelMessages.value = emptyMap()
        }
    }

    fun clearChannelMessages(channel: String, remove: Boolean = false) {
        synchronized(this) {
            val messages = _channelMessages.value.toMutableMap()
            if (remove) messages.remove(channel) else if (channel in messages) messages[channel] = emptyList()
            _channelMessages.value = messages
        }
    }

    fun removeGeohashMessagesFromSender(pubkeyHex: String) {
        synchronized(this) {
            val messages = _channelMessages.value.mapValues { (channel, list) ->
                if (!channel.startsWith("geo:")) list
                else list.filterNot { it.senderNostrPubkey.equals(pubkeyHex, ignoreCase = true) }
            }
            _channelMessages.value = messages
        }
    }

    fun removeBridgedMessagesFromSender(pubkeyHex: String) {
        synchronized(this) {
            deletePublicRowsLocked(
                _publicMessages.value.filter {
                    it.isBridged && it.senderNostrPubkey.equals(pubkeyHex, ignoreCase = true)
                }
            )
        }
    }

    // Clear all in-memory state (used for full app shutdown)
    fun clear() {
        synchronized(this) {
            seenMessageIds.clear()
            reservedPrivateMessageIds.clear()
            restoredDuringReservationIds.clear()
            privateConversationGeneration += 1
            seenPublicMessageKeys.clear()
            retainedPublicMessageIds.clear()
            livePublicMessageIds.clear()
            nearbyRestore?.done?.countDown()
            nearbyRestore = null
            recentPublicMessageIds.clear()
            recentPublicMessageKeys.clear()
            PrivateMessageArrivalOrder.clear()
            privateWritesSinceGlobalPrune = 0
            peerIdsByTransport.clear()
            directPeerIdsByTransport.clear()
            _peers.value = emptyList()
            _directPeers.value = emptySet()
            _publicMessages.value = emptyList()
            _privateMessages.value = emptyMap()
            _readPrivateMessageIDs.value = emptySet()
            _unreadPrivateMessageIDsByConversation.value = emptyMap()
            _unreadPrivateMessageCounts.value = emptyMap()
            _privateConversationDisplayNames.value = emptyMap()
            _channelMessages.value = emptyMap()
            _nickname.value = ""
            _selectedPrivateChatPeer.value = null
            _visiblePrivateChatPeer.value = null
            visiblePrivateChatOwner = null
            readStateSeq += 1
            lastMarkedAllReadSeq.clear()
        }
    }

    fun restorePrivateConversations(snapshot: PersistedConversationSnapshot) {
        restorePrivateConversations(snapshot, capturedAtSeq = Long.MAX_VALUE)
    }

    private fun restorePrivateConversations(
        snapshot: PersistedConversationSnapshot,
        capturedAtSeq: Long
    ) {
        synchronized(this) {
            if (privateConversationWritesSuspended) return
            val liveChats = _privateMessages.value
            val liveMessageIDs = liveChats.values.flatten().map { it.id }
            PrivateMessageArrivalOrder.restore(
                snapshot.arrivalOrder,
                liveMessageIDs,
                snapshot.receivedAtByMessageID,
                snapshot.arrivalSequenceByMessageID
            )

            val merged = linkedMapOf<String, MutableList<BitchatMessage>>()
            snapshot.chats.forEach { (conversationID, messages) ->
                if (messages.isNotEmpty()) {
                    merged.getOrPut(conversationID) { mutableListOf() }.addAll(messages)
                }
            }
            liveChats.forEach { (conversationID, messages) ->
                val target = merged.getOrPut(conversationID) { mutableListOf() }
                messages
                    .filterNot { it.id in snapshot.deletedMessageIDs }
                    .forEach { live ->
                        val existingIndex = target.indexOfFirst { it.id == live.id }
                        if (existingIndex >= 0) {
                            target[existingIndex] = live
                        } else {
                            target.add(live)
                        }
                    }
            }

            merged.values.flatten().forEach { message ->
                if (message.id in reservedPrivateMessageIds) {
                    restoredDuringReservationIds.add(message.id)
                }
                seenMessageIds.add(message.id)
            }
            seenMessageIds.addAll(snapshot.deletedMessageIDs)

            val liveUnreadIDs = _unreadPrivateMessageIDsByConversation.value.values
                .flatten()
                .toSet()
            val snapshotUnreadByConversation = resolveSnapshotUnreadIDs(snapshot)
            val forcedReadFromMarkAll = linkedSetOf<String>()
            val eligibleSnapshotUnread = linkedMapOf<String, MutableSet<String>>()
            snapshotUnreadByConversation.forEach { (conversationID, ids) ->
                val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
                val filtered = ids.filterTo(linkedSetOf()) { id ->
                    id !in snapshot.deletedMessageIDs
                }
                if (filtered.isEmpty()) return@forEach
                val markedAllSeq = lastMarkedAllReadSeq[canonicalID.lowercase()] ?: 0L
                if (markedAllSeq > capturedAtSeq) {
                    forcedReadFromMarkAll.addAll(filtered - liveUnreadIDs)
                } else {
                    eligibleSnapshotUnread
                        .getOrPut(canonicalID) { linkedSetOf() }
                        .addAll(filtered)
                }
            }

            val mergedRead = (
                (snapshot.readMessageIDs - liveUnreadIDs) +
                    _readPrivateMessageIDs.value +
                    forcedReadFromMarkAll
                ) - snapshot.deletedMessageIDs
            _readPrivateMessageIDs.value = mergedRead

            val mergedUnread = linkedMapOf<String, MutableSet<String>>()
            _unreadPrivateMessageIDsByConversation.value.forEach { (conversationID, ids) ->
                val remaining = ids.filterTo(linkedSetOf()) { it !in snapshot.deletedMessageIDs }
                if (remaining.isNotEmpty()) {
                    mergedUnread
                        .getOrPut(ContactDirectory.canonicalConversationId(conversationID)) {
                            linkedSetOf()
                        }
                        .addAll(remaining)
                }
            }
            eligibleSnapshotUnread.forEach { (canonicalID, ids) ->
                val remaining = ids.filterTo(linkedSetOf()) { it !in mergedRead }
                if (remaining.isNotEmpty()) {
                    mergedUnread.getOrPut(canonicalID) { linkedSetOf() }.addAll(remaining)
                }
            }
            publishUnreadLocked(mergedUnread)
            _privateConversationDisplayNames.value =
                snapshot.displayNames + _privateConversationDisplayNames.value
            _privateMessages.value = ContactDirectory.canonicalizePrivateChats(
                merged.mapValues { (_, messages) ->
                    PrivateMessageArrivalOrder.order(messages.distinctBy { it.id })
                }
            )
            canonicalizePrivateConversationStateLocked()
        }
    }

    private fun resolveSnapshotUnreadIDs(
        snapshot: PersistedConversationSnapshot
    ): Map<String, Set<String>> {
        if (snapshot.unreadMessageIDsByConversation.isNotEmpty()) {
            return snapshot.unreadMessageIDsByConversation
        }
        if (snapshot.unreadCounts.isEmpty()) return emptyMap()
        return buildMap {
            snapshot.unreadCounts.forEach { (conversationID, count) ->
                if (count <= 0) return@forEach
                val fromChats = snapshot.chats[conversationID]
                    .orEmpty()
                    .filterNot { it.id in snapshot.readMessageIDs }
                    .mapTo(linkedSetOf(), BitchatMessage::id)
                val ids = linkedSetOf<String>()
                fromChats.take(count).forEach(ids::add)
                var syntheticIndex = 0
                while (ids.size < count) {
                    ids.add("snapshot-unread:$conversationID:${syntheticIndex++}")
                }
                put(conversationID, ids)
            }
        }
    }

    private fun updateConversationDisplayNameLocked(
        conversationID: String,
        displayName: String
    ) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        val updated = _privateConversationDisplayNames.value
            .filterKeys { key ->
                !ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
            .toMutableMap()
        updated[canonicalID] = displayName
        _privateConversationDisplayNames.value = updated
    }

    private fun removeConversationDisplayNamesLocked(conversationID: String) {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        _privateConversationDisplayNames.value =
            _privateConversationDisplayNames.value.filterKeys { key ->
                !ContactDirectory.canonicalConversationId(key)
                    .equals(canonicalID, ignoreCase = true)
            }
    }

    /**
     * Identity mappings can become richer after a Noise handshake or favorite/Nostr update.
     * Keep every process-wide projection on the same canonical key so unread/read/delete updates
     * cannot leave a stale alias behind.
     */
    private fun canonicalizePrivateConversationStateLocked() {
        val canonicalChats = ContactDirectory.canonicalizePrivateChats(_privateMessages.value)
        if (canonicalChats != _privateMessages.value) {
            _privateMessages.value = canonicalChats
        }

        val canonicalUnread = linkedMapOf<String, MutableSet<String>>()
        _unreadPrivateMessageIDsByConversation.value.forEach { (conversationID, ids) ->
            if (ids.isEmpty()) return@forEach
            val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
            canonicalUnread.getOrPut(canonicalID) { linkedSetOf() }.addAll(ids)
        }
        publishUnreadLocked(canonicalUnread)

        val canonicalDisplayNames = linkedMapOf<String, String>()
        _privateConversationDisplayNames.value.forEach { (conversationID, displayName) ->
            if (displayName.isBlank()) return@forEach
            canonicalDisplayNames[
                ContactDirectory.canonicalConversationId(conversationID)
            ] = displayName
        }
        if (canonicalDisplayNames != _privateConversationDisplayNames.value) {
            _privateConversationDisplayNames.value = canonicalDisplayNames
        }

        _selectedPrivateChatPeer.value?.let { selected ->
            val canonicalSelected = ContactDirectory.canonicalConversationId(selected)
            if (canonicalSelected != selected) {
                _selectedPrivateChatPeer.value = canonicalSelected
            }
        }
        _visiblePrivateChatPeer.value?.let { visible ->
            val canonicalVisible = ContactDirectory.canonicalConversationId(visible)
            if (canonicalVisible != visible) {
                _visiblePrivateChatPeer.value = canonicalVisible
            }
        }
    }

    private fun prunePrivateMessagesLocked(recentConversationID: String) {
        val chats = _privateMessages.value.toMutableMap()
        val removedIDs = linkedSetOf<String>()
        val recentKey = chats.keys.firstOrNull { key ->
            ContactDirectory.canonicalConversationId(key)
                .equals(recentConversationID, ignoreCase = true)
        }
        if (recentKey != null) {
            val messages = chats[recentKey].orEmpty()
            val excess =
                messages.size - ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION
            if (excess > 0) {
                val removable = messages
                    .dropLast(1)
                    .sortedWith(privateMessagePruneComparator())
                    .take(excess)
                    .mapTo(linkedSetOf()) { it.id }
                removedIDs.addAll(removable)
                chats[recentKey] = messages.filterNot { it.id in removable }
            }
        }

        privateWritesSinceGlobalPrune += 1
        if (privateWritesSinceGlobalPrune >= 64) {
            privateWritesSinceGlobalPrune = 0
            var totalMessages = chats.values.sumOf { it.size }
            var totalPayloadBytes = chats.values
                .asSequence()
                .flatten()
                .sumOf(::privateMessagePayloadBytes)
            if (
                totalMessages > ConversationDatabase.MAX_MESSAGES_TOTAL ||
                totalPayloadBytes > ConversationDatabase.MAX_PAYLOAD_BYTES
            ) {
                val candidates = chats.values
                    .asSequence()
                    .flatMap { messages -> messages.dropLast(1).asSequence() }
                    .sortedWith(privateMessagePruneComparator())
                    .iterator()
                while (
                    candidates.hasNext() &&
                    (
                        totalMessages > ConversationDatabase.MAX_MESSAGES_TOTAL ||
                            totalPayloadBytes > ConversationDatabase.MAX_PAYLOAD_BYTES
                        )
                ) {
                    val candidate = candidates.next()
                    if (!removedIDs.add(candidate.id)) continue
                    totalMessages -= 1
                    totalPayloadBytes -= privateMessagePayloadBytes(candidate)
                }
                if (
                    totalMessages > ConversationDatabase.MAX_MESSAGES_TOTAL ||
                    totalPayloadBytes > ConversationDatabase.MAX_PAYLOAD_BYTES
                ) {
                    // Enforce the hard bound even when every conversation contains only its
                    // newest message. Read conversations still sort ahead of unread ones.
                    val latestCandidates = chats.values
                        .asSequence()
                        .flatten()
                        .filterNot { it.id in removedIDs }
                        .sortedWith(privateMessagePruneComparator())
                        .iterator()
                    while (
                        latestCandidates.hasNext() &&
                        (
                            totalMessages > ConversationDatabase.MAX_MESSAGES_TOTAL ||
                                totalPayloadBytes > ConversationDatabase.MAX_PAYLOAD_BYTES
                            )
                    ) {
                        val candidate = latestCandidates.next()
                        if (!removedIDs.add(candidate.id)) continue
                        totalMessages -= 1
                        totalPayloadBytes -= privateMessagePayloadBytes(candidate)
                    }
                }
                if (removedIDs.isNotEmpty()) {
                    chats.keys.toList().forEach { key ->
                        chats[key] = chats[key].orEmpty().filterNot {
                            it.id in removedIDs
                        }
                    }
                }
            }
        }

        if (removedIDs.isNotEmpty()) {
            _privateMessages.value = chats.filterValues { it.isNotEmpty() }
            _readPrivateMessageIDs.value = _readPrivateMessageIDs.value - removedIDs
            removeUnreadMessageIDsLocked(removedIDs)
        }
    }

    private fun privateMessagePruneComparator(): Comparator<BitchatMessage> =
        compareByDescending<BitchatMessage> {
            it.id in _readPrivateMessageIDs.value
        }.thenBy {
            PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MAX_VALUE
        }

    private fun privateMessagePayloadBytes(message: BitchatMessage): Long =
        message.content.toByteArray(Charsets.UTF_8).size.toLong() +
            (message.encryptedContent?.size ?: 0) +
            message.mentions.orEmpty().sumOf {
                it.toByteArray(Charsets.UTF_8).size
            }
}

private data class PendingPrivateMessagePersistence(
    val repository: ConversationRepository?,
    val conversationID: String,
    val aliases: Set<String>,
    val displayName: String?,
    val isRead: Boolean,
    val generation: Long,
    val markedAllReadSeq: Long = 0L
)

data class DeletedPrivateConversation(
    val conversationID: String,
    val aliases: Set<String>,
    val displayName: String?,
    val messages: List<BitchatMessage>,
    val readMessageIDs: Set<String>,
    val unreadMessageCount: Int,
    val unreadMessageIDs: Set<String> = emptySet(),
    val wasPinned: Boolean = false,
    val wasMuted: Boolean = false,
    val draft: String? = null,
    /** Names the files this deletion keeps for an undo, apart from those of other deletions. */
    val deletionID: String = java.util.UUID.randomUUID().toString()
) {
    val messageIDs: Set<String> = messages.mapTo(linkedSetOf(), BitchatMessage::id)
}

private val EMPTY_CONVERSATION_STORE_STATE =
    MutableStateFlow<ConversationStoreState>(ConversationStoreState.Ready).asStateFlow()
