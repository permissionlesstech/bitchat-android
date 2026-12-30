package com.bitchat.watch.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.R
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.ui.WearReveal
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.crew.alertLabel
import com.bitchat.watch.ui.crew.rememberCrewClock
import com.bitchat.watch.ui.crew.rememberCrewPins
import com.bitchat.watch.ui.crew.shareLabel
import com.bitchat.watch.ui.people.WearPersonAvatar
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A private group: its crew radar, its walkie-talkie and who is in it. */
@Composable
internal fun GroupInfoScreen(
    group: BitchatGroup,
    myFingerprint: String,
    onOpenRadar: () -> Unit,
    onOpenWalkie: () -> Unit
) {
    val context = LocalContext.current
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    val scope = rememberCoroutineScope()
    val nowMs = rememberCrewClock()
    val pins = rememberCrewPins(runtime, group, nowMs)
    val shares by runtime.crewSharing.collectAsState()
    val shareHealth by runtime.crewShareHealth.collectAsState()
    val inRange by produceState(emptySet<String>(), group) {
        while (true) {
            value = runtime.memberRoutes(group.peerID).filterValues { it == MemberRoute.MESH }.keys
            delay(ROUTE_POLL_MS)
        }
    }
    val alerts = CrewRadarStore.urgent(pins, myFingerprint)
    val others = pins.count { it.location != null && it.fingerprint != myFingerprint }
    val palette = LocalPaperPalette.current
    val (radarLine, radarTint) = shares[group.peerID].let { share ->
        when {
            alerts.isNotEmpty() -> alertLabel(alerts) to palette.accentRed
            share != null -> shareLabel(share, shareHealth, nowMs).let { (text, isProblem) ->
                text to if (isProblem) palette.accentRed else palette.accentGreen
            }
            others > 0 -> "$others sharing" to palette.accentGreen
            else -> "No one is sharing" to palette.inkFaint
        }
    }
    GroupInfoContent(
        group = group,
        myFingerprint = myFingerprint,
        inRange = inRange,
        radarLine = radarLine,
        radarTint = radarTint,
        onOpenRadar = onOpenRadar,
        onOpenWalkie = onOpenWalkie,
        // The screen closes by itself once the group is gone.
        onLeave = { scope.launch { runtime.leave(group.peerID) } }
    )
}

private const val ROUTE_POLL_MS = 3_000L

@Composable
internal fun GroupInfoContent(
    group: BitchatGroup,
    myFingerprint: String,
    /** Members the watch reaches right now, by fingerprint. */
    inRange: Set<String>,
    radarLine: String,
    radarTint: Color,
    onOpenRadar: () -> Unit,
    onOpenWalkie: () -> Unit,
    onLeave: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val listState = rememberScalingLazyListState()
    var confirmLeave by remember { mutableStateOf(false) }
    val members = remember(group, inRange, myFingerprint) {
        group.members.sortedWith(
            compareByDescending<GroupMember> { it.fingerprint in inRange }
                .thenByDescending { it.fingerprint != myFingerprint }
                .thenBy { it.nickname.lowercase() }
        )
    }

    ScreenScaffold(scrollState = listState) { scaffoldPadding ->
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = scaffoldPadding
        ) {
            item {
                ListHeader {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = group.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${inRange.size} of ${group.members.size - 1} in range",
                            style = ChatVisualTokens.TimestampStyle,
                            color = palette.inkFaint,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = onOpenRadar,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(PaperIcons.Radar, null, Modifier.size(20.dp), tint = palette.accentGreen)
                    },
                    secondaryLabel = {
                        WearSwap(radarLine to radarTint, alignment = Alignment.TopStart) { (text, tint) ->
                            Text(
                                text = text,
                                style = ChatVisualTokens.SystemActionStyle,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                ) { Text("Crew radar", maxLines = 1) }
            }
            item {
                FilledTonalButton(
                    onClick = onOpenWalkie,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_spec_walkie_talkie),
                            contentDescription = null,
                            tint = palette.ink,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                ) { Text("Walkie-talkie", maxLines = 1) }
            }
            items(members, key = { it.fingerprint }) { member ->
                MemberRow(
                    member = member,
                    isSelf = member.fingerprint == myFingerprint,
                    isInRange = member.fingerprint in inRange
                )
            }
            item {
                FilledTonalButton(
                    onClick = { confirmLeave = true },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    icon = {
                        Icon(PaperIcons.LogOut, null, Modifier.size(20.dp), tint = palette.accentRed)
                    }
                ) { Text("Leave group", maxLines = 1) }
            }
        }
    }

    AlertDialog(
        visible = confirmLeave,
        onDismissRequest = { confirmLeave = false },
        icon = { Icon(PaperIcons.LogOut, null, Modifier.size(28.dp), tint = palette.accentRed) },
        title = { Text("Leave group?") },
        text = { Text("Its messages are deleted here. An admin has to add you again.") },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmLeave = false
                    onLeave()
                },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            )
        },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmLeave = false }) }
    )
}

@Composable
private fun MemberRow(member: GroupMember, isSelf: Boolean, isInRange: Boolean) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 12.dp)
            .semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically
    ) {
        WearPersonAvatar(
            name = member.nickname,
            color = if (isSelf) palette.accentOrange
            else colorForPeer(PeerIdentity.fingerprint(member.fingerprint), palette),
            size = 28.dp
        )
        Text(
            text = if (isSelf) "You" else member.nickname,
            style = ChatVisualTokens.RowTitleStyle,
            color = if (isSelf || isInRange) palette.ink else palette.inkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 9.dp).weight(1f)
        )
        WearReveal(isInRange) {
            Box(
                Modifier.padding(start = 6.dp).size(7.dp).background(palette.accentGreen, CircleShape)
                    .semantics { contentDescription = "in range" }
            )
        }
    }
}
