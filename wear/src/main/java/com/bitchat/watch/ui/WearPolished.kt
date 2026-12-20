package com.bitchat.watch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.watch.ui.theme.LocalBitchatPalette

/*
 * Wear counterparts of the phone's Polished components (`core/ui/component/polished/`), sized
 * for a round watch face. The phone module is not shared with the watch, so these stay local.
 */

/**
 * A peer's avatar: their stable colour as a soft diagonal gradient with a dark initial, the
 * same recipe as the phone's `BitchatAvatar`.
 */
@Composable
internal fun PeerAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    val colors = remember(color) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color.toArgb(), hsl)
        val shifted = floatArrayOf(
            (hsl[0] + 25f) % 360f,
            (hsl[1] * 1.1f).coerceAtMost(1f),
            hsl[2] * 0.78f,
        )
        listOf(color, Color(ColorUtils.HSLToColor(shifted)))
    }
    val initialColor = if (color.luminance() > 0.35f) Color(0xFF08110C) else Color.White
    val initial = remember(name) {
        name.trim().trimStart('@', '#').firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = initialColor,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.44f).sp,
            lineHeight = (size.value * 0.5f).sp,
            maxLines = 1,
        )
    }
}

/** A round tile with a glyph on a soft wash of its semantic colour; leads list rows. */
@Composable
internal fun IconTile(
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    IconTileFrame(tint = tint, size = size, modifier = modifier) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.58f))
    }
}

@Composable
internal fun IconTile(
    painter: Painter,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
) {
    IconTileFrame(tint = tint, size = size, modifier = modifier) {
        Icon(painter = painter, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.58f))
    }
}

@Composable
private fun IconTileFrame(
    tint: Color,
    size: Dp,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** A small solid count badge; orange because unread messages are addressed to you. */
@Composable
internal fun UnreadPill(count: Int, modifier: Modifier = Modifier) {
    val description = unreadDescription(count)
    Text(
        text = if (count > 99) "99+" else "$count",
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onTertiary,
        maxLines = 1,
        modifier = modifier
            .semantics { contentDescription = description }
            .clip(CircleShape)
            .background(LocalBitchatPalette.current.accentOrange)
            .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

/** A rounded status chip with an optional live dot, e.g. "Mesh on · 3 peers". */
@Composable
internal fun StatusPill(
    text: String,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dotColor != null) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * Centered empty state: an optional glyph in a soft tile, a title and a quiet second line.
 * [text] keeps the screens' existing two-line copy: the first line becomes the title.
 */
@Composable
internal fun WearEmptyState(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val lines = text.split('\n', limit = 2)
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) {
            IconTile(icon = icon, tint = iconTint, size = 36.dp, modifier = Modifier.padding(bottom = 8.dp))
        }
        Text(
            text = lines[0],
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (lines.size > 1) {
            Text(
                text = lines[1],
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
