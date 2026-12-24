package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private const val MAX_REACTION_ID_RETRIES = 8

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
        val generation = session.generation

        sender.launchTracked {
            try {
                // New reactions are signed with the persona of the post's cell.
                val placeIdentity = withContext(deps.ioDispatcher) {
                    deps.deriveIdentity(targetGeohash)
                }
                val publicIdentity = withContext(deps.ioDispatcher) {
                    runCatching { deps.publicIdentity() }.getOrNull()
                }
                if (generation != session.generation) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }

                val ownPlaceHex = placeIdentity.publicKeyHex.lowercase()
                ownKeys.rememberCell(ownPlaceHex, targetGeohash, current.geohash)
                val publicHex = publicIdentity?.publicKeyHex?.lowercase()
                publicHex?.let(ownKeys::rememberPublic)

                val actors = reactions.actorsOf(targetId, normalizedEmoji)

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
                        if (generation != session.generation) return@launchTracked
                        signer?.takeIf { it.publicKeyHex.equals(ownActor, ignoreCase = true) }
                            ?.let { ownActor to it }
                    }
                }

                if (existingSigner != null) {
                    val (actorHex, signer) = existingSigner
                    val reactionEventIds = reactions.ownEventIds(targetId, normalizedEmoji, actorHex)
                    val signedWithPublicKey = publicIdentity != null &&
                        actorHex == publicIdentity.publicKeyHex.lowercase()
                    var allPublished = true
                    for (reactionEventId in reactionEventIds) {
                        val deletion = NostrProtocol.createDeleteEvent(
                            eventID = reactionEventId,
                            senderIdentity = signer,
                            geohash = targetGeohash,
                            createdAtSeconds = deps.nowSeconds().toInt()
                        )
                        if (generation != session.generation) return@launchTracked
                        if (token != null && !deps.acceptsLiveLocationToken(token)) {
                            stopAndClearTarget()
                            return@launchTracked
                        }
                        val published = sender.publishToCell(
                            deps, deletion, relays, token, cell = targetGeohash, centerGeohash = current.geohash
                        )
                        if (generation != session.generation) return@launchTracked
                        if (token != null && !deps.acceptsLiveLocationToken(token)) {
                            stopAndClearTarget()
                            return@launchTracked
                        }
                        if (!published) {
                            allPublished = false
                            continue
                        }
                        if (signedWithPublicKey && relays.isNotEmpty()) {
                            deps.sendToDefaultRelays(deletion, token)
                        }
                        reactions.forgetOwnEvent(reactionEventId, targetId, normalizedEmoji)
                        deletions.recordDeleted(reactionEventId)
                    }
                    if (allPublished) {
                        reactions.removeOwn(targetId, normalizedEmoji, actorHex)
                    } else {
                        session.error.value = PlaceFeedError.REACTION_FAILED
                    }
                } else {
                    // Re-adding within the same second as a retracted reaction would rebuild the
                    // exact same event (same id) that our deletion already covers: move the
                    // timestamp forward until the id is one no deletion of ours targets.
                    var createdAt = deps.nowSeconds().toInt()
                    var reactionEvent = NostrProtocol.createGeohashReactionEvent(
                        emoji = normalizedEmoji,
                        targetEventID = targetId,
                        targetAuthorPubkey = post.pubkey,
                        geohash = targetGeohash,
                        senderIdentity = placeIdentity,
                        createdAtSeconds = createdAt
                    )
                    var attempts = 0
                    while (deletions.isDeleted(reactionEvent.id.lowercase()) && attempts < MAX_REACTION_ID_RETRIES) {
                        attempts++
                        createdAt++
                        reactionEvent = NostrProtocol.createGeohashReactionEvent(
                            emoji = normalizedEmoji,
                            targetEventID = targetId,
                            targetAuthorPubkey = post.pubkey,
                            geohash = targetGeohash,
                            senderIdentity = placeIdentity,
                            createdAtSeconds = createdAt
                        )
                    }
                    check(!deletions.isDeleted(reactionEvent.id.lowercase())) { "reaction toggled too fast" }
                    if (generation != session.generation) return@launchTracked
                    if (token != null && !deps.acceptsLiveLocationToken(token)) {
                        stopAndClearTarget()
                        return@launchTracked
                    }
                    val published = sender.publishToCell(
                        deps, reactionEvent, relays, token, cell = targetGeohash, centerGeohash = current.geohash
                    )
                    if (generation != session.generation) return@launchTracked
                    if (token != null && !deps.acceptsLiveLocationToken(token)) {
                        stopAndClearTarget()
                        return@launchTracked
                    }
                    if (!published) {
                        session.error.value = PlaceFeedError.REACTION_FAILED
                        return@launchTracked
                    }
                    val reactionId = reactionEvent.id.lowercase()
                    reactions.recordEventId(reactionId)
                    reactions.apply(
                        targetId = targetId,
                        emoji = normalizedEmoji,
                        actorPubkey = ownPlaceHex,
                        eventId = reactionId
                    )
                }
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
}
