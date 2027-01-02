package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.canBecome
import com.bitchat.android.nostr.GeohashConversationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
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
    private val _unreadPrivateMessageIDs = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /**
     * The unread messages of each conversation, as [ConversationRepository] last published them.
     * The database alone decides what is read: this class queues changes there and never edits this.
     */
    val unreadPrivateMessageIDs: StateFlow<Map<String, Set<String>>> =
        _unreadPrivateMessageIDs.asStateFlow()
    private val _privateConversationDisplayNames =
        MutableStateFlow<Map<String, String>>(emptyMap())
    val privateConversationDisplayNames: StateFlow<Map<String, String>> =
        _privateConversationDisplayNames.asStateFlow()

    @Volatile
    private var conversationRepository: ConversationRepository? = null
    @Volatile
    private var legacyGeohashRetiredHandler: (String) -> Unit = {}
    private var privateConversationWritesSuspended = false
    private var privateConversationGeneration = 0L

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

    /** Whether a peer is blocked by peer ID. Defaults to false on Wear. */
    @Volatile
    private var peerBlockLookup: (String) -> Boolean = { false }

    private val _nickname = MutableStateFlow("")
    val nickname: StateFlow<String> = _nickname.asStateFlow()

    private val _selectedPrivateChatPeer = MutableStateFlow<String?>(null)
    val selectedPrivateChatPeer: StateFlow<String?> = _selectedPrivateChatPeer.asStateFlow()

    private val _visiblePrivateChatPeer = MutableStateFlow<String?>(null)

    /**
     * The private or group chat on screen in the foreground. Unlike the selected one, it is null
     * while the app is in the background or another page covers the chat.
     */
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
     * Puts the chat with [peerID] on screen for [owner] and marks it read. Messages enter a chat
     * under the same lock, so each one is either marked read here or enters a chat that is already
     * on screen.
     */
    fun showPrivateChat(peerID: String, owner: Any) {
        synchronized(this) {
            val conversationID = ContactDirectory.canonicalConversationId(peerID)
            _visiblePrivateChatPeer.value = conversationID
            visiblePrivateChatOwner = owner
            if (!privateConversationWritesSuspended) {
                setPrivateConversationReadLocked(conversationID, isRead = true)
            }
        }
    }

    /**
     * Takes the visible chat off screen. With [owner] only if that one showed it, so an Activity on
     * its way out does not hide the chat of its successor. Returns whether it did.
     */
    fun hidePrivateChat(owner: Any? = null): Boolean = synchronized(this) {
        if (_visiblePrivateChatPeer.value == null) return false
        if (owner != null && visiblePrivateChatOwner !== owner) return false
        _visiblePrivateChatPeer.value = null
        visiblePrivateChatOwner = null
        true
    }

    fun isViewingPrivateConversation(conversationID: String): Boolean {
        val visible = _visiblePrivateChatPeer.value ?: return false
        return ContactDirectory.canonicalConversationId(visible)
            .equals(ContactDirectory.canonicalConversationId(conversationID), ignoreCase = true)
    }

    private fun isReadOnArrival(conversationID: String, message: BitchatMessage): Boolean =
        neverCountsAsUnread(message) || isViewingPrivateConversation(conversationID)

    private fun neverCountsAsUnread(message: BitchatMessage): Boolean =
        message.author != MessageAuthor.Other || MessageReactionCodec.isReaction(message)

    private fun attachRepositoryLocked(repository: ConversationRepository?) {
        if (repository !== conversationRepository) _unreadPrivateMessageIDs.value = emptyMap()
        conversationRepository = repository
        repository?.onUnreadChanged = { unread ->
            synchronized(this) {
                // Writes queued before a panic wipe still finish, and must not show anything again.
                if (repository === conversationRepository && !privateConversationWritesSuspended) {
                    _unreadPrivateMessageIDs.value = unread
                }
            }
        }
    }

    /** Wires the SharedPreferences-backed sender block checks before persistence initializes. */
    fun initializeBlockedSenders(context: Context) {
        val senders = BlockedSenders(context.applicationContext ?: context)
        isPublicSenderBlocked = senders::sent
        peerBlockLookup = senders::isBlockedPeer
    }

    fun initializeConversationPersistence(
        context: Context,
        legacyGeohashPreferenceAliases: () -> Set<String>? = { emptySet() },
        onLegacyGeohashRetired: (String) -> Unit = {}
    ) {
        initializeBlockedSenders(context)
        val repository = ConversationRepository.getInstance(context.applicationContext)
        initializeConversationPersistence(
            repository = repository,
            legacyGeohashPreferenceAliases = legacyGeohashPreferenceAliases,
            onLegacyGeohashRetired = onLegacyGeohashRetired
        )
    }

    internal fun initializeConversationPersistence(
        repository: ConversationRepository,
        legacyGeohashPreferenceAliases: () -> Set<String>? = { emptySet() },
        onLegacyGeohashRetired: (String) -> Unit = {}
    ) {
        legacyGeohashRetiredHandler = onLegacyGeohashRetired
        synchronized(this) { attachRepositoryLocked(repository) }
        val rekeyedLegacyIDs = mutableSetOf<String>()
        repository.initialize(
            onLoaded = { snapshot ->
                if (synchronized(this) { privateConversationWritesSuspended }) return@initialize
                val preferenceAliases = runCatching { legacyGeohashPreferenceAliases() }.getOrNull()
                if (synchronized(this) { privateConversationWritesSuspended }) return@initialize
                if (preferenceAliases != null) {
                    val migratedPreferenceAliases = preferenceAliases
                        .asSequence()
                        .map { it.trim().lowercase() }
                        .filter {
                            ContactIdentityResolver.isNostrAlias(it) &&
                                GeohashConversationRegistry.get(it) != null
                        }
                        .toCollection(linkedSetOf())
                    GeohashConversationRegistry.retainStored(
                        conversationIDs = snapshot.chats.keys + migratedPreferenceAliases,
                        canonicalID = ContactDirectory::canonicalConversationId,
                        onLegacyGeohashRetired = onLegacyGeohashRetired
                    )
                    migratedPreferenceAliases
                        .filter { it !in rekeyedLegacyIDs && GeohashConversationRegistry.get(it) != null }
                        .forEach(onLegacyGeohashRetired)
                }
                restorePrivateConversations(snapshot)
            },
            onLegacyGeohashRekeyed = { legacyID ->
                if (synchronized(this) { privateConversationWritesSuspended }) return@initialize
                rekeyedLegacyIDs.add(legacyID.trim().lowercase())
                onLegacyGeohashRetired(legacyID)
            }
        )
        restoreNearbyHistory(repository)
    }

    /**
     * Restores database state again for a newly created UI, even if Android reused this process
     * after a controlled shutdown cleared the process-wide state.
     */
    fun reloadConversationPersistence(context: Context) {
        val repository = ConversationRepository.getInstance(context.applicationContext)
        synchronized(this) { attachRepositoryLocked(repository) }
        repository.reload(
            onLegacyGeohashRekeyed = { legacyID ->
                if (!synchronized(this) { privateConversationWritesSuspended }) {
                    legacyGeohashRetiredHandler(legacyID)
                }
            },
            onLoaded = ::restorePrivateConversations
        )
        restoreNearbyHistory(repository)
    }

    fun setConversationRepositoryForTest(
        repository: ConversationRepository?,
        isPublicSenderBlocked: (BitchatMessage) -> Boolean = { false }
    ) {
        synchronized(this) { attachRepositoryLocked(repository) }
        this.isPublicSenderBlocked = isPublicSenderBlocked
        this.peerBlockLookup = { false }
    }

    suspend fun awaitConversationPersistence() {
        conversationRepository?.awaitPendingWrites()
    }

    suspend fun loadPrivateConversationHistory(conversationID: String): Boolean {
        val repository = conversationRepository ?: return false
        val snapshot = repository.loadConversationAndWait(
            ContactDirectory.canonicalConversationId(conversationID)
        ) ?: return false
        restorePrivateConversations(snapshot)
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

    /** Returns true if [peerID] is blocked (always false on Wear where no block list is wired). */
    fun isSenderBlocked(peerID: String): Boolean = peerBlockLookup(peerID)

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

    /** Deletes outgoing channel files dropped from memory when no other timeline or store uses them. */
    private fun discardUnusedChannelMediaLocked(rows: Collection<BitchatMessage>) {
        if (privateConversationWritesSuspended || rows.isEmpty()) return
        val repository = conversationRepository ?: return
        val candidates = rows.asSequence()
            .filter { it.author == MessageAuthor.Me && it.type in MEDIA_MESSAGE_TYPES && it.content.isNotBlank() }
            .distinctBy(BitchatMessage::content)
            .toList()
        if (candidates.isEmpty()) return
        if (candidates.size == 1) {
            if (!isPublicMediaPath(candidates[0].content)) repository.deleteUnusedMedia(candidates[0])
            return
        }
        val activePaths = HashSet<String>()
        for (messages in sequenceOf(_publicMessages.value) + _channelMessages.value.values) {
            for (msg in messages) if (msg.type in MEDIA_MESSAGE_TYPES) activePaths.add(msg.content)
        }
        candidates.forEach { if (it.content !in activePaths) repository.deleteUnusedMedia(it) }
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
            if (row != null) {
                return if (isBlocked(row)) deletePublicRowsLocked(listOf(row))
                else removePublicRowsLocked(listOf(row))
            }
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
        if (!addPrivateMessageLocked(peerID, msg)) return false
        // A durable insert of the same message that is still being written must not add it as well.
        reservedPrivateMessageIds.remove(msg.id)
        val isRead = forceRead ||
            isReadOnArrival(ContactDirectory.canonicalConversationId(peerID), msg)
        persistPrivateMessageLocked(peerID, msg, isRead)
        true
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
            val previous = messages.getOrNull(index)
            val contentChanged = previous != null && previous.content != msg.content
            if (index >= 0) {
                messages[index] = msg
            } else {
                if (msg.id in seenMessageIds) return
                messages += msg
                seenMessageIds.add(msg.id)
            }
            map[matchingKey] = messages
            _privateMessages.value = ContactDirectory.canonicalizePrivateChats(map)
            val aliases = privateConversationAliases(peerID, canonicalID)
            conversationRepository?.upsertMessage(
                conversationID = canonicalID,
                aliases = aliases,
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = msg,
                isRead = forceRead || isReadOnArrival(canonicalID, msg)
            )
            // The stored row keeps the first content it was given, which for a live recording is the
            // partial file that is gone by now.
            if (previous != null && contentChanged) {
                conversationRepository?.replaceMessageContent(
                    expected = previous,
                    content = msg.content,
                    conversationID = canonicalID,
                    aliases = aliases
                )
            }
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
            val existingMessages = map[matchingKey].orEmpty()
            if (existingMessages.none { it.id == replacement.id } && replacement.id in seenMessageIds) {
                return
            }
            val messages = existingMessages
                .filterNot { it.id == replacement.id }
                .toMutableList()
            val index = messages.indexOfFirst { it.id == oldID }
            if (index >= 0) messages[index] = replacement else messages += replacement
            seenMessageIds.add(replacement.id)
            PrivateMessageArrivalOrder.transfer(oldID, replacement.id)
            map[matchingKey] = messages
            _privateMessages.value = ContactDirectory.canonicalizePrivateChats(map)
            conversationRepository?.replaceMessage(
                oldMessageID = oldID,
                conversationID = canonicalID,
                aliases = privateConversationAliases(peerID, canonicalID),
                displayName = ContactDirectory.resolve(canonicalID).displayName,
                message = replacement,
                isRead = forceRead || isReadOnArrival(canonicalID, replacement)
            )
        }
    }

    /**
     * Persists an incoming private message before it is admitted to UI, unread, haptic, or
     * notification state. Transport callbacks invoke this from their background worker.
     *
     * It is stored as unread even while its chat is on screen, and marked read once it has entered
     * the chat. If the user leaves before that, or the process ends, it was never seen.
     */
    suspend fun addPrivateMessageDurably(
        peerID: String,
        msg: BitchatMessage,
        forceRead: Boolean = false
    ): Boolean {
        val isRead = forceRead || neverCountsAsUnread(msg)
        val (write, generation) = synchronized(this) {
            if (privateConversationWritesSuspended || conversationRepository == null) return false
            if (seenMessageIds.contains(msg.id) || !reservedPrivateMessageIds.add(msg.id)) {
                return false
            }
            persistPrivateMessageLocked(peerID, msg, isRead) to privateConversationGeneration
        }
        val persisted = try {
            write?.await() == true
        } catch (cancelled: CancellationException) {
            write?.cancel()
            synchronized(this) { reservedPrivateMessageIds.remove(msg.id) }
            throw cancelled
        }
        return synchronized(this) {
            val isStillExpected = reservedPrivateMessageIds.remove(msg.id)
            if (
                !isStillExpected ||
                !persisted ||
                privateConversationWritesSuspended ||
                generation != privateConversationGeneration
            ) {
                return@synchronized false
            }
            // The history may have been read between this write and now, and shows it already.
            val isShown = seenMessageIds.contains(msg.id) || addPrivateMessageLocked(peerID, msg)
            val conversationID = ContactDirectory.canonicalConversationId(peerID)
            if (isShown && !isRead && isViewingPrivateConversation(conversationID)) {
                setPrivateConversationReadLocked(conversationID, isRead = true)
            }
            isShown
        }
    }

    private fun addPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage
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

        val displayName = ContactDirectory.resolve(conversationID).displayName
            ?: msg.nameOfOtherPerson(conversationID)
        displayName
            ?.takeUnless {
                it.isBlank() || it.equals("Unknown", ignoreCase = true)
            }
            ?.let { updateConversationDisplayNameLocked(conversationID, it) }
        prunePrivateMessagesLocked(conversationID)
        return true
    }

    /** Queues the write of a new message. The result tells whether it was not stored before. */
    private fun persistPrivateMessageLocked(
        peerID: String,
        msg: BitchatMessage,
        isRead: Boolean
    ): Deferred<Boolean>? {
        val conversationID = ContactDirectory.canonicalConversationId(peerID)
        val existingMessages = _privateMessages.value[conversationID].orEmpty()
        return conversationRepository?.upsertMessage(
            conversationID = conversationID,
            aliases = privateConversationAliases(peerID, conversationID),
            displayName = ContactDirectory.resolve(conversationID).displayName
                ?: (existingMessages + msg).asReversed()
                    .firstNotNullOfOrNull { it.nameOfOtherPerson(conversationID) },
            message = msg,
            isRead = isRead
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

    fun conversationIdForPrivateMessage(message: BitchatMessage): String? = synchronized(this) {
        _privateMessages.value.entries.firstOrNull { (_, messages) ->
            messages.any { it.matchesContentReplacementTarget(message, allowLiveVoiceFallback = false) }
        }?.key?.let(ContactDirectory::canonicalConversationId)
    }

    /**
     * Points a received media message at its downloaded file. Returns false if the change could not
     * be stored or the message no longer exists; the caller then still owns the file. Once stored,
     * the file belongs to the message even if this process's view of it was cleared meanwhile.
     */
    suspend fun replacePrivateMessageContent(
        expected: BitchatMessage,
        content: String,
        conversationID: String? = null
    ): Boolean {
        val canonicalID = conversationID?.let(ContactDirectory::canonicalConversationId)
        val aliases = if (conversationID != null && canonicalID != null) {
            privateConversationAliases(conversationID, canonicalID)
        } else {
            emptySet()
        }
        val (repository, generation) = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            conversationRepository to privateConversationGeneration
        }
        if (repository?.replaceMessageContentAndWait(expected, content, canonicalID, aliases) != true) {
            return false
        }
        synchronized(this) {
            if (generation != privateConversationGeneration) return true
            _privateMessages.value = _privateMessages.value.mapValues { (key, messages) ->
                val sameConversation = canonicalID == null ||
                    ContactDirectory.canonicalConversationId(key).equals(canonicalID, ignoreCase = true)
                if (!sameConversation || messages.none {
                        it.matchesContentReplacementTarget(
                            expected,
                            allowLiveVoiceFallback = canonicalID != null
                        )
                    }
                ) {
                    messages
                } else {
                    messages.map {
                        if (it.matchesContentReplacementTarget(
                                expected,
                                allowLiveVoiceFallback = canonicalID != null
                            )
                        ) it.copy(content = content)
                        else it
                    }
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

    /** Returns once the change is stored and shows in [unreadPrivateMessageIDs]. */
    suspend fun setPrivateConversationRead(
        conversationID: String,
        isRead: Boolean
    ): Boolean {
        val write = synchronized(this) {
            if (privateConversationWritesSuspended) return false
            setPrivateConversationReadLocked(
                ContactDirectory.canonicalConversationId(conversationID),
                isRead
            )
        }
        return write?.await() == true
    }

    private fun setPrivateConversationReadLocked(
        conversationID: String,
        isRead: Boolean
    ): Deferred<Boolean>? = conversationRepository?.setConversationRead(
        conversationID = conversationID,
        aliases = privateConversationAliases(conversationID, conversationID),
        isRead = isRead,
        // Stored or about to be, but not in the chat yet, so nobody has read them.
        notShownMessageIDs = reservedPrivateMessageIds - seenMessageIds
    )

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
            if (
                _selectedPrivateChatPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(canonicalID, ignoreCase = true) == true
            ) {
                _selectedPrivateChatPeer.value = null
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
            canonicalizePrivateConversationStateLocked()
            if (
                _selectedPrivateChatPeer.value
                    ?.let(ContactDirectory::canonicalConversationId)
                    ?.equals(deletion.conversationID, ignoreCase = true) == true
            ) {
                _selectedPrivateChatPeer.value = null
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
                addPrivateMessageLocked(peerID = deletion.conversationID, msg = message)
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
            readMessageIDs = messageIDs - _unreadPrivateMessageIDs.value.values.flatten().toSet()
        )
    }

    fun removePrivateMessage(messageID: String, deleteFromStoreIfUnloaded: Boolean = false) {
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
            if (!changed) {
                if (deleteFromStoreIfUnloaded && !privateConversationWritesSuspended) {
                    conversationRepository?.deleteMessage(messageID)
                }
                return
            }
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
            _privateMessages.value = emptyMap()
            _unreadPrivateMessageIDs.value = emptyMap()
            _privateConversationDisplayNames.value = emptyMap()
            _selectedPrivateChatPeer.value = null
            hidePrivateChat()
            conversationRepository
        }
        return repository?.clearAllAndWait() ?: true
    }

    fun resumePrivateConversationsAfterPanic() {
        synchronized(this) {
            privateConversationWritesSuspended = false
        }
    }

    fun addChannelMessage(
        channel: String,
        msg: BitchatMessage,
        requiredMessageID: String? = null
    ): Boolean {
        return synchronized(this) {
            if (requiredMessageID != null &&
                _channelMessages.value[channel]?.any { it.id == requiredMessageID } != true
            ) return@synchronized false
            if (seenMessageIds.contains(msg.id) ||
                _channelMessages.value[channel].orEmpty().any { it.id == msg.id }
            ) return@synchronized false
            rememberPublicMessageID(msg.id)
            val map = _channelMessages.value.toMutableMap()
            val previous = map.remove(channel).orEmpty()
            val overflow = previous.dropLast(MAX_PUBLIC_TIMELINE_MESSAGES - 1)
            map[channel] = appendPublicMessage(previous, msg)
            val dropped = if (map.size <= MAX_RETAINED_CHANNEL_TIMELINES) overflow else buildList {
                addAll(overflow)
                while (map.size > MAX_RETAINED_CHANNEL_TIMELINES) map.remove(map.keys.first())?.let(::addAll)
            }
            _channelMessages.value = map
            discardUnusedChannelMediaLocked(dropped)
            true
        }
    }

    fun replaceFailedChannelMessage(channel: String, replacedID: String, msg: BitchatMessage): Boolean =
        synchronized(this) {
            val existing = _channelMessages.value[channel] ?: return@synchronized false
            val index = existing.indexOfFirst { it.id == replacedID && it.deliveryStatus is DeliveryStatus.Failed }
            if (index < 0) return@synchronized false
            if (seenMessageIds.contains(msg.id) || existing.any { it.id == msg.id }) return@synchronized false
            seenMessageIds.remove(replacedID)
            rememberPublicMessageID(msg.id)
            val map = _channelMessages.value.toMutableMap()
            map.remove(channel)
            map[channel] = existing.toMutableList().apply {
                removeAt(index)
                add(msg)
            }
            _channelMessages.value = map
            true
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
            val dropped = if (remove) messages.remove(channel) else if (channel in messages) messages.put(channel, emptyList()) else null
            _channelMessages.value = messages
            dropped?.let(::discardUnusedChannelMediaLocked)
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
            _unreadPrivateMessageIDs.value = emptyMap()
            _privateConversationDisplayNames.value = emptyMap()
            _channelMessages.value = emptyMap()
            _nickname.value = ""
            _selectedPrivateChatPeer.value = null
            hidePrivateChat()
        }
    }

    fun restorePrivateConversations(snapshot: PersistedConversationSnapshot) {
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
                merged.getOrPut(conversationID) { mutableListOf() }.addAll(messages)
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

            merged.values.flatten().forEach { seenMessageIds.add(it.id) }
            seenMessageIds.addAll(snapshot.storedMessageIDs)
            seenMessageIds.addAll(snapshot.deletedMessageIDs)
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
        _visiblePrivateChatPeer.value?.let {
            _visiblePrivateChatPeer.value = ContactDirectory.canonicalConversationId(it)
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
        }
    }

    private fun privateMessagePruneComparator(): Comparator<BitchatMessage> {
        val unreadIDs = _unreadPrivateMessageIDs.value.values.flatten().toSet()
        return compareBy<BitchatMessage> { it.id in unreadIDs }
            .thenBy { PrivateMessageArrivalOrder.sequenceOf(it.id) ?: Long.MAX_VALUE }
    }

    private fun privateMessagePayloadBytes(message: BitchatMessage): Long =
        message.content.toByteArray(Charsets.UTF_8).size.toLong() +
            (message.encryptedContent?.size ?: 0) +
            message.mentions.orEmpty().sumOf {
                it.toByteArray(Charsets.UTF_8).size
            }
}

data class DeletedPrivateConversation(
    val conversationID: String,
    val aliases: Set<String>,
    val displayName: String?,
    val messages: List<BitchatMessage>,
    val readMessageIDs: Set<String>,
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
