package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.createLocationProvider
import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.miniapps.MiniAppCoordinator
import com.bitchat.android.miniapps.MiniApps
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrFilter
import com.bitchat.android.nostr.NostrKind
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.util.hexEncodedString
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Private groups on the phone: everything [GroupEngine] does, and Nostr as well. */
class GroupRuntime private constructor(context: Context) :
    GroupEngine<AndroidGroupEnvironment>(
        context,
        locationProvider = { isAllowed -> createLocationProvider(context, isAllowed) },
        makeEnvironment = { host -> AndroidGroupEnvironment(context, host) }
    ) {

    /** The mini apps of all private chats and groups. They run on the thread that owns the groups. */
    val miniApps = MiniApps(
        context = context,
        environment = environment,
        sendToGroup = { id, frame, onlyTo, live, sendFar ->
            coordinator.sendAppFrame(id, frame, onlyTo, live, sendFar)
        },
        sealForGroup = { id, frame -> coordinator.sealAppFrame(id, frame) },
        groupOf = ::currentGroup,
        scope = scope,
        post = ::post
    )

    private val relays by lazy { NostrRelayManager.getInstance(context) }
    private val crewHelp = CrewHelpSetting(context)
    private val crewFindHelper = CrewFindHelper(
        SealedFileVault.open(context, "find_reports").single(),
        object : CrewFindHelper.Dependencies {
            override val isHelping get() = !isSuspended && crewHelp.isOn.value
            override val isConnected get() = environment.isNostrConnected
            override suspend fun position() = positionForReport()
            override fun publish(event: NostrEvent, onResult: (Boolean) -> Unit) =
                publishReport(event, { isHelping }, onResult)
        }
    )

    /** Our own beacons, for crew members who are neither near nor online right now. */
    private val ownReports = CrewReportOutbox(
        SealedFileVault.open(context, "own_reports").single(),
        object : CrewReportOutbox.Relays {
            override val isAllowed get() = !isSuspended
            override val isConnected get() = environment.isNostrConnected
            override fun publish(event: NostrEvent, onResult: (Boolean) -> Unit) =
                publishReport(event, { isAllowed }, onResult)
        }
    )

    private fun publishReport(event: NostrEvent, isAllowed: () -> Boolean, onResult: (Boolean) -> Unit) =
        relays.sendEventConfirmed(
            event,
            queueConnectingInboxes = false,
            deliveryGuard = isAllowed
        ) { isAccepted -> post { onResult(isAccepted) } }

    /** Opens reports away from the thread of the group state, one at a time. */
    private val reportReader = Dispatchers.Default.limitedParallelism(1)

    override fun onStarted() {
        environment.miniAppFrames = miniApps::onFrame
        environment.onConversationDeleted = miniApps::forgetConversation
        miniApps.start()
        scope.launch {
            crewFindHelper.load()
            ownReports.load()
        }
        watchRelays()
        runCatching { FavoritesPersistenceService.shared.addListener(favoritesListener) }
    }

    /**
     * Ensure a location foreground service runs even when background BLE mesh is disabled or
     * Bluetooth permissions were not granted, so Crew sharing survives backgrounding.
     */
    override fun onCrewSharingStarted() {
        runCatching { MeshForegroundService.start(context) }
    }

    /** Whether this phone helps other crews find their members. */
    val helpsFindCrews: StateFlow<Boolean> get() = crewHelp.isOn

    fun setHelpsFindCrews(on: Boolean) {
        crewHelp.set(on)
        if (!on) post { crewFindHelper.stop() }
    }

    override val usesLocationForFinding: Flow<Boolean>
        get() = combine(super.usesLocationForFinding, helpsFindCrews) { isFindable, helps -> isFindable || helps }

    override fun onCrewFindingChanged() {
        runCatching { MeshForegroundService.start(context) }
    }

    override fun onCrewBeaconHeard(beacon: HeardCrewBeacon) {
        scope.launch { crewFindHelper.onBeacon(beacon) }
    }

    override fun reportOwnBeacon(beacon: ByteArray) {
        val recipientHex = CrewFindBeacon.publicKey(beacon)?.hexEncodedString() ?: return
        val nowMs = System.currentTimeMillis()
        // Where we are is in the beacon itself, signed and sealed for the crew.
        val report = CrewFindReport(nowMs, position = null, hops = 0, beacon)
        CrewFindEvents.seal(report, recipientHex, nowMs)?.let(ownReports::add)
    }

    override fun onWipe(): Boolean {
        miniApps.wipe()
        val isHelperWiped = crewFindHelper.wipe()
        return ownReports.wipe() && isHelperWiped
    }

    /**
     * Asks the relays for reports about the members of a crew, until cancelled. Only while someone
     * looks at its radar: each time tells the relays that this device follows these keys.
     */
    suspend fun lookUpCrew(conversationID: String) {
        val search = CrewReportSearch(reportRelays)
        while (true) {
            val slots = withCoordinator { crewFinder.lookupSlots(conversationID) }
            // The next hour has a new key.
            withTimeoutOrNull(CrewFindKeys.HOUR_MS - System.currentTimeMillis().mod(CrewFindKeys.HOUR_MS)) {
                if (slots.isEmpty()) awaitCancellation()
                // Deriving a few dozen keys takes a moment.
                val slotsByKey = withContext(reportReader) { slots.associateBy { it.keys.publicKeyHex } }
                search.follow(slotsByKey.keys) { event -> readReport(event, slotsByKey) }
            }
        }
    }

    private val reportRelays = object : CrewReportSearch.Relays {
        override val urls get() = NostrRelayManager.defaultRelays()

        override fun subscribe(
            url: String,
            keys: Collection<String>,
            untilSeconds: Int?,
            onEvent: (NostrEvent) -> Unit,
            onStored: () -> Unit
        ): () -> Unit {
            val filter = NostrFilter.Builder()
                .kinds(NostrKind.GIFT_WRAP)
                .tagP(*keys.toTypedArray())
                .limit(MAX_REPORTS)
            untilSeconds?.let { filter.until(it * 1000L) }
            val id = relays.subscribe(
                filter = filter.build(),
                id = "crew-find-${UUID.randomUUID()}",
                handler = onEvent,
                targetRelayUrls = listOf(url),
                owner = CREW_FIND_OWNER,
                // Each relay's answers count for its own pages, also what another one sent before.
                observeOnly = true,
                onEose = onStored
            )
            return { relays.unsubscribe(id) }
        }
    }

    private fun readReport(event: NostrEvent, slotsByKey: Map<String, CrewFindSlot>) {
        val slot = CrewFindEvents.recipientHex(event)?.let(slotsByKey::get) ?: return
        scope.launch(reportReader) {
            val report = CrewFindEvents.open(event, slot) ?: return@launch
            post { crewFinder.onReport(slot, report) }
        }
    }

    override fun onConversationShown(conversationID: String) =
        NotificationManager.acknowledgeConversation(context, conversationID)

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

    fun onNostrMessage(payload: ByteArray) = post { coordinator.onMessage(payload, viaNostr = true) }

    fun onNostrMiniAppFrame(frame: ByteArray, senderPubkeyHex: String) = post {
        FavoritesPersistenceService.shared.findNoiseKey(senderPubkeyHex)?.let {
            onDirectMiniAppFrame(ContactIdentityResolver.fingerprintHex(it), frame)
        }
    }

    override fun onDirectMiniAppFrame(fingerprint: String, frame: ByteArray) =
        miniApps.onFrame(MiniAppCoordinator.directConversation(fingerprint), fingerprint, frame)

    override fun onPeerConnected(fingerprint: String) = miniApps.onPeerConnected(fingerprint)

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

    private val favoritesListener = object : FavoritesChangeListener {
        /** A favorite may just have told us their Nostr key. */
        override fun onFavoriteChanged(noiseKeyHex: String) = post {
            coordinator.flush()
            miniApps.onRelaysConnected()
        }
        override fun onAllCleared() = Unit
    }

    private fun watchRelays() {
        scope.launch {
            relays.relays
                .map(relays::isDirectMessageRelayConnected)
                .distinctUntilChanged()
                .collect { isConnected ->
                    if (isSuspended) return@collect
                    if (isConnected) {
                        coordinator.flush()
                        miniApps.onRelaysConnected()
                        crewFindHelper.flush()
                        ownReports.flush()
                    } else {
                        coordinator.onRelaysDisconnected()
                    }
                }
        }
    }

    companion object {
        private const val CREW_FIND_OWNER = "crew-find"

        /** As many as the default relays answer with at once. [CrewReportSearch] asks for the rest. */
        private const val MAX_REPORTS = 500

        @Volatile
        private var instance: GroupRuntime? = null

        fun tryGetInstance(): GroupRuntime? = instance

        fun getInstance(context: Context): GroupRuntime = instance ?: synchronized(this) {
            instance ?: GroupRuntime(context.applicationContext).also { instance = it }
        }
    }
}
