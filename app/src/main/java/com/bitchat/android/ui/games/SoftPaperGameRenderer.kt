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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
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
 * Inherits Paper/Matrix Light & Dark palettes, Geist Mono labels, and WCAG contrast automatically.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoftPaperGameRenderer(
    screen: GameUiScreen,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Banners (check alerts, round reveals, win/loss notices)
        screen.banners.forEach { banner ->
            val toneColor = toneAccentColor(banner.tone, palette)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(toneColor.copy(alpha = 0.14f))
                    .border(1.dp, toneColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = banner.text,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = palette.ink
                )
            }
        }

        // Typed declarative UI blocks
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

        // Bottom action bar from script
        if (screen.actions.isNotEmpty()) {
            ActionButtonsWrap(screen.actions, onAction)
        }
    }
}

@Composable
private fun GridBoardView(block: GameUiBlock.GridBoard, onAction: (String) -> Unit) {
    val palette = LocalPaperPalette.current
    val cellMap = remember(block.cells) { block.cells.associateBy { it.row to it.col } }

    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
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
                        val bgColor = when {
                            cell.tone == UiTone.DANGER -> palette.accentRed.copy(alpha = 0.36f)
                            cell.selected -> palette.action.copy(alpha = 0.28f)
                            cell.highlighted && block.checkered -> palette.accentGreen.copy(alpha = 0.22f)
                            isDarkSquare -> palette.sunken
                            block.checkered -> palette.card
                            cell.text.isEmpty() -> palette.sunken
                            cell.tone == UiTone.SUCCESS -> palette.accentGreen.copy(alpha = 0.26f)
                            cell.tone == UiTone.ACCENT -> palette.link.copy(alpha = 0.22f)
                            cell.tone == UiTone.WARNING -> palette.accentOrange.copy(alpha = 0.24f)
                            else -> palette.card
                        }
                        val shape = if (block.checkered) RoundedCornerShape(0.dp) else RoundedCornerShape(10.dp)
                        val glyph = cell.piece?.let { chessPieceGlyph(it) } ?: cell.text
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
                                    if (!block.checkered || cell.selected) {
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
                            Text(
                                text = glyph,
                                fontSize = if (block.cols >= 8) 24.sp else 20.sp,
                                fontWeight = if (block.checkered) FontWeight.Normal else FontWeight.Bold,
                                fontFamily = if (block.checkered) null else BitchatFontFamily,
                                color = if (cell.tone == UiTone.ACCENT && glyph == "•") {
                                    palette.accentGreen
                                } else palette.ink,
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (die.highlighted) palette.accentGreen.copy(alpha = 0.14f) else palette.sunken)
                            .border(1.5.dp, borderColor, RoundedCornerShape(10.dp)),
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
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (card.selected) palette.action.copy(alpha = 0.15f) else palette.sunken)
                            .border(
                                if (card.selected) 2.dp else 1.dp,
                                if (card.selected) palette.action else palette.hairline,
                                RoundedCornerShape(8.dp)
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
                    // Concentric NEAR / WARM / FAR rings
                    drawCircle(color = palette.hairline, radius = maxR, center = center, style = ringStroke)
                    drawCircle(color = palette.hairline, radius = maxR * 0.66f, center = center, style = ringStroke)
                    drawCircle(color = palette.accentGreen.copy(alpha = 0.55f), radius = maxR * 0.33f, center = center, style = ringStroke)
                    // Self dot in center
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
                .padding(horizontal = 12.dp, vertical = 10.dp),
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

private fun chessPieceGlyph(code: String): String = when (code) {
    "K" -> "♔"
    "Q" -> "♕"
    "R" -> "♖"
    "B" -> "♗"
    "N" -> "♘"
    "P" -> "♙"
    "k" -> "♚"
    "q" -> "♛"
    "r" -> "♜"
    "b" -> "♝"
    "n" -> "♞"
    "p" -> "♟"
    else -> code
}

private fun dieUnicode(value: Int): String = when (value) {
    1 -> "⚀"
    2 -> "⚁"
    3 -> "⚂"
    4 -> "⚃"
    5 -> "⚄"
    6 -> "⚅"
    else -> "?"
}
