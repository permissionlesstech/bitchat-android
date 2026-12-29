package com.bitchat.android.spam

import com.bitchat.android.mesh.BroadcastPacketPolicy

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
     * How far in the past a message timestamp is trusted for live traffic; older or future
     * timestamps are clamped into [now - maxBackdateMs, now].
     */
    val maxBackdateMs: Long = 60L * 60L * 1000L,
    /**
     * The same for transports that hand over synced history (see [SpamFilter.shouldHide]). Mesh
     * sync delivers public messages up to 6 hours old, and clamping them all to [maxBackdateMs]
     * would charge them as one burst and hide most of them.
     */
    val syncedHistoryBackdateMs: Long = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS,
    /**
     * The sender chose the time of a message, so everything judged further back than
     * [maxBackdateMs] also spends from three budgets counted on arrival: messages, characters and
     * links. Each allows a burst and then half the live rate, which is all that made-up times can
     * add. Messages: 30, then 30 every 10 minutes.
     */
    val syncedHistoryBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 30.0,
        refillPerSecond = 30.0 / 600.0
    ),
    /** Characters of synced history: 12,000, then 6,000 every 10 minutes. */
    val syncedHistoryCharacterBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 12_000.0,
        refillPerSecond = 6_000.0 / 600.0
    ),
    /** Links in synced history: 10, then 10 every 10 minutes. */
    val syncedHistoryLinkBucket: TokenBucketConfig = TokenBucketConfig(
        capacity = 10.0,
        refillPerSecond = 10.0 / 600.0
    ),
    /**
     * How many near-copies among a sender's recent messages such a message may have, however far
     * apart they claim to be: made-up times could otherwise keep copies outside
     * [RepetitionConfig.historyWindowMs].
     */
    val syncedHistoryAllowedRepeats: Int = 2,
    /** Least recently active senders beyond this are forgotten. */
    val maxTrackedSenders: Int = 1_000,
    /** Verdicts remembered by message ID so multi-transport duplicates are judged once. */
    val maxRememberedVerdicts: Int = 4_000
)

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
