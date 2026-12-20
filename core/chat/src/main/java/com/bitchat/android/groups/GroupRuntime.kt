package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.core.chat.R
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.scope.IdentityScoped
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.ui.NotificationManager
import com.bitchat.android.ui.NotificationTargets
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How a message can reach a group member right now. */
enum class MemberRoute { MESH, NOSTR, NONE }

/**
 * Runs private groups for one identity, whether or not any screen is open.
 *
 * Owns the single thread on which all group state changes, and connects [GroupCoordinator] to the
 * mesh, to Nostr and to the rest of the app. Its group keys and rosters are that identity's, so it
 * ends with the identity; a panic wipes its files with the sandbox and restarts the process.
 */
@IdentityScoped
class GroupRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    // Asked on every use: the foreground service can replace the mesh.
    mesh: Provider<MeshService>,
    private val relays: Lazy<NostrRelayManager>,
    nostrIdentity: NostrIdentityBridge,
    private val favorites: Lazy<FavoritesPersistenceService>,
    private val appStateStore: AppStateStore,
    private val contactDirectory: ContactDirectory,
    conversationPreferences: ConversationListPreferences,
    notificationTargets: NotificationTargets,
    private val groupTraffic: MeshGroupTraffic,
    teardown: IdentityTeardown,
) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store: GroupStore
    private val environment: AndroidGroupEnvironment
    private val coordinator: GroupCoordinator

    /** Work queued before a panic wipe must not run after it. */
    @Volatile
    private var session = 0
    @Volatile
    private var isSuspended = false
    private var isStarted = false

    init {
        val (groupVault, outboxVault) = SealedFileVault.open(context, "groups", "outbox")
        store = GroupStore(groupVault)
        environment = AndroidGroupEnvironment(
            context = context,
            meshSource = mesh,
            relays = relays,
            nostrIdentity = nostrIdentity,
            favoritesSource = favorites,
            appStateStore = appStateStore,
            contactDirectory = contactDirectory,
            conversationPreferences = conversationPreferences,
            notificationTargets = notificationTargets,
            post = ::post
        )
        coordinator = GroupCoordinator(store, GroupOutbox(outboxVault), environment)
        teardown.register("GroupRuntime") {
            isSuspended = true
            session += 1
            if (groupTraffic.handler === meshHandler) groupTraffic.handler = null
            runCatching { favorites.get().removeListener(favoritesListener) }
            environment.close()
            scope.cancel()
        }
    }

    val groups: StateFlow<List<BitchatGroup>> get() = store.groups
    val unseenGroupIDs: StateFlow<Set<String>> get() = store.unseenGroupIDs

    @Synchronized
    fun start() {
        if (isStarted) return
        isStarted = true
        groupTraffic.handler = meshHandler
        scope.launch {
            while (!coordinator.load()) delay(LOAD_RETRY_MS)
            coordinator.flush()
        }
        watchRelays()
        watchPeers()
        watchOpenConversation()
        runCatching { favorites.get().addListener(favoritesListener) }
    }

    // Commands from the UI

    suspend fun create(name: String, invitees: List<String> = emptyList()) =
        command { createGroup(name, invitees) }

    suspend fun invite(conversationID: String, fingerprints: List<String>) =
        command { invite(conversationID, fingerprints) }

    suspend fun inviteByName(conversationID: String?, name: String) =
        command { inviteByName(conversationID, name) }

    suspend fun remove(conversationID: String, fingerprint: String) =
        command { remove(conversationID, fingerprint) }

    suspend fun removeByName(conversationID: String?, name: String) =
        command { removeByName(conversationID, name) }

    suspend fun setAdmin(conversationID: String, fingerprint: String, isAdmin: Boolean) =
        command { setAdmin(conversationID, fingerprint, isAdmin) }

    suspend fun leave(conversationID: String?) = command { leave(conversationID) }

    suspend fun list() = command { list() }

    /** Returns whether the message was accepted, so that a refused draft can be kept. */
    suspend fun send(content: String, conversationID: String): Boolean =
        withContext(dispatcher) { !isSuspended && coordinator.send(content, conversationID) }

    /** People who can be added to a group. Opens sessions to find out about new ones nearby. */
    suspend fun inviteCandidates(): List<GroupContact> = withContext(dispatcher) {
        if (isSuspended) return@withContext emptyList()
        environment.requestSessionsWithNearbyPeers()
        environment.contacts().filter {
            it.isReachable && it.signingKey != null && it.groupSupport == GroupSupport.SUPPORTED
        }
    }

    /** Current route to every other member, by fingerprint. */
    suspend fun memberRoutes(conversationID: String): Map<String, MemberRoute> =
        withContext(dispatcher) {
            val ownFingerprint = environment.myFingerprint()
            store.group(conversationID)?.members.orEmpty()
                .filter { it.fingerprint != ownFingerprint }
                .associate { member ->
                    member.fingerprint to when {
                        environment.connectedPeerID(member.fingerprint) != null -> MemberRoute.MESH
                        environment.nostrPubkeyHex(member) != null -> MemberRoute.NOSTR
                        else -> MemberRoute.NONE
                    }
                }
        }

    // Panic wipe

    /**
     * Discards queued work and refuses new work, for good: a panic ends this identity and its
     * process, and the sandbox wipe removes the group keys, rosters and queued messages.
     */
    fun suspendForPanic() {
        isSuspended = true
        session += 1
    }

    // Events

    fun onNostrMessage(payload: ByteArray) = post { coordinator.onMessage(payload, viaNostr = true) }

    fun onNostrState(type: NoisePayloadType, payload: ByteArray, senderPubkeyHex: String) = post {
        val favorite = runCatching { favorites.get().findNoiseKey(senderPubkeyHex) }.getOrNull()
        coordinator.onState(
            GroupStateSender(
                favorite?.let(ContactIdentityResolver::fingerprintHex),
                senderPubkeyHex.lowercase()
            ),
            if (type == NoisePayloadType.GROUP_INVITE) PendingState.INVITE
            else PendingState.KEY_UPDATE,
            payload
        )
    }

    private val meshHandler = object : MeshGroupTrafficHandler {
        override fun onGroupInvite(remoteStaticKey: ByteArray, payload: ByteArray) =
            onMeshState(remoteStaticKey, PendingState.INVITE, payload)

        override fun onGroupKeyUpdate(remoteStaticKey: ByteArray, payload: ByteArray) =
            onMeshState(remoteStaticKey, PendingState.KEY_UPDATE, payload)

        override fun onGroupMessage(payload: ByteArray) {
            val copy = payload.copyOf()
            post { coordinator.onMessage(copy, viaNostr = false) }
        }

        override fun onPeerReady(peerID: String) = post {
            environment.fingerprintOf(peerID)?.let(coordinator::onPeerConnected)
        }

        private fun onMeshState(remoteStaticKey: ByteArray, kind: PendingState, payload: ByteArray) {
            val sender = GroupStateSender(ContactIdentityResolver.fingerprintHex(remoteStaticKey))
            val copy = payload.copyOf()
            post { coordinator.onState(sender, kind, copy) }
        }
    }

    private val favoritesListener = object : FavoritesChangeListener {
        /** A favorite may just have told us their Nostr key. */
        override fun onFavoriteChanged(noiseKeyHex: String) = post { coordinator.flush() }
    }

    private fun watchRelays() {
        val relays = relays.get()
        scope.launch {
            relays.relays
                .map(relays::isDirectMessageRelayConnected)
                .distinctUntilChanged()
                .collect { isConnected ->
                    if (isSuspended) return@collect
                    if (isConnected) coordinator.flush() else coordinator.onRelaysDisconnected()
                }
        }
    }

    /** A returning peer whose session survived does not report [meshHandler]'s onPeerReady. */
    private fun watchPeers() {
        scope.launch {
            var known = emptySet<String>()
            appStateStore.peers.collect { peers ->
                val current = peers.toSet()
                val returned = current - known
                known = current
                if (returned.isEmpty() || isSuspended) return@collect
                returned.forEach { peerID ->
                    environment.fingerprintOf(peerID)?.let(coordinator::onPeerConnected)
                }
                coordinator.flush()
            }
        }
    }

    private fun watchOpenConversation() {
        scope.launch {
            appStateStore.selectedPrivateChatPeer.collect { conversationID ->
                if (isSuspended || !GroupIds.isGroup(conversationID)) return@collect
                coordinator.markSeen(requireNotNull(conversationID))
                NotificationManager.acknowledgeConversation(context, conversationID, contactDirectory)
            }
        }
    }

    private suspend fun command(action: GroupCoordinator.() -> GroupCommandResult) =
        withContext(dispatcher) {
            if (isSuspended) {
                GroupCommandResult(false, context.getString(R.string.group_still_loading))
            } else {
                coordinator.action()
            }
        }

    private fun post(action: () -> Unit) {
        val postedIn = session
        if (isSuspended) return
        scope.launch { if (postedIn == session && !isSuspended) action() }
    }

    private companion object {
        const val LOAD_RETRY_MS = 5_000L
    }
}
