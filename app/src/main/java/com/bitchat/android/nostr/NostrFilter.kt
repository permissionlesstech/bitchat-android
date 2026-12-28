package com.bitchat.android.nostr

import com.google.gson.*
import com.google.gson.annotations.SerializedName
import java.lang.reflect.Type

/**
 * Nostr event filter for subscriptions
 * Compatible with iOS implementation
 */
data class NostrFilter(
    val ids: List<String>? = null,
    val authors: List<String>? = null,
    val kinds: List<Int>? = null,
    val since: Int? = null,
    val until: Int? = null,
    val limit: Int? = null,
    private val tagFilters: Map<String, List<String>>? = null
) {
    
    companion object {
        /**
         * Create filter for NIP-17 gift wraps
         */
        fun giftWrapsFor(pubkey: String, since: Long? = null): NostrFilter {
            // Each delivered+read DM is typically three gift wraps (message, delivery
            // ack, read receipt). A limit of 100 therefore covers only ~33 messages
            // inside the lookback, and NIP-01 returns the newest-by-created_at which
            // is randomized — so loss is permanent. Match the geohash fetch budget.
            return NostrFilter(
                kinds = listOf(NostrKind.GIFT_WRAP),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("p" to listOf(pubkey)),
                limit = 1000
            )
        }
        
        /**
         * Create filter for geohash-scoped ephemeral events (kind 20000 and 20001)
         */
        fun geohashEphemeral(geohash: String, since: Long? = null, limit: Int = 1000): NostrFilter {
            return NostrFilter(
                kinds = listOf(NostrKind.EPHEMERAL_EVENT, NostrKind.GEOHASH_PRESENCE),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("g" to listOf(geohash)),
                limit = limit
            )
        }

        /**
         * Create filter for geohash-scoped chat messages only (kind 20000).
         * Low-volume; kept subscribed in the background so messages keep arriving.
         */
        fun geohashMessages(geohash: String, since: Long? = null, limit: Int = 1000): NostrFilter {
            return NostrFilter(
                kinds = listOf(NostrKind.EPHEMERAL_EVENT),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("g" to listOf(geohash)),
                limit = limit
            )
        }

        /**
         * Create filter for geohash-scoped presence heartbeats only (kind 20001).
         * High-volume firehose (every participant rebroadcasts ~every 60s); only used
         * to refresh the participant list, so it is paused while backgrounded.
         */
        fun geohashPresence(geohash: String, since: Long? = null, limit: Int = 1000): NostrFilter {
            return NostrFilter(
                kinds = listOf(NostrKind.GEOHASH_PRESENCE),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("g" to listOf(geohash)),
                limit = limit
            )
        }
        
        /**
         * Create filter for mesh-bridge rendezvous messages (kind 20000) and presence
         * heartbeats (kind 20001) across a cell and its neighbor ring (`#r` tag).
         */
        fun bridgeRendezvous(
            cells: Collection<String>,
            since: Long? = null,
            limit: Int = 200
        ): NostrFilter {
            return NostrFilter(
                kinds = listOf(NostrKind.EPHEMERAL_EVENT, NostrKind.GEOHASH_PRESENCE),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("r" to cells.sorted()),
                limit = limit
            )
        }

        /**
         * Create filter for text notes from specific authors
         */
        fun textNotesFrom(authors: List<String>, since: Long? = null, limit: Int = 50): NostrFilter {
            return NostrFilter(
                kinds = listOf(NostrKind.TEXT_NOTE),
                authors = authors,
                since = since?.let { (it / 1000).toInt() },
                limit = limit
            )
        }

        /** Filter for discoverable BitChat Mesh Games v1 scripts (kind 31995). */
        fun gameScripts(limit: Int = 100): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.APP_GAME_SCRIPT),
            tagFilters = mapOf("t" to listOf("bitchat-game")),
            limit = limit
        )

        /** Filter for a specific addressable game script by author pubkey and `d` slug. */
        fun gameScriptByAddress(authorPubkeyHex: String, slug: String): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.APP_GAME_SCRIPT),
            authors = listOf(authorPubkeyHex.lowercase()),
            tagFilters = mapOf("d" to listOf(slug.lowercase())),
            limit = 5
        )

        /** Filter for NIP-32 game audit attestations (kind 1985, namespace `bitchat.game.audit`). */
        fun gameAuditLabels(limit: Int = 200): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.NIP32_LABEL),
            tagFilters = mapOf("L" to listOf("bitchat.game.audit")),
            limit = limit
        )
        
        /**
         * Create filter for geohash-scoped Place Feed (kind 1 posts/replies, kind 7 reactions,
         * kind 5 deletions) across a center cell and its neighbors in a single REQ.
         * Matches iOS `NostrFilter.geohashFeed`.
         */
        fun geohashFeed(geohashes: List<String>, since: Long? = null, limit: Int = 200): NostrFilter {
            val normalized = geohashes.map { it.lowercase() }.distinct()
            return NostrFilter(
                kinds = listOf(NostrKind.TEXT_NOTE, NostrKind.REACTION, NostrKind.DELETION),
                since = since?.let { (it / 1000).toInt() },
                tagFilters = mapOf("g" to normalized),
                limit = limit
            )
        }
        
        /**
         * Place Feed posts and replies (kind 1) only. Requested separately from engagement so a
         * burst of reactions or deletions cannot use up the post limit.
         */
        fun placeFeedNotes(geohashes: List<String>, limit: Int = 200): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.TEXT_NOTE),
            tagFilters = mapOf("g" to geohashes.map { it.lowercase() }.distinct()),
            limit = limit
        )

        /** Place Feed engagement: kind 7 reactions and kind 5 deletions. */
        fun placeFeedEngagement(geohashes: List<String>, limit: Int = 500): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.REACTION, NostrKind.DELETION),
            tagFilters = mapOf("g" to geohashes.map { it.lowercase() }.distinct()),
            limit = limit
        )

        /**
         * NIP-09 deletions referencing specific events. Deletions from other Nostr clients need
         * not carry a `g` tag, so the geohash-scoped engagement filter would miss them.
         */
        fun placeFeedDeletionsFor(eventIds: List<String>): NostrFilter = NostrFilter(
            kinds = listOf(NostrKind.DELETION),
            tagFilters = mapOf("e" to eventIds.map { it.lowercase() }.distinct()),
            limit = eventIds.size
        )

        /** Specific kind-1 notes by id (thread roots or reacted-to posts outside the backlog). */
        fun placeFeedNotesById(ids: List<String>): NostrFilter = NostrFilter(
            ids = ids.map { it.lowercase() }.distinct(),
            kinds = listOf(NostrKind.TEXT_NOTE),
            limit = ids.size
        )

        /**
         * Create filter for NIP-17 kind-10050 DM relay lists from specific authors
         */
        fun dmRelayListsFor(authors: List<String>, limit: Int = authors.size.coerceAtLeast(1)): NostrFilter {
            return NostrFilter(
                authors = authors.map { it.lowercase() },
                kinds = listOf(NostrKind.DM_RELAY_LIST),
                limit = limit
            )
        }

        /**
         * Create filter for specific event IDs
         */
        fun forEvents(ids: List<String>): NostrFilter {
            return NostrFilter(ids = ids)
        }
    }
    
    /**
     * Custom JSON serializer to handle tag filters properly
     */
    class FilterSerializer : JsonSerializer<NostrFilter> {
        override fun serialize(src: NostrFilter, typeOfSrc: Type, context: JsonSerializationContext): JsonElement {
            val jsonObject = JsonObject()
            
            // Standard fields
            src.ids?.let { jsonObject.add("ids", context.serialize(it)) }
            src.authors?.let { jsonObject.add("authors", context.serialize(it)) }
            src.kinds?.let { jsonObject.add("kinds", context.serialize(it)) }
            src.since?.let { jsonObject.addProperty("since", it) }
            src.until?.let { jsonObject.addProperty("until", it) }
            src.limit?.let { jsonObject.addProperty("limit", it) }
            
            // Tag filters with # prefix
            src.tagFilters?.forEach { (tag, values) ->
                jsonObject.add("#$tag", context.serialize(values))
            }
            
            return jsonObject
        }
    }
    
    /**
     * Create builder for complex filters
     */
    class Builder {
        private var ids: List<String>? = null
        private var authors: List<String>? = null
        private var kinds: List<Int>? = null
        private var since: Int? = null
        private var until: Int? = null
        private var limit: Int? = null
        private val tagFilters = mutableMapOf<String, List<String>>()
        
        fun ids(vararg ids: String) = apply { this.ids = ids.toList() }
        fun authors(vararg authors: String) = apply { this.authors = authors.toList() }
        fun kinds(vararg kinds: Int) = apply { this.kinds = kinds.toList() }
        fun since(timestamp: Long) = apply { this.since = (timestamp / 1000).toInt() }
        fun until(timestamp: Long) = apply { this.until = (timestamp / 1000).toInt() }
        fun limit(count: Int) = apply { this.limit = count }
        
        fun tagP(vararg pubkeys: String) = apply { tagFilters["p"] = pubkeys.toList() }
        fun tagE(vararg eventIds: String) = apply { tagFilters["e"] = eventIds.toList() }
        fun tagG(vararg geohashes: String) = apply { tagFilters["g"] = geohashes.toList() }
        fun tag(name: String, vararg values: String) = apply { tagFilters[name] = values.toList() }
        
        fun build(): NostrFilter {
            return NostrFilter(
                ids = ids,
                authors = authors,
                kinds = kinds,
                since = since,
                until = until,
                limit = limit,
                tagFilters = tagFilters.toMap()
            )
        }
    }
    
    /**
     * Check if this filter matches an event
     */
    fun matches(event: NostrEvent): Boolean {
        // Check IDs
        if (ids != null && !ids.contains(event.id)) {
            return false
        }
        
        // Check authors
        if (authors != null && !authors.contains(event.pubkey)) {
            return false
        }
        
        // Check kinds
        if (kinds != null && !kinds.contains(event.kind)) {
            return false
        }
        
        // Check time bounds
        if (since != null && event.createdAt < since) {
            return false
        }
        
        if (until != null && event.createdAt > until) {
            return false
        }
        
        // Nearby-note geohashes tolerate case for cross-client compatibility.
        // Other Nostr tags retain exact names and values (for example p/P and
        // case-sensitive address identifiers are not interchangeable).
        if (tagFilters != null) {
            for ((tagName, requiredValues) in tagFilters) {
                val geohashTag = tagName.equals("g", ignoreCase = true)
                val hasMatch = event.tags.any { tag ->
                    tag.size > 1 && tag[0].equals(tagName, ignoreCase = geohashTag) &&
                        requiredValues.any { it.equals(tag[1], ignoreCase = geohashTag) }
                }
                if (!hasMatch) return false
            }
        }

        return true
    }
    
    /**
     * Get debug description
     */
    fun getDebugDescription(): String {
        val parts = mutableListOf<String>()
        
        ids?.let { parts.add("ids=${it.size}") }
        authors?.let { parts.add("authors=${it.size}") }
        kinds?.let { parts.add("kinds=$it") }
        since?.let { parts.add("since=$it") }
        until?.let { parts.add("until=$it") }
        limit?.let { parts.add("limit=$it") }
        tagFilters?.let { filters ->
            filters.forEach { (tag, values) ->
                parts.add("#$tag=${values.size}")
            }
        }
        
        return "NostrFilter(${parts.joinToString(", ")})"
    }
    
    /**
     * Get geohash value from g tag filter (if present)
     * Returns the first geohash in the filter or null if none
     */
    fun getGeohash(): String? {
        return tagFilters?.get("g")?.firstOrNull()
    }

    /**
     * Get all geohash values from g tag filter (if present)
     */
    fun getGeohashes(): List<String> {
        return tagFilters?.get("g") ?: emptyList()
    }
}
