package com.bitchat.android.ui

import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import android.content.Context
import com.bitchat.android.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.VerificationService
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import com.bitchat.android.service.notifications.NotificationManager

/**
 * Confirmation prompt shown before an external `bitchat://verify` deep link starts QR verification.
 */
data class PendingDeepLinkVerification(
    val requestId: String,
    val liveNickname: String,
    val fingerprint: String,
    val isDirectConnection: Boolean,
    val qr: VerificationService.VerificationQR
)

/**
 * Handles QR verification logic and state, extracted from ChatViewModel.
 */
class VerificationHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val getMeshService: () -> MeshService,
    private val identityManager: SecureIdentityStateManager,
    private val state: ChatState,
    private val notificationManager: NotificationManager,
    private val messageManager: MessageManager,
    private val findNoiseKeyByNostrPubkey: (String) -> ByteArray? = {
        FavoritesPersistenceService.shared.findNoiseKey(it)
    },
    private val isUserBlocked: (String) -> Boolean = { false },
    private val isPeerBlocked: (String) -> Boolean = { false },
    private val isNostrPubkeyBlocked: (String) -> Boolean = { false }
) {
    // Helper to get current mesh service (may change after panic clear)
    private val meshService: MeshService
        get() = getMeshService()

    private val _verifiedFingerprints = MutableStateFlow<Set<String>>(emptySet())
    val verifiedFingerprints: StateFlow<Set<String>> = _verifiedFingerprints.asStateFlow()

    private val _pendingDeepLinkVerification = MutableStateFlow<PendingDeepLinkVerification?>(null)
    val pendingDeepLinkVerification: StateFlow<PendingDeepLinkVerification?> =
        _pendingDeepLinkVerification.asStateFlow()

    private val pendingQRVerifications = ConcurrentHashMap<String, PendingVerification>()
    private val _hasUnsentPendingVerifications = MutableStateFlow(false)
    val hasUnsentPendingVerifications: StateFlow<Boolean> = _hasUnsentPendingVerifications.asStateFlow()
    private val lastVerifyNonceByPeer = ConcurrentHashMap<String, ByteArray>()
    private val lastInboundVerifyChallengeAt = ConcurrentHashMap<String, Long>()
    private val lastMutualToastAt = ConcurrentHashMap<String, Long>()

    private fun refreshUnsentPendingState() {
        _hasUnsentPendingVerifications.value = pendingQRVerifications.values.any { !it.sent }
    }

    fun loadVerifiedFingerprints() {
        _verifiedFingerprints.value = identityManager.getVerifiedFingerprints()
    }

    fun isPeerVerified(peerID: String): Boolean {
        if (peerID.startsWith("nostr_") || peerID.startsWith("nostr:")) return false
        val fingerprint = getPeerFingerprintForDisplay(peerID)
        return fingerprint != null && _verifiedFingerprints.value.contains(fingerprint)
    }

    fun isNoisePublicKeyVerified(noisePublicKey: ByteArray): Boolean {
        val fingerprint = fingerprintFromNoiseBytes(noisePublicKey)
        return _verifiedFingerprints.value.contains(fingerprint)
    }

    fun unverifyFingerprint(peerID: String) {
        val fingerprint = meshService.getPeerFingerprint(peerID) ?: return
        identityManager.setVerifiedFingerprint(fingerprint, false)
        val current = _verifiedFingerprints.value.toMutableSet()
        current.remove(fingerprint)
        _verifiedFingerprints.value = current
    }

    fun requestDeepLinkVerification(qr: VerificationService.VerificationQR): Boolean {
        val matched = findConnectedPeerByNoiseHex(qr.noiseKeyHex.lowercase())
        val fingerprint = fingerprintFromNoiseHex(qr.noiseKeyHex)
        if (matched == null || fingerprint == null || isTargetBlocked(matched.first, fingerprint, qr.npub)) {
            dismissDeepLinkVerification()
            return false
        }

        val (peerID, peerInfo) = matched
        _pendingDeepLinkVerification.value = PendingDeepLinkVerification(
            requestId = UUID.randomUUID().toString(),
            liveNickname = resolvePeerDisplayNameForFingerprint(peerID),
            fingerprint = fingerprint,
            isDirectConnection = peerInfo.isDirectConnection,
            qr = qr
        )
        return true
    }

    fun confirmDeepLinkVerification(requestId: String): Boolean {
        val confirmed = _pendingDeepLinkVerification.getAndUpdate { current ->
            if (current?.requestId == requestId) null else current
        }?.takeIf { it.requestId == requestId } ?: return false
        val matched = findConnectedPeerByNoiseHex(confirmed.qr.noiseKeyHex.lowercase()) ?: return false
        if (matched.second.isDirectConnection != confirmed.isDirectConnection) return false
        if (pendingQRVerifications.containsKey(matched.first)) return false
        return beginQRVerification(confirmed.qr)
    }

    fun dismissDeepLinkVerification(requestId: String? = null) {
        _pendingDeepLinkVerification.update { current ->
            if (requestId == null || current?.requestId == requestId) null else current
        }
    }

    fun clearForPanic() {
        dismissDeepLinkVerification()
        pendingQRVerifications.clear()
        _hasUnsentPendingVerifications.value = false
        _verifiedFingerprints.value = emptySet()
        lastVerifyNonceByPeer.clear()
        lastInboundVerifyChallengeAt.clear()
        lastMutualToastAt.clear()
    }

    fun beginQRVerification(qr: VerificationService.VerificationQR): Boolean {
        val peerID = findConnectedPeerByNoiseHex(qr.noiseKeyHex.lowercase())?.first ?: return false
        val fingerprint = fingerprintFromNoiseHex(qr.noiseKeyHex) ?: return false
        if (isTargetBlocked(peerID, fingerprint, qr.npub)) return false

        if (pendingQRVerifications.containsKey(peerID)) return true
        val nonce = ByteArray(16)
        java.security.SecureRandom().nextBytes(nonce)
        val pending = PendingVerification(qr.noiseKeyHex, qr.signKeyHex, qr.npub, nonce, System.currentTimeMillis(), false)
        pendingQRVerifications[peerID] = pending

        if (meshService.getSessionState(peerID) is NoiseSession.NoiseSessionState.Established) {
            meshService.sendVerifyChallenge(peerID, qr.noiseKeyHex, nonce)
            pendingQRVerifications[peerID] = pending.copy(sent = true)
        } else {
            meshService.initiateNoiseHandshake(peerID)
        }
        refreshUnsentPendingState()
        return true
    }

    fun sendPendingVerificationIfNeeded(peerID: String) {
        val pending = pendingQRVerifications[peerID] ?: return
        if (pending.sent) return
        val fingerprint = fingerprintFromNoiseHex(pending.noiseKeyHex)
        if (fingerprint == null || isTargetBlocked(peerID, fingerprint, pending.npub)) {
            pendingQRVerifications.remove(peerID)
            refreshUnsentPendingState()
            return
        }
        meshService.sendVerifyChallenge(peerID, pending.noiseKeyHex, pending.nonceA)
        pendingQRVerifications[peerID] = pending.copy(sent = true)
        refreshUnsentPendingState()
    }

    fun didReceiveVerifyChallenge(peerID: String, payload: ByteArray) {
        scope.launch {
            if (isTargetBlocked(peerID)) return@launch
            val parsed = VerificationService.parseVerifyChallenge(payload) ?: return@launch
            val myNoiseHex = meshService.getStaticNoisePublicKey()?.hexEncodedString()?.lowercase() ?: return@launch
            if (parsed.first.lowercase() != myNoiseHex) return@launch

            val lastNonce = lastVerifyNonceByPeer[peerID]
            if (lastNonce != null && lastNonce.contentEquals(parsed.second)) return@launch
            lastVerifyNonceByPeer[peerID] = parsed.second

            val fp = meshService.getPeerFingerprint(peerID)
            if (fp != null) {
                lastInboundVerifyChallengeAt[fp] = System.currentTimeMillis()
                if (_verifiedFingerprints.value.contains(fp)) {
                    val lastToast = lastMutualToastAt[fp] ?: 0L
                    if (System.currentTimeMillis() - lastToast > 60_000L) {
                        lastMutualToastAt[fp] = System.currentTimeMillis()
                        val name = resolvePeerDisplayNameForFingerprint(peerID)
                        val body = context.getString(R.string.verify_mutual_match_body, name)
                        addVerificationSystemMessage(peerID, context.getString(R.string.verify_mutual_system_message, name))
                        sendVerificationNotification(context.getString(R.string.verify_mutual_match_title), body, peerID)
                    }
                }
            }

            meshService.sendVerifyResponse(peerID, parsed.first, parsed.second)
        }
    }

    fun didReceiveVerifyResponse(peerID: String, payload: ByteArray) {
        scope.launch {
            val resp = VerificationService.parseVerifyResponse(payload) ?: return@launch
            val pending = pendingQRVerifications[peerID] ?: return@launch
            if (!resp.noiseKeyHex.equals(pending.noiseKeyHex, ignoreCase = true)) return@launch
            if (!resp.nonceA.contentEquals(pending.nonceA)) return@launch

            val ok = VerificationService.verifyResponseSignature(
                noiseKeyHex = resp.noiseKeyHex,
                nonceA = resp.nonceA,
                signature = resp.signature,
                signerPublicKeyHex = pending.signKeyHex
            )
            if (!ok) return@launch

            pendingQRVerifications.remove(peerID)
            refreshUnsentPendingState()
            val fp = meshService.getPeerFingerprint(peerID) ?: return@launch
            if (isTargetBlocked(peerID, fingerprintFromNoiseHex(pending.noiseKeyHex) ?: fp, pending.npub)) {
                return@launch
            }
            identityManager.setVerifiedFingerprint(fp, true)
            val current = _verifiedFingerprints.value.toMutableSet()
            current.add(fp)
            _verifiedFingerprints.value = current

            val name = resolvePeerDisplayNameForFingerprint(peerID)
            knownPeerName(peerID)?.let { identityManager.cacheFingerprintNickname(fp, it) }
            val noiseKeyHex = try {
                meshService.getPeerInfo(peerID)?.noisePublicKey?.hexEncodedString()
            } catch (_: Exception) {
                null
            }
            if (noiseKeyHex != null) {
                identityManager.cachePeerNoiseKey(peerID, noiseKeyHex)
                identityManager.cacheNoiseFingerprint(noiseKeyHex, fp)
            }
            addVerificationSystemMessage(peerID, context.getString(R.string.verify_success_system_message, name))
            sendVerificationNotification(context.getString(R.string.verify_success_title), context.getString(R.string.verify_success_body, name), peerID)

            val lastChallenge = lastInboundVerifyChallengeAt[fp] ?: 0L
            if (System.currentTimeMillis() - lastChallenge < 600_000L) {
                val lastToast = lastMutualToastAt[fp] ?: 0L
                if (System.currentTimeMillis() - lastToast > 60_000L) {
                    lastMutualToastAt[fp] = System.currentTimeMillis()
                    val body = context.getString(R.string.verify_mutual_match_body, name)
                    addVerificationSystemMessage(peerID, context.getString(R.string.verify_mutual_system_message, name))
                    sendVerificationNotification(context.getString(R.string.verify_mutual_match_title), body, peerID)
                }
            }
        }
    }

    fun getPeerFingerprintForDisplay(peerID: String): String? {
        val fromMap = state.getPeerFingerprintsValue()[peerID]
        if (fromMap != null) return fromMap
        val hexRegex = Regex("^[0-9a-fA-F]+$")
        return try {
            when {
                ContactIdentityResolver.isContactConversationId(peerID) -> {
                    ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
                }
                peerID.length == 64 && peerID.matches(hexRegex) -> {
                    identityManager.getCachedNoiseFingerprint(peerID)?.let { return it }
                    fingerprintFromNoiseHex(peerID)?.also { identityManager.cacheNoiseFingerprint(peerID, it) }
                }
                peerID.length == 16 && peerID.matches(hexRegex) -> {
                    val meshFp = meshService.getPeerFingerprint(peerID)
                    if (meshFp != null) return meshFp
                    identityManager.getCachedPeerFingerprint(peerID)?.let { return it }
                    identityManager.getCachedNoiseKey(peerID)?.let { noiseHex ->
                        identityManager.getCachedNoiseFingerprint(noiseHex)?.let { return it }
                        return fingerprintFromNoiseHex(noiseHex)?.also { identityManager.cacheNoiseFingerprint(noiseHex, it) }
                    }
                    val favorite = try {
                        FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
                    } catch (_: Exception) {
                        null
                    }
                    favorite?.peerNoisePublicKey?.let { fingerprintFromNoiseBytes(it) }
                }
                peerID.startsWith("nostr_") -> {
                    val pubHex = GeohashAliasRegistry.get(peerID)
                    val noiseKey = pubHex?.let {
                        FavoritesPersistenceService.shared.findNoiseKey(it)
                    }
                    noiseKey?.let {
                        val noiseHex = it.hexEncodedString()
                        identityManager.getCachedNoiseFingerprint(noiseHex) ?: fingerprintFromNoiseBytes(it)
                    }
                }
                peerID.startsWith("nostr:") -> {
                    val prefix = peerID.removePrefix("nostr:").trim().lowercase()
                    if (prefix.isEmpty()) return null
                    val pubHex = GeohashAliasRegistry
                        .snapshot()
                        .values
                        .asSequence()
                        .map { it.lowercase() }
                        .filter { it.startsWith(prefix) }
                        .distinct()
                        .singleOrNull()
                    val noiseKey = pubHex?.let(findNoiseKeyByNostrPubkey)
                    noiseKey?.let {
                        val noiseHex = it.hexEncodedString()
                        identityManager.getCachedNoiseFingerprint(noiseHex) ?: fingerprintFromNoiseBytes(it)
                    }
                }
                else -> {
                    val meshFp = meshService.getPeerFingerprint(peerID)
                    if (meshFp != null) return meshFp
                    identityManager.getCachedPeerFingerprint(peerID)?.let { return it }
                    identityManager.getCachedNoiseKey(peerID)?.let { noiseHex ->
                        identityManager.getCachedNoiseFingerprint(noiseHex)?.let { return it }
                        return fingerprintFromNoiseHex(noiseHex)?.also { identityManager.cacheNoiseFingerprint(noiseHex, it) }
                    }
                    val favorite = try {
                        FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
                    } catch (_: Exception) {
                        null
                    }
                    favorite?.peerNoisePublicKey?.let { fingerprintFromNoiseBytes(it) }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** The name to show for [peerID] anywhere in the app: never an internal ID. */
    fun resolvePeerDisplayNameForFingerprint(peerID: String): String =
        knownPeerName(peerID) ?: unknownPersonLabel(context)

    /**
     * Every source of a person's name in one order: what they announce now, what we saved about
     * them, and last the name on the messages they sent. Null when nobody told us one.
     */
    private fun knownPeerName(peerID: String): String? {
        fun <T> attempt(block: () -> T?): T? = try { block() } catch (_: Exception) { null }
        val contact = attempt { ContactDirectory.resolve(peerID) }
        fun String?.usable(): String? =
            this?.takeIf {
                it.isNotBlank() &&
                    !it.equals("Unknown", ignoreCase = true) &&
                    !it.equals(peerID, ignoreCase = true) &&
                    !it.equals(contact?.meshPeerID, ignoreCase = true)
            }

        state.peerNicknames.value[peerID].usable()?.let { return it }
        attempt { meshService.getPeerInfo(peerID)?.nickname }.usable()?.let { return it }

        contact?.meshPeerID?.let { state.peerNicknames.value[it] }.usable()?.let { return it }
        contact?.displayName.usable()?.let { return it }

        val fingerprint = getPeerFingerprintForDisplay(peerID)
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
        fingerprint?.let { fp ->
            identityManager.getCachedFingerprintNickname(fp).usable()
                // Older versions saved the start of the fingerprint when no name was known.
                ?.takeUnless { it.length == 8 && fp.startsWith(it, ignoreCase = true) }
                ?.let { return it }
        }

        attempt {
            ContactIdentityResolver.bytesFromHex(peerID)
                ?.takeIf { ContactIdentityResolver.isNoiseKeyHex(peerID) }
                ?.let(FavoritesPersistenceService.shared::getFavoriteStatus)
                ?: FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
        }?.peerNickname.usable()?.let { return it }

        val conversationIDs = setOfNotNull(peerID, contact?.conversationID)
        conversationIDs.firstNotNullOfOrNull {
            AppStateStore.privateConversationDisplayNames.value[it].usable()
        }?.let { return it }
        val me = attempt { meshService.myPeerID }
        return conversationIDs.firstNotNullOfOrNull { id ->
            state.privateChats.value[id].orEmpty().lastOrNull {
                it.sender != "system" && it.senderPeerID != me && it.sender != state.nickname.value
            }?.sender.usable()
        }
    }

    fun getMyFingerprint(): String {
        return meshService.getIdentityFingerprint()
    }

    fun verifyFingerprintValue(fingerprint: String) {
        if (fingerprint.isBlank()) return
        identityManager.setVerifiedFingerprint(fingerprint, true)
        val current = _verifiedFingerprints.value.toMutableSet()
        current.add(fingerprint)
        _verifiedFingerprints.value = current
    }

    fun unverifyFingerprintValue(fingerprint: String) {
        if (fingerprint.isBlank()) return
        identityManager.setVerifiedFingerprint(fingerprint, false)
        val current = _verifiedFingerprints.value.toMutableSet()
        current.remove(fingerprint)
        _verifiedFingerprints.value = current
    }

    private fun addVerificationSystemMessage(peerID: String, text: String) {
        val msg = BitchatMessage(
            sender = "system",
            content = text,
            timestamp = Date(),
            isRelay = false,
            isPrivate = true,
            senderPeerID = peerID
        )
        messageManager.addPrivateMessageNoUnread(peerID, msg)
    }

    private fun sendVerificationNotification(title: String, body: String, peerID: String) {
        notificationManager.showVerificationNotification(title, body, peerID)
    }

    private fun findConnectedPeerByNoiseHex(targetNoiseLower: String): Pair<String, PeerInfo>? {
        for (pid in state.getConnectedPeersValue()) {
            val peerInfo = meshService.getPeerInfo(pid) ?: continue
            if (!peerInfo.isConnected) continue
            val noiseKeyHex = peerInfo.noisePublicKey?.hexEncodedString()?.lowercase()
            if (noiseKeyHex == targetNoiseLower) {
                return pid to peerInfo
            }
        }
        return null
    }

    private fun isTargetBlocked(
        peerID: String,
        fingerprint: String? = null,
        npub: String? = null
    ): Boolean {
        if (isPeerBlocked(peerID)) return true
        if (fingerprint != null && isUserBlocked(fingerprint)) return true
        val meshFingerprint = meshService.getPeerFingerprint(peerID)
        if (meshFingerprint != null && isUserBlocked(meshFingerprint)) return true
        val nostrHex = npub?.let(ContactIdentityResolver::nostrPubkeyHex)
        return nostrHex != null && isNostrPubkeyBlocked(nostrHex)
    }

    private fun fingerprintFromNoiseHex(noiseHex: String): String? {
        val bytes = noiseHex.dataFromHexString() ?: return null
        return fingerprintFromNoiseBytes(bytes)
    }

    fun fingerprintFromNoiseBytes(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        return hash.hexEncodedString()
    }

    private data class PendingVerification(
        val noiseKeyHex: String,
        val signKeyHex: String,
        val npub: String?,
        val nonceA: ByteArray,
        val startedAtMs: Long,
        val sent: Boolean
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as PendingVerification

            if (startedAtMs != other.startedAtMs) return false
            if (sent != other.sent) return false
            if (noiseKeyHex != other.noiseKeyHex) return false
            if (signKeyHex != other.signKeyHex) return false
            if (npub != other.npub) return false
            if (!nonceA.contentEquals(other.nonceA)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = startedAtMs.hashCode()
            result = 31 * result + sent.hashCode()
            result = 31 * result + noiseKeyHex.hashCode()
            result = 31 * result + signKeyHex.hashCode()
            result = 31 * result + (npub?.hashCode() ?: 0)
            result = 31 * result + nonceA.contentHashCode()
            return result
        }
    }
}
