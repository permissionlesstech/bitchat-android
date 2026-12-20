package com.bitchat.android.ui.placefeed

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.NostrProofOfWork
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedSort
import com.bitchat.android.nostr.placefeed.PostingIdentityMode
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Difficulty steps offered in the picker; each step is ~16x the work of the previous one. Mining
 * gives up after a fixed number of attempts, so nothing above 20 bits is offered here.
 */
private val PowDifficultySteps = listOf(8, 12, 16, 20)

/**
 * The step to highlight for a stored difficulty. The preference is shared with the About sheet's
 * 0-32 slider, so it can hold a value that is not one of [PowDifficultySteps] (or the 24 this
 * picker used to offer); show the nearest step instead of leaving the bar with no selection.
 */
internal fun nearestPowDifficultyStep(difficulty: Int): Int =
    PowDifficultySteps.minBy { kotlin.math.abs(it - difficulty) }

/**
 * Every Place Feed preference, in one place, reachable only from inside the Place Feed sheet.
 *
 * Polished grouped settings: muted section titles over rounded cards, rows led by coloured
 * icon tiles, switches and checks on the trailing edge, and segmented controls for one-of-N
 * settings.
 */
@Composable
internal fun PlaceFeedSettingsView(
    blockedPubkeys: List<String>,
    onUnblock: (String) -> Unit,
    onIncludeNeighborsChanged: () -> Unit,
    onDefaultSortChanged: (PlaceFeedSort) -> Unit,
    onDefaultFilterChanged: (PlaceFeedFilter) -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    val identityMode by PlaceFeedPreferences.postingIdentityMode.collectAsStateWithLifecycle()
    val defaultExpiry by PlaceFeedPreferences.defaultExpiry.collectAsStateWithLifecycle()
    val includeNeighbors by PlaceFeedPreferences.includeNeighborCells.collectAsStateWithLifecycle()
    val defaultSort by PlaceFeedPreferences.defaultSort.collectAsStateWithLifecycle()
    val defaultFilter by PlaceFeedPreferences.defaultFilter.collectAsStateWithLifecycle()
    val autoLoadMedia by PlaceFeedPreferences.autoLoadMedia.collectAsStateWithLifecycle()
    val powEnabled by PoWPreferenceManager.powEnabled.collectAsStateWithLifecycle()
    val powDifficulty by PoWPreferenceManager.powDifficulty.collectAsStateWithLifecycle()
    val torStatus by remember { ArtiTorManager.getInstance() }.statusFlow.collectAsStateWithLifecycle()
    val torMode = remember(torStatus.mode) { TorPreferenceManager.get(context) }

    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_settings_title)) }
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            item(key = "identity") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_identity), topGap = 8.dp) {
                    CheckRow(
                        title = stringResource(R.string.place_feed_identity_persona),
                        subtitle = stringResource(R.string.place_feed_identity_persona_desc),
                        iconRes = R.drawable.ic_spec_shuffle,
                        tileColor = palette.accentPurple,
                        selected = identityMode == PostingIdentityMode.PLACE_PERSONA,
                        onClick = { PlaceFeedPreferences.setPostingIdentityMode(PostingIdentityMode.PLACE_PERSONA) }
                    )
                    GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                    CheckRow(
                        title = stringResource(R.string.place_feed_identity_public),
                        subtitle = stringResource(R.string.place_feed_identity_public_desc),
                        iconRes = R.drawable.ic_spec_person,
                        tileColor = palette.link,
                        selected = identityMode == PostingIdentityMode.PUBLIC_IDENTITY,
                        onClick = { PlaceFeedPreferences.setPostingIdentityMode(PostingIdentityMode.PUBLIC_IDENTITY) }
                    )
                }
            }

            item(key = "posting") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_posting)) {
                    ChoiceBlock(title = stringResource(R.string.place_feed_settings_expiry)) {
                        PlaceFeedChoiceBar(
                            options = PlaceFeedExpiryOrder,
                            selected = defaultExpiry,
                            label = { it.label() },
                            onSelect = { PlaceFeedPreferences.setDefaultExpiry(it) }
                        )
                    }
                    GroupedDivider()
                    ToggleRow(
                        title = stringResource(R.string.place_feed_settings_pow_toggle),
                        subtitle = stringResource(R.string.place_feed_settings_pow_desc),
                        iconRes = R.drawable.ic_spec_command,
                        tileColor = palette.accentOrange,
                        checked = powEnabled,
                        onCheckedChange = { PoWPreferenceManager.setPowEnabled(it) }
                    )
                    AnimatedVisibility(
                        visible = powEnabled,
                        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
                            fadeIn(tween(BitchatMotion.STANDARD_MS)),
                        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
                            fadeOut(tween(BitchatMotion.QUICK_MS))
                    ) {
                        ChoiceBlock(
                            title = stringResource(R.string.about_difficulty),
                            value = stringResource(
                                R.string.place_feed_settings_pow_estimate,
                                NostrProofOfWork.estimateMiningTime(powDifficulty)
                            ),
                            topPadding = 0.dp
                        ) {
                            PlaceFeedChoiceBar(
                                options = PowDifficultySteps,
                                selected = nearestPowDifficultyStep(powDifficulty),
                                label = { it.toString() },
                                onSelect = { PoWPreferenceManager.setPowDifficulty(it) }
                            )
                        }
                    }
                }
            }

            item(key = "feed") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_scope)) {
                    ToggleRow(
                        title = stringResource(R.string.place_feed_settings_neighbors),
                        subtitle = stringResource(R.string.place_feed_settings_neighbors_desc),
                        iconRes = R.drawable.ic_spec_range,
                        tileColor = colorScheme.primary,
                        checked = includeNeighbors,
                        onCheckedChange = {
                            PlaceFeedPreferences.setIncludeNeighborCells(it)
                            onIncludeNeighborsChanged()
                        }
                    )
                    GroupedDivider()
                    ChoiceBlock(title = stringResource(R.string.place_feed_settings_default_sort)) {
                        PlaceFeedChoiceBar(
                            options = PlaceFeedSort.entries,
                            selected = defaultSort,
                            label = { it.label() },
                            onSelect = {
                                PlaceFeedPreferences.setDefaultSort(it)
                                onDefaultSortChanged(it)
                            }
                        )
                    }
                    GroupedDivider()
                    ChoiceBlock(title = stringResource(R.string.place_feed_settings_default_filter)) {
                        PlaceFeedChoiceBar(
                            options = PlaceFeedFilter.entries,
                            selected = defaultFilter,
                            label = { it.label() },
                            onSelect = {
                                PlaceFeedPreferences.setDefaultFilter(it)
                                onDefaultFilterChanged(it)
                            }
                        )
                    }
                }
            }

            item(key = "privacy") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_media)) {
                    ToggleRow(
                        title = stringResource(R.string.place_feed_settings_autoload),
                        subtitle = stringResource(R.string.place_feed_settings_autoload_desc),
                        iconRes = R.drawable.ic_spec_eye_off,
                        tileColor = palette.link,
                        checked = autoLoadMedia,
                        onCheckedChange = { PlaceFeedPreferences.setAutoLoadMedia(it) }
                    )
                    GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                    val (torLabel, torColor) = when {
                        torMode == TorMode.OFF || torStatus.mode == TorMode.OFF ->
                            stringResource(R.string.place_feed_tor_off) to colorScheme.error
                        torStatus.running && torStatus.bootstrapPercent >= 100 ->
                            stringResource(R.string.place_feed_tor_connected) to colorScheme.primary
                        torStatus.running ->
                            stringResource(R.string.place_feed_tor_connecting, torStatus.bootstrapPercent) to palette.accentOrange
                        else -> stringResource(R.string.place_feed_tor_starting) to palette.accentOrange
                    }
                    PlaceFeedRow(
                        title = stringResource(R.string.place_feed_settings_tor),
                        subtitle = AnnotatedString(stringResource(R.string.place_feed_settings_tor_desc)),
                        leading = { PlaceFeedIconTile(R.drawable.ic_spec_globe, palette.accentPurple) },
                        trailing = {
                            StatusPill(
                                text = torLabel,
                                color = torColor,
                                leading = {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(torColor)
                                    )
                                }
                            )
                        }
                    )
                }
            }

            item(key = "blocked") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_blocked)) {
                    if (blockedPubkeys.isEmpty()) {
                        PlaceFeedRow(
                            title = stringResource(R.string.place_feed_settings_blocked_empty),
                            titleColor = colorScheme.onSurfaceVariant
                        )
                    } else {
                        blockedPubkeys.forEachIndexed { index, pubkey ->
                            if (index > 0) GroupedDivider(startInset = 64.dp)
                            BlockedRow(pubkey = pubkey, onUnblock = { onUnblock(pubkey) })
                        }
                    }
                }
            }
        }
    }
}

/** One-of-two choice row: a check on the trailing edge marks the active option. */
@Composable
private fun CheckRow(
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    tileColor: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedCheck"
    )
    PlaceFeedRow(
        title = title,
        subtitle = AnnotatedString(subtitle),
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        leading = { PlaceFeedIconTile(iconRes, tileColor) },
        trailing = {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(22.dp)
                    .alpha(checkAlpha)
            )
        }
    )
}

/** Whole row toggles, not just the switch. */
@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    tileColor: Color,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    PlaceFeedRow(
        title = title,
        subtitle = AnnotatedString(subtitle),
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        leading = { PlaceFeedIconTile(iconRes, tileColor) },
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = colorScheme.primary,
                    checkedBorderColor = Color.Transparent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = colorScheme.surfaceContainerHighest,
                    uncheckedBorderColor = Color.Transparent
                )
            )
        }
    )
}

/** Title (and optional trailing value) over a full-width segmented control. */
@Composable
private fun ChoiceBlock(
    title: String,
    value: String? = null,
    topPadding: Dp = 14.dp,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (value != null) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        content()
    }
}

@Composable
private fun BlockedRow(pubkey: String, onUnblock: () -> Unit) {
    val npub = remember(pubkey) { npubFor(pubkey) }
    PlaceFeedRow(
        title = npub?.let(::shortNpub) ?: pubkey.take(16),
        titleMono = true,
        leading = { PlaceFeedAvatar(name = pubkey, color = authorColor(pubkey), size = 36.dp) },
        trailing = { TextAction(text = stringResource(R.string.place_feed_unblock), onClick = onUnblock) }
    )
}
