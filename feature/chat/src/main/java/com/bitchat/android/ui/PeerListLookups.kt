package com.bitchat.android.ui

import com.bitchat.android.di.CurrentSession
import com.bitchat.android.identity.scope.CurrentIdentity
import android.content.Context
import android.util.Log
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.services.ContactDirectory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider

/**
 * The reads the peer list makes that are not snapshot state: favourites, cached Noise keys,
 * mesh peer info, alias resolution, verification fingerprints and the geohash identity.
 *
 * Changes behind these calls do not recompose the list (inventory Q-P14). Tests fake them; the
 * app uses [RealPeerListLookups], which forwards to exactly the calls the list made before.
 */
interface PeerListLookups {
    /** `ContactDirectory.aliasesForConversation`. */
    fun aliasesForConversation(peerOrConversationID: String): Set<String>

    /** `ContactDirectory.canonicalConversationId`. */
    fun canonicalConversationId(peerOrConversationID: String): String

    /** `ContactFavorites.isFavorite`. */
    fun isFavorite(peerID: String): Boolean

    /** `FavoritesPersistenceService.getFavoriteStatus(peerID)`. */
    fun favoriteStatus(peerID: String): FavoriteRelationship?

    /** `FavoritesPersistenceService.getOurFavorites()`. */
    fun ourFavorites(): List<FavoriteRelationship>

    /** `FavoritesPersistenceService.findNostrPubkeyForPeerID`. */
    fun nostrPubkeyForPeerID(peerID: String): String?

    /** `FavoritesPersistenceService.findNostrPubkey(forNoiseKey)`. */
    fun nostrPubkeyForNoiseKey(noisePublicKey: ByteArray): String?

    /** The mesh's current `PeerInfo` for [peerID]. */
    fun peerInfo(peerID: String): PeerInfo?

    /** `SecureIdentityStateManager.getCachedNoiseKey`: the cached Noise key hex, if any. */
    fun cachedNoiseKey(peerID: String): String?

    /** `VerificationHandler.getPeerFingerprintForDisplay`. */
    fun peerFingerprintForDisplay(peerID: String): String?

    /** `VerificationHandler.fingerprintFromNoiseBytes`. */
    fun fingerprintFromNoiseBytes(noisePublicKey: ByteArray): String

    /**
     * Our own Nostr public key hex for [geohash] if it has been derived already, else null.
     * Reads memory only, so it is safe on the main thread.
     */
    fun cachedGeohashIdentityPublicKeyHex(geohash: String): String?

    /**
     * Our own Nostr public key hex for [geohash], as `NostrIdentityBridge.deriveIdentity`
     * returns it, or null when derivation fails (logged, as before). The first call for a
     * geohash opens the identity's encrypted storage and derives keys: never on the main thread.
     */
    fun geohashIdentityPublicKeyHex(geohash: String): String?
}

/**
 * Forwards to the process singletons, the identity's objects and the session objects. The favourites are read per call, so an uninitialised
 * service throws on each call, where it threw before. The identity state
 * manager is built once, with the adapter, so a failure to build it is as loud as it was in
 * composition and is not retried per row.
 */
internal class RealPeerListLookups @Inject constructor(
    @ApplicationContext private val appContext: Context,
    @CurrentSession private val contactFavorites: Provider<ContactFavorites>,
    @CurrentSession private val verificationHandler: Provider<VerificationHandler>,
    @CurrentSession private val sessionMesh: Provider<ChatSessionMesh>,
    @CurrentIdentity private val contactDirectory: Provider<ContactDirectory>,
    @CurrentIdentity private val favorites: Provider<FavoritesPersistenceService>,
    @CurrentIdentity private val nostrIdentity: Provider<NostrIdentityBridge>,
) : PeerListLookups {

    private val identityStateManager = SecureIdentityStateManager(appContext)

    override fun aliasesForConversation(peerOrConversationID: String): Set<String> =
        contactDirectory.get().aliasesForConversation(peerOrConversationID)

    override fun canonicalConversationId(peerOrConversationID: String): String =
        contactDirectory.get().canonicalConversationId(peerOrConversationID)

    override fun isFavorite(peerID: String): Boolean = contactFavorites.get().isFavorite(peerID)

    override fun favoriteStatus(peerID: String): FavoriteRelationship? =
        favorites.get().getFavoriteStatus(peerID)

    override fun ourFavorites(): List<FavoriteRelationship> =
        favorites.get().getOurFavorites()

    override fun nostrPubkeyForPeerID(peerID: String): String? =
        favorites.get().findNostrPubkeyForPeerID(peerID)

    override fun nostrPubkeyForNoiseKey(noisePublicKey: ByteArray): String? =
        favorites.get().findNostrPubkey(noisePublicKey)

    override fun peerInfo(peerID: String): PeerInfo? = sessionMesh.get().unified.getPeerInfo(peerID)

    override fun cachedNoiseKey(peerID: String): String? =
        identityStateManager.getCachedNoiseKey(peerID)

    override fun peerFingerprintForDisplay(peerID: String): String? =
        verificationHandler.get().getPeerFingerprintForDisplay(peerID)

    override fun fingerprintFromNoiseBytes(noisePublicKey: ByteArray): String =
        verificationHandler.get().fingerprintFromNoiseBytes(noisePublicKey)

    override fun cachedGeohashIdentityPublicKeyHex(geohash: String): String? =
        nostrIdentity.get().getCachedIdentity(geohash)?.publicKeyHex

    override fun geohashIdentityPublicKeyHex(geohash: String): String? =
        try {
            nostrIdentity.get().deriveIdentity(
                forGeohash = geohash,
                context = appContext
            ).publicKeyHex
        } catch (e: Exception) {
            Log.e("GeohashPeopleList", "Failed to derive identity: ${e.message}")
            null
        }
}

@Module
@InstallIn(ViewModelComponent::class)
internal abstract class PeerListLookupsModule {
    @Binds
    abstract fun bindPeerListLookups(impl: RealPeerListLookups): PeerListLookups
}
