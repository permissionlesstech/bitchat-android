package com.bitchat.android.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.UUID

class PrivateMediaMessageIdentityTest {

    private val alice = "0011223344556677"
    private val bob = "8899aabbccddeeff"

    @Test
    fun `matches the iOS version one golden vector`() {
        assertEquals(
            "media-910bd42c65060ab76bb6406f220c4516",
            PrivateMediaMessageIdentity.stableID(
                senderPeerID = alice,
                recipientPeerID = bob,
                fileName = "img_20260725_105708_1CC2760D-76AA-40C3-8013-C7FAA6C2EF99.jpg"
            )
        )
    }

    @Test
    fun `peer IDs are compared without case`() {
        val name = "img_20260725_105708_1CC2760D-76AA-40C3-8013-C7FAA6C2EF99.jpg"
        assertEquals(
            PrivateMediaMessageIdentity.stableID(alice, bob, name),
            PrivateMediaMessageIdentity.stableID(alice.uppercase(), bob.uppercase(), name)
        )
    }

    @Test
    fun `names without enough randomness get no shared ID`() {
        listOf(
            null,
            "",
            "photo.jpg",
            "img_1700000000000.jpg",
            "voice_20260725_105708.m4a",
            "img_11111111-1111-1111-1111-111111111111.pdf",
            "voice_11111111-1111-1111-1111-111111111111.mp3",
            "dir/img_11111111-1111-1111-1111-111111111111.jpg",
        ).forEach { assertNull(it, PrivateMediaMessageIdentity.stableID(alice, bob, it)) }
    }

    @Test
    fun `photos, voice notes and live voice notes get one`() {
        listOf(
            "img_11111111-1111-1111-1111-111111111111.jpeg",
            "voice_20260725_105708_11111111-1111-1111-1111-111111111111.m4a",
            "voice_0011223344556677.m4a",
            // Swift's split drops the empty piece after a trailing underscore.
            "img_11111111-1111-1111-1111-111111111111_.jpg",
        ).forEach { assertNotNull(it, PrivateMediaMessageIdentity.stableID(alice, bob, it)) }
    }

    @Test
    fun `each direction has its own ID`() {
        val name = "voice_0011223344556677.m4a"
        assertFalse(
            PrivateMediaMessageIdentity.stableID(alice, bob, name) ==
                PrivateMediaMessageIdentity.stableID(bob, alice, name)
        )
    }

    @Test
    fun `outgoing names are in UTC with an upper-case UUID, like iOS`() {
        val uuid = UUID.fromString("1cc2760d-76aa-40c3-8013-c7faa6c2ef99")
        val at = 1_784_976_828_000L // 2026-07-25 10:53:48 UTC
        assertEquals(
            "img_20260725_105348_1CC2760D-76AA-40C3-8013-C7FAA6C2EF99.jpg",
            OutgoingMediaFileName.image(at, uuid)
        )
        assertEquals(
            "voice_20260725_105348_1CC2760D-76AA-40C3-8013-C7FAA6C2EF99.m4a",
            OutgoingMediaFileName.voiceNote(at, uuid)
        )
        assertNotNull(PrivateMediaMessageIdentity.stableID(alice, bob, OutgoingMediaFileName.image()))
        assertNotNull(PrivateMediaMessageIdentity.stableID(alice, bob, OutgoingMediaFileName.voiceNote()))
    }

    @Test
    fun `private photos and voice notes with a shared ID can be reacted to, other media cannot`() {
        val id = PrivateMediaMessageIdentity.stableID(alice, bob, OutgoingMediaFileName.image())!!
        assertTrue(PrivateMediaMessageIdentity.isStableID(id))

        fun media(id: String, type: BitchatMessageType, isPrivate: Boolean) = BitchatMessage(
            id = id,
            sender = "alice",
            content = "/synthetic/path",
            type = type,
            timestamp = Date(0),
            isPrivate = isPrivate,
            senderPeerID = alice
        )

        assertEquals(id, ReactionTargets.targetID(media(id, BitchatMessageType.Image, true)))
        assertEquals(id, ReactionTargets.targetID(media(id, BitchatMessageType.Audio, true)))
        assertNull(ReactionTargets.targetID(media("RANDOM-ID", BitchatMessageType.Image, true)))
        assertNull(ReactionTargets.targetID(media(id, BitchatMessageType.Image, false)))
    }
}
