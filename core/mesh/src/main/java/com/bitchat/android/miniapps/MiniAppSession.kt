package com.bitchat.android.miniapps

import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** A message of an app as it is handed to the app. */
class MiniAppMessage(val from: PlayerID, val entry: MiniAppEntry)

/**
 * What everyone has said in one session: a numbered log for each author.
 *
 * An author's messages count strictly in order. One that arrives early waits for those before it.
 */
class MiniAppSession(
    val conversationID: String,
    val sessionID: ByteArray,
    var lastActivityMs: Long
) {
    val id: String = sessionID.hexEncodedString()

    /** The app that the invite names, once we have shared or opened it. Only this one is handed out. */
    var appHashHex: String? = null

    /** What the app keeps here for itself and nobody else gets, such as a hidden hand. */
    var note = ByteArray(0)

    /** Our own messages are gone while others still have them, so new numbers would clash. */
    var hasLostOwn = false

    /** Something was said since the app was last open here. */
    var hasNews = false

    /** Its chat was deleted, which can still be undone for a moment. Not loaded again. */
    var isDeleted = false

    private class Log {
        val entries = mutableListOf<MiniAppEntry>()
        val early = sortedMapOf<Int, MiniAppEntry>()
        var bytes = 0
        /** Whether nothing more of this author counts: they broke the rules or used up their space. */
        var isClosed = false
        val next: Int get() = if (isClosed) NOTHING_MORE else entries.size + 1
    }

    private val logs = linkedMapOf<PlayerID, Log>()
    private val present = linkedSetOf<PlayerID>()
    private var bytes = 0

    var clock = 0
        private set

    /** Everyone who has opened the app at some time. */
    val participants: Set<PlayerID> get() = present + logs.keys

    fun next(player: PlayerID): Int = logs[player]?.next ?: 1

    fun nextByAuthor(): Map<PlayerID, Int> = logs.mapValues { it.value.next }

    fun hasGap(): Boolean = logs.values.any { it.early.isNotEmpty() }

    /** Returns whether [player] is new here. */
    fun join(player: PlayerID): Boolean =
        player !in logs && (present.size < MiniAppFrame.MAX_AUTHORS && present.add(player))

    /**
     * Takes in [entries] of [author] and returns those that now count, in order. An entry that is
     * already here is ignored, so nobody can change what they said.
     */
    fun add(author: PlayerID, entries: List<MiniAppEntry>): List<MiniAppEntry> {
        if (author !in logs && logs.size >= MiniAppFrame.MAX_AUTHORS) return emptyList()
        // An app nobody opened here gets little space. The rest is asked for when it is opened.
        if (appHashHex == null && bytes + entries.sumOf { it.payload.size } > MAX_UNOPENED_BYTES) return emptyList()
        val log = logs.getOrPut(author, ::Log)
        if (log.isClosed) return emptyList()
        var held = log.bytes + log.early.values.sumOf { it.payload.size }
        entries.forEach { entry ->
            val isNext = entry.sequence == log.next
            val isWanted = entry.sequence >= log.next && entry.sequence - log.next < MAX_EARLY
            // What waits takes space as well. The next one is always looked at, or nothing would go on.
            if (!isWanted || !isNext && held + entry.payload.size > MAX_AUTHOR_BYTES) return@forEach
            if (log.early.putIfAbsent(entry.sequence, entry) != null) return@forEach
            bytes += entry.payload.size
            held += entry.payload.size
        }
        val ready = mutableListOf<MiniAppEntry>()
        while (true) {
            val entry = log.early.remove(log.next) ?: break
            // A clock that does not advance would put the author's own messages in another order.
            val advances = entry.clock > (log.entries.lastOrNull()?.clock ?: 0)
            val fits = log.entries.size < MAX_ENTRIES && log.bytes + entry.payload.size <= MAX_AUTHOR_BYTES
            if (!advances || !fits) {
                bytes -= entry.payload.size + log.early.values.sumOf { it.payload.size }
                log.early.clear()
                log.isClosed = true
                break
            }
            log.entries += entry
            log.bytes += entry.payload.size
            ready += entry
            clock = maxOf(clock, entry.clock)
        }
        return ready
    }

    /** Adds a message of our own, or returns null if we have used up our space. */
    fun say(me: PlayerID, payload: ByteArray): MiniAppEntry? {
        val log = logs[me]
        if (hasLostOwn || (log?.entries?.size ?: 0) >= MAX_ENTRIES) return null
        if ((log?.bytes ?: 0) + payload.size > MAX_AUTHOR_BYTES) return null
        // Someone may have set an absurd clock. That must not keep us from talking.
        val last = if (clock < CLOCK_LIMIT) clock else log?.entries?.lastOrNull()?.clock ?: 0
        return add(me, listOf(MiniAppEntry(next(me), last + 1, payload))).firstOrNull()
    }

    /** Takes back the last message of our own, which nobody has got yet. */
    fun unsay(me: PlayerID, entry: MiniAppEntry) {
        val log = logs[me] ?: return
        if (log.entries.lastOrNull() !== entry) return
        log.entries.removeAt(log.entries.lastIndex)
        log.bytes -= entry.payload.size
        bytes -= entry.payload.size
    }

    fun entries(author: PlayerID, from: Int): List<MiniAppEntry> =
        logs[author]?.entries?.drop((from - 1).coerceAtLeast(0)).orEmpty()

    /** All that counts, in the order that every device agrees on. */
    fun history(): List<MiniAppMessage> = logs
        .flatMap { (author, log) -> log.entries.map { MiniAppMessage(author, it) } }
        .sortedWith(compareBy({ it.entry.clock }, { it.from }))

    fun encode(): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).run {
            writeByte(STORAGE_VERSION)
            writeUTF(conversationID)
            write(sessionID)
            writeLong(lastActivityMs)
            writeUTF(appHashHex.orEmpty())
            writeBoolean(hasNews)
            writeBoolean(hasLostOwn)
            writeBoolean(isDeleted)
            writeInt(note.size)
            write(note)
            writeInt(present.size)
            present.forEach(::writeUTF)
            writeInt(logs.size)
            logs.forEach { (author, log) ->
                writeUTF(author)
                writeBoolean(log.isClosed)
                // What came early is asked for again.
                writeInt(log.entries.size)
                log.entries.forEach {
                    writeInt(it.clock)
                    writeShort(it.payload.size)
                    write(it.payload)
                }
            }
        }
        return output.toByteArray()
    }

    companion object {
        const val MAX_ENTRIES = 5_000
        const val MAX_AUTHOR_BYTES = 256 * 1024
        const val MAX_NOTE_BYTES = 16 * 1024
        const val MAX_UNOPENED_BYTES = 128 * 1024
        /** What we say we need next from an author of whom we want no more. */
        const val NOTHING_MORE = Int.MAX_VALUE
        private const val CLOCK_LIMIT = 1 shl 30
        private const val MAX_EARLY = 256
        private const val STORAGE_VERSION = 2

        fun decode(data: ByteArray): MiniAppSession? = try {
            DataInputStream(ByteArrayInputStream(data)).run {
                val version = readByte().toInt()
                // Version 1 did not say whether a chat was deleted or a log closed.
                if (version !in 1..STORAGE_VERSION) return null
                val conversationID = readUTF()
                val sessionID = ByteArray(16).also(::readFully)
                MiniAppSession(conversationID, sessionID, readLong()).also { session ->
                    session.appHashHex = readUTF().ifEmpty { null }
                    session.hasNews = readBoolean()
                    session.hasLostOwn = readBoolean()
                    session.isDeleted = version > 1 && readBoolean()
                    session.note = ByteArray(readInt()).also(::readFully)
                    repeat(readInt()) { session.present += readUTF() }
                    repeat(readInt()) {
                        val author = readUTF()
                        val isClosed = version > 1 && readBoolean()
                        session.restore(author, List(readInt()) { index ->
                            MiniAppEntry(index + 1, readInt(), ByteArray(readUnsignedShort()).also(::readFully))
                        }, isClosed)
                    }
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Entries from storage are complete and in order, however many there are. */
    private fun restore(author: PlayerID, entries: List<MiniAppEntry>, isClosed: Boolean) {
        val log = logs.getOrPut(author, ::Log)
        log.isClosed = isClosed
        entries.forEach {
            log.entries += it
            log.bytes += it.payload.size
            bytes += it.payload.size
            clock = maxOf(clock, it.clock)
        }
    }
}
