package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MAX_POSTS_IN_MEMORY = 500
private const val MAX_REPLIES_PER_THREAD = 200
private const val MAX_TRACKED_REPLY_THREADS = 500

/** Signed top-level root event retained in-session so live replies/reactions can forward it to offline peers. */
internal data class PlaceFeedCachedRoot(
    val event: NostrEvent,
    val geohash: String,
    val expiresAtSeconds: Long?
)

/**
 * The loaded posts, newest first, and their replies, oldest first, both bounded in memory.
 * Confined to the manager's (main) thread.
 */
internal class PlaceFeedNoteStore {

    private val _posts = MutableStateFlow<List<PlaceFeedPost>>(emptyList())
    val posts: StateFlow<List<PlaceFeedPost>> = _posts.asStateFlow()

    private val _repliesByRootId = MutableStateFlow<Map<String, List<PlaceFeedPost>>>(emptyMap())
    val repliesByRootId: StateFlow<Map<String, List<PlaceFeedPost>>> = _repliesByRootId.asStateFlow()

    /** Every note id seen for this place, including evicted ones, so a replay is recognised. */
    private val noteIds = mutableSetOf<String>()
    /** Ids of the posts, and of the posts and replies, that are still loaded. */
    private val liveRootIds = mutableSetOf<String>()
    private val liveNoteIds = mutableSetOf<String>()
    private val cachedRootEventsById = placeFeedBoundedMap<String, PlaceFeedCachedRoot>(MAX_POSTS_IN_MEMORY)
    private var nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS

    fun hasSeen(id: String): Boolean = id in noteIds

    fun isLoaded(id: String): Boolean = id in liveNoteIds

    fun cachedRoot(id: String): PlaceFeedCachedRoot? = cachedRootEventsById[id]

    fun findLoaded(id: String): PlaceFeedPost? {
        val normalized = id.lowercase()
        _posts.value.firstOrNull { it.id == normalized }?.let { return it }
        for ((_, replies) in _repliesByRootId.value) {
            replies.firstOrNull { it.id == normalized }?.let { return it }
        }
        return null
    }

    /**
     * The cell of the thread [ref] replies into: the root post's cell, else the direct parent
     * reply's, else null when neither is loaded (the caller falls back to the viewer's center).
     */
    fun threadGeohash(ref: NostrProtocol.ThreadReference): String? {
        val rootId = ref.rootEventID.lowercase()
        _posts.value.firstOrNull { it.id == rootId }?.geohash?.takeIf { it.isNotEmpty() }?.let { return it }
        val parentId = ref.replyEventID?.lowercase() ?: return null
        return _repliesByRootId.value[rootId]?.firstOrNull { it.id == parentId }
            ?.geohash?.takeIf { it.isNotEmpty() }
    }

    fun hasAnyExpiring(): Boolean {
        if (_posts.value.any { it.expiresAtSeconds != null }) return true
        return _repliesByRootId.value.values.any { thread -> thread.any { it.expiresAtSeconds != null } }
    }

    fun recordId(id: String) {
        noteIds.add(id)
        val threshold = maxOf(MAX_POSTS_IN_MEMORY * 4, liveNoteIds.size + MAX_POSTS_IN_MEMORY * 2)
        if (noteIds.size > threshold) {
            noteIds.clear()
            noteIds.addAll(liveNoteIds)
            noteIds.add(id)
        }
    }

    /** Adds the top-level [post] that [event] carries. */
    fun insertPost(event: NostrEvent, post: PlaceFeedPost) {
        cachedRootEventsById[post.id] = PlaceFeedCachedRoot(
            event = event,
            geohash = post.geohash,
            expiresAtSeconds = post.expiresAtSeconds
        )
        insertPostSorted(post)
    }

    private fun insertPostSorted(post: PlaceFeedPost) {
        val current = _posts.value.toMutableList()
        var low = 0
        var high = current.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (current[mid].createdAtSeconds >= post.createdAtSeconds) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        current.add(low, post)
        _posts.value = current
        liveRootIds.add(post.id)
        liveNoteIds.add(post.id)
    }

    fun insertReply(reply: PlaceFeedPost, rootId: String) {
        val currentMap = _repliesByRootId.value.toMutableMap()
        if (rootId !in currentMap && currentMap.size >= nextReplyOrphanSweepAt) {
            val orphans = currentMap.keys.filter { it !in liveRootIds }
            if (orphans.isEmpty()) {
                nextReplyOrphanSweepAt = currentMap.size + 125
            } else {
                for (orphan in orphans.take(maxOf(1, currentMap.size / 4))) {
                    currentMap.remove(orphan)?.forEach { liveNoteIds.remove(it.id) }
                }
                nextReplyOrphanSweepAt = maxOf(MAX_TRACKED_REPLY_THREADS, currentMap.size)
            }
        }

        val thread = currentMap[rootId]?.toMutableList() ?: mutableListOf()
        var low = 0
        var high = thread.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (thread[mid].createdAtSeconds <= reply.createdAtSeconds) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        thread.add(low, reply)
        liveNoteIds.add(reply.id)
        if (thread.size > MAX_REPLIES_PER_THREAD) {
            val overflow = thread.size - MAX_REPLIES_PER_THREAD
            for (i in 0 until overflow) {
                liveNoteIds.remove(thread[i].id)
            }
            thread.subList(0, overflow).clear()
        }
        currentMap[rootId] = thread
        _repliesByRootId.value = currentMap
    }

    fun remove(targetId: String) {
        val currentPosts = _posts.value
        if (currentPosts.any { it.id == targetId }) {
            _posts.value = currentPosts.filterNot { it.id == targetId }
            liveRootIds.remove(targetId)
            liveNoteIds.remove(targetId)
            cachedRootEventsById.remove(targetId)
            return
        }

        val currentReplies = _repliesByRootId.value
        for ((rootId, thread) in currentReplies) {
            if (thread.any { it.id == targetId }) {
                val updatedMap = currentReplies.toMutableMap()
                val remaining = thread.filterNot { it.id == targetId }
                liveNoteIds.remove(targetId)
                if (remaining.isEmpty()) {
                    updatedMap.remove(rootId)
                } else {
                    updatedMap[rootId] = remaining
                }
                _repliesByRootId.value = updatedMap
                return
            }
        }
    }

    /** Drops the oldest posts over the memory cap with their replies; returns the dropped ids. */
    fun evictOverflow(): Set<String> {
        val current = _posts.value
        if (current.size <= MAX_POSTS_IN_MEMORY) return emptySet()

        val evicted = current.subList(MAX_POSTS_IN_MEMORY, current.size)
        val evictedTargetIds = mutableSetOf<String>()
        val updatedReplies = _repliesByRootId.value.toMutableMap()

        for (post in evicted) {
            val id = post.id.lowercase()
            evictedTargetIds.add(id)
            liveRootIds.remove(post.id)
            liveNoteIds.remove(post.id)
            cachedRootEventsById.remove(id)
            updatedReplies.remove(id)?.forEach { reply ->
                evictedTargetIds.add(reply.id.lowercase())
                liveNoteIds.remove(reply.id)
            }
        }
        if (updatedReplies.size < MAX_TRACKED_REPLY_THREADS) {
            nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS
        }
        _repliesByRootId.value = updatedReplies
        _posts.value = current.take(MAX_POSTS_IN_MEMORY)
        return evictedTargetIds
    }

    /**
     * Drops posts and replies whose NIP-40 expiration timestamp has passed; returns the dropped ids.
     * They stay in [noteIds] so relay replays cannot resurrect them.
     */
    fun removeExpired(now: Long): Set<String> {
        val evictedTargetIds = mutableSetOf<String>()

        val currentPosts = _posts.value
        if (currentPosts.any { it.expiresAtSeconds != null && it.expiresAtSeconds <= now }) {
            val kept = ArrayList<PlaceFeedPost>(currentPosts.size)
            for (post in currentPosts) {
                if (post.expiresAtSeconds != null && post.expiresAtSeconds <= now) {
                    evictedTargetIds.add(post.id.lowercase())
                    liveRootIds.remove(post.id)
                    liveNoteIds.remove(post.id)
                    cachedRootEventsById.remove(post.id.lowercase())
                } else {
                    kept.add(post)
                }
            }
            _posts.value = kept
        }

        val currentReplies = _repliesByRootId.value
        var repliesChanged = false
        val updatedReplies = LinkedHashMap<String, List<PlaceFeedPost>>(currentReplies.size)

        for ((rootId, thread) in currentReplies) {
            if (rootId.lowercase() in evictedTargetIds) {
                for (reply in thread) {
                    evictedTargetIds.add(reply.id.lowercase())
                    liveNoteIds.remove(reply.id)
                }
                repliesChanged = true
                continue
            }
            if (thread.any { it.expiresAtSeconds != null && it.expiresAtSeconds <= now }) {
                val remaining = ArrayList<PlaceFeedPost>(thread.size)
                for (reply in thread) {
                    if (reply.expiresAtSeconds != null && reply.expiresAtSeconds <= now) {
                        evictedTargetIds.add(reply.id.lowercase())
                        liveNoteIds.remove(reply.id)
                    } else {
                        remaining.add(reply)
                    }
                }
                if (remaining.isNotEmpty()) {
                    updatedReplies[rootId] = remaining
                }
                repliesChanged = true
            } else {
                updatedReplies[rootId] = thread
            }
        }

        if (repliesChanged) {
            _repliesByRootId.value = updatedReplies
        }
        return evictedTargetIds
    }

    fun clear() {
        _posts.value = emptyList()
        _repliesByRootId.value = emptyMap()
        noteIds.clear()
        liveRootIds.clear()
        liveNoteIds.clear()
        cachedRootEventsById.clear()
        nextReplyOrphanSweepAt = MAX_TRACKED_REPLY_THREADS
    }
}
