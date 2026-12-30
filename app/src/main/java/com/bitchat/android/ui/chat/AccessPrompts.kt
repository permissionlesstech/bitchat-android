package com.bitchat.android.ui.chat

import com.bitchat.android.ui.settings.AboutHorizontalPadding
import com.bitchat.android.ui.settings.PaperRowDividerInset
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperSwap
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.R
import androidx.compose.ui.graphics.vector.ImageVector
import com.bitchat.android.chat.PublicChatInterest
import com.bitchat.android.chat.publicChatInterest
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyPermissions
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.onboarding.NotificationPermission
import com.bitchat.android.onboarding.PermissionRequester
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.placefeed.openLocationSourceSettings
import com.bitchat.android.ui.placefeed.startSettings
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.delay

/** The one tap that brings nearby chat up, whatever is missing. */
internal class NearbySwitch(val opensSettings: Boolean, val turnOn: () -> Unit)

/**
 * Lives with the screen rather than with the card or banner: a denial swaps one for the other
 * while the system dialog's result is still on its way.
 */
@Composable
internal fun rememberNearbySwitch(viewModel: AccessPromptsViewModel, status: NearbyStatus): NearbySwitch {
    val context = LocalContext.current
    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onAnswered(AccessPrompt.NEARBY, granted = result.resultCode == Activity.RESULT_OK)
    }
    fun enableBluetooth() {
        runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            .onFailure { startSettings(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }

    val permissions = remember(context) { NearbyPermissions.toRequest(context) }
    // Wi-Fi Aware rides along when it is on, but nearby chat only needs Bluetooth.
    val requester = rememberPermissionRequester(permissions, required = remember { NearbyPermissions.bluetooth() }) {
        val granted = NearbyPermissions.bluetoothGranted(context)
        viewModel.onAnswered(AccessPrompt.NEARBY, granted)
        // One tap turns nearby chat on, even when the radio is off as well.
        if (granted && viewModel.nearbyStatus() == NearbyStatus.BLUETOOTH_OFF) enableBluetooth()
    }

    // Once nothing is missing, the button on its way out keeps its label.
    val opensSettings = remember { booleanArrayOf(false) }
    when (status) {
        NearbyStatus.NEEDS_PERMISSION -> opensSettings[0] = requester.isBlocked
        NearbyStatus.LOCATION_OFF -> opensSettings[0] = true
        NearbyStatus.BLUETOOTH_OFF -> opensSettings[0] = false
        NearbyStatus.READY -> Unit
    }
    return NearbySwitch(opensSettings = opensSettings[0]) {
        when (status) {
            NearbyStatus.NEEDS_PERMISSION -> requester.request()
            NearbyStatus.BLUETOOTH_OFF -> enableBluetooth()
            NearbyStatus.LOCATION_OFF -> openLocationSourceSettings(context)
            NearbyStatus.READY -> Unit
        }
    }
}

/** Sits where messages would be until there is a way for them to arrive. */
@Composable
internal fun NearbyCard(
    status: NearbyStatus,
    nearbySwitch: NearbySwitch,
    onNotNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperCard(
        modifier = modifier
            .padding(horizontal = PaperSpacing.Screen)
            .widthIn(max = 400.dp)
            .fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PaperSwap(status.icon()) { PaperHeroIcon(icon = it) }
            PaperSwap(status, alignment = Alignment.TopCenter) { shown ->
                Text(
                    text = stringResource(
                        when (shown) {
                            NearbyStatus.BLUETOOTH_OFF -> R.string.nearby_bluetooth_off
                            NearbyStatus.LOCATION_OFF -> R.string.nearby_location_off
                            else -> R.string.nearby_card_title
                        }
                    ),
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink,
                    textAlign = TextAlign.Center
                )
            }
            val body = stringResource(R.string.nearby_card_body)
            Text(
                text = if (NearbyPermissions.scanNeedsLocation) {
                    body + "\n\n" + stringResource(R.string.nearby_card_location_note)
                } else {
                    body
                },
                modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                textAlign = TextAlign.Center
            )
            PaperButton(
                text = stringResource(R.string.not_now),
                onClick = onNotNow,
                style = PaperButtonStyle.Text,
                modifier = Modifier.fillMaxWidth()
            )
            PaperButton(
                text = nearbySwitch.label(),
                onClick = nearbySwitch.turnOn,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** The quiet form of [NearbyCard]: a "no" was heard, and the way back stays in view. */
@Composable
internal fun NearbyBanner(
    status: NearbyStatus,
    nearbySwitch: NearbySwitch,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(modifier.fillMaxWidth().background(palette.paper.copy(alpha = 0.95f))) {
        NearbyRow(status, nearbySwitch)
        PaperDivider()
    }
}

@Composable
private fun NearbyRow(status: NearbyStatus, nearbySwitch: NearbySwitch) = AccessRow(
    icon = status.icon(),
    text = stringResource(
        when (status) {
            NearbyStatus.BLUETOOTH_OFF -> R.string.nearby_bluetooth_off
            NearbyStatus.LOCATION_OFF -> R.string.nearby_location_off
            else -> R.string.nearby_off
        }
    ),
    action = nearbySwitch.label(),
    onAction = nearbySwitch.turnOn
)

private fun NearbyStatus.icon(): ImageVector = when (this) {
    NearbyStatus.BLUETOOTH_OFF -> PaperIcons.BluetoothOff
    NearbyStatus.LOCATION_OFF -> PaperIcons.MapPinOff
    else -> PaperIcons.Bluetooth
}

/**
 * Something that is off, and the one tap that turns it on. The button moves below the text when
 * large type or a long translation would otherwise break a word.
 */
@Composable
internal fun AccessRow(icon: ImageVector, text: String, action: String, onAction: () -> Unit) {
    val palette = LocalPaperPalette.current
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 6.dp, bottom = 6.dp),
        content = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                PaperRowIcon(icon = icon, tint = palette.inkMuted)
                PaperSwap(text, Modifier.weight(1f), Alignment.CenterStart) { shown ->
                    Text(
                        text = shown,
                        modifier = Modifier.padding(vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.ink
                    )
                }
            }
            PaperButton(
                text = action,
                onClick = onAction,
                style = PaperButtonStyle.Tonal,
                compact = true,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    ) { (label, button), constraints ->
        val width = constraints.maxWidth
        val action = button.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val beside = label.minIntrinsicWidth(Constraints.Infinity) <= width - action.width
        val text = label.measure(Constraints.fixedWidth(if (beside) width - action.width else width))
        val height = if (beside) maxOf(text.height, action.height) else text.height + action.height
        layout(width, height) {
            text.placeRelative(0, if (beside) (height - text.height) / 2 else 0)
            action.placeRelative(width - action.width, if (beside) (height - action.height) / 2 else text.height)
        }
    }
}

/**
 * For screens that list or reach people nearby: says why there is no one, while that is why and the
 * card [isWanted].
 */
@Composable
internal fun NearbyOffCard(
    viewModel: AccessPromptsViewModel,
    modifier: Modifier = Modifier,
    isWanted: Boolean = true
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val nearbySwitch = rememberNearbySwitch(viewModel, state.nearby)
    RefreshOnResume(viewModel)
    // The caller's padding is inside, so that it folds away with the card.
    PaperReveal(state.nearby.takeIf { isWanted && it != NearbyStatus.READY }) { status ->
        PaperCard(modifier.fillMaxWidth()) {
            NearbyRow(status, nearbySwitch)
        }
    }
}

/** One row of [MissingAccessSection]. */
private sealed interface MissingAccess {
    data class Nearby(val status: NearbyStatus) : MissingAccess
    data object Notifications : MissingAccess
    data object BackgroundActivity : MissingAccess
}

/**
 * Everything bitchat still lacks, in settings. The prompts elsewhere stop asking after a while;
 * this is where a changed mind finds them.
 */
@Composable
internal fun MissingAccessSection(viewModel: AccessPromptsViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val nearbySwitch = rememberNearbySwitch(viewModel, state.nearby)
    val notifications = rememberPermissionRequester(NotificationPermission) { granted ->
        viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted)
    }
    val allowBackgroundActivity = rememberBackgroundActivityRequest(viewModel)
    RefreshOnResume(viewModel)

    val missing = buildList {
        if (state.nearby != NearbyStatus.READY) add(MissingAccess.Nearby(state.nearby))
        if (state.notificationsOff) add(MissingAccess.Notifications)
        if (state.backgroundRestricted) add(MissingAccess.BackgroundActivity)
    }
    // The last row leaves with its card and heading, rather than out of them.
    PaperReveal(missing.takeIf { it.isNotEmpty() }) { shown ->
        PaperGroup(
            modifier = modifier
                .padding(horizontal = AboutHorizontalPadding)
                .padding(top = PaperSpacing.Group),
            title = stringResource(R.string.permissions_title)
        ) {
            PaperRevealRows(shown, itemKey = { it.javaClass }, dividerInset = PaperRowDividerInset) { access ->
                when (access) {
                    is MissingAccess.Nearby -> NearbyRow(access.status, nearbySwitch)
                    MissingAccess.Notifications -> AccessRow(
                        icon = PaperIcons.BellOff,
                        text = stringResource(R.string.notifications_off),
                        action = notifications.label(),
                        onAction = notifications::request
                    )
                    MissingAccess.BackgroundActivity -> AccessRow(
                        icon = PaperIcons.Battery,
                        text = stringResource(R.string.background_restricted),
                        action = stringResource(R.string.turn_on),
                        onAction = allowBackgroundActivity
                    )
                }
            }
        }
    }
}

/** What the user changed in a dialog or in settings shows as soon as they are back. */
@Composable
private fun RefreshOnResume(viewModel: AccessPromptsViewModel) = LifecycleResumeEffect(viewModel) {
    viewModel.refresh()
    onPauseOrDispose { }
}

/** Offered above the composer once someone has been in range: stay connected with the app closed. */
@Composable
internal fun BackgroundActivityPrompt(viewModel: AccessPromptsViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ComposerPrompt(
        visible = state.askBackgroundActivity,
        icon = PaperIcons.Battery,
        text = stringResource(R.string.prompt_background_activity),
        onNotNow = { viewModel.onDeclined(AccessPrompt.BACKGROUND_ACTIVITY) },
        onTurnOn = rememberBackgroundActivityRequest(viewModel),
        modifier = modifier
    )
}

@SuppressLint("BatteryLife")
@Composable
private fun rememberBackgroundActivityRequest(viewModel: AccessPromptsViewModel): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onAnswered(AccessPrompt.BACKGROUND_ACTIVITY, granted = !viewModel.isBatteryOptimized())
    }
    return {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.fromParts("package", context.packageName, null)
        )
        runCatching { launcher.launch(direct) }.onFailure {
            runCatching { launcher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
}

/**
 * Offers notifications at [moment], while [relevant] says there is something to be told about.
 * It never appears while the user is [busy], but once on screen it stays put.
 */
@Composable
internal fun NotificationPrompt(
    viewModel: AccessPromptsViewModel,
    moment: AccessPrompt,
    text: String,
    relevant: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val requester = rememberPermissionRequester(NotificationPermission) { granted ->
        viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted)
    }
    RefreshOnResume(viewModel)
    val wanted = relevant && moment in state.notificationMoments
    var offered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wanted, busy) {
        if (!wanted) offered = false else if (!busy) offered = true
    }
    ComposerPrompt(
        visible = wanted && offered,
        icon = PaperIcons.Bell,
        text = text,
        onNotNow = { viewModel.onDeclined(moment) },
        onTurnOn = requester::request,
        turnOnLabel = requester.label(),
        modifier = modifier
    )
}

/** Offered in a public chat the user follows, where a mention is what they would miss. */
@Composable
internal fun MentionPrompt(
    viewModel: AccessPromptsViewModel,
    conversationKey: String,
    messages: List<BitchatMessage>,
    myPeerID: String,
    nickname: String,
    busy: Boolean,
    /** Password and #channels do not notify about mentions. */
    isOffered: Boolean = true
) {
    // The card itself stays, so that it leaves over time when another chat is opened.
    val isRelevant = key(conversationKey) { rememberFollows(viewModel, messages, myPeerID, nickname) }
    NotificationPrompt(
        viewModel = viewModel,
        moment = AccessPrompt.MENTIONS,
        text = stringResource(R.string.prompt_notifications_mentions),
        relevant = isOffered && isRelevant,
        busy = busy
    )
}

/** Whether the user takes part in a public chat, or has been reading it for a while. */
@Composable
private fun rememberFollows(
    viewModel: AccessPromptsViewModel,
    messages: List<BitchatMessage>,
    myPeerID: String,
    nickname: String
): Boolean {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val askable = AccessPrompt.MENTIONS in state.notificationMoments
    val interest = remember(askable, messages, myPeerID, nickname) {
        if (askable) publicChatInterest(messages, myPeerID, nickname) else PublicChatInterest.NONE
    }
    var stayed by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(FOLLOWING_AFTER_MS)
            stayed = true
        }
    }
    return interest == PublicChatInterest.ADDRESSED || (interest == PublicChatInterest.ACTIVE && stayed)
}

private const val FOLLOWING_AFTER_MS = 60_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComposerPrompt(
    visible: Boolean,
    icon: ImageVector,
    text: String,
    onNotNow: () -> Unit,
    onTurnOn: () -> Unit,
    modifier: Modifier = Modifier,
    turnOnLabel: String = stringResource(R.string.turn_on)
) {
    val palette = LocalPaperPalette.current
    // While typing, the message field needs the room, and the user is busy anyway.
    val typing = WindowInsets.isImeVisible
    AnimatedVisibility(
        visible = visible && !typing,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(
            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Bottom
        ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(
            tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Bottom
        )
    ) {
        // Inside the animation, so that any inset padding grows and shrinks with the card.
        PaperCard(
            modifier = modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxWidth()
        ) {
            Column(Modifier.padding(start = PaperSpacing.Card, top = 14.dp, end = 10.dp, bottom = 10.dp)) {
                Row(
                    modifier = Modifier.padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PaperRowIcon(icon = icon)
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.ink
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    PaperButton(
                        text = stringResource(R.string.not_now),
                        onClick = onNotNow,
                        style = PaperButtonStyle.Text,
                        compact = true
                    )
                    PaperButton(text = turnOnLabel, onClick = onTurnOn, compact = true)
                }
            }
        }
    }
}

@Composable
private fun NearbySwitch.label(): String =
    stringResource(if (opensSettings) R.string.open_settings else R.string.turn_on)

@Composable
private fun PermissionRequester.label(): String =
    stringResource(if (isBlocked) R.string.open_settings else R.string.turn_on)
