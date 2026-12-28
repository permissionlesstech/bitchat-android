package com.bitchat.android.games.nostr

import com.bitchat.android.games.GameCapability
import com.bitchat.android.games.GameFairnessModel
import com.bitchat.android.games.GameHashUtil
import com.bitchat.android.games.GameManifest
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.GameWireConstants
import com.bitchat.android.games.engine.GameScriptRuntime
import com.bitchat.android.games.engine.SandboxedJsEngine
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import com.bitchat.android.nostr.toHexString

/**
 * Fail-closed parser and verifier for Nostr `kind 31995` game script events and NIP-32 audits.
 */
object GameNostrParser {
    const val MAX_SCRIPT_BYTES = 65_536
    const val MAX_NAME_CHARS = 48
    const val MAX_SUMMARY_CHARS = 180
    const val AUDIT_NAMESPACE = "bitchat.game.audit"
    const val AUDIT_LABEL_PASS = "pass"

    data class GameAddress(val kind: Int, val authorPubkeyHex: String, val slug: String)
    data class AuditAttestation(val auditorPubkeyHex: String, val scriptSha256Hex: String, val createdAtSec: Long)

    fun parseAndVerifyGameEvent(
        event: NostrEvent,
        rawJson: String? = null,
        runtime: GameScriptRuntime = SandboxedJsEngine(),
        requireSignature: Boolean = true
    ): Result<GamePackage> = runCatching {
        require(event.kind == NostrKind.APP_GAME_SCRIPT) { "Expected kind ${NostrKind.APP_GAME_SCRIPT}" }
        val pubkey = event.pubkey.trim().lowercase()
        require(pubkey.matches(Regex("^[0-9a-f]{64}$"))) { "Invalid author pubkey" }
        if (requireSignature) {
            require(event.isValidSignature()) { "Invalid Nostr Schnorr signature" }
        }

        val contentBytes = event.content.toByteArray(Charsets.UTF_8)
        require(contentBytes.isNotEmpty() && contentBytes.size <= MAX_SCRIPT_BYTES) {
            "Script content size out of bounds (1..$MAX_SCRIPT_BYTES bytes)"
        }

        fun tag(name: String): String? =
            event.tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)?.trim()

        val slug = tag("d")?.lowercase()
            ?.takeIf { GameWireConstants.SLUG_REGEX.matches(it) }
            ?: error("Missing or invalid 'd' game slug tag")

        val runtimeTag = tag("runtime")
        require(runtimeTag == GameManifest.RUNTIME_ID) {
            "Unsupported script runtime '$runtimeTag' (expected '${GameManifest.RUNTIME_ID}')"
        }

        val declaredSha = tag("sha256")?.lowercase()
            ?.takeIf { it.matches(Regex("^[0-9a-f]{64}$")) }
            ?: error("Missing or invalid 'sha256' integrity tag")
        val actualSha = GameHashUtil.sha256Hex(contentBytes)
        require(actualSha == declaredSha) { "Script content SHA-256 does not match declared tag" }

        val name = sanitizeSingleLine(tag("name") ?: slug, MAX_NAME_CHARS)
            .ifEmpty { error("Empty game name") }
        val summary = sanitizeSingleLine(tag("summary").orEmpty(), MAX_SUMMARY_CHARS)
        val version = sanitizeSingleLine(tag("version") ?: "1.0.0", 24).ifEmpty { "1.0.0" }
        val iconPack = sanitizeSingleLine(tag("icon") ?: "grid", 24).ifEmpty { "grid" }

        val rawModes = tag("modes").orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val modes = rawModes.map {
            GameMode.fromWireId(it) ?: error("Unrecognized game mode '$it'")
        }.ifEmpty { listOf(GameMode.SOLO) }

        val mpmTag = tag("mpm")?.lowercase()
        if (mpmTag == "true") require(modes.any { it.isMpm }) { "mpm=true requires at least one MPM mode" }
        if (mpmTag == "false") require(modes.none { it.isMpm }) { "mpm=false conflicts with MPM mode" }

        val rawCaps = tag("caps").orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val capabilities = rawCaps.map {
            GameCapability.fromWireId(it) ?: error("Unrecognized capability '$it'")
        }.toSet()

        val fairness = tag("fairness")?.let {
            GameFairnessModel.fromWireId(it) ?: error("Unrecognized fairness model '$it'")
        } ?: GameFairnessModel.DETERMINISTIC

        val (minPlayers, maxPlayers) = parsePlayersRange(tag("players"))

        // Verify script parses cleanly and exports init/reduce/render before accepting
        runtime.validateSyntax(event.content).getOrThrow()

        val manifest = GameManifest(
            slug = slug,
            name = name,
            summary = summary,
            version = version,
            modes = modes,
            minPlayers = minPlayers,
            maxPlayers = maxPlayers,
            capabilities = capabilities,
            fairness = fairness,
            iconPack = iconPack,
            authorPubkeyHex = pubkey,
            sha256Hex = actualSha,
            createdAtSec = event.createdAt.toLong()
        )
        GamePackage(
            manifest = manifest,
            scriptSource = event.content,
            rawNostrEventJson = rawJson ?: event.toJsonString(),
            isBuiltIn = false
        )
    }

    /** Parses a verified NIP-32 (`kind 1985`) game audit attestation for a specific script SHA-256. */
    fun parseAuditLabel(event: NostrEvent, requireSignature: Boolean = true): AuditAttestation? {
        if (event.kind != NostrKind.NIP32_LABEL) return null
        val pubkey = event.pubkey.trim().lowercase()
        if (!pubkey.matches(Regex("^[0-9a-f]{64}$"))) return null
        if (requireSignature && !event.isValidSignature()) return null
        val hasNamespace = event.tags.any { it.size >= 2 && it[0] == "L" && it[1] == AUDIT_NAMESPACE }
        val hasPassLabel = event.tags.any {
            it.size >= 3 && it[0] == "l" && it[1] == AUDIT_LABEL_PASS && it[2] == AUDIT_NAMESPACE
        }
        if (!hasNamespace || !hasPassLabel) return null
        val sha = event.tags.firstOrNull { it.size >= 2 && it[0] == "x" }?.get(1)?.trim()?.lowercase()
            ?.takeIf { it.matches(Regex("^[0-9a-f]{64}$")) }
            ?: return null
        return AuditAttestation(pubkey, sha, event.createdAt.toLong())
    }

    /** Decodes a NIP-19 `naddr1...` string pointing to a `kind 31995` addressable game script. */
    fun decodeGameNaddr(rawInput: String): GameAddress? {
        val clean = rawInput.trim().removePrefix("nostr:").trim()
        if (!clean.startsWith("naddr1", ignoreCase = true)) return null
        val (hrp, data) = runCatching { Bech32.decode(clean) }.getOrNull() ?: return null
        if (hrp.lowercase() != "naddr") return null

        var offset = 0
        var slug: String? = null
        var authorHex: String? = null
        var kind: Int? = null
        while (offset + 2 <= data.size) {
            val type = data[offset].toInt() and 0xFF
            val len = data[offset + 1].toInt() and 0xFF
            offset += 2
            if (offset + len > data.size) return null
            val value = data.copyOfRange(offset, offset + len)
            offset += len
            when (type) {
                0 -> slug = runCatching { value.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
                2 -> if (value.size == 32) authorHex = value.toHexString().lowercase()
                3 -> if (value.size == 4) {
                    kind = ((value[0].toInt() and 0xFF) shl 24) or
                        ((value[1].toInt() and 0xFF) shl 16) or
                        ((value[2].toInt() and 0xFF) shl 8) or
                        (value[3].toInt() and 0xFF)
                }
            }
        }
        val finalKind = kind ?: return null
        val finalSlug = slug?.lowercase()?.takeIf { GameWireConstants.SLUG_REGEX.matches(it) } ?: return null
        val finalAuthor = authorHex ?: return null
        if (finalKind != NostrKind.APP_GAME_SCRIPT) return null
        return GameAddress(finalKind, finalAuthor, finalSlug)
    }

    private fun parsePlayersRange(raw: String?): Pair<Int, Int> {
        if (raw.isNullOrBlank()) return 1 to 2
        val parts = raw.split("-")
        val min = parts.firstOrNull()?.trim()?.toIntOrNull()?.coerceIn(1, 8) ?: 1
        val max = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceIn(min, 8) ?: min
        return min to max
    }

    private fun sanitizeSingleLine(raw: String, maxLen: Int): String =
        raw.filter { it >= ' ' }.take(maxLen).trim()
}
