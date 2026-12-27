package com.bitchat.android.ui.chess

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.chess.ChessColor
import com.bitchat.android.chess.ChessGameState
import com.bitchat.android.chess.ChessMove
import com.bitchat.android.chess.ChessPiece
import com.bitchat.android.chess.ChessSquare

object ChessThemeColors {
    val Background = Color(0xFF1E1D1B)
    val Surface = Color(0xFF2A2825)
    val SurfaceElevated = Color(0xFF363431)
    val PrimaryGreen = Color(0xFF2E7D32) // >= 5.1:1 contrast with white text
    val LightSquare = Color(0xFFEEEED2)
    val DarkSquare = Color(0xFF769656)
    val LastMoveLight = Color(0xFFF5F682)
    val LastMoveDark = Color(0xFFBACA44)
    val SelectedSquare = Color(0xFFF6EA5A)
    val CheckRed = Color(0xFFE53935)
    val TextPrimary = Color.White
    val TextSecondary = Color(0xFFADADAD)
}

@Composable
fun ChessBoardView(
    state: ChessGameState,
    perspective: ChessColor,
    isInteractive: Boolean,
    selectedSquare: ChessSquare?,
    legalTargets: Set<ChessSquare>,
    lastMove: ChessMove?,
    onTapSquare: (ChessSquare) -> Unit,
    modifier: Modifier = Modifier
) {
    val ranks = if (perspective == ChessColor.WHITE) (7 downTo 0).toList() else (0..7).toList()
    val files = if (perspective == ChessColor.WHITE) (0..7).toList() else (7 downTo 0).toList()
    val checkedKing = if (state.isInCheck(state.activeColor)) state.kingSquare(state.activeColor) else null

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(4.dp))
    ) {
        val cellSize: Dp = maxWidth / 8f
        Column(modifier = Modifier.fillMaxSize()) {
            ranks.forEachIndexed { rowIdx, rank ->
                Row(modifier = Modifier.weight(1f)) {
                    files.forEachIndexed { colIdx, file ->
                        val sq = ChessSquare(file, rank)
                        val piece = state.pieceAt(sq)
                        val isSelected = selectedSquare == sq
                        val isLastMove = lastMove?.from == sq || lastMove?.to == sq
                        val isLegalTarget = sq in legalTargets
                        val isCheck = checkedKing == sq

                        val bg = when {
                            isSelected -> ChessThemeColors.SelectedSquare
                            isLastMove -> if (sq.isLightSquare) ChessThemeColors.LastMoveLight else ChessThemeColors.LastMoveDark
                            else -> if (sq.isLightSquare) ChessThemeColors.LightSquare else ChessThemeColors.DarkSquare
                        }
                        val coordColor = if (sq.isLightSquare) ChessThemeColors.DarkSquare else ChessThemeColors.LightSquare

                        val squareDescription = buildString {
                            append(sq.algebraic)
                            if (piece != null) {
                                append(", ")
                                append(if (piece.color == ChessColor.WHITE) "white " else "black ")
                                append(piece.type.name.lowercase())
                            } else {
                                append(", empty")
                            }
                            if (isSelected) append(", selected")
                            if (isLegalTarget) append(if (piece != null) ", legal capture" else ", legal move")
                            if (isCheck) append(", in check")
                        }

                        Box(
                            modifier = Modifier
                                .size(cellSize)
                                .background(bg)
                                .semantics { contentDescription = squareDescription }
                                .then(
                                    if (isInteractive) Modifier.clickable { onTapSquare(sq) } else Modifier
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isCheck) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            colors = listOf(ChessThemeColors.CheckRed.copy(alpha = 0.9f), Color.Transparent),
                                            center = center,
                                            radius = size.minDimension * 0.55f
                                        )
                                    )
                                }
                            }

                            if (colIdx == 0) {
                                Text(
                                    text = "${rank + 1}",
                                    color = coordColor,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(start = 2.dp, top = 1.dp)
                                )
                            }

                            if (rowIdx == 7) {
                                Text(
                                    text = "${('a' + file)}",
                                    color = coordColor,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = 2.dp, bottom = 1.dp)
                                )
                            }

                            if (piece != null) {
                                ChessPieceGlyph(piece = piece, sizeSp = (cellSize.value * 0.72f).coerceAtLeast(14f))
                            }

                            if (isLegalTarget) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    if (piece != null) {
                                        drawCircle(
                                            color = Color.Black.copy(alpha = 0.24f),
                                            radius = size.minDimension * 0.44f,
                                            style = Stroke(width = size.minDimension * 0.1f)
                                        )
                                    } else {
                                        drawCircle(
                                            color = Color.Black.copy(alpha = 0.22f),
                                            radius = size.minDimension * 0.16f
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChessPieceGlyph(piece: ChessPiece, sizeSp: Float) {
    val isWhite = piece.color == ChessColor.WHITE
    Text(
        text = piece.filledSymbol,
        style = TextStyle(
            fontSize = sizeSp.sp,
            color = if (isWhite) Color(0xFFFAFAFA) else Color(0xFF1C1C1C),
            shadow = Shadow(
                color = if (isWhite) Color.Black.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.25f),
                offset = Offset(0f, 1.5f),
                blurRadius = 2f
            )
        )
    )
}
