package com.bitchat.android.mesh

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.model.FragmentPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Random

@RunWith(RobolectricTestRunner::class)
class FragmentManagerTest {

    private lateinit var fragmentManager: FragmentManager
    private val senderID = "1122334455667788"
    private val recipientID = "8877665544332211"

    @Before
    fun setup() {
        fragmentManager = FragmentManager()
    }

    @Test
    fun `test fragmentation without route`() {
        // Create a large payload (e.g., 1000 bytes)
        val payload = ByteArray(1000)
        Random().nextBytes(payload)

        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = 7u,
            route = null
        )

        val fragments = fragmentManager.createFragments(packet)

        assertTrue("Should create multiple fragments", fragments.size > 1)
        
        // Verify each fragment fits in MTU (512)
        for (fragment in fragments) {
            val encodedSize = fragment.toBinaryData()?.size ?: 0
            assertTrue("Fragment encoded size should be <= 512, was $encodedSize", encodedSize <= 512)
            
            // Inspect the payload data size
            val fragmentPayload = FragmentPayload.decode(fragment.payload)
            assertNotNull(fragmentPayload)
        }
    }

    @Test
    fun `test fragmentation with route`() {
        // Create a large payload
        val payload = ByteArray(1000)
        Random().nextBytes(payload)
        
        // Create a fake route (3 hops)
        val route = listOf(
            hexStringToByteArray("AABBCCDDEEFF0011"),
            hexStringToByteArray("1100FFEEDDCCBBAA"),
            hexStringToByteArray("1234567890ABCDEF")
        )

        val packet = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = 7u,
            route = route
        )

        val fragments = fragmentManager.createFragments(packet)

        assertTrue("Should create multiple fragments", fragments.size > 1)

        // Verify fragments retain the route and version 2
        for (fragment in fragments) {
            assertEquals("Fragment version should be 2", 2u.toUByte(), fragment.version)
            assertEquals("Fragment should have the route", route.size, fragment.route?.size)
            
            val encodedSize = fragment.toBinaryData()?.size ?: 0
            assertTrue("Fragment encoded size should be <= 512, was $encodedSize", encodedSize <= 512)
        }
    }
    
    @Test
    fun `test fragmentation size difference with and without route`() {
        // This test specifically checks if the dynamic calculation logic works 
        // by observing that fragments with routes carry less data payload per fragment
        
        val payload = ByteArray(2000) // Large enough to ensure full fragments
        Random().nextBytes(payload)
        
        // 1. Without route
        val packetNoRoute = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = 7u,
            route = null
        )
        val fragmentsNoRoute = fragmentManager.createFragments(packetNoRoute)
        val firstFragPayloadNoRoute = FragmentPayload.decode(fragmentsNoRoute[0].payload)
        val dataSizeNoRoute = firstFragPayloadNoRoute?.data?.size ?: 0
        
        // 2. With large route (e.g., 5 hops)
        val route = List(5) { hexStringToByteArray("000000000000000$it") }
        val packetWithRoute = BitchatPacket(
            version = 2u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = 7u,
            route = route
        )
        val fragmentsWithRoute = fragmentManager.createFragments(packetWithRoute)
        val firstFragPayloadWithRoute = FragmentPayload.decode(fragmentsWithRoute[0].payload)
        val dataSizeWithRoute = firstFragPayloadWithRoute?.data?.size ?: 0
        
        println("Data size without route: $dataSizeNoRoute")
        println("Data size with route: $dataSizeWithRoute")
        
        assertTrue("Data payload should be smaller with route", dataSizeWithRoute < dataSizeNoRoute)
        
        // Rough verification of the math:
        // 5 hops * 8 bytes = 40 bytes extra.
        // Plus v2 header overhead differences.
        // The difference should be roughly 40+ bytes.
        assertTrue("Difference should be significant", (dataSizeNoRoute - dataSizeWithRoute) >= 40)
    }

    @Test
    fun `test reassembly`() {
        val originalPayload = ByteArray(1500)
        Random().nextBytes(originalPayload)
        
        val originalPacket = BitchatPacket(
            version = 1u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = originalPayload,
            ttl = 7u
        )
        
        val fragments = fragmentManager.createFragments(originalPacket)
        
        var reassembledPacket: BitchatPacket? = null
        
        // Feed fragments back into FragmentManager
        // Note: FragmentManager stores state in incomingFragments
        
        for (fragment in fragments) {
            val result = fragmentManager.handleFragment(fragment)
            if (result != null) {
                reassembledPacket = result
            }
        }
        
        assertNotNull("Should have reassembled packet", reassembledPacket)
        assertEquals("Type should match", originalPacket.type, reassembledPacket!!.type)
        assertEquals("Payload size should match", originalPacket.payload.size, reassembledPacket.payload.size)
        assertTrue("Payload content should match", originalPacket.payload.contentEquals(reassembledPacket.payload))
    }

    @Test
    fun `inbound fragment set above 256 is rejected`() {
        val payload = FragmentPayload(
            fragmentID = ByteArray(8) { 1 },
            index = 0,
            total = 257,
            originalType = MessageType.NOISE_ENCRYPTED.value,
            data = byteArrayOf(1)
        ).encode()
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = 1u,
            payload = payload,
            ttl = 7u
        )

        assertNull(fragmentManager.handleFragment(packet))
    }

    @Test
    fun `fragment payload refuses UInt16 truncation`() {
        assertThrows(IllegalArgumentException::class.java) {
            FragmentPayload(
                fragmentID = ByteArray(8) { 2 },
                index = 0,
                total = 65_536,
                originalType = MessageType.NOISE_ENCRYPTED.value,
                data = byteArrayOf(1)
            ).encode()
        }
    }

    @Test
    fun `generic public packet retains a 257 fragment outbound plan`() {
        val randomPayload = ByteArray(180 * 1024).also { Random(0xB17C4A7).nextBytes(it) }

        fun plan(contentSize: Int): List<BitchatPacket> = fragmentManager.createFragments(
            BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = hexStringToByteArray(senderID),
                recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
                timestamp = 1u,
                payload = randomPayload.copyOf(contentSize),
                signature = ByteArray(64) { 7 },
                ttl = 7u
            )
        )

        var low = 1
        var high = randomPayload.size
        while (low < high) {
            val mid = low + (high - low) / 2
            if (plan(mid).size >= 257) high = mid else low = mid + 1
        }

        assertEquals(257, plan(low).size)
    }

    /**
     * pad() declines any request needing more than 255 bytes and
     * optimalBlockSize() returns the input size unchanged above 2048, so frames
     * of 513-768, 1009-1792 and >=2033 bytes are emitted unpadded. The frame
     * then ends with the last byte of the signature, which is uniformly random,
     * and a value of 0x01 reads as a one-byte PKCS#7 pad.
     */
    @Test
    fun `an unpadded frame keeps every byte through fragmentation`() {
        for (payloadSize in listOf(600, 1500, 2400)) {
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.MESSAGE.value,
                senderID = hexStringToByteArray(senderID),
                recipientID = hexStringToByteArray(recipientID),
                timestamp = 1u,
                payload = ByteArray(payloadSize).also { Random(payloadSize.toLong()).nextBytes(it) },
                signature = ByteArray(64) { index -> if (index == 63) 0x01 else 0x7F },
                ttl = 7u
            )

            val frame = packet.toBinaryData(padding = false)!!
            val padded = packet.toBinaryData()!!
            assertEquals("frame of $payloadSize should not be padded", frame.size, padded.size)

            val fragments = fragmentManager.createFragments(packet)
            assertTrue("frame of $payloadSize should fragment", fragments.size > 1)

            val reassembled = fragments
                .map { FragmentPayload.decode(it.payload)!!.data }
                .reduce { acc, next -> acc + next }
            assertArrayEquals(
                "fragments of a $payloadSize-byte payload must carry the whole frame",
                frame,
                reassembled
            )
        }
    }

    /** A frame that really was padded must still fragment unpadded. */
    @Test
    fun `a padded frame is fragmented without its padding`() {
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = 1u,
            payload = ByteArray(900).also { Random(900).nextBytes(it) },
            signature = ByteArray(64) { 0x7F },
            ttl = 7u
        )

        val frame = packet.toBinaryData(padding = false)!!
        assertTrue("frame should be padded", packet.toBinaryData()!!.size > frame.size)

        val reassembled = fragmentManager.createFragments(packet)
            .map { FragmentPayload.decode(it.payload)!!.data }
            .reduce { acc, next -> acc + next }
        assertArrayEquals(frame, reassembled)
    }

    private fun hexStringToByteArray(hexString: String): ByteArray {
        val result = ByteArray(8)
        for (i in 0 until 8) {
            val byteStr = hexString.substring(i * 2, i * 2 + 2)
            result[i] = byteStr.toInt(16).toByte()
        }
        return result
    }

    // Injected-fragment hardening. Fragment packets are unauthenticated and
    // both halves of the reassembly key are attacker-choosable, so a stream in
    // flight has to survive a crafted packet aimed at it. Ports the storage
    // rules from permissionlesstech/bitchat#1515.

    /** A real packet, fragmented the way the sender would fragment it. */
    private fun honestStream(): Pair<BitchatPacket, List<BitchatPacket>> {
        val payload = ByteArray(1200) { (it % 251).toByte() }
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = hexStringToByteArray(recipientID),
            timestamp = 1u,
            payload = payload,
            ttl = 7u
        )
        val fragments = fragmentManager.createFragments(packet)
        assertTrue("Need a multi-fragment stream", fragments.size >= 3)
        return packet to fragments
    }

    /** Same stream key as [honest], but attacker-chosen contents. */
    private fun injected(
        honest: BitchatPacket,
        index: Int,
        total: Int,
        data: ByteArray,
        originalType: UByte
    ): BitchatPacket {
        val decoded = FragmentPayload.decode(honest.payload)!!
        return honest.copy(
            payload = FragmentPayload(
                fragmentID = decoded.fragmentID,
                index = index,
                total = total,
                originalType = originalType,
                data = data
            ).encode()
        )
    }

    private fun feedAllButLast(fragments: List<BitchatPacket>) {
        fragments.dropLast(1).forEach {
            assertNull("No fragment before the last should complete", fragmentManager.handleFragment(it))
        }
    }

    private fun assertCompletes(original: BitchatPacket, last: BitchatPacket) {
        val reassembled = fragmentManager.handleFragment(last)
        assertNotNull("The honest stream must still complete", reassembled)
        assertTrue(
            "Reassembled payload must be the honest bytes",
            original.payload.contentEquals(reassembled!!.payload)
        )
    }

    @Test
    fun `a conflicting total is rejected without destroying the stream`() {
        val (original, fragments) = honestStream()
        feedAllButLast(fragments)

        val decoded = FragmentPayload.decode(fragments[0].payload)!!
        assertNull(
            fragmentManager.handleFragment(
                injected(fragments[0], index = 0, total = decoded.total - 1,
                         data = ByteArray(4), originalType = decoded.originalType)
            )
        )

        assertCompletes(original, fragments.last())
    }

    @Test
    fun `a conflicting original type is rejected without destroying the stream`() {
        val (original, fragments) = honestStream()
        feedAllButLast(fragments)

        val decoded = FragmentPayload.decode(fragments[0].payload)!!
        assertNull(
            fragmentManager.handleFragment(
                injected(fragments[0], index = 0, total = decoded.total,
                         data = ByteArray(4), originalType = MessageType.ANNOUNCE.value)
            )
        )

        assertCompletes(original, fragments.last())
    }

    @Test
    fun `an index already held keeps its first bytes`() {
        val (original, fragments) = honestStream()
        feedAllButLast(fragments)

        // Same stream, same index, different bytes: last-wins would swap the
        // real sender's bytes out from under the reassembly.
        val decoded = FragmentPayload.decode(fragments[0].payload)!!
        assertNull(
            fragmentManager.handleFragment(
                injected(fragments[0], index = 0, total = decoded.total,
                         data = ByteArray(decoded.data.size) { 0x66 },
                         originalType = decoded.originalType)
            )
        )

        assertCompletes(original, fragments.last())
    }

    @Test
    fun `an identical duplicate is still accepted`() {
        // Duplicate delivery is normal in a mesh; only a *differing* duplicate
        // is an attack, so redelivery must not be turned into a rejection.
        val (original, fragments) = honestStream()
        feedAllButLast(fragments)

        assertNull(fragmentManager.handleFragment(fragments[0]))

        assertCompletes(original, fragments.last())
    }

    @Test
    fun `an oversized fragment cannot wipe an assembly it did not start`() {
        val (original, fragments) = honestStream()
        feedAllButLast(fragments)

        val decoded = FragmentPayload.decode(fragments[0].payload)!!
        val oversized = ByteArray(
            com.bitchat.android.util.AppConstants.Fragmentation.MAX_FRAGMENT_TOTAL_BYTES + 1
        )
        assertNull(
            fragmentManager.handleFragment(
                injected(fragments[0], index = decoded.total - 1, total = decoded.total,
                         data = oversized, originalType = decoded.originalType)
            )
        )

        assertCompletes(original, fragments.last())
    }

    @Test
    fun `large signed frame whose signature looks like padding survives reassembly`() {
        // Frames beyond the largest padding block are sent unpadded. A signature ending in bytes
        // that form valid PKCS#7 padding (here 0x02 0x02) must not be stripped before fragmenting.
        val payload = ByteArray(36_000).also { Random(7).nextBytes(it) }
        val signature = ByteArray(64) { 0x11 }.also {
            it[62] = 0x02
            it[63] = 0x02
        }
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = ByteArray(8) { 0xFF.toByte() },
            timestamp = 1_700_000_000_000uL,
            payload = payload,
            signature = signature,
            ttl = 7u
        )

        val fragments = fragmentManager.createFragments(packet, 256)
        assertTrue(fragments.size > 1)
        var reassembled: BitchatPacket? = null
        fragments.forEach { fragment ->
            val wire = BitchatPacket.fromBinaryData(fragment.toBinaryData()!!)!!
            fragmentManager.handleFragment(wire)?.let { reassembled = it }
        }

        val result = reassembled
        assertNotNull(result)
        assertTrue(result!!.payload.contentEquals(payload))
        assertTrue(result.signature!!.contentEquals(signature))
    }

    @Test
    fun `1 MiB v2 file transfer above 256 fragments round-trips through reassembly`() {
        val payload = ByteArray(1024 * 1024).also { Random(0x5A17).nextBytes(it) }
        val original = BitchatPacket(
            version = 2u,
            type = MessageType.FILE_TRANSFER.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = com.bitchat.android.protocol.SpecialRecipients.BROADCAST,
            timestamp = 1u,
            payload = payload,
            signature = ByteArray(64) { 0x33 },
            ttl = 7u
        )

        val fragments = fragmentManager.createFragments(
            packet = original,
            maxFragments = com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS,
            maxFrameBytes = com.bitchat.android.protocol.PacketPayloadLimits.maxFrameBytes(original.type)
        )
        assertTrue("1 MiB file must require >256 fragments, got ${fragments.size}", fragments.size > 2_000)
        assertTrue(
            "1 MiB file must stay within iOS 10,000 fragment cap",
            fragments.size <= com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS
        )

        feedAllButLast(fragments)
        assertCompletes(original, fragments.last())
        assertEquals(0L, fragmentManager.globalBufferedBytesForTesting())
    }

    @Test
    fun `fragment count boundary accepts 10000 and rejects 10001`() {
        val idAccepted = ByteArray(8) { 0x11 }
        val accepted = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(
                fragmentID = idAccepted,
                index = 0,
                total = com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS,
                originalType = MessageType.FILE_TRANSFER.value,
                data = byteArrayOf(0x01)
            ).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(accepted))
        assertEquals(
            1L + com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES,
            fragmentManager.globalBufferedBytesForTesting()
        )

        val idRejected = ByteArray(8) { 0x12 }
        val rejected = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(
                fragmentID = idRejected,
                index = 0,
                total = com.bitchat.android.util.AppConstants.Fragmentation.MAX_REASSEMBLY_FRAGMENTS + 1,
                originalType = MessageType.FILE_TRANSFER.value,
                data = byteArrayOf(0x01)
            ).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(rejected))
        assertEquals(
            1L + com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES,
            fragmentManager.globalBufferedBytesForTesting()
        )
    }

    @Test
    fun `nested fragment claiming originalType FRAGMENT is rejected`() {
        val nested = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(
                fragmentID = ByteArray(8) { 0x22 },
                index = 0,
                total = 2,
                originalType = MessageType.FRAGMENT.value,
                data = byteArrayOf(0x01, 0x02)
            ).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(nested))
        assertEquals(0L, fragmentManager.globalBufferedBytesForTesting())
    }

    @Test
    fun `non-media fragment stream is bounded by its per-type frame ceiling`() {
        val announceCap = com.bitchat.android.protocol.PacketPayloadLimits.maxFrameBytes(MessageType.ANNOUNCE.value)
        val fragId = ByteArray(8) { 0x33 }
        val firstChunk = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(
                fragmentID = fragId,
                index = 0,
                total = 2,
                originalType = MessageType.ANNOUNCE.value,
                data = ByteArray(announceCap) { 0x41 }
            ).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(firstChunk))
        assertTrue(fragmentManager.globalBufferedBytesForTesting() > announceCap.toLong())

        // One byte past announceCap must be rejected without crashing or growing the set.
        val before = fragmentManager.globalBufferedBytesForTesting()
        val overflowChunk = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(
                fragmentID = fragId,
                index = 1,
                total = 2,
                originalType = MessageType.ANNOUNCE.value,
                data = byteArrayOf(0x42)
            ).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(overflowChunk))
        assertEquals(before, fragmentManager.globalBufferedBytesForTesting())
    }

    @Test
    fun `reassembled packet whose inner type differs from claimed originalType is dropped and freed`() {
        val innerAnnounce = BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = ByteArray(800) { (it % 251).toByte() },
            ttl = 7u
        )
        val encoded = innerAnnounce.toBinaryData(padding = false)!!
        val half = encoded.size / 2
        val fragId = ByteArray(8) { 0x44 }
        val f0 = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(fragId, 0, 2, MessageType.FILE_TRANSFER.value, encoded.copyOfRange(0, half)).encode(),
            ttl = 7u
        )
        val f1 = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(fragId, 1, 2, MessageType.FILE_TRANSFER.value, encoded.copyOfRange(half, encoded.size)).encode(),
            ttl = 7u
        )

        assertNull(fragmentManager.handleFragment(f0))
        assertNull(fragmentManager.handleFragment(f1))
        assertEquals("Completed spoofed set must be freed immediately", 0L, fragmentManager.globalBufferedBytesForTesting())
    }

    @Test
    fun `map entry overhead bounds tiny-fragment floods and releases cleanly on clear`() {
        val overhead = com.bitchat.android.util.AppConstants.Fragmentation.FRAGMENT_MAP_ENTRY_OVERHEAD_BYTES
        val maxGlobal = com.bitchat.android.util.AppConstants.Fragmentation.MAX_GLOBAL_FRAGMENT_TOTAL_BYTES
        val perEntryCharge = 1L + overhead
        val fragId = ByteArray(8) { 0x55 }

        // First fragment charges data (1) + entry overhead (64) = 65 bytes.
        val f0 = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(fragId, 0, 10, MessageType.FILE_TRANSFER.value, byteArrayOf(0x01)).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(f0))
        assertEquals(perEntryCharge, fragmentManager.globalBufferedBytesForTesting())

        // Identical duplicate must not add another entry charge.
        assertNull(fragmentManager.handleFragment(f0))
        assertEquals(perEntryCharge, fragmentManager.globalBufferedBytesForTesting())

        // Fill multiple streams with 1-byte fragments until the 4 MiB global cap rejects new entries.
        var acceptedEntries = 1L
        var rejectedByGlobalCap = false
        outer@ for (stream in 1..63) {
            val streamId = ByteArray(8) { if (it == 0) stream.toByte() else 0x5A }
            for (idx in 0 until 2_000) {
                val pkt = BitchatPacket(
                    version = 1u,
                    type = MessageType.FRAGMENT.value,
                    senderID = hexStringToByteArray(senderID),
                    recipientID = null,
                    timestamp = 1u,
                    payload = FragmentPayload(streamId, idx, 10_000, MessageType.FILE_TRANSFER.value, byteArrayOf(0x02)).encode(),
                    ttl = 7u
                )
                val before = fragmentManager.globalBufferedBytesForTesting()
                fragmentManager.handleFragment(pkt)
                if (fragmentManager.globalBufferedBytesForTesting() == before) {
                    rejectedByGlobalCap = true
                    break@outer
                }
                acceptedEntries += 1
            }
        }
        assertTrue("Global cap must stop tiny-fragment map flood", rejectedByGlobalCap)
        assertEquals(acceptedEntries * perEntryCharge, fragmentManager.globalBufferedBytesForTesting())
        assertTrue(fragmentManager.globalBufferedBytesForTesting() <= maxGlobal)
        assertTrue(fragmentManager.globalBufferedBytesForTesting() + perEntryCharge > maxGlobal)

        fragmentManager.clearAllFragments()
        assertEquals(0L, fragmentManager.globalBufferedBytesForTesting())
    }

    @Test
    fun `sliding inactivity timeout keeps active long transfer alive past 30s but reaps stalled duplicates`() {
        var nowMs = 1_000L
        val timedManager = FragmentManager { nowMs }
        try {
            val payload = ByteArray(1_600) { (it % 251).toByte() }
            val original = BitchatPacket(
                version = 2u,
                type = MessageType.FILE_TRANSFER.value,
                senderID = hexStringToByteArray(senderID),
                recipientID = hexStringToByteArray(recipientID),
                timestamp = 1u,
                payload = payload,
                ttl = 7u
            )
            val fragments = timedManager.createFragments(original)
            assertTrue("Need at least 4 fragments", fragments.size >= 4)

            // Deliver fragments spaced 15s apart (>45s total wall time > 30s timeout).
            for (i in 0 until fragments.size - 1) {
                assertNull(timedManager.handleFragment(fragments[i]))
                nowMs += 15_000L
                timedManager.cleanupOldFragments()
            }
            val completed = timedManager.handleFragment(fragments.last())
            assertNotNull("Active transfer making progress must not expire after 30s total", completed)
            assertTrue(original.payload.contentEquals(completed!!.payload))

            // Start a second stream, stall it, and replay fragment 0 every 15s — duplicates must NOT refresh timeout.
            val stalledFragments = timedManager.createFragments(original)
            assertNull(timedManager.handleFragment(stalledFragments[0]))
            nowMs += 20_000L
            assertNull(timedManager.handleFragment(stalledFragments[0])) // duplicate
            timedManager.cleanupOldFragments()
            assertTrue("Still under 30s since first fragment", timedManager.globalBufferedBytesForTesting() > 0L)

            nowMs += 15_000L // 35s since last new fragment, only 15s since duplicate
            timedManager.cleanupOldFragments()
            assertEquals("Stalled stream must expire even if duplicates were replayed", 0L, timedManager.globalBufferedBytesForTesting())

            // Slow-loris stream dripping one new chunk every 20s must still be reaped after 5 minutes total.
            val slowId = ByteArray(8) { 0x77 }
            val startMs = nowMs
            var idx = 0
            while (nowMs - startMs <= com.bitchat.android.util.AppConstants.Fragmentation.MAX_ASSEMBLY_LIFETIME_MS) {
                val pkt = BitchatPacket(
                    version = 1u,
                    type = MessageType.FRAGMENT.value,
                    senderID = hexStringToByteArray(senderID),
                    recipientID = null,
                    timestamp = 1u,
                    payload = FragmentPayload(slowId, idx++, 10_000, MessageType.FILE_TRANSFER.value, byteArrayOf(0x01)).encode(),
                    ttl = 7u
                )
                assertNull(timedManager.handleFragment(pkt))
                nowMs += 20_000L
            }
            assertTrue("Slow-loris set is buffered before cleanup", timedManager.globalBufferedBytesForTesting() > 0L)
            timedManager.cleanupOldFragments()
            assertEquals(
                "Slow-loris stream exceeding max assembly lifetime must be reaped",
                0L,
                timedManager.globalBufferedBytesForTesting()
            )
        } finally {
            timedManager.shutdown()
        }
    }

    @Test
    fun `undecodable completed fragment set releases global buffer immediately`() {
        val fragId = ByteArray(8) { 0x66 }
        val garbage = byteArrayOf(0x7F, 0x00, 0x01, 0x02) // invalid version 0x7F
        val f0 = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(fragId, 0, 2, MessageType.FILE_TRANSFER.value, garbage.copyOfRange(0, 2)).encode(),
            ttl = 7u
        )
        val f1 = BitchatPacket(
            version = 1u,
            type = MessageType.FRAGMENT.value,
            senderID = hexStringToByteArray(senderID),
            recipientID = null,
            timestamp = 1u,
            payload = FragmentPayload(fragId, 1, 2, MessageType.FILE_TRANSFER.value, garbage.copyOfRange(2, 4)).encode(),
            ttl = 7u
        )
        assertNull(fragmentManager.handleFragment(f0))
        assertTrue(fragmentManager.globalBufferedBytesForTesting() > 0L)
        assertNull(fragmentManager.handleFragment(f1))
        assertEquals(0L, fragmentManager.globalBufferedBytesForTesting())
    }
}
