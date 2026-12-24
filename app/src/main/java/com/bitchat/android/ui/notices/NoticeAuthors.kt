package com.bitchat.android.ui.notices

import com.bitchat.android.board.BoardPost
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.util.toHexString

/**
 * Finds out who wrote a notice. A notice carries only its author's signing key, but people are known,
 * and blocked, by the fingerprint of their Noise key. Someone's announcement links the two while they
 * are in range; [NoticeMemory] keeps that link for when they are gone.
 */
internal class NoticeAuthors(
    private val mesh: () -> MeshService,
    /** The signing key someone proved to have over an encrypted session, if there was one. */
    private val provenSigningKey: (fingerprint: String) -> ByteArray?,
    private val memory: NoticeMemory
) {
    /** Fingerprints by signing key, in hex, for each author of [posts] who is known. */
    fun find(posts: List<BoardPost>, blocked: Set<String>): Map<String, String> {
        val wanted = posts.mapTo(HashSet()) { it.authorSigningKey.toHexString() }
        val proven = HashMap<String, String?>()
        fun provenKey(fingerprint: String) =
            proven.getOrPut(fingerprint) { provenSigningKey(fingerprint)?.toHexString() }

        val found = LinkedHashMap<String, String>()
        fun add(signingKey: String?, fingerprint: String) {
            if (signingKey == null || signingKey !in wanted) return
            // An announcement can claim someone else's Noise key. Proof beats it, so that a forged one
            // does not get the wrong person blocked.
            val provenKey = provenKey(fingerprint)
            if (provenKey == null || provenKey == signingKey) found[signingKey] = fingerprint
        }

        memory.contents.value.authors.forEach { (key, fingerprint) -> add(key, fingerprint) }
        val mesh = mesh()
        mesh.getPeerNicknames().keys.forEach { peerID ->
            val peer = mesh.getPeerInfo(peerID)?.takeIf { it.hasVerifiedAnnouncement } ?: return@forEach
            // Not getPeerFingerprint, which only knows people after an encrypted session with them.
            val noiseKey = peer.noisePublicKey ?: return@forEach
            add(peer.signingPublicKey?.toHexString(), ContactIdentityResolver.fingerprintHex(noiseKey))
        }
        blocked.forEach { add(provenKey(it), it) }
        memory.rememberAuthors(found)
        return found
    }
}
