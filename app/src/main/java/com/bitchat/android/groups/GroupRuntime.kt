package com.bitchat.android.groups

import android.content.Context
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.createLocationProvider
import com.bitchat.android.miniapps.MiniAppCoordinator
import com.bitchat.android.miniapps.MiniApps
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.ContactIdentityResolver
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
        sendToGroup = { id, frame, onlyTo, live -> coordinator.sendAppFrame(id, frame, onlyTo, live) },
        groupOf = ::currentGroup,
        scope = scope,
        post = ::post
    )

    override fun onStarted() {
        environment.miniAppFrames = miniApps::onFrame
        environment.onConversationDeleted = miniApps::forgetConversation
        miniApps.start()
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

    override fun onWipe() = miniApps.wipe()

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
        override fun onFavoriteChanged(noiseKeyHex: String) = post { coordinator.flush() }
        override fun onAllCleared() = Unit
    }

    private fun watchRelays() {
        val relays = NostrRelayManager.getInstance(context)
        scope.launch {
            relays.relays
                .map(relays::isDirectMessageRelayConnected)
                .distinctUntilChanged()
                .collect { isConnected ->
                    if (isSuspended) return@collect
                    if (isConnected) {
                        coordinator.flush()
                        miniApps.onRelaysConnected()
                    } else {
                        coordinator.onRelaysDisconnected()
                    }
                }
        }
    }

    companion object {
        @Volatile
        private var instance: GroupRuntime? = null

        fun tryGetInstance(): GroupRuntime? = instance

        fun getInstance(context: Context): GroupRuntime = instance ?: synchronized(this) {
            instance ?: GroupRuntime(context.applicationContext).also { instance = it }
        }
    }
}
