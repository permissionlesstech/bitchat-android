package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupTlv
import com.bitchat.android.model.MiniAppInvite
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Someone in a session: the first 8 bytes of a hash that only means something in this session. */
typealias PlayerID = String

/** One message of an app, numbered by its author from 1. */
class MiniAppEntry(
    val sequence: Int,
    /** Lamport clock: larger than that of everything its author had seen. */
    val clock: Int,
    /** UTF-8 JSON, passed on as it is. */
    val payload: ByteArray
) {
    /** What it adds to a frame, with its numbers and length. */
    val batchBytes: Int get() = payload.size + 10
}

/**
 * What the copies of an app in one session say to each other. Specified in `docs/MINI_APPS_V1.md`.
 *
 * `version(1) ‖ kind(1) ‖ sessionID(16) ‖ body`, all integers big endian. The frame names no sender:
 * the Noise session, the seal of the gift wrap or the signature in the group message does.
 */
class MiniAppFrame(val sessionID: ByteArray, val body: Body) {
    sealed interface Body {
        /** The sender has the app open. Whoever has it open as well answers if [wantsAnswer]. */
        class Here(val wantsAnswer: Boolean) : Body
        data object Gone : Body
        /** Messages that count: numbered, kept, and sent again until they arrive. */
        class Data(val entries: List<MiniAppEntry>) : Body
        /** A message for right now, such as a finger that moves. Never kept or repeated. */
        class Live(val payload: ByteArray) : Body
        /** The number of the first message that the sender lacks from each author they know. */
        class Sync(val next: Map<PlayerID, Int>) : Body
        /** Asks [holder] for slices of the app. */
        class Get(val holder: PlayerID, val appHash: ByteArray, val indexes: List<Int>) : Body
        class Chunk(val appHash: ByteArray, val index: Int, val data: ByteArray) : Body
    }

    fun encode(): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(VERSION)
        output.write(
            when (body) {
                is Body.Here -> KIND_HERE
                Body.Gone -> KIND_GONE
                is Body.Data -> KIND_DATA
                is Body.Live -> KIND_LIVE
                is Body.Sync -> KIND_SYNC
                is Body.Get -> KIND_GET
                is Body.Chunk -> KIND_CHUNK
            }
        )
        output.write(sessionID)
        when (body) {
            is Body.Here -> output.write(if (body.wantsAnswer) FLAG_WANTS_ANSWER else 0)
            Body.Gone -> Unit
            is Body.Data -> body.entries.forEach {
                output.write(GroupTlv.uint32(it.sequence))
                output.write(GroupTlv.uint32(it.clock))
                output.writeUInt16(it.payload.size)
                output.write(it.payload)
            }
            is Body.Live -> output.write(body.payload)
            is Body.Sync -> body.next.forEach { (player, next) ->
                output.write(MiniAppPlayers.bytes(player))
                output.write(GroupTlv.uint32(next))
            }
            is Body.Get -> {
                output.write(MiniAppPlayers.bytes(body.holder))
                output.write(body.appHash)
                body.indexes.forEach { output.writeUInt16(it) }
            }
            is Body.Chunk -> {
                output.write(body.appHash)
                output.writeUInt16(body.index)
                output.write(body.data)
            }
        }
        return output.toByteArray()
    }

    companion object {
        const val MAX_PAYLOAD_BYTES = 4096
        const val MAX_LIVE_BYTES = 1024
        const val MAX_BATCH_BYTES = 8 * 1024
        const val MAX_AUTHORS = 64
        const val MAX_INDEXES = 64
        /** A chunk is the largest frame. */
        const val MAX_FRAME_BYTES = 18 + 32 + 2 + 1 + MiniAppChunks.SLICE_BYTES

        private const val VERSION = 0x01
        private const val KIND_HERE = 0x01
        private const val KIND_GONE = 0x02
        private const val KIND_DATA = 0x03
        private const val KIND_LIVE = 0x04
        private const val KIND_SYNC = 0x05
        private const val KIND_GET = 0x06
        private const val KIND_CHUNK = 0x07
        private const val FLAG_WANTS_ANSWER = 0x01
        private const val HEADER_BYTES = 18

        /** Returns null for anything malformed, and for versions and kinds this app does not know. */
        fun decode(data: ByteArray): MiniAppFrame? {
            if (data.size !in HEADER_BYTES..MAX_FRAME_BYTES || data[0].toInt() != VERSION) return null
            val buffer = ByteBuffer.wrap(data)
            buffer.position(2)
            val sessionID = buffer.bytes(MiniAppInvite.SESSION_ID_BYTES)
            val body = when (data[1].toInt()) {
                KIND_HERE -> {
                    if (buffer.remaining() != 1) return null
                    Body.Here(buffer.get().toInt() and FLAG_WANTS_ANSWER != 0)
                }
                KIND_GONE -> if (buffer.hasRemaining()) return null else Body.Gone
                KIND_DATA -> Body.Data(entries(buffer) ?: return null)
                KIND_LIVE -> {
                    if (buffer.remaining() !in 1..MAX_LIVE_BYTES) return null
                    Body.Live(buffer.bytes(buffer.remaining()).takeIf(::isText) ?: return null)
                }
                KIND_SYNC -> {
                    if (buffer.remaining() % 12 != 0 || buffer.remaining() / 12 > MAX_AUTHORS) return null
                    val next = LinkedHashMap<PlayerID, Int>()
                    while (buffer.hasRemaining()) {
                        val player = MiniAppPlayers.hex(buffer.bytes(MiniAppPlayers.ID_BYTES))
                        val number = buffer.int
                        if (number < 1 || next.put(player, number) != null) return null
                    }
                    Body.Sync(next)
                }
                KIND_GET -> {
                    if (buffer.remaining() < 42 || buffer.remaining() % 2 != 0) return null
                    val holder = MiniAppPlayers.hex(buffer.bytes(MiniAppPlayers.ID_BYTES))
                    val hash = buffer.bytes(MiniAppInvite.HASH_BYTES)
                    val indexes = List(buffer.remaining() / 2) { buffer.short.toInt() and 0xffff }
                    if (indexes.size > MAX_INDEXES) return null
                    Body.Get(holder, hash, indexes.distinct())
                }
                KIND_CHUNK -> {
                    if (buffer.remaining() < 35) return null
                    val hash = buffer.bytes(MiniAppInvite.HASH_BYTES)
                    Body.Chunk(hash, buffer.short.toInt() and 0xffff, buffer.bytes(buffer.remaining()))
                }
                else -> return null
            }
            return MiniAppFrame(sessionID, body)
        }

        private fun entries(buffer: ByteBuffer): List<MiniAppEntry>? {
            val entries = mutableListOf<MiniAppEntry>()
            while (buffer.hasRemaining()) {
                if (buffer.remaining() < 10) return null
                val sequence = buffer.int
                val clock = buffer.int
                val length = buffer.short.toInt() and 0xffff
                if (sequence < 1 || clock < 1 || length !in 1..MAX_PAYLOAD_BYTES || buffer.remaining() < length) return null
                val payload = buffer.bytes(length)
                if (!isText(payload)) return null
                entries += MiniAppEntry(sequence, clock, payload)
            }
            return entries.takeIf { it.isNotEmpty() }
        }

        private fun isText(payload: ByteArray) = GroupTlv.strictUtf8(payload) != null

        private fun ByteBuffer.bytes(size: Int): ByteArray = ByteArray(size).also(::get)

        private fun ByteArrayOutputStream.writeUInt16(value: Int) {
            require(value in 0..0xffff)
            write(value ushr 8)
            write(value)
        }
    }
}
