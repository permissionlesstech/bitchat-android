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
    private var conversationPrefs: SharedPreferences? = null

    fun initialize(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (prefs != null) return
            val sharedPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sharedPrefs
            conversationPrefs = appContext.getSharedPreferences(CONVERSATION_PREFS_NAME, Context.MODE_PRIVATE)
            loadFromPrefsLocked(sharedPrefs)
        }
    }

    @VisibleForTesting
    fun resetForTesting() {
        synchronized(lock) {
            map.clear()
            prefs = null
            conversationPrefs = null
        }
    }

    private fun loadFromPrefsLocked(sharedPrefs: SharedPreferences) {
        val rawEntries = sharedPrefs.all
        map.clear()
        if (rawEntries.isEmpty()) return

        val activeConversationKeys = activeConversationKeysLocked()
        val regular = LinkedHashMap<String, String>()
        val priority = LinkedHashMap<String, String>()
        var droppedAny = false

        for ((key, value) in rawEntries) {
            if (key.isEmpty() || value !is String || value.isEmpty()) continue
            if (key.lowercase() in activeConversationKeys) {
                if (priority.size >= MAX_ENTRIES) {
                    droppedAny = true
                    continue
                }
                priority[key] = value
                if (regular.size + priority.size > MAX_ENTRIES) {
                    val oldestRegular = regular.entries.iterator()
                    if (oldestRegular.hasNext()) {
                        oldestRegular.next()
                        oldestRegular.remove()
                        droppedAny = true
                    }
                }
            } else if (regular.size + priority.size < MAX_ENTRIES) {
                regular[key] = value
            } else {
                droppedAny = true
            }
        }

        map.putAll(regular)
        map.putAll(priority)

        if (droppedAny) {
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
            val evicted = trimToCapLocked(protectedAlias = alias)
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

    private fun trimToCapLocked(protectedAlias: String): List<String> {
        if (map.size <= MAX_ENTRIES) return emptyList()
        val evicted = ArrayList<String>(map.size - MAX_ENTRIES)
        val activeConversationKeys = activeConversationKeysLocked()
        if (activeConversationKeys.isNotEmpty()) {
            val iterator = map.entries.iterator()
            while (map.size > MAX_ENTRIES && iterator.hasNext()) {
                val key = iterator.next().key
                if (key != protectedAlias && key.lowercase() !in activeConversationKeys) {
                    evicted.add(key)
                    iterator.remove()
                }
            }
        }
        val iterator = map.entries.iterator()
        while (map.size > MAX_ENTRIES && iterator.hasNext()) {
            evicted.add(iterator.next().key)
            iterator.remove()
        }
        return evicted
    }

    private fun activeConversationKeysLocked(): Set<String> =
        conversationPrefs?.all?.keys?.mapTo(HashSet()) { it.lowercase() }.orEmpty()
}
