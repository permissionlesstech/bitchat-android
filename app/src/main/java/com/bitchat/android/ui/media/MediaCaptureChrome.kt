package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.CameraMode
import com.bitchat.android.ui.media.capture.CameraSession
import com.bitchat.android.ui.media.capture.CapturePhase
import com.bitchat.android.ui.media.capture.CaptureShutter
import com.bitchat.android.ui.media.capture.HoldLockTarget
import com.bitchat.android.ui.media.capture.HoldState
import com.bitchat.android.ui.media.capture.ShutterGesture
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.sheet.PaperSheetGrip
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.animatePaperColorAsState
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Precomputed geometry shared by the tray, the camera stage and the tile-to-frame morph. */
internal class CaptureLayout(
    /** The broadcast/photo frame on the camera stage. */
    val frame: Rect,
    /** The frame while a clip is looked at: smaller where its timeline would not fit below otherwise. */
    val clipFrame: Rect,
    /** Between the clip and the check, which stays where the shutter was. */
    val timeline: Rect,
    /** The camera tile inside the tray sheet, in sheet coordinates. */
    val tileInSheet: Rect,
    val sheetHeight: Float,
    val lockDistance: Float,
    val tileCorner: Float,
    val frameCorner: Float
) {
    companion object {
        fun compute(width: Float, height: Float, topInset: Float, bottomInset: Float, density: Density, withFileRow: Boolean): CaptureLayout =
            with(density) {
                val sideMargin = 10.dp.toPx()
                val topBar = 60.dp.toPx()
                val minBand = 180.dp.toPx()
                val available = (height - topInset - bottomInset - topBar - minBand).coerceAtLeast(200.dp.toPx())
                val frameWidth = min(width - 2 * sideMargin, available * 3f / 4f)
                val frameHeight = frameWidth * 4f / 3f
                val frameLeft = (width - frameWidth) / 2f
                val frameTop = topInset + topBar
                val band = height - bottomInset - (frameTop + frameHeight)
                val shutterTop = frameTop + frameHeight +
                    (band - (ShutterRowHeight + ModeRowGap + ModeRowHeight).toPx()) / 2f
                val timelineBottom = shutterTop - TimelineShutterGap.toPx()
                val timelineTop = min(
                    frameTop + frameHeight + TimelineFrameGap.toPx(),
                    timelineBottom - TimelineHeight.toPx()
                )
                val clipHeight = timelineTop - TimelineFrameGap.toPx() - frameTop
                val clipWidth = clipHeight * 3f / 4f
                val clipLeft = (width - clipWidth) / 2f
                val pad = PaperSpacing.Screen.toPx()
                val gap = 8.dp.toPx()
                val header = TRAY_HEADER.toPx()
                val row = TRAY_ROW.toPx()
                val fileRow = if (withFileRow) gap + TRAY_FILE_ROW.toPx() else 0f
                val tileWidth = (width - 2 * pad - gap) * TILE_WEIGHT / (TILE_WEIGHT + 1f)
                CaptureLayout(
                    frame = Rect(frameLeft, frameTop, frameLeft + frameWidth, frameTop + frameHeight),
                    clipFrame = Rect(clipLeft, frameTop, clipLeft + clipWidth, frameTop + clipHeight),
                    timeline = Rect(sideMargin, timelineTop, width - sideMargin, timelineTop + TimelineHeight.toPx()),
                    tileInSheet = Rect(pad, header, pad + tileWidth, header + row),
                    sheetHeight = header + row + fileRow + TRAY_BOTTOM.toPx() + bottomInset,
                    lockDistance = width / 2f - 28.dp.toPx() - 26.dp.toPx(),
                    tileCorner = 16.dp.toPx(),
                    frameCorner = 22.dp.toPx()
                )
            }
    }
}

internal val TRAY_HEADER = 26.dp
internal val TRAY_ROW = 184.dp
internal val TRAY_FILE_ROW = 56.dp
internal val TRAY_BOTTOM = 16.dp
internal const val TILE_WEIGHT = 1.4f

/** The gallery and the lens switch either side of the shutter. */
private val SideButtonSize = 52.dp

/** What is under the frame, the same before and after a picture is taken so that nothing jumps. */
private val ShutterRowHeight = 84.dp
private val ModeRowGap = 16.dp
private val ModeRowHeight = 48.dp

private val TimelineHeight = 44.dp
private val TimelineFrameGap = 10.dp

/** Clear of the shutter's row, whose ring begins 2dp into it. */
private val TimelineShutterGap = 8.dp

/** As wide as the shutter's ring. */
private val KeepButtonSize = 80.dp

private const val AMBIENT_DISSOLVE_MS = 400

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

/** Why there is no picture, and what the button under it says if one can help. */
internal enum class CameraProblem(@StringRes val text: Int, @StringRes val remedy: Int?) {
    NOT_ALLOWED(R.string.video_camera_permission, R.string.video_grant_camera),
    BLOCKED(R.string.composer_camera_blocked, R.string.crew_open_settings),
    UNAVAILABLE(R.string.composer_camera_unavailable, null)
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

/**
 * Blurred, dimmed copy of the scene filling the stage around the broadcast frame.
 *
 * Snapshots come faster than they dissolve, so each dissolve runs to its end before the latest
 * snapshot starts the next one. The one being replaced stays solid underneath: fading it out as well
 * would let the black through and make the backdrop pulse with every snapshot.
 */
@Composable
internal fun AmbientBackdrop(session: CameraSession, modifier: Modifier = Modifier) {
    var settled by remember { mutableStateOf<ImageBitmap?>(null) }
    var arriving by remember { mutableStateOf<ImageBitmap?>(null) }
    val arrival = remember { Animatable(0f) }
    LaunchedEffect(session) {
        session.ambient.filterNotNull().collect { snapshot ->
            settled = arriving
            arriving = snapshot
            arrival.snapTo(0f)
            arrival.animateTo(1f, tween(AMBIENT_DISSOLVE_MS, easing = LinearEasing))
        }
    }
    Box(modifier = modifier.background(ViewerBackdrop)) {
        Box(
            Modifier
                .fillMaxSize()
                .blur(56.dp, BlurredEdgeTreatment.Rectangle)
        ) {
            settled?.let { AmbientSnapshot(it) }
            arriving?.let { AmbientSnapshot(it, Modifier.graphicsLayer { alpha = arrival.value }) }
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

@Composable
private fun AmbientSnapshot(bitmap: ImageBitmap, modifier: Modifier = Modifier) {
    Image(
        bitmap = bitmap,
        contentDescription = null,
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.Low
    )
}

/** Breathing live color: red, or amber while the mesh is shedding frames. Read only while drawing. */
@Composable
private fun rememberLiveGlow(weak: Boolean): Pair<State<Color>, State<Float>> {
    val palette = LocalPaperPalette.current
    val color = animatePaperColorAsState(
        targetValue = if (weak) palette.accentOrange else palette.accentRed,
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
    cameraProblem: CameraProblem?,
    recordingLive: Boolean,
    startedAt: Long,
    weakLink: Boolean,
    frameCorner: Dp,
    showLiveSwitch: Boolean,
    wantsLive: Boolean,
    showQuality: Boolean,
    quality: LiveVideoQuality,
    showClipReason: Boolean,
    /** Why a video will be a clip rather than a stream. */
    clipReason: String,
    processingLabel: Int,
    onWantsLive: (Boolean) -> Unit,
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

        if (cameraProblem != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                PaperHeroIcon(icon = PaperIcons.Camera, tint = ViewerContent.copy(alpha = 0.7f))
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(cameraProblem.text),
                    color = ViewerContent.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (cameraProblem.remedy != null) {
                    Spacer(Modifier.height(16.dp))
                    PaperButton(text = stringResource(cameraProblem.remedy), onClick = onGrantCamera)
                }
            }
        }

        AnimatedVisibility(
            visible = showLiveSwitch,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            LiveSwitch(checked = wantsLive, onCheckedChange = onWantsLive)
        }

        AnimatedVisibility(
            visible = showQuality,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = AboveLiveSwitch)
        ) {
            PaperSegmented(
                options = LiveVideoQuality.entries.filter { it.isLivePreset },
                selected = quality,
                onSelect = onQuality,
                label = { stringResource(it.labelRes()) },
                modifier = Modifier.width(264.dp)
            )
        }

        // In the place of the quality, which only a stream has.
        AnimatedVisibility(
            visible = showClipReason,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 14.dp, end = 14.dp, bottom = AboveLiveSwitch)
        ) {
            PicturePill(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Text(
                    text = clipReason,
                    color = ViewerContent,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center
                )
            }
        }

        AnimatedVisibility(
            visible = phase == CapturePhase.FINISHING || phase == CapturePhase.PROCESSING,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(targetScale = 0.92f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            PicturePill(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                CircularProgressIndicator(color = ViewerContent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Text(text = stringResource(processingLabel), color = ViewerContent, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private val AboveLiveSwitch = 14.dp + 48.dp + 10.dp

/** Off until the user asks for it: nothing goes out while a video is recorded unless this is on. */
@Composable
private fun LiveSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .height(48.dp)
            .clip(PaperShapes.Pill)
            .background(PictureScrim)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.video_live_broadcast),
            style = MaterialTheme.typography.labelLarge,
            color = ViewerContent
        )
        PaperSwitch(
            checked = checked,
            onCheckedChange = null,
            checkedColor = palette.accentRed,
            onCheckedColor = palette.onAccentRed
        )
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
    val palette = LocalPaperPalette.current
    PicturePill(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)) {
        PaperDot(color = palette.accentRed, size = 7.dp, modifier = Modifier.graphicsLayer { alpha = dotAlpha })
        Spacer(Modifier.width(7.dp))
        if (live) {
            Text(text = stringResource(R.string.video_live_badge), style = PaperType.monoSection, color = ViewerContent)
            Spacer(Modifier.width(6.dp))
        }
        val text = if (live) {
            formatVideoDuration(elapsed)
        } else {
            val remaining = (LiveVideoLimits.MAX_CLIP_DURATION_MS - elapsed).coerceAtLeast(0L)
            "${formatVideoDuration(elapsed)} · -${formatVideoDuration(remaining + 999)}"
        }
        Text(text = text, style = PaperType.monoValue, color = ViewerContent)
        AnimatedVisibility(visible = weak) {
            Text(
                text = " · " + stringResource(R.string.video_weak_signal),
                style = PaperType.monoValue,
                color = palette.accentOrange
            )
        }
    }
}

@Composable
internal fun StageChrome(
    geometry: CaptureLayout,
    heightPx: Float,
    recipient: String,
    topInset: Float,
    bottomInset: Float,
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    holdProgress: Float,
    videoEnabled: Boolean,
    /** The shutter starts a live stream. */
    goesLive: Boolean,
    micOn: Boolean,
    captureHasAudio: Boolean,
    clipProgress: Float,
    flipTurns: Float,
    keepingDraft: Boolean,
    hasCamera: Boolean,
    onBack: () -> Unit,
    onMic: () -> Unit,
    onFlip: () -> Unit,
    onGallery: () -> Unit,
    onMode: (CameraMode) -> Unit,
    onShutter: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit,
    onRetake: () -> Unit,
    onKeep: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val idle = phase == CapturePhase.IDLE
    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val reviewing = phase == CapturePhase.REVIEW
    Box(modifier = modifier) {
        // Top bar: close on the left, who gets the picture in the middle, microphone on the right
        // for video. A live stream is seen at once, so its recipient stays in view.
        Box(
            modifier = Modifier
                .offset { IntOffset(0, topInset.roundToInt()) }
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp + ViewerButtonSize + 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = recipient,
                style = MaterialTheme.typography.titleSmall,
                color = ViewerContent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier
                .offset { IntOffset(0, topInset.roundToInt()) }
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(visible = idle || reviewing, enter = fadeIn(), exit = fadeOut()) {
                ViewerButton(icon = PaperIcons.Close, contentDescription = stringResource(R.string.cd_close), onClick = onBack)
            }
            Spacer(Modifier.weight(1f))
            val showMic = (idle && mode == CameraMode.VIDEO) || (recording && captureHasAudio)
            AnimatedVisibility(visible = showMic, enter = fadeIn(), exit = fadeOut()) {
                ViewerButton(
                    icon = if (micOn) PaperIcons.Mic else PaperIcons.MicOff,
                    contentDescription = stringResource(if (micOn) R.string.cd_mute else R.string.cd_unmute),
                    onClick = onMic,
                    tint = if (micOn) ViewerContent else LocalPaperPalette.current.accentRed
                )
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
                    ReviewControls(keeping = keepingDraft, onRetake = onRetake, onKeep = onKeep)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ShutterRow(
                            mode = mode,
                            phase = phase,
                            hold = hold,
                            holdProgress = holdProgress,
                            liveLabel = if (goesLive) stringResource(R.string.video_live_badge) else null,
                            clipProgress = clipProgress,
                            lockDistance = geometry.lockDistance,
                            flipTurns = flipTurns,
                            hasCamera = hasCamera,
                            onGallery = onGallery,
                            onFlip = onFlip,
                            onShutter = onShutter,
                            onHoldDrag = onHoldDrag
                        )
                        Spacer(Modifier.height(ModeRowGap))
                        Box(Modifier.height(ModeRowHeight), contentAlignment = Alignment.Center) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = idle && videoEnabled,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                            ) {
                                ModeSwitch(mode = mode, onMode = onMode)
                            }
                            // Modes cannot be switched while recording, which leaves room for this.
                            androidx.compose.animation.AnimatedVisibility(
                                visible = recording && hold == HoldState.HOLDING,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                            ) {
                                Text(
                                    text = stringResource(R.string.camera_hint_lock),
                                    color = ViewerContent.copy(alpha = 0.7f),
                                    style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    modifier = Modifier.padding(horizontal = 32.dp)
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
    hasCamera: Boolean,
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
            .height(ShutterRowHeight)
            .padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box(Modifier.size(SideButtonSize), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(
                visible = idle,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f)
            ) {
                ViewerButton(
                    icon = PaperIcons.Image,
                    contentDescription = stringResource(R.string.media_tray_gallery),
                    onClick = onGallery,
                    size = SideButtonSize
                )
            }
        }
        CaptureShutter(
            mode = mode,
            phase = phase,
            hold = hold,
            liveLabel = liveLabel,
            clipProgress = if (recording) clipArc else 0f,
            lockDistancePx = lockDistance,
            contentDescription = stringResource(if (recording) R.string.cd_stop_recording else R.string.cd_shutter),
            onGesture = onShutter,
            onHoldDrag = onHoldDrag,
            hasCamera = hasCamera
        )
        Box(Modifier.size(SideButtonSize), contentAlignment = Alignment.Center) {
            Crossfade(targetState = holding, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "rightSlot") { showLock ->
                if (showLock) {
                    HoldLockTarget(progress = holdProgress, locked = false) {
                        Icon(
                            PaperIcons.Lock,
                            contentDescription = stringResource(R.string.camera_hint_lock),
                            tint = if (holdProgress > 0.5f) ViewerBackdrop else ViewerContent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    val canFlip = hasCamera && (phase == CapturePhase.IDLE || phase == CapturePhase.RUNNING)
                    ViewerButton(
                        icon = PaperIcons.SwitchCamera,
                        contentDescription = stringResource(R.string.cd_switch_camera),
                        onClick = onFlip,
                        enabled = canFlip,
                        size = SideButtonSize,
                        modifier = Modifier.graphicsLayer { rotationZ = flipRotation }
                    )
                }
            }
        }
    }
}

/** Photo or video: the same sliding switch as the stream's quality. */
@Composable
private fun ModeSwitch(mode: CameraMode, onMode: (CameraMode) -> Unit) {
    PaperSegmented(
        options = CameraMode.entries,
        selected = mode,
        onSelect = onMode,
        label = {
            stringResource(if (it == CameraMode.PHOTO) R.string.camera_mode_photo else R.string.video_mode_clip)
        },
        modifier = Modifier.width(208.dp)
    )
}

/** Keeps the check exactly where the shutter was, with the row of modes left empty below it. */
@Composable
private fun ReviewControls(keeping: Boolean, onRetake: () -> Unit, onKeep: () -> Unit) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .padding(bottom = ModeRowGap + ModeRowHeight)
            .fillMaxWidth()
            .height(ShutterRowHeight)
            .padding(horizontal = PaperSpacing.Screen)
    ) {
        PaperButton(
            text = stringResource(R.string.cd_retake_photo),
            onClick = onRetake,
            style = PaperButtonStyle.Text,
            enabled = !keeping,
            leadingIcon = PaperIcons.RotateCcw,
            modifier = Modifier.align(Alignment.CenterStart)
        )
        Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
            PaperIconButton(
                // A check rather than the arrow: it goes above the field, where it can still be left out.
                icon = PaperIcons.Check,
                contentDescription = stringResource(R.string.cd_attach),
                onClick = onKeep,
                size = KeepButtonSize,
                iconSize = 32.dp,
                filled = true,
                enabled = !keeping,
                container = palette.action,
                tint = if (keeping) Color.Transparent else palette.onAction
            )
            if (keeping) {
                CircularProgressIndicator(color = palette.onAction, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
            }
        }
    }
}

/** Transparent, dim-free window; system bars hide while the camera fills the screen. */
@Composable
internal fun CaptureWindowEffect(immersive: Boolean, lightBars: Boolean) {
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
    LaunchedEffect(window, immersive, lightBars) {
        val target = window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(target, view).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            // Behind the tray the bars still belong to the chat and the paper sheet.
            isAppearanceLightStatusBars = lightBars && !immersive
            isAppearanceLightNavigationBars = lightBars && !immersive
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
