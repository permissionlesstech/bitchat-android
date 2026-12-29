package com.bitchat.android.favorites

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.ContactIdentityResolver
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.*

/**
 * Bridging Noise and Nostr favorites
 */
data class FavoriteRelationship(
    val peerNoisePublicKey: ByteArray,    // Noise static public key (32 bytes)
    val peerNostrPublicKey: String?,      // npub bech32 string
    val peerNickname: String,
    val isFavorite: Boolean,              // We favorited them
    val theyFavoritedUs: Boolean,         // They favorited us
    val favoritedAt: Date,
    val lastUpdated: Date,
    /**
     * Ed25519 key from an invite that both this key and [peerNostrPublicKey] signed. It lets us add
     * someone we never met on the mesh to a group. A key proven in a Noise session goes before it.
     */
    val peerSigningPublicKey: ByteArray? = null,
    /**
     * An npub this peer named without proof, as Android up to 2.2.0 does. It may be somebody else's,
     * so it becomes [peerNostrPublicKey] only once we favorite the peer.
     */
    val claimedNostrPublicKey: String? = null
) {
    val isMutual: Boolean get() = isFavorite && theyFavoritedUs

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as FavoriteRelationship

        if (!peerNoisePublicKey.contentEquals(other.peerNoisePublicKey)) return false
        if (peerNostrPublicKey != other.peerNostrPublicKey) return false
        if (peerNickname != other.peerNickname) return false
        if (isFavorite != other.isFavorite) return false
        if (theyFavoritedUs != other.theyFavoritedUs) return false
        if (!peerSigningPublicKey.contentEquals(other.peerSigningPublicKey)) return false
        if (claimedNostrPublicKey != other.claimedNostrPublicKey) return false

        return true
    }

    override fun hashCode(): Int {
        var result = peerNoisePublicKey.contentHashCode()
        result = 31 * result + (peerNostrPublicKey?.hashCode() ?: 0)
        result = 31 * result + peerNickname.hashCode()
        result = 31 * result + isFavorite.hashCode()
        result = 31 * result + theyFavoritedUs.hashCode()
        result = 31 * result + peerSigningPublicKey.contentHashCode()
        result = 31 * result + (claimedNostrPublicKey?.hashCode() ?: 0)
        return result
    }
}

/** Whether learning [theyFavoritedUs] would change what we know about the peer. */
internal fun FavoriteRelationship?.changesPeerFavoritedUs(theyFavoritedUs: Boolean): Boolean =
    (this?.theyFavoritedUs ?: false) != theyFavoritedUs

internal fun FavoriteRelationship?.withPeerFavoritedUs(
    noisePublicKey: ByteArray,
    theyFavoritedUs: Boolean,
    now: Date = Date()
): FavoriteRelationship {
    return this?.copy(
        theyFavoritedUs = theyFavoritedUs,
        lastUpdated = now
    ) ?: FavoriteRelationship(
        peerNoisePublicKey = noisePublicKey,
        peerNostrPublicKey = null,
        peerNickname = "Unknown",
        isFavorite = false,
        theyFavoritedUs = theyFavoritedUs,
        favoritedAt = now,
        lastUpdated = now
    )
}

interface FavoritesChangeListener {
    fun onFavoriteChanged(noiseKeyHex: String)
    fun onAllCleared()
}

/**
 * Manages favorites with Noise↔Nostr mapping
 * Singleton pattern matching iOS implementation.
 */
class FavoritesPersistenceService private constructor(
    private val stateManager: SecureIdentityStateManager
) {
    val identityStateManager: SecureIdentityStateManager
        get() = stateManager

    private constructor(context: Context) : this(SecureIdentityStateManager(context))

    companion object {
        private const val TAG = "FavoritesPersistenceService"
        private const val FAVORITES_KEY = "favorite_relationships"            // noiseHex -> relationship
        private const val LEGACY_PEERID_INDEX_KEY = "favorite_peerid_index"

        @Volatile
        private var INSTANCE: FavoritesPersistenceService? = null

        val shared: FavoritesPersistenceService
            get() = INSTANCE ?: throw IllegalStateException("FavoritesPersistenceService not initialized")

        fun initialize(context: Context) {
            if (INSTANCE == null) {
                synchronized(this) {
                    if (INSTANCE == null) {
                        INSTANCE = FavoritesPersistenceService(context.applicationContext)
                    }
                }
            }
        }

        @VisibleForTesting
        fun initializeForTesting(stateManager: SecureIdentityStateManager) {
            synchronized(this) {
                INSTANCE = FavoritesPersistenceService(stateManager)
            }
        }

        @VisibleForTesting
        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }

    private val gson = Gson()
    private val dataLock = Any()
    private val favorites = mutableMapOf<String, FavoriteRelationship>() // noiseHex -> relationship
    private val listeners = mutableListOf<FavoritesChangeListener>()

    init {
        synchronized(dataLock) {
            if (loadFavoritesLocked()) retireUnprovenBindingsLocked()
        }
    }

    /** Get favorite status for Noise public key */
    fun getFavoriteStatus(noisePublicKey: ByteArray): FavoriteRelationship? {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        return synchronized(dataLock) { favorites[keyHex] }
    }

    /** Get favorite status for a mesh peer ID or full Noise public key hex. */
    fun getFavoriteStatus(peerID: String): FavoriteRelationship? = synchronized(dataLock) {
        getFavoriteStatusLocked(peerID)
    }

    private fun getFavoriteStatusLocked(peerID: String): FavoriteRelationship? {
        val pid = peerID.trim().lowercase()

        if (ContactIdentityResolver.isNoiseKeyHex(pid)) {
            return favorites[pid]
        }

        ContactIdentityResolver.fingerprintFromContactConversationId(pid)?.let { fingerprint ->
            return favorites.values.firstOrNull { relationship ->
                ContactIdentityResolver.fingerprintHex(relationship.peerNoisePublicKey)
                    .equals(fingerprint, ignoreCase = true)
            }
        }

        if (ContactIdentityResolver.isMeshPeerId(pid)) {
            return favorites.values.firstOrNull { relationship ->
                ContactIdentityResolver.peerIdForNoiseKey(relationship.peerNoisePublicKey) == pid
            }
        }

        return null
    }

    /**
     * Binds a Nostr key to a peer's Noise key, unless another peer has it. Pass false for [isProven]
     * if the peer did not sign for the key: it then counts only once we favorite them.
     */
    fun updateNostrPublicKey(noisePublicKey: ByteArray, nostrPubkey: String, isProven: Boolean = true) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val npub = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?: return
        synchronized(dataLock) {
            val now = Date()
            val existing = favorites[keyHex] ?: FavoriteRelationship(
                peerNoisePublicKey = noisePublicKey,
                peerNostrPublicKey = null,
                peerNickname = "Unknown",
                isFavorite = false,
                theyFavoritedUs = false,
                favoritedAt = now,
                lastUpdated = now
            )
            favorites[keyHex] = if (isProven) {
                if (isOwnedByAnotherLocked(npub, noisePublicKey)) return
                existing.copy(peerNostrPublicKey = npub, claimedNostrPublicKey = null, lastUpdated = now)
            } else {
                existing.copy(claimedNostrPublicKey = npub, lastUpdated = now).withClaimAcceptedLocked()
            }
            saveFavoritesLocked()
        }
        notifyChanged(keyHex)
        Log.d(TAG, "Updated Nostr pubkey association for ${keyHex.take(16)}...")
    }

    /** By favoriting a peer we vouch for them, so what they claimed about themselves counts. */
    private fun FavoriteRelationship.withClaimAcceptedLocked(): FavoriteRelationship {
        val claim = claimedNostrPublicKey ?: return this
        return when {
            peerNostrPublicKey != null -> copy(claimedNostrPublicKey = null)
            !isFavorite || isOwnedByAnotherLocked(claim, peerNoisePublicKey) -> this
            else -> copy(peerNostrPublicKey = claim, claimedNostrPublicKey = null)
        }
    }

    private fun isOwnedByAnotherLocked(npub: String, noisePublicKey: ByteArray): Boolean =
        findNoiseKeyLocked(npub)?.contentEquals(noisePublicKey) == false

    /**
     * For blocks, which must reach both sides of a person even if only their claim joins them. A
     * claim to a key that belongs to somebody else does not count.
     */
    fun findNostrPubkeyOrClaim(peerID: String): String? = synchronized(dataLock) {
        val peer = getFavoriteStatusLocked(peerID) ?: return null
        peer.peerNostrPublicKey
            ?: peer.claimedNostrPublicKey?.takeUnless { isOwnedByAnotherLocked(it, peer.peerNoisePublicKey) }
    }

    /** The reverse of [findNostrPubkeyOrClaim]. */
    fun findNoiseKeyOrClaimant(nostrPubkey: String): ByteArray? = synchronized(dataLock) {
        findNoiseKeyLocked(nostrPubkey) ?: ContactIdentityResolver.nostrPubkeyHex(nostrPubkey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?.let { npub -> favorites.values.firstOrNull { it.claimedNostrPublicKey == npub } }
            ?.peerNoisePublicKey
    }

    /** Resolve Nostr pubkey for a mesh peer ID, Noise key hex or contact conversation ID. */
    fun findNostrPubkeyForPeerID(peerID: String): String? = getFavoriteStatus(peerID)?.peerNostrPublicKey

    /** Resolve mesh peerID for a given Nostr pubkey (npub or hex). */
    fun findPeerIDForNostrPubkey(nostrPubkey: String): String? =
        findNoiseKey(nostrPubkey)?.let(ContactIdentityResolver::peerIdForNoiseKey)

    /**
     * Atomically makes whoever sent a verified invite our favorite, with their Noise static key and
     * Nostr npub. [isMutual] says that the invite itself makes us theirs, as a friend invite does.
     */
    fun establishFavorite(
        peerNoisePublicKey: ByteArray,
        peerNostrPublicKey: String,
        peerNickname: String,
        peerSigningPublicKey: ByteArray? = null,
        isMutual: Boolean
    ) {
        if (peerNoisePublicKey.size != 32) return
        val noiseCopy = peerNoisePublicKey.copyOf()
        val keyHex = ContactIdentityResolver.noiseKeyHex(noiseCopy)
        val normalizedNpub = ContactIdentityResolver.nostrPubkeyHex(peerNostrPublicKey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?: return
        val now = Date()

        synchronized(dataLock) {
            val existing = favorites[keyHex]
            val incomingName = peerNickname.trim().takeIf {
                it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true)
            }
            val existingName = existing?.peerNickname?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true)
            }
            val resolvedName = incomingName ?: existingName ?: "Unknown"

            favorites[keyHex] = FavoriteRelationship(
                peerNoisePublicKey = noiseCopy,
                peerNostrPublicKey = normalizedNpub,
                peerNickname = resolvedName,
                isFavorite = true,
                theyFavoritedUs = isMutual || existing?.theyFavoritedUs == true,
                favoritedAt = if (existing?.isFavorite == true) existing.favoritedAt else now,
                lastUpdated = now,
                peerSigningPublicKey = existing?.peerSigningPublicKey ?: peerSigningPublicKey?.copyOf()
            )
            saveFavoritesLocked()
        }
        notifyChanged(keyHex)
    }

    /**
     * Keeps what someone we already know told us about themselves when they accepted our invite. A
     * name or signing key we have stays.
     */
    fun updateFromInvite(noisePublicKey: ByteArray, nickname: String?, signingPublicKey: ByteArray) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val changed = synchronized(dataLock) {
            val existing = favorites[keyHex] ?: return
            val updated = existing.copy(
                peerNickname = nickname?.takeIf { existing.peerNickname.equals("Unknown", ignoreCase = true) }
                    ?: existing.peerNickname,
                peerSigningPublicKey = existing.peerSigningPublicKey ?: signingPublicKey.copyOf()
            )
            if (updated == existing) return@synchronized false
            favorites[keyHex] = updated.copy(lastUpdated = Date())
            saveFavoritesLocked()
            true
        }
        if (changed) notifyChanged(keyHex)
    }

    /** Update favorite status */
    fun updateFavoriteStatus(noisePublicKey: ByteArray, nickname: String, isFavorite: Boolean) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)

        synchronized(dataLock) {
            val existing = favorites[keyHex]

            val updated = if (existing != null) {
                existing.copy(
                    peerNickname = nickname,
                    isFavorite = isFavorite,
                    lastUpdated = Date(),
                    favoritedAt = if (isFavorite && !existing.isFavorite) Date() else existing.favoritedAt
                )
            } else {
                FavoriteRelationship(
                    peerNoisePublicKey = noisePublicKey,
                    peerNostrPublicKey = null,
                    peerNickname = nickname,
                    isFavorite = isFavorite,
                    theyFavoritedUs = false,
                    favoritedAt = Date(),
                    lastUpdated = Date()
                )
            }

            favorites[keyHex] = updated.withClaimAcceptedLocked()
            saveFavoritesLocked()
        }
        notifyChanged(keyHex)

        Log.d(TAG, "Updated favorite status for $nickname: $isFavorite")
    }

    /** Update peer favorited-us flag */
    /**
     * Records whether the peer favorites us. Returns false when this repeats what we already
     * knew, e.g. a re-sent or relay-replayed control message, so callers can stay quiet.
     */
    fun updatePeerFavoritedUs(noisePublicKey: ByteArray, theyFavoritedUs: Boolean): Boolean {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val changed = synchronized(dataLock) {
            val existing = favorites[keyHex]
            if (!existing.changesPeerFavoritedUs(theyFavoritedUs)) return@synchronized false
            val updated = existing.withPeerFavoritedUs(noisePublicKey, theyFavoritedUs)

            favorites[keyHex] = updated
            saveFavoritesLocked()
            true
        }
        if (!changed) return false
        notifyChanged(keyHex)

        Log.d(TAG, "Updated peer favorited us for ${keyHex.take(16)}...: $theyFavoritedUs")
        return true
    }

    fun getMutualFavorites(): List<FavoriteRelationship> =
        synchronized(dataLock) { favorites.values.filter { it.isMutual } }

    fun getOurFavorites(): List<FavoriteRelationship> =
        synchronized(dataLock) { favorites.values.filter { it.isFavorite } }

    fun getAllRelationships(): List<FavoriteRelationship> =
        synchronized(dataLock) { favorites.values.toList() }

    fun clearAllFavorites() {
        synchronized(dataLock) {
            favorites.clear()
            saveFavoritesLocked()
        }
        Log.i(TAG, "Cleared all favorites")
        notifyAllCleared()
    }

    /** Find Noise key by Nostr pubkey */
    fun findNoiseKey(forNostrPubkey: String): ByteArray? = synchronized(dataLock) {
        findNoiseKeyLocked(forNostrPubkey)
    }

    private fun findNoiseKeyLocked(forNostrPubkey: String): ByteArray? {
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(forNostrPubkey) ?: return null
        return favorites.values.firstOrNull { rel ->
            rel.peerNostrPublicKey?.let { stored -> ContactIdentityResolver.nostrPubkeyHex(stored) } == targetHex
        }?.peerNoisePublicKey
    }

    /** Find Nostr pubkey by Noise key */
    fun findNostrPubkey(forNoiseKey: ByteArray): String? {
        val keyHex = ContactIdentityResolver.noiseKeyHex(forNoiseKey)
        return synchronized(dataLock) { favorites[keyHex]?.peerNostrPublicKey }
    }

    // MARK: - Persistence

    /** Returns false if favorites are stored but could not be read. */
    private fun loadFavoritesLocked(): Boolean =
        try {
            val favoritesJson = stateManager.getSecureValue(FAVORITES_KEY)
            if (favoritesJson != null) {
                val type = object : TypeToken<Map<String, FavoriteRelationshipData>>() {}.type
                val data: Map<String, FavoriteRelationshipData> = gson.fromJson(favoritesJson, type)

                favorites.clear()
                data.forEach { (key, relationshipData) ->
                    favorites[key] = relationshipData.toFavoriteRelationship()
                }
                Log.d(TAG, "Loaded ${favorites.size} favorite relationships")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load favorites: ${e.message}")
            false
        }

    private fun saveFavoritesLocked(): Boolean =
        try {
            val data = favorites.mapValues { (_, relationship) ->
                FavoriteRelationshipData.fromFavoriteRelationship(relationship)
            }
            val favoritesJson = gson.toJson(data)
            stateManager.storeSecureValue(FAVORITES_KEY, favoritesJson)
            Log.d(TAG, "Saved ${favorites.size} favorite relationships")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save favorites: ${e.message}")
            false
        }

    /**
     * Android up to 2.2.0 bound any npub a peer named, and copied it into an index by peer ID, which
     * the Noise key already gives. Runs once, while that index is still there.
     */
    private fun retireUnprovenBindingsLocked() {
        if (stateManager.getSecureValue(LEGACY_PEERID_INDEX_KEY) == null) return
        favorites.replaceAll { _, relationship ->
            val isTrusted = relationship.isFavorite || relationship.peerSigningPublicKey != null
            if (isTrusted || relationship.peerNostrPublicKey == null) {
                relationship
            } else {
                relationship.copy(
                    peerNostrPublicKey = null,
                    claimedNostrPublicKey = relationship.peerNostrPublicKey
                )
            }
        }
        if (saveFavoritesLocked()) stateManager.removeSecureValue(LEGACY_PEERID_INDEX_KEY)
    }

    // MARK: - Listeners
    fun addListener(listener: FavoritesChangeListener) {
        synchronized(listeners) { if (!listeners.contains(listener)) listeners.add(listener) }
    }
    fun removeListener(listener: FavoritesChangeListener) {
        synchronized(listeners) { listeners.remove(listener) }
    }
    private fun notifyChanged(noiseKeyHex: String) {
        runCatching { AppStateStore.canonicalizePrivateChats() }
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { runCatching { it.onFavoriteChanged(noiseKeyHex) } }
    }
    private fun notifyAllCleared() {
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { runCatching { it.onAllCleared() } }
    }
}

/** Serializable data for JSON storage */
private data class FavoriteRelationshipData(
    val peerNoisePublicKeyHex: String,
    val peerNostrPublicKey: String?,
    val peerNickname: String,
    val isFavorite: Boolean,
    val theyFavoritedUs: Boolean,
    val favoritedAt: Long,
    val lastUpdated: Long,
    /** Absent in what older versions stored. */
    val peerSigningPublicKeyHex: String? = null,
    /** Absent in what older versions stored. */
    val claimedNostrPublicKey: String? = null
) {
    companion object {
        fun fromFavoriteRelationship(relationship: FavoriteRelationship): FavoriteRelationshipData {
            return FavoriteRelationshipData(
                peerNoisePublicKeyHex = ContactIdentityResolver.noiseKeyHex(relationship.peerNoisePublicKey),
                peerNostrPublicKey = relationship.peerNostrPublicKey,
                peerNickname = relationship.peerNickname,
                isFavorite = relationship.isFavorite,
                theyFavoritedUs = relationship.theyFavoritedUs,
                favoritedAt = relationship.favoritedAt.time,
                lastUpdated = relationship.lastUpdated.time,
                peerSigningPublicKeyHex = relationship.peerSigningPublicKey
                    ?.let(ContactIdentityResolver::noiseKeyHex),
                claimedNostrPublicKey = relationship.claimedNostrPublicKey
            )
        }
    }

    fun toFavoriteRelationship(): FavoriteRelationship {
        val noiseKeyBytes = ContactIdentityResolver.bytesFromHex(peerNoisePublicKeyHex) ?: ByteArray(0)
        return FavoriteRelationship(
            peerNoisePublicKey = noiseKeyBytes,
            peerNostrPublicKey = peerNostrPublicKey,
            peerNickname = peerNickname,
            isFavorite = isFavorite,
            theyFavoritedUs = theyFavoritedUs,
            favoritedAt = Date(favoritedAt),
            lastUpdated = Date(lastUpdated),
            peerSigningPublicKey = peerSigningPublicKeyHex
                ?.let(ContactIdentityResolver::bytesFromHex)
                ?.takeIf { it.size == 32 },
            claimedNostrPublicKey = claimedNostrPublicKey
        )
    }
}
