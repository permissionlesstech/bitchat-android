package com.bitchat.android.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.bitchat.android.R
import com.bitchat.android.core.ui.icon.BitChatMarkSize
import com.bitchat.android.core.ui.icon.bitChatMarkPath
import com.bitchat.android.ui.people.avatarInitial
import com.bitchat.android.ui.people.avatarWash
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.util.Locale
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private const val HOP_MS = 360
private const val REPLY_MS = 1_050
private const val SCENE_MS = 620
private const val MARK_DELAY_MS = 400L
private const val WIGGLE_MS = 900
private const val SHAKE_TURNS = 2.6f
private const val SHAKE_DEGREES = 9f

/** The scene is laid out on this many units and scaled to the room it gets. */
private val SceneSize = Size(390f, 480f)
private const val AVATAR_RADIUS = 28f
private const val BUBBLE_LIFT = 60f

/** The mark beside the wordmark. Its height leaves out the tail, so the bubble and the word share a middle. */
private val MarkWidth = 48.dp
private val MarkBubbleHeight = MarkWidth * 10f / 14f

/** A phone in the scene: where it stands while messages hop, and where it drifts to afterwards. */
private class Phone(val initial: String, val hue: Float, val at: Offset, val away: Offset)

/** Us first, then the way to the person who answers. The people are made up. */
private val Phones = listOf(
    Phone("", 0f, Offset(72f, 436f), Offset(195f, 214f)),
    Phone("L", 214f, Offset(152f, 324f), Offset(48f, 114f)),
    Phone("K", 152f, Offset(276f, 364f), Offset(350f, 340f)),
    Phone("M", 300f, Offset(222f, 230f), Offset(44f, 344f)),
    Phone("J", 186f, Offset(312f, 126f), Offset(344f, 94f)),
)
private val LastHop = Phones.lastIndex
private val Bends = listOf(Offset(72f, 348f), Offset(212f, 290f), Offset(292f, 276f), Offset(232f, 144f))

/** Everyone else: small dots, as x, y, radius. */
private val Crowd = listOf(
    Triple(196f, 52f, 2.5f), Triple(262f, 36f, 2f), Triple(356f, 60f, 2.5f), Triple(40f, 172f, 2.5f),
    Triple(112f, 202f, 3.5f), Triple(166f, 150f, 2.5f), Triple(358f, 202f, 3f), Triple(62f, 270f, 2f),
    Triple(28f, 348f, 3f), Triple(340f, 292f, 3.5f), Triple(206f, 426f, 3f), Triple(326f, 440f, 2.5f),
    Triple(148f, 410f, 2f), Triple(364f, 370f, 2f), Triple(270f, 176f, 2f), Triple(98f, 136f, 2f),
)

/** The way from us to the last phone, and how far along it each phone stands. */
private class Route {
    val path = Path().apply {
        moveTo(Phones[0].at.x, Phones[0].at.y)
        Bends.forEachIndexed { i, bend -> quadraticTo(bend.x, bend.y, Phones[i + 1].at.x, Phones[i + 1].at.y) }
    }
    val measure = PathMeasure().apply { setPath(path, false) }
    private val stops: List<Float> = Phones.indices.map { count ->
        val part = Path().apply {
            moveTo(Phones[0].at.x, Phones[0].at.y)
            for (i in 0 until count) quadraticTo(Bends[i].x, Bends[i].y, Phones[i + 1].at.x, Phones[i + 1].at.y)
        }
        if (count == 0) 0f else PathMeasure().apply { setPath(part, false) }.length
    }

    /** The distance covered after [hops], which counts partial hops too. */
    fun distance(hops: Float): Float {
        val from = hops.toInt().coerceIn(0, LastHop)
        val to = (from + 1).coerceAtMost(LastHop)
        return lerp(stops[from], stops[to], hops - from)
    }

    fun position(distance: Float): Offset = measure.getPosition(distance.coerceIn(0f, measure.length))
}

/** What moves in the scene. Everything is read while drawing, so a hop never recomposes. */
@Stable
internal class FirstHopSceneState(step: FirstHopStep) {
    private val delivered = step != FirstHopStep.SEND
    /** The mark: how far it has popped up, and the shake it gives when the answer lands. */
    internal val mark = Animatable(if (delivered) 1f else 0f)
    internal val wiggle = Animatable(1f)
    internal val hops = Animatable(if (delivered) LastHop.toFloat() else 0f)
    internal val reply = Animatable(if (delivered) 1f else 0f)
    /** 0 while messages hop, 1 while we choose a name, 2 on the radar. Restored steps start where they were. */
    internal val stage = Animatable(stageOf(step))
    internal var flying by mutableStateOf(false)
    internal var replying by mutableStateOf(false)
    var holding by mutableStateOf(false)

    suspend fun showMark() {
        if (mark.value == 1f) return
        delay(MARK_DELAY_MS)
        mark.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 300f))
    }

    suspend fun send(onHop: () -> Unit) {
        flying = true
        for (hop in 1..LastHop) {
            hops.animateTo(hop.toFloat(), tween(HOP_MS, easing = FastOutSlowInEasing))
            if (hop < LastHop) onHop()
        }
        flying = false
    }

    suspend fun reply() {
        replying = true
        reply.animateTo(1f, tween(REPLY_MS, easing = FastOutSlowInEasing))
        replying = false
        wiggle.snapTo(0f)
        wiggle.animateTo(1f, tween(WIGGLE_MS, easing = LinearEasing))
    }

    suspend fun moveTo(step: FirstHopStep) {
        stage.animateTo(stageOf(step), tween(SCENE_MS, easing = FastOutSlowInEasing))
    }

    private fun stageOf(step: FirstHopStep): Float =
        (step.ordinal - FirstHopStep.DELIVERED.ordinal).coerceAtLeast(0).toFloat()
}

private class SceneText(
    val initials: List<TextLayoutResult>,
    val hi: TextLayoutResult,
    val answer: TextLayoutResult,
    val delivered: TextLayoutResult,
)

/** Measured at one scene unit per pixel: this is a picture and scales as one, not with the font size. */
@Composable
private fun rememberSceneText(name: String): SceneText {
    val measurer = rememberTextMeasurer()
    val you = stringResource(R.string.crew_you)
    val hi = stringResource(R.string.first_hop_hi)
    val answer = stringResource(R.string.first_hop_reply)
    val locale = LocalConfiguration.current.locales.takeUnless { it.isEmpty }?.get(0) ?: Locale.getDefault()
    val delivered = stringResource(R.string.first_hop_hops).uppercase(locale)
    val title = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    return remember(measurer, name, you, hi, answer, delivered, title) {
        val unit = Density(1f, 1f)
        fun layout(text: String, style: TextStyle) =
            measurer.measure(text = text, style = style, maxLines = 1, softWrap = false, density = unit)
        val initial = title.copy(fontSize = 22.sp, lineHeight = 22.sp)
        SceneText(
            initials = Phones.mapIndexed { i, phone ->
                when {
                    i > 0 -> layout(phone.initial, initial)
                    name.isBlank() -> layout(you, title.copy(fontSize = 16.sp, lineHeight = 16.sp))
                    else -> layout(avatarInitial(name), initial)
                }
            },
            hi = layout(hi, MessageBodyTextStyle),
            answer = layout(answer, MessageBodyTextStyle),
            delivered = layout(delivered, PaperType.monoLabel),
        )
    }
}

/**
 * The mark in front of the wordmark. It pops up and moves the word aside, nods with every hop and
 * shakes when the answer lands.
 */
@Composable
internal fun FirstHopMark(state: FirstHopSceneState, modifier: Modifier = Modifier) {
    val color = LocalPaperPalette.current.action
    val mark = remember { bitChatMarkPath() }
    Canvas(
        modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val width = (placeable.width * state.mark.value).roundToInt()
                layout(width, placeable.height) { placeable.placeRelative(0, 0) }
            }
            .padding(start = OnboardingCopyInset, end = 4.dp)
            .size(MarkWidth, MarkBubbleHeight)
    ) {
        val nod = if (state.flying) sin(state.hops.value % 1f * PI.toFloat()) else 0f
        val lift = nod * 4.dp.toPx()
        val shaken = state.wiggle.value
        val shake = sin(shaken * SHAKE_TURNS * 2 * PI.toFloat()) * SHAKE_DEGREES * (1f - shaken)
        withTransform({
            translate(top = -lift)
            rotate(shake - nod * 5f)
            scale(state.mark.value * (1f + nod * 0.06f))
            scale(size.width / BitChatMarkSize.width, Offset.Zero)
        }) {
            drawPath(mark, color)
        }
    }
}

/** The picture of the welcome. The copy below it says the same in words, so it has no semantics. */
@Composable
internal fun FirstHopScene(state: FirstHopSceneState, name: String, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val route = remember { Route() }
    val text = rememberSceneText(name)
    val peerColors = remember(palette) {
        Phones.map { Color.hsv(it.hue, palette.peerColors.saturation, palette.peerColors.value) }
    }
    val hiOpen by animateFloatAsState(
        targetValue = if (state.flying) 0f else if (state.holding) 0.8f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
        label = "hi",
    )
    val answered by remember(state) { derivedStateOf { state.reply.value == 1f && !state.replying } }
    val answerOpen by animateFloatAsState(
        targetValue = if (answered) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
        label = "answer",
    )
    val arrived by remember(state) { derivedStateOf { state.hops.value == LastHop.toFloat() && !state.flying } }
    val delivered by animateFloatAsState(
        targetValue = if (arrived) 1f else 0f,
        animationSpec = tween(300),
        label = "delivered",
    )
    val press by animateFloatAsState(if (state.holding && !state.flying) 1f else 0f, tween(300), label = "press")
    val ping by rememberInfiniteTransition(label = "radar").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3_000, easing = LinearEasing), RepeatMode.Restart),
        label = "ping",
    )

    Canvas(modifier.fillMaxSize()) {
        val fit = minOf(size.width / SceneSize.width, size.height / SceneSize.height)
        translate((size.width - SceneSize.width * fit) / 2, (size.height - SceneSize.height * fit) / 2) {
            scale(fit, pivot = Offset.Zero) {
                val stage = state.stage.value
                val hopping = (1f - stage).coerceIn(0f, 1f)
                val radar = (stage - 1f).coerceIn(0f, 1f)
                drawCrowd(palette, stage)
                if (hopping > 0f) {
                    drawRoute(route, state.hops.value, delivered, hopping, palette)
                }
                if (radar > 0f) drawRadar(ping, radar, palette)
                drawPhones(state, text, peerColors, palette, delivered, press)
                if (hopping > 0f) {
                    val label = text.delivered
                    val under = Phones[LastHop].at + Offset(-label.size.width / 2f, AVATAR_RADIUS + 13f)
                    drawText(label, palette.accentGreen, under, alpha = delivered * hopping)
                    drawBubble(
                        text.hi, route.position(route.distance(state.hops.value)), hiOpen, hopping,
                        palette.selfBubble, palette.onSelfBubble, null,
                    )
                    if (state.reply.value > 0f) {
                        val left = route.measure.length * (1f - state.reply.value)
                        val setOff = (state.reply.value / 0.1f).coerceAtMost(1f)
                        drawBubble(
                            text.answer, route.position(left), answerOpen, hopping * setOff,
                            palette.card, palette.ink, palette.hairline,
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawCrowd(palette: PaperPalette, stage: Float) {
    val alpha = (if (palette.isDark) 0.5f else 0.32f) * lerp(1f, 0.5f, stage / 2)
    val center = Phones[0].away
    Crowd.forEach { (x, y, radius) ->
        // Everyone drifts outwards as we come closer.
        val at = center + (Offset(x, y) - center) * (1f + stage * 0.12f)
        drawCircle(palette.inkFaint, radius, at, alpha = alpha)
    }
}

private fun DrawScope.drawRoute(route: Route, hops: Float, delivered: Float, alpha: Float, palette: PaperPalette) {
    drawPath(
        route.path, palette.inkFaint, 0.7f * alpha,
        Stroke(1.5f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 8f))),
    )
    if (hops <= 0f) return
    val covered = Path()
    route.measure.getSegment(0f, route.distance(hops), covered, true)
    drawPath(covered, lerp(palette.ink, palette.accentGreen, delivered), alpha, Stroke(2.5f, cap = StrokeCap.Round))
}

private fun DrawScope.drawRadar(ping: Float, alpha: Float, palette: PaperPalette) {
    val center = Phones[0].away
    val line = Stroke(1f)
    drawCircle(palette.instrument, 150f, center, 0.3f * alpha, line)
    drawCircle(palette.instrument, 100f, center, 0.45f * alpha, line)
    drawCircle(palette.instrument, lerp(45f, 150f, ping), center, 0.6f * (1f - ping) * alpha, line)
}

private fun DrawScope.drawPhones(
    state: FirstHopSceneState,
    text: SceneText,
    peerColors: List<Color>,
    palette: PaperPalette,
    delivered: Float,
    press: Float,
) {
    val hops = state.hops.value
    val stage = state.stage.value
    val moved = stage.coerceIn(0f, 1f)
    val radar = (stage - 1f).coerceIn(0f, 1f)
    // Others first, so we stay on top while we grow.
    for (i in Phones.indices.reversed()) {
        val phone = Phones[i]
        val isUs = i == 0
        val color = if (isUs) palette.accentOrange else peerColors[i]
        // A phone sleeps in grey, like someone offline, until the message reaches it.
        val awake = if (isUs) 1f else ((hops - i) / 0.15f + 1f).coerceIn(0f, 1f)
        val near = if (state.flying && !isUs) exp(-((hops - i) / 0.25f).let { it * it }) else 0f
        val alpha = if (isUs) 1f else lerp(1f, 0.45f, moved) * (1f - radar)
        if (alpha <= 0f) continue
        val size = if (isUs) lerp(lerp(1f - 0.1f * press, 2.2f, moved), 1.45f, radar) else lerp(1f + 0.14f * near, 0.8f, moved)
        val center = lerp(phone.at, phone.away, moved)

        val ring = when {
            isUs -> press
            i == LastHop -> maxOf(near, delivered)
            else -> near
        } * (1f - moved)
        if (ring > 0f) {
            val ringColor = if (i == LastHop) palette.accentGreen else color
            drawCircle(ringColor, lerp(AVATAR_RADIUS, AVATAR_RADIUS + 9f, ring), center, 0.8f * ring, Stroke(1.5f))
        }
        drawCircle(palette.paper, AVATAR_RADIUS * size, center)
        drawCircle(lerp(palette.sunken, avatarWash(color, palette), awake), AVATAR_RADIUS * size, center, alpha)
        val initial = text.initials[i]
        // "You" is a long word in some languages.
        val fitted = size * minOf(1f, AVATAR_RADIUS * 1.6f / initial.size.width)
        scale(fitted, center) {
            drawText(
                initial, lerp(palette.inkFaint, color, awake),
                center - Offset(initial.size.width / 2f, initial.size.height / 2f), alpha = alpha,
            )
        }
    }
}

/** A message above its phone when [open], or a dot travelling along the route when not. */
private fun DrawScope.drawBubble(
    label: TextLayoutResult,
    at: Offset,
    open: Float,
    alpha: Float,
    fill: Color,
    content: Color,
    outline: Color?,
) {
    val center = at - Offset(0f, BUBBLE_LIFT * open)
    val bubble = Size(maxOf(52f, label.size.width + 26f), 41f)
    val corner = CornerRadius(20.5f)
    scale(lerp(0.3f, 1f, open), center) {
        val topLeft = center - Offset(bubble.width / 2, bubble.height / 2)
        drawRoundRect(fill, topLeft, bubble, corner, alpha = alpha)
        if (outline != null) drawRoundRect(outline, topLeft, bubble, corner, Stroke(1f), alpha = alpha)
        drawText(
            label, content, center - Offset(label.size.width / 2f, label.size.height / 2f),
            alpha = alpha * open.coerceIn(0f, 1f),
        )
    }
}
