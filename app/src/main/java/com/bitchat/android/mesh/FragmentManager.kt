package com.bitchat.android.mesh

import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.PacketPayloadLimits
import com.bitchat.android.model.FragmentPayload
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages message fragmentation and reassembly - 100% iOS Compatible
 * 
 * This implementation exactly matches iOS SimplifiedBluetoothService fragmentation:
 * - Same fragment payload structure (13-byte header + data)
 * - Same MTU thresholds and fragment sizes
 * - Same reassembly logic and timeout handling
 * - Uses new FragmentPayload model for type safety
 */
class FragmentManager internal constructor(
    private val clockMs: () -> Long
) {
    constructor() : this({ System.nanoTime() / 1_000_000L })

    private data class FragmentSetMetadata(
        val originalType: UByte,
        val totalFragments: Int,
        val startedAtMs: Long,
        val lastFragmentAtMs: Long
    )

    companion object {
        private const val TAG = "FragmentManager"
        // iOS values: 512 MTU threshold, 469 max fragment size (512 MTU - headers)
        private const val FRAGMENT_SIZE_THRESHOLD = com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_SIZE_THRESHOLD // Matches iOS: if data.count > 512
        private const val MAX_FRAGMENT_SIZE = com.bitchat.android.util.AppConstants.Fragmentation.MAX_FRAGMENT_SIZE        // Matches iOS: maxFragmentSize = 469 
        private const val FRAGMENT_TIMEOUT = com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_TIMEOUT_MS     // Matches iOS: 30 seconds inactivity cleanup
        private const val MAX_ASSEMBLY_LIFETIME = com.bitchat.android.util.AppConstants.Fragmentation.MAX_ASSEMBLY_LIFETIME_MS // 5 minutes max total lifetime
        private const val CLEANUP_INTERVAL = com.bitchat.android.util.AppConstants.Fragmentation.CLEANUP_INTERVAL_MS     // 10 seconds cleanup check
    }
    
    // Fragment storage - iOS equivalent: incomingFragments: [String: [Int: Data]]
    private val incomingFragments = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()
    private val fragmentMetadata = ConcurrentHashMap<String, FragmentSetMetadata>()
    private val fragmentCumulativeSize = ConcurrentHashMap<String, Int>()
    private val fragmentEntryCount = ConcurrentHashMap<String, Int>()

    private val fragmentStateLock = Any()
    private var globalBufferedBytes: Long = 0L

    // Delegate for callbacks
    var delegate: FragmentManagerDelegate? = null
    
    // Coroutines
    private val managerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)
    
    init {
        startPeriodicCleanup()
    }
    
    /**
     * Create fragments from a large packet - 100% iOS Compatible
     * Matches iOS sendFragmentedPacket() implementation exactly
     */
    /** Generic/public packets retain the full UInt16 fragment-count range. */
    fun createFragments(packet: BitchatPacket): List<BitchatPacket> =
        createFragments(packet, 0xFFFF, null)

    /**
     * Create a fragment plan with a caller-selected count bound. Private media
     * uses 256 for cross-platform admission.
     */
    fun createFragments(packet: BitchatPacket, maxFragments: Int): List<BitchatPacket> =
        createFragments(packet, maxFragments, null)

    /**
     * Create a fragment plan with caller-selected count and serialized frame-byte
     * bounds. Public transport sends bound both count and frame bytes to the
     * receiver's per-type reassembly ceiling.
     */
    fun createFragments(
        packet: BitchatPacket,
        maxFragments: Int,
        maxFrameBytes: Int?
    ): List<BitchatPacket> {
        try {
            if (maxFragments !in 1..0xFFFF) {
                Log.w(TAG, "Rejecting invalid outbound fragment limit: $maxFragments")
                return emptyList()
            }
            if (maxFrameBytes != null && maxFrameBytes <= 0) {
                Log.w(TAG, "Rejecting invalid outbound frame byte limit: $maxFrameBytes")
                return emptyList()
            }
            // Fragment the unpadded frame directly; each fragment is encoded/padded independently.
            // Ask the encoder to skip padding rather than un-padding afterwards:
            // pad() declines a request needing more than 255 bytes and
            // optimalBlockSize() returns the input size above 2048, so frames of
            // 513-768, 1009-1792 and >=2033 bytes are never padded. Those end
            // with the last byte of the signature, and unpad() reads a value of
            // 0x01 as a one-byte pad and strips a real signature byte.
            val fullData = packet.toBinaryData(padding = false)
            if (fullData == null) {
                Log.e(TAG, "Failed to encode packet to binary data")
                return emptyList()
            }
            if (maxFrameBytes != null && fullData.size > maxFrameBytes) {
                Log.w(
                    TAG,
                    "Rejecting outbound packet of ${fullData.size} bytes (frame cap: $maxFrameBytes)"
                )
                return emptyList()
            }

            // iOS logic: if data.count > 512 && packet.type != MessageType.fragment.rawValue
            if (fullData.size <= FRAGMENT_SIZE_THRESHOLD) {
                return listOf(packet) // No fragmentation needed
            }

            val fragments = mutableListOf<BitchatPacket>()

            // iOS: let fragmentID = Data((0..<8).map { _ in UInt8.random(in: 0...255) })
            val fragmentID = FragmentPayload.generateFragmentID()

            // iOS: stride(from: 0, to: fullData.count, by: maxFragmentSize)
            // Calculate dynamic fragment size to fit in MTU (512)
            // Packet = Header + Sender + Recipient + Route + FragmentHeader + Payload + PaddingBuffer
            val hasRoute = packet.route != null
            val version = if (hasRoute) 2 else 1
            val headerSize = if (version == 2) 15 else 13
            val senderSize = 8
            val recipientSize = if (packet.recipientID != null) 8 else 0
            // Route: 1 byte count + 8 bytes per hop
            val routeSize = if (hasRoute) (1 + (packet.route?.size ?: 0) * 8) else 0
            val fragmentHeaderSize = 13 // FragmentPayload header
            val paddingBuffer = 16 // MessagePadding.optimalBlockSize adds 16 bytes overhead

            // 512 - Overhead
            val packetOverhead = headerSize + senderSize + recipientSize + routeSize + fragmentHeaderSize + paddingBuffer
            val maxDataSize = (512 - packetOverhead).coerceAtMost(MAX_FRAGMENT_SIZE)

            if (maxDataSize <= 0) {
                Log.e(TAG, "Calculated maxDataSize is non-positive ($maxDataSize). Route too large?")
                return emptyList()
            }

            val requiredFragments = (
                (fullData.size.toLong() + maxDataSize.toLong() - 1L) / maxDataSize.toLong()
            ).toInt()
            if (requiredFragments > maxFragments) {
                Log.w(TAG, "Rejecting outbound packet requiring $requiredFragments fragments (caller cap: $maxFragments)")
                return emptyList()
            }

            // Do not allocate chunk copies until the plan passes the hard bound.
            val fragmentChunks = stride(0, fullData.size, maxDataSize) { offset ->
                val endOffset = minOf(offset + maxDataSize, fullData.size)
                fullData.sliceArray(offset..<endOffset)
            }

            // iOS: for (index, fragment) in fragments.enumerated()
            for (index in fragmentChunks.indices) {
                val fragmentData = fragmentChunks[index]

                // Create iOS-compatible fragment payload
                val fragmentPayload = FragmentPayload(
                    fragmentID = fragmentID,
                    index = index,
                    total = fragmentChunks.size,
                    originalType = packet.type,
                    data = fragmentData
                )

                // iOS: MessageType.fragment.rawValue (single fragment type)
                // Fix: Fragments must inherit source route and use v2 if routed
                val fragmentPacket = BitchatPacket(
                    version = if (packet.route != null) 2u else 1u,
                    type = MessageType.FRAGMENT.value,
                    ttl = packet.ttl,
                    senderID = packet.senderID,
                    recipientID = packet.recipientID,
                    timestamp = packet.timestamp,
                    payload = fragmentPayload.encode(),
                    route = packet.route,
                    signature = null // iOS: signature: nil
                )

                fragments.add(fragmentPacket)
            }

            return fragments
        } catch (e: Exception) {
            Log.e(TAG, "Fragment creation failed (type=${packet.type}, payload=${packet.payload.size} bytes): ${e.message}", e)
            return emptyList()
        }
    }
    
    /**
     * Handle incoming fragment - 100% iOS Compatible  
     * Matches iOS handleFragment() implementation exactly
     */
    fun handleFragment(packet: BitchatPacket): BitchatPacket? {
        // iOS: guard packet.payload.count > 13 else { return }
        if (packet.payload.size < FragmentPayload.HEADER_SIZE) {
            Log.d(TAG, "Fragment packet too small: ${packet.payload.size}")
            return null
        }
        
        // Don't process our own fragments - iOS equivalent check
        // This would be done at a higher level but we'll include for safety
        
        try {
            // Use FragmentPayload for type-safe decoding
            val fragmentPayload = FragmentPayload.decode(packet.payload)
            if (fragmentPayload == null || !fragmentPayload.isValid()) {
                Log.d(TAG, "Invalid fragment payload")
                return null
            }

            // iOS: let fragmentID = packet.payload[0..<8].map { String(format: "%02x", $0) }.joined()
            val fragmentIDString = fragmentPayload.getFragmentIDString()

            // Fragments are already MTU-sized and never carry another fragment; matches iOS.
            if (fragmentPayload.originalType == MessageType.FRAGMENT.value) {
                Log.w(TAG, "Rejecting nested fragment claiming originalType=FRAGMENT")
                return null
            }

            // 256 is the private-media v1 send cap; receive-side reassembly matches iOS (10,000).
            val maxFragments = com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS
            if (fragmentPayload.total > maxFragments) {
                Log.w(TAG, "Rejecting fragment with excessive total count: ${fragmentPayload.total} > $maxFragments")
                return null
            }

            synchronized(fragmentStateLock) {
                val now = clockMs()
                fragmentMetadata[fragmentIDString]?.let { existing ->
                    if (existing.totalFragments != fragmentPayload.total || existing.originalType != fragmentPayload.originalType) {
                        // Reject the fragment, keep the stream. Fragment packets
                        // are unauthenticated and both halves of the key are
                        // attacker-choosable, so discarding the set here let one
                        // crafted packet destroy a legitimate in-flight
                        // reassembly. Nothing from a conflicting header is ever
                        // stored, so keeping the set stays inside the same
                        // memory bound; a stream that genuinely stalls is reaped
                        // by the timeout sweep.
                        Log.w(TAG, "Rejecting fragment for $fragmentIDString: inconsistent metadata")
                        return null
                    }
                }

                val isNewSet = !incomingFragments.containsKey(fragmentIDString)
                if (isNewSet) {
                    val maxActive = com.bitchat.android.util.AppConstants.Fragmentation.MAX_ACTIVE_FRAGMENT_SETS
                    if (incomingFragments.size >= maxActive) {
                        Log.w(TAG, "Rejecting new fragment set $fragmentIDString: active fragment sets ${incomingFragments.size} >= $maxActive")
                        return null
                    }

                    incomingFragments[fragmentIDString] = mutableMapOf()
                    fragmentMetadata[fragmentIDString] = FragmentSetMetadata(
                        originalType = fragmentPayload.originalType,
                        totalFragments = fragmentPayload.total,
                        startedAtMs = now,
                        lastFragmentAtMs = now
                    )
                    fragmentCumulativeSize[fragmentIDString] = 0
                }

                val fragmentMap = incomingFragments[fragmentIDString]
                if (fragmentMap == null) {
                    Log.w(TAG, "Dropping fragment set $fragmentIDString due to missing fragment map")
                    removeFragmentSetLocked(fragmentIDString)
                    return null
                }

                val currentSize = fragmentCumulativeSize[fragmentIDString]
                if (currentSize == null) {
                    Log.w(TAG, "Dropping fragment set $fragmentIDString due to missing size tracker")
                    removeFragmentSetLocked(fragmentIDString)
                    return null
                }

                val heldEntry = fragmentMap[fragmentPayload.index]
                if (heldEntry != null && !heldEntry.contentEquals(fragmentPayload.data)) {
                    // Duplicate delivery is normal in a mesh, but one index of a
                    // stream must always carry the same bytes. Overwriting
                    // last-wins let a crafted duplicate replace bytes already
                    // received from the real sender. This protects indices
                    // already held; an index still empty when the injected
                    // fragment arrives is filled by whichever copy wins the
                    // race, and nothing here can tell them apart.
                    Log.w(TAG, "Rejecting fragment for $fragmentIDString: index ${fragmentPayload.index} already holds different bytes")
                    return null
                }
                val oldEntrySize = heldEntry?.size ?: 0
                val newSize = currentSize - oldEntrySize + fragmentPayload.data.size
                val entryOverhead = com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES
                val overheadDelta = if (heldEntry == null) entryOverhead else 0
                val maxTotalBytes = PacketPayloadLimits.maxFrameBytes(fragmentPayload.originalType)
                if (newSize > maxTotalBytes) {
                    Log.w(TAG, "Rejecting fragment for $fragmentIDString: cumulative size $newSize exceeds cap $maxTotalBytes for type ${fragmentPayload.originalType}")
                    // Only a set this fragment itself created has nothing worth
                    // preserving. An oversized fragment must not be able to
                    // destroy an assembly it did not start — same reasoning the
                    // global-cap branch below already applies.
                    if (isNewSet) {
                        removeFragmentSetLocked(fragmentIDString)
                    }
                    return null
                }

                val delta = (fragmentPayload.data.size - oldEntrySize + overheadDelta).toLong()
                val maxGlobalBytes = com.bitchat.android.util.AppConstants.Fragmentation.MAX_GLOBAL_FRAGMENT_TOTAL_BYTES
                if (globalBufferedBytes + delta > maxGlobalBytes) {
                    Log.w(TAG, "Rejecting fragment for $fragmentIDString: global buffered bytes exceed cap $maxGlobalBytes")
                    if (isNewSet) {
                        removeFragmentSetLocked(fragmentIDString)
                    }
                    return null
                }

                fragmentMap[fragmentPayload.index] = fragmentPayload.data
                fragmentCumulativeSize[fragmentIDString] = newSize
                if (heldEntry == null) {
                    fragmentEntryCount[fragmentIDString] = (fragmentEntryCount[fragmentIDString] ?: 0) + 1
                    // Refresh inactivity timeout only on new indices, matching iOS
                    // BLEFragmentAssemblyBuffer: a 1 MiB transfer takes >30s from fragment 0,
                    // while replaying duplicates cannot pin a stalled stream alive.
                    fragmentMetadata[fragmentIDString]?.let { meta ->
                        fragmentMetadata[fragmentIDString] = meta.copy(lastFragmentAtMs = now)
                    }
                }
                globalBufferedBytes += delta
                if (isNewSet) {
                    cleanupWakeup.trySend(Unit)
                }

                val metadata = fragmentMetadata[fragmentIDString]
                val expectedOriginalType = metadata?.originalType ?: fragmentPayload.originalType
                val expectedTotal = metadata?.totalFragments ?: fragmentPayload.total
                if (fragmentMap.size == expectedTotal) {
                    // Reassemble directly into a single ByteArray without per-byte boxing
                    var totalSize = 0
                    for (i in 0 until expectedTotal) {
                        fragmentMap[i]?.let { totalSize += it.size }
                    }
                    val reassembledData = ByteArray(totalSize)
                    var offset = 0
                    for (i in 0 until expectedTotal) {
                        fragmentMap[i]?.let { data ->
                            System.arraycopy(data, 0, reassembledData, offset, data.size)
                            offset += data.size
                        }
                    }

                    // Release the completed set immediately whether decoding succeeds or fails.
                    removeFragmentSetLocked(fragmentIDString)

                    val originalPacket = BitchatPacket.fromBinaryData(reassembledData)
                    if (originalPacket != null) {
                        if (originalPacket.type != expectedOriginalType) {
                            Log.w(
                                TAG,
                                "Rejecting reassembled packet for $fragmentIDString: decoded type ${originalPacket.type} does not match claimed $expectedOriginalType"
                            )
                            return null
                        }
                        val suppressedTtlPacket = originalPacket.copy(ttl = 0u.toUByte())
                        return suppressedTtlPacket
                    } else {
                        Log.e(TAG, "Failed to decode reassembled packet (type=$expectedOriginalType, total=$expectedTotal)")
                    }
                }
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle fragment: ${e.message}")
        }
        
        return null
    }

    private fun removeFragmentSetLocked(fragmentIDString: String) {
        incomingFragments.remove(fragmentIDString)
        fragmentMetadata.remove(fragmentIDString)
        val bytes = fragmentCumulativeSize.remove(fragmentIDString)?.toLong() ?: 0L
        val entries = fragmentEntryCount.remove(fragmentIDString)?.toLong() ?: 0L
        val overhead = entries * com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES
        val charged = bytes + overhead
        if (charged != 0L) {
            globalBufferedBytes = (globalBufferedBytes - charged).coerceAtLeast(0L)
        }
    }
    
    /**
     * Helper function to match iOS stride functionality
     * stride(from: 0, to: fullData.count, by: maxFragmentSize)
     */
    private fun <T> stride(from: Int, to: Int, by: Int, transform: (Int) -> T): List<T> {
        val result = mutableListOf<T>()
        var current = from
        while (current < to) {
            result.add(transform(current))
            current += by
        }
        return result
    }
    
    /**
     * Clean fragment sets that have either been idle past [FRAGMENT_TIMEOUT] ms
     * or exceeded [MAX_ASSEMBLY_LIFETIME] ms since their first fragment.
     */
    internal fun cleanupOldFragments() {
        synchronized(fragmentStateLock) {
            val now = clockMs()

            val oldFragments = fragmentMetadata.filter { (_, meta) ->
                (now - meta.lastFragmentAtMs) > FRAGMENT_TIMEOUT ||
                    (now - meta.startedAtMs) > MAX_ASSEMBLY_LIFETIME
            }.map { it.key }

            for (fragmentID in oldFragments) {
                removeFragmentSetLocked(fragmentID)
            }
        }
    }

    internal fun globalBufferedBytesForTesting(): Long = synchronized(fragmentStateLock) {
        globalBufferedBytes
    }
    
    /**
     * Get debug information - matches iOS debugging
     */
    fun getDebugInfo(): String {
        synchronized(fragmentStateLock) {
            return buildString {
                appendLine("=== Fragment Manager Debug Info (iOS Compatible) ===")
                appendLine("Active Fragment Sets: ${incomingFragments.size}")
                appendLine("Fragment Size Threshold: $FRAGMENT_SIZE_THRESHOLD bytes")
                appendLine("Max Fragment Size: $MAX_FRAGMENT_SIZE bytes")
                appendLine("Global Buffered Bytes: $globalBufferedBytes")

                fragmentMetadata.forEach { (fragmentID, metadata) ->
                    val received = incomingFragments[fragmentID]?.size ?: 0
                    val ageSeconds = (clockMs() - metadata.startedAtMs) / 1000
                    val bytes = fragmentCumulativeSize[fragmentID] ?: 0
                    appendLine("  - $fragmentID: $received/${metadata.totalFragments} fragments, bytes=$bytes, type: ${metadata.originalType}, age: ${ageSeconds}s")
                }
            }
        }
    }
    
    /**
     * Demand-driven cleanup of old fragments: suspends with zero wakeups while idle.
     */
    private fun startPeriodicCleanup() {
        managerScope.launch {
            while (isActive) {
                if (fragmentMetadata.isEmpty()) {
                    cleanupWakeup.receive()
                    continue
                }
                delay(CLEANUP_INTERVAL)
                cleanupOldFragments()
            }
        }
    }
    
    /**
     * Clear all fragments
     */
    fun clearAllFragments() {
        synchronized(fragmentStateLock) {
            incomingFragments.clear()
            fragmentMetadata.clear()
            fragmentCumulativeSize.clear()
            fragmentEntryCount.clear()
            globalBufferedBytes = 0L
        }
    }
    
    /**
     * Shutdown the manager
     */
    fun shutdown() {
        managerScope.cancel()
        clearAllFragments()
    }
}

/**
 * Delegate interface for fragment manager callbacks
 */
interface FragmentManagerDelegate {
    fun onPacketReassembled(packet: BitchatPacket)
}
