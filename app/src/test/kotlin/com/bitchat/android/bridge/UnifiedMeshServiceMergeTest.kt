package com.bitchat.android.bridge

import com.bitchat.android.mesh.peer.PeerInfo
import com.bitchat.android.mesh.peer.mergeTransportPeerInfo
import com.bitchat.android.model.PeerCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UnifiedMeshServiceMergeTest {

    private val noiseKey = ByteArray(32) { 0x11 }
    private val signingKey = ByteArray(32) { 0x22 }

    private fun peer(
        capabilities: PeerCapabilities?,
        hasVerifiedAnnouncement: Boolean = true,
        verifiedAnnouncementAtMs: Long = 0L,
        bridgeGeohash: String? = null
    ): PeerInfo = PeerInfo(
        id = "1122334455667788",
        nickname = "alice",
        isConnected = true,
        isDirectConnection = true,
        noisePublicKey = noiseKey.copyOf(),
        signingPublicKey = signingKey.copyOf(),
        isVerifiedNickname = true,
        hasVerifiedAnnouncement = hasVerifiedAnnouncement,
        verifiedAnnouncementNoisePublicKey = if (hasVerifiedAnnouncement) noiseKey.copyOf() else null,
        lastSeen = 1_700_000_000_000L,
        capabilities = capabilities,
        bridgeGeohash = bridgeGeohash,
        verifiedAnnouncementAtMs = verifiedAnnouncementAtMs
    )

    @Test
    fun fresherSecondaryPreservesNullCapabilitiesWhenBothTransportsLackCapabilities() {
        val primary = peer(
            capabilities = null,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 1_000L,
            bridgeGeohash = null
        )
        val secondary = peer(
            capabilities = null,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 2_000L,
            bridgeGeohash = "u4pruy"
        )

        val merged = mergeTransportPeerInfo(primary, secondary)
        assertNotNull(merged)
        assertNull(
            "Both-null capabilities must stay null rather than coercing to PeerCapabilities.NONE",
            merged?.capabilities
        )
        assertEquals("u4pruy", merged?.bridgeGeohash)
        assertEquals(2_000L, merged?.verifiedAnnouncementAtMs)
    }

    @Test
    fun unverifiedPrimaryPreservesNullCapabilitiesWhenBothTransportsLackCapabilities() {
        val primary = peer(
            capabilities = null,
            hasVerifiedAnnouncement = false,
            verifiedAnnouncementAtMs = 0L
        )
        val secondary = peer(
            capabilities = null,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 2_000L,
            bridgeGeohash = "u4pruy"
        )

        val merged = mergeTransportPeerInfo(primary, secondary)
        assertNotNull(merged)
        assertNull(merged?.capabilities)
        assertEquals("u4pruy", merged?.bridgeGeohash)
    }

    @Test
    fun fresherSecondaryReplacesDynamicBitsWhilePreservingPrimaryStaticCapabilities() {
        val primary = peer(
            capabilities = PeerCapabilities(
                PeerCapabilities.PRIVATE_MEDIA.rawValue or PeerCapabilities.GATEWAY.rawValue
            ),
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 1_000L,
            bridgeGeohash = "u4pruy"
        )
        val secondaryOff = peer(
            capabilities = null,
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 2_000L,
            bridgeGeohash = null
        )

        val mergedOff = mergeTransportPeerInfo(primary, secondaryOff)
        assertEquals(PeerCapabilities.PRIVATE_MEDIA, mergedOff?.capabilities)
        assertNull(mergedOff?.bridgeGeohash)

        val secondaryOn = peer(
            capabilities = PeerCapabilities(
                PeerCapabilities.GATEWAY.rawValue or PeerCapabilities.BRIDGE.rawValue
            ),
            hasVerifiedAnnouncement = true,
            verifiedAnnouncementAtMs = 3_000L,
            bridgeGeohash = "ezs42e"
        )
        val mergedOn = mergeTransportPeerInfo(mergedOff, secondaryOn)
        assertEquals(
            PeerCapabilities(
                PeerCapabilities.PRIVATE_MEDIA.rawValue or
                    PeerCapabilities.GATEWAY.rawValue or
                    PeerCapabilities.BRIDGE.rawValue
            ),
            mergedOn?.capabilities
        )
        assertEquals("ezs42e", mergedOn?.bridgeGeohash)
    }
}
