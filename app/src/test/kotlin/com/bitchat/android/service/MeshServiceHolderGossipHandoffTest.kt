package com.bitchat.android.service

import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.sync.GossipMessageArchive
import com.bitchat.android.sync.GossipSyncManager
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The process-wide holder hands the shared gossip archive from one mesh instance to the next. */
class MeshServiceHolderGossipHandoffTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseNowMs = 1_700_000_000_000L
    private val myPeerId = "0011223344556677"
    private val peerA = "1111111111111111"
    private val requesterA = "aaaa1111aaaa1111"

    @Test
    fun `replacement manager in MeshServiceHolder awaits retiring flush before restoring archive`() {
        val nowMs = AtomicLong(baseNowMs)
        val archiveFile = File(tempFolder.root, "sync/handoff-archive.bin")
        val saveStarted = CountDownLatch(1)
        val releaseSave = CountDownLatch(1)
        val loadStartedBeforeSaveFinished = AtomicBoolean(false)
        val saveFinished = AtomicBoolean(false)
        val archive = object : GossipMessageArchive(archiveFile) {
            override fun saveSnapshot(snapshot: ArchiveSnapshot): Boolean {
                saveStarted.countDown()
                assertTrue(releaseSave.await(5, TimeUnit.SECONDS))
                val ok = super.saveSnapshot(snapshot)
                saveFinished.set(true)
                return ok
            }

            override fun loadSnapshot(
                nowMs: Long,
                maxAgeMs: Long,
                maxFutureSkewMs: Long
            ): ArchiveSnapshot {
                if (!saveFinished.get()) {
                    loadStartedBeforeSaveFinished.set(true)
                }
                return super.loadSnapshot(nowMs, maxAgeMs, maxFutureSkewMs)
            }
        }
        val ioScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO
        )
        try {
            MeshServiceHolder.clear()
            val manager1 = GossipSyncManager(
                myPeerID = myPeerId,
                scope = ioScope,
                configProvider = defaultConfig(),
                ioDispatcher = Dispatchers.IO,
                wallClockMs = { nowMs.get() },
                archive = archive
            )
            MeshServiceHolder.setGossipManager(manager1) { it }
            manager1.onPublicPacketSeen(signedMessage(peerA, baseNowMs - 1_000L, "from-manager-1"))

            // Ordinary teardown schedules final flush asynchronously without blocking caller thread.
            MeshServiceHolder.clear()
            assertTrue(saveStarted.await(5, TimeUnit.SECONDS))

            // Replacement manager starts while manager1's final flush is still blocked in save().
            val manager2 = GossipSyncManager(
                myPeerID = myPeerId,
                scope = ioScope,
                configProvider = defaultConfig(),
                ioDispatcher = Dispatchers.IO,
                wallClockMs = { nowMs.get() },
                archive = archive
            )
            MeshServiceHolder.setGossipManager(manager2) { it }
            manager2.start()

            // Release manager1's save and wait for manager2's restore to finish.
            releaseSave.countDown()
            runBlocking { manager2.awaitArchiveIdle() }

            assertFalse(
                "Replacement manager must not load archive before retiring manager's flush completes",
                loadStartedBeforeSaveFinished.get()
            )
            val sent = Collections.synchronizedList(mutableListOf<BitchatPacket>())
            val packetSent = CountDownLatch(1)
            manager2.delegate = object : GossipSyncManager.Delegate {
                override fun sendPacket(packet: BitchatPacket) = Unit
                override fun sendPacketToPeer(peerID: String, packet: BitchatPacket) {
                    sent.add(packet)
                    packetSent.countDown()
                }
                override fun signPacketForBroadcast(packet: BitchatPacket) = packet
            }
            manager2.handleRequestSync(
                requesterA,
                RequestSyncPacket(8, 1, ByteArray(0), SyncTypeFlags.MESSAGE)
            )
            assertTrue(packetSent.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("from-manager-1"), sent.map { String(it.payload) })
            manager2.stop()
        } finally {
            releaseSave.countDown()
            MeshServiceHolder.clear()
            runBlocking {
                MeshServiceHolder.awaitArchiveIdle()
            }
            ioScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    private fun signedMessage(senderHex: String, timestampMs: Long, text: String) = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = MeshPacketUtils.hexStringToByteArray(senderHex),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = text.toByteArray(Charsets.UTF_8),
        signature = ByteArray(64) { 0x33 },
        ttl = 7u
    )

    private fun defaultConfig() = object : GossipSyncManager.ConfigProvider {
        override fun seenCapacity() = 500
        override fun gcsMaxBytes() = 400
        override fun gcsTargetFpr() = 0.01
    }
}
