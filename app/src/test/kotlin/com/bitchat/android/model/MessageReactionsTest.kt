package com.bitchat.android.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class MessageReactionsTest {

    private val me = "00000000000000aa"
    private val alice = "00000000000000bb"
    private val bob = "00000000000000cc"

    // --- Wire format, shared with iOS MessageInteractionCodec

    @Test
    fun `public mesh message ID matches the iOS derivation`() {
        // First 32 hex characters of SHA-256("<lowercase sender>|<ms>|<trimmed content>").
        assertEquals(
            "d54baeb4f096d49aaf6e922b0ae26673",
            MeshMessageIdentity.stableID("0123456789ABCDEF", 1_700_000_000_000L, "  hello mesh \n")
        )
    }

    @Test
    fun `message IDs trim exactly the whitespace Swift trims`() {
        val id = { content: String -> MeshMessageIdentity.stableID("0123456789abcdef", 1L, content) }

        // No-break and ideographic spaces and Unicode line breaks are trimmed, as on iOS.
        assertEquals(id("hi"), id("\u00A0\u3000hi\u2028\u0085"))
        // Information separators are not whitespace to Swift, though Kotlin's trim() strips them.
        assertNotEquals(id("hi"), id("\u001Chi"))
    }

    @Test
    fun `a reaction names the first eight characters of its target`() {
        assertEquals(
            "[react:d54baeb4:👍]",
            MessageReactionCodec.encode("👍", "d54baeb4f096d49aaf6e922b0ae26673")
        )
    }

    @Test
    fun `parses what iOS sends`() {
        assertEquals(ParsedReaction("7831339C", "🔥"), MessageReactionCodec.parse("[react:7831339C:🔥]"))
        assertEquals(ParsedReaction("grp-dela", "❤️"), MessageReactionCodec.parse(" [react:grp-dela:❤️] "))
        assertEquals(ParsedReaction("abcd1234", "👍🏽"), MessageReactionCodec.parse("[react:abcd1234:👍🏽]"))
    }

    @Test
    fun `accepts exactly what iOS accepts`() {
        // Split at the first colon, and no limits on the characters themselves.
        assertEquals(ParsedReaction("a", "b:c"), MessageReactionCodec.parse("[react:a:b:c]"))
        assertEquals(ParsedReaction("abcd1234", "@me"), MessageReactionCodec.parse("[react:abcd1234:@me]"))
        assertEquals(ParsedReaction("abcd1234", "a b"), MessageReactionCodec.parse("[react:abcd1234:a b]"))
        assertEquals(
            ParsedReaction("abcd1234", "👍"),
            MessageReactionCodec.parse("\u00A0[react:abcd1234:👍]\u3000\n")
        )
        // Lengths are counted in characters as people see them, not in UTF-16 units.
        val family = "👨‍👩‍👧‍👦"
        assertEquals(ParsedReaction("abcd1234", family.repeat(4)), MessageReactionCodec.parse("[react:abcd1234:${family.repeat(4)}]"))
        assertEquals(ParsedReaction("é".repeat(16), "👍"), MessageReactionCodec.parse("[react:${"é".repeat(16)}:👍]"))
        assertNull(MessageReactionCodec.parse("[react:${"é".repeat(17)}:👍]"))
        assertNull(MessageReactionCodec.parse("\u001C[react:abcd1234:👍]"))
    }

    @Test
    fun `anything else stays a visible message`() {
        listOf(
            "[react:7831339C:👍] buy widgets now",
            "[react::👍]",
            "[react:0123456789abcdef0:👍]",
            "[react:abcd1234:]",
            "[react:abcd1234:12345]",
            "[react:abcd1234:@alice]",
            "[react:abcd1234:👍",
            "react:abcd1234:👍]",
            "hello",
        ).forEach { assertNull(it, MessageReactionCodec.parse(it)) }
    }

    @Test
    fun `app notices and media are never reactions`() {
        assertFalse(MessageReactionCodec.isReaction(BitchatMessage.appNotice("[react:abcd1234:👍]")))
        assertFalse(
            MessageReactionCodec.isReaction(
                message("[react:abcd1234:👍]").copy(type = BitchatMessageType.File)
            )
        )
    }

    // --- Which ID a message is known by

    @Test
    fun `media and own unpublished location messages cannot be reacted to`() {
        assertNull(ReactionTargets.targetID(message("/tmp/a.jpg").copy(type = BitchatMessageType.Image)))
        assertNull(ReactionTargets.targetID(message("hi", senderPeerID = "geohash:u4pruyd")))
        assertEquals(
            "event-id",
            ReactionTargets.targetID(
                message("hi", senderPeerID = "geohash:u4pruyd").copy(wireMessageID = "event-id")
            )
        )
    }

    @Test
    fun `private media can be reacted to only by an ID the other end shares`() {
        val photo = message("/files/a.jpg", id = "0F8C2C4E-local").copy(
            type = BitchatMessageType.Image,
            isPrivate = true
        )
        // Raw private media: the ID was made up on this device.
        assertNull(ReactionTargets.targetID(photo))
        // Over the internet: the private message ID, kept after the file was downloaded.
        assertEquals(
            "0F8C2C4E-local",
            ReactionTargets.targetID(photo.copy(wireMessageID = "0F8C2C4E-local"))
        )
    }

    @Test
    fun `private and location messages keep their own IDs`() {
        assertEquals("dm-1", ReactionTargets.targetID(message("hi", id = "dm-1").copy(isPrivate = true)))
        assertEquals("ev", ReactionTargets.targetID(message("hi", id = "ev", senderPeerID = "nostr:abcd")))
    }

    // --- Counting

    @Test
    fun `reactions are counted per person and taken back by sending them again`() {
        val target = message("hello", senderPeerID = alice, time = 10)
        val key = ReactionTargets.targetID(target)!!
        val summary = summarize(
            target,
            reaction("👍", key, bob, "r1"),
            reaction("👍", key.uppercase(), alice, "r2"),
            reaction("❤️", key, me, "r3"),
            reaction("👍", key, bob, "r4"),
            reaction("👍", key, bob, "r5"),
            reaction("🔥", key, alice, "r6"),
            reaction("🔥", key, alice, "r7"),
        )

        assertEquals(
            listOf(MessageReaction("👍", 2, false), MessageReaction("❤️", 1, true)),
            summary.byMessageID.getValue(target.id)
        )
        assertEquals(setOf("r1", "r2", "r3", "r4", "r5", "r6", "r7"), summary.controlMessageIDs)
    }

    @Test
    fun `a reaction to a message nobody here has is hidden, not shown as text`() {
        val summary = summarize(message("hello", senderPeerID = alice), reaction("👍", "ffffffff", bob, "r"))

        assertTrue(summary.byMessageID.isEmpty())
        assertEquals(setOf("r"), summary.controlMessageIDs)
    }

    @Test
    fun `an own location message is found once it has been published`() {
        val echo = message("hi", senderPeerID = "geohash:u4pruyd", id = "temp_1")
            .copy(wireMessageID = "abcdef0123456789")
        val summary = summarize(echo, reaction("👍", "abcdef01", "nostr:1234", "r", nostrKey = "pk1"))

        assertEquals(listOf(MessageReaction("👍", 1, false)), summary.byMessageID["temp_1"])
    }

    @Test
    fun `the other person in a private chat is one person whatever their transport`() {
        val target = message("hi", id = "dm-1", senderPeerID = me).copy(isPrivate = true)
        val summary = summarize(
            target,
            reaction("👍", "dm-1", alice, "r1").copy(isPrivate = true),
            reaction("👍", "dm-1", "nostr_abcd", "r2").copy(isPrivate = true),
        )

        assertNull(summary.byMessageID["dm-1"])
    }

    @Test
    fun `in a group each member's reaction counts on its own`() {
        val target = message("hi", id = "grp-1", senderPeerID = me).copy(isPrivate = true)
        val messages = listOf(
            target,
            reaction("👍", "grp-1", alice, "r1").copy(isPrivate = true),
            reaction("👍", "grp-1", bob, "r2").copy(isPrivate = true),
            // Someone else using this user's nickname is not this user.
            reaction("👍", "grp-1", "00000000000000dd", "r3")
                .copy(isPrivate = true, sender = "me"),
        )

        val summary = ReactionAggregator().summarize(messages, isOwn, isGroup = true)

        assertEquals(listOf(MessageReaction("👍", 3, false)), summary.byMessageID["grp-1"])
        val upToBob = messages.take(3)
        assertFalse(ReactionHistory.isRemoval(messages[2], upToBob, isOwn, isGroup = true))
        // Outside a group, Bob's reaction would take back Alice's.
        assertTrue(ReactionHistory.isRemoval(messages[2], upToBob, isOwn))
    }

    @Test
    fun `the conversation list previews the newest reaction that still stands`() {
        val hello = message("hello", senderPeerID = alice, id = "m1")
        val added = reaction("👍", "aaaaaaaa", alice, "r1")
        val removed = reaction("👍", "aaaaaaaa", alice, "r2")

        assertEquals(hello, ReactionHistory.latestForPreview(listOf(hello, added, removed), isOwn))
        assertEquals(added, ReactionHistory.latestForPreview(listOf(hello, added), isOwn))
        assertTrue(ReactionHistory.isRemoval(removed, listOf(hello, added, removed), isOwn))
        assertFalse(ReactionHistory.isRemoval(added, listOf(hello, added), isOwn))
    }

    @Test
    fun `a private reaction taken back over another transport is still a removal`() {
        val added = reaction("👍", "dm-1", alice, "r1").copy(isPrivate = true)
        val removedOverNostr = reaction("👍", "dm-1", "nostr_abcd", "r2").copy(isPrivate = true)
        val mine = reaction("👍", "dm-1", me, "r3").copy(isPrivate = true)

        assertTrue(ReactionHistory.isRemoval(removedOverNostr, listOf(added, removedOverNostr), isOwn))
        // This user's own reaction is someone else's, and does not take theirs back.
        assertFalse(ReactionHistory.isRemoval(mine, listOf(added, mine), isOwn))
    }

    @Test
    fun `the timeline drops reaction messages and keeps the rest in order`() {
        val first = message("one", senderPeerID = alice, id = "m1")
        val second = message("two", senderPeerID = bob, id = "m2")
        val key = ReactionTargets.targetID(first)!!
        val timeline = ReactionAggregator().timeline(
            listOf(first, reaction("👍", key, bob, "r1"), second),
            isOwn
        )

        assertEquals(listOf(first, second), timeline.messages)
        assertEquals(listOf(MessageReaction("👍", 1, false)), timeline.summary.byMessageID["m1"])
    }

    @Test
    fun `the timeline drops chess packets and keeps the rest in order`() {
        val first = message("one", senderPeerID = alice, id = "m1")
        val chess = message("[BCCHESS:v1]{\"t\":\"invite\",\"g\":\"abc12345\"}", senderPeerID = bob, id = "c1")
        val second = message("two", senderPeerID = bob, id = "m2")
        val timeline = ReactionAggregator().timeline(listOf(first, chess, second), isOwn)

        assertEquals(listOf(first, second), timeline.messages)
    }

    @Test
    fun `the timeline keeps a failed chess packet so it can be retried`() {
        val first = message("one", senderPeerID = alice, id = "m1")
        val chess = message("[BCCHESS:v1]{\"t\":\"move\",\"g\":\"abc12345\"}", senderPeerID = me, id = "c1")
            .copy(deliveryStatus = DeliveryStatus.Failed("expired"))
        val second = message("two", senderPeerID = bob, id = "m2")
        val timeline = ReactionAggregator().timeline(listOf(first, chess, second), isOwn)

        assertEquals(listOf(first, chess, second), timeline.messages)
    }

    private val isOwn = { message: BitchatMessage -> message.isFromSelf(me) }

    private fun summarize(vararg messages: BitchatMessage) =
        ReactionAggregator().summarize(messages.toList(), isOwn)

    private fun reaction(
        emoji: String,
        target: String,
        sender: String,
        id: String,
        nostrKey: String? = null,
    ) = message("[react:${target.take(8)}:$emoji]", senderPeerID = sender, id = id)
        .copy(senderNostrPubkey = nostrKey)

    private fun message(
        content: String,
        sender: String = "someone",
        senderPeerID: String? = alice,
        id: String = "id-$content",
        time: Long = 1_000,
    ) = BitchatMessage(
        id = id,
        sender = sender,
        content = content,
        timestamp = Date(time),
        senderPeerID = senderPeerID,
    )
}
