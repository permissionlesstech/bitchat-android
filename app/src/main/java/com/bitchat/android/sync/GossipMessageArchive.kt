package com.bitchat.android.sync

import android.content.Context
import android.util.Log
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.protocol.BinaryProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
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
 * Bounded binary archive of fresh signed public broadcast MESSAGE packets (and, in v2, their
 * senders' latest signed ANNOUNCE packets) stored under [Context.getNoBackupFilesDir] so phone
 * clients retain up to 6 hours of verifiable public mesh history across process restarts without
 * backing it up to the cloud.
 *
 * Wire format (big-endian):
 * - 4-byte magic: "BCGA"
 * - 1-byte version: 1 (messages only) or 2 (messages + sender announcements)
 * - 4-byte uint31 message packet count
 * - Repeated: 4-byte length + unpadded [BinaryProtocol.encode] MESSAGE packet bytes
 * - (v2 only) 4-byte uint31 announcement packet count
 * - (v2 only) Repeated: 4-byte length + unpadded [BinaryProtocol.encode] ANNOUNCE packet bytes
 */
open class GossipMessageArchive internal constructor(
    private val file: File,
    private val maxPackets: Int = DEFAULT_MAX_PACKETS,
    private val maxTotalBytes: Int = DEFAULT_MAX_TOTAL_BYTES
) {
    data class ArchiveSnapshot(
        val messages: List<BitchatPacket>,
        val announcements: List<BitchatPacket> = emptyList()
    )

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
    ): List<BitchatPacket> = loadSnapshot(nowMs, maxAgeMs, maxFutureSkewMs).messages

    /**
     * Loads fresh, signed public broadcast MESSAGE packets and (for v2 archives) their senders'
     * signed ANNOUNCE packets from disk. Backward-compatible with v1 archives.
     */
    open fun loadSnapshot(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS,
        maxFutureSkewMs: Long = BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS
    ): ArchiveSnapshot = synchronized(lock) {
        if (!file.exists()) return ArchiveSnapshot(emptyList(), emptyList())
        val length = try { file.length() } catch (_: Exception) { return ArchiveSnapshot(emptyList(), emptyList()) }
        if (length < HEADER_BYTES || length > maxTotalBytes.toLong() + MAX_OVERHEAD_BYTES) {
            return ArchiveSnapshot(emptyList(), emptyList())
        }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read gossip archive: ${e.message}")
            return ArchiveSnapshot(emptyList(), emptyList())
        }
        if (bytes.size < HEADER_BYTES) return ArchiveSnapshot(emptyList(), emptyList())
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return ArchiveSnapshot(emptyList(), emptyList())
        }
        val version = bytes[4]
        if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2) {
            return ArchiveSnapshot(emptyList(), emptyList())
        }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.position(5)
        val declaredCount = buffer.int
        if (declaredCount <= 0) return ArchiveSnapshot(emptyList(), emptyList())

        val packetCap = maxPackets.coerceAtLeast(1)
        val limit = minOf(declaredCount, packetCap)
        val restoredMessages = ArrayList<BitchatPacket>(minOf(limit, 64))
        var readEntries = 0
        var truncated = false
        while (readEntries < limit && buffer.remaining() >= 4) {
            val packetLen = buffer.int
            if (packetLen <= 0 || packetLen > buffer.remaining() || packetLen > maxTotalBytes) {
                truncated = true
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

            if (!isArchivableMessage(packet)) continue
            if (!isFresh(packet, nowMs, maxAgeMs, maxFutureSkewMs)) continue
            restoredMessages.add(packet)
        }

        if (version != FORMAT_VERSION_V2 || truncated || readEntries < declaredCount || buffer.remaining() < 4) {
            return ArchiveSnapshot(restoredMessages, emptyList())
        }

        val declaredAnnounces = buffer.int
        if (declaredAnnounces <= 0) {
            return ArchiveSnapshot(restoredMessages, emptyList())
        }
        val announceLimit = minOf(declaredAnnounces, packetCap)
        val announceMaxAgeMs = if (maxAgeMs > Long.MAX_VALUE - HISTORICAL_ANNOUNCE_GRACE_MS) {
            Long.MAX_VALUE
        } else {
            maxAgeMs + HISTORICAL_ANNOUNCE_GRACE_MS
        }
        val restoredAnnounces = ArrayList<BitchatPacket>(minOf(announceLimit, 64))
        var readAnnounces = 0
        while (readAnnounces < announceLimit && buffer.remaining() >= 4) {
            val packetLen = buffer.int
            if (packetLen <= 0 || packetLen > buffer.remaining() || packetLen > maxTotalBytes) {
                break
            }
            val packetBytes = ByteArray(packetLen)
            buffer.get(packetBytes)
            readAnnounces++

            val packet = try {
                BinaryProtocol.decode(packetBytes)
            } catch (_: Exception) {
                null
            } ?: continue

            if (!isArchivableAnnouncement(packet)) continue
            if (!isFresh(packet, nowMs, announceMaxAgeMs, maxFutureSkewMs)) continue
            restoredAnnounces.add(packet)
        }

        ArchiveSnapshot(restoredMessages, restoredAnnounces)
    }

    /**
     * Atomically writes the newest archivable (signed broadcast MESSAGE) packets within
     * [maxPackets] and [maxTotalBytes]. Writing an empty set removes the archive file cleanly.
     */
    open fun save(packets: List<BitchatPacket>): Boolean =
        saveSnapshot(ArchiveSnapshot(messages = packets, announcements = emptyList()))

    /**
     * Atomically writes the newest archivable signed broadcast MESSAGE packets together with
     * their senders' latest signed ANNOUNCE packets in v2 format within [maxPackets] and
     * [maxTotalBytes]. Writing an empty message set removes the archive file cleanly.
     */
    open fun saveSnapshot(snapshot: ArchiveSnapshot): Boolean = synchronized(lock) {
        val archivableMessages = snapshot.messages
            .asSequence()
            .filter(::isArchivableMessage)
            .sortedWith(compareByDescending<BitchatPacket> { it.timestamp })
            .toList()

        if (archivableMessages.isEmpty()) {
            return listOf(file, tempFile()).all { !it.exists() || it.delete() }
        }

        val latestAnnounceBySender = HashMap<String, BitchatPacket>()
        for (announce in snapshot.announcements) {
            if (!isArchivableAnnouncement(announce)) continue
            val sender = announce.senderID.toHexString()
            val existing = latestAnnounceBySender[sender]
            if (existing == null || announce.timestamp >= existing.timestamp) {
                latestAnnounceBySender[sender] = announce
            }
        }

        // Reserve 4 bytes for the v2 announcement count header, and reserve each newly needed
        // sender's announcement bytes alongside their first message so large messages cannot
        // starve sender signing keys out of the byte budget and break fail-closed restore.
        val encodedMessages = ArrayList<ByteArray>(minOf(archivableMessages.size, maxPackets))
        val encodedAnnounces = ArrayList<ByteArray>(minOf(latestAnnounceBySender.size, maxPackets))
        val encodedAnnounceBySender = HashMap<String, ByteArray?>()
        val retainedSenders = LinkedHashSet<String>()
        var totalBytes = HEADER_BYTES + ANNOUNCE_SECTION_HEADER_BYTES
        for (packet in archivableMessages) {
            if (encodedMessages.size >= maxPackets) break
            val encoded = try {
                BinaryProtocol.encode(packet, padding = false)
            } catch (_: Exception) {
                null
            } ?: continue
            val sender = packet.senderID.toHexString()
            val pendingAnnounce = if (sender !in retainedSenders && encodedAnnounces.size < maxPackets) {
                encodedAnnounceBySender.getOrPut(sender) {
                    latestAnnounceBySender[sender]?.let { announce ->
                        try {
                            BinaryProtocol.encode(announce, padding = false)
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            } else {
                null
            }
            val entryBytes = 4 + encoded.size
            val announceEntryBytes = if (pendingAnnounce != null) 4 + pendingAnnounce.size else 0
            if (totalBytes + entryBytes + announceEntryBytes > maxTotalBytes) continue
            encodedMessages.add(encoded)
            totalBytes += entryBytes
            if (retainedSenders.add(sender) && pendingAnnounce != null) {
                encodedAnnounces.add(pendingAnnounce)
                totalBytes += announceEntryBytes
            }
        }

        if (encodedMessages.isEmpty()) {
            return listOf(file, tempFile()).all { !it.exists() || it.delete() }
        }

        // Persist oldest-to-newest so restoration preserves chronological insertion order.
        encodedMessages.reverse()

        val payloadBytes = ByteArrayOutputStream(totalBytes).apply {
            DataOutputStream(this).use { out ->
                out.write(MAGIC)
                out.writeByte(FORMAT_VERSION_V2.toInt())
                out.writeInt(encodedMessages.size)
                for (encoded in encodedMessages) {
                    out.writeInt(encoded.size)
                    out.write(encoded)
                }
                out.writeInt(encodedAnnounces.size)
                for (encoded in encodedAnnounces) {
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

    private fun isArchivableMessage(packet: BitchatPacket): Boolean {
        if (packet.type != MessageType.MESSAGE.value) return false
        if (!BroadcastPacketPolicy.isBroadcast(packet)) return false
        val sig = packet.signature ?: return false
        return sig.isNotEmpty()
    }

    private fun isArchivableAnnouncement(packet: BitchatPacket): Boolean {
        if (packet.type != MessageType.ANNOUNCE.value) return false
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
        private const val FORMAT_VERSION_V1: Byte = 1
        private const val FORMAT_VERSION_V2: Byte = 2
        private const val HEADER_BYTES = 4 + 1 + 4
        private const val ANNOUNCE_SECTION_HEADER_BYTES = 4
        internal const val HISTORICAL_ANNOUNCE_GRACE_MS = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS

        fun defaultFile(context: Context): File =
            File(File(context.noBackupFilesDir, DIRECTORY_NAME), FILE_NAME)

        fun wipeDefault(context: Context): Boolean =
            GossipMessageArchive(defaultFile(context)).wipe()
    }
}
