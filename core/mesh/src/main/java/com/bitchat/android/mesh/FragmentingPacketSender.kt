package com.bitchat.android.mesh

import android.util.Log
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.PacketPayloadLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared transport send wrapper that applies bitchat packet fragmentation and
 * transfer progress before a transport writes packets to its concrete medium.
 */
class FragmentingPacketSender(
    private val scope: CoroutineScope,
    private val fragmentManager: FragmentManager?,
    private val logTag: String,
    private val transferProgressManager: TransferProgressManager,
    private val interFragmentDelayMs: Long = 20L
) {
    private val transferJobs = ConcurrentHashMap<String, Job>()

    fun send(
        routed: RoutedPacket,
        description: String,
        sendSingle: (RoutedPacket) -> Boolean
    ): Boolean {
        val transferId = transferIdFor(routed)
        val packets = packetsForTransport(routed)
        if (packets == null) {
            if (transferId != null) {
                transferProgressManager.fail(transferId)
            }
            return false
        }
        val total = packets.size

        if (total <= 1) {
            if (transferId != null) {
                transferProgressManager.start(transferId, 1)
            }
            val sent = sendSingle(
                routed.copy(
                    packet = packets.first(),
                    transferId = transferId,
                    preparedPackets = null
                )
            )
            if (transferId != null) {
                if (sent) {
                    transferProgressManager.progress(transferId, 1, 1)
                    transferProgressManager.complete(transferId, 1)
                } else {
                    transferProgressManager.fail(transferId)
                }
            }
            return sent
        }

        Log.d(logTag, "Fragmenting packet type ${routed.packet.type} into $total fragments for $description")
        if (transferId != null) {
            transferProgressManager.start(transferId, total)
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            var sent = 0
            for (packet in packets) {
                if (!isActive) return@launch
                if (transferId != null && transferJobs[transferId]?.isCancelled == true) return@launch

                val fragment = routed.copy(
                    packet = packet,
                    transferId = transferId,
                    preparedPackets = null
                )
                val delivered = try {
                    sendSingle(fragment)
                } catch (e: Exception) {
                    Log.e(logTag, "Fragment send failed for $description: ${e.message}", e)
                    false
                }

                if (!delivered) {
                    Log.w(logTag, "Stopping fragmented send for $description after $sent/$total fragments")
                    return@launch
                }

                sent += 1
                if (transferId != null) {
                    transferProgressManager.progress(transferId, sent, total)
                }
                if (sent < total) {
                    delay(interFragmentDelayMs)
                }
            }

            if (transferId != null) {
                transferProgressManager.complete(transferId, total)
            }
        }

        if (transferId != null) {
            transferJobs[transferId] = job
            job.invokeOnCompletion { transferJobs.remove(transferId, job) }
        }
        job.start()
        return true
    }

    fun cancelTransfer(transferId: String): Boolean {
        val job = transferJobs.remove(transferId) ?: return false
        job.cancel()
        return true
    }

    private fun packetsForTransport(routed: RoutedPacket): List<BitchatPacket>? {
        routed.preparedPackets?.let { prepared ->
            if (prepared.isEmpty() ||
                prepared.size > com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS) {
                Log.e(logTag, "Rejected invalid prepared fragment plan (${prepared.size} packets)")
                return null
            }
            return prepared
        }

        val packet = routed.packet
        if (packet.type == MessageType.FRAGMENT.value) {
            return listOf(packet)
        }

        val manager = fragmentManager ?: return listOf(packet)
        return try {
            // Bound outbound fragmentation by the receiver's count and per-type frame caps
            // so undeliverable transfers fail immediately rather than burning airtime.
            val fragments = manager.createFragments(
                packet = packet,
                maxFragments = com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS,
                maxFrameBytes = PacketPayloadLimits.maxFrameBytes(packet.type)
            )
            if (fragments.isEmpty()) {
                Log.e(logTag, "Fragment manager returned no packets for packet type ${packet.type}")
                null
            } else {
                fragments
            }
        } catch (e: Exception) {
            Log.e(logTag, "Fragment creation failed for packet type ${packet.type}: ${e.message}", e)
            null
        }
    }

    private fun transferIdFor(routed: RoutedPacket): String? {
        routed.transferId?.let { return it }
        val packet = routed.packet
        return if (packet.type == MessageType.FILE_TRANSFER.value) {
            sha256Hex(packet.payload)
        } else {
            null
        }
    }

    private fun sha256Hex(bytes: ByteArray): String = MeshPacketUtils.sha256Hex(bytes)
}
