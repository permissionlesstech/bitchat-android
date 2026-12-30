package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.google.gson.GsonBuilder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceFeedProtocolTest {

    // Synthetic geohash from the geohash specification (North Sea — never a real user location).
    private val syntheticGeohash = "u4pruydq"
    private val sampleIdA = "a".repeat(64)
    private val sampleIdB = "b".repeat(64)
    private val sampleIdC = "c".repeat(64)
    private val sampleHash = "0123456789abcdef".repeat(4)

    @Test
    fun geohashFeedFilterEncodesKindsAndMultipleCells() {
        val filter = NostrFilter.geohashFeed(listOf("U4PRUYDQ", "u4pruydr", "u4pruydq"), limit = 200)
        assertEquals(listOf(NostrKind.TEXT_NOTE, NostrKind.REACTION, NostrKind.DELETION), filter.kinds)
        assertEquals(listOf("u4pruydq", "u4pruydr"), filter.getGeohashes())

        val gson = GsonBuilder()
            .registerTypeAdapter(NostrFilter::class.java, NostrFilter.FilterSerializer())
            .create()
        val json = gson.toJson(filter)
        assertTrue(json.contains("\"kinds\":[1,7,5]"))
        assertTrue(json.contains("\"#g\":[\"u4pruydq\",\"u4pruydr\"]"))
    }

    @Test
    fun createGeohashTextNoteIncludesNip10Nip40TeleportAndImetaTags() = runTest {
        val identity = NostrIdentity.fromSeed("synthetic-place-feed-author-maple")
        val attachment = NostrProtocol.MediaAttachment(
            url = "https://blossom.example.com/$sampleHash.jpg",
            mimeType = "image/jpeg",
            sha256Hex = sampleHash,
            sizeBytes = 12345,
            dimensions = "800x600"
        )
        val event = NostrProtocol.createGeohashTextNote(
            content = "Synthetic place post",
            geohash = syntheticGeohash,
            senderIdentity = identity,
            nickname = "maple",
            expiresAtSeconds = 1_800_000_000L,
            teleported = true,
            replyTo = NostrProtocol.ThreadReference(
                rootEventID = sampleIdA,
                replyEventID = sampleIdB,
                replyAuthorPubkey = sampleIdC
            ),
            attachments = listOf(attachment),
            createdAtSeconds = 1_799_990_000,
            powDifficulty = 0
        )

        assertEquals(NostrKind.TEXT_NOTE, event.kind)
        assertTrue(event.isValidSignature())
        assertTrue(event.tags.contains(listOf("g", syntheticGeohash)))
        assertTrue(event.tags.contains(listOf("n", "maple")))
        assertTrue(event.tags.contains(listOf("expiration", "1800000000")))
        assertTrue(event.tags.contains(listOf("t", "teleport")))
        assertTrue(event.tags.contains(listOf("e", sampleIdA, "", "root")))
        assertTrue(event.tags.contains(listOf("e", sampleIdB, "", "reply")))
        assertTrue(event.tags.contains(listOf("p", sampleIdC)))

        val parsedThread = NostrProtocol.parseThreadReference(event.tags)
        assertEquals(sampleIdA, parsedThread?.rootEventID)
        assertEquals(sampleIdB, parsedThread?.replyEventID)
        assertEquals(sampleIdC, parsedThread?.replyAuthorPubkey)

        val parsedAttachments = NostrProtocol.parseMediaAttachments(event.tags)
        assertEquals(1, parsedAttachments.size)
        assertEquals(attachment.sha256Hex, parsedAttachments[0].sha256Hex)
        assertEquals(attachment.dimensions, parsedAttachments[0].dimensions)
    }

    @Test
    fun parseThreadReferenceIgnoresMentionsAndFallsBackToPositional() {
        val markedWithMention = listOf(
            listOf("e", sampleIdC, "", "mention"),
            listOf("e", sampleIdA, "", "root"),
            listOf("e", sampleIdB, "", "reply")
        )
        val ref1 = NostrProtocol.parseThreadReference(markedWithMention)
        assertEquals(sampleIdA, ref1?.rootEventID)
        assertEquals(sampleIdB, ref1?.replyEventID)

        val positional = listOf(
            listOf("e", sampleIdA),
            listOf("e", sampleIdB)
        )
        val ref2 = NostrProtocol.parseThreadReference(positional)
        assertEquals(sampleIdA, ref2?.rootEventID)
        assertEquals(sampleIdB, ref2?.replyEventID)

        val mentionOnly = listOf(listOf("e", sampleIdC, "", "mention"))
        assertNull(NostrProtocol.parseThreadReference(mentionOnly))
    }

    @Test
    fun normalizeReactionContentMatchesIosRules() {
        assertEquals("❤️", NostrProtocol.normalizeReactionContent(""))
        assertEquals("❤️", NostrProtocol.normalizeReactionContent("+"))
        assertNull(NostrProtocol.normalizeReactionContent("-"))
        assertEquals("🔥", NostrProtocol.normalizeReactionContent("🔥"))
        assertEquals("👍", NostrProtocol.normalizeReactionContent(" 👍 "))
        assertNull(NostrProtocol.normalizeReactionContent("hello"))
        assertNull(NostrProtocol.normalizeReactionContent("🔥🔥"))
        assertNull(NostrProtocol.normalizeReactionContent("a"))
    }

    @Test
    fun createAndParseGeohashReactionAndDeletionEvents() = runTest {
        val identity = NostrIdentity.fromSeed("synthetic-place-feed-reactor-cedar")
        val reaction = NostrProtocol.createGeohashReactionEvent(
            emoji = "🔥",
            targetEventID = sampleIdA,
            targetAuthorPubkey = sampleIdB,
            geohash = syntheticGeohash,
            senderIdentity = identity,
            createdAtSeconds = 1_799_990_000
        )
        assertEquals(NostrKind.REACTION, reaction.kind)
        assertTrue(reaction.isValidSignature())
        val parsed = NostrProtocol.parseReactionTarget(reaction)
        assertNotNull(parsed)
        assertEquals(sampleIdA, parsed?.targetEventID)
        assertEquals("🔥", parsed?.emoji)

        val deletion = NostrProtocol.createDeleteEvent(
            eventID = reaction.id,
            senderIdentity = identity,
            geohash = syntheticGeohash,
            createdAtSeconds = 1_799_990_010
        )
        assertEquals(NostrKind.DELETION, deletion.kind)
        assertTrue(deletion.isValidSignature())
        assertTrue(deletion.tags.contains(listOf("e", reaction.id)))
        assertTrue(deletion.tags.contains(listOf("g", syntheticGeohash)))
    }

    @Test
    fun validatedPoWDifficultyChecksCommittedTargetAndLeadingZeroBits() {
        // Leading "00" = 8 zero bits
        val eightBitId = "00ff" + "a".repeat(60)
        assertEquals(8, NostrProtocol.validatedPoWDifficulty(eightBitId, listOf(listOf("nonce", "42", "8"))))
        assertEquals(0, NostrProtocol.validatedPoWDifficulty(eightBitId, listOf(listOf("nonce", "42", "12"))))
        assertEquals(0, NostrProtocol.validatedPoWDifficulty(eightBitId, emptyList()))
        assertEquals(0, NostrProtocol.validatedPoWDifficulty("not-hex", listOf(listOf("nonce", "42", "8"))))
    }

    @Test
    fun parseMediaAttachmentsRejectsUnsafeUrlsAndNonImages() {
        val validTag = listOf(
            "imeta",
            "url https://cdn.example.com/photo.jpg",
            "m image/jpeg",
            "x $sampleHash"
        )
        val httpTag = listOf(
            "imeta",
            "url http://cdn.example.com/photo.jpg",
            "m image/jpeg",
            "x ${"1".repeat(64)}"
        )
        val localhostTag = listOf(
            "imeta",
            "url https://127.0.0.1/secret.jpg",
            "m image/jpeg",
            "x ${"2".repeat(64)}"
        )
        val nonImageTag = listOf(
            "imeta",
            "url https://cdn.example.com/file.pdf",
            "m application/pdf",
            "x ${"3".repeat(64)}"
        )
        val duplicateHashTag = listOf(
            "imeta",
            "url https://cdn.example.com/other.jpg",
            "m image/png",
            "x $sampleHash"
        )

        val parsed = NostrProtocol.parseMediaAttachments(
            listOf(validTag, httpTag, localhostTag, nonImageTag, duplicateHashTag)
        )
        assertEquals(1, parsed.size)
        assertEquals("https://cdn.example.com/photo.jpg", parsed[0].url)
    }

    @Test
    fun parseMediaAttachmentsFailsClosedOnMissingOrOverlongMime() {
        val missingMime = listOf(
            "imeta",
            "url https://cdn.example.com/blob",
            "x ${"4".repeat(64)}"
        )
        val overlongNonImageMime = listOf(
            "imeta",
            "url https://cdn.example.com/doc",
            "m application/" + "x".repeat(60),
            "x ${"5".repeat(64)}"
        )
        val overlongThenImageMime = listOf(
            "imeta",
            "url https://cdn.example.com/doc2",
            "m image/" + "x".repeat(60),
            "x ${"6".repeat(64)}"
        )

        val parsed = NostrProtocol.parseMediaAttachments(
            listOf(missingMime, overlongNonImageMime, overlongThenImageMime)
        )
        assertTrue(parsed.isEmpty())
    }

    @Test
    fun reactionTargetIsTheLastValidEventReference() {
        fun reaction(vararg eTags: String) = NostrEvent(
            pubkey = "c".repeat(64),
            createdAt = 1_799_990_000,
            kind = NostrKind.REACTION,
            tags = listOf(listOf("g", syntheticGeohash)) + eTags.map { listOf("e", it) },
            content = "🔥"
        )
        // NIP-25: root first, reacted-to reply last.
        assertEquals(sampleIdB, NostrProtocol.parseReactionTarget(reaction(sampleIdA, sampleIdB))?.targetEventID)
        // A malformed last reference falls back to the last valid one.
        assertEquals(sampleIdA, NostrProtocol.parseReactionTarget(reaction(sampleIdA, "not-hex"))?.targetEventID)
        assertEquals(sampleIdA, NostrProtocol.parseReactionTarget(reaction(sampleIdA))?.targetEventID)
        assertNull(NostrProtocol.parseReactionTarget(reaction()))
    }

    @Test
    fun parseMediaAttachmentsDropsUnsafeDimensions() {
        fun tag(dim: String, hash: Char) = listOf(
            "imeta",
            "url https://cdn.example.com/$hash.jpg",
            "m image/jpeg",
            "x ${hash.toString().repeat(64)}",
            "dim $dim"
        )
        val parsed = NostrProtocol.parseMediaAttachments(
            listOf(tag("1e99x1e99", '7'), tag("0x480", '8'), tag("-5x5", '9'), tag("640x480", 'a'))
        )
        // Attachments are kept; only the unsafe dimension strings are dropped.
        assertEquals(listOf(null, null, null, "640x480"), parsed.map { it.dimensions })
    }

    @Test
    fun normalizePubkeyHexAcceptsHexAndNpub() {
        val identity = NostrIdentity.fromSeed("synthetic-npub-test")
        assertEquals(identity.publicKeyHex.lowercase(), NostrProtocol.normalizePubkeyHex(identity.publicKeyHex.uppercase()))
        assertEquals(identity.publicKeyHex.lowercase(), NostrProtocol.normalizePubkeyHex(identity.npub))
        assertNull(NostrProtocol.normalizePubkeyHex("invalid"))
    }

    @Test
    fun parseExpirationRejectsInvalidValues() {
        assertEquals(1_800_000_000L, NostrProtocol.parseExpirationEpochSeconds("1800000000"))
        assertNull(NostrProtocol.parseExpirationEpochSeconds("0"))
        assertNull(NostrProtocol.parseExpirationEpochSeconds("-5"))
        assertNull(NostrProtocol.parseExpirationEpochSeconds("NaN"))
        assertNull(NostrProtocol.parseExpirationEpochSeconds("Infinity"))
    }
}
