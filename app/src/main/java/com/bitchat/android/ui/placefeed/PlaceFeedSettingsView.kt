package com.bitchat.android.ui.placefeed

import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperSwitch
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
import com.bitchat.android.ui.lastShown
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.settings.torStatusDisplay
import com.bitchat.android.ui.theme.PaperType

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
 * Soft Paper settings: mono section labels over white cards, icon-tile rows with a sans title and
 * muted subtitle, ink switches, and sunken segmented tracks for one-of-N settings.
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
    val palette = LocalPaperPalette.current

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

    val listState = rememberLazyListState()
    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            backgroundAlpha = rememberTopBarAlpha(listState),
            modifier = Modifier.zIndex(1f),
            onClose = onClose,
            navigationIcon = { BackIcon(onBack) },
            title = { SubViewTitle(stringResource(R.string.place_feed_settings_title)) }
        )
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        ) {
            item(key = "identity") {
                PlaceFeedSection(
                    label = stringResource(R.string.place_feed_settings_identity),
                    modifier = Modifier.selectableGroup()
                ) {
                    CheckRow(
                        title = stringResource(R.string.place_feed_identity_persona),
                        subtitle = stringResource(R.string.place_feed_identity_persona_desc),
                        icon = PaperIcons.Shuffle,
                        selected = identityMode == PostingIdentityMode.PLACE_PERSONA,
                        onClick = { PlaceFeedPreferences.setPostingIdentityMode(PostingIdentityMode.PLACE_PERSONA) }
                    )
                    PlaceFeedRowDivider()
                    CheckRow(
                        title = stringResource(R.string.place_feed_identity_public),
                        subtitle = stringResource(R.string.place_feed_identity_public_desc),
                        icon = PaperIcons.User,
                        selected = identityMode == PostingIdentityMode.PUBLIC_IDENTITY,
                        onClick = { PlaceFeedPreferences.setPostingIdentityMode(PostingIdentityMode.PUBLIC_IDENTITY) }
                    )
                }
            }

            item(key = "posting") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_posting)) {
                    ChoiceBlock(title = stringResource(R.string.place_feed_settings_expiry)) {
                        PaperSegmented(
                            options = PlaceFeedExpiryOrder,
                            selected = defaultExpiry,
                            label = { it.label() },
                            onSelect = { PlaceFeedPreferences.setDefaultExpiry(it) }
                        )
                    }
                    PaperDivider()
                    ToggleRow(
                        title = stringResource(R.string.place_feed_settings_pow_toggle),
                        subtitle = stringResource(R.string.place_feed_settings_pow_desc),
                        icon = PaperIcons.Gauge,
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
                            value = NostrProofOfWork.estimateMiningTime(powDifficulty)
                                ?.let { stringResource(R.string.place_feed_settings_pow_estimate, it) }
                                ?: stringResource(R.string.place_feed_settings_pow_under_a_second),
                            topPadding = 2.dp
                        ) {
                            PaperSegmented(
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
                        icon = PaperIcons.Radio,
                        checked = includeNeighbors,
                        onCheckedChange = {
                            PlaceFeedPreferences.setIncludeNeighborCells(it)
                            onIncludeNeighborsChanged()
                        }
                    )
                    PaperDivider()
                    ChoiceBlock(title = stringResource(R.string.place_feed_settings_default_sort)) {
                        PaperSegmented(
                            options = PlaceFeedSort.entries,
                            selected = defaultSort,
                            label = { it.label() },
                            onSelect = {
                                PlaceFeedPreferences.setDefaultSort(it)
                                onDefaultSortChanged(it)
                            }
                        )
                    }
                    ChoiceBlock(
                        title = stringResource(R.string.place_feed_settings_default_filter),
                        topPadding = 2.dp
                    ) {
                        PaperSegmented(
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
                        icon = PaperIcons.Image,
                        checked = autoLoadMedia,
                        onCheckedChange = { PlaceFeedPreferences.setAutoLoadMedia(it) }
                    )
                    PlaceFeedRowDivider()
                    // The preference flips before the service reacts, so it decides "off".
                    val tor = torStatusDisplay(
                        if (torMode == TorMode.OFF) torStatus.copy(mode = TorMode.OFF) else torStatus
                    )
                    StatusRow(
                        title = stringResource(R.string.place_feed_settings_tor),
                        subtitle = stringResource(R.string.place_feed_settings_tor_desc),
                        icon = PaperIcons.ShieldCheck,
                        status = tor.label,
                        statusColor = tor.color
                    )
                }
            }

            item(key = "blocked") {
                PlaceFeedSection(stringResource(R.string.place_feed_settings_blocked)) {
                    val shownKeys = lastShown(blockedPubkeys.takeIf { it.isNotEmpty() }).orEmpty()
                    PaperSwap(blockedPubkeys.isEmpty()) { isEmpty ->
                        if (isEmpty) {
                            Text(
                                text = stringResource(R.string.place_feed_settings_blocked_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.inkMuted,
                                modifier = Modifier.padding(horizontal = PaperSpacing.Card, vertical = 18.dp)
                            )
                        } else {
                            PaperRevealRows(
                                items = shownKeys,
                                itemKey = { it },
                                dividerInset = PaperSpacing.Card + BlockedAvatarSize + 14.dp
                            ) { pubkey ->
                                BlockedRow(pubkey = pubkey, onUnblock = { onUnblock(pubkey) })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One-of-two choice row: an ink check on the right marks the active option. */
@Composable
private fun CheckRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedCheck"
    )
    PaperRow(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        leading = { PaperRowIcon(icon = icon) },
        trailing = {
            Icon(
                imageVector = PaperIcons.Check,
                contentDescription = null,
                tint = palette.ink,
                modifier = Modifier
                    .size(20.dp)
                    .alpha(checkAlpha)
            )
        },
        subtitleMaxLines = 3
    )
}

/** A settings toggle: the whole row toggles, the ink switch only shows the state. */
@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    PaperRow(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        leading = { PaperRowIcon(icon = icon) },
        trailing = { PaperSwitch(checked = checked, onCheckedChange = null) },
        subtitleMaxLines = 3
    )
}

/** A read-only status: a dot and a mono label in the state's colour. */
@Composable
private fun StatusRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    status: String,
    statusColor: Color
) {
    PaperRow(
        title = title,
        subtitle = subtitle,
        leading = { PaperRowIcon(icon = icon) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PaperDot(color = statusColor, size = 7.dp)
                MonoLabel(text = status, color = statusColor)
            }
        },
        subtitleMaxLines = 3
    )
}

/**
 * Title (and an optional right-aligned mono value) over a full-width segmented track, inset to
 * the card's padding.
 */
@Composable
private fun ChoiceBlock(
    title: String,
    value: String? = null,
    topPadding: Dp = 16.dp,
    content: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = topPadding, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Wraps as a whole: with large text the value moves under the title.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.ink,
                modifier = Modifier.padding(end = 12.dp)
            )
            if (value != null) {
                MonoLabel(text = value)
            }
        }
        content()
    }
}

private val BlockedAvatarSize = 36.dp

/** A blocked key: its identity disc, the short npub as a machine value, and an Unblock pill. */
@Composable
private fun BlockedRow(pubkey: String, onUnblock: () -> Unit) {
    val palette = LocalPaperPalette.current
    val npub = remember(pubkey) { npubFor(pubkey) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = PaperSpacing.Card, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PlaceFeedAvatar(name = pubkey, color = authorColor(pubkey), size = BlockedAvatarSize)
        Text(
            text = npub?.let(::shortNpub) ?: pubkey.take(16),
            style = PaperType.monoValue,
            color = palette.ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TextAction(text = stringResource(R.string.place_feed_unblock), onClick = onUnblock)
    }
}
