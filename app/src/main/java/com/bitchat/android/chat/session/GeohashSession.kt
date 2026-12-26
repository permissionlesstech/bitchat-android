package com.bitchat.android.chat.session

import com.bitchat.android.R
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.language.appStrings
import android.app.Application
import androidx.annotation.StringRes
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.geohash.GeohashMessageHandler
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedDraftStore
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.nostr.relay.NostrSubscriptionManager
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.chat.GeoPerson
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.model.PeerIdentity
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
    private val routerAccess: MessageRouterAccess,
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
    private var uiSubscriptionsShutdown = false

    private val sampling = GeohashSampling(
        subscriptionManager = subscriptionManager,
        geohashMessageHandler = geohashMessageHandler,
        locationChannelManager = { locationChannelManager },
        isAppInForeground = ::isAppInForeground
    )
    private val messagePublisher = GeohashMessagePublisher(
        application = application,
        messageManager = messageManager,
        nostrRelayManager = nostrRelayManager,
        locationChannelManager = { locationChannelManager }
    )

    private var activeChannelGeohash: String? = null
    private val runningSends = CopyOnWriteArraySet<Job>()

    val geohashPeople: StateFlow<List<GeoPerson>> = state.geohashPeople
    val geohashParticipantCounts: StateFlow<Map<String, Int>> = state.geohashParticipantCounts
    val selectedLocationChannel: StateFlow<ChannelID?> = state.selectedLocationChannel

    init {
        LiveLocationPrivacyGate.addRevocationListener(sampling.liveLocationRevocationListener)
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
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()
        runCatching { com.bitchat.android.nostr.dm.NostrPeerInteropStore.shared.resetForPanic() }
        runCatching { com.bitchat.android.nostr.dm.DmRelayListPublisher.getInstance(application).clear() }
        runCatching { com.bitchat.android.nostr.dm.DmRelayListResolver.getInstance(application).clear() }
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
            val refusal = messagePublisher.publish(content, channel, myPeerID, nickname)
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

    fun beginGeohashSampling(
        liveLocationGeohashes: Collection<String>,
        userSelectedGeohashes: Collection<String>
    ) = sampling.begin(liveLocationGeohashes, userSelectedGeohashes)

    fun endGeohashSampling() = sampling.end()

    fun geohashParticipantCount(geohash: String): Int = repo.geohashParticipantCount(geohash)
    fun isPersonTeleported(pubkeyHex: String): Boolean = repo.isPersonTeleported(pubkeyHex)

    fun startGeohashDM(pubkeyHex: String, onStartPrivateChat: (String) -> Unit) {
        val convKey = "nostr_${pubkeyHex.take(16)}"
        repo.putNostrKeyMapping(convKey, pubkeyHex)
        val current = state.selectedLocationChannel.value
        val gh = (current as? ChannelID.Location)?.channel?.geohash
        if (!gh.isNullOrEmpty()) {
            repo.setConversationGeohash(convKey, gh)
            GeohashConversationRegistry.set(convKey, gh)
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
        runCatching {
            routerAccess.current?.let { router ->
                router.cancelOutboxFor(pubkey)
                router.cancelOutboxFor("nostr_${pubkey.take(16)}")
            }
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
        LiveLocationPrivacyGate.removeRevocationListener(sampling.liveLocationRevocationListener)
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
        sampling.resume()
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
        sampling.pause()
        geoTimer?.cancel()
        geoTimer = null
    }

    private fun isAppInForeground(): Boolean {
        return ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
}
