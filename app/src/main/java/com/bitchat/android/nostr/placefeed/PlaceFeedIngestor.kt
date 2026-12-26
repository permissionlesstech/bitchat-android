package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_DELETION_TAGS_PER_EVENT = 64
private const val CLOCK_SKEW_ALLOWANCE_SECONDS = 300L

/**
 * Checks inbound posts, reactions and deletions for the open place and applies them to the
 * timeline. Everything after signature verification runs on the manager's (main) thread.
 */
internal class PlaceFeedIngestor(
    private val scope: CoroutineScope,
    private val session: PlaceFeedSession,
    private val timeline: PlaceFeedTimelineStore,
    private val gatewayForwarder: PlaceFeedGatewayForwarder,
    private val expiryPruner: PlaceFeedExpiryPruner,
    private val stopAndClearTarget: () -> Unit
) {
    private val notes = timeline.notes
    private val reactions = timeline.reactions
    private val deletions = timeline.deletions
    private val engagementNotifier = PlaceFeedEngagementNotifier(session, timeline)

    /** See [PlaceFeedManager.injectGatewayEvent]. */
    fun injectGatewayEvent(
        event: NostrEvent,
        geohash: String,
        signatureAlreadyVerified: Boolean
    ) {
        val deps = session.dependencies ?: return
        val normalizedGeohash = geohash.trim().lowercase()
        if (normalizedGeohash.isEmpty()) return
        scope.launch {
            if (!session.isPlaceOpen || normalizedGeohash !in session.validGeohashes) return@launch
            val token = session.activeLiveLocationToken
            if (token != null && !deps.acceptsLiveLocationToken(token)) {
                stopAndClearTarget()
                return@launch
            }
            val generation = session.generation
            if (!signatureAlreadyVerified) {
                val valid = withContext(deps.verifyDispatcher) {
                    runCatching { deps.verifySignature(event) }.getOrDefault(false)
                }
                if (!valid) {
                    deps.logWarn("Rejected gateway Place Feed event with invalid signature")
                    return@launch
                }
            }
            if (!session.isPlaceOpen || generation != session.generation || normalizedGeohash !in session.validGeohashes) {
                return@launch
            }
            val postVerifyToken = session.activeLiveLocationToken
            if (postVerifyToken != null && !deps.acceptsLiveLocationToken(postVerifyToken)) {
                stopAndClearTarget()
                return@launch
            }
            val hasMatchingGeohash = event.tags.any { tag ->
                tag.size >= 2 && tag[0].equals("g", ignoreCase = true) &&
                    tag[1].lowercase() == normalizedGeohash
            }
            if (!hasMatchingGeohash) return@launch
            ingestVerifiedEvent(event, fromRelay = false)
        }
    }

    /** Applies an event whose signature has already been verified. Main thread only. */
    fun ingestVerifiedEvent(
        event: NostrEvent,
        fromRelay: Boolean = true,
        allowHistoricalGatewayForward: Boolean = false
    ) {
        val deps = session.dependencies ?: return
        val token = session.activeLiveLocationToken
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        val matchedCell = when (event.kind) {
            NostrKind.TEXT_NOTE -> ingestTextNote(event, deps)
            NostrKind.REACTION -> ingestReaction(event, deps)
            NostrKind.DELETION -> ingestDeletion(event)
            else -> null
        }

        if (fromRelay &&
            matchedCell != null &&
            gatewayForwarder.shouldForward(event, deps.nowSeconds(), allowHistoricalGatewayForward)
        ) {
            val currentToken = session.activeLiveLocationToken
            if (currentToken == null || deps.acceptsLiveLocationToken(currentToken)) {
                gatewayForwarder.forwardWithCachedRoot(deps, event, matchedCell, currentToken)
            }
        }
    }

    private fun ingestTextNote(event: NostrEvent, deps: PlaceFeedDependencies): String? {
        val normalizedId = event.id.lowercase()
        val authorPubkey = event.pubkey.lowercase()
        if (notes.hasSeen(normalizedId) || deletions.isDeleted(normalizedId)) return null

        if (deletions.applyPending(normalizedId, authorPubkey)) return null

        if (event.content.length > PlaceFeedValidation.MAX_CONTENT_CHARS) return null

        // Single pass over tags; ignore untrusted ["t", "urgent"] on public Nostr events
        // so arbitrary remote authors cannot pin spam to the top of Place Feed.
        var matchedGeohash: String? = null
        var nick: String? = null
        var expiresAtSeconds: Long? = null
        var teleported = false

        for (tag in event.tags) {
            if (tag.size < 2) continue
            when (tag[0].lowercase()) {
                "g" -> if (matchedGeohash == null) {
                    val candidate = tag[1].lowercase()
                    if (candidate in session.validGeohashes) {
                        matchedGeohash = candidate
                    }
                }
                "n" -> if (nick == null) {
                    nick = PlaceFeedValidation.sanitizeNickname(tag[1])
                }
                "expiration" -> if (expiresAtSeconds == null) {
                    expiresAtSeconds = NostrProtocol.parseExpirationEpochSeconds(tag[1])
                }
                "t" -> if (tag[1].equals("teleport", ignoreCase = true)) {
                    teleported = true
                }
            }
        }

        val cell = matchedGeohash ?: return null
        val now = deps.nowSeconds()
        if (expiresAtSeconds != null && expiresAtSeconds <= now) return null

        notes.recordId(normalizedId)

        val clampedCreatedAt = minOf(event.createdAt.toLong(), now + CLOCK_SKEW_ALLOWANCE_SECONDS)
        val threadRef = NostrProtocol.parseThreadReference(event.tags)
        val powDifficulty = NostrProtocol.validatedPoWDifficulty(event.id, event.tags)
        val attachments = NostrProtocol.parseMediaAttachments(event.tags)

        val post = PlaceFeedPost(
            id = normalizedId,
            pubkey = authorPubkey,
            content = event.content,
            createdAtSeconds = clampedCreatedAt,
            nickname = nick,
            geohash = cell,
            expiresAtSeconds = expiresAtSeconds,
            isUrgent = false,
            rootEventId = threadRef?.rootEventID,
            replyToEventId = threadRef?.replyEventID,
            powDifficulty = powDifficulty,
            isTeleported = teleported,
            attachments = attachments
        )

        if (post.rootEventId != null) {
            notes.insertReply(post, post.rootEventId)
            engagementNotifier.onReply(post, event.createdAt.toLong(), cell, deps)
        } else {
            timeline.insertPost(event, post)
        }

        if (post.expiresAtSeconds != null) {
            expiryPruner.arm()
        }
        if (session.state.value != PlaceFeedState.READY) {
            session.state.value = PlaceFeedState.READY
        }
        return cell
    }

    private fun ingestReaction(event: NostrEvent, deps: PlaceFeedDependencies): String? {
        val normalizedEventId = event.id.lowercase()
        val authorPubkey = event.pubkey.lowercase()
        if (reactions.hasSeen(normalizedEventId) || deletions.isDeleted(normalizedEventId)) return null

        if (deletions.applyPending(normalizedEventId, authorPubkey)) return null

        val matchedCell = event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("g", ignoreCase = true)) {
                tag[1].lowercase().takeIf { it in session.validGeohashes }
            } else {
                null
            }
        } ?: return null

        val parsed = NostrProtocol.parseReactionTarget(event) ?: return null
        reactions.recordEventId(normalizedEventId)
        val applied = reactions.apply(
            targetId = parsed.targetEventID,
            emoji = parsed.emoji,
            actorPubkey = authorPubkey,
            eventId = normalizedEventId
        )
        if (applied) {
            engagementNotifier.onReaction(
                event = event,
                targetId = parsed.targetEventID,
                emoji = parsed.emoji,
                authorPubkey = authorPubkey,
                cell = matchedCell,
                deps = deps
            )
        }
        return matchedCell
    }

    private fun ingestDeletion(event: NostrEvent): String? {
        val deleterPubkey = event.pubkey.lowercase()
        var processedTargets = 0
        var acceptedAny = false

        for (tag in event.tags) {
            if (tag.size < 2 || !tag[0].equals("e", ignoreCase = true)) continue
            if (processedTargets >= MAX_DELETION_TAGS_PER_EVENT) break
            val targetId = tag[1].trim().lowercase()
            if (targetId.length != 64 || !NostrProtocol.isValidHexIdentifier(targetId)) continue
            processedTargets++

            // 1. Retract a tracked kind-7 reaction if signed by the same author
            val reactionMeta = reactions.metaOf(targetId)
            if (reactionMeta != null) {
                if (reactionMeta.actorPubkey != deleterPubkey) continue
                acceptedAny = true
                deletions.recordDeleted(targetId)
                reactions.retractEvent(targetId, reactionMeta)
                continue
            }

            // 2. Remove a top-level post if signed by the same author
            val existingPost = notes.posts.value.firstOrNull { it.id == targetId }
            if (existingPost != null) {
                if (!existingPost.pubkey.equals(deleterPubkey, ignoreCase = true)) continue
                acceptedAny = true
                deletions.recordDeleted(targetId)
                notes.remove(targetId)
                continue
            }

            // 3. Remove a reply if signed by the same author
            var matchedReply = false
            for ((_, thread) in notes.repliesByRootId.value) {
                val existingReply = thread.firstOrNull { it.id == targetId }
                if (existingReply != null) {
                    matchedReply = true
                    if (existingReply.pubkey.equals(deleterPubkey, ignoreCase = true)) {
                        acceptedAny = true
                        deletions.recordDeleted(targetId)
                        notes.remove(targetId)
                    }
                    break
                }
            }
            if (matchedReply) continue

            // 4. Target has not arrived yet (descending relay backfill): record author-scoped pending deletion
            if (!deletions.isDeleted(targetId)) {
                acceptedAny = true
                deletions.recordPending(targetId, deleterPubkey)
            }
        }

        if (!acceptedAny) return null
        return event.tags.firstNotNullOfOrNull { tag ->
            if (tag.size >= 2 && tag[0].equals("g", ignoreCase = true)) {
                tag[1].lowercase().takeIf { it in session.validGeohashes }
            } else {
                null
            }
        }
    }
}
