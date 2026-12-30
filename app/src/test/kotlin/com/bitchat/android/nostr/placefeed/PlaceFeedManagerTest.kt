package com.bitchat.android.nostr.placefeed

import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.GeohashNostrPrivacyPolicy
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceFeedManagerTest {

    // Synthetic geohash from geohash specification (North Sea) — never real coordinates.
    private val syntheticGeohash = "u4pruydq"
    private val placeIdentity = NostrIdentity.fromSeed("synthetic-place-persona-maple")
    private val publicIdentity = NostrIdentity.fromSeed("synthetic-public-identity-maple")
    private val peerIdentity = NostrIdentity.fromSeed("synthetic-peer-cedar")

    private class Harness(
        val managerScope: CoroutineScope,
        val dispatcher: CoroutineDispatcher,
        var nowSec: Long = 1_800_000_000L,
        var includeNeighbors: Boolean = true,
        var relays: List<String> = listOf("wss://relay-a.example", "wss://relay-b.example"),
        var relaysConnected: Boolean = true,
        var canUplinkViaMesh: Boolean = false,
        var meshUplinkSucceeds: Boolean = true,
        var liveTokenValid: Boolean = true
    ) {
        val relayConnectedFlow = MutableStateFlow(relaysConnected)
        // Appended to by the manager's thread while a test looks through them.
        val sentEvents = CopyOnWriteArrayList<Pair<NostrEvent, List<String>>>()
        val defaultRelayEvents = CopyOnWriteArrayList<NostrEvent>()
        val meshUplinks = mutableListOf<Triple<NostrEvent, String, Long?>>()
        val gatewayDownlinks = mutableListOf<Triple<NostrEvent, String, Long?>>()
        val ownPostEngagements = mutableListOf<PlaceFeedEngagementEvent>()
        val blockedPubkeys = mutableSetOf<String>()
        /** Cells whose relays were connected before publishing, with the live token used. */
        val connectedCells = CopyOnWriteArrayList<Pair<String, Long?>>()
        val subscribedFilters = mutableListOf<NostrFilter>()
        val unsubscribedIds = CopyOnWriteArrayList<String>()
        var lastEventHandler: ((NostrEvent) -> Unit)? = null
        /** When set, identity lookups block on it (on [ioOverride]) to hold a publish mid-flight. */
        var identityGate: java.util.concurrent.CountDownLatch? = null
        var ioOverride: CoroutineDispatcher? = null
        var onSend: (() -> Unit)? = null
        /** The cell whose identity cannot be read, so that a post there fails. */
        var brokenIdentityCell: String? = null
        /** When true, each cell gets its own synthetic persona instead of one shared key. */
        var perCellPersonas: Boolean = false
        private val eoseHandlers = mutableListOf<() -> Unit>()
        /** Signals EOSE on every subscription opened so far (stale ones are ignored by the manager). */
        val lastEoseHandler: (() -> Unit)?
            get() = if (eoseHandlers.isEmpty()) null else ({ eoseHandlers.toList().forEach { it() } })
        val subscribedIds = mutableListOf<String>()
        /** Live-location token each subscription was opened with, by subscription id. */
        val subscriptionTokens = mutableMapOf<String, Long?>()
        /** Filters of the place's feed subscriptions (posts), excluding engagement and by-id fetches. */
        val feedFilters: List<NostrFilter>
            get() = subscribedFilters.filter { it.kinds == listOf(NostrKind.TEXT_NOTE) && it.ids == null }

        fun createManager(
            placeId: NostrIdentity,
            publicId: NostrIdentity?
        ): PlaceFeedManager {
            val deps = PlaceFeedDependencies(
                relayLookup = { _, _ -> relays },
                subscribe = { _, filter, id, _, token, handler, onEose ->
                    subscribedFilters.add(filter)
                    subscribedIds.add(id)
                    subscriptionTokens[id] = token
                    lastEventHandler = handler
                    eoseHandlers.add(onEose)
                    id
                },
                unsubscribe = { id -> unsubscribedIds.add(id) },
                sendEvent = { event, urls, _ ->
                    sentEvents.add(event to urls)
                    onSend?.invoke()
                },
                connectRelaysForCell = { cell, token -> connectedCells.add(cell to token) },
                sendToDefaultRelays = { event, _ -> defaultRelayEvents.add(event) },
                deriveIdentity = { cell ->
                    identityGate?.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    check(cell != brokenIdentityCell)
                    if (perCellPersonas) NostrIdentity.fromSeed("synthetic-persona-$cell") else placeId
                },
                publicIdentity = { publicId },
                anyRelayConnected = { relaysConnected },
                relayConnectedFlow = { relayConnectedFlow },
                canUplinkViaMesh = { canUplinkViaMesh },
                uplinkViaMesh = { event, geohash, token ->
                    meshUplinks.add(Triple(event, geohash, token))
                    meshUplinkSucceeds
                },
                onRelayEventForGateway = { event, geohash, token ->
                    gatewayDownlinks.add(Triple(event, geohash, token))
                },
                includeNeighborCells = { includeNeighbors },
                nowSeconds = { nowSec },
                verifySignature = { it.isValidSignature() },
                captureLiveLocationToken = { if (liveTokenValid) 42L else null },
                acceptsLiveLocationToken = { liveTokenValid && it == 42L },
                ioDispatcher = ioOverride ?: dispatcher,
                verifyDispatcher = dispatcher,
                mainDispatcher = dispatcher,
                isPubkeyBlocked = { it in blockedPubkeys },
                onOwnPostEngagement = { ownPostEngagements.add(it) },
                logWarn = {},
                logError = {}
            )
            return PlaceFeedManager(
                initialDependencies = null,
                // Run the manager on the eager test dispatcher so queued inbound events are
                // processed as soon as a handler delivers them.
                scopeOverride = CoroutineScope(managerScope.coroutineContext + dispatcher),
                registerLiveLocationListener = false
            ).also { it.initialize(deps) }
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                while (!predicate()) {
                    kotlinx.coroutines.delay(10)
                }
            }
        }
    }

    private suspend fun <T> awaitReal(deferred: CompletableDeferred<T>): T =
        withContext(Dispatchers.Default) {
            withTimeout(5_000L) { deferred.await() }
        }

    @Test
    fun openPlaceSubscribesCenterPlusNeighborsOrCenterOnly() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = true)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, locationName = "Synthetic Bay", isLiveDerived = false, isTeleported = true)

        // Posts and engagement are separate REQs over the same cells.
        assertEquals(2, harness.subscribedFilters.size)
        assertEquals(1, harness.feedFilters.size)
        val engagement = harness.subscribedFilters.single { it.kinds == listOf(NostrKind.REACTION, NostrKind.DELETION) }
        val cellsWithNeighbors = harness.feedFilters.last().getGeohashes()
        assertEquals(9, cellsWithNeighbors.size)
        assertTrue(syntheticGeohash in cellsWithNeighbors)
        assertEquals(cellsWithNeighbors.toSet(), engagement.getGeohashes().toSet())

        harness.includeNeighbors = false
        manager.refresh()
        assertEquals(listOf(syntheticGeohash), harness.feedFilters.last().getGeohashes())
    }

    @Test
    fun pullRefreshKeepsShownPostsAndCompletesAtEose() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)
        val note = NostrProtocol.createGeohashTextNote(
            content = "Synthetic lantern swap tonight",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            createdAtSeconds = (harness.nowSec - 60).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(note)
        harness.lastEoseHandler?.invoke()
        assertTrue(manager.initialLoadComplete.value)
        assertEquals(1, manager.posts.value.size)

        val subscriptionsBefore = harness.feedFilters.size
        manager.refresh(preserveTimeline = true)
        assertEquals(subscriptionsBefore + 1, harness.feedFilters.size)
        assertFalse(manager.initialLoadComplete.value)
        assertEquals(1, manager.posts.value.size)

        // The relay re-sends the backlog: the duplicate is dropped, then EOSE ends the refresh.
        harness.lastEventHandler?.invoke(note)
        harness.lastEoseHandler?.invoke()
        assertEquals(1, manager.posts.value.size)
        assertTrue(manager.initialLoadComplete.value)
        assertEquals(PlaceFeedState.READY, manager.state.value)

        // A different cell set cannot reuse the old timeline.
        harness.includeNeighbors = false
        manager.refresh(preserveTimeline = true)
        assertTrue(manager.posts.value.isEmpty())

        // A plain refresh (Retry) still starts from an empty timeline.
        harness.lastEventHandler?.invoke(note)
        assertEquals(1, manager.posts.value.size)
        manager.refresh()
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun threadedRepliesReactionsAndDeletionsWorkEndToEnd() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)

        // 1. Inbound root post from peer
        val rootEvent = NostrProtocol.createGeohashTextNote(
            content = "Trailhead fountain is working",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            createdAtSeconds = (harness.nowSec - 60).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(rootEvent)
        assertEquals(1, manager.posts.value.size)
        val rootPost = manager.posts.value.first()
        assertEquals("cedar", rootPost.shortAuthorName)

        // 2. Reply to root post
        val replyDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Confirmed, water pressure is good",
            nickname = "maple",
            replyTo = NostrProtocol.ThreadReference(rootEventID = rootPost.id, replyAuthorPubkey = rootPost.pubkey),
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { replyDone.complete(it) }
        )
        assertTrue(awaitReal(replyDone))
        assertEquals(1, manager.replyCount(rootPost.id))
        assertEquals(1, manager.posts.value.size) // Replies do not pollute top-level list

        // 3. Toggle reaction ON then OFF (emits kind-7 then kind-5)
        manager.toggleReaction("🔥", rootPost)
        awaitCondition { manager.reactionsForPost(rootPost.id).isNotEmpty() }
        val reactionsAfterAdd = manager.reactionsForPost(rootPost.id)
        assertEquals(1, reactionsAfterAdd.size)
        assertEquals("🔥", reactionsAfterAdd[0].emoji)
        assertEquals(1, reactionsAfterAdd[0].count)
        assertTrue(reactionsAfterAdd[0].includesCurrentUser)
        assertTrue(harness.sentEvents.any { it.first.kind == NostrKind.REACTION })

        manager.toggleReaction("🔥", rootPost)
        awaitCondition { manager.reactionsForPost(rootPost.id).isEmpty() && harness.sentEvents.any { it.first.kind == NostrKind.DELETION } }
        assertTrue(manager.reactionsForPost(rootPost.id).isEmpty())
        assertTrue(harness.sentEvents.any { it.first.kind == NostrKind.DELETION })

        // 4. Delete own reply via NIP-09
        val ownReply = manager.repliesForRoot(rootPost.id).first()
        manager.deletePost(ownReply)
        awaitCondition { manager.replyCount(rootPost.id) == 0 }
        assertEquals(0, manager.replyCount(rootPost.id))
    }

    @Test
    fun outOfOrderDeletionSuppressesLaterBackfillAndIgnoresSpoofedDeleter() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val peerPost = NostrProtocol.createGeohashTextNote(
            content = "Will be deleted before arrival",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            createdAtSeconds = (harness.nowSec - 120).toInt(),
            powDifficulty = 0
        )

        // Spoofed deletion signed by wrong author must NOT suppress peerPost
        val spoofedDelete = NostrProtocol.createDeleteEvent(
            eventID = peerPost.id,
            senderIdentity = placeIdentity,
            geohash = syntheticGeohash,
            createdAtSeconds = harness.nowSec.toInt()
        )
        harness.lastEventHandler?.invoke(spoofedDelete)

        // Legitimate deletion signed by peerIdentity arrives before peerPost (descending backfill)
        val realDelete = NostrProtocol.createDeleteEvent(
            eventID = peerPost.id,
            senderIdentity = peerIdentity,
            geohash = syntheticGeohash,
            createdAtSeconds = harness.nowSec.toInt()
        )
        harness.lastEventHandler?.invoke(realDelete)

        // Now the deleted post arrives from a slow relay — must be suppressed
        harness.lastEventHandler?.invoke(peerPost)
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun nip40ExpirationDropsExpiredOnIngestAndPrunesWhenClockAdvances() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        // Already expired post is rejected immediately
        val expiredEvent = NostrProtocol.createGeohashTextNote(
            content = "Already expired",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            expiresAtSeconds = harness.nowSec - 10,
            createdAtSeconds = (harness.nowSec - 600).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(expiredEvent)
        assertTrue(manager.posts.value.isEmpty())

        // Soon-to-expire post is accepted then pruned once clock crosses boundary
        val shortLived = NostrProtocol.createGeohashTextNote(
            content = "Fades soon",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            expiresAtSeconds = harness.nowSec + 30,
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(shortLived)
        assertEquals(1, manager.posts.value.size)

        harness.nowSec += 60
        manager.pruneExpiredPosts()
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun publicIdentityMirrorsToDefaultRelaysAndPlacePersonaStaysScoped() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val firstDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Place persona post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { firstDone.complete(it) }
        )
        assertTrue(awaitReal(firstDone))
        assertEquals(0, harness.defaultRelayEvents.size)

        val secondDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Public handle post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PUBLIC_IDENTITY,
            powDifficulty = 0,
            onComplete = { secondDone.complete(it) }
        )
        assertTrue(awaitReal(secondDone))
        assertEquals(1, harness.defaultRelayEvents.size)
        assertEquals(publicIdentity.publicKeyHex.lowercase(), harness.defaultRelayEvents.first().pubkey.lowercase())
    }

    @Test
    fun publicIdentityUnavailableFailsClosedWithoutPublishing() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicId = null)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val done = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Public handle post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PUBLIC_IDENTITY,
            powDifficulty = 0,
            onComplete = { done.complete(it) }
        )
        assertFalse(awaitReal(done))
        assertTrue(harness.sentEvents.isEmpty())
        assertTrue(harness.defaultRelayEvents.isEmpty())
        assertNull(manager.ownPublicPubkey.value)
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun panicWipeDuringAnInFlightPostPublishesNothing() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        harness.ioOverride = Dispatchers.Default
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        awaitCondition { manager.ownPlacePubkey.value != null }

        val gate = java.util.concurrent.CountDownLatch(1)
        harness.identityGate = gate
        val done = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Post still signing when panic runs",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { done.complete(it) }
        )

        manager.resetForPanic()
        gate.countDown()

        assertFalse(awaitReal(done))
        assertTrue(harness.sentEvents.isEmpty())
        assertTrue(harness.defaultRelayEvents.isEmpty())
        assertTrue(manager.posts.value.isEmpty())
        assertFalse(manager.isSending.value)
    }

    @Test
    fun reactionToANeighborCellPostIsScopedToThatCell() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = true)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val neighbor = com.bitchat.android.geohash.Geohash
            .neighborsSamePrecision(syntheticGeohash).first().lowercase()
        val neighborPost = NostrProtocol.createGeohashTextNote(
            content = "Synthetic post from the next cell over",
            geohash = neighbor,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(neighborPost)
        val post = manager.posts.value.single()
        assertEquals(neighbor, post.geohash)

        manager.toggleReaction("🔥", post)
        awaitCondition { harness.sentEvents.any { it.first.kind == NostrKind.REACTION } }
        val reaction = harness.sentEvents.first { it.first.kind == NostrKind.REACTION }.first
        val gTags = reaction.tags.filter { it.firstOrNull() == "g" }.map { it[1] }
        assertEquals(listOf(neighbor), gTags)
        // The neighbor cell's relays are connected, not just queued for.
        assertEquals(listOf(neighbor to null as Long?), harness.connectedCells)
    }

    @Test
    fun replyToANeighborCellPostIsPublishedInThatCell() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = true)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val neighbor = com.bitchat.android.geohash.Geohash
            .neighborsSamePrecision(syntheticGeohash).first().lowercase()
        val root = NostrProtocol.createGeohashTextNote(
            content = "Synthetic thread root in the next cell",
            geohash = neighbor,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(root)

        val done = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Synthetic reply",
            nickname = "maple",
            replyTo = NostrProtocol.ThreadReference(
                rootEventID = root.id,
                replyEventID = root.id,
                replyAuthorPubkey = root.pubkey
            ),
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { done.complete(it) }
        )
        assertTrue(awaitReal(done))

        val reply = harness.sentEvents.single { it.first.kind == NostrKind.TEXT_NOTE }.first
        assertEquals(listOf(neighbor), reply.tags.filter { it.firstOrNull() == "g" }.map { it[1] })
        assertEquals(neighbor, manager.repliesForRoot(root.id).single().geohash)
        assertEquals(listOf(neighbor to null as Long?), harness.connectedCells)

        // A post in the center cell needs no extra connections: the session holds them.
        val centerDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Synthetic center post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { centerDone.complete(it) }
        )
        assertTrue(awaitReal(centerDone))
        assertEquals(1, harness.connectedCells.size)
    }

    @Test
    fun ownReactionStaysOursAcrossNeighborCells() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = true)
        harness.perCellPersonas = true
        val manager = harness.createManager(placeIdentity, publicIdentity)
        val neighbor = com.bitchat.android.geohash.Geohash
            .neighborsSamePrecision(syntheticGeohash).first().lowercase()
        val centerPersona = NostrIdentity.fromSeed("synthetic-persona-$syntheticGeohash")
        val neighborPersona = NostrIdentity.fromSeed("synthetic-persona-$neighbor")

        // Viewing the center, react to a post from the neighbor cell.
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        val neighborPost = NostrProtocol.createGeohashTextNote(
            content = "Synthetic neighbor-cell post",
            geohash = neighbor,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(neighborPost)
        manager.toggleReaction("🔥", manager.posts.value.single())
        awaitCondition { harness.sentEvents.any { it.first.kind == NostrKind.REACTION } }
        val reaction = harness.sentEvents.first { it.first.kind == NostrKind.REACTION }.first
        // Signed by the neighbor cell's persona, not the viewer's center persona.
        assertEquals(neighborPersona.publicKeyHex.lowercase(), reaction.pubkey.lowercase())

        // Switch the feed to the neighbor cell: the reaction is still ours and retracts.
        manager.openPlace(neighbor, isLiveDerived = false)
        harness.lastEventHandler?.invoke(neighborPost)
        harness.lastEventHandler?.invoke(reaction)
        awaitCondition { manager.reactionsForPost(neighborPost.id).firstOrNull()?.includesCurrentUser == true }
        manager.toggleReaction("🔥", manager.posts.value.single())
        awaitCondition { harness.sentEvents.any { it.first.kind == NostrKind.DELETION } }
        val deletion = harness.sentEvents.first { it.first.kind == NostrKind.DELETION }.first
        assertEquals(neighborPersona.publicKeyHex.lowercase(), deletion.pubkey.lowercase())
        assertEquals(1, harness.sentEvents.count { it.first.kind == NostrKind.REACTION })

        // A reaction signed earlier with another adjacent cell's persona is recognized too.
        val legacyReaction = NostrProtocol.createGeohashReactionEvent(
            emoji = "👍",
            targetEventID = neighborPost.id,
            targetAuthorPubkey = neighborPost.pubkey,
            geohash = neighbor,
            senderIdentity = centerPersona,
            createdAtSeconds = (harness.nowSec - 10).toInt()
        )
        harness.lastEventHandler?.invoke(legacyReaction)
        awaitCondition {
            manager.reactionsForPost(neighborPost.id).any { it.emoji == "👍" && it.includesCurrentUser }
        }
    }

    @Test
    fun reactionFloodKeepsDeletionsWorkingForShownReactions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val post = NostrProtocol.createGeohashTextNote(
            content = "Synthetic popular post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 60).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(post)

        // Reactor #1500 arrives before the 2,000-event cap is crossed and is still shown after.
        var midActor: NostrIdentity? = null
        var midReaction: NostrEvent? = null
        repeat(2_050) { i ->
            val actor = NostrIdentity.fromSeed("synthetic-reactor-$i")
            val reaction = NostrProtocol.createGeohashReactionEvent(
                emoji = "🔥",
                targetEventID = post.id,
                targetAuthorPubkey = post.pubkey,
                geohash = syntheticGeohash,
                senderIdentity = actor,
                createdAtSeconds = (harness.nowSec - 30).toInt()
            )
            harness.lastEventHandler?.invoke(reaction)
            if (i == 1_500) {
                midActor = actor
                midReaction = reaction
            }
        }
        val countAfterFlood = manager.totalReactionCount(post.id)
        assertTrue(countAfterFlood in 1..2_000)

        // Retracting a reaction that is still shown lowers the count.
        val deletion = NostrProtocol.createDeleteEvent(
            eventID = midReaction!!.id,
            senderIdentity = midActor!!,
            geohash = syntheticGeohash,
            createdAtSeconds = harness.nowSec.toInt()
        )
        harness.lastEventHandler?.invoke(deletion)
        assertEquals(countAfterFlood - 1, manager.totalReactionCount(post.id))
    }

    @Test
    fun rootsMissingFromTheBacklogAreFetchedById() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        // The backlog only holds a reply; its root is older than the backlog window.
        val root = NostrProtocol.createGeohashTextNote(
            content = "Synthetic older thread root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 86_400).toInt(),
            powDifficulty = 0
        )
        val reply = NostrProtocol.createGeohashTextNote(
            content = "Synthetic recent reply",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(root.id, root.id, root.pubkey),
            createdAtSeconds = (harness.nowSec - 60).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(reply)
        assertTrue(manager.posts.value.isEmpty())
        harness.lastEoseHandler?.invoke()

        val byId = harness.subscribedFilters.single { it.ids != null }
        assertEquals(listOf(root.id.lowercase()), byId.ids)
        val byIdSub = harness.subscribedIds[harness.subscribedFilters.indexOf(byId)]

        // A relay answering first with nothing (EOSE) must not end the fetch for the others.
        harness.lastEoseHandler?.invoke()
        assertFalse(byIdSub in harness.unsubscribedIds)

        harness.lastEventHandler?.invoke(root)
        assertEquals(listOf(root.id.lowercase()), manager.posts.value.map { it.id })
        assertEquals(1, manager.replyCount(root.id))
        // Every requested id arrived: the one-shot fetch is closed.
        assertTrue(byIdSub in harness.unsubscribedIds)
    }

    @Test
    fun rootsFromARelayThatAnswersLateAreStillFetched() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        // A fast relay has nothing: its EOSE finds no missing roots and fetches nothing.
        harness.lastEoseHandler?.invoke()
        assertTrue(harness.subscribedFilters.none { it.ids != null })

        // A slower relay then delivers a reply whose root is outside its backlog.
        val root = NostrProtocol.createGeohashTextNote(
            content = "Synthetic older thread root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 86_400).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(
            NostrProtocol.createGeohashTextNote(
                content = "Synthetic late reply",
                geohash = syntheticGeohash,
                senderIdentity = peerIdentity,
                replyTo = NostrProtocol.ThreadReference(root.id, root.id, root.pubkey),
                createdAtSeconds = (harness.nowSec - 60).toInt(),
                powDifficulty = 0
            )
        )
        harness.lastEoseHandler?.invoke()
        val byId = harness.subscribedFilters.single { it.ids != null }
        assertEquals(listOf(root.id.lowercase()), byId.ids)

        // Further EOSEs do not ask for the same root again.
        harness.lastEoseHandler?.invoke()
        assertEquals(1, harness.subscribedFilters.count { it.ids != null })
    }

    @Test
    fun liveReplyToAnOldRootAfterTheBacklogFetchesTheRoot() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        harness.lastEoseHandler?.invoke() // every relay finished its backlog
        assertTrue(manager.initialLoadComplete.value)

        val root = NostrProtocol.createGeohashTextNote(
            content = "Synthetic old root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 86_400).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(
            NostrProtocol.createGeohashTextNote(
                content = "Synthetic live reply",
                geohash = syntheticGeohash,
                senderIdentity = peerIdentity,
                replyTo = NostrProtocol.ThreadReference(root.id, root.id, root.pubkey),
                createdAtSeconds = harness.nowSec.toInt(),
                powDifficulty = 0
            )
        )
        // No further EOSE comes; the live sweep fetches the root after a short delay.
        assertTrue(harness.subscribedFilters.none { it.ids != null })
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(listOf(root.id.lowercase()), harness.subscribedFilters.single { it.ids != null }.ids)
    }

    @Test
    fun deletionWithoutAGeohashTagFromAnotherClientRemovesThePost() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        val post = NostrProtocol.createGeohashTextNote(
            content = "Synthetic post deleted elsewhere",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 60).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(post)
        harness.lastEoseHandler?.invoke()
        assertEquals(1, manager.posts.value.size)

        // A plain NIP-09 deletion as another client would send it: no `g` tag.
        fun deletionBy(identity: NostrIdentity) = identity.signEvent(
            NostrEvent(
                pubkey = identity.publicKeyHex,
                createdAt = harness.nowSec.toInt(),
                kind = NostrKind.DELETION,
                tags = listOf(listOf("e", post.id)),
                content = ""
            )
        )
        val deletion = deletionBy(peerIdentity)
        assertFalse(harness.feedFilters.any { it.matches(deletion) })

        advanceTimeBy(4_000)
        runCurrent()
        val watch = harness.subscribedFilters.single { it.kinds == listOf(NostrKind.DELETION) }
        assertTrue(watch.matches(deletion))

        // Someone else's deletion is still ignored; the author's removes the post.
        harness.lastEventHandler?.invoke(deletionBy(placeIdentity))
        assertEquals(1, manager.posts.value.size)
        harness.lastEventHandler?.invoke(deletion)
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun postingIdenticalTextTwiceInOneSecondShowsOnePost() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        repeat(2) {
            val done = CompletableDeferred<Boolean>()
            manager.sendPost(
                content = "Synthetic duplicate post",
                nickname = "maple",
                expiresAtSeconds = null,
                identityMode = PostingIdentityMode.PLACE_PERSONA,
                powDifficulty = 0,
                onComplete = { done.complete(it) }
            )
            assertTrue(awaitReal(done))
        }
        val sent = harness.sentEvents.filter { it.first.kind == NostrKind.TEXT_NOTE }.map { it.first.id }
        assertEquals(2, sent.size)
        assertEquals(1, sent.toSet().size) // same id, as the finding describes
        assertEquals(1, manager.posts.value.size)
    }

    @Test
    fun openingAnotherPlaceDuringTheSendStillReportsThePostAsSent() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        // The user moves on just as the event leaves.
        harness.onSend = { manager.openPlace("s0", isLiveDerived = false) }
        val done = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Synthetic parting post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { done.complete(it) }
        )

        assertTrue(awaitReal(done))
        assertEquals("s0", manager.target.value?.geohash)
        assertTrue(manager.posts.value.isEmpty())
        assertNull(manager.error.value)
    }

    @Test
    fun aPostThatFailsAfterOpeningAnotherPlaceShowsNoErrorThere() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        harness.ioOverride = Dispatchers.Default
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        awaitCondition { manager.ownPlacePubkey.value != null }
        harness.brokenIdentityCell = syntheticGeohash

        suspend fun sendAndThen(whileSending: () -> Unit) {
            val gate = java.util.concurrent.CountDownLatch(1)
            harness.identityGate = gate
            val done = CompletableDeferred<Boolean>()
            manager.sendPost(
                content = "Synthetic failing post",
                nickname = "maple",
                identityMode = PostingIdentityMode.PLACE_PERSONA,
                powDifficulty = 0,
                onComplete = { done.complete(it) }
            )
            whileSending()
            gate.countDown()
            assertFalse(awaitReal(done))
        }

        sendAndThen {}
        assertEquals(PlaceFeedError.NOT_POSTED, manager.error.value)
        sendAndThen { manager.openPlace("s0", isLiveDerived = false) }
        assertNull(manager.error.value)
    }

    @Test
    fun deletingOneOfTwoReactionEventsKeepsTheReactionShown() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val post = NostrProtocol.createGeohashTextNote(
            content = "Synthetic post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 120).toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(post)
        val reactor = NostrIdentity.fromSeed("synthetic-reactor-birch")
        // Removed and re-added: the original, the replacement, then the original's deletion.
        val original = NostrProtocol.createGeohashReactionEvent(
            emoji = "🔥", targetEventID = post.id, targetAuthorPubkey = post.pubkey,
            geohash = syntheticGeohash, senderIdentity = reactor,
            createdAtSeconds = (harness.nowSec - 90).toInt()
        )
        val replacement = NostrProtocol.createGeohashReactionEvent(
            emoji = "🔥", targetEventID = post.id, targetAuthorPubkey = post.pubkey,
            geohash = syntheticGeohash, senderIdentity = reactor,
            createdAtSeconds = (harness.nowSec - 30).toInt()
        )
        val deleteOriginal = NostrProtocol.createDeleteEvent(
            eventID = original.id, senderIdentity = reactor,
            geohash = syntheticGeohash, createdAtSeconds = (harness.nowSec - 60).toInt()
        )
        harness.lastEventHandler?.invoke(original)
        harness.lastEventHandler?.invoke(replacement)
        harness.lastEventHandler?.invoke(deleteOriginal)
        assertEquals(1, manager.totalReactionCount(post.id))

        val deleteReplacement = NostrProtocol.createDeleteEvent(
            eventID = replacement.id, senderIdentity = reactor,
            geohash = syntheticGeohash, createdAtSeconds = harness.nowSec.toInt()
        )
        harness.lastEventHandler?.invoke(deleteReplacement)
        assertEquals(0, manager.totalReactionCount(post.id))
    }

    @Test
    fun reopeningAPlaceAcceptsEventsTheRelaysReplay() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        val note = NostrProtocol.createGeohashTextNote(
            content = "Synthetic tide board update",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )

        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        harness.lastEventHandler?.invoke(note)
        harness.lastEoseHandler?.invoke()
        assertEquals(1, manager.posts.value.size)

        // Close and reopen: the relays send the same stored event again.
        manager.close()
        manager.openPlace("u4pruydr", isLiveDerived = false)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        harness.lastEventHandler?.invoke(note)
        harness.lastEoseHandler?.invoke()
        assertEquals(1, manager.posts.value.size)
        assertEquals(PlaceFeedState.READY, manager.state.value)
    }

    @Test
    fun eventsFromAClosedSubscriptionAreIgnored() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        val staleHandler = harness.lastEventHandler
        manager.openPlace("u4pruydr", isLiveDerived = false)

        val note = NostrProtocol.createGeohashTextNote(
            content = "Late event for the previous place",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )
        staleHandler?.invoke(note)
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun eoseWithDisconnectedRelaysEntersConnectingAndRetriesWhenOnline() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, relaysConnected = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        runCurrent()

        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        runCurrent()

        harness.lastEoseHandler?.invoke()
        assertEquals(PlaceFeedState.CONNECTING, manager.state.value)

        // Relay comes online (e.g. Tor finished bootstrapping) -> auto-refreshes
        val subsBefore = harness.subscribedFilters.size
        harness.relaysConnected = true
        harness.relayConnectedFlow.value = true
        runCurrent()

        assertTrue(harness.subscribedFilters.size > subsBefore)
        harness.lastEoseHandler?.invoke()
        assertEquals(PlaceFeedState.READY, manager.state.value)
    }

    @Test
    fun reAddingAReactionWithinOneSecondPublishesADistinctEvent() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        harness.lastEventHandler?.invoke(
            NostrProtocol.createGeohashTextNote(
                content = "Bench by the pond is free",
                geohash = syntheticGeohash,
                senderIdentity = peerIdentity,
                nickname = "cedar",
                createdAtSeconds = (harness.nowSec - 60).toInt(),
                powDifficulty = 0
            )
        )
        val post = manager.posts.value.single()

        // Add, remove, add again without the clock moving.
        manager.toggleReaction("🔥", post)
        awaitCondition { manager.reactionsForPost(post.id).isNotEmpty() && !manager.hasReactionInFlight() }
        manager.toggleReaction("🔥", post)
        awaitCondition { manager.reactionsForPost(post.id).isEmpty() && !manager.hasReactionInFlight() }
        manager.toggleReaction("🔥", post)
        awaitCondition { harness.sentEvents.count { it.first.kind == NostrKind.REACTION } == 2 }

        val reactions = harness.sentEvents.filter { it.first.kind == NostrKind.REACTION }.map { it.first }
        val deletedIds = harness.sentEvents.filter { it.first.kind == NostrKind.DELETION }
            .flatMap { (event, _) -> event.tags.filter { it.firstOrNull() == "e" }.map { it[1] } }
        assertEquals(listOf(reactions[0].id), deletedIds)
        assertFalse(reactions[1].id in deletedIds)
        assertEquals(1, manager.reactionsForPost(post.id).single().count)
    }

    @Test
    fun switchingTheSamePlaceFromLiveToPickedResubscribesWithoutTheLiveToken() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = true)
        val liveSub = harness.subscribedIds.first()

        // Same cell, now picked explicitly: the live-token subscriptions must be replaced.
        manager.openPlace(syntheticGeohash, isLiveDerived = false)
        assertEquals(42L, harness.subscriptionTokens[liveSub])
        assertTrue(liveSub in harness.unsubscribedIds)
        val pickedSubs = harness.subscribedIds.filter { it !in harness.unsubscribedIds }
        assertTrue(pickedSubs.isNotEmpty())
        assertTrue(pickedSubs.all { harness.subscriptionTokens[it] == null })
        assertFalse(manager.target.value!!.isLiveDerived)
    }

    @Test
    fun liveLocationGateBlocksLivePlaceWhenRevokedAndNeverSamplesBuildingPassively() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, liveTokenValid = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        // Live-derived place must refuse to subscribe when live location token is rejected
        manager.openPlace(syntheticGeohash, isLiveDerived = true)
        assertNull(manager.target.value)
        assertTrue(harness.subscribedFilters.isEmpty())

        // Passive sampling policy must never include BUILDING precision
        val channels = listOf(
            GeohashChannel(GeohashChannelLevel.BUILDING, "u4pruydq"),
            GeohashChannel(GeohashChannelLevel.BLOCK, "u4pruyd"),
            GeohashChannel(GeohashChannelLevel.NEIGHBORHOOD, "u4pruy")
        )
        val targets = GeohashNostrPrivacyPolicy.geohashesForSampling(
            availableChannels = channels,
            bookmarks = listOf("u4pruydq") // explicit bookmark is intentional
        )
        assertTrue("u4pruyd" in targets)
        assertTrue("u4pruy" in targets)
        assertTrue("u4pruydq" in targets) // only because explicitly bookmarked

        val withoutBookmarks = GeohashNostrPrivacyPolicy.geohashesForSampling(
            availableChannels = channels,
            bookmarks = emptyList()
        )
        assertFalse("u4pruydq" in withoutBookmarks)
    }

    @Test
    fun panicWipeClearsAllPostsRepliesReactionsAndTarget() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false)

        val post = NostrProtocol.createGeohashTextNote(
            content = "Sensitive local post",
            geohash = syntheticGeohash,
            senderIdentity = placeIdentity,
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        harness.lastEventHandler?.invoke(post)
        assertEquals(1, manager.posts.value.size)

        manager.resetForPanic()
        assertNull(manager.target.value)
        assertTrue(manager.posts.value.isEmpty())
        assertTrue(manager.repliesByRootId.value.isEmpty())
        assertTrue(manager.reactionsByPostId.value.isEmpty())
        assertEquals(PlaceFeedState.IDLE, manager.state.value)
        assertNull(manager.ownPlacePubkey.value)
        assertNull(manager.ownPublicPubkey.value)
        assertTrue(manager.activeGatewayGeohashes().isEmpty())
    }

    @Test
    fun offlinePostReplyReactionAndDeletionUplinkViaMeshWithLiveToken() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(
            backgroundScope,
            dispatcher,
            relaysConnected = false,
            canUplinkViaMesh = true,
            liveTokenValid = true
        )
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = true)
        assertTrue(syntheticGeohash in manager.activeGatewayGeohashes())

        // 1. Offline top-level post uplinks with live token and does NOT trigger gateway rebroadcast.
        val postDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Offline synthetic notice",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { postDone.complete(it) }
        )
        assertTrue(awaitReal(postDone))
        val rootPost = manager.posts.value.single()

        // 2. Offline reply uplinks via mesh.
        val replyDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Offline synthetic reply",
            nickname = "maple",
            replyTo = NostrProtocol.ThreadReference(rootEventID = rootPost.id, replyAuthorPubkey = rootPost.pubkey),
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { replyDone.complete(it) }
        )
        assertTrue(awaitReal(replyDone))

        // 3. Offline reaction add (kind 7) and retract (kind 5) both uplink via mesh.
        manager.toggleReaction("🔥", rootPost)
        awaitCondition { manager.reactionsForPost(rootPost.id).isNotEmpty() }
        manager.toggleReaction("🔥", rootPost)
        awaitCondition { manager.reactionsForPost(rootPost.id).isEmpty() }

        // 4. Offline post deletion (kind 5) uplinks via mesh.
        manager.deletePost(rootPost)
        awaitCondition { manager.posts.value.isEmpty() }

        assertEquals(
            listOf(
                NostrKind.TEXT_NOTE,
                NostrKind.TEXT_NOTE,
                NostrKind.REACTION,
                NostrKind.DELETION,
                NostrKind.DELETION
            ),
            harness.meshUplinks.map { it.first.kind }
        )
        assertTrue(harness.meshUplinks.all { it.second == syntheticGeohash && it.third == 42L })
        assertTrue(harness.gatewayDownlinks.isEmpty())
    }

    @Test
    fun offlineGatewayUplinkWithEmptyGeoRelayLookupNeverFallsBackToDefaultRelays() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(
            backgroundScope,
            dispatcher,
            relays = emptyList(),
            relaysConnected = false,
            canUplinkViaMesh = true
        )
        val manager = harness.createManager(placeIdentity, publicIdentity)

        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)
        assertTrue(syntheticGeohash in manager.activeGatewayGeohashes())

        // Even with PUBLIC_IDENTITY selected, empty geo-relay lookup must NOT mirror/fallback to default relays.
        val done = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Mesh-only public key post",
            nickname = "maple",
            identityMode = PostingIdentityMode.PUBLIC_IDENTITY,
            powDifficulty = 0,
            onComplete = { done.complete(it) }
        )
        assertTrue(awaitReal(done))
        assertTrue(harness.sentEvents.isEmpty())
        assertTrue(harness.defaultRelayEvents.isEmpty())
        assertEquals(1, harness.meshUplinks.size)
        assertEquals(NostrKind.TEXT_NOTE, harness.meshUplinks.single().first.kind)
        assertEquals(syntheticGeohash, harness.meshUplinks.single().second)
    }

    @Test
    fun gatewayInjectionPipelineValidatesDedupesExpiresDeletesAndNeverLoops() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        val post = NostrProtocol.createGeohashTextNote(
            content = "Arrived from gateway",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )

        // While Place Feed is closed, gateway injection is a no-op.
        assertTrue(manager.activeGatewayGeohashes().isEmpty())
        manager.injectGatewayEvent(post, syntheticGeohash)
        assertTrue(manager.posts.value.isEmpty())

        // Open Place Feed: valid post injects, duplicate is ignored, and it never re-emits to gateway.
        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)
        assertEquals(setOf(syntheticGeohash), manager.activeGatewayGeohashes())
        manager.injectGatewayEvent(post, syntheticGeohash)
        manager.injectGatewayEvent(post, syntheticGeohash)
        assertEquals(1, manager.posts.value.size)
        assertTrue(harness.gatewayDownlinks.isEmpty())

        // Tampered signature is rejected when signatureAlreadyVerified = false.
        val forged = post.copy(id = "f".repeat(64), content = "Forged gateway post")
        manager.injectGatewayEvent(forged, syntheticGeohash, signatureAlreadyVerified = false)
        assertEquals(1, manager.posts.value.size)

        // Unsubscribed geohash is ignored.
        val otherCellPost = NostrProtocol.createGeohashTextNote(
            content = "Wrong cell",
            geohash = "ezs42e",
            senderIdentity = peerIdentity,
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        manager.injectGatewayEvent(otherCellPost, "ezs42e")
        assertEquals(1, manager.posts.value.size)

        // Gateway reaction and author-verified gateway deletion flow through the same pipeline.
        val reaction = NostrProtocol.createGeohashReactionEvent(
            emoji = "🔥",
            targetEventID = post.id,
            targetAuthorPubkey = post.pubkey,
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = harness.nowSec.toInt()
        )
        manager.injectGatewayEvent(reaction, syntheticGeohash)
        assertEquals(1, manager.reactionsForPost(post.id).single().count)

        val spoofedDelete = NostrProtocol.createDeleteEvent(
            eventID = post.id,
            senderIdentity = placeIdentity, // Different author
            geohash = syntheticGeohash,
            createdAtSeconds = harness.nowSec.toInt()
        )
        manager.injectGatewayEvent(spoofedDelete, syntheticGeohash)
        assertEquals(1, manager.posts.value.size)

        val validDelete = NostrProtocol.createDeleteEvent(
            eventID = post.id,
            senderIdentity = peerIdentity,
            geohash = syntheticGeohash,
            createdAtSeconds = harness.nowSec.toInt()
        )
        manager.injectGatewayEvent(validDelete, syntheticGeohash)
        assertTrue(manager.posts.value.isEmpty())
        assertTrue(harness.gatewayDownlinks.isEmpty())

        // Closing Place Feed clears activeGatewayGeohashes and stops injection.
        manager.close()
        assertTrue(manager.activeGatewayGeohashes().isEmpty())
    }

    @Test
    fun failedMeshOnlyUplinkDoesNotInsertOptimisticPostOrMutateReactionsAndDeletions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(
            backgroundScope,
            dispatcher,
            relays = emptyList(),
            relaysConnected = false,
            canUplinkViaMesh = true,
            meshUplinkSucceeds = false
        )
        val manager = harness.createManager(placeIdentity, publicIdentity)
        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)

        // 1. Failed mesh-only post fails cleanly with no phantom local echo.
        val failedPostDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Should fail cleanly when mesh handoff fails",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { failedPostDone.complete(it) }
        )
        assertFalse(awaitReal(failedPostDone))
        assertTrue(manager.posts.value.isEmpty())
        assertEquals(PlaceFeedError.NOT_POSTED, manager.error.value)

        // 2. Seed a post via successful mesh handoff, then fail reaction add/retract and post delete.
        harness.meshUplinkSucceeds = true
        val okPostDone = CompletableDeferred<Boolean>()
        manager.sendPost(
            content = "Seeded via gateway",
            nickname = "maple",
            identityMode = PostingIdentityMode.PLACE_PERSONA,
            powDifficulty = 0,
            onComplete = { okPostDone.complete(it) }
        )
        assertTrue(awaitReal(okPostDone))
        val seededPost = manager.posts.value.single()

        // Metadata-only locationName refresh while relays remain empty preserves received/seeded posts.
        manager.openPlace(syntheticGeohash, locationName = "Synthetic Harbor", isLiveDerived = false, isTeleported = true)
        assertEquals(1, manager.posts.value.size)
        assertEquals("Synthetic Harbor", manager.target.value?.locationName)

        // Failed reaction add does not apply locally.
        harness.meshUplinkSucceeds = false
        manager.toggleReaction("🔥", seededPost)
        awaitCondition { manager.error.value == PlaceFeedError.REACTION_FAILED }
        assertTrue(manager.reactionsForPost(seededPost.id).isEmpty())

        // Succeed adding reaction, then fail retracting it -> reaction remains shown.
        harness.meshUplinkSucceeds = true
        manager.toggleReaction("🔥", seededPost)
        awaitCondition { manager.reactionsForPost(seededPost.id).isNotEmpty() }
        harness.meshUplinkSucceeds = false
        manager.toggleReaction("🔥", seededPost)
        awaitCondition { !manager.hasReactionInFlight() }
        assertEquals(1, manager.reactionsForPost(seededPost.id).single().count)

        // Failed post deletion keeps the post locally.
        manager.deletePost(seededPost)
        awaitCondition { manager.error.value == PlaceFeedError.NOT_DELETED }
        assertEquals(1, manager.posts.value.size)
    }

    @Test
    fun relayEventsForwardToGatewayForLiveAndFreshBackfillAndSkipStaleBackfill() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        // Pre-sign test fixtures before opening so runTest's virtual clock does not advance
        // the initial-load fallback timer while Dispatchers.Default signs events.
        val staleBackfill = NostrProtocol.createGeohashTextNote(
            content = "Old historical post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 2 * 3600).toInt(),
            powDifficulty = 0
        )
        val freshBackfill = NostrProtocol.createGeohashTextNote(
            content = "Recent post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 120).toInt(),
            powDifficulty = 0
        )
        val slowRelayBackfill = NostrProtocol.createGeohashTextNote(
            content = "Late slow-relay historical post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 3 * 3600).toInt(),
            powDifficulty = 0
        )
        val liveMissingRoot = NostrProtocol.createGeohashTextNote(
            content = "Six-hour-old thread root fetched for live reply",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 6 * 3600).toInt(),
            powDifficulty = 0
        )
        val liveReply = NostrProtocol.createGeohashTextNote(
            content = "Live reply to older root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(rootEventID = liveMissingRoot.id, replyAuthorPubkey = liveMissingRoot.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        val afterRevoke = NostrProtocol.createGeohashTextNote(
            content = "After revocation",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )

        manager.openPlace(syntheticGeohash, isLiveDerived = true)
        assertFalse(manager.initialLoadComplete.value)
        val feedHandler = harness.lastEventHandler!!

        // Pre-EOSE backfill: stale (2 hours old) is NOT forwarded, fresh (2 min old) IS forwarded.
        feedHandler.invoke(staleBackfill)
        feedHandler.invoke(freshBackfill)
        assertEquals(listOf(freshBackfill.id), harness.gatewayDownlinks.map { it.first.id })
        assertEquals(42L, harness.gatewayDownlinks.single().third)

        // After first relay's EOSE: a slow second relay's 3-hour-old backfill is STILL skipped!
        harness.lastEoseHandler?.invoke()
        assertTrue(manager.initialLoadComplete.value)
        feedHandler.invoke(slowRelayBackfill)
        assertEquals(listOf(freshBackfill.id), harness.gatewayDownlinks.map { it.first.id })

        // A live reply IS forwarded, and its live missing-target sweep fetches the 6h-old root and forwards it too.
        feedHandler.invoke(liveReply)
        assertEquals(listOf(freshBackfill.id, liveReply.id), harness.gatewayDownlinks.map { it.first.id })

        advanceTimeBy(2_500L)
        runCurrent()
        // lastEventHandler now points to the live missing-target by-id subscription.
        harness.lastEventHandler?.invoke(liveMissingRoot)
        assertEquals(
            listOf(freshBackfill.id, liveReply.id, liveMissingRoot.id),
            harness.gatewayDownlinks.map { it.first.id }
        )

        // Live-location revocation immediately empties activeGatewayGeohashes and blocks gateway injection.
        harness.liveTokenValid = false
        assertTrue(manager.activeGatewayGeohashes().isEmpty())
        manager.injectGatewayEvent(afterRevoke, syntheticGeohash)
        assertNull(manager.target.value)
        assertTrue(manager.posts.value.isEmpty())
    }

    @Test
    fun liveReplyOrReactionForwardsCachedBackfillRootOnceWithinAgeAndExpiryBounds() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)

        val cachedRoot2h = NostrProtocol.createGeohashTextNote(
            content = "Two-hour-old backfill root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 2 * 3600).toInt(),
            powDifficulty = 0
        )
        val cachedRoot30h = NostrProtocol.createGeohashTextNote(
            content = "Too-old backfill root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = (harness.nowSec - 30 * 3600).toInt(),
            powDifficulty = 0
        )
        val expiringRoot = NostrProtocol.createGeohashTextNote(
            content = "Expiring backfill root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            expiresAtSeconds = harness.nowSec + 60L,
            createdAtSeconds = (harness.nowSec - 2 * 3600).toInt(),
            powDifficulty = 0
        )
        val reply1 = NostrProtocol.createGeohashTextNote(
            content = "First live reply",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(rootEventID = cachedRoot2h.id, replyAuthorPubkey = cachedRoot2h.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        val reply2 = NostrProtocol.createGeohashTextNote(
            content = "Second live reply",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(rootEventID = cachedRoot2h.id, replyAuthorPubkey = cachedRoot2h.pubkey),
            createdAtSeconds = (harness.nowSec + 1).toInt(),
            powDifficulty = 0
        )
        val replyToTooOld = NostrProtocol.createGeohashTextNote(
            content = "Live reply to 30h root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(rootEventID = cachedRoot30h.id, replyAuthorPubkey = cachedRoot30h.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )

        manager.openPlace(syntheticGeohash, isLiveDerived = false, isTeleported = true)
        val feedHandler = harness.lastEventHandler!!

        // Backfill loads all three older roots without forwarding any of them.
        feedHandler.invoke(cachedRoot2h)
        feedHandler.invoke(cachedRoot30h)
        feedHandler.invoke(expiringRoot)
        assertTrue(harness.gatewayDownlinks.isEmpty())

        // First live reply forwards cachedRoot2h BEFORE reply1; second live reply does NOT re-forward cachedRoot2h.
        feedHandler.invoke(reply1)
        feedHandler.invoke(reply2)
        assertEquals(
            listOf(cachedRoot2h.id, reply1.id, reply2.id),
            harness.gatewayDownlinks.map { it.first.id }
        )

        // Reply to a 30h-old cached root (>24h gateway bound) forwards only the reply, not the stale root.
        feedHandler.invoke(replyToTooOld)
        assertEquals(
            listOf(cachedRoot2h.id, reply1.id, reply2.id, replyToTooOld.id),
            harness.gatewayDownlinks.map { it.first.id }
        )

        // Advance clock past expiringRoot's NIP-40 expiration (before prune timer): live reply must not forward expired root.
        harness.nowSec += 120L
        val replyToExpired = NostrProtocol.createGeohashTextNote(
            content = "Reply to now-expired root",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            replyTo = NostrProtocol.ThreadReference(rootEventID = expiringRoot.id, replyAuthorPubkey = expiringRoot.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        feedHandler.invoke(replyToExpired)
        assertFalse(harness.gatewayDownlinks.any { it.first.id == expiringRoot.id })
        assertEquals(replyToExpired.id, harness.gatewayDownlinks.last().first.id)
    }

    @Test
    fun `own post engagement notifies only for live non-blocked post-EOSE replies and reactions`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val harness = Harness(backgroundScope, dispatcher, includeNeighbors = false)
        val manager = harness.createManager(placeIdentity, publicIdentity)
        val blockedPeer = NostrIdentity.fromSeed("synthetic-blocked-peer")

        val ownPost = NostrProtocol.createGeohashTextNote(
            content = "Coffee meetup at noon",
            geohash = syntheticGeohash,
            senderIdentity = placeIdentity,
            nickname = "maple",
            createdAtSeconds = (harness.nowSec - 120).toInt(),
            powDifficulty = 0
        )
        val peerPost = NostrProtocol.createGeohashTextNote(
            content = "Someone else's post",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            createdAtSeconds = (harness.nowSec - 90).toInt(),
            powDifficulty = 0
        )
        val backfillReply = NostrProtocol.createGeohashTextNote(
            content = "Backfill reply before EOSE",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            replyTo = NostrProtocol.ThreadReference(rootEventID = ownPost.id, replyAuthorPubkey = ownPost.pubkey),
            createdAtSeconds = (harness.nowSec - 30).toInt(),
            powDifficulty = 0
        )

        manager.openPlace(syntheticGeohash, locationName = "North Harbor", isLiveDerived = false, isTeleported = true)
        val handler = harness.lastEventHandler!!

        // Pre-EOSE backfill must never notify.
        handler.invoke(ownPost)
        handler.invoke(peerPost)
        handler.invoke(backfillReply)
        assertTrue(harness.ownPostEngagements.isEmpty())

        // Signal initial load complete (EOSE).
        harness.lastEoseHandler!!.invoke()

        // Self-reply, reply to another user's post, and blocked peer reply must not notify.
        harness.blockedPubkeys += blockedPeer.publicKeyHex.lowercase()
        val selfReply = NostrProtocol.createGeohashTextNote(
            content = "My own follow-up",
            geohash = syntheticGeohash,
            senderIdentity = placeIdentity,
            nickname = "maple",
            replyTo = NostrProtocol.ThreadReference(rootEventID = ownPost.id, replyAuthorPubkey = ownPost.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        val replyToPeer = NostrProtocol.createGeohashTextNote(
            content = "Reply to cedar",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            replyTo = NostrProtocol.ThreadReference(rootEventID = peerPost.id, replyAuthorPubkey = peerPost.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        val blockedReply = NostrProtocol.createGeohashTextNote(
            content = "Blocked spam",
            geohash = syntheticGeohash,
            senderIdentity = blockedPeer,
            nickname = "spammer",
            replyTo = NostrProtocol.ThreadReference(rootEventID = ownPost.id, replyAuthorPubkey = ownPost.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        handler.invoke(selfReply)
        handler.invoke(replyToPeer)
        handler.invoke(blockedReply)
        assertTrue(harness.ownPostEngagements.isEmpty())

        // Live reply and reaction from another user to our post notify cleanly.
        val liveReply = NostrProtocol.createGeohashTextNote(
            content = "Count me in",
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            nickname = "cedar",
            replyTo = NostrProtocol.ThreadReference(rootEventID = ownPost.id, replyAuthorPubkey = ownPost.pubkey),
            createdAtSeconds = harness.nowSec.toInt(),
            powDifficulty = 0
        )
        val liveReaction = NostrProtocol.createGeohashReactionEvent(
            emoji = "+",
            targetEventID = ownPost.id,
            targetAuthorPubkey = ownPost.pubkey,
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = harness.nowSec.toInt()
        )
        val duplicateReaction = NostrProtocol.createGeohashReactionEvent(
            emoji = "+",
            targetEventID = ownPost.id,
            targetAuthorPubkey = ownPost.pubkey,
            geohash = syntheticGeohash,
            senderIdentity = peerIdentity,
            createdAtSeconds = harness.nowSec.toInt() + 1
        )
        handler.invoke(liveReply)
        handler.invoke(liveReaction)
        handler.invoke(duplicateReaction)

        assertEquals(2, harness.ownPostEngagements.size)
        assertEquals(
            PlaceFeedEngagementEvent(
                placeLabel = "North Harbor",
                senderNickname = "cedar",
                body = "Count me in",
                isReaction = false
            ),
            harness.ownPostEngagements[0]
        )
        assertEquals(
            PlaceFeedEngagementEvent(
                placeLabel = "North Harbor",
                senderNickname = "cedar",
                body = "Coffee meetup at noon",
                isReaction = true,
                reactionText = "❤️"
            ),
            harness.ownPostEngagements[1]
        )
    }
}
