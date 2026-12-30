package com.bitchat.android.chess

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class ChessMatchStatus {
    AWAITING_ACCEPT,
    INCOMING_INVITE,
    ACTIVE,
    FINISHED,
    DECLINED
}

data class ChessMatchSession(
    val id: String,
    val peerKey: String,
    val opponentName: String,
    val opponentRating: Int,
    val localColor: ChessColor,
    val timeControl: ChessTimeControl,
    val isComputerGame: Boolean,
    val aiDifficulty: ChessAIDifficulty?,
    val status: ChessMatchStatus,
    val state: ChessGameState,
    val whiteRemainingMs: Int,
    val blackRemainingMs: Int,
    val lastClockTickMs: Long?,
    val incomingDrawOfferPly: Int? = null,
    val outgoingDrawOfferPly: Int? = null,
    val outstandingOutgoingDrawOfferPlys: List<Int> = emptyList(),
    val ratingApplied: Boolean = false,
    val localRatingUpdate: FideRatingUpdate? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val isLocalTurn: Boolean
        get() = status == ChessMatchStatus.ACTIVE && !state.outcome.isFinished && state.activeColor == localColor
}

data class ChessHistoricalPacket(
    val raw: String,
    val messageID: String,
    val peerKey: String,
    val senderName: String,
    val isLocal: Boolean,
    val timestampMs: Long,
    val arrivalSequence: Long = 0L,
    val receivedAtMs: Long = 0L
)

class ChessSessionManager(context: Context? = null) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ratingStore: FideRatingStore = FideRatingStore(context)
    private var appContext: Context? = context?.applicationContext
    private var clockJob: Job? = null

    private val _ratingProfile = MutableStateFlow(ratingStore.load())
    val ratingProfile: StateFlow<FideRatingProfile> = _ratingProfile.asStateFlow()

    private val _matches = MutableStateFlow<Map<String, ChessMatchSession>>(emptyMap())
    val matches: StateFlow<Map<String, ChessMatchSession>> = _matches.asStateFlow()

    @Volatile
    var onSendWireMessage: ((payload: String, peerKey: String) -> Unit)? = null

    @Volatile
    var peerKeyResolver: ((String) -> String)? = null

    private val pendingEarlyMoves = mutableMapOf<String, ChessWireMessage>()
    private val pendingEarlyResigns = mutableSetOf<String>()
    private val localDrawAcceptByGameId = mutableMapOf<String, Int>()
    private val pendingFailedSends = mutableListOf<Pair<String, String>>()
    private val _hasFailedSends = MutableStateFlow(false)
    val hasFailedSends: StateFlow<Boolean> = _hasFailedSends.asStateFlow()
    private var historyRestored = false
    private var ratingBaseline: FideRatingProfile = _ratingProfile.value
    private val ratingEvents = mutableListOf<RatingEvent>()
    private var ratingContextAttached = false
    private var historyReplay = false
    private var suppressRating = false

    private data class RatingEvent(
        val gameId: String,
        val category: ChessRatingCategory,
        val opponentRating: Int,
        val score: Double
    )

    private fun clockNow(): Long = SystemClock.elapsedRealtime()
    private fun wallNow(): Long = System.currentTimeMillis()

    private fun matchesPeer(storedPeerKey: String, incomingPeerKey: String): Boolean {
        if (storedPeerKey == incomingPeerKey) return true
        val resolver = peerKeyResolver ?: return false
        return resolver(storedPeerKey) == resolver(incomingPeerKey)
    }

    fun attachContext(context: Context) {
        appContext = context.applicationContext
        ratingStore = FideRatingStore(context.applicationContext)
        if (ratingContextAttached) return
        val loaded = ratingStore.load()
        _ratingProfile.value = loaded
        val journal = ratingStore.loadCorrectionJournal()
        if (journal != null) {
            ratingBaseline = journal.baseline
            ratingEvents.clear()
            ratingEvents.addAll(journal.events.map {
                RatingEvent(it.gameId, it.category, it.opponentRating, it.score)
            })
        } else {
            ratingBaseline = loaded
        }
        ratingContextAttached = true
    }

    private fun pendingInviteCountFrom(peerKey: String): Int =
        _matches.value.values.count { matchesPeer(it.peerKey, peerKey) && it.status == ChessMatchStatus.INCOMING_INVITE }

    private fun pruneMatchesIfNeeded() {
        val current = _matches.value
        if (current.size <= MAX_RETAINED_MATCHES) return
        val overflow = current.size - MAX_RETAINED_MATCHES
        val drop = current.values
            .filter { it.status == ChessMatchStatus.FINISHED || it.status == ChessMatchStatus.DECLINED }
            .sortedBy { it.updatedAtMs }
            .take(overflow)
            .map { it.id }
            .toSet()
        if (drop.isNotEmpty()) {
            _matches.update { matches -> matches.filterKeys { it !in drop } }
        }
    }

    fun matchesForPeer(peerKey: String): List<ChessMatchSession> =
        _matches.value.values.filter { matchesPeer(it.peerKey, peerKey) }.sortedByDescending { it.updatedAtMs }

    fun allMatchesSorted(): List<ChessMatchSession> =
        _matches.value.values.sortedByDescending { it.updatedAtMs }

    fun pendingInviteCount(peerKey: String): Int =
        _matches.value.values.count { matchesPeer(it.peerKey, peerKey) && it.status == ChessMatchStatus.INCOMING_INVITE }

    fun sendChallenge(
        peerKey: String,
        opponentName: String,
        timeControl: ChessTimeControl,
        colorPreference: ChessColorPreference
    ): ChessMatchSession {
        val gameId = UUID.randomUUID().toString().take(8).lowercase()
        val resolvedColor = ChessWireMessage.resolveChallengerColor(colorPreference, gameId)
        val myStats = _ratingProfile.value.stats(timeControl.category)
        val initialMs = timeControl.initialSeconds * 1000
        val session = ChessMatchSession(
            id = gameId,
            peerKey = peerKey,
            opponentName = opponentName,
            opponentRating = FideRatingCalculator.INITIAL_RATING,
            localColor = resolvedColor,
            timeControl = timeControl,
            isComputerGame = false,
            aiDifficulty = null,
            status = ChessMatchStatus.AWAITING_ACCEPT,
            state = ChessGameState.initial(),
            whiteRemainingMs = initialMs,
            blackRemainingMs = initialMs,
            lastClockTickMs = null
        )
        _matches.update { it + (session.id to session) }
        val wire = ChessWireMessage(
            t = ChessWireKind.INVITE,
            g = session.id,
            tc = timeControl.initialSeconds,
            inc = timeControl.incrementSeconds,
            col = colorPreference.code,
            elo = myStats.rating,
            gms = myStats.gamesPlayed,
            pk = myStats.peakRating
        )
        emitWire(wire.encode(), peerKey)
        return session
    }

    fun startComputerMatch(
        timeControl: ChessTimeControl,
        colorPreference: ChessColorPreference,
        difficulty: ChessAIDifficulty
    ): ChessMatchSession {
        val gameId = "cpu-${UUID.randomUUID().toString().take(8).lowercase()}"
        val resolvedColor = ChessWireMessage.resolveChallengerColor(colorPreference, gameId)
        val initialMs = timeControl.initialSeconds * 1000
        val wall = wallNow()
        val session = ChessMatchSession(
            id = gameId,
            peerKey = "computer",
            opponentName = "Computer (${difficulty.label})",
            opponentRating = difficulty.displayRating,
            localColor = resolvedColor,
            timeControl = timeControl,
            isComputerGame = true,
            aiDifficulty = difficulty,
            status = ChessMatchStatus.ACTIVE,
            state = ChessGameState.initial(),
            whiteRemainingMs = initialMs,
            blackRemainingMs = initialMs,
            lastClockTickMs = clockNow(),
            updatedAtMs = wall
        )
        _matches.update { it + (session.id to session) }
        ensureClockRunning()
        if (session.localColor == ChessColor.BLACK) {
            scheduleComputerMove(session.id)
        }
        return session
    }

    fun acceptInvite(gameId: String) {
        val current = _matches.value[gameId] ?: return
        if (current.status != ChessMatchStatus.INCOMING_INVITE) return
        val updated = current.copy(status = ChessMatchStatus.ACTIVE, lastClockTickMs = clockNow(), updatedAtMs = wallNow())
        _matches.update { it + (gameId to updated) }
        ensureClockRunning()
        val myStats = _ratingProfile.value.stats(current.timeControl.category)
        val wire = ChessWireMessage(
            t = ChessWireKind.ACCEPT,
            g = gameId,
            elo = myStats.rating,
            gms = myStats.gamesPlayed,
            pk = myStats.peakRating
        )
        emitWire(wire.encode(), current.peerKey)
    }

    fun declineInvite(gameId: String) {
        val current = _matches.value[gameId] ?: return
        if (current.status != ChessMatchStatus.INCOMING_INVITE) return
        _matches.update { it + (gameId to current.copy(status = ChessMatchStatus.DECLINED, updatedAtMs = System.currentTimeMillis())) }
        emitWire(ChessWireMessage(t = ChessWireKind.DECLINE, g = gameId).encode(), current.peerKey)
    }

    fun makeLocalMove(move: ChessMove, gameId: String): Boolean {
        val current = _matches.value[gameId] ?: return false
        if (!current.isLocalTurn) return false
        val clock = clockNow()
        val wall = wallNow()
        var session = if (historyReplay) current else applyElapsedClock(current, clock)
        if (session.state.outcome.isFinished) {
            _matches.update { it + (gameId to session) }
            return false
        }
        val nextState = session.state.applying(move) ?: return false
        if (!session.timeControl.isUnlimited) {
            val incMs = session.timeControl.incrementSeconds * 1000
            session = if (session.localColor == ChessColor.WHITE) {
                session.copy(whiteRemainingMs = session.whiteRemainingMs + incMs)
            } else {
                session.copy(blackRemainingMs = session.blackRemainingMs + incMs)
            }
        }
        session = session.copy(
            state = nextState,
            lastClockTickMs = clock,
            incomingDrawOfferPly = null,
            updatedAtMs = wall
        )
        if (nextState.outcome.isFinished) {
            session = finalizeSession(session)
        }
        _matches.update { it + (gameId to session) }

        if (!session.isComputerGame) {
            val remaining = if (session.localColor == ChessColor.WHITE) session.whiteRemainingMs else session.blackRemainingMs
            val wire = ChessWireMessage(
                t = ChessWireKind.MOVE,
                g = gameId,
                ply = nextState.moveHistory.size,
                u = move.uci,
                ms = remaining
            )
            emitWire(wire.encode(), session.peerKey)
        } else if (!nextState.outcome.isFinished) {
            scheduleComputerMove(gameId)
        }
        return true
    }

    fun offerDraw(gameId: String) {
        val current = _matches.value[gameId] ?: return
        if (current.status != ChessMatchStatus.ACTIVE || current.state.outcome.isFinished) return
        var session = if (historyReplay) current else applyElapsedClock(current, clockNow())
        if (session.state.outcome.isFinished) {
            _matches.update { it + (gameId to session) }
            return
        }
        val ply = session.state.moveHistory.size
        // A later offer must not hide an earlier unanswered one. The opponent
        // can still accept the ply they can see while the new offer is in flight.
        val outstanding = session.outstandingOutgoingDrawOfferPlys.ifEmpty {
            listOfNotNull(session.outgoingDrawOfferPly)
        } + ply
        session = session.copy(
            outstandingOutgoingDrawOfferPlys = outstanding,
            outgoingDrawOfferPly = outstanding.minOrNull(),
            updatedAtMs = System.currentTimeMillis()
        )
        if (session.isComputerGame) {
            val cpuAdv = session.state.materialAdvantage(session.localColor.opposite)
            if (cpuAdv <= 0) {
                session = finalizeSession(session.copy(state = session.state.agreedDraw()))
            }
            _matches.update { it + (gameId to session) }
        } else {
            _matches.update { it + (gameId to session) }
            emitWire(ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = gameId, ply = ply).encode(), session.peerKey)
        }
    }

    fun respondToDrawOffer(gameId: String, accept: Boolean) {
        val current = _matches.value[gameId] ?: return
        if (current.status != ChessMatchStatus.ACTIVE || current.incomingDrawOfferPly == null) return
        val clocked = if (historyReplay) current else applyElapsedClock(current, clockNow())
        if (clocked.state.outcome.isFinished) {
            _matches.update { it + (gameId to clocked.copy(incomingDrawOfferPly = null)) }
            return
        }
        val ply = if (accept) {
            clocked.state.moveHistory.size
        } else {
            clocked.incomingDrawOfferPly ?: return
        }
        val next = if (accept) {
            if (!clocked.isComputerGame) {
                localDrawAcceptByGameId[gameId] = clocked.state.moveHistory.size
            }
            finalizeSession(clocked.copy(state = clocked.state.agreedDraw(), incomingDrawOfferPly = null))
        } else {
            clocked.copy(incomingDrawOfferPly = null, updatedAtMs = System.currentTimeMillis())
        }
        _matches.update { it + (gameId to next) }
        if (!clocked.isComputerGame) {
            val kind = if (accept) ChessWireKind.DRAW_ACCEPT else ChessWireKind.DRAW_DECLINE
            emitWire(ChessWireMessage(t = kind, g = gameId, ply = ply).encode(), clocked.peerKey)
        }
    }

    fun handleIncomingPrivateMessage(
        message: com.bitchat.android.model.BitchatMessage,
        context: Context
    ) {
        scope.launch {
            try {
                val senderPeerID = message.senderPeerID ?: return@launch
                if (!ChessWireMessage.isChessWireMessage(message.content)) return@launch
                if (isSenderBlocked(context, senderPeerID)) return@launch
                peerKeyResolver = com.bitchat.android.services.ContactDirectory::canonicalConversationId
                handleIncomingMessage(
                    raw = message.content,
                    peerKey = com.bitchat.android.services.ContactDirectory.canonicalConversationId(senderPeerID),
                    senderName = message.sender,
                    messageID = message.id
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun isSenderBlocked(context: Context, peerID: String): Boolean = runCatching {
        val dataManager = com.bitchat.android.services.DataManager(context.applicationContext)
        dataManager.loadBlockedUsers()
        dataManager.loadGeohashBlockedUsers()
        val fingerprint = runCatching {
            com.bitchat.android.mesh.PeerFingerprintManager.getInstance().getFingerprintForPeer(peerID)
        }.getOrNull()
            ?: com.bitchat.android.services.ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
            ?: com.bitchat.android.services.ContactIdentityResolver.fingerprintFromContactConversationId(
                com.bitchat.android.services.ContactDirectory.canonicalConversationId(peerID)
            )
            ?: runCatching {
                com.bitchat.android.services.ContactDirectory.resolve(peerID).noisePublicKey
            }.getOrNull()?.let(com.bitchat.android.services.ContactIdentityResolver::fingerprintHex)
            ?: com.bitchat.android.services.ContactDirectory.noiseKeyOfAbsentPeer(peerID)
                ?.let(com.bitchat.android.services.ContactIdentityResolver::fingerprintHex)
            ?: if (com.bitchat.android.services.ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                com.bitchat.android.services.ContactIdentityResolver.bytesFromHex(peerID)
                    ?.let(com.bitchat.android.services.ContactIdentityResolver::fingerprintHex)
            } else {
                null
            }
        if (fingerprint != null && dataManager.isUserBlocked(fingerprint)) return true
        val nostrKeys = buildSet {
            com.bitchat.android.services.ContactIdentityResolver.nostrPubkeyHex(peerID)?.let { add(it.lowercase()) }
            runCatching { com.bitchat.android.nostr.AccountNostrConversations.pubkeyHex(peerID) }.getOrNull()
                ?.let { add(it.lowercase()) }
            runCatching { com.bitchat.android.services.ContactDirectory.resolve(peerID).nostrPubkey }.getOrNull()
                ?.let(com.bitchat.android.services.ContactIdentityResolver::nostrPubkeyHex)
                ?.let { add(it.lowercase()) }
            com.bitchat.android.nostr.GeohashAliasRegistry.get(peerID)
                ?.let(com.bitchat.android.services.ContactIdentityResolver::nostrPubkeyHex)
                ?.let { add(it.lowercase()) }
        }
        nostrKeys.any { dataManager.isGeohashUserBlocked(it) }
    }.getOrDefault(false)

    fun resign(gameId: String) {
        val current = _matches.value[gameId] ?: return
        if (current.status != ChessMatchStatus.ACTIVE || current.state.outcome.isFinished) return
        val finished = finalizeSession(current.copy(state = current.state.resignedBy(current.localColor)))
        _matches.update { it + (gameId to finished) }
        if (!current.isComputerGame) {
            emitWire(ChessWireMessage(t = ChessWireKind.RESIGN, g = gameId).encode(), current.peerKey)
        }
    }

    fun requestRematch(gameId: String): ChessMatchSession? {
        val old = _matches.value[gameId] ?: return null
        val swapped = if (old.localColor == ChessColor.WHITE) ChessColorPreference.BLACK else ChessColorPreference.WHITE
        return if (old.isComputerGame) {
            startComputerMatch(old.timeControl, swapped, old.aiDifficulty ?: ChessAIDifficulty.INTERMEDIATE)
        } else {
            sendChallenge(old.peerKey, old.opponentName, old.timeControl, swapped)
        }
    }

    fun handleIncomingMessage(
        raw: String,
        peerKey: String,
        senderName: String,
        messageID: String? = null
    ): Boolean {
        val wire = ChessWireMessage.decode(raw) ?: return false
        val now = wallNow()
        val clock = clockNow()
        when (wire.t) {
            ChessWireKind.INVITE -> {
                if (_matches.value.containsKey(wire.g)) return true
                if (pendingInviteCountFrom(peerKey) >= MAX_PENDING_INVITES_PER_PEER) return true
                pruneMatchesIfNeeded()
                val tc = ChessTimeControl(wire.tc ?: 600, wire.inc ?: 0)
                val pref = ChessColorPreference.fromCode(wire.col)
                val challengerColor = ChessWireMessage.resolveChallengerColor(pref, wire.g)
                val initialMs = tc.initialSeconds * 1000
                val session = ChessMatchSession(
                    id = wire.g,
                    peerKey = peerKey,
                    opponentName = senderName,
                    opponentRating = clampRating(wire.elo),
                    localColor = challengerColor.opposite,
                    timeControl = tc,
                    isComputerGame = false,
                    aiDifficulty = null,
                    status = ChessMatchStatus.INCOMING_INVITE,
                    state = ChessGameState.initial(),
                    whiteRemainingMs = initialMs,
                    blackRemainingMs = initialMs,
                    lastClockTickMs = null,
                    updatedAtMs = now
                )
                _matches.update { it + (session.id to session) }
            }
            ChessWireKind.ACCEPT -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.AWAITING_ACCEPT) return true
                val next = cur.copy(
                    peerKey = peerKey,
                    opponentRating = wire.elo?.let { clampRating(it) } ?: cur.opponentRating,
                    status = ChessMatchStatus.ACTIVE,
                    lastClockTickMs = clock,
                    updatedAtMs = now
                )
                _matches.update { it + (wire.g to next) }
                ensureClockRunning()
                val buffered = pendingEarlyMoves.remove(wire.g)
                if (buffered != null) {
                    applyInboundMove(buffered, peerKey, clock)
                }
                if (pendingEarlyResigns.remove(wire.g)) {
                    applyInboundResign(wire.g, peerKey)
                }
            }
            ChessWireKind.DECLINE -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.AWAITING_ACCEPT) return true
                pendingEarlyMoves.remove(wire.g)
                pendingEarlyResigns.remove(wire.g)
                _matches.update { it + (wire.g to cur.copy(status = ChessMatchStatus.DECLINED, updatedAtMs = now)) }
            }
            ChessWireKind.MOVE -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey)) return true
                if (cur.status == ChessMatchStatus.AWAITING_ACCEPT &&
                    cur.localColor == ChessColor.BLACK &&
                    wire.ply == 1
                ) {
                    pendingEarlyMoves[wire.g] = wire
                    return true
                }
                applyInboundMove(wire, peerKey, clock)
            }
            ChessWireKind.DRAW_OFFER -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.ACTIVE) return true
                val currentPly = cur.state.moveHistory.size
                val offerPly = wire.ply ?: currentPly
                if (offerPly < 0 || offerPly > currentPly) return true
                val recipientMoved = (offerPly until currentPly).any { ply ->
                    val mover = if (ply % 2 == 0) ChessColor.WHITE else ChessColor.BLACK
                    mover == cur.localColor
                }
                if (recipientMoved) return true
                _matches.update { it + (wire.g to cur.copy(incomingDrawOfferPly = offerPly, updatedAtMs = now)) }
            }
            ChessWireKind.DRAW_ACCEPT -> {
                val cur = _matches.value[wire.g] ?: return true
                val offeredPly = cur.outgoingDrawOfferPly ?: return true
                if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.ACTIVE) return true
                if (wire.ply != null && wire.ply < offeredPly) return true
                val next = finalizeSession(cur.copy(
                    state = cur.state.agreedDraw(),
                    incomingDrawOfferPly = null,
                    outgoingDrawOfferPly = null,
                    outstandingOutgoingDrawOfferPlys = emptyList()
                ))
                _matches.update { it + (wire.g to next) }
            }
            ChessWireKind.DRAW_DECLINE -> {
                val cur = _matches.value[wire.g] ?: return true
                val offeredPly = cur.outgoingDrawOfferPly ?: return true
                if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.ACTIVE) return true
                if (wire.ply != null && wire.ply < offeredPly) return true
                val outstanding = cur.outstandingOutgoingDrawOfferPlys.ifEmpty {
                    listOfNotNull(cur.outgoingDrawOfferPly)
                }
                // Declining one offer must leave a later unanswered one in place,
                // including a reoffer made at the same ply.
                val remaining = if (wire.ply == null) {
                    emptyList()
                } else {
                    outstanding.toMutableList().also { it.remove(wire.ply) }
                }
                _matches.update {
                    it + (wire.g to cur.copy(
                        outstandingOutgoingDrawOfferPlys = remaining,
                        outgoingDrawOfferPly = remaining.minOrNull(),
                        updatedAtMs = now
                    ))
                }
            }
            ChessWireKind.RESIGN -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey)) return true
                if (cur.status == ChessMatchStatus.AWAITING_ACCEPT) {
                    pendingEarlyResigns.add(wire.g)
                    return true
                }
                applyInboundResign(wire.g, peerKey)
            }
            ChessWireKind.TIMEOUT -> {
                val cur = _matches.value[wire.g] ?: return true
                if (!matchesPeer(cur.peerKey, peerKey)) return true
                val loser = ChessColor.fromCode(wire.loser) ?: return true
                if (loser != cur.localColor.opposite) return true
                if (isProvisionalDraw(cur)) {
                    overrideProvisionalDraw(
                        cur,
                        cur.state.copy(outcome = ChessGameOutcome.Ongoing).timedOut(loser)
                    )
                    return true
                }
                if (cur.status != ChessMatchStatus.ACTIVE) return true
                val next = finalizeSession(cur.copy(state = cur.state.timedOut(loser)))
                _matches.update { it + (wire.g to next) }
            }
            ChessWireKind.REMATCH -> {
                val prev = _matches.value[wire.g] ?: return true
                if (!matchesPeer(prev.peerKey, peerKey)) return true
                if (pendingInviteCountFrom(peerKey) >= MAX_PENDING_INVITES_PER_PEER) return true
                pruneMatchesIfNeeded()
                val newId = rematchGameId(wire, messageID)
                if (_matches.value.containsKey(newId)) return true
                val tc = ChessTimeControl(wire.tc ?: 600, wire.inc ?: 0)
                val localColor = (prev?.localColor ?: ChessColor.WHITE).opposite
                val initialMs = tc.initialSeconds * 1000
                val session = ChessMatchSession(
                    id = newId,
                    peerKey = peerKey,
                    opponentName = senderName,
                    opponentRating = clampRating(wire.elo),
                    localColor = localColor,
                    timeControl = tc,
                    isComputerGame = false,
                    aiDifficulty = null,
                    status = ChessMatchStatus.INCOMING_INVITE,
                    state = ChessGameState.initial(),
                    whiteRemainingMs = initialMs,
                    blackRemainingMs = initialMs,
                    lastClockTickMs = null,
                    updatedAtMs = now
                )
                _matches.update { it + (session.id to session) }
            }
        }
        return true
    }

    private fun rebuildRatingsFromEvents() {
        var next = ratingBaseline
        val updatedMatches = _matches.value.toMutableMap()
        for (event in ratingEvents) {
            val (profile, update) = next.recordingResult(event.category, event.opponentRating, event.score)
            next = profile
            updatedMatches[event.gameId]?.let { session ->
                updatedMatches[event.gameId] = session.copy(ratingApplied = true, localRatingUpdate = update)
            }
        }
        _ratingProfile.value = next
        ratingStore.save(next)
        ratingStore.saveCorrectionJournal(
            ChessRatingJournal(
                baseline = ratingBaseline,
                events = ratingEvents.map {
                    ChessRatingEventRecord(it.gameId, it.category, it.opponentRating, it.score)
                }
            )
        )
        _matches.value = updatedMatches
    }

    private fun emitWire(payload: String, peerKey: String) {
        if (historyReplay) return
        val sender = onSendWireMessage
        if (sender == null) {
            pendingFailedSends.add(payload to peerKey)
            publishFailedSends()
            return
        }
        sender(payload, peerKey)
    }

    fun noteAdmission(payload: String, peerKey: String, accepted: Boolean) {
        if (accepted) {
            pendingFailedSends.removeAll { it.first == payload && it.second == peerKey }
        } else if (pendingFailedSends.none { it.first == payload && it.second == peerKey }) {
            pendingFailedSends.add(payload to peerKey)
        }
        publishFailedSends()
    }

    fun retryFailedSends() {
        val retry = pendingFailedSends.toList()
        pendingFailedSends.clear()
        publishFailedSends()
        retry.forEach { (payload, peerKey) -> emitWire(payload, peerKey) }
    }

    private fun publishFailedSends() {
        _hasFailedSends.value = pendingFailedSends.isNotEmpty()
    }

    private fun isProvisionalDraw(session: ChessMatchSession): Boolean {
        val acceptedPly = localDrawAcceptByGameId[session.id] ?: return false
        val outcome = session.state.outcome
        return session.status == ChessMatchStatus.FINISHED &&
            outcome is ChessGameOutcome.Draw &&
            outcome.reason == ChessTerminationReason.DRAW_AGREEMENT &&
            session.state.moveHistory.size == acceptedPly
    }

    private fun overrideProvisionalDraw(session: ChessMatchSession, nextState: ChessGameState) {
        localDrawAcceptByGameId.remove(session.id)
        val replaced = finalizeSession(
            session.copy(
                state = nextState,
                ratingApplied = false,
                localRatingUpdate = null,
                status = ChessMatchStatus.ACTIVE
            )
        )
        _matches.update { it + (session.id to replaced) }
        rebuildRatingsFromEvents()
    }

    /**
     * Rebuilds chess sessions from retained private history after process death.
     * Packets are replayed in durable arrival order without sending or rating again.
     */
    fun restoreHistoricalPackets(packets: List<ChessHistoricalPacket>) {
        if (historyRestored) return
        historyRestored = true
        if (packets.isEmpty()) return
        historyReplay = true
        suppressRating = true
        val lastReceiptByGame = mutableMapOf<String, Long>()
        try {
            val ordered = if (packets.any { it.arrivalSequence > 0L }) {
                packets.sortedWith(compareBy<ChessHistoricalPacket> { it.arrivalSequence }.thenBy { it.messageID })
            } else {
                packets
            }
            for (packet in ordered) {
                val wire = ChessWireMessage.decode(packet.raw) ?: continue
                val gameID = restoredGameId(wire, packet)
                val before = _matches.value[gameID]
                if (packet.isLocal) {
                    applyLocalHistoricalPacket(wire, packet)
                } else {
                    val blockedContext = appContext
                    if (blockedContext != null && isSenderBlocked(blockedContext, packet.peerKey)) continue
                    handleIncomingMessage(packet.raw, packet.peerKey, packet.senderName, packet.messageID)
                }
                // Draw offers and other control packets do not snapshot the clock.
                // Recovery has to keep the last accept or move that actually
                // applied, or a rejected packet resets spent time.
                if (packet.receivedAtMs > 0L && clockAnchorAdvanced(wire.t, before, _matches.value[gameID])) {
                    lastReceiptByGame[gameID] = packet.receivedAtMs
                }
            }
        } finally {
            historyReplay = false
            suppressRating = false
        }
        val now = clockNow()
        val wall = wallNow()
        _matches.update { current ->
            current.mapValues { (id, session) ->
                if (session.status == ChessMatchStatus.ACTIVE && !session.state.outcome.isFinished) {
                    val receivedAt = lastReceiptByGame[id]
                    val elapsed = if (receivedAt != null) maxOf(0L, wall - receivedAt) else 0L
                    applyElapsedClock(session.copy(lastClockTickMs = now - elapsed), now)
                } else {
                    session
                }
            }
        }
        reconcileRestoredRatings()
        ensureClockRunning()
    }

    /**
     * Replay suppresses rating, so a finished game rebuilt from history can stay
     * unrated, and a persisted provisional draw can keep the wrong score after a
     * later timeout or resignation in that same history.
     */
    private fun reconcileRestoredRatings() {
        for (session in _matches.value.values) {
            if (session.isComputerGame || session.status != ChessMatchStatus.FINISHED) continue
            val score = session.state.outcome.scoreFor(session.localColor) ?: continue
            val event = RatingEvent(
                gameId = session.id,
                category = session.timeControl.category,
                opponentRating = session.opponentRating,
                score = score
            )
            val existing = ratingEvents.indexOfFirst { it.gameId == session.id }
            if (existing >= 0) ratingEvents[existing] = event else ratingEvents.add(event)
        }
        rebuildRatingsFromEvents()
    }

    private fun applyLocalHistoricalPacket(wire: ChessWireMessage, packet: ChessHistoricalPacket) {
        when (wire.t) {
            ChessWireKind.INVITE -> restoreLocalInvite(wire, packet.peerKey, packet.senderName)
            ChessWireKind.REMATCH -> {
                val newId = rematchGameId(wire, packet.messageID)
                restoreLocalInvite(wire.copy(t = ChessWireKind.INVITE, g = newId), packet.peerKey, packet.senderName)
            }
            ChessWireKind.ACCEPT -> acceptInvite(wire.g)
            ChessWireKind.DECLINE -> declineInvite(wire.g)
            ChessWireKind.MOVE -> {
                val currentBefore = _matches.value[wire.g] ?: return
                val expectedPly = currentBefore.state.moveHistory.size + 1
                if (wire.ply != null && wire.ply != expectedPly) return
                val moved = wire.u?.let { ChessMove.fromUci(it) }?.let { makeLocalMove(it, wire.g) } ?: false
                val remaining = wire.ms
                val current = _matches.value[wire.g]
                if (moved && remaining != null && current != null) {
                    val clamped = clampClockMs(remaining)
                    val updated = if (current.localColor == ChessColor.WHITE) {
                        current.copy(whiteRemainingMs = clamped)
                    } else {
                        current.copy(blackRemainingMs = clamped)
                    }
                    _matches.update { it + (wire.g to updated) }
                }
            }
            ChessWireKind.DRAW_OFFER -> offerDraw(wire.g)
            ChessWireKind.DRAW_ACCEPT -> respondToDrawOffer(wire.g, true)
            ChessWireKind.DRAW_DECLINE -> respondToDrawOffer(wire.g, false)
            ChessWireKind.RESIGN -> {
                val current = _matches.value[wire.g] ?: return
                if (isProvisionalDraw(current)) {
                    overrideProvisionalDraw(
                        current,
                        current.state.copy(outcome = ChessGameOutcome.Ongoing).resignedBy(current.localColor)
                    )
                    return
                }
                resign(wire.g)
            }
            ChessWireKind.TIMEOUT -> {
                val current = _matches.value[wire.g] ?: return
                val loser = ChessColor.fromCode(wire.loser) ?: return
                if (isProvisionalDraw(current)) {
                    overrideProvisionalDraw(
                        current,
                        current.state.copy(outcome = ChessGameOutcome.Ongoing).timedOut(loser)
                    )
                    return
                }
                if (current.status != ChessMatchStatus.ACTIVE || current.state.outcome.isFinished) return
                val next = finalizeSession(current.copy(state = current.state.timedOut(loser)))
                _matches.update { it + (wire.g to next) }
            }
        }
    }

    private fun restoredGameId(wire: ChessWireMessage, packet: ChessHistoricalPacket): String =
        if (wire.t == ChessWireKind.REMATCH) rematchGameId(wire, packet.messageID) else wire.g

    /**
     * A rematch without `ng` still needs one id that live receive and later
     * replay both recover. The retained message id is the same on both paths.
     */
    internal fun rematchGameId(wire: ChessWireMessage, messageID: String?): String {
        wire.ng?.takeIf { it.isNotBlank() }?.let { return it }
        // Conversation keys change when a nostr_* alias becomes contact_*. The
        // retained message id and the wire payload stay the same on replay.
        val seed = listOf(messageID.orEmpty(), wire.g, wire.encode()).joinToString("|")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        return digest.take(4).joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun clockAnchorAdvanced(
        kind: ChessWireKind,
        before: ChessMatchSession?,
        after: ChessMatchSession?
    ): Boolean {
        if (after == null) return false
        return when (kind) {
            ChessWireKind.ACCEPT -> after.status == ChessMatchStatus.ACTIVE && before?.status != ChessMatchStatus.ACTIVE
            ChessWireKind.MOVE -> after.state.moveHistory.size > (before?.state?.moveHistory?.size ?: 0)
            else -> false
        }
    }

    private fun restoreLocalInvite(wire: ChessWireMessage, peerKey: String, opponentName: String) {
        if (_matches.value.containsKey(wire.g)) return
        pruneMatchesIfNeeded()
        val tc = ChessTimeControl(wire.tc ?: 600, wire.inc ?: 0)
        val pref = ChessColorPreference.fromCode(wire.col)
        val localColor = ChessWireMessage.resolveChallengerColor(pref, wire.g)
        val initialMs = tc.initialSeconds * 1000
        val session = ChessMatchSession(
            id = wire.g,
            peerKey = peerKey,
            opponentName = opponentName,
            opponentRating = clampRating(wire.elo),
            localColor = localColor,
            timeControl = tc,
            isComputerGame = false,
            aiDifficulty = null,
            status = ChessMatchStatus.AWAITING_ACCEPT,
            state = ChessGameState.initial(),
            whiteRemainingMs = initialMs,
            blackRemainingMs = initialMs,
            lastClockTickMs = null,
            updatedAtMs = wallNow()
        )
        _matches.update { it + (session.id to session) }
    }

    private fun applyInboundMove(wire: ChessWireMessage, peerKey: String, now: Long) {
        val cur = _matches.value[wire.g] ?: return
        val acceptedPly = localDrawAcceptByGameId[wire.g]
        if (acceptedPly != null &&
            matchesPeer(cur.peerKey, peerKey) &&
            isProvisionalDraw(cur)
        ) {
            val move = wire.u?.let { ChessMove.fromUci(it) } ?: return
            val expectedPly = cur.state.moveHistory.size + 1
            if (wire.ply != null && wire.ply != expectedPly) return
            val probe = cur.state.copy(outcome = ChessGameOutcome.Ongoing)
            if (probe.activeColor == cur.localColor) return
            val nextState = probe.applying(move) ?: return
            if (!nextState.outcome.isFinished) return
            localDrawAcceptByGameId.remove(wire.g)
            val replaced = finalizeSession(
                cur.copy(
                    state = nextState,
                    ratingApplied = false,
                    localRatingUpdate = null,
                    status = ChessMatchStatus.ACTIVE
                )
            )
            _matches.update { it + (wire.g to replaced) }
            rebuildRatingsFromEvents()
            return
        }
        if (!matchesPeer(cur.peerKey, peerKey) || cur.status != ChessMatchStatus.ACTIVE) return
        val move = wire.u?.let { ChessMove.fromUci(it) } ?: return
        val expectedPly = cur.state.moveHistory.size + 1
        if (wire.ply != null && wire.ply != expectedPly) return
        if (cur.state.activeColor == cur.localColor) return
        val nextState = cur.state.applying(move) ?: return
        var wMs = cur.whiteRemainingMs
        var bMs = cur.blackRemainingMs
        if (wire.ms != null && !cur.timeControl.isUnlimited) {
            val safeMs = clampClockMs(wire.ms)
            if (cur.localColor == ChessColor.WHITE) bMs = safeMs
            else wMs = safeMs
        }
        var next = cur.copy(
            peerKey = peerKey,
            status = ChessMatchStatus.ACTIVE,
            state = nextState,
            whiteRemainingMs = wMs,
            blackRemainingMs = bMs,
            lastClockTickMs = now,
            outgoingDrawOfferPly = null,
            outstandingOutgoingDrawOfferPlys = emptyList(),
            updatedAtMs = wallNow()
        )
        if (nextState.outcome.isFinished) next = finalizeSession(next)
        _matches.update { it + (wire.g to next) }
        ensureClockRunning()
    }

    private fun applyInboundResign(gameId: String, peerKey: String) {
        val cur = _matches.value[gameId] ?: return
        if (!matchesPeer(cur.peerKey, peerKey)) return
        if (isProvisionalDraw(cur)) {
            overrideProvisionalDraw(
                cur,
                cur.state.copy(outcome = ChessGameOutcome.Ongoing).resignedBy(cur.localColor.opposite)
            )
            return
        }
        if (cur.status != ChessMatchStatus.ACTIVE) return
        val next = finalizeSession(cur.copy(state = cur.state.resignedBy(cur.localColor.opposite)))
        _matches.update { it + (gameId to next) }
    }

    private fun finalizeSession(session: ChessMatchSession): ChessMatchSession {
        var result = session.copy(
            status = ChessMatchStatus.FINISHED,
            lastClockTickMs = null,
            updatedAtMs = wallNow()
        )
        if (!suppressRating && !result.ratingApplied && !result.isComputerGame) {
            val score = result.state.outcome.scoreFor(result.localColor)
            if (score != null) {
                val event = RatingEvent(
                    gameId = result.id,
                    category = result.timeControl.category,
                    opponentRating = result.opponentRating,
                    score = score
                )
                val existing = ratingEvents.indexOfFirst { it.gameId == result.id }
                if (existing >= 0) ratingEvents[existing] = event else ratingEvents.add(event)
                rebuildRatingsFromEvents()
                val update = _matches.value[result.id]?.localRatingUpdate
                result = result.copy(ratingApplied = true, localRatingUpdate = update)
            }
        }
        return result
    }

    private fun applyElapsedClock(session: ChessMatchSession, nowMs: Long): ChessMatchSession {
        if (session.status != ChessMatchStatus.ACTIVE || session.timeControl.isUnlimited || session.state.outcome.isFinished) {
            return session
        }
        val last = session.lastClockTickMs ?: return session
        val elapsed = maxOf(0L, nowMs - last).toInt()
        val isAuthoritativeTurn = session.isComputerGame || session.state.activeColor == session.localColor
        return if (session.state.activeColor == ChessColor.WHITE) {
            val rem = maxOf(0, session.whiteRemainingMs - elapsed)
            var next = session.copy(whiteRemainingMs = rem, lastClockTickMs = nowMs)
            if (rem == 0 && isAuthoritativeTurn) {
                next = finalizeSession(next.copy(state = next.state.timedOut(ChessColor.WHITE)))
                if (!next.isComputerGame) {
                    emitWire(ChessWireMessage(t = ChessWireKind.TIMEOUT, g = next.id, loser = "w").encode(), next.peerKey)
                }
            }
            next
        } else {
            val rem = maxOf(0, session.blackRemainingMs - elapsed)
            var next = session.copy(blackRemainingMs = rem, lastClockTickMs = nowMs)
            if (rem == 0 && isAuthoritativeTurn) {
                next = finalizeSession(next.copy(state = next.state.timedOut(ChessColor.BLACK)))
                if (!next.isComputerGame) {
                    emitWire(ChessWireMessage(t = ChessWireKind.TIMEOUT, g = next.id, loser = "b").encode(), next.peerKey)
                }
            }
            next
        }
    }

    private fun ensureClockRunning() {
        if (clockJob?.isActive == true) return
        clockJob = scope.launch {
            while (isActive) {
                delay(250)
                val now = clockNow()
                var anyActive = false
                val updated = _matches.value.toMutableMap()
                for ((id, s) in _matches.value) {
                    if (s.status == ChessMatchStatus.ACTIVE && !s.state.outcome.isFinished) {
                        anyActive = true
                        if (!s.timeControl.isUnlimited) {
                            updated[id] = applyElapsedClock(s, now)
                        }
                    }
                }
                if (anyActive) {
                    _matches.value = updated
                } else {
                    break
                }
            }
        }
    }

    private fun scheduleComputerMove(gameId: String) {
        scope.launch {
            delay(450)
            val initial = _matches.value[gameId] ?: return@launch
            if (!initial.isComputerGame || initial.status != ChessMatchStatus.ACTIVE || initial.state.outcome.isFinished) return@launch
            if (initial.state.activeColor == initial.localColor) return@launch
            val diff = initial.aiDifficulty ?: return@launch
            val expectedPly = initial.state.moveHistory.size
            val move = withContext(Dispatchers.Default) { ChessAI.bestMove(initial.state, diff) } ?: return@launch
            // Reload current session after AI search to avoid resurrecting resigned/drawn games
            val cur = _matches.value[gameId] ?: return@launch
            if (!cur.isComputerGame || cur.status != ChessMatchStatus.ACTIVE || cur.state.outcome.isFinished) return@launch
            if (cur.state.moveHistory.size != expectedPly || cur.state.activeColor == cur.localColor) return@launch
            val clock = clockNow()
            var next = applyElapsedClock(cur, clock)
            if (next.state.outcome.isFinished) {
                _matches.update { it + (gameId to next) }
                return@launch
            }
            val nextState = next.state.applying(move) ?: return@launch
            if (!next.timeControl.isUnlimited) {
                val incMs = next.timeControl.incrementSeconds * 1000
                val cpuColor = next.localColor.opposite
                next = if (cpuColor == ChessColor.WHITE) {
                    next.copy(whiteRemainingMs = next.whiteRemainingMs + incMs)
                } else {
                    next.copy(blackRemainingMs = next.blackRemainingMs + incMs)
                }
            }
            next = next.copy(state = nextState, lastClockTickMs = clock, updatedAtMs = wallNow())
            if (nextState.outcome.isFinished) next = finalizeSession(next)
            _matches.update { it + (gameId to next) }
        }
    }

    companion object {
        private const val MIN_VALID_RATING = 100
        private const val MAX_VALID_RATING = 4_000
        private const val MAX_VALID_CLOCK_MS = ChessTimeControl.MAX_INITIAL_SECONDS * 1000
        private const val MAX_PENDING_INVITES_PER_PEER = 10
        private const val MAX_RETAINED_MATCHES = 100

        private fun clampRating(raw: Int?): Int =
            (raw ?: FideRatingCalculator.INITIAL_RATING).coerceIn(MIN_VALID_RATING, MAX_VALID_RATING)

        private fun clampClockMs(raw: Int): Int = raw.coerceIn(0, MAX_VALID_CLOCK_MS)

        val shared: ChessSessionManager by lazy { ChessSessionManager() }
    }
}
