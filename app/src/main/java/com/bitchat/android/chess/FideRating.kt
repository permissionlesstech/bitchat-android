package com.bitchat.android.chess

import android.content.Context
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class ChessRatingCategory(val key: String, val displayName: String) {
    BULLET("bullet", "Bullet"),
    BLITZ("blitz", "Blitz"),
    RAPID("rapid", "Rapid"),
    CLASSICAL("classical", "Classical")
}

data class ChessTimeControl(
    val rawInitialSeconds: Int,
    val rawIncrementSeconds: Int
) {
    val initialSeconds: Int = min(MAX_INITIAL_SECONDS, max(0, rawInitialSeconds))
    val incrementSeconds: Int = min(MAX_INCREMENT_SECONDS, max(0, rawIncrementSeconds))
    val isUnlimited: Boolean get() = initialSeconds == 0

    val category: ChessRatingCategory
        get() {
            if (isUnlimited) return ChessRatingCategory.CLASSICAL
            val est = initialSeconds + 60 * incrementSeconds
            return when {
                est < 180 -> ChessRatingCategory.BULLET
                est < 600 -> ChessRatingCategory.BLITZ
                est < 3600 -> ChessRatingCategory.RAPID
                else -> ChessRatingCategory.CLASSICAL
            }
        }

    val displayLabel: String
        get() = when {
            isUnlimited -> "Unlimited"
            incrementSeconds == 0 -> "${initialSeconds / 60} min"
            else -> "${initialSeconds / 60} | $incrementSeconds"
        }

    companion object {
        const val MAX_INITIAL_SECONDS = 86_400
        const val MAX_INCREMENT_SECONDS = 3_600
        val DEFAULT_RAPID = ChessTimeControl(600, 0)
        val PRESETS = listOf(
            ChessTimeControl(60, 0),
            ChessTimeControl(180, 0),
            ChessTimeControl(180, 2),
            ChessTimeControl(300, 0),
            ChessTimeControl(600, 0),
            ChessTimeControl(900, 10),
            ChessTimeControl(0, 0)
        )
    }
}

data class FideCategoryStats(
    val rating: Int = FideRatingCalculator.INITIAL_RATING,
    val gamesPlayed: Int = 0,
    val wins: Int = 0,
    val draws: Int = 0,
    val losses: Int = 0,
    val peakRating: Int = FideRatingCalculator.INITIAL_RATING
) {
    val isProvisional: Boolean get() = gamesPlayed < FideRatingCalculator.PROVISIONAL_GAME_THRESHOLD
}

data class FideRatingUpdate(
    val oldRating: Int,
    val newRating: Int,
    val delta: Int,
    val kFactor: Int,
    val expectedScore: Double,
    val actualScore: Double
)

/**
 * Official FIDE Elo rating regulations (March 2024):
 *  - Initial rating / floor: 1400
 *  - 400-point rating difference cap for expected score
 *  - E = 1 / (1 + 10^(clamp(R_opp - R_self, -400, 400) / 400))
 *  - K = 40 for players with < 30 rated games (while rating < 2300)
 *  - K = 20 for players whose peak rating has never reached 2400
 *  - K = 10 once a player's peak rating has reached 2400 (permanently)
 */
object FideRatingCalculator {
    const val INITIAL_RATING = 1400
    const val RATING_FLOOR = 1400
    const val MAX_RATING_DIFF = 400
    const val PROVISIONAL_GAME_THRESHOLD = 30
    const val K40_RATING_CAP = 2300
    const val K10_PEAK_THRESHOLD = 2400

    fun kFactor(rating: Int, gamesPlayed: Int, peakRating: Int): Int {
        val effectivePeak = max(rating, peakRating)
        if (effectivePeak >= K10_PEAK_THRESHOLD) return 10
        if (gamesPlayed < PROVISIONAL_GAME_THRESHOLD && rating < K40_RATING_CAP) return 40
        return 20
    }

    fun expectedScore(playerRating: Int, opponentRating: Int): Double {
        val rawDiff = opponentRating.toDouble() - playerRating.toDouble()
        val clamped = min(MAX_RATING_DIFF.toDouble(), max(-MAX_RATING_DIFF.toDouble(), rawDiff))
        return 1.0 / (1.0 + 10.0.pow(clamped / 400.0))
    }

    fun calculateUpdate(
        player: FideCategoryStats,
        opponentRating: Int,
        actualScore: Double
    ): FideRatingUpdate {
        val k = kFactor(player.rating, player.gamesPlayed, player.peakRating)
        val expected = expectedScore(player.rating, opponentRating)
        val rawDelta = (k * (actualScore - expected)).roundToInt()
        val newRating = max(RATING_FLOOR, player.rating + rawDelta)
        return FideRatingUpdate(
            oldRating = player.rating,
            newRating = newRating,
            delta = newRating - player.rating,
            kFactor = k,
            expectedScore = expected,
            actualScore = actualScore
        )
    }

    fun applyingResult(
        stats: FideCategoryStats,
        opponentRating: Int,
        actualScore: Double
    ): Pair<FideCategoryStats, FideRatingUpdate> {
        val update = calculateUpdate(stats, opponentRating, actualScore)
        val next = stats.copy(
            rating = update.newRating,
            gamesPlayed = stats.gamesPlayed + 1,
            wins = stats.wins + if (actualScore >= 0.75) 1 else 0,
            draws = stats.draws + if (actualScore > 0.25 && actualScore < 0.75) 1 else 0,
            losses = stats.losses + if (actualScore <= 0.25) 1 else 0,
            peakRating = max(stats.peakRating, update.newRating)
        )
        return next to update
    }
}

data class FideRatingProfile(
    val statsByCategory: Map<ChessRatingCategory, FideCategoryStats> =
        ChessRatingCategory.entries.associateWith { FideCategoryStats() }
) {
    fun stats(category: ChessRatingCategory): FideCategoryStats =
        statsByCategory[category] ?: FideCategoryStats()

    fun recordingResult(
        category: ChessRatingCategory,
        opponentRating: Int,
        actualScore: Double
    ): Pair<FideRatingProfile, FideRatingUpdate> {
        val (updated, delta) = FideRatingCalculator.applyingResult(stats(category), opponentRating, actualScore)
        return copy(statsByCategory = statsByCategory + (category to updated)) to delta
    }
}

class FideRatingStore(context: Context?) {
    private val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FideRatingProfile {
        val raw = prefs?.getString(KEY_PROFILE, null) ?: return FideRatingProfile()
        return try {
            val root = JSONObject(raw)
            val map = ChessRatingCategory.entries.associateWith { cat ->
                val obj = root.optJSONObject(cat.key)
                if (obj != null) {
                    FideCategoryStats(
                        rating = max(FideRatingCalculator.RATING_FLOOR, obj.optInt("rating", FideRatingCalculator.INITIAL_RATING)),
                        gamesPlayed = max(0, obj.optInt("gamesPlayed", 0)),
                        wins = max(0, obj.optInt("wins", 0)),
                        draws = max(0, obj.optInt("draws", 0)),
                        losses = max(0, obj.optInt("losses", 0)),
                        peakRating = max(FideRatingCalculator.RATING_FLOOR, obj.optInt("peakRating", FideRatingCalculator.INITIAL_RATING))
                    )
                } else FideCategoryStats()
            }
            FideRatingProfile(map)
        } catch (_: Exception) {
            FideRatingProfile()
        }
    }

    fun save(profile: FideRatingProfile) {
        val p = prefs ?: return
        val root = JSONObject()
        for ((cat, s) in profile.statsByCategory) {
            val obj = JSONObject().apply {
                put("rating", s.rating)
                put("gamesPlayed", s.gamesPlayed)
                put("wins", s.wins)
                put("draws", s.draws)
                put("losses", s.losses)
                put("peakRating", s.peakRating)
            }
            root.put(cat.key, obj)
        }
        p.edit().putString(KEY_PROFILE, root.toString()).apply()
    }

    fun saveCorrectionJournal(journal: ChessRatingJournal) {
        val p = prefs ?: return
        if (journal.events.isEmpty()) {
            p.edit().remove(KEY_JOURNAL).apply()
            return
        }
        val root = JSONObject()
        root.put("baseline", encodeProfile(journal.baseline))
        val events = org.json.JSONArray()
        for (event in journal.events) {
            events.put(
                JSONObject().apply {
                    put("gameId", event.gameId)
                    put("category", event.category.key)
                    put("opponentRating", event.opponentRating)
                    put("score", event.score)
                }
            )
        }
        root.put("events", events)
        p.edit().putString(KEY_JOURNAL, root.toString()).apply()
    }

    fun loadCorrectionJournal(): ChessRatingJournal? {
        val raw = prefs?.getString(KEY_JOURNAL, null) ?: return null
        return try {
            val root = JSONObject(raw)
            val baseline = decodeProfile(root.getJSONObject("baseline"))
            val eventsJson = root.optJSONArray("events") ?: return null
            val events = buildList {
                for (i in 0 until eventsJson.length()) {
                    val obj = eventsJson.getJSONObject(i)
                    val category = ChessRatingCategory.entries.firstOrNull { it.key == obj.optString("category") }
                        ?: continue
                    add(
                        ChessRatingEventRecord(
                            gameId = obj.getString("gameId"),
                            category = category,
                            opponentRating = obj.optInt("opponentRating", FideRatingCalculator.INITIAL_RATING),
                            score = obj.optDouble("score", 0.0)
                        )
                    )
                }
            }
            ChessRatingJournal(baseline, events)
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeProfile(profile: FideRatingProfile): JSONObject {
        val root = JSONObject()
        for ((cat, s) in profile.statsByCategory) {
            root.put(
                cat.key,
                JSONObject().apply {
                    put("rating", s.rating)
                    put("gamesPlayed", s.gamesPlayed)
                    put("wins", s.wins)
                    put("draws", s.draws)
                    put("losses", s.losses)
                    put("peakRating", s.peakRating)
                }
            )
        }
        return root
    }

    private fun decodeProfile(root: JSONObject): FideRatingProfile {
        val map = ChessRatingCategory.entries.associateWith { cat ->
            val obj = root.optJSONObject(cat.key)
            if (obj != null) {
                FideCategoryStats(
                    rating = max(FideRatingCalculator.RATING_FLOOR, obj.optInt("rating", FideRatingCalculator.INITIAL_RATING)),
                    gamesPlayed = max(0, obj.optInt("gamesPlayed", 0)),
                    wins = max(0, obj.optInt("wins", 0)),
                    draws = max(0, obj.optInt("draws", 0)),
                    losses = max(0, obj.optInt("losses", 0)),
                    peakRating = max(FideRatingCalculator.RATING_FLOOR, obj.optInt("peakRating", FideRatingCalculator.INITIAL_RATING))
                )
            } else FideCategoryStats()
        }
        return FideRatingProfile(map)
    }

    companion object {
        private const val PREFS_NAME = "bitchat_chess_fide_ratings"
        private const val KEY_PROFILE = "profile_v1"
        private const val KEY_JOURNAL = "correction_journal_v1"
    }
}

data class ChessRatingEventRecord(
    val gameId: String,
    val category: ChessRatingCategory,
    val opponentRating: Int,
    val score: Double
)

data class ChessRatingJournal(
    val baseline: FideRatingProfile,
    val events: List<ChessRatingEventRecord>
)
