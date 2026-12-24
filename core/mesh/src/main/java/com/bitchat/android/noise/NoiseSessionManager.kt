package com.bitchat.android.noise

import android.util.Log

/**
 * SIMPLIFIED Noise session manager - focuses on core functionality only
 *
 * [clock] returns monotonic milliseconds. It measures every duration here and in the sessions this
 * manager creates (handshake timeouts, the replaced-session lifetime, rekey age), so a wall-clock
 * change can neither extend nor cut short how long keys are kept. Production passes the
 * elapsed-realtime clock, which keeps counting through deep sleep.
 */
class NoiseSessionManager(
    private val localStaticPrivateKey: ByteArray,
    private val localStaticPublicKey: ByteArray,
    private val localPeerID: String,
    private val clock: () -> Long
) {
    
    companion object {
        private const val TAG = "NoiseSessionManager"
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L
        private const val HANDSHAKE_MESSAGE_1_SIZE = 32
        private const val SESSION_TOKEN_SIZE = 32
        /** How long a replaced session still decrypts packets that were in flight under it. */
        internal const val PREVIOUS_SESSION_LIFETIME_MS = 30_000L
    }

    private val table = NoiseSessionTable()
    private val sessions = table.live
    private val responderCandidates = table.candidates
    private val retries = NoiseHandshakeRetries()
    private val sweeper = NoiseHandshakeSweeper(sweep = ::cleanupStaleHandshakes, isNeeded = table::needsSweep)

    // Callbacks
    @Volatile
    var onSessionEstablished: ((String, ByteArray) -> Unit)? = null
    @Volatile
    var onSessionFailed: ((String, Throwable) -> Unit)? = null
    /**
     * Invoked, outside the manager lock, when a handshake that owns a retry timed out. The
     * receiver must call [prepareHandshakeRecovery] if the peer is still reachable and
     * [cancelHandshakeRecovery] otherwise.
     */
    @Volatile
    var onHandshakeRecoveryRequired: ((NoiseHandshakeRecoveryRequest) -> Unit)? = null
    
    // MARK: - Simple Session Management

    /**
     * Add new session for a peer
     */
    @Synchronized
    fun addSession(peerID: String, session: NoiseSession) {
        val previous = sessions.put(peerID, session)
        if (previous != null && previous !== session) previous.destroy()
    }

    /**
     * Get existing session for a peer
     */
    fun getSession(peerID: String): NoiseSession? {
        val session = sessions[peerID]
        return session
    }
    
    /**
     * Remove session for a peer
     */
    @Synchronized
    fun removeSession(peerID: String) {
        table.remove(peerID)
        retries.clear(peerID)
    }

    /**
     * SIMPLIFIED: Initiate handshake - no tie breaker, just start
     *
     * With [retryOnTimeout], a newly started ordinary handshake that times out requests exactly
     * one automatic retry through [onHandshakeRecoveryRequired]. The retry itself never retries.
     */
    @Synchronized
    fun initiateHandshake(
        peerID: String,
        replaceEstablished: Boolean = false,
        retryOnTimeout: Boolean = false
    ): ByteArray? {
        val now = clock()
        val existing = getSession(peerID)
        if (existing != null) {
            when {
                existing.isEstablished() -> {
                    if (!replaceEstablished) {
                        return null
                    }
                    val candidate = createSession(peerID, isInitiator = true)
                    responderCandidates.remove(peerID)?.destroy()
                    responderCandidates[peerID] = candidate
                    return try {
                        val msg = candidate.startHandshake()
                        sweeper.ensureScheduled()
                        msg
                    } catch (e: Exception) {
                        responderCandidates.remove(peerID, candidate)
                        candidate.destroy()
                        throw e
                    }
                }
                existing.isHandshaking() -> {
                    if (!isHandshakeStale(existing, now)) {
                        return null
                    }
                    Log.d(TAG, "Restarting stale handshake with $peerID")
                    removeSession(peerID)
                }
                else -> {
                    removeSession(peerID)
                }
            }
        }
        
        // Create new session as initiator
        val session = createSession(peerID, isInitiator = true)
        addSession(peerID, session)
        
        try {
            val msg = session.startHandshake()
            retries.onHandshakeStarted(peerID, retryOnTimeout)
            sweeper.ensureScheduled()
            return msg
        } catch (e: Exception) {
            if (sessions.remove(peerID, session)) session.destroy()
            retries.setRetryOnTimeout(peerID, false)
            throw e
        }
    }

    /**
     * Revalidate an established session with an ordinary XX handshake, without interrupting it.
     * The replacement runs as a candidate while the established session keeps encrypting and
     * decrypting. Only a completed replacement takes over, and the session it replaces still
     * decrypts packets that were in flight under it. If the peer restarted and lost its keys,
     * the replacement completes with it all the same; if the replacement stalls, it expires and
     * the established session stays. Returns null while a replacement handshake for the peer is
     * already in progress, which revalidates the session on its own.
     *
     * @throws NoiseSessionError.SessionNotEstablished when there is no established session.
     */
    @Synchronized
    fun initiateReconnectHandshake(peerID: String): ByteArray? {
        val established = getSession(peerID)
        if (established == null || !established.isEstablished()) {
            throw NoiseSessionError.SessionNotEstablished
        }
        val existingCandidate = responderCandidates[peerID]
        if (existingCandidate != null && existingCandidate.isHandshaking()) {
            if (!isHandshakeStale(existingCandidate, clock())) {
                return null
            }
            if (responderCandidates.remove(peerID, existingCandidate)) {
                existingCandidate.destroy()
            }
        }
        val next = createSession(peerID, isInitiator = true)
        val msg = try {
            next.startHandshake()
        } catch (e: Exception) {
            next.destroy()
            throw e
        }
        responderCandidates.put(peerID, next)?.destroy()
        sweeper.ensureScheduled()
        return msg
    }

    /**
     * Withdraw the reconnect attempt that produced [message1] because it could not be sent. Only
     * that exact attempt is removed: a newer attempt, a responder candidate and the established
     * session are left untouched. Returns whether the attempt was withdrawn.
     */
    @Synchronized
    fun abandonReconnectHandshake(peerID: String, message1: ByteArray): Boolean {
        val candidate = responderCandidates[peerID] ?: return false
        if (!candidate.isInitiatorRole() || !candidate.isHandshaking()) return false
        val sent = candidate.getHandshakeMessage1() ?: return false
        if (!sent.contentEquals(message1)) return false
        if (!responderCandidates.remove(peerID, candidate)) return false
        candidate.destroy()
        return true
    }

    /**
     * Start the single retry owned by [request], or transfer it to a handshake that is already
     * in progress. Returns message 1 to send, or null when nothing should be sent: the request is
     * stale or cancelled, a session was established meanwhile, or another handshake now owns the
     * retry.
     */
    @Synchronized
    fun prepareHandshakeRecovery(request: NoiseHandshakeRecoveryRequest): ByteArray? {
        val peerID = request.peerID
        if (!retries.consume(request)) return null
        val current = getSession(peerID)
        if (current != null) {
            when {
                current.isEstablished() -> return null
                current.isHandshaking() -> {
                    retries.setRetryOnTimeout(peerID, true)
                    return null
                }
                else -> removeSession(peerID)
            }
        }
        val session = createSession(peerID, isInitiator = true)
        addSession(peerID, session)
        return try {
            val msg = session.startHandshake()
            // This is the one retry owned by the request: it may time out but never retries.
            retries.setRetryOnTimeout(peerID, false)
            sweeper.ensureScheduled()
            msg
        } catch (e: Exception) {
            if (sessions.remove(peerID, session)) session.destroy()
            Log.w(TAG, "Failed to start handshake recovery with $peerID: ${e.message}")
            null
        }
    }

    /** Drop [request] without starting a handshake, for example because the peer is gone. */
    fun cancelHandshakeRecovery(request: NoiseHandshakeRecoveryRequest) {
        retries.consume(request)
    }
    
    /**
     * Handle incoming handshake message
     */
    fun processHandshakeMessage(peerID: String, message: ByteArray): ByteArray? {
        return processHandshakeMessageWithResult(peerID, message).response
    }

    fun processHandshakeMessageWithResult(
        peerID: String,
        message: ByteArray
    ): NoiseHandshakeProcessingResult {
        var establishedRemoteKey: ByteArray? = null
        var establishedCallback: ((String, ByteArray) -> Unit)? = null
        var failedException: Exception? = null
        var failedCallback: ((String, Throwable) -> Unit)? = null
        var result: NoiseHandshakeProcessingResult? = null

        synchronized(this) {
            var activeSession: NoiseSession? = null
            var isReplacementCandidate = false
            var establishedSessionToken: ByteArray? = null
            var response: ByteArray? = null

            try {
                val now = clock()
                val existingCandidate = responderCandidates[peerID]
                if (existingCandidate != null) {
                    activeSession = if (message.size == HANDSHAKE_MESSAGE_1_SIZE) {
                        if (existingCandidate.isInitiatorRole()) {
                            // A timed-out attempt never wins the tie-break, even before the sweep
                            // removes it: its message 1 is gone, so refusing the peer's would stall both.
                            val shouldYield = localPeerID > peerID || isHandshakeStale(existingCandidate, now)
                            if (!shouldYield) {
                                result = NoiseHandshakeProcessingResult(
                                    response = null,
                                    establishedNow = false
                                )
                                return@synchronized
                            }
                            Log.d(TAG, "Replacement collision with $peerID; yielding to responder")
                        }
                        responderCandidates.remove(peerID, existingCandidate)
                        existingCandidate.destroy()
                        createSession(peerID, isInitiator = false).also {
                            responderCandidates[peerID] = it
                        }
                    } else {
                        existingCandidate
                    }
                    isReplacementCandidate = true
                } else {
                    var session = getSession(peerID)

                    // Collision handling: both sides initiated and we received message 1.
                    if (session != null &&
                        session.isHandshaking() &&
                        session.isInitiatorRole() &&
                        message.size == HANDSHAKE_MESSAGE_1_SIZE
                    ) {
                        val shouldYield = localPeerID > peerID || isHandshakeStale(session, now)
                        if (shouldYield) {
                            Log.d(TAG, "Handshake collision with $peerID; yielding to responder")
                            if (sessions.remove(peerID, session)) session.destroy()
                            session = null
                        } else {
                            result = NoiseHandshakeProcessingResult(response = null, establishedNow = false)
                            return@synchronized
                        }
                    }

                    activeSession = when {
                        session == null -> {
                            createSession(peerID, isInitiator = false).also { sessions[peerID] = it }
                        }
                        session.isEstablished() -> {
                            isReplacementCandidate = true
                            createSession(peerID, isInitiator = false).also {
                                responderCandidates[peerID] = it
                            }
                        }
                        session.isHandshaking() &&
                            !session.isInitiatorRole() &&
                            message.size == HANDSHAKE_MESSAGE_1_SIZE -> {
                            // A restarted responder handshake can replace an incomplete session because
                            // there is no working transport state to preserve.
                            if (sessions.remove(peerID, session)) session.destroy()
                            createSession(peerID, isInitiator = false).also { sessions[peerID] = it }
                        }
                        else -> session
                    }
                }

                val session = activeSession ?: throw NoiseSessionError.InvalidState

                response = session.processHandshakeMessage(message)

                if (session.isHandshaking()) {
                    sweeper.ensureScheduled()
                }

                if (session.isEstablished()) {
                    val remoteStaticKey = session.getRemoteStaticPublicKey()
                        ?: throw NoiseSessionError.HandshakeFailed
                    val derivedPeerID = NoisePeerIdentity.derivePeerID(remoteStaticKey)
                    if (!NoisePeerIdentity.matchesClaimedPeerID(peerID, remoteStaticKey)) {
                        throw NoiseSessionError.PeerIdentityMismatch(peerID, derivedPeerID)
                    }

                    val sessionToken = session.getHandshakeHash()
                        ?.takeIf { it.size == SESSION_TOKEN_SIZE && it.any { byte -> byte != 0.toByte() } }
                        ?: throw NoiseSessionError.HandshakeFailed

                    if (isReplacementCandidate) {
                        responderCandidates.remove(peerID, session)
                        if (table.promoteReplacement(peerID, session, clock())) sweeper.ensureScheduled()
                    }

                    establishedRemoteKey = remoteStaticKey
                    establishedSessionToken = sessionToken
                    establishedCallback = onSessionEstablished
                    retries.clear(peerID)
                }
            } catch (e: Exception) {
                val session = activeSession
                if (session != null) {
                    if (isReplacementCandidate) {
                        responderCandidates.remove(peerID, session)
                    } else {
                        sessions.remove(peerID, session)
                        retries.setRetryOnTimeout(peerID, false)
                    }
                    session.destroy()
                }
                Log.e(TAG, "Handshake failed with $peerID: ${e.message}")
                failedException = e
                failedCallback = onSessionFailed
                return@synchronized
            }

            result = NoiseHandshakeProcessingResult(
                response = response,
                establishedNow = establishedRemoteKey != null,
                authenticatedRemoteStaticKey = establishedRemoteKey?.clone(),
                authenticatedSessionToken = establishedSessionToken?.clone()
            )
        }

        failedException?.let { err ->
            runCatching { failedCallback?.invoke(peerID, err) }
            throw err
        }

        establishedRemoteKey?.let { key ->
            establishedCallback?.invoke(peerID, key)
        }
        return checkNotNull(result)
    }

    private fun createSession(peerID: String, isInitiator: Boolean): NoiseSession = NoiseSession(
        peerID = peerID,
        isInitiator = isInitiator,
        localStaticPrivateKey = localStaticPrivateKey,
        localStaticPublicKey = localStaticPublicKey,
        clock = clock
    )

    private fun isHandshakeStale(session: NoiseSession, nowMs: Long): Boolean {
        val lastActivity = session.getLastHandshakeActivityMs() ?: session.getHandshakeStartMs()
        if (lastActivity == null) return false
        return (nowMs - lastActivity) > HANDSHAKE_TIMEOUT_MS
    }

    /**
     * Actively expire handshakes that stopped progressing (lost response, abandoned
     * replacement candidates) and replaced sessions past their lifetime. The live established
     * sessions are never touched here.
     */
    fun cleanupStaleHandshakes() {
        val (timedOutPeers, recoveries) = expireStaleHandshakes(clock())
        val failureHandler = onSessionFailed
        if (failureHandler != null) {
            timedOutPeers.forEach { peerID ->
                runCatching { failureHandler(peerID, NoiseSessionError.HandshakeTimeout) }
            }
        }
        val handler = onHandshakeRecoveryRequired ?: return
        recoveries.forEach { request -> runCatching { handler(request) } }
    }

    @Synchronized
    private fun expireStaleHandshakes(nowMs: Long): Pair<List<String>, List<NoiseHandshakeRecoveryRequest>> {
        val timedOutPeers = mutableListOf<String>()
        val recoveries = mutableListOf<NoiseHandshakeRecoveryRequest>()
        sessions.entries.toList().forEach { (peerID, session) ->
            if (session.isHandshaking() && isHandshakeStale(session, nowMs)) {
                Log.d(TAG, "Expiring stale handshake with $peerID")
                if (sessions.remove(peerID, session)) {
                    session.destroy()
                    timedOutPeers += peerID
                    retries.requestRecoveryIfOwed(peerID)?.let { recoveries += it }
                }
            }
        }
        responderCandidates.entries.toList().forEach { (peerID, session) ->
            if (session.isHandshaking() && isHandshakeStale(session, nowMs)) {
                Log.d(TAG, "Expiring stale replacement candidate for $peerID")
                if (responderCandidates.remove(peerID, session)) {
                    session.destroy()
                }
            }
        }
        table.previous.removeExpired(nowMs)
        return timedOutPeers to recoveries
    }
    
    /**
     * SIMPLIFIED: Encrypt data
     */
    @Synchronized
    fun encrypt(data: ByteArray, peerID: String): ByteArray {
        val session = getSession(peerID) ?: throw IllegalStateException("No session found for $peerID")
        if (!session.isEstablished()) {
            throw IllegalStateException("Session not established with $peerID")
        }
        return session.encrypt(data)
    }

    /** Encrypt only if the exact generation that authorized the operation is still active. */
    @Synchronized
    fun encryptForSession(
        data: ByteArray,
        peerID: String,
        expectedSession: AuthenticatedNoiseSession
    ): ByteArray {
        val session = getSession(peerID) ?: throw NoiseSessionError.SessionNotFound
        if (!session.isEstablished()) throw NoiseSessionError.SessionNotEstablished
        val current = authenticatedSession(session) ?: throw NoiseSessionError.SessionNotEstablished
        if (current != expectedSession) throw NoiseSessionError.SessionGenerationChanged
        return session.encrypt(data)
    }
    
    /**
     * SIMPLIFIED: Decrypt data
     */
    fun decrypt(encryptedData: ByteArray, peerID: String): ByteArray =
        decryptWithSession(encryptedData, peerID).plaintext

    /**
     * Decrypt with the live session or, for a packet sent before the peer switched to it, with the
     * session it replaced. The result names the session that decrypted it, so a packet from the
     * replaced session never passes as the live generation. A failed attempt leaves both sessions'
     * replay state unchanged.
     */
    @Synchronized
    fun decryptWithSession(encryptedData: ByteArray, peerID: String): NoiseDecryptionResult {
        val session = getSession(peerID)
        if (session == null) {
            Log.e(TAG, "No session found for $peerID when trying to decrypt")
            throw IllegalStateException("No session found for $peerID")
        }
        if (!session.isEstablished()) {
            Log.e(TAG, "Session not established with $peerID when trying to decrypt")
            throw IllegalStateException("Session not established with $peerID")
        }
        val (plaintext, decryptedBy) = try {
            session.decrypt(encryptedData) to session
        } catch (e: Exception) {
            table.previous.decrypt(encryptedData, peerID, clock()) ?: throw e
        }
        val authenticatedSession = authenticatedSession(decryptedBy)
            ?: throw IllegalStateException("Established session for $peerID has no channel binding")
        return NoiseDecryptionResult(plaintext, authenticatedSession)
    }

    /**
     * Check if session is established with peer
     */
    fun hasEstablishedSession(peerID: String): Boolean {
        return getSession(peerID)?.isEstablished() ?: false
    }
    
    /**
     * Get session state for a peer (for UI state display)
     */
    fun getSessionState(peerID: String): NoiseSession.NoiseSessionState {
        return getSession(peerID)?.getState() ?: NoiseSession.NoiseSessionState.Uninitialized
    }
    
    /**
     * Get remote static public key for a peer (if session established)
     */
    fun getRemoteStaticKey(peerID: String): ByteArray? =
        getAuthenticatedSession(peerID)?.remoteStaticKey

    @Synchronized
    fun getAuthenticatedSession(peerID: String): AuthenticatedNoiseSession? {
        val session = getSession(peerID) ?: return null
        if (!session.isEstablished()) return null
        return authenticatedSession(session)
    }

    /** Execute a state transition while preventing replacement/removal of the expected session. */
    @Synchronized
    fun withAuthenticatedSession(
        peerID: String,
        expectedSession: AuthenticatedNoiseSession,
        action: () -> Boolean
    ): Boolean {
        val session = getSession(peerID) ?: return false
        if (!session.isEstablished()) return false
        if (authenticatedSession(session) != expectedSession) return false
        return action()
    }
    
    /**
     * Get handshake hash for channel binding (if session established)
     */
    fun getHandshakeHash(peerID: String): ByteArray? {
        return getAuthenticatedSession(peerID)?.sessionToken
    }

    private fun authenticatedSession(session: NoiseSession): AuthenticatedNoiseSession? {
        val remoteStaticKey = session.getRemoteStaticPublicKey()?.takeIf { it.size == 32 } ?: return null
        val sessionToken = session.getHandshakeHash()?.takeIf {
            it.size == SESSION_TOKEN_SIZE && it.any { byte -> byte != 0.toByte() }
        } ?: return null
        return AuthenticatedNoiseSession(remoteStaticKey, sessionToken)
    }
    
    /**
     * Get sessions that need rekeying based on time or message count
     */
    fun getSessionsNeedingRekey(): List<String> {
        return sessions.entries
            .filter { (_, session) -> 
                session.isEstablished() && session.needsRekey()
            }
            .map { it.key }
    }
    
    /**
     * Get debug information
     */
    fun getDebugInfo(): String = table.getDebugInfo()

    /**
     * Shutdown manager and clean up all sessions
     */
    @Synchronized
    fun shutdown() {
        sweeper.shutdown()
        table.destroyAll()
        retries.clearAll()
        Log.d(TAG, "Noise session manager shut down")
    }
}
