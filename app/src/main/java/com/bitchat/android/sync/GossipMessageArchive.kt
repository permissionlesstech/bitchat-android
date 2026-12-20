package com.bitchat.android.sync

import android.content.Context
import android.util.Log
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Bounded binary archive of fresh signed public broadcast MESSAGE packets stored under
 * [Context.getNoBackupFilesDir] so phone clients retain up to 6 hours of public mesh history
 * across process restarts without backing it up to the cloud.
 *
 * Wire format (big-endian):
 * - 4-byte magic: "BCGA"
 * - 1-byte version: 1
 * - 4-byte uint31 packet count
 * - Repeated: 4-byte length + unpadded [BinaryProtocol.encode] packet bytes
 */
open class GossipMessageArchive internal constructor(
    private val file: File,
    private val maxPackets: Int = DEFAULT_MAX_PACKETS,
    private val maxTotalBytes: Int = DEFAULT_MAX_TOTAL_BYTES
) {
    constructor(context: Context) : this(defaultFile(context))

    private val lock = Any()

    /**
     * Loads fresh, signed public broadcast MESSAGE packets from disk. Truncated or corrupt
     * files/trailers are safely ignored without throwing.
     */
    open fun load(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS,
        maxFutureSkewMs: Long = BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS
    ): List<BitchatPacket> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        val length = try { file.length() } catch (_: Exception) { return emptyList() }
        if (length < HEADER_BYTES || length > maxTotalBytes.toLong() + MAX_OVERHEAD_BYTES) {
            return emptyList()
        }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read gossip archive: ${e.message}")
            return emptyList()
        }
        if (bytes.size < HEADER_BYTES) return emptyList()
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return emptyList()
        }
        if (bytes[4] != FORMAT_VERSION) return emptyList()

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.position(5)
        val declaredCount = buffer.int
        if (declaredCount <= 0) return emptyList()

        val limit = minOf(declaredCount, maxPackets.coerceAtLeast(1))
        val restored = ArrayList<BitchatPacket>(minOf(limit, 64))
        var readEntries = 0
        while (readEntries < limit && buffer.remaining() >= 4) {
            val packetLen = buffer.int
            if (packetLen <= 0 || packetLen > buffer.remaining() || packetLen > maxTotalBytes) {
                break
            }
            val packetBytes = ByteArray(packetLen)
            buffer.get(packetBytes)
            readEntries++

            val packet = try {
                BinaryProtocol.decode(packetBytes)
            } catch (_: Exception) {
                null
            } ?: continue

            if (!isArchivable(packet)) continue
            if (!isFresh(packet, nowMs, maxAgeMs, maxFutureSkewMs)) continue
            restored.add(packet)
        }
        restored
    }

    /**
     * Atomically writes the newest archivable (signed broadcast MESSAGE) packets within
     * [maxPackets] and [maxTotalBytes]. Writing an empty set removes the archive file cleanly.
     */
    open fun save(packets: List<BitchatPacket>): Boolean = synchronized(lock) {
        val archivable = packets
            .asSequence()
            .filter(::isArchivable)
            .sortedWith(compareByDescending<BitchatPacket> { it.timestamp })
            .toList()

        if (archivable.isEmpty()) {
            return listOf(file, tempFile()).all { !it.exists() || it.delete() }
        }

        val encodedPackets = ArrayList<ByteArray>(minOf(archivable.size, maxPackets))
        var totalBytes = HEADER_BYTES
        for (packet in archivable) {
            if (encodedPackets.size >= maxPackets) break
            val encoded = try {
                BinaryProtocol.encode(packet, padding = false)
            } catch (_: Exception) {
                null
            } ?: continue
            val entryBytes = 4 + encoded.size
            if (totalBytes + entryBytes > maxTotalBytes) continue
            encodedPackets.add(encoded)
            totalBytes += entryBytes
        }

        if (encodedPackets.isEmpty()) {
            return listOf(file, tempFile()).all { !it.exists() || it.delete() }
        }

        // Persist oldest-to-newest so restoration preserves chronological insertion order.
        encodedPackets.reverse()

        val payloadBytes = ByteArrayOutputStream(totalBytes).apply {
            DataOutputStream(this).use { out ->
                out.write(MAGIC)
                out.writeByte(FORMAT_VERSION.toInt())
                out.writeInt(encodedPackets.size)
                for (encoded in encodedPackets) {
                    out.writeInt(encoded.size)
                    out.write(encoded)
                }
            }
        }.toByteArray()

        val temporary = tempFile()
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(payloadBytes)
                output.fd.sync()
            }
            moveAtomicallyWithFallback(temporary, file)
            true
        } catch (e: IOException) {
            Log.w(TAG, "Failed to persist gossip archive atomically: ${e.message}")
            temporary.delete()
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unexpected error persisting gossip archive: ${e.message}")
            temporary.delete()
            false
        }
    }

    /** Removes both the archive file and any temporary staging file. */
    open fun wipe(): Boolean = synchronized(lock) {
        listOf(file, tempFile()).all { !it.exists() || it.delete() }
    }

    private fun tempFile(): File = File(file.path + ".tmp")

    private fun moveAtomicallyWithFallback(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: IOException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun isArchivable(packet: BitchatPacket): Boolean {
        if (packet.type != MessageType.MESSAGE.value) return false
        if (!BroadcastPacketPolicy.isBroadcast(packet)) return false
        val sig = packet.signature ?: return false
        return sig.isNotEmpty()
    }

    private fun isFresh(
        packet: BitchatPacket,
        nowMs: Long,
        maxAgeMs: Long,
        maxFutureSkewMs: Long
    ): Boolean {
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ts = packet.timestamp.toLong()
        return ts <= nowMs + maxFutureSkewMs && ts >= nowMs - maxAgeMs
    }

    companion object {
        private const val TAG = "GossipMessageArchive"
        internal const val DIRECTORY_NAME = "sync"
        internal const val FILE_NAME = "public-messages.bin"
        internal const val DEFAULT_MAX_PACKETS = 500
        internal const val DEFAULT_MAX_TOTAL_BYTES = 4 * 1024 * 1024 // 4 MiB
        private const val MAX_OVERHEAD_BYTES = 64 * 1024
        private val MAGIC = byteArrayOf('B'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'A'.code.toByte())
        private const val FORMAT_VERSION: Byte = 1
        private const val HEADER_BYTES = 4 + 1 + 4

        fun defaultFile(context: Context): File =
            File(File(context.noBackupFilesDir, DIRECTORY_NAME), FILE_NAME)

        fun wipeDefault(context: Context): Boolean =
            GossipMessageArchive(defaultFile(context)).wipe()
    }
}
