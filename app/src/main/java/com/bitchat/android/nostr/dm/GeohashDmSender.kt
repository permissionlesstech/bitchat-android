package com.bitchat.android.nostr.dm

import android.content.Context
import android.util.Log
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Sends DMs and receipts under a per-geohash identity, always in the legacy envelope format. */
internal class GeohashDmSender(
    private val context: Context,
    private val transportScope: CoroutineScope,
    private val geohashIdentityProvider: (String) -> NostrIdentity,
    private val geohashEventSender: (NostrEvent) -> Unit
) {
    private companion object {
        const val TAG = "NostrTransport"
    }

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
                giftWraps.forEach(geohashEventSender)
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
                giftWraps.forEach(geohashEventSender)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash read receipt: ${e.message}")
            }
        }
    }

    fun sendPrivateMessageGeohash(
        content: String,
        toRecipientHex: String,
        messageID: String,
        sourceGeohash: String?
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
                giftWraps.forEach(geohashEventSender)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send geohash private message: ${e.message}")
            }
        }
    }
}
