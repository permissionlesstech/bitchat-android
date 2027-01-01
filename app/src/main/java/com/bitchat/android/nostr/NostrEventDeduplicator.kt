package com.bitchat.android.nostr

import android.util.Log
import com.bitchat.android.util.ByteArrayWrapper
import java.util.concurrent.ConcurrentHashMap

/**
 * Efficient LRU-based Nostr event deduplication system
 * 
 * This class provides thread-safe deduplication of Nostr events based on their event IDs.
 * It maintains an LRU cache of up to 10,000 event IDs to prevent memory bloat while ensuring
 * duplicate events (which commonly arrive via different relays) are processed only once.
 * 
 * Features:
 * - Thread-safe concurrent access
 * - LRU eviction when capacity is exceeded
 * - Configurable capacity (default 10,000)
 * - Efficient O(1) lookup and insertion
 * - Memory-bounded to prevent unbounded growth
 */
class NostrEventDeduplicator(
    private val maxCapacity: Int = DEFAULT_CAPACITY,
    private val maxRejectedFingerprints: Int = DEFAULT_REJECTED_CAPACITY
) {
    companion object {
        private const val TAG = "NostrDeduplicator"
        private const val DEFAULT_CAPACITY = com.bitchat.android.util.AppConstants.Nostr.DEFAULT_DEDUP_CAPACITY
        internal const val DEFAULT_REJECTED_CAPACITY = 4_096
        private const val INITIAL_REJECTED_CAPACITY = 64
        
        @Volatile
        private var INSTANCE: NostrEventDeduplicator? = null
        
        /**
         * Get the singleton instance of the deduplicator
         */
        fun getInstance(): NostrEventDeduplicator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: NostrEventDeduplicator().also { INSTANCE = it }
            }
        }
    }
    
    /**
     * Node for the doubly-linked list used in LRU implementation
     */
    private data class LRUNode(
        val eventId: String,
        var prev: LRUNode? = null,
        var next: LRUNode? = null
    )
    
    // Hash map for O(1) lookup - maps event ID to node
    private val nodeMap = ConcurrentHashMap<String, LRUNode>()
    
    // Doubly-linked list for LRU ordering
    private val head = LRUNode("HEAD") // Dummy head node
    private val tail = LRUNode("TAIL") // Dummy tail node
    
    // Lock for thread-safe LRU operations
    private val lruLock = Any()

    // Monotonic generation bumped in clear() so an in-flight verification cannot repopulate a wiped cache
    private var clearGeneration = 0L

    // Bounded access-order LRU of full-event SHA-256 fingerprints that failed cryptographic verification
    private val rejectedFingerprints = object : LinkedHashMap<ByteArrayWrapper, Unit>(
        INITIAL_REJECTED_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<ByteArrayWrapper, Unit>?
        ): Boolean = size > maxRejectedFingerprints
    }

    // Statistics
    @Volatile
    private var totalChecks = 0L
    @Volatile
    private var duplicateCount = 0L
    @Volatile
    private var evictionCount = 0L
    
    init {
        require(maxRejectedFingerprints > 0) { "maxRejectedFingerprints must be positive" }
        // Initialize the doubly-linked list
        head.next = tail
        tail.prev = head
        
        Log.d(TAG, "Initialized NostrEventDeduplicator with capacity: $maxCapacity")
    }
    
    /**
     * Check if an event has been seen before and mark it as seen
     * 
     * @param eventId The Nostr event ID to check
     * @return true if the event is a duplicate (already seen), false if it's new
     */
    fun isDuplicate(eventId: String): Boolean {
        synchronized(lruLock) {
            totalChecks++
            if (hitExistingLocked(eventId)) return true
            insertNewLocked(eventId)
            return false
        }
    }

    /**
     * Process a Nostr event with fail-closed verification before deduplication.
     *
     * Known event IDs drop in O(1) without hashing or running [verify]. Exact replays of events
     * that failed [verify] short-circuit via a bounded full-event fingerprint LRU cache while
     * distinct events claiming the same ID remain eligible. Transient policy checks belong in
     * [admit], which runs after [verify] and is never reject-cached.
     *
     * @param event The Nostr event to process
     * @param verify Pure cryptographic authenticity check (defaults to [NostrEvent.isValidSignature])
     * @param admit Transient subscription or policy admission check run after [verify]
     * @param processor Function to call if the event is verified, admitted, and not a duplicate
     * @return true if the event was processed, false if it failed verification, failed admission, or was deduplicated
     */
    fun processEvent(
        event: NostrEvent,
        verify: (NostrEvent) -> Boolean = NostrEvent::isValidSignature,
        admit: (NostrEvent) -> Boolean = { true },
        processor: (NostrEvent) -> Unit
    ): Boolean {
        val generation = synchronized(lruLock) {
            totalChecks++
            if (hitExistingLocked(event.id)) return false
            clearGeneration
        }
        val fingerprint = event.contentFingerprint()
        synchronized(lruLock) {
            if (clearGeneration != generation || hitExistingLocked(event.id)) return false
            if (rejectedFingerprints[fingerprint] != null) return false
        }
        if (!verify(event)) {
            synchronized(lruLock) {
                if (clearGeneration == generation) {
                    rejectedFingerprints[fingerprint] = Unit
                }
            }
            return false
        }
        if (!admit(event)) return false
        synchronized(lruLock) {
            if (clearGeneration != generation || hitExistingLocked(event.id)) return false
            insertNewLocked(event.id)
        }
        processor(event)
        return true
    }
    
    /**
     * Get current statistics about the deduplicator
     */
    fun getStats(): DeduplicationStats {
        synchronized(lruLock) {
            return DeduplicationStats(
                capacity = maxCapacity,
                currentSize = nodeMap.size,
                totalChecks = totalChecks,
                duplicateCount = duplicateCount,
                evictionCount = evictionCount,
                hitRate = if (totalChecks > 0) (duplicateCount.toDouble() / totalChecks.toDouble()) else 0.0
            )
        }
    }
    
    /**
     * Clear all cached event IDs (useful for testing or resetting state)
     */
    fun clear() {
        synchronized(lruLock) {
            clearGeneration++
            nodeMap.clear()
            rejectedFingerprints.clear()
            head.next = tail
            tail.prev = head
            
            // Reset statistics
            totalChecks = 0L
            duplicateCount = 0L
            evictionCount = 0L
            
            Log.d(TAG, "Cleared all cached event IDs")
        }
    }
    
    /**
     * Check if the deduplicator contains a specific event ID
     */
    fun contains(eventId: String): Boolean {
        return nodeMap.containsKey(eventId)
    }
    
    /**
     * Get the current size of the cache
     */
    fun size(): Int = nodeMap.size

    internal fun clearGeneration(): Long = synchronized(lruLock) { clearGeneration }

    internal fun remove(eventId: String, expectedGeneration: Long): Boolean {
        synchronized(lruLock) {
            if (clearGeneration != expectedGeneration) return false
            val node = nodeMap.remove(eventId) ?: return false
            node.prev?.next = node.next
            node.next?.prev = node.prev
            node.prev = null
            node.next = null
            return true
        }
    }
    
    // MARK: - Private LRU Implementation Methods

    private fun hitExistingLocked(eventId: String): Boolean {
        val existingNode = nodeMap[eventId] ?: return false
        moveToFront(existingNode)
        duplicateCount++
        if (duplicateCount % 100 == 0L) {
            Log.v(TAG, "Duplicate event detected: $eventId (${duplicateCount} total duplicates)")
        }
        return true
    }

    private fun insertNewLocked(eventId: String) {
        addToFront(eventId)
        if (nodeMap.size > maxCapacity) {
            evictOldest()
        }
    }

    /**
     * Add a new event ID to the front of the LRU list
     */
    private fun addToFront(eventId: String) {
        val newNode = LRUNode(eventId)
        nodeMap[eventId] = newNode
        
        // Insert after head
        newNode.next = head.next
        newNode.prev = head
        head.next?.prev = newNode
        head.next = newNode
    }
    
    /**
     * Move an existing node to the front (most recently used position)
     */
    private fun moveToFront(node: LRUNode) {
        // Remove from current position
        node.prev?.next = node.next
        node.next?.prev = node.prev
        
        // Insert at front
        node.next = head.next
        node.prev = head
        head.next?.prev = node
        head.next = node
    }
    
    /**
     * Remove and return the least recently used node (at the tail)
     */
    private fun removeTail(): LRUNode? {
        val lastNode = tail.prev
        if (lastNode == head) {
            return null // Empty list
        }
        
        // Remove from linked list
        lastNode?.prev?.next = tail
        tail.prev = lastNode?.prev
        
        // Remove from hash map
        if (lastNode != null) {
            nodeMap.remove(lastNode.eventId)
        }
        
        return lastNode
    }
    
    /**
     * Evict the oldest (least recently used) entries when capacity is exceeded
     */
    private fun evictOldest() {
        while (nodeMap.size > maxCapacity) {
            val evictedNode = removeTail()
            if (evictedNode != null) {
                evictionCount++
                
                if (evictionCount % 500 == 0L) {
                    Log.v(TAG, "Evicted event ID: ${evictedNode.eventId} (${evictionCount} total evictions)")
                }
            } else {
                break // Should not happen, but safety check
            }
        }
    }
}

/**
 * Statistics about the deduplication system
 */
data class DeduplicationStats(
    val capacity: Int,
    val currentSize: Int,
    val totalChecks: Long,
    val duplicateCount: Long,
    val evictionCount: Long,
    val hitRate: Double
) {
    override fun toString(): String {
        return "DeduplicationStats(capacity=$capacity, size=$currentSize, " +
               "checks=$totalChecks, duplicates=$duplicateCount, evictions=$evictionCount, " +
               "hitRate=${"%.2f".format(hitRate * 100)}%)"
    }
}
