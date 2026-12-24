package com.bitchat.watch.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.withVerticalClearance

/** The messages of a chat, curved along the display and running under its floating controls. */
@Composable
internal fun ChatMessageColumn(
    messages: List<BitchatMessage>,
    reactions: Map<String, List<MessageReaction>>,
    myPeerID: String,
    emptyText: String,
    onOpenImage: (String) -> Unit,
    columnState: TransformingLazyColumnState,
    scaffoldPadding: PaddingValues
) {
    val palette = LocalBitchatPalette.current
    val transformationSpec = rememberTransformationSpec()
    val headerClearance = with(LocalDensity.current) {
        maxOf(40.dp, 24.dp + (14f * 1.3f).sp.toDp() / 2 + 6.dp)
    }
    // Only messages that arrive while the thread is open animate in. Rows scrolled back into
    // view are recomposed from scratch by the lazy list and must not replay their entrance.
    val knownMessageIDs = remember { messages.mapTo(HashSet()) { it.id } }
    TransformingLazyColumn(
        state = columnState,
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
            item {
                Text(
                    text = emptyText,
                    style = ChatVisualTokens.SystemActionStyle,
                    color = palette.textTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 48.dp)
                )
            }
        }
        items(messages, key = { it.id }) { message ->
            val animateAppear = remember(message.id) { knownMessageIDs.add(message.id) }
            MessageItem(
                message = message,
                reactions = reactions[message.id].orEmpty(),
                myPeerID = myPeerID,
                onOpenImage = onOpenImage,
                animateAppear = animateAppear,
                modifier = Modifier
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
