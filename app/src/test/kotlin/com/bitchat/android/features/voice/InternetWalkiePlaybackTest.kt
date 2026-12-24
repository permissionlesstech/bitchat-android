package com.bitchat.android.features.voice

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.features.voice.GroupVoiceRoute
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.RemoteMediaReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.Base64
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class InternetWalkiePlaybackTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakePlaybackHandle(
        val file: File,
        private val onLevel: (Float) -> Unit,
        private val onFinished: (Boolean, Long) -> Unit
    ) : WalkiePlaybackHandle {
        var stopCalls = 0
            private set
        var finished = false
            private set

        fun emitLevel(level: Float) {
            onLevel(level)
        }

        fun finish(completedNormally: Boolean, durationMs: Long) {
            if (finished) return
            finished = true
            onLevel(0f)
            onFinished(completedNormally, durationMs)
        }

        override fun stop() {
            stopCalls++
            if (!finished) {
                finished = true
                onLevel(0f)
                onFinished(false, 0L)
            }
        }
    }

    /** Holds the speaker until the test says the buffered audio has played out. */
    private class FakeLivePlayer(
        private val onLevel: (Float) -> Unit,
        private val onFinished: () -> Unit
    ) : LivePlaybackHandle {
        var stopCalls = 0
            private set

        fun emitLevel(level: Float) = onLevel(level)

        fun playOut() {
            onLevel(0f)
            onFinished()
        }

        override fun enqueue(accessUnits: List<ByteArray>) = Unit
        override fun finishAfterDrain() = Unit
        override fun stop() {
            stopCalls++
        }
    }

    private val application: Application = RuntimeEnvironment.getApplication()
    /** Made anew, since the one of an earlier test listens to the headphones of its application. */
    private val liveVoice = run {
        LiveVoiceManager::class.java.getDeclaredField("instance")
            .apply { isAccessible = true }.set(null, null)
        LiveVoiceManager.getInstance(application)
    }
    private val talker = "aabbccddeeff0011"
    private val groupID = ByteArray(16) { (0xB0 + it).toByte() }
    private val group = GroupIds.peerID(groupID)
    private val otherGroup = GroupIds.peerID(ByteArray(16) { (0xC0 + it).toByte() })
    private val route = GroupVoiceRoute(group, "Crew", "alice")
    private val burstID = ByteArray(8) { (it + 1).toByte() }
    private val burstHex = VoiceBurstPacket.burstIDHex(burstID)
    private val burstID2 = ByteArray(8) { (0x10 + it).toByte() }
    private val burstHex2 = VoiceBurstPacket.burstIDHex(burstID2)
    private val frame = ByteArray(40) { 0x42 }
    private val createdPlayers = mutableListOf<FakePlaybackHandle>()
    private val livePlayers = mutableListOf<FakeLivePlayer>()
    private var nowMs = 1_000_000L

    @Before
    fun setUp() {
        createdPlayers.clear()
        livePlayers.clear()
        AppStateStore.clear()
        LiveVoicePreferences.setEnabled(application, true)
        liveVoice.setAppForeground(false)
        liveVoice.clearWalkieTuning()
        liveVoice.clearVisibleConversation()
        liveVoice.reset()
        liveVoice.filePlayerFactoryForTest = { file, onLevel, onFinished ->
            FakePlaybackHandle(file, onLevel, onFinished).also(createdPlayers::add)
        }
        liveVoice.livePlayerFactoryForTest = { onLevel, onFinished ->
            FakeLivePlayer(onLevel, onFinished).also(livePlayers::add)
        }
        liveVoice.clockForTest = { nowMs }
    }

    @After
    fun tearDown() {
        liveVoice.filePlayerFactoryForTest = null
        liveVoice.livePlayerFactoryForTest = null
        liveVoice.clockForTest = null
        liveVoice.setAppForeground(false)
        liveVoice.clearWalkieTuning()
        liveVoice.clearVisibleConversation()
        liveVoice.reset()
        LiveVoicePreferences.setEnabled(application, true)
        AppStateStore.clear()
    }

    private fun audioFile(name: String = "voice_$burstHex.m4a"): File =
        folder.newFile(name).apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04)) }

    private fun startPacket(id: ByteArray = burstID) =
        VoiceBurstPacket.create(id, 0, VoiceBurstPacket.Kind.Start(VoiceBurstCodec.AAC_LC_16K_MONO), groupID)!!.encode()

    private fun framesPacket(sequence: Int, id: ByteArray = burstID) =
        VoiceBurstPacket.create(id, sequence, VoiceBurstPacket.Kind.Frames(listOf(frame)), groupID)!!.encode()

    private fun endPacket(total: Int, id: ByteArray = burstID) =
        VoiceBurstPacket.create(id, total + 1, VoiceBurstPacket.Kind.End(total, 128L), groupID)!!.encode()

    private fun sendBle(vararg payloads: ByteArray) {
        payloads.forEach { payload ->
            assertTrue(liveVoice.handleGroupFrame(talker, route, payload, 1_000L))
        }
    }

    private fun groupNote(fileName: String = "voice_$burstHex.m4a") = BitchatMessage(
        id = "NOTE-1",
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
        recipientNickname = "Crew",
        senderPeerID = talker,
        wireMessageID = "NOTE-1"
    )

    @Test
    fun internetBurstPlaysWhenWalkieTunedToGroupAndUpdatesTalkersLevelAndEvents() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        assertTrue(liveVoice.isWalkieTunedToGroup(group))
        assertTrue(liveVoice.isWalkieTunedToGroup(group.uppercase()))
        assertFalse(liveVoice.isWalkieTunedToGroup(otherGroup))

        val events = mutableListOf<LiveVoiceEvent>()
        val collectJob = launch {
            liveVoice.events.collect { events += it }
        }
        // Let collector subscribe before emitting.
        kotlinx.coroutines.yield()

        val file = audioFile()
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex.uppercase()))
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex.uppercase()))
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.claimInternetGroupBurst(talker, group, burstHex))

        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex.uppercase(), file))
        assertEquals(1, createdPlayers.size)
        assertEquals(
            listOf(
                LiveTalker(
                    peerID = talker,
                    nickname = "alice",
                    scope = LiveVoiceScope.GROUP,
                    groupConversationID = group,
                    transport = LiveVoiceTransport.INTERNET
                )
            ),
            liveVoice.activeTalkers.value
        )

        val player = createdPlayers.single()
        player.emitLevel(0.65f)
        assertEquals(0.65f, liveVoice.playbackLevel.value, 0.0001f)

        player.finish(completedNormally = true, durationMs = 1_450L)
        kotlinx.coroutines.yield()

        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
        assertEquals(
            listOf(
                LiveVoiceEvent.Started(talker, burstHex, LiveVoiceScope.GROUP),
                LiveVoiceEvent.InternetPlayed(
                    peerID = talker,
                    burstID = burstHex,
                    scope = LiveVoiceScope.GROUP,
                    conversationID = group,
                    path = file.absolutePath,
                    durationMs = 1_450L
                )
            ),
            events
        )
        // Already played bursts cannot auto-play again.
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))

        collectJob.cancel()
    }

    @Test
    fun bleFirstThenInternetSkipsInternetPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        sendBle(startPacket(), framesPacket(1), endPacket(total = 1))
        assertTrue(liveVoice.activeTalkers.value.isEmpty())

        val file = audioFile()
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(createdPlayers.isEmpty())
    }

    @Test
    fun bleCompletedWithAbsorbedNoteStillBlocksDuplicateInternetPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        sendBle(startPacket(), framesPacket(1))
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, groupNote()))
        sendBle(framesPacket(2), endPacket(total = 2))

        val file = audioFile()
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(createdPlayers.isEmpty())
    }

    @Test
    fun internetFirstThenLateBleFramesAreDroppedWithoutDuplicateRowOrPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))

        // Late BLE frames arriving while internet burst is playing are dropped.
        sendBle(startPacket(), framesPacket(1))
        assertTrue(AppStateStore.privateMessages.value[group].orEmpty().isEmpty())
        assertEquals(
            listOf(LiveVoiceTransport.INTERNET),
            liveVoice.activeTalkers.value.map { it.transport }
        )

        createdPlayers.single().finish(completedNormally = true, durationMs = 1_000L)

        // Late BLE frames arriving after internet burst finished are also dropped.
        sendBle(startPacket(), framesPacket(1), endPacket(total = 1))
        assertTrue(AppStateStore.privateMessages.value[group].orEmpty().isEmpty())
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun raceInternetClaimedThenBleArrivesBeforeDownloadFinishesSkipsInternetPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        // BLE frames arrive while download is still in flight.
        sendBle(startPacket(), framesPacket(1))
        assertEquals(
            listOf(LiveVoiceTransport.MESH),
            liveVoice.activeTalkers.value.map { it.transport }
        )

        // Download finishes while BLE is still active -> internet playback must be skipped.
        val file = audioFile()
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(createdPlayers.isEmpty())

        // After BLE completes, internet playback is still skipped.
        sendBle(framesPacket(2), endPacket(total = 2))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(createdPlayers.isEmpty())
    }

    @Test
    fun bleDroppedMidHoldAllowsInternetFallbackAfterIncompleteFinalize() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        sendBle(startPacket(), framesPacket(1), framesPacket(3), endPacket(total = 3))
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }

        val liveRow = AppStateStore.privateMessages.value[group].orEmpty().single()
        val note = groupNote()
        assertTrue(liveVoice.absorbFinalizedGroupNote(group, note))
        assertEquals(note.copy(timestamp = liveRow.timestamp), AppStateStore.privateMessages.value[group].orEmpty().single())

        val file = audioFile()
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        livePlayers.single().playOut()
        assertEquals(1, createdPlayers.size)
        assertEquals(
            listOf(LiveVoiceTransport.INTERNET),
            liveVoice.activeTalkers.value.map { it.transport }
        )
        createdPlayers.single().finish(completedNormally = true, durationMs = 2_000L)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun bleBurstStopsUnrelatedActiveInternetPlaybackToAvoidSpeakerOverlap() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        val internetPlayer = createdPlayers.single()
        internetPlayer.emitLevel(0.5f)

        // A different burst arrives over BLE on the same audible group.
        sendBle(startPacket(burstID2), framesPacket(1, burstID2))

        assertEquals(1, internetPlayer.stopCalls)
        assertEquals(
            listOf(LiveVoiceTransport.MESH),
            liveVoice.activeTalkers.value.map { it.transport }
        )
    }

    @Test
    fun internetClipsPlayInTheOrderTheyArrivedWithoutCuttingEachOtherOff() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file1 = audioFile("voice_$burstHex.m4a")
        val file2 = audioFile("voice_$burstHex2.m4a")
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file1))
        val first = createdPlayers[0]
        first.emitLevel(0.8f)
        assertEquals(0.8f, liveVoice.playbackLevel.value, 0.0001f)

        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex2, file2))
        assertEquals("the second clip waits its turn", listOf(first), createdPlayers.toList())
        assertEquals(0, first.stopCalls)
        first.finish(completedNormally = true, durationMs = 1_000L)
        val second = createdPlayers[1]

        // A late level from the finished first player must not move the meter.
        first.emitLevel(0.95f)
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
        second.emitLevel(0.45f)
        assertEquals(0.45f, liveVoice.playbackLevel.value, 0.0001f)
        assertEquals(1, liveVoice.activeTalkers.value.size)
    }

    @Test
    fun discardGroupStopsActiveInternetPlaybackAndClearsGroupState() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        val player = createdPlayers.single()
        player.emitLevel(0.7f)

        liveVoice.discardGroup(group)

        assertEquals(1, player.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
        // Played/claimed entries for the discarded group were cleared.
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
    }

    @Test
    fun backgroundingStopsActiveInternetPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        val player = createdPlayers.single()
        player.emitLevel(0.6f)

        liveVoice.setAppForeground(false)

        assertEquals(1, player.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
        assertFalse(liveVoice.isWalkieTunedToGroup(group))
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex2))
    }

    @Test
    fun retuningAwayAndClearingWalkieTuningStopActiveInternetPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file1 = audioFile("voice_$burstHex.m4a")
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file1))
        val first = createdPlayers[0]
        first.emitLevel(0.5f)

        // Retune to another channel -> stops active internet playback.
        liveVoice.tuneWalkie(LiveVoiceScope.PUBLIC_MESH, null)
        assertEquals(1, first.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)

        // Retune back to group, start a new burst, then clear walkie tuning (no visible group).
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val file2 = audioFile("voice_$burstHex2.m4a")
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex2, file2))
        val second = createdPlayers[1]
        second.emitLevel(0.5f)

        liveVoice.clearWalkieTuning()
        assertEquals(1, second.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
    }

    @Test
    fun resetStopsActiveInternetPlaybackAndClearsDedupState() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        val file = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        val player = createdPlayers.single()
        player.emitLevel(0.4f)

        liveVoice.reset()

        assertEquals(1, player.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
    }

    @Test
    fun untunedGroupOrDisabledLiveVoiceDoesNotAutoplay() {
        val file = audioFile()

        // Not foreground.
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))

        // Foreground, but tuned to a different group.
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, otherGroup)
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))

        // Tuned to the right group, but live voice preference is disabled.
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        LiveVoicePreferences.setEnabled(application, false)
        assertFalse(liveVoice.isWalkieTunedToGroup(group))
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(createdPlayers.isEmpty())
    }

    @Test
    fun releaseClaimAndMissingFileAllowSubsequentPlayback() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        liveVoice.releaseInternetGroupBurst(talker, group, burstHex)
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))

        // Missing file fails without poisoning playedBursts.
        val missing = File(folder.root, "does_not_exist.m4a")
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, missing))
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))

        val valid = audioFile()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, valid))
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun absorbFinalizedGroupNoteTriggersRecoveryForAlreadyFinishedIncompleteBleBurst() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        // BLE drops packet 2 and finalizes incomplete.
        sendBle(startPacket(), framesPacket(1), framesPacket(3), endPacket(total = 3))
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }

        val recovered = mutableListOf<BitchatMessage>()
        var heldLockDuringCallback = false
        val absorbed = liveVoice.absorbFinalizedGroupNote(group, groupNote()) {
            heldLockDuringCallback = Thread.holdsLock(liveVoice)
            recovered += it
        }

        assertTrue(absorbed)
        assertFalse(heldLockDuringCallback)
        assertEquals(1, recovered.size)
        assertEquals("NOTE-1", recovered.single().id)
        // Recovery can immediately claim and play the complete Blossom clip.
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, audioFile()))
        livePlayers.single().playOut()
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun absorbFinalizedGroupNoteTriggersRecoveryWhenActiveBleBurstFinalizesIncomplete() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        // BLE starts, then internet note arrives before BLE finishes, then BLE drops packet 2.
        sendBle(startPacket(), framesPacket(1))
        val recovered = kotlinx.coroutines.CompletableDeferred<BitchatMessage>()
        val heldLockDuringCallback = java.util.concurrent.atomic.AtomicBoolean(true)
        val absorbed = liveVoice.absorbFinalizedGroupNote(group, groupNote()) {
            heldLockDuringCallback.set(Thread.holdsLock(liveVoice))
            recovered.complete(it)
        }

        assertTrue(absorbed)
        assertFalse(recovered.isCompleted)

        sendBle(framesPacket(3), endPacket(total = 3))
        val restored = withTimeout(10_000) { recovered.await() }
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }

        assertFalse(heldLockDuringCallback.get())
        assertEquals("NOTE-1", restored.id)
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, audioFile()))
        livePlayers.single().playOut()
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun switchingVisibleConversationStopsActiveInternetPlaybackAndReleasesClaims() {
        liveVoice.setAppForeground(true)
        liveVoice.showGroup(group)
        val file = audioFile()
        val secondBurstHex = "aabbccddeeff0011"

        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file))
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, secondBurstHex))
        val player = createdPlayers.single()
        player.emitLevel(0.7f)

        // Navigating to #mesh must stop the group's internet playback and release pending claims.
        liveVoice.showPublicMesh()

        assertEquals(1, player.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertEquals(0f, liveVoice.playbackLevel.value, 0.0001f)

        // Returning to the group allows the previously claimed burst to be claimed again.
        liveVoice.showGroup(group)
        assertTrue(liveVoice.canAutoplayInternetGroupBurst(talker, group, secondBurstHex))

        // Switching to a DM or another group also stops playback.
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, secondBurstHex, file))
        val secondPlayer = createdPlayers.last()
        liveVoice.showDirectMessage("1111222233334444")
        assertEquals(1, secondPlayer.stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun requireClaimPreventsLatePlaybackAfterDiscardBackgroundOrRetune() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val file = audioFile()
        val burstTwo = "1122334455667788"
        val burstThree = "8877665544332211"

        // Leaving/discarding the group revokes the claim even if walkie tuning has not cleared yet.
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        liveVoice.discardGroup(group)
        assertFalse(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstHex, file, requireClaim = true
            )
        )

        // Backgrounding and returning to foreground revokes stale in-flight claims.
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstTwo))
        liveVoice.setAppForeground(false)
        liveVoice.setAppForeground(true)
        assertFalse(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstTwo, file, requireClaim = true
            )
        )

        // Retuning away and back revokes the old claim; an active claim plays normally.
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstThree))
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, otherGroup)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        assertFalse(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstThree, file, requireClaim = true
            )
        )

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstThree))
        assertTrue(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstThree, file, requireClaim = true
            )
        )
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun internetClipQueuesBehindActiveLiveBleSpeakerAndPlaysAfterBleFinishes() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val internetFile = audioFile("voice_$burstHex2.m4a")

        // Peer B is actively speaking live over BLE.
        sendBle(startPacket(burstID), framesPacket(1, burstID))
        assertEquals(
            listOf(LiveVoiceTransport.MESH),
            liveVoice.activeTalkers.value.map { it.transport }
        )

        // Peer A's delayed internet clip arrives mid-BLE burst -> must NOT preempt BLE.
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex2))
        assertTrue(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstHex2, internetFile, requireClaim = true
            )
        )
        assertTrue(createdPlayers.isEmpty())
        assertEquals(
            listOf(LiveVoiceTransport.MESH),
            liveVoice.activeTalkers.value.map { it.transport }
        )

        // The burst is over, but its last buffered words are still being played.
        sendBle(framesPacket(2, burstID), endPacket(total = 2, id = burstID))
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        assertTrue(createdPlayers.isEmpty())
        livePlayers.single().emitLevel(0.4f)
        assertEquals(0.4f, liveVoice.playbackLevel.value, 0.0001f)

        // Once the speaker is free, the queued internet clip starts automatically.
        livePlayers.single().playOut()
        assertEquals(1, createdPlayers.size)
        assertEquals(
            listOf(LiveVoiceTransport.INTERNET),
            liveVoice.activeTalkers.value.map { it.transport }
        )

        createdPlayers.single().finish(completedNormally = true, durationMs = 1_200L)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
    }

    @Test
    fun queuedInternetClipIsDroppedWhenRetunedAwayBeforeBleFinishes() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val internetFile = audioFile("voice_$burstHex2.m4a")

        sendBle(startPacket(burstID), framesPacket(1, burstID))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex2, internetFile))
        assertTrue(createdPlayers.isEmpty())

        // User retunes away before BLE ends -> queued clip for old group must be discarded.
        liveVoice.tuneWalkie(LiveVoiceScope.PUBLIC_MESH, null)
        sendBle(framesPacket(2, burstID), endPacket(total = 2, id = burstID))
        livePlayers.single().playOut()

        assertTrue(createdPlayers.isEmpty())
    }

    @Test
    fun newerInternetClipDoesNotOvertakeOneQueuedDuringALiveBurst() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val ids = listOf("a1", "a2", "a3").map { it.repeat(8) }
        val files = ids.map { audioFile("voice_$it.m4a") }

        sendBle(startPacket(), framesPacket(1))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, ids[0], files[0]))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, ids[1], files[1]))
        sendBle(framesPacket(2), endPacket(total = 2))
        livePlayers.single().playOut()
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, ids[2], files[2]))

        repeat(3) { createdPlayers[it].finish(completedNormally = true, durationMs = 1_000L) }
        assertEquals(files, createdPlayers.map { it.file })
        assertTrue(createdPlayers.all { it.stopCalls == 0 })
    }

    @Test
    fun unplayableInternetClipDoesNotHoldUpTheNextOne() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val next = audioFile("voice_$burstHex2.m4a")

        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, audioFile()))
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex2, next))
        createdPlayers.single().finish(completedNormally = false, durationMs = 0L)

        assertEquals(next, createdPlayers.last().file)
        assertEquals(2, createdPlayers.size)
    }

    @Test
    fun clipDownloadedDuringALiveBurstPlaysIfThatBurstTurnsOutIncomplete() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        val file = audioFile()

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        sendBle(startPacket(), framesPacket(1))
        assertFalse(
            liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, file, requireClaim = true)
        )
        // Packet 2 never arrives.
        sendBle(framesPacket(3), endPacket(total = 3))
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }
        assertTrue(createdPlayers.isEmpty())
        livePlayers.single().playOut()

        assertEquals(file, createdPlayers.single().file)
    }

    @Test
    fun clipThatTookTooLongToDownloadDoesNotPlayAloud() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
        nowMs += 59_000L
        assertTrue(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstHex, audioFile(), requireClaim = true
            )
        )
        createdPlayers.single().finish(completedNormally = true, durationMs = 1_000L)

        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, burstHex2))
        nowMs += 61_000L
        assertFalse(
            liveVoice.playInternetGroupBurst(
                talker, "alice", group, burstHex2, audioFile("voice_$burstHex2.m4a"), requireClaim = true
            )
        )
        assertEquals(1, createdPlayers.size)
    }

    @Test
    fun absorbFinalizedGroupNoteDoesNotTriggerRecoveryWhenActiveBleBurstCompletesCleanly() = runBlocking {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)

        sendBle(startPacket(), framesPacket(1))
        val recovered = mutableListOf<BitchatMessage>()
        val absorbed = liveVoice.absorbFinalizedGroupNote(group, groupNote()) { recovered += it }
        assertTrue(absorbed)

        sendBle(framesPacket(2), endPacket(total = 2))
        withTimeout(10_000) { liveVoice.activeTalkers.first { it.isEmpty() } }

        assertTrue(recovered.isEmpty())
        assertFalse(liveVoice.claimInternetGroupBurst(talker, group, burstHex))
    }

    @Test
    fun takingOffTheHeadphonesSilencesTheVoiceBeingHeardButNotTheNextOne() {
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        sendBle(startPacket(), framesPacket(1))
        livePlayers.single().emitLevel(0.7f)
        // Its whole recording is there too, and would play if the stream turned out incomplete.
        val recording = audioFile()
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, recording))

        removeHeadphones()

        assertTrue(livePlayers.single().stopCalls > 0)
        assertEquals(0f, liveVoice.playbackLevel.value, 0f)
        // Still received, so that it can be played from its row.
        assertEquals(1, liveVoice.activeTalkers.value.size)
        sendBle(framesPacket(3), endPacket(3))
        liveVoice.absorbFinalizedGroupNote(group, groupNote())
        assertFalse(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, recording))
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex))
        assertTrue(createdPlayers.isEmpty())

        sendBle(startPacket(burstID2), framesPacket(1, burstID2))
        assertEquals(2, livePlayers.size)
        assertEquals(0, livePlayers.last().stopCalls)
    }

    @Test
    fun takingOffTheHeadphonesSilencesClipsThatPlayWaitOrDownload() {
        val thirdBurst = "3030303030303030"
        liveVoice.setAppForeground(true)
        liveVoice.tuneWalkie(LiveVoiceScope.GROUP, group)
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex, audioFile()))
        val waiting = audioFile("voice_$burstHex2.m4a")
        assertTrue(liveVoice.playInternetGroupBurst(talker, "alice", group, burstHex2, waiting))
        assertTrue(liveVoice.claimInternetGroupBurst(talker, group, thirdBurst))

        removeHeadphones()

        assertEquals(1, createdPlayers.single().stopCalls)
        assertTrue(liveVoice.activeTalkers.value.isEmpty())
        val downloaded = audioFile("voice_$thirdBurst.m4a")
        assertFalse(
            liveVoice.playInternetGroupBurst(talker, "alice", group, thirdBurst, downloaded, requireClaim = true)
        )
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, thirdBurst))
        assertFalse(liveVoice.canAutoplayInternetGroupBurst(talker, group, burstHex2))
        assertEquals(1, createdPlayers.size)
    }

    /** What Android says when headphones are unplugged or their Bluetooth connection ends. */
    private fun removeHeadphones() {
        application.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
    }
}
