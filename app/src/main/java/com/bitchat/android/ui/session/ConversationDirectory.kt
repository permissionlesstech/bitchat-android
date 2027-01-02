package com.bitchat.android.ui.session

import kotlinx.coroutines.flow.asStateFlow
import android.view.accessibility.AccessibilityManager
import android.os.Build
import com.bitchat.android.ui.unknownPersonLabel
import android.app.Application
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewGroupPins
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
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
    val geohashNicknames: Map<String, String>,
    val currentGeohash: String?
)

private data class GroupListState(
    val groups: List<BitchatGroup>,
    val newGroupIDs: Set<String>,
    val addedAtMs: Map<String, Long>,
    val crewPins: Map<String, CrewGroupPins>
)

/** What the Messages screen has to tell about a chat that was deleted. */
internal sealed interface ConversationDeletionNotice {
    /** The chat is gone but can still be brought back. */
    class Deleted(
        val displayName: String,
        val deletion: DeletedPrivateConversation
    ) : ConversationDeletionNotice

    data object DeleteFailed : ConversationDeletionNotice
    data object RestoreFailed : ConversationDeletionNotice
}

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
    private val privateChatSession: PrivateChatSession,
    private val groupRuntime: GroupRuntime,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) {
    companion object {
        private const val TAG = "ConversationDirectory"
        private const val CONVERSATION_DISCONNECT_GRACE_MS = 3_000L
        internal const val UNDO_TIMEOUT_MS = 10_000L
    }

    private val scope get() = sessionScope.scope
    private val conversationPresencePeers = MutableStateFlow<List<String>>(emptyList())
    private val conversationPresenceRemovalJobs = mutableMapOf<String, Job>()
    private val conversationDirectoryRevision = MutableStateFlow(0L)
    private var favoriteRelationshipListenerRegistered = false

    private val _deletionNotice = MutableStateFlow<ConversationDeletionNotice?>(null)
    /** Kept here rather than by the screen, so Undo survives a rotation. */
    internal val deletionNotice: StateFlow<ConversationDeletionNotice?> =
        _deletionNotice.asStateFlow()
    private var deletionNoticeTimeout: Job? = null

    private val favoriteRelationshipChangeListener = object : FavoritesChangeListener {
        override fun onFavoriteChanged(noiseKeyHex: String) {
            refreshDirectoryState()
        }

        override fun onAllCleared() {
            refreshDirectoryState()
        }
    }

    private val currentGeohashFlow = state.selectedLocationChannel
        .map { (it as? ChannelID.Location)?.channel?.geohash?.lowercase() }
        .distinctUntilChanged()

    private val geohashConversationNames = state.geohashPeople
        .map(::projectGeohashConversationNames)
        .distinctUntilChanged()

    private val conversationIdentitySignals = combine(
        state.peerFingerprints,
        conversationDirectoryRevision,
        geohashConversationNames,
        currentGeohashFlow
    ) { _, _, geohashNames, currentGeohash ->
        geohashNames to currentGeohash
    }

    private val conversationLiveIdentityState = combine(
        conversationPresencePeers,
        state.peerNicknames,
        conversationIdentitySignals,
        AppStateStore.privateConversationDisplayNames
    ) { connectedPeerIDs, peerNicknames, (geohashNames, currentGeohash), persistedDisplayNames ->
        ConversationLiveIdentityState(
            connectedPeerIDs = connectedPeerIDs,
            peerNicknames = peerNicknames,
            persistedDisplayNames = persistedDisplayNames
                .mapKeys { (conversationID, _) -> conversationID.lowercase() },
            geohashNicknames = geohashNames,
            currentGeohash = currentGeohash
        )
    }

    private val baseConversations = combine(
        state.privateChats,
        conversationLiveIdentityState,
        AppStateStore.unreadPrivateMessageIDs
    ) { chats, liveIdentity, unreadMessageIDs ->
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
            unreadMessageIDs = unreadMessageIDs,
            privateChats = chats.filterKeys { !GroupIds.isGroup(it) },
            myPeerID = meshAccess.myPeerID,
            canonicalize = ContactDirectory::canonicalConversationId,
            unnamedLabel = unknownPersonLabel(application)
        ).map { summary ->
            val parsedGeo = ContactIdentityResolver.parseGeohashDmConversationId(summary.conversationID)
            val sourceGeohash = parsedGeo?.geohash ?: GeohashConversationRegistry.get(summary.conversationID)
            val resolution = ContactDirectory.resolve(summary.conversationID)
            val resolvedNostrPubkey = parsedGeo?.pubkeyHex
                ?: summary.nostrPubkey
                ?: if (sourceGeohash == null) {
                    resolution.nostrPubkey?.let(ContactIdentityResolver::nostrPubkeyHex)
                } else {
                    GeohashConversationRegistry.pubkey(summary.conversationID)
                }
            val aliases = buildSet {
                addAll(summary.identityAliases)
                add(summary.conversationID)
                add(resolution.conversationID)
                resolution.meshPeerID?.let(::add)
                resolution.noiseKeyHex?.let(::add)
                if (sourceGeohash == null) {
                    resolvedNostrPubkey?.let {
                        addAll(AccountNostrConversations.accountAliasesForPubkey(it))
                    }
                }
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
            val geohashNicknames = if (
                sourceGeohash != null &&
                liveIdentity.currentGeohash?.equals(sourceGeohash, ignoreCase = true) == true
            ) {
                liveIdentity.geohashNicknames
            } else {
                emptyMap()
            }

            summary.copy(
                displayName = resolveConversationDisplayName(
                    fallbackName = summary.displayName,
                    connectedPeerID = connectedPeerID,
                    peerNicknames = liveIdentity.peerNicknames,
                    resolvedContactName = resolution.displayName,
                    persistedDisplayName = persistedDisplayName,
                    geohashNicknames = geohashNicknames,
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
                sourceGeohash = sourceGeohash
            )
        }
    }

    private val groupConversations = combine(
        combine(
            groupRuntime.groups,
            groupRuntime.unseenGroupIDs,
            groupRuntime.groupAddedAtMs,
            groupRuntime.crewPins,
            ::GroupListState
        ),
        state.privateChats,
        AppStateStore.unreadPrivateMessageIDs
    ) { (groups, newGroupIDs, addedAtMs, crewPins), chats, unreadMessageIDs ->
        buildGroupConversationSummaries(
            groups = groups,
            newGroupIDs = newGroupIDs,
            addedAtMs = addedAtMs,
            unreadMessageIDs = unreadMessageIDs,
            privateChats = chats,
            myPeerID = meshAccess.myPeerID,
            crewPins = crewPins,
            myFingerprint = if (crewPins.isEmpty()) "" else meshAccess.unified.getIdentityFingerprint()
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
            _deletionNotice.value?.let(::dismissDeletionNotice)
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
                combine(geohashConversationNames, currentGeohashFlow, ::Pair),
                state.peerFingerprints,
                state.privateChats.map { it.keys }.distinctUntilChanged()
            ) { peerNicknames, connectedPeers, (geohashNames, currentGeohash), _, _ ->
                buildConnectedConversationDisplayNames(
                    peerNicknames = peerNicknames,
                    connectedPeers = connectedPeers,
                    geohashConversationNames = geohashNames,
                    currentGeohash = currentGeohash
                )
            }.collect { connectedNames ->
                conversationListPreferences.canonicalizeAliases()
                AppStateStore.updatePrivateConversationDisplayNames(connectedNames)
            }
        }
    }

    /** Deletes a direct chat at once and offers for a while to bring it back. */
    internal fun deleteWithUndo(conversationID: String, displayName: String) {
        // Only the latest deletion can be undone.
        _deletionNotice.value?.let(::dismissDeletionNotice)
        scope.launch {
            val deletion = deletePrivateConversation(conversationID)
            showDeletionNotice(
                if (deletion == null) ConversationDeletionNotice.DeleteFailed
                else ConversationDeletionNotice.Deleted(displayName, deletion)
            )
        }
    }

    internal fun undoDeletion(notice: ConversationDeletionNotice.Deleted) {
        if (!takeDeletionNotice(notice)) return
        scope.launch {
            if (!restoreDeletedConversation(notice.deletion)) {
                finishDeletedConversation(notice.deletion)
                showDeletionNotice(ConversationDeletionNotice.RestoreFailed)
            }
        }
    }

    /** Ends the offer to undo, which is when the chat's photos, voice notes and files go. */
    internal fun dismissDeletionNotice(notice: ConversationDeletionNotice) {
        if (!takeDeletionNotice(notice)) return
        if (notice is ConversationDeletionNotice.Deleted) {
            finishDeletedConversation(notice.deletion)
        }
    }

    private fun finishDeletedConversation(deletion: DeletedPrivateConversation) {
        AppStateStore.finishConversationDeletion(deletion)
        val id = deletion.conversationID
        val parsedGeo = ContactIdentityResolver.parseGeohashDmConversationId(id)
        if (parsedGeo != null) {
            val legacyAlias = "nostr_${parsedGeo.pubkeyHex.take(16)}"
            if (GeohashConversationRegistry.isAccountOwnershipLoadedProvider() &&
                GeohashConversationRegistry.get(legacyAlias)?.equals(parsedGeo.geohash, ignoreCase = true) == true &&
                GeohashConversationRegistry.pubkey(legacyAlias)?.equals(parsedGeo.pubkeyHex, ignoreCase = true) == true
            ) {
                notificationManager.retireLegacyConversationNotification(legacyAlias)
                GeohashConversationRegistry.remove(legacyAlias)
            }
        } else if (ContactIdentityResolver.isNostrAlias(id) && GeohashConversationRegistry.get(id) != null) {
            notificationManager.retireLegacyConversationNotification(id)
            GeohashConversationRegistry.remove(id)
        }
    }

    /** Drops a deleted chat for good, for the panic wipe, which removes its files itself. */
    fun clearDeletionNotice() {
        _deletionNotice.value?.let(::takeDeletionNotice)
    }

    private fun showDeletionNotice(notice: ConversationDeletionNotice) {
        deletionNoticeTimeout?.cancel()
        _deletionNotice.value = notice
        deletionNoticeTimeout = scope.launch {
            delay(undoTimeoutMs())
            dismissDeletionNotice(notice)
        }
    }

    private fun takeDeletionNotice(notice: ConversationDeletionNotice): Boolean {
        if (_deletionNotice.value !== notice) return false
        _deletionNotice.value = null
        deletionNoticeTimeout?.cancel()
        return true
    }

    /** Longer for people who asked Android for more time to act. */
    private fun undoTimeoutMs(): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return UNDO_TIMEOUT_MS
        val accessibility = application.getSystemService(AccessibilityManager::class.java)
            ?: return UNDO_TIMEOUT_MS
        return accessibility.getRecommendedTimeoutMillis(
            UNDO_TIMEOUT_MS.toInt(),
            AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
        ).toLong()
    }

    private suspend fun deletePrivateConversation(
        peerOrConversationID: String
    ): DeletedPrivateConversation? {
        val canonicalID = ContactDirectory.canonicalConversationId(peerOrConversationID)
        val wasPinned = conversationListPreferences.isPinned(canonicalID)
        val wasMuted = conversationListPreferences.isMuted(canonicalID)
        val draft = conversationListPreferences.draftFor(canonicalID)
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

    private suspend fun restoreDeletedConversation(deletion: DeletedPrivateConversation): Boolean {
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
        return true
    }

    suspend fun setConversationRead(conversationID: String, isRead: Boolean): Boolean {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        if (isRead && GroupIds.isGroup(canonicalID)) groupRuntime.markSeen(canonicalID)
        return AppStateStore.setPrivateConversationRead(canonicalID, isRead)
    }

    fun toggleConversationPinned(conversationID: String) {
        conversationListPreferences.togglePinned(conversationID)
    }

    val mutedConversationIDs: StateFlow<Set<String>> = conversationListPreferences.muted

    fun isConversationMuted(conversationID: String): Boolean =
        conversationListPreferences.isMuted(conversationID)

    fun toggleConversationMuted(conversationID: String) {
        conversationListPreferences.toggleMuted(conversationID)
    }

    val conversationDrafts: StateFlow<Map<String, String>> = conversationListPreferences.drafts

    fun conversationDraft(conversationID: String?): String =
        conversationID
            ?.takeIf { conversationDrafts.value.isNotEmpty() }
            ?.let(ContactDirectory::canonicalConversationId)
            ?.lowercase()
            ?.let(conversationDrafts.value::get)
            .orEmpty()

    fun setConversationDraft(conversationID: String?, text: String) {
        if (conversationID.isNullOrBlank()) return
        conversationListPreferences.setDraft(conversationID, text)
    }
}
