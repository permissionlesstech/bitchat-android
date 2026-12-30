package com.bitchat.watch.ui.crew

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewRadarCenter
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.toBeacon
import com.bitchat.android.ui.CrewHeading
import com.bitchat.android.ui.CrewRadarMotion
import com.bitchat.android.ui.hasCompass
import com.bitchat.android.ui.rememberDeviceHeading
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.ui.WearChatState
import com.bitchat.watch.ui.WearHaptics
import com.bitchat.watch.ui.WearPersonAvatar
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Crew Mode for a private group on the wrist: the radar fills the display, and check-ins, our own
 * location and the crew follow below it.
 *
 * [active] is false while the screen is only revealed behind a swipe: it then reads no location,
 * leaves the compass alone and does not keep the display on.
 */
@Composable
internal fun CrewRadarScreen(group: BitchatGroup, myFingerprint: String, active: Boolean) {
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    val conversationID = group.peerID
    val nowMs = rememberCrewClock()
    val pins = rememberCrewPins(runtime, group, nowMs)
    val shares by runtime.crewSharing.collectAsState()
    val shareHealth by runtime.crewShareHealth.collectAsState()
    val showsPosition by runtime.crewShowsPosition.collectAsState()
    val lastCheckIns by runtime.lastCheckIns.collectAsState()
    val findable by runtime.crewFindable.collectAsState()
    // Read only while this radar is in front, and never sent.
    val ownPosition by remember(runtime, active) {
        if (active) runtime.crewOwnPosition().map { it?.toBeacon(batteryPercent = null) }
        else flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val share = shares[conversationID]
    val access = rememberCrewLocationAccess()

    var pickedDuration by rememberSaveable(conversationID) {
        mutableStateOf(share?.duration ?: CrewShareDuration.DEFAULT)
    }
    // Sharing was switched on while the location still needed the user's go-ahead.
    var wantsSharing by rememberSaveable(conversationID) { mutableStateOf(false) }
    LaunchedEffect(wantsSharing, access.blocker) {
        if (wantsSharing && access.blocker == null) {
            wantsSharing = false
            runtime.startCrewSharing(conversationID, pickedDuration)
        }
    }
    var followsWatch by rememberSaveable { mutableStateOf(true) }
    val hasCompass = remember(context) { hasCompass(context) }
    var confirming by remember { mutableStateOf<CrewCheckInStatus?>(null) }
    // Asked after a call for help has gone out, so that it never holds one back.
    var offersSharing by rememberSaveable(conversationID) { mutableStateOf(false) }

    if (active) {
        LifecycleResumeEffect(conversationID) {
            WearChatState.openRadar = conversationID
            WearNotificationCoordinator.getInstance(context).clearCrewCheckIns(conversationID)
            onPauseOrDispose { WearChatState.openRadar = null }
        }
    }

    val state = CrewState(
        myFingerprint = myFingerprint,
        myNickname = group.member(myFingerprint)?.nickname.orEmpty(),
        pins = pins,
        nowMs = nowMs,
        share = share,
        shareHealth = shareHealth,
        duration = share?.duration ?: pickedDuration,
        showsPosition = showsPosition,
        localPosition = ownPosition,
        blocker = access.blocker.takeIf { share != null || showsPosition || wantsSharing },
        hasCompass = hasCompass,
        followsWatch = followsWatch,
        lastCheckIn = lastCheckIns[conversationID]?.takeIf { it.isLiveAt(nowMs) },
        isFindable = conversationID in findable
    )
    fun checkIn(status: CrewCheckInStatus) {
        // SOS has knocked already, when it was held long enough.
        runtime.startCheckIn(conversationID, status) { outcome ->
            if (!outcome.isSent) WearHaptics.reject(context)
            else if (status != CrewCheckInStatus.SOS) WearHaptics.click(context)
        }
        if (status.isUrgent) offersSharing = share == null
    }
    val actions = CrewActions(
        onSharingChange = { enabled ->
            WearHaptics.tick(context)
            when {
                !enabled -> {
                    wantsSharing = false
                    runtime.stopCrewSharing(conversationID)
                }
                access.blocker == null -> runtime.startCrewSharing(conversationID, pickedDuration)
                else -> {
                    wantsSharing = true
                    access.request()
                }
            }
        },
        onDurationChange = { duration ->
            WearHaptics.tick(context)
            pickedDuration = duration
            if (share != null) runtime.startCrewSharing(conversationID, duration)
        },
        onShowsPositionChange = { shows ->
            WearHaptics.tick(context)
            // Location allowed for this must not start a share that was left waiting for it.
            wantsSharing = false
            runtime.setCrewShowsPosition(shows)
            if (shows && access.blocker != null) access.request()
        },
        onResolveBlocker = access.request,
        onFollowsWatchChange = {
            WearHaptics.tick(context)
            followsWatch = it
        },
        onCheckIn = { status -> if (status.isUrgent) confirming = status else checkIn(status) },
        onSosHeld = { checkIn(CrewCheckInStatus.SOS) },
        onSosClick = { confirming = CrewCheckInStatus.SOS },
        onFindableChange = {
            WearHaptics.tick(context)
            runtime.setCrewFindable(conversationID, it)
        }
    )
    val center = state.center
    val heading = rememberDeviceHeading(
        enabled = active && hasCompass && followsWatch && center != null,
        // Only for the declination, computed on the watch.
        referenceLatitude = center?.latitude,
        referenceLongitude = center?.longitude
    )
    if (active) {
        CrewRadarHaptics(state, isTurning = hasCompass && followsWatch, heading = { heading.value })
    }

    CrewRadarContent(state, actions, heading = { heading.value }, isInFront = active)

    val confirmed = confirming ?: CrewCheckInStatus.NEED_HELP
    CrewDialog(
        visible = confirming != null,
        icon = { Icon(confirmed.icon, null, Modifier.size(28.dp), tint = LocalPaperPalette.current.accentRed) },
        title = if (confirmed == CrewCheckInStatus.SOS) "Send SOS?" else "Ask for help?",
        text = "Alerts everyone in ${group.name} now" + if (share != null) ", with your location" else "",
        isUrgent = true,
        onConfirm = {
            confirming = null
            checkIn(confirmed)
        },
        onDismiss = { confirming = null }
    )
    CrewDialog(
        visible = offersSharing && confirming == null,
        icon = { Icon(PaperIcons.LocateFixed, null, Modifier.size(28.dp), tint = LocalPaperPalette.current.ink) },
        title = "Share your location?",
        text = "So ${group.name} can find you",
        isUrgent = false,
        onConfirm = {
            offersSharing = false
            actions.onSharingChange(true)
        },
        onDismiss = { offersSharing = false }
    )
}

/** Makes the wrist feel a call for help, and the moment the watch points at someone. */
@Composable
private fun CrewRadarHaptics(state: CrewState, isTurning: Boolean, heading: () -> Float) {
    val context = LocalContext.current
    val alerts = state.alerts.map { it.fingerprint to it.checkIn?.sentAtMs }.toSet()
    // Those who already asked when the radar opened are in plain sight.
    val known = remember { alerts.toMutableSet() }
    LaunchedEffect(alerts) {
        if (alerts.count(known::add) > 0) WearHaptics.alarm(context)
    }
    if (!isTurning || state.center !is CrewRadarCenter.Self) return
    val current by rememberUpdatedState(state)
    LaunchedEffect(Unit) {
        val facing = RadarFacing()
        snapshotFlow {
            val turn = heading()
            val center = current.center
            current.others.mapNotNull { pin ->
                val location = pin.place
                if (center == null || location == null) null
                else pin.fingerprint to
                    CrewHeading.onScreen(center.vectorTo(location).bearingDegrees, turn)
            }.toMap()
        }.distinctUntilChanged().collect { angles ->
            if (facing.update(angles)) WearHaptics.tick(context)
        }
    }
}

/**
 * The screen without any state of its own. [heading] is where the watch points, read only while
 * drawing so that turning it does not recompose the list.
 */
@Composable
internal fun CrewRadarContent(
    state: CrewState,
    actions: CrewActions,
    heading: () -> Float,
    isInFront: Boolean = true,
    listState: TransformingLazyColumnState = rememberTransformingLazyColumnState()
) {
    val palette = LocalPaperPalette.current
    val scope = rememberCoroutineScope()
    val spec = rememberTransformationSpec()
    val displayHeight = LocalConfiguration.current.screenHeightDp.dp
    // Kept here, so that scrolling away and back does not bring everyone in anew.
    val motion = remember { CrewRadarMotion().apply { isOpening = true } }
    LaunchedEffect(motion) { motion.run() }
    LaunchedEffect(motion) {
        delay(RADAR_OPENING_MS)
        motion.isOpening = false
    }
    val isAtRadar by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItems.firstOrNull()?.index ?: 0 == 0 }
    }
    KeepDisplayOn(isInFront && isAtRadar && state.center != null)

    // The clock would stand on the radar's north.
    ScreenScaffold(scrollState = listState, timeText = {}) {
        TransformingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().background(palette.paper),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            // The radar takes the whole display; everything else keeps clear of its round edge.
            contentPadding = PaddingValues(bottom = displayHeight / 4)
        ) {
            item(key = "radar") {
                CrewRadarFace(
                    state = state,
                    motion = motion,
                    actions = actions,
                    heading = heading,
                    onMore = { scope.launch { listState.animateScrollToItem(CHECK_IN_ITEM) } },
                    modifier = Modifier.fillMaxWidth().height(displayHeight)
                )
            }
            item(key = "check_in") {
                CheckInHeader(state, Modifier.rowOf(this, spec))
            }
            item(key = "check_in_1") {
                CheckInPair(
                    CrewCheckInStatus.SAFE, CrewCheckInStatus.MOVING, state.currentStatus,
                    actions.onCheckIn, Modifier.rowOf(this, spec)
                )
            }
            item(key = "check_in_2") {
                CheckInPair(
                    CrewCheckInStatus.AT_MEETUP, CrewCheckInStatus.NEED_HELP, state.currentStatus,
                    actions.onCheckIn, Modifier.rowOf(this, spec)
                )
            }
            item(key = "sos") {
                SosButton(actions.onSosHeld, actions.onSosClick, Modifier.rowOf(this, spec))
            }
            item(key = "location") {
                SectionTitle("Location", Modifier.rowOf(this, spec))
            }
            item(key = "share") {
                val status = state.share?.let { shareLabel(it, state.shareHealth, state.nowMs) }
                SwitchButton(
                    checked = state.isSharing,
                    onCheckedChange = actions.onSharingChange,
                    modifier = Modifier.rowOf(this, spec).fillMaxWidth(),
                    secondaryLabel = {
                        Text(
                            text = status?.first ?: "With this group",
                            color = when {
                                status == null -> palette.inkFaint
                                status.second -> palette.accentRed
                                else -> palette.accentGreen
                            },
                            maxLines = 1
                        )
                    }
                ) { Text("Share live", maxLines = 1) }
            }
            item(key = "duration") {
                DurationRow(state.duration, actions.onDurationChange, Modifier.rowOf(this, spec))
            }
            state.blocker?.let { blocker ->
                item(key = "blocker") {
                    FilledTonalButton(
                        onClick = actions.onResolveBlocker,
                        modifier = Modifier.rowOf(this, spec).fillMaxWidth(),
                        icon = {
                            Icon(PaperIcons.MapPin, null, Modifier.size(20.dp), tint = palette.accentRed)
                        }
                    ) { Text(blocker.action, maxLines = 1) }
                }
            }
            // Sharing shows us as well.
            if (!state.isSharing) {
                item(key = "position") {
                    SwitchButton(
                        checked = state.showsPosition,
                        onCheckedChange = actions.onShowsPositionChange,
                        modifier = Modifier.rowOf(this, spec).fillMaxWidth(),
                        secondaryLabel = { Text("On this watch only", maxLines = 1) }
                    ) { Text("Show me", maxLines = 1) }
                }
            }
            item(key = "findable") {
                SwitchButton(
                    checked = state.isFindable,
                    onCheckedChange = actions.onFindableChange,
                    modifier = Modifier.rowOf(this, spec).fillMaxWidth(),
                    secondaryLabel = { Text("Also without GPS", maxLines = 1) }
                ) { Text("Let crew find me", maxLines = 1) }
            }
            if (state.hasCompass) {
                item(key = "compass") {
                    SwitchButton(
                        checked = state.followsWatch,
                        onCheckedChange = actions.onFollowsWatchChange,
                        modifier = Modifier.rowOf(this, spec).fillMaxWidth(),
                        secondaryLabel = { Text("Turns with you", maxLines = 1) }
                    ) { Text("Compass", maxLines = 1) }
                }
            }
            if (state.others.isNotEmpty()) {
                item(key = "crew") { SectionTitle("Crew", Modifier.rowOf(this, spec)) }
                items(rosterOrder(state), key = { "member:${it.fingerprint}" }) { pin ->
                    CrewMemberRow(
                        pin, state, heading,
                        Modifier.animateItem().rowOf(this, spec)
                    )
                }
            }
            item(key = "privacy") {
                Text(
                    text = "Encrypted. Last seen kept for 24 h.",
                    style = ChatVisualTokens.HintStyle,
                    color = palette.inkFaint,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.rowOf(this, spec).fillMaxWidth().padding(top = 6.dp)
                )
            }
        }
    }
}

private const val CHECK_IN_ITEM = 2

/** What reaches the radar while its screen comes up is simply there. */
private const val RADAR_OPENING_MS = 300L

/** Clear of the display's round edge, and curving along it as the list scrolls. */
@Composable
private fun Modifier.rowOf(scope: TransformingLazyColumnItemScope, spec: TransformationSpec): Modifier =
    padding(horizontal = 14.dp)
        .transformedHeight(scope, spec)
        .graphicsLayer {
            with(spec) { with(scope) { applyContainerTransformation(scrollProgress) } }
        }

/** Someone walking toward a friend looks at the radar without touching it, but not for ever. */
@Composable
private fun KeepDisplayOn(isOn: Boolean) {
    val view = LocalView.current
    var hasTimedOut by remember(isOn) { mutableStateOf(false) }
    LaunchedEffect(isOn) {
        if (!isOn) return@LaunchedEffect
        delay(KEEP_ON_MS)
        hasTimedOut = true
    }
    DisposableEffect(view, isOn && !hasTimedOut) {
        val previous = view.keepScreenOn
        if (isOn && !hasTimedOut) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}

private const val KEEP_ON_MS = 3 * 60_000L

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = LocalPaperPalette.current.ink,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp).semantics { heading() }
    )
}

/** Our status with its age, or how the last check-in failed. */
@Composable
private fun CheckInHeader(state: CrewState, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val last = state.lastCheckIn
    val (line, color) = when {
        last == null -> "Tell your crew" to palette.inkFaint
        !last.isSent -> "Not sent. No one in range" to palette.accentRed
        else -> "${last.status.label} · ${ageLabel(last.atMs, state.nowMs)}" to
            if (last.status.isUrgent) palette.accentRed else palette.accentGreen
    }
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        SectionTitle("Check in")
        WearSwap(line to color, contentKey = { it.first.substringBefore(" · ") }) { (text, tint) ->
            Text(
                text = text,
                style = ChatVisualTokens.SystemActionStyle,
                color = tint,
                maxLines = 1,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

private val CrewState.currentStatus: CrewCheckInStatus?
    get() = lastCheckIn?.takeIf { it.isSent }?.status

@Composable
private fun DurationRow(
    current: CrewShareDuration,
    onChange: (CrewShareDuration) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(27.dp))
            .background(palette.segmentedTrack)
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        // Five in one line would be too narrow to hit on a small watch.
        CrewShareDuration.entries.chunked(3).forEach { durations ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                durations.forEach { duration ->
                    val isSelected = duration == current
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) palette.action else palette.segmentedTrack)
                            .selectable(isSelected, role = Role.RadioButton) { onChange(duration) }
                            .semantics { contentDescription = "Share ${duration.spoken}" },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = duration.label,
                            style = ChatVisualTokens.SystemActionStyle,
                            color = if (isSelected) palette.onAction else palette.inkMuted,
                            maxLines = 1,
                            modifier = Modifier.clearAndSetSemantics { }
                        )
                    }
                }
            }
        }
    }
}

/** Urgent members first, then everyone else from nearest to farthest. */
private fun rosterOrder(state: CrewState): List<CrewMemberPin> {
    val center = state.center
    return state.others.sortedWith(
        compareByDescending<CrewMemberPin> { it.checkIn?.value?.status?.isUrgent == true }.thenBy { pin ->
            val location = pin.place
            if (center != null && location != null) center.vectorTo(location).distanceMeters
            else Double.MAX_VALUE
        }
    )
}

/** A member with their status and, once we are on the radar ourselves, the way to them. */
@Composable
private fun CrewMemberRow(
    pin: CrewMemberPin,
    state: CrewState,
    heading: () -> Float,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val status = pin.checkIn?.value?.status
    val isUrgent = status?.isUrgent == true
    val vector = (state.center as? CrewRadarCenter.Self)?.let { self ->
        pin.place?.let(self::vectorTo)
    }
    val isPast = pin.location == null && pin.lastSeen != null
    val age = (pin.checkIn?.sentAtMs ?: pin.placeAtMs ?: pin.lastSeen?.heardAtMs)
        ?.let { ageLabel(it, state.nowMs) }
    val detail = when {
        status != null -> listOfNotNull(status.label, age?.replace(' ', '\u00A0')).joinToString(" · ")
        isPast -> "Seen $age" + if (age == ageLabel(state.nowMs, state.nowMs)) "" else " ago"
        age == null || age == ageLabel(state.nowMs, state.nowMs) -> "Sharing"
        else -> "$age ago"
    }
    val description = listOfNotNull(
        pin.nickname,
        vector?.let { (if (isPast) "about " else "") + "${distanceLabel(it.distanceMeters)} to the ${it.cardinal.spoken}" },
        detail,
        pin.batteryPercent?.let { "battery $it percent" }
    ).joinToString(", ")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(palette.card)
            .clearAndSetSemantics { contentDescription = description }
            .padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        WearPersonAvatar(pin.nickname, if (isUrgent) palette.accentRed else memberColor(pin), size = 28.dp)
        Column(Modifier.padding(start = 8.dp).weight(1f)) {
            Text(
                text = pin.nickname,
                style = ChatVisualTokens.RowTitleStyle,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = detail,
                style = ChatVisualTokens.HintStyle,
                color = if (isUrgent) palette.accentRed else palette.inkFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        WearReveal(vector) { way ->
            Column(Modifier.padding(start = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BearingArrow(way, if (isUrgent) palette.accentRed else memberColor(pin), 16.dp, heading)
                Text(
                    text = (if (isPast) "~" else "") + distanceLabel(way.distanceMeters),
                    style = ChatVisualTokens.TimestampStyle,
                    color = palette.inkMuted,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun CrewDialog(
    visible: Boolean,
    icon: @Composable () -> Unit,
    title: String,
    text: String,
    isUrgent: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        icon = { icon() },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = onConfirm,
                colors = if (isUrgent) {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError
                    )
                } else {
                    IconButtonDefaults.filledIconButtonColors()
                }
            )
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) }
    )
}
