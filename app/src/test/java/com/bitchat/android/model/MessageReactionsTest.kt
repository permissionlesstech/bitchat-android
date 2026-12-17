package com.bitchat.android.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `anything else stays a visible message`() {
        listOf(
            "[react:7831339C:👍] buy widgets now",
            "[react::👍]",
            "[react:0123456789abcdef0:👍]",
            "[react:abcd1234:]",
            "[react:abcd1234:12345]",
            "[react:abcd1234:@alice]",
            "[react:abcd1234:a b]",
            "[react:abcd1234:👍",
            "react:abcd1234:👍]",
            "hello",
        ).forEach { assertNull(it, MessageReactionCodec.parse(it)) }
    }

    @Test
    fun `system lines and media are never reactions`() {
        assertFalse(MessageReactionCodec.isReaction(message("[react:abcd1234:👍]", sender = "system")))
        assertFalse(
            MessageReactionCodec.isReaction(
                message("[react:abcd1234:👍]").copy(type = BitchatMessageType.File)
            )
        )
    }

    // --- Which ID a message is known by

    @Test
    fun `media and own unpublished location messages cannot be reacted to`() {
        assertNull(MessageReactionCodec.targetID(message("/tmp/a.jpg").copy(type = BitchatMessageType.Image)))
        assertNull(MessageReactionCodec.targetID(message("hi", senderPeerID = "geohash:u4pruyd")))
        assertEquals(
            "event-id",
            MessageReactionCodec.targetID(
                message("hi", senderPeerID = "geohash:u4pruyd").copy(wireMessageID = "event-id")
            )
        )
    }

    @Test
    fun `private and location messages keep their own IDs`() {
        assertEquals("dm-1", MessageReactionCodec.targetID(message("hi", id = "dm-1").copy(isPrivate = true)))
        assertEquals("ev", MessageReactionCodec.targetID(message("hi", id = "ev", senderPeerID = "nostr:abcd")))
    }

    // --- Counting

    @Test
    fun `reactions are counted per person and taken back by sending them again`() {
        val target = message("hello", senderPeerID = alice, time = 10)
        val key = MessageReactionCodec.targetID(target)!!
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
    fun `the conversation list previews the newest reaction that still stands`() {
        val hello = message("hello", senderPeerID = alice, id = "m1")
        val added = reaction("👍", "aaaaaaaa", alice, "r1")
        val removed = reaction("👍", "aaaaaaaa", alice, "r2")

        assertEquals(hello, MessageReactionCodec.latestForPreview(listOf(hello, added, removed)))
        assertEquals(added, MessageReactionCodec.latestForPreview(listOf(hello, added)))
        assertTrue(MessageReactionCodec.isRemoval(removed, listOf(hello, added, removed)))
        assertFalse(MessageReactionCodec.isRemoval(added, listOf(hello, added)))
    }

    private fun summarize(vararg messages: BitchatMessage) =
        ReactionAggregator().summarize(messages.toList(), me)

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
