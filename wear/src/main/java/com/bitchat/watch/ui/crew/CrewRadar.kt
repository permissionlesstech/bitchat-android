package com.bitchat.watch.ui.crew

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRelativeVector
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.crew.CrewHeading
import com.bitchat.android.ui.crew.CrewRadarMotion
import com.bitchat.android.ui.crew.CrewRadarStyle
import com.bitchat.android.ui.crew.RadarCanvas
import com.bitchat.android.ui.crew.RadarMark
import com.bitchat.android.ui.crew.RadarMember
import com.bitchat.android.ui.crew.RadarSweep
import com.bitchat.android.ui.crew.radarRingMeters
import com.bitchat.android.ui.crew.radarScaleMeters
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlin.math.cos
import kotlin.math.sin

/**
 * The whole display as the radar: everyone who shares their location around us, turning with the
 * watch. What is happening stands on it in one line, and someone asking for help above all.
 */
@Composable
internal fun CrewRadarFace(
    state: CrewState,
    motion: CrewRadarMotion,
    actions: CrewActions,
    heading: () -> Float,
    /** Moves on to what is below the radar. */
    onMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    WearSwap(
        state,
        modifier = modifier,
        contentKey = { it.center != null || it.wantsPosition }
    ) { shown ->
        if (shown.center != null || shown.wantsPosition) {
            RadarFace(shown, motion, actions, heading, onMore)
        } else {
            NoRadar(shown, actions, onMore)
        }
    }
}

@Composable
private fun RadarFace(
    state: CrewState,
    motion: CrewRadarMotion,
    actions: CrewActions,
    heading: () -> Float,
    onMore: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val center = state.center
    val centerPin = (center as? CrewRadarCenter.Member)?.pin
    val vectors = state.others.mapNotNull { pin ->
        val location = pin.place ?: return@mapNotNull null
        if (center == null || pin.fingerprint == centerPin?.fingerprint) null
        else pin to center.vectorTo(location)
    }
    val members = vectors.map { (pin, vector) -> radarMember(pin, vector) } +
        listOfNotNull(centerPin?.let { radarMember(it, vector = null) })
    val scaleMeters = radarScaleMeters(vectors.maxOfOrNull { (_, vector) -> vector.distanceMeters } ?: 0.0)
    val mark = when (center) {
        is CrewRadarCenter.Self -> if (center.isShared) RadarMark.SELF else RadarMark.SELF_LOCAL
        is CrewRadarCenter.Middle -> RadarMark.MIDDLE
        is CrewRadarCenter.Member, null -> null
    }
    val style = CrewRadarStyle(
        background = palette.paper,
        nameStyle = ChatVisualTokens.HintStyle,
        markerRadius = 10.dp,
        margin = 16.dp,
        letterDistance = 8.dp,
        letterSize = 10.sp,
        ringTextSize = 8.sp,
        initialSize = 10.sp,
        nameLength = 10,
        isRound = LocalConfiguration.current.isScreenRound
    )
    val summary = "Crew radar. " + vectors.joinToString("; ") { (pin, vector) ->
        val way = "${distanceLabel(vector.distanceMeters)} to the ${vector.cardinal.spoken}"
        "${pin.nickname}, " + if (pin.isPlaceLastSeen) "last seen about $way" else way
    }
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(palette.paper),
        contentAlignment = Alignment.Center
    ) {
        val side = min(maxWidth, maxHeight)
        var captionRect by remember { mutableStateOf<Rect?>(null) }
        val captionTextHeight = with(LocalDensity.current) { 18.dp.toPx() }
        // Under the radar, so that whoever is there stays in sight.
        RadarCaption(
            caption = radarCaption(state, actions, onMore),
            modifier = Modifier.offset(y = side * CAPTION_OFFSET).widthIn(max = side * 0.56f)
                .onPlaced {
                    // Only the line itself; around it there is just room for a finger.
                    val touch = it.boundsInParent()
                    captionRect = touch.deflateVertically((touch.height - captionTextHeight) / 2)
                }
        )
        Box(Modifier.size(side).semantics { contentDescription = summary }) {
            RadarSweep(
                targets = { motion.targets(palette.accentRed) },
                color = palette.instrument,
                heading = heading,
                style = style,
                modifier = Modifier.fillMaxSize()
            )
            RadarCanvas(
                motion = motion,
                members = members,
                scaleMeters = scaleMeters,
                centerMark = mark,
                cardinals = CARDINAL_LETTERS,
                // Without a place of our own the rings measure nothing yet.
                ringLabels = if (center == null) emptyList() else radarRingMeters(scaleMeters).map(::distanceLabel),
                heading = heading,
                style = style,
                taken = { captionRect },
                // Its own layer, so that the sweep does not lay out every label again.
                modifier = Modifier.fillMaxSize().graphicsLayer()
            )
        }
        WearReveal(
            state.alerts.firstOrNull(),
            modifier = Modifier.offset(y = side * -ALERT_OFFSET),
            style = PaperRevealStyle.Overlay
        ) { pin ->
            AlertPill(
                alerts = state.alerts.ifEmpty { listOf(pin) },
                vector = (center as? CrewRadarCenter.Self)?.let { self ->
                    pin.place?.let(self::vectorTo)
                },
                heading = heading,
                onClick = onMore,
                modifier = Modifier.widthIn(max = side * 0.72f)
            )
        }
    }
}

private fun Rect.deflateVertically(by: Float) = Rect(left, top + by, right, bottom - by)

/** From the middle of the display, as a share of its short side: between the outer two rings. */
private const val CAPTION_OFFSET = 0.345f
private const val ALERT_OFFSET = 0.27f

/** Letters rather than words: a bearing is the same to everyone who reads a compass. */
private val CARDINAL_LETTERS = listOf("N", "E", "S", "W")

/** The one line on the radar: how we stand on it, or what is still in the way. */
@Immutable
internal data class RadarCaption(val text: String, val tint: CaptionTint, val onClick: () -> Unit) {
    override fun equals(other: Any?) = other is RadarCaption && text == other.text && tint == other.tint
    override fun hashCode() = text.hashCode()
}

internal enum class CaptionTint { QUIET, GOOD, PROBLEM, ACTION }

internal fun radarCaption(state: CrewState, actions: CrewActions, onMore: () -> Unit): RadarCaption {
    val blocker = state.blocker
    val share = state.share
    return when {
        state.wantsPosition && blocker != null ->
            RadarCaption(blocker.action, CaptionTint.PROBLEM, actions.onResolveBlocker)
        share != null -> {
            val (text, isProblem) = shareLabel(share, state.shareHealth, state.nowMs)
            val tint = when {
                isProblem -> CaptionTint.PROBLEM
                state.shareHealth == CrewShareHealth.LIVE -> CaptionTint.GOOD
                else -> CaptionTint.QUIET
            }
            RadarCaption(text, tint, onMore)
        }
        state.showsPosition -> RadarCaption(
            if (state.localPosition == null) "Finding you…" else "Not shared", CaptionTint.QUIET, onMore
        )
        else -> RadarCaption("Show me", CaptionTint.ACTION) { actions.onShowsPositionChange(true) }
    }
}

@Composable
private fun RadarCaption(caption: RadarCaption, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    // Swallows no more of the radar than the line itself, but reaches further for a finger.
    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable(role = Role.Button) { caption.onClick() }
            .heightIn(min = 48.dp)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        WearSwap(caption, contentKey = { it.tint to it.text.substringBefore(" · ") }) { shown ->
            val color = when (shown.tint) {
                CaptionTint.QUIET -> palette.inkMuted
                CaptionTint.GOOD -> palette.accentGreen
                CaptionTint.PROBLEM -> palette.accentRed
                CaptionTint.ACTION -> palette.accentOrange
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (shown.tint == CaptionTint.ACTION) {
                    Icon(
                        PaperIcons.LocateFixed,
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.padding(end = 4.dp).size(12.dp)
                    )
                }
                Text(
                    text = shown.text,
                    style = ChatVisualTokens.HintStyle,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Who asks for help, and the way to them once we are on the radar ourselves. */
@Composable
private fun AlertPill(
    alerts: List<CrewMemberPin>,
    vector: CrewRelativeVector?,
    heading: () -> Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val text = alertLabel(alerts)
    val way = vector?.let { "${distanceLabel(it.distanceMeters)} to the ${it.cardinal.spoken}" }
    // Reaches further for a finger than the pill that is seen.
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(text, way).joinToString(", ")
                liveRegion = LiveRegionMode.Assertive
            },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(palette.accentRed)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (vector != null) {
                BearingArrow(vector, palette.onAccentRed, 18.dp, heading)
            } else {
                Icon(PaperIcons.Siren, null, tint = palette.onAccentRed, modifier = Modifier.size(16.dp))
            }
            Column(Modifier.padding(start = 6.dp).weight(1f, fill = false)) {
                Text(
                    text = text,
                    style = ChatVisualTokens.HintStyle.copy(fontWeight = FontWeight.Bold),
                    color = palette.onAccentRed,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                WearReveal(vector) {
                    Text(
                        text = distanceLabel(it.distanceMeters),
                        style = ChatVisualTokens.MonoValueStyle.copy(fontWeight = FontWeight.Bold),
                        color = palette.onAccentRed,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** Nobody is on the radar, and we have not asked to be. */
@Composable
private fun NoRadar(state: CrewState, actions: CrewActions, onMore: () -> Unit) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier.fillMaxSize().background(palette.paper).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val alert = state.alerts.takeIf { it.isNotEmpty() }
        Icon(
            if (alert != null) PaperIcons.Siren else PaperIcons.Radar,
            contentDescription = null,
            tint = if (alert != null) palette.accentRed else palette.instrument,
            modifier = Modifier.size(30.dp)
        )
        Text(
            text = alert?.let(::alertLabel) ?: "No one is sharing yet",
            style = ChatVisualTokens.RowTitleStyle,
            color = if (alert != null) palette.accentRed else palette.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )
        RadarAction(
            "Share location",
            tint = palette.onAction,
            fill = palette.action,
            onClick = { actions.onSharingChange(true) },
            modifier = Modifier.padding(top = 10.dp)
        )
        RadarAction(
            "Check in",
            tint = palette.inkMuted,
            fill = Color.Transparent,
            onClick = onMore
        )
    }
}

@Composable
private fun RadarAction(
    text: String,
    tint: Color,
    fill: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .background(fill)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = ChatVisualTokens.RowTitleStyle, color = tint, maxLines = 1)
    }
}

/** Points toward [vector], turned with the watch by [heading]. */
@Composable
internal fun BearingArrow(vector: CrewRelativeVector, tint: Color, size: Dp, heading: () -> Float) {
    // Counted on past a full turn, so that it swings the shorter way to the next bearing.
    val counted = remember { floatArrayOf(vector.bearingDegrees.toFloat()) }
    counted[0] += CrewHeading.shortestTurn(counted[0], vector.bearingDegrees.toFloat())
    val bearing by animateFloatAsState(
        counted[0],
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "crewBearing"
    )
    Icon(
        Icons.Filled.Navigation,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(size)
            .graphicsLayer { rotationZ = CrewHeading.onScreen(bearing.toDouble(), heading()) }
    )
}

/** The colour of a member everywhere in the app. */
@Composable
internal fun memberColor(pin: CrewMemberPin): Color =
    colorForPeer(PeerIdentity.fingerprint(pin.fingerprint), LocalPaperPalette.current)

/** [pin] as drawn on the radar: at [vector] from its center, or right there without one. */
@Composable
private fun radarMember(pin: CrewMemberPin, vector: CrewRelativeVector?): RadarMember {
    val bearing = Math.toRadians(vector?.bearingDegrees ?: 0.0)
    val distance = vector?.distanceMeters ?: 0.0
    return RadarMember(
        id = pin.fingerprint,
        name = pin.nickname,
        color = memberColor(pin),
        isUrgent = pin.checkIn?.value?.status?.isUrgent == true,
        east = (sin(bearing) * distance).toFloat(),
        north = (cos(bearing) * distance).toFloat(),
        isCenter = vector == null,
        isPast = pin.isPlaceLastSeen
    )
}
