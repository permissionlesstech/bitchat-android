package com.bitchat.android.ui.session

import com.bitchat.android.ui.unknownPersonLabel
import com.bitchat.android.R
import android.app.Application
import android.util.Log
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationAliasResolver
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DeletedPrivateConversation
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.ConversationSummary
import com.bitchat.android.ui.DirectMessageTransport
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.buildConnectedConversationDisplayNames
import com.bitchat.android.ui.buildConversationSummaries
import com.bitchat.android.ui.buildGroupConversationSummaries
import com.bitchat.android.ui.matchingUnreadAliases
import com.bitchat.android.ui.projectGeohashConversationNames
import com.bitchat.android.ui.resolveConversationDisplayName
import com.bitchat.android.ui.sortConversationSummaries
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private data class ConversationLiveIdentityState(
    val connectedPeerIDs: List<String>,
    val peerNicknames: Map<String, String>,
    val persistedDisplayNames: Map<String, String>,
    val geohashNicknames: Map<String, String>
)

/**
 * Owns the reactive list of direct and group conversations, disconnect grace window, drafts, pin/mute/read
 * flags, and delete/undo operations.
 */
@ActivityRetainedScoped
class ConversationDirectory @Inject constructor(
    private val application: Application,
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val notificationManager: NotificationManager,
    private val conversationListPreferences: ConversationListPreferences,
    private val seenMessageStore: SeenMessageStore,
    private val contactFavorites: ContactFavorites,
    private val geohashSession: GeohashSession,
    private val privateChatSession: PrivateChatSession,
    private val groupRuntime: GroupRuntime,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) {
    companion object {
        private const val TAG = "ConversationDirectory"
        private const val CONVERSATION_DISCONNECT_GRACE_MS = 3_000L
    }

    private val scope get() = sessionScope.scope
    private val conversationPresencePeers = MutableStateFlow<List<String>>(emptyList())
    private val conversationPresenceRemovalJobs = mutableMapOf<String, Job>()
    private val conversationDirectoryRevision = MutableStateFlow(0L)
    private var favoriteRelationshipListenerRegistered = false

    private val favoriteRelationshipChangeListener = object : FavoritesChangeListener {
        override fun onFavoriteChanged(noiseKeyHex: String) {
            refreshDirectoryState()
        }

        override fun onAllCleared() {
            refreshDirectoryState()
        }
    }

    private val geohashConversationNames = state.geohashPeople
        .map(::projectGeohashConversationNames)
        .distinctUntilChanged()

    private val conversationIdentitySignals = combine(
        state.peerFingerprints,
        conversationDirectoryRevision,
        geohashConversationNames
    ) { _, _, geohashNames ->
        geohashNames
    }

    private val conversationLiveIdentityState = combine(
        conversationPresencePeers,
        state.peerNicknames,
        conversationIdentitySignals,
        AppStateStore.privateConversationDisplayNames
    ) { connectedPeerIDs, peerNicknames, geohashNames, persistedDisplayNames ->
        ConversationLiveIdentityState(
            connectedPeerIDs = connectedPeerIDs,
            peerNicknames = peerNicknames,
            persistedDisplayNames = persistedDisplayNames
                .mapKeys { (conversationID, _) -> conversationID.lowercase() },
            geohashNicknames = geohashNames
        )
    }

    private val baseConversations = combine(
        state.unreadPrivateMessages,
        state.privateChats,
        state.nickname,
        conversationLiveIdentityState,
        AppStateStore.unreadPrivateMessageCounts
    ) { unreadConversationIDs, chats, currentNickname, liveIdentity, unreadCounts ->
        val connectedPeerByIdentity = buildMap {
            liveIdentity.connectedPeerIDs.forEach { peerID ->
                val identities = runCatching {
                    ContactDirectory.aliasesForConversation(peerID) +
                        ContactDirectory.canonicalConversationId(peerID)
                }.getOrDefault(setOf(peerID))
                identities.forEach { identity ->
                    putIfAbsent(identity.lowercase(), peerID)
                }
            }
        }
        buildConversationSummaries(
            unreadConversationIDs = unreadConversationIDs.filterNotTo(mutableSetOf()) {
                GroupIds.isGroup(it)
            },
            privateChats = chats.filterKeys { !GroupIds.isGroup(it) },
            currentUserIdentifiers = setOf(currentNickname, meshAccess.myPeerID),
            canonicalize = ContactDirectory::canonicalConversationId,
            isMessageRead = { message ->
                AppStateStore.isPrivateMessageRead(message.id) ||
                    seenMessageStore.hasBeenReadLocally(message.id)
            },
            persistedUnreadCounts = unreadCounts,
            unnamedLabel = unknownPersonLabel(application)
        ).map { summary ->
            val resolution = ContactDirectory.resolve(summary.conversationID)
            val resolvedNostrPubkey = summary.nostrPubkey
                ?: resolution.nostrPubkey?.let(ContactIdentityResolver::nostrPubkeyHex)
            val aliases = buildSet {
                addAll(summary.identityAliases)
                add(summary.conversationID)
                add(resolution.conversationID)
                resolution.meshPeerID?.let(::add)
                resolution.noiseKeyHex?.let(::add)
                resolvedNostrPubkey
                    ?.let(ContactIdentityResolver::nostrAliasForPubkey)
                    ?.let(::add)
            }.mapTo(mutableSetOf()) { it.lowercase() }
            val connectedPeerID = aliases
                .asSequence()
                .mapNotNull(connectedPeerByIdentity::get)
                .firstOrNull()
            val persistedDisplayName = liveIdentity.persistedDisplayNames[
                summary.conversationID.lowercase()
            ] ?: aliases
                .asSequence()
                .mapNotNull(liveIdentity.persistedDisplayNames::get)
                .firstOrNull()

            summary.copy(
                displayName = resolveConversationDisplayName(
                    fallbackName = summary.displayName,
                    connectedPeerID = connectedPeerID,
                    peerNicknames = liveIdentity.peerNicknames,
                    resolvedContactName = resolution.displayName,
                    persistedDisplayName = persistedDisplayName,
                    geohashNicknames = liveIdentity.geohashNicknames,
                    nostrPubkey = resolvedNostrPubkey,
                    identityAliases = aliases
                ),
                nostrPubkey = resolvedNostrPubkey,
                transport = if (resolvedNostrPubkey != null) {
                    DirectMessageTransport.NOSTR
                } else {
                    summary.transport
                },
                identityAliases = aliases,
                isConnected = connectedPeerID != null,
                connectedPeerID = connectedPeerID,
                sourceGeohash = aliases
                    .asSequence()
                    .mapNotNull(GeohashConversationRegistry::get)
                    .firstOrNull()
            )
        }
    }

    private val groupConversations = combine(
        combine(
            groupRuntime.groups,
            groupRuntime.unseenGroupIDs,
            groupRuntime.groupAddedAtMs,
            ::Triple
        ),
        state.unreadPrivateMessages,
        state.privateChats,
        state.nickname,
        AppStateStore.unreadPrivateMessageCounts
    ) { (groups, newGroupIDs, addedAtMs), unreadIDs, chats, nickname, unreadCounts ->
        buildGroupConversationSummaries(
            groups = groups,
            newGroupIDs = newGroupIDs,
            addedAtMs = addedAtMs,
            unreadConversationIDs = unreadIDs,
            privateChats = chats,
            myPeerID = meshAccess.myPeerID,
            myNickname = nickname,
            persistedUnreadCounts = unreadCounts
        )
    }

    /** Direct and group conversations together, newest activity first. */
    internal val conversations: StateFlow<List<ConversationSummary>> = combine(
        baseConversations,
        groupConversations,
        conversationListPreferences.pinned,
        conversationListPreferences.muted,
        conversationListPreferences.drafts
    ) { direct, groups, pinned, muted, drafts ->
        sortConversationSummaries(
            (direct + groups).map { summary ->
                val key = summary.conversationID.lowercase()
                summary.copy(
                    isPinned = key in pinned,
                    isMuted = key in muted,
                    draft = drafts[key]
                )
            }
        )
    }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    init {
        observeConversationPresenceWithDisconnectGrace()
        observeConversationDisplayNames()
        sessionScope.addOnCleared {
            if (favoriteRelationshipListenerRegistered) {
                runCatching {
                    FavoritesPersistenceService.shared.removeListener(
                        favoriteRelationshipChangeListener
                    )
                }
                favoriteRelationshipListenerRegistered = false
            }
        }
    }

    fun registerFavoritesListener() {
        if (favoriteRelationshipListenerRegistered) return
        try {
            FavoritesPersistenceService.shared.addListener(favoriteRelationshipChangeListener)
            favoriteRelationshipListenerRegistered = true
        } catch (_: Exception) { }
    }

    private fun refreshDirectoryState() {
        scope.launch {
            contactFavorites.refreshPeerFavoritedUs()
            conversationListPreferences.canonicalizeAliases()
            conversationDirectoryRevision.update { it + 1L }
        }
    }

    private fun observeConversationPresenceWithDisconnectGrace() {
        scope.launch {
            state.connectedPeers.collect { connected ->
                val current = connected.toSet()
                current.forEach { peerID ->
                    conversationPresenceRemovalJobs.remove(peerID)?.cancel()
                }

                val displayed = conversationPresencePeers.value.toMutableList()
                connected.forEach { peerID ->
                    if (peerID !in displayed) displayed.add(peerID)
                }
                if (displayed != conversationPresencePeers.value) {
                    conversationPresencePeers.value = displayed
                }

                (displayed.toSet() - current).forEach { peerID ->
                    if (peerID in conversationPresenceRemovalJobs) return@forEach
                    conversationPresenceRemovalJobs[peerID] = launch {
                        delay(CONVERSATION_DISCONNECT_GRACE_MS)
                        if (peerID !in state.connectedPeers.value) {
                            conversationPresencePeers.value =
                                conversationPresencePeers.value - peerID
                        }
                        conversationPresenceRemovalJobs.remove(peerID)
                    }
                }
            }
        }
    }

    private fun observeConversationDisplayNames() {
        scope.launch {
            combine(
                state.peerNicknames,
                state.connectedPeers,
                geohashConversationNames,
                state.peerFingerprints,
                state.privateChats.map { it.keys }.distinctUntilChanged()
            ) { peerNicknames, connectedPeers, geohashNames, _, _ ->
                buildConnectedConversationDisplayNames(
                    peerNicknames = peerNicknames,
                    connectedPeers = connectedPeers,
                    geohashConversationNames = geohashNames
                )
            }.collect { connectedNames ->
                conversationListPreferences.canonicalizeAliases()
                AppStateStore.updatePrivateConversationDisplayNames(connectedNames)
            }
        }
    }

    suspend fun deletePrivateConversation(
        peerOrConversationID: String
    ): DeletedPrivateConversation? {
        val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
        val wasPinned = conversationListPreferences.isPinned(canonicalID)
        val wasMuted = conversationListPreferences.isMuted(canonicalID)
        val draft = conversationListPreferences.draftFor(canonicalID)
        val unreadAliases = matchingUnreadAliases(
            unreadConversationIDs = state.getUnreadPrivateMessagesValue(),
            canonicalConversationID = canonicalID,
            canonicalize = ContactDirectory::canonicalConversationId
        )
        val deletion = withContext(Dispatchers.IO) {
            AppStateStore.deletePrivateConversationAndWait(canonicalID)
        }?.copy(
            wasPinned = wasPinned,
            wasMuted = wasMuted,
            draft = draft
        ) ?: return null
        runCatching {
            com.bitchat.android.services.MessageRouter.tryGetInstance()?.let { router ->
                router.cancelOutboxFor(canonicalID)
                if (peerOrConversationID != canonicalID) {
                    router.cancelOutboxFor(peerOrConversationID)
                }
            }
        }
        conversationListPreferences.removeConversation(canonicalID)

        state.setPrivateChats(
            ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
        )
        state.setUnreadPrivateMessages(
            state.getUnreadPrivateMessagesValue() - unreadAliases
        )
        seenMessageStore.remove(deletion.messageIDs)

        val selected = state.getSelectedPrivateChatPeerValue()
        if (selected != null && privateChatSession.isSameConversation(selected, canonicalID)) {
            privateChatManager.endPrivateChat()
            notificationManager.setCurrentPrivateChatPeer(null)
        }
        val sheetPeer = state.getPrivateChatSheetPeerValue()
        if (sheetPeer != null && privateChatSession.isSameConversation(sheetPeer, canonicalID)) {
            privateChatSession.hideSheet()
        }
        privateChatSession.onClosePrivateChat?.invoke(canonicalID)
        notificationManager.clearNotificationsForSender(canonicalID)
        notificationManager.removeConversationShortcut(canonicalID)
        return deletion
    }

    suspend fun restoreDeletedConversation(deletion: DeletedPrivateConversation): Boolean {
        val restored = withContext(Dispatchers.IO) {
            AppStateStore.restoreDeletedConversation(deletion)
        }
        if (!restored) return false
        if (deletion.wasPinned != conversationListPreferences.isPinned(deletion.conversationID)) {
            conversationListPreferences.togglePinned(deletion.conversationID)
        }
        if (deletion.wasMuted != conversationListPreferences.isMuted(deletion.conversationID)) {
            conversationListPreferences.toggleMuted(deletion.conversationID)
        }
        deletion.draft?.let {
            conversationListPreferences.setDraft(deletion.conversationID, it)
        }
        state.setPrivateChats(
            ContactDirectory.canonicalizePrivateChats(AppStateStore.privateMessages.value)
        )
        if (deletion.unreadMessageCount > 0) {
            state.setUnreadPrivateMessages(
                state.getUnreadPrivateMessagesValue() + deletion.conversationID
            )
        }
        return true
    }

    suspend fun setConversationRead(conversationID: String, isRead: Boolean): Boolean {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        if (isRead && GroupIds.isGroup(canonicalID)) groupRuntime.markSeen(canonicalID)
        val updated = withContext(Dispatchers.IO) {
            AppStateStore.setPrivateConversationRead(canonicalID, isRead)
        }
        if (!updated) return false
        state.setUnreadPrivateMessages(
            if (isRead) {
                state.getUnreadPrivateMessagesValue().filterNotTo(mutableSetOf()) {
                    ContactDirectory.canonicalConversationId(it)
                        .equals(canonicalID, ignoreCase = true)
                }
            } else {
                state.getUnreadPrivateMessagesValue() + canonicalID
            }
        )
        return true
    }

    fun toggleConversationPinned(conversationID: String) {
        conversationListPreferences.togglePinned(conversationID)
    }

    fun toggleConversationMuted(conversationID: String) {
        conversationListPreferences.toggleMuted(conversationID)
    }

    fun conversationDraft(conversationID: String?): String =
        conversationID
            ?.let(ContactDirectory::canonicalConversationId)
            ?.lowercase()
            ?.let(conversationListPreferences.drafts.value::get)
            .orEmpty()

    fun setConversationDraft(conversationID: String?, text: String) {
        if (conversationID.isNullOrBlank()) return
        conversationListPreferences.setDraft(conversationID, text)
    }

    fun openLatestUnreadPrivateChat(): String? {
        return try {
            val unreadKeys = state.getUnreadPrivateMessagesValue()
            if (unreadKeys.isEmpty()) return null

            val me = state.getNicknameValue() ?: meshAccess.myPeerID
            val chats = state.getPrivateChatsValue()

            var bestKey: String? = null
            var bestTime: Long = Long.MIN_VALUE

            unreadKeys.forEach { key ->
                val list = chats[key]
                if (!list.isNullOrEmpty()) {
                    val latestIncoming = list.lastOrNull { it.sender != me }
                    val candidateTime = (latestIncoming ?: list.last()).timestamp.time
                    if (candidateTime > bestTime) {
                        bestTime = candidateTime
                        bestKey = key
                    }
                }
            }

            val targetKey = bestKey ?: unreadKeys.firstOrNull() ?: return null
            val openPeer = if (targetKey.startsWith("nostr_")) {
                geohashSession.ensureGeohashDMSubscriptionForConversation(targetKey)
                targetKey
            } else {
                val mesh = meshAccess.unified
                val canonical = ConversationAliasResolver.resolveCanonicalPeerID(
                    selectedPeerID = targetKey,
                    connectedPeers = state.getConnectedPeersValue(),
                    meshNoiseKeyForPeer = { pid -> mesh.getPeerInfo(pid)?.noisePublicKey },
                    nostrPubHexForAlias = { alias ->
                        com.bitchat.android.nostr.NostrPeerInteropStore.shared.accountDmPubkey(alias)
                            ?: GeohashAliasRegistry.get(alias)
                    },
                    findNoiseKeyForNostr = { key ->
                        FavoritesPersistenceService.shared.findNoiseKey(key)
                    }
                )
                canonical ?: targetKey
            }
            privateChatSession.showSheet(openPeer)
            openPeer
        } catch (e: Exception) {
            Log.w(TAG, "openLatestUnreadPrivateChat failed: ${e.message}")
            null
        }
    }
}
