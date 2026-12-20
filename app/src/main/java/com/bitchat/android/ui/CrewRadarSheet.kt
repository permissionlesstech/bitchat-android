package com.bitchat.android.ui

import android.app.Application
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.R
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewCardinal
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewGeo
import com.bitchat.android.groups.CrewLocationBeacon
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewRelativeVector
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import com.bitchat.android.ui.theme.BitchatFontFamily
import java.text.NumberFormat
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

/** What keeps Update pin from reading the location, in the order the user resolves it. */
internal enum class CrewLocationBlocker { NONE, NEEDS_PERMISSION, PERMISSION_BLOCKED, SYSTEM_OFF, APP_OFF }

/**
 * Crew Mode for a private group: a north-up radar of the members' pins, sharing and updating our
 * own pin, and check-ins. Works offline; distances are measured from our own last pin, so the
 * screen never reads the location by itself.
 */
@Composable
internal fun CrewRadarSheet(
    group: BitchatGroup,
    myFingerprint: String,
    onDismiss: () -> Unit
) {
    val application = LocalContext.current.applicationContext as Application
    val crew: CrewRadarViewModel = viewModel(key = "crew-radar-${group.peerID}") {
        CrewRadarViewModel(application, group.peerID)
    }
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val isSharing by crew.isSharing.collectAsStateWithLifecycle()
    val pinUpdate by crew.pinUpdate.collectAsStateWithLifecycle()
    val lastCheckIn by crew.lastCheckIn.collectAsStateWithLifecycle()
    val nowMs = rememberClock()

    val members = remember(group) { group.members.mapTo(HashSet()) { it.fingerprint } }
    val pins = remember(storedPins, nowMs, members) {
        storedPins.mapNotNull { it.pruned(nowMs) }.filter { it.fingerprint in members }
    }
    val ownPin = pins.firstOrNull { it.fingerprint == myFingerprint }
    val others = pins.filter { it.fingerprint != myFingerprint }

    val locationManager = remember { LocationChannelManager.getInstance(application) }
    val access = rememberPlaceFeedLocationAccess(locationManager)
    val permission by locationManager.permissionState.collectAsStateWithLifecycle()
    val appLocationOn by locationManager.locationServicesEnabled.collectAsStateWithLifecycle()
    val systemLocationOn by locationManager.systemLocationEnabled.collectAsStateWithLifecycle()
    val blocker = when {
        permission != LocationChannelManager.PermissionState.AUTHORIZED ->
            if (access.blocker == PlaceFeedLocationBlocker.PERMISSION_BLOCKED) {
                CrewLocationBlocker.PERMISSION_BLOCKED
            } else {
                CrewLocationBlocker.NEEDS_PERMISSION
            }
        !systemLocationOn -> CrewLocationBlocker.SYSTEM_OFF
        !appLocationOn -> CrewLocationBlocker.APP_OFF
        else -> CrewLocationBlocker.NONE
    }

    // Sharing was switched on while location still needed the user's go-ahead.
    var wantsSharing by rememberSaveable(group.peerID) { mutableStateOf(false) }
    LaunchedEffect(wantsSharing, blocker) {
        if (wantsSharing && blocker == CrewLocationBlocker.NONE) {
            wantsSharing = false
            crew.setSharing(true)
        }
    }
    var confirming by remember { mutableStateOf<CrewCheckInStatus?>(null) }

    GroupSheet(title = R.string.crew_radar_title, onDismiss = onDismiss) {
        item {
            Column(
                modifier = Modifier.padding(horizontal = AboutHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "#${group.name}",
                    fontFamily = BitchatFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                SecondaryText(stringResource(R.string.crew_radar_intro))
            }
        }
        item {
            GroupCard {
                RadarSection(reference = ownPin?.location, others = others)
            }
        }
        item {
            CrewHeading(R.string.crew_your_pin)
            GroupCard {
                PinSection(
                    isSharing = isSharing,
                    ownPin = ownPin,
                    nowMs = nowMs,
                    pinUpdate = pinUpdate,
                    blocker = blocker.takeIf { isSharing || wantsSharing }
                        ?: CrewLocationBlocker.NONE,
                    onSharingChange = { enabled ->
                        if (!enabled) {
                            wantsSharing = false
                            crew.setSharing(false)
                        } else if (blocker == CrewLocationBlocker.NONE) {
                            crew.setSharing(true)
                        } else {
                            wantsSharing = true
                            access.request()
                        }
                    },
                    onResolveBlocker = access.request,
                    onUpdatePin = crew::updatePin
                )
            }
        }
        item {
            CrewHeading(R.string.crew_check_in)
            GroupCard {
                CheckInSection(
                    isSharing = isSharing,
                    lastCheckIn = lastCheckIn,
                    onCheckIn = { status ->
                        if (status.isUrgent) confirming = status else crew.checkIn(status)
                    }
                )
            }
        }
        item {
            CrewHeading(R.string.crew_members)
            GroupCard {
                if (pins.isEmpty()) {
                    SecondaryText(
                        stringResource(R.string.crew_radar_no_pins),
                        modifier = Modifier.padding(SheetRowHorizontal)
                    )
                }
                pins.forEachIndexed { index, pin ->
                    if (index > 0) SheetCardDivider()
                    MemberPinRow(
                        pin = pin,
                        isSelf = pin.fingerprint == myFingerprint,
                        reference = ownPin?.location,
                        nowMs = nowMs
                    )
                }
            }
        }
    }

    confirming?.let { status ->
        ConfirmationDialog(
            title = stringResource(
                if (status == CrewCheckInStatus.SOS) R.string.crew_confirm_sos_title
                else R.string.crew_confirm_need_help_title
            ),
            text = stringResource(
                if (isSharing) R.string.crew_confirm_urgent_text_with_pin
                else R.string.crew_confirm_urgent_text,
                group.name
            ),
            confirm = if (status == CrewCheckInStatus.SOS) R.string.crew_confirm_send_sos
            else R.string.crew_confirm_send_need_help,
            onConfirm = { crew.checkIn(status) },
            onDismiss = { confirming = null }
        )
    }
}

@Composable
private fun CrewHeading(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        fontFamily = BitchatFontFamily,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = AboutHorizontalPadding)
            .padding(bottom = 10.dp)
            .semantics { heading() }
    )
}

// Radar

@Composable
private fun RadarSection(reference: CrewLocationBeacon?, others: List<CrewMemberPin>) {
    val located = others.mapNotNull { pin -> pin.location?.let { pin to it } }
    if (located.isEmpty() || reference == null) {
        SecondaryText(
            stringResource(
                if (located.isEmpty()) R.string.crew_radar_no_pins
                else R.string.crew_radar_no_reference
            ),
            modifier = Modifier.padding(SheetRowHorizontal)
        )
        return
    }
    val vectors = located.map { (pin, location) ->
        pin to CrewGeo.relativeVector(reference, location)
    }
    val scaleMeters = radarScaleMeters(vectors.maxOf { it.second.distanceMeters })
    val description = vectors.map { (pin, vector) ->
        stringResource(
            R.string.cd_crew_radar_member,
            pin.nickname,
            formatDistance(vector.distanceMeters),
            stringResource(cardinalName(vector.cardinal))
        )
    }.joinToString("; ")
    val summary = stringResource(R.string.cd_crew_radar_summary, description)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(SheetRowHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.crew_direction_n),
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clearAndSetSemantics { }
        )
        RadarCanvas(
            vectors = vectors,
            scaleMeters = scaleMeters,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .clearAndSetSemantics { contentDescription = summary }
        )
        SecondaryText(
            stringResource(R.string.crew_radar_scale, formatDistance(scaleMeters)),
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

/** North-up, centered on our own last pin. Geographic, so it is not mirrored in RTL layouts. */
@Composable
private fun RadarCanvas(
    vectors: List<Pair<CrewMemberPin, CrewRelativeVector>>,
    scaleMeters: Double,
    modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        fontFamily = BitchatFontFamily,
        fontSize = 11.sp,
        color = colors.onSurface
    )
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2, size.height / 2)
        val radius = size.minDimension / 2 - 4.dp.toPx()
        drawCircle(colors.surfaceVariant.copy(alpha = 0.5f), radius, center)
        for (ring in 1..3) {
            drawCircle(
                colors.outlineVariant,
                radius * ring / 3f,
                center,
                style = Stroke(width = 1.dp.toPx())
            )
        }
        drawLine(
            colors.outlineVariant,
            Offset(center.x, center.y - radius),
            Offset(center.x, center.y + radius),
            1.dp.toPx()
        )
        drawLine(
            colors.outlineVariant,
            Offset(center.x - radius, center.y),
            Offset(center.x + radius, center.y),
            1.dp.toPx()
        )
        drawCircle(colors.primary, 6.dp.toPx(), center)

        vectors.forEach { (pin, vector) ->
            val distance = (vector.distanceMeters / scaleMeters).coerceAtMost(1.0) * radius
            val angle = Math.toRadians(vector.bearingDegrees)
            val point = Offset(
                center.x + (sin(angle) * distance).toFloat(),
                center.y - (cos(angle) * distance).toFloat()
            )
            val isUrgent = pin.checkIn?.status?.isUrgent == true
            drawCircle(if (isUrgent) colors.error else colors.tertiary, 7.dp.toPx(), point)
            drawCircle(colors.surface, 7.dp.toPx(), point, style = Stroke(2.dp.toPx()))
            val label = textMeasurer.measure(pin.nickname.take(12), labelStyle, maxLines = 1)
            val x = (point.x + 10.dp.toPx())
                .coerceAtMost(size.width - label.size.width)
                .coerceAtLeast(0f)
            val y = (point.y - label.size.height / 2f)
                .coerceIn(0f, (size.height - label.size.height).coerceAtLeast(0f))
            drawText(label, topLeft = Offset(x, y))
        }
    }
}

/** The outer ring: a round distance a little beyond the farthest member. */
internal fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_SCALES_METERS.firstOrNull { it >= farthestMeters * 1.1 } ?: RADAR_SCALES_METERS.last()

private val RADAR_SCALES_METERS = listOf(
    50.0, 100.0, 250.0, 500.0, 1_000.0, 2_500.0, 5_000.0, 10_000.0, 25_000.0, 50_000.0,
    100_000.0, 250_000.0, 500_000.0, 1_000_000.0, 2_500_000.0, 5_000_000.0, 10_000_000.0,
    20_100_000.0
)

// Own pin

@Composable
private fun PinSection(
    isSharing: Boolean,
    ownPin: CrewMemberPin?,
    nowMs: Long,
    pinUpdate: CrewPinUpdate,
    blocker: CrewLocationBlocker,
    onSharingChange: (Boolean) -> Unit,
    onResolveBlocker: () -> Unit,
    onUpdatePin: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = isSharing, role = Role.Switch, onValueChange = onSharingChange)
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.crew_share_title),
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            SecondaryText(stringResource(R.string.crew_share_explanation))
        }
        Spacer(modifier = Modifier.width(16.dp))
        Switch(checked = isSharing, onCheckedChange = null)
    }

    if (blocker != CrewLocationBlocker.NONE) {
        SheetCardDivider()
        BlockerRow(blocker, onResolveBlocker)
    }

    SheetCardDivider()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PinStatus(isSharing, ownPin, nowMs, pinUpdate)
        Button(
            onClick = onUpdatePin,
            enabled = isSharing && blocker == CrewLocationBlocker.NONE &&
                pinUpdate != CrewPinUpdate.Locating,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        ) {
            if (pinUpdate == CrewPinUpdate.Locating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current
                )
            } else {
                Icon(Icons.Outlined.MyLocation, contentDescription = null, Modifier.size(18.dp))
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.crew_update_pin), fontFamily = BitchatFontFamily)
        }
    }
}

@Composable
private fun PinStatus(
    isSharing: Boolean,
    ownPin: CrewMemberPin?,
    nowMs: Long,
    pinUpdate: CrewPinUpdate
) {
    val colors = MaterialTheme.colorScheme
    val (text, color) = when (pinUpdate) {
        CrewPinUpdate.Locating -> stringResource(R.string.crew_pin_locating) to colors.onSurfaceVariant
        CrewPinUpdate.NoFix -> stringResource(R.string.crew_pin_no_fix) to colors.error
        CrewPinUpdate.NotSent -> stringResource(R.string.crew_pin_not_sent) to colors.error
        CrewPinUpdate.Unavailable -> stringResource(R.string.crew_pin_unavailable) to colors.error
        CrewPinUpdate.Sent, CrewPinUpdate.Idle -> {
            val sentAtMs = ownPin?.locationAtMs
            val expiresAtMs = ownPin?.locationExpiresAtMs
            when {
                sentAtMs != null && expiresAtMs != null -> {
                    // The clock ticks every 15 s, so it can lag behind a pin just sent.
                    val minutesLeft = ((expiresAtMs - maxOf(nowMs, sentAtMs)) / 60_000)
                        .toInt().coerceAtLeast(1)
                    stringResource(
                        R.string.crew_pin_last,
                        relativeTime(sentAtMs, nowMs),
                        pluralStringResource(R.plurals.crew_minutes_left, minutesLeft, minutesLeft)
                    ) to colors.onSurfaceVariant
                }
                pinUpdate == CrewPinUpdate.Sent ->
                    stringResource(R.string.crew_pin_sent) to colors.onSurfaceVariant
                else -> stringResource(R.string.crew_pin_none) to colors.onSurfaceVariant
            }
        }
    }
    Text(
        text = text,
        fontFamily = BitchatFontFamily,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = color,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
    if (!isSharing && ownPin?.location != null) {
        SecondaryText(stringResource(R.string.crew_share_off_note))
    }
}

@Composable
private fun BlockerRow(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    val (message, action) = when (blocker) {
        CrewLocationBlocker.NEEDS_PERMISSION -> R.string.crew_location_needed to R.string.crew_allow
        CrewLocationBlocker.PERMISSION_BLOCKED ->
            R.string.crew_location_permission_blocked to R.string.crew_open_settings
        CrewLocationBlocker.SYSTEM_OFF -> R.string.crew_location_system_off to R.string.crew_open_settings
        CrewLocationBlocker.APP_OFF -> R.string.crew_location_app_off to R.string.crew_turn_on
        CrewLocationBlocker.NONE -> return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = SheetRowHorizontal, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(message),
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        TextButton(onClick = onResolve, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) {
            Text(stringResource(action), fontFamily = BitchatFontFamily)
        }
    }
}

// Check-ins

@Composable
private fun CheckInSection(
    isSharing: Boolean,
    lastCheckIn: CrewCheckInOutcome?,
    onCheckIn: (CrewCheckInStatus) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(CrewCheckInStatus.SAFE, CrewCheckInStatus.MOVING, CrewCheckInStatus.AT_MEETUP)
                .forEach { status ->
                    FilledTonalButton(
                        onClick = { onCheckIn(status) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        CheckInLabel(status)
                    }
                }
            OutlinedButton(
                onClick = { onCheckIn(CrewCheckInStatus.NEED_HELP) },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                CheckInLabel(CrewCheckInStatus.NEED_HELP)
            }
            Button(
                onClick = { onCheckIn(CrewCheckInStatus.SOS) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                CheckInLabel(CrewCheckInStatus.SOS)
            }
        }
        SecondaryText(
            stringResource(
                if (isSharing) R.string.crew_check_in_hint_with_pin else R.string.crew_check_in_hint
            )
        )
        lastCheckIn?.let { outcome ->
            Text(
                text = if (outcome.isSent) {
                    stringResource(
                        R.string.crew_check_in_sent,
                        "${outcome.status.emoji} ${stringResource(statusLabel(outcome.status))}"
                    )
                } else {
                    stringResource(R.string.crew_check_in_failed)
                },
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                color = if (outcome.isSent) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun CheckInLabel(status: CrewCheckInStatus) {
    // The emoji is decoration: TalkBack reads the label alone.
    Text(
        text = status.emoji,
        modifier = Modifier.clearAndSetSemantics { }
    )
    Spacer(modifier = Modifier.width(6.dp))
    Text(stringResource(statusLabel(status)), fontFamily = BitchatFontFamily)
}

@StringRes
internal fun statusLabel(status: CrewCheckInStatus): Int = when (status) {
    CrewCheckInStatus.SAFE -> R.string.crew_status_safe
    CrewCheckInStatus.MOVING -> R.string.crew_status_moving
    CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
    CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
    CrewCheckInStatus.SOS -> R.string.crew_status_sos
}

// Members

@Composable
private fun MemberPinRow(
    pin: CrewMemberPin,
    isSelf: Boolean,
    reference: CrewLocationBeacon?,
    nowMs: Long
) {
    val colors = MaterialTheme.colorScheme
    val isUrgent = pin.checkIn?.status?.isUrgent == true
    val location = pin.location
    val vector = if (!isSelf && location != null && reference != null) {
        CrewGeo.relativeVector(reference, location)
    } else {
        null
    }
    val name = if (isSelf) stringResource(R.string.group_you, pin.nickname) else pin.nickname
    val accuracy = location?.accuracyMeters?.takeIf { it in 1 until 0xFFFF }
        ?.let { stringResource(R.string.crew_accuracy, formatDistance(it.toDouble())) }
    val pinAge = pin.locationAtMs?.let {
        stringResource(R.string.crew_member_pin_age, relativeTime(it, nowMs))
    }
    val noReference = stringResource(R.string.crew_member_no_reference)
        .takeIf { location != null && vector == null && !isSelf }
    val locationLine = listOfNotNull(
        vector?.let {
            stringResource(
                R.string.crew_member_distance,
                formatDistance(it.distanceMeters),
                stringResource(cardinalShort(it.cardinal))
            )
        } ?: noReference,
        accuracy,
        pinAge
    ).joinToString(" · ")
    val checkInLine = pin.checkIn?.let { checkIn ->
        stringResource(
            R.string.crew_member_check_in,
            "${checkIn.status.emoji} ${stringResource(statusLabel(checkIn.status))}",
            pin.checkInAtMs?.let { relativeTime(it, nowMs) }.orEmpty()
        )
    }
    val battery = pin.batteryPercent
    val description = listOfNotNull(
        vector?.let {
            stringResource(
                R.string.cd_crew_radar_member,
                name,
                formatDistance(it.distanceMeters),
                stringResource(cardinalName(it.cardinal))
            )
        } ?: name,
        noReference,
        accuracy,
        pinAge,
        checkInLine,
        battery?.let { stringResource(R.string.cd_crew_battery, it) }
    ).joinToString(", ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = SheetRowHorizontal, vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = if (isUrgent) colors.errorContainer else colors.secondaryContainer,
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(pin.checkIn?.status?.emoji ?: "📍", fontSize = 16.sp)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = name,
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            locationLine.takeIf { it.isNotEmpty() }?.let { SecondaryText(it) }
            checkInLine?.let {
                Text(
                    text = it,
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = if (isUrgent) colors.error else colors.onSurfaceVariant,
                    fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
        battery?.let {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.crew_battery, it),
                fontFamily = BitchatFontFamily,
                fontSize = 12.sp,
                color = if (it <= LOW_BATTERY_PERCENT) colors.error else colors.onSurfaceVariant
            )
        }
    }
}

// Formatting

@Composable
private fun formatDistance(meters: Double): String =
    if (meters < 1000) {
        stringResource(R.string.crew_distance_meters, meters.roundToInt())
    } else {
        val kilometers = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (meters < 10_000) 1 else 0
        }.format(meters / 1000)
        stringResource(R.string.crew_distance_kilometers, kilometers)
    }

@Composable
private fun relativeTime(timeMs: Long, nowMs: Long): String =
    if (nowMs - timeMs < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.crew_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(
            timeMs, nowMs, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }

@StringRes
private fun cardinalShort(cardinal: CrewCardinal): Int = when (cardinal) {
    CrewCardinal.N -> R.string.crew_direction_n
    CrewCardinal.NE -> R.string.crew_direction_ne
    CrewCardinal.E -> R.string.crew_direction_e
    CrewCardinal.SE -> R.string.crew_direction_se
    CrewCardinal.S -> R.string.crew_direction_s
    CrewCardinal.SW -> R.string.crew_direction_sw
    CrewCardinal.W -> R.string.crew_direction_w
    CrewCardinal.NW -> R.string.crew_direction_nw
}

@StringRes
private fun cardinalName(cardinal: CrewCardinal): Int = when (cardinal) {
    CrewCardinal.N -> R.string.cd_crew_direction_n
    CrewCardinal.NE -> R.string.cd_crew_direction_ne
    CrewCardinal.E -> R.string.cd_crew_direction_e
    CrewCardinal.SE -> R.string.cd_crew_direction_se
    CrewCardinal.S -> R.string.cd_crew_direction_s
    CrewCardinal.SW -> R.string.cd_crew_direction_sw
    CrewCardinal.W -> R.string.cd_crew_direction_w
    CrewCardinal.NW -> R.string.cd_crew_direction_nw
}

/** The current time, advancing while the sheet is shown so that ages and expiries stay true. */
@Composable
private fun rememberClock(): Long {
    val nowMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    return nowMs
}

private const val CLOCK_TICK_MS = 15_000L
private const val LOW_BATTERY_PERCENT = 20
