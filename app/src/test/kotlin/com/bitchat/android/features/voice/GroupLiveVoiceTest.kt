package com.bitchat.android.features.voice

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Looper
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.GroupVoiceRoute
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshGroupTrafficHandler
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.MessageHandler
import com.bitchat.android.mesh.MessageHandlerDelegate
import com.bitchat.android.mesh.PacketProcessor
import com.bitchat.android.mesh.PacketProcessorDelegate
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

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
        liveVoice.clearWalkieTuning()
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
        liveVoice.clearWalkieTuning()
        liveVoice.clearVisibleConversation()
        liveVoice.reset()
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        clearBlockedPrefs()
        AppStateStore.setConversationRepositoryForTest(null)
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
    fun `a blocked person's direct voice and finished recording are dropped`() = runTest {
        blockList.addBlockedUser(fingerprint)
        val players = installLivePlayerSpy()
        withEvents { events ->
            liveVoice.setAppForeground(true)
            liveVoice.showDirectMessage(talker)

            speak(start(groupID = null), frames(1, groupID = null), end(total = 1, groupID = null))
            sendRecording()

            assertTrue(players.isEmpty())
            assertTrue(liveVoice.activeTalkers.value.isEmpty())
            assertTrue(rows(talker).isEmpty())
            assertTrue(events.isEmpty())
            assertTrue(burstFiles().isEmpty())
            verify(delegate, never()).onMessageReceived(any())
            verify(delegate).encryptForPeer(any(), eq(talker))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a blocked person's public voice is relayed but never played or shown`() = runTest {
        stubTalkerPeerInfo()
        val players = installLivePlayerSpy()
        val mesh = mock<PacketProcessorDelegate>()
        whenever(mesh.validatePacketSecurity(any(), any())).thenReturn(true)
        whenever(mesh.getBroadcastRecipient()).thenReturn(SpecialRecipients.BROADCAST)
        whenever(mesh.getNetworkSize()).thenReturn(2)
        whenever(mesh.handleVoiceFrame(any())).thenAnswer { invocation ->
            handler.handlePublicVoiceFrame(invocation.getArgument(0))
        }
        val processor = PacketProcessor(myPeerID, StandardTestDispatcher(testScheduler))
        processor.delegate = mesh
        try {
            withEvents { events ->
                blockList.addBlockedUser(fingerprint)
                liveVoice.setAppForeground(true)
                liveVoice.showPublicMesh()

                listOf(
                    start(groupID = null),
                    frames(1, groupID = null),
                    end(total = 1, groupID = null)
                ).forEach { payload ->
                    processor.processPacket(
                        RoutedPacket(
                            packet(MessageType.VOICE_FRAME, SpecialRecipients.BROADCAST, payload),
                            talker
                        )
                    )
                }
                advanceUntilIdle()

                verify(mesh, timeout(2_000L).times(3)).relayPacket(any())
                assertTrue(players.isEmpty())
                assertTrue(liveVoice.activeTalkers.value.isEmpty())
                assertNull(liveVoice.activePublicTalker.value)
                assertTrue(AppStateStore.publicMessages.value.isEmpty())

                assertTrue(
                    handler.handleMessage(
                        RoutedPacket(packet(MessageType.FILE_TRANSFER, SpecialRecipients.BROADCAST, recording), talker)
                    )
                )
                assertTrue(burstFiles().isEmpty())
                assertTrue(events.isEmpty())
                verify(delegate, never()).onMessageReceived(any())
            }
        } finally {
            processor.shutdown()
        }
    }

    @Test
    fun `blocking mid-burst stops a direct voice, clears its unread entry, and discards its recording`() = runTest {
        val dbName = "group-live-voice-midburst-${UUID.randomUUID()}.db"
        val repository = ConversationRepository(
            context = application,
            databaseName = dbName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(repository)
        AppStateStore.initializeBlockedSenders(application)
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        val unrelatedPeerID = "2222333344445555"
        AppStateStore.addPrivateMessage(
            unrelatedPeerID,
            BitchatMessage(
                id = "BOB1",
                sender = "bob",
                content = "hi",
                timestamp = Date(),
                isPrivate = true,
                senderPeerID = unrelatedPeerID
            )
        )
        val players = installLivePlayerSpy()
        try {
            withEvents { events ->
                liveVoice.setAppForeground(true)
                // Keep audio audible without marking the DM viewed (as on Info/Shared Media pages).
                liveVoice.showDirectMessage(talker)

                speak(start(groupID = null), frames(1, groupID = null))
                AppStateStore.awaitConversationPersistence()
                assertEquals(1, players.size)
                assertEquals(1, liveVoice.activeTalkers.value.size)
                val liveRowID = rows(talker).single().id
                assertEquals(setOf(liveRowID), AppStateStore.unreadPrivateMessageIDs.value[talker])
                assertEquals(setOf("BOB1"), AppStateStore.unreadPrivateMessageIDs.value[unrelatedPeerID])

                assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))
                speak(frames(2, groupID = null), end(total = 2, groupID = null))
                sendRecording()
                AppStateStore.awaitConversationPersistence()

                verify(players.single()).stop()
                assertTrue(liveVoice.activeTalkers.value.isEmpty())
                assertTrue(rows(talker).isEmpty())
                assertNull(AppStateStore.unreadPrivateMessageIDs.value[talker])
                assertEquals(setOf("BOB1"), AppStateStore.unreadPrivateMessageIDs.value[unrelatedPeerID])
                assertTrue(burstFiles().isEmpty())
                assertTrue(events.none { it is LiveVoiceEvent.Absorbed || it is LiveVoiceEvent.Finished })
                verify(delegate, never()).onMessageReceived(any())
            }
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
            application.deleteDatabase(dbName)
        }
    }

    @Test
    fun `blocking mid-burst stops a public voice and keeps its recording refused after unblock`() = runTest {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        assertPublicMidBurstBlockKeepsRefused("PUBREPLAY") {
            assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))
        }
    }

    @Test
    fun `packet-first blocking mid-burst stops a public voice and keeps its recording refused after unblock`() = runTest {
        assertPublicMidBurstBlockKeepsRefused("PUBREPLAY_PKT") {
            // Block directly in preferences before any UI sweep so packet processing observes it first.
            application.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
                .putStringSet("blocked_users", setOf(fingerprint))
                .commit()
        }
    }

    @Test
    fun `completed public recording survives finalized note arrival when block preferences are unreadable`() = runTest {
        stubTalkerPeerInfo()
        val players = installLivePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showPublicMesh()

        assertTrue(publicVoice(start(groupID = null)))
        assertTrue(publicVoice(frames(1, groupID = null)))
        assertTrue(publicVoice(end(total = 1, groupID = null)))
        assertEquals(1, players.size)
        val completedRow = AppStateStore.publicMessages.value.single()
        val completedFile = File(completedRow.content)
        assertTrue(completedFile.exists())

        val unreadableContext = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (name == "bitchat_prefs") throw IllegalStateException("prefs unavailable")
                return super.getSharedPreferences(name, mode)
            }
        }
        AppStateStore.initializeBlockedSenders(unreadableContext)

        assertTrue(
            handler.handleMessage(
                RoutedPacket(packet(MessageType.FILE_TRANSFER, SpecialRecipients.BROADCAST, recording), talker)
            )
        )
        verify(delegate, never()).onMessageReceived(any())
        val absorbedRow = AppStateStore.publicMessages.value.single()
        val finalizedFile = File(incomingDir, "voice_0102030405060708.m4a")
        assertEquals(completedRow.id, absorbedRow.id)
        assertEquals(finalizedFile.absolutePath, absorbedRow.content)
        assertTrue(finalizedFile.exists())
        assertFalse(completedFile.exists())

        // New live voice bursts are still refused fail-closed while preferences stay unreadable.
        val freshBurstID = ByteArray(8) { (it + 2).toByte() }
        assertTrue(publicVoice(start(groupID = null, id = freshBurstID)))
        assertTrue(publicVoice(frames(1, groupID = null, id = freshBurstID)))
        assertEquals(1, players.size)
        assertEquals(listOf(absorbedRow), AppStateStore.publicMessages.value)
    }

    @Test
    fun `blocking and unblocking preserves headphone-removal silence for the original burst while a fresh burst plays`() {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        val players = installLivePlayerSpy()
        val filePlayers = installFilePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        speak(start(), frames(1))
        assertEquals(1, players.size)

        application.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        verify(players.single(), atLeastOnce()).stop()

        assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))
        blockList.removeBlockedUser(fingerprint)

        val silencedClip = writeIncomingClip("0102030405060708", byteArrayOf(1, 2, 3))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, "0102030405060708", silencedClip))
        assertTrue(filePlayers.isEmpty())

        val freshBurstID = ByteArray(8) { (it + 2).toByte() }
        speak(start(id = freshBurstID), frames(1, id = freshBurstID))
        assertEquals(2, players.size)
    }

    @Test
    fun `blocking mid-burst stops a group stream, restores its existing note, and blocks internet claim`() {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        val players = installLivePlayerSpy()
        val filePlayers = installFilePlayerSpy()
        val existingNote = note()
        AppStateStore.addPrivateMessage(group, existingNote)
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        speak(start(), frames(1))
        assertEquals(1, players.size)
        assertEquals(1, liveVoice.activeTalkers.value.size)
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, "0203040506070809"))
        liveVoice.releaseInternetGroupBurst(talker, group, "0203040506070809")

        assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))

        verify(players.single()).stop()
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        val restored = rows(group).single()
        assertEquals(existingNote.id, restored.id)
        assertEquals(existingNote.content, restored.content)
        assertTrue(filePlayers.isEmpty())
        assertTrue(burstFiles().isEmpty())
        assertFalse(liveVoice.claimInternetGroupBurst(talker, group, "030405060708090a"))
    }

    @Test
    fun `blocking after END stops buffered playback, plays next queued clip once, and preserves completed recording`() {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        val otherTalker = "abcdef0123456789"
        val createdHandles = mutableListOf<Pair<LivePlaybackHandle, (Float) -> Unit>>()
        val finishedCallbacks = mutableListOf<() -> Unit>()
        liveVoice.livePlayerFactoryForTest = { onLevel, onFinished ->
            finishedCallbacks += onFinished
            mock<LivePlaybackHandle>().also { createdHandles += it to onLevel }
        }
        val filePlayers = installFilePlayerSpy()
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        speak(start(), frames(1))
        val (aliceHandle, _) = createdHandles.single()
        val aliceFinished = finishedCallbacks.single()

        val aliceClip = writeIncomingClip("0203040506070809", byteArrayOf(1, 2, 3))
        val bobClip = writeIncomingClip("030405060708090a", byteArrayOf(4, 5, 6))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, "0203040506070809", aliceClip))
        assertTrue(liveVoice.playInternetGroupBurst(otherTalker, "bob", group, "030405060708090a", bobClip))
        assertTrue(filePlayers.isEmpty())

        // END removes the assembly while buffered audio still holds activePlayer.
        speak(end(total = 1))
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        val completedRow = rows(group).single()
        val completedFile = File(completedRow.content)
        assertTrue(completedFile.exists())
        assertTrue(filePlayers.isEmpty())

        assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))

        // Stop is requested immediately, but speaker ownership stays with Alice until onFinished releases it.
        verify(aliceHandle).stop()
        assertTrue(filePlayers.isEmpty())
        assertEquals(completedRow, rows(group).single())
        assertTrue(completedFile.exists())

        // Once Alice's player releases the speaker, Bob's queued clip drains once and Alice's stays dropped.
        aliceFinished()
        assertEquals(listOf(bobClip), filePlayers)
    }

    @Test
    fun `blocking stops an active internet group playback and drains the next queued clip`() {
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(talker, noiseKey)
        val otherTalker = "abcdef0123456789"
        val fileHandles =
            mutableListOf<Triple<File, WalkiePlaybackHandle, Pair<(Float) -> Unit, (Boolean, Long) -> Unit>>>()
        liveVoice.filePlayerFactoryForTest = { file, onLevel, onFinished ->
            mock<WalkiePlaybackHandle>().also {
                fileHandles += Triple(file, it, onLevel to onFinished)
            }
        }
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)

        val aliceClip = writeIncomingClip("0203040506070809", byteArrayOf(1, 2, 3))
        val bobClip = writeIncomingClip("030405060708090a", byteArrayOf(4, 5, 6))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, "0203040506070809", aliceClip))
        assertTrue(liveVoice.playInternetGroupBurst(otherTalker, "bob", group, "030405060708090a", bobClip))
        assertEquals(listOf(aliceClip), fileHandles.map { it.first })
        val (_, aliceHandle, aliceCallbacks) = fileHandles.single()
        aliceCallbacks.first(0.6f)
        assertEquals(0.6f, liveVoice.playbackLevel.value)

        assertTrue(privateChatManager.blockPeer(talker, meshService, announces = false))

        verify(aliceHandle).stop()
        assertEquals(0f, liveVoice.playbackLevel.value)
        assertEquals(listOf(aliceClip, bobClip), fileHandles.map { it.first })
        assertEquals(listOf(otherTalker), liveVoice.activeTalkers.value.map { it.peerID })

        val (_, bobHandle, _) = fileHandles[1]
        aliceCallbacks.second(true, 100L)
        verify(bobHandle, never()).stop()
        assertEquals(listOf(otherTalker), liveVoice.activeTalkers.value.map { it.peerID })
    }

    @Test
    fun `blocking before idle finalization cancels instead of finishing the burst`() = runTest {
        val players = installLivePlayerSpy()
        withEvents { events ->
            liveVoice.setAppForeground(true)
            liveVoice.showDirectMessage(talker)

            speak(start(groupID = null), frames(1, groupID = null))
            assertEquals(1, players.size)
            assertEquals(1, rows(talker).size)

            application.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
                .putStringSet("blocked_users", setOf(fingerprint))
                .commit()

            awaitEnd()

            verify(players.single()).stop()
            assertTrue(rows(talker).isEmpty())
            assertTrue(burstFiles().isEmpty())
            assertTrue(events.none { it is LiveVoiceEvent.Finished })
            assertTrue(events.any { it is LiveVoiceEvent.Canceled })
        }
    }

    @Test
    fun `an unblocked person's direct voice still plays and absorbs its recording`() = runTest {
        val players = installLivePlayerSpy()
        withEvents { events ->
            liveVoice.setAppForeground(true)
            liveVoice.showDirectMessage(talker)

            speak(start(groupID = null), frames(1, groupID = null), end(total = 1, groupID = null))
            sendRecording()

            assertEquals(1, players.size)
            assertTrue(liveVoice.activeTalkers.value.isEmpty())
            val row = rows(talker).single()
            assertTrue(File(row.content).exists())
            assertTrue(events.any { it is LiveVoiceEvent.Finished })
            assertTrue(events.any { it is LiveVoiceEvent.Absorbed })
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.withEvents(block: suspend (List<LiveVoiceEvent>) -> Unit) {
        val events = mutableListOf<LiveVoiceEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            liveVoice.events.collect(events::add)
        }
        try {
            block(events)
        } finally {
            collector.cancel()
        }
    }

    private fun clearBlockedPrefs() {
        application.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
            .remove("blocked_users")
            .commit()
    }

    private suspend fun TestScope.assertPublicMidBurstBlockKeepsRefused(replayID: String, block: () -> Unit) {
        stubTalkerPeerInfo()
        val players = installLivePlayerSpy()
        withEvents { events ->
            liveVoice.setAppForeground(true)
            liveVoice.showPublicMesh()

            assertTrue(publicVoice(start(groupID = null)))
            assertTrue(publicVoice(frames(1, groupID = null)))
            assertEquals(1, players.size)
            assertEquals("mesh name", liveVoice.activePublicTalker.value)
            assertEquals(1, AppStateStore.publicMessages.value.size)

            block()
            assertTrue(publicVoice(frames(2, groupID = null)))
            assertTrue(publicVoice(end(total = 2, groupID = null)))

            verify(players.single()).stop()
            assertTrue(liveVoice.activeTalkers.value.isEmpty())
            assertNull(liveVoice.activePublicTalker.value)
            assertTrue(AppStateStore.publicMessages.value.isEmpty())
            assertTrue(AppStateStore.refusesPublicStream(talker, BitchatMessageType.Audio, "0102030405060708"))
            assertTrue(burstFiles().isEmpty())

            // Unblocking must not allow the tombstoned recording back.
            blockList.removeBlockedUser(fingerprint)
            assertTrue(AppStateStore.refusesPublicStream(talker, BitchatMessageType.Audio, "0102030405060708"))
            val replayed = BitchatMessage(
                id = replayID,
                sender = "mesh name",
                content = File(incomingDir, "voice_0102030405060708.m4a").absolutePath,
                type = BitchatMessageType.Audio,
                timestamp = Date(),
                isPrivate = false,
                senderPeerID = talker
            )
            assertFalse(AppStateStore.addPublicMessage(replayed))
            assertTrue(AppStateStore.publicMessages.value.isEmpty())
            assertTrue(events.none { it is LiveVoiceEvent.Absorbed || it is LiveVoiceEvent.Finished })
        }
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

    private fun installFilePlayerSpy(): MutableList<File> =
        mutableListOf<File>().also { files ->
            liveVoice.filePlayerFactoryForTest = { file, _, _ ->
                files += file
                mock<WalkiePlaybackHandle>()
            }
        }

    private fun writeIncomingClip(burstHex: String, bytes: ByteArray): File =
        File(incomingDir.apply { mkdirs() }, "voice_$burstHex.m4a").apply { writeBytes(bytes) }

    private fun burstFiles(): List<File> =
        incomingDir.listFiles().orEmpty().filter { it.name.contains("0102030405060708") }

    private fun publicVoice(payload: ByteArray): Boolean =
        handler.handlePublicVoiceFrame(
            RoutedPacket(
                packet(MessageType.VOICE_FRAME, SpecialRecipients.BROADCAST, payload),
                talker
            )
        )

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
