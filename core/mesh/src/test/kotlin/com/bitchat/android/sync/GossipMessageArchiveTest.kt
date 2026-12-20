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

    private fun signedBroadcastMessage(timestampMs: Long, text: String) = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = ByteArray(8) { 0x11 },
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = timestampMs.toULong(),
        payload = text.toByteArray(Charsets.UTF_8),
        signature = ByteArray(64) { 0x5A },
        ttl = 7u
    )
}
