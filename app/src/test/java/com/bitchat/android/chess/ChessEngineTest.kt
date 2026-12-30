package com.bitchat.android.chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ChessEngineTest {

    @Test
    fun initialPositionAndFenRoundtrip() {
        val state = ChessGameState.initial()
        assertEquals(20, state.legalMoves().size)
        assertEquals(ChessGameState.INITIAL_FEN, state.toFEN())
        assertEquals(ChessGameState.INITIAL_FEN, ChessGameState.fromFEN(state.toFEN())?.toFEN())
    }

    @Test
    fun scholarsMateEndsInCheckmate() {
        var state = ChessGameState.initial()
        for (uci in listOf("e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7")) {
            state = state.applying(ChessMove.fromUci(uci)!!)!!
        }
        assertEquals(ChessGameOutcome.Win(ChessColor.WHITE, ChessTerminationReason.CHECKMATE), state.outcome)
        assertEquals("Qxf7#", state.moveHistory.last().san)
    }

    @Test
    fun castlingLegalAndBlockedThroughCheck() {
        val state = ChessGameState.fromFEN("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")!!
        val castle = ChessMove.fromUci("e1g1")!!
        val after = state.applying(castle)!!
        assertEquals(ChessPiece(ChessColor.WHITE, ChessPieceType.KING), after.pieceAt(ChessSquare.fromAlgebraic("g1")!!))
        assertEquals(ChessPiece(ChessColor.WHITE, ChessPieceType.ROOK), after.pieceAt(ChessSquare.fromAlgebraic("f1")!!))
        assertEquals("O-O", after.moveHistory.last().san)

        val attacked = ChessGameState.fromFEN("5r2/8/8/8/8/8/8/R3K2R w KQ - 0 1")!!
        assertNull(attacked.applying(castle))
    }

    @Test
    fun enPassantAndHorizontalPin() {
        val state = ChessGameState.fromFEN("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1")!!
        val ep = ChessMove.fromUci("e5d6")!!
        val after = state.applying(ep)!!
        assertEquals(ChessPiece(ChessColor.WHITE, ChessPieceType.PAWN), after.pieceAt(ChessSquare.fromAlgebraic("d6")!!))
        assertNull(after.pieceAt(ChessSquare.fromAlgebraic("d5")!!))

        val pinned = ChessGameState.fromFEN("4k3/8/8/K2pP2r/8/8/8/8 w - d6 0 1")!!
        assertNull(pinned.applying(ep))
    }

    @Test
    fun pawnPromotionSupportsAllFourPieces() {
        val state = ChessGameState.fromFEN("4k3/P7/8/8/8/8/8/4K3 w - - 0 1")!!
        assertEquals(4, state.legalMovesFrom(ChessSquare.fromAlgebraic("a7")!!).size)
        val after = state.applying(ChessMove.fromUci("a7a8q")!!)!!
        assertEquals(ChessPiece(ChessColor.WHITE, ChessPieceType.QUEEN), after.pieceAt(ChessSquare.fromAlgebraic("a8")!!))
        assertEquals("a8=Q+", after.moveHistory.last().san)
    }

    @Test
    fun stalemateInsufficientMaterialAndFideTimeoutDraw() {
        val stale = ChessGameState.fromFEN("7k/5K2/6Q1/8/8/8/8/8 b - - 0 1")!!
        assertTrue(stale.legalMoves().isEmpty())
        assertFalse(stale.isInCheck(ChessColor.BLACK))

        val insuff = ChessGameState.fromFEN("4k3/8/8/2b5/8/4B3/8/4K3 w - - 0 1")!!
        assertTrue(insuff.isInsufficientMaterial())

        val oppositeColourBishops = ChessGameState.fromFEN("4k3/8/8/8/8/8/8/KB2B3 w - - 0 1")!!
        assertFalse(oppositeColourBishops.isInsufficientMaterial())
        val promoted = ChessGameState.fromFEN("8/1P5k/8/8/8/8/8/K1B5 w - - 0 1")!!
            .applying(ChessMove.fromUci("b7b8b")!!)!!
        assertTrue(promoted.isInsufficientMaterial())
        assertTrue(promoted.outcome is ChessGameOutcome.Draw)

        val loneKing = ChessGameState.fromFEN("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1")!!
        assertEquals(
            ChessGameOutcome.Draw(ChessTerminationReason.TIMEOUT_INSUFFICIENT_MATERIAL),
            loneKing.timedOut(ChessColor.WHITE).outcome
        )
    }

    @Test
    fun fideEloRegulations() {
        val newPlayer = FideCategoryStats(rating = 1400, gamesPlayed = 0, peakRating = 1400)
        assertEquals(40, FideRatingCalculator.kFactor(1400, 0, 1400))

        val win = FideRatingCalculator.calculateUpdate(newPlayer, 1400, 1.0)
        assertEquals(20, win.delta)
        assertEquals(1420, win.newRating)

        val loss = FideRatingCalculator.calculateUpdate(newPlayer, 1400, 0.0)
        assertEquals(1400, loss.newRating)

        assertEquals(20, FideRatingCalculator.kFactor(1850, 35, 1900))
        assertEquals(10, FideRatingCalculator.kFactor(2350, 80, 2410))

        val e1800 = FideRatingCalculator.expectedScore(1400, 1800)
        val e2400 = FideRatingCalculator.expectedScore(1400, 2400)
        assertTrue(abs(e1800 - e2400) < 1e-9)
    }

    @Test
    fun wireProtocolRoundtripAndDeterministicColor() {
        val msg = ChessWireMessage(
            t = ChessWireKind.INVITE,
            g = "abc12345",
            tc = 600,
            inc = 0,
            col = "r",
            elo = 1520,
            gms = 12,
            pk = 1540
        )
        val encoded = msg.encode()
        assertTrue(encoded.startsWith(ChessWireMessage.PREFIX))
        assertEquals(msg, ChessWireMessage.decode(encoded))

        // Cross-client golden v1 vectors (shared with iOS ChessProtocol.swift)
        val goldenInvite = """[BCCHESS:v1]{"t":"invite","g":"abc12345","tc":600,"inc":0,"col":"r","elo":1520,"gms":12,"pk":1540}"""
        assertEquals(msg, ChessWireMessage.decode(goldenInvite))

        val goldenMove = """[BCCHESS:v1]{"t":"move","g":"abc12345","u":"e2e4","ply":1,"ms":595000}"""
        val decodedMove = ChessWireMessage.decode(goldenMove)
        assertNotNull(decodedMove)
        assertEquals(ChessWireKind.MOVE, decodedMove!!.t)
        assertEquals("e2e4", decodedMove.u)
        assertEquals(1, decodedMove.ply)
        assertEquals(595000, decodedMove.ms)

        // Deterministic FNV-1a 32-bit color resolution ("abc12345" -> 0xcc1e83a2 -> WHITE on both iOS and Android)
        assertEquals(ChessColor.WHITE, ChessWireMessage.resolveChallengerColor(ChessColorPreference.WHITE, "abc12345"))
        assertEquals(ChessColor.BLACK, ChessWireMessage.resolveChallengerColor(ChessColorPreference.BLACK, "abc12345"))
        assertEquals(ChessColor.WHITE, ChessWireMessage.resolveChallengerColor(ChessColorPreference.RANDOM, "abc12345"))
    }

    @Test
    fun threePlusTenIsRapidUnderFideSixtyMoveEstimate() {
        assertEquals(ChessRatingCategory.RAPID, ChessTimeControl(180, 10).category)
        assertEquals(ChessRatingCategory.BLITZ, ChessTimeControl(180, 2).category)
    }

    @Test
    fun chessPacketsAreRecognizedAsControlMessages() {
        val encoded = ChessWireMessage(t = ChessWireKind.MOVE, g = "abc12345", ply = 1, u = "e2e4").encode()
        assertTrue(ChessWireMessage.isChessWireMessage(encoded))
        assertTrue(com.bitchat.android.model.ChessControlCodec.isChessWireMessage(encoded))
    }
}
