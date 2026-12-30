package com.bitchat.android.nostr.dm

import android.content.Context
import android.util.Log
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.NostrRelayManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Nostr transport for offline private messages and receipts.
 *
 * Supports BitChat legacy `v2:` envelopes, BitChat NIP-44 v2 envelopes (`bitchat1:` inside
 * NIP-44 v2), and standard NIP-17 plaintext DMs (`standardNIP17Plaintext`) with kind-10050
 * recipient relay lookup and fan-out.
 */
class NostrTransport internal constructor(
    private val context: Context,
    // BLE short peer ID embedded in favorites (recipient-addressed) envelopes.
    // Geohash envelopes never carry it (see NostrEmbeddedBitChat).
    @Volatile
    var senderPeerID: String = "",
    private val peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared,
    private val accountIdentityProvider: () -> NostrIdentity? = {
        NostrIdentityBridge.getCurrentNostrIdentity(context)
    },
    geohashIdentityProvider: (String) -> NostrIdentity = { geohash ->
        NostrIdentityBridge.deriveIdentity(geohash, context)
    },
    dmRelayResolverProvider: () -> DmRelayListResolver = {
        DmRelayListResolver.getInstance(context)
    },
    accountEventSender: (NostrEvent, List<String>) -> Unit = { event, extraRelays ->
        NostrRelayManager.registerPendingGiftWrap(event.id)
        NostrRelayManager.getInstance(context).sendEventToDirectMessageRelays(
            event,
            extraRelays,
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS
        )
    },
    /** Sends an already-dispatched event to recipient inbox relays only (no default relays). */
    accountInboxEventSender: (NostrEvent, List<String>) -> Unit = { event, inboxRelays ->
        NostrRelayManager.getInstance(context).sendEventToInboxRelays(
            event,
            inboxRelays,
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS
        )
    },
    geohashEventSender: (NostrEvent) -> Unit = { event ->
        NostrRelayManager.registerPendingGiftWrap(event.id)
        NostrRelayManager.getInstance(context).sendEvent(
            event,
            relayUrls = NostrRelayManager.geohashDmRelays(),
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS
        )
    },
    nowSeconds: () -> Int = { (System.currentTimeMillis() / 1000).toInt() },
    dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(context: Context, senderPeerID: String = "") : this(
        context = context,
        senderPeerID = senderPeerID,
        peerInteropStore = NostrPeerInteropStore.shared
    )

    companion object {
        private const val TAG = "NostrTransport"

        @Volatile
        private var INSTANCE: NostrTransport? = null

        fun tryGetInstance(): NostrTransport? = INSTANCE

        fun getInstance(context: Context): NostrTransport {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: NostrTransport(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val panicGeneration = AtomicLong(0L)
    private val transportScope = CoroutineScope(dispatcher + SupervisorJob())
    private val recipients = NostrRecipientResolver(peerInteropStore)
    private val accountMessages = AccountDmDispatcher(
        context,
        peerInteropStore,
        dmRelayResolverProvider,
        accountEventSender,
        accountInboxEventSender,
        nowSeconds
    )
    private val readReceipts = ReadReceiptQueue(
        transportScope,
        panicGeneration,
        peerInteropStore,
        recipients,
        accountMessages,
        accountIdentityProvider,
        senderPeerID = { senderPeerID }
    )
    private val geohashMessages = GeohashDmSender(
        context,
        transportScope,
        geohashIdentityProvider,
        geohashEventSender
    )

    val myPeerID: String get() = senderPeerID

    fun sendPrivateMessage(
        content: String,
        to: String,
        recipientNickname: String,
        messageID: String
    ) {
        val generation = panicGeneration.get()
        transportScope.launch {
            try {
                if (panicGeneration.get() != generation) return@launch
                val recipientNostrPubkey = recipients.resolveNostrPublicKey(to)
                if (recipientNostrPubkey == null) {
                    Log.w(TAG, "No Nostr public key found for peerID: $to")
                    return@launch
                }

                val senderIdentity = accountIdentityProvider()
                if (senderIdentity == null) {
                    Log.e(TAG, "No Nostr identity available")
                    return@launch
                }

                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(recipientNostrPubkey)
                if (recipientHex == null) {
                    Log.e(TAG, "NostrTransport: recipient key is not a valid Nostr pubkey")
                    return@launch
                }

                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) {
                    if (panicGeneration.get() != generation) return@launch
                    accountMessages.sendStandardNip17Plaintext(content, recipientHex, senderIdentity)
                    return@launch
                }

                val recipientPeerIDForEmbed = try {
                    com.bitchat.android.favorites.FavoritesPersistenceService.shared
                        .findPeerIDForNostrPubkey(recipientNostrPubkey)
                } catch (_: Exception) {
                    null
                }
                val embedded = if (!recipientPeerIDForEmbed.isNullOrBlank()) {
                    NostrEmbeddedBitChat.encodePMForNostr(
                        content = content,
                        messageID = messageID,
                        recipientPeerID = recipientPeerIDForEmbed,
                        senderPeerID = senderPeerID
                    )
                } else {
                    Log.e(TAG, "NostrTransport: no peerID stored for recipient npub; cannot embed PM")
                    return@launch
                }

                if (embedded == null) {
                    Log.e(TAG, "NostrTransport: failed to embed PM packet")
                    return@launch
                }

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                accountMessages.dispatchAccountEvents(giftWraps, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send private message via Nostr: ${e.message}")
            }
        }
    }

    /**
     * Sends an account-identity DM directly to a 64-hex Nostr pubkey without requiring a local
     * Noise key or favorite record (e.g. replying to external Damus/Amethyst/Primal NIP-17 users).
     */
    fun sendAccountDirectMessage(
        content: String,
        recipientPubkeyHex: String,
        messageID: String
    ) {
        val generation = panicGeneration.get()
        transportScope.launch {
            try {
                if (panicGeneration.get() != generation) return@launch
                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(recipientPubkeyHex) ?: return@launch
                val senderIdentity = accountIdentityProvider()
                if (senderIdentity == null) {
                    Log.e(TAG, "No Nostr identity available for account DM")
                    return@launch
                }

                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) {
                    if (panicGeneration.get() != generation) return@launch
                    accountMessages.sendStandardNip17Plaintext(content, recipientHex, senderIdentity)
                    return@launch
                }

                val embedded = NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = content,
                    messageID = messageID
                )
                if (embedded == null) {
                    Log.e(TAG, "NostrTransport: failed to embed account DM packet")
                    return@launch
                }

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                accountMessages.dispatchAccountEvents(giftWraps, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send account DM via Nostr: ${e.message}")
            }
        }
    }

    fun sendReadReceipt(receipt: ReadReceipt, to: String) {
        readReceipts.enqueue(receipt, to)
    }

    fun sendFavoriteNotification(
        to: String,
        isFavorite: Boolean,
        customFavoritePayload: String? = null,
        recipientNpubHint: String? = null
    ) {
        transportScope.launch {
            try {
                val recipientNostrPubkey = recipients.resolveNostrPublicKey(to) ?: recipientNpubHint
                if (recipientNostrPubkey == null) {
                    Log.w(TAG, "No Nostr public key found for favorite notification to: $to")
                    return@launch
                }

                val senderIdentity = accountIdentityProvider()
                if (senderIdentity == null) {
                    Log.e(TAG, "No Nostr identity available for favorite notification")
                    return@launch
                }

                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(recipientNostrPubkey) ?: return@launch
                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) {
                    return@launch
                }

                // Android up to 2.2.0 drops messages as long as the signed one, and uses only LEGACY_V2.
                val content = customFavoritePayload ?: if (isFavorite && mode == NostrPeerWireMode.BITCHAT_NIP44_V2) {
                    com.bitchat.android.invite.FriendInviteSupport.buildMyFavoriteAcceptancePayload(
                        context = context,
                        meshService = com.bitchat.android.service.MeshServiceHolder.unifiedMeshService,
                        includeEd25519Binding = true
                    ) ?: FavoriteControlMessage.encode(true, senderIdentity.npub)
                } else {
                    FavoriteControlMessage.encode(isFavorite, senderIdentity.npub)
                }
                val effectiveSenderPeerID = senderPeerID.ifBlank {
                    com.bitchat.android.service.MeshServiceHolder.unifiedMeshService?.myPeerID.orEmpty()
                }
                val embedded = NostrEmbeddedBitChat.encodePMForNostr(
                    content = content,
                    messageID = UUID.randomUUID().toString(),
                    recipientPeerID = to,
                    senderPeerID = effectiveSenderPeerID
                )
                if (embedded == null) {
                    Log.e(TAG, "NostrTransport: failed to embed favorite notification")
                    return@launch
                }

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                accountMessages.dispatchAccountEvents(
                    giftWraps,
                    recipientHex,
                    lookupRelays = customFavoritePayload != null || format == NostrProtocol.EnvelopeFormat.NIP44_V2
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send favorite notification via Nostr: ${e.message}")
            }
        }
    }

    fun sendDeliveryAck(messageID: String, to: String) {
        transportScope.launch {
            try {
                val recipientNostrPubkey = recipients.resolveNostrPublicKey(to)
                if (recipientNostrPubkey == null) {
                    Log.w(TAG, "No Nostr public key found for delivery ack to: $to")
                    return@launch
                }

                val senderIdentity = accountIdentityProvider()
                if (senderIdentity == null) {
                    Log.e(TAG, "No Nostr identity available for delivery ack")
                    return@launch
                }

                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(recipientNostrPubkey) ?: return@launch
                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) {
                    return@launch
                }

                val ack = NostrEmbeddedBitChat.encodeAckForNostr(
                    type = NoisePayloadType.DELIVERED,
                    messageID = messageID,
                    recipientPeerID = to,
                    senderPeerID = senderPeerID
                )
                if (ack == null) {
                    Log.e(TAG, "NostrTransport: failed to embed DELIVERED ack")
                    return@launch
                }

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = ack,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                accountMessages.dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send delivery ack via Nostr: ${e.message}")
            }
        }
    }

    /**
     * Account-mailbox delivery ACK (used by [NostrDirectMessageHandler] when `geohash.isEmpty()`).
     * Respects [NostrPeerInteropStore] wire mode and suppresses ACKs for `STANDARD_NIP17_PLAINTEXT`.
     */
    fun sendDeliveryAckAccount(
        messageID: String,
        toRecipientHex: String,
        fromIdentity: NostrIdentity
    ) {
        transportScope.launch {
            try {
                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(toRecipientHex) ?: return@launch
                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) return@launch

                val embedded = NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(
                    type = NoisePayloadType.DELIVERED,
                    messageID = messageID
                ) ?: return@launch

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = fromIdentity,
                    preferredFormat = format
                )
                accountMessages.dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send account delivery ack: ${e.message}")
            }
        }
    }

    /**
     * Account-mailbox read receipt (used by [NostrDirectMessageHandler] when `geohash.isEmpty()`).
     * Respects [NostrPeerInteropStore] wire mode and suppresses receipts for `STANDARD_NIP17_PLAINTEXT`.
     */
    fun sendReadReceiptAccount(
        messageID: String,
        toRecipientHex: String,
        fromIdentity: NostrIdentity
    ) {
        transportScope.launch {
            try {
                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(toRecipientHex) ?: return@launch
                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) return@launch

                val embedded = NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(
                    type = NoisePayloadType.READ_RECEIPT,
                    messageID = messageID
                ) ?: return@launch

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = fromIdentity,
                    preferredFormat = format
                )
                accountMessages.dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send account read receipt: ${e.message}")
            }
        }
    }

    // MARK: - Geohash ACK helpers (strictly per-geohash identity, legacy v2)

    fun sendDeliveryAckGeohash(
        messageID: String,
        toRecipientHex: String,
        fromIdentity: NostrIdentity
    ) {
        geohashMessages.sendDeliveryAckGeohash(messageID, toRecipientHex, fromIdentity)
    }

    fun sendReadReceiptGeohash(
        messageID: String,
        toRecipientHex: String,
        fromIdentity: NostrIdentity
    ) {
        geohashMessages.sendReadReceiptGeohash(messageID, toRecipientHex, fromIdentity)
    }

    // MARK: - Geohash DMs (per-geohash identity)

    fun sendPrivateMessageGeohash(
        content: String,
        toRecipientHex: String,
        messageID: String,
        sourceGeohash: String? = null
    ) {
        geohashMessages.sendPrivateMessageGeohash(content, toRecipientHex, messageID, sourceGeohash)
    }

    /** Clears queued receipts, rumor timestamps, in-flight sends, and pre-panic peer identity during panic wipe. */
    fun clearForPanic() {
        panicGeneration.incrementAndGet()
        transportScope.coroutineContext.cancelChildren()
        readReceipts.clear()
        accountMessages.forgetRumorTimes()
        senderPeerID = ""
    }

    fun cleanup() {
        transportScope.cancel()
    }
}
