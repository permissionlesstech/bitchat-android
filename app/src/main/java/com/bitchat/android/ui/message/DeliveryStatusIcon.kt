package com.bitchat.android.ui.message

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.getStringOrFallback
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/**
 * The mark of a delivery state. Each has a shape of its own, so that it reads without its colour:
 * a clock while the message is on its way out, one check once it left, two once it arrived. Read
 * is the only one in colour. [DeliveryStatus.Failed] has a label of its own in the transcript.
 */
private fun deliveryIcon(status: DeliveryStatus): ImageVector = when (status) {
    is DeliveryStatus.Read, is DeliveryStatus.Delivered -> PaperIcons.CheckCheck
    is DeliveryStatus.Sent -> PaperIcons.Check
    is DeliveryStatus.Failed -> PaperIcons.CircleAlert
    is DeliveryStatus.Sending, is DeliveryStatus.PartiallyDelivered -> PaperIcons.Clock
}

/** Acknowledgement progress ordering, used to fire the pop only when the state advances. */
private fun deliveryCheckRank(status: DeliveryStatus): Int = when (status) {
    is DeliveryStatus.Read -> 3
    is DeliveryStatus.Delivered -> 2
    is DeliveryStatus.Failed -> 1
    else -> 0
}

@Composable
private fun deliveryStatusDescription(status: DeliveryStatus): String {
    // Subscribe to locale/configuration changes just like stringResource().
    LocalConfiguration.current
    val context = LocalContext.current
    return when (status) {
        DeliveryStatus.Sending ->
            getStringOrFallback(context, R.string.cd_delivery_sending, "Message sending")
        DeliveryStatus.Sent ->
            getStringOrFallback(context, R.string.cd_delivery_sent, "Message sent")
        is DeliveryStatus.Delivered ->
            getStringOrFallback(context, R.string.cd_delivery_delivered, "Message delivered")
        is DeliveryStatus.Read ->
            getStringOrFallback(context, R.string.cd_delivery_read, "Message read")
        is DeliveryStatus.Failed ->
            getStringOrFallback(context, R.string.cd_delivery_failed, "Message failed to send")
        is DeliveryStatus.PartiallyDelivered ->
            getStringOrFallback(
                context,
                R.string.cd_delivery_partial,
                "Message sending, ${status.reached} of ${status.total} parts delivered",
                status.reached,
                status.total,
            )
    }
}

@Composable
fun DeliveryStatusIcon(status: DeliveryStatus) {
    val statusDescription = deliveryStatusDescription(status)
    val palette = LocalPaperPalette.current
    val color by animatePaperColorAsState(
        targetValue = when (status) {
            is DeliveryStatus.Read -> palette.accentGreen
            is DeliveryStatus.Failed -> palette.accentRed
            else -> palette.inkFaint
        },
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "deliveryColor",
    )

    // Snappy micro pop when the state advances to (more) acknowledged while on screen. Keyed on
    // the rank, not the instance, because Delivered/Read carry timestamps that would retrigger it.
    // A row that scrolls into view already delivered must not pop: only a rise from the rank this
    // icon was first shown with does.
    val rank = deliveryCheckRank(status)
    var shownRank by remember { mutableIntStateOf(rank) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(rank) {
        val previous = shownRank
        shownRank = rank
        if (rank > previous && rank >= 2) {
            scale.snapTo(1.3f)
            scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 900f))
        }
    }

    Crossfade(
        targetState = deliveryIcon(status),
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "deliveryIcon",
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = statusDescription }
            // Grows with the time beside it. All states are equally wide, so a change moves nothing.
            .size(with(LocalDensity.current) { DeliveryIconSize.toDp() })
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
    ) { Icon(imageVector = it, contentDescription = null, tint = color, modifier = Modifier.fillMaxSize()) }
}

private val DeliveryIconSize = 15.sp
