package com.bitchat.android.games

import android.content.Context
import android.util.Log
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.games.GameHashUtil.toHexLower
import com.bitchat.android.games.audio.GameSoundEngine
import com.bitchat.android.games.builtin.BuiltInGames
import com.bitchat.android.games.engine.GameScriptRuntime
import com.bitchat.android.games.engine.SandboxedJsEngine
import com.bitchat.android.games.nostr.GameNostrParser
import com.bitchat.android.games.nostr.GameNostrRepository
import com.bitchat.android.games.security.GameTrustEvaluator
import com.bitchat.android.games.storage.GameEncryptedStore
import com.bitchat.android.mesh.MeshGamesTraffic
import com.bitchat.android.mesh.MeshGamesTrafficHandler
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.service.MeshServiceHolder
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide Mesh Games v1 runtime (mirroring `GroupRuntime` and `BridgeRuntime`).
 *
 * Owns:
 * - Installed content-hash-pinned games (built-in + verified Nostr scripts)
 * - Hybrid BLE advertisement (anonymous `MPM_GAMES` bit + opt-in auto-expiring Open-to-Play beacon + on-demand queries)
 * - Rate-limited challenge lifecycle & offline BLE "Share & Play" script beaming
 * - Deterministic JS match execution, Commit-Reveal RNG, encrypted room frames, quantized proximity, and reconnect log-hash resync
 * - Encrypted persistence and fail-closed Panic Wipe
 */
class MeshGamesRuntime internal constructor(
    private val store: GameEncryptedStore,
    private val nostrRepository: GameNostrRepository,
    private val runtime: GameScriptRuntime = SandboxedJsEngine(),
    private val soundEngine: GameSoundEngine = GameSoundEngine(playbackEnabled = false),
    private val meshProvider: () -> MeshService? = { MeshServiceHolder.unifiedMeshService },
    private val isPeerBlockedProvider: (String) -> Boolean = { false },
    private val isPeerTrustedProvider: (String) -> Boolean = { peerID ->
        runCatching {
            val fp = MeshServiceHolder.unifiedMeshService?.getPeerInfo(peerID)?.noisePublicKey
            if (fp != null) FavoritesPersistenceService.shared.getFavoriteStatus(fp)?.isFavorite == true
            else false
        }.getOrDefault(false)
    },
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : MeshGamesTrafficHandler {

    companion object {
        private const val TAG = "MeshGamesRuntime"
        private const val BEACON_INTERVAL_MS = 20_000L
        private const val MAX_BEACON_DURATION_MIN = 120
        private const val STRANGER_CHALLENGE_WINDOW_MS = 60_000L
        private const val MAX_STRANGER_CHALLENGES_PER_MIN = 3
        private const val MAX_PENDING_STRANGER_CHALLENGES = 10
        private const val ZERO_HASH_HEX = "0000000000000000000000000000000000000000000000000000000000000000"

        @Volatile
        private var instance: MeshGamesRuntime? = null

        fun tryGetInstance(): MeshGamesRuntime? = instance

        fun getInstance(context: Context): MeshGamesRuntime = instance ?: synchronized(this) {
            instance ?: MeshGamesRuntime(
                store = GameEncryptedStore.open(context.applicationContext),
                nostrRepository = GameNostrRepository(context.applicationContext),
                soundEngine = GameSoundEngine(playbackEnabled = true)
            ).also { instance = it }
        }
    }

    private val gson = Gson()
    private val rng = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var started = false

    @Volatile
    private var suspendedForPanic = false

    @Volatile
    private var gamesScreenOpen = false

    private var beaconJob: Job? = null

    private val installedBySlug = ConcurrentHashMap<String, InstalledGame>()
    private val installedBySha = ConcurrentHashMap<String, InstalledGame>()
    private val matchesById = ConcurrentHashMap<String, ActiveMatch>()
    private val challengesByMatchId = ConcurrentHashMap<String, PendingChallenge>()
    private val nearbyPeersById = ConcurrentHashMap<String, NearbyGamePeer>()
    private val pendingOutboundSignals = ConcurrentHashMap<String, MutableList<ByteArray>>()
    private val strangerChallengeTimestamps = ConcurrentHashMap<String, MutableList<Long>>()
    private val pendingCommitNonces = ConcurrentHashMap<String, ByteArray>()
    private val peerProximitySamples = ConcurrentHashMap<String, ProximityObservation>()
    private val outboundBeams = ConcurrentHashMap<String, OutboundBeam>()
    private val inboundBeamBuffers = ConcurrentHashMap<String, InboundBeamBuffer>()

    private data class ProximityObservation(
        val hopCount: Int?,
        val observedAtMs: Long
    )

    private data class OutboundBeam(
        val beamIdHex: String,
        val toPeerID: String,
        val rawEventBytes: ByteArray
    )

    private data class InboundBeamBuffer(
        val info: IncomingScriptBeam,
        val chunks: MutableMap<Int, ByteArray> = ConcurrentHashMap()
    )

    private val _installedGames = MutableStateFlow<List<InstalledGame>>(emptyList())
    val installedGames: StateFlow<List<InstalledGame>> = _installedGames.asStateFlow()

    private val _activeMatches = MutableStateFlow<List<ActiveMatch>>(emptyList())
    val activeMatches: StateFlow<List<ActiveMatch>> = _activeMatches.asStateFlow()

    private val _pendingChallenges = MutableStateFlow<List<PendingChallenge>>(emptyList())
    val pendingChallenges: StateFlow<List<PendingChallenge>> = _pendingChallenges.asStateFlow()

    private val _nearbyPeers = MutableStateFlow<List<NearbyGamePeer>>(emptyList())
    val nearbyPeers: StateFlow<List<NearbyGamePeer>> = _nearbyPeers.asStateFlow()

    private val _beaconState = MutableStateFlow(BeaconState())
    val beaconState: StateFlow<BeaconState> = _beaconState.asStateFlow()

    private val _incomingBeams = MutableStateFlow<List<IncomingScriptBeam>>(emptyList())
    val incomingBeams: StateFlow<List<IncomingScriptBeam>> = _incomingBeams.asStateFlow()

    val discoveredGames: StateFlow<List<DiscoveredGame>> = nostrRepository.discovered
    val isDiscoverLoading: StateFlow<Boolean> = nostrRepository.isLoading
    val discoverError: StateFlow<String?> = nostrRepository.lastError
    val soundEnabled: StateFlow<Boolean> = soundEngine.soundEnabled

    fun toggleSound() = soundEngine.toggleSound()

    fun start() {
        if (started || suspendedForPanic) return
        started = true
        loadBuiltInAndPersistedGames()
        loadPersistedMatches()
        MeshGamesTraffic.handler = this
    }

    private fun loadBuiltInAndPersistedGames() {
        installedBySlug.clear()
        installedBySha.clear()
        for (pkg in BuiltInGames.all) {
            val installed = InstalledGame(
                pkg = pkg,
                installedAtMs = 0L,
                trustTier = ScriptTrustTier.BUILT_IN,
                advertisedInBeacon = false
            )
            installedBySlug[pkg.manifest.slug] = installed
            installedBySha[pkg.manifest.sha256Hex] = installed
        }
        for (stored in store.loadInstalledScripts()) {
            val pkg = stored.toPackage() ?: continue
            val installed = InstalledGame(
                pkg = pkg,
                installedAtMs = stored.installedAtMs,
                trustTier = stored.parsedTrustTier(),
                advertisedInBeacon = false
            )
            installedBySlug[pkg.manifest.slug] = installed
            installedBySha[pkg.manifest.sha256Hex] = installed
        }
        publishInstalled()
    }

    private fun loadPersistedMatches() {
        matchesById.clear()
        val loaded = store.loadMatches(clockMs())
        for (m in loaded) {
            val script = installedBySha[m.scriptSha256Hex] ?: installedBySlug[m.gameSlug]
            val rendered = if (script != null) {
                renderMatch(m, script.pkg)
            } else m
            matchesById[rendered.matchIdHex] = rendered
        }
        publishMatches()
    }

    // =============================================================================================
    // Trust, Installation, Content-Hash Pinning & Nostr Discovery
    // =============================================================================================

    fun evaluateTrust(pkg: GamePackage): ScriptTrustAssessment =
        nostrRepository.trustEvaluator(isPeerBlockedProvider)
            .evaluate(pkg.manifest, isBuiltIn = pkg.isBuiltIn)

    /**
     * Installs or updates a content-hash-pinned third-party Nostr game script.
     *
     * Security gate:
     * - Refuses [ScriptTrustTier.BLOCKED_OR_REVOKED] unconditionally.
     * - Refuses [ScriptTrustTier.UNKNOWN] unless [userAcknowledgedRisks] is explicitly `true`.
     * - Re-validates syntax & SHA-256 content integrity before pinning.
     */
    fun installGame(pkg: GamePackage, userAcknowledgedRisks: Boolean): Result<InstalledGame> = runCatching {
        if (suspendedForPanic) error("Unavailable during wipe")
        val actualSha = GameHashUtil.sha256Hex(pkg.scriptSource)
        require(actualSha == pkg.manifest.sha256Hex.lowercase()) { "Script SHA-256 mismatch" }
        runtime.validateSyntax(pkg.scriptSource).getOrThrow()

        val assessment = evaluateTrust(pkg)
        require(!assessment.isBlocked) { "Refused: script author is blocked or hash is revoked" }
        if (assessment.requiresHighFrictionWarning) {
            require(userAcknowledgedRisks) { "Explicit user risk confirmation required for unverified script" }
        }

        val installed = InstalledGame(
            pkg = pkg,
            installedAtMs = clockMs(),
            trustTier = assessment.tier,
            advertisedInBeacon = false
        )
        installedBySlug[pkg.manifest.slug] = installed
        installedBySha[pkg.manifest.sha256Hex] = installed
        persistInstalledScripts()
        publishInstalled()

        // Refresh pending challenges that were waiting on this exact script
        challengesByMatchId.values.forEach { ch ->
            if (ch.scriptSha256Hex == pkg.manifest.sha256Hex) {
                challengesByMatchId[ch.matchIdHex] = ch.copy(missingScript = false, versionMismatch = false)
            }
        }
        publishChallenges()
        installed
    }

    fun uninstallGame(slug: String): Boolean {
        val current = installedBySlug[slug] ?: return false
        if (current.pkg.isBuiltIn) return false
        installedBySlug.remove(slug)
        installedBySha.remove(current.pkg.manifest.sha256Hex)
        persistInstalledScripts()
        publishInstalled()
        return true
    }

    fun startNostrDiscovery() {
        if (suspendedForPanic) return
        nostrRepository.startDiscovery(isPeerBlockedProvider)
    }

    fun stopNostrDiscovery() {
        nostrRepository.stopDiscovery()
    }

    fun fetchGameByNaddr(naddr: String): Result<GameNostrParser.GameAddress> =
        nostrRepository.fetchByNaddr(naddr, isPeerBlockedProvider)

    fun importRawGameEventJson(rawJson: String): Result<DiscoveredGame> =
        nostrRepository.importRawEventJson(rawJson, isPeerBlockedProvider)

    fun onGamesScreenVisibilityChanged(isOpen: Boolean) {
        gamesScreenOpen = isOpen
        val current = _beaconState.value
        if (!isOpen && current.isActive && current.onlyWhileInGames) {
            stopOpenToPlayBeacon()
        }
        if (isOpen) {
            queryAllMpmPeers()
        }
    }

    // =============================================================================================
    // Hybrid BLE Advertisement ("Open to Play" Opt-In Beacon + On-Demand Queries)
    // =============================================================================================

    fun startOpenToPlayBeacon(
        slugs: Set<String>,
        durationMinutes: Int = 30,
        onlyWhileInGames: Boolean = false
    ) {
        if (suspendedForPanic) return
        val validMpmSlugs = slugs.filter { slug ->
            installedBySlug[slug]?.pkg?.manifest?.isMpm == true
        }.take(GameWireConstants.MAX_BEACON_ENTRIES).toSet()
        if (validMpmSlugs.isEmpty()) {
            stopOpenToPlayBeacon()
            return
        }
        val clampedMin = durationMinutes.coerceIn(5, MAX_BEACON_DURATION_MIN)
        val expiresAt = clockMs() + clampedMin * 60_000L
        _beaconState.value = BeaconState(
            isActive = true,
            advertisedSlugs = validMpmSlugs,
            expiresAtMs = expiresAt,
            durationMinutes = clampedMin,
            onlyWhileInGames = onlyWhileInGames
        )
        installedBySlug.forEach { (slug, item) ->
            installedBySlug[slug] = item.copy(advertisedInBeacon = slug in validMpmSlugs)
        }
        publishInstalled()

        beaconJob?.cancel()
        beaconJob = scope.launch {
            while (isActive && !suspendedForPanic) {
                val st = _beaconState.value
                if (!st.isActive || clockMs() >= st.expiresAtMs || (st.onlyWhileInGames && !gamesScreenOpen)) {
                    stopOpenToPlayBeacon()
                    break
                }
                broadcastBeaconOnce(st)
                delay(BEACON_INTERVAL_MS)
            }
        }
    }

    fun stopOpenToPlayBeacon() {
        beaconJob?.cancel()
        beaconJob = null
        _beaconState.value = _beaconState.value.copy(isActive = false, expiresAtMs = 0L)
        installedBySlug.forEach { (slug, item) ->
            if (item.advertisedInBeacon) installedBySlug[slug] = item.copy(advertisedInBeacon = false)
        }
        publishInstalled()
    }

    private fun broadcastBeaconOnce(state: BeaconState) {
        val entries = state.advertisedSlugs.mapNotNull { slug ->
            val pkg = installedBySlug[slug]?.pkg ?: return@mapNotNull null
            val prefix = GameHashUtil.hexToBytesOrNull(pkg.manifest.sha256Hex.take(16)) ?: return@mapNotNull null
            GameCatalogWireEntry(slug = slug, sha256Prefix = prefix, openToPlay = true)
        }
        if (entries.isEmpty()) return
        val encoded = GameBroadcastPacket.OpenToPlayBeacon(entries, state.expiresAtMs).encode() ?: return
        meshProvider()?.sendGameBroadcast(encoded)
    }

    fun queryPeerCatalog(peerID: String) {
        if (suspendedForPanic || isPeerBlockedProvider(peerID)) return
        val pkt = GameSignalPacket(subtype = GameSignalPacket.Subtype.CATALOG_QUERY).encode() ?: return
        sendOrQueueSignal(peerID, pkt)
    }

    fun queryAllMpmPeers() {
        nearbyPeersById.values
            .filter { it.supportsMpmGames && it.isConnected }
            .forEach { queryPeerCatalog(it.peerID) }
    }

    // =============================================================================================
    // Local & MPM Match Creation, Challenge Flow & Offline BLE Script Beaming
    // =============================================================================================

    fun startLocalMatch(slug: String, mode: GameMode): Result<ActiveMatch> = runCatching {
        if (suspendedForPanic) error("Unavailable")
        val installed = installedBySlug[slug] ?: error("Game '$slug' is not installed")
        require(mode in installed.pkg.manifest.modes) { "Mode ${mode.wireId} not supported by $slug" }
        require(!mode.isMpm) { "Use challengePeer / challengeRoom for MPM modes" }

        val matchIdHex = randomBytes(GameWireConstants.MATCH_ID_BYTES).toHexLower()
        val seedHex = randomBytes(32).toHexLower()
        val players = when (mode) {
            GameMode.SOLO -> buildList {
                add(MatchPlayer("p1", null, "You", isLocal = true))
                if (installed.pkg.manifest.maxPlayers >= 2) {
                    add(MatchPlayer("p2", null, "Bot", isLocal = false, isBot = true))
                }
            }
            else -> listOf(
                MatchPlayer("p1", null, "Player 1", isLocal = true),
                MatchPlayer("p2", null, "Player 2", isLocal = true)
            )
        }
        val initialCtx = buildContextJson(
            mode = mode,
            localToken = "p1",
            players = players,
            capabilities = installed.pkg.manifest.capabilities
        )
        val initialState = runtime.init(installed.pkg.scriptSource, initialCtx, seedHex).getOrThrow()
        val base = ActiveMatch(
            matchIdHex = matchIdHex,
            gameSlug = slug,
            gameName = installed.pkg.manifest.name,
            scriptSha256Hex = installed.pkg.manifest.sha256Hex,
            mode = mode,
            fairness = installed.pkg.manifest.fairness,
            status = MatchStatus.LOCAL,
            players = players,
            localPlayerToken = "p1",
            seedHex = seedHex,
            stateJson = initialState,
            updatedAtMs = clockMs()
        )
        val rendered = renderMatch(base, installed.pkg)
        matchesById[matchIdHex] = rendered
        persistMatches()
        publishMatches()
        rendered
    }

    fun challengePeer(
        peerID: String,
        peerNickname: String,
        slug: String,
        preferredMode: GameMode? = null
    ): Result<ActiveMatch> = challengeRoom(
        opponents = listOf(peerID to peerNickname),
        slug = slug,
        preferredMode = preferredMode
    )

    fun challengeRoom(
        opponents: List<Pair<String, String>>,
        slug: String,
        preferredMode: GameMode? = null
    ): Result<ActiveMatch> = runCatching {
        if (suspendedForPanic) error("Unavailable")
        require(opponents.isNotEmpty()) { "At least one nearby opponent is required" }
        val installed = installedBySlug[slug] ?: error("Game '$slug' is not installed")
        val manifest = installed.pkg.manifest
        require(manifest.isMpm) { "${manifest.name} is not MPM-playable over Bluetooth mesh" }

        val mode = preferredMode?.takeIf { it in manifest.modes && it.isMpm }
            ?: manifest.modes.first { it.isMpm }

        val matchIdBytes = randomBytes(GameWireConstants.MATCH_ID_BYTES)
        val matchIdHex = matchIdBytes.toHexLower()
        val shaBytes = GameHashUtil.hexToBytesOrNull(manifest.sha256Hex) ?: error("Invalid SHA-256")
        val localNonce = randomBytes(32)
        val commitment = GameHashUtil.sha256(localNonce)
        pendingCommitNonces[matchIdHex] = localNonce
        val roomKeyBytes = if (mode != GameMode.MPM_1V1) randomBytes(GameWireConstants.ROOM_KEY_BYTES) else null

        val myPeerID = meshProvider()?.myPeerID ?: "0000000000000000"
        val players = mutableListOf(
            MatchPlayer(token = "p1", peerID = myPeerID, displayName = "You", isLocal = true)
        )
        val rosterWire = mutableListOf(
            GameRosterWireEntry("p1", MeshPacketUtils.hexStringToByteArray(myPeerID))
        )
        opponents.take(manifest.maxPlayers - 1).forEachIndexed { idx, (pid, nick) ->
            val token = "p${idx + 2}"
            players += MatchPlayer(token = token, peerID = pid, displayName = nick.ifBlank { pid.take(8) }, isLocal = false)
            rosterWire += GameRosterWireEntry(token, MeshPacketUtils.hexStringToByteArray(pid))
        }

        val initialSeed = commitment.toHexLower()
        val ctxJson = buildContextJson(mode, "p1", players, manifest.capabilities)
        val initialState = runtime.init(installed.pkg.scriptSource, ctxJson, initialSeed).getOrThrow()

        val match = renderMatch(
            ActiveMatch(
                matchIdHex = matchIdHex,
                gameSlug = slug,
                gameName = manifest.name,
                scriptSha256Hex = manifest.sha256Hex,
                mode = mode,
                fairness = manifest.fairness,
                status = MatchStatus.WAITING_ACCEPT,
                players = players,
                localPlayerToken = "p1",
                seedHex = initialSeed,
                roomKeyHex = roomKeyBytes?.toHexLower(),
                stateJson = initialState,
                updatedAtMs = clockMs()
            ),
            installed.pkg
        )
        matchesById[matchIdHex] = match
        persistMatches()
        publishMatches()

        val offer = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CHALLENGE_OFFER,
            matchId = matchIdBytes,
            gameSlug = slug,
            scriptSha256 = shaBytes,
            mode = mode.wireId,
            commitment = commitment,
            roomKey = roomKeyBytes,
            reasonOrVersion = manifest.version,
            roster = rosterWire
        ).encode() ?: error("Failed to encode challenge offer")

        opponents.forEach { (pid, _) -> sendOrQueueSignal(pid, offer) }
        match
    }

    fun acceptChallenge(matchIdHex: String): Result<ActiveMatch> = runCatching {
        val ch = challengesByMatchId[matchIdHex] ?: error("Challenge expired or not found")
        val installed = installedBySha[ch.scriptSha256Hex]
            ?: error(if (ch.versionMismatch) "Game version mismatch — sync or update first" else "Game not installed")

        val matchIdBytes = GameHashUtil.hexToBytesOrNull(matchIdHex) ?: error("Invalid match ID")
        val shaBytes = GameHashUtil.hexToBytesOrNull(ch.scriptSha256Hex) ?: error("Invalid script hash")
        val localNonce = randomBytes(32)
        val localCommit = GameHashUtil.sha256(localNonce)
        pendingCommitNonces[matchIdHex] = localNonce

        val myPeerID = meshProvider()?.myPeerID ?: "0000000000000000"
        val players = if (ch.roster.isNotEmpty()) {
            ch.roster.map { entry ->
                val pid = entry.peerIdBytes.toHexLower()
                val isMe = pid.equals(myPeerID, ignoreCase = true)
                val nick = if (isMe) "You" else (nearbyPeersById[pid]?.nickname ?: if (pid == ch.fromPeerID) ch.fromNickname else pid.take(8))
                MatchPlayer(token = entry.playerToken, peerID = pid, displayName = nick, isLocal = isMe)
            }
        } else {
            listOf(
                MatchPlayer("p1", ch.fromPeerID, ch.fromNickname, isLocal = false),
                MatchPlayer("p2", myPeerID, "You", isLocal = true)
            )
        }
        val myToken = players.firstOrNull { it.isLocal }?.token ?: "p2"
        val seedHex = ch.commitmentHex ?: localCommit.toHexLower()
        val ctxJson = buildContextJson(ch.mode, myToken, players, installed.pkg.manifest.capabilities)
        val initialState = runtime.init(installed.pkg.scriptSource, ctxJson, seedHex).getOrThrow()

        val active = renderMatch(
            ActiveMatch(
                matchIdHex = matchIdHex,
                gameSlug = ch.gameSlug,
                gameName = installed.pkg.manifest.name,
                scriptSha256Hex = ch.scriptSha256Hex,
                mode = ch.mode,
                fairness = installed.pkg.manifest.fairness,
                status = MatchStatus.LIVE,
                players = players,
                localPlayerToken = myToken,
                seedHex = seedHex,
                roomKeyHex = ch.roomKeyHex,
                stateJson = initialState,
                updatedAtMs = clockMs()
            ),
            installed.pkg
        )
        challengesByMatchId.remove(matchIdHex)
        matchesById[matchIdHex] = active
        persistMatches()
        publishChallenges()
        publishMatches()

        val accept = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CHALLENGE_ACCEPT,
            matchId = matchIdBytes,
            scriptSha256 = shaBytes,
            commitment = localCommit
        ).encode()
        if (accept != null) sendOrQueueSignal(ch.fromPeerID, accept)
        active
    }

    fun declineChallenge(matchIdHex: String, reason: String = "declined") {
        val ch = challengesByMatchId.remove(matchIdHex) ?: return
        publishChallenges()
        val matchIdBytes = GameHashUtil.hexToBytesOrNull(matchIdHex) ?: return
        val pkt = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CHALLENGE_DECLINE,
            matchId = matchIdBytes,
            reasonOrVersion = reason
        ).encode() ?: return
        sendOrQueueSignal(ch.fromPeerID, pkt)
    }

    /** Offers to beam a signed Nostr `kind 31995` game script offline over BLE to a nearby peer. */
    fun offerScriptBeam(peerID: String, slug: String): Result<String> = runCatching {
        val installed = installedBySlug[slug] ?: error("Game not installed")
        val rawEvent = installed.pkg.rawNostrEventJson?.toByteArray(Charsets.UTF_8)
            ?: error("Built-in games are already bundled in BitChat and cannot be beamed")
        require(rawEvent.size <= GameWireConstants.MAX_BEAM_TOTAL_BYTES) { "Script exceeds BLE beam limit" }

        val beamIdBytes = randomBytes(GameWireConstants.MATCH_ID_BYTES)
        val beamIdHex = beamIdBytes.toHexLower()
        val totalChunks = (rawEvent.size + GameWireConstants.MAX_BEAM_CHUNK_BYTES - 1) /
            GameWireConstants.MAX_BEAM_CHUNK_BYTES
        val shaBytes = GameHashUtil.hexToBytesOrNull(installed.pkg.manifest.sha256Hex) ?: error("Invalid SHA")
        val authorBytes = GameHashUtil.hexToBytesOrNull(installed.pkg.manifest.authorPubkeyHex) ?: error("Invalid author")

        outboundBeams[beamIdHex] = OutboundBeam(beamIdHex, peerID, rawEvent)
        val offer = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.SCRIPT_BEAM_OFFER,
            matchId = beamIdBytes,
            gameSlug = slug,
            scriptSha256 = shaBytes,
            chunkIndex = 0,
            totalChunks = totalChunks,
            totalBytes = rawEvent.size,
            authorPubkey = authorBytes
        ).encode() ?: error("Failed to encode beam offer")
        sendOrQueueSignal(peerID, offer)
        beamIdHex
    }

    fun acceptScriptBeam(beamIdHex: String) {
        val buf = inboundBeamBuffers[beamIdHex] ?: return
        val beamBytes = GameHashUtil.hexToBytesOrNull(beamIdHex) ?: return
        inboundBeamBuffers[beamIdHex] = buf.copy(info = buf.info.copy(accepted = true))
        publishBeams()
        val accept = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.SCRIPT_BEAM_ACCEPT,
            matchId = beamBytes,
            reasonOrVersion = "accepted"
        ).encode() ?: return
        sendOrQueueSignal(buf.info.fromPeerID, accept)
    }

    fun dismissScriptBeam(beamIdHex: String) {
        inboundBeamBuffers.remove(beamIdHex)
        publishBeams()
    }

    // =============================================================================================
    // Deterministic Match Action Execution, Effects & Reconnect Resync
    // =============================================================================================

    fun dispatchAction(matchIdHex: String, actionPayloadJson: String): Result<ActiveMatch> = runCatching {
        val match = matchesById[matchIdHex] ?: error("Match not found")
        val installed = installedBySha[match.scriptSha256Hex] ?: installedBySlug[match.gameSlug]
            ?: error("Game script missing")

        val eventObj = runCatching { JsonParser.parseString(actionPayloadJson).asJsonObject }
            .getOrElse { JsonObject() }
        val isLocalOnly = eventObj.get("localOnly")?.asBoolean == true
        if (!eventObj.has("actor")) {
            eventObj.addProperty("actor", match.localPlayerToken)
        }
        val normalizedJson = gson.toJson(eventObj)

        if (isLocalOnly) {
            val ctxJson = buildContextJson(match.mode, match.localPlayerToken, match.players, installed.pkg.manifest.capabilities)
            val outcome = runtime.reduce(installed.pkg.scriptSource, match.stateJson, normalizedJson, ctxJson, match.seedHex).getOrThrow()
            handleSoundEffects(outcome.effects)
            val updated = renderMatch(match.copy(stateJson = outcome.stateJson, updatedAtMs = clockMs()), installed.pkg)
            matchesById[matchIdHex] = updated
            publishMatches()
            return@runCatching updated
        }

        val seq = match.events.size
        val prevHash = match.events.lastOrNull()?.eventHashHex ?: ZERO_HASH_HEX
        val eventHash = computeEventHash(prevHash, seq, match.localPlayerToken, normalizedJson)
        val record = MatchEventRecord(
            seq = seq,
            actorToken = match.localPlayerToken,
            prevHashHex = prevHash,
            eventHashHex = eventHash,
            eventJson = normalizedJson,
            timestampMs = clockMs()
        )
        val (updated, effects) = applyValidatedEvent(match, installed.pkg, record).getOrThrow()
        matchesById[matchIdHex] = updated
        persistMatches()
        publishMatches()
        handleSoundEffects(effects)

        if (match.mode.isMpm) {
            transmitMatchEvent(updated, record)
            handleEffects(updated, effects)
        }
        updated
    }

    fun leaveOrDeleteMatch(matchIdHex: String) {
        val match = matchesById.remove(matchIdHex) ?: return
        persistMatches()
        publishMatches()
        if (match.mode.isMpm) {
            val matchIdBytes = GameHashUtil.hexToBytesOrNull(matchIdHex) ?: return
            val cancel = GameSignalPacket(
                subtype = GameSignalPacket.Subtype.CHALLENGE_CANCEL,
                matchId = matchIdBytes
            ).encode() ?: return
            match.players.filter { !it.isLocal && it.peerID != null }.forEach { p ->
                sendOrQueueSignal(p.peerID!!, cancel)
            }
        }
    }

    private fun applyValidatedEvent(
        match: ActiveMatch,
        pkg: GamePackage,
        record: MatchEventRecord
    ): Result<Pair<ActiveMatch, List<Map<String, Any?>>>> = runCatching {
        val expectedPrev = match.events.lastOrNull()?.eventHashHex ?: ZERO_HASH_HEX
        require(record.seq == match.events.size && record.prevHashHex == expectedPrev) {
            "Out-of-order or forked deterministic event log"
        }
        val expectedHash = computeEventHash(record.prevHashHex, record.seq, record.actorToken, record.eventJson)
        require(record.eventHashHex == expectedHash) { "Corrupted event hash chain" }

        val ctxJson = buildContextJson(match.mode, match.localPlayerToken, match.players, pkg.manifest.capabilities)
        val eventSeed = GameHashUtil.sha256Hex("${match.seedHex}:${record.seq}")
        val outcome = runtime.reduce(pkg.scriptSource, match.stateJson, record.eventJson, ctxJson, eventSeed).getOrThrow()
        val updated = renderMatch(
            match.copy(
                events = match.events + record,
                stateJson = outcome.stateJson,
                updatedAtMs = clockMs()
            ),
            pkg
        )
        updated to outcome.effects
    }

    private fun transmitMatchEvent(match: ActiveMatch, record: MatchEventRecord) {
        val matchIdBytes = GameHashUtil.hexToBytesOrNull(match.matchIdHex) ?: return
        val prevHashBytes = GameHashUtil.hexToBytesOrNull(record.prevHashHex) ?: return
        val signalBytes = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.GAME_EVENT,
            matchId = matchIdBytes,
            seq = record.seq,
            prevHash = prevHashBytes,
            payloadBytes = record.eventJson.toByteArray(Charsets.UTF_8)
        ).encode() ?: return

        if (match.mode == GameMode.MPM_1V1 || match.roomKeyHex == null) {
            match.players.filter { !it.isLocal && it.peerID != null }.forEach { peer ->
                sendOrQueueSignal(peer.peerID!!, signalBytes)
            }
        } else {
            val roomKey = GameHashUtil.hexToBytesOrNull(match.roomKeyHex) ?: return
            val nonce = randomBytes(GameWireConstants.NONCE_BYTES)
            val cipher = GameWireConstants.encryptRoomFrame(roomKey, matchIdBytes, record.seq, nonce, signalBytes) ?: return
            val frame = GameBroadcastPacket.RoomFrame(matchIdBytes, record.seq, nonce, cipher).encode() ?: return
            meshProvider()?.sendGameBroadcast(frame)
        }
    }

    private fun handleSoundEffects(effects: List<Map<String, Any?>>) {
        for (effect in effects) {
            if (effect["type"] == "sound") {
                val id = effect["id"]?.toString() ?: continue
                val delayMs = (effect["delayMs"] as? Number)?.toLong() ?: 0L
                soundEngine.play(id, delayMs)
            }
        }
    }

    private fun handleEffects(match: ActiveMatch, effects: List<Map<String, Any?>>) {
        val roomKey = match.roomKeyHex?.let { GameHashUtil.hexToBytesOrNull(it) } ?: return
        val matchIdBytes = GameHashUtil.hexToBytesOrNull(match.matchIdHex) ?: return
        for (effect in effects) {
            if (effect["type"] == "proximity_ping") {
                val tokenBytes = GameHashUtil.sha256(
                    "${match.matchIdHex}:${match.localPlayerToken}".toByteArray(Charsets.UTF_8)
                ).copyOf(GameWireConstants.PROXIMITY_TOKEN_BYTES)
                val epochSec = clockMs() / 1000L
                val mac = GameWireConstants.proximityPingMac(roomKey, matchIdBytes, tokenBytes, epochSec) ?: continue
                val ping = GameBroadcastPacket.ProximityPing(matchIdBytes, tokenBytes, epochSec, mac).encode() ?: continue
                meshProvider()?.sendGameBroadcast(ping)
            }
        }
    }

    // =============================================================================================
    // MeshGamesTrafficHandler — Inbound Wire Processing
    // =============================================================================================

    override fun onVerifiedAnnouncement(peerID: String, announcement: IdentityAnnouncement) {
        if (suspendedForPanic || isPeerBlockedProvider(peerID)) return
        val supportsMpm = announcement.capabilities?.contains(PeerCapabilities.MPM_GAMES) == true
        val existing = nearbyPeersById[peerID]
        nearbyPeersById[peerID] = NearbyGamePeer(
            peerID = peerID,
            nickname = announcement.nickname.ifBlank { peerID.take(8) },
            supportsMpmGames = supportsMpm || (existing?.supportsMpmGames == true),
            isTrustedContact = isPeerTrustedProvider(peerID),
            isConnected = true,
            openToPlayGames = existing?.openToPlayGames.orEmpty(),
            beaconExpiresAtMs = existing?.beaconExpiresAtMs ?: 0L
        )
        publishNearbyPeers()
    }

    override fun onPeerReady(peerID: String) {
        if (suspendedForPanic || isPeerBlockedProvider(peerID)) return
        // Flush any queued Noise signals awaiting handshake
        pendingOutboundSignals.remove(peerID)?.forEach { payload ->
            meshProvider()?.sendGameSignal(peerID, payload)
        }
        // Trigger automatic deterministic log-hash resync for any paused/active MPM match with this peer
        matchesById.values
            .filter { it.mode.isMpm && it.players.any { p -> p.peerID == peerID } }
            .forEach { match ->
                val matchIdBytes = GameHashUtil.hexToBytesOrNull(match.matchIdHex) ?: return@forEach
                val tipBytes = GameHashUtil.hexToBytesOrNull(match.events.lastOrNull()?.eventHashHex ?: ZERO_HASH_HEX)
                    ?: return@forEach
                val req = GameSignalPacket(
                    subtype = GameSignalPacket.Subtype.SYNC_REQUEST,
                    matchId = matchIdBytes,
                    seq = match.events.size,
                    prevHash = tipBytes
                ).encode() ?: return@forEach
                if (match.status == MatchStatus.PAUSED_RECONNECTING) {
                    matchesById[match.matchIdHex] = match.copy(status = MatchStatus.SYNCING)
                    publishMatches()
                }
                sendOrQueueSignal(peerID, req)
            }
    }

    fun onPeerDisconnected(peerID: String) {
        nearbyPeersById[peerID]?.let {
            nearbyPeersById[peerID] = it.copy(isConnected = false)
            publishNearbyPeers()
        }
        var changed = false
        matchesById.values.forEach { match ->
            if (match.mode.isMpm && match.status == MatchStatus.LIVE && match.players.any { it.peerID == peerID }) {
                val updatedPlayers = match.players.map { p ->
                    if (p.peerID == peerID) p.copy(isConnected = false) else p
                }
                matchesById[match.matchIdHex] = match.copy(
                    status = MatchStatus.PAUSED_RECONNECTING,
                    players = updatedPlayers,
                    updatedAtMs = clockMs()
                )
                changed = true
            }
        }
        if (changed) {
            persistMatches()
            publishMatches()
        }
    }

    override fun onGameSignal(
        peerID: String,
        remoteStaticKey: ByteArray,
        payload: ByteArray,
        timestampMs: Long
    ) {
        if (suspendedForPanic || isPeerBlockedProvider(peerID)) return
        val pkt = GameSignalPacket.decode(payload) ?: return
        val senderNick = nearbyPeersById[peerID]?.nickname
            ?: meshProvider()?.getPeerInfo(peerID)?.nickname
            ?: peerID.take(8)

        when (pkt.subtype) {
            GameSignalPacket.Subtype.CATALOG_QUERY -> handleCatalogQuery(peerID)
            GameSignalPacket.Subtype.CATALOG_REPLY -> handleCatalogReply(peerID, senderNick, pkt)
            GameSignalPacket.Subtype.CHALLENGE_OFFER -> handleChallengeOffer(peerID, senderNick, pkt)
            GameSignalPacket.Subtype.CHALLENGE_ACCEPT -> handleChallengeAccept(peerID, pkt)
            GameSignalPacket.Subtype.CHALLENGE_DECLINE -> handleChallengeDecline(pkt)
            GameSignalPacket.Subtype.CHALLENGE_CANCEL -> handleChallengeCancel(pkt)
            GameSignalPacket.Subtype.GAME_EVENT -> handleInboundGameEvent(peerID, pkt)
            GameSignalPacket.Subtype.SYNC_REQUEST -> handleSyncRequest(peerID, pkt)
            GameSignalPacket.Subtype.SYNC_RESPONSE -> handleSyncResponse(peerID, pkt)
            GameSignalPacket.Subtype.SCRIPT_BEAM_OFFER -> handleBeamOffer(peerID, senderNick, pkt)
            GameSignalPacket.Subtype.SCRIPT_BEAM_ACCEPT -> handleBeamAccept(peerID, pkt)
            GameSignalPacket.Subtype.SCRIPT_BEAM_CHUNK -> handleBeamChunk(peerID, pkt)
        }
    }

    override fun onGameBroadcast(
        peerID: String,
        payload: ByteArray,
        hopCount: Int,
        timestampMs: Long
    ): Boolean {
        if (suspendedForPanic || isPeerBlockedProvider(peerID)) return false
        val pkt = GameBroadcastPacket.decode(payload) ?: return false
        peerProximitySamples[peerID] = ProximityObservation(hopCount = hopCount, observedAtMs = clockMs())

        when (pkt) {
            is GameBroadcastPacket.OpenToPlayBeacon -> {
                if (pkt.expiresAtMs <= clockMs()) return false
                val existing = nearbyPeersById[peerID]
                val nick = existing?.nickname ?: meshProvider()?.getPeerInfo(peerID)?.nickname ?: peerID.take(8)
                nearbyPeersById[peerID] = NearbyGamePeer(
                    peerID = peerID,
                    nickname = nick,
                    supportsMpmGames = true,
                    isTrustedContact = isPeerTrustedProvider(peerID),
                    isConnected = true,
                    openToPlayGames = pkt.entries.map {
                        OpenGameAd(it.slug, it.sha256Prefix.toHexLower(), it.openToPlay)
                    },
                    beaconExpiresAtMs = pkt.expiresAtMs
                )
                publishNearbyPeers()
                return true
            }
            is GameBroadcastPacket.RoomFrame -> {
                val matchIdHex = pkt.matchId.toHexLower()
                val match = matchesById[matchIdHex] ?: return true // Relay validly framed room packets
                val roomKey = match.roomKeyHex?.let { GameHashUtil.hexToBytesOrNull(it) } ?: return true
                val plain = GameWireConstants.decryptRoomFrame(roomKey, pkt.matchId, pkt.seq, pkt.nonce, pkt.ciphertext)
                    ?: return true
                val inner = GameSignalPacket.decode(plain) ?: return true
                if (inner.subtype == GameSignalPacket.Subtype.GAME_EVENT) {
                    handleInboundGameEvent(peerID, inner)
                }
                return true
            }
            is GameBroadcastPacket.ProximityPing -> {
                val matchIdHex = pkt.matchId.toHexLower()
                val match = matchesById[matchIdHex] ?: return true
                val roomKey = match.roomKeyHex?.let { GameHashUtil.hexToBytesOrNull(it) } ?: return true
                val expectedMac = GameWireConstants.proximityPingMac(roomKey, pkt.matchId, pkt.playerToken, pkt.epochSec)
                if (expectedMac == null || !expectedMac.contentEquals(pkt.mac)) return false
                // Re-render match with updated quantized proximity band for participating peer
                val pkg = installedBySha[match.scriptSha256Hex]?.pkg ?: return true
                matchesById[matchIdHex] = renderMatch(match, pkg)
                publishMatches()
                return true
            }
        }
    }

    private fun handleCatalogQuery(peerID: String) {
        val trusted = isPeerTrustedProvider(peerID)
        val beacon = _beaconState.value
        val shareable = installedBySlug.values.filter { installed ->
            installed.pkg.manifest.isMpm && (
                (beacon.isActive && installed.pkg.manifest.slug in beacon.advertisedSlugs) ||
                    (trusted && installed.pkg.isBuiltIn)
                )
        }.take(GameWireConstants.MAX_CATALOG_ENTRIES)

        val entries = shareable.mapNotNull { item ->
            val prefix = GameHashUtil.hexToBytesOrNull(item.pkg.manifest.sha256Hex.take(16)) ?: return@mapNotNull null
            GameCatalogWireEntry(
                slug = item.pkg.manifest.slug,
                sha256Prefix = prefix,
                openToPlay = beacon.isActive && item.pkg.manifest.slug in beacon.advertisedSlugs
            )
        }
        val reply = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.CATALOG_REPLY,
            catalogEntries = entries
        ).encode() ?: return
        sendOrQueueSignal(peerID, reply)
    }

    private fun handleCatalogReply(peerID: String, nickname: String, pkt: GameSignalPacket) {
        val existing = nearbyPeersById[peerID]
        nearbyPeersById[peerID] = NearbyGamePeer(
            peerID = peerID,
            nickname = existing?.nickname ?: nickname,
            supportsMpmGames = true,
            isTrustedContact = isPeerTrustedProvider(peerID),
            isConnected = true,
            openToPlayGames = pkt.catalogEntries.map {
                OpenGameAd(it.slug, it.sha256Prefix.toHexLower(), it.openToPlay)
            },
            beaconExpiresAtMs = existing?.beaconExpiresAtMs ?: 0L
        )
        publishNearbyPeers()
    }

    private fun handleChallengeOffer(peerID: String, nickname: String, pkt: GameSignalPacket) {
        val matchIdBytes = pkt.matchId ?: return
        val slug = pkt.gameSlug ?: return
        val shaBytes = pkt.scriptSha256 ?: return
        val mode = pkt.mode?.let { GameMode.fromWireId(it) } ?: GameMode.MPM_1V1
        if (!mode.isMpm) return

        val trusted = isPeerTrustedProvider(peerID)
        if (!trusted && !admitStrangerChallenge(peerID)) {
            Log.d(TAG, "Rate-limited challenge from nearby peer ${peerID.take(8)}")
            return
        }

        val matchIdHex = matchIdBytes.toHexLower()
        val shaHex = shaBytes.toHexLower()
        val exactInstalled = installedBySha[shaHex]
        val slugInstalled = installedBySlug[slug]
        val missingScript = exactInstalled == null && slugInstalled == null
        val versionMismatch = exactInstalled == null && slugInstalled != null

        val challenge = PendingChallenge(
            matchIdHex = matchIdHex,
            fromPeerID = peerID,
            fromNickname = nickname,
            gameSlug = slug,
            gameName = exactInstalled?.pkg?.manifest?.name ?: slugInstalled?.pkg?.manifest?.name ?: slug,
            scriptSha256Hex = shaHex,
            mode = mode,
            fairness = exactInstalled?.pkg?.manifest?.fairness ?: GameFairnessModel.DETERMINISTIC,
            isFromTrustedContact = trusted,
            missingScript = missingScript,
            versionMismatch = versionMismatch,
            receivedAtMs = clockMs(),
            roomKeyHex = pkt.roomKey?.toHexLower(),
            commitmentHex = pkt.commitment?.toHexLower(),
            roster = pkt.roster
        )
        challengesByMatchId[matchIdHex] = challenge
        publishChallenges()
    }

    private fun handleChallengeAccept(peerID: String, pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        val match = matchesById[matchIdHex] ?: return
        val shaHex = pkt.scriptSha256?.toHexLower() ?: return
        if (shaHex != match.scriptSha256Hex) return
        val pkg = installedBySha[match.scriptSha256Hex]?.pkg ?: return
        val updated = renderMatch(
            match.copy(
                status = MatchStatus.LIVE,
                players = match.players.map { if (it.peerID == peerID) it.copy(isConnected = true) else it },
                updatedAtMs = clockMs()
            ),
            pkg
        )
        matchesById[matchIdHex] = updated
        persistMatches()
        publishMatches()
    }

    private fun handleChallengeDecline(pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        matchesById.remove(matchIdHex) ?: return
        persistMatches()
        publishMatches()
    }

    private fun handleChallengeCancel(pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        challengesByMatchId.remove(matchIdHex)
        matchesById[matchIdHex]?.let {
            matchesById[matchIdHex] = it.copy(status = MatchStatus.FINISHED, updatedAtMs = clockMs())
        }
        persistMatches()
        publishChallenges()
        publishMatches()
    }

    private fun handleInboundGameEvent(peerID: String, pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        val seq = pkt.seq ?: return
        val prevHashHex = pkt.prevHash?.toHexLower() ?: return
        val eventJson = pkt.payloadBytes?.decodeToString() ?: return
        val match = matchesById[matchIdHex] ?: return
        val pkg = installedBySha[match.scriptSha256Hex]?.pkg ?: return

        val senderPlayer = match.players.firstOrNull { it.peerID == peerID } ?: return
        val eventObj = runCatching { JsonParser.parseString(eventJson).asJsonObject }.getOrNull() ?: return
        // Enforce authenticated actor token matches the authenticated Noise sender
        val claimedActor = eventObj.get("actor")?.asString
        if (claimedActor != null && claimedActor != senderPlayer.token) return

        val eventHash = computeEventHash(prevHashHex, seq, senderPlayer.token, eventJson)
        val record = MatchEventRecord(
            seq = seq,
            actorToken = senderPlayer.token,
            prevHashHex = prevHashHex,
            eventHashHex = eventHash,
            eventJson = eventJson,
            timestampMs = clockMs()
        )
        if (seq > match.events.size) {
            // Missed earlier moves over flaky BLE — request log-hash resync immediately
            val matchIdBytes = GameHashUtil.hexToBytesOrNull(matchIdHex) ?: return
            val tipBytes = GameHashUtil.hexToBytesOrNull(match.events.lastOrNull()?.eventHashHex ?: ZERO_HASH_HEX) ?: return
            GameSignalPacket(
                subtype = GameSignalPacket.Subtype.SYNC_REQUEST,
                matchId = matchIdBytes,
                seq = match.events.size,
                prevHash = tipBytes
            ).encode()?.let { sendOrQueueSignal(peerID, it) }
            return
        }
        if (seq < match.events.size) return // Duplicate already applied

        val applied = applyValidatedEvent(match.copy(status = MatchStatus.LIVE), pkg, record).getOrNull() ?: return
        matchesById[matchIdHex] = applied.first
        persistMatches()
        publishMatches()
        handleSoundEffects(applied.second)
    }

    private fun handleSyncRequest(peerID: String, pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        val remoteCount = pkt.seq ?: return
        val match = matchesById[matchIdHex] ?: return
        if (match.players.none { it.peerID == peerID }) return
        val missing = if (remoteCount < match.events.size) match.events.drop(remoteCount) else emptyList()
        val payloadJson = gson.toJson(missing).toByteArray(Charsets.UTF_8)
        if (payloadJson.size > GameWireConstants.MAX_EVENT_JSON_BYTES) return
        val resp = GameSignalPacket(
            subtype = GameSignalPacket.Subtype.SYNC_RESPONSE,
            matchId = pkt.matchId,
            seq = match.events.size,
            payloadBytes = payloadJson
        ).encode() ?: return
        sendOrQueueSignal(peerID, resp)
    }

    private fun handleSyncResponse(peerID: String, pkt: GameSignalPacket) {
        val matchIdHex = pkt.matchId?.toHexLower() ?: return
        val raw = pkt.payloadBytes?.decodeToString() ?: return
        var match = matchesById[matchIdHex] ?: return
        val pkg = installedBySha[match.scriptSha256Hex]?.pkg ?: return
        val type = object : TypeToken<List<MatchEventRecord>>() {}.type
        val incoming = runCatching { gson.fromJson<List<MatchEventRecord>>(raw, type).orEmpty() }.getOrDefault(emptyList())
        for (record in incoming.sortedBy { it.seq }) {
            if (record.seq == match.events.size) {
                val applied = applyValidatedEvent(match, pkg, record).getOrNull() ?: break
                match = applied.first
            }
        }
        matchesById[matchIdHex] = match.copy(
            status = if (match.status == MatchStatus.FINISHED) MatchStatus.FINISHED else MatchStatus.LIVE,
            players = match.players.map { if (it.peerID == peerID) it.copy(isConnected = true) else it }
        )
        persistMatches()
        publishMatches()
    }

    private fun handleBeamOffer(peerID: String, nickname: String, pkt: GameSignalPacket) {
        val beamIdHex = pkt.matchId?.toHexLower() ?: return
        val slug = pkt.gameSlug ?: return
        val shaHex = pkt.scriptSha256?.toHexLower() ?: return
        val authorHex = pkt.authorPubkey?.toHexLower() ?: return
        val totalChunks = pkt.totalChunks ?: return
        val totalBytes = pkt.totalBytes ?: return
        if (totalChunks !in 1..GameWireConstants.MAX_BEAM_CHUNKS ||
            totalBytes !in 1..GameWireConstants.MAX_BEAM_TOTAL_BYTES
        ) return

        val info = IncomingScriptBeam(
            beamIdHex = beamIdHex,
            fromPeerID = peerID,
            fromNickname = nickname,
            gameSlug = slug,
            scriptSha256Hex = shaHex,
            authorPubkeyHex = authorHex,
            totalBytes = totalBytes,
            totalChunks = totalChunks
        )
        inboundBeamBuffers[beamIdHex] = InboundBeamBuffer(info)
        publishBeams()
    }

    private fun handleBeamAccept(peerID: String, pkt: GameSignalPacket) {
        val beamIdHex = pkt.matchId?.toHexLower() ?: return
        val outbound = outboundBeams.remove(beamIdHex) ?: return
        if (outbound.toPeerID != peerID) return
        val beamBytes = pkt.matchId
        val data = outbound.rawEventBytes
        val chunkSize = GameWireConstants.MAX_BEAM_CHUNK_BYTES
        val totalChunks = (data.size + chunkSize - 1) / chunkSize
        scope.launch {
            for (idx in 0 until totalChunks) {
                if (suspendedForPanic) break
                val start = idx * chunkSize
                val end = minOf(start + chunkSize, data.size)
                val chunkPkt = GameSignalPacket(
                    subtype = GameSignalPacket.Subtype.SCRIPT_BEAM_CHUNK,
                    matchId = beamBytes,
                    chunkIndex = idx,
                    totalChunks = totalChunks,
                    totalBytes = data.size,
                    payloadBytes = data.copyOfRange(start, end)
                ).encode() ?: break
                sendOrQueueSignal(peerID, chunkPkt)
                delay(40L)
            }
        }
    }

    private fun handleBeamChunk(peerID: String, pkt: GameSignalPacket) {
        val beamIdHex = pkt.matchId?.toHexLower() ?: return
        val chunkIdx = pkt.chunkIndex ?: return
        val bytes = pkt.payloadBytes ?: return
        val buf = inboundBeamBuffers[beamIdHex] ?: return
        if (buf.info.fromPeerID != peerID || !buf.info.accepted) return
        if (chunkIdx !in 0 until buf.info.totalChunks) return

        buf.chunks[chunkIdx] = bytes
        val received = buf.chunks.size
        if (received < buf.info.totalChunks) {
            inboundBeamBuffers[beamIdHex] = buf.copy(info = buf.info.copy(receivedChunks = received))
            publishBeams()
            return
        }

        val assembled = ByteArrayOutputStream()
        for (i in 0 until buf.info.totalChunks) {
            val part = buf.chunks[i] ?: return
            assembled.write(part)
        }
        val rawJson = assembled.toByteArray().decodeToString()
        val event = NostrEvent.fromJsonString(rawJson) ?: run {
            inboundBeamBuffers.remove(beamIdHex); publishBeams(); return
        }
        val verifiedPkg = GameNostrParser.parseAndVerifyGameEvent(event, rawJson, runtime).getOrNull()
        if (verifiedPkg == null || verifiedPkg.manifest.sha256Hex != buf.info.scriptSha256Hex) {
            inboundBeamBuffers.remove(beamIdHex)
            publishBeams()
            return
        }
        inboundBeamBuffers[beamIdHex] = buf.copy(
            info = buf.info.copy(receivedChunks = received, completedPackage = verifiedPkg)
        )
        publishBeams()
    }

    // =============================================================================================
    // Helpers, Context Construction & Panic Wipe
    // =============================================================================================

    private fun renderMatch(match: ActiveMatch, pkg: GamePackage): ActiveMatch {
        val ctxJson = buildContextJson(match.mode, match.localPlayerToken, match.players, pkg.manifest.capabilities)
        val screen = runtime.render(pkg.scriptSource, match.stateJson, ctxJson, match.seedHex)
            .getOrElse { GameUiScreen(headerTitle = match.gameName, statusText = "Script error: ${it.message}") }
        return match.copy(uiScreen = screen)
    }

    /**
     * Builds the strict capability-scoped `ctx` JSON passed into the JS sandbox.
     *
     * Privacy invariant: only opaque match player tokens (`p1..p8`), coarse hop integers
     * (`mesh_hops`), and quantized proximity bands (`NEAR/WARM/FAR/UNKNOWN`, `mesh_proximity`)
     * for opted-in match participants are exposed. Raw dBm, MACs, peer IDs, and keys are never included.
     */
    private fun buildContextJson(
        mode: GameMode,
        localToken: String,
        players: List<MatchPlayer>,
        capabilities: Set<GameCapability>
    ): String {
        val root = JsonObject()
        root.addProperty("mode", mode.wireId)
        root.addProperty("localPlayerToken", localToken)

        val playersArr = com.google.gson.JsonArray()
        players.forEach { p ->
            val po = JsonObject()
            po.addProperty("token", p.token)
            po.addProperty("name", p.displayName)
            po.addProperty("isLocal", p.isLocal)
            playersArr.add(po)
        }
        root.add("players", playersArr)

        val meshObj = JsonObject()
        val rssiMap = runCatching { meshProvider()?.getPeerRSSI().orEmpty() }.getOrDefault(emptyMap())
        val now = clockMs()

        if (GameCapability.MESH_HOPS in capabilities) {
            val hopsObj = JsonObject()
            players.filter { !it.isLocal && it.peerID != null }.forEach { p ->
                val obs = peerProximitySamples[p.peerID]
                val hops = obs?.hopCount ?: p.hopCount ?: if (rssiMap.containsKey(p.peerID)) 1 else null
                if (hops != null) hopsObj.addProperty(p.token, hops.coerceIn(0, 7))
            }
            meshObj.add("hops", hopsObj)
        }
        if (GameCapability.MESH_PROXIMITY in capabilities) {
            val proxObj = JsonObject()
            players.filter { !it.isLocal && it.peerID != null }.forEach { p ->
                val obs = peerProximitySamples[p.peerID]
                val rssi = rssiMap[p.peerID]
                val ageMs = if (obs != null) (now - obs.observedAtMs).coerceAtLeast(0L) else if (rssi != null) 0L else 60_000L
                val band = ProximityBand.quantize(rssi, obs?.hopCount, ageMs)
                proxObj.addProperty(p.token, band.wireId)
            }
            meshObj.add("proximity", proxObj)
        }
        root.add("mesh", meshObj)
        return gson.toJson(root)
    }

    private fun admitStrangerChallenge(peerID: String): Boolean {
        val now = clockMs()
        val pendingStrangers = challengesByMatchId.values.count { !it.isFromTrustedContact }
        if (pendingStrangers >= MAX_PENDING_STRANGER_CHALLENGES) return false
        val bucket = strangerChallengeTimestamps.computeIfAbsent(peerID) { mutableListOf() }
        synchronized(bucket) {
            bucket.removeAll { now - it > STRANGER_CHALLENGE_WINDOW_MS }
            if (bucket.size >= MAX_STRANGER_CHALLENGES_PER_MIN) return false
            bucket += now
            return true
        }
    }

    private fun sendOrQueueSignal(peerID: String, payload: ByteArray) {
        val mesh = meshProvider() ?: return
        if (!mesh.sendGameSignal(peerID, payload)) {
            val queue = pendingOutboundSignals.computeIfAbsent(peerID) { mutableListOf() }
            synchronized(queue) {
                if (queue.size < 32) queue += payload
            }
        }
    }

    private fun computeEventHash(prevHashHex: String, seq: Int, actorToken: String, eventJson: String): String =
        GameHashUtil.sha256Hex("$prevHashHex|$seq|$actorToken|$eventJson")

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also { rng.nextBytes(it) }

    private fun persistInstalledScripts() {
        val thirdParty = installedBySlug.values
            .filter { !it.pkg.isBuiltIn }
            .map { GameEncryptedStore.StoredInstalledScript.from(it.pkg, it.installedAtMs, it.trustTier) }
        store.saveInstalledScripts(thirdParty)
    }

    private fun persistMatches() {
        store.saveMatches(matchesById.values.toList())
    }

    private fun publishInstalled() {
        _installedGames.value = installedBySlug.values.sortedWith(
            compareByDescending<InstalledGame> { it.pkg.manifest.isMpm }
                .thenBy { !it.pkg.isBuiltIn }
                .thenBy { it.pkg.manifest.name }
        )
    }

    private fun publishMatches() {
        _activeMatches.value = matchesById.values.sortedByDescending { it.updatedAtMs }
    }

    private fun publishChallenges() {
        _pendingChallenges.value = challengesByMatchId.values.sortedWith(
            compareByDescending<PendingChallenge> { it.isFromTrustedContact }
                .thenByDescending { it.receivedAtMs }
        )
    }

    private fun publishNearbyPeers() {
        val now = clockMs()
        _nearbyPeers.value = nearbyPeersById.values
            .map { p ->
                if (p.beaconExpiresAtMs in 1..now) p.copy(openToPlayGames = emptyList(), beaconExpiresAtMs = 0L) else p
            }
            .sortedWith(
                compareByDescending<NearbyGamePeer> { it.openToPlayGames.isNotEmpty() }
                    .thenByDescending { it.supportsMpmGames }
                    .thenBy { it.nickname }
            )
    }

    private fun publishBeams() {
        _incomingBeams.value = inboundBeamBuffers.values.map { it.info }
    }

    /** Step 1 of fail-closed Panic Wipe: stop admission, beacons, and discovery immediately. */
    fun suspendForPanic() {
        suspendedForPanic = true
        MeshGamesTraffic.handler = null
        stopOpenToPlayBeacon()
        nostrRepository.clearForPanic()
    }

    /** Step 2 of fail-closed Panic Wipe: erase all encrypted scripts, match logs, and memory state. */
    fun wipe() {
        suspendForPanic()
        installedBySlug.clear()
        installedBySha.clear()
        matchesById.clear()
        challengesByMatchId.clear()
        nearbyPeersById.clear()
        pendingOutboundSignals.clear()
        strangerChallengeTimestamps.clear()
        pendingCommitNonces.clear()
        peerProximitySamples.clear()
        outboundBeams.clear()
        inboundBeamBuffers.clear()
        store.wipe()
        soundEngine.resetForPanic()
        _installedGames.value = emptyList()
        _activeMatches.value = emptyList()
        _pendingChallenges.value = emptyList()
        _nearbyPeers.value = emptyList()
        _incomingBeams.value = emptyList()
        _beaconState.value = BeaconState()
    }
}
