package com.bitchat.android.features.voice

import android.app.Application
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.GroupVoiceRoute
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import com.bitchat.android.mesh.MessageHandler
import com.bitchat.android.mesh.MessageHandlerDelegate
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoiseDecryptionResult
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.util.dataFromHexString
import java.io.File
import java.util.Base64
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Live voice spoken into a private group, from the decrypted frame to the conversation. */
@RunWith(RobolectricTestRunner::class)
class GroupLiveVoiceTest {
    private val application: Application = RuntimeEnvironment.getApplication()
    private val noiseKey = ByteArray(32) { 0x0B }
    private val talker = NoisePeerIdentity.derivePeerID(noiseKey)!!
    private val myPeerID = "1111222233334444"
    private val groupID = ByteArray(16) { (0xA0 + it).toByte() }
    private val group = GroupIds.peerID(groupID)
    private val burstID = ByteArray(8) { (it + 1).toByte() }
    private val frame = ByteArray(40) { 0x42 }
    private val delegate = mock<MessageHandlerDelegate>()
    private val handler = MessageHandler(myPeerID, application).also { it.delegate = delegate }
    private val liveVoice = LiveVoiceManager.getInstance(application)
    private val groups = mock<MeshGroupTrafficHandler>()
    /** Recordings with lost parts, for which the whole note would be fetched. */
    private val incomplete = mutableListOf<String>()

    @Before
    fun setUp() {
        AppStateStore.clear()
        liveVoice.reset()
        liveVoice.clearVisibleConversation()
        whenever(delegate.getPeerNickname(talker)).thenReturn("mesh name")
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(groups.groupVoiceRoute(any(), any())) doReturn
            GroupVoiceRoute(group, "Trip", "alice")
        MeshGroupTraffic.handler = groups
        liveVoice.onIncompleteGroupNote = { _, livePath -> incomplete += livePath }
    }

    @After
    fun tearDown() {
        MeshGroupTraffic.handler = null
        liveVoice.onIncompleteGroupNote = null
        liveVoice.reset()
        AppStateStore.clear()
    }

    @Test
    fun `a member's voice appears in the group under their group name`() {
        speak(start(), frames(1))

        val row = rows(group).single()
        assertEquals("alice", row.sender)
        assertEquals("Trip", row.recipientNickname)
        assertEquals(talker, row.senderPeerID)
        assertEquals(BitchatMessageType.Audio, row.type)
        assertEquals(
            LiveTalker(talker, "alice", LiveVoiceScope.GROUP, group),
            liveVoice.activeTalkers.value.single()
        )
        assertTrue(rows(talker).isEmpty())
    }

    @Test
    fun `voice without permission is dropped and never becomes a direct message`() {
        whenever(groups.groupVoiceRoute(any(), any())) doReturn null
        speak(start(), frames(1))
        // Wear has no groups at all.
        MeshGroupTraffic.handler = null
        speak(start(), frames(1))

        assertTrue(AppStateStore.privateMessages.value.values.flatten().isEmpty())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun `a member removed mid-burst falls silent`() {
        speak(start(), frames(1))
        whenever(groups.groupVoiceRoute(any(), any())) doReturn null
        speak(frames(2), end(total = 2))

        assertEquals(frame.size + 7L, File(rows(group).single().content).length())
    }

    @Test
    fun `a group burst on the public mesh is dropped`() {
        whenever(delegate.getPeerInfo(talker)).thenReturn(
            PeerInfo(talker, "alice", true, true, noiseKey, ByteArray(32), true, 0L)
        )
        val accepted = handler.handlePublicVoiceFrame(
            RoutedPacket(
                packet(MessageType.VOICE_FRAME, SpecialRecipients.BROADCAST, start()),
                talker
            )
        )

        assertFalse(accepted)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun `the same burst ID in a direct chat stays apart from the group`() {
        speak(start(), frames(1))
        speak(start(groupID = null), frames(1, groupID = null))

        assertEquals(1, rows(group).size)
        assertEquals(1, rows(talker).size)
        assertEquals(2, liveVoice.activeTalkers.value.size)
    }

    @Test
    fun `the finalized note takes over the live row and keeps its recording`() {
        speak(start(), frames(1), end(total = 1))
        val live = rows(group).single()
        val note = note()

        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note))

        assertTrue(incomplete.isEmpty())
        val row = rows(group).single()
        assertEquals(note.id, row.id)
        assertEquals(note.id, row.wireMessageID)
        assertEquals(live.content, row.content)
        assertEquals(live.timestamp, row.timestamp)
        assertArrayEquals(AdtsFramer.frame(frame), File(row.content).readBytes())
        // The same note over the other transport is known by now.
        assertFalse(liveVoice.absorbFinalizedGroupNote(group, note))
        assertFalse(AppStateStore.addPrivateMessage(group, note))
    }

    @Test
    fun `a note replaces only a live row of its own sender, group and burst`() {
        speak(start(), frames(1), end(total = 1))
        val otherGroup = GroupIds.peerID(ByteArray(16))

        assertFalse(liveVoice.absorbFinalizedGroupNote(otherGroup, note()))
        assertFalse(
            liveVoice.absorbFinalizedGroupNote(group, note(sender = "9999999999999999"))
        )
        assertFalse(
            liveVoice.absorbFinalizedGroupNote(group, note(fileName = "voice_ffffffffffffffff.m4a"))
        )
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
    }

    @Test
    fun `lost packets leave the recording incomplete`() {
        speak(start(), frames(1), frames(3), end(total = 3))
        awaitEnd()

        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        assertEquals(listOf(rows(group).single().content), incomplete)
    }

    @Test
    fun `packets lost after the note arrived leave the recording incomplete`() {
        speak(start(), frames(1))
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        assertTrue(incomplete.isEmpty())
        speak(frames(3), end(total = 3))
        awaitEnd()

        assertEquals("NOTE", rows(group).single().id)
        assertEquals(listOf(rows(group).single().content), incomplete)
    }

    @Test
    fun `a note that overtakes the stream does not cut it short`() {
        speak(start(), frames(1))

        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        assertEquals("NOTE", rows(group).single().id)
        assertEquals(setOf("NOTE"), liveVoice.liveMessageIDs.value)
        // The same note over the other transport changes nothing.
        assertFalse(liveVoice.absorbFinalizedGroupNote(group, note()))
        assertFalse(AppStateStore.addPrivateMessage(group, note()))
        speak(frames(2), end(total = 2))

        val row = rows(group).single()
        assertEquals("NOTE", row.id)
        assertEquals(2 * (frame.size + 7L), File(row.content).length())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertTrue(incomplete.isEmpty())
    }

    @Test
    fun `a note that arrives before the stream gets the stream as its recording`() {
        assertFalse(liveVoice.absorbFinalizedGroupNote(group, note()))
        AppStateStore.addPrivateMessage(group, note())

        speak(start(), frames(1))
        assertEquals(talker, liveVoice.activeTalkers.value.single().peerID)
        speak(frames(2), end(total = 2))

        val row = rows(group).single()
        assertEquals("NOTE", row.id)
        assertEquals(2 * (frame.size + 7L), File(row.content).length())
        // Late copies of the stream do not start it over.
        speak(start(), frames(1))
        assertEquals(row, rows(group).single())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun `a note fetched while the stream still comes in stays`() {
        speak(start(), frames(1))
        liveVoice.absorbFinalizedGroupNote(group, note())
        val live = rows(group).single()
        val fetched = live.copy(content = "/fetched/voice_0102030405060708.m4a")
        AppStateStore.upsertPrivateMessage(group, fetched)
        speak(frames(2), end(total = 2))

        assertEquals(fetched, rows(group).single())
        assertTrue(incomplete.isEmpty())
    }

    @Test
    fun `a stream that carried no voice leaves its note to be fetched`() {
        speak(start())
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        speak(end(total = 0))

        assertEquals(note().content, rows(group).single().content)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun `leaving the group removes its live voice`() {
        speak(start(), frames(1))
        liveVoice.discardGroup(group)

        assertTrue(rows(group).isEmpty())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertFalse(liveVoice.absorbFinalizedGroupNote(group, note()))
    }

    /** Waits until the receiver gives up on the missing packets. */
    private fun awaitEnd() = runBlocking {
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }
    }

    private fun rows(conversationID: String) =
        AppStateStore.privateMessages.value[conversationID].orEmpty()

    private fun start(groupID: ByteArray? = this.groupID) =
        burst(0, VoiceBurstPacket.Kind.Start(VoiceBurstCodec.AAC_LC_16K_MONO), groupID)

    private fun frames(sequence: Int, groupID: ByteArray? = this.groupID) =
        burst(sequence, VoiceBurstPacket.Kind.Frames(listOf(frame)), groupID)

    private fun end(total: Int) = burst(total + 1, VoiceBurstPacket.Kind.End(total, 64L), groupID)

    private fun burst(sequence: Int, kind: VoiceBurstPacket.Kind, groupID: ByteArray?) =
        VoiceBurstPacket.create(burstID, sequence, kind, groupID)!!.encode()

    /** Delivers decrypted live voice frames as they come out of the talker's Noise session. */
    private fun speak(vararg frames: ByteArray) = frames.forEach { payload ->
        whenever(delegate.decryptFromPeer(any(), eq(talker))).thenReturn(
            NoiseDecryptionResult(
                NoisePayload(NoisePayloadType.VOICE_FRAME, payload).encode(),
                AuthenticatedNoiseSession(noiseKey, ByteArray(32) { 0x5D })
            )
        )
        val packet = packet(
            MessageType.NOISE_ENCRYPTED, myPeerID.dataFromHexString()!!, byteArrayOf(1)
        )
        runBlocking { handler.handleNoiseEncrypted(RoutedPacket(packet, talker)) }
    }

    private fun packet(type: MessageType, recipientID: ByteArray, payload: ByteArray) =
        BitchatPacket(
            version = 1u,
            type = type.value,
            senderID = talker.dataFromHexString()!!,
            recipientID = recipientID,
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = 7u
        )

    private fun note(
        sender: String = talker,
        fileName: String = "voice_0102030405060708.m4a"
    ) = BitchatMessage(
        id = "NOTE",
        sender = "alice",
        content = RemoteMediaReference(
            url = "https://media.example/stored",
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32)),
            cipherSha256 = "a".repeat(64),
            plainSha256 = "b".repeat(64),
            mimeType = "audio/mp4",
            fileName = fileName,
            sizeBytes = 100
        ).encode(),
        type = BitchatMessageType.Audio,
        timestamp = Date(5_000),
        isPrivate = true,
        recipientNickname = "Trip",
        senderPeerID = sender,
        wireMessageID = "NOTE"
    )
}
