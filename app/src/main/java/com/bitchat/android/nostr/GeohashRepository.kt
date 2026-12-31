package com.bitchat.android.nostr

import android.app.Application
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.GeoPerson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

/**
 * GeohashRepository
 * - Owns geohash participant tracking and nickname caching
 * - Maintains lightweight state for geohash-related UI
 */
class GeohashRepository(
    private val application: Application,
    private val state: ChatState,
    private val dataManager: com.bitchat.android.services.DataManager,
    private val scope: CoroutineScope,
    private val participantStore: GeohashParticipantStore = GeohashParticipantStore()
) {
    companion object {
        private const val PRESENCE_REFRESH_INTERVAL_MS = 100L
    }

    // Shared-store collectors may resume inline while the store's monitor is held.
    // Scheduling must not acquire the UI projection monitor in that callback.
    private val presenceRefreshLock = Any()
    private var presenceRefreshJob: Job? = null
    private val geohashParticipants get() = participantStore.snapshots.value.participants
    private val geoNicknames get() = participantStore.snapshots.value.nicknames

    /** Refresh UI projections for chat events received by the process-owned repository too. */
    fun observeParticipants(): Job = scope.launch {
        try {
            participantStore.snapshots.collect { schedulePresenceRefresh() }
        } finally {
            synchronized(presenceRefreshLock) {
                presenceRefreshJob?.cancel()
                presenceRefreshJob = null
            }
        }
    }

    // conversation key (e.g., "nostr_<pub16>") -> source geohash it belongs to
    private val conversationGeohash: MutableMap<String, String> = mutableMapOf()

    @Synchronized
    fun setConversationGeohash(convKey: String, geohash: String) {
        if (geohash.isNotEmpty()) {
            conversationGeohash[convKey] = geohash
        }
    }

    @Synchronized
    fun getConversationGeohash(convKey: String): String? = conversationGeohash[convKey]

    /**
     * Resolve a nickname, optionally with its "#abcd" pubkey suffix, to a single pubkey.
     * Returns null when the name is ambiguous so callers never act on the wrong user.
     */
    @Synchronized
    fun findPubkeyByNickname(targetNickname: String): String? {
        // Same unique-or-nil rule as mesh: colliding nicks must use the
        // people-list suffix (last four hex characters of the pubkey).
        return com.bitchat.android.ui.uniquePeerIDForNickname(
            targetNickname,
            geoNicknames,
        ) { pubkey -> "#${pubkey.takeLast(4)}" }
    }

    /** Resolve a block command within the displayed channel, including anonymous senders. */
    fun findPubkeyForGeohashBlock(geohash: String, targetNickname: String): String? {
        val base = targetNickname.substringBefore('#')
        val suffix = targetNickname.substringAfter('#', missingDelimiterValue = "")
        if (base.isEmpty() || ('#' in targetNickname && suffix.length != 4)) return null

        fun matches(pubkey: String, name: String): Boolean =
            name.substringBefore('#').equals(base, ignoreCase = true) &&
                (suffix.isEmpty() || pubkey.endsWith(suffix, ignoreCase = true))

        val snapshot = participantStore.snapshots.value
        val candidates = mutableSetOf<String>()
        for (pubkey in snapshot.participants[geohash].orEmpty().keys) {
            if (dataManager.isGeohashUserBlocked(pubkey)) continue
            if (matches(pubkey, snapshot.nicknames[pubkey] ?: "anon")) candidates.add(pubkey)
        }
        // A person can age out of presence while their message is still visible.
        for (message in state.getChannelMessagesValue()["geo:$geohash"].orEmpty()) {
            val pubkey = message.senderNostrPubkey?.lowercase() ?: continue
            if (dataManager.isGeohashUserBlocked(pubkey)) continue
            if (matches(pubkey, message.originalSender ?: message.sender)) candidates.add(pubkey)
        }
        return candidates.singleOrNull()
    }

    @Synchronized
    fun findPubkeyByShortId(shortId: String): String? {
        val needle = shortId.trim().lowercase()
        if (needle.isEmpty()) return null
        // An 8-hex sender id is only a prefix. Two participants can share it, and the
        // first map hit would open a DM with the wrong person. Normalize hex case before
        // deduplicating so the same key stored in different cases counts once.
        val keys = LinkedHashSet<String>()
        geoNicknames.keys.forEach { keys.add(it.lowercase()) }
        geohashParticipants.values.forEach { participants ->
            participants.keys.forEach { keys.add(it.lowercase()) }
        }
        return keys.filter { it.startsWith(needle) }.singleOrNull()
    }

    // peerID alias -> nostr pubkey mapping for geohash DMs and temp aliases
    private val nostrKeyMapping: MutableMap<String, String> = mutableMapOf()

    // Current geohash in view.  Written from the UI thread when the user picks
    // a channel and read from Nostr handler and timer threads - including from
    // the @Synchronized methods below, which only see a published write if the
    // write itself is synchronized.  NotificationManager marks its copy of this
    // state @Volatile for the same reason.
    private var currentGeohash: String? = null

    @Synchronized
    fun setCurrentGeohash(geo: String?) { currentGeohash = geo }

    @Synchronized
    fun getCurrentGeohash(): String? = currentGeohash

    @Synchronized
    fun clearAll() {
        synchronized(presenceRefreshLock) {
            presenceRefreshJob?.cancel()
            presenceRefreshJob = null
        }
        participantStore.clear()
        nostrKeyMapping.clear()
        state.setGeohashPeople(emptyList())
        state.setTeleportedGeo(emptySet())
        state.setGeohashParticipantCounts(emptyMap())
        currentGeohash = null
    }

    /** Remembers the name someone gave in a channel. One with nothing to see counts as none. */
    @Synchronized
    fun cacheNickname(pubkeyHex: String, rawNickname: String) {
        val nickname = PeerNickname.clean(rawNickname) ?: return
        val lower = pubkeyHex.lowercase()
        val previous = geoNicknames[lower]
        participantStore.cacheNickname(lower, nickname)
        if (previous != nickname && currentGeohash != null) {
            schedulePresenceRefresh()
        }
    }

    @Synchronized
    fun getCachedNickname(pubkeyHex: String): String? = geoNicknames[pubkeyHex.lowercase()]

    @Synchronized
    fun markTeleported(pubkeyHex: String) {
        participantStore.markTeleported(pubkeyHex)
        state.setTeleportedGeo(participantStore.snapshots.value.teleported)
    }

    @Synchronized
    fun isPersonTeleported(pubkeyHex: String): Boolean {
        return pubkeyHex.lowercase() in participantStore.snapshots.value.teleported
    }

    /** Counts a geohash chat or heartbeat event under the shared activity rule. */
    @Synchronized
    fun recordActivity(geohash: String, event: NostrEvent) {
        participantStore.recordEvent(
            geohash = geohash,
            pubkey = event.pubkey,
            kind = event.kind,
            eventId = event.id,
            createdAtMillis = event.createdAt * 1000L,
            content = event.content
        )
        schedulePresenceRefresh()
    }

    @Synchronized
    fun updateParticipant(geohash: String, participantId: String, lastSeen: Date) {
        participantStore.updateParticipant(geohash, participantId, lastSeen.time)
        schedulePresenceRefresh()
    }

    /** Coalesce relay bursts and shared-store updates into one UI snapshot per interval. */
    private fun schedulePresenceRefresh() {
        synchronized(presenceRefreshLock) {
            if (presenceRefreshJob?.isActive == true) return
            presenceRefreshJob = scope.launch {
                delay(PRESENCE_REFRESH_INTERVAL_MS)
                synchronized(presenceRefreshLock) {
                    presenceRefreshJob = null
                }
                // Release the scheduling lock before taking repository or shared-store locks.
                synchronized(this@GeohashRepository) {
                    refreshGeohashPeople()
                    updateReactiveParticipantCounts()
                }
            }
        }
    }

    @Synchronized
    fun geohashParticipantCount(geohash: String): Int {
        participantStore.pruneExpired()
        val participants = geohashParticipants[geohash] ?: return 0
        // exclude blocked users
        return participants.keys.count { !dataManager.isGeohashUserBlocked(it) }
    }

    private fun formatAnonName(pubkeyHex: String): String {
        return "${pubkeyHex.take(8)}..."
    }

    @Synchronized
    fun refreshGeohashPeople() {
        state.setTeleportedGeo(participantStore.snapshots.value.teleported)
        val geohash = currentGeohash
        if (geohash == null) {
            state.setGeohashPeople(emptyList())
            return
        }
        participantStore.pruneExpired()
        val participants = geohashParticipants[geohash].orEmpty()
        val myHex = try {
            NostrIdentityBridge.deriveIdentity(geohash, application).publicKeyHex
        } catch (_: Exception) {
            null
        }
        // exclude blocked users from people list
        val people = participants.filterKeys { !dataManager.isGeohashUserBlocked(it) }
            .map { (pubkeyHex, lastSeen) ->
            // Use our actual nickname for self; otherwise use cached nickname or shortened pubkey
            val base = if (myHex != null && myHex.equals(pubkeyHex, true)) {
                state.getNicknameValue().ifEmpty { formatAnonName(pubkeyHex) }
            } else {
                getCachedNickname(pubkeyHex) ?: formatAnonName(pubkeyHex)
            }
            GeoPerson(
                id = pubkeyHex.lowercase(),
                displayName = base, // UI can add #hash if necessary
                lastSeen = Date(lastSeen)
            )
        }.sortedByDescending { it.lastSeen }
        state.setGeohashPeople(people)
    }

    @Synchronized
    fun updateReactiveParticipantCounts() {
        participantStore.pruneExpired()
        val counts = mutableMapOf<String, Int>()
        for ((gh, participants) in geohashParticipants) {
            counts[gh] = participants.keys.count { !dataManager.isGeohashUserBlocked(it) }
        }
        state.setGeohashParticipantCounts(counts)
    }

    @Synchronized
    fun putNostrKeyMapping(tempKeyOrPeer: String, pubkeyHex: String) {
        nostrKeyMapping[tempKeyOrPeer] = pubkeyHex
    }

    @Synchronized
    fun getNostrKeyMapping(): Map<String, String> = nostrKeyMapping.toMap()

    @Synchronized
    fun displayNameForNostrPubkey(pubkeyHex: String): String {
        val suffix = pubkeyHex.takeLast(4)
        val lower = pubkeyHex.lowercase()
        // Self nickname if matches current identity of current geohash
        val current = currentGeohash
        if (current != null) {
            try {
                val my = NostrIdentityBridge.deriveIdentity(current, application)
                if (my.publicKeyHex.equals(lower, true)) {
                    val selfNick = state.getNicknameValue()
                    return if (selfNick.isNotEmpty()) "$selfNick#$suffix" else "${formatAnonName(lower)}#$suffix"
                }
            } catch (_: Exception) {}
        }
        val nick = geoNicknames[lower] ?: formatAnonName(lower)
        return "$nick#$suffix"
    }

    @Synchronized
    fun displayNameForNostrPubkeyUI(pubkeyHex: String): String {
        val lower = pubkeyHex.lowercase()
        val suffix = pubkeyHex.takeLast(4)
        val current = currentGeohash
        val base: String = try {
            if (current != null) {
                val my = NostrIdentityBridge.deriveIdentity(current, application)
                if (my.publicKeyHex.equals(lower, true)) {
                    state.getNicknameValue().ifEmpty { formatAnonName(lower) }
                } else geoNicknames[lower] ?: formatAnonName(lower)
            } else geoNicknames[lower] ?: formatAnonName(lower)
        } catch (_: Exception) { geoNicknames[lower] ?: formatAnonName(lower) }
        if (current == null) return base
        return try {
            val participants = geohashParticipants[current] ?: emptyMap()
            var count = 0
            for (k in participants.keys) {
                if (dataManager.isGeohashUserBlocked(k)) continue
                val name = if (k.equals(lower, true)) base else (geoNicknames[k.lowercase()] ?: formatAnonName(k))
                if (name.equals(base, true)) { count++; if (count > 1) break }
            }
            if (!participants.containsKey(lower)) count += 1
            if (count > 1) "$base#$suffix" else base
        } catch (_: Exception) { base }
    }

    /**
     * Get display name for any geohash (not just current one) for header titles
     */
    @Synchronized
    fun displayNameForGeohashConversation(pubkeyHex: String, sourceGeohash: String): String {
        val lower = pubkeyHex.lowercase()
        val suffix = pubkeyHex.takeLast(4)
        val base = geoNicknames[lower] ?: formatAnonName(lower)
        return try {
            val participants = geohashParticipants[sourceGeohash] ?: emptyMap()
            var count = 0
            for (k in participants.keys) {
                if (dataManager.isGeohashUserBlocked(k)) continue
                val name = if (k.equals(lower, true)) base else (geoNicknames[k.lowercase()] ?: formatAnonName(k))
                if (name.equals(base, true)) { count++; if (count > 1) break }
            }
            if (!participants.containsKey(lower)) count += 1
            if (count > 1) "$base#$suffix" else base
        } catch (_: Exception) { base }
    }
}
