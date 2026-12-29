package com.bitchat.android.sync

import android.os.Build
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class GossipMessageArchiveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val nowMs = 1_700_000_000_000L

    @Test
    fun `default file lives under noBackupFilesDir sync directory`() {
        val context = RuntimeEnvironment.getApplication()
        val file = GossipMessageArchive.defaultFile(context)

        assertTrue(file.absolutePath.startsWith(context.noBackupFilesDir.absolutePath))
        assertFalse(file.absolutePath.startsWith(context.filesDir.absolutePath))
        assertEquals("public-messages.bin", file.name)
        assertEquals("sync", file.parentFile?.name)
    }

    @Test
    fun `round trips fresh signed broadcast messages and filters unsigned private and stale packets`() {
        val file = File(tempFolder.root, "sync/public-messages.bin")
        val archive = GossipMessageArchive(file)

        val valid1 = signedBroadcastMessage(nowMs - 10_000L, "msg-1")
        val valid2 = signedBroadcastMessage(nowMs - 5_000L, "msg-2")
        val stale = signedBroadcastMessage(nowMs - BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS - 1_000L, "stale")
        val tooFuture = signedBroadcastMessage(nowMs + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS + 1_000L, "future")
        val unsigned = valid1.copy(signature = null, payload = "unsigned".toByteArray())
        val directed = valid1.copy(recipientID = ByteArray(8) { 0x99.toByte() }, payload = "private".toByteArray())
        val announce = valid1.copy(type = MessageType.ANNOUNCE.value)

        assertTrue(archive.save(listOf(valid1, valid2, stale, tooFuture, unsigned, directed, announce)))
        assertTrue(file.exists())
        assertFalse(File(file.path + ".tmp").exists())

        val restored = archive.load(nowMs = nowMs)
        assertEquals(2, restored.size)
        assertEquals("msg-1", String(restored[0].payload))
        assertEquals("msg-2", String(restored[1].payload))
    }

    @Test
    fun `enforces max packet count and total byte bounds keeping newest`() {
        val file = File(tempFolder.root, "bounded.bin")
        val archive = GossipMessageArchive(file, maxPackets = 3, maxTotalBytes = 1024)

        val packets = (1..5).map { i ->
            signedBroadcastMessage(nowMs - (5 - i) * 1_000L, "message-$i")
        }
        assertTrue(archive.save(packets))

        val restored = archive.load(nowMs = nowMs)
        assertEquals(listOf("message-3", "message-4", "message-5"), restored.map { String(it.payload) })

        // Tight byte budget fits only a subset of large packets.
        val tinyArchive = GossipMessageArchive(File(tempFolder.root, "tiny.bin"), maxPackets = 10, maxTotalBytes = 350)
        val bigPackets = (1..5).map { i ->
            signedBroadcastMessage(nowMs - (5 - i) * 1_000L, "x".repeat(120) + "-$i")
        }
        assertTrue(tinyArchive.save(bigPackets))
        val restoredTiny = tinyArchive.load(nowMs = nowMs)
        assertTrue("Expected at least one packet to fit", restoredTiny.isNotEmpty())
        assertTrue("Expected byte budget to cap restored packets", restoredTiny.size < bigPackets.size)
        assertTrue(String(restoredTiny.last().payload).endsWith("-5"))
    }

    @Test
    fun `ignores corrupt magic version or truncated trailing entries safely`() {
        val file = File(tempFolder.root, "corrupt.bin")
        val archive = GossipMessageArchive(file)

        file.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09))
        assertTrue(archive.load(nowMs = nowMs).isEmpty())

        val p1 = signedBroadcastMessage(nowMs - 2_000L, "first")
        val p2 = signedBroadcastMessage(nowMs - 1_000L, "second")
        assertTrue(archive.save(listOf(p1, p2)))

        // Truncate midway through the second packet; first packet must still recover safely.
        val full = file.readBytes()
        file.writeBytes(full.copyOf(full.size - 10))
        val recovered = archive.load(nowMs = nowMs)
        assertEquals(1, recovered.size)
        assertEquals("first", String(recovered[0].payload))
    }

    @Test
    fun `wipe and wipeDefault remove archive and tmp files`() {
        val context = RuntimeEnvironment.getApplication()
        val defaultFile = GossipMessageArchive.defaultFile(context)
        val tmpFile = File(defaultFile.path + ".tmp")
        defaultFile.parentFile?.mkdirs()
        assertTrue(GossipMessageArchive(context).save(listOf(signedBroadcastMessage(nowMs, "hello"))))
        tmpFile.writeBytes(byteArrayOf(1, 2, 3))

        assertTrue(defaultFile.exists())
        assertTrue(tmpFile.exists())
        assertTrue(GossipMessageArchive.wipeDefault(context))
        assertFalse(defaultFile.exists())
        assertFalse(tmpFile.exists())
    }

    @Test
    fun `v2 snapshot round trips messages with matching sender announcements and drops orphan announces`() {
        val file = File(tempFolder.root, "sync/v2-archive.bin")
        val archive = GossipMessageArchive(file)

        val senderA = ByteArray(8) { 0x11 }
        val senderB = ByteArray(8) { 0x22 }
        val senderOrphan = ByteArray(8) { 0x33 }

        val msgA = signedBroadcastMessage(nowMs - 20_000L, "hello-A", senderA)
        val msgB = signedBroadcastMessage(nowMs - 10_000L, "hello-B", senderB)
        val olderAnnounceA = signedAnnounce(nowMs - 60_000L, senderA, byteArrayOf(1))
        val newerAnnounceA = signedAnnounce(nowMs - 30_000L, senderA, byteArrayOf(2))
        val announceB = signedAnnounce(nowMs - BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS - 60_000L, senderB, byteArrayOf(3))
        val orphanAnnounce = signedAnnounce(nowMs - 5_000L, senderOrphan, byteArrayOf(4))

        assertTrue(
            archive.saveSnapshot(
                GossipMessageArchive.ArchiveSnapshot(
                    messages = listOf(msgA, msgB),
                    announcements = listOf(olderAnnounceA, newerAnnounceA, announceB, orphanAnnounce)
                )
            )
        )

        val loaded = archive.loadSnapshot(nowMs = nowMs)
        assertEquals(listOf("hello-A", "hello-B"), loaded.messages.map { String(it.payload) })
        assertEquals(2, loaded.announcements.size)
        val restoredA = loaded.announcements.first { it.senderID.contentEquals(senderA) }
        assertEquals(byteArrayOf(2).toList(), restoredA.payload.toList())
        assertTrue(loaded.announcements.any { it.senderID.contentEquals(senderB) })
        assertFalse(loaded.announcements.any { it.senderID.contentEquals(senderOrphan) })
    }

    @Test
    fun `v1 archive files remain readable with empty announcements`() {
        val file = File(tempFolder.root, "sync/legacy-v1.bin")
        val archive = GossipMessageArchive(file)

        val msg = signedBroadcastMessage(nowMs - 5_000L, "legacy-v1-msg")
        val encoded = com.bitchat.android.protocol.BinaryProtocol.encode(msg, padding = false)!!
        file.parentFile?.mkdirs()
        java.io.DataOutputStream(file.outputStream()).use { out ->
            out.write(byteArrayOf('B'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'A'.code.toByte()))
            out.writeByte(1) // v1
            out.writeInt(1)
            out.writeInt(encoded.size)
            out.write(encoded)
        }

        val loaded = archive.loadSnapshot(nowMs = nowMs)
        assertEquals(listOf("legacy-v1-msg"), loaded.messages.map { String(it.payload) })
        assertTrue(loaded.announcements.isEmpty())
    }

    @Test
    fun `saveSnapshot reserves sender announcement bytes alongside first message under tight byte budget`() {
        val senderA = ByteArray(8) { 0x11 }
        val senderB = ByteArray(8) { 0x22 }
        val msgA = signedBroadcastMessage(nowMs - 2_000L, "A".repeat(140), senderA)
        val msgB = signedBroadcastMessage(nowMs - 1_000L, "B".repeat(140), senderB)
        val annA = signedAnnounce(nowMs - 20_000L, senderA, ByteArray(80) { 0x0A })
        val annB = signedAnnounce(nowMs - 10_000L, senderB, ByteArray(80) { 0x0B })

        val msgAEntry = 4 + com.bitchat.android.protocol.BinaryProtocol.encode(msgA, padding = false)!!.size
        val msgBEntry = 4 + com.bitchat.android.protocol.BinaryProtocol.encode(msgB, padding = false)!!.size
        val annBEntry = 4 + com.bitchat.android.protocol.BinaryProtocol.encode(annB, padding = false)!!.size
        // Budget fits msgB + msgA alone (which would starve BOTH announces), OR msgB + annB together.
        val tightBudget = maxOf(13 + msgBEntry + annBEntry, 13 + msgBEntry + msgAEntry)
        val file = File(tempFolder.root, "sync/tight-v2-budget.bin")
        val archive = GossipMessageArchive(file, maxPackets = 10, maxTotalBytes = tightBudget)

        assertTrue(
            archive.saveSnapshot(
                GossipMessageArchive.ArchiveSnapshot(
                    messages = listOf(msgA, msgB),
                    announcements = listOf(annA, annB)
                )
            )
        )
        assertTrue("Archive file size must stay within maxTotalBytes", file.length() <= tightBudget)

        val loaded = archive.loadSnapshot(nowMs = nowMs)
        assertEquals(1, loaded.messages.size)
        assertTrue("Newest message (sender B) must be retained", loaded.messages[0].senderID.contentEquals(senderB))
        assertEquals(1, loaded.announcements.size)
        assertTrue(
            "Sender B's announcement must be reserved alongside sender B's message",
            loaded.announcements[0].senderID.contentEquals(senderB)
        )
    }

    private fun signedBroadcastMessage(
        timestampMs: Long,
        text: String,
        senderID: ByteArray = ByteArray(8) { 0x11 }
    ) = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = senderID,
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = text.toByteArray(Charsets.UTF_8),
        signature = ByteArray(64) { 0x5A },
        ttl = 7u
    )

    private fun signedAnnounce(
        timestampMs: Long,
        senderID: ByteArray,
        payload: ByteArray
    ) = BitchatPacket(
        version = 1u,
        type = MessageType.ANNOUNCE.value,
        senderID = senderID,
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = payload,
        signature = ByteArray(64) { 0x6B },
        ttl = 7u
    )
}
