package com.bitchat.android.features.media.remote

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.OwnMessages
import com.bitchat.android.model.ReactionAggregator
import com.bitchat.android.model.ReactionTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * Reactions on photos sent over the internet, in both directions with iOS. The reaction texts are
 * the ones iOS `MessageInteractionCodec` produces and accepts for the same synthetic IDs.
 */
class RemoteMediaReactionInteropTest {

    private val me = "00000000000000aa"
    private val contact = "nostr_synthetic"
    private val isOwn = OwnMessages.matcher(me, "me")

    @Test
    fun `iOS reactions find a photo this device sent over the internet`() {
        // As MediaSendingManager stores it: the private message ID is the shared one.
        val sent = photo(ANDROID_SENT_ID, "/files/photo.jpg", sender = "me", senderPeerID = me)

        val summary = ReactionAggregator().summarize(
            listOf(sent, reaction("r1", "[react:3F2A9C1E:👍]")),
            isOwn
        )

        assertEquals(listOf(MessageReaction("👍", 1, isMine = false)), summary.byMessageID[sent.id])
        assertTrue("r1" in summary.controlMessageIDs)
    }

    @Test
    fun `reactions to a photo from iOS name the ID iOS knows it by, before and after download`() {
        val received = photo(IOS_SENT_ID, RemoteMediaFixture.MARKER, sender = "contact", senderPeerID = contact)
        val downloaded = received.copy(content = "/files/photo.jpg")

        for (message in listOf(received, downloaded)) {
            val target = ReactionTargets.targetID(message)!!
            assertEquals("[react:9B8E7D6C:❤️]", MessageReactionCodec.encode("❤️", target))
        }

        val own = { id: String -> reaction(id, "[react:9B8E7D6C:❤️]", sender = "me", senderPeerID = me) }
        val aggregator = ReactionAggregator()
        assertEquals(
            listOf(MessageReaction("❤️", 1, isMine = true)),
            aggregator.summarize(listOf(downloaded, own("r1")), isOwn).byMessageID[downloaded.id]
        )
        // Sending it again takes it back, as on iOS.
        assertEquals(
            null,
            aggregator.summarize(listOf(downloaded, own("r1"), own("r2")), isOwn).byMessageID[downloaded.id]
        )
    }

    private fun photo(id: String, content: String, sender: String, senderPeerID: String) = BitchatMessage(
        id = id,
        sender = sender,
        content = content,
        type = BitchatMessageType.Image,
        timestamp = Date(1_800_000_000_000L),
        isPrivate = true,
        senderPeerID = senderPeerID,
        wireMessageID = id
    )

    private fun reaction(
        id: String,
        content: String,
        sender: String = "contact",
        senderPeerID: String = contact
    ) = BitchatMessage(
        id = id,
        sender = sender,
        content = content,
        timestamp = Date(1_800_000_001_000L),
        isPrivate = true,
        senderPeerID = senderPeerID
    )

    private companion object {
        const val ANDROID_SENT_ID = "3F2A9C1E-7B44-4C1D-9E0A-5B6C7D8E9F01"
        const val IOS_SENT_ID = "9B8E7D6C-5A4B-4C3D-8E2F-1A0B9C8D7E6F"
    }
}
