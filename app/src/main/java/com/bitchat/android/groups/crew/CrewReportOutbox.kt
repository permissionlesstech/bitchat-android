package com.bitchat.android.groups.crew

import com.bitchat.android.groups.GroupVault
import com.bitchat.android.nostr.protocol.NostrEvent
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
        fun publish(event: NostrEvent, onResult: (Boolean) -> Unit)
    }

    private class Waiting(val event: NostrEvent, val madeAtMs: Long)

    private val waiting = ArrayDeque<Waiting>()
    private val sending = HashSet<String>()

    val size: Int get() = waiting.size

    fun load() {
        val contents = vault.load() as? GroupVault.Contents.Data ?: return
        runCatching {
            JsonParser.parseString(String(contents.bytes, Charsets.UTF_8)).asJsonArray.forEach { element ->
                val json = element.asJsonObject
                NostrEvent.fromJsonString(json["event"].asString)
                    ?.let { waiting += Waiting(it, json["at"].asLong) }
            }
        }
        dropExpired()
    }

    fun add(event: NostrEvent) {
        dropExpired()
        while (waiting.size >= MAX_WAITING) waiting.removeFirst()
        waiting += Waiting(event, clock())
        flush()
        save()
    }

    /** Sends what waits, if there is internet. */
    fun flush() {
        if (!relays.isAllowed || !relays.isConnected) return
        dropExpired()
        waiting.filter { it.event.id !in sending }.take(MAX_SENDING - sending.size).forEach { report ->
            sending += report.event.id
            relays.publish(report.event) { isAccepted ->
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
