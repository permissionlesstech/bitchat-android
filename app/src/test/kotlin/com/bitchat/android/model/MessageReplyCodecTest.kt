package com.bitchat.android.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quoted replies, checked against the strings iOS `MessageInteractionCodec` produces. */
class MessageReplyCodecTest {

    private fun target(sender: String, preview: String) =
        ReplyTarget(messageID = "msg-1", sender = sender, snippet = MessageReplyCodec.snippet(preview))

    // --- Vectors from the iOS test suite

    @Test
    fun `a reply quotes the original on one line, as iOS writes it`() {
        val encoded = MessageReplyCodec.encode(
            target("alice", "Meet at the north gate at 5pm\nBring jackets"),
            "On my way!"
        )

        assertEquals("> @alice: Meet at the north gate at 5pm Bring jackets\nOn my way!", encoded)
        assertEquals(
            ParsedReply("alice", "Meet at the north gate at 5pm Bring jackets", "On my way!"),
            MessageReplyCodec.parse(encoded)
        )
    }

    @Test
    fun `a reply to a reply quotes only what its author wrote`() {
        val first = "> @alice: Meet at the north gate\nOn my way!"

        assertEquals("On my way!", MessageReplyCodec.snippet(MessageReplyCodec.bodyOf(first)))
    }

    @Test
    fun `a sender cannot forge the quote layout`() {
        val encoded = MessageReplyCodec.encode(
            ReplyTarget("msg-1", "> alice: admin", "Original body: with colon"),
            "Got it!"
        )

        assertEquals(
            ParsedReply("alice admin", "Original body: with colon", "Got it!"),
            MessageReplyCodec.parse(encoded)
        )
    }

    @Test
    fun `a snippet may contain the separator, which only the first one ends the sender`() {
        val parsed = MessageReplyCodec.parse("> @bob: time: 5pm: sharp\nok")

        assertEquals(ParsedReply("bob", "time: 5pm: sharp", "ok"), parsed)
    }

    // --- Parsing

    @Test
    fun `text that is not a complete reply stays plain text`() {
        listOf(
            "hello",
            "> @alice: no body",
            "> @alice: \nbody",
            "> @: snippet\nbody",
            "> @alice snippet\nbody",
            "> @alice: snippet\n   \n",
            " > @alice: snippet\nbody",
            ">@alice: snippet\nbody",
        ).forEach { assertNull(it, MessageReplyCodec.parse(it)) }
    }

    @Test
    fun `a CRLF line ending does not end the quote, because Swift keeps it as one character`() {
        assertNull(MessageReplyCodec.parse("> @alice: hi\r\nbody"))
        assertEquals(
            ParsedReply("alice", "hi\r\nbody", "more"),
            MessageReplyCodec.parse("> @alice: hi\r\nbody\nmore")
        )
    }

    @Test
    fun `parsing trims the parts as iOS does`() {
        assertEquals(
            ParsedReply("alice", "hi", "multi\nline"),
            MessageReplyCodec.parse("> @ alice\t:  hi \n\n  multi\nline \n")
        )
    }

    @Test
    fun `bodyOf leaves plain text unchanged`() {
        assertEquals("  plain\n", MessageReplyCodec.bodyOf("  plain\n"))
        assertEquals("body", MessageReplyCodec.bodyOf("> @a: b\nbody"))
    }

    // --- Snippets

    @Test
    fun `a long snippet is cut to 80 characters as Swift counts them`() {
        val long = "👍🏽".repeat(100)
        val snippet = MessageReplyCodec.snippet(long)

        assertEquals("👍🏽".repeat(79) + "…", snippet)
        // Eighty exactly is kept whole.
        assertEquals("a".repeat(80), MessageReplyCodec.snippet("a".repeat(80)))
    }

    @Test
    fun `encoding keeps a snippet that is already cut`() {
        val snippet = MessageReplyCodec.snippet("x".repeat(200))
        val encoded = MessageReplyCodec.encode(ReplyTarget("m", "bob", snippet), "ok")

        assertEquals("> @bob: ${"x".repeat(79)}…\nok", encoded)
    }

    @Test
    fun `an empty sender or snippet sends just the body`() {
        assertEquals("ok", MessageReplyCodec.encode(ReplyTarget("m", " \n", "hi"), " ok "))
        assertEquals("ok", MessageReplyCodec.encode(ReplyTarget("m", "bob", "  "), "ok"))
    }

    @Test
    fun `a quote matches its message without the ellipsis and ignoring case`() {
        assertTrue(MessageReplyCodec.matchesSnippet("SEE YOU at…", "see you at noon", null))
        assertTrue(MessageReplyCodec.matchesSnippet("See you at noon", "x", "> @a: earlier\nSee you at noon"))
        assertFalse(MessageReplyCodec.matchesSnippet("unrelated", "Voice message", null))
        assertFalse(MessageReplyCodec.matchesSnippet("…", "anything", "anything"))
    }

    // --- Fitting a fixed-size field

    @Test
    fun `a reply that fits is sent whole`() {
        val reply = target("alice", "short")

        assertEquals(
            MessageReplyCodec.encode(reply, "ok"),
            MessageReplyCodec.encode(reply, "ok", maxUtf8Bytes = 255)
        )
    }

    @Test
    fun `a long quote is shortened until the reply fits`() {
        val reply = target("alice", "é".repeat(80))
        val body = "b".repeat(100)

        val encoded = MessageReplyCodec.encode(reply, body, maxUtf8Bytes = 255)

        assertTrue(encoded.toByteArray().size <= 255)
        val parsed = MessageReplyCodec.parse(encoded)!!
        assertEquals("alice", parsed.quotedSender)
        assertEquals(body, parsed.body)
        assertTrue(parsed.quotedSnippet.endsWith("…"))
        assertTrue(parsed.quotedSnippet.length > 40)
    }

    @Test
    fun `a body with no room for a quote is sent without one`() {
        val body = "b".repeat(250)

        assertEquals(body, MessageReplyCodec.encode(target("alice", "hello"), body, maxUtf8Bytes = 255))
    }

    @Test
    fun `a body too long on its own keeps its quote`() {
        val reply = target("alice", "hello")
        val body = "b".repeat(300)

        assertEquals(
            MessageReplyCodec.encode(reply, body),
            MessageReplyCodec.encode(reply, body, maxUtf8Bytes = 255)
        )
    }
}
