package com.bitchat.android.chess

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ChessControlCodec
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.DataManager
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

    @Test
    fun restoreKeepsArrivalOrderWhenPeerClocksDisagree() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "order001", tc = 600, inc = 0, col = "w").encode()
        val accept = ChessWireMessage(t = ChessWireKind.ACCEPT, g = "order001").encode()
        val move = ChessWireMessage(t = ChessWireKind.MOVE, g = "order001", ply = 1, u = "e2e4", ms = 590_000).encode()
        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(accept, "m-accept", "peer-a", "alice", true, timestampMs = 1, arrivalSequence = 2),
                ChessHistoricalPacket(invite, "m-invite", "peer-a", "alice", false, timestampMs = 20, arrivalSequence = 1),
                ChessHistoricalPacket(move, "m-move", "peer-a", "alice", false, timestampMs = 2, arrivalSequence = 3)
            )
        )
        val session = restored.matches.value["order001"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertEquals(1, session.state.moveHistory.size)
    }

    @Test
    fun restoreDeductsElapsedTimeFromAnActiveClock() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "clock001", tc = 60, inc = 0, col = "w").encode()
        val accept = ChessWireMessage(t = ChessWireKind.ACCEPT, g = "clock001").encode()
        val restored = ChessSessionManager()
        val receivedAt = System.currentTimeMillis() - 5_000
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "c-invite", "peer-a", "alice", false, timestampMs = receivedAt, arrivalSequence = 1, receivedAtMs = receivedAt),
                ChessHistoricalPacket(accept, "c-accept", "peer-a", "alice", true, timestampMs = receivedAt, arrivalSequence = 2, receivedAtMs = receivedAt)
            )
        )
        val session = restored.matches.value["clock001"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertTrue(session.whiteRemainingMs <= 56_000)
        assertTrue(session.whiteRemainingMs >= 50_000)
    }

    @Test
    fun restoredRatingJournalReplacesAProvisionalDrawInsteadOfAddingASecondGame() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("bitchat_chess_fide_ratings", Context.MODE_PRIVATE).edit().clear().commit()
        val live = ChessSessionManager(context)
        live.attachContext(context)
        live.onSendWireMessage = { _, _ -> }
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "rate0001", tc = 600, inc = 0, col = "w", elo = 1400).encode()
        live.handleIncomingMessage(invite, "peer-a", "alice")
        live.acceptInvite("rate0001")
        live.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "rate0001", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        live.respondToDrawOffer("rate0001", true)
        assertEquals(1, live.ratingProfile.value.stats(ChessRatingCategory.RAPID).gamesPlayed)

        val restarted = ChessSessionManager(context)
        restarted.attachContext(context)
        restarted.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "r-invite", "peer-a", "alice", false, 1, 1, 1),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "rate0001").encode(), "r-accept", "peer-a", "alice", true, 2, 2, 2),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "rate0001", ply = 0).encode(), "r-offer", "peer-a", "alice", false, 3, 3, 3),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.DRAW_ACCEPT, g = "rate0001", ply = 0).encode(), "r-draw", "peer-a", "alice", true, 4, 4, 4)
            )
        )
        restarted.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.TIMEOUT, g = "rate0001", loser = "w").encode(),
            "peer-a",
            "alice"
        )
        val stats = restarted.ratingProfile.value.stats(ChessRatingCategory.RAPID)
        assertEquals(1, stats.gamesPlayed)
        assertEquals(1, stats.wins)
        assertEquals(0, stats.draws)
    }

    @Test
    fun emptyRestoreDoesNotReplayHistoryIntoALiveMatch() {
        val manager = ChessSessionManager()
        manager.restoreHistoricalPackets(emptyList())
        manager.onSendWireMessage = { _, _ -> }
        val challenge = manager.sendChallenge(
            "peer-a",
            "alice",
            ChessTimeControl(600, 0),
            ChessColorPreference.WHITE
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        assertTrue(manager.makeLocalMove(ChessMove.fromUci("g1f3")!!, challenge.id))
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.MOVE, g = challenge.id, ply = 2, u = "g8f6", ms = 590_000).encode(),
            "peer-a",
            "alice"
        )
        assertTrue(manager.makeLocalMove(ChessMove.fromUci("f3g1")!!, challenge.id))
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.MOVE, g = challenge.id, ply = 4, u = "f6g8", ms = 589_000).encode(),
            "peer-a",
            "alice"
        )
        assertEquals(4, manager.matches.value[challenge.id]!!.state.moveHistory.size)

        manager.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(
                    ChessWireMessage(t = ChessWireKind.INVITE, g = challenge.id, tc = 600, inc = 0, col = "w").encode(),
                    "live-invite",
                    "peer-a",
                    "alice",
                    true,
                    1
                ),
                ChessHistoricalPacket(
                    ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
                    "live-accept",
                    "peer-a",
                    "alice",
                    false,
                    2
                ),
                ChessHistoricalPacket(
                    ChessWireMessage(t = ChessWireKind.MOVE, g = challenge.id, ply = 1, u = "g1f3", ms = 599_000).encode(),
                    "live-move",
                    "peer-a",
                    "alice",
                    true,
                    3
                )
            )
        )
        assertEquals(4, manager.matches.value[challenge.id]!!.state.moveHistory.size)
    }

    @Test
    fun restoreIgnoresALocalMoveWhosePlyDoesNotMatch() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "ply00001", tc = 600, inc = 0, col = "w").encode()
        val accept = ChessWireMessage(t = ChessWireKind.ACCEPT, g = "ply00001").encode()
        val stale = ChessWireMessage(t = ChessWireKind.MOVE, g = "ply00001", ply = 3, u = "e2e4", ms = 590_000).encode()
        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "p-invite", "peer-a", "alice", true, 1),
                ChessHistoricalPacket(accept, "p-accept", "peer-a", "alice", false, 2),
                ChessHistoricalPacket(stale, "p-stale", "peer-a", "alice", true, 3)
            )
        )
        val session = restored.matches.value["ply00001"]
        assertNotNull(session)
        assertEquals(0, session!!.state.moveHistory.size)
    }

    @Test
    fun restoreSendsAndRatesAClockThatExpiredWhileTheProcessWasDead() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("bitchat_chess_fide_ratings", Context.MODE_PRIVATE).edit().clear().commit()
        val restored = ChessSessionManager(context)
        restored.attachContext(context)
        val sent = mutableListOf<String>()
        restored.onSendWireMessage = { payload, _ -> sent.add(payload) }
        val receivedAt = System.currentTimeMillis() - 5_000
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(
                    ChessWireMessage(t = ChessWireKind.INVITE, g = "flag0001", tc = 1, inc = 0, col = "w").encode(),
                    "f-invite",
                    "peer-a",
                    "alice",
                    true,
                    receivedAt,
                    1,
                    receivedAt
                ),
                ChessHistoricalPacket(
                    ChessWireMessage(t = ChessWireKind.ACCEPT, g = "flag0001").encode(),
                    "f-accept",
                    "peer-a",
                    "alice",
                    false,
                    receivedAt,
                    2,
                    receivedAt
                )
            )
        )
        val session = restored.matches.value["flag0001"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        val outcome = session.state.outcome as ChessGameOutcome.Win
        assertEquals(ChessColor.BLACK, outcome.winner)
        assertEquals(ChessTerminationReason.TIMEOUT, outcome.reason)
        assertTrue(sent.any { ChessWireMessage.decode(it)?.t == ChessWireKind.TIMEOUT })
        assertEquals(1, restored.ratingProfile.value.stats(ChessRatingCategory.BULLET).gamesPlayed)
        assertEquals(1, restored.ratingProfile.value.stats(ChessRatingCategory.BULLET).losses)
    }

    @Test
    fun restoreReconcilesAReplayedTimeoutAgainstTheRatingJournal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("bitchat_chess_fide_ratings", Context.MODE_PRIVATE).edit().clear().commit()
        val live = ChessSessionManager(context)
        live.attachContext(context)
        live.onSendWireMessage = { _, _ -> }
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "rate0002", tc = 600, inc = 0, col = "w", elo = 1400).encode()
        live.handleIncomingMessage(invite, "peer-a", "alice")
        live.acceptInvite("rate0002")
        live.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "rate0002", ply = 0).encode(),
            "peer-a",
            "alice"
        )
        live.respondToDrawOffer("rate0002", true)
        assertEquals(1, live.ratingProfile.value.stats(ChessRatingCategory.RAPID).draws)

        val restarted = ChessSessionManager(context)
        restarted.attachContext(context)
        restarted.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "j-invite", "peer-a", "alice", false, 1, 1, 1),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "rate0002").encode(), "j-accept", "peer-a", "alice", true, 2, 2, 2),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "rate0002", ply = 0).encode(), "j-offer", "peer-a", "alice", false, 3, 3, 3),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.DRAW_ACCEPT, g = "rate0002", ply = 0).encode(), "j-draw", "peer-a", "alice", true, 4, 4, 4),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.TIMEOUT, g = "rate0002", loser = "w").encode(), "j-timeout", "peer-a", "alice", false, 5, 5, 5)
            )
        )
        val stats = restarted.ratingProfile.value.stats(ChessRatingCategory.RAPID)
        assertEquals(1, stats.gamesPlayed)
        assertEquals(1, stats.wins)
        assertEquals(0, stats.draws)
    }

    @Test
    fun acceptingAnEarlierDrawOfferStillFinishesAfterALaterReoffer() {
        val manager = ChessSessionManager()
        val challenge = manager.sendChallenge("peer-a", "alice", ChessTimeControl(600, 0), ChessColorPreference.WHITE)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        manager.offerDraw(challenge.id)
        assertTrue(manager.makeLocalMove(ChessMove.fromUci("e2e4")!!, challenge.id))
        manager.offerDraw(challenge.id)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_ACCEPT, g = challenge.id, ply = 0).encode(),
            "peer-a",
            "alice"
        )
        val session = manager.matches.value[challenge.id]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        assertTrue(session.state.outcome is ChessGameOutcome.Draw)
    }

    @Test
    fun restoreRebuildsARematchThatArrivedWithoutANewGameId() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "oldgame1", tc = 600, inc = 0, col = "w").encode()
        val rematch = ChessWireMessage(t = ChessWireKind.REMATCH, g = "oldgame1", tc = 600, inc = 0).encode()
        val rematchId = ChessSessionManager().rematchGameId(
            ChessWireMessage.decode(rematch)!!,
            "m-rematch"
        )
        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "m-invite", "peer-a", "alice", false, 1, 1, 1),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "oldgame1").encode(), "m-accept", "peer-a", "alice", true, 2, 2, 2),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.RESIGN, g = "oldgame1").encode(), "m-resign", "peer-a", "alice", true, 3, 3, 3),
                ChessHistoricalPacket(rematch, "m-rematch", "peer-a", "alice", false, 4, 4, 4),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = rematchId).encode(), "m-reaccept", "peer-a", "alice", true, 5, 5, 5)
            )
        )
        val session = restored.matches.value[rematchId]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertEquals(0, session.state.moveHistory.size)
    }

    @Test
    fun restoreIgnoresARejectedMoveWhenRecoveringTheClock() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "clock003", tc = 60, inc = 0, col = "w").encode()
        val accept = ChessWireMessage(t = ChessWireKind.ACCEPT, g = "clock003").encode()
        val rejected = ChessWireMessage(t = ChessWireKind.MOVE, g = "clock003", ply = 99, u = "e2e4", ms = 59_000).encode()
        val restored = ChessSessionManager()
        val startedAt = System.currentTimeMillis() - 56_000
        val rejectedAt = System.currentTimeMillis() - 1_000
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "r-invite", "peer-a", "alice", false, startedAt, 1, startedAt),
                ChessHistoricalPacket(accept, "r-accept", "peer-a", "alice", true, startedAt, 2, startedAt),
                ChessHistoricalPacket(rejected, "r-bad", "peer-a", "alice", false, rejectedAt, 3, rejectedAt)
            )
        )
        val session = restored.matches.value["clock003"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertEquals(0, session.state.moveHistory.size)
        assertTrue(session.whiteRemainingMs <= 6_000)
        assertTrue(session.whiteRemainingMs >= 2_000)
    }

    @Test
    fun decliningAnEarlierDrawOfferLeavesALaterReofferOpen() {
        val manager = ChessSessionManager()
        val challenge = manager.sendChallenge("peer-a", "alice", ChessTimeControl(600, 0), ChessColorPreference.WHITE)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        manager.offerDraw(challenge.id)
        assertTrue(manager.makeLocalMove(ChessMove.fromUci("e2e4")!!, challenge.id))
        manager.offerDraw(challenge.id)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_DECLINE, g = challenge.id, ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_ACCEPT, g = challenge.id, ply = 1).encode(),
            "peer-a",
            "alice"
        )
        val session = manager.matches.value[challenge.id]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        assertTrue(session.state.outcome is ChessGameOutcome.Draw)
    }

    @Test
    fun decliningASamePlyDrawOfferLeavesALaterReofferOpen() {
        val manager = ChessSessionManager()
        val challenge = manager.sendChallenge("peer-a", "alice", ChessTimeControl(600, 0), ChessColorPreference.WHITE)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        manager.offerDraw(challenge.id)
        manager.offerDraw(challenge.id)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_DECLINE, g = challenge.id, ply = 0).encode(),
            "peer-a",
            "alice"
        )
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.DRAW_ACCEPT, g = challenge.id, ply = 0).encode(),
            "peer-a",
            "alice"
        )
        val session = manager.matches.value[challenge.id]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        assertTrue(session.state.outcome is ChessGameOutcome.Draw)
    }

    @Test
    fun resignBeforeAcceptFinishesTheGameOnceTheInviteIsAccepted() {
        val manager = ChessSessionManager()
        val challenge = manager.sendChallenge("peer-a", "alice", ChessTimeControl(600, 0), ChessColorPreference.WHITE)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.RESIGN, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        assertEquals(ChessMatchStatus.AWAITING_ACCEPT, manager.matches.value[challenge.id]!!.status)
        manager.handleIncomingMessage(
            ChessWireMessage(t = ChessWireKind.ACCEPT, g = challenge.id).encode(),
            "peer-a",
            "alice"
        )
        val session = manager.matches.value[challenge.id]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        assertTrue(session.state.outcome is ChessGameOutcome.Win)
        assertEquals(ChessColor.WHITE, (session.state.outcome as ChessGameOutcome.Win).winner)
    }

    @Test
    fun rematchIdWithoutNgIgnoresAChangedConversationKey() {
        val rematch = ChessWireMessage(t = ChessWireKind.REMATCH, g = "oldgame1", tc = 600, inc = 0).encode()
        val wire = ChessWireMessage.decode(rematch)!!
        val first = ChessSessionManager().rematchGameId(wire, "m-rematch")
        val second = ChessSessionManager().rematchGameId(wire, "m-rematch")
        assertEquals(first, second)
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "oldgame1", tc = 600, inc = 0, col = "w").encode()
        val restored = ChessSessionManager()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "m-invite", "contact_alice", "alice", false, 1, 1, 1),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "oldgame1").encode(), "m-accept", "contact_alice", "alice", true, 2, 2, 2),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.RESIGN, g = "oldgame1").encode(), "m-resign", "contact_alice", "alice", true, 3, 3, 3),
                ChessHistoricalPacket(rematch, "m-rematch", "contact_alice", "alice", false, 4, 4, 4),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = first).encode(), "m-reaccept", "contact_alice", "alice", true, 5, 5, 5)
            )
        )
        val session = restored.matches.value[first]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
    }

    @Test
    fun restoreKeepsSpentClockTimeAcrossADrawOffer() {
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "clock002", tc = 60, inc = 0, col = "w").encode()
        val accept = ChessWireMessage(t = ChessWireKind.ACCEPT, g = "clock002").encode()
        val offer = ChessWireMessage(t = ChessWireKind.DRAW_OFFER, g = "clock002", ply = 0).encode()
        val restored = ChessSessionManager()
        val startedAt = System.currentTimeMillis() - 56_000
        val offeredAt = System.currentTimeMillis() - 1_000
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "d-invite", "peer-a", "alice", false, startedAt, 1, startedAt),
                ChessHistoricalPacket(accept, "d-accept", "peer-a", "alice", true, startedAt, 2, startedAt),
                ChessHistoricalPacket(offer, "d-offer", "peer-a", "alice", true, offeredAt, 3, offeredAt)
            )
        )
        val session = restored.matches.value["clock002"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.ACTIVE, session!!.status)
        assertTrue(session.whiteRemainingMs <= 6_000)
        assertTrue(session.whiteRemainingMs >= 2_000)
    }

    @Test
    fun restoreSkipsAnInviteFromABlockedSender() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val noiseKey = ByteArray(32) { 0x47 }
        val peerKey = ContactIdentityResolver.noiseKeyHex(noiseKey)
        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val dataManager = DataManager(context)
        dataManager.addBlockedUser(fingerprint)
        val restored = ChessSessionManager(context)
        restored.attachContext(context)
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "block001", tc = 600, inc = 0, col = "w").encode()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "b-invite", peerKey, "alice", false, 1, 1, 1)
            )
        )
        assertTrue(restored.matches.value.isEmpty())
        dataManager.removeBlockedUser(fingerprint)
    }

    @Test
    fun restoreRatesAFinishedGameThatHistoryRebuiltWithoutAJournalRow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("bitchat_chess_fide_ratings", Context.MODE_PRIVATE).edit().clear().commit()
        val restored = ChessSessionManager(context)
        restored.attachContext(context)
        val invite = ChessWireMessage(t = ChessWireKind.INVITE, g = "rated001", tc = 600, inc = 0, col = "w", elo = 1400).encode()
        restored.restoreHistoricalPackets(
            listOf(
                ChessHistoricalPacket(invite, "rated-invite", "peer-a", "alice", false, 1, 1, 1),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.ACCEPT, g = "rated001").encode(), "rated-accept", "peer-a", "alice", true, 2, 2, 2),
                ChessHistoricalPacket(ChessWireMessage(t = ChessWireKind.RESIGN, g = "rated001").encode(), "rated-resign", "peer-a", "alice", true, 3, 3, 3)
            )
        )
        val session = restored.matches.value["rated001"]
        assertNotNull(session)
        assertEquals(ChessMatchStatus.FINISHED, session!!.status)
        assertTrue(session.ratingApplied)
        assertEquals(1, restored.ratingProfile.value.stats(ChessRatingCategory.RAPID).gamesPlayed)
        assertEquals(1, restored.ratingProfile.value.stats(ChessRatingCategory.RAPID).losses)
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
