package com.bitchat.android.ui

import android.app.Application
import com.bitchat.android.spam.SpamFilter
import dagger.Lazy
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.geohash.GeohashNostrPrivacyPolicy
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.GeohashMessageHandler
import com.bitchat.android.nostr.GeohashRepository
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.NostrSubscriptionManager
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import kotlinx.coroutines.isActive
import java.util.UUID

/**
 * Geohash channels and DMs over Nostr for the chat session: channel
 * switching, presence, participant sampling and sending.
 *
 * Provided by the session graph rather than built inside ChatViewModel, so
 * screens can reach it. [shutdownUiSubscriptions] runs when the session ends,
 * and cancels [scope], which holds the channel collectors, the presence
 * refresh and the participant timer.
 *
 * A send runs on [identityScope] instead, on the same main-thread dispatcher:
 * the local message is already on screen when it starts, so a person who leaves
 * mid-send must not lose it. It outlives the session and dies with the identity,
 * or sooner when a panic starts: [cancelSendsInFlight].
 */
class GeohashSession(
    private val application: Application,
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val dataManager: DataManager,
    private val notificationManager: NotificationManager,
    private val nostrBackgroundRuntime: NostrBackgroundRuntime,
    private val liveLocationPrivacyGate: LiveLocationPrivacyGate,
    private val powPreferences: PoWPreferenceManager,
    private val geohashAliases: GeohashAliasRegistry,
    private val spamFilter: SpamFilter,
    private val geohashConversations: GeohashConversationRegistry,
    private val nostrIdentity: NostrIdentityBridge,
    // Lazy or Provider: each is touched only where the session used to ask for it, not when it is built.
    private val locationChannelManagerSource: javax.inject.Provider<com.bitchat.android.geohash.LocationChannelManager>,
    private val relayManagerSource: Lazy<NostrRelayManager>,
    private val locationNotesManagerSource: javax.inject.Provider<com.bitchat.android.nostr.LocationNotesManager>,
    private val identityScope: CoroutineScope,
    private val createGeohashEvent: suspend (String, String, NostrIdentity, String?, Boolean) -> NostrEvent =
        { content, geohash, identity, nickname, teleported ->
            NostrProtocol.createEphemeralGeohashEvent(content, geohash, identity, nickname, teleported, pow = powPreferences)
        },
) : DefaultLifecycleObserver {

    companion object { private const val TAG = "GeohashSession" }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Under the identity's job, so the identity ending cancels them; here so a panic can do so sooner.
    private val sends = SupervisorJob(identityScope.coroutineContext[Job])

    private val repo = GeohashRepository(
        application, dataManager, scope, nostrIdentity, nostrBackgroundRuntime.participants
    ) { state.getNicknameValue() }
    private val uiSubscriptionOwner = "geohash-ui-${UUID.randomUUID()}"
    private val subscriptionManager = NostrSubscriptionManager(
        relayManagerSource,
        liveLocationPrivacyGate,
        owner = uiSubscriptionOwner
    )
    private val geohashMessageHandler = GeohashMessageHandler(
        application = application,
        repo = repo,
        scope = scope,
        dataManager = dataManager,
        addChannelMessage = messageManager::addChannelMessage,
        powPreferences = powPreferences,
        geohashAliases = geohashAliases,
        nostrIdentity = nostrIdentity,
        spamFilter = spamFilter,
    )

    // Presence heartbeat firehose (kind 20001). High-volume; paused while backgrounded.
    private var currentGeohashPresenceSubId: String? = null
    private var geoTimer: Job? = null
    private val participantUpdatesJob = repo.observeParticipants()
    private var locationChannelManager: com.bitchat.android.geohash.LocationChannelManager? = null
    private val activeSamplingGeohashes = mutableSetOf<String>()
    private val samplingSubscriptionIds = mutableMapOf<String, String>()
    private val liveSamplingSubscriptionGeohashes = mutableSetOf<String>()
    private var requestedLiveSamplingGeohashes: Set<String> = emptySet()
    private var requestedUserSamplingGeohashes: Set<String> = emptySet()
    private var uiSubscriptionsShutdown = false
    private val liveLocationRevocationListener: () -> Unit = {
        val revokedLiveGeohashes = liveSamplingSubscriptionGeohashes.toSet()
        revokedLiveGeohashes.forEach { geohash ->
            samplingSubscriptionIds.remove(geohash)
            activeSamplingGeohashes.remove(geohash)
        }
        liveSamplingSubscriptionGeohashes.clear()
        requestedLiveSamplingGeohashes = emptySet()
    }

    // Geohash of the currently selected Location channel (null for Mesh/none).
    private var activeChannelGeohash: String? = null

    val geohashPeople: StateFlow<List<GeoPerson>> = repo.geohashPeople
    val teleportedGeo: StateFlow<Set<String>> = repo.teleportedGeo
    val geohashParticipantCounts: StateFlow<Map<String, Int>> = repo.geohashParticipantCounts
    val selectedLocationChannel: StateFlow<com.bitchat.android.geohash.ChannelID?> = state.selectedLocationChannel

    init {
        liveLocationPrivacyGate.addRevocationListener(liveLocationRevocationListener)
    }

    fun initialize() {
        // Observe process lifecycle to manage background sampling
        kotlin.runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }
        try {
            locationChannelManager = locationChannelManagerSource.get()
            scope.launch {
                locationChannelManager?.selectedChannel?.collect { channel ->
                    // Every selection lands here, whoever made it. A classic channel is never
                    // current while a location channel is selected: the screen shows the classic
                    // one and a send goes to the location one. It stays joined.
                    if (channel is com.bitchat.android.geohash.ChannelID.Location) {
                        state.setCurrentChannel(null)
                    }
                    state.setSelectedLocationChannel(channel)
                    switchLocationChannel(channel)
                }
            }
            scope.launch {
                locationChannelManager?.teleported?.collect { teleported ->
                    state.setIsTeleported(teleported)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize location channel state: ${e.message}")
            state.setSelectedLocationChannel(com.bitchat.android.geohash.ChannelID.Mesh)
            state.setIsTeleported(false)
        }
    }

    /**
     * What a panic undoes on the process-wide relay manager, which outlives this session and its
     * identity: the subscriptions this session, the identity's background runtime and the location
     * notes hold there, and the manager's caches and connections. The rest of this session dies with
     * it, and what it stored goes with the panic's wipe of the sandbox.
     *
     * Relays stay offline afterwards, and nothing here subscribes again: the identity being wiped
     * must not be asked for once more. The panic ends the process; the next one's start-up
     * connects again, after its own wipe has confirmed.
     */
    fun panicReleaseRelays() {
        subscriptionManager.unsubscribeAllOwned()
        nostrBackgroundRuntime.releaseSubscriptions()
        try { relayManagerSource.get().clearAllOnPanic() } catch (_: Exception) {}
        try { locationNotesManagerSource.get().stop() } catch (_: Exception) {}
    }

    /**
     * Stops every send that has not published yet. A panic calls this first: mining can outlast the
     * wipe, and a message the person just had erased must not go out while it runs.
     */
    fun cancelSendsInFlight() = sends.cancelChildren()

    fun sendGeohashMessage(content: String, channel: com.bitchat.android.geohash.GeohashChannel, myPeerID: String, nickname: String?) {
        identityScope.launch(sends + Dispatchers.Main.immediate) {
            try {
                val canUseChannel = locationChannelManager
                    ?.canUseSelectedLocationChannel(channel) == true
                if (!canUseChannel) {
                    Log.w(TAG, "Blocked message to a stale live-location channel")
                    return@launch
                }
                val isLiveDerived = locationChannelManager
                    ?.isSelectedChannelLiveDerived(channel) == true
                val liveLocationToken = locationChannelManager
                    ?.liveLocationTokenForSelectedChannel(channel)
                if (isLiveDerived && liveLocationToken == null) return@launch
                val tempId = "temp_${System.currentTimeMillis()}_${kotlin.random.Random.nextInt(1000)}"
                val pow = powPreferences.getCurrentSettings()
                val localMsg = com.bitchat.android.model.BitchatMessage(
                    id = tempId,
                    sender = nickname ?: myPeerID,
                    content = content,
                    timestamp = Date(),
                    isRelay = false,
                    senderPeerID = "geohash:${channel.geohash}",
                    channel = "#${channel.geohash}",
                    powDifficulty = if (pow.enabled) pow.difficulty else null
                )
                messageManager.addChannelMessage("geo:${channel.geohash}", localMsg)
                val identity = nostrIdentity.deriveIdentity(
                    forGeohash = channel.geohash,
                    context = application
                )
                val teleported = locationChannelManager?.teleported?.value
                    ?: state.isTeleported.value
                val event = createGeohashEvent(content, channel.geohash, identity, nickname, teleported)
                messageManager.setChannelMessageWireID("geo:${channel.geohash}", tempId, event.id)
                val relayManager = relayManagerSource.get()
                relayManager.sendEventToGeohash(
                    event,
                    channel.geohash,
                    includeDefaults = false,
                    nRelays = 5,
                    liveLocationToken = liveLocationToken
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash message: ${e.message}")
            }
        }
    }

    fun beginGeohashSampling(
        liveLocationGeohashes: Collection<String>,
        userSelectedGeohashes: Collection<String>,
    ) {
        requestedLiveSamplingGeohashes = liveLocationGeohashes.toSet()
        requestedUserSamplingGeohashes = userSelectedGeohashes.toSet()
        reconcileSamplingSubscriptions()
    }

    private fun reconcileSamplingSubscriptions() {
        val currentSet = activeSamplingGeohashes.toSet()
        val newSet = GeohashNostrPrivacyPolicy.samplingTargets(
            liveLocationGeohashes = requestedLiveSamplingGeohashes,
            userSelectedGeohashes = requestedUserSamplingGeohashes,
            liveLocationEnabled = liveLocationPrivacyGate.isEnabled
        )

        val toRemove = currentSet - newSet
        val toAdd = newSet - currentSet
        val toPromoteToUserSelection = currentSet
            .intersect(requestedUserSamplingGeohashes)
            .intersect(liveSamplingSubscriptionGeohashes)

        if (toAdd.isEmpty() && toRemove.isEmpty() && toPromoteToUserSelection.isEmpty()) return

        Log.d(TAG, "🌍 Updating sampling: +${toAdd.size} new, -${toRemove.size} removed")
        
        // Remove old subscriptions
        toRemove.forEach { geohash ->
            unsubscribeSampling(geohash)
            activeSamplingGeohashes.remove(geohash)
        }

        // A bookmark must remain functional after live access is revoked. Replace a
        // live-tagged subscription with an untagged manual subscription immediately.
        toPromoteToUserSelection.forEach { geohash ->
            unsubscribeSampling(geohash)
            if (isAppInForeground()) performSubscribeSampling(geohash)
        }

        // Add new subscriptions
        activeSamplingGeohashes.addAll(toAdd)
        if (isAppInForeground()) {
            toAdd.forEach { geohash ->
                performSubscribeSampling(geohash)
            }
        }
    }

    fun endGeohashSampling() { 
        requestedLiveSamplingGeohashes = emptySet()
        requestedUserSamplingGeohashes = emptySet()
        if (uiSubscriptionsShutdown) {
            // The session's end already closed these. A screen that outlives it has nothing left to
            // say to the relays, and after a panic must not say it for an identity that has ended.
            activeSamplingGeohashes.clear()
            samplingSubscriptionIds.clear()
            liveSamplingSubscriptionGeohashes.clear()
            return
        }
        if (activeSamplingGeohashes.isEmpty()) return
        Log.d(TAG, "🌍 Ending geohash sampling (cleaning up ${activeSamplingGeohashes.size} subs)")
        
        activeSamplingGeohashes.toList().forEach { geohash ->
            unsubscribeSampling(geohash)
        }
        activeSamplingGeohashes.clear()
    }
    fun geohashParticipantCount(geohash: String): Int = repo.geohashParticipantCount(geohash)
    fun isPersonTeleported(pubkeyHex: String): Boolean = repo.isPersonTeleported(pubkeyHex)

    fun startGeohashDM(pubkeyHex: String, onStartPrivateChat: (String) -> Unit) {
        val convKey = "nostr_${pubkeyHex.take(16)}"
        repo.putNostrKeyMapping(convKey, pubkeyHex)
        // Record the conversation's geohash using the currently selected location channel (if any)
        val current = state.selectedLocationChannel.value
        val gh = (current as? com.bitchat.android.geohash.ChannelID.Location)?.channel?.geohash
        if (!gh.isNullOrEmpty()) {
            repo.setConversationGeohash(convKey, gh)
            geohashConversations.set(convKey, gh)
        }
        onStartPrivateChat(convKey)
        Log.d(TAG, "🗨️ Started geohash DM")
    }

    fun startGeohashDMByNickname(nickname: String, onStartPrivateChat: (String) -> Unit) {
        val pubkey = repo.findPubkeyByNickname(nickname)
        if (pubkey != null) {
            startGeohashDM(pubkey, onStartPrivateChat)
        } else {
            Log.w(TAG, "Cannot start geohash DM: nickname '$nickname' not found in repo")
            // Optionally notify user
        }
    }

    fun startGeohashDMByShortId(shortId: String, onStartPrivateChat: (String) -> Unit) {
        val pubkey = repo.findPubkeyByShortId(shortId)
        if (pubkey != null) {
            startGeohashDM(pubkey, onStartPrivateChat)
        } else {
             Log.w(TAG, "Cannot start geohash DM: shortId '$shortId' not found in repo")
        }
    }

    fun getNostrKeyMapping(): Map<String, String> = repo.getNostrKeyMapping()

    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) {
        val pubkey = pubkeyHex?.takeIf { it.isNotBlank() }?.lowercase()
            ?: repo.findPubkeyByNickname(targetNickname)
        if (pubkey != null) {
            dataManager.addGeohashBlockedUser(pubkey)
            messageManager.removeGeohashMessagesFromSender(pubkey)
            // Refresh people list and counts to remove blocked entry immediately
            repo.refreshGeohashPeople()
            repo.updateReactiveParticipantCounts()
            val sysMsg = com.bitchat.android.model.BitchatMessage(
                sender = "system",
                content = "blocked $targetNickname in geohash channels",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addMessage(sysMsg)
        } else {
            val sysMsg = com.bitchat.android.model.BitchatMessage(
                sender = "system",
                content = "user '$targetNickname' not found in current geohash",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addMessage(sysMsg)
        }
    }

    fun selectLocationChannel(channel: com.bitchat.android.geohash.ChannelID) {
        locationChannelManager?.select(channel) ?: run { Log.w(TAG, "Cannot select location channel - not initialized") }
    }

    fun ensureGeohashDMSubscriptionForConversation(conversationKey: String) {
        val geohash = repo.getConversationGeohash(conversationKey)
            ?: nostrBackgroundRuntime.conversationGeohash(conversationKey)
            ?: return
        nostrBackgroundRuntime.ensureConversationDm(geohash)
    }

    fun displayNameForNostrPubkeyUI(pubkeyHex: String): String {
        val foregroundName = repo.displayNameForNostrPubkeyUI(pubkeyHex)
        return foregroundName.takeUnless { it == "anon" }
            ?: nostrBackgroundRuntime.displayNameForNostrPubkey(pubkeyHex)
            ?: foregroundName
    }

    fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String {
        val foregroundName = repo.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
        return foregroundName.takeUnless { it == "anon" }
            ?: nostrBackgroundRuntime.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
            ?: foregroundName
    }

    fun conversationGeohash(conversationKey: String): String? =
        repo.getConversationGeohash(conversationKey)
            ?: nostrBackgroundRuntime.conversationGeohash(conversationKey)

    fun peerIdentityForNostrPubkey(pubkeyHex: String): PeerIdentity =
        PeerIdentity.nostr(pubkeyHex)

    private fun switchLocationChannel(channel: com.bitchat.android.geohash.ChannelID?) {
        geoTimer?.cancel(); geoTimer = null
        currentGeohashPresenceSubId?.let { subscriptionManager.unsubscribe(it); currentGeohashPresenceSubId = null }

        when (channel) {
            is com.bitchat.android.geohash.ChannelID.Mesh -> {
                Log.d(TAG, "📡 Switched to mesh channel")
                activeChannelGeohash = null
                repo.setCurrentGeohash(null)
                notificationManager.setCurrentGeohash(null)
                notificationManager.clearMeshMentionNotifications()
                repo.refreshGeohashPeople()
            }
            is com.bitchat.android.geohash.ChannelID.Location -> {
                if (locationChannelManager?.canUseSelectedLocationChannel(channel.channel) != true) {
                    Log.w(TAG, "Ignoring a stale live-location channel selection")
                    switchLocationChannel(com.bitchat.android.geohash.ChannelID.Mesh)
                    return
                }
                Log.d(TAG, "📍 Switching to geohash channel")
                activeChannelGeohash = channel.channel.geohash
                repo.setCurrentGeohash(channel.channel.geohash)
                repo.refreshGeohashPeople()
                notificationManager.setCurrentGeohash(channel.channel.geohash)
                notificationManager.clearNotificationsForGeohash(channel.channel.geohash)
                try { messageManager.clearChannelUnreadCount("geo:${channel.channel.geohash}") } catch (_: Exception) { }

                // We don't update participant here anymore; presence loop handles it via Kind 20001.
                // Deriving a new identity is slow, so only a cached one is read on the main thread.
                val targetGeohash = channel.channel.geohash
                val teleported = locationChannelManager?.teleported?.value
                    ?: state.isTeleported.value
                val cachedIdentity = nostrIdentity.getCachedIdentity(targetGeohash)
                if (cachedIdentity != null) {
                    if (teleported) repo.markTeleported(cachedIdentity.publicKeyHex)
                } else {
                    scope.launch {
                        try {
                            val identity = withContext(Dispatchers.IO) {
                                nostrIdentity.deriveIdentity(targetGeohash, application)
                            }
                            if (teleported && activeChannelGeohash == targetGeohash) {
                                repo.markTeleported(identity.publicKeyHex)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed identity setup: ${e.message}")
                        }
                    }
                }

                startGeoParticipantsTimer()
                val liveLocationToken = locationChannelManager
                    ?.liveLocationTokenForSelectedChannel(channel.channel)

                // Presence heartbeat firehose (kind 20001) is the high-volume data hog; only
                // run it in the foreground. It is restored in onStart() and torn down in onStop().
                if (isAppInForeground()) {
                    subscribeChannelPresence(channel.channel.geohash, liveLocationToken)
                }
            }
            null -> {
                Log.d(TAG, "📡 No channel selected")
                repo.setCurrentGeohash(null)
                repo.refreshGeohashPeople()
            }
        }
    }

    /**
     * Subscribe to the presence heartbeat firehose (kind 20001) for a geohash channel.
     * High-volume; only used to refresh the participant list, so it is torn down in
     * onStop() and restored in onStart() to cut background mobile data.
     */
    private fun subscribeChannelPresence(
        geohash: String,
        liveLocationToken: Long?
    ) {
        val subId = "geohash-presence-${UUID.randomUUID()}"; currentGeohashPresenceSubId = subId
        subscriptionManager.subscribeGeohashPresence(
            geohash = geohash,
            sinceMs = System.currentTimeMillis() - 3600000L,
            limit = 200,
            id = subId,
            handler = { event -> geohashMessageHandler.onEvent(event, geohash) },
            liveLocationToken = liveLocationToken
        )
    }

    private fun startGeoParticipantsTimer() {
        geoTimer = scope.launch {
            while (repo.getCurrentGeohash() != null) {
                delay(30000)
                repo.refreshGeohashPeople()
            }
        }
    }

    fun shutdownUiSubscriptions() {
        if (uiSubscriptionsShutdown) return
        uiSubscriptionsShutdown = true
        // Those already running finish, since the person left rather than wiped.
        sends.complete()
        participantUpdatesJob.cancel()
        subscriptionManager.unsubscribeAllOwned()
        geoTimer?.cancel()
        geoTimer = null
        kotlin.runCatching {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        }
        liveLocationPrivacyGate.removeRevocationListener(liveLocationRevocationListener)
        scope.cancel()
    }

    override fun onStart(owner: LifecycleOwner) {
        Log.d(TAG, "🌍 App foregrounded: resuming Nostr streaming")
        // Android permission may have changed while backgrounded. Invalidate the
        // process-wide token before restoring any subscription or heartbeat.
        locationChannelManager?.syncPermissionState()

        // Restore the presence heartbeat firehose for the selected geohash channel.
        // (The chat message stream is kept alive in the background, so it is not restored here.)
        val selected = locationChannelManager?.selectedChannel?.value
        val selectedLocation = selected as? com.bitchat.android.geohash.ChannelID.Location
        if (selectedLocation != null &&
            selectedLocation.channel.geohash == activeChannelGeohash &&
            locationChannelManager?.canUseSelectedLocationChannel(selectedLocation.channel) == true
        ) {
            subscribeChannelPresence(
                selectedLocation.channel.geohash,
                locationChannelManager
                    ?.liveLocationTokenForSelectedChannel(selectedLocation.channel)
            )
        }
        // Resume geohash sampling subscriptions
        activeSamplingGeohashes.forEach { performSubscribeSampling(it) }
        // Resume the participant-refresh polling timer if a geohash is selected
        if (repo.getCurrentGeohash() != null && geoTimer?.isActive != true) {
            startGeoParticipantsTimer()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        Log.d(TAG, "🌍 App backgrounded: pausing geohash presence firehose (keeping message + DM subscriptions)")
        // Drop the high-volume presence heartbeat firehose (kind 20001).
        // The chat message stream (kind 20000) is intentionally left active so messages still arrive.
        currentGeohashPresenceSubId?.let { subscriptionManager.unsubscribe(it); currentGeohashPresenceSubId = null }
        // Drop geohash sampling subscriptions
        activeSamplingGeohashes.forEach(::unsubscribeSampling)
        // Stop participant-refresh polling
        geoTimer?.cancel(); geoTimer = null
        // Process-owned message and DM subscriptions remain active.
    }

    private fun performSubscribeSampling(geohash: String) {
        val subscriptionId = samplingSubscriptionIds.getOrPut(geohash) {
            "sampling-${UUID.randomUUID()}"
        }
        // Sampling only needs participant counts, never message bodies, so it subscribes to
        // presence heartbeats only (kind 20001) to keep the payload small.
        val subscribe = {
            liveSamplingSubscriptionGeohashes.remove(geohash)
            subscriptionManager.subscribeGeohashPresence(
                geohash = geohash,
                sinceMs = System.currentTimeMillis() - 86400000L,
                limit = 200,
                id = subscriptionId,
                handler = { event -> geohashMessageHandler.onEvent(event, geohash) }
            )
        }

        if (geohash in requestedUserSamplingGeohashes) {
            subscribe()
        } else if (geohash in requestedLiveSamplingGeohashes) {
            val isCurrentLiveTarget = locationChannelManager
                ?.availableChannels
                ?.value
                ?.any { it.geohash == geohash } == true
            if (!isCurrentLiveTarget) return
            val token = liveLocationPrivacyGate.captureToken() ?: return
            liveLocationPrivacyGate.runIfAllowed(token) {
                liveSamplingSubscriptionGeohashes.add(geohash)
                subscriptionManager.subscribeGeohashPresence(
                    geohash = geohash,
                    sinceMs = System.currentTimeMillis() - 86400000L,
                    limit = 200,
                    id = subscriptionId,
                    handler = { event -> geohashMessageHandler.onEvent(event, geohash) },
                    liveLocationToken = token
                )
            }
        }
    }

    private fun unsubscribeSampling(geohash: String) {
        samplingSubscriptionIds.remove(geohash)?.let(subscriptionManager::unsubscribe)
        liveSamplingSubscriptionGeohashes.remove(geohash)
    }

    private fun isAppInForeground(): Boolean {
        return ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
}
