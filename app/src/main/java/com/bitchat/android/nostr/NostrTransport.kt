package com.bitchat.android.nostr

import android.content.Context
import android.util.Log
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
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
    private val geohashIdentityProvider: (String) -> NostrIdentity = { geohash ->
        NostrIdentityBridge.deriveIdentity(geohash, context)
    },
    private val dmRelayResolverProvider: () -> DmRelayListResolver = {
        DmRelayListResolver.getInstance(context)
    },
    private val accountEventSender: (NostrEvent, List<String>, RelayPriority) -> Unit = { event, extraRelays, priority ->
        NostrRelayManager.registerPendingGiftWrap(event.id)
        NostrRelayManager.getInstance(context).sendEventToDirectMessageRelays(
            event,
            extraRelays,
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS,
            priority = priority
        )
    },
    /** Sends an already-dispatched event to recipient inbox relays only (no default relays). */
    private val accountInboxEventSender: (NostrEvent, List<String>, RelayPriority) -> Unit = { event, inboxRelays, priority ->
        NostrRelayManager.getInstance(context).sendEventToInboxRelays(
            event,
            inboxRelays,
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS,
            priority = priority
        )
    },
    private val geohashEventSender: (NostrEvent, RelayPriority) -> Unit = { event, priority ->
        NostrRelayManager.registerPendingGiftWrap(event.id)
        NostrRelayManager.getInstance(context).sendEvent(
            event,
            relayUrls = NostrRelayManager.geohashDmRelays(),
            ttlMs = com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS,
            priority = priority
        )
    },
    private val nowSeconds: () -> Int = { (System.currentTimeMillis() / 1000).toInt() },
    dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(context: Context, senderPeerID: String = "") : this(
        context = context,
        senderPeerID = senderPeerID,
        peerInteropStore = NostrPeerInteropStore.shared
    )

    companion object {
        private const val TAG = "NostrTransport"
        private const val READ_ACK_INTERVAL = com.bitchat.android.util.AppConstants.Nostr.READ_ACK_INTERVAL_MS
        private const val MAX_TRACKED_RUMOR_TIMES = 64

        @Volatile
        private var INSTANCE: NostrTransport? = null

        fun tryGetInstance(): NostrTransport? = INSTANCE

        fun getInstance(context: Context): NostrTransport {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: NostrTransport(context.applicationContext).also { INSTANCE = it }
            }
        }

        /** Whether receipts, which leave without the user acting, may reach relays this person chose. */
        private fun mayReceiptsUseInboxRelays(context: Context, recipientHex: String): Boolean = runCatching {
            com.bitchat.android.favorites.FavoritesPersistenceService.shared.getAllRelationships().any {
                it.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex) == recipientHex &&
                    (it.isFavorite || ContactDirectory.identityManagerProvider(context)
                        .isVerifiedFingerprint(ContactIdentityResolver.fingerprintHex(it.peerNoisePublicKey)))
            }
        }.getOrDefault(false)
    }

    private data class QueuedRead(
        val receipt: ReadReceipt,
        val peerID: String
    )

    private val readQueue = ConcurrentLinkedQueue<QueuedRead>()
    private val isSendingReadAcks = AtomicBoolean(false)
    private val panicGeneration = AtomicLong(0L)
    private val transportScope = CoroutineScope(dispatcher + SupervisorJob())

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
                val recipientNostrPubkey = resolveNostrPublicKey(to)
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
                    sendStandardNip17Plaintext(content, recipientHex, senderIdentity)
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                dispatchAccountEvents(giftWraps, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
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
                    sendStandardNip17Plaintext(content, recipientHex, senderIdentity)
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                dispatchAccountEvents(giftWraps, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send account DM via Nostr: ${e.message}")
            }
        }
    }

    fun sendReadReceipt(receipt: ReadReceipt, to: String) {
        readQueue.offer(QueuedRead(receipt, to))
        processReadQueueIfNeeded()
    }

    private fun processReadQueueIfNeeded() {
        if (readQueue.isEmpty()) return
        if (!isSendingReadAcks.compareAndSet(false, true)) return
        sendNextReadAck(panicGeneration.get())
    }

    private fun sendNextReadAck(generation: Long) {
        if (panicGeneration.get() != generation) return
        val item = readQueue.poll()
        if (item == null) {
            if (panicGeneration.get() == generation) {
                isSendingReadAcks.set(false)
                if (!readQueue.isEmpty()) {
                    processReadQueueIfNeeded()
                }
            }
            return
        }

        transportScope.launch {
            try {
                if (panicGeneration.get() != generation) return@launch
                val recipientNostrPubkey = resolveNostrPublicKey(item.peerID)
                if (recipientNostrPubkey == null) {
                    Log.w(TAG, "No Nostr public key found for read receipt to: ${item.peerID}")
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val senderIdentity = accountIdentityProvider()
                if (senderIdentity == null) {
                    Log.e(TAG, "No Nostr identity available for read receipt")
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val recipientHex = ContactIdentityResolver.nostrPubkeyHex(recipientNostrPubkey)
                if (recipientHex == null) {
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val mode = peerInteropStore.mode(recipientHex)
                if (mode == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT) {
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val ack = NostrEmbeddedBitChat.encodeAckForNostr(
                    type = NoisePayloadType.READ_RECEIPT,
                    messageID = item.receipt.originalMessageID,
                    recipientPeerID = item.peerID,
                    senderPeerID = senderPeerID
                )
                if (ack == null) {
                    Log.e(TAG, "NostrTransport: failed to embed READ ack")
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = ack,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
                scheduleNextReadAck(generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send read receipt via Nostr: ${e.message}")
                scheduleNextReadAck(generation)
            }
        }
    }

    private fun scheduleNextReadAck(generation: Long) {
        if (panicGeneration.get() != generation) return
        transportScope.launch {
            delay(READ_ACK_INTERVAL)
            if (panicGeneration.get() != generation) return@launch
            isSendingReadAcks.set(false)
            processReadQueueIfNeeded()
        }
    }

    fun sendFavoriteNotification(
        to: String,
        isFavorite: Boolean,
        customFavoritePayload: String? = null,
        recipientNpubHint: String? = null
    ) {
        transportScope.launch {
            try {
                val recipientNostrPubkey = resolveNostrPublicKey(to) ?: recipientNpubHint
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                dispatchAccountEvents(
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
                val recipientNostrPubkey = resolveNostrPublicKey(to)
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = ack,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = fromIdentity,
                    preferredFormat = format
                )
                dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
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

                val format = envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = embedded,
                    recipientPubkey = recipientHex,
                    senderIdentity = fromIdentity,
                    preferredFormat = format
                )
                dispatchAccountReceiptEvents(giftWraps, recipientHex, format)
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
        transportScope.launch {
            try {
                val embedded = NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(
                    type = NoisePayloadType.DELIVERED,
                    messageID = messageID
                ) ?: return@launch

                val giftWraps = NostrProtocol.createPrivateMessage(
                    content = embedded,
                    recipientPubkey = toRecipientHex,
                    senderIdentity = fromIdentity,
                    format = NostrProtocol.EnvelopeFormat.LEGACY_V2
                )
                giftWraps.forEach { geohashEventSender(it, RelayPriority.RECEIPT) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash delivery ack: ${e.message}")
            }
        }
    }

    fun sendReadReceiptGeohash(
        messageID: String,
        toRecipientHex: String,
        fromIdentity: NostrIdentity
    ) {
        transportScope.launch {
            try {
                val embedded = NostrEmbeddedBitChat.encodeAckForNostrNoRecipient(
                    type = NoisePayloadType.READ_RECEIPT,
                    messageID = messageID
                ) ?: return@launch

                val giftWraps = NostrProtocol.createPrivateMessage(
                    content = embedded,
                    recipientPubkey = toRecipientHex,
                    senderIdentity = fromIdentity,
                    format = NostrProtocol.EnvelopeFormat.LEGACY_V2
                )
                giftWraps.forEach { geohashEventSender(it, RelayPriority.RECEIPT) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash read receipt: ${e.message}")
            }
        }
    }

    // MARK: - Geohash DMs (per-geohash identity)

    fun sendPrivateMessageGeohash(
        content: String,
        toRecipientHex: String,
        messageID: String,
        sourceGeohash: String? = null
    ) {
        val geohash = sourceGeohash ?: run {
            val selected = try {
                com.bitchat.android.geohash.LocationChannelManager.getInstance(context).selectedChannel.value
            } catch (_: Exception) {
                null
            }
            if (selected !is com.bitchat.android.geohash.ChannelID.Location) {
                Log.w(TAG, "NostrTransport: cannot send geohash PM - not in a location channel and no geohash provided")
                return
            }
            selected.channel.geohash
        }

        val fromIdentity = try {
            geohashIdentityProvider(geohash)
        } catch (e: Exception) {
            Log.e(TAG, "NostrTransport: cannot derive geohash identity for $geohash: ${e.message}")
            return
        }

        transportScope.launch {
            try {
                if (toRecipientHex.isEmpty()) return@launch

                val embedded = NostrEmbeddedBitChat.encodePMForNostrNoRecipient(
                    content = content,
                    messageID = messageID
                ) ?: run {
                    Log.e(TAG, "NostrTransport: failed to embed geohash PM packet")
                    return@launch
                }

                val giftWraps = NostrProtocol.createPrivateMessage(
                    content = embedded,
                    recipientPubkey = toRecipientHex,
                    senderIdentity = fromIdentity,
                    format = NostrProtocol.EnvelopeFormat.LEGACY_V2
                )
                giftWraps.forEach { geohashEventSender(it, RelayPriority.MESSAGE) }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash private message: ${e.message}")
            }
        }
    }

    // MARK: - Internals

    private fun envelopeFormatForAccountPeer(mode: NostrPeerWireMode?): NostrProtocol.EnvelopeFormat {
        // Never upgrade a peer to NIP-44 v2 without observed evidence.
        return if (mode == NostrPeerWireMode.BITCHAT_NIP44_V2) {
            NostrProtocol.EnvelopeFormat.NIP44_V2
        } else {
            NostrProtocol.EnvelopeFormat.LEGACY_V2
        }
    }

    /** Last rumor second per hashed recipient and text, most recently used last. */
    private val lastRumorCreatedAt = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean =
            size > MAX_TRACKED_RUMOR_TIMES
    }

    /**
     * A rumor's ID hashes only its author, time in whole seconds, recipient and text, so two
     * identical messages to one peer within a second would share an ID, and receivers would drop
     * the second as a duplicate. Such a repeat moves to the next free second instead.
     */
    private fun standardRumorCreatedAt(recipientHex: String, content: String): Int {
        val key = MessageDigest.getInstance("SHA-256")
            .digest("$recipientHex|$content".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return synchronized(lastRumorCreatedAt) {
            val previous = lastRumorCreatedAt[key]
            val now = nowSeconds()
            val createdAt = if (previous != null && previous >= now) previous + 1 else now
            lastRumorCreatedAt[key] = createdAt
            createdAt
        }
    }

    private fun sendStandardNip17Plaintext(
        content: String,
        recipientHex: String,
        senderIdentity: NostrIdentity
    ) {
        // MessageRouter refuses these first; nothing is published if one gets here anyway.
        if (!NostrProtocol.fitsStandardNip17Plaintext(content)) {
            Log.w(TAG, "Plain NIP-17 message exceeds ${NostrProtocol.MAX_STANDARD_NIP17_PLAINTEXT_BYTES} bytes; not sent")
            return
        }
        val outgoing = NostrProtocol.createNip17PrivateMessageWithSelfCopy(
            content = content,
            recipientPubkey = recipientHex,
            senderIdentity = senderIdentity,
            rumorCreatedAt = standardRumorCreatedAt(recipientHex, content)
        )
        // Remember the rumor first, so the self-copy the relays echo back to our own inbox is
        // never stored as a second outgoing message.
        peerInteropStore.recordOwnOutgoingRumor(outgoing.rumorId)
        dispatchAccountEvents(listOf(outgoing.toRecipient), recipientHex, lookupRelays = true)
        // Our own inbox is the default relay set our kind-10050 list advertises.
        accountEventSender(outgoing.selfCopy, emptyList(), RelayPriority.MESSAGE)
    }

    private fun dispatchAccountReceiptEvents(
        events: List<NostrEvent>,
        recipientHex: String,
        format: NostrProtocol.EnvelopeFormat
    ) {
        if (mayReceiptsUseInboxRelays(context, recipientHex)) {
            dispatchAccountEvents(
                events,
                recipientHex,
                lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2,
                priority = RelayPriority.RECEIPT
            )
        } else {
            events.forEach { accountEventSender(it, emptyList(), RelayPriority.RECEIPT) }
        }
    }

    private fun dispatchAccountEvents(
        events: List<NostrEvent>,
        recipientHex: String,
        lookupRelays: Boolean,
        priority: RelayPriority = RelayPriority.MESSAGE
    ) {
        val cachedRelays = peerInteropStore.dmRelays(recipientHex)
        events.forEach { event ->
            accountEventSender(event, cachedRelays, priority)
        }
        if (!lookupRelays) return

        // Refresh the recipient's kind-10050 inbox list even when one is cached (the resolver's
        // cooldown bounds the traffic), and deliver these events to any inbox relay the send
        // above missed. A first message to a peer that reads only its own inbox relays would
        // otherwise never arrive. The default relays already carry the events as a fallback.
        runCatching {
            dmRelayResolverProvider().deliverToMissedInboxRelays(recipientHex, cachedRelays) { missedRelays ->
                events.forEach { event -> accountInboxEventSender(event, missedRelays, priority) }
            }
        }
    }

    /**
     * Resolve Nostr public key for a peer ID
     */
    private fun resolveNostrPublicKey(peerID: String): String? {
        try {
            peerInteropStore.accountDmPubkey(peerID)?.let { return it }

            ContactDirectory.resolve(peerID).nostrPubkey?.let { return it }

            com.bitchat.android.favorites.FavoritesPersistenceService.shared.findNostrPubkeyForPeerID(peerID)?.let { return it }

            if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                val noiseKey = ContactIdentityResolver.bytesFromHex(peerID) ?: return null
                val favoriteStatus = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
                if (favoriteStatus?.peerNostrPublicKey != null) return favoriteStatus.peerNostrPublicKey
            }

            if (ContactIdentityResolver.isMeshPeerId(peerID)) {
                val fallbackStatus = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
                return fallbackStatus?.peerNostrPublicKey
            }

            return null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve Nostr public key for $peerID: ${e.message}")
            return null
        }
    }

    /** Clears queued receipts, rumor timestamps, in-flight sends, and pre-panic peer identity during panic wipe. */
    fun clearForPanic() {
        panicGeneration.incrementAndGet()
        transportScope.coroutineContext.cancelChildren()
        readQueue.clear()
        isSendingReadAcks.set(false)
        synchronized(lastRumorCreatedAt) {
            lastRumorCreatedAt.clear()
        }
        senderPeerID = ""
    }

    fun cleanup() {
        transportScope.cancel()
    }
}
