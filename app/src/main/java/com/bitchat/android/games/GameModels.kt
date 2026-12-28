package com.bitchat.android.games

import java.security.MessageDigest

/**
 * Supported gameplay modes declared in a game manifest.
 * MPM modes run over local Bluetooth/Wi-Fi mesh; non-MPM modes run on a single device.
 */
enum class GameMode(val wireId: String, val isMpm: Boolean, val displayLabel: String) {
    MPM_1V1("mpm_1v1", isMpm = true, displayLabel = "MPM · 1v1"),
    MPM_ROOM("mpm_room", isMpm = true, displayLabel = "MPM · Room"),
    MPM_MESH_NATIVE("mpm_mesh_native", isMpm = true, displayLabel = "MPM · Mesh-Native"),
    PASS_AND_PLAY("pass_and_play", isMpm = false, displayLabel = "Pass & Play"),
    SOLO("solo", isMpm = false, displayLabel = "Solo");

    companion object {
        fun fromWireId(id: String): GameMode? = entries.find { it.wireId == id.trim().lowercase() }
    }
}

/**
 * Explicit host capabilities declared by a game script manifest and enforced by the sandbox.
 */
enum class GameCapability(val wireId: String, val label: String, val riskNote: String) {
    MESH_1V1(
        "mesh_1v1",
        "1v1 Mesh Match",
        "Exchanges match actions with one connected peer over Noise encryption."
    ),
    MESH_ROOM(
        "mesh_room",
        "Mesh Room (2–8 Players)",
        "Exchanges encrypted room events with opted-in nearby participants."
    ),
    MESH_HOPS(
        "mesh_hops",
        "Coarse Mesh Hop Count",
        "Reads integer hop distance (0–7) for opted-in match players only."
    ),
    MESH_PROXIMITY(
        "mesh_proximity",
        "Quantized Proximity Bands",
        "Reads Near/Warm/Far signal bands for opted-in players (never raw dBm, MAC, or GPS)."
    ),
    COMMIT_REVEAL(
        "commit_reveal",
        "Commit-Reveal RNG",
        "Uses cryptographic hash commit-reveal rounds for verifiable shared randomness."
    ),
    HOST_DEALT(
        "host_dealt",
        "Host-Dealt Hidden Roles",
        "Allows the room creator to deal encrypted private roles (host holds deal authority)."
    );

    companion object {
        fun fromWireId(id: String): GameCapability? =
            entries.find { it.wireId == id.trim().lowercase() }
    }
}

enum class GameFairnessModel(val wireId: String, val badgeLabel: String) {
    DETERMINISTIC("deterministic", "VERIFIED LOG"),
    COMMIT_REVEAL("commit_reveal", "COMMIT-REVEAL"),
    HOST_DEALT("host_dealt", "HOST-DEALT");

    companion object {
        fun fromWireId(id: String): GameFairnessModel? =
            entries.find { it.wireId == id.trim().lowercase() }
    }
}

/**
 * Four-tier script trust classification per `docs/MESH_GAMES_V1.md`.
 */
enum class ScriptTrustTier {
    BUILT_IN,
    REPUTABLE,
    UNKNOWN,
    BLOCKED_OR_REVOKED
}

enum class TrustReason(val summary: String) {
    BUILT_IN_AUDITED("Built-in game audited with BitChat"),
    CURATED_MAINTAINER("Signed by a curated BitChat games maintainer"),
    VERIFIED_CONTACT("Signed by a locally verified BitChat contact"),
    FAVORITE_CONTACT("Signed by one of your favorite contacts"),
    WOT_AUDITED("Audited by trusted community reviewers for this exact hash"),
    UNKNOWN_AUTHOR("Unverified third-party Nostr author"),
    BLOCKED_AUTHOR("Author is locally blocked"),
    REVOKED_HASH("Script hash was revoked for safety")
}

data class ScriptTrustAssessment(
    val tier: ScriptTrustTier,
    val reasons: List<TrustReason>,
    val auditCount: Int = 0
) {
    val requiresHighFrictionWarning: Boolean get() = tier == ScriptTrustTier.UNKNOWN
    val isBlocked: Boolean get() = tier == ScriptTrustTier.BLOCKED_OR_REVOKED
}

/** Quantized BLE proximity bands exposed to `mesh_proximity` scripts (never raw dBm/MAC). */
enum class ProximityBand(val wireId: String, val label: String) {
    NEAR("near", "NEAR"),
    WARM("warm", "WARM"),
    FAR("far", "FAR"),
    UNKNOWN("unknown", "UNKNOWN");

    companion object {
        fun quantize(rssiDbm: Int?, hopCount: Int?, ageMs: Long): ProximityBand {
            if (ageMs > 15_000L) return UNKNOWN
            if (hopCount != null && hopCount >= 3) return FAR
            if (hopCount != null && hopCount == 2) return WARM
            if (rssiDbm == null) return if (hopCount == 0 || hopCount == 1) WARM else UNKNOWN
            return when {
                rssiDbm >= -62 -> NEAR
                rssiDbm >= -78 -> WARM
                else -> FAR
            }
        }
    }
}

data class GameManifest(
    val slug: String,
    val name: String,
    val summary: String,
    val version: String,
    val modes: List<GameMode>,
    val minPlayers: Int,
    val maxPlayers: Int,
    val capabilities: Set<GameCapability>,
    val fairness: GameFairnessModel,
    val iconPack: String,
    val authorPubkeyHex: String,
    val sha256Hex: String,
    val createdAtSec: Long,
    val runtime: String = RUNTIME_ID
) {
    val isMpm: Boolean get() = modes.any { it.isMpm }
    val primaryBadge: String
        get() = when {
            modes.contains(GameMode.MPM_MESH_NATIVE) -> "MPM · MESH"
            modes.contains(GameMode.MPM_ROOM) -> "MPM · $minPlayers–$maxPlayers"
            modes.contains(GameMode.MPM_1V1) -> "MPM · 1v1"
            modes.contains(GameMode.PASS_AND_PLAY) -> "PASS & PLAY"
            else -> "SOLO · NON-MPM"
        }

    /** Exact content-hash-pinned identifier (`author:slug:sha256`). */
    val pinKey: String get() = "${authorPubkeyHex.lowercase()}:$slug:${sha256Hex.lowercase()}"

    companion object {
        const val RUNTIME_ID = "bitchat-js-v1"
        const val BUILT_IN_AUTHOR = "0000000000000000000000000000000000000000000000000000000000000000"
    }
}

data class GamePackage(
    val manifest: GameManifest,
    val scriptSource: String,
    val rawNostrEventJson: String? = null,
    val isBuiltIn: Boolean = false
)

data class InstalledGame(
    val pkg: GamePackage,
    val installedAtMs: Long,
    val trustTier: ScriptTrustTier,
    val advertisedInBeacon: Boolean = false,
    val availableUpdateSha256: String? = null
)

data class DiscoveredGame(
    val pkg: GamePackage,
    val trust: ScriptTrustAssessment,
    val source: DiscoverySource,
    val fromPeerID: String? = null,
    val fromPeerNickname: String? = null
)

enum class DiscoverySource {
    NOSTR_RELAY,
    MANUAL_IMPORT,
    BLE_BEAM
}

enum class MatchStatus(val label: String) {
    WAITING_ACCEPT("WAITING"),
    LIVE("LIVE · BLE"),
    LOCAL("LOCAL"),
    PAUSED_RECONNECTING("PAUSED · RECONNECTING"),
    SYNCING("SYNCING"),
    FINISHED("FINISHED")
}

data class MatchPlayer(
    val token: String, // Opaque in-match identifier ("p1", "p2", ...)
    val peerID: String?, // Null for local pass-and-play or bot
    val displayName: String,
    val isLocal: Boolean,
    val isBot: Boolean = false,
    val isConnected: Boolean = true,
    val proximityBand: ProximityBand = ProximityBand.UNKNOWN,
    val hopCount: Int? = null
)

data class MatchEventRecord(
    val seq: Int,
    val actorToken: String,
    val prevHashHex: String,
    val eventHashHex: String,
    val eventJson: String,
    val timestampMs: Long,
    val commitmentHex: String? = null,
    val revealNonceHex: String? = null
)

data class ActiveMatch(
    val matchIdHex: String,
    val gameSlug: String,
    val gameName: String,
    val scriptSha256Hex: String,
    val mode: GameMode,
    val fairness: GameFairnessModel,
    val status: MatchStatus,
    val players: List<MatchPlayer>,
    val localPlayerToken: String,
    val seedHex: String,
    val roomKeyHex: String? = null,
    val events: List<MatchEventRecord> = emptyList(),
    val stateJson: String = "{}",
    val uiScreen: GameUiScreen = GameUiScreen.empty(gameName),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class PendingChallenge(
    val matchIdHex: String,
    val fromPeerID: String,
    val fromNickname: String,
    val gameSlug: String,
    val gameName: String,
    val scriptSha256Hex: String,
    val mode: GameMode,
    val fairness: GameFairnessModel,
    val isFromTrustedContact: Boolean,
    val missingScript: Boolean,
    val versionMismatch: Boolean,
    val receivedAtMs: Long,
    val roomKeyHex: String? = null,
    val commitmentHex: String? = null,
    val roster: List<GameRosterWireEntry> = emptyList()
)

data class IncomingScriptBeam(
    val beamIdHex: String,
    val fromPeerID: String,
    val fromNickname: String,
    val gameSlug: String,
    val scriptSha256Hex: String,
    val authorPubkeyHex: String,
    val totalBytes: Int,
    val totalChunks: Int,
    val receivedChunks: Int = 0,
    val accepted: Boolean = false,
    val completedPackage: GamePackage? = null
)

data class NearbyGamePeer(
    val peerID: String,
    val nickname: String,
    val supportsMpmGames: Boolean,
    val isTrustedContact: Boolean,
    val isConnected: Boolean,
    val openToPlayGames: List<OpenGameAd> = emptyList(),
    val beaconExpiresAtMs: Long = 0L
)

data class OpenGameAd(
    val slug: String,
    val sha256PrefixHex: String,
    val openToPlay: Boolean
)

data class BeaconState(
    val isActive: Boolean = false,
    val advertisedSlugs: Set<String> = emptySet(),
    val expiresAtMs: Long = 0L,
    val durationMinutes: Int = 30,
    val onlyWhileInGames: Boolean = false
)

// --- Declarative Soft Paper UI Primitives ---

data class GameUiScreen(
    val headerTitle: String,
    val headerSubtitle: String = "",
    val statusText: String = "",
    val turnBadge: String = "",
    val banners: List<UiBanner> = emptyList(),
    val blocks: List<GameUiBlock> = emptyList(),
    val actions: List<UiAction> = emptyList(),
    val log: List<String> = emptyList()
) {
    companion object {
        fun empty(title: String) = GameUiScreen(headerTitle = title)
    }
}

enum class UiTone { DEFAULT, ACCENT, SUCCESS, WARNING, DANGER, MUTED }

data class UiBanner(val text: String, val tone: UiTone = UiTone.DEFAULT)

data class UiAction(
    val id: String,
    val label: String,
    val payloadJson: String = "{}",
    val style: UiActionStyle = UiActionStyle.SECONDARY,
    val enabled: Boolean = true
)

enum class UiActionStyle { PRIMARY, SECONDARY, TONAL, DESTRUCTIVE }

sealed class GameUiBlock {
    data class GridBoard(
        val rows: Int,
        val cols: Int,
        val checkered: Boolean = false,
        val cells: List<GridCell>
    ) : GameUiBlock()

    data class DiceTray(
        val label: String,
        val dice: List<DieFace>,
        val verifiedCommitReveal: Boolean = false
    ) : GameUiBlock()

    data class CardHand(
        val label: String,
        val cards: List<CardItem>
    ) : GameUiBlock()

    data class ProximityRadar(
        val title: String,
        val subtitle: String,
        val targets: List<RadarTarget>
    ) : GameUiBlock()

    data class StatRow(
        val items: List<StatItem>
    ) : GameUiBlock()

    data class TextCard(
        val title: String? = null,
        val body: String,
        val monospace: Boolean = false
    ) : GameUiBlock()

    data class ButtonRow(
        val buttons: List<UiAction>
    ) : GameUiBlock()

    data class SvgSprite(
        val viewBoxSize: Float,
        val paths: List<String>,
        val label: String
    ) : GameUiBlock()
}

data class GridCell(
    val row: Int,
    val col: Int,
    val text: String = "",
    val piece: String? = null,
    val sublabel: String? = null,
    val tone: UiTone = UiTone.DEFAULT,
    val selected: Boolean = false,
    val highlighted: Boolean = false,
    val actionPayloadJson: String? = null
)

data class DieFace(
    val value: Int, // 1..6, or 0 for hidden
    val hidden: Boolean = false,
    val highlighted: Boolean = false
)

data class CardItem(
    val id: String,
    val rank: String,
    val suit: String,
    val faceDown: Boolean = false,
    val selected: Boolean = false,
    val actionPayloadJson: String? = null
)

data class RadarTarget(
    val label: String,
    val band: ProximityBand,
    val hops: Int?,
    val angleDeg: Float,
    val isPrimary: Boolean = false
)

data class StatItem(val label: String, val value: String, val tone: UiTone = UiTone.DEFAULT)

/**
 * Strictly sanitizes script-provided monochrome SVG path data.
 *
 * Accepts only numeric SVG path commands (`M/L/H/V/C/S/Q/T/A/Z` in upper/lower case),
 * bounded count/length, and valid `viewBoxSize` (`16..256`). Rejects XML/HTML tags,
 * `<script>`, CSS, `url()`, quotes, and external references.
 */
object SvgPathSanitizer {
    const val MAX_PATHS = 24
    const val MAX_PATH_CHARS = 4_096
    private val SAFE_PATH_REGEX = Regex("^[MmLlHhVvCcSsQqTtAaZz0-9.,\\-+\\s]+$")

    fun sanitize(viewBoxSize: Float, rawPaths: List<String>): Pair<Float, List<String>>? {
        if (!viewBoxSize.isFinite() || viewBoxSize < 16f || viewBoxSize > 256f) return null
        if (rawPaths.isEmpty() || rawPaths.size > MAX_PATHS) return null
        var totalChars = 0
        val clean = mutableListOf<String>()
        for (raw in rawPaths) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            totalChars += trimmed.length
            if (totalChars > MAX_PATH_CHARS) return null
            if (!SAFE_PATH_REGEX.matches(trimmed)) return null
            clean += trimmed
        }
        if (clean.isEmpty()) return null
        return viewBoxSize to clean
    }
}

object GameHashUtil {
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    fun sha256Hex(bytes: ByteArray): String = sha256(bytes).toHexLower()
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun ByteArray.toHexLower(): String = joinToString("") { "%02x".format(it) }

    fun hexToBytesOrNull(hex: String): ByteArray? {
        val clean = hex.trim().lowercase()
        if (clean.length % 2 != 0) return null
        return runCatching {
            ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}
