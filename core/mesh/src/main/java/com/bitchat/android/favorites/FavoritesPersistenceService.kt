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
     * [peerNostrPublicKey] accepted our invite over Nostr without the Ed25519 signature, as iOS
     * before 2.2.4 does. Nothing then shows whether the Noise key is really theirs.
     */
    val isNostrKeyUnverified: Boolean = false
) {
    val isMutual: Boolean get() = isFavorite && theyFavoritedUs

    /** False if [peerNostrPublicKey] may be from somebody else than the holder of [signingKey]. */
    fun isNostrKeyOf(signingKey: ByteArray?): Boolean = !isNostrKeyUnverified &&
        (peerSigningPublicKey == null || peerSigningPublicKey.contentEquals(signingKey))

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
        if (isNostrKeyUnverified != other.isNostrKeyUnverified) return false

        return true
    }

    override fun hashCode(): Int {
        var result = peerNoisePublicKey.contentHashCode()
        result = 31 * result + (peerNostrPublicKey?.hashCode() ?: 0)
        result = 31 * result + peerNickname.hashCode()
        result = 31 * result + isFavorite.hashCode()
        result = 31 * result + theyFavoritedUs.hashCode()
        result = 31 * result + peerSigningPublicKey.contentHashCode()
        result = 31 * result + isNostrKeyUnverified.hashCode()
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
            peerIdIndex[pid]?.let { indexedNpub ->
                findNoiseKeyLocked(indexedNpub)?.let { noiseKey ->
                    return favorites[ContactIdentityResolver.noiseKeyHex(noiseKey)]
                }
            }
            return favorites.values.firstOrNull { relationship ->
                ContactIdentityResolver.peerIdForNoiseKey(relationship.peerNoisePublicKey) == pid
            }
        }

        return null
    }

    /**
     * Update Nostr public key for a peer (indexed by Noise key). [isUnverified] is what
     * [FavoriteRelationship.isNostrKeyUnverified] becomes for an npub that we did not have yet.
     */
    fun updateNostrPublicKey(noisePublicKey: ByteArray, nostrPubkey: String, isUnverified: Boolean = false) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val normalizedNpub = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?: nostrPubkey
        synchronized(dataLock) {
            val existing = favorites[keyHex]

            if (existing != null) {
                val isKnown = existing.peerNostrPublicKey == normalizedNpub
                val updated = existing.copy(
                    peerNostrPublicKey = normalizedNpub,
                    // The old npub signed for this key, the new one did not.
                    peerSigningPublicKey = existing.peerSigningPublicKey.takeIf { isKnown },
                    isNostrKeyUnverified = isUnverified && (!isKnown || existing.isNostrKeyUnverified),
                    lastUpdated = Date()
                )
                favorites[keyHex] = updated
            } else {
                val relationship = FavoriteRelationship(
                    peerNoisePublicKey = noisePublicKey,
                    peerNostrPublicKey = normalizedNpub,
                    peerNickname = "Unknown",
                    isFavorite = false,
                    theyFavoritedUs = false,
                    favoritedAt = Date(),
                    lastUpdated = Date(),
                    isNostrKeyUnverified = isUnverified
                )
                favorites[keyHex] = relationship
            }

            saveFavoritesLocked()
        }
        notifyChanged(keyHex)
        Log.d(TAG, "Updated Nostr pubkey association for ${keyHex.take(16)}...")
    }


    /** Update Nostr pubkey for a specific mesh peerID. */
    fun updateNostrPublicKeyForPeerID(peerID: String, nostrPubkey: String) {
        val pid = peerID.trim().lowercase()
        val normalizedNpub = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?: nostrPubkey
        if (ContactIdentityResolver.isMeshPeerId(pid)) {
            synchronized(dataLock) {
                peerIdIndex[pid] = normalizedNpub
                savePeerIdIndexLocked()
            }
            notifyChanged(pid)
            Log.d(TAG, "Indexed npub for peerID ${pid.take(8)}…")
        } else {
            Log.w(TAG, "updateNostrPublicKeyForPeerID called with non-16hex peerID: $peerID")
        }
    }


    /** Resolve Nostr pubkey via current peerID mapping or stored Noise identity. */
    fun findNostrPubkeyForPeerID(peerID: String): String? {
        val pid = peerID.trim().lowercase()
        return synchronized(dataLock) {
            peerIdIndex[pid] ?: getFavoriteStatusLocked(pid)?.peerNostrPublicKey
        }
    }

    /** Resolve mesh peerID for a given Nostr pubkey (npub or hex). */
    fun findPeerIDForNostrPubkey(nostrPubkey: String): String? {
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey) ?: return null

        return synchronized(dataLock) {
            peerIdIndex.entries.firstOrNull { (_, stored) ->
                ContactIdentityResolver.nostrPubkeyHex(stored) == targetHex
            }?.let { return@synchronized it.key }

            favorites.values.firstOrNull { relationship ->
                relationship.peerNostrPublicKey?.let { ContactIdentityResolver.nostrPubkeyHex(it) } == targetHex
            }?.let { relationship ->
                return@synchronized ContactIdentityResolver.peerIdForNoiseKey(relationship.peerNoisePublicKey)
            }

            null
        }
    }

    /**
     * Atomically makes whoever sent a verified invite our favorite, with their Noise static key,
     * Nostr npub, and mesh peerID index. [isMutual] says that the invite itself makes us theirs, as
     * a friend invite does.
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
        val shortPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseCopy)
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
            if (ContactIdentityResolver.isMeshPeerId(shortPeerID)) {
                peerIdIndex[shortPeerID] = normalizedNpub
                savePeerIdIndexLocked()
            }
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

    /**
     * A Noise session has proven [signingPublicKey] for this Noise key. If an invite named the Noise
     * key with another one, somebody else sent it: forget all it told us. Only our own choice to make
     * this person a favorite stays.
     */
    fun forgetFalseClaim(noisePublicKey: ByteArray, signingPublicKey: ByteArray) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        synchronized(dataLock) {
            val existing = favorites[keyHex]?.takeUnless { it.isNostrKeyOf(signingPublicKey) } ?: return
            if (existing.isFavorite) {
                favorites[keyHex] = existing.copy(
                    peerNostrPublicKey = null,
                    theyFavoritedUs = false,
                    peerSigningPublicKey = null,
                    isNostrKeyUnverified = false,
                    lastUpdated = Date()
                )
            } else {
                favorites.remove(keyHex)
            }
            saveFavoritesLocked()
            peerIdIndex.remove(ContactIdentityResolver.peerIdForNoiseKey(noisePublicKey))
            savePeerIdIndexLocked()
        }
        notifyChanged(keyHex)
        Log.w(TAG, "Forgot a claim to a Noise key that its owner's session contradicts")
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
    val lastUpdated: Long,
    /** Absent in what older versions stored. */
    val peerSigningPublicKeyHex: String? = null,
    /** Absent in what older versions stored, which reads as false. They took no npub from strangers. */
    val isNostrKeyUnverified: Boolean = false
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
                isNostrKeyUnverified = relationship.isNostrKeyUnverified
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
            isNostrKeyUnverified = isNostrKeyUnverified
        )
    }
}
