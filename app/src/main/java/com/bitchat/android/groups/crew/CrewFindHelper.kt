package com.bitchat.android.groups.crew

import com.bitchat.android.groups.GroupVault
import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.util.hexEncodedString

/**
 * Tells the crews of people nearby where their beacons were heard, if the user agreed to help.
 *
 * Reports are sealed for that crew the moment they are made, so this phone cannot read its own
 * again. They wait in a [CrewReportOutbox] while there is no internet. Nothing says who sent them.
 *
 * Runs on the thread that owns the group state.
 */
internal class CrewFindHelper(
    vault: GroupVault,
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

    private val outbox = CrewReportOutbox(
        vault,
        object : CrewReportOutbox.Relays {
            override val isAllowed get() = dependencies.isHelping
            override val isConnected get() = dependencies.isConnected
            override fun publish(event: NostrEvent, onResult: (Boolean) -> Unit) =
                dependencies.publish(event, onResult)
        },
        clock
    )

    /** When each device was last reported, by sender ID, and how often each crew was. */
    private val lastReportMs = LinkedHashMap<String, Long>()
    private val crewReportsMs = LinkedHashMap<String, MutableList<Long>>()

    val waitingCount: Int get() = outbox.size

    fun load() = outbox.load()

    suspend fun onBeacon(heard: HeardCrewBeacon) {
        if (!dependencies.isHelping) return
        val recipientHex = CrewFindBeacon.publicKey(heard.payload)?.hexEncodedString() ?: return
        if (!claimReport(heard.senderID, recipientHex)) return
        val position = dependencies.position()
        // The user may have changed their mind while the location was read.
        if (!dependencies.isHelping) return
        val report = CrewFindReport(heard.heardAtMs, position, heard.hops, heard.payload)
        val event = CrewFindEvents.seal(report, recipientHex, clock()) ?: return
        outbox.add(event)
    }

    fun flush() = outbox.flush()

    /** Drops what was not sent yet, because the user no longer helps. */
    fun stop() = outbox.clear()

    fun wipe(): Boolean {
        lastReportMs.clear()
        crewReportsMs.clear()
        return outbox.wipe()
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

    companion object {
        const val REPORT_INTERVAL_MS = 5 * 60_000L
        const val MAX_PER_CREW_AND_HOUR = 60
        const val MAX_PER_HOUR = 240
        private const val HOUR_MS = 60 * 60_000L
    }
}
