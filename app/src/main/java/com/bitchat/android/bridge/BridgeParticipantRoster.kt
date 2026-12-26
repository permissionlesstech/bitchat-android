package com.bitchat.android.bridge

/** The bridged participants seen lately. Those who went quiet are removed by a timer. */
internal class BridgeParticipantRoster(
    private val nowMs: () -> Long,
    private val scheduleTimer: (delayMs: Long, action: () -> Unit) -> Unit,
    private val onChanged: () -> Unit
) {
    private val participants = LinkedHashMap<String, BridgedParticipant>()
    private var participantPruneScheduled = false
    private var participantPruneGeneration = 0L

    fun newestFirst(): List<BridgedParticipant> =
        participants.values.sortedByDescending { it.lastSeenMs }

    fun record(pubkey: String, nickname: String?) {
        val now = nowMs()
        removeQuiet(now)
        if (pubkey !in participants && participants.size >= BridgeEngine.MAX_PARTICIPANTS) {
            participants.minByOrNull { it.value.lastSeenMs }?.key?.let(participants::remove)
        }
        val previous = participants[pubkey]
        val resolvedName = nickname?.trim()?.takeIf { it.isNotEmpty() } ?: previous?.nickname
        participants[pubkey] = BridgedParticipant(pubkey, resolvedName, now)
        scheduleParticipantPruneIfNeeded()
        onChanged()
    }

    private fun scheduleParticipantPruneIfNeeded() {
        if (participantPruneScheduled || participants.isEmpty()) return
        val earliestLastSeen = participants.values.minOfOrNull { it.lastSeenMs } ?: return
        val delayMs = (earliestLastSeen + BridgeEngine.PARTICIPANT_FRESHNESS_MS - nowMs()).coerceAtLeast(1_000L)
        participantPruneScheduled = true
        val gen = ++participantPruneGeneration
        scheduleTimer(delayMs) {
            if (gen != participantPruneGeneration) return@scheduleTimer
            participantPruneScheduled = false
            prune()
            scheduleParticipantPruneIfNeeded()
        }
    }

    fun prune() {
        val before = participants.size
        removeQuiet(nowMs())
        if (participants.size != before) onChanged()
    }

    fun remove(pubkeyHex: String) {
        val removed = participants.entries.removeAll { (pubkey, _) ->
            pubkey.equals(pubkeyHex, ignoreCase = true)
        }
        if (removed) {
            onChanged()
        }
    }

    /** Removes everyone without a call to [onChanged]. */
    fun clear() {
        participants.clear()
        participantPruneScheduled = false
        participantPruneGeneration++
    }

    private fun removeQuiet(now: Long) {
        val cutoff = now - BridgeEngine.PARTICIPANT_FRESHNESS_MS
        participants.entries.removeAll { it.value.lastSeenMs < cutoff }
    }
}
