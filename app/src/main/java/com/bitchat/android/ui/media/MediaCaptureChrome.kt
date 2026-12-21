package com.bitchat.android.ui.media

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.view.WindowManager
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bitchat.android.R
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

internal val GlassFill = Color(0xFF121613).copy(alpha = 0.62f)
internal val GlassEdge = Color.White.copy(alpha = 0.10f)
internal val TileBackdrop = Color(0xFF0C0F0D)
internal val WeakAmber = Color(0xFFFFB020)

/** Precomputed geometry shared by the tray, the camera stage and the tile-to-frame morph. */
internal class CaptureLayout(
    /** The broadcast/photo frame on the camera stage. */
    val frame: Rect,
    /** The camera tile inside the tray sheet, in sheet coordinates. */
    val tileInSheet: Rect,
    val sheetHeight: Float,
    val lockDistance: Float,
    val tileCorner: Float,
    val frameCorner: Float
) {
    companion object {
        fun compute(width: Float, height: Float, topInset: Float, bottomInset: Float, density: Density): CaptureLayout =
            with(density) {
                val sideMargin = 10.dp.toPx()
                val topBar = 60.dp.toPx()
                val minBand = 180.dp.toPx()
                val available = (height - topInset - bottomInset - topBar - minBand).coerceAtLeast(200.dp.toPx())
                val frameWidth = min(width - 2 * sideMargin, available * 3f / 4f)
                val frameHeight = frameWidth * 4f / 3f
                val frameLeft = (width - frameWidth) / 2f
                val frameTop = topInset + topBar
                val pad = 12.dp.toPx()
                val gap = 8.dp.toPx()
                val header = TRAY_HEADER.toPx()
                val row = TRAY_ROW.toPx()
                val tileWidth = (width - 2 * pad - gap) * TILE_WEIGHT / (TILE_WEIGHT + 1f)
                CaptureLayout(
                    frame = Rect(frameLeft, frameTop, frameLeft + frameWidth, frameTop + frameHeight),
                    tileInSheet = Rect(pad, header, pad + tileWidth, header + row),
                    sheetHeight = header + row + TRAY_BOTTOM.toPx() + bottomInset,
                    lockDistance = width / 2f - 28.dp.toPx() - 26.dp.toPx(),
                    tileCorner = 18.dp.toPx(),
                    frameCorner = 24.dp.toPx()
                )
            }
    }
}

internal val TRAY_HEADER = 28.dp
internal val TRAY_ROW = 184.dp
internal val TRAY_BOTTOM = 16.dp
internal const val TILE_WEIGHT = 1.4f

// MARK: - Tray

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
    onVideo: () -> Unit,
    onDismiss: () -> Unit
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(with(density) { geometry.sheetHeight.toDp() })
            .offset {
                val top = heightPx - geometry.sheetHeight + (1f - sheetIn.value) * geometry.sheetHeight + sheetDrag.value
                IntOffset(0, top.roundToInt())
            }
            .graphicsLayer { alpha = (1f - progress.value * 1.6f).coerceIn(0f, 1f) }
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(colors.surface)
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(TRAY_HEADER),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.onSurface.copy(alpha = 0.22f))
            )
        }
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .fillMaxWidth()
                .height(TRAY_ROW)
        ) {
            // Placeholder under the floating viewfinder, so the slot reads as a tile while it binds.
            Box(
                Modifier
                    .weight(TILE_WEIGHT)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(18.dp))
                    .background(TileBackdrop)
            )
            Spacer(Modifier.width(8.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrayTile(
                    icon = Icons.Filled.PhotoLibrary,
                    title = stringResource(R.string.media_tray_gallery),
                    subtitle = stringResource(
                        if (videoEnabled) R.string.media_tray_gallery_hint else R.string.media_type_image
                    ),
                    accent = colors.primary,
                    onClick = onGallery,
                    modifier = Modifier.weight(1f)
                )
                if (videoEnabled) {
                    TrayTile(
                        icon = Icons.Filled.Videocam,
                        title = stringResource(if (liveAvailable) R.string.media_tray_go_live else R.string.media_type_video),
                        subtitle = stringResource(if (liveAvailable) R.string.media_tray_live_hint else R.string.media_tray_clip_hint),
                        accent = LiveRed,
                        onClick = onVideo,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrayTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 800f),
        label = "trayTileScale"
    )
    val palette = LocalBitchatPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(accent.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        }
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun TileLabel(cameraGranted: Boolean, modifier: Modifier = Modifier) {
    Box(modifier = modifier.padding(10.dp)) {
        if (!cameraGranted) {
            Icon(
                Icons.Filled.PhotoCamera,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(30.dp)
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .clip(RoundedCornerShape(50))
                .background(GlassFill)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = stringResource(R.string.media_tray_camera),
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

// MARK: - Stage

@Composable
internal fun Viewfinder(session: CameraSession, cameraGranted: Boolean, flipTurns: Float) {
    val request by session.surfaceRequest.collectAsState()
    val ambient by session.ambient.collectAsState()
    val turn by animateFloatAsState(
        targetValue = flipTurns,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS * 2, easing = FastOutSlowInEasing),
        label = "flipTurn"
    )
    // A quick dip while the lens swaps keeps the rebind from reading as a glitch.
    val dip = kotlin.math.abs(kotlin.math.sin(turn * Math.PI.toFloat()))
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val s = 1f - 0.06f * dip
                scaleX = s
                scaleY = s
            }
    ) {
        // The last ambient snapshot stands in while the camera binds or flips.
        ambient?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(28.dp, BlurredEdgeTreatment.Rectangle),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Low
            )
        }
        val current = request
        if (cameraGranted && current != null) {
            CameraXViewfinder(
                surfaceRequest = current,
                modifier = Modifier.fillMaxSize(),
                implementationMode = ImplementationMode.EMBEDDED,
                contentScale = ContentScale.Crop
            )
        }
        if (dip > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f * dip))
            )
        }
    }
}

/** Blurred, dimmed copy of the scene filling the stage around the broadcast frame. */
@Composable
internal fun AmbientBackdrop(session: CameraSession, modifier: Modifier = Modifier) {
    val ambient by session.ambient.collectAsState()
    Box(modifier = modifier.background(Color.Black)) {
        Crossfade(targetState = ambient, animationSpec = tween(300), label = "ambient") { bitmap ->
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(56.dp, BlurredEdgeTreatment.Rectangle),
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low
                )
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.55f),
                        0.5f to Color.Black.copy(alpha = 0.45f),
                        1f to Color.Black.copy(alpha = 0.78f)
                    )
                )
        )
    }
}

/** Breathing live color: red, or amber while the mesh is shedding frames. Read only while drawing. */
@Composable
private fun rememberLiveGlow(weak: Boolean): Pair<State<Color>, State<Float>> {
    val color = animateColorAsState(
        targetValue = if (weak) WeakAmber else LiveRed,
        animationSpec = tween(400),
        label = "glowColor"
    )
    val breathing = rememberInfiniteTransition(label = "glowBreath")
    val intensity = breathing.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glowIntensity"
    )
    return color to intensity
}

/** The live tell: a soft halo around the frame that turns amber when the mesh is congested. */
@Composable
internal fun RecordingGlow(frame: Rect, cornerPx: Float, weak: Boolean) {
    val (color, intensity) = rememberLiveGlow(weak)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val layers = 10
        val step = 2.6.dp.toPx()
        val tint = color.value
        val strength = intensity.value
        for (i in layers downTo 1) {
            val spread = i * step
            val alpha = 0.085f * strength * (1f - (i - 1f) / layers)
            drawRoundRect(
                color = tint.copy(alpha = alpha),
                topLeft = Offset(frame.left - spread, frame.top - spread),
                size = Size(frame.width + 2 * spread, frame.height + 2 * spread),
                cornerRadius = CornerRadius(cornerPx + spread)
            )
        }
    }
}

/** Crisp inner edge matching [RecordingGlow], drawn over the picture. */
@Composable
private fun LiveBorder(weak: Boolean, corner: Dp) {
    val (color, intensity) = rememberLiveGlow(weak)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.5.dp.toPx()
        drawRoundRect(
            color = color.value.copy(alpha = 0.55f + 0.45f * intensity.value),
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(corner.toPx() - stroke / 2),
            style = Stroke(width = stroke)
        )
    }
}

@Composable
internal fun FrameOverlays(
    phase: CapturePhase,
    cameraGranted: Boolean,
    recordingLive: Boolean,
    startedAt: Long,
    weakLink: Boolean,
    frameCorner: Dp,
    showQuality: Boolean,
    quality: LiveVideoQuality,
    processingLabel: Int,
    onQuality: (LiveVideoQuality) -> Unit,
    onGrantCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        val recording = phase == CapturePhase.RUNNING
        if (recording && recordingLive) {
            LiveBorder(weak = weakLink, corner = frameCorner)
        }
        AnimatedVisibility(
            visible = recording,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 0.9f),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
        ) {
            RecordingTimer(startedAt = startedAt, live = recordingLive, weak = weakLink)
        }

        if (!cameraGranted) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.video_camera_permission),
                    color = Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.video_grant_camera),
                    color = Color.Black,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .clickable(role = Role.Button, onClick = onGrantCamera)
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = showQuality,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            QualitySelector(quality = quality, onQuality = onQuality)
        }

        AnimatedVisibility(
            visible = phase == CapturePhase.FINISHING || phase == CapturePhase.PROCESSING,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(targetScale = 0.92f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(GlassFill)
                    .border(0.5.dp, GlassEdge, RoundedCornerShape(50))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Text(text = stringResource(processingLabel), color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun RecordingTimer(startedAt: Long, live: Boolean, weak: Boolean) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    val breathing = rememberInfiniteTransition(label = "timerDot")
    val dotAlpha by breathing.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
        label = "timerDotAlpha"
    )
    val elapsed = (now - startedAt).coerceAtLeast(0L)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(GlassFill)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(7.dp)
                .graphicsLayer { alpha = dotAlpha }
                .background(LiveRed, CircleShape)
        )
        Spacer(Modifier.width(7.dp))
        if (live) {
            Text(
                text = stringResource(R.string.video_live_badge),
                color = Color.White,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                letterSpacing = 0.8.sp
            )
            Spacer(Modifier.width(6.dp))
        }
        val text = if (live) {
            formatVideoDuration(elapsed)
        } else {
            val remaining = (LiveVideoLimits.MAX_CLIP_DURATION_MS - elapsed).coerceAtLeast(0L)
            "${formatVideoDuration(elapsed)} · -${formatVideoDuration(remaining + 999)}"
        }
        Text(text = text, color = Color.White, fontFamily = BitchatFontFamily, fontSize = 12.sp)
        AnimatedVisibility(visible = weak) {
            Text(
                text = " · " + stringResource(R.string.video_weak_signal),
                color = WeakAmber,
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun QualitySelector(quality: LiveVideoQuality, onQuality: (LiveVideoQuality) -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(GlassFill)
            .border(0.5.dp, GlassEdge, RoundedCornerShape(50))
            .padding(3.dp)
    ) {
        LiveVideoQuality.entries.filter { it.isLivePreset }.forEach { preset ->
            val selected = preset == quality
            val background by animateColorAsState(
                targetValue = if (selected) Color.White else Color.Transparent,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "qualityBg"
            )
            val foreground by animateColorAsState(
                targetValue = if (selected) Color.Black else Color.White.copy(alpha = 0.85f),
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "qualityFg"
            )
            Text(
                text = stringResource(preset.labelRes()),
                color = foreground,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(background)
                    .clickable(role = Role.RadioButton) { onQuality(preset) }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
internal fun StageChrome(
    geometry: CaptureLayout,
    heightPx: Float,
    topInset: Float,
    bottomInset: Float,
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    holdProgress: Float,
    videoEnabled: Boolean,
    liveAvailable: Boolean,
    liveUnavailableText: String,
    quality: LiveVideoQuality,
    micOn: Boolean,
    captureHasAudio: Boolean,
    clipProgress: Float,
    flipTurns: Float,
    sendingPhoto: Boolean,
    onBack: () -> Unit,
    onMic: () -> Unit,
    onFlip: () -> Unit,
    onGallery: () -> Unit,
    onMode: (CameraMode) -> Unit,
    onShutter: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit,
    onRetake: () -> Unit,
    onSendPhoto: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val idle = phase == CapturePhase.IDLE
    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val reviewing = phase == CapturePhase.REVIEW
    Box(modifier = modifier) {
        // Top bar: close on the left, microphone on the right for video.
        Row(
            modifier = Modifier
                .offset { IntOffset(0, topInset.roundToInt()) }
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(visible = idle || reviewing, enter = fadeIn(), exit = fadeOut()) {
                GlassButton(onClick = onBack, contentDescription = stringResource(R.string.cd_close), size = 44.dp) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.weight(1f))
            val showMic = (idle && mode == CameraMode.VIDEO) || (recording && captureHasAudio)
            AnimatedVisibility(visible = showMic, enter = fadeIn(), exit = fadeOut()) {
                GlassButton(
                    onClick = onMic,
                    contentDescription = stringResource(if (micOn) R.string.cd_mute else R.string.cd_unmute),
                    size = 44.dp
                ) {
                    Icon(
                        imageVector = if (micOn) Icons.Filled.Mic else Icons.Filled.MicOff,
                        contentDescription = null,
                        tint = if (micOn) Color.White else LiveRed,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Bottom band, between the frame and the bottom edge.
        val bandTop = geometry.frame.bottom
        val bandHeight = (heightPx - bottomInset - bandTop).coerceAtLeast(1f)
        Box(
            modifier = Modifier
                .offset { IntOffset(0, bandTop.roundToInt()) }
                .fillMaxWidth()
                .height(with(density) { bandHeight.toDp() }),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(targetState = reviewing, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "band") { review ->
                if (review) {
                    ReviewControls(sending = sendingPhoto, onRetake = onRetake, onSend = onSendPhoto)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ShutterRow(
                            mode = mode,
                            phase = phase,
                            hold = hold,
                            holdProgress = holdProgress,
                            liveLabel = if (videoEnabled && liveAvailable) stringResource(R.string.video_live_badge) else null,
                            clipProgress = clipProgress,
                            lockDistance = geometry.lockDistance,
                            flipTurns = flipTurns,
                            onGallery = onGallery,
                            onFlip = onFlip,
                            onShutter = onShutter,
                            onHoldDrag = onHoldDrag
                        )
                        Spacer(Modifier.height(14.dp))
                        Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = idle && videoEnabled,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                            ) {
                                ModeRail(mode = mode, onMode = onMode)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        val hint = when {
                            hold == HoldState.HOLDING && recording -> stringResource(R.string.camera_hint_lock)
                            !idle -> ""
                            mode == CameraMode.PHOTO -> if (videoEnabled) stringResource(R.string.camera_hint_hold) else ""
                            liveAvailable -> stringResource(quality.hintRes())
                            else -> liveUnavailableText
                        }
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .padding(horizontal = 32.dp),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Crossfade(targetState = hint, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "hint") { text ->
                                Text(
                                    text = text,
                                    color = Color.White.copy(alpha = 0.6f),
                                    style = MaterialTheme.typography.labelSmall,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShutterRow(
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    holdProgress: Float,
    liveLabel: String?,
    clipProgress: Float,
    lockDistance: Float,
    flipTurns: Float,
    onGallery: () -> Unit,
    onFlip: () -> Unit,
    onShutter: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit
) {
    val idle = phase == CapturePhase.IDLE
    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val holding = recording && hold == HoldState.HOLDING
    val clipArc by animateFloatAsState(clipProgress, tween(100, easing = LinearEasing), label = "clipArc")
    val flipRotation by animateFloatAsState(
        targetValue = flipTurns * 180f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS * 2, easing = FastOutSlowInEasing),
        label = "flipIcon"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(
                visible = idle,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f)
            ) {
                GlassButton(onClick = onGallery, contentDescription = stringResource(R.string.media_tray_gallery)) {
                    Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }
        CaptureShutter(
            mode = mode,
            phase = phase,
            hold = hold,
            liveLabel = liveLabel,
            clipProgress = if (recording) clipArc else 0f,
            lockDistancePx = lockDistance,
            contentDescription = stringResource(R.string.cd_shutter),
            onGesture = onShutter,
            onHoldDrag = onHoldDrag
        )
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            Crossfade(targetState = holding, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "rightSlot") { showLock ->
                if (showLock) {
                    HoldLockTarget(progress = holdProgress, locked = false) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = stringResource(R.string.camera_hint_lock),
                            tint = if (holdProgress > 0.5f) Color.Black else Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    val canFlip = phase == CapturePhase.IDLE || phase == CapturePhase.RUNNING
                    GlassButton(
                        onClick = onFlip,
                        enabled = canFlip,
                        contentDescription = stringResource(R.string.cd_switch_camera)
                    ) {
                        Icon(
                            Icons.Filled.Cameraswitch,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer { rotationZ = flipRotation }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeRail(mode: CameraMode, onMode: (CameraMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        ModeTab(text = stringResource(R.string.camera_mode_photo), selected = mode == CameraMode.PHOTO) { onMode(CameraMode.PHOTO) }
        ModeTab(text = stringResource(R.string.video_mode_clip), selected = mode == CameraMode.VIDEO) { onMode(CameraMode.VIDEO) }
    }
}

@Composable
private fun ModeTab(text: String, selected: Boolean, onClick: () -> Unit) {
    val color by animateColorAsState(
        targetValue = if (selected) Color.White else Color.White.copy(alpha = 0.5f),
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "modeTabColor"
    )
    val dot by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 700f),
        label = "modeTabDot"
    )
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = text,
            color = color,
            fontFamily = BitchatFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            letterSpacing = 1.4.sp
        )
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .size(4.dp)
                .graphicsLayer {
                    scaleX = dot
                    scaleY = dot
                }
                .background(accent, CircleShape)
        )
    }
}

@Composable
private fun ReviewControls(sending: Boolean, onRetake: () -> Unit, onSend: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .height(44.dp)
                .graphicsLayer { alpha = if (sending) 0.4f else 1f }
                .clip(RoundedCornerShape(50))
                .background(GlassFill)
                .border(0.5.dp, GlassEdge, RoundedCornerShape(50))
                .clickable(enabled = !sending, role = Role.Button, onClick = onRetake)
                .padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.cd_retake_photo), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(dampingRatio = 0.6f, stiffness = 800f), label = "sendScale")
        val sendLabel = stringResource(R.string.cd_send_photo)
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(76.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .clickable(interactionSource = interaction, indication = null, enabled = !sending, role = Role.Button, onClick = onSend)
                .semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center
        ) {
            if (sending) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
    }
}

@Composable
private fun GlassButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 52.dp,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "glassScale"
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.4f
            }
            .clip(CircleShape)
            .background(GlassFill)
            .border(0.5.dp, GlassEdge, CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) { content() }
}

/** Transparent, dim-free window; system bars hide while the camera fills the screen. */
@Composable
internal fun CaptureWindowEffect(immersive: Boolean) {
    val view = LocalView.current
    val window = remember(view) { (view.parent as? DialogWindowProvider)?.window }
    DisposableEffect(window) {
        window?.let {
            WindowCompat.setDecorFitsSystemWindows(it, false)
            it.setDimAmount(0f)
            it.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            it.setWindowAnimations(0)
        }
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(window, immersive) {
        val target = window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(target, view).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            if (immersive) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private fun LiveVideoQuality.labelRes(): Int = when (this) {
    LiveVideoQuality.LOW -> R.string.video_quality_low
    LiveVideoQuality.MEDIUM -> R.string.video_quality_medium
    LiveVideoQuality.HIGH -> R.string.video_quality_high
    LiveVideoQuality.CLIP -> R.string.video_mode_clip
}

private fun LiveVideoQuality.hintRes(): Int = when (this) {
    LiveVideoQuality.LOW -> R.string.video_quality_low_hint
    LiveVideoQuality.MEDIUM -> R.string.video_quality_medium_hint
    LiveVideoQuality.HIGH -> R.string.video_quality_high_hint
    LiveVideoQuality.CLIP -> R.string.video_quality_low_hint
}
