package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.features.voice.GroupVoiceRoute
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationProvider
import com.bitchat.android.groups.crew.CrewCheckInOutcome
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewFindForegroundState
import com.bitchat.android.groups.crew.CrewFindLocation
import com.bitchat.android.groups.crew.CrewFindPosition
import com.bitchat.android.groups.crew.CrewFinder
import com.bitchat.android.groups.crew.CrewFinderDevice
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
import com.bitchat.android.groups.crew.toBeacon
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How a message can reach a group member right now. */
enum class MemberRoute { MESH, NOSTR, NONE }

/**
 * Runs private groups for the whole process, whether or not any screen is open.
 *
 * Owns the single thread on which all group state changes, and connects [GroupCoordinator] to the
 * mesh. Each app adds what only it has: the phone Nostr, the watch nothing.
 */
abstract class GroupEngine<E : MeshGroupEnvironment> protected constructor(
    protected val context: Context,
    /** Makes what reads the location for Crew Mode, answering only while the consent holds. */
    locationProvider: (isAllowed: () -> Boolean) -> LocationProvider,
    makeEnvironment: (GroupEngineHost) -> E
) {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    protected val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store: GroupStore
    protected val environment: E
    protected val coordinator: GroupCoordinator
    private val crewRadar = CrewRadarStore(scope)
    private val crewPosition = CrewPositionSetting(context)
    private val crewLocatorDelegate: Lazy<CrewPinLocator> = lazy {
        CrewPinLocator(context, locationProvider).also { it.setAllowed(crewConsent.allowsReading) }
    }

    /**
     * Reads the location for Crew Mode. Allowed only while [crewConsent] holds, so that a fix is
     * never read or kept for nothing.
     */
    val crewLocator: CrewPinLocator by crewLocatorDelegate
    private val crewConsent: CrewLocationConsent = CrewLocationConsent(
        locator = { if (crewLocatorDelegate.isInitialized()) crewLocator else null },
        isSharing = { crewRadar.sharing.value.isNotEmpty() },
        isSuspended = { isSuspended },
        canUseDeviceLocation = { hasPreciseLocationPermission(context) && isSystemLocationEnabled(context) }
    )
    private val crewSharer: CrewPinSharer
    private val crewFindLocation = CrewFindLocation(
        crewConsent,
        locator = { crewLocator },
        canUseDeviceLocation = { hasPreciseLocationPermission(context) && isSystemLocationEnabled(context) }
    )
    protected val crewFinder: CrewFinder

    /** Work queued before a panic wipe must not run after it. */
    @Volatile
    private var session = 0
    @Volatile
    protected var isSuspended = false
        private set
    private var isStarted = false

    private val host = object : GroupEngineHost {
        override fun post(action: () -> Unit) = this@GroupEngine.post(action)

        override fun canSendCrewLocation(conversationID: String) =
            !isSuspended && crewConsent.allowsReading && crewRadar.isSharing(conversationID)

        override fun isGroupActive(conversationID: String) =
            !isSuspended && store.group(conversationID) != null
    }

    init {
        val (groupVault, outboxVault, lastSeenVault) =
            SealedFileVault.open(context, "groups", "outbox", "last_seen")
        store = GroupStore(groupVault)
        environment = makeEnvironment(host)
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
            needsPrecision = { crewConsent.isShownOnRadar },
            batteryPercent = { CrewPinLocator.batteryPercent(context) },
            send = ::sendCrewLocation
        )
        crewFinder = CrewFinder(scope, store, crewRadar, lastSeenVault, finderDevice())
    }

    val groups: StateFlow<List<BitchatGroup>> get() = store.groups

    private val _areGroupsLoaded = MutableStateFlow(false)

    /** Whether [groups] is complete. Until then a group missing from it may still turn up. */
    val areGroupsLoaded: StateFlow<Boolean> = _areGroupsLoaded.asStateFlow()
    val unseenGroupIDs: StateFlow<Set<String>> get() = store.unseenGroupIDs
    val groupAddedAtMs: StateFlow<Map<String, Long>> get() = store.groupAddedAtMs

    /** Crew Mode pins, check-ins and who was last seen where, by conversation ID. */
    val crewPins: StateFlow<Map<String, CrewGroupPins>> get() = crewRadar.pins

    /** Groups with which this device shares its live location, and until when. Memory only. */
    val crewSharing: StateFlow<Map<String, CrewShare>> get() = crewRadar.sharing

    /** How sharing our live location is going. */
    val crewShareHealth: StateFlow<CrewShareHealth> get() = crewSharer.health

    val isCrewLocatorInitialized: Boolean get() = crewLocatorDelegate.isInitialized()

    suspend fun <T> withCoordinator(action: GroupCoordinator.() -> T): T =
        withContext(dispatcher) { coordinator.action() }

    @Synchronized
    fun start() {
        if (isStarted) return
        isStarted = true
        MeshGroupTraffic.handler = meshHandler
        scope.launch {
            while (!coordinator.load()) delay(LOAD_RETRY_MS)
            _areGroupsLoaded.value = true
            crewFinder.start()
            coordinator.flush()
        }
        watchFinding()
        watchPeers()
        watchOpenConversation()
        onStarted()
    }

    /** Called once, when the group logic runs, to watch what only this app has. */
    protected open fun onStarted() = Unit

    /** Called when sharing our location starts, which has to go on in the background. */
    protected abstract fun onCrewSharingStarted()

    /** Called when a group is on screen, so that its notifications are no longer needed. */
    protected abstract fun onConversationShown(conversationID: String)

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
        onCrewSharingStarted()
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

    /** Crews that may find us, by conversation ID. Kept until it is turned off. */
    val crewFindable: StateFlow<Set<String>> get() = store.findableGroupIDs

    /** Lets a crew find us, or no longer: then they are also asked to forget where we were. */
    fun setCrewFindable(conversationID: String, on: Boolean) = post {
        val changed = store.record(conversationID)?.let { it.isFindable != on } == true
        if (changed && store.update(conversationID) { it.copy(isFindable = on) } != null && !on) {
            crewFinder.askToForget(conversationID)
        }
    }

    /**
     * Whether finding reads the location with the app closed: to say where we are, or on the phone
     * where we heard someone.
     */
    protected open val usesLocationForFinding: Flow<Boolean>
        get() = store.findableGroupIDs.map { it.isNotEmpty() }

    /** Called when [usesLocationForFinding] changes, for the service that keeps us going to follow. */
    protected abstract fun onCrewFindingChanged()

    private fun watchFinding() {
        scope.launch {
            usesLocationForFinding.distinctUntilChanged().collect { uses ->
                val changed = CrewFindForegroundState.usesLocation.value != uses
                CrewFindForegroundState.update(uses)
                if (changed) onCrewFindingChanged()
            }
        }
    }

    /** Called for every beacon, after those of our own crews were understood. */
    protected open fun onCrewBeaconHeard(beacon: HeardCrewBeacon) = Unit

    /**
     * Leaves one of our own beacons where the crew looks for reports, for members who are not near.
     * Nothing where there is no internet of our own, as on the watch.
     */
    protected open fun reportOwnBeacon(beacon: ByteArray) = Unit

    /** Our position at most [CrewFindLocation.HELPER_MAX_AGE_MS] old, to say where a beacon was heard. */
    protected suspend fun positionForReport(): CrewFindPosition? {
        crewFindLocation.refresh(CrewFindLocation.HELPER_MAX_AGE_MS)
        return crewFindLocation.known()
            ?.takeIf { it.ageMs <= 2 * CrewFindLocation.HELPER_MAX_AGE_MS && !isSuspended }?.position
    }

    private fun finderDevice() = object : CrewFinderDevice {
        override val isSuspended get() = this@GroupEngine.isSuspended
        override fun myFingerprint() = environment.myFingerprint()
        override fun sign(data: ByteArray) = environment.sign(data)
        override fun isBlocked(fingerprint: String) = environment.isBlocked(fingerprint)
        override fun batteryPercent() = CrewPinLocator.batteryPercent(context)
        override fun broadcast(beacon: ByteArray, senderID: ByteArray) =
            environment.broadcastCrewBeacon(beacon, senderID)
        override fun report(beacon: ByteArray) = reportOwnBeacon(beacon)
        override fun knownPosition() = crewFindLocation.known()
        override suspend fun refreshPosition(maxAgeMs: Long) = crewFindLocation.refresh(maxAgeMs)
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
    fun crewOwnPosition(): Flow<CrewFix?> =
        crewConsent.ownPosition(isWanted = { crewPosition.isOn.value }) { crewLocator }

    /** The same, but while the radar of [conversationID] shows someone else, unasked. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun crewOwnPositionAmongOthers(conversationID: String): Flow<CrewFix?> = crewPins
        .map { CrewRadarStore.isSomeoneElseLocated(it[conversationID], environment.myFingerprint()) }
        .distinctUntilChanged()
        .flowOn(dispatcher)
        .flatMapLatest { othersShown -> crewConsent.ownPosition(isWanted = { othersShown }) { crewLocator } }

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

    /**
     * Checks in right away. While we share with the group it carries our latest fix, if it is
     * recent; it never waits for a new one.
     */
    suspend fun checkIn(conversationID: String, status: CrewCheckInStatus): CrewCheckInOutcome {
        val nowMs = System.currentTimeMillis()
        // Like a live pin, the one in a check-in never outlives the share.
        val beacon = crewRadar.sharing.value[conversationID]?.takeIf { it.isActiveAt(nowMs) }?.let { share ->
            crewLocator.recentFix()?.toBeacon(
                CrewPinLocator.batteryPercent(context),
                CrewPinSharer.pinTtlSeconds(share, nowMs)
            )
        }
        return CrewCheckInOutcome(status, sendCrewCheckIn(conversationID, status, beacon))
    }

    /** Sends a check-in. A [location] is dropped unless sharing and location access still hold. */
    private suspend fun sendCrewCheckIn(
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

    protected fun currentGroup(conversationID: String): BitchatGroup? =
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
        crewFindLocation.forget()
        CrewSharingNotificationState.clear()
        syncCrewLocationAccess()
    }

    suspend fun wipe(): Boolean = withContext(dispatcher) {
        environment.forget()
        // Each of them, also when one of them fails.
        listOf(onWipe(), crewFinder.wipe(), coordinator.wipe()).all { it }
    }

    /** Erases what only this app keeps, on the thread that owns the group state. */
    protected open fun onWipe(): Boolean = true

    fun resumeAfterPanic() {
        isSuspended = false
        syncCrewLocationAccess()
    }

    // Events

    private val meshHandler = object : MeshGroupTrafficHandler {
        override fun onGroupInvite(remoteStaticKey: ByteArray, payload: ByteArray) =
            onMeshState(remoteStaticKey, PendingState.INVITE, payload)

        override fun onGroupKeyUpdate(remoteStaticKey: ByteArray, payload: ByteArray) =
            onMeshState(remoteStaticKey, PendingState.KEY_UPDATE, payload)

        override fun onGroupMessage(payload: ByteArray) {
            val copy = payload.copyOf()
            post { coordinator.onMessage(copy, viaNostr = false) }
        }

        override fun onCrewBeacon(beacon: HeardCrewBeacon) = post {
            crewFinder.onBeacon(beacon)
            onCrewBeaconHeard(beacon)
        }

        override fun onLinkReady() = crewFinder.onLinkReady()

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
            AppStateStore.visiblePrivateChatPeer.collect { conversationID ->
                if (isSuspended || !GroupIds.isGroup(conversationID)) return@collect
                coordinator.markSeen(requireNotNull(conversationID))
                onConversationShown(conversationID)
            }
        }
    }

    protected suspend fun command(action: GroupCoordinator.() -> GroupCommandResult) =
        withContext(dispatcher) {
            if (isSuspended) {
                GroupCommandResult(false, environment.text(GroupText.STILL_LOADING))
            } else {
                coordinator.action()
            }
        }

    protected fun post(action: () -> Unit) {
        val postedIn = session
        if (isSuspended) return
        scope.launch { if (postedIn == session && !isSuspended) action() }
    }

    private companion object {
        const val LOAD_RETRY_MS = 5_000L
    }
}

/** What an environment may ask of the [GroupEngine] it serves. */
interface GroupEngineHost {
    /** Runs [action] on the thread that owns the group state. */
    fun post(action: () -> Unit)
    fun canSendCrewLocation(conversationID: String): Boolean
    fun isGroupActive(conversationID: String): Boolean
}
