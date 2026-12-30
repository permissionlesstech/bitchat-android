package com.bitchat.android.chess

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName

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

private data class ChessWireDto(
    @SerializedName("t") val t: String? = null,
    @SerializedName("g") val g: String? = null,
    @SerializedName("tc") val tc: Int? = null,
    @SerializedName("inc") val inc: Int? = null,
    @SerializedName("col") val col: String? = null,
    @SerializedName("elo") val elo: Int? = null,
    @SerializedName("gms") val gms: Int? = null,
    @SerializedName("pk") val pk: Int? = null,
    @SerializedName("ply") val ply: Int? = null,
    @SerializedName("u") val u: String? = null,
    @SerializedName("ms") val ms: Int? = null,
    @SerializedName("loser") val loser: String? = null,
    @SerializedName("ng") val ng: String? = null
)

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
        val dto = ChessWireDto(
            t = t.code, g = g, tc = tc, inc = inc, col = col,
            elo = elo, gms = gms, pk = pk, ply = ply, u = u,
            ms = ms, loser = loser, ng = ng
        )
        return PREFIX + gson.toJson(dto)
    }

    companion object {
        const val PREFIX = "[BCCHESS:v1]"
        private val gson = Gson()

        fun isChessWireMessage(raw: String): Boolean = raw.trim().startsWith(PREFIX)

        fun decode(raw: String): ChessWireMessage? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith(PREFIX)) return null
            return try {
                val dto = gson.fromJson(trimmed.substring(PREFIX.length), ChessWireDto::class.java) ?: return null
                val kind = ChessWireKind.fromCode(dto.t) ?: return null
                val g = dto.g?.takeIf { it.isNotEmpty() } ?: return null
                ChessWireMessage(
                    t = kind,
                    g = g,
                    tc = dto.tc,
                    inc = dto.inc,
                    col = dto.col,
                    elo = dto.elo,
                    gms = dto.gms,
                    pk = dto.pk,
                    ply = dto.ply,
                    u = dto.u,
                    ms = dto.ms,
                    loser = dto.loser,
                    ng = dto.ng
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
