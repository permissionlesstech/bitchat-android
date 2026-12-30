package com.bitchat.android.nostr.dm

import android.content.Context
import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import java.security.MessageDigest

/**
 * Hands signed DMs of the account identity to the relays: the default relays, and the inbox relays
 * of the recipient. Also picks the envelope format and builds plain NIP-17 messages.
 */
internal class AccountDmDispatcher(
    private val context: Context,
    private val peerInteropStore: NostrPeerInteropStore,
    private val dmRelayResolverProvider: () -> DmRelayListResolver,
    private val accountEventSender: (NostrEvent, List<String>) -> Unit,
    /** Sends an already-dispatched event to recipient inbox relays only (no default relays). */
    private val accountInboxEventSender: (NostrEvent, List<String>) -> Unit,
    private val nowSeconds: () -> Int
) {
    private companion object {
        const val TAG = "NostrTransport"
        const val MAX_TRACKED_RUMOR_TIMES = 64
    }

    fun envelopeFormatForAccountPeer(mode: NostrPeerWireMode?): NostrProtocol.EnvelopeFormat {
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

    fun sendStandardNip17Plaintext(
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
        accountEventSender(outgoing.selfCopy, emptyList())
    }

    fun dispatchAccountReceiptEvents(
        events: List<NostrEvent>,
        recipientHex: String,
        format: NostrProtocol.EnvelopeFormat
    ) {
        if (mayReceiptsUseInboxRelays(recipientHex)) {
            dispatchAccountEvents(events, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
        } else {
            events.forEach { accountEventSender(it, emptyList()) }
        }
    }

    /** Whether receipts, which leave without the user acting, may reach relays this person chose. */
    private fun mayReceiptsUseInboxRelays(recipientHex: String): Boolean = runCatching {
        FavoritesPersistenceService.shared.getAllRelationships().any {
            it.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex) == recipientHex &&
                (it.isFavorite || ContactDirectory.identityManagerProvider(context)
                    .isVerifiedFingerprint(ContactIdentityResolver.fingerprintHex(it.peerNoisePublicKey)))
        }
    }.getOrDefault(false)

    fun dispatchAccountEvents(
        events: List<NostrEvent>,
        recipientHex: String,
        lookupRelays: Boolean
    ) {
        val cachedRelays = peerInteropStore.dmRelays(recipientHex)
        events.forEach { event ->
            accountEventSender(event, cachedRelays)
        }
        if (!lookupRelays) return

        // Refresh the recipient's kind-10050 inbox list even when one is cached (the resolver's
        // cooldown bounds the traffic), and deliver these events to any inbox relay the send
        // above missed. A first message to a peer that reads only its own inbox relays would
        // otherwise never arrive. The default relays already carry the events as a fallback.
        runCatching {
            dmRelayResolverProvider().deliverToMissedInboxRelays(recipientHex, cachedRelays) { missedRelays ->
                events.forEach { event -> accountInboxEventSender(event, missedRelays) }
            }
        }
    }

    fun forgetRumorTimes() {
        synchronized(lastRumorCreatedAt) {
            lastRumorCreatedAt.clear()
        }
    }
}
