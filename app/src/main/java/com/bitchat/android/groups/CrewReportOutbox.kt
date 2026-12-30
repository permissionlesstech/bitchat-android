package com.bitchat.android.groups

import com.bitchat.android.nostr.NostrEvent
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Sealed reports on their way to the relays. They wait here while there is no internet, also through
 * a restart, for a day. Runs on the thread that owns the group state.
 */
internal class CrewReportOutbox(
    private val vault: GroupVault,
    private val relays: Relays,
    private val clock: () -> Long = System::currentTimeMillis
) {
    interface Relays {
        /** Whether these reports may go out at all. */
        val isAllowed: Boolean
        val isConnected: Boolean
        fun isEventAllowed(conversationID: String?, epoch: Long?): Boolean = true
        fun publish(event: NostrEvent, isAllowed: () -> Boolean, onResult: (Boolean) -> Unit)
    }

    private class Waiting(
        val event: NostrEvent,
        val madeAtMs: Long,
        val conversationID: String? = null,
        val epoch: Long? = null
    ) {
        @Volatile
        var isWithdrawn = false
    }

    private val waiting = ArrayDeque<Waiting>()
    private val sending = HashSet<String>()

    val size: Int get() = waiting.size

    fun load() {
        val contents = vault.load() as? GroupVault.Contents.Data ?: return
        runCatching {
            JsonParser.parseString(String(contents.bytes, Charsets.UTF_8)).asJsonArray.forEach { element ->
                val json = element.asJsonObject
                val conversationID = json.get("conversationID")?.takeUnless { it.isJsonNull }?.asString
                val epoch = json.get("epoch")?.takeUnless { it.isJsonNull }?.asLong
                NostrEvent.fromJsonString(json["event"].asString)
                    ?.let { waiting += Waiting(it, json["at"].asLong, conversationID, epoch) }
            }
        }
        dropExpired()
    }

    fun add(event: NostrEvent, conversationID: String? = null, epoch: Long? = null) {
        dropExpired()
        while (waiting.size >= MAX_WAITING) waiting.removeFirst()
        waiting += Waiting(event, clock(), conversationID, epoch)
        flush()
        save()
    }

    /** Drops queued reports for [conversationID] and marks them withdrawn so in-flight sends stop. */
    fun discard(conversationID: String) {
        var changed = false
        waiting.removeAll { report ->
            (report.conversationID == conversationID).also {
                if (it) {
                    report.isWithdrawn = true
                    changed = true
                }
            }
        }
        if (changed) save()
    }

    /** Sends what waits, if there is internet. */
    fun flush() {
        if (!relays.isAllowed || !relays.isConnected) return
        val remaining = MAX_SENDING - sending.size
        if (remaining <= 0) return
        dropExpired()
        waiting.asSequence()
            .filter { it.event.id !in sending && !it.isWithdrawn && relays.isEventAllowed(it.conversationID, it.epoch) }
            .take(remaining)
            .toList()
            .forEach { report ->
                sending += report.event.id
                relays.publish(
                    report.event,
                    { !report.isWithdrawn && relays.isEventAllowed(report.conversationID, report.epoch) }
                ) { isAccepted ->
                    sending -= report.event.id
                    if (isAccepted && waiting.remove(report)) {
                        save()
                        flush()
                    }
                }
            }
    }

    fun clear() {
        waiting.clear()
        sending.clear()
        save()
    }

    fun wipe(): Boolean {
        waiting.clear()
        sending.clear()
        return vault.wipe()
    }

    private fun dropExpired() {
        val nowMs = clock()
        waiting.removeAll { nowMs - it.madeAtMs !in 0..MAX_WAITING_MS }
    }

    private fun save() {
        val json = JsonArray()
        waiting.forEach { report ->
            json.add(JsonObject().apply {
                addProperty("event", report.event.toJsonString())
                addProperty("at", report.madeAtMs)
                if (report.conversationID != null) addProperty("conversationID", report.conversationID)
                if (report.epoch != null) addProperty("epoch", report.epoch)
            })
        }
        vault.save(json.toString().toByteArray())
    }

    private companion object {
        const val MAX_WAITING = 200
        const val MAX_SENDING = 4
        const val MAX_WAITING_MS = 24 * CrewFindKeys.HOUR_MS
    }
}
