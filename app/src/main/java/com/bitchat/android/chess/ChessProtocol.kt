package com.bitchat.android.chess

import org.json.JSONObject

enum class ChessColorPreference(val code: String, val displayName: String) {
    WHITE("w", "White"),
    RANDOM("r", "Random"),
    BLACK("b", "Black");

    companion object {
        fun fromCode(code: String?): ChessColorPreference =
            entries.firstOrNull { it.code == code } ?: RANDOM
    }
}

enum class ChessWireKind(val code: String) {
    INVITE("invite"),
    ACCEPT("accept"),
    DECLINE("decline"),
    MOVE("move"),
    DRAW_OFFER("draw_offer"),
    DRAW_ACCEPT("draw_accept"),
    DRAW_DECLINE("draw_decline"),
    RESIGN("resign"),
    TIMEOUT("timeout"),
    REMATCH("rematch");

    companion object {
        fun fromCode(code: String?): ChessWireKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Cross-platform `[BCCHESS:v1]` JSON wire protocol, byte-compatible with iOS `ChessProtocol.swift`.
 */
data class ChessWireMessage(
    val t: ChessWireKind,
    val g: String,
    val tc: Int? = null,
    val inc: Int? = null,
    val col: String? = null,
    val elo: Int? = null,
    val gms: Int? = null,
    val pk: Int? = null,
    val ply: Int? = null,
    val u: String? = null,
    val ms: Int? = null,
    val loser: String? = null,
    val ng: String? = null
) {
    fun encode(): String {
        val obj = JSONObject()
        obj.put("t", t.code)
        obj.put("g", g)
        tc?.let { obj.put("tc", it) }
        inc?.let { obj.put("inc", it) }
        col?.let { obj.put("col", it) }
        elo?.let { obj.put("elo", it) }
        gms?.let { obj.put("gms", it) }
        pk?.let { obj.put("pk", it) }
        ply?.let { obj.put("ply", it) }
        u?.let { obj.put("u", it) }
        ms?.let { obj.put("ms", it) }
        loser?.let { obj.put("loser", it) }
        ng?.let { obj.put("ng", it) }
        return PREFIX + obj.toString()
    }

    companion object {
        const val PREFIX = "[BCCHESS:v1]"

        fun isChessWireMessage(raw: String): Boolean = raw.trim().startsWith(PREFIX)

        fun decode(raw: String): ChessWireMessage? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith(PREFIX)) return null
            return try {
                val obj = JSONObject(trimmed.substring(PREFIX.length))
                val kind = ChessWireKind.fromCode(obj.optString("t")) ?: return null
                val g = obj.optString("g")
                if (g.isEmpty()) return null
                ChessWireMessage(
                    t = kind,
                    g = g,
                    tc = if (obj.has("tc")) obj.getInt("tc") else null,
                    inc = if (obj.has("inc")) obj.getInt("inc") else null,
                    col = if (obj.has("col")) obj.getString("col") else null,
                    elo = if (obj.has("elo")) obj.getInt("elo") else null,
                    gms = if (obj.has("gms")) obj.getInt("gms") else null,
                    pk = if (obj.has("pk")) obj.getInt("pk") else null,
                    ply = if (obj.has("ply")) obj.getInt("ply") else null,
                    u = if (obj.has("u")) obj.getString("u") else null,
                    ms = if (obj.has("ms")) obj.getInt("ms") else null,
                    loser = if (obj.has("loser")) obj.getString("loser") else null,
                    ng = if (obj.has("ng")) obj.getString("ng") else null
                )
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Deterministic FNV-1a 32-bit hash of `gameId` matching iOS `ChessWireMessage.resolveChallengerColor`.
         */
        fun resolveChallengerColor(preference: ChessColorPreference, gameId: String): ChessColor =
            when (preference) {
                ChessColorPreference.WHITE -> ChessColor.WHITE
                ChessColorPreference.BLACK -> ChessColor.BLACK
                ChessColorPreference.RANDOM -> {
                    var hash: UInt = 2166136261u
                    for (b in gameId.toByteArray(Charsets.UTF_8)) {
                        hash = hash xor (b.toUByte().toUInt())
                        hash *= 16777619u
                    }
                    if ((hash and 1u) == 0u) ChessColor.WHITE else ChessColor.BLACK
                }
            }
    }
}
