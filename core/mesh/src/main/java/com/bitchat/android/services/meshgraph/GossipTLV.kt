package com.bitchat.android.services.meshgraph

import android.util.Log
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.hexSlice

/**
 * Gossip TLV helpers for embedding direct neighbor peer IDs in ANNOUNCE payloads.
 * Uses compact TLV: [type=0x04][len=1 byte][value=N*8 bytes of peerIDs]
 */
object GossipTLV {
    // TLV type for a compact list of direct neighbor peerIDs (each 8 bytes)
    const val DIRECT_NEIGHBORS_TYPE: UByte = 0x04u

    /**
     * Encode up to 10 unique peerIDs (hex string up to 16 chars) as TLV value.
     */
    fun encodeNeighbors(peerIDs: List<String>): ByteArray {
        val unique = peerIDs.distinct().take(10)
        val valueBytes = ByteArray(unique.size * 8)
        var offset = 0
        for (id in unique) {
            writePeerId(id, valueBytes, offset)
            offset += 8
        }
        if (valueBytes.size > 255) {
            Log.w("GossipTLV", "Neighbors value exceeds 255, truncating")
        }
        val tlv = ByteArray(2 + valueBytes.size)
        tlv[0] = DIRECT_NEIGHBORS_TYPE.toByte()
        tlv[1] = valueBytes.size.toByte()
        valueBytes.copyInto(tlv, destinationOffset = 2)
        return tlv
    }

    /**
     * Scan a TLV-encoded announce payload and extract neighbor peerIDs.
     * Returns null if the TLV is not present at all; returns an empty list if present with length 0.
     */
    fun decodeNeighborsFromAnnouncementPayload(payload: ByteArray): List<String>? {
        val result = mutableListOf<String>()
        var offset = 0
        while (offset + 2 <= payload.size) {
            val type = payload[offset].toUByte()
            val len = payload[offset + 1].toUByte().toInt()
            offset += 2
            if (offset + len > payload.size) break
            val valueStart = offset
            offset += len

            if (type == DIRECT_NEIGHBORS_TYPE) {
                var pos = valueStart
                while (pos + 8 <= offset) {
                    result.add(payload.hexSlice(pos, pos + 8))
                    pos += 8
                }
                return result
            }
        }
        // Not present
        return null
    }

    private fun writePeerId(hexString: String, dest: ByteArray, destOffset: Int) {
        val end = destOffset + 8
        for (i in destOffset until end) dest[i] = 0
        val limit = minOf(hexString.length, 16)
        var idx = 0
        var out = destOffset
        while (idx + 1 < limit && out < end) {
            val hi = hexNibbleOrNegative(hexString[idx])
            val lo = hexNibbleOrNegative(hexString[idx + 1])
            dest[out] = if (hi < 0 || lo < 0) 0 else ((hi shl 4) or lo).toByte()
            out++
            idx += 2
        }
    }
}
