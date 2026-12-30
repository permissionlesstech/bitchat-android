package com.bitchat.android.nostr

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * What it takes to answer a location-channel DM: for each `nostr_<pub16>` conversation, the full
 * key of the other person and the geohash whose identity we talk to them with.
 *
 * Both live in one persisted record that exists only for as long as its conversation does, so
 * neither can be lost while the other remains, and people who merely post in a channel take up no
 * space. Records whose conversation is gone are dropped by [retainStored] on start.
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

    fun initialize(context: Context) = synchronized(lock) {
        if (prefs != null) return
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacy = context.getSharedPreferences(LEGACY_ALIAS_PREFS_NAME, Context.MODE_PRIVATE)
        prefs = stored
        legacyPrefs = legacy
        legacyKeys = legacy.all.mapNotNull { (alias, key) ->
            (key as? String)?.takeIf(String::isNotEmpty)?.let { alias.lowercase() to it.lowercase() }
        }.toMap()

        val upgraded = HashMap<String, Entry>()
        stored.all.forEach { (rawKey, value) ->
            val key = rawKey.lowercase()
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
                    putString(rawKey.lowercase(), entry.encode())
                }
            }
        }
    }

    /** Records who a conversation is with. Without a [geohash], the one already known is kept. */
    fun set(convKey: String, geohash: String?, pubkeyHex: String) {
        if (convKey.isEmpty() || pubkeyHex.isEmpty()) return
        val key = convKey.lowercase()
        synchronized(lock) {
            val entry = Entry(
                geohash?.ifEmpty { null } ?: entries[key]?.geohash,
                pubkeyHex.lowercase()
            )
            recentlySet?.add(key)
            if (entries.put(key, entry) != entry) prefs?.edit { putString(key, entry.encode()) }
        }
    }

    /** The geohash this conversation belongs to, or null if it is not a location-channel DM. */
    fun get(convKey: String): String? = synchronized(lock) { entries[convKey.lowercase()]?.geohash }

    /** The full Nostr key of the person in this conversation. */
    fun pubkey(convKey: String): String? = synchronized(lock) {
        val key = convKey.lowercase()
        entries[key]?.pubkeyHex ?: legacyKeys[key]
    }

    /** The keys of everyone there is a conversation with. */
    fun pubkeys(): Set<String> = synchronized(lock) {
        entries.values.mapNotNullTo(HashSet(legacyKeys.values)) { it.pubkeyHex }
    }

    /**
     * Drops the records of conversations that are no longer stored. Call it once per process, with
     * the ID of every stored conversation, before any deletion that can still be undone.
     * [canonicalID] maps a conversation to the ID it is stored under once the person is a contact.
     */
    fun retainStored(conversationIDs: Collection<String>, canonicalID: (String) -> String) {
        val stored = conversationIDs.mapTo(HashSet()) { it.lowercase() }
        val known = synchronized(lock) {
            if (prefs == null || recentlySet == null) return
            entries.keys.toList()
        }
        // Resolving a contact reads this registry again, so it must not happen under the lock.
        val gone = known.filterNot { it in stored || canonicalID(it).lowercase() in stored }
        synchronized(lock) {
            val recent = recentlySet ?: return
            recentlySet = null
            val removed = gone.filter { it !in recent }
            entries.keys.removeAll(removed.toSet())
            // Older versions also kept the key of an account DM in the alias file only.
            val rescued = stored.filter { entries[it] == null }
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
        }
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
    }
}
