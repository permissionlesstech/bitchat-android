package com.bitchat.android.nostr.dm

import android.util.Log
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Sends read receipts to account peers one at a time, with a pause after each one. A changed
 * [panicGeneration] stops the run that was in progress.
 */
internal class ReadReceiptQueue(
    private val transportScope: CoroutineScope,
    private val panicGeneration: AtomicLong,
    private val peerInteropStore: NostrPeerInteropStore,
    private val recipients: NostrRecipientResolver,
    private val accountMessages: AccountDmDispatcher,
    private val accountIdentityProvider: () -> NostrIdentity?,
    private val senderPeerID: () -> String
) {
    private companion object {
        const val TAG = "NostrTransport"
        const val READ_ACK_INTERVAL = com.bitchat.android.util.AppConstants.Nostr.READ_ACK_INTERVAL_MS
    }

    private data class QueuedRead(
        val receipt: ReadReceipt,
        val peerID: String
    )

    private val readQueue = ConcurrentLinkedQueue<QueuedRead>()
    private val isSendingReadAcks = AtomicBoolean(false)

    fun enqueue(receipt: ReadReceipt, to: String) {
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
                val recipientNostrPubkey = recipients.resolveNostrPublicKey(item.peerID)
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
                    senderPeerID = senderPeerID()
                )
                if (ack == null) {
                    Log.e(TAG, "NostrTransport: failed to embed READ ack")
                    scheduleNextReadAck(generation)
                    return@launch
                }

                val format = accountMessages.envelopeFormatForAccountPeer(mode)
                val giftWraps = NostrProtocol.createBitchatPrivateMessage(
                    content = ack,
                    recipientPubkey = recipientHex,
                    senderIdentity = senderIdentity,
                    preferredFormat = format
                )
                if (panicGeneration.get() != generation) return@launch
                accountMessages.dispatchAccountEvents(giftWraps, recipientHex, lookupRelays = format == NostrProtocol.EnvelopeFormat.NIP44_V2)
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

    /** Drops waiting receipts. The caller has already changed [panicGeneration]. */
    fun clear() {
        readQueue.clear()
        isSendingReadAcks.set(false)
    }
}
