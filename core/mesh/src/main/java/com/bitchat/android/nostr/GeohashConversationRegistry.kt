package com.bitchat.android.nostr

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.bitchat.android.services.ContactIdentityResolver

/**
 * Resolves the source geohash and recipient key for location-channel DMs.
 *
 * Self-describing `nostr_geo_<geohash>_<64hex>` IDs parse directly with zero SharedPreferences
 * writes. Pre-upgrade legacy `nostr_<pub16>` records remain supported until retired or deleted,
 * while legacy aliases explicitly owned by an account DM in `NostrPeerInteropStore` stay isolated
 * from geohash routing and migration.
 */
object GeohashConversationRegistry {
    private const val PREFS_NAME = "geohash_conversation_registry"

    /** Held the key of everyone ever seen in a channel. Read once more, then emptied. */
    private const val LEGACY_ALIAS_PREFS_NAME = "geohash_alias_registry"
    private const val SEPARATOR = '|'

    private data class Entry(val geohash: String?, val pubkeyHex: String?) {
        fun encode() = geohash.orEmpty() + SEPARATOR + pubkeyHex.orEmpty()
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private var legacyKeys: Map<String, String> = emptyMap()

    /** Written since the process started, and so possibly newer than the stored conversations. */
    private var recentlySet: MutableSet<String>? = HashSet()
    private var prefs: SharedPreferences? = null
    private var legacyPrefs: SharedPreferences? = null

    /**
     * Optional predicate returning true when a legacy `nostr_<16hex>` key is explicitly recorded
     * as an account DM alias in `NostrPeerInteropStore`. Wired by phone startup so `:core:mesh`
     * and `:wear` stay decoupled from phone-only interop storage.
     */
    @Volatile
    var isAccountOwnedLegacyAliasProvider: (String) -> Boolean = { false }

    /**
     * False when phone interop storage failed a recoverable read or decryption at startup, so
     * legacy `nostr_<16hex>` ownership cannot be confirmed and legacy migration/pruning defer.
     */
    @Volatile
    var isAccountOwnershipLoadedProvider: () -> Boolean = { true }

    fun initialize(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val legacy = context.getSharedPreferences(LEGACY_ALIAS_PREFS_NAME, Context.MODE_PRIVATE)
            prefs = stored
            legacyPrefs = legacy
            legacyKeys = legacy.all.mapNotNull { (alias, key) ->
                (key as? String)?.takeIf(String::isNotEmpty)?.let { alias.trim().lowercase() to it.trim().lowercase() }
            }.toMap()

            val upgraded = HashMap<String, Entry>()
            stored.all.forEach { (rawKey, value) ->
                val key = rawKey.trim().lowercase()
                val text = value as? String ?: return@forEach
                val entry = if (SEPARATOR in text) {
                    Entry(
                        text.substringBefore(SEPARATOR).ifEmpty { null },
                        text.substringAfter(SEPARATOR).ifEmpty { null }
                    )
                } else {
                    // Earlier versions kept only the geohash here and the key in the alias file.
                    Entry(text.ifEmpty { null }, legacyKeys[key]).also { upgraded[rawKey] = it }
                }
                entries.putIfAbsent(key, entry)
            }
            if (upgraded.isNotEmpty()) {
                stored.edit {
                    upgraded.forEach { (rawKey, entry) ->
                        remove(rawKey)
                        putString(rawKey.trim().lowercase(), entry.encode())
                    }
                }
            }
        }
    }

    /** Records who a legacy conversation is with. Self-describing `nostr_geo_...` IDs are ignored. */
    fun set(convKey: String, geohash: String?, pubkeyHex: String) {
        if (ContactIdentityResolver.isGeohashDmConversationId(convKey)) return
        val key = convKey.trim().lowercase()
        val normalizedPubkey = pubkeyHex.trim().lowercase()
        if (key.isEmpty() || normalizedPubkey.isEmpty()) return
        synchronized(lock) {
            val entry = Entry(
                geohash?.ifEmpty { null } ?: entries[key]?.geohash,
                normalizedPubkey
            )
            recentlySet?.add(key)
            if (entries.put(key, entry) != entry) prefs?.edit { putString(key, entry.encode()) }
        }
    }

    /** The geohash this conversation belongs to, or null if it is not a location-channel DM. */
    fun get(convKey: String): String? {
        ContactIdentityResolver.parseGeohashDmConversationId(convKey)?.let { return it.geohash }
        val key = convKey.trim().lowercase()
        val legacy = synchronized(lock) { entries[key]?.geohash } ?: return null
        if (isAccountOwnedLegacyAliasProvider(key)) return null
        return legacy
    }

    /** The full Nostr key of the person in this conversation. */
    fun pubkey(convKey: String): String? {
        ContactIdentityResolver.parseGeohashDmConversationId(convKey)?.let { return it.pubkeyHex }
        val key = convKey.trim().lowercase()
        val legacy = synchronized(lock) { entries[key]?.pubkeyHex ?: legacyKeys[key] } ?: return null
        if (isAccountOwnedLegacyAliasProvider(key)) return null
        return legacy
    }

    /**
     * Canonicalizes a pre-upgrade legacy `nostr_<16hex>` geohash DM key onto its disjoint
     * `nostr_geo_<geohash>_<64hex>` ID, or returns null when [alias] is not an unambiguous
     * legacy geohash conversation.
     */
    fun canonicalLegacyConversationId(alias: String): String? {
        val geohash = get(alias) ?: return null
        if (!isAccountOwnershipLoadedProvider()) return alias.trim().lowercase()
        return pubkey(alias)
            ?.let { pubkey -> ContactIdentityResolver.geohashDmConversationId(geohash, pubkey) }
            ?: alias.trim().lowercase()
    }

    /** The keys of everyone there is a conversation with. */
    fun pubkeys(): Set<String> = synchronized(lock) {
        entries.values.mapNotNullTo(HashSet(legacyKeys.values)) { it.pubkeyHex }
    }

    /** Removes a legacy `nostr_<16hex>` registry entry once its conversation deletion finalizes. */
    fun remove(convKey: String) {
        val key = convKey.trim().lowercase()
        synchronized(lock) {
            entries.remove(key)
            recentlySet?.remove(key)
            val stored = prefs ?: return
            stored.edit {
                stored.all.keys
                    .filter { it.trim().equals(key, ignoreCase = true) }
                    .forEach(::remove)
                remove(convKey)
                remove(key)
            }
        }
    }

    /**
     * Drops the records of conversations that are no longer stored and any legacy aliases now
     * owned by account DMs in `NostrPeerInteropStore`. Call it once per process, with the ID of
     * every stored conversation, before any deletion that can still be undone.
     * [canonicalID] maps a conversation to the ID it is stored under once migrated or a contact.
     * [onLegacyGeohashRetired] runs outside the lock for each retired pre-upgrade geohash key.
     */
    fun retainStored(
        conversationIDs: Collection<String>,
        onLegacyGeohashRetired: (String) -> Unit = {},
        canonicalID: (String) -> String
    ) {
        if (!isAccountOwnershipLoadedProvider()) return
        val stored = conversationIDs.mapTo(HashSet()) { it.trim().lowercase() }
        val (knownGeohashFlags, legacyKeySet) = synchronized(lock) {
            if (prefs == null || recentlySet == null) return
            entries.mapValues { it.value.geohash != null } to legacyKeys.keys.toSet()
        }
        // Evaluate contact/interop lookups outside lock (they may read this registry or await interop load).
        val accountOwned = (knownGeohashFlags.keys + stored.filter { it in legacyKeySet })
            .filterTo(HashSet()) { isAccountOwnedLegacyAliasProvider(it) }
        val gone = knownGeohashFlags.keys.filter { key ->
            key in accountOwned || (key !in stored && canonicalID(key).lowercase() !in stored)
        }
        val retiredLegacyGeohashes = synchronized(lock) {
            val recent = recentlySet ?: return
            recentlySet = null
            val removed = gone.filter { it !in recent }
            val retired = removed.filter { key ->
                knownGeohashFlags[key] == true && key !in accountOwned
            }
            entries.keys.removeAll(removed.toSet())
            // Older versions also kept the key of an account DM in the alias file only.
            // Never re-insert aliases already owned by NostrPeerInteropStore.
            val rescued = stored
                .filter { entries[it] == null && it !in accountOwned }
                .mapNotNull { key -> legacyKeys[key]?.let { key to Entry(geohash = null, it) } }
            entries.putAll(rescued)
            prefs?.edit {
                removed.forEach(::remove)
                rescued.forEach { (key, entry) -> putString(key, entry.encode()) }
            }
            if (legacyKeys.isNotEmpty()) {
                legacyKeys = emptyMap()
                legacyPrefs?.edit { clear() }
            }
            retired
        }
        retiredLegacyGeohashes.forEach(onLegacyGeohashRetired)
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        legacyKeys = emptyMap()
        prefs?.edit { clear() }
        legacyPrefs?.edit { clear() }
        Unit
    }

    /** Forgets everything in memory, as a new process would. */
    internal fun resetForTesting() = synchronized(lock) {
        entries.clear()
        legacyKeys = emptyMap()
        recentlySet = HashSet()
        prefs = null
        legacyPrefs = null
        isAccountOwnedLegacyAliasProvider = { false }
        isAccountOwnershipLoadedProvider = { true }
    }
}
