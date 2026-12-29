package com.bitchat.android.features.voice

import android.app.Application
import android.content.Context
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.GroupVoiceRoute
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.MessageHandler
import com.bitchat.android.mesh.MessageHandlerDelegate
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatFilePacket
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
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.EnglishStrings
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.util.dataFromHexString
import java.io.File
import java.util.Base64
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Live voice in private groups and from blocked people, from the frame to the conversation. */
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
    private val recording =
        BitchatFilePacket("voice_0102030405060708.m4a", 3, "audio/mp4", byteArrayOf(1, 2, 3)).encode()!!
    private val incomingDir = File(application.cacheDir, "files/incoming")
    private val delegate = mock<MessageHandlerDelegate>()
    private val handler = MessageHandler(myPeerID, application).also { it.delegate = delegate }
    private val liveVoice = run {
        // Every test gets its own storage; the shared instance would keep reading the first one's.
        LiveVoiceManager::class.java.getDeclaredField("instance")
            .apply { isAccessible = true }.set(null, null)
        LiveVoiceManager.getInstance(application)
    }
    private val blockList = DataManager(application)
    private val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
    private val chatState = ChatState(TestScope())
    private val privateChatManager = PrivateChatManager(
        state = chatState,
        messageManager = MessageManager(chatState),
        dataManager = blockList,
        noiseSessionDelegate = mock(),
        strings = EnglishStrings
    )
    private val meshService = mock<MeshService>()
    private val groups = mock<MeshGroupTrafficHandler>()

    @Before
    fun setUp() {
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        clearBlockedPrefs()
        AppStateStore.clear()
        AppStateStore.initializeBlockedSenders(application)
        LiveVoicePreferences.setEnabled(application, true)
        liveVoice.reset()
        liveVoice.setAppForeground(false)
        liveVoice.clearVisibleConversation()
        whenever(delegate.getPeerNickname(talker)).thenReturn("mesh name")
        whenever(delegate.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(groups.groupVoiceRoute(any(), any())) doReturn
            GroupVoiceRoute(group, "Trip", "alice")
        MeshGroupTraffic.handler = groups
    }

    @After
    fun tearDown() {
        MeshGroupTraffic.handler = null
        liveVoice.livePlayerFactoryForTest = null
        liveVoice.filePlayerFactoryForTest = null
        liveVoice.setAppForeground(false)
        liveVoice.clearVisibleConversation()
        liveVoice.reset()
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        clearBlockedPrefs()
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.clear()
        LiveVoiceManager::class.java.getDeclaredField("instance")
            .apply { isAccessible = true }.set(null, null)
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
    fun `a recording with lost packets gives way to the note, which can be fetched`() {
        speak(start(), frames(1), frames(3), end(total = 3))
        awaitEnd()
        val live = rows(group).single()

        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        assertEquals(note().copy(timestamp = live.timestamp), rows(group).single())
        assertFalse(File(live.content).exists())
    }

    @Test
    fun `packets lost after the note arrived bring the note back`() {
        speak(start(), frames(1))
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note()))
        val live = rows(group).single()
        speak(frames(3), end(total = 3))
        awaitEnd()

        assertEquals(note().copy(timestamp = live.timestamp), rows(group).single())
        assertFalse(File(live.content).exists())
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

    @Test
    fun `a blocked person's direct voice and finished recording are dropped`() {
        blockList.addBlockedUser(fingerprint)
        val players = installLivePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showDirectMessage(talker)

        speak(start(groupID = null), frames(1, groupID = null), end(total = 1, groupID = null))
        sendRecording()

        assertTrue(players.isEmpty())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertTrue(rows(talker).isEmpty())
        assertTrue(burstFiles().isEmpty())
        verify(delegate, never()).onMessageReceived(any())
        verify(delegate).encryptForPeer(any(), eq(talker))
    }

    @Test
    fun `a blocked person's public voice is relayed but never played or shown`() {
        stubTalkerPeerInfo()
        val players = installLivePlayerSpy()
        blockList.addBlockedUser(fingerprint)
        liveVoice.setAppForeground(true)
        liveVoice.showPublicMesh()

        assertTrue(publicVoice(start(groupID = null)))
        assertTrue(publicVoice(frames(1, groupID = null)))
        assertTrue(publicVoice(end(total = 1, groupID = null)))
        assertTrue(players.isEmpty())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertNull(liveVoice.activePublicTalker.value)
        assertTrue(AppStateStore.publicMessages.value.isEmpty())

        assertTrue(sendPublicRecording())
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        assertTrue(burstFiles().isEmpty())
        verify(delegate, never()).onMessageReceived(any())
    }

    @Test
    fun `blocking mid-burst stops a direct voice, removes its live row, and discards its recording`() {
        val players = installLivePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showDirectMessage(talker)

        speak(start(groupID = null), frames(1, groupID = null))
        assertEquals(1, players.size)
        assertEquals(1, liveVoice.activeTalkers.value.size)
        assertEquals(1, rows(talker).size)

        blockTalker()
        speak(frames(2, groupID = null), end(total = 2, groupID = null))
        sendRecording()

        verify(players.single()).stop()
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertTrue(liveVoice.liveMessageIDs.value.isEmpty())
        assertTrue(rows(talker).isEmpty())
        assertNull(AppStateStore.privateMessages.value[talker])
        assertTrue(burstFiles().isEmpty())
        verify(delegate, never()).onMessageReceived(any())
    }

    @Test
    fun `blocking mid-burst stops a public voice, removes its live row, and keeps its recording refused after unblock`() {
        stubTalkerPeerInfo()
        val players = installLivePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showPublicMesh()

        assertTrue(publicVoice(start(groupID = null)))
        assertTrue(publicVoice(frames(1, groupID = null)))
        assertEquals(1, players.size)
        assertEquals("mesh name", liveVoice.activePublicTalker.value)
        assertEquals(1, AppStateStore.publicMessages.value.size)

        // Persist the block first, then let a live frame arrive before public-message cleanup runs.
        blockList.addBlockedUser(fingerprint)
        assertTrue(publicVoice(frames(2, groupID = null)))
        blockTalker()
        assertTrue(publicVoice(end(total = 2, groupID = null)))
        assertTrue(sendPublicRecording())

        verify(players.single()).stop()
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertNull(liveVoice.activePublicTalker.value)
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        assertTrue(burstFiles().isEmpty())
        verify(delegate, never()).onMessageReceived(any())

        assertTrue(privateChatManager.unblockPeer(talker, meshService, announces = false))
        assertFalse(AppStateStore.isSenderBlocked(talker))
        assertTrue(AppStateStore.refusesPublicStream(talker, BitchatMessageType.Audio, "0102030405060708"))
        val finalizedRecording = BitchatMessage(
            sender = "mesh name",
            content = File(incomingDir, "voice_0102030405060708.m4a").absolutePath,
            type = BitchatMessageType.Audio,
            timestamp = Date(),
            senderPeerID = talker
        )
        assertFalse(AppStateStore.addPublicMessage(finalizedRecording))
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
    }

    @Test
    fun `blocking mid-burst deletes a compacted transient group voice row from persistence`() = runBlocking {
        val dbName = "group-live-voice-${UUID.randomUUID()}.db"
        val repository = ConversationRepository(
            context = application,
            databaseName = dbName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        try {
            AppStateStore.setConversationRepositoryForTest(repository)
            AppStateStore.initializeBlockedSenders(application)

            speak(start(), frames(1))
            val transientRow = rows(group).single()
            val partialFile = File(transientRow.content)
            assertTrue(partialFile.exists())

            val bobText = BitchatMessage(
                id = "BOB-TEXT",
                sender = "bob",
                content = "still here",
                timestamp = Date(transientRow.timestamp.time + 1_000L),
                isPrivate = true,
                recipientNickname = "Trip",
                senderPeerID = "abcdef0123456789"
            )
            assertTrue(AppStateStore.addPrivateMessage(group, bobText))
            AppStateStore.awaitConversationPersistence()
            AppStateStore.releasePrivateConversationHistory(group)

            assertEquals(listOf(bobText.id), rows(group).map { it.id })
            assertEquals(1, liveVoice.activeTalkers.value.size)

            blockTalker()
            AppStateStore.awaitConversationPersistence()
            assertTrue(AppStateStore.loadPrivateConversationHistory(group))

            assertEquals(listOf(bobText.id), rows(group).map { it.id })
            assertFalse(partialFile.exists())
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
            application.deleteDatabase(dbName)
        }
    }

    @Test
    fun `blocking mid-burst stops a group stream, restores its existing note, and blocks internet claim`() {
        val players = installLivePlayerSpy()
        val existingNote = note()
        AppStateStore.addPrivateMessage(group, existingNote)
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        speak(start(), frames(1))
        assertEquals(1, players.size)
        assertEquals(1, liveVoice.activeTalkers.value.size)
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, "0203040506070809"))

        blockTalker()

        verify(players.single()).stop()
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        val restored = rows(group).single()
        assertEquals(existingNote.id, restored.id)
        assertEquals(existingNote.content, restored.content)
        assertTrue(burstFiles().isEmpty())
        assertFalse(liveVoice.claimInternetGroupBurst(talker, group, "030405060708090a"))
    }

    @Test
    fun `blocking stops an active internet group playback and drains the next queued clip`() {
        val otherTalker = "abcdef0123456789"
        val fileHandles =
            mutableListOf<Triple<File, WalkiePlaybackHandle, Pair<(Float) -> Unit, (Boolean, Long) -> Unit>>>()
        liveVoice.filePlayerFactoryForTest = { file, onLevel, onFinished ->
            mock<WalkiePlaybackHandle>().also { fileHandles += Triple(file, it, onLevel to onFinished) }
        }
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        val aliceClip = writeIncomingClip("0203040506070809", byteArrayOf(1, 2, 3))
        val bobClip = writeIncomingClip("030405060708090a", byteArrayOf(4, 5, 6))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, "0203040506070809", aliceClip))
        assertTrue(liveVoice.playInternetGroupBurst(otherTalker, "bob", group, "030405060708090a", bobClip))
        val (_, aliceHandle, aliceCallbacks) = fileHandles.single()
        aliceCallbacks.first(0.6f)
        assertEquals(0.6f, liveVoice.playbackLevel.value)

        blockTalker()

        verify(aliceHandle).stop()
        assertEquals(0f, liveVoice.playbackLevel.value)
        assertEquals(listOf(aliceClip, bobClip), fileHandles.map { it.first })
        assertEquals(listOf(otherTalker), liveVoice.activeTalkers.value.map { it.peerID })

        aliceCallbacks.second(true, 100L)
        verify(fileHandles[1].second, never()).stop()
        assertEquals(listOf(otherTalker), liveVoice.activeTalkers.value.map { it.peerID })
    }

    @Test
    fun `unblocked direct voice plays and absorbs, while late block cancels finalization and stops draining playback`() {
        val players = installLivePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showDirectMessage(talker)

        val blockedBurst = ByteArray(8) { (it + 2).toByte() }
        speak(
            start(groupID = null, id = blockedBurst),
            frames(1, groupID = null, id = blockedBurst),
            frames(3, groupID = null, id = blockedBurst),
            end(total = 3, groupID = null, id = blockedBurst)
        )
        assertEquals(1, players.size)
        assertEquals(1, rows(talker).size)

        blockList.addBlockedUser(fingerprint)
        awaitEnd()

        verify(players[0]).stop()
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertTrue(rows(talker).isEmpty())
        assertTrue(burstFiles("0203040506070809").isEmpty())

        clearBlockedPrefs()
        speak(start(groupID = null), frames(1, groupID = null), end(total = 1, groupID = null))
        sendRecording()

        assertEquals(2, players.size)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        val absorbed = rows(talker).single()
        assertTrue(File(absorbed.content).exists())
        verify(players[1], never()).stop()

        blockTalker()
        verify(players[1]).stop()
        assertEquals(listOf(absorbed), rows(talker))
    }

    private fun blockTalker() {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))
    }

    private fun clearBlockedPrefs() {
        application.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
            .remove("blocked_users")
            .commit()
    }

    private fun stubTalkerPeerInfo() {
        whenever(delegate.getPeerInfo(talker)).thenReturn(
            PeerInfo(talker, "mesh name", true, true, noiseKey, ByteArray(32), true, 0L)
        )
    }

    private fun installLivePlayerSpy(): MutableList<LivePlaybackHandle> =
        mutableListOf<LivePlaybackHandle>().also { players ->
            liveVoice.livePlayerFactoryForTest = { _, _ -> mock<LivePlaybackHandle>().also(players::add) }
        }

    private fun writeIncomingClip(burstHex: String, bytes: ByteArray): File =
        File(incomingDir.apply { mkdirs() }, "voice_$burstHex.m4a").apply { writeBytes(bytes) }

    private fun burstFiles(burstHex: String = "0102030405060708"): List<File> =
        incomingDir.listFiles().orEmpty().filter { it.name.contains(burstHex) }

    private fun publicVoice(payload: ByteArray): Boolean =
        handler.handlePublicVoiceFrame(
            RoutedPacket(packet(MessageType.VOICE_FRAME, SpecialRecipients.BROADCAST, payload), talker)
        )

    private fun sendPublicRecording(): Boolean = runBlocking {
        handler.handleMessage(
            RoutedPacket(packet(MessageType.FILE_TRANSFER, SpecialRecipients.BROADCAST, recording), talker)
        )
    }

    /** Waits until the receiver gives up on the missing packets. */
    private fun awaitEnd() = runBlocking {
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }
    }

    private fun rows(conversationID: String) =
        AppStateStore.privateMessages.value[conversationID].orEmpty()

    private fun start(groupID: ByteArray? = this.groupID, id: ByteArray = burstID) =
        burst(0, VoiceBurstPacket.Kind.Start(VoiceBurstCodec.AAC_LC_16K_MONO), groupID, id)

    private fun frames(sequence: Int, groupID: ByteArray? = this.groupID, id: ByteArray = burstID) =
        burst(sequence, VoiceBurstPacket.Kind.Frames(listOf(frame)), groupID, id)

    private fun end(total: Int, groupID: ByteArray? = this.groupID, id: ByteArray = burstID) =
        burst(total + 1, VoiceBurstPacket.Kind.End(total, 64L), groupID, id)

    private fun burst(
        sequence: Int,
        kind: VoiceBurstPacket.Kind,
        groupID: ByteArray?,
        id: ByteArray = burstID
    ) = VoiceBurstPacket.create(id, sequence, kind, groupID)!!.encode()

    /** Delivers decrypted live voice frames as they come out of the talker's Noise session. */
    private fun speak(vararg frames: ByteArray) =
        frames.forEach { receiveDirect(NoisePayloadType.VOICE_FRAME, it) }

    /** Delivers the finished recording that follows a direct burst. */
    private fun sendRecording() = receiveDirect(NoisePayloadType.FILE_TRANSFER, recording)

    private fun receiveDirect(type: NoisePayloadType, payload: ByteArray) {
        whenever(delegate.decryptFromPeer(any(), eq(talker))).thenReturn(
            NoiseDecryptionResult(
                NoisePayload(type, payload).encode(),
                AuthenticatedNoiseSession(noiseKey, ByteArray(32) { 0x5D })
            )
        )
        val packet = packet(MessageType.NOISE_ENCRYPTED, myPeerID.dataFromHexString()!!, byteArrayOf(1))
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
