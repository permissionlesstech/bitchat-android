package com.bitchat.android.games.storage

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.bitchat.android.games.ActiveMatch
import com.bitchat.android.games.GameCapability
import com.bitchat.android.games.GameFairnessModel
import com.bitchat.android.games.GameManifest
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.GameUiScreen
import com.bitchat.android.games.MatchEventRecord
import com.bitchat.android.games.MatchPlayer
import com.bitchat.android.games.MatchStatus
import com.bitchat.android.games.ScriptTrustTier
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Encrypted at-rest persistence for content-hash-pinned third-party game scripts and
 * resumable match move logs. Cleared synchronously during Panic Wipe.
 */
class GameEncryptedStore internal constructor(
    private val prefsProvider: () -> SharedPreferences?
) {
    private val gson = Gson()
    private val lock = Any()

    data class StoredInstalledScript(
        val slug: String,
        val name: String,
        val summary: String,
        val version: String,
        val modes: List<String>,
        val minPlayers: Int,
        val maxPlayers: Int,
        val capabilities: List<String>,
        val fairness: String,
        val iconPack: String,
        val authorPubkeyHex: String,
        val sha256Hex: String,
        val createdAtSec: Long,
        val scriptSource: String,
        val rawNostrEventJson: String?,
        val installedAtMs: Long,
        val trustTier: String
    ) {
        fun toPackage(): GamePackage? {
            val parsedModes = modes.mapNotNull { GameMode.fromWireId(it) }.ifEmpty { return null }
            val parsedCaps = capabilities.mapNotNull { GameCapability.fromWireId(it) }.toSet()
            val parsedFairness = GameFairnessModel.fromWireId(fairness) ?: GameFairnessModel.DETERMINISTIC
            return GamePackage(
                manifest = GameManifest(
                    slug = slug,
                    name = name,
                    summary = summary,
                    version = version,
                    modes = parsedModes,
                    minPlayers = minPlayers,
                    maxPlayers = maxPlayers,
                    capabilities = parsedCaps,
                    fairness = parsedFairness,
                    iconPack = iconPack,
                    authorPubkeyHex = authorPubkeyHex,
                    sha256Hex = sha256Hex,
                    createdAtSec = createdAtSec
                ),
                scriptSource = scriptSource,
                rawNostrEventJson = rawNostrEventJson,
                isBuiltIn = false
            )
        }

        fun parsedTrustTier(): ScriptTrustTier =
            runCatching { ScriptTrustTier.valueOf(trustTier) }.getOrDefault(ScriptTrustTier.UNKNOWN)

        companion object {
            fun from(pkg: GamePackage, installedAtMs: Long, tier: ScriptTrustTier): StoredInstalledScript =
                StoredInstalledScript(
                    slug = pkg.manifest.slug,
                    name = pkg.manifest.name,
                    summary = pkg.manifest.summary,
                    version = pkg.manifest.version,
                    modes = pkg.manifest.modes.map { it.wireId },
                    minPlayers = pkg.manifest.minPlayers,
                    maxPlayers = pkg.manifest.maxPlayers,
                    capabilities = pkg.manifest.capabilities.map { it.wireId },
                    fairness = pkg.manifest.fairness.wireId,
                    iconPack = pkg.manifest.iconPack,
                    authorPubkeyHex = pkg.manifest.authorPubkeyHex,
                    sha256Hex = pkg.manifest.sha256Hex,
                    createdAtSec = pkg.manifest.createdAtSec,
                    scriptSource = pkg.scriptSource,
                    rawNostrEventJson = pkg.rawNostrEventJson,
                    installedAtMs = installedAtMs,
                    trustTier = tier.name
                )
        }
    }

    data class StoredMatch(
        val matchIdHex: String,
        val gameSlug: String,
        val gameName: String,
        val scriptSha256Hex: String,
        val mode: String,
        val fairness: String,
        val status: String,
        val players: List<MatchPlayer>,
        val localPlayerToken: String,
        val seedHex: String,
        val roomKeyHex: String?,
        val events: List<MatchEventRecord>,
        val stateJson: String,
        val updatedAtMs: Long
    ) {
        fun toActiveMatch(): ActiveMatch? {
            val m = GameMode.fromWireId(mode) ?: return null
            val f = GameFairnessModel.fromWireId(fairness) ?: GameFairnessModel.DETERMINISTIC
            val st = runCatching { MatchStatus.valueOf(status) }.getOrDefault(MatchStatus.PAUSED_RECONNECTING)
            return ActiveMatch(
                matchIdHex = matchIdHex,
                gameSlug = gameSlug,
                gameName = gameName,
                scriptSha256Hex = scriptSha256Hex,
                mode = m,
                fairness = f,
                status = if (m.isMpm && st == MatchStatus.LIVE) MatchStatus.PAUSED_RECONNECTING else st,
                players = players,
                localPlayerToken = localPlayerToken,
                seedHex = seedHex,
                roomKeyHex = roomKeyHex,
                events = events,
                stateJson = stateJson,
                uiScreen = GameUiScreen.empty(gameName),
                updatedAtMs = updatedAtMs
            )
        }

        companion object {
            fun from(match: ActiveMatch): StoredMatch = StoredMatch(
                matchIdHex = match.matchIdHex,
                gameSlug = match.gameSlug,
                gameName = match.gameName,
                scriptSha256Hex = match.scriptSha256Hex,
                mode = match.mode.wireId,
                fairness = match.fairness.wireId,
                status = match.status.name,
                players = match.players,
                localPlayerToken = match.localPlayerToken,
                seedHex = match.seedHex,
                roomKeyHex = match.roomKeyHex,
                events = match.events,
                stateJson = match.stateJson,
                updatedAtMs = match.updatedAtMs
            )
        }
    }

    fun loadInstalledScripts(): List<StoredInstalledScript> = synchronized(lock) {
        val raw = prefsProvider()?.getString(KEY_SCRIPTS, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<StoredInstalledScript>>() {}.type
            gson.fromJson<List<StoredInstalledScript>>(raw, type).orEmpty()
        }.getOrDefault(emptyList())
    }

    fun saveInstalledScripts(scripts: List<StoredInstalledScript>) = synchronized(lock) {
        runCatching {
            prefsProvider()?.edit()?.putString(KEY_SCRIPTS, gson.toJson(scripts))?.apply()
        }
    }

    fun loadMatches(nowMs: Long = System.currentTimeMillis()): List<ActiveMatch> = synchronized(lock) {
        val raw = prefsProvider()?.getString(KEY_MATCHES, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<StoredMatch>>() {}.type
            gson.fromJson<List<StoredMatch>>(raw, type).orEmpty()
                .filter { nowMs - it.updatedAtMs <= MATCH_EXPIRY_MS }
                .take(MAX_STORED_MATCHES)
                .mapNotNull { it.toActiveMatch() }
        }.getOrDefault(emptyList())
    }

    fun saveMatches(matches: List<ActiveMatch>) = synchronized(lock) {
        val trimmed = matches
            .sortedByDescending { it.updatedAtMs }
            .take(MAX_STORED_MATCHES)
            .map { StoredMatch.from(it) }
        runCatching {
            prefsProvider()?.edit()?.putString(KEY_MATCHES, gson.toJson(trimmed))?.apply()
        }
    }

    fun wipe(): Boolean = synchronized(lock) {
        runCatching {
            prefsProvider()?.edit()?.clear()?.commit() ?: true
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "GameEncryptedStore"
        private const val PREFS_NAME = "bitchat_mesh_games_encrypted"
        private const val KEY_SCRIPTS = "installed_scripts_v1"
        private const val KEY_MATCHES = "active_matches_v1"
        private const val MAX_STORED_MATCHES = 16
        const val MATCH_EXPIRY_MS = 24 * 60 * 60 * 1000L

        fun open(context: Context): GameEncryptedStore {
            val appCtx = context.applicationContext
            var cached: SharedPreferences? = null
            return GameEncryptedStore {
                cached ?: synchronized(GameEncryptedStore::class.java) {
                    cached ?: createEncryptedPrefs(appCtx).also { cached = it }
                }
            }
        }

        @Suppress("DEPRECATION")
        private fun createEncryptedPrefs(context: Context): SharedPreferences? {
            return runCatching {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }.onFailure {
                Log.w(TAG, "EncryptedSharedPreferences unavailable (${it.javaClass.simpleName}); falling back to memory-only store")
            }.getOrNull()
        }
    }
}
