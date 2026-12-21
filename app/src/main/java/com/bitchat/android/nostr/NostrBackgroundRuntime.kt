package com.bitchat.android.nostr

import android.app.Application
import android.util.Log
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashNostrPrivacyPolicy
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.mesh.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.random.asKotlinRandom

/**
 * Process-owned Nostr connectivity and low-volume background subscriptions.
 *
 * Stable subscriptions dispatch directly to a process-owned event processor. The UI hydrates from
 * the process state store, so relay events remain useful without retaining a cleared ViewModel.
 */
object NostrBackgroundRuntime {
    private const val TAG = "NostrBackground"
    private const val ACCOUNT_DM_SUBSCRIBE_INITIAL_RETRY_MS = 5_000L
    private const val ACCOUNT_DM_SUBSCRIBE_MAX_RETRY_MS = 60_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val random = SecureRandom().asKotlinRandom()
    private val lock = Any()

    internal val participants = GeohashParticipantStore()

    @Volatile private var initialized = false
    @Volatile private var accountDmSubscribedPubkey: String? = null
    private var accountDmSubscribeRetryJob: Job? = null
    @Volatile private var activeGeohash: String? = null
    @Volatile private var activeGeohashLiveToken: Long? = null
    @Volatile private var conversationGeohash: String? = null
    private var activeGeohashMessageSubId: String? = null
    @Volatile private var activeGeohashDmSubId: String? = null
    @Volatile private var conversationDmSubId: String? = null
    /** Stealth Mode hook (PRV-1): return `false` to suppress publishing kind-10050 DM relay lists. */
    @Volatile internal var allowDmRelayListPublish: () -> Boolean = { true }
    private lateinit var application: Application
    private lateinit var subscriptions: NostrSubscriptionManager
    private lateinit var locationChannels: LocationChannelManager
    private lateinit var eventProcessor: NostrBackgroundEventProcessor
    private val dmRelayListRetry = DmRelayListRetry(scope, attempt = { publishDmRelayListIfConnected() })
    private val geohashEventListeners = CopyOnWriteArraySet<(NostrEvent, String, Long?) -> Unit>()

    fun addGeohashEventListener(listener: (NostrEvent, String, Long?) -> Unit) {
        geohashEventListeners.add(listener)
    }

    fun removeGeohashEventListener(listener: (NostrEvent, String, Long?) -> Unit) {
        geohashEventListeners.remove(listener)
    }

    fun initialize(app: Application) {
        synchronized(lock) {
            if (initialized) return
            application = app
            locationChannels = LocationChannelManager.getInstance(app)
            eventProcessor = NostrBackgroundEventProcessor(app, scope)
            subscriptions = NostrSubscriptionManager(
                app,
                owner = NostrRelayManager.OWNER_BACKGROUND
            )
            // Publish readiness only after every process-owned dependency is available.
            initialized = true
        }

        subscriptions.connect()
        observeDirectMessageRelayConnectivity()
        observeSelectedChannel()
        startPresenceScheduler()
        ensureAccountDmSubscribed()
    }

    fun resetSubscriptions() {
        if (!initialized) return
        // A retry for the previous identity's list must not outlive it.
        dmRelayListRetry.cancel()
        synchronized(lock) {
            accountDmSubscribedPubkey = null
            accountDmSubscribeRetryJob?.cancel()
            accountDmSubscribeRetryJob = null
            activeGeohashMessageSubId = null
            activeGeohashDmSubId = null
            conversationGeohash = null
            conversationDmSubId = null
        }
        subscriptions.unsubscribeAllOwned()
        scope.launch {
            // Let CLOSE frames be queued before opening replacement subscriptions.
            delay(100)
            if (!initialized) return@launch
            ensureAccountDmSubscribed()
            var targetGeohash: String? = null
            var targetToken: Long? = null
            var msgSubId: String? = null
            var dmSubId: String? = null
            synchronized(lock) {
                val geohash = activeGeohash
                if (initialized && geohash != null && activeGeohashMessageSubId == null && activeGeohashDmSubId == null) {
                    targetGeohash = geohash
                    targetToken = activeGeohashLiveToken
                    msgSubId = "geohash-${UUID.randomUUID()}"
                    dmSubId = "geo-dm-${UUID.randomUUID()}"
                    activeGeohashMessageSubId = msgSubId
                    activeGeohashDmSubId = dmSubId
                }
            }
            val geohash = targetGeohash
            val nextMsgSubId = msgSubId
            val nextDmSubId = dmSubId
            if (geohash != null && nextMsgSubId != null && nextDmSubId != null) {
                subscribeSelectedGeohash(geohash, targetToken, nextMsgSubId, nextDmSubId)
            }
        }
    }

    /**
     * Permanently silences all background Nostr subscriptions, retry timers, and presence
     * heartbeats during panic teardown without scheduling a re-subscribe.
     */
    fun stopForPanic() {
        synchronized(lock) {
            if (!initialized) return
            initialized = false
            accountDmSubscribedPubkey = null
            accountDmSubscribeRetryJob?.cancel()
            accountDmSubscribeRetryJob = null
            activeGeohash = null
            activeGeohashLiveToken = null
            activeGeohashMessageSubId = null
            activeGeohashDmSubId = null
            conversationGeohash = null
            conversationDmSubId = null
        }
        dmRelayListRetry.cancel()
        scope.coroutineContext.cancelChildren()
        runCatching { subscriptions.unsubscribeAllOwned() }
    }

    fun ensureConversationDm(geohash: String) {
        if (!initialized) return
        val selectedLiveToken = activeGeohashLiveToken
        val selectedChannelSubscriptionIsUsable =
            geohash == activeGeohash &&
                (selectedLiveToken == null ||
                    LiveLocationPrivacyGate.accepts(selectedLiveToken))
        if (selectedChannelSubscriptionIsUsable) return
        val (previousSubId, nextSubId) = synchronized(lock) {
            if (!initialized || geohash == conversationGeohash) return
            val oldSubId = conversationDmSubId
            val newSubId = "geo-dm-conversation-${UUID.randomUUID()}"
            conversationGeohash = geohash
            conversationDmSubId = newSubId
            oldSubId to newSubId
        }
        previousSubId?.let { subscriptions.unsubscribe(it) }
        subscribeGeohashDm(
            geohash = geohash,
            subscriptionId = nextSubId,
            liveLocationToken = null,
            isStillCurrent = { initialized && conversationDmSubId == nextSubId }
        )
    }

    private fun ensureAccountDmSubscribed(fromRetry: Boolean = false) {
        if (!initialized) return
        val identity = runCatching {
            NostrIdentityBridge.getCurrentNostrIdentity(application)
        }.onFailure {
            Log.w(TAG, "Account Nostr identity unavailable during subscribe; scheduling retry")
        }.getOrNull()
        if (identity == null) {
            if (!fromRetry) scheduleAccountDmSubscribeRetry()
            return
        }
        val shouldSubscribe = synchronized(lock) {
            if (!initialized || accountDmSubscribedPubkey == identity.publicKeyHex) {
                false
            } else {
                accountDmSubscribedPubkey = identity.publicKeyHex
                if (!fromRetry) {
                    accountDmSubscribeRetryJob?.cancel()
                }
                accountDmSubscribeRetryJob = null
                true
            }
        }
        if (shouldSubscribe) {
            try {
                subscriptions.subscribeGiftWraps(
                    pubkey = identity.publicKeyHex,
                    sinceMs = NostrTimestampPolicy.giftWrapSinceMillis(),
                    id = "chat-messages",
                    handler = { event ->
                        eventProcessor.onAccountDm(event, identity)
                    }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to subscribe account DM gift wraps; scheduling retry: ${e.message}")
                synchronized(lock) {
                    if (accountDmSubscribedPubkey == identity.publicKeyHex) {
                        accountDmSubscribedPubkey = null
                    }
                }
                if (!fromRetry) scheduleAccountDmSubscribeRetry()
                return
            }
        }
        publishDmRelayListIfConnected()
    }

    private fun scheduleAccountDmSubscribeRetry() {
        synchronized(lock) {
            if (!initialized || accountDmSubscribedPubkey != null || accountDmSubscribeRetryJob?.isActive == true) {
                return
            }
            accountDmSubscribeRetryJob = scope.launch {
                var backoffMs = ACCOUNT_DM_SUBSCRIBE_INITIAL_RETRY_MS
                try {
                    while (initialized && accountDmSubscribedPubkey == null) {
                        delay(backoffMs)
                        if (!initialized || accountDmSubscribedPubkey != null) break
                        ensureAccountDmSubscribed(fromRetry = true)
                        backoffMs = (backoffMs * 2).coerceAtMost(ACCOUNT_DM_SUBSCRIBE_MAX_RETRY_MS)
                    }
                } finally {
                    synchronized(lock) {
                        if (accountDmSubscribeRetryJob === coroutineContext[Job]) {
                            accountDmSubscribeRetryJob = null
                        }
                    }
                }
            }
        }
    }

    private fun observeDirectMessageRelayConnectivity() {
        val relayManager = NostrRelayManager.getInstance(application)
        val defaultRelays = NostrRelayManager.defaultRelays().toSet()
        scope.launch {
            // Every newly connected default relay is another chance to ensure the account DM
            // subscription is active (self-healing if identity storage wasn't ready at startup)
            // and publish our DM relay list.
            relayManager.relays
                .map { relays -> relays.filter { it.isConnected && it.url in defaultRelays }.map { it.url }.toSet() }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected.isNotEmpty()) {
                        ensureAccountDmSubscribed()
                    }
                }
        }
    }

    private fun publishDmRelayListIfConnected() {
        if (!initialized) return
        val relayManager = NostrRelayManager.getInstance(application)
        if (!relayManager.isDirectMessageRelayConnected) return
        val identity = NostrIdentityBridge.getCurrentNostrIdentity(application) ?: return
        val publisher = DmRelayListPublisher.getInstance(application)
        publisher.publishIfChanged(
            identity = identity,
            relays = NostrRelayManager.defaultRelays(),
            allowPublish = allowDmRelayListPublish,
            send = { event, onAccepted ->
                relayManager.sendEventConfirmed(event, onResult = onAccepted)
            },
            isStillCurrent = {
                NostrIdentityBridge.getCurrentNostrIdentity(application)
                    ?.publicKeyHex
                    ?.equals(identity.publicKeyHex, ignoreCase = true) == true
            },
            onAttemptFinished = dmRelayListRetry::onResult
        )
    }

    private fun observeSelectedChannel() {
        scope.launch {
            locationChannels.selectedChannel.collectLatest { channel ->
                val locationChannel = channel as? ChannelID.Location
                val next = locationChannel?.channel?.geohash
                val nextToken = locationChannel?.let {
                    locationChannels.liveLocationTokenForSelectedChannel(it.channel)
                }
                val oldSubIds = mutableListOf<String>()
                var msgSubId: String? = null
                var dmSubId: String? = null
                val shouldUpdate = synchronized(lock) {
                    val previous = activeGeohash
                    if (previous == next && activeGeohashLiveToken == nextToken) {
                        false
                    } else {
                        activeGeohashMessageSubId?.let(oldSubIds::add)
                        activeGeohashDmSubId?.let(oldSubIds::add)
                        activeGeohashMessageSubId = null
                        activeGeohashDmSubId = null
                        activeGeohash = next
                        activeGeohashLiveToken = nextToken
                        if (conversationGeohash == next) {
                            conversationDmSubId?.let(oldSubIds::add)
                            conversationDmSubId = null
                            conversationGeohash = null
                        }
                        if (next != null) {
                            val isLiveDerived =
                                locationChannels.isSelectedChannelLiveDerived(locationChannel.channel)
                            if (!isLiveDerived || nextToken != null) {
                                msgSubId = "geohash-${UUID.randomUUID()}"
                                dmSubId = "geo-dm-${UUID.randomUUID()}"
                                activeGeohashMessageSubId = msgSubId
                                activeGeohashDmSubId = dmSubId
                            }
                        }
                        true
                    }
                }
                if (!shouldUpdate) return@collectLatest

                oldSubIds.forEach { subscriptions.unsubscribe(it) }
                val nextMsgSubId = msgSubId
                val nextDmSubId = dmSubId
                if (next != null && nextMsgSubId != null && nextDmSubId != null) {
                    subscribeSelectedGeohash(next, nextToken, nextMsgSubId, nextDmSubId)
                }
            }
        }
    }

    private fun subscribeSelectedGeohash(
        geohash: String,
        liveLocationToken: Long?,
        messageSubId: String,
        dmSubId: String
    ) {
        subscriptions.subscribeGeohashMessages(
            geohash = geohash,
            sinceMs = System.currentTimeMillis() - 3_600_000L,
            limit = 200,
            id = messageSubId,
            handler = { event ->
                eventProcessor.onGeohashMessage(event, geohash)
                geohashEventListeners.forEach { listener ->
                    runCatching { listener(event, geohash, liveLocationToken) }
                }
            },
            liveLocationToken = liveLocationToken
        )
        subscribeGeohashDm(
            geohash = geohash,
            subscriptionId = dmSubId,
            liveLocationToken = liveLocationToken,
            isStillCurrent = { initialized && activeGeohashDmSubId == dmSubId }
        )
    }

    private fun subscribeGeohashDm(
        geohash: String,
        subscriptionId: String,
        liveLocationToken: Long?,
        isStillCurrent: () -> Boolean
    ) {
        scope.launch {
            val subscribe = {
                if (isStillCurrent()) {
                    val identity = NostrIdentityBridge.deriveIdentity(geohash, application)
                    if (isStillCurrent()) {
                        subscriptions.subscribeGiftWraps(
                            pubkey = identity.publicKeyHex,
                            sinceMs = NostrTimestampPolicy.giftWrapSinceMillis(),
                            id = subscriptionId,
                            handler = { event ->
                                eventProcessor.onGeohashDm(event, geohash, identity)
                            },
                            liveLocationToken = liveLocationToken
                        )
                        GeohashAliasRegistry.put(
                            "nostr_${identity.publicKeyHex.take(16)}",
                            identity.publicKeyHex
                        )
                    }
                }
            }

            if (liveLocationToken == null) {
                subscribe()
            } else {
                LiveLocationPrivacyGate.runIfAllowed(liveLocationToken, subscribe)
            }
        }
    }

    private fun startPresenceScheduler() {
        val powerManager = PowerManager.getInstance(application)
        scope.launch {
            val nostrSchedule = powerManager.profile
                .map { it.nostr }
                .distinctUntilChanged()
            combine(
                locationChannels.availableChannels,
                LiveLocationPrivacyGate.enabled,
                nostrSchedule
            ) { channels, liveLocationEnabled, schedule ->
                val targets = GeohashNostrPrivacyPolicy.livePresenceTargets(
                    availableChannels = channels,
                    liveLocationEnabled = liveLocationEnabled
                )
                targets to schedule
            }.collectLatest { (targets, schedule) ->
                if (targets.isEmpty()) return@collectLatest
                while (true) {
                    val waitMs = if (schedule.presenceHeartbeatMaxMs > schedule.presenceHeartbeatMinMs) {
                        random.nextLong(
                            schedule.presenceHeartbeatMinMs,
                            schedule.presenceHeartbeatMaxMs + 1
                        )
                    } else {
                        schedule.presenceHeartbeatMinMs
                    }
                    delay(waitMs)

                    // Send every target in one wake window; do not spread the batch over seconds.
                    targets.forEach { geohash ->
                        try {
                            val token = LiveLocationPrivacyGate.captureToken()
                                ?: return@forEach
                            if (geohash !in GeohashNostrPrivacyPolicy.livePresenceTargets(
                                    availableChannels = locationChannels.availableChannels.value,
                                    liveLocationEnabled = true
                                )
                            ) return@forEach

                            var identity: NostrIdentity? = null
                            LiveLocationPrivacyGate.runIfAllowed(token) {
                                identity = NostrIdentityBridge.deriveIdentity(geohash, application)
                            }
                            val preparedIdentity = identity ?: return@forEach
                            if (!LiveLocationPrivacyGate.accepts(token)) return@forEach
                            val event = NostrProtocol.createGeohashPresenceEvent(
                                geohash,
                                preparedIdentity
                            )
                            LiveLocationPrivacyGate.runIfAllowed(token) {
                                NostrRelayManager.getInstance(application).sendEventToGeohash(
                                    event = event,
                                    geohash = geohash,
                                    includeDefaults = false,
                                    nRelays = 5,
                                    liveLocationToken = token,
                                    queueWhenOffline = false
                                )
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Presence heartbeat failed for $geohash: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    fun conversationGeohash(conversationKey: String): String? =
        if (initialized) eventProcessor.conversationGeohash(conversationKey)
        else GeohashConversationRegistry.get(conversationKey)

    fun displayNameForNostrPubkey(pubkeyHex: String): String? =
        if (initialized) eventProcessor.displayNameForNostrPubkey(pubkeyHex) else null

    fun displayNameForGeohashConversation(
        pubkeyHex: String,
        sourceGeohash: String
    ): String? = if (initialized) {
        eventProcessor.displayNameForGeohashConversation(pubkeyHex, sourceGeohash)
    } else {
        null
    }

    /**
     * Injects a verified geohash event received via an Internet Gateway carrier (`0x28`) into the
     * exact same inbound pipeline as relay-received events (blocking, dedup, participant tracking).
     */
    fun injectGatewayGeohashEvent(event: NostrEvent, geohash: String) {
        if (!initialized) return
        eventProcessor.onGeohashMessage(event, geohash)
    }
}
