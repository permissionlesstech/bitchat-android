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

    @Test
    fun decliningADrawEchoesTheOriginalOfferPly() {
        val manager = ChessSessionManager()
        val sent = mutableListOf<String>()
        manager.onSendWireMessage = { payload, _ -> sent.add(payload) }
        manager.handleIncomingMessage(
            ChessWireMessage(
                t = ChessWireKind.INVITE,
                g = "drawply",
                tc = 600,
                inc = 0,
                col = "w"
            ).encode(),
            "peer-a",
            "alice"
        )
        manager.acceptInvite("drawply")
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "drawply", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.MOVE, g = "drawply", u = "e2e4", ply = 1).encode(),
            "peer-a",
            "alice"
        )
        manager.respondToDrawOffer("drawply", false)

        val decline = sent.mapNotNull { ChessWireMessage.decode(it) }
            .last { it.t == ChessWireKind.DRAW_DECLINE }
        assertEquals(0, decline.ply)
        assertNull(manager.matches.value["drawply"]!!.incomingDrawOfferPly)
    }

    @Test
    fun acceptingADrawSendsTheCurrentPly() {
        val manager = ChessSessionManager()
        val sent = mutableListOf<String>()
        manager.onSendWireMessage = { payload, _ -> sent.add(payload) }
        manager.handleIncomingMessage(
            ChessWireMessage(
                t = ChessWireKind.INVITE,
                g = "drawacc",
                tc = 600,
                inc = 0,
                col = "w"
            ).encode(),
            "peer-a",
            "alice"
        )
        manager.acceptInvite("drawacc")
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "drawacc", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.MOVE, g = "drawacc", u = "e2e4", ply = 1).encode(),
            "peer-a",
            "alice"
        )
        manager.respondToDrawOffer("drawacc", true)

        val accept = sent.mapNotNull { ChessWireMessage.decode(it) }
            .last { it.t == ChessWireKind.DRAW_ACCEPT }
        assertEquals(1, accept.ply)
        assertEquals(ChessMatchStatus.FINISHED, manager.matches.value["drawacc"]!!.status)
    }

    @Test
    fun timeoutOverridesALocallyAcceptedDraw() {
        val manager = ChessSessionManager()
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.INVITE, g = "drawtime", tc = 600, inc = 0, col = "b").encode(),
            "peer-a",
            "alice"
        )
        manager.acceptInvite("drawtime")
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "drawtime", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.respondToDrawOffer("drawtime", true)
        assertEquals(ChessMatchStatus.FINISHED, manager.matches.value["drawtime"]!!.status)

        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.TIMEOUT, g = "drawtime", loser = "b").encode(),
            "peer-a",
            "alice"
        )

        val session = manager.matches.value["drawtime"]!!
        assertEquals(ChessMatchStatus.FINISHED, session.status)
        val outcome = session.state.outcome as ChessGameOutcome.Win
        assertEquals(ChessColor.WHITE, outcome.winner)
        assertEquals(ChessTerminationReason.TIMEOUT, outcome.reason)
    }

    @Test
    fun restoreRebuildsAnUnansweredInviteAndTheMovesThatFollow() {
        val live = ChessSessionManager()
        val packets = mutableListOf<ChessHistoricalPacket>()
        fun record(raw: String, local: Boolean, at: Long) {
            packets.add(
                ChessHistoricalPacket(
                    raw = raw,
                    messageID = "m${packets.size}",
                    peerKey = "peer-a",
                    senderName = "alice",
                    isLocal = local,
                    timestampMs = at
                )
            )
        }
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "restore1", tc = 600, inc = 0, col = "w").encode()
        live.handleIncomingMessage(invite, "peer-a", "alice")
        record(invite, local = false, at = 1)
        live.acceptInvite("restore1")
        record(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "restore1").encode(), local = true, at = 2)
        val move = ChessWireMessage(t = ChessWireKind.MOVE, g = "restore1", ply = 1, u = "e2e4", ms = 590_000).encode()
        live.handleIncomingMessage(move, "peer-a", "alice")
        record(move, local = false, at = 3)

        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(packets)
        val session = restored.matches.value["restore1"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertEquals(1, session.state.moveHistory.size)
        assertEquals(ChessColor.BLACK, session.localColor)
    }

    @Test
    fun restoreRebuildsAnUnansweredInvite() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "restore2", tc = 600, inc = 0, col = "w").encode()
        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(
                    raw = invite,
                    messageID = "m0",
                    peerKey = "peer-a",
                    senderName = "alice",
                    isLocal = false,
                    timestampMs = 1
                )
            )
        )
        val session = restored.matches.value["restore2"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.INCOMING_INVITE, session!!.status)
        assertEquals(ChessColor.BLACK, session.localColor)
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
