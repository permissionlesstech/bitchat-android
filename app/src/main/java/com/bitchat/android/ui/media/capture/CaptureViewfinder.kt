package com.bitchat.android.ui.media.capture

import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.media.ViewerBackdrop
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.flow.filterNotNull

private const val AMBIENT_DISSOLVE_MS = 400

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
