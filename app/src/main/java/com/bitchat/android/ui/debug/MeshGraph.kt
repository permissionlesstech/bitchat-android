package com.bitchat.android.ui.debug

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.ui.MotionDurationScale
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
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.DebugSettingsManager.MeshVisualEvent
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphEdge
import com.bitchat.android.services.meshgraph.MeshGraphService.GraphNode
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext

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

/** A usual frame, for the first one after the simulation slept. */
private const val FRAME_MS = 1_000f / 60

internal enum class MeshTransport { BLUETOOTH, WIFI_AWARE }

/** How much of something is there: from 0 when it comes to 1, and back to 0 before it is dropped. */
private class Presence(var amount: Float) {
    var isLeaving = false
    val isGone get() = isLeaving && amount == 0f

    /** Returns false once it is all there or gone. */
    fun step(by: Float): Boolean {
        val target = if (isLeaving) 0f else 1f
        if (amount == target) return false
        amount = if (isLeaving) (amount - by).coerceAtLeast(0f) else (amount + by).coerceAtMost(1f)
        return true
    }
}

private class Link(var edge: GraphEdge, val presence: Presence) {
    /** Icons on the middle of the link. */
    val transports = sortedMapOf<MeshTransport, Presence>()
}

private class Node(val id: String, var label: String, var x: Float, var y: Float, val presence: Presence) {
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
    private val links = LinkedHashMap<Pair<String, String>, Link>()
    private val routes = mutableListOf<Pair<List<String>, Float>>()
    private var width = 0f
    private var height = 0f

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Changes on every simulated frame. Read it while drawing, never while composing. */
    private var frame by mutableLongStateOf(0L)

    fun setTopology(
        newNodes: List<GraphNode>,
        newEdges: List<GraphEdge>,
        transportsOf: (GraphEdge) -> Set<MeshTransport> = { emptySet() }
    ) {
        val wasEmpty = nodes.values.all { it.presence.isLeaving }
        if (wasEmpty && newNodes.isNotEmpty()) {
            nodes.clear()
            links.clear()
        }
        // A whole new graph is simply there; later what comes fades in and what goes fades out.
        val initial = if (wasEmpty) 1f else 0f
        val ids = newNodes.mapTo(HashSet()) { it.peerID }
        nodes.values.forEach {
            it.presence.isLeaving = it.id !in ids
            if (it.presence.isLeaving) it.isDragged = false
        }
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
                    y = height / 2f + sin(angle) * radius,
                    presence = Presence(initial)
                )
            }
        }
        links.values.forEach { it.presence.isLeaving = true }
        newEdges.forEach { edge ->
            val link = links.getOrPut(edge.a to edge.b) { Link(edge, Presence(initial)) }
            link.edge = edge
            link.presence.isLeaving = false
            val transports = transportsOf(edge)
            transports.forEach { link.transports.getOrPut(it) { Presence(initial) } }
            link.transports.forEach { (transport, presence) -> presence.isLeaving = transport !in transports }
        }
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
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        var last = 0L
        while (true) {
            val isMoving = withFrameNanos { now ->
                val elapsedMs = if (last == 0L) FRAME_MS else (now - last) / 1_000_000f
                last = now
                step(if (scale == 0f) 1f else elapsedMs / (BitchatMotion.STANDARD_MS * scale)).also { frame++ }
            }
            if (!isMoving) {
                wake.receive()
                last = 0L
            }
        }
    }

    fun nodeAt(x: Float, y: Float): String? = nodes.values
        .filterNot { it.presence.isLeaving }
        .minByOrNull { distance(it, x, y) }
        ?.takeIf { distance(it, x, y) <= TOUCH_RADIUS }
        ?.id

    fun drag(id: String, dx: Float, dy: Float) {
        val node = nodes[id]?.takeUnless { it.presence.isLeaving } ?: return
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

    /** How much of a node is drawn, for tests. Null once it is gone. */
    internal fun presenceOf(id: String): Float? = nodes[id]?.presence?.amount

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

    /**
     * Advances one frame, in which things come or go by the share [fade]. Returns false once nothing
     * is moving or fading.
     */
    internal fun step(fade: Float = FRAME_MS / BitchatMotion.STANDARD_MS): Boolean {
        if (width == 0f) return false
        var isMoving = stepPresence(fade)
        // Those on their way out stay where they are, and the others already take their place.
        val list = nodes.values.filterNot { it.presence.isLeaving }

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
        links.values.forEach { link ->
            if (link.presence.isLeaving) return@forEach
            val a = nodes[link.edge.a]?.takeUnless { it.presence.isLeaving } ?: return@forEach
            val b = nodes[link.edge.b]?.takeUnless { it.presence.isLeaving } ?: return@forEach
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            val force = (dist - SPRING_LENGTH) * SPRING_STRENGTH
            a.push(-dx / dist * force, -dy / dist * force)
            b.push(dx / dist * force, dy / dist * force)
        }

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

    private fun stepPresence(fade: Float): Boolean {
        var isFading = false
        nodes.values.forEach { if (it.presence.step(fade)) isFading = true }
        links.values.forEach { link ->
            if (link.presence.step(fade)) isFading = true
            link.transports.values.forEach { if (it.step(fade)) isFading = true }
            link.transports.values.removeAll { it.isGone }
        }
        nodes.values.removeAll { it.presence.isGone }
        links.values.removeAll { it.presence.isGone }
        return isFading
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

        // A link is there no more than the nodes it joins.
        fun presenceOf(link: Link): Float = minOf(
            link.presence.amount,
            nodes[link.edge.a]?.presence?.amount ?: 0f,
            nodes[link.edge.b]?.presence?.amount ?: 0f
        )

        links.values.forEach { link ->
            val edge = link.edge
            val a = point(edge.a) ?: return@forEach
            val b = point(edge.b) ?: return@forEach
            val presence = presenceOf(link)
            if (edge.isConfirmed) {
                drawLine(style.edgeColor, a, b, strokeWidth = 1.5.dp.toPx(), alpha = presence)
            } else {
                // Solid from the peer that announced the link, dashed from the one that did not.
                val (from, to) = if (edge.confirmedBy == edge.a) a to b else b to a
                val middle = (from + to) / 2f
                drawLine(style.edgeColor, from, middle, strokeWidth = 1.5.dp.toPx(), alpha = presence)
                drawLine(
                    color = style.edgeColor,
                    start = middle,
                    end = to,
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
                    alpha = presence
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

        links.values.forEach { link ->
            if (link.transports.isEmpty()) return@forEach
            val a = point(link.edge.a) ?: return@forEach
            val b = point(link.edge.b) ?: return@forEach
            val middle = (a + b) / 2f
            val spacing = 20.dp.toPx()
            val linkPresence = presenceOf(link)
            // Each takes as much room as it is there, so that one beside another makes way for it.
            var room = -link.transports.values.sumOf { it.amount.toDouble() }.toFloat() / 2f
            link.transports.forEach { (transport, presence) ->
                val center = middle + Offset((room + presence.amount / 2f) * spacing, 0f)
                room += presence.amount
                val alpha = minOf(linkPresence, presence.amount)
                val iconSize = 12.dp.toPx()
                drawCircle(style.surfaceColor, radius = 9.dp.toPx(), center = center, alpha = alpha)
                translate(center.x - iconSize / 2f, center.y - iconSize / 2f) {
                    with(style.iconOf(transport)) {
                        draw(Size(iconSize, iconSize), alpha = alpha, colorFilter = style.iconFilter)
                    }
                }
            }
        }

        nodes.values.forEach { node ->
            val presence = node.presence.amount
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
                cornerRadius = CornerRadius(3.dp.toPx()),
                alpha = presence
            )
            if (node.pulse > 0f) {
                drawCircle(color.copy(alpha = node.pulse * 0.35f * presence), (8f + node.pulse * 10f).dp.toPx(), center)
            }
            // The ring in the card color lifts the node off the lines running into it.
            drawCircle(style.surfaceColor, 9.dp.toPx() * presence, center)
            drawCircle(color, 7.dp.toPx() * presence, center)
            drawText(label, color = color, topLeft = labelOrigin, alpha = presence)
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
    val iconOf: (MeshTransport) -> Painter,
    val measureLabel: (String) -> TextLayoutResult
)

/** This device is always orange; everyone else keeps the color they have in chat. */
@Composable
internal fun meshNodeColor(localPeerID: String?): (String) -> Color {
    val palette = LocalPaperPalette.current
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
    localPeerID: String,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val palette = LocalPaperPalette.current
    val labelFont = MaterialTheme.typography.labelMedium
    val colorOf = meshNodeColor(localPeerID)
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)
    val bluetooth = rememberVectorPainter(PaperIcons.Bluetooth)
    val wifi = rememberVectorPainter(PaperIcons.Wifi)

    val style = remember(
        palette, labelFont, colorOf, textMeasurer, bluetooth, wifi, density
    ) {
        val labelStyle = labelFont.copy(fontSize = 11.sp)
        val labelConstraints = Constraints(maxWidth = with(density) { 88.dp.roundToPx() })
        MeshGraphStyle(
            edgeColor = palette.ink.copy(alpha = 0.38f),
            routeColor = palette.accentGreen,
            surfaceColor = palette.card,
            iconFilter = ColorFilter.tint(palette.inkMuted),
            colorOf = colorOf,
            iconOf = { transport ->
                when (transport) {
                    MeshTransport.BLUETOOTH -> bluetooth
                    MeshTransport.WIFI_AWARE -> wifi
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
