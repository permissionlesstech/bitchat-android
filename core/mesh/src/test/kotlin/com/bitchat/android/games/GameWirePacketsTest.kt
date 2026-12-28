package com.bitchat.android.games

import com.bitchat.android.mesh.MeshGamesTraffic
import com.bitchat.android.mesh.MeshGamesTrafficHandler
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.PacketPayloadLimits
import com.bitchat.android.sync.SyncTypeFlags
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameWirePacketsTest {

    @After
    fun tearDown() {
        MeshGamesTraffic.handler = null
    }

    @Test
    fun `mpm games capability bit encodes canonically as bit 11`() {
        assertEquals(1L shl 11, PeerCapabilities.MPM_GAMES.rawValue)
        assertArrayEquals(byteArrayOf(0x00, 0x08), PeerCapabilities.MPM_GAMES.encoded())
        assertTrue(PeerCapabilities.DYNAMIC_RUNTIME_MASK.contains(PeerCapabilities.MPM_GAMES))

        // Without handler (e.g., Wear OS), LOCAL_SUPPORTED stays unchanged
        assertEquals(
            PeerCapabilities.LOCAL_SUPPORTED,
            MeshGamesTraffic.effectiveCapabilities(PeerCapabilities.LOCAL_SUPPORTED)
        )

        // With handler active (phone), bit 11 is merged
        MeshGamesTraffic.handler = object : MeshGamesTrafficHandler {
            override fun onGameSignal(peerID: String, remoteStaticKey: ByteArray, payload: ByteArray, timestampMs: Long) = Unit
            override fun onGameBroadcast(peerID: String, payload: ByteArray, hopCount: Int, timestampMs: Long) = true
            override fun onPeerReady(peerID: String) = Unit
            override fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement) = Unit
        }
        val effective = MeshGamesTraffic.effectiveCapabilities(PeerCapabilities.LOCAL_SUPPORTED)
        assertTrue(effective.contains(PeerCapabilities.MPM_GAMES))
        assertTrue(effective.contains(PeerCapabilities.PRIVATE_MEDIA))
        assertTrue(effective.contains(PeerCapabilities.GROUPS))
    }

    @Test
    fun `game signal and broadcast protocol types obey payload limits and sync exclusion`() {
        assertEquals(0x22u.toUByte(), NoisePayloadType.GAME_SIGNAL.value)
        assertEquals(NoisePayloadType.GAME_SIGNAL, NoisePayloadType.fromValue(0x22u))
        assertEquals(0x2Eu.toUByte(), MessageType.GAME_BROADCAST.value)
        assertEquals(MessageType.GAME_BROADCAST, MessageType.fromValue(0x2Eu))
        assertEquals(4 * 1024, PacketPayloadLimits.maxPayloadBytes(MessageType.GAME_BROADCAST.value))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.GAME_BROADCAST))
        assertFalse(SyncTypeFlags.of(MessageType.GAME_BROADCAST).contains(MessageType.GAME_BROADCAST))

        val wrapped = NoisePayload(NoisePayloadType.GAME_SIGNAL, byteArrayOf(0x01, 0x01)).encode()
        assertEquals(NoisePayloadType.GAME_SIGNAL, NoisePayload.decode(wrapped)?.type)
    }

    @Test
    fun `challenge offer signal round-trips with roster, room key, and commitment`() {
        val matchId = ByteArray(16) { it.toByte() }
        val sha = ByteArray(32) { (it + 10).toByte() }
        val commit = ByteArray(32) { (it + 40).toByte() }
        val roomKey = ByteArray(32) { (it + 70).toByte() }
        val peer1 = ByteArray(8) { 0x11 }
        val peer2 = ByteArray(8) { 0x22 }

        val offer = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CHALLENGE_OFFER,
            matchId = matchId,
            gameSlug = "liars-dice",
            scriptSha256 = sha,
            mode = "mpm_room",
            commitment = commit,
            roomKey = roomKey,
            reasonOrVersion = "1.0.0",
            roster = listOf(
                GameRosterWireEntry("p1", peer1),
                GameRosterWireEntry("p2", peer2)
            )
        )

        val encoded = offer.encode()
        assertNotNull(encoded)
        val decoded = GameSignalPacket.decode(encoded!!)
        assertEquals(offer, decoded)
    }

    @Test
    fun `signal decoder skips unknown TLVs and rejects malformed or duplicate fields`() {
        val base = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CATALOG_QUERY
        ).encode()!!
        // Append unknown TLV 0x7F of length 2
        val withUnknown = base + byteArrayOf(0x7F, 0x00, 0x02, 0x0A, 0x0B)
        assertEquals(GameSignalPacket.Subtype.CATALOG_QUERY, GameSignalPacket.decode(withUnknown)?.subtype)

        // Unknown protocol version rejected
        assertNull(GameSignalPacket.decode(byteArrayOf(0x02, 0x01)))
        // Invalid slug uppercase rejected
        val badSlug = byteArrayOf(0x01, 0x03, 0x02, 0x00, 0x05) + "CHESS".toByteArray()
        assertNull(GameSignalPacket.decode(badSlug))
        // Duplicate matchId rejected
        val m = ByteArray(16) { 1 }
        val dup = byteArrayOf(0x01, 0x04, 0x01, 0x00, 0x10) + m + byteArrayOf(0x01, 0x00, 0x10) + m
        assertNull(GameSignalPacket.decode(dup))
    }

    @Test
    fun `open to play beacon, encrypted room frame, and proximity ping round-trip`() {
        val beacon = GameBroadcastPacket.OpenToPlayBeacon(
            entries = listOf(
                GameCatalogWireEntry("chess", ByteArray(8) { 0x0A }, openToPlay = true),
                GameCatalogWireEntry("mesh-hot-potato", ByteArray(8) { 0x0B }, openToPlay = true)
            ),
            expiresAtMs = 1_766_920_000_000L
        )
        assertEquals(beacon, GameBroadcastPacket.decode(beacon.encode()!!))

        val roomKey = ByteArray(32) { (it * 3).toByte() }
        val matchId = ByteArray(16) { (it + 5).toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val plaintext = """{"type":"move","from":"e2","to":"e4"}""".toByteArray()
        val ciphertext = GameWireConstants.encryptRoomFrame(roomKey, matchId, 7, nonce, plaintext)
        assertNotNull(ciphertext)
        assertArrayEquals(
            plaintext,
            GameWireConstants.decryptRoomFrame(roomKey, matchId, 7, nonce, ciphertext!!)
        )
        // Wrong sequence number fails AAD verification
        assertNull(GameWireConstants.decryptRoomFrame(roomKey, matchId, 8, nonce, ciphertext))

        val frame = GameBroadcastPacket.RoomFrame(matchId, 7, nonce, ciphertext)
        assertEquals(frame, GameBroadcastPacket.decode(frame.encode()!!))

        val token = ByteArray(8) { 0x42 }
        val epoch = 1_766_918_400L
        val mac = GameWireConstants.proximityPingMac(roomKey, matchId, token, epoch)!!
        val ping = GameBroadcastPacket.ProximityPing(matchId, token, epoch, mac)
        assertEquals(ping, GameBroadcastPacket.decode(ping.encode()!!))
    }
}
