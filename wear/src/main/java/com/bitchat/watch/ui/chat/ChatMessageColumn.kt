package com.bitchat.watch.ui.chat

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.MessageRuns
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.withVerticalClearance

/** The messages of a chat, curved along the display and running under its floating controls. */
@Composable
internal fun ChatMessageColumn(
    messages: List<BitchatMessage>,
    rowKeys: List<String>,
    reactions: Map<String, List<MessageReaction>>,
    myPeerID: String,
    emptyText: String,
    onOpenImage: (String) -> Unit,
    columnState: TransformingLazyColumnState,
    /** Whether something lies over the chat; it stays where it is then. */
    isCovered: Boolean,
    scaffoldPadding: PaddingValues
) {
    val palette = LocalPaperPalette.current
    val transformationSpec = rememberTransformationSpec()
    val headerClearance = with(LocalDensity.current) {
        maxOf(40.dp, 24.dp + (14f * 1.3f).sp.toDp() / 2 + 6.dp)
    }
    // Only messages that arrive while the thread is open animate in. Rows scrolled back into
    // view are recomposed from scratch by the lazy list and must not replay their entrance.
    val knownRows = remember { rowKeys.toHashSet() }
    val reduceMotion = LocalReduceMotion.current
    val fadeSpec = if (reduceMotion) null else tween<Float>(BitchatMotion.STANDARD_MS)
    // Rows glide only when one comes or goes. A row that grows, for its reactions say, does so over
    // time by itself, and the ones below have to keep up with it.
    var settledRows by remember { mutableStateOf(rowKeys) }
    val placementSpec =
        if (reduceMotion || rowKeys == settledRows) null
        else tween<IntOffset>(BitchatMotion.STANDARD_MS)
    LaunchedEffect(rowKeys) {
        if (rowKeys == settledRows) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(2 * BitchatMotion.STANDARD_MS)) { _, _ -> }
        settledRows = rowKeys
    }
    TransformingLazyColumn(
        state = columnState,
        // The crown does not turn what is covered.
        rotaryScrollableBehavior =
            if (isCovered) null else RotaryScrollableDefaults.behavior(columnState),
        // Keep the list full-screen and geometrically unclipped. Wear's transformation
        // spec curves rows along the round display; a soft destination-alpha mask then
        // makes them fully transparent at the physical edges instead of cutting glyphs.
        modifier = Modifier
            .fillMaxSize()
            .fadesAtDisplayEdge(isScreenRound = LocalConfiguration.current.isScreenRound),
        // Arrangement.Bottom anchors short content to the bottom: the first message
        // starts just above the action bar and new messages push history upward.
        // The scroll range reserves resting space for the floating controls while the
        // full-screen viewport preserves autoscroll and the native transformation focal
        // point. Rows may travel behind the overlays only after they have begun the Wear
        // edge scale/fade treatment.
        verticalArrangement = Arrangement.Bottom,
        // Keep Wear Material's responsive horizontal inset while replacing its vertical
        // inset with the overlay clearances used before the shape fix. This avoids both
        // duplicated padding and a shortened list viewport.
        contentPadding = scaffoldPadding.withVerticalClearance(
            layoutDirection = LocalLayoutDirection.current,
            top = headerClearance,
            bottom = CHAT_ACTION_BAR_CLEARANCE
        )
    ) {
        if (messages.isEmpty()) {
            item(key = "empty") {
                WearSwap(
                    state = emptyText,
                    modifier = Modifier
                        .animateItem(fadeSpec, placementSpec, fadeSpec)
                        .fillMaxWidth()
                        .padding(bottom = 48.dp)
                ) {
                    Text(
                        text = it,
                        style = ChatVisualTokens.SystemActionStyle,
                        color = palette.inkFaint,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        itemsIndexed(messages, key = { index, _ -> rowKeys[index] }) { index, message ->
            val animateAppear = remember { knownRows.add(rowKeys[index]) }
            MessageItem(
                message = message,
                reactions = reactions[message.id].orEmpty(),
                myPeerID = myPeerID,
                onOpenImage = onOpenImage,
                startsRun = !MessageRuns.isContinuation(messages.getOrNull(index - 1), message),
                animateAppear = animateAppear,
                modifier = Modifier
                    // MessageItem fades in by itself, together with its slide.
                    .animateItem(null, placementSpec, fadeSpec)
                    .transformedHeight(this, transformationSpec)
                    .graphicsLayer {
                        with(transformationSpec) {
                            applyContainerTransformation(scrollProgress)
                        }
                    }
            )
        }
    }
}

private fun Modifier.fadesAtDisplayEdge(isScreenRound: Boolean): Modifier = this
    .graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithCache {
        val edgeMask = if (isScreenRound) {
            // Fade toward the actual circular contour so glyphs become
            // transparent before the panel can crop their left or right edge.
            Brush.radialGradient(
                0f to Color.Black,
                CHAT_ROUND_EDGE_OPAQUE_STOP to Color.Black,
                1f to Color.Transparent,
                center = Offset(size.width / 2f, size.height / 2f),
                radius = size.minDimension / 2f
            )
        } else {
            val topOpaqueStop =
                (CHAT_HEADER_EDGE_FADE.toPx() / size.height).coerceIn(0f, 1f)
            val bottomOpaqueStop =
                (1f - CHAT_ACTION_BAR_EDGE_FADE.toPx() / size.height)
                    .coerceIn(topOpaqueStop, 1f)
            Brush.verticalGradient(
                0f to Color.Transparent,
                topOpaqueStop to Color.Black,
                bottomOpaqueStop to Color.Black,
                1f to Color.Transparent
            )
        }
        onDrawWithContent {
            drawContent()
            drawRect(
                brush = edgeMask,
                blendMode = BlendMode.DstIn
            )
        }
    }

private val CHAT_ACTION_BAR_CLEARANCE = 64.dp
private val CHAT_HEADER_EDGE_FADE = 36.dp
private val CHAT_ACTION_BAR_EDGE_FADE = 72.dp
private const val CHAT_ROUND_EDGE_OPAQUE_STOP = 0.86f
