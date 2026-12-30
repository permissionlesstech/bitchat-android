package com.bitchat.android.groups.crew

/** The outcome of our last check-in, shown while it is still relevant. */
data class CrewCheckInOutcome(
    val status: CrewCheckInStatus,
    val isSent: Boolean,
    val atMs: Long = System.currentTimeMillis()
) {
    fun isLiveAt(nowMs: Long): Boolean {
        val ttlMs = if (isSent) CrewRadarStore.CHECK_IN_TTL_MS else FAILED_OUTCOME_TTL_MS
        return nowMs - atMs < ttlMs
    }

    companion object {
        private const val FAILED_OUTCOME_TTL_MS = 60_000L
    }
}
