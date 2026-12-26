package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.protocol.PoWMiningFailedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** One post or reply on its way out: what the user composed and the cell it lands in. */
private class OutgoingPost(
    val content: String,
    val nickname: String?,
    val geohash: String,
    val centerGeohash: String,
    val expiresAtSeconds: Long?,
    val urgent: Boolean,
    val teleported: Boolean,
    val replyTo: NostrProtocol.ThreadReference?,
    val identityMode: PostingIdentityMode,
    val attachments: List<NostrProtocol.MediaAttachment>,
    val powDifficulty: Int?
)

/**
 * Publishes and deletes our own posts and replies. Runs on the manager's (main) thread; after
 * every suspension it checks again that the place and the live-location consent still hold.
 */
internal class PlaceFeedPostPublisher(
    private val session: PlaceFeedSession,
    private val timeline: PlaceFeedTimelineStore,
    private val sender: PlaceFeedEventSender,
    private val expiryPruner: PlaceFeedExpiryPruner,
    private val stopAndClearTarget: () -> Unit
) {
    private val ownKeys = timeline.ownKeys
    private val notes = timeline.notes
    private val deletions = timeline.deletions

    /** See [PlaceFeedManager.sendPost]. */
    fun sendPost(
        content: String,
        nickname: String?,
        expiresAtSeconds: Long?,
        urgent: Boolean,
        teleported: Boolean,
        replyTo: NostrProtocol.ThreadReference?,
        identityMode: PostingIdentityMode,
        attachments: List<NostrProtocol.MediaAttachment>,
        powDifficulty: Int?,
        onComplete: ((Boolean) -> Unit)?
    ) {
        val deps = session.dependencies ?: run {
            session.error.value = PlaceFeedError.NO_RELAYS
            onComplete?.invoke(false)
            return
        }
        val current = session.target.value ?: run {
            session.error.value = PlaceFeedError.NOT_POSTED
            onComplete?.invoke(false)
            return
        }
        val trimmed = content.trim()
        if (trimmed.isEmpty() || trimmed.length > PlaceFeedValidation.MAX_CONTENT_CHARS) {
            onComplete?.invoke(false)
            return
        }

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                onComplete?.invoke(false)
                return
            }
        } else {
            null
        }

        // A reply belongs to its thread's cell, not the viewer's center: readers of a
        // neighbor-cell thread subscribe by that cell's `g` tag.
        val postGeohash = replyTo?.let { notes.threadGeohash(it) } ?: current.geohash
        val relays = sender.relaysForTarget(deps, current.geohash, postGeohash)
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            session.state.value = PlaceFeedState.NO_RELAYS
            session.error.value = PlaceFeedError.NO_RELAYS
            onComplete?.invoke(false)
            return
        }

        val post = OutgoingPost(
            content = trimmed,
            nickname = nickname,
            geohash = postGeohash,
            centerGeohash = current.geohash,
            expiresAtSeconds = expiresAtSeconds,
            urgent = urgent,
            teleported = teleported,
            replyTo = replyTo,
            identityMode = identityMode,
            attachments = attachments,
            powDifficulty = powDifficulty
        )

        session.isSending.value = true
        session.error.value = null
        val generation = session.generation

        sender.launchTracked {
            try {
                publish(deps, post, relays, token, generation, onComplete)
            } catch (e: CancellationException) {
                onComplete?.invoke(false)
                throw e
            } catch (e: PoWMiningFailedException) {
                deps.logWarn("Place Feed proof of work did not finish")
                // On another place by now, it would read as if something had failed there.
                if (generation == session.generation) session.error.value = PlaceFeedError.POW_TIMED_OUT
                onComplete?.invoke(false)
            } catch (e: Exception) {
                deps.logError("Failed to publish Place Feed post: ${e.message}")
                if (generation == session.generation) session.error.value = PlaceFeedError.NOT_POSTED
                onComplete?.invoke(false)
            } finally {
                if (generation == session.generation) {
                    session.isSending.value = false
                }
            }
        }
    }

    /** Signs [post], sends it and shows it in the open feed. */
    private suspend fun publish(
        deps: PlaceFeedDependencies,
        post: OutgoingPost,
        relays: List<String>,
        token: Long?,
        generation: Long,
        onComplete: ((Boolean) -> Unit)?
    ) {
        val identity = withContext(deps.ioDispatcher) { signingIdentity(deps, post) }
        if (generation != session.generation) {
            onComplete?.invoke(false)
            return
        }
        if (identity == null) {
            deps.logWarn("Public identity unavailable; refusing to post")
            session.error.value = PlaceFeedError.NOT_POSTED
            onComplete?.invoke(false)
            return
        }
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            onComplete?.invoke(false)
            return
        }

        rememberOwnKey(post, identity)
        val event = createEvent(deps, post, identity)

        if (generation != session.generation) {
            onComplete?.invoke(false)
            return
        }
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            onComplete?.invoke(false)
            return
        }

        // Enqueue on the manager's (main) thread, right after the generation check, with
        // no suspension before relay enqueueing: panic wipe runs on the same thread, so a
        // post can never be queued after the wipe has cleared the relay queue. Mesh
        // gateway handoff may suspend, so re-check generation and live consent after.
        val mirrorToDefaults = post.identityMode == PostingIdentityMode.PUBLIC_IDENTITY && relays.isNotEmpty()
        val published = sender.publishToCell(
            deps, event, relays, token, cell = post.geohash, centerGeohash = post.centerGeohash
        )
        if (generation != session.generation) {
            // Another place is open by now, but the post is out: its draft is done with.
            onComplete?.invoke(published)
            return
        }
        if (token != null && !deps.acceptsLiveLocationToken(token)) {
            stopAndClearTarget()
            onComplete?.invoke(published)
            return
        }
        if (!published) {
            session.error.value = PlaceFeedError.NOT_POSTED
            onComplete?.invoke(false)
            return
        }
        if (mirrorToDefaults) {
            deps.sendToDefaultRelays(event, token)
        }

        insertLocalEcho(post, event)
        session.state.value = PlaceFeedState.READY
        session.error.value = null
        onComplete?.invoke(true)
    }

    private fun signingIdentity(deps: PlaceFeedDependencies, post: OutgoingPost): NostrIdentity? =
        when (post.identityMode) {
            // Sign with the persona of the cell the post lands in (a reply's thread cell).
            PostingIdentityMode.PLACE_PERSONA -> deps.deriveIdentity(post.geohash)
            // Fail closed: never fall back to the place persona, which would then be
            // mirrored to the default relays and recorded as our public key.
            PostingIdentityMode.PUBLIC_IDENTITY -> deps.publicIdentity()
        }

    private fun rememberOwnKey(post: OutgoingPost, identity: NostrIdentity) {
        when (post.identityMode) {
            PostingIdentityMode.PLACE_PERSONA ->
                ownKeys.rememberCell(identity.publicKeyHex, post.geohash, post.centerGeohash)
            PostingIdentityMode.PUBLIC_IDENTITY -> ownKeys.rememberPublic(identity.publicKeyHex)
        }
    }

    private suspend fun createEvent(
        deps: PlaceFeedDependencies,
        post: OutgoingPost,
        identity: NostrIdentity
    ): NostrEvent {
        // The PoW preference is shared with chat (0-32); Place Feed caps it at the highest
        // difficulty it offers so a post does not mine for minutes.
        val effectivePow = (post.powDifficulty ?: run {
            val settings = PoWPreferenceManager.getCurrentSettings()
            if (settings.enabled && settings.difficulty > 0) settings.difficulty else 0
        }).coerceIn(0, PlaceFeedManager.MAX_POW_DIFFICULTY)

        return NostrProtocol.createGeohashTextNote(
            content = post.content,
            geohash = post.geohash,
            senderIdentity = identity,
            nickname = PlaceFeedValidation.sanitizeNickname(post.nickname),
            expiresAtSeconds = post.expiresAtSeconds,
            urgent = post.urgent,
            replyTo = post.replyTo,
            teleported = post.teleported,
            attachments = post.attachments,
            createdAtSeconds = deps.nowSeconds().toInt(),
            powDifficulty = effectivePow
        )
    }

    /** Optimistic local echo: the post shows before a relay sends it back. */
    private fun insertLocalEcho(post: OutgoingPost, event: NostrEvent) {
        val normalizedId = event.id.lowercase()
        val pow = NostrProtocol.validatedPoWDifficulty(event.id, event.tags)
        val normalizedRoot = post.replyTo?.rootEventID?.lowercase()
        val normalizedReply = post.replyTo?.replyEventID?.lowercase()?.takeIf { it != normalizedRoot }
        val echo = PlaceFeedPost(
            id = normalizedId,
            pubkey = event.pubkey.lowercase(),
            content = post.content,
            createdAtSeconds = event.createdAt.toLong(),
            nickname = PlaceFeedValidation.sanitizeNickname(post.nickname),
            geohash = post.geohash,
            expiresAtSeconds = post.expiresAtSeconds,
            isUrgent = post.urgent,
            rootEventId = normalizedRoot,
            replyToEventId = normalizedReply,
            powDifficulty = pow,
            isTeleported = post.teleported,
            attachments = post.attachments.take(NostrProtocol.MAX_ATTACHMENTS_PER_NOTE)
        )

        // An identical repost in the same second (no PoW, no expiry) has the same id: the
        // timeline is keyed by id, so never insert a second copy.
        if (!notes.hasSeen(normalizedId)) {
            notes.recordId(normalizedId)
            if (echo.rootEventId != null) {
                notes.insertReply(echo, echo.rootEventId)
            } else {
                timeline.insertPost(event, echo)
            }
        }
        if (echo.expiresAtSeconds != null) {
            expiryPruner.arm()
        }
    }

    /** See [PlaceFeedManager.deletePost]. */
    fun deletePost(post: PlaceFeedPost) {
        val deps = session.dependencies ?: return
        val current = session.target.value ?: return
        if (!ownKeys.isOwn(post.pubkey)) return

        val token: Long? = if (current.isLiveDerived) {
            deps.captureLiveLocationToken() ?: run {
                stopAndClearTarget()
                return
            }
        } else {
            null
        }

        val relays = sender.relaysForTarget(deps, current.geohash, post.geohash.ifEmpty { current.geohash })
        if (relays.isEmpty() && !deps.canUplinkViaMesh()) {
            session.state.value = PlaceFeedState.NO_RELAYS
            session.error.value = PlaceFeedError.NO_RELAYS
            return
        }

        val generation = session.generation
        sender.launchTracked {
            try {
                val usedPublicHandle = ownKeys.publicPubkey.value?.let { post.pubkey.equals(it, ignoreCase = true) } == true
                // Our post may be signed by any of our cell personas; derive the one that wrote it.
                val authorCell = ownKeys.cellPubkeys.value[post.pubkey.lowercase()]
                    ?: post.geohash.ifEmpty { current.geohash }
                val identity = withContext(deps.ioDispatcher) {
                    if (usedPublicHandle) {
                        deps.publicIdentity()
                    } else {
                        deps.deriveIdentity(authorCell)
                    }
                }
                if (generation != session.generation) return@launchTracked
                // Fail closed: a deletion signed by any other key would be ignored by relays.
                if (identity == null || !identity.publicKeyHex.equals(post.pubkey, ignoreCase = true)) {
                    deps.logWarn("Signing key for Place Feed deletion unavailable")
                    session.error.value = PlaceFeedError.NOT_DELETED
                    return@launchTracked
                }
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }

                val targetGeohash = post.geohash.ifEmpty { current.geohash }
                val deletion = NostrProtocol.createDeleteEvent(
                    eventID = post.id,
                    senderIdentity = identity,
                    geohash = targetGeohash,
                    createdAtSeconds = deps.nowSeconds().toInt()
                )
                if (generation != session.generation) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }
                val published = sender.publishToCell(
                    deps, deletion, relays, token,
                    cell = post.geohash.ifEmpty { current.geohash },
                    centerGeohash = current.geohash
                )
                if (generation != session.generation) return@launchTracked
                if (token != null && !deps.acceptsLiveLocationToken(token)) {
                    stopAndClearTarget()
                    return@launchTracked
                }
                if (!published) {
                    session.error.value = PlaceFeedError.NOT_DELETED
                    return@launchTracked
                }
                if (usedPublicHandle && relays.isNotEmpty()) {
                    deps.sendToDefaultRelays(deletion, token)
                }

                val normalizedId = post.id.lowercase()
                deletions.recordDeleted(normalizedId)
                notes.remove(normalizedId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deps.logError("Failed to delete post: ${e.message}")
                session.error.value = PlaceFeedError.NOT_DELETED
            }
        }
    }
}
