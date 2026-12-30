package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import kotlin.math.abs

private const val LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS = 10L * 60L

/** Reports live replies and reactions of others on one of our own posts. */
internal class PlaceFeedEngagementNotifier(
    private val session: PlaceFeedSession,
    timeline: PlaceFeedTimelineStore
) {
    private val ownKeys = timeline.ownKeys
    private val notes = timeline.notes

    private fun placeLabelFor(cell: String): String =
        session.target.value?.locationName?.takeIf(String::isNotBlank)
            ?: "#${session.target.value?.geohash ?: cell}"

    fun onReply(
        reply: PlaceFeedPost,
        rawCreatedAtSeconds: Long,
        cell: String,
        deps: PlaceFeedDependencies
    ) {
        if (!session.initialLoadComplete.value) return
        if (abs(deps.nowSeconds() - rawCreatedAtSeconds) > LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS) return
        val mine = ownKeys.all()
        if (mine.isEmpty() || reply.pubkey in mine) return
        if (deps.isPubkeyBlocked(reply.pubkey)) return

        val parentId = reply.replyToEventId ?: reply.rootEventId ?: return
        val targetNote = notes.findLoaded(parentId)
            ?: reply.rootEventId?.let(notes::findLoaded)
            ?: return
        if (targetNote.pubkey !in mine) return

        val senderName = reply.nickname?.takeIf(String::isNotBlank)
            ?: "anon#${reply.pubkey.takeLast(4)}"
        runCatching {
            deps.onOwnPostEngagement(
                PlaceFeedEngagementEvent(
                    placeLabel = placeLabelFor(cell),
                    senderNickname = senderName,
                    body = reply.content,
                    isReaction = false
                )
            )
        }
    }

    fun onReaction(
        event: NostrEvent,
        targetId: String,
        emoji: String,
        authorPubkey: String,
        cell: String,
        deps: PlaceFeedDependencies
    ) {
        if (!session.initialLoadComplete.value) return
        if (abs(deps.nowSeconds() - event.createdAt.toLong()) > LIVE_ENGAGEMENT_NOTIFY_WINDOW_SECONDS) return
        val mine = ownKeys.all()
        if (mine.isEmpty() || authorPubkey in mine) return
        if (deps.isPubkeyBlocked(authorPubkey)) return

        val targetNote = notes.findLoaded(targetId) ?: return
        if (targetNote.pubkey !in mine) return

        val taggedNick = event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("n", ignoreCase = true)) {
                PlaceFeedValidation.sanitizeNickname(tag[1])
            } else {
                null
            }
        }
        val knownNick = taggedNick
            ?: notes.posts.value.firstOrNull { it.pubkey == authorPubkey }?.nickname?.takeIf(String::isNotBlank)
            ?: notes.repliesByRootId.value.values.asSequence().flatten()
                .firstOrNull { it.pubkey == authorPubkey }?.nickname?.takeIf(String::isNotBlank)
        val senderName = knownNick ?: "anon#${authorPubkey.takeLast(4)}"
        runCatching {
            deps.onOwnPostEngagement(
                PlaceFeedEngagementEvent(
                    placeLabel = placeLabelFor(cell),
                    senderNickname = senderName,
                    body = targetNote.content,
                    isReaction = true,
                    reactionText = emoji
                )
            )
        }
    }
}
