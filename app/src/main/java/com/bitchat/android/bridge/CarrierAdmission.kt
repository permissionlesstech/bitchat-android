package com.bitchat.android.bridge

import android.util.Log
import com.bitchat.android.model.NostrCarrierPacket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** Lets a bounded number of inbound `NOSTR_CARRIER` packets wait for the engines to verify them. */
internal class CarrierAdmission(
    private val scope: CoroutineScope,
    private val gate: BridgeGate,
    private val gatewayEngine: GatewayEngine,
    private val bridgeEngine: BridgeEngine
) {
    private data class PendingCarrier(
        val carrier: NostrCarrierPacket,
        val fromPeerID: String,
        val directedToUs: Boolean,
        val relayOnly: Boolean,
        val result: CompletableDeferred<Boolean>
    )
    private val queue = BoundedCarrierQueue<PendingCarrier>(
        maxPackets = MAX_PENDING_CARRIERS,
        maxBytes = MAX_PENDING_CARRIER_BYTES,
        onDrop = { it.result.complete(false) }
    )

    /**
     * Starts the single bounded consumer. It yields between carriers so control operations
     * (disable / Nearby-only / panic wipe) are never starved.
     */
    fun startConsumer() {
        scope.launch {
            while (true) {
                val pending = queue.receive()
                val accepted = if (gate.panicQuiesced || pending.result.isCompleted) {
                    false
                } else {
                    try {
                        if (pending.relayOnly) {
                            if (pending.carrier.direction.isBridge) {
                                bridgeEngine.verifyDirectedCarrierForRelay(pending.carrier)
                            } else {
                                gatewayEngine.verifyDirectedCarrierForRelay(pending.carrier)
                            }
                        } else if (pending.carrier.direction.isBridge) {
                            bridgeEngine.handleMeshCarrier(
                                pending.carrier,
                                pending.fromPeerID,
                                pending.directedToUs
                            )
                        } else {
                            gatewayEngine.handleMeshCarrier(
                                pending.carrier,
                                pending.fromPeerID,
                                pending.directedToUs
                            )
                        }
                    } catch (ce: CancellationException) {
                        pending.result.complete(false)
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Ignoring malformed inbound NOSTR_CARRIER: ${t.message}")
                        false
                    }
                }
                pending.result.complete(accepted)
                yield()
            }
        }
    }

    fun clear() = queue.clear()

    /** Returns true once the engine responsible has verified and handled the carrier. */
    suspend fun handle(
        payload: ByteArray,
        fromPeerID: String,
        directedToUs: Boolean
    ): Boolean {
        if (gate.panicQuiesced) return false
        val carrier = NostrCarrierPacket.decode(payload) ?: return false
        // Validate addressing mode and canonical geohash synchronously before admission.
        if (carrier.direction.isDirected != directedToUs || !carrier.hasValidGeohash()) return false
        return enqueueCarrierVerification(
            carrier = carrier,
            fromPeerID = fromPeerID,
            directedToUs = directedToUs,
            relayOnly = false,
            payloadBytes = payload.size
        )
    }

    /** Verifies a carrier that is addressed to another peer, before it is relayed. */
    suspend fun verifyDirectedForRelay(
        payload: ByteArray,
        fromPeerID: String
    ): Boolean {
        if (gate.panicQuiesced) return false
        val carrier = NostrCarrierPacket.decode(payload) ?: return false
        // Directed relay carriers must use a directed mode and canonical geohash.
        if (!carrier.direction.isDirected || !carrier.hasValidGeohash()) return false
        return enqueueCarrierVerification(
            carrier = carrier,
            fromPeerID = fromPeerID,
            directedToUs = false,
            relayOnly = true,
            payloadBytes = payload.size
        )
    }

    private suspend fun enqueueCarrierVerification(
        carrier: NostrCarrierPacket,
        fromPeerID: String,
        directedToUs: Boolean,
        relayOnly: Boolean,
        payloadBytes: Int
    ): Boolean {
        val verification = CompletableDeferred<Boolean>()
        val admitted = queue.tryEnqueue(
            PendingCarrier(carrier, fromPeerID, directedToUs, relayOnly, verification),
            payloadBytes
        )
        if (!admitted) {
            Log.w(TAG, "Dropping inbound NOSTR_CARRIER: bounded admission queue saturated")
            return false
        }
        return try {
            val verified = withTimeoutOrNull(CARRIER_VERIFICATION_TIMEOUT_MS) {
                verification.await()
            }
            if (verified == null) {
                verification.complete(false)
                false
            } else {
                verified
            }
        } catch (ce: CancellationException) {
            verification.complete(false)
            throw ce
        }
    }

    private companion object {
        const val TAG = "BridgeRuntime"
        const val MAX_PENDING_CARRIERS = 64
        const val MAX_PENDING_CARRIER_BYTES = 256 * 1024
        const val CARRIER_VERIFICATION_TIMEOUT_MS = 2_000L
    }
}
