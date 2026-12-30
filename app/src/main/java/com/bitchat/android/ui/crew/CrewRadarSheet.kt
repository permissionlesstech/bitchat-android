package com.bitchat.android.ui.crew

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.chat.NotificationPrompt
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.launch

/**
 * Crew Mode for a private group: anyone who asked for help first, our own live location, a radar
 * of the members' live locations that turns with the phone, the crew and check-ins. Works
 * offline. While someone else is on the radar, live or last seen, our own position is read on this
 * device to centre the radar on us, if the location may be used. It is only sent while we share.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CrewRadarSheet(
    group: BitchatGroup,
    myFingerprint: String,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Set to false to close it from the outside: it slides down, then calls [onDismiss]. */
    isOpen: Boolean = true
) {
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val crew = rememberCrew(group)
    LifecycleStartEffect(crew) {
        crew.onRadarShown()
        onStopOrDispose { crew.onRadarHidden() }
    }
    LifecycleStartEffect(crew, "reports") {
        val lookUp = crew.lookUpMembers()
        onStopOrDispose { lookUp.cancel() }
    }
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val share by crew.share.collectAsStateWithLifecycle()
    val shareHealth by crew.shareHealth.collectAsStateWithLifecycle()
    val lastCheckIn by crew.lastCheckIn.collectAsStateWithLifecycle()
    val ownPosition by crew.ownPosition.collectAsStateWithLifecycle()
    val isFindable by crew.isFindable.collectAsStateWithLifecycle()
    val helpsFind by crew.helpsFind.collectAsStateWithLifecycle()
    val nowMs = rememberCrewClock()

    val pins = rememberCurrentCrewPins(storedPins, group, nowMs)

    val locationManager = remember { LocationChannelManager.getInstance(application) }
    val access = rememberCrewLocationAccess(locationManager)

    var pickedDuration by rememberSaveable(group.peerID) {
        mutableStateOf(share?.duration ?: CrewShareDuration.DEFAULT)
    }
    // Sharing was switched on while location still needed the user's go-ahead.
    var wantsSharing by rememberSaveable(group.peerID) { mutableStateOf(false) }
    LaunchedEffect(wantsSharing, access.blocker) {
        if (wantsSharing && access.blocker == CrewLocationBlocker.NONE) {
            wantsSharing = false
            crew.startSharing(pickedDuration)
        }
    }
    var followsPhone by rememberSaveable { mutableStateOf(true) }
    val hasCompass = remember(context) { hasCompass(context) }
    var confirming by remember { mutableStateOf<CrewCheckInStatus?>(null) }
    // Asked after a call for help has gone out, so that it never holds one back.
    var offersSharing by rememberSaveable(group.peerID) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val state = CrewRadarState(
        groupName = group.name,
        memberCount = group.members.size,
        myFingerprint = myFingerprint,
        myNickname = group.members.firstOrNull { it.fingerprint == myFingerprint }?.nickname.orEmpty(),
        pins = pins,
        nowMs = nowMs,
        share = share,
        shareHealth = shareHealth,
        duration = share?.duration ?: pickedDuration,
        lastCheckIn = lastCheckIn?.takeIf { it.isLiveAt(nowMs) },
        blocker = access.blocker.takeIf { share != null || wantsSharing } ?: CrewLocationBlocker.NONE,
        positionBlocker = access.blocker.takeIf {
            share == null && pins.any { it.fingerprint != myFingerprint && it.place != null }
        } ?: CrewLocationBlocker.NONE,
        hasCompass = hasCompass,
        followsPhone = followsPhone,
        localPosition = ownPosition,
        isFindable = isFindable,
        helpsFind = helpsFind,
        helpBlocker = access.blocker.takeIf { helpsFind } ?: CrewLocationBlocker.NONE
    )
    val center = remember(state.myFingerprint, pins, ownPosition) { state.center }
    val actions = CrewRadarActions(
        onSharingChange = { enabled ->
            when {
                !enabled -> {
                    wantsSharing = false
                    crew.stopSharing()
                }
                access.blocker == CrewLocationBlocker.NONE -> crew.startSharing(pickedDuration)
                else -> {
                    wantsSharing = true
                    access.request()
                }
            }
        },
        onDurationChange = { duration ->
            pickedDuration = duration
            if (share != null) crew.startSharing(duration)
        },
        onResolveShareBlocker = access.request,
        onResolvePositionBlocker = {
            // Location allowed for this must not start a share that was left waiting for it.
            wantsSharing = false
            access.request()
        },
        onCheckIn = { status -> if (status.isUrgent) confirming = status else crew.checkIn(status) },
        onSosHeld = {
            crew.checkIn(CrewCheckInStatus.SOS)
            offersSharing = share == null
        },
        onFollowsPhoneChange = { followsPhone = it },
        // Works without our location, so it does not ask for it.
        onFindableChange = crew::setFindable,
        onHelpsFindChange = { helps ->
            wantsSharing = false
            crew.setHelpsFind(helps)
            if (helps && access.blocker != CrewLocationBlocker.NONE) access.request()
        }
    )
    val heading = rememberDeviceHeading(
        enabled = hasCompass && followsPhone && center != null,
        // Only for the declination, computed on the device.
        referenceLatitude = center?.latitude,
        referenceLongitude = center?.longitude
    )

    BitchatBottomSheet(
        onDismissRequest = onDismiss,
        isOpen = isOpen,
        // The list runs on behind the navigation bar and pads itself.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                title = { CrewSheetTitle(state.groupName, state.memberCount) },
                onClose = onDismiss,
                backgroundAlpha = rememberTopBarAlpha(listState),
                modifier = Modifier.zIndex(1f)
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = PaperSpacing.Screen,
                    end = PaperSpacing.Screen,
                    top = 8.dp,
                    bottom = 28.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                )
            ) {
                crewRadarItems(state, center, actions, heading = { heading.value })
            }
            NotificationPrompt(
                viewModel = accessPrompts,
                moment = AccessPrompt.CREW_ALERTS,
                text = stringResource(R.string.prompt_notifications_crew, group.name),
                relevant = true,
                // Someone asking for help, us included, comes first.
                busy = confirming != null || offersSharing || pins.any { it.checkIn?.value?.status?.isUrgent == true },
                // The sheet runs behind the navigation bar, so the prompt keeps clear of it.
                modifier = Modifier.navigationBarsPadding()
            )
        }
    }

    confirming?.let { status ->
        UrgentCheckInDialog(
            status = status,
            groupName = group.name,
            includesPin = share != null,
            onConfirm = {
                crew.checkIn(status)
                offersSharing = share == null
            },
            onDismiss = { confirming = null }
        )
    }
    if (offersSharing) {
        ConfirmationDialog(
            title = stringResource(R.string.crew_offer_share_title),
            text = stringResource(R.string.crew_offer_share_text, group.name),
            confirm = R.string.crew_offer_share_confirm,
            onConfirm = {
                actions.onSharingChange(true)
                // Whether it worked, or what it still needs, shows at the top.
                scope.launch { listState.animateScrollToItem(0) }
            },
            onDismiss = { offersSharing = false },
            dismiss = R.string.not_now,
            confirmStyle = PaperButtonStyle.Primary
        )
    }
}

@Composable
private fun CrewSheetTitle(groupName: String, memberCount: Int) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PaperRowIcon(
            icon = PaperIcons.Radar,
            tint = palette.action
        )
        Column {
            Text(
                text = stringResource(R.string.crew_radar_title),
                style = PaperType.title,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
            Row {
                Text(
                    text = groupName,
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = " · ",
                    style = PaperType.monoValue.copy(fontSize = 11.sp),
                    color = palette.inkFaint
                )
                Text(
                    text = pluralStringResource(R.plurals.crew_member_count, memberCount, memberCount),
                    style = PaperType.monoValue.copy(fontSize = 11.sp, textDirection = TextDirection.Content),
                    color = palette.inkFaint,
                    maxLines = 1
                )
            }
        }
    }
}
