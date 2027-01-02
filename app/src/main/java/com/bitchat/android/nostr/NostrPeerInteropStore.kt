package com.bitchat.android.nostr

import android.content.Context
import android.util.Log
import com.bitchat.android.services.AndroidConversationStorageCipher
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ConversationStorageCipher
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Detected or preferred wire mode for a remote account-level Nostr public key.
 * Raw wire values match iOS `NostrPeerWireMode` byte-for-byte.
 */
enum class NostrPeerWireMode(val wireValue: String) {
    /** BitChat-native `bitchat1:` packet inside BitChat legacy `v2:` envelope. */
    BITCHAT_LEGACY_V2("bitchatLegacyV2"),

    /** BitChat-native `bitchat1:` packet inside standard NIP-44 v2 / NIP-17 envelope. */
    BITCHAT_NIP44_V2("bitchatNIP44v2"),

    /** Standard NIP-17 / NIP-44 v2 plaintext DM (Damus, Amethyst, Primal, 0xchat, etc.). */
    STANDARD_NIP17_PLAINTEXT("standardNIP17Plaintext");

    val usesStandardNip44: Boolean
        get() = this == BITCHAT_NIP44_V2 || this == STANDARD_NIP17_PLAINTEXT

    val expectsPlaintextRumor: Boolean
        get() = this == STANDARD_NIP17_PLAINTEXT

    companion object {
        fun fromWireValue(value: String): NostrPeerWireMode? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * Thread-safe, bounded, Keystore-encrypted registry of account-level Nostr peer wire modes,
 * account-DM virtual conversation aliases (`nostr_<16hex>` -> 64-hex pubkey), kind-10050
 * DM relay hints, and the rumor IDs of standard NIP-17 messages this device sent.
 *
 * The sealed file is read off the main thread. Every accessor waits until that load has
 * finished, so no reader sees a half-loaded store and no write can overwrite unread data.
 *
 * Geohash conversations are NEVER stored here.
 */
class NostrPeerInteropStore internal constructor(
    file: File? = null,
    cipher: ConversationStorageCipher? = null,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 }
) {
    companion object {
        private const val TAG = "NostrPeerInteropStore"
        const val MAX_TRACKED_PEERS = 1024
        const val MAX_RELAYS_PER_PEER = 8
        /**
         * How long a sent rumor ID is kept. Gift wraps are only ever backdated, and the account
         * subscription replays the last 48 hours, so a self-copy cannot come back later than
         * 48 hours after it was sent; the rest is margin for clock changes.
         */
        const val OWN_OUTGOING_RUMOR_RETENTION_SECONDS = 72L * 60 * 60

        /** Bounds memory and file size; far above what a person sends within the retention. */
        const val MAX_OWN_OUTGOING_RUMORS = 4096

        private const val KEY_ALIAS = "bitchat_nostr_interop_v1"
        private const val STORAGE_DIR = "nostr_interop"
        private const val STORAGE_FILE = "peer_interop.bin"
        private const val STORAGE_VERSION = 1
        private val AAD_LABEL = "bitchat-nostr-interop/$STORAGE_FILE".toByteArray(Charsets.UTF_8)
        private val HEX_16_REGEX = Regex("^[0-9a-f]{16}$")
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

        val shared: NostrPeerInteropStore = NostrPeerInteropStore()
    }

    private val lock = Any()
    private val gson = Gson()

    private var storageFile: File? = file
    private var storageCipher: ConversationStorageCipher? = cipher

    private val modesByPubkey = LinkedHashMap<String, NostrPeerWireMode>()
    private val dmRelaysByPubkey = LinkedHashMap<String, List<String>>()
    private val accountAliases = LinkedHashMap<String, String>()
    /** Rumor ID -> send time in epoch seconds, oldest first. */
    private val ownOutgoingRumors = LinkedHashMap<String, Long>()

    /** Open while the sealed file is still being read; accessors wait on it. */
    @Volatile
    private var loadGate: CountDownLatch? = null
    private var ownershipLoadFailed: Boolean = false

    init {
        if (file != null && cipher != null) {
            loadLocked()
        }
    }

    /**
     * Configures encrypted at-rest storage under `noBackupFilesDir/nostr_interop/peer_interop.bin`
     * and starts loading previously persisted entries on an I/O thread. Returns immediately.
     */
    fun initialize(context: Context) {
        val dir = File(context.applicationContext.noBackupFilesDir, STORAGE_DIR)
        startLoading(File(dir, STORAGE_FILE), AndroidConversationStorageCipher(KEY_ALIAS))
        ContactDirectory.accountDmPubkeyProvider = this::accountDmPubkey
        GeohashConversationRegistry.isAccountOwnedLegacyAliasProvider = this::hasExplicitAccountAlias
        GeohashConversationRegistry.isAccountOwnershipLoadedProvider = this::isAccountOwnershipLoaded
    }

    /** Points the store at [file] and reads it through [runInBackground]. */
    internal fun startLoading(
        file: File,
        cipher: ConversationStorageCipher,
        runInBackground: (() -> Unit) -> Unit = { task ->
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { task() }
        }
    ) {
        val gate = CountDownLatch(1)
        synchronized(lock) {
            storageFile = file
            storageCipher = cipher
            ownershipLoadFailed = false
            loadGate = gate
        }
        runInBackground {
            try {
                synchronized(lock) { loadLocked() }
            } finally {
                gate.countDown()
            }
        }
    }

    private fun awaitLoaded() {
        val gate = loadGate ?: return
        if (gate.count > 0L) gate.await()
    }

    fun recordMode(mode: NostrPeerWireMode, pubkeyHex: String) {
        val normalized = normalizePubkey(pubkeyHex) ?: return
        awaitLoaded()
        synchronized(lock) {
            if (modesByPubkey[normalized] == mode) return
            putBounded(modesByPubkey, normalized, mode)
            persistLocked()
        }
    }

    fun mode(pubkeyHex: String): NostrPeerWireMode? {
        val normalized = normalizePubkey(pubkeyHex) ?: return null
        awaitLoaded()
        synchronized(lock) {
            return modesByPubkey[normalized]
        }
    }

    fun allModes(): Map<String, NostrPeerWireMode> {
        awaitLoaded()
        return synchronized(lock) { LinkedHashMap(modesByPubkey) }
    }

    /** Remembers a standard NIP-17 rumor this device sent, so its echoed self-copy is ignored. */
    fun recordOwnOutgoingRumor(rumorId: String) {
        val normalized = normalizePubkey(rumorId) ?: return
        awaitLoaded()
        synchronized(lock) {
            if (ownOutgoingRumors.containsKey(normalized)) return
            ownOutgoingRumors[normalized] = nowSeconds()
            pruneOwnOutgoingRumorsLocked()
            persistLocked()
        }
    }

    fun isOwnOutgoingRumor(rumorId: String): Boolean {
        val normalized = normalizePubkey(rumorId) ?: return false
        awaitLoaded()
        return synchronized(lock) { ownOutgoingRumors.containsKey(normalized) }
    }

    /** Drops rumors past the retention, then the oldest beyond [MAX_OWN_OUTGOING_RUMORS]. */
    private fun pruneOwnOutgoingRumorsLocked() {
        val cutoff = nowSeconds() - OWN_OUTGOING_RUMOR_RETENTION_SECONDS
        ownOutgoingRumors.entries.removeAll { it.value < cutoff }
        val iterator = ownOutgoingRumors.keys.iterator()
        while (ownOutgoingRumors.size > MAX_OWN_OUTGOING_RUMORS && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    /**
     * Records an account-mailbox virtual conversation key (`nostr_<16hex>` or collision-fallback
     * `nostr_<64hex>` -> 64-hex pubkey). Never call this for geohash DMs.
     */
    fun recordAccountDmAlias(convKey: String, pubkeyHex: String) {
        val normalized = normalizePubkey(pubkeyHex) ?: return
        val trimmedKey = convKey.trim().lowercase()
        val shortKey = "nostr_${normalized.take(16)}"
        val fullKey = "nostr_$normalized"
        if (trimmedKey != shortKey && trimmedKey != fullKey) return
        awaitLoaded()
        synchronized(lock) {
            if (accountAliases[trimmedKey] == normalized) return
            putBounded(accountAliases, trimmedKey, normalized)
            persistLocked()
        }
    }

    /**
     * False when an existing sealed interop file failed a recoverable read or Keystore decryption
     * during startup load, so legacy `nostr_<16hex>` account ownership cannot be confirmed safely.
     */
    fun isAccountOwnershipLoaded(): Boolean {
        awaitLoaded()
        return synchronized(lock) { !ownershipLoadFailed }
    }

    /**
     * True iff [convKey] is a legacy `nostr_<16hex>` key explicitly recorded as a 1:1 account DM
     * alias in [accountAliases] (never falls back to group-shared [modesByPubkey]).
     */
    fun hasExplicitAccountAlias(convKey: String): Boolean {
        val normalized = convKey.trim().lowercase()
        if (!normalized.startsWith("nostr_")) return false
        val suffix = normalized.removePrefix("nostr_")
        if (suffix.length != 16 || !HEX_16_REGEX.matches(suffix)) return false
        awaitLoaded()
        return synchronized(lock) { accountAliases.containsKey(normalized) }
    }

    /**
     * Resolves an account-mailbox virtual conversation key (`nostr_<16hex>` or `nostr_<64hex>`)
     * to its 64-hex pubkey. Callers must check `GeohashConversationRegistry.get(convKey)` first
     * so geohash DMs stay isolated.
     */
    fun accountDmPubkey(convKey: String): String? {
        val normalized = convKey.trim().lowercase()
        if (!normalized.startsWith("nostr_")) return null
        val suffix = normalized.removePrefix("nostr_")
        val isFullPubkey = suffix.length == 64 && normalizePubkey(suffix) != null
        if (suffix.length != 16 && !isFullPubkey) return null
        val normalizedKey = "nostr_$suffix"
        awaitLoaded()
        synchronized(lock) {
            accountAliases[normalizedKey]?.let { return it }
            if (isFullPubkey) return null
            return modesByPubkey.keys
                .filter { it.startsWith(suffix) && !accountAliases.containsKey("nostr_$it") }
                .singleOrNull()
        }
    }

    fun recordDmRelays(relays: List<String>, pubkeyHex: String) {
        val normalized = normalizePubkey(pubkeyHex) ?: return
        val sanitized = relays
            .mapNotNull(NostrProtocol::normalizeRelayUrl)
            .distinct()
            .take(MAX_RELAYS_PER_PEER)
        awaitLoaded()
        synchronized(lock) {
            val previous = dmRelaysByPubkey[normalized]
            if (sanitized.isEmpty()) {
                if (previous == null) return
                dmRelaysByPubkey.remove(normalized)
            } else {
                if (previous == sanitized) return
                putBounded(dmRelaysByPubkey, normalized, sanitized)
            }
            persistLocked()
        }
    }

    fun dmRelays(pubkeyHex: String): List<String> {
        val normalized = normalizePubkey(pubkeyHex) ?: return emptyList()
        awaitLoaded()
        synchronized(lock) {
            return dmRelaysByPubkey[normalized].orEmpty()
        }
    }

    /**
     * Panic wipe: clears in-memory state, destroys the Android Keystore key, and deletes the
     * sealed file on disk. Returns `true` only when both key destruction and file removal succeed.
     */
    fun resetForPanic(): Boolean {
        // A load still in flight would otherwise restore the wiped entries afterwards.
        awaitLoaded()
        return synchronized(lock) { wipeLocked() }
    }

    private fun wipeLocked(): Boolean {
        modesByPubkey.clear()
        dmRelaysByPubkey.clear()
        accountAliases.clear()
        ownOutgoingRumors.clear()
        ownershipLoadFailed = false

        val cipher = storageCipher
        val file = storageFile
        val keyDestroyed = if (cipher != null) {
            runCatching { cipher.destroyKey() }.isSuccess
        } else {
            true
        }
        val filesDeleted = if (file != null) {
            listOf(file, File(file.path + ".tmp")).all { !it.exists() || it.delete() }
        } else {
            true
        }
        return keyDestroyed && filesDeleted
    }

    internal fun resetForTesting(
        file: File? = null,
        cipher: ConversationStorageCipher? = null
    ) = synchronized(lock) {
        modesByPubkey.clear()
        dmRelaysByPubkey.clear()
        accountAliases.clear()
        ownOutgoingRumors.clear()
        ownershipLoadFailed = false
        loadGate = null
        storageFile = file
        storageCipher = cipher
        if (file != null && cipher != null) {
            loadLocked()
        }
    }

    private fun <V> putBounded(map: LinkedHashMap<String, V>, key: String, value: V) {
        if (map.containsKey(key)) {
            map.remove(key)
        } else {
            while (map.size >= MAX_TRACKED_PEERS) {
                val eldest = map.keys.firstOrNull() ?: break
                map.remove(eldest)
            }
        }
        map[key] = value
    }

    /** Lowercases a 64-hex pubkey or event ID, or returns null. */
    private fun normalizePubkey(pubkeyHex: String): String? {
        val normalized = pubkeyHex.trim().lowercase()
        return normalized.takeIf { HEX_64_REGEX.matches(it) }
    }

    private fun loadLocked() {
        ownershipLoadFailed = false
        val file = storageFile ?: return
        val cipher = storageCipher ?: return
        if (!file.exists()) return

        val sealed = try {
            file.readBytes()
        } catch (e: IOException) {
            ownershipLoadFailed = true
            Log.w(TAG, "Unable to read sealed interop store: ${e.message}")
            return
        } catch (e: SecurityException) {
            ownershipLoadFailed = true
            Log.w(TAG, "Unable to read sealed interop store: ${e.message}")
            return
        }

        val plaintext = try {
            cipher.decrypt(sealed, AAD_LABEL)
        } catch (_: AEADBadTagException) {
            Log.w(TAG, "Interop store authentication failed; ignoring corrupt file")
            return
        } catch (_: IllegalArgumentException) {
            Log.w(TAG, "Interop store envelope invalid; ignoring corrupt file")
            return
        } catch (e: Exception) {
            ownershipLoadFailed = true
            Log.w(TAG, "Interop store decryption unavailable: ${e.message}")
            return
        }

        try {
            val root = JsonParser.parseString(String(plaintext, Charsets.UTF_8))
            if (!root.isJsonObject) return
            val obj = root.asJsonObject
            if (obj.get("version")?.asInt != STORAGE_VERSION) return

            modesByPubkey.clear()
            dmRelaysByPubkey.clear()
            accountAliases.clear()
            ownOutgoingRumors.clear()

            obj.getAsJsonObject("modes")?.entrySet()?.forEach { (key, value) ->
                val pub = normalizePubkey(key) ?: return@forEach
                val mode = value.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.let(NostrPeerWireMode::fromWireValue)
                    ?: return@forEach
                putBounded(modesByPubkey, pub, mode)
            }

            obj.getAsJsonObject("dmRelays")?.entrySet()?.forEach { (key, value) ->
                val pub = normalizePubkey(key) ?: return@forEach
                if (!value.isJsonArray) return@forEach
                val relays = value.asJsonArray
                    .mapNotNull { it.takeIf { el -> el.isJsonPrimitive }?.asString }
                    .mapNotNull(NostrProtocol::normalizeRelayUrl)
                    .distinct()
                    .take(MAX_RELAYS_PER_PEER)
                if (relays.isNotEmpty()) {
                    putBounded(dmRelaysByPubkey, pub, relays)
                }
            }

            obj.getAsJsonObject("accountAliases")?.entrySet()?.forEach { (key, value) ->
                val pub = value.takeIf { it.isJsonPrimitive }?.asString?.let(::normalizePubkey)
                    ?: return@forEach
                val shortKey = "nostr_${pub.take(16)}"
                val fullKey = "nostr_$pub"
                if (key == shortKey || key == fullKey) {
                    putBounded(accountAliases, key, pub)
                }
            }

            // Absent in files written before this field existed.
            obj.get("ownOutgoingRumors")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()
                ?.sortedBy { (_, sentAt) -> sentAt.takeIf { it.isJsonPrimitive }?.asLong ?: 0L }
                ?.forEach { (key, sentAt) ->
                    val id = normalizePubkey(key) ?: return@forEach
                    val seconds = sentAt.takeIf { it.isJsonPrimitive }?.asLong ?: return@forEach
                    ownOutgoingRumors[id] = seconds
                }
            pruneOwnOutgoingRumorsLocked()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse interop store payload: ${e.message}")
        } finally {
            plaintext.fill(0)
        }
    }

    private fun persistLocked(): Boolean {
        val file = storageFile ?: return true
        val cipher = storageCipher ?: return true
        if (ownershipLoadFailed) {
            val pendingModes = LinkedHashMap(modesByPubkey)
            val pendingRelays = LinkedHashMap(dmRelaysByPubkey)
            val pendingAliases = LinkedHashMap(accountAliases)
            val pendingRumors = LinkedHashMap(ownOutgoingRumors)
            loadLocked()
            pendingModes.forEach { (pub, mode) -> putBounded(modesByPubkey, pub, mode) }
            pendingRelays.forEach { (pub, relays) -> putBounded(dmRelaysByPubkey, pub, relays) }
            pendingAliases.forEach { (alias, pub) -> putBounded(accountAliases, alias, pub) }
            pendingRumors.forEach { (id, sentAt) -> ownOutgoingRumors[id] = sentAt }
            pruneOwnOutgoingRumorsLocked()
            if (ownershipLoadFailed) return false
        }
        val temporary = File(file.path + ".tmp")

        val payload = JsonObject().apply {
            addProperty("version", STORAGE_VERSION)
            add("modes", JsonObject().apply {
                modesByPubkey.forEach { (pub, mode) -> addProperty(pub, mode.wireValue) }
            })
            add("dmRelays", JsonObject().apply {
                dmRelaysByPubkey.forEach { (pub, relays) -> add(pub, gson.toJsonTree(relays)) }
            })
            add("accountAliases", JsonObject().apply {
                accountAliases.forEach { (alias, pub) -> addProperty(alias, pub) }
            })
            add("ownOutgoingRumors", JsonObject().apply {
                ownOutgoingRumors.forEach { (id, sentAt) -> addProperty(id, sentAt) }
            })
        }
        val plaintext = gson.toJson(payload).toByteArray(Charsets.UTF_8)
        return try {
            val sealed = cipher.encrypt(plaintext, AAD_LABEL)
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { output ->
                output.write(sealed)
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: IOException) {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            true
        } catch (_: IOException) {
            temporary.delete()
            false
        } catch (_: GeneralSecurityException) {
            temporary.delete()
            false
        } catch (_: RuntimeException) {
            temporary.delete()
            false
        } finally {
            plaintext.fill(0)
        }
    }
}
