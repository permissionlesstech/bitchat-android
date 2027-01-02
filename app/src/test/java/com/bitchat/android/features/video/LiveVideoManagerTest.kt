package com.bitchat.android.features.video

import android.app.Application
import android.content.Context
import android.os.Build
import android.view.Surface
import com.bitchat.android.mesh.LiveMediaLinkBoost
import com.bitchat.android.mesh.PeerFingerprintManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.EnglishStrings
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Date
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class LiveVideoManagerTest {

    private lateinit var manager: LiveVideoManager
    private lateinit var tempDir: File
    private val application: Application = RuntimeEnvironment.getApplication()
    private val noiseKey = ByteArray(32) { 0x5C }
    private val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
    private val streamer = fingerprint.take(16)

    @Before
    fun setup() {
        clearBlockList()
        AppStateStore.clear()
        AppStateStore.initializeBlockedSenders(application)
        manager = LiveVideoManager.getInstance(RuntimeEnvironment.getApplication())
        manager.reset()
        tempDir = Files.createTempDirectory("live-video-manager-test").toFile()
    }

    @After
    fun tearDown() {
        manager.reset()
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        clearBlockList()
        AppStateStore.setConversationRepositoryForTest(null)
        AppStateStore.clear()
        tempDir.deleteRecursively()
    }

    @Test
    fun promoteSingleSegmentPreservesFileWhenSourceEqualsTarget() {
        val target = File(tempDir, "video_0102030405060708_peer_mesh.mp4")
        val content = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)
        target.writeBytes(content)

        val result = LiveVideoManager.promoteSingleSegment(target, target)

        assertEquals(target.canonicalPath, result.canonicalPath)
        assertTrue("existing replay file must not be deleted when source == target", target.exists())
        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun promoteSingleSegmentReplacesTargetWhenSourceIsDistinct() {
        val source = File(tempDir, "video_live_segment.mp4")
        val target = File(tempDir, "video_final.mp4")
        target.writeBytes(byteArrayOf(1, 2, 3))
        val updated = byteArrayOf(9, 8, 7, 6)
        source.writeBytes(updated)

        val result = LiveVideoManager.promoteSingleSegment(source, target)

        assertEquals(target.canonicalPath, result.canonicalPath)
        assertTrue(target.exists())
        assertFalse(source.exists())
        assertArrayEquals(updated, target.readBytes())
    }

    @Test
    fun canceledStreamIgnoresLateMediaPackets() {
        val streamID = ByteArray(8) { (it + 1).toByte() }
        val peerID = "aaaabbbbccccdddd"
        val startBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()
        val cancelBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 1,
            kind = VideoBurstPacket.Kind.Canceled
        )!!.encode()
        val lateDataBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 2,
            kind = VideoBurstPacket.Kind.Data(
                block = 0,
                index = 0,
                entriesRegion = VideoBurstPacket.encodeEntries(
                    listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 0, 100L, 0, 1, byteArrayOf(1, 2, 3)))
                )
            )
        )!!.encode()

        val now = System.currentTimeMillis()
        assertTrue(manager.handleFrame(peerID, "alice", isPrivate = false, payload = startBytes, timestampMs = now))
        assertEquals(1, manager.live.value.size)
        assertEquals(1, AppStateStore.publicMessages.value.size)

        assertTrue(manager.handleFrame(peerID, "alice", isPrivate = false, payload = cancelBytes, timestampMs = now + 50))
        assertTrue("canceled stream must be removed from live map", manager.live.value.isEmpty())
        assertTrue("canceled stream bubble must be removed", AppStateStore.publicMessages.value.isEmpty())

        // A late out-of-order media packet must not recreate the stream or bubble.
        assertTrue(manager.handleFrame(peerID, "alice", isPrivate = false, payload = lateDataBytes, timestampMs = now + 100))
        assertTrue("late media packet must not reopen canceled stream", manager.live.value.isEmpty())
        assertTrue("late media packet must not recreate bubble", AppStateStore.publicMessages.value.isEmpty())
    }

    @Test
    fun lateCancelRemovesSilenceClosedReplayAndBlocksReopen() {
        val streamID = ByteArray(8) { (0x10 + it).toByte() }
        val peerID = "bbbbccccddddeeee"
        val startBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()
        val cancelBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 5,
            kind = VideoBurstPacket.Kind.Canceled
        )!!.encode()
        val lateMediaBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 6,
            kind = VideoBurstPacket.Kind.Data(
                block = 1,
                index = 0,
                entriesRegion = VideoBurstPacket.encodeEntries(
                    listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 1, 200L, 0, 1, byteArrayOf(4, 5, 6)))
                )
            )
        )!!.encode()

        // Seed a silence-closed stream entry (endedBySender = false) with a saved replay file and bubble.
        val now = System.currentTimeMillis()
        assertTrue(manager.handleFrame(peerID, "bob", isPrivate = false, payload = startBytes, timestampMs = now))
        val messageID = manager.live.value.keys.single()
        val replayFile = File(tempDir, "video_silence_closed.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        // Transition the active stream to a silence-closed FinishedStream entry using reflection
        // to avoid waiting on MediaCodec/AsyncMp4Writer or real wall-clock sleep.
        val streamsField = LiveVideoManager::class.java.getDeclaredField("streams").apply { isAccessible = true }
        val streamsByMsgField = LiveVideoManager::class.java.getDeclaredField("streamsByMessageId").apply { isAccessible = true }
        val finishedField = LiveVideoManager::class.java.getDeclaredField("finished").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val streamsMap = streamsField.get(manager) as MutableMap<Any, Any>
        @Suppress("UNCHECKED_CAST")
        val byMsgMap = streamsByMsgField.get(manager) as MutableMap<String, Any>
        @Suppress("UNCHECKED_CAST")
        val finishedMap = finishedField.get(manager) as MutableMap<Any, Any>
        val (key, streamObj) = streamsMap.entries.single().let { it.key to it.value }
        val decoderField = streamObj.javaClass.getDeclaredField("decoder").apply { isAccessible = true }
        (decoderField.get(streamObj) as? LiveVideoDecoder)?.stop()
        streamsMap.clear()
        byMsgMap.clear()
        LiveVideoManager::class.java.getDeclaredMethod("publishInfo", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(manager, true)
        val finishedClass = Class.forName("${LiveVideoManager::class.java.name}\$FinishedStream")
        val recordedClass = Class.forName("${LiveVideoManager::class.java.name}\$RecordedSegment")
        val recordedSegment = recordedClass.getDeclaredConstructor(File::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(replayFile, 0L)
        val finishedCtor = finishedClass.declaredConstructors.first().apply { isAccessible = true }
        val closedEntry = finishedCtor.newInstance(
            key,
            messageID,
            "bob",
            replayFile,
            java.util.Date(now),
            now + 60_000L,
            now,
            false,
            listOf(recordedSegment)
        )
        finishedMap[key] = closedEntry

        assertTrue(replayFile.exists())
        assertEquals(1, AppStateStore.publicMessages.value.size)

        // Wire CANCELED arrives after silence timeout: must delete the replay and remove the bubble.
        assertTrue(manager.handleFrame(peerID, "bob", isPrivate = false, payload = cancelBytes, timestampMs = now + 5_000))
        assertFalse("late CANCELED must delete silence-closed replay file", replayFile.exists())
        assertTrue("late CANCELED must remove silence-closed bubble", AppStateStore.publicMessages.value.isEmpty())

        // Subsequent media must not reopen the canceled stream.
        assertTrue(manager.handleFrame(peerID, "bob", isPrivate = false, payload = lateMediaBytes, timestampMs = now + 5_100))
        assertTrue(manager.live.value.isEmpty())
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
    }

    @Test
    fun detachingFullScreenSurfaceRestoresUnderlyingBubbleSurface() {
        val streamID = ByteArray(8) { (0x20 + it).toByte() }
        val peerID = "ccccddddeeeeffff"
        val startBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()

        val now = System.currentTimeMillis()
        assertTrue(manager.handleFrame(peerID, "carol", isPrivate = false, payload = startBytes, timestampMs = now))
        val messageID = manager.live.value.keys.single()

        val bubbleSurface = mock<Surface>().also { whenever(it.isValid).thenReturn(true) }
        val fullScreenSurface = mock<Surface>().also { whenever(it.isValid).thenReturn(true) }

        manager.attachSurface(messageID, bubbleSurface)
        manager.attachSurface(messageID, fullScreenSurface)
        manager.detachSurface(messageID, fullScreenSurface)

        val streamsByMsgField = LiveVideoManager::class.java.getDeclaredField("streamsByMessageId").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val streamObj = (streamsByMsgField.get(manager) as Map<String, Any>)[messageID]
        assertNotNull(streamObj)
        val decoderField = streamObj!!.javaClass.getDeclaredField("decoder").apply { isAccessible = true }
        val decoder = decoderField.get(streamObj) as LiveVideoDecoder
        val surfaceRefField = LiveVideoDecoder::class.java.getDeclaredField("surfaceRef").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val activeSurface = (surfaceRefField.get(decoder) as java.util.concurrent.atomic.AtomicReference<Surface?>).get()
        assertEquals("closing full-screen viewer must restore the inline bubble surface", bubbleSurface, activeSurface)
    }

    @Test
    fun activePublicStreamerTracksPublicStreamAndIgnoresPrivateDmStreams() {
        val now = System.currentTimeMillis()
        val dmStreamID = ByteArray(8) { (0x30 + it).toByte() }
        val dmStart = VideoBurstPacket.create(
            streamID = dmStreamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()
        assertTrue(manager.handleFrame("dddd111122223333", "dave", isPrivate = true, payload = dmStart, timestampMs = now))
        assertEquals("private DM stream must not block public live", null, manager.activePublicStreamer.value)

        val pubStreamID = ByteArray(8) { (0x40 + it).toByte() }
        val pubStart = VideoBurstPacket.create(
            streamID = pubStreamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()
        val pubCancel = VideoBurstPacket.create(
            streamID = pubStreamID,
            sequence = 1,
            kind = VideoBurstPacket.Kind.Canceled
        )!!.encode()
        assertTrue(manager.handleFrame("eeee111122223333", "erin", isPrivate = false, payload = pubStart, timestampMs = now + 50))
        assertEquals("erin", manager.activePublicStreamer.value)

        assertTrue(manager.handleFrame("eeee111122223333", "erin", isPrivate = false, payload = pubCancel, timestampMs = now + 100))
        assertEquals(null, manager.activePublicStreamer.value)
    }

    @Test
    fun reconnectingStreamReleasesLinkBoostAndReacquiresOnResume() {
        val boost = com.bitchat.android.mesh.LiveMediaLinkBoost
        assertFalse("precondition: link boost starts inactive", boost.isActive)

        val streamID = ByteArray(8) { (0x50 + it).toByte() }
        val peerID = "ffff111122223333"
        val startBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 0,
            kind = VideoBurstPacket.Kind.Start(
                LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
            )
        )!!.encode()
        val resumeDataBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 1,
            kind = VideoBurstPacket.Kind.Data(
                block = 0,
                index = 0,
                entriesRegion = VideoBurstPacket.encodeEntries(
                    listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 0, 100L, 0, 1, byteArrayOf(7, 8, 9)))
                )
            )
        )!!.encode()
        val cancelBytes = VideoBurstPacket.create(
            streamID = streamID,
            sequence = 2,
            kind = VideoBurstPacket.Kind.Canceled
        )!!.encode()

        val now = System.currentTimeMillis()
        assertTrue(manager.handleFrame(peerID, "frank", isPrivate = false, payload = startBytes, timestampMs = now))
        assertTrue("active stream must hold link boost", boost.isActive)
        assertEquals("frank", manager.activePublicStreamer.value)

        // Backdate lastPacketMs past QUIET_AFTER_MS (4 s) so the 50 ms ticker transitions to reconnecting.
        val messageID = manager.live.value.keys.single()
        val streamsByMsgField = LiveVideoManager::class.java.getDeclaredField("streamsByMessageId").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val streamObj = (streamsByMsgField.get(manager) as Map<String, Any>)[messageID]!!
        val lastPacketField = streamObj.javaClass.getDeclaredField("lastPacketMs").apply { isAccessible = true }
        lastPacketField.setLong(streamObj, System.currentTimeMillis() - 5_000L)

        val deadline = System.currentTimeMillis() + 2_000L
        while (boost.isActive && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertFalse("reconnecting stream must release link boost so BLE scanning resumes", boost.isActive)
        assertEquals("reconnecting stream must not block other public streamers", null, manager.activePublicStreamer.value)

        // Resuming packets must re-acquire link boost cleanly.
        assertTrue(manager.handleFrame(peerID, "frank", isPrivate = false, payload = resumeDataBytes, timestampMs = System.currentTimeMillis()))
        assertTrue("resumed stream must re-acquire link boost", boost.isActive)
        assertEquals("frank", manager.activePublicStreamer.value)

        // Canceling must release link boost back to zero.
        assertTrue(manager.handleFrame(peerID, "frank", isPrivate = false, payload = cancelBytes, timestampMs = System.currentTimeMillis()))
        assertFalse("canceled stream must leave link boost inactive", boost.isActive)
    }

    @Test
    fun viewerReportAboutAStreamThisPhoneDoesNotSendCreatesNothing() {
        val report = VideoBurstPacket.create(
            streamID = ByteArray(8) { (0x60 + it).toByte() },
            sequence = 0,
            kind = VideoBurstPacket.Kind.Feedback(needsKeyframe = true, queueDelayMs = 300, received = 9, expected = 10)
        )!!.encode()
        val now = System.currentTimeMillis()
        assertTrue(manager.handleFrame("abab111122223333", "gina", isPrivate = false, payload = report, timestampMs = now))
        assertTrue(manager.handleFrame("abab111122223333", "gina", isPrivate = true, payload = report, timestampMs = now))
        assertTrue("a report must never open a stream", manager.live.value.isEmpty())
        assertEquals(null, manager.activePublicStreamer.value)
    }

    @Test
    fun viewerReportsToTheStreamerWhileItWatches() {
        val sent = java.util.concurrent.CopyOnWriteArrayList<Triple<String, Boolean, ByteArray>>()
        val previous = com.bitchat.android.mesh.LiveVideoIngress.feedback
        com.bitchat.android.mesh.LiveVideoIngress.feedback = { peer, isPrivate, payload -> sent += Triple(peer, isPrivate, payload) }
        try {
            val streamID = ByteArray(8) { (0x70 + it).toByte() }
            val peerID = "cdcd111122223333"
            val now = System.currentTimeMillis()
            val start = VideoBurstPacket.create(
                streamID,
                0,
                VideoBurstPacket.Kind.Start(
                    LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE, 500)
                )
            )!!.encode()
            // A picture that is not a keyframe, as a viewer joining mid-stream sees first.
            val delta = VideoBurstPacket.create(
                streamID,
                5,
                VideoBurstPacket.Kind.Data(
                    0,
                    0,
                    VideoBurstPacket.encodeEntries(
                        listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, 3, 400L, 0, 1, byteArrayOf(1, 2, 3)))
                    )
                )
            )!!.encode()
            assertTrue(manager.handleFrame(peerID, "hank", isPrivate = true, payload = start, timestampMs = now))
            assertTrue(manager.handleFrame(peerID, "hank", isPrivate = true, payload = delta, timestampMs = now + 10))

            val deadline = System.currentTimeMillis() + 4_000L
            while (sent.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue("the viewer must report within a few seconds", sent.isNotEmpty())
            val (toPeer, isPrivate, payload) = sent.first()
            assertEquals(peerID, toPeer)
            assertTrue(isPrivate)
            val packet = VideoBurstPacket.decode(payload)!!
            assertArrayEquals(streamID, packet.streamID)
            val feedback = packet.kind as VideoBurstPacket.Kind.Feedback
            // It saw two packets of a stream whose numbering says more were sent, and it has
            // no keyframe to start from.
            assertTrue(feedback.needsKeyframe)
            assertEquals(2, feedback.received)
        } finally {
            com.bitchat.android.mesh.LiveVideoIngress.feedback = previous
        }
    }

    @Test
    fun blockedSendersStreamAndFinalFileAreDroppedButStillRelayed() {
        block()
        for (isPrivate in listOf(true, false)) {
            assertTrue("a valid frame stays eligible for relay", receive(start(), isPrivate))
            assertTrue(receive(picture(1), isPrivate))

            val file = finalFile()
            assertTrue(manager.absorbFinalizedVideo(finalMessage(file, isPrivate)))
            assertFalse("the final file must not stay on the phone", file.exists())
        }
        assertTrue(manager.live.value.isEmpty())
        assertEquals(null, manager.activePublicStreamer.value)
        assertFalse(LiveMediaLinkBoost.isActive)
        assertNoRows()
    }

    @Test
    fun blockingAPersonEndsTheirRunningStreams() {
        val other = "abcdef0123456789"
        assertTrue(receive(start(), isPrivate = true))
        assertTrue(receive(start(), isPrivate = false))
        assertTrue(receive(start(), isPrivate = true, from = other))
        assertEquals(3, manager.live.value.size)

        val chatState = ChatState(TestScope())
        PeerFingerprintManager.getInstance().storeFingerprintForPeer(streamer, noiseKey)
        assertTrue(
            PrivateChatManager(chatState, MessageManager(chatState), DataManager(application), mock(), EnglishStrings)
                .blockPeer(streamer, mock(), announces = false)
        )

        runBlocking { withTimeout(5_000) { manager.live.first { it.size == 1 } } }
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        val row = AppStateStore.privateMessages.value.values.flatten().single()
        assertEquals("another person's stream goes on", other, row.senderPeerID)
    }

    @Test
    fun nextFrameAfterABlockEndsAStreamThatWasNotDiscarded() {
        assertTrue(receive(start(), isPrivate = true))
        block()
        assertTrue(receive(picture(1), isPrivate = true))

        assertTrue(manager.live.value.isEmpty())
        assertFalse(LiveMediaLinkBoost.isActive)
        assertNoRows()
    }

    @Test
    fun streamIsShownAgainOnceItsSenderIsUnblocked() {
        assertTrue(receive(start(), isPrivate = true))
        block()
        assertTrue(receive(picture(1), isPrivate = true))
        clearBlockList()

        assertTrue(receive(picture(2), isPrivate = true))
        assertEquals(1, manager.live.value.size)
        assertEquals(1, AppStateStore.privateMessages.value.values.flatten().size)
    }

    @Test
    fun blockDeletesTheStoredRowOfAStreamWhoseHistoryIsNotLoaded() = runBlocking {
        val database = "live-video-${UUID.randomUUID()}.db"
        val repository = ConversationRepository(
            context = application,
            databaseName = database,
            storageCipher = InMemoryConversationStorageCipher()
        )
        try {
            AppStateStore.setConversationRepositoryForTest(repository)
            AppStateStore.initializeBlockedSenders(application)
            assertTrue(receive(start(), isPrivate = true))
            val text = BitchatMessage(
                id = "TEXT",
                sender = "alice",
                content = "synthetic text",
                timestamp = Date(System.currentTimeMillis() + 1_000L),
                isPrivate = true,
                senderPeerID = streamer
            )
            assertTrue(AppStateStore.addPrivateMessage(streamer, text))
            AppStateStore.awaitConversationPersistence()
            AppStateStore.releasePrivateConversationHistory(streamer)
            assertEquals(listOf("TEXT"), AppStateStore.privateMessages.value.values.flatten().map { it.id })

            block()
            assertTrue(receive(picture(1), isPrivate = true))
            AppStateStore.awaitConversationPersistence()
            assertTrue(AppStateStore.loadPrivateConversationHistory(streamer))

            assertEquals(listOf("TEXT"), AppStateStore.privateMessages.value.values.flatten().map { it.id })
        } finally {
            AppStateStore.setConversationRepositoryForTest(null)
            application.deleteDatabase(database)
        }
    }

    private fun block() = DataManager(application).addBlockedUser(fingerprint)

    private fun clearBlockList() {
        application.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
            .remove("blocked_users")
            .commit()
    }

    private fun assertNoRows() {
        assertTrue(AppStateStore.publicMessages.value.isEmpty())
        assertTrue(AppStateStore.privateMessages.value.values.flatten().isEmpty())
    }

    private fun receive(payload: ByteArray, isPrivate: Boolean, from: String = streamer): Boolean =
        manager.handleFrame(from, "alice", isPrivate, payload, System.currentTimeMillis())

    private fun start(): ByteArray = packet(
        0,
        VideoBurstPacket.Kind.Start(
            LiveVideoConfig(LiveVideoCodec.H264_ANNEX_B, 144, 192, 8, 18, LiveVideoAudioCodec.NONE)
        )
    )

    private fun picture(sequence: Int): ByteArray = packet(
        sequence,
        VideoBurstPacket.Kind.Data(
            block = 0,
            index = sequence,
            entriesRegion = VideoBurstPacket.encodeEntries(
                listOf(LiveVideoEntry(LiveVideoTrack.VIDEO, false, sequence, 100L * sequence, 0, 1, byteArrayOf(1, 2, 3)))
            )
        )
    )

    private fun packet(sequence: Int, kind: VideoBurstPacket.Kind): ByteArray =
        VideoBurstPacket.create(ByteArray(8) { (it + 1).toByte() }, sequence, kind)!!.encode()

    private fun finalFile(): File =
        File(tempDir, "video_0102030405060708.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private fun finalMessage(file: File, isPrivate: Boolean) = BitchatMessage(
        sender = "alice",
        content = file.path,
        type = BitchatMessageType.Video,
        timestamp = Date(),
        isPrivate = isPrivate,
        senderPeerID = streamer
    )
}
