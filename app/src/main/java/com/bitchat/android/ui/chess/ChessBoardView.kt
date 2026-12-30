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
import androidx.compose.runtime.CompositionLocalProvider
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.chess.ChessColor
import com.bitchat.android.chess.ChessGameState
import com.bitchat.android.chess.ChessMove
import com.bitchat.android.chess.ChessPiece
import com.bitchat.android.chess.ChessPieceType
import com.bitchat.android.chess.ChessSquare

data class ChessPaletteColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val primary: Color,
    val onPrimary: Color,
    val textGreen: Color,
    val checkRed: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val onInk: Color
)

fun chessPaletteColors(palette: PaperPalette) = ChessPaletteColors(
    background = palette.paper,
    surface = palette.card,
    surfaceElevated = palette.sunken,
    primary = palette.action,
    onPrimary = palette.onAction,
    textGreen = palette.accentGreen,
    checkRed = palette.accentRed,
    textPrimary = palette.ink,
    textSecondary = palette.inkMuted,
    onInk = palette.onInk
)

object ChessThemeColors {
    val Background: Color
        @Composable get() = LocalPaperPalette.current.paper
    val Surface: Color
        @Composable get() = LocalPaperPalette.current.card
    val SurfaceElevated: Color
        @Composable get() = LocalPaperPalette.current.sunken
    val PrimaryGreen: Color
        @Composable get() = LocalPaperPalette.current.action
    val OnPrimary: Color
        @Composable get() = LocalPaperPalette.current.onAction
    val TextGreen: Color
        @Composable get() = LocalPaperPalette.current.accentGreen
    val LightSquare = Color(0xFFEEEED2)
    val DarkSquare = Color(0xFF769656)
    val LastMoveLight = Color(0xFFF5F682)
    val LastMoveDark = Color(0xFFBACA44)
    val SelectedSquare = Color(0xFFF6EA5A)
    val CheckRed: Color
        @Composable get() = LocalPaperPalette.current.accentRed
    val TextPrimary: Color
        @Composable get() = LocalPaperPalette.current.ink
    val TextSecondary: Color
        @Composable get() = LocalPaperPalette.current.inkMuted
    val OnInk: Color
        @Composable get() = LocalPaperPalette.current.onInk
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
    val checkRed = ChessThemeColors.CheckRed
    val boardRim = ChessThemeColors.TextSecondary.copy(alpha = 0.24f)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    BoxWithConstraints(
        modifier = modifier
    ) {
        val boardSide: Dp = minOf(maxWidth, maxHeight)
        val cellSize: Dp = boardSide / 8f
        Column(
            modifier = Modifier
                .size(boardSide)
                .align(Alignment.Center)
                .clip(RoundedCornerShape(6.dp))
                .border(1.dp, boardRim, RoundedCornerShape(6.dp))
        ) {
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

                        val pieceName = piece?.let {
                            val colorName = stringResource(if (it.color == ChessColor.WHITE) R.string.cd_chess_white else R.string.cd_chess_black)
                            val typeName = stringResource(
                                when (it.type) {
                                    ChessPieceType.KING -> R.string.cd_chess_king
                                    ChessPieceType.QUEEN -> R.string.cd_chess_queen
                                    ChessPieceType.ROOK -> R.string.cd_chess_rook
                                    ChessPieceType.BISHOP -> R.string.cd_chess_bishop
                                    ChessPieceType.KNIGHT -> R.string.cd_chess_knight
                                    ChessPieceType.PAWN -> R.string.cd_chess_pawn
                                }
                            )
                            stringResource(R.string.cd_chess_square_piece, sq.algebraic, colorName, typeName)
                        } ?: stringResource(R.string.cd_chess_square_empty, sq.algebraic)
                        val squareDescription = buildString {
                            append(pieceName)
                            if (isSelected) {
                                append(", ")
                                append(stringResource(R.string.cd_chess_selected))
                            }
                            if (isLegalTarget) {
                                append(", ")
                                append(stringResource(if (piece != null) R.string.cd_chess_legal_capture else R.string.cd_chess_legal_move))
                            }
                            if (isCheck) {
                                append(", ")
                                append(stringResource(R.string.cd_chess_in_check))
                            }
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
                                            colors = listOf(checkRed.copy(alpha = 0.9f), Color.Transparent),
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
}

@Composable
fun ChessPieceGlyph(piece: ChessPiece, sizeSp: Float) {
    val isWhite = piece.color == ChessColor.WHITE
    val fill = if (isWhite) Color(0xFFFAFAFA) else Color(0xFF212124)
    val stroke = if (isWhite) Color(0xFF242426) else Color(0xFFE0E0E0).copy(alpha = 0.75f)
    val detail = if (isWhite) Color(0xFF2E2E33) else Color(0xFFD9D9D9).copy(alpha = 0.6f)
    val sizeDp = (sizeSp * 1.15f).dp

    Canvas(modifier = Modifier.size(sizeDp)) {
        val s = size.minDimension
        val ox = (size.width - s) / 2f
        val oy = (size.height - s) / 2f
        fun px(x: Float) = ox + x * s
        fun py(y: Float) = oy + y * s
        val lineW = (s * 0.042f).coerceAtLeast(1.2f)

        val bodyPath = Path()
        val detailPath = Path()

        when (piece.type) {
            ChessPieceType.PAWN -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.20f), py(0.78f), px(0.80f), py(0.90f)), CornerRadius(s * 0.05f)))
                bodyPath.moveTo(px(0.28f), py(0.78f))
                bodyPath.quadraticBezierTo(px(0.36f), py(0.60f), px(0.40f), py(0.44f))
                bodyPath.lineTo(px(0.60f), py(0.44f))
                bodyPath.quadraticBezierTo(px(0.64f), py(0.60f), px(0.72f), py(0.78f))
                bodyPath.close()
                bodyPath.addRoundRect(RoundRect(Rect(px(0.34f), py(0.40f), px(0.66f), py(0.47f)), CornerRadius(s * 0.03f)))
                bodyPath.addOval(Rect(px(0.34f), py(0.14f), px(0.66f), py(0.44f)))
            }
            ChessPieceType.ROOK -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.17f), py(0.78f), px(0.83f), py(0.90f)), CornerRadius(s * 0.04f)))
                bodyPath.moveTo(px(0.24f), py(0.78f))
                bodyPath.lineTo(px(0.29f), py(0.36f))
                bodyPath.lineTo(px(0.71f), py(0.36f))
                bodyPath.lineTo(px(0.76f), py(0.78f))
                bodyPath.close()
                bodyPath.moveTo(px(0.21f), py(0.36f))
                bodyPath.lineTo(px(0.21f), py(0.14f))
                bodyPath.lineTo(px(0.35f), py(0.14f))
                bodyPath.lineTo(px(0.35f), py(0.24f))
                bodyPath.lineTo(px(0.43f), py(0.24f))
                bodyPath.lineTo(px(0.43f), py(0.14f))
                bodyPath.lineTo(px(0.57f), py(0.14f))
                bodyPath.lineTo(px(0.57f), py(0.24f))
                bodyPath.lineTo(px(0.65f), py(0.24f))
                bodyPath.lineTo(px(0.65f), py(0.14f))
                bodyPath.lineTo(px(0.79f), py(0.14f))
                bodyPath.lineTo(px(0.79f), py(0.36f))
                bodyPath.close()
                detailPath.moveTo(px(0.29f), py(0.42f))
                detailPath.lineTo(px(0.71f), py(0.42f))
            }
            ChessPieceType.KNIGHT -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.18f), py(0.78f), px(0.82f), py(0.90f)), CornerRadius(s * 0.04f)))
                bodyPath.moveTo(px(0.25f), py(0.78f))
                bodyPath.quadraticBezierTo(px(0.26f), py(0.60f), px(0.36f), py(0.46f))
                bodyPath.lineTo(px(0.22f), py(0.50f))
                bodyPath.quadraticBezierTo(px(0.16f), py(0.46f), px(0.18f), py(0.38f))
                bodyPath.lineTo(px(0.34f), py(0.22f))
                bodyPath.lineTo(px(0.36f), py(0.12f))
                bodyPath.lineTo(px(0.48f), py(0.18f))
                bodyPath.quadraticBezierTo(px(0.74f), py(0.22f), px(0.76f), py(0.48f))
                bodyPath.quadraticBezierTo(px(0.78f), py(0.64f), px(0.74f), py(0.78f))
                bodyPath.close()
                detailPath.addOval(Rect(px(0.34f), py(0.27f), px(0.40f), py(0.33f)))
            }
            ChessPieceType.BISHOP -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.18f), py(0.78f), px(0.82f), py(0.90f)), CornerRadius(s * 0.04f)))
                bodyPath.moveTo(px(0.28f), py(0.78f))
                bodyPath.quadraticBezierTo(px(0.32f), py(0.62f), px(0.34f), py(0.48f))
                bodyPath.quadraticBezierTo(px(0.28f), py(0.30f), px(0.50f), py(0.18f))
                bodyPath.quadraticBezierTo(px(0.72f), py(0.30f), px(0.66f), py(0.48f))
                bodyPath.quadraticBezierTo(px(0.68f), py(0.62f), px(0.72f), py(0.78f))
                bodyPath.close()
                bodyPath.addOval(Rect(px(0.44f), py(0.09f), px(0.56f), py(0.21f)))
                detailPath.moveTo(px(0.42f), py(0.38f))
                detailPath.lineTo(px(0.58f), py(0.28f))
            }
            ChessPieceType.QUEEN -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.16f), py(0.78f), px(0.84f), py(0.90f)), CornerRadius(s * 0.04f)))
                bodyPath.moveTo(px(0.23f), py(0.78f))
                bodyPath.lineTo(px(0.16f), py(0.28f))
                bodyPath.lineTo(px(0.34f), py(0.50f))
                bodyPath.lineTo(px(0.38f), py(0.20f))
                bodyPath.lineTo(px(0.50f), py(0.46f))
                bodyPath.lineTo(px(0.62f), py(0.20f))
                bodyPath.lineTo(px(0.66f), py(0.50f))
                bodyPath.lineTo(px(0.84f), py(0.28f))
                bodyPath.lineTo(px(0.77f), py(0.78f))
                bodyPath.close()
                listOf(0.16f to 0.23f, 0.38f to 0.15f, 0.62f to 0.15f, 0.84f to 0.23f).forEach { (cx, cy) ->
                    bodyPath.addOval(Rect(px(cx - 0.05f), py(cy - 0.05f), px(cx + 0.05f), py(cy + 0.05f)))
                }
                detailPath.moveTo(px(0.26f), py(0.68f))
                detailPath.lineTo(px(0.74f), py(0.68f))
            }
            ChessPieceType.KING -> {
                bodyPath.addRoundRect(RoundRect(Rect(px(0.16f), py(0.78f), px(0.84f), py(0.90f)), CornerRadius(s * 0.04f)))
                bodyPath.addRect(Rect(px(0.46f), py(0.08f), px(0.54f), py(0.30f)))
                bodyPath.addRect(Rect(px(0.39f), py(0.14f), px(0.61f), py(0.21f)))
                bodyPath.moveTo(px(0.23f), py(0.78f))
                bodyPath.quadraticBezierTo(px(0.16f), py(0.58f), px(0.20f), py(0.40f))
                bodyPath.quadraticBezierTo(px(0.28f), py(0.26f), px(0.50f), py(0.32f))
                bodyPath.quadraticBezierTo(px(0.72f), py(0.26f), px(0.80f), py(0.40f))
                bodyPath.quadraticBezierTo(px(0.84f), py(0.58f), px(0.77f), py(0.78f))
                bodyPath.close()
                detailPath.moveTo(px(0.26f), py(0.68f))
                detailPath.lineTo(px(0.74f), py(0.68f))
            }
        }

        drawPath(path = bodyPath, color = fill, style = Fill)
        drawPath(
            path = bodyPath,
            color = stroke,
            style = Stroke(width = lineW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        if (!detailPath.isEmpty) {
            drawPath(
                path = detailPath,
                color = detail,
                style = Stroke(width = lineW * 0.9f, cap = StrokeCap.Round)
            )
        }
    }
}
