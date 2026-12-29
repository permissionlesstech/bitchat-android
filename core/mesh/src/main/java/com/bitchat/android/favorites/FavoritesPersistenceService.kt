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
    /** The holder of [peerNostrPublicKey] signed for this Noise key. Otherwise the peer only named it. */
    val isNostrKeyProven: Boolean = false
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
        if (isNostrKeyProven != other.isNostrKeyProven) return false

        return true
    }

    override fun hashCode(): Int {
        var result = peerNoisePublicKey.contentHashCode()
        result = 31 * result + (peerNostrPublicKey?.hashCode() ?: 0)
        result = 31 * result + peerNickname.hashCode()
        result = 31 * result + isFavorite.hashCode()
        result = 31 * result + theyFavoritedUs.hashCode()
        result = 31 * result + peerSigningPublicKey.contentHashCode()
        result = 31 * result + isNostrKeyProven.hashCode()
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
            // The peer's own key goes first: the npub in the index may belong to someone else.
            return favorites.values.firstOrNull { relationship ->
                ContactIdentityResolver.peerIdForNoiseKey(relationship.peerNoisePublicKey) == pid
            } ?: peerIdIndex[pid]
                ?.let(::findNoiseKeyLocked)
                ?.let { favorites[ContactIdentityResolver.noiseKeyHex(it)] }
        }

        return null
    }

    /**
     * Update Nostr public key for a peer (indexed by Noise key). [isProven] says that the holder of
     * [nostrPubkey] signed for this Noise key. Everyone who only named that npub then loses it.
     */
    fun updateNostrPublicKey(noisePublicKey: ByteArray, nostrPubkey: String, isProven: Boolean = false) {
        val keyHex = ContactIdentityResolver.noiseKeyHex(noisePublicKey)
        val normalizedNpub = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey)
            ?.let { ContactIdentityResolver.npubFromHex(it) }
            ?: nostrPubkey
        val losers = synchronized(dataLock) {
            val existing = favorites[keyHex]

            if (existing != null) {
                val updated = existing.copy(
                    peerNostrPublicKey = normalizedNpub,
                    isNostrKeyProven = isProven ||
                        (existing.isNostrKeyProven && existing.peerNostrPublicKey == normalizedNpub),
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
                    isNostrKeyProven = isProven
                )
                favorites[keyHex] = relationship
            }

            val losers = if (isProven) takeNpubFromOthersLocked(normalizedNpub, keyHex) else emptyList()
            saveFavoritesLocked()
            losers
        }
        (losers + keyHex).forEach(::notifyChanged)
        Log.d(TAG, "Updated Nostr pubkey association for ${keyHex.take(16)}...")
    }

    /** Leaves [npub] to [ownerKeyHex] and to other proven keys. Returns the Noise keys that lost it. */
    private fun takeNpubFromOthersLocked(npub: String, ownerKeyHex: String): List<String> {
        val losers = relationshipsNamingLocked(npub)
            .filterNot { it.isNostrKeyProven }
            .associateBy { ContactIdentityResolver.noiseKeyHex(it.peerNoisePublicKey) }
            .minus(ownerKeyHex)
        losers.forEach { (keyHex, relationship) ->
            favorites[keyHex] = relationship.copy(peerNostrPublicKey = null, lastUpdated = Date())
        }
        val ownerPeerID = ContactIdentityResolver.peerIdForNoiseKeyHex(ownerKeyHex)
        if (peerIdIndex.entries.removeAll { it.value == npub && it.key != ownerPeerID }) {
            savePeerIdIndexLocked()
        }
        return losers.keys.toList()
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

    /** Resolve mesh peerID for a given Nostr pubkey (npub or hex), under the rule of [findNoiseKey]. */
    fun findPeerIDForNostrPubkey(nostrPubkey: String): String? =
        findNoiseKey(nostrPubkey)?.let(ContactIdentityResolver::peerIdForNoiseKey)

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

        val losers = synchronized(dataLock) {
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
                peerSigningPublicKey = existing?.peerSigningPublicKey ?: peerSigningPublicKey?.copyOf(),
                isNostrKeyProven = true
            )
            val losers = takeNpubFromOthersLocked(normalizedNpub, keyHex)
            saveFavoritesLocked()
            if (ContactIdentityResolver.isMeshPeerId(shortPeerID)) {
                peerIdIndex[shortPeerID] = normalizedNpub
                savePeerIdIndexLocked()
            }
            losers
        }
        (losers + keyHex).forEach(::notifyChanged)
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

    /**
     * Whose npub this is. Anybody can name any npub in a plain favorite message, so without a proof
     * that counts only from someone we made a favorite, and only until its holder signs for a key.
     */
    fun findNoiseKey(forNostrPubkey: String): ByteArray? = synchronized(dataLock) {
        findNoiseKeyLocked(forNostrPubkey)
    }

    /** The Noise key that the holder of this npub signed for. */
    fun findProvenNoiseKey(forNostrPubkey: String): ByteArray? = synchronized(dataLock) {
        relationshipsNamingLocked(forNostrPubkey).firstOrNull { it.isNostrKeyProven }?.peerNoisePublicKey
    }

    private fun findNoiseKeyLocked(forNostrPubkey: String): ByteArray? {
        val named = relationshipsNamingLocked(forNostrPubkey)
        return (named.firstOrNull { it.isNostrKeyProven } ?: named.firstOrNull { it.isFavorite })
            ?.peerNoisePublicKey
    }

    private fun relationshipsNamingLocked(nostrPubkey: String): List<FavoriteRelationship> {
        val targetHex = ContactIdentityResolver.nostrPubkeyHex(nostrPubkey) ?: return emptyList()
        return favorites.values.filter { rel ->
            rel.peerNostrPublicKey?.let { stored -> ContactIdentityResolver.nostrPubkeyHex(stored) } == targetHex
        }
    }

    /**
     * Find Nostr pubkey by Noise key: where they want to be reached. It may be the npub of someone
     * else, see [findTrustedNostrPubkey].
     */
    fun findNostrPubkey(forNoiseKey: ByteArray): String? {
        val keyHex = ContactIdentityResolver.noiseKeyHex(forNoiseKey)
        return synchronized(dataLock) { favorites[keyHex]?.peerNostrPublicKey }
    }

    /** The npub of a Noise key if [findNoiseKey] also leads from it back to that key. */
    fun findTrustedNostrPubkey(forNoiseKey: ByteArray): String? = synchronized(dataLock) {
        favorites[ContactIdentityResolver.noiseKeyHex(forNoiseKey)]?.peerNostrPublicKey
            ?.takeIf { findNoiseKeyLocked(it)?.contentEquals(forNoiseKey) == true }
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
    /** Absent in what older versions stored, which reads as false. */
    val isNostrKeyProven: Boolean = false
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
                isNostrKeyProven = relationship.isNostrKeyProven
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
            isNostrKeyProven = isNostrKeyProven
        )
    }
}
