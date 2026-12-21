package com.bitchat.android.ui.debug

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.DebugSettingsManager.MeshVisualEvent
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphEdge
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphNode
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.channels.Channel
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Physics constants, in dp and frames so the layout looks the same on every screen density.
private const val REPULSION_FORCE = 9_000f
private const val SPRING_LENGTH = 72f
private const val SPRING_STRENGTH = 0.02f
private const val CENTER_GRAVITY = 0.02f
private const val DAMPING = 0.85f
private const val MAX_VELOCITY = 12f
private const val PULSE_DECAY = 0.05f
private const val ROUTE_DECAY = 0.02f

/** Below this speed a node looks still, so the simulation can sleep. */
private const val REST_VELOCITY = 0.02f

/** Steps run before the first frame, so the graph appears laid out instead of exploding. */
private const val SETTLE_STEPS = 400

/** Room for a node and the label under it. */
private const val EDGE_PADDING = 28f
private const val TOUCH_RADIUS = 32f
private const val MAX_ACTIVE_ROUTES = 32

private class Node(val id: String, var label: String, var x: Float, var y: Float) {
    var vx = 0f
    var vy = 0f
    var isDragged = false
    /** 1 when a packet just arrived, fading to 0. */
    var pulse = 0f
}

/**
 * Force-directed layout of the mesh. Positions are in dp.
 *
 * Main thread only. Hoisted by the debug screen so the layout survives switching tabs.
 */
@Stable
internal class MeshGraphState {
    private val nodes = LinkedHashMap<String, Node>()
    private var edges: List<GraphEdge> = emptyList()
    private val routes = mutableListOf<Pair<List<String>, Float>>()
    private var width = 0f
    private var height = 0f

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Changes on every simulated frame. Read it while drawing, never while composing. */
    private var frame by mutableLongStateOf(0L)

    fun setTopology(newNodes: List<GraphNode>, newEdges: List<GraphEdge>) {
        val wasEmpty = nodes.isEmpty()
        nodes.keys.retainAll(newNodes.mapTo(HashSet()) { it.peerID })
        newNodes.forEachIndexed { index, node ->
            val label = node.nickname?.takeIf { it.isNotBlank() } ?: node.peerID.take(8)
            val existing = nodes[node.peerID]
            if (existing != null) {
                existing.label = label
            } else {
                // A golden-angle spiral: no two nodes start on the same spot, and the same mesh
                // always settles into the same picture.
                val angle = index * 2.4f
                val radius = 12f + 6f * index
                nodes[node.peerID] = Node(
                    id = node.peerID,
                    label = label,
                    x = width / 2f + cos(angle) * radius,
                    y = height / 2f + sin(angle) * radius
                )
            }
        }
        edges = newEdges
        if (wasEmpty) settle()
        wakeUp()
    }

    fun setSize(newWidth: Float, newHeight: Float) {
        if (newWidth == width && newHeight == height) return
        val isFirstLayout = width == 0f
        val dx = (newWidth - width) / 2f
        val dy = (newHeight - height) / 2f
        nodes.values.forEach { it.x += dx; it.y += dy }
        width = newWidth
        height = newHeight
        if (isFirstLayout) settle()
        wakeUp()
    }

    fun onEvent(event: MeshVisualEvent) {
        when (event) {
            is MeshVisualEvent.PacketActivity -> nodes[event.peerID]?.pulse = 1f
            is MeshVisualEvent.RouteActivity -> if (event.route.size > 1) {
                if (routes.size >= MAX_ACTIVE_ROUTES) routes.removeAt(0)
                routes += event.route to 1f
            }
        }
        wakeUp()
    }

    /** Steps once per frame while anything moves and sleeps the rest of the time. */
    suspend fun animate() {
        while (true) {
            val isMoving = withFrameNanos { step().also { frame++ } }
            if (!isMoving) wake.receive()
        }
    }

    fun nodeAt(x: Float, y: Float): String? = nodes.values
        .minByOrNull { distance(it, x, y) }
        ?.takeIf { distance(it, x, y) <= TOUCH_RADIUS }
        ?.id

    fun drag(id: String, dx: Float, dy: Float) {
        val node = nodes[id] ?: return
        node.isDragged = true
        node.x += dx
        node.y += dy
        keepInBounds(node)
        wakeUp()
    }

    fun release(id: String) {
        nodes[id]?.isDragged = false
        wakeUp()
    }

    /** Position in dp, for tests. */
    internal fun positionOf(id: String): Offset? = nodes[id]?.let { Offset(it.x, it.y) }

    private fun distance(node: Node, x: Float, y: Float): Float {
        val dx = node.x - x
        val dy = node.y - y
        return sqrt(dx * dx + dy * dy)
    }

    private fun wakeUp() {
        wake.trySend(Unit)
    }

    private fun settle() {
        if (width == 0f) return
        repeat(SETTLE_STEPS) { if (!step()) return }
    }

    /** Advances one frame. Returns false once nothing is moving or fading. */
    internal fun step(): Boolean {
        if (width == 0f) return false
        val list = nodes.values.toList()

        // Every pair of nodes repels.
        for (i in list.indices) {
            val a = list[i]
            for (j in i + 1 until list.size) {
                val b = list[j]
                val dx = a.x - b.x
                val dy = a.y - b.y
                val distSq = (dx * dx + dy * dy).coerceAtLeast(1f)
                val dist = sqrt(distSq)
                val force = REPULSION_FORCE / distSq
                a.push(dx / dist * force, dy / dist * force)
                b.push(-dx / dist * force, -dy / dist * force)
            }
        }

        // Links act as springs.
        edges.forEach { edge ->
            val a = nodes[edge.a] ?: return@forEach
            val b = nodes[edge.b] ?: return@forEach
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            val force = (dist - SPRING_LENGTH) * SPRING_STRENGTH
            a.push(-dx / dist * force, -dy / dist * force)
            b.push(dx / dist * force, dy / dist * force)
        }

        var isMoving = false
        list.forEach { node ->
            if (node.isDragged) {
                node.vx = 0f
                node.vy = 0f
                isMoving = true
            } else {
                node.push(
                    (width / 2f - node.x) * CENTER_GRAVITY,
                    (height / 2f - node.y) * CENTER_GRAVITY
                )
                val speed = sqrt(node.vx * node.vx + node.vy * node.vy)
                if (speed > MAX_VELOCITY) {
                    node.vx *= MAX_VELOCITY / speed
                    node.vy *= MAX_VELOCITY / speed
                }
                val oldX = node.x
                val oldY = node.y
                node.x += node.vx
                node.y += node.vy
                keepInBounds(node)
                // Measured after clamping: a node pressed against the edge is at rest.
                if (distance(node, oldX, oldY) > REST_VELOCITY) isMoving = true
                node.vx *= DAMPING
                node.vy *= DAMPING
            }
            if (node.pulse > 0f) {
                node.pulse = (node.pulse - PULSE_DECAY).coerceAtLeast(0f)
                isMoving = true
            }
        }

        if (routes.isNotEmpty()) {
            val faded = routes.mapNotNull { (route, intensity) ->
                (intensity - ROUTE_DECAY).takeIf { it > 0f }?.let { route to it }
            }
            routes.clear()
            routes += faded
            isMoving = true
        }
        return isMoving
    }

    private fun Node.push(fx: Float, fy: Float) {
        vx += fx
        vy += fy
    }

    private fun keepInBounds(node: Node) {
        node.x = node.x.coerceIn(EDGE_PADDING, (width - EDGE_PADDING).coerceAtLeast(EDGE_PADDING))
        node.y = node.y.coerceIn(EDGE_PADDING, (height - EDGE_PADDING).coerceAtLeast(EDGE_PADDING))
    }

    /** Draws the current frame; the only place that observes [frame]. */
    fun draw(scope: DrawScope, style: MeshGraphStyle) = with(scope) {
        frame

        fun point(id: String): Offset? = nodes[id]?.let { Offset(it.x.dp.toPx(), it.y.dp.toPx()) }

        edges.forEach { edge ->
            val a = point(edge.a) ?: return@forEach
            val b = point(edge.b) ?: return@forEach
            if (edge.isConfirmed) {
                drawLine(style.edgeColor, a, b, strokeWidth = 1.5.dp.toPx())
            } else {
                // Solid from the peer that announced the link, dashed from the one that did not.
                val (from, to) = if (edge.confirmedBy == edge.a) a to b else b to a
                val middle = (from + to) / 2f
                drawLine(style.edgeColor, from, middle, strokeWidth = 1.5.dp.toPx())
                drawLine(
                    color = style.edgeColor,
                    start = middle,
                    end = to,
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                )
            }
        }

        routes.forEach { (route, intensity) ->
            route.zipWithNext { from, to ->
                val a = point(from) ?: return@zipWithNext
                val b = point(to) ?: return@zipWithNext
                drawLine(
                    color = style.routeColor.copy(alpha = intensity),
                    start = a,
                    end = b,
                    strokeWidth = (1.5f + 2f * intensity).dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        edges.forEach { edge ->
            val painters = style.transportsOf(edge)
            if (painters.isEmpty()) return@forEach
            val a = point(edge.a) ?: return@forEach
            val b = point(edge.b) ?: return@forEach
            val middle = (a + b) / 2f
            val spacing = 20.dp.toPx()
            painters.forEachIndexed { index, painter ->
                val center = middle + Offset((index - (painters.size - 1) / 2f) * spacing, 0f)
                val iconSize = 12.dp.toPx()
                drawCircle(style.surfaceColor, radius = 9.dp.toPx(), center = center)
                translate(center.x - iconSize / 2f, center.y - iconSize / 2f) {
                    with(painter) { draw(Size(iconSize, iconSize), colorFilter = style.iconFilter) }
                }
            }
        }

        nodes.values.forEach { node ->
            val center = Offset(node.x.dp.toPx(), node.y.dp.toPx())
            val color = style.colorOf(node.id)
            val label = style.measureLabel(node.label)
            val labelMargin = 4.dp.toPx()
            val labelOrigin = Offset(
                x = (center.x - label.size.width / 2f)
                    .coerceIn(labelMargin, (size.width - label.size.width - labelMargin).coerceAtLeast(labelMargin)),
                y = (center.y + 10.dp.toPx())
                    .coerceAtMost((size.height - label.size.height - 2.dp.toPx()).coerceAtLeast(0f))
            )
            // Backed by the card color, so links passing behind do not strike the name through.
            drawRoundRect(
                color = style.surfaceColor.copy(alpha = 0.85f),
                topLeft = labelOrigin - Offset(3.dp.toPx(), 0f),
                size = Size(label.size.width + 6.dp.toPx(), label.size.height.toFloat()),
                cornerRadius = CornerRadius(3.dp.toPx())
            )
            if (node.pulse > 0f) {
                drawCircle(color.copy(alpha = node.pulse * 0.35f), (8f + node.pulse * 10f).dp.toPx(), center)
            }
            // The ring in the card color lifts the node off the lines running into it.
            drawCircle(style.surfaceColor, 9.dp.toPx(), center)
            drawCircle(color, 7.dp.toPx(), center)
            drawText(label, color = color, topLeft = labelOrigin)
        }
    }
}

/** Everything [MeshGraphState.draw] needs from the theme. */
internal class MeshGraphStyle(
    val edgeColor: Color,
    val routeColor: Color,
    val surfaceColor: Color,
    val iconFilter: ColorFilter,
    val colorOf: (peerID: String) -> Color,
    val transportsOf: (GraphEdge) -> List<Painter>,
    val measureLabel: (String) -> TextLayoutResult
)

/** This device is always orange; everyone else keeps the color they have in chat. */
@Composable
internal fun meshNodeColor(localPeerID: String?): (String) -> Color {
    val palette = LocalBitchatPalette.current
    return remember(palette, localPeerID) {
        { id -> if (id == localPeerID) palette.accentOrange else colorForPeer(PeerIdentity.mesh(id), palette) }
    }
}

/** True for a link between this device and a peer reached directly over a given transport. */
internal fun isDirectLink(edge: GraphEdge, transportPeerIDs: Set<String>, localPeerID: String): Boolean =
    (edge.a == localPeerID && edge.b in transportPeerIDs) ||
        (edge.b == localPeerID && edge.a in transportPeerIDs)

@Composable
internal fun MeshGraph(
    state: MeshGraphState,
    nodes: List<GraphNode>,
    edges: List<GraphEdge>,
    wifiAwarePeerIDs: Set<String>,
    blePeerIDs: Set<String>,
    localPeerID: String,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val colorScheme = MaterialTheme.colorScheme
    val colorOf = meshNodeColor(localPeerID)
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val bluetooth = rememberVectorPainter(Icons.Filled.Bluetooth)
    val wifi = rememberVectorPainter(Icons.Filled.Wifi)

    val style = remember(
        colorScheme, colorOf, textMeasurer, bluetooth, wifi, wifiAwarePeerIDs, blePeerIDs, localPeerID, density
    ) {
        val labelStyle = TextStyle(fontFamily = BitchatFontFamily, fontSize = 11.sp)
        val labelConstraints = Constraints(maxWidth = with(density) { 88.dp.roundToPx() })
        MeshGraphStyle(
            edgeColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            routeColor = colorScheme.primary,
            surfaceColor = colorScheme.surface,
            iconFilter = ColorFilter.tint(colorScheme.onSurfaceVariant),
            colorOf = colorOf,
            transportsOf = { edge ->
                buildList {
                    if (isDirectLink(edge, blePeerIDs, localPeerID)) add(bluetooth)
                    if (isDirectLink(edge, wifiAwarePeerIDs, localPeerID)) add(wifi)
                }
            },
            measureLabel = { text ->
                textMeasurer.measure(
                    text = text,
                    style = labelStyle,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    constraints = labelConstraints
                )
            }
        )
    }

    LaunchedEffect(state) {
        DebugSettingsManager.getInstance().meshVisualEvents.collect(state::onEvent)
    }
    LaunchedEffect(state, nodes, edges) { state.setTopology(nodes, edges) }
    LaunchedEffect(state) { state.animate() }

    Canvas(
        modifier = modifier
            .onSizeChanged { size ->
                with(density) { state.setSize(size.width.toDp().value, size.height.toDp().value) }
            }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // Only a touch on a node is ours. Anything else must reach the page, or
                    // the graph becomes a spot where scrolling does not work.
                    val id = state.nodeAt(down.position.x.toDp().value, down.position.y.toDp().value)
                        ?: return@awaitEachGesture
                    down.consume()
                    try {
                        drag(down.id) { change ->
                            val delta = change.positionChange()
                            change.consume()
                            state.drag(id, delta.x.toDp().value, delta.y.toDp().value)
                        }
                    } finally {
                        state.release(id)
                    }
                }
            }
    ) {
        state.draw(this, style)
    }
}
