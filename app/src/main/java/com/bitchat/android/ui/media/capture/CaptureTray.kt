package com.bitchat.android.ui.media.capture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.sheet.PaperSheetGrip
import com.bitchat.android.core.ui.rememberPressScale
import com.bitchat.android.ui.media.PicturePill
import com.bitchat.android.ui.media.ViewerBackdrop
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun TraySheet(
    geometry: CaptureLayout,
    heightPx: Float,
    sheetIn: Animatable<Float, AnimationVector1D>,
    sheetDrag: Animatable<Float, AnimationVector1D>,
    progress: Animatable<Float, AnimationVector1D>,
    videoEnabled: Boolean,
    liveAvailable: Boolean,
    onGallery: () -> Unit,
    /** Null where files cannot be sent. */
    onFile: (() -> Unit)?,
    onVideo: () -> Unit,
    onDismiss: () -> Unit
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(density) { geometry.sheetHeight.toDp() })
            .offset {
                val top = heightPx - geometry.sheetHeight + (1f - sheetIn.value) * geometry.sheetHeight + sheetDrag.value
                IntOffset(0, top.roundToInt())
            }
            .graphicsLayer { alpha = (1f - progress.value * 1.6f).coerceIn(0f, 1f) }
            .clip(PaperShapes.Sheet)
            .background(palette.paper)
            .sheetEdge(palette)
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta ->
                    scope.launch { sheetDrag.snapTo((sheetDrag.value + delta).coerceAtLeast(0f)) }
                },
                onDragStopped = { velocity ->
                    if (sheetDrag.value > geometry.sheetHeight * 0.28f || velocity > 1800f) {
                        onDismiss()
                    } else {
                        sheetDrag.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 600f))
                    }
                }
            )
    ) {
        PaperSheetGrip(Modifier.height(TRAY_HEADER))
        Row(
            modifier = Modifier
                .padding(horizontal = PaperSpacing.Screen)
                .fillMaxWidth()
                .height(TRAY_ROW)
        ) {
            // Placeholder under the floating viewfinder, so the slot reads as a tile while it binds.
            Box(
                Modifier
                    .weight(TILE_WEIGHT)
                    .fillMaxHeight()
                    .clip(PaperShapes.CardSmall)
                    .background(ViewerBackdrop)
            )
            Spacer(Modifier.width(8.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrayTile(
                    icon = PaperIcons.Image,
                    title = stringResource(R.string.media_tray_gallery),
                    subtitle = stringResource(
                        if (videoEnabled) R.string.media_tray_gallery_hint else R.string.shared_media_photos
                    ),
                    onClick = onGallery,
                    modifier = Modifier.weight(1f)
                )
                if (videoEnabled) {
                    TrayTile(
                        icon = PaperIcons.Video,
                        title = stringResource(if (liveAvailable) R.string.media_tray_go_live else R.string.media_type_video),
                        subtitle = stringResource(if (liveAvailable) R.string.media_tray_live_hint else R.string.media_tray_clip_hint),
                        onClick = onVideo,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        if (onFile != null) {
            Spacer(Modifier.height(8.dp))
            TrayFileRow(onClick = onFile)
        }
    }
}

/** Tells the tray from a chat that is as black as it is. Only the top shows; the rest is off screen. */
private fun Modifier.sheetEdge(palette: PaperPalette): Modifier =
    if (!palette.useCardHairline) this else drawWithCache {
        val stroke = 1.dp.toPx()
        val radius = PaperShapes.Sheet.topStart.toPx(size, this)
        val top = Path().apply {
            moveTo(stroke / 2, size.height)
            lineTo(stroke / 2, radius)
            arcTo(Rect(stroke / 2, stroke / 2, 2 * radius, 2 * radius), 180f, 90f, false)
            lineTo(size.width - radius, stroke / 2)
            arcTo(Rect(size.width - 2 * radius, stroke / 2, size.width - stroke / 2, 2 * radius), 270f, 90f, false)
            lineTo(size.width - stroke / 2, size.height)
        }
        // Down the sides it would only frame the screen, so it runs out below the corners.
        val brush = Brush.verticalGradient(
            0f to palette.hairline, 0.5f to palette.hairline, 1f to Color.Transparent, endY = 2 * radius
        )
        onDrawWithContent {
            drawContent()
            drawPath(top, brush, style = Stroke(stroke))
        }
    }

/** One thing to attach: a bare glyph over its name, on a card of its own. */
@Composable
private fun TrayTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.97f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .paperSurface(palette, PaperShapes.CardSmall)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(icon, contentDescription = null, tint = palette.ink, modifier = Modifier.size(22.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Files are the exception among what is attached, so they get a line rather than a tile. */
@Composable
private fun TrayFileRow(onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.98f)
    Row(
        modifier = Modifier
            .padding(horizontal = PaperSpacing.Screen)
            .fillMaxWidth()
            .height(TRAY_FILE_ROW)
            .scale(scale)
            .paperSurface(palette, PaperShapes.CardSmall)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(PaperIcons.File, contentDescription = null, tint = palette.ink, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            text = stringResource(R.string.remote_media_file),
            style = MaterialTheme.typography.titleSmall,
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(PaperIcons.ChevronRight, contentDescription = null, tint = palette.inkFaint, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun TileLabel(showsCamera: Boolean, modifier: Modifier = Modifier) {
    Box(modifier = modifier.padding(10.dp)) {
        if (!showsCamera) {
            PaperHeroIcon(
                icon = PaperIcons.Camera,
                tint = ViewerContent.copy(alpha = 0.6f),
                size = PaperEmptyIconSize,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        PicturePill(
            modifier = Modifier.align(Alignment.BottomStart),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = stringResource(R.string.attach_camera),
                style = MaterialTheme.typography.labelMedium,
                color = ViewerContent
            )
        }
    }
}
