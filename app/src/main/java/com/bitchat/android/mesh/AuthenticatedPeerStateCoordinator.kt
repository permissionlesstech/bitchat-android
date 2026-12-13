package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.util.toHexString
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.RotatingPresence
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal interface AuthenticatedPeerStateStore {
    fun load(fingerprint: String): AuthenticatedPeerState?
    fun persist(
        fingerprint: String,
        state: AuthenticatedPeerState,
        onCommitted: () -> Unit
    ): Boolean
    fun isPrivateMediaPinned(fingerprint: String): Boolean
}

internal class SecureAuthenticatedPeerStateStore(context: Context) : AuthenticatedPeerStateStore {
    private val identityState = SecureIdentityStateManager(context.applicationContext)

    override fun load(fingerprint: String): AuthenticatedPeerState? =
        identityState.getAuthenticatedPeerState(fingerprint)

    override fun persist(
        fingerprint: String,
        state: AuthenticatedPeerState,
        onCommitted: () -> Unit
    ): Boolean = identityState.storeAuthenticatedPeerState(fingerprint, state, onCommitted)

    override fun isPrivateMediaPinned(fingerprint: String): Boolean =
        identityState.isPrivateMediaCapable(fingerprint)
}

internal sealed interface AuthenticatedPeerStateStatus {
    data object Missing : AuthenticatedPeerStateStatus
    data object Awaiting : AuthenticatedPeerStateStatus
    data object TimedOut : AuthenticatedPeerStateStatus
    data class Proven(val state: AuthenticatedPeerState) : AuthenticatedPeerStateStatus
}

/** Fresh, generation-scoped authenticated peer-state exchange for Noise payload 0x21. */
internal class AuthenticatedPeerStateCoordinator(
    private val scope: CoroutineScope,
    private val authenticatedSessionProvider: (String) -> AuthenticatedNoiseSession?,
    private val withAuthenticatedSession: (
        String,
        AuthenticatedNoiseSession,
        () -> Boolean
    ) -> Boolean,
    private val store: AuthenticatedPeerStateStore,
    private val localStateProvider: () -> AuthenticatedPeerState,
    private val applyAuthenticatedState: (String, ByteArray, AuthenticatedPeerState) -> Unit,
    private val sendState: (String, AuthenticatedPeerState, AuthenticatedNoiseSession) -> Boolean,
    private val onResolution: (String) -> Unit,
    private val proofTimeoutMs: Long = 5_000L,
    private val verifyPresence: (ByteArray, ByteArray, ByteArray) -> RotatingPresence? = { _, _, _ -> null },
    private val currentLinkOwner: (String, String) -> String? = { _, _ -> null },
    private val sendToLink: (String, String, BitchatPacket) -> Boolean = { _, _, _ -> false },
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private data class DirectLink(val address: String, val id: String)

    private class SessionState(
        val authenticatedSession: AuthenticatedNoiseSession,
        val fingerprint: String,
        var status: AuthenticatedPeerStateStatus,
        var echoSent: Boolean,
        var timeoutJob: Job? = null,
        var directLink: DirectLink? = null,
        var presence: RotatingPresence? = null,
        var remoteBinding: ByteArray? = null,
        var observedEpoch: UInt? = null,
        var offeredEpoch: UInt? = null,
        var sentEpoch: UInt? = null
    )

    private val lock = Any()
    private val sessions = ConcurrentHashMap<String, SessionState>()

    fun onSessionAuthenticated(
        peerID: String,
        authenticatedRemoteStatic: ByteArray,
        authenticatedSessionToken: ByteArray,
        directRelayAddress: String? = null,
        ingressLinkID: String? = null
    ) {
        if (!NoisePeerIdentity.matchesClaimedPeerID(peerID, authenticatedRemoteStatic)) return
        if (authenticatedSessionToken.size != 32 ||
            authenticatedSessionToken.all { it == 0.toByte() }
        ) return
        val authenticatedSession = AuthenticatedNoiseSession(
            authenticatedRemoteStatic.copyOf(),
            authenticatedSessionToken.copyOf()
        )
        val link = if (!directRelayAddress.isNullOrEmpty() && !ingressLinkID.isNullOrEmpty()) {
            DirectLink(directRelayAddress, ingressLinkID)
        } else null
        ensureSession(peerID, authenticatedSession, link)
    }

    /** Install one watchdog/exchange for this exact live generation, without resetting it. */
    private fun ensureSession(
        peerID: String,
        authenticatedSession: AuthenticatedNoiseSession,
        directLink: DirectLink? = null
    ): SessionState? {
        val authenticatedRemoteStatic = authenticatedSession.remoteStaticKey
        if (!NoisePeerIdentity.matchesClaimedPeerID(peerID, authenticatedRemoteStatic)) return null
        if (authenticatedSession.sessionToken.size != 32 ||
            authenticatedSession.sessionToken.all { it == 0.toByte() }
        ) return null
        // Ignore a delayed callback or policy snapshot if a later generation is already active.
        if (authenticatedSessionProvider(peerID) != authenticatedSession) return null
        val session = SessionState(
            authenticatedSession = authenticatedSession,
            fingerprint = fingerprint(authenticatedRemoteStatic),
            status = AuthenticatedPeerStateStatus.Awaiting,
            echoSent = false,
            directLink = directLink
        )
        val installed = withAuthenticatedSession(peerID, authenticatedSession) {
            synchronized(lock) {
                val existing = sessions[peerID]
                if (existing?.authenticatedSession == authenticatedSession) {
                    // A policy read may have adopted the session before its handshake callback.
                    if (existing.directLink == null) existing.directLink = directLink
                    return@synchronized false
                }
                sessions.put(peerID, session)?.timeoutJob?.cancel()
                true
            }
        }
        if (!installed) return synchronized(lock) { sessions[peerID] }

        // Emit for every authenticated generation/rekey. Failure does not relax the watchdog.
        offerLocalState(peerID, authenticatedSession)

        val timeout = scope.launch {
            delay(proofTimeoutMs)
            val resolved = synchronized(lock) {
                val current = sessions[peerID]
                if (current !== session || current.status !is AuthenticatedPeerStateStatus.Awaiting) {
                    false
                } else {
                    current.status = AuthenticatedPeerStateStatus.TimedOut
                    true
                }
            }
            if (resolved) onResolution(peerID)
        }
        synchronized(lock) {
            if (sessions[peerID] === session && session.status is AuthenticatedPeerStateStatus.Awaiting) {
                session.timeoutJob = timeout
            } else {
                timeout.cancel()
            }
        }
        return session
    }

    /** Accept the first valid proof for this generation; repeated equal proofs are idempotent. */
    fun receive(
        peerID: String,
        state: AuthenticatedPeerState,
        decryptedSession: AuthenticatedNoiseSession
    ): Boolean {
        val remoteStatic = decryptedSession.remoteStaticKey
        if (!NoisePeerIdentity.matchesClaimedPeerID(peerID, remoteStatic)) return false
        if (decryptedSession.sessionToken.size != 32 ||
            decryptedSession.sessionToken.all { it == 0.toByte() }
        ) return false
        val currentFingerprint = fingerprint(remoteStatic)
        // The signed alias changes hourly. It must never enter durable pins or proof equality.
        val proof = state.copy(rotationBinding = null)

        var shouldEcho = false
        var echoSession: AuthenticatedNoiseSession? = null
        val accepted = withAuthenticatedSession(peerID, decryptedSession) {
            synchronized(lock) {
                val current = sessions[peerID] ?: return@synchronized false
                if (current.fingerprint != currentFingerprint ||
                    current.authenticatedSession != decryptedSession
                ) return@synchronized false
                val proven = current.status as? AuthenticatedPeerStateStatus.Proven
                if (proven != null) return@synchronized proven.state == proof
                try {
                    // Persist before publishing the replacement Ed key in memory, so a restart
                    // cannot reopen copied-static first-announce poisoning. The Noise manager
                    // lease prevents this generation from being replaced during the transition.
                    if (!store.persist(currentFingerprint, proof) {
                            // Publish while the persistence epoch lock is still held. A panic wipe
                            // can therefore happen before both operations or after both, never between.
                            applyAuthenticatedState(peerID, remoteStatic, proof)
                        }
                    ) return@synchronized false
                    current.timeoutJob?.cancel()
                    current.status = AuthenticatedPeerStateStatus.Proven(proof)
                    if (!current.echoSent) {
                        current.echoSent = true
                        shouldEcho = true
                        echoSession = current.authenticatedSession
                    }
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
        if (!accepted) return false
        if (shouldEcho) {
            val exactSession = echoSession ?: return false
            offerLocalState(peerID, exactSession)
        }
        state.rotationBinding?.let { binding ->
            acceptBinding(peerID, decryptedSession, binding, proof.signingPublicKey)
        }
        onResolution(peerID)
        return true
    }

    private fun offerLocalState(peerID: String, expected: AuthenticatedNoiseSession, periodic: Boolean = false) {
        val local = runCatching { localStateProvider() }.getOrNull() ?: return
        val epoch = local.rotationBinding?.let { ByteBuffer.wrap(it).int.toUInt() }
        synchronized(lock) {
            val session = sessions[peerID]?.takeIf { it.authenticatedSession == expected } ?: return
            val newer = epoch != null && (session.offeredEpoch?.let { epoch > it } ?: true)
            if (periodic && !newer) return
            if (newer) session.offeredEpoch = epoch
        }
        // sendState encrypts for this exact Noise generation, including on periodic offers.
        runCatching { sendState(peerID, local, expected) }
    }

    private fun acceptBinding(
        peerID: String,
        expected: AuthenticatedNoiseSession,
        binding: ByteArray,
        signingKey: ByteArray
    ) {
        val epoch = ByteBuffer.wrap(binding).int.toUInt()
        val session = synchronized(lock) {
            val current = sessions[peerID]?.takeIf { it.authenticatedSession == expected } ?: return
            if (current.presence?.let { epoch <= it.epoch } == true) return
            current
        }
        val verified = runCatching {
            verifyPresence(binding, expected.remoteStaticKey, signingKey)
        }.getOrNull() ?: return
        if (verified.epoch != epoch) return
        val installed = withAuthenticatedSession(peerID, expected) {
            synchronized(lock) {
                if (sessions[peerID] !== session || session.status !is AuthenticatedPeerStateStatus.Proven ||
                    session.presence?.let { epoch <= it.epoch } == true
                ) return@synchronized false
                session.presence = verified
                session.remoteBinding = binding.copyOf()
                true
            }
        }
        if (installed) {
            // An incoming rollover can beat the local announce tick.
            refreshLocalOffer(peerID, session)
            sendPresence(peerID, session)
        }
    }

    private fun refreshLocalOffer(peerID: String, session: SessionState) {
        val epoch = RotatingPresence.epochAt(nowMs())
        if (synchronized(lock) { session.offeredEpoch?.let { epoch <= it } == true }) return
        offerLocalState(peerID, session.authenticatedSession, periodic = true)
        // Their clock may already have rolled over. Rebuild our outgoing
        // tag using their last valid proof without reopening replay admission.
        val (binding, signingKey) = synchronized(lock) {
            val current = session.presence ?: return
            if (RotatingPresence.epochAt(current.outgoing.timestamp.toLong()) == epoch) return
            val proof = (session.status as? AuthenticatedPeerStateStatus.Proven)?.state ?: return
            (session.remoteBinding ?: return) to proof.signingPublicKey
        }
        val updated = verifyPresence(binding, session.authenticatedSession.remoteStaticKey, signingKey) ?: return
        synchronized(lock) {
            if (sessions[peerID] === session && session.remoteBinding === binding) session.presence = updated
        }
    }

    private fun sendPresence(peerID: String, session: SessionState) {
        val link = synchronized(lock) { session.directLink } ?: return
        if (currentLinkOwner(link.address, link.id) != peerID) return
        val packet = synchronized(lock) {
            val presence = session.presence ?: return
            val localEpoch = RotatingPresence.epochAt(nowMs())
            if (sessions[peerID] !== session || session.offeredEpoch != localEpoch ||
                session.sentEpoch?.let { localEpoch <= it } == true ||
                RotatingPresence.epochAt(presence.outgoing.timestamp.toLong()) != localEpoch
            ) return
            session.sentEpoch = localEpoch
            presence.outgoing
        }
        // The transport checks the exact link generation again at write time. Never fall back
        // to a peer route, a broadcast or the bridge when a best-effort write fails.
        if (authenticatedSessionProvider(peerID) == session.authenticatedSession) {
            runCatching { sendToLink(link.address, link.id, packet) }
        }
    }

    /** Called only from a raw transport ingress. The alias is never used to find a peer. */
    fun observePresence(address: String?, linkID: String?, packet: BitchatPacket): Boolean {
        if (address == null || linkID == null) return false
        val peerID = currentLinkOwner(address, linkID) ?: return false
        val session = synchronized(lock) {
            sessions[peerID]?.takeIf { it.directLink == DirectLink(address, linkID) && it.presence != null }
        } ?: return false
        return withAuthenticatedSession(peerID, session.authenticatedSession) {
            synchronized(lock) {
                val presence = session.presence ?: return@synchronized false
                if (sessions[peerID] !== session || session.status !is AuthenticatedPeerStateStatus.Proven ||
                    session.observedEpoch == presence.epoch || !presence.matches(packet, nowMs())
                ) return@synchronized false
                session.observedEpoch = presence.epoch
                true
            }
        }
    }

    /** Piggyback on existing announce ticks, without signing every tick or probing legacy peers. */
    fun reofferRotationBindings() {
        val epoch = RotatingPresence.epochAt(nowMs())
        sessions.forEach { (peerID, session) ->
            val link = synchronized(lock) {
                if (session.status !is AuthenticatedPeerStateStatus.Proven || session.presence == null) {
                    return@forEach
                }
                session.directLink
            } ?: return@forEach
            if (currentLinkOwner(link.address, link.id) != peerID ||
                authenticatedSessionProvider(peerID) != session.authenticatedSession
            ) return@forEach
            if (synchronized(lock) { session.offeredEpoch?.let { epoch > it } == true }) {
                refreshLocalOffer(peerID, session)
            }
            // Direct-link verification may have completed after the first encrypted proof.
            sendPresence(peerID, session)
        }
    }

    fun status(
        peerID: String,
        authenticatedSession: AuthenticatedNoiseSession
    ): AuthenticatedPeerStateStatus {
        ensureSession(peerID, authenticatedSession)
        val currentFingerprint = fingerprint(authenticatedSession.remoteStaticKey)
        return synchronized(lock) {
            sessions[peerID]?.takeIf {
                it.fingerprint == currentFingerprint &&
                    it.authenticatedSession == authenticatedSession
            }?.status
                ?: AuthenticatedPeerStateStatus.Missing
        }
    }

    fun persistedSigningKeyFor(noisePublicKey: ByteArray): ByteArray? {
        if (noisePublicKey.size != 32) return null
        return store.load(fingerprint(noisePublicKey))?.signingPublicKey?.copyOf()
    }

    fun isPrivateMediaPinned(peerID: String): Boolean {
        val authenticatedSession = authenticatedSessionProvider(peerID) ?: return false
        return store.isPrivateMediaPinned(fingerprint(authenticatedSession.remoteStaticKey))
    }

    fun clear(peerID: String) {
        synchronized(lock) { sessions.remove(peerID)?.timeoutJob?.cancel() }
    }

    fun clearAll() {
        synchronized(lock) {
            sessions.values.forEach { it.timeoutJob?.cancel() }
            sessions.clear()
        }
    }

    private fun fingerprint(publicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(publicKey)
            .toHexString()
}
