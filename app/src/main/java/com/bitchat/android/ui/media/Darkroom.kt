package com.bitchat.android.ui.media

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.DarkMatrixPalette
import com.bitchat.android.ui.theme.DarkPaperPalette
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlin.math.abs
import kotlinx.coroutines.launch

/*
 * Photos, the camera and video fill the screen as a darkroom in every theme: the picture sits on
 * black and the controls are translucent circles floating over it. These are the only fixed
 * colours, and they belong to the picture's backdrop rather than to the paper interface around it.
 */
internal val ViewerBackdrop = Color.Black
internal val ViewerContent = Color.White
internal val ViewerControl = Color.White.copy(alpha = 0.14f)
internal val ViewerButtonSize = 44.dp

/** Behind text and glyphs that lie on the picture itself, which may be any colour. */
internal val PictureScrim = Color.Black.copy(alpha = 0.55f)

/** The frame around the part of a clip that is kept, and what is written on it. */
internal val TrimYellow = Color(0xFFFFC83D)
internal val OnTrimYellow = Color(0xFF231900)

/** On air, recording, or a signal about to break: one strong red on every picture, in every theme. */
private val PictureRed = Color(0xFFDC2F26)

private val PaperNight = DarkPaperPalette.copy(accentRed = PictureRed, onAccentRed = Color.White)
private val MatrixNight = DarkMatrixPalette.copy(accentRed = PictureRed, onAccentRed = Color.White)

/** The night palette of the same theme: Paper stays Paper and Matrix stays Matrix. */
private val PaperPalette.night: PaperPalette
    get() = if (flatInstruments) PaperNight else MatrixNight

/** Draws [content] with the night palette, whatever the app's brightness, so the kit fits on black. */
@Composable
internal fun Darkroom(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalPaperPalette provides LocalPaperPalette.current.night,
        LocalContentColor provides ViewerContent,
        content = content
    )
}

/** A round control floating on the darkroom's black. */
@Composable
internal fun ViewerButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = ViewerButtonSize,
    iconSize: Dp = 21.dp,
    enabled: Boolean = true,
    tint: Color = ViewerContent
) {
    PaperIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        size = size,
        iconSize = iconSize,
        elevated = false,
        enabled = enabled,
        tint = tint,
        container = ViewerControl
    )
}

/** A small pill lying on the picture: a duration, the signal, a state. */
@Composable
internal fun PicturePill(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .clip(PaperShapes.Pill)
            .background(PictureScrim)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}

/** The drag that puts a full-screen picture away, up or down. */
@Stable
internal class PullToClose(
    internal val offset: Animatable<Float, AnimationVector1D>,
    internal val closeDistance: Float,
    internal val closeVelocity: Float
) {
    /** How far the picture is on its way out: 0 at rest, 1 once letting go closes the viewer. */
    val leaving: Float get() = (abs(offset.value) / closeDistance).coerceIn(0f, 1f)

    /** The black behind the picture, letting the chat through as the picture leaves. */
    val backdrop: Color get() = ViewerBackdrop.copy(alpha = 1f - 0.45f * leaving)
}

@Composable
internal fun rememberPullToClose(): PullToClose {
    val density = LocalDensity.current
    return remember(density) {
        with(density) { PullToClose(Animatable(0f), 96.dp.toPx(), 900.dp.toPx()) }
    }
}

/** Moves the picture with the finger and closes the viewer once it is let go far or fast enough. */
@Composable
internal fun Modifier.pullToClose(pull: PullToClose, enabled: Boolean = true, onClose: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    return this
        .draggable(
            enabled = enabled,
            orientation = Orientation.Vertical,
            state = rememberDraggableState { delta ->
                scope.launch { pull.offset.snapTo(pull.offset.value + delta) }
            },
            onDragStopped = { velocity ->
                if (abs(pull.offset.value) > pull.closeDistance || abs(velocity) > pull.closeVelocity) {
                    onClose()
                } else {
                    pull.offset.animateTo(0f, tween(BitchatMotion.STANDARD_MS))
                }
            }
        )
        .graphicsLayer {
            translationY = pull.offset.value
            scaleX = 1f - 0.08f * pull.leaving
            scaleY = scaleX
        }
}
