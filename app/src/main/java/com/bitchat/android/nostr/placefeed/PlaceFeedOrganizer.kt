package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrProtocol

/**
 * Pure deterministic sorting, filtering, and search organizer for Place Feed posts.
 * Direct port of iOS `PlaceFeedOrganizer`.
 */
object PlaceFeedOrganizer {

    /**
     * Engagement score used by [PlaceFeedSort.TOP]. Weights discussion (replies) highest,
     * then reactions, plus a small bonus for validated NIP-13 PoW.
     */
    fun engagementScore(
        post: PlaceFeedPost,
        replyCount: Int,
        reactionCount: Int
    ): Int {
        val powBonus = if (post.powDifficulty >= NostrProtocol.VERIFIED_POW_THRESHOLD_BITS) 2 else 0
        return reactionCount * 2 + replyCount * 3 + powBonus
    }

    fun organize(
        posts: List<PlaceFeedPost>,
        sort: PlaceFeedSort,
        filter: PlaceFeedFilter,
        query: String = "",
        blockedPubkeys: Set<String> = emptySet(),
        replyCount: (String) -> Int = { 0 },
        reactionCount: (String) -> Int = { 0 },
        isTrusted: (PlaceFeedPost) -> Boolean = { false }
    ): List<PlaceFeedPost> {
        val trimmedQuery = query.trim()
        val normalizedBlocked = if (blockedPubkeys.isEmpty()) {
            emptySet()
        } else {
            blockedPubkeys.mapTo(HashSet(blockedPubkeys.size)) { it.lowercase() }
        }

        val filtered = posts.filter { post ->
            if (normalizedBlocked.isNotEmpty() && post.pubkey.lowercase() in normalizedBlocked) {
                return@filter false
            }

            when (filter) {
                PlaceFeedFilter.ALL -> Unit
                PlaceFeedFilter.LOCAL_ONLY -> if (post.isTeleported) return@filter false
                PlaceFeedFilter.VERIFIED_POW -> if (!post.hasVerifiedPoW) return@filter false
                PlaceFeedFilter.TRUSTED -> if (!isTrusted(post)) return@filter false
            }

            if (trimmedQuery.isNotEmpty()) {
                val matchesContent = post.content.contains(trimmedQuery, ignoreCase = true)
                val matchesAuthor = post.shortAuthorName.contains(trimmedQuery, ignoreCase = true) ||
                    post.displayName.contains(trimmedQuery, ignoreCase = true)
                if (!matchesContent && !matchesAuthor) return@filter false
            }

            true
        }

        return when (sort) {
            PlaceFeedSort.LATEST -> filtered.sortedWith(
                Comparator { lhs, rhs ->
                    if (lhs.isUrgent != rhs.isUrgent) {
                        return@Comparator if (lhs.isUrgent) -1 else 1
                    }
                    if (lhs.createdAtSeconds != rhs.createdAtSeconds) {
                        return@Comparator rhs.createdAtSeconds.compareTo(lhs.createdAtSeconds)
                    }
                    lhs.id.compareTo(rhs.id)
                }
            )
            PlaceFeedSort.TOP -> {
                val scoresById = HashMap<String, Int>(filtered.size)
                for (post in filtered) {
                    scoresById[post.id] = engagementScore(
                        post = post,
                        replyCount = replyCount(post.id),
                        reactionCount = reactionCount(post.id)
                    )
                }
                filtered.sortedWith(
                    Comparator { lhs, rhs ->
                        if (lhs.isUrgent != rhs.isUrgent) {
                            return@Comparator if (lhs.isUrgent) -1 else 1
                        }
                        val lhsScore = scoresById[lhs.id] ?: 0
                        val rhsScore = scoresById[rhs.id] ?: 0
                        if (lhsScore != rhsScore) {
                            return@Comparator rhsScore.compareTo(lhsScore)
                        }
                        if (lhs.createdAtSeconds != rhs.createdAtSeconds) {
                            return@Comparator rhs.createdAtSeconds.compareTo(lhs.createdAtSeconds)
                        }
                        lhs.id.compareTo(rhs.id)
                    }
                )
            }
        }
    }
}
