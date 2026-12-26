package com.bitchat.android.groups

import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.util.hexEncodedString
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Tells the crews of people nearby where their beacons were heard, if the user agreed to help.
 *
 * Reports are sealed for that crew the moment they are made, so this phone cannot read its own
 * again. They wait here while there is no internet. Nothing says who sent them.
 *
 * Runs on the thread that owns the group state.
 */
internal class CrewFindHelper(
    private val vault: GroupVault,
    private val dependencies: Dependencies,
    private val clock: () -> Long = System::currentTimeMillis
) {
    interface Dependencies {
        /** Whether the user agreed to help, and nothing stands in the way. */
        val isHelping: Boolean
        val isConnected: Boolean

        /** Where this phone is now, or null if it cannot tell. */
        suspend fun position(): CrewFindPosition?
        fun publish(event: NostrEvent, onResult: (Boolean) -> Unit)
    }

    private class Waiting(val event: NostrEvent, val madeAtMs: Long)

    private val waiting = ArrayDeque<Waiting>()
    private val sending = HashSet<String>()

    /** When each device was last reported, by sender ID, and how often each crew was. */
    private val lastReportMs = LinkedHashMap<String, Long>()
    private val crewReportsMs = LinkedHashMap<String, MutableList<Long>>()

    val waitingCount: Int get() = waiting.size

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

    suspend fun onBeacon(heard: HeardCrewBeacon) {
        if (!dependencies.isHelping) return
        val recipientHex = CrewFindBeacon.publicKey(heard.payload)?.hexEncodedString() ?: return
        if (!claimReport(heard.senderID, recipientHex)) return
        val position = dependencies.position()
        // The user may have changed their mind while the location was read.
        if (!dependencies.isHelping) return
        val report = CrewFindReport(heard.heardAtMs, position, heard.hops, heard.payload)
        val event = CrewFindEvents.seal(report, recipientHex, clock()) ?: return
        dropExpired()
        while (waiting.size >= MAX_WAITING) waiting.removeFirst()
        waiting += Waiting(event, clock())
        flush()
        save()
    }

    /** Sends what waits, if there is internet. */
    fun flush() {
        if (!dependencies.isHelping || !dependencies.isConnected) return
        dropExpired()
        waiting.filter { it.event.id !in sending }.take(MAX_SENDING - sending.size).forEach { report ->
            sending += report.event.id
            dependencies.publish(report.event) { isAccepted ->
                sending -= report.event.id
                if (isAccepted && waiting.remove(report)) {
                    save()
                    flush()
                }
            }
        }
    }

    /** Drops what was not sent yet, because the user no longer helps. */
    fun stop() {
        waiting.clear()
        sending.clear()
        save()
    }

    fun wipe(): Boolean {
        waiting.clear()
        sending.clear()
        lastReportMs.clear()
        crewReportsMs.clear()
        return vault.wipe()
    }

    /** One report per device every few minutes, and no more than a crew could need. */
    private fun claimReport(senderID: String, crewKey: String): Boolean {
        val nowMs = clock()
        lastReportMs.values.removeAll { nowMs - it !in 0 until REPORT_INTERVAL_MS }
        crewReportsMs.values.forEach { times -> times.removeAll { nowMs - it !in 0 until HOUR_MS } }
        crewReportsMs.values.removeAll { it.isEmpty() }
        val times = crewReportsMs[crewKey].orEmpty()
        if (senderID in lastReportMs || times.size >= MAX_PER_CREW_AND_HOUR) return false
        if (crewReportsMs.values.sumOf { it.size } >= MAX_PER_HOUR) return false
        lastReportMs[senderID] = nowMs
        crewReportsMs.getOrPut(crewKey) { mutableListOf() } += nowMs
        return true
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

    companion object {
        const val REPORT_INTERVAL_MS = 5 * 60_000L
        const val MAX_PER_CREW_AND_HOUR = 60
        const val MAX_PER_HOUR = 240
        const val MAX_WAITING = 200
        private const val MAX_SENDING = 4
        private const val HOUR_MS = 60 * 60_000L
        private const val MAX_WAITING_MS = 24 * HOUR_MS
    }
}
