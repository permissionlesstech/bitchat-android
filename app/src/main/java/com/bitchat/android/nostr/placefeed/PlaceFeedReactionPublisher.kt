package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private const val MAX_REACTION_ID_RETRIES = 8

/** One tap on a reaction: the post and emoji, and what held when the user tapped. */
private class ReactionToggle(
    val deps: PlaceFeedDependencies,
    val post: PlaceFeedPost,
    val targetId: String,
    val emoji: String,
    /** The post's own cell, which the reaction and its retraction are scoped to. */
    val geohash: String,
    val centerGeohash: String,
    val relays: List<String>,
    val token: Long?,
    val generation: Long
)

/**
 * Adds and retracts our own emoji reactions. Runs on the manager's (main) thread; after every
 * suspension it checks again that the place and the live-location consent still hold.
 */
internal class PlaceFeedReactionPublisher(
    private val session: PlaceFeedSession,
    timeline: PlaceFeedTimelineStore,
    private val sender: PlaceFeedEventSender,
    private val stopAndClearTarget: () -> Unit
) {
    private val ownKeys = timeline.ownKeys
    private val reactions = timeline.reactions
    private val deletions = timeline.deletions

    private val inFlightReactionKeys = mutableSetOf<String>()

    /** Whether a toggle is still being published; repeat taps are ignored meanwhile. */
    fun hasInFlight(): Boolean = inFlightReactionKeys.isNotEmpty()

    fun clearInFlight() {
        inFlightReactionKeys.clear()
    }

    /** See [PlaceFeedManager.toggleReaction]. */
    fun toggleReaction(emoji: String, post: PlaceFeedPost) {
        val deps = session.dependencies ?: return
        val current = session.target.value ?: return
        val normalizedEmoji = NostrProtocol.normalizeReactionContent(emoji) ?: return

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        // Scope the reaction (and its retraction) to the post's own cell, not the viewer's
        // center: a neighbor-cell post's readers subscribe by that cell's `g` tag.
        val targetGeohash = post.geohash.ifEmpty { current.geohash }
        val relays = sender.relaysForTarget(deps, current.geohash, targetGeohash)
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            session.state.value = PlaceFeedState.NO_RELAYS
            session.error.value = PlaceFeedError.NO_RELAYS
            return
        }

        val targetId = post.id.lowercase()
        val key = PlaceFeedReactionStore.targetKey(targetId, normalizedEmoji)
        // A second tap while the first is still resolving keys would publish a duplicate
        // reaction whose event id we then lose track of (and could never delete).
        if (!inFlightReactionKeys.add(key)) return
        val toggle = ReactionToggle(
            deps = deps,
            post = post,
            targetId = targetId,
            emoji = normalizedEmoji,
            geohash = targetGeohash,
            centerGeohash = current.geohash,
            relays = relays,
            token = token,
            generation = session.generation
        )

        sender.launchTracked {
            try {
                publishToggle(toggle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logError("Failed to toggle reaction: ${e.message}")
                session.error.value = PlaceFeedError.REACTION_FAILED
            } finally {
                inFlightReactionKeys.remove(key)
            }
        }
    }

    private suspend fun publishToggle(toggle: ReactionToggle) {
        val deps = toggle.deps
        val token = toggle.token
        // New reactions are signed with the persona of the post's cell.
        val placeIdentity = withContext(deps.ioDispatcher) {
            deps.deriveIdentity(toggle.geohash)
        }
        val publicIdentity = withContext(deps.ioDispatcher) {
            runCatching { deps.publicIdentity() }.getOrNull()
        }
        if (toggle.generation != session.generation) return
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }

        val ownPlaceHex = placeIdentity.publicKeyHex.lowercase()
        ownKeys.rememberCell(ownPlaceHex, toggle.geohash, toggle.centerGeohash)
        val publicHex = publicIdentity?.publicKeyHex?.lowercase()
        publicHex?.let(ownKeys::rememberPublic)

        val actors = reactions.actorsOf(toggle.targetId, toggle.emoji)

        // Our existing reaction may be signed by any of our cell personas (e.g. reacted
        // while viewing a neighboring cell) or by the public key: retract with that key.
        val ownActor = when {
            ownPlaceHex in actors -> ownPlaceHex
            publicHex != null && publicHex in actors -> publicHex
            else -> actors.firstOrNull { it in ownKeys.cellPubkeys.value }
        }
        val existingSigner: Pair<String, NostrIdentity>? = when (ownActor) {
            null -> null
            ownPlaceHex -> ownPlaceHex to placeIdentity
            publicHex -> publicIdentity?.let { ownActor to it }
            else -> {
                val cell = ownKeys.cellPubkeys.value[ownActor]
                val signer = cell?.let {
                    withContext(deps.ioDispatcher) { runCatching { deps.deriveIdentity(it) }.getOrNull() }
                }
                if (toggle.generation != session.generation) return
                signer?.takeIf { it.publicKeyHex.equals(ownActor, ignoreCase = true) }
                    ?.let { ownActor to it }
            }
        }

        if (existingSigner != null) {
            val (actorHex, signer) = existingSigner
            val signedWithPublicKey = publicIdentity != null &&
                actorHex == publicIdentity.publicKeyHex.lowercase()
            retract(toggle, actorHex, signer, signedWithPublicKey)
        } else {
            add(toggle, placeIdentity)
        }
    }

    /** Deletes every event behind our reaction; the reaction stays if one could not be sent. */
    private suspend fun retract(
        toggle: ReactionToggle,
        actorHex: String,
        signer: NostrIdentity,
        signedWithPublicKey: Boolean
    ) {
        val deps = toggle.deps
        val token = toggle.token
        val reactionEventIds = reactions.ownEventIds(toggle.targetId, toggle.emoji, actorHex)
        var allPublished = true
        for (reactionEventId in reactionEventIds) {
            val deletion = NostrProtocol.createDeleteEvent(
                eventID = reactionEventId,
                senderIdentity = signer,
                geohash = toggle.geohash,
                createdAtSeconds = deps.nowSeconds().toInt()
            )
            if (toggle.generation != session.generation) return
            if (token != null && !deps.acceptsLiveLocationToken(token)) {
                stopAndClearTarget()
                return
            }
            val published = sender.publishToCell(
                deps, deletion, toggle.relays, token, cell = toggle.geohash, centerGeohash = toggle.centerGeohash
            )
            if (toggle.generation != session.generation) return
            if (token != null && !deps.acceptsLiveLocationToken(token)) {
                stopAndClearTarget()
                return
            }
            if (!published) {
                allPublished = false
                continue
            }
            if (signedWithPublicKey && toggle.relays.isNotEmpty()) {
                deps.sendToDefaultRelays(deletion, token)
            }
            reactions.forgetOwnEvent(reactionEventId, toggle.targetId, toggle.emoji)
            deletions.recordDeleted(reactionEventId)
        }
        if (allPublished) {
            reactions.removeOwn(toggle.targetId, toggle.emoji, actorHex)
        } else {
            session.error.value = PlaceFeedError.REACTION_FAILED
        }
    }

    private suspend fun add(toggle: ReactionToggle, placeIdentity: NostrIdentity) {
        val deps = toggle.deps
        val token = toggle.token
        // Re-adding within the same second as a retracted reaction would rebuild the
        // exact same event (same id) that our deletion already covers: move the
        // timestamp forward until the id is one no deletion of ours targets.
        var createdAt = deps.nowSeconds().toInt()
        var reactionEvent = NostrProtocol.createGeohashReactionEvent(
            emoji = toggle.emoji,
            targetEventID = toggle.targetId,
            targetAuthorPubkey = toggle.post.pubkey,
            geohash = toggle.geohash,
            senderIdentity = placeIdentity,
            createdAtSeconds = createdAt
        )
        var attempts = 0
        while (deletions.isDeleted(reactionEvent.id.lowercase()) && attempts < MAX_REACTION_ID_RETRIES) {
            attempts++
            createdAt++
            reactionEvent = NostrProtocol.createGeohashReactionEvent(
                emoji = toggle.emoji,
                targetEventID = toggle.targetId,
                targetAuthorPubkey = toggle.post.pubkey,
                geohash = toggle.geohash,
                senderIdentity = placeIdentity,
                createdAtSeconds = createdAt
            )
        }
        check(!deletions.isDeleted(reactionEvent.id.lowercase())) { "reaction toggled too fast" }
        if (toggle.generation != session.generation) return
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }
        val published = sender.publishToCell(
            deps, reactionEvent, toggle.relays, token, cell = toggle.geohash, centerGeohash = toggle.centerGeohash
        )
        if (toggle.generation != session.generation) return
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            return
        }
        if (!published) {
            session.error.value = PlaceFeedError.REACTION_FAILED
            return
        }
        val reactionId = reactionEvent.id.lowercase()
        reactions.recordEventId(reactionId)
        reactions.apply(
            targetId = toggle.targetId,
            emoji = toggle.emoji,
            actorPubkey = placeIdentity.publicKeyHex.lowercase(),
            eventId = reactionId
        )
    }
}
