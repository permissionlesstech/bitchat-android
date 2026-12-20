package com.bitchat.android.core.ui.component.polished

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.bitchat.android.ui.theme.BitchatFontFamily

/**
 * A peer's avatar: their stable colour as a soft diagonal gradient with their initial.
 *
 * The initial is dark on bright (dark-theme) peer colours and white on the deeper light-theme
 * ones, so it keeps contrast in both themes without a second colour token per peer.
 */
@Composable
fun BitchatAvatar(
    name: String,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    dimmed: Boolean = false,
) {
    val colors = remember(color) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color.toArgb(), hsl)
        val shifted = floatArrayOf((hsl[0] + 25f) % 360f, (hsl[1] * 1.1f).coerceAtMost(1f), hsl[2] * 0.78f)
        color to Color(ColorUtils.HSLToColor(shifted))
    }
    val initialColor = if (color.luminance() > 0.35f) Color(0xFF08110C) else Color.White
    val initial = remember(name) {
        name.trim().trimStart('@', '#').firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                if (dimmed) {
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerHighest,
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                    )
                } else {
                    Brush.linearGradient(listOf(colors.first, colors.second))
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else initialColor,
            fontFamily = BitchatFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp,
            maxLines = 1,
        )
    }
}
