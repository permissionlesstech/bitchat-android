package com.bitchat.android.ui.session

import com.bitchat.android.R
import com.bitchat.android.ui.appStrings
import android.app.Application
import androidx.annotation.StringRes
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashNostrPrivacyPolicy
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.GeohashMessageHandler
import com.bitchat.android.nostr.GeohashRepository
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.NostrSubscriptionManager
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.ui.placefeed.PlaceFeedDraftStore
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.ChatState
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.GeoPerson
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.ui.PeerIdentity
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Retained session collaborator managing geohash channels, presence heartbeats, sampling,
 * and Nostr geohash DM helpers.
 */
@ActivityRetainedScoped
class GeohashSession @Inject constructor(
    private val application: Application,
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val dataManager: DataManager,
    private val notificationManager: NotificationManager,
    private val channelManager: ChannelManager,
    private val locationChannelManagerLazy: Lazy<LocationChannelManager>,
    private val nostrRelayManager: NostrRelayManager,
    private val placeFeedManager: PlaceFeedManager,
    private val sessionScope: ChatSessionScope
) : DefaultLifecycleObserver {

    companion object {
        private const val TAG = "GeohashSession"
    }

    private val scope get() = sessionScope.scope
    private val initialized = AtomicBoolean(false)
    private var locationChannelManager: LocationChannelManager? = null

    private val repo = GeohashRepository(
        application,
        state,
        dataManager,
        scope,
        NostrBackgroundRuntime.participants
    )
    private val uiSubscriptionOwner = "geohash-ui-${UUID.randomUUID()}"
    private val subscriptionManager = NostrSubscriptionManager(
        application,
        owner = uiSubscriptionOwner
    )
    private val geohashMessageHandler = GeohashMessageHandler(
        application = application,
        repo = repo,
        scope = scope,
        dataManager = dataManager,
        addChannelMessage = messageManager::addChannelMessage
    )

    private var currentGeohashPresenceSubId: String? = null
    private var geoTimer: Job? = null
    private val participantUpdatesJob = repo.observeParticipants()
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

    private var activeChannelGeohash: String? = null
    private val runningSends = CopyOnWriteArraySet<Job>()

    val geohashPeople: StateFlow<List<GeoPerson>> = state.geohashPeople
    val geohashParticipantCounts: StateFlow<Map<String, Int>> = state.geohashParticipantCounts
    val selectedLocationChannel: StateFlow<ChannelID?> = state.selectedLocationChannel

    init {
        LiveLocationPrivacyGate.addRevocationListener(liveLocationRevocationListener)
        sessionScope.addOnCleared(::shutdownUiSubscriptions)
    }

    fun initialize() {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }
        try {
            val lcm = locationChannelManagerLazy.get()
            locationChannelManager = lcm
            scope.launch {
                lcm.selectedChannel.collect { channel ->
                    state.setSelectedLocationChannel(channel)
                    switchLocationChannel(channel)
                }
            }
            scope.launch {
                lcm.teleported.collect { teleported ->
                    state.setIsTeleported(teleported)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize location channel state: ${e.message}")
            state.setSelectedLocationChannel(ChannelID.Mesh)
            state.setIsTeleported(false)
        }
    }

    /**
     * Stops all UI-owned and background Nostr relay subscriptions and closes sockets without
     * reconnecting. Safe to run before the panic screen blank frame so no late relay event can
     * repopulate in-memory state.
     */
    fun panicReleaseRelays() {
        runningSends.forEach { it.cancel() }
        repo.clearAll()
        GeohashConversationRegistry.clear()
        runCatching { com.bitchat.android.nostr.NostrPeerInteropStore.shared.resetForPanic() }
        runCatching { com.bitchat.android.nostr.DmRelayListPublisher.getInstance(application).clear() }
        runCatching { com.bitchat.android.nostr.DmRelayListResolver.getInstance(application).clear() }
        subscriptionManager.unsubscribeAllOwned()
        currentGeohashPresenceSubId = null
        activeChannelGeohash = null
        geoTimer?.cancel()
        geoTimer = null
        NostrBackgroundRuntime.stopForPanic()
        runCatching { nostrRelayManager.clearAllOnPanic(reconnect = false) }
        runCatching { placeFeedManager.resetForPanic() }
        runCatching { PlaceFeedPreferences.clearAll() }
        PlaceFeedDraftStore.clear()
    }

    /**
     * Sends [content] to [channel], never to one that comes from a location we may no longer use.
     *
     * [onAccepted] gets true once the message is with the relays or waits for them. If it gets
     * false, nothing went out, the message is not on screen, and the timeline on screen says why.
     */
    fun sendGeohashMessage(
        content: String,
        channel: GeohashChannel,
        myPeerID: String,
        nickname: String?,
        onAccepted: (Boolean) -> Unit = {}
    ) {
        val send = sessionScope.scope.launchSend(onAccepted) {
            val refusal = publishGeohashMessage(content, channel, myPeerID, nickname)
            refusal?.let(::explainRefusal)
            refusal == null
        }
        runningSends += send
        send.invokeOnCompletion { runningSends -= send }
    }

    /** Says why a message was not sent, in the timeline that is on screen by now. */
    private fun explainRefusal(@StringRes reason: Int) {
        // Losing the location also leaves its channel, which the state may not have heard of yet.
        locationChannelManager?.selectedChannel?.value?.let(state::setSelectedLocationChannel)
        messageManager.addSystemMessageToActiveTimeline(application.appStrings().get(reason))
    }

    /** Returns the text that says why the message was not sent, or null if it was. */
    private suspend fun publishGeohashMessage(
        content: String,
        channel: GeohashChannel,
        myPeerID: String,
        nickname: String?
    ): Int? {
        val locations = locationChannelManager ?: return R.string.media_not_sent
        // Checked last: a channel left in between must not pass for one that was picked by hand.
        val isLiveDerived = locations.isSelectedChannelLiveDerived(channel)
        val liveLocationToken = locations.liveLocationTokenForSelectedChannel(channel)
        if (isLiveDerived && liveLocationToken == null ||
            !locations.canUseSelectedLocationChannel(channel)
        ) {
            Log.w(TAG, "Blocked message to a stale live-location channel")
            return R.string.geohash_not_sent_location
        }

        val tempId = "temp_${System.currentTimeMillis()}_${kotlin.random.Random.nextInt(1000)}"
        var isPublished = false
        try {
            val pow = PoWPreferenceManager.getCurrentSettings()
            val localMsg = BitchatMessage(
                id = tempId,
                sender = nickname ?: myPeerID,
                content = content,
                timestamp = Date(),
                isRelay = false,
                senderPeerID = "geohash:${channel.geohash}",
                channel = "#${channel.geohash}",
                powDifficulty = if (pow.enabled) pow.difficulty else null,
                author = MessageAuthor.Me
            )
            messageManager.addChannelMessage("geo:${channel.geohash}", localMsg)
            val identity = NostrIdentityBridge.deriveIdentity(
                forGeohash = channel.geohash,
                context = application
            )
            val teleported = locations.teleported.value
            val event = NostrProtocol.createEphemeralGeohashEvent(
                content,
                channel.geohash,
                identity,
                nickname,
                teleported
            )
            messageManager.setChannelMessageWireID("geo:${channel.geohash}", tempId, event.id)
            // The location can also go while the event is made, which proof of work makes slow.
            isPublished = nostrRelayManager.sendEventToGeohash(
                event,
                channel.geohash,
                includeDefaults = false,
                nRelays = 5,
                liveLocationToken = liveLocationToken
            )
            if (!isPublished) {
                val isLocationGone =
                    liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)
                return if (isLocationGone) R.string.geohash_not_sent_location else R.string.media_not_sent
            }
            // If no relay is currently connected, hand the locally signed event to a nearby
            // mesh gateway peer (still kept in NostrRelayManager's queue; relays dedup by ID).
            if (liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                com.bitchat.android.bridge.BridgeRuntime.tryGetInstance()
                    ?.uplinkGeohashViaMesh(event, channel.geohash, liveLocationToken)
            }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send geohash message: ${e.message}")
            return if (isPublished) null else R.string.media_not_sent
        } finally {
            if (!isPublished) messageManager.removeMessageById(tempId)
        }
    }

    fun beginGeohashSampling(
        liveLocationGeohashes: Collection<String>,
        userSelectedGeohashes: Collection<String>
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
            liveLocationEnabled = LiveLocationPrivacyGate.isEnabled
        )

        val toRemove = currentSet - newSet
        val toAdd = newSet - currentSet
        val toPromoteToUserSelection = currentSet
            .intersect(requestedUserSamplingGeohashes)
            .intersect(liveSamplingSubscriptionGeohashes)

        if (toAdd.isEmpty() && toRemove.isEmpty() && toPromoteToUserSelection.isEmpty()) return

        Log.d(TAG, "🌍 Updating sampling: +${toAdd.size} new, -${toRemove.size} removed")

        toRemove.forEach { geohash ->
            unsubscribeSampling(geohash)
            activeSamplingGeohashes.remove(geohash)
        }

        toPromoteToUserSelection.forEach { geohash ->
            unsubscribeSampling(geohash)
            if (isAppInForeground()) performSubscribeSampling(geohash)
        }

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
        val normalizedPubkey = pubkeyHex.lowercase()
        val convKey = "nostr_${normalizedPubkey.take(16)}"
        repo.putNostrKeyMapping(convKey, normalizedPubkey)
        val current = state.selectedLocationChannel.value
        val gh = (current as? ChannelID.Location)?.channel?.geohash
        if (!gh.isNullOrEmpty()) {
            repo.setConversationGeohash(convKey, gh)
        }
        GeohashConversationRegistry.set(convKey, gh, normalizedPubkey)
        onStartPrivateChat(convKey)
        Log.d(TAG, "🗨️ Started geohash DM")
    }

    fun startGeohashDMByNickname(nickname: String, onStartPrivateChat: (String) -> Unit) {
        val pubkey = repo.findPubkeyByNickname(nickname)
        if (pubkey != null) {
            startGeohashDM(pubkey, onStartPrivateChat)
        } else {
            Log.w(TAG, "Cannot start geohash DM: nickname '$nickname' not found in repo")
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

    /** Hides everything this Nostr key posts, here and later, without a notice in any chat. */
    fun blockPubkey(pubkeyHex: String) {
        val pubkey = pubkeyHex.trim().lowercase()
        if (pubkey.isEmpty()) return
        dataManager.addGeohashBlockedUser(pubkey)
        val nostrAlias = "nostr_${pubkey.take(16)}"
        val blockedScopes = buildSet {
            add(pubkey)
            add(nostrAlias)
            runCatching {
                com.bitchat.android.services.MessageRouter.tryGetInstance()?.let { router ->
                    addAll(router.cancelOutboxForBlock(pubkey))
                    addAll(router.cancelOutboxForBlock(nostrAlias))
                }
            }
        }
        runCatching {
            com.bitchat.android.features.media.remote.RemoteMediaService
                .tryGetInstance()?.cancelUploadsForPeerScopes(blockedScopes)
        }
        messageManager.removeGeohashMessagesFromSender(pubkey)
        messageManager.removeBridgedMessagesFromSender(pubkey)
        com.bitchat.android.bridge.BridgeRuntime.tryGetInstance()?.onSenderBlocked(pubkey)
        refreshPeople()
    }

    fun unblockPubkey(pubkeyHex: String) {
        val pubkey = pubkeyHex.trim().lowercase()
        if (pubkey.isEmpty()) return
        dataManager.removeGeohashBlockedUser(pubkey)
        refreshPeople()
    }

    /** People lists and counts leave blocked keys out, so they change with every block. */
    private fun refreshPeople() {
        repo.refreshGeohashPeople()
        repo.updateReactiveParticipantCounts()
    }

    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) {
        val selected = state.selectedLocationChannel.value as? com.bitchat.android.geohash.ChannelID.Location
        val geohash = selected?.channel?.geohash
        val pubkey = pubkeyHex?.takeIf { it.isNotBlank() }?.lowercase()
            ?: geohash?.let { repo.findPubkeyForGeohashBlock(it, targetNickname) }
        val feedback = if (pubkey != null) {
            blockPubkey(pubkey)
            application.appStrings().get(R.string.cmd_blocked, targetNickname)
        } else {
            application.appStrings().get(R.string.group_user_not_found, targetNickname)
        }
        val message = com.bitchat.android.model.BitchatMessage.appNotice(feedback)
        if (geohash != null) messageManager.addChannelMessage("geo:$geohash", message)
        else messageManager.addMessage(message)
    }

    fun selectLocationChannel(channel: ChannelID) {
        if (channel is ChannelID.Location && state.getCurrentChannelValue() != null) {
            channelManager.switchToChannel(null)
        }
        locationChannelManager?.select(channel)
            ?: Log.w(TAG, "Cannot select location channel - not initialized")
    }

    fun ensureGeohashDMSubscriptionForConversation(conversationKey: String) {
        val geohash = repo.getConversationGeohash(conversationKey)
            ?: NostrBackgroundRuntime.conversationGeohash(conversationKey)
            ?: return
        NostrBackgroundRuntime.ensureConversationDm(geohash)
    }

    fun displayNameForNostrPubkeyUI(pubkeyHex: String): String {
        val foregroundName = repo.displayNameForNostrPubkeyUI(pubkeyHex)
        return foregroundName.takeUnless { it == "anon" }
            ?: NostrBackgroundRuntime.displayNameForNostrPubkey(pubkeyHex)
            ?: foregroundName
    }

    fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String {
        val foregroundName = repo.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
        return foregroundName.takeUnless { it == "anon" }
            ?: NostrBackgroundRuntime.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
            ?: foregroundName
    }

    fun conversationGeohash(conversationKey: String): String? =
        repo.getConversationGeohash(conversationKey)
            ?: NostrBackgroundRuntime.conversationGeohash(conversationKey)

    fun peerIdentityForNostrPubkey(pubkeyHex: String): PeerIdentity =
        PeerIdentity.nostr(pubkeyHex)

    private fun switchLocationChannel(channel: ChannelID?) {
        geoTimer?.cancel()
        geoTimer = null
        currentGeohashPresenceSubId?.let {
            subscriptionManager.unsubscribe(it)
            currentGeohashPresenceSubId = null
        }

        when (channel) {
            is ChannelID.Mesh -> {
                Log.d(TAG, "📡 Switched to mesh channel")
                activeChannelGeohash = null
                repo.setCurrentGeohash(null)
                notificationManager.setCurrentGeohash(null)
                notificationManager.clearMeshMentionNotifications()
                repo.refreshGeohashPeople()
            }
            is ChannelID.Location -> {
                if (locationChannelManager?.canUseSelectedLocationChannel(channel.channel) != true) {
                    Log.w(TAG, "Ignoring a stale live-location channel selection")
                    switchLocationChannel(ChannelID.Mesh)
                    return
                }
                // Step out of any classic mesh #channel without resetting LocationChannelManager
                // back to ChannelID.Mesh (the user just selected a geohash location channel).
                if (state.getCurrentChannelValue() != null) {
                    channelManager.switchToChannel(null, switchToMeshLocation = false)
                }
                Log.d(TAG, "📍 Switching to geohash channel")
                activeChannelGeohash = channel.channel.geohash
                repo.setCurrentGeohash(channel.channel.geohash)
                repo.refreshGeohashPeople()
                notificationManager.setCurrentGeohash(channel.channel.geohash)
                notificationManager.clearNotificationsForGeohash(channel.channel.geohash)
                try {
                    messageManager.clearChannelUnreadCount("geo:${channel.channel.geohash}")
                } catch (_: Exception) { }

                val targetGeohash = channel.channel.geohash
                val teleported = locationChannelManager?.teleported?.value ?: state.isTeleported.value
                val cachedIdentity = NostrIdentityBridge.getCachedIdentity(targetGeohash)
                if (cachedIdentity != null) {
                    if (teleported) repo.markTeleported(cachedIdentity.publicKeyHex)
                } else {
                    scope.launch(Dispatchers.IO) {
                        try {
                            val identity = NostrIdentityBridge.deriveIdentity(targetGeohash, application)
                            if (teleported && activeChannelGeohash == targetGeohash) {
                                repo.markTeleported(identity.publicKeyHex)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed identity setup: ${e.message}")
                        }
                    }
                }

                startGeoParticipantsTimer()
                val liveLocationToken = locationChannelManager
                    ?.liveLocationTokenForSelectedChannel(channel.channel)

                if (isAppInForeground()) {
                    subscribeChannelPresence(channel.channel.geohash, liveLocationToken)
                }
            }
            null -> {
                Log.d(TAG, "📡 No channel selected")
                repo.setCurrentGeohash(null)
                notificationManager.setCurrentGeohash(null)
                repo.refreshGeohashPeople()
            }
        }
    }

    private fun subscribeChannelPresence(geohash: String, liveLocationToken: Long?) {
        val subId = "geohash-presence-${UUID.randomUUID()}"
        currentGeohashPresenceSubId = subId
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
        participantUpdatesJob.cancel()
        subscriptionManager.unsubscribeAllOwned()
        geoTimer?.cancel()
        geoTimer = null
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        }
        LiveLocationPrivacyGate.removeRevocationListener(liveLocationRevocationListener)
    }

    override fun onStart(owner: LifecycleOwner) {
        Log.d(TAG, "🌍 App foregrounded: resuming Nostr streaming")
        locationChannelManager?.syncPermissionState()

        val selected = locationChannelManager?.selectedChannel?.value
        val selectedLocation = selected as? ChannelID.Location
        if (selectedLocation != null &&
            selectedLocation.channel.geohash == activeChannelGeohash &&
            locationChannelManager?.canUseSelectedLocationChannel(selectedLocation.channel) == true
        ) {
            subscribeChannelPresence(
                selectedLocation.channel.geohash,
                locationChannelManager?.liveLocationTokenForSelectedChannel(selectedLocation.channel)
            )
        }
        activeSamplingGeohashes.forEach { performSubscribeSampling(it) }
        if (repo.getCurrentGeohash() != null && geoTimer?.isActive != true) {
            startGeoParticipantsTimer()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        Log.d(TAG, "🌍 App backgrounded: pausing geohash presence firehose (keeping message + DM subscriptions)")
        currentGeohashPresenceSubId?.let {
            subscriptionManager.unsubscribe(it)
            currentGeohashPresenceSubId = null
        }
        activeSamplingGeohashes.forEach(::unsubscribeSampling)
        geoTimer?.cancel()
        geoTimer = null
    }

    private fun performSubscribeSampling(geohash: String) {
        val subscriptionId = samplingSubscriptionIds.getOrPut(geohash) {
            "sampling-${UUID.randomUUID()}"
        }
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
            val token = LiveLocationPrivacyGate.captureToken() ?: return
            LiveLocationPrivacyGate.runIfAllowed(token) {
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
