package com.bitchat.android.chess

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ChessControlCodec
import com.bitchat.android.services.ReactionNotificationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class ChessSessionManagerTest {

    @Test
    fun inviteAndRematchAreChallengesWhileMovesStaySilent() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "abc12345").encode()
        val rematch = ChessWireMessage(t = ChessWireKind.REMATCH, g = "abc12345", ng = "def67890").encode()
        val move = ChessWireMessage(t = ChessWireKind.MOVE, g = "abc12345", u = "e2e4", ply = 1).encode()

        assertTrue(ChessControlCodec.isChessChallenge(invite))
        assertTrue(ChessControlCodec.isChessChallenge(rematch))
        assertFalse(ChessControlCodec.isChessChallenge(move))
        assertTrue(ChessControlCodec.isSilentChessPacket(message(move)))
        assertFalse(ChessControlCodec.isSilentChessPacket(message(invite)))
        assertTrue(ReactionNotificationPolicy.shouldNotify(message(invite), "self"))
        assertFalse(ReactionNotificationPolicy.shouldNotify(message(move), "self"))
    }

    @Test
    fun rematchWithoutOwnedSourceIsIgnored() {
        val manager = ChessSessionManager()
        val rematch = ChessWireMessage(t = ChessWireKind.REMATCH, g = "missing1", ng = "newgame1").encode()

        assertTrue(manager.handleIncomingMessage(rematch, "peer-a", "alice"))
        assertTrue(manager.matches.value.isEmpty())
    }

    @Test
    fun eleventhInviteFromTheSamePeerIsDropped() {
        val manager = ChessSessionManager()
        repeat(10) { index ->
            val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "game%04d".format(index)).encode()
            manager.handleIncomingMessage(invite, "peer-a", "alice")
        }
        val extra = ChessWireMessage(t = ChessWireKind.INVITE, g = "game9999").encode()
        manager.handleIncomingMessage(extra, "peer-a", "alice")

        assertEquals(10, manager.pendingInviteCount("peer-a"))
        assertNull(manager.matches.value["game9999"])
    }

    @Test
    fun opponentMoveKeepsAnUnansweredDrawOffer() {
        val manager = ChessSessionManager()
        val invite = ChessWireMessage(
            t = ChessWireKind.INVITE,
            g = "drawkeep",
            tc = 600,
            inc = 0,
            col = "w"
        ).encode()
        manager.handleIncomingMessage(invite, "peer-a", "alice")
        manager.acceptInvite("drawkeep")
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "drawkeep", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.MOVE, g = "drawkeep", u = "e2e4", ply = 1).encode(),
            "peer-a",
            "alice"
        )

        val session = manager.matches.value["drawkeep"]
        assertNotNull(session)
        assertEquals(0, session!!.incomingDrawOfferPly)
        assertEquals(ChessMatchStatus.ACTIVE, session.status)
    }

    private fun message(content: String) = BitchatMessage(
        id = content.hashCode().toString(),
        sender = "alice",
        content = content,
        timestamp = Date(1),
        isPrivate = true,
        senderPeerID = "peer-a"
    )
}
