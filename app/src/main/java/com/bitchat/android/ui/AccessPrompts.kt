package com.bitchat.android.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.R
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.NearbyPermissions
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.placefeed.openLocationSourceSettings
import com.bitchat.android.ui.theme.BitchatFontFamily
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
    }

    val permissions = remember(context) { NearbyPermissions.toRequest(context) }
    val requester = rememberPermissionRequester(permissions) {
        val granted = NearbyPermissions.bluetoothGranted(context)
        viewModel.onAnswered(AccessPrompt.NEARBY, granted)
        // One tap turns nearby chat on, even when the radio is off as well.
        if (granted && viewModel.nearbyStatus() == NearbyStatus.BLUETOOTH_OFF) enableBluetooth()
    }

    return NearbySwitch(
        opensSettings = when (status) {
            NearbyStatus.NEEDS_PERMISSION -> requester.isBlocked
            NearbyStatus.LOCATION_OFF -> true
            else -> false
        }
    ) {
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
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = 400.dp)
            .fillMaxWidth(),
        shape = AboutCardShape,
        color = colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(colorScheme.primary.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_spec_range),
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
            }
            Text(
                text = stringResource(
                    when (status) {
                        NearbyStatus.BLUETOOTH_OFF -> R.string.nearby_bluetooth_off
                        NearbyStatus.LOCATION_OFF -> R.string.nearby_location_off
                        else -> R.string.nearby_card_title
                    }
                ),
                modifier = Modifier
                    .padding(top = 16.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            val body = stringResource(R.string.nearby_card_body)
            Text(
                text = if (NearbyPermissions.scanNeedsLocation) {
                    body + "\n\n" + stringResource(R.string.nearby_card_location_note)
                } else {
                    body
                },
                modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = BitchatFontFamily,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            TextButton(onClick = onNotNow, modifier = Modifier.fillMaxWidth()) {
                PromptButtonLabel(stringResource(R.string.not_now))
            }
            Button(onClick = nearbySwitch.turnOn, modifier = Modifier.fillMaxWidth()) {
                PromptButtonLabel(nearbySwitch.label(), bold = true)
            }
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
    val colorScheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(colorScheme.background.copy(alpha = 0.95f))) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_range),
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(
                    when (status) {
                        NearbyStatus.BLUETOOTH_OFF -> R.string.nearby_bluetooth_off
                        NearbyStatus.LOCATION_OFF -> R.string.nearby_location_off
                        else -> R.string.nearby_off
                    }
                ),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = BitchatFontFamily,
                color = colorScheme.onSurface
            )
            TextButton(onClick = nearbySwitch.turnOn) {
                PromptButtonLabel(nearbySwitch.label(), bold = true)
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)
    }
}

/** Offered above the composer once someone has been in range: stay connected with the app closed. */
@SuppressLint("BatteryLife")
@Composable
internal fun BackgroundActivityPrompt(viewModel: AccessPromptsViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.onAnswered(AccessPrompt.BACKGROUND_ACTIVITY, granted = !viewModel.isBatteryOptimized())
    }
    ComposerPrompt(
        visible = state.askBackgroundActivity,
        iconRes = R.drawable.ic_spec_range,
        text = stringResource(R.string.prompt_background_activity),
        onNotNow = { viewModel.onDeclined(AccessPrompt.BACKGROUND_ACTIVITY) },
        onTurnOn = {
            val direct = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", context.packageName, null)
            )
            runCatching { launcher.launch(direct) }.onFailure {
                runCatching { launcher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        },
        modifier = modifier
    )
}

/**
 * Offers notifications at [moment], while [relevant] says there is something to be told about.
 * It never appears while the user is [busy], but once on screen it stays put.
 */
@SuppressLint("InlinedApi")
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
    val permissions = remember { listOf(Manifest.permission.POST_NOTIFICATIONS) }
    val requester = rememberPermissionRequester(permissions) { granted ->
        viewModel.onAnswered(AccessPrompt.NOTIFICATIONS, granted)
    }
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val wanted = relevant && moment in state.notificationMoments
    var offered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wanted, busy) {
        if (!wanted) offered = false else if (!busy) offered = true
    }
    ComposerPrompt(
        visible = wanted && offered,
        iconRes = R.drawable.ic_spec_envelope,
        text = text,
        onNotNow = { viewModel.onDeclined(moment) },
        onTurnOn = requester::request,
        turnOnLabel = stringResource(if (requester.isBlocked) R.string.open_settings else R.string.turn_on),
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
    busy: Boolean
) = key(conversationKey) {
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
    NotificationPrompt(
        viewModel = viewModel,
        moment = AccessPrompt.MENTIONS,
        text = stringResource(R.string.prompt_notifications_mentions),
        relevant = interest == PublicChatInterest.ADDRESSED ||
            (interest == PublicChatInterest.ACTIVE && stayed),
        busy = busy
    )
}

private const val FOLLOWING_AFTER_MS = 60_000L

@Composable
private fun ComposerPrompt(
    visible: Boolean,
    @DrawableRes iconRes: Int,
    text: String,
    onNotNow: () -> Unit,
    onTurnOn: () -> Unit,
    modifier: Modifier = Modifier,
    turnOnLabel: String = stringResource(R.string.turn_on)
) {
    val colorScheme = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(
            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Bottom
        ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(
            tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Bottom
        )
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .fillMaxWidth(),
            shape = AboutCardShape,
            color = colorScheme.surface
        ) {
            Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 6.dp)) {
                Row(
                    modifier = Modifier.padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = BitchatFontFamily,
                        color = colorScheme.onSurface
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onNotNow) { PromptButtonLabel(stringResource(R.string.not_now)) }
                    TextButton(onClick = onTurnOn) { PromptButtonLabel(turnOnLabel, bold = true) }
                }
            }
        }
    }
}

@Composable
private fun NearbySwitch.label(): String =
    stringResource(if (opensSettings) R.string.open_settings else R.string.turn_on)

@Composable
private fun PromptButtonLabel(text: String, bold: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        fontFamily = BitchatFontFamily,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        textAlign = TextAlign.Center
    )
}
