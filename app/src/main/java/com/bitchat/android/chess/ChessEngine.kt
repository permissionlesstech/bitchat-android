package com.bitchat.android.chess

import kotlin.math.abs

enum class ChessColor(val code: String) {
    WHITE("w"),
    BLACK("b");

    val opposite: ChessColor
        get() = if (this == WHITE) BLACK else WHITE

    companion object {
        fun fromCode(code: String?): ChessColor? = entries.firstOrNull { it.code == code }
    }
}

enum class ChessPieceType(val code: String, val materialValue: Int, val sanLetter: String) {
    KING("k", 0, "K"),
    QUEEN("q", 9, "Q"),
    ROOK("r", 5, "R"),
    BISHOP("b", 3, "B"),
    KNIGHT("n", 3, "N"),
    PAWN("p", 1, "");

    companion object {
        val promotionChoices: List<ChessPieceType> = listOf(QUEEN, ROOK, BISHOP, KNIGHT)
        fun fromCode(code: String?): ChessPieceType? = entries.firstOrNull { it.code == code }
    }
}

data class ChessPiece(val color: ChessColor, val type: ChessPieceType) {
    val fenChar: Char
        get() = if (color == ChessColor.WHITE) type.code[0].uppercaseChar() else type.code[0]

    val unicodeSymbol: String
        get() = when (color) {
            ChessColor.WHITE -> when (type) {
                ChessPieceType.KING -> "♔"
                ChessPieceType.QUEEN -> "♕"
                ChessPieceType.ROOK -> "♖"
                ChessPieceType.BISHOP -> "♗"
                ChessPieceType.KNIGHT -> "♘"
                ChessPieceType.PAWN -> "♙"
            }
            ChessColor.BLACK -> when (type) {
                ChessPieceType.KING -> "♚"
                ChessPieceType.QUEEN -> "♛"
                ChessPieceType.ROOK -> "♜"
                ChessPieceType.BISHOP -> "♝"
                ChessPieceType.KNIGHT -> "♞"
                ChessPieceType.PAWN -> "♟"
            }
        }

    val filledSymbol: String
        get() = when (type) {
            ChessPieceType.KING -> "♚"
            ChessPieceType.QUEEN -> "♛"
            ChessPieceType.ROOK -> "♜"
            ChessPieceType.BISHOP -> "♝"
            ChessPieceType.KNIGHT -> "♞"
            ChessPieceType.PAWN -> "♟"
        }

    companion object {
        fun fromFEN(ch: Char): ChessPiece? {
            val color = if (ch.isUpperCase()) ChessColor.WHITE else ChessColor.BLACK
            val type = ChessPieceType.fromCode(ch.lowercaseChar().toString()) ?: return null
            return ChessPiece(color, type)
        }
    }
}

data class ChessSquare(val file: Int, val rank: Int) {
    val index: Int get() = rank * 8 + file
    val isLightSquare: Boolean get() = (file + rank) % 2 == 1
    val algebraic: String get() = "${('a' + file)}${('1' + rank)}"

    companion object {
        fun of(file: Int, rank: Int): ChessSquare? =
            if (file in 0..7 && rank in 0..7) ChessSquare(file, rank) else null

        fun fromAlgebraic(str: String): ChessSquare? {
            val s = str.lowercase()
            if (s.length != 2) return null
            val f = s[0] - 'a'
            val r = s[1] - '1'
            return of(f, r)
        }
    }
}

data class ChessMove(
    val from: ChessSquare,
    val to: ChessSquare,
    val promotion: ChessPieceType? = null
) {
    val uci: String get() = "${from.algebraic}${to.algebraic}${promotion?.code ?: ""}"

    companion object {
        fun fromUci(uci: String): ChessMove? {
            val s = uci.trim().lowercase()
            if (s.length != 4 && s.length != 5) return null
            val from = ChessSquare.fromAlgebraic(s.substring(0, 2)) ?: return null
            val to = ChessSquare.fromAlgebraic(s.substring(2, 4)) ?: return null
            val promo = if (s.length == 5) {
                when (s[4]) {
                    'q' -> ChessPieceType.QUEEN
                    'r' -> ChessPieceType.ROOK
                    'b' -> ChessPieceType.BISHOP
                    'n' -> ChessPieceType.KNIGHT
                    else -> return null
                }
            } else null
            return ChessMove(from, to, promo)
        }
    }
}

data class CastlingRights(
    val whiteKingside: Boolean = true,
    val whiteQueenside: Boolean = true,
    val blackKingside: Boolean = true,
    val blackQueenside: Boolean = true
) {
    val fenString: String
        get() = buildString {
            if (whiteKingside) append('K')
            if (whiteQueenside) append('Q')
            if (blackKingside) append('k')
            if (blackQueenside) append('q')
        }.ifEmpty { "-" }

    companion object {
        fun fromFEN(s: String): CastlingRights = CastlingRights(
            whiteKingside = 'K' in s,
            whiteQueenside = 'Q' in s,
            blackKingside = 'k' in s,
            blackQueenside = 'q' in s
        )
    }
}

enum class ChessTerminationReason {
    CHECKMATE,
    STALEMATE,
    INSUFFICIENT_MATERIAL,
    FIFTY_MOVE_RULE,
    THREEFOLD_REPETITION,
    RESIGNATION,
    DRAW_AGREEMENT,
    TIMEOUT,
    TIMEOUT_INSUFFICIENT_MATERIAL
}

sealed class ChessGameOutcome {
    data object Ongoing : ChessGameOutcome()
    data class Win(val winner: ChessColor, val reason: ChessTerminationReason) : ChessGameOutcome()
    data class Draw(val reason: ChessTerminationReason) : ChessGameOutcome()

    val isFinished: Boolean get() = this !is Ongoing

    fun scoreFor(color: ChessColor): Double? = when (this) {
        is Ongoing -> null
        is Draw -> 0.5
        is Win -> if (winner == color) 1.0 else 0.0
    }
}

data class ChessMoveRecord(
    val ply: Int,
    val move: ChessMove,
    val san: String,
    val fenAfter: String,
    val capturedPiece: ChessPiece?
)

data class ChessGameState(
    val board: List<ChessPiece?>,
    val activeColor: ChessColor,
    val castlingRights: CastlingRights,
    val enPassantTarget: ChessSquare?,
    val halfMoveClock: Int,
    val fullMoveNumber: Int,
    val moveHistory: List<ChessMoveRecord> = emptyList(),
    val positionCounts: Map<String, Int> = emptyMap(),
    val outcome: ChessGameOutcome = ChessGameOutcome.Ongoing
) {
    fun pieceAt(square: ChessSquare): ChessPiece? = board[square.index]

    fun fenBoardAndState(): String {
        val rows = (7 downTo 0).map { r ->
            buildString {
                var empty = 0
                for (f in 0..7) {
                    val p = board[r * 8 + f]
                    if (p != null) {
                        if (empty > 0) { append(empty); empty = 0 }
                        append(p.fenChar)
                    } else {
                        empty++
                    }
                }
                if (empty > 0) append(empty)
            }
        }
        val ep = enPassantTarget?.algebraic ?: "-"
        return "${rows.joinToString("/")} ${activeColor.code} ${castlingRights.fenString} $ep"
    }

    fun repetitionKey(): String {
        val rows = (7 downTo 0).map { r ->
            buildString {
                var empty = 0
                for (f in 0..7) {
                    val p = board[r * 8 + f]
                    if (p != null) {
                        if (empty > 0) { append(empty); empty = 0 }
                        append(p.fenChar)
                    } else {
                        empty++
                    }
                }
                if (empty > 0) append(empty)
            }
        }
        val ep = enPassantTarget?.takeIf { hasLegalEnPassantCapture(it) }?.algebraic ?: "-"
        return "${rows.joinToString("/")} ${activeColor.code} ${castlingRights.fenString} $ep"
    }

    private fun hasLegalEnPassantCapture(target: ChessSquare): Boolean {
        val pawnRank = if (activeColor == ChessColor.WHITE) target.rank - 1 else target.rank + 1
        if (pawnRank !in 0..7) return false
        for (df in intArrayOf(-1, 1)) {
            val pf = target.file + df
            if (pf !in 0..7) continue
            val from = ChessSquare(pf, pawnRank)
            val p = pieceAt(from)
            if (p != null && p.color == activeColor && p.type == ChessPieceType.PAWN) {
                if (!leavesKingInCheck(ChessMove(from, target), activeColor)) return true
            }
        }
        return false
    }

    fun toFEN(): String = "${fenBoardAndState()} $halfMoveClock $fullMoveNumber"

    fun kingSquare(color: ChessColor): ChessSquare? {
        for (idx in 0 until 64) {
            val p = board[idx]
            if (p != null && p.color == color && p.type == ChessPieceType.KING) {
                return ChessSquare(idx % 8, idx / 8)
            }
        }
        return null
    }

    fun isSquareAttacked(target: ChessSquare, by: ChessColor): Boolean {
        val pawnRank = if (by == ChessColor.WHITE) target.rank - 1 else target.rank + 1
        if (pawnRank in 0..7) {
            for (df in intArrayOf(-1, 1)) {
                val pf = target.file + df
                if (pf in 0..7) {
                    val p = board[pawnRank * 8 + pf]
                    if (p != null && p.color == by && p.type == ChessPieceType.PAWN) return true
                }
            }
        }
        val knightOffsets = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        for (o in knightOffsets) {
            val nf = target.file + o[0]
            val nr = target.rank + o[1]
            if (nf in 0..7 && nr in 0..7) {
                val p = board[nr * 8 + nf]
                if (p != null && p.color == by && p.type == ChessPieceType.KNIGHT) return true
            }
        }
        for (df in -1..1) {
            for (dr in -1..1) {
                if (df == 0 && dr == 0) continue
                val kf = target.file + df
                val kr = target.rank + dr
                if (kf in 0..7 && kr in 0..7) {
                    val p = board[kr * 8 + kf]
                    if (p != null && p.color == by && p.type == ChessPieceType.KING) return true
                }
            }
        }
        val ortho = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        for (d in ortho) {
            var f = target.file + d[0]
            var r = target.rank + d[1]
            while (f in 0..7 && r in 0..7) {
                val p = board[r * 8 + f]
                if (p != null) {
                    if (p.color == by && (p.type == ChessPieceType.ROOK || p.type == ChessPieceType.QUEEN)) return true
                    break
                }
                f += d[0]; r += d[1]
            }
        }
        val diag = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
        for (d in diag) {
            var f = target.file + d[0]
            var r = target.rank + d[1]
            while (f in 0..7 && r in 0..7) {
                val p = board[r * 8 + f]
                if (p != null) {
                    if (p.color == by && (p.type == ChessPieceType.BISHOP || p.type == ChessPieceType.QUEEN)) return true
                    break
                }
                f += d[0]; r += d[1]
            }
        }
        return false
    }

    fun isInCheck(color: ChessColor): Boolean {
        val k = kingSquare(color) ?: return false
        return isSquareAttacked(k, color.opposite)
    }

    fun legalMoves(): List<ChessMove> {
        if (outcome.isFinished) return emptyList()
        val result = mutableListOf<ChessMove>()
        for (idx in 0 until 64) {
            val piece = board[idx] ?: continue
            if (piece.color != activeColor) continue
            val from = ChessSquare(idx % 8, idx / 8)
            for (move in pseudoLegalMoves(from, piece)) {
                if (!leavesKingInCheck(move, activeColor)) result.add(move)
            }
        }
        return result
    }

    fun legalMovesFrom(square: ChessSquare): List<ChessMove> {
        if (outcome.isFinished) return emptyList()
        val piece = pieceAt(square) ?: return emptyList()
        if (piece.color != activeColor) return emptyList()
        return pseudoLegalMoves(square, piece).filter { !leavesKingInCheck(it, activeColor) }
    }

    private fun pseudoLegalMoves(from: ChessSquare, piece: ChessPiece): List<ChessMove> {
        val result = mutableListOf<ChessMove>()
        when (piece.type) {
            ChessPieceType.PAWN -> {
                val dir = if (piece.color == ChessColor.WHITE) 1 else -1
                val startRank = if (piece.color == ChessColor.WHITE) 1 else 6
                val promoRank = if (piece.color == ChessColor.WHITE) 7 else 0
                val one = ChessSquare.of(from.file, from.rank + dir)
                if (one != null && pieceAt(one) == null) {
                    if (one.rank == promoRank) {
                        ChessPieceType.promotionChoices.forEach { result.add(ChessMove(from, one, it)) }
                    } else {
                        result.add(ChessMove(from, one))
                        if (from.rank == startRank) {
                            val two = ChessSquare.of(from.file, from.rank + 2 * dir)
                            if (two != null && pieceAt(two) == null) result.add(ChessMove(from, two))
                        }
                    }
                }
                for (df in intArrayOf(-1, 1)) {
                    val cap = ChessSquare.of(from.file + df, from.rank + dir) ?: continue
                    val target = pieceAt(cap)
                    if (target != null && target.color != piece.color) {
                        if (cap.rank == promoRank) {
                            ChessPieceType.promotionChoices.forEach { result.add(ChessMove(from, cap, it)) }
                        } else {
                            result.add(ChessMove(from, cap))
                        }
                    } else if (enPassantTarget == cap) {
                        result.add(ChessMove(from, cap))
                    }
                }
            }
            ChessPieceType.KNIGHT -> {
                val offsets = arrayOf(
                    intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
                    intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
                )
                for (o in offsets) {
                    val to = ChessSquare.of(from.file + o[0], from.rank + o[1]) ?: continue
                    if (pieceAt(to)?.color != piece.color) result.add(ChessMove(from, to))
                }
            }
            ChessPieceType.BISHOP -> appendSliding(from, piece.color, arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1)), result)
            ChessPieceType.ROOK -> appendSliding(from, piece.color, arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1)), result)
            ChessPieceType.QUEEN -> appendSliding(
                from, piece.color,
                arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1)),
                result
            )
            ChessPieceType.KING -> {
                for (df in -1..1) {
                    for (dr in -1..1) {
                        if (df == 0 && dr == 0) continue
                        val to = ChessSquare.of(from.file + df, from.rank + dr) ?: continue
                        if (pieceAt(to)?.color != piece.color) result.add(ChessMove(from, to))
                    }
                }
                val homeRank = if (piece.color == ChessColor.WHITE) 0 else 7
                if (from.file == 4 && from.rank == homeRank && !isInCheck(piece.color)) {
                    val canKS = if (piece.color == ChessColor.WHITE) castlingRights.whiteKingside else castlingRights.blackKingside
                    if (canKS) {
                        val f1 = ChessSquare(5, homeRank)
                        val g1 = ChessSquare(6, homeRank)
                        val h1 = ChessSquare(7, homeRank)
                        if (pieceAt(f1) == null && pieceAt(g1) == null &&
                            pieceAt(h1) == ChessPiece(piece.color, ChessPieceType.ROOK) &&
                            !isSquareAttacked(f1, piece.color.opposite) &&
                            !isSquareAttacked(g1, piece.color.opposite)
                        ) {
                            result.add(ChessMove(from, g1))
                        }
                    }
                    val canQS = if (piece.color == ChessColor.WHITE) castlingRights.whiteQueenside else castlingRights.blackQueenside
                    if (canQS) {
                        val d1 = ChessSquare(3, homeRank)
                        val c1 = ChessSquare(2, homeRank)
                        val b1 = ChessSquare(1, homeRank)
                        val a1 = ChessSquare(0, homeRank)
                        if (pieceAt(d1) == null && pieceAt(c1) == null && pieceAt(b1) == null &&
                            pieceAt(a1) == ChessPiece(piece.color, ChessPieceType.ROOK) &&
                            !isSquareAttacked(d1, piece.color.opposite) &&
                            !isSquareAttacked(c1, piece.color.opposite)
                        ) {
                            result.add(ChessMove(from, c1))
                        }
                    }
                }
            }
        }
        return result
    }

    private fun appendSliding(from: ChessSquare, color: ChessColor, dirs: Array<IntArray>, out: MutableList<ChessMove>) {
        for (d in dirs) {
            var f = from.file + d[0]
            var r = from.rank + d[1]
            while (f in 0..7 && r in 0..7) {
                val to = ChessSquare(f, r)
                val target = pieceAt(to)
                if (target != null) {
                    if (target.color != color) out.add(ChessMove(from, to))
                    break
                } else {
                    out.add(ChessMove(from, to))
                }
                f += d[0]; r += d[1]
            }
        }
    }

    private fun applyBoardOnly(move: ChessMove): Pair<List<ChessPiece?>, ChessPiece?> {
        val nextBoard = board.toMutableList()
        val moving = nextBoard[move.from.index] ?: return nextBoard to null
        var captured = nextBoard[move.to.index]

        if (moving.type == ChessPieceType.PAWN && enPassantTarget == move.to && captured == null) {
            val capRank = if (moving.color == ChessColor.WHITE) move.to.rank - 1 else move.to.rank + 1
            val capIdx = capRank * 8 + move.to.file
            captured = nextBoard[capIdx]
            nextBoard[capIdx] = null
        }

        if (moving.type == ChessPieceType.KING && abs(move.to.file - move.from.file) == 2) {
            val rank = move.from.rank
            if (move.to.file == 6) {
                nextBoard[rank * 8 + 5] = nextBoard[rank * 8 + 7]
                nextBoard[rank * 8 + 7] = null
            } else if (move.to.file == 2) {
                nextBoard[rank * 8 + 3] = nextBoard[rank * 8 + 0]
                nextBoard[rank * 8 + 0] = null
            }
        }

        nextBoard[move.from.index] = null
        nextBoard[move.to.index] = ChessPiece(moving.color, move.promotion ?: moving.type)
        return nextBoard to captured
    }

    private fun leavesKingInCheck(move: ChessMove, mover: ChessColor): Boolean {
        val (nextBoard, _) = applyBoardOnly(move)
        return copy(board = nextBoard).isInCheck(mover)
    }

    fun applying(move: ChessMove): ChessGameState? {
        if (outcome.isFinished) return null
        val allLegal = legalMoves()
        if (move !in allLegal) return null
        val moving = pieceAt(move.from) ?: return null

        val sanBase = formatSANBase(move, moving, allLegal)
        val (nextBoard, captured) = applyBoardOnly(move)

        var cr = castlingRights
        if (moving.type == ChessPieceType.KING) {
            cr = if (moving.color == ChessColor.WHITE) {
                cr.copy(whiteKingside = false, whiteQueenside = false)
            } else {
                cr.copy(blackKingside = false, blackQueenside = false)
            }
        }
        fun revokeRook(sq: ChessSquare) {
            if (sq.file == 0 && sq.rank == 0) cr = cr.copy(whiteQueenside = false)
            if (sq.file == 7 && sq.rank == 0) cr = cr.copy(whiteKingside = false)
            if (sq.file == 0 && sq.rank == 7) cr = cr.copy(blackQueenside = false)
            if (sq.file == 7 && sq.rank == 7) cr = cr.copy(blackKingside = false)
        }
        revokeRook(move.from)
        revokeRook(move.to)

        val nextEp = if (moving.type == ChessPieceType.PAWN && abs(move.to.rank - move.from.rank) == 2) {
            ChessSquare(move.from.file, (move.from.rank + move.to.rank) / 2)
        } else null

        val nextHalf = if (moving.type == ChessPieceType.PAWN || captured != null) 0 else halfMoveClock + 1
        val nextFull = if (activeColor == ChessColor.BLACK) fullMoveNumber + 1 else fullMoveNumber

        var next = copy(
            board = nextBoard,
            activeColor = activeColor.opposite,
            castlingRights = cr,
            enPassantTarget = nextEp,
            halfMoveClock = nextHalf,
            fullMoveNumber = nextFull
        )

        val key = next.repetitionKey()
        val nextCounts = positionCounts.toMutableMap()
        nextCounts[key] = (nextCounts[key] ?: 0) + 1
        next = next.copy(positionCounts = nextCounts)

        val oppMoves = next.legalMoves()
        val oppInCheck = next.isInCheck(next.activeColor)
        var suffix = ""
        val nextOutcome: ChessGameOutcome = when {
            oppMoves.isEmpty() && oppInCheck -> {
                suffix = "#"
                ChessGameOutcome.Win(activeColor, ChessTerminationReason.CHECKMATE)
            }
            oppMoves.isEmpty() -> ChessGameOutcome.Draw(ChessTerminationReason.STALEMATE)
            else -> {
                if (oppInCheck) suffix = "+"
                when {
                    next.isInsufficientMaterial() -> ChessGameOutcome.Draw(ChessTerminationReason.INSUFFICIENT_MATERIAL)
                    next.halfMoveClock >= 100 -> ChessGameOutcome.Draw(ChessTerminationReason.FIFTY_MOVE_RULE)
                    (nextCounts[key] ?: 0) >= 3 -> ChessGameOutcome.Draw(ChessTerminationReason.THREEFOLD_REPETITION)
                    else -> ChessGameOutcome.Ongoing
                }
            }
        }

        val record = ChessMoveRecord(
            ply = moveHistory.size + 1,
            move = move,
            san = sanBase + suffix,
            fenAfter = next.toFEN(),
            capturedPiece = captured
        )
        return next.copy(
            moveHistory = moveHistory + record,
            outcome = nextOutcome
        )
    }

    private fun formatSANBase(move: ChessMove, moving: ChessPiece, allLegal: List<ChessMove>): String {
        if (moving.type == ChessPieceType.KING && abs(move.to.file - move.from.file) == 2) {
            return if (move.to.file == 6) "O-O" else "O-O-O"
        }
        val isEp = moving.type == ChessPieceType.PAWN && enPassantTarget == move.to && pieceAt(move.to) == null
        val isCapture = pieceAt(move.to) != null || isEp
        return buildString {
            if (moving.type == ChessPieceType.PAWN) {
                if (isCapture) {
                    append(move.from.algebraic[0])
                    append('x')
                }
                append(move.to.algebraic)
                if (move.promotion != null) append("=${move.promotion.sanLetter}")
            } else {
                append(moving.type.sanLetter)
                val ambiguous = allLegal.filter { other ->
                    other.from != move.from && other.to == move.to && pieceAt(other.from)?.type == moving.type
                }
                if (ambiguous.isNotEmpty()) {
                    val sameFile = ambiguous.any { it.from.file == move.from.file }
                    val sameRank = ambiguous.any { it.from.rank == move.from.rank }
                    when {
                        !sameFile -> append(move.from.algebraic[0])
                        !sameRank -> append(move.from.algebraic[1])
                        else -> append(move.from.algebraic)
                    }
                }
                if (isCapture) append('x')
                append(move.to.algebraic)
            }
        }
    }

    fun isInsufficientMaterial(): Boolean {
        val whiteMinors = mutableListOf<Pair<ChessPieceType, Boolean>>()
        val blackMinors = mutableListOf<Pair<ChessPieceType, Boolean>>()
        for (idx in 0 until 64) {
            val p = board[idx] ?: continue
            if (p.type == ChessPieceType.KING) continue
            if (p.type == ChessPieceType.PAWN || p.type == ChessPieceType.ROOK || p.type == ChessPieceType.QUEEN) {
                return false
            }
            val sq = ChessSquare(idx % 8, idx / 8)
            if (p.color == ChessColor.WHITE) whiteMinors.add(p.type to sq.isLightSquare)
            else blackMinors.add(p.type to sq.isLightSquare)
        }
        val total = whiteMinors.size + blackMinors.size
        if (total <= 1) return true
        val minors = whiteMinors + blackMinors
        // Kings and bishops confined to one square colour cannot mate, whoever
        // owns the bishops and however many were promoted.
        if (minors.all { it.first == ChessPieceType.BISHOP } &&
            minors.map { it.second }.distinct().size == 1
        ) return true
        return false
    }

    fun hasMatingMaterial(winner: ChessColor): Boolean {
        val loser = winner.opposite
        val winnerBishops = mutableListOf<Boolean>()
        var winnerKnights = 0
        var loserHasKnightSupport = false // pawn, knight, bishop, or rook (not queen)
        var loserHasBishopSupport = false // pawn or knight (not rook or queen)
        val loserBishops = mutableListOf<Boolean>()

        for (idx in 0 until 64) {
            val p = board[idx] ?: continue
            if (p.type == ChessPieceType.KING) continue
            val isLight = ChessSquare(idx % 8, idx / 8).isLightSquare
            if (p.color == winner) {
                when (p.type) {
                    ChessPieceType.PAWN, ChessPieceType.ROOK, ChessPieceType.QUEEN -> return true
                    ChessPieceType.BISHOP -> winnerBishops.add(isLight)
                    ChessPieceType.KNIGHT -> winnerKnights++
                    ChessPieceType.KING -> Unit
                }
            } else if (p.color == loser) {
                when (p.type) {
                    ChessPieceType.PAWN, ChessPieceType.KNIGHT -> {
                        loserHasKnightSupport = true
                        loserHasBishopSupport = true
                    }
                    ChessPieceType.BISHOP -> {
                        loserHasKnightSupport = true
                        loserBishops.add(isLight)
                    }
                    ChessPieceType.ROOK -> {
                        loserHasKnightSupport = true
                    }
                    ChessPieceType.QUEEN, ChessPieceType.KING -> Unit
                }
            }
        }
        if (winnerKnights + winnerBishops.size == 0) return false
        if (winnerKnights >= 2 || (winnerKnights >= 1 && winnerBishops.isNotEmpty())) return true
        if (winnerBishops.size >= 2 && winnerBishops.toSet().size >= 2) return true
        if (winnerKnights == 1) return loserHasKnightSupport
        val bishopColor = winnerBishops.firstOrNull() ?: return false
        if (loserHasBishopSupport) return true
        return loserBishops.any { it != bishopColor }
    }

    fun resignedBy(loser: ChessColor): ChessGameState {
        if (outcome.isFinished) return this
        val winner = loser.opposite
        val nextOutcome = if (hasMatingMaterial(winner)) {
            ChessGameOutcome.Win(winner, ChessTerminationReason.RESIGNATION)
        } else {
            ChessGameOutcome.Draw(ChessTerminationReason.INSUFFICIENT_MATERIAL)
        }
        return copy(outcome = nextOutcome)
    }

    fun agreedDraw(): ChessGameState =
        if (outcome.isFinished) this else copy(outcome = ChessGameOutcome.Draw(ChessTerminationReason.DRAW_AGREEMENT))

    fun timedOut(loser: ChessColor): ChessGameState {
        if (outcome.isFinished) return this
        val winner = loser.opposite
        val nextOutcome = if (hasMatingMaterial(winner)) {
            ChessGameOutcome.Win(winner, ChessTerminationReason.TIMEOUT)
        } else {
            ChessGameOutcome.Draw(ChessTerminationReason.TIMEOUT_INSUFFICIENT_MATERIAL)
        }
        return copy(outcome = nextOutcome)
    }

    fun capturedPiecesBy(color: ChessColor): List<ChessPiece> =
        moveHistory.mapNotNull { rec ->
            val cap = rec.capturedPiece
            if (cap != null && cap.color != color) cap else null
        }.sortedByDescending { it.type.materialValue }

    fun materialAdvantage(color: ChessColor): Int {
        var w = 0; var b = 0
        for (p in board) {
            if (p == null) continue
            if (p.color == ChessColor.WHITE) w += p.type.materialValue else b += p.type.materialValue
        }
        return if (color == ChessColor.WHITE) w - b else b - w
    }

    companion object {
        const val INITIAL_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        fun initial(): ChessGameState = fromFEN(INITIAL_FEN)!!

        fun fromFEN(fen: String): ChessGameState? {
            val parts = fen.trim().split(Regex("\\s+"))
            if (parts.size < 4) return null
            val rows = parts[0].split("/")
            if (rows.size != 8) return null
            val board = MutableList<ChessPiece?>(64) { null }
            for ((rowIdx, rowStr) in rows.withIndex()) {
                val rank = 7 - rowIdx
                var file = 0
                for (ch in rowStr) {
                    if (ch.isDigit()) {
                        file += ch.digitToInt()
                    } else {
                        val piece = ChessPiece.fromFEN(ch) ?: return null
                        if (file >= 8) return null
                        board[rank * 8 + file] = piece
                        file++
                    }
                }
                if (file != 8) return null
            }
            val color = ChessColor.fromCode(parts[1]) ?: return null
            val cr = CastlingRights.fromFEN(parts[2])
            val ep = if (parts[3] == "-") null else ChessSquare.fromAlgebraic(parts[3])
            val half = parts.getOrNull(4)?.toIntOrNull() ?: 0
            val full = parts.getOrNull(5)?.toIntOrNull() ?: 1
            val state = ChessGameState(board, color, cr, ep, half, full)
            return state.copy(positionCounts = mapOf(state.repetitionKey() to 1))
        }
    }
}

enum class ChessAIDifficulty(val label: String, val displayRating: Int, val searchDepth: Int) {
    BEGINNER("Beginner", 800, 1),
    INTERMEDIATE("Intermediate", 1300, 2),
    ADVANCED("Advanced", 1750, 3)
}

object ChessAI {
    fun bestMove(state: ChessGameState, difficulty: ChessAIDifficulty): ChessMove? {
        val moves = state.legalMoves()
        if (moves.isEmpty()) return null
        if (difficulty == ChessAIDifficulty.BEGINNER && moves.size > 1 && (0..2).random() == 0) {
            return moves.random()
        }
        val maximizing = state.activeColor == ChessColor.WHITE
        var best = moves[0]
        var bestScore = if (maximizing) Int.MIN_VALUE else Int.MAX_VALUE
        var alpha = Int.MIN_VALUE + 1
        var beta = Int.MAX_VALUE - 1
        for (move in orderMoves(moves, state)) {
            val next = state.applying(move) ?: continue
            val score = minimax(next, difficulty.searchDepth - 1, alpha, beta, !maximizing)
            if (maximizing) {
                if (score > bestScore) { bestScore = score; best = move }
                alpha = maxOf(alpha, bestScore)
            } else {
                if (score < bestScore) { bestScore = score; best = move }
                beta = minOf(beta, bestScore)
            }
        }
        return best
    }

    private fun orderMoves(moves: List<ChessMove>, state: ChessGameState): List<ChessMove> =
        moves.sortedWith(
            compareByDescending<ChessMove> { state.pieceAt(it.to)?.type?.materialValue ?: 0 }
                .thenByDescending { if (it.promotion != null) 1 else 0 }
        )

    private fun minimax(state: ChessGameState, depth: Int, alpha: Int, beta: Int, maximizing: Boolean): Int {
        when (val o = state.outcome) {
            is ChessGameOutcome.Win -> return if (o.winner == ChessColor.WHITE) 100_000 + depth else -100_000 - depth
            is ChessGameOutcome.Draw -> return 0
            is ChessGameOutcome.Ongoing -> Unit
        }
        if (depth <= 0) return evaluate(state)
        var a = alpha; var b = beta
        val moves = orderMoves(state.legalMoves(), state)
        return if (maximizing) {
            var value = Int.MIN_VALUE + 1
            for (m in moves) {
                val next = state.applying(m) ?: continue
                value = maxOf(value, minimax(next, depth - 1, a, b, false))
                a = maxOf(a, value)
                if (a >= b) break
            }
            value
        } else {
            var value = Int.MAX_VALUE - 1
            for (m in moves) {
                val next = state.applying(m) ?: continue
                value = minOf(value, minimax(next, depth - 1, a, b, true))
                b = minOf(b, value)
                if (b <= a) break
            }
            value
        }
    }

    private fun evaluate(state: ChessGameState): Int {
        var score = 0
        for (idx in 0 until 64) {
            val p = state.board[idx] ?: continue
            val file = idx % 8; val rank = idx / 8
            val center = if (file in 2..5 && rank in 2..5) 15 else 0
            val v = p.type.materialValue * 100 + center
            score += if (p.color == ChessColor.WHITE) v else -v
        }
        return score
    }
}
