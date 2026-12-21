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
    val lastUpdated: Date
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

        return true
    }

    override fun hashCode(): Int {
        var result = peerNoisePublicKey.contentHashCode()
        result = 31 * result + (peerNostrPublicKey?.hashCode() ?: 0)
        result = 31 * result + peerNickname.hashCode()
        result = 31 * result + isFavorite.hashCode()
        result = 31 * result + theyFavoritedUs.hashCode()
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
    private constructor(context: Context) : this(SecureIdentityStateManager(context))

    companion object {
        private const val TAG = "FavoritesPersistenceService"
        private const val FAVORITES_KEY = "favorite_relationships"            // noiseHex -> relationship
        private const val PEERID_INDEX_KEY = "favorite_peerid_index"         // peerID(16-hex) -> npub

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
    private val peerIdIndex = mutableMapOf<String, String>() // peerID (lowercase 16-hex) -> npub
    private val listeners = mutableListOf<FavoritesChangeListener>()

    init {
        synchronized(dataLock) {
            loadFavoritesLocked()
            loadPeerIdIndexLocked()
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
     * Update Nostr public key for a peer (indexed by Noise key).
     * Enforces 1:1 `peerNostrPublicKey` uniqueness across Noise keys and rejects invalid keys.
     */
    fun updateNostrPublicKey(noisePublicKey: ByteArray, nostrPubkey: String): Boolean {
        if (noisePublicKey.size != 32) return false
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey) ?: return false
        val normalizedNpub = ContactIdentityResolver.npubFromHex(targetHex) ?: return false
        val updatedEntry = synchronized(dataLock) {
            val conflictOwner = favorites.entries.firstOrNull { (otherKeyHex, rel) ->
                otherKeyHex != keyHex &&
                    rel.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex) == targetHex
            }
            if (conflictOwner != null) {
                Log.w(TAG, "Refusing to bind npub already owned by another peer for ${keyHex.take(16)}...")
                return@synchronized false
            }

            val existing = favorites[keyHex]
            if (existing != null) {
                favorites[keyHex] = existing.copy(
                    peerNostrPublicKey = normalizedNpub,
                    lastUpdated = Date()
                )
            } else {
                favorites[keyHex] = FavoriteRelationship(
                    peerNoisePublicKey = noisePublicKey,
                    peerNostrPublicKey = normalizedNpub,
                    peerNickname = "Unknown",
                    isFavorite = false,
                    theyFavoritedUs = false,
                    favoritedAt = Date(),
                    lastUpdated = Date()
                )
            }

            saveFavoritesLocked()
            true
        }
        if (!updatedEntry) return false
        notifyChanged(keyHex)
        Log.d(TAG, "Updated Nostr pubkey association for ${keyHex.take(16)}...")
        return true
    }


    /** Update Nostr pubkey for a specific mesh peerID. */
    fun updateNostrPublicKeyForPeerID(peerID: String, nostrPubkey: String) {
        val pid = peerID.trim().lowercase()
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey) ?: return
        val normalizedNpub = ContactIdentityResolver.npubFromHex(targetHex) ?: return
        if (ContactIdentityResolver.isMeshPeerId(pid)) {
            val saved = synchronized(dataLock) {
                val otherNoiseOwner = favorites.values.firstOrNull { rel ->
                    rel.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex) == targetHex &&
                        ContactIdentityResolver.peerIdForNoiseKey(rel.peerNoisePublicKey) != pid
                }
                if (otherNoiseOwner != null) {
                    Log.w(TAG, "Refusing peerID npub index conflict for ${pid.take(8)}…")
                    return@synchronized false
                }
                val otherPeerOwner = peerIdIndex.entries.firstOrNull { (otherPid, stored) ->
                    otherPid != pid && ContactIdentityResolver.nostrPubkeyHex(stored) == targetHex
                }
                if (otherPeerOwner != null) {
                    Log.w(TAG, "Refusing duplicate peerID npub index entry for ${pid.take(8)}…")
                    return@synchronized false
                }
                peerIdIndex[pid] = normalizedNpub
                savePeerIdIndexLocked()
                true
            }
            if (!saved) return
            notifyChanged(pid)
            Log.d(TAG, "Indexed npub for peerID ${pid.take(8)}…")
        } else {
            Log.w(TAG, "updateNostrPublicKeyForPeerID called with non-16hex peerID: $peerID")
        }
    }


    /** Resolve Nostr pubkey via stored Noise identity or non-conflicting peerID mapping. */
    fun findNostrPubkeyForPeerID(peerID: String): String? {
        val pid = peerID.trim().lowercase()
        return synchronized(dataLock) {
            getFavoriteStatusLocked(pid)?.peerNostrPublicKey?.let { return@synchronized it }
            val indexed = peerIdIndex[pid] ?: return@synchronized null
            val indexedHex = ContactIdentityResolver.nostrPubkeyHex(indexed) ?: return@synchronized null
            val ownedByAnotherNoiseKey = favorites.values.any { rel ->
                rel.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex) == indexedHex &&
                    ContactIdentityResolver.peerIdForNoiseKey(rel.peerNoisePublicKey) != pid
            }
            if (ownedByAnotherNoiseKey) null else indexed
        }
    }

    /** Resolve mesh peerID for a given Nostr pubkey (npub or hex). */
    fun findPeerIDForNostrPubkey(nostrPubkey: String): String? {
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey) ?: return null

        return synchronized(dataLock) {
            findNoiseKeyLocked(targetHex)?.let { noiseKey ->
                return@synchronized ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
            }

            peerIdIndex.entries.firstOrNull { (_, stored) ->
                ContactIdentityResolver.nostrPubkeyHex(stored) == targetHex
            }?.let { return@synchronized it.key }

            null
        }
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

            favorites[keyHex] = updated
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
            peerIdIndex.clear()
            savePeerIdIndexLocked()
        }
        Log.i(TAG, "Cleared all favorites")
        notifyAllCleared()
    }

    /** Find Noise key by Nostr pubkey (prefers favorited/mutual entries on legacy duplicates). */
    fun findNoiseKey(forNostrPubkey: String): ByteArray? = synchronized(dataLock) {
        findNoiseKeyLocked(forNostrPubkey, requireFavorite = false)
    }

    /** Find Noise key by Nostr pubkey strictly among contacts we favorited (`isFavorite == true`). */
    fun findFavoriteNoiseKey(forNostrPubkey: String): ByteArray? = synchronized(dataLock) {
        findNoiseKeyLocked(forNostrPubkey, requireFavorite = true)
    }

    private fun findNoiseKeyLocked(
        forNostrPubkey: String,
        requireFavorite: Boolean = false
    ): ByteArray? {
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(forNostrPubkey) ?: return null
        return favorites.values
            .filter { rel ->
                (!requireFavorite || rel.isFavorite) &&
                    rel.peerNostrPublicKey?.let { stored -> ContactIdentityResolver.nostrPubkeyHex(stored) } == targetHex
            }
            .maxWithOrNull(compareBy<FavoriteRelationship>({ it.isFavorite }, { it.isMutual }, { it.lastUpdated.time }))
            ?.peerNoisePublicKey
    }

    /** Find Nostr pubkey by Noise key */
    fun findNostrPubkey(forNoiseKey: ByteArray): String? {
        val keyHex = ContactIdentityResolver.noiseKeyHex(forNoiseKey)
        return synchronized(dataLock) { favorites[keyHex]?.peerNostrPublicKey }
    }

    // MARK: - Persistence

    private fun loadFavoritesLocked() {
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
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load favorites: ${e.message}")
        }
    }

    private fun saveFavoritesLocked() {
        try {
            val data = favorites.mapValues { (_, relationship) ->
                FavoriteRelationshipData.fromFavoriteRelationship(relationship)
            }
            val favoritesJson = gson.toJson(data)
            stateManager.storeSecureValue(FAVORITES_KEY, favoritesJson)
            Log.d(TAG, "Saved ${favorites.size} favorite relationships")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save favorites: ${e.message}")
        }
    }

    private fun loadPeerIdIndexLocked() {
        try {
            val json = stateManager.getSecureValue(PEERID_INDEX_KEY)
            if (json != null) {
                val type = object : TypeToken<Map<String, String>>() {}.type
                val data: Map<String, String> = gson.fromJson(json, type)
                peerIdIndex.clear()
                data.forEach { (peerID, npub) ->
                    val normalizedPeerID = peerID.lowercase()
                    if (ContactIdentityResolver.isMeshPeerId(normalizedPeerID)) {
                        peerIdIndex[normalizedPeerID] = npub
                    }
                }
                Log.d(TAG, "Loaded ${peerIdIndex.size} peerID→npub mappings")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load peerID index: ${e.message}")
        }
    }

    private fun savePeerIdIndexLocked() {
        try {
            val json = gson.toJson(peerIdIndex)
            stateManager.storeSecureValue(PEERID_INDEX_KEY, json)
            Log.d(TAG, "Saved ${peerIdIndex.size} peerID→npub mappings")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save peerID index: ${e.message}")
        }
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
    val lastUpdated: Long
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
                lastUpdated = relationship.lastUpdated.time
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
            lastUpdated = Date(lastUpdated)
        )
    }
}
