package com.bitchat.android.ui.placefeed

import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedFilter
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedSort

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
            item(key = "identity") { IdentitySection(identityMode = identityMode) }

            item(key = "posting") {
                PostingSection(
                    defaultExpiry = defaultExpiry,
                    powEnabled = powEnabled,
                    powDifficulty = powDifficulty
                )
            }

            item(key = "feed") {
                FeedScopeSection(
                    includeNeighbors = includeNeighbors,
                    defaultSort = defaultSort,
                    defaultFilter = defaultFilter,
                    onIncludeNeighborsChanged = onIncludeNeighborsChanged,
                    onDefaultSortChanged = onDefaultSortChanged,
                    onDefaultFilterChanged = onDefaultFilterChanged
                )
            }

            item(key = "privacy") {
                MediaPrivacySection(autoLoadMedia = autoLoadMedia, torStatus = torStatus, torMode = torMode)
            }

            item(key = "blocked") { BlockedSection(blockedPubkeys = blockedPubkeys, onUnblock = onUnblock) }
        }
    }
}
