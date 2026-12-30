package com.bitchat.android.ui.replies

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.model.ReplyTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Date

class QuotedRepliesTest {

    private val labels = ReplyPreviewLabels.ENGLISH
    private var clock = 1_000L

    private fun message(
        sender: String,
        content: String,
        type: BitchatMessageType = BitchatMessageType.Message
    ) = BitchatMessage(sender = sender, content = content, type = type, timestamp = Date(clock++))

    // --- Choosing what to quote

    @Test
    fun `a text message is quoted on one line`() {
        val original = message("alice", "Meet at the gate\nBring jackets")

        assertEquals(
            ReplyTarget(original.id, "alice", "Meet at the gate Bring jackets"),
            QuotedReplies.target(original, labels)
        )
    }

    @Test
    fun `media is quoted by kind, as iOS labels it`() {
        assertEquals(
            "Photo",
            QuotedReplies.target(message("a", "/files/x.jpg", BitchatMessageType.Image), labels)?.snippet
        )
        assertEquals(
            "Voice message",
            QuotedReplies.target(message("a", "/files/x.m4a", BitchatMessageType.Audio), labels)?.snippet
        )
        assertEquals(
            "File",
            QuotedReplies.target(message("a", "/files/x.pdf", BitchatMessageType.File), labels)?.snippet
        )
    }

    @Test
    fun `a mini app is quoted by its name`() {
        val invite = MiniAppInvite(ByteArray(16), ByteArray(32), MiniAppInvite.FORMAT_HTML, 100, 2, "Chess", "")
        val message = message("alice", invite.encode()).copy(isPrivate = true)

        assertEquals("Mini app: Chess", QuotedReplies.target(message, labels)?.snippet)
    }

    @Test
    fun `an ecash token is never repeated in a quote`() {
        val token = "cashuB" + "Q".repeat(40)

        assertEquals(
            QuotedReplies.CASHU_PREVIEW,
            QuotedReplies.target(message("alice", "for you $token"), labels)?.snippet
        )
    }

    @Test
    fun `app notices and reactions cannot be replied to`() {
        assertNull(QuotedReplies.target(BitchatMessage.appNotice("Tor started"), labels))
        assertNull(QuotedReplies.target(message("alice", "[react:abcd1234:👍]"), labels))
    }

    // --- Finding the quoted message

    @Test
    fun `the newest earlier message from the quoted sender is found`() {
        val older = message("alice", "see you at noon")
        val newer = message("alice", "see you at noon, really")
        val reply = message("bob", "> @Alice: see you at noon\nok")
        val later = message("alice", "see you at noon again")
        val messages = listOf(older, newer, message("carol", "see you at noon"), reply, later)

        val quote = MessageReplyCodec.parse(reply.content)!!

        assertSame(newer, QuotedReplies.findQuoted(messages, reply, quote, labels))
    }

    @Test
    fun `a cut snippet still finds its message`() {
        val original = message("alice", "x".repeat(120))
        val reply = message("bob", MessageReplyCodec.encode(QuotedReplies.target(original, labels)!!, "ok"))
        val messages = listOf(original, reply)

        assertSame(
            original,
            QuotedReplies.findQuoted(messages, reply, MessageReplyCodec.parse(reply.content)!!, labels)
        )
    }

    @Test
    fun `a quoted reply is matched by what its author wrote`() {
        val first = message("alice", "> @bob: earlier\nSee you at noon")
        val reply = message("bob", "> @alice: See you at noon\nok")

        assertSame(
            first,
            QuotedReplies.findQuoted(
                listOf(first, reply), reply, MessageReplyCodec.parse(reply.content)!!, labels
            )
        )
    }

    @Test
    fun `a quoted photo is found in English or this phone's language`() {
        val photo = message("alice", "/files/x.jpg", BitchatMessageType.Image)
        val english = message("bob", "> @alice: Photo\nnice")
        val german = message("bob", "> @alice: Foto\nschön")
        val germanLabels = ReplyPreviewLabels(
            photo = "Foto", voice = "Sprachnachricht", video = "Video", file = "Datei"
        )
        val messages = listOf(photo, english, german)

        assertSame(
            photo,
            QuotedReplies.findQuoted(messages, english, MessageReplyCodec.parse(english.content)!!, germanLabels)
        )
        assertSame(
            photo,
            QuotedReplies.findQuoted(messages, german, MessageReplyCodec.parse(german.content)!!, germanLabels)
        )
    }

    @Test
    fun `a quoted video names itself, not the file it is stored in`() {
        val video = message("alice", "/files/clip.mp4", BitchatMessageType.Video)
        val quote = QuotedReplies.target(video, labels)!!
        val reply = message("bob", MessageReplyCodec.encode(quote, "nice"))

        assertEquals("Video", quote.snippet)
        assertSame(
            video,
            QuotedReplies.findQuoted(
                listOf(video, reply), reply, MessageReplyCodec.parse(reply.content)!!, labels
            )
        )
    }

    @Test
    fun `nothing is found when the original is not loaded`() {
        val reply = message("bob", "> @alice: long gone\nok")

        assertNull(
            QuotedReplies.findQuoted(listOf(reply), reply, MessageReplyCodec.parse(reply.content)!!, labels)
        )
    }

    // --- The composer

    @Test
    fun `an open reply quotes the text, but never a command`() {
        val target = ReplyTarget("m", "alice", "hi")

        assertEquals("> @alice: hi\nhello", ComposerReplies.payload(target, "hello"))
        assertEquals("/who", ComposerReplies.payload(target, "/who"))
        assertEquals("hello", ComposerReplies.payload(null, "hello"))
    }

    @Test
    fun `a refused reply comes back unless another one was chosen meanwhile`() {
        val replies = ComposerReplies()
        val first = ReplyTarget("m1", "alice", "hi")
        val second = ReplyTarget("m2", "bob", "yo")
        replies.set("c", first)

        assertEquals(first, replies.take("c"))
        assertNull(replies.targets.value["c"])
        replies.putBack("c", first)
        assertEquals(first, replies.targets.value["c"])

        replies.take("c")
        replies.set("c", second)
        replies.putBack("c", first)
        assertEquals(second, replies.targets.value["c"])
    }

    @Test
    fun `each composer keeps its own reply`() {
        val replies = ComposerReplies()
        replies.set("a", ReplyTarget("m1", "alice", "hi"))
        replies.set("b", ReplyTarget("m2", "bob", "yo"))

        replies.cancel("a")

        assertEquals(setOf("b"), replies.targets.value.keys)
        replies.clearAll()
        assertEquals(emptyMap<String, ReplyTarget>(), replies.targets.value)
    }
}
