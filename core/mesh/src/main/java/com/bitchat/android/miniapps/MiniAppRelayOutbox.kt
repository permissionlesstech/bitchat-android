package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.miniapps.MiniAppFrame.Body
import com.bitchat.android.util.hexEncodedString
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/**
 * What mini apps have to say to people who can only be reached over the relays. While there is room
 * it goes out at once. Otherwise it collects here, and everything for one person leaves as one event
 * as soon as there is.
 *
 * Runs on the thread that owns the sessions.
 */
class MiniAppRelayOutbox(private val relays: Relays) {
    data class Recipient(val conversationID: String, val fingerprint: String)

    interface Relays {
        val nowMs: Long
        /** How long until there is room for this many more events, or null without any relay. */
        fun waitMs(events: Int): Long?
        /**
         * Publishes [frame]. Someone waits for an [isAnswer]. Returns false if this person cannot be
         * reached any more. Otherwise [onResult] says whether a relay took it. It must not go out any
         * more once [isWanted], which any thread may ask, is false.
         */
        fun publish(
            to: Recipient,
            frame: ByteArray,
            isAnswer: Boolean,
            isWanted: () -> Boolean,
            onResult: (Boolean) -> Unit
        ): Boolean
        fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable
    }

    private data class Key(val to: Recipient, val session: String)

    private class Pending(val sessionID: ByteArray) {
        var here: Body.Here? = null
        var isGone = false
        val entries = TreeMap<Int, MiniAppEntry>()
        var entryBytes = 0
        var sync: Body.Sync? = null
        var syncAtMs = 0L
        var notBeforeMs = 0L

        val isEmpty get() = here == null && !isGone && entries.isEmpty() && sync == null

        fun add(entry: MiniAppEntry) {
            if (entry.sequence in entries || entryBytes + entry.payload.size > MAX_WAITING_BYTES) return
            entries[entry.sequence] = entry
            entryBytes += entry.payload.size
        }

        fun dueAtMs(): Long =
            maxOf(notBeforeMs, if (here == null && !isGone && entries.isEmpty()) syncAtMs else 0)

        fun next(): Body {
            here?.let { here = null; return it }
            if (entries.isNotEmpty()) {
                val batch = mutableListOf<MiniAppEntry>()
                var size = 0
                while (entries.isNotEmpty()) {
                    val entry = entries.firstEntry().value
                    if (batch.isNotEmpty() && size + entry.batchBytes > MiniAppFrame.MAX_BATCH_BYTES) break
                    batch += entry
                    size += entry.batchBytes
                    entries.remove(entry.sequence)
                    entryBytes -= entry.payload.size
                }
                return Body.Data(batch)
            }
            if (isGone) {
                isGone = false
                return Body.Gone
            }
            return requireNotNull(sync).also { sync = null }
        }
    }

    /** Whoever has waited longest comes first. */
    private val pending = LinkedHashMap<Key, Pending>()
    private val syncedAtMs = mutableMapOf<Key, Long>()
    private val failures = mutableMapOf<Key, Int>()
    /** Published, and no answer yet. */
    private var inFlight = 0
    /** Answers to what was published before a [clear] do not count. */
    @Volatile
    private var generation = 0
    /** How often what was said in a conversation has been forgotten. */
    private val forgotten = ConcurrentHashMap<String, Int>()
    private var timer: GroupEnvironment.Cancellable? = null

    fun add(to: Recipient, frame: MiniAppFrame) {
        val body = frame.body
        if (body is Body.Live) return
        if (body is Body.Get || body is Body.Chunk) {
            // Nothing to put together, and the other side counts the seconds.
            relays.publish(to, frame.encode(), isAnswer = true, isWanted = isStillWanted(to)) {}
            return
        }
        val key = Key(to, frame.sessionID.hexEncodedString())
        val waiting = pending.getOrPut(key) { Pending(frame.sessionID) }
        when (body) {
            is Body.Here -> {
                waiting.isGone = false
                waiting.here = Body.Here(body.wantsAnswer || waiting.here?.wantsAnswer == true)
            }
            Body.Gone -> {
                waiting.here = null
                waiting.isGone = true
            }
            is Body.Data -> body.entries.forEach(waiting::add)
            is Body.Sync -> {
                // The latest says it all. Shortly after another, one can confirm several messages.
                if (waiting.sync == null) {
                    val isSoon = syncedAtMs[key]?.let { relays.nowMs - it < SYNC_QUIET_MS } == true
                    waiting.syncAtMs = relays.nowMs + if (isSoon) SYNC_DELAY_MS else 0
                }
                waiting.sync = body
            }
            else -> Unit
        }
        pump()
    }

    /** A relay is connected again. */
    fun onRelaysConnected() = pump()

    /** Also ends what is on its way to a relay. */
    fun forget(conversationID: String) {
        forgotten.merge(conversationID, 1, Int::plus)
        pending.keys.removeAll { it.to.conversationID == conversationID }
        syncedAtMs.keys.removeAll { it.to.conversationID == conversationID }
        failures.keys.removeAll { it.to.conversationID == conversationID }
    }

    fun clear() {
        timer?.cancel()
        timer = null
        pending.clear()
        syncedAtMs.clear()
        failures.clear()
        inFlight = 0
        generation++
    }

    private fun pump() {
        timer?.cancel()
        timer = null
        while (true) {
            val nowMs = relays.nowMs
            val (key, waiting) = pending.entries.firstOrNull { it.value.dueAtMs() <= nowMs }
                ?: return pumpIn((pending.values.minOfOrNull { it.dueAtMs() } ?: return) - nowMs)
            val waitMs = relays.waitMs(inFlight + 1) ?: return pumpIn(OFFLINE_RETRY_MS)
            if (waitMs > 0) return pumpIn(waitMs)
            val body = waiting.next()
            // To the end of the line, so that everyone gets their turn.
            pending.remove(key)
            if (!waiting.isEmpty) pending[key] = waiting
            if (body is Body.Sync) syncedAtMs[key] = nowMs
            publish(key, MiniAppFrame(waiting.sessionID, body))
        }
    }

    private fun publish(key: Key, frame: MiniAppFrame) {
        val published = generation
        val isWanted = isStillWanted(key.to)
        inFlight++
        val isOnItsWay = relays.publish(key.to, frame.encode(), isAnswer = false, isWanted) { isTaken ->
            if (published != generation) return@publish
            inFlight--
            if (isTaken) failures.remove(key) else if (isWanted()) onFailed(key, frame)
            pump()
        }
        if (!isOnItsWay) {
            inFlight--
            pending.remove(key)
        }
    }

    private fun isStillWanted(to: Recipient): () -> Boolean {
        val published = generation
        val times = forgotten[to.conversationID]
        return { published == generation && times == forgotten[to.conversationID] }
    }

    private fun onFailed(key: Key, frame: MiniAppFrame) {
        val count = (failures[key] ?: 0) + 1
        failures[key] = count
        val body = frame.body as? Body.Data ?: return
        if (count > MAX_FAILURES) {
            // The sessions find out what is missing when both are there again.
            failures.remove(key)
            return
        }
        val waiting = pending.getOrPut(key) { Pending(frame.sessionID) }
        body.entries.forEach(waiting::add)
        waiting.notBeforeMs = relays.nowMs + FAILED_RETRY_MS
    }

    private fun pumpIn(delayMs: Long) {
        timer = relays.schedule(delayMs.coerceAtLeast(MIN_DELAY_MS)) {
            timer = null
            pump()
        }
    }

    companion object {
        const val SYNC_DELAY_MS = 2_000L
        const val SYNC_QUIET_MS = 10_000L
        const val FAILED_RETRY_MS = 15_000L
        const val MAX_FAILURES = 3
        private const val OFFLINE_RETRY_MS = 15_000L
        private const val MIN_DELAY_MS = 50L
        private const val MAX_WAITING_BYTES = 256 * 1024
    }
}
