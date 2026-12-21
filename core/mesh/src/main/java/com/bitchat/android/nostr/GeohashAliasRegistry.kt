package com.bitchat.android.nostr

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit

/**
 * GeohashAliasRegistry
 * - Global, thread-safe, bounded registry for alias->Nostr pubkey mappings
 *   (e.g., nostr_<pub16> -> pubkeyHex)
 * - Persisted to SharedPreferences to survive app restarts.
 */
object GeohashAliasRegistry {
    const val MAX_ENTRIES = 1024
    private const val PREFS_NAME = "geohash_alias_registry"
    private const val CONVERSATION_PREFS_NAME = "geohash_conversation_registry"

    private val lock = Any()
    private val map = LinkedHashMap<String, String>()
    private var prefs: SharedPreferences? = null

    fun initialize(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (prefs != null) return
            val sharedPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sharedPrefs
            loadFromPrefsLocked(appContext, sharedPrefs)
        }
    }

    @VisibleForTesting
    fun resetForTesting() {
        synchronized(lock) {
            map.clear()
            prefs = null
        }
    }

    private fun loadFromPrefsLocked(context: Context, sharedPrefs: SharedPreferences) {
        val validEntries = sharedPrefs.all.mapNotNull { (key, value) ->
            if (key.isNotEmpty() && value is String && value.isNotEmpty()) key to value else null
        }
        val orderedEntries = if (validEntries.isNotEmpty()) {
            val activeConversationKeys = runCatching {
                context.getSharedPreferences(CONVERSATION_PREFS_NAME, Context.MODE_PRIVATE)
                    .all.keys
                    .mapTo(HashSet()) { it.lowercase() }
            }.getOrDefault(emptySet())
            val (priority, regular) = validEntries.partition { (key, _) ->
                key.lowercase() in activeConversationKeys
            }
            regular + priority
        } else {
            emptyList()
        }

        map.clear()
        map.putAll(orderedEntries)
        val evicted = trimToCapLocked()
        if (evicted.isNotEmpty()) {
            sharedPrefs.edit {
                clear()
                map.forEach { (key, value) -> putString(key, value) }
            }
        }
    }

    fun put(alias: String, pubkeyHex: String) {
        if (alias.isEmpty() || pubkeyHex.isEmpty()) return
        synchronized(lock) {
            val previous = map.remove(alias)
            map[alias] = pubkeyHex
            val evicted = trimToCapLocked()
            if (previous != pubkeyHex) {
                prefs?.edit {
                    evicted.forEach(::remove)
                    putString(alias, pubkeyHex)
                }
            }
        }
    }

    fun get(alias: String): String? = synchronized(lock) { map[alias] }

    fun contains(alias: String): Boolean = synchronized(lock) { map.containsKey(alias) }

    fun snapshot(): Map<String, String> = synchronized(lock) { LinkedHashMap(map) }

    fun clear() = synchronized(lock) {
        map.clear()
        prefs?.edit { clear() }
    }

    private fun trimToCapLocked(): List<String> {
        if (map.size <= MAX_ENTRIES) return emptyList()
        val evicted = ArrayList<String>(map.size - MAX_ENTRIES)
        val iterator = map.entries.iterator()
        while (map.size > MAX_ENTRIES && iterator.hasNext()) {
            evicted.add(iterator.next().key)
            iterator.remove()
        }
        return evicted
    }
}
