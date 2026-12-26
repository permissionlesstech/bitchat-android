package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.R
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewFix
import com.bitchat.android.groups.crew.CrewGroupPins
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewLocationConsent
import com.bitchat.android.groups.crew.CrewPinLocator
import com.bitchat.android.groups.crew.CrewPinSharer
import com.bitchat.android.groups.crew.CrewPositionSetting
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.groups.crew.CrewSharingNotificationState
import com.bitchat.android.groups.crew.CrewSharingSnapshot
import com.bitchat.android.groups.crew.hasPreciseLocationPermission
import com.bitchat.android.groups.crew.isSystemLocationEnabled
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.features.voice.GroupVoiceRoute
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.notifications.NotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How a message can reach a group member right now. */
enum class MemberRoute { MESH, NOSTR, NONE }

/**
 * Runs private groups for the whole process, whether or not any screen is open.
 *
 * Owns the single thread on which all group state changes, and connects [GroupCoordinator] to the
 * mesh, to Nostr and to the rest of the app.
 */
class GroupRuntime private constructor(private val context: Context) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store: GroupStore
    private val environment: AndroidGroupEnvironment
    private val coordinator: GroupCoordinator
    private val crewRadar = CrewRadarStore(scope)
    private val crewPosition = CrewPositionSetting(context)
    private val crewLocatorDelegate: Lazy<CrewPinLocator> = lazy {
        CrewPinLocator(context).also { it.setAllowed(crewConsent.allowsReading) }
    }

    /**
     * Reads the location for Crew Mode. Allowed only while [crewConsent] holds, so that a fix is
     * never read or kept for nothing.
     */
    internal val crewLocator: CrewPinLocator by crewLocatorDelegate
    private val crewConsent: CrewLocationConsent = CrewLocationConsent(
        locator = { if (crewLocatorDelegate.isInitialized()) crewLocator else null },
        isSharing = { crewRadar.sharing.value.isNotEmpty() },
        showsPosition = { crewPosition.isOn.value },
        isSuspended = { isSuspended },
        canUseDeviceLocation = { hasPreciseLocationPermission(context) && isSystemLocationEnabled(context) }
    )
    private val crewSharer: CrewPinSharer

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
            post = ::post,
            canSendCrewLocation = { conversationID ->
                !isSuspended && crewConsent.allowsReading && crewRadar.isSharing(conversationID)
            },
            isGroupActive = { conversationID ->
                !isSuspended && store.group(conversationID) != null
            }
        )
        coordinator = GroupCoordinator(store, GroupOutbox(outboxVault), environment, crewRadar)
        // Leaving a group, being removed or a wipe can end the last share as well.
        scope.launch { crewRadar.sharing.collect { syncCrewLocationAccess() } }
        scope.launch {
            combine(crewRadar.sharing, store.groups) { sharing, groups ->
                val namesById = groups.associate { it.peerID to it.name }
                val names = sharing.keys.sorted()
                    .mapNotNull { id -> namesById[id]?.takeIf(String::isNotBlank) }
                CrewSharingSnapshot(activeCount = sharing.size, groupNames = names)
            }.distinctUntilChanged().collect { snapshot ->
                CrewSharingNotificationState.update(snapshot.activeCount, snapshot.groupNames)
            }
        }
        // Runs when the permission or device location is lost, among other things.
        LiveLocationPrivacyGate.addRevocationListener(crewConsent::sync)
        crewSharer = CrewPinSharer(
            scope = scope,
            radar = crewRadar,
            locator = { crewLocator },
            prepareAccess = ::syncCrewLocationAccess,
            batteryPercent = { CrewPinLocator.batteryPercent(context) },
            send = ::sendCrewLocation
        )
    }

    val groups: StateFlow<List<BitchatGroup>> get() = store.groups
    val unseenGroupIDs: StateFlow<Set<String>> get() = store.unseenGroupIDs
    val groupAddedAtMs: StateFlow<Map<String, Long>> get() = store.groupAddedAtMs

    /** Crew Mode pins and check-ins by conversation ID. Memory only. */
    val crewPins: StateFlow<Map<String, CrewGroupPins>> get() = crewRadar.pins

    /** Groups with which this device shares its live location, and until when. Memory only. */
    val crewSharing: StateFlow<Map<String, CrewShare>> get() = crewRadar.sharing

    /** How sharing our live location is going. */
    val crewShareHealth: StateFlow<CrewShareHealth> get() = crewSharer.health

    internal val isCrewLocatorInitialized: Boolean get() = crewLocatorDelegate.isInitialized()

    internal suspend fun <T> withCoordinator(action: GroupCoordinator.() -> T): T =
        withContext(dispatcher) { coordinator.action() }

    @Synchronized
    fun start() {
        if (isStarted) return
        isStarted = true
        MeshGroupTraffic.handler = meshHandler
        scope.launch {
            while (!coordinator.load()) delay(LOAD_RETRY_MS)
            coordinator.flush()
        }
        watchRelays()
        watchPeers()
        watchOpenConversation()
        runCatching { FavoritesPersistenceService.shared.addListener(favoritesListener) }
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

    /** Stops pointing out a group we were added to, without opening it. */
    suspend fun markSeen(conversationID: String) = withContext(dispatcher) {
        if (!isSuspended) coordinator.markSeen(conversationID)
    }

    /** Returns whether the message was accepted, so that a refused draft can be kept. */
    suspend fun send(content: String, conversationID: String): Boolean =
        withContext(dispatcher) { !isSuspended && coordinator.send(content, conversationID) }

    /**
     * Shares our live location with the group for [duration], from now. Starting again while
     * sharing sets a new end. Ignored if we are no longer a member of [conversationID].
     */
    fun startCrewSharing(conversationID: String, duration: CrewShareDuration) {
        if (isSuspended || !GroupIds.isGroup(conversationID)) return
        val group = store.group(conversationID) ?: return
        crewRadar.startSharing(conversationID, duration)
        val sharing = crewRadar.sharing.value
        val namesById = store.groups.value.associate { it.peerID to it.name }
        val names = sharing.keys.sorted()
            .mapNotNull { id -> (namesById[id] ?: group.name.takeIf { id == conversationID })?.takeIf(String::isNotBlank) }
        CrewSharingNotificationState.update(sharing.size, names)
        syncCrewLocationAccess()
        // Ensure a location foreground service runs even when background BLE mesh is disabled
        // or Bluetooth permissions were not granted, so Crew sharing survives backgrounding.
        runCatching { MeshForegroundService.start(context) }
    }

    fun stopCrewSharing(conversationID: String) {
        crewRadar.stopSharing(conversationID)
        syncCrewLocationAccess()
    }

    fun stopAllCrewSharing() {
        crewRadar.stopAllSharing()
        CrewSharingNotificationState.clear()
        syncCrewLocationAccess()
    }

    /** Whether crew radars show our own position, without sharing it. */
    val crewShowsPosition: StateFlow<Boolean> get() = crewPosition.isOn

    fun setCrewShowsPosition(on: Boolean) {
        crewPosition.set(on)
        syncCrewLocationAccess()
    }

    /**
     * Our own position for the radar while collected, read on this device only and never sent:
     * while we share with some group, or while [crewShowsPosition].
     */
    internal fun crewOwnPosition(): Flow<CrewFix?> = crewConsent.ownPosition { crewLocator }

    private fun syncCrewLocationAccess() = crewConsent.sync()

    /**
     * Sends our pin to the group, over the relays as well when [viaRelays]. Refused unless
     * sharing is on for it and location access still holds, so nothing goes out after sharing
     * stopped, ended, or lost permission/device location.
     */
    private suspend fun sendCrewLocation(
        conversationID: String,
        location: CrewLocationBeacon,
        viaRelays: Boolean
    ): CrewPinDispatch = withContext(dispatcher) {
        if (!isSuspended && crewConsent.allowsReading && crewRadar.isSharing(conversationID)) {
            coordinator.sendCrewLocationDetailed(conversationID, location, viaRelays)
        } else {
            CrewPinDispatch.NOT_SENT
        }
    }

    /** Sends a check-in. A [location] is dropped unless sharing and location access still hold. */
    suspend fun sendCrewCheckIn(
        conversationID: String,
        status: CrewCheckInStatus,
        location: CrewLocationBeacon?
    ): Boolean = withContext(dispatcher) {
        !isSuspended && coordinator.sendCrewCheckIn(
            conversationID,
            status,
            location?.takeIf { crewConsent.allowsReading && crewRadar.isSharing(conversationID) }
        )
    }

    /** People who can be added to a group. Opens sessions to find out about new ones nearby. */
    suspend fun inviteCandidates(): List<GroupContact> = withContext(dispatcher) {
        if (isSuspended) return@withContext emptyList()
        environment.requestSessionsWithNearbyPeers()
        environment.contacts().filter {
            it.isReachable && it.signingKey != null && it.groupSupport == GroupSupport.SUPPORTED
        }
    }

    // Voice. Called from any thread, so it reads the published groups only.

    /** Whether we are in this group now. */
    fun isMember(conversationID: String): Boolean = currentGroup(conversationID) != null

    /** How many other members would hear us live. */
    fun liveListenerCount(conversationID: String): Int =
        currentGroup(conversationID)?.let(::liveListeners)?.size ?: 0

    /** How many other members can be reached over Nostr right now. */
    fun internetListenerCount(conversationID: String): Int {
        if (!environment.isNostrConnected) return 0
        val group = currentGroup(conversationID) ?: return 0
        return GroupVoice.internetListenerCount(
            group,
            environment.myFingerprint(),
            environment.isNostrConnected,
            environment::nostrPubkeyHex
        )
    }

    /** How many other members are reachable only over Nostr (not on the mesh) right now. */
    fun internetOnlyListenerCount(conversationID: String): Int {
        if (!environment.isNostrConnected) return 0
        val group = currentGroup(conversationID) ?: return 0
        return GroupVoice.internetOnlyListenerCount(
            group,
            environment.myFingerprint(),
            environment.isNostrConnected,
            environment::nostrPubkeyHex,
            environment::connectedPeerID
        )
    }

    /** Whether at least one other member can be reached over Nostr right now. */
    fun canReachWalkieOverInternet(conversationID: String): Boolean =
        internetListenerCount(conversationID) > 0

    /** Whether Nostr direct-message relays are currently connected. */
    fun isNostrConnected(): Boolean = environment.isNostrConnected

    /** Speaks live to the members in range, or null if there are none. */
    fun liveVoiceTarget(conversationID: String): LiveVoiceTarget? {
        val group = currentGroup(conversationID) ?: return null
        val listeners = liveListeners(group).ifEmpty { return null }
        return GroupLiveVoiceTarget(
            group.groupID,
            listeners,
            currentGroup = { currentGroup(conversationID) },
            sendFrame = environment::sendVoiceFrame
        )
    }

    /** Opens sessions with members in range, without which they could not hear us live. */
    fun prepareLiveVoice(conversationID: String) = post {
        val ownFingerprint = environment.myFingerprint()
        store.group(conversationID)?.members.orEmpty()
            .filter { it.fingerprint != ownFingerprint }
            .forEach { environment.requestSession(it.fingerprint) }
    }

    /**
     * Sends [content] as the message [messageID], which the conversation already shows. Reports
     * how it went on that message, or returns false if the group cannot be sent to.
     */
    suspend fun sendPrepared(
        messageID: String,
        content: String,
        conversationID: String,
        walkiePtt: WalkiePttPayload? = null
    ): Boolean = withContext(dispatcher) {
        !isSuspended && coordinator.sendPrepared(messageID, content, conversationID, walkiePtt)
    }

    private fun currentGroup(conversationID: String): BitchatGroup? =
        store.groups.value.firstOrNull { it.peerID == conversationID }.takeUnless { isSuspended }

    private fun liveListeners(group: BitchatGroup): Map<String, String> =
        GroupVoice.listeners(group, environment.myFingerprint(), environment::connectedPeerID)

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

    /** Discards queued work and refuses new work until [resumeAfterPanic]. */
    fun suspendForPanic() {
        isSuspended = true
        session += 1
        // Coordinates leave memory at once, before anything else of the wipe runs.
        crewRadar.wipe()
        CrewSharingNotificationState.clear()
        syncCrewLocationAccess()
    }

    suspend fun wipe(): Boolean = withContext(dispatcher) {
        environment.forget()
        coordinator.wipe()
    }

    fun resumeAfterPanic() {
        isSuspended = false
        syncCrewLocationAccess()
    }

    // Events

    fun onNostrMessage(payload: ByteArray) = post { coordinator.onMessage(payload, viaNostr = true) }

    fun onNostrState(type: NoisePayloadType, payload: ByteArray, senderPubkeyHex: String) = post {
        val favorite = FavoritesPersistenceService.shared.findNoiseKey(senderPubkeyHex)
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

        override fun groupVoiceRoute(
            remoteStaticKey: ByteArray,
            groupID: ByteArray
        ): GroupVoiceRoute? = if (isSuspended) null else GroupVoice.route(
            store.groups.value,
            groupID,
            ContactIdentityResolver.fingerprintHex(remoteStaticKey),
            environment::isBlocked
        )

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
        val relays = NostrRelayManager.getInstance(context)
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
            AppStateStore.peers.collect { peers ->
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
            AppStateStore.selectedPrivateChatPeer.collect { conversationID ->
                if (isSuspended || !GroupIds.isGroup(conversationID)) return@collect
                coordinator.markSeen(requireNotNull(conversationID))
                NotificationManager.acknowledgeConversation(context, conversationID)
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

    companion object {
        private const val LOAD_RETRY_MS = 5_000L

        @Volatile
        private var instance: GroupRuntime? = null

        fun tryGetInstance(): GroupRuntime? = instance

        fun getInstance(context: Context): GroupRuntime = instance ?: synchronized(this) {
            instance ?: GroupRuntime(context.applicationContext).also { instance = it }
        }
    }
}
