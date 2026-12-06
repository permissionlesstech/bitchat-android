package com.bitchat.android.spam

/**
 * Tunables for [SpamFilter]. These are code-level knobs only; the user can just turn the
 * filter on or off.
 */
data class SpamFilterConfig(
    /** Messages per sender: a burst of 6, then one more every 10 seconds. */
    val messageBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 6.0,
        refillPerSecond = 1.0 / 10.0
    ),
    /** Characters per sender: 1200 per minute, refilled continuously (20 per second). */
    val characterBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 1200.0,
        refillPerSecond = 1200.0 / 60.0
    ),
    /** Links per sender: 2 per minute, refilled continuously (one every 30 seconds). */
    val linkBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 2.0,
        refillPerSecond = 2.0 / 60.0
    ),
    val repetition: RepetitionConfig = RepetitionConfig(),
    /**
     * How far in the past a message timestamp is trusted. Relay backfill (geohash subscribes to
     * the last hour) and mesh sync deliver history in bursts, so buckets run on message time;
     * older or future timestamps are clamped into [now - maxBackdateMs, now].
     * Mesh sync can deliver public messages hours old (iOS accepts and serves them up to 6 hours),
     * so a shorter window would charge all older history at one instant and hide most of it.
     * Geohash messages keep a 1-hour window ([GEOHASH_MAX_BACKDATE_MS]).
     */
    val maxBackdateMs: Long = 6 * 60 * 60 * 1000L,
    /**
     * Messages judged more than [syncedHistoryAgeMs] back are synced history. Their message time
     * buys budget, so a sender who backdates its own posts would pass faster than the live rate.
     * Such messages also spend from this per-sender budget, counted on arrival time: a burst of
     * 30, then 30 every 10 minutes. A real sync burst fits in it.
     */
    val syncedHistoryBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 30.0,
        refillPerSecond = 30.0 / 600.0
    ),
    val syncedHistoryAgeMs: Long = 60 * 60 * 1000L,
    /** Least recently active senders beyond this are forgotten. */
    val maxTrackedSenders: Int = 1_000,
    /** Verdicts remembered by message ID so multi-transport duplicates are judged once. */
    val maxRememberedVerdicts: Int = 4_000
) {
    companion object {
        /**
         * How far in the past a geohash message timestamp is trusted: the history a geohash
         * subscription asks relays for. A relay's `since` is fixed when the subscription starts,
         * so in a long session an older backdated event can still arrive.
         */
        const val GEOHASH_MAX_BACKDATE_MS: Long = 60 * 60 * 1000L

        /** The time a geohash message is judged at, clamped into [now - GEOHASH_MAX_BACKDATE_MS, now]. */
        fun geohashJudgedTimeMs(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Long =
            timestampMs.coerceIn(nowMs - GEOHASH_MAX_BACKDATE_MS, nowMs)
    }
}

data class TokenBucketConfig(
    val capacity: Double,
    val refillPerSecond: Double
)

data class RepetitionConfig(
    /** Messages shorter than this (in characters) are never checked for repeated characters. */
    val minRepeatedCharactersLength: Int = 32,
    /** Hide when some shift of the message matches itself at this fraction of positions. */
    val repeatedCharactersThreshold: Double = 0.85,
    /** Messages shorter than this are never compared with the sender's history. */
    val minRepeatedMessageLength: Int = 10,
    /** Two messages count as the same when their best alignment matches this fraction. */
    val repeatedMessageSimilarity: Double = 0.8,
    /** How many near-copies of one text a sender may post within [historyWindowMs]. */
    val allowedRepeats: Int = 1,
    /**
     * How many near-copies of a text *other* senders may already have posted within
     * [historyWindowMs] before it is hidden. Catches spam spread over many identities.
     */
    val crossUserAllowedRepeats: Int = 2,
    /** Messages shorter than this are never compared across senders; short replies coincide. */
    val crossUserMinLength: Int = 16,
    /** Recent messages from all senders kept for the cross-user comparison. */
    val crossUserHistorySize: Int = 200,
    /** Recent messages per sender kept for comparison. */
    val historySize: Int = 10,
    val historyWindowMs: Long = 10 * 60 * 1000L,
    /** Longer messages are analyzed on their first N characters only, bounding CPU per message. */
    val maxAnalyzedLength: Int = 1_000,
    /** Messages are compared with others on their first N characters only. */
    val maxComparedLength: Int = 280,
    /** Correlation peaks combined per comparison; extra peaks absorb inserted or deleted text. */
    val maxAlignmentPeaks: Int = 3,
    /** Extra peaks only count runs of at least this many matching characters. */
    val minPeakRun: Int = 3,
    /** Pairs sharing fewer trigrams than this fraction skip the full comparison. */
    val minSharedTrigrams: Double = 0.25
)
