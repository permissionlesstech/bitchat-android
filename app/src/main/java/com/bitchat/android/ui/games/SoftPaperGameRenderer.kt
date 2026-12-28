package com.bitchat.android.ui.games

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.games.GameUiBlock
import com.bitchat.android.games.GameUiScreen
import com.bitchat.android.games.GridCell
import com.bitchat.android.games.ProximityBand
import com.bitchat.android.games.UiAction
import com.bitchat.android.games.UiActionStyle
import com.bitchat.android.games.UiTone
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlin.math.cos
import kotlin.math.sin

/**
 * Native Soft Paper Compose renderer for declarative `bitchat-js-v1` UI primitives.
 * Inherits Paper/Matrix Light & Dark palettes, Geist Mono labels, and Soft Paper surfaces.
 */
@Composable
fun SoftPaperGameRenderer(
    screen: GameUiScreen,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier,
    excludedActionIds: Set<String> = emptySet(),
    showBanners: Boolean = true
) {
    val palette = LocalPaperPalette.current
    val visibleActions = remember(screen.actions, excludedActionIds) {
        screen.actions.filterNot { it.id in excludedActionIds }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showBanners) {
            screen.banners.forEach { banner ->
                val toneColor = toneAccentColor(banner.tone, palette)
                val icon = when (banner.tone) {
                    UiTone.DANGER -> PaperIcons.CircleAlert
                    UiTone.WARNING -> PaperIcons.TriangleAlert
                    UiTone.SUCCESS -> PaperIcons.CircleCheck
                    else -> PaperIcons.Info
                }
                PaperCallout(
                    body = banner.text,
                    icon = icon,
                    iconTint = toneColor
                )
            }
        }

        screen.blocks.forEach { block ->
            when (block) {
                is GameUiBlock.GridBoard -> GridBoardView(block, onAction)
                is GameUiBlock.DiceTray -> DiceTrayView(block)
                is GameUiBlock.CardHand -> CardHandView(block, onAction)
                is GameUiBlock.ProximityRadar -> ProximityRadarView(block)
                is GameUiBlock.StatRow -> StatRowView(block)
                is GameUiBlock.TextCard -> TextCardView(block)
                is GameUiBlock.ButtonRow -> ActionButtonsWrap(block.buttons, onAction)
                is GameUiBlock.SvgSprite -> SvgSpriteView(block)
            }
        }

        if (visibleActions.isNotEmpty()) {
            ActionButtonsWrap(visibleActions, onAction)
        }
    }
}

@Composable
private fun GridBoardView(block: GameUiBlock.GridBoard, onAction: (String) -> Unit) {
    val palette = LocalPaperPalette.current
    val cellMap = remember(block.cells) { block.cells.associateBy { it.row to it.col } }
    val isLightTheme = palette.paper.luminance() > 0.5f
    val lightBoardSquare = if (isLightTheme) Color(0xFFF0EAE0) else Color(0xFF7A7369)
    val darkBoardSquare = if (isLightTheme) Color(0xFFC4B9A8) else Color(0xFF47423C)
    // Inner corner = PaperShapes.Card (22dp) minus inner card padding (8dp) = 14dp.
    val boardInnerShape = RoundedCornerShape(14.dp)

    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
                .then(if (block.checkered) Modifier.clip(boardInnerShape) else Modifier),
            verticalArrangement = Arrangement.spacedBy(if (block.checkered) 0.dp else 6.dp)
        ) {
            for (r in 0 until block.rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (block.checkered) 0.dp else 6.dp)
                ) {
                    for (c in 0 until block.cols) {
                        val cell = cellMap[r to c] ?: GridCell(r, c)
                        val isDarkSquare = block.checkered && ((r + c) % 2 == 1)
                        val baseBoardBg = if (isDarkSquare) darkBoardSquare else lightBoardSquare
                        val bgColor = when {
                            cell.tone == UiTone.DANGER -> palette.accentRed.copy(alpha = 0.55f)
                            cell.selected -> palette.accentOrange.copy(alpha = 0.48f)
                            cell.highlighted && block.checkered && cell.tone != UiTone.ACCENT ->
                                palette.accentGreen.copy(alpha = 0.28f)
                            block.checkered -> baseBoardBg
                            cell.text.isEmpty() -> palette.sunken
                            cell.tone == UiTone.SUCCESS -> palette.accentGreen.copy(alpha = 0.26f)
                            cell.tone == UiTone.ACCENT -> palette.link.copy(alpha = 0.22f)
                            cell.tone == UiTone.WARNING -> palette.accentOrange.copy(alpha = 0.24f)
                            else -> palette.card
                        }
                        val shape = if (block.checkered) RoundedCornerShape(0.dp) else PaperShapes.Well
                        val isChessPiece = cell.piece != null && isKnownChessPiece(cell.piece)
                        val isLegalMoveDot = block.checkered && cell.tone == UiTone.ACCENT && cell.piece == null && cell.text == "•"
                        val isLegalCapture = block.checkered && cell.tone == UiTone.ACCENT && cell.piece != null
                        val clickableMod = if (cell.actionPayloadJson != null) {
                            Modifier.clickable { onAction(cell.actionPayloadJson) }
                        } else Modifier

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(shape)
                                .background(bgColor)
                                .then(
                                    if (!block.checkered) {
                                        Modifier.border(
                                            width = if (cell.selected) 2.dp else 1.dp,
                                            color = if (cell.selected) palette.action else palette.hairline,
                                            shape = shape
                                        )
                                    } else Modifier
                                )
                                .then(clickableMod),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                isChessPiece -> {
                                    ChessPieceVector(
                                        code = cell.piece.orEmpty(),
                                        isCapturable = isLegalCapture,
                                        captureRingColor = palette.accentGreen,
                                        modifier = Modifier.fillMaxSize().padding(3.dp)
                                    )
                                }
                                isLegalMoveDot -> {
                                    Box(
                                        modifier = Modifier
                                            .size(11.dp)
                                            .clip(CircleShape)
                                            .background(palette.accentGreen.copy(alpha = 0.85f))
                                    )
                                }
                                else -> {
                                    Text(
                                        text = cell.piece ?: cell.text,
                                        fontSize = if (block.cols >= 8) 22.sp else 20.sp,
                                        fontWeight = if (block.checkered) FontWeight.Normal else FontWeight.Bold,
                                        fontFamily = if (block.checkered) null else BitchatFontFamily,
                                        color = palette.ink,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1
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

@Composable
private fun ChessPieceVector(
    code: String,
    isCapturable: Boolean,
    captureRingColor: Color,
    modifier: Modifier = Modifier
) {
    val isWhite = code.firstOrNull()?.isUpperCase() == true
    val spec = remember(code) { chessPieceVectorSpec(code.lowercase()) }
    val fillColor = if (isWhite) Color(0xFFFAF8F4) else Color(0xFF1A1816)
    val strokeColor = if (isWhite) Color(0xFF1A1816) else Color(0xFFEBE6DD)

    Canvas(modifier = modifier) {
        if (isCapturable) {
            drawCircle(
                color = captureRingColor.copy(alpha = 0.85f),
                radius = size.minDimension * 0.46f,
                style = Stroke(width = 3.dp.toPx())
            )
        }
        val s = size.minDimension / 45f
        scale(s, pivot = Offset.Zero) {
            drawPath(path = spec.body, color = fillColor, style = Fill)
            drawPath(
                path = spec.body,
                color = strokeColor,
                style = Stroke(
                    width = if (isWhite) 2.0f else 1.6f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
            spec.details.forEach { detail ->
                drawPath(
                    path = detail,
                    color = strokeColor,
                    style = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }
}

@Composable
private fun DiceTrayView(block: GameUiBlock.DiceTray) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = block.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.ink
                )
                if (block.verifiedCommitReveal) {
                    MonoLabel(text = "COMMIT-REVEAL", color = palette.accentGreen)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                block.dice.forEach { die ->
                    val glyph = if (die.hidden) "?" else dieUnicode(die.value)
                    val borderColor = if (die.highlighted) palette.accentGreen else palette.hairline
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(PaperShapes.Well)
                            .background(if (die.highlighted) palette.accentGreen.copy(alpha = 0.14f) else palette.sunken)
                            .border(1.dp, borderColor, PaperShapes.Well),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = glyph,
                            fontSize = 28.sp,
                            color = palette.ink,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardHandView(block: GameUiBlock.CardHand, onAction: (String) -> Unit) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MonoLabel(text = block.label, color = palette.sectionLabel)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                block.cards.forEach { card ->
                    val mod = if (card.actionPayloadJson != null) {
                        Modifier.clickable { onAction(card.actionPayloadJson) }
                    } else Modifier
                    Box(
                        modifier = Modifier
                            .size(width = 52.dp, height = 72.dp)
                            .clip(PaperShapes.Well)
                            .background(if (card.selected) palette.action.copy(alpha = 0.15f) else palette.sunken)
                            .border(
                                if (card.selected) 2.dp else 1.dp,
                                if (card.selected) palette.action else palette.hairline,
                                PaperShapes.Well
                            )
                            .then(mod),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (card.faceDown) "■" else "${card.rank}\n${card.suit}",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProximityRadarView(block: GameUiBlock.ProximityRadar) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(PaperSpacing.Card),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = block.title, style = MaterialTheme.typography.titleSmall, color = palette.ink)
            Box(
                modifier = Modifier
                    .size(210.dp)
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxR = size.minDimension / 2f - 8f
                    val ringStroke = Stroke(width = 2f)
                    drawCircle(color = palette.hairline, radius = maxR, center = center, style = ringStroke)
                    drawCircle(color = palette.hairline, radius = maxR * 0.66f, center = center, style = ringStroke)
                    drawCircle(color = palette.accentGreen.copy(alpha = 0.55f), radius = maxR * 0.33f, center = center, style = ringStroke)
                    drawCircle(color = palette.ink, radius = 6f, center = center)

                    block.targets.forEach { target ->
                        val frac = when (target.band) {
                            ProximityBand.NEAR -> 0.22f
                            ProximityBand.WARM -> 0.52f
                            ProximityBand.FAR -> 0.82f
                            ProximityBand.UNKNOWN -> 0.94f
                        }
                        val rad = Math.toRadians(target.angleDeg.toDouble())
                        val pos = Offset(
                            x = center.x + (maxR * frac * cos(rad)).toFloat(),
                            y = center.y + (maxR * frac * sin(rad)).toFloat()
                        )
                        val dotColor = when (target.band) {
                            ProximityBand.NEAR -> palette.accentGreen
                            ProximityBand.WARM -> palette.accentOrange
                            ProximityBand.FAR -> palette.link
                            ProximityBand.UNKNOWN -> palette.inkFaint
                        }
                        drawCircle(color = dotColor.copy(alpha = 0.22f), radius = 16f, center = pos)
                        drawCircle(color = dotColor, radius = if (target.isPrimary) 8f else 6f, center = pos)
                    }
                }
                MonoLabel(
                    text = "NEAR · WARM · FAR",
                    color = palette.inkFaint,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
            if (block.subtitle.isNotEmpty()) {
                Text(
                    text = block.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun StatRowView(block: GameUiBlock.StatRow) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            block.items.forEach { item ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                ) {
                    MonoLabel(text = item.label, color = palette.inkFaint)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = item.value,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = BitchatFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (item.tone == UiTone.DEFAULT) palette.ink else toneAccentColor(item.tone, palette),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TextCardView(block: GameUiBlock.TextCard) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            block.title?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.ink
                )
            }
            Text(
                text = block.body,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = if (block.monospace) BitchatFontFamily else MaterialTheme.typography.bodyMedium.fontFamily
                ),
                color = palette.inkMuted
            )
        }
    }
}

@Composable
private fun SvgSpriteView(block: GameUiBlock.SvgSprite) {
    val palette = LocalPaperPalette.current
    val parsedPaths = remember(block.paths) {
        block.paths.mapNotNull { d ->
            runCatching { PathParser().parsePathString(d).toPath() }.getOrNull()
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Canvas(modifier = Modifier.size(72.dp)) {
            val scaleFactor = size.minDimension / block.viewBoxSize
            scale(scaleFactor, pivot = Offset.Zero) {
                parsedPaths.forEach { p ->
                    drawPath(
                        path = p,
                        color = palette.ink,
                        style = Stroke(width = 2.4f, cap = StrokeCap.Round)
                    )
                }
            }
        }
        if (block.label.isNotEmpty()) {
            MonoLabel(text = block.label, color = palette.inkFaint)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionButtonsWrap(actions: List<UiAction>, onAction: (String) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        actions.forEach { act ->
            val style = when (act.style) {
                UiActionStyle.PRIMARY -> PaperButtonStyle.Primary
                UiActionStyle.SECONDARY -> PaperButtonStyle.Secondary
                UiActionStyle.TONAL -> PaperButtonStyle.Tonal
                UiActionStyle.DESTRUCTIVE -> PaperButtonStyle.Destructive
            }
            PaperButton(
                text = act.label,
                style = style,
                enabled = act.enabled,
                compact = true,
                onClick = { onAction(act.payloadJson) }
            )
        }
    }
}

private fun toneAccentColor(tone: UiTone, palette: PaperPalette): Color = when (tone) {
    UiTone.ACCENT -> palette.link
    UiTone.SUCCESS -> palette.accentGreen
    UiTone.WARNING -> palette.accentOrange
    UiTone.DANGER -> palette.accentRed
    UiTone.MUTED -> palette.inkFaint
    UiTone.DEFAULT -> palette.ink
}

private data class ChessPieceSpec(
    val body: androidx.compose.ui.graphics.Path,
    val details: List<androidx.compose.ui.graphics.Path> = emptyList()
)

private fun isKnownChessPiece(code: String): Boolean =
    code.length == 1 && code.lowercase() in setOf("k", "q", "r", "b", "n", "p")

private fun parseSvgPath(d: String): androidx.compose.ui.graphics.Path =
    PathParser().parsePathString(d).toPath()

private val chessVectorCache: Map<String, ChessPieceSpec> by lazy {
    mapOf(
        "p" to ChessPieceSpec(
            body = parseSvgPath(
                "M22.5 9 C19.5 9 17 11.5 17 14.5 C17 16.5 18.1 18.2 19.7 19.2 " +
                    "C16.8 20.8 15 24 15 27.5 C15 29.5 15.8 31.3 17.2 32.5 " +
                    "L12.5 36.5 L12.5 39.5 L32.5 39.5 L32.5 36.5 L27.8 32.5 " +
                    "C29.2 31.3 30 29.5 30 27.5 C30 24 28.2 20.8 25.3 19.2 " +
                    "C26.9 18.2 28 16.5 28 14.5 C28 11.5 25.5 9 22.5 9 Z"
            ),
            details = listOf(parseSvgPath("M15.5 36.5 L29.5 36.5"))
        ),
        "r" to ChessPieceSpec(
            body = parseSvgPath(
                "M11 9 L15.5 9 L15.5 13 L19.5 13 L19.5 9 L25.5 9 L25.5 13 " +
                    "L29.5 13 L29.5 9 L34 9 L34 17 L30.5 20 L30.5 31.5 " +
                    "L34 35 L34 39.5 L11 39.5 L11 35 L14.5 31.5 L14.5 20 L11 17 Z"
            ),
            details = listOf(
                parseSvgPath("M14.5 20 L30.5 20"),
                parseSvgPath("M14.5 31.5 L30.5 31.5"),
                parseSvgPath("M12 35.5 L33 35.5")
            )
        ),
        "n" to ChessPieceSpec(
            body = parseSvgPath(
                "M12 39.5 L33.5 39.5 L33.5 35.5 C33.5 26.5 32 16 26 11.5 " +
                    "L24 8 L21.5 10.5 C19.5 10.2 17.5 11 16 12.5 L10.5 21.5 " +
                    "L12.5 24.5 L16 23 L17.5 21 L18.5 23.5 C15.5 26 12.5 30.5 12 35.5 Z"
            ),
            details = listOf(
                parseSvgPath("M16.5 16 L18 16"),
                parseSvgPath("M13 35.5 L32.5 35.5")
            )
        ),
        "b" to ChessPieceSpec(
            body = parseSvgPath(
                "M22.5 7 C20.8 7 19.5 8.3 19.5 10 C19.5 11.1 20.1 12.1 21 12.6 " +
                    "C16.5 14.5 13.5 19.5 13.5 25 C13.5 28.5 15.2 31.2 17 32.8 " +
                    "L12 36.5 L12 39.5 L33 39.5 L33 36.5 L28 32.8 " +
                    "C29.8 31.2 31.5 28.5 31.5 25 C31.5 19.5 28.5 14.5 24 12.6 " +
                    "C24.9 12.1 25.5 11.1 25.5 10 C25.5 8.3 24.2 7 22.5 7 Z"
            ),
            details = listOf(
                parseSvgPath("M19 21 L26 21"),
                parseSvgPath("M22.5 17.5 L22.5 24.5"),
                parseSvgPath("M16.5 33 L28.5 33")
            )
        ),
        "q" to ChessPieceSpec(
            body = parseSvgPath(
                "M10.5 39.5 L11.5 34 L8.5 14.5 L14.5 25 L16.5 11.5 L20.5 24 " +
                    "L22.5 9.5 L24.5 24 L28.5 11.5 L30.5 25 L36.5 14.5 " +
                    "L33.5 34 L34.5 39.5 Z"
            ),
            details = listOf(
                parseSvgPath("M12 34 L33 34"),
                parseSvgPath("M11.5 36.8 L33.5 36.8")
            )
        ),
        "k" to ChessPieceSpec(
            body = parseSvgPath(
                "M21 5.5 L24 5.5 L24 9 L27.5 9 L27.5 12 L24 12 L24 15.5 " +
                    "C28.5 14.5 35.5 16.5 35.5 23 C35.5 27.5 32.5 31 30.5 33 " +
                    "L33 36 L33 39.5 L12 39.5 L12 36 L14.5 33 " +
                    "C12.5 31 9.5 27.5 9.5 23 C9.5 16.5 16.5 14.5 21 15.5 " +
                    "L21 12 L17.5 12 L17.5 9 L21 9 Z"
            ),
            details = listOf(
                parseSvgPath("M22.5 17 L22.5 32.5"),
                parseSvgPath("M14.5 33 L30.5 33"),
                parseSvgPath("M13 36.5 L32 36.5")
            )
        )
    )
}

private fun chessPieceVectorSpec(lowerCode: String): ChessPieceSpec =
    chessVectorCache[lowerCode] ?: chessVectorCache.getValue("p")

private fun dieUnicode(value: Int): String = when (value) {
    1 -> "⚀"
    2 -> "⚁"
    3 -> "⚂"
    4 -> "⚃"
    5 -> "⚄"
    6 -> "⚅"
    else -> "?"
}
