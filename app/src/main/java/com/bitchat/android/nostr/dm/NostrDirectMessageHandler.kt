package com.bitchat.android.nostr.dm

import android.app.Application
import android.util.Log
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.language.AppStrings
import com.bitchat.android.language.appStrings
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.protocol.NostrTimestampPolicy
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.notifications.NotificationFocusState
import java.util.Date
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Receives gift wraps for the account and geohash identities: drops duplicates, decrypts and
 * checks them, and passes each DM on to [AccountDmReceiver] or [GeohashDmReceiver].
 */
class NostrDirectMessageHandler(
    application: Application,
    state: ChatState,
    privateChatManager: PrivateChatManager,
    updateDeliveryStatus: (String, DeliveryStatus) -> Unit,
    private val scope: CoroutineScope,
    repo: GeohashRepository,
    private val dataManager: com.bitchat.android.services.DataManager,
    seenStoreProvider: () -> SeenMessageStore = {
        SeenMessageStore.getInstance(application)
    },
    onGroupMessage: (payload: ByteArray) -> Unit = {},
    onGroupState: (
        type: NoisePayloadType,
        payload: ByteArray,
        senderPubkeyHex: String
    ) -> Unit = { _, _, _ -> },
    contactNameProvider: (String) -> String? = { conversationID ->
        conversationID
            .takeIf(ContactDirectory::isContactConversationID)
            ?.let { ContactDirectory.resolve(it).displayName }
    },
    peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared,
    nostrTransportProvider: () -> NostrTransport = {
        NostrTransport.getInstance(application)
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    isAppInBackground: () -> Boolean = NotificationFocusState::isAppInBackground,
    myPeerIDProvider: () -> String = {
        MeshServiceHolder.unifiedMeshService?.myPeerID.orEmpty()
    },
    onNotifyPrivateMessage: (
        conversationID: String,
        senderNickname: String,
        message: BitchatMessage
    ) -> Unit = { _, _, _ -> },
    onNotifyFavorite: (
        conversationID: String,
        senderNickname: String,
        isMutual: Boolean
    ) -> Unit = { _, _, _ -> },
    private val decryptionDispatcher: CoroutineDispatcher? = null,
    strings: AppStrings = application.appStrings()
) {
    companion object {
        private const val TAG = "NostrDirectMessageHandler"
        private const val NOTIFICATION_WINDOW_SECONDS = 24L * 60L * 60L
    }

    private fun isRecentForNotification(timestamp: Date): Boolean {
        val ageSeconds = clockSeconds() - (timestamp.time / 1000L)
        return ageSeconds <= NOTIFICATION_WINDOW_SECONDS
    }

    private val seenStore = lazy(seenStoreProvider)
    private val senderNames = NostrDmSenderNames(contactNameProvider, repo)
    private val noisePayloads = NoisePayloadProcessor(
        application = application,
        state = state,
        dataManager = dataManager,
        privateChatManager = privateChatManager,
        updateDeliveryStatus = updateDeliveryStatus,
        seenStore = seenStore,
        nostrTransportProvider = nostrTransportProvider,
        isAppInBackground = isAppInBackground,
        myPeerIDProvider = myPeerIDProvider,
        isRecentForNotification = ::isRecentForNotification,
        onNotifyPrivateMessage = onNotifyPrivateMessage,
        onNotifyFavorite = onNotifyFavorite,
        peerInteropStore = peerInteropStore,
        strings = strings
    )
    private val accountMessages = AccountDmReceiver(
        state = state,
        privateChatManager = privateChatManager,
        repo = repo,
        dataManager = dataManager,
        peerInteropStore = peerInteropStore,
        senderNames = senderNames,
        noisePayloads = noisePayloads,
        seenStore = seenStore,
        onGroupMessage = onGroupMessage,
        onGroupState = onGroupState,
        myPeerIDProvider = myPeerIDProvider,
        isRecentForNotification = ::isRecentForNotification,
        onNotifyPrivateMessage = onNotifyPrivateMessage
    )
    private val geohashMessages = GeohashDmReceiver(repo, senderNames, noisePayloads)
    private val processingOrderMutex = Mutex()

    // Simple event deduplication matching NostrEventDeduplicator capacity.
    private val processedIds = ArrayDeque<String>()
    private val seen = HashSet<String>()
    private val max = com.bitchat.android.util.AppConstants.Nostr.DEFAULT_DEDUP_CAPACITY

    private fun dedupe(id: String): Boolean {
        if (seen.contains(id)) return true
        seen.add(id)
        processedIds.addLast(id)
        if (processedIds.size > max) {
            val old = processedIds.removeFirst()
            seen.remove(old)
        }
        return false
    }

    fun onGiftWrap(giftWrap: NostrEvent, geohash: String, identity: NostrIdentity) {
        scope.launch {
            try {
                // Do not consume dedupe budget for gift wraps not addressed to this identity.
                if (!NostrProtocol.isGiftWrapAddressed(giftWrap, identity.publicKeyHex)) {
                    return@launch
                }
                if (dedupe(giftWrap.id)) return@launch

                if (decryptionDispatcher != null) {
                    processingOrderMutex.withLock {
                        processGiftWrap(giftWrap, geohash, identity)
                    }
                } else {
                    processGiftWrap(giftWrap, geohash, identity)
                }
            } catch (e: Exception) {
                Log.e(TAG, "onGiftWrap error: ${e.message}")
            }
        }
    }

    private suspend fun processGiftWrap(giftWrap: NostrEvent, geohash: String, identity: NostrIdentity) {
        val nowSec = clockSeconds()
        if (!NostrTimestampPolicy.isAcceptableGiftWrapTimestamp(giftWrap.createdAt, nowSec)) {
            Log.v(TAG, "Ignoring gift wrap with implausible created_at")
            return
        }

        val decrypted = if (decryptionDispatcher != null) {
            withContext(decryptionDispatcher) {
                NostrProtocol.decryptPrivateMessageDetailed(giftWrap, identity)
            }
        } else {
            NostrProtocol.decryptPrivateMessageDetailed(giftWrap, identity)
        }
        if (decrypted == null) {
            Log.w(TAG, "Failed to decrypt Nostr message")
            return
        }

        if (!NostrTimestampPolicy.isPlausibleRumorTimestamp(decrypted.timestamp, nowSec)) {
            Log.w(TAG, "Dropping Nostr DM with implausible rumor timestamp")
            return
        }

        val content = decrypted.content
        val senderPubkey = decrypted.senderPubkey.lowercase()
        val rumorTimestamp = decrypted.timestamp

        // If sender is blocked for geohash contexts, drop any events from this pubkey.
        // Applies to both geohash DMs (geohash != "") and account DMs (geohash == "").
        if (dataManager.isGeohashUserBlocked(senderPubkey)) return

        val messageTimestamp = Date(rumorTimestamp * 1000L)

        // NIP-17 senders also wrap a copy to themselves. A copy from another client on
        // this account is our own outgoing message, never a DM from a peer.
        if (senderPubkey == identity.publicKeyHex.lowercase()) {
            if (geohash.isEmpty()) {
                accountMessages.handleAccountSelfCopy(decrypted, content, senderPubkey, messageTimestamp)
            }
            return
        }

        val convKey = "nostr_${senderPubkey.take(16)}"

        if (geohash.isEmpty()) {
            accountMessages.handleAccountDm(
                decrypted = decrypted,
                content = content,
                senderPubkey = senderPubkey,
                convKey = convKey,
                messageTimestamp = messageTimestamp,
                recipientIdentity = identity
            )
        } else {
            geohashMessages.handleGeohashDm(
                content = content,
                senderPubkey = senderPubkey,
                convKey = convKey,
                geohash = geohash,
                messageTimestamp = messageTimestamp,
                recipientIdentity = identity
            )
        }
    }
}
