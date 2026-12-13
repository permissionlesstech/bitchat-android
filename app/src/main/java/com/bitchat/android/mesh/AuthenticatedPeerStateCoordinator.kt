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

/** An offer may only leave via this link. Completion follows release of its GATT slot. */
internal class DirectStateWrite(val address: String, val id: String, val complete: (Boolean) -> Unit)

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
    private val localStateProvider: (Boolean) -> AuthenticatedPeerState,
    private val applyAuthenticatedState: (String, ByteArray, AuthenticatedPeerState) -> Unit,
    private val sendState: (String, AuthenticatedPeerState, AuthenticatedNoiseSession, DirectStateWrite?) -> Boolean,
    private val onResolution: (String) -> Unit,
    private val proofTimeoutMs: Long = 5_000L,
    private val verifyPresence: (ByteArray, ByteArray, ByteArray) -> RotatingPresence? = { _, _, _ -> null },
    private val currentLinkOwner: (String, String) -> String? = { _, _ -> null },
    private val sendToLink: (String, String, BitchatPacket) -> Boolean = { _, _, _ -> false },
    private val rotationEnabled: Boolean = RotatingPresence.enabled,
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
        var pendingOffer: Any? = null,
        var sendingHint: Boolean = false,
        var retry: Job? = null,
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
        var attached = false
        val installed = withAuthenticatedSession(peerID, authenticatedSession) {
            synchronized(lock) {
                val existing = sessions[peerID]
                if (existing?.authenticatedSession == authenticatedSession) {
                    // A policy read may have adopted the session before its handshake callback.
                    if (existing.directLink == null && directLink != null) {
                        existing.directLink = directLink
                        attached = true
                    }
                    return@synchronized false
                }
                sessions.put(peerID, session)?.cancel()
                true
            }
        }
        if (!installed) {
            if (rotationEnabled && attached) offerLocalState(peerID, authenticatedSession, periodic = true)
            return synchronized(lock) { sessions[peerID] }
        }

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
        decryptedSession: AuthenticatedNoiseSession,
        relayAddress: String? = null,
        ingressLinkID: String? = null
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
            val session = synchronized(lock) { sessions[peerID] }
            val link = session?.let { liveLink(peerID, it) }
            if (link != null && link.address == relayAddress && link.id == ingressLinkID) {
                acceptBinding(peerID, decryptedSession, binding, proof.signingPublicKey)
            } else {
                PresenceTrial.log(null, "binding-wrong-link")
            }
        }
        onResolution(peerID)
        return true
    }

    private fun liveLink(peerID: String, session: SessionState): DirectLink? {
        if (!rotationEnabled) return null
        val link = synchronized(lock) { session.directLink.takeIf { sessions[peerID] === session } } ?: return null
        return link.takeIf {
            currentLinkOwner(it.address, it.id) == peerID &&
                authenticatedSessionProvider(peerID) == session.authenticatedSession
        }
    }

    private fun offerLocalState(peerID: String, expected: AuthenticatedNoiseSession, periodic: Boolean = false) {
        val session = synchronized(lock) { sessions[peerID]?.takeIf { it.authenticatedSession == expected } } ?: return
        val link = liveLink(peerID, session)
        if (periodic && link == null) return
        val local = runCatching { localStateProvider(link != null) }.getOrNull() ?: return
        val binding = local.rotationBinding
        if (link == null || binding == null) {
            if (!periodic) runCatching { sendState(peerID, local.copy(rotationBinding = null), expected, null) }
            return
        }
        val epoch = ByteBuffer.wrap(binding).int.toUInt()
        val token = Any()
        synchronized(lock) {
            if (sessions[peerID] !== session || session.pendingOffer != null ||
                session.offeredEpoch?.let { it > epoch || (periodic && it == epoch) } == true
            ) return
            session.pendingOffer = token
        }

        // A fast GATT callback can race the return from sendState. Require BOTH admission
        // and completion and never let an old callback clear a replacement write.
        var admitted: Boolean? = null
        var completed: Boolean? = null
        fun update(admission: Boolean? = null, completion: Boolean? = null) {
            val sent = synchronized(lock) {
                if (sessions[peerID] !== session || session.pendingOffer !== token) return
                if (admission != null) admitted = admission
                if (completion != null) completed = completion
                val ok = (admitted ?: return) && (completed ?: return)
                session.pendingOffer = null
                if (ok) session.offeredEpoch = epoch
                ok
            }
            PresenceTrial.log(epoch, if (sent) "binding-sent" else "binding-not-admitted")
            if (sent) sendPresence(peerID, session) else scheduleRetry(peerID, session)
        }
        val direct = DirectStateWrite(link.address, link.id) { update(completion = it) }
        val accepted = runCatching { sendState(peerID, local, expected, direct) }.getOrDefault(false)
        update(admission = accepted)
        if (!accepted && !periodic) {
            // A short ATT payload must not disable the ordinary capability exchange.
            runCatching { sendState(peerID, local.copy(rotationBinding = null), expected, null) }
        }
    }

    // An initial offer often meets M3 still occupying the link. Bound retries even when
    // both peers are waiting on the first offer, and never retain an encrypted frame.
    private fun scheduleRetry(peerID: String, session: SessionState) {
        synchronized(lock) {
            if (sessions[peerID] !== session || session.retry?.isActive == true) return
            session.retry = scope.launch {
                for (backoff in listOf(200L, 600L, 1_500L)) {
                    delay(backoff)
                    if (liveLink(peerID, session) == null) return@launch
                    refreshLocalOffer(peerID, session)
                    sendPresence(peerID, session)
                    synchronized(lock) {
                        if (session.offeredEpoch == RotatingPresence.epochAt(nowMs()) &&
                            (session.presence == null || session.sentEpoch == session.offeredEpoch)
                        ) return@launch
                    }
                }
            }
        }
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
        }.getOrNull()
        if (verified?.epoch != epoch || liveLink(peerID, session) == null) {
            PresenceTrial.log(epoch, "binding-rejected")
            return
        }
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
            PresenceTrial.log(epoch, "binding-accepted")
            // An incoming rollover can beat the local announce tick.
            refreshLocalOffer(peerID, session)
            sendPresence(peerID, session)
        }
    }

    private fun refreshLocalOffer(peerID: String, session: SessionState) {
        val epoch = RotatingPresence.epochAt(nowMs())
        if (synchronized(lock) { session.pendingOffer == null && session.offeredEpoch?.let { epoch <= it } != true }) {
            offerLocalState(peerID, session.authenticatedSession, periodic = true)
        }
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
        val link = liveLink(peerID, session) ?: return
        val epoch = RotatingPresence.epochAt(nowMs())
        val packet = synchronized(lock) {
            val presence = session.presence ?: return
            if (sessions[peerID] !== session || session.pendingOffer != null || session.sendingHint ||
                session.offeredEpoch != epoch || session.sentEpoch?.let { epoch <= it } == true ||
                RotatingPresence.epochAt(presence.outgoing.timestamp.toLong()) != epoch
            ) return
            session.sendingHint = true
            presence.outgoing
        }
        val sent = runCatching {
            withAuthenticatedSession(peerID, session.authenticatedSession) {
                sendToLink(link.address, link.id, packet)
            }
        }.getOrDefault(false)
        synchronized(lock) {
            session.sendingHint = false
            if (sent) session.sentEpoch = epoch
        }
        PresenceTrial.log(epoch, if (sent) "hint-sent" else "hint-not-admitted")
        if (!sent) scheduleRetry(peerID, session)
    }

    /** The alias is never a routing key. Serialize with the owner's encrypted 0x21. */
    fun enqueuePresence(processor: PacketProcessor, address: String?, linkID: String?, packet: BitchatPacket) {
        if (!rotationEnabled) return
        val owner = if (address != null && linkID != null) currentLinkOwner(address, linkID) else null
        if (owner == null) {
            PresenceTrial.log(null, "hint-no-owner")
            return
        }
        if (!processor.processDirectPresence(owner, packet) {
                observePresence(address, linkID, packet, owner)
            }) PresenceTrial.log(null, "hint-queue-full")
    }

    fun observePresence(address: String?, linkID: String?, packet: BitchatPacket, owner: String? = null): Boolean {
        if (!rotationEnabled || address == null || linkID == null) return false
        val peerID = currentLinkOwner(address, linkID)
        val session = synchronized(lock) {
            if (peerID == null || owner != null && peerID != owner) null
            else sessions[peerID]?.takeIf { it.directLink == DirectLink(address, linkID) }
        }
        if (session == null || peerID == null) {
            PresenceTrial.log(null, "hint-wrong-link")
            return false
        }
        var reason = "hint-stale-session"
        val accepted = withAuthenticatedSession(peerID, session.authenticatedSession) {
            synchronized(lock) {
                val presence = session.presence
                reason = when {
                    sessions[peerID] !== session -> "hint-stale-session"
                    presence == null || session.status !is AuthenticatedPeerStateStatus.Proven -> "hint-no-binding"
                    session.observedEpoch == presence.epoch -> "hint-duplicate"
                    !presence.matches(packet, nowMs()) -> "hint-invalid"
                    else -> {
                        session.observedEpoch = presence.epoch
                        "hint-accepted"
                    }
                }
                reason == "hint-accepted"
            }
        }
        PresenceTrial.log(synchronized(lock) { session.presence?.epoch }, reason)
        return accepted
    }

    /** Retry unadmitted offers and roll over only for a peer that supplied a valid binding. */
    fun reofferRotationBindings() {
        if (!rotationEnabled) return
        sessions.forEach { (peerID, session) ->
            if (liveLink(peerID, session) == null) return@forEach
            if (synchronized(lock) { session.offeredEpoch == null || session.presence != null }) {
                refreshLocalOffer(peerID, session)
                sendPresence(peerID, session)
            }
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

    private fun SessionState.cancel() {
        timeoutJob?.cancel()
        retry?.cancel()
    }

    fun clear(peerID: String) {
        synchronized(lock) { sessions.remove(peerID)?.cancel() }
    }

    fun clearAll() {
        synchronized(lock) {
            sessions.values.forEach { it.cancel() }
            sessions.clear()
        }
    }

    private fun fingerprint(publicKey: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(publicKey)
            .toHexString()
}
