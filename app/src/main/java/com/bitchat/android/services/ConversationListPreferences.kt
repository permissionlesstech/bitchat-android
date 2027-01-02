package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.nostr.GeohashConversationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Small encrypted, immediately observable preferences for conversation-list organization.
 *
 * Message history remains in SQLite; these compact sets and drafts belong in the app's existing
 * Keystore-backed preference store. Panic clearing the identity store also removes these values.
 */
class ConversationListPreferences private constructor(
    private val stateManager: SecureIdentityStateManager,
    private val canonicalize: (String) -> String
) {
    private constructor(context: Context) : this(
        SecureIdentityStateManager(context.applicationContext),
        ContactDirectory::canonicalConversationId
    )

    internal constructor(
        stateManager: SecureIdentityStateManager,
        testOnly: Boolean,
        canonicalize: (String) -> String = ContactDirectory::canonicalConversationId
    ) : this(stateManager, canonicalize) {
        require(testOnly) { "Injected conversation preferences are test-only" }
    }

    companion object {
        private const val PINNED_KEY = "conversation_pinned_v1"
        private const val MUTED_KEY = "conversation_muted_v1"
        private const val DRAFTS_KEY = "conversation_drafts_v1"
        private const val MAX_DRAFT_CHARS = 8_000
        private const val MAX_DRAFTS = 50
        private const val MAX_DRAFT_CHARS_TOTAL = 128_000

        @Volatile
        private var instance: ConversationListPreferences? = null

        fun getInstance(context: Context): ConversationListPreferences =
            instance ?: synchronized(this) {
                instance ?: ConversationListPreferences(context.applicationContext).also {
                    instance = it
                }
            }
    }

    private val _pinned: MutableStateFlow<Set<String>>
    val pinned: StateFlow<Set<String>>
    private val _muted: MutableStateFlow<Set<String>>
    val muted: StateFlow<Set<String>>
    private val _drafts: MutableStateFlow<Map<String, String>>
    val drafts: StateFlow<Map<String, String>>

    /**
     * Raw pre-upgrade legacy geohash aliases (`nostr_<16hex>`) that migrated onto self-describing
     * `nostr_geo_...` keys during initial preference loading, or `null` if initial loading failed.
     */
    val startupLegacyGeohashAliases: Set<String>?

    init {
        val migratedLegacyGeohashAliases = linkedSetOf<String>()
        var loadFailed = !GeohashConversationRegistry.isAccountOwnershipLoadedProvider()
        val onLoadFailed = { loadFailed = true }
        _pinned = MutableStateFlow(loadSet(PINNED_KEY, migratedLegacyGeohashAliases, onLoadFailed))
        pinned = _pinned.asStateFlow()
        _muted = MutableStateFlow(loadSet(MUTED_KEY, migratedLegacyGeohashAliases, onLoadFailed))
        muted = _muted.asStateFlow()
        _drafts = MutableStateFlow(loadDrafts(migratedLegacyGeohashAliases, onLoadFailed))
        drafts = _drafts.asStateFlow()
        if (!GeohashConversationRegistry.isAccountOwnershipLoadedProvider()) loadFailed = true
        startupLegacyGeohashAliases =
            if (loadFailed) null else migratedLegacyGeohashAliases.toSet()
    }

    fun togglePinned(conversationID: String) {
        _pinned.value = _pinned.value.toggle(normalize(conversationID))
        saveSet(PINNED_KEY, _pinned.value)
    }

    fun toggleMuted(conversationID: String) {
        _muted.value = _muted.value.toggle(normalize(conversationID))
        saveSet(MUTED_KEY, _muted.value)
    }

    fun isMuted(
        conversationID: String,
        includeDeferredLegacyGeohash: Boolean = false
    ): Boolean {
        val normalized = normalize(conversationID)
        if (normalized in _muted.value) return true
        if (!includeDeferredLegacyGeohash) return false
        val parsed = ContactIdentityResolver.parseGeohashDmConversationId(normalized) ?: return false
        val legacyAlias = "nostr_${parsed.pubkeyHex.take(16)}"
        return legacyAlias in _muted.value &&
            GeohashConversationRegistry.get(legacyAlias)?.equals(parsed.geohash, ignoreCase = true) == true &&
            GeohashConversationRegistry.pubkey(legacyAlias)?.equals(parsed.pubkeyHex, ignoreCase = true) == true
    }

    fun isPinned(conversationID: String): Boolean =
        normalize(conversationID) in _pinned.value

    fun draftFor(conversationID: String): String? =
        _drafts.value[normalize(conversationID)]

    @Synchronized
    fun setDraft(conversationID: String, text: String) =
        storeDraft(conversationID, text, MAX_DRAFT_CHARS)

    /**
     * Returns [text] that could not be sent, on lines of its own above what was typed since. It is
     * nowhere else any more, so it is kept whole, also if it is longer than other drafts may be.
     */
    @Synchronized
    fun returnToDraft(conversationID: String, text: String) {
        if (text.isBlank()) return
        val typedSince = draftFor(conversationID)
        storeDraft(
            conversationID,
            if (typedSince == null) text else "$text\n$typedSince",
            MAX_DRAFT_CHARS_TOTAL
        )
    }

    private fun storeDraft(conversationID: String, text: String, maxChars: Int) {
        val key = normalize(conversationID)
        val updated = _drafts.value.toMutableMap()
        // Reinsert edited drafts at the end so bounded eviction approximates least-recently-used.
        updated.remove(key)
        val bounded = text.take(maxChars)
        if (bounded.isNotBlank()) updated[key] = bounded
        val retained = boundDrafts(updated)
        _drafts.value = retained
        saveDrafts(retained)
    }

    /** Puts [text] on a new line below the draft, unless the draft already ends with it. */
    @Synchronized
    fun addToDraft(conversationID: String, text: String) {
        val draft = draftFor(conversationID)?.trimEnd().orEmpty()
        if (draft == text || draft.endsWith("\n$text")) return
        setDraft(conversationID, if (draft.isEmpty()) text else "$draft\n$text")
    }

    @Synchronized
    fun removeConversation(conversationID: String) {
        val key = normalize(conversationID)
        _pinned.value = _pinned.value - key
        _muted.value = _muted.value - key
        _drafts.value = _drafts.value - key
        saveSet(PINNED_KEY, _pinned.value)
        saveSet(MUTED_KEY, _muted.value)
        saveDrafts(_drafts.value)
    }

    /**
     * Re-key list preferences when a transient mesh ID becomes a stable contact identity.
     * Without this, pin, mute, and draft state appears to disappear after a Noise/favorite update.
     */
    fun canonicalizeAliases() {
        val canonicalPinned = _pinned.value.mapTo(linkedSetOf(), ::normalize)
        val canonicalMuted = _muted.value.mapTo(linkedSetOf(), ::normalize)
        val canonicalDrafts = linkedMapOf<String, String>()
        _drafts.value.forEach { (conversationID, draft) ->
            canonicalDrafts[normalize(conversationID)] = draft
        }

        if (canonicalPinned != _pinned.value) {
            _pinned.value = canonicalPinned
            saveSet(PINNED_KEY, canonicalPinned)
        }
        if (canonicalMuted != _muted.value) {
            _muted.value = canonicalMuted
            saveSet(MUTED_KEY, canonicalMuted)
        }
        if (canonicalDrafts != _drafts.value) {
            val bounded = boundDrafts(canonicalDrafts)
            _drafts.value = bounded
            saveDrafts(bounded)
        }
    }

    fun clearInMemory() {
        _pinned.value = emptySet()
        _muted.value = emptySet()
        _drafts.value = emptyMap()
    }

    fun clearAll(): Boolean {
        val cleared = stateManager.clearSecureValuesSynchronously(
            PINNED_KEY,
            MUTED_KEY,
            DRAFTS_KEY
        )
        clearInMemory()
        return cleared
    }

    private fun loadSet(
        key: String,
        migratedLegacyGeohashAliases: MutableSet<String>,
        onLoadFailed: () -> Unit
    ): Set<String> = try {
        val array = JSONArray(stateManager.getSecureValue(key) ?: return emptySet())
        var needsMigration = false
        val migrated = mutableListOf<String>()
        val loaded = buildSet {
            for (index in 0 until array.length()) {
                val raw = array.getString(index)
                val normalized = normalize(raw)
                if (normalized != raw) needsMigration = true
                if (ContactIdentityResolver.isNostrAlias(raw) &&
                    ContactIdentityResolver.isGeohashDmConversationId(normalized)
                ) {
                    migrated.add(raw.trim().lowercase())
                }
                add(normalized)
            }
        }
        if (needsMigration) {
            try {
                saveSet(key, loaded)
            } catch (_: Exception) {
                onLoadFailed()
                return loaded
            }
        }
        migratedLegacyGeohashAliases.addAll(migrated)
        loaded
    } catch (_: JSONException) {
        emptySet()
    } catch (_: Exception) {
        onLoadFailed()
        emptySet()
    }

    private fun saveSet(key: String, values: Set<String>) {
        stateManager.storeSecureValue(key, JSONArray(values.sorted()).toString())
    }

    private fun loadDrafts(
        migratedLegacyGeohashAliases: MutableSet<String>,
        onLoadFailed: () -> Unit
    ): Map<String, String> = try {
        val json = JSONObject(stateManager.getSecureValue(DRAFTS_KEY) ?: return emptyMap())
        var needsMigration = false
        val migrated = mutableListOf<String>()
        val loaded = buildMap {
            json.keys().forEach { key ->
                val normalized = normalize(key)
                if (normalized != key) needsMigration = true
                json.optString(key).takeIf(String::isNotBlank)?.let {
                    if (ContactIdentityResolver.isNostrAlias(key) &&
                        ContactIdentityResolver.isGeohashDmConversationId(normalized)
                    ) {
                        migrated.add(key.trim().lowercase())
                    }
                    put(normalized, it.take(MAX_DRAFT_CHARS_TOTAL))
                }
            }
        }
        val bounded = boundDrafts(loaded)
        if (needsMigration) {
            try {
                saveDrafts(bounded)
            } catch (_: Exception) {
                onLoadFailed()
                return bounded
            }
        }
        migratedLegacyGeohashAliases.addAll(migrated)
        bounded
    } catch (_: JSONException) {
        emptyMap()
    } catch (_: Exception) {
        onLoadFailed()
        emptyMap()
    }

    private fun saveDrafts(values: Map<String, String>) {
        stateManager.storeSecureValue(
            DRAFTS_KEY,
            JSONObject().apply {
                values.forEach { (key, value) -> put(key, value) }
            }.toString()
        )
    }

    private fun Set<String>.toggle(value: String): Set<String> =
        if (value in this) this - value else this + value

    private fun normalize(value: String): String =
        canonicalize(value).lowercase()

    private fun boundDrafts(values: Map<String, String>): Map<String, String> {
        val retained = LinkedHashMap(values)
        while (
            retained.size > MAX_DRAFTS ||
            retained.values.sumOf(String::length) > MAX_DRAFT_CHARS_TOTAL
        ) {
            val oldest = retained.keys.firstOrNull() ?: break
            retained.remove(oldest)
        }
        return retained
    }

}
