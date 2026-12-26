package com.bitchat.android.ui.placefeed

import androidx.compose.ui.zIndex
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.ui.geohash.GeohashPickerActivity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Where to read: the active location channel, nearby cells (only when location is on and
 * authorized), bookmarks, or any geohash typed by hand. Nothing here touches location unless the
 * user taps "Use my location".
 *
 * Rows use the location sheet's Soft Paper geometry: a glyph (ink once selected), a
 * sans title over the geohash as a mono value, grouped in white cards under mono labels.
 */
@Composable
internal fun PlaceFeedPlacePicker(
    current: PlaceFeedTarget?,
    activeChannel: PlaceFeedTarget?,
    locationAvailable: Boolean,
    nearby: List<GeohashChannel>,
    locationNames: Map<GeohashChannelLevel, String>,
    bookmarks: List<String>,
    bookmarkNames: Map<String, String>,
    locationBlocker: PlaceFeedLocationBlocker,
    onEnableLocation: () -> Unit,
    onRetryLocation: () -> Unit,
    onPick: (PlaceFeedTarget) -> Unit,
    onBack: (() -> Unit)?,
    onClose: () -> Unit,
    embedded: Boolean = false
) {
    var custom by rememberSaveable { mutableStateOf("") }
    var customError by rememberSaveable { mutableStateOf(false) }

    fun openGeohash(value: String) {
        val normalized = value.trim().lowercase().replace("#", "")
        if (PlaceFeedValidation.isValidGeohash(normalized)) {
            customError = false
            onPick(PlaceFeedTarget(geohash = normalized, isLiveDerived = false, isTeleported = true))
        } else {
            custom = normalized.filter { !it.isWhitespace() }.take(12)
            customError = true
        }
    }

    fun submitCustom() = openGeohash(custom)

    // The location sheet's globe picker; a picked cell opens exactly as a typed one would.
    val launchMapPicker = rememberGeohashMapPicker(onPicked = ::openGeohash)
    fun openMap() {
        val typed = custom.trim().lowercase()
        // Start from what is typed, else the place already open, else the active channel. With
        // none of those the picker falls back to its own default, as from the location sheet.
        val initial = when {
            PlaceFeedValidation.isValidGeohash(typed) -> typed
            current != null -> current.geohash
            activeChannel != null -> activeChannel.geohash
            else -> ""
        }
        launchMapPicker(initial)
    }

    val listState = rememberLazyListState()
    Column(modifier = Modifier.fillMaxSize()) {
        if (!embedded) {
            BitchatSheetTopBar(
                backgroundAlpha = rememberTopBarAlpha(listState),
                modifier = Modifier.zIndex(1f),
                onClose = onClose,
                navigationIcon = onBack?.let { back -> { BackIcon(back) } },
                title = { SubViewTitle(stringResource(R.string.place_feed_picker_title)) }
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
        ) {
            // Every section is always an item and folds away inside it, gap included, so that all
            // of the page moves on one clock with the nearby places.
            item(key = "active") {
                PaperReveal(activeChannel) { activeChannel ->
                    ActiveChannelSection(channel = activeChannel, current = current, onPick = onPick)
                }
            }

            item(key = "nearby") {
                NearbySection(
                    current = current,
                    locationAvailable = locationAvailable,
                    nearby = nearby,
                    locationNames = locationNames,
                    locationBlocker = locationBlocker,
                    onEnableLocation = onEnableLocation,
                    onRetryLocation = onRetryLocation,
                    onPick = onPick
                )
            }

            item(key = "bookmarks") {
                PaperReveal(bookmarks.takeIf { it.isNotEmpty() }) { bookmarks ->
                    BookmarksSection(
                        current = current,
                        bookmarks = bookmarks,
                        bookmarkNames = bookmarkNames,
                        onPick = onPick
                    )
                }
            }

            item(key = "custom") {
                CustomGeohashSection(
                    value = custom,
                    isInvalid = customError,
                    onValueChange = {
                        custom = it.filter { ch -> !ch.isWhitespace() && ch != '#' }.take(12)
                        customError = false
                    },
                    onSubmit = ::submitCustom,
                    onOpenMap = ::openMap
                )
            }
        }
    }
}

/** Opens the globe picker at a geohash (or its own default for ""); [onPicked] gets the chosen cell. */
@Composable
private fun rememberGeohashMapPicker(onPicked: (String) -> Unit): (initialGeohash: String) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val picked = result.data?.getStringExtra(GeohashPickerActivity.EXTRA_RESULT_GEOHASH)
            if (!picked.isNullOrBlank()) onPicked(picked)
        }
    }
    return { initial ->
        launcher.launch(
            Intent(context, GeohashPickerActivity::class.java)
                .putExtra(GeohashPickerActivity.EXTRA_INITIAL_GEOHASH, initial)
        )
    }
}

/** Any geohash, typed by hand or found on the map, and a note when it is not one. */
@Composable
private fun CustomGeohashSection(
    value: String,
    isInvalid: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenMap: () -> Unit
) {
    PlaceFeedSection(stringResource(R.string.place_feed_picker_custom)) {
        GeohashRow(
            value = value,
            onValueChange = onValueChange,
            onSubmit = onSubmit,
            onOpenMap = onOpenMap
        )
    }
    AnimatedVisibility(
        visible = isInvalid,
        enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
            fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
            fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        Text(
            text = stringResource(R.string.place_feed_picker_invalid),
            style = MaterialTheme.typography.bodySmall,
            color = LocalPaperPalette.current.accentRed,
            modifier = Modifier.padding(start = PaperSpacing.Screen + 6.dp, end = PaperSpacing.Screen, top = 8.dp)
        )
    }
}

/**
 * The location sheet's teleport row: pin tile, `#`, an inline mono field, the map button, and an
 * Open pill that turns solid ink once the input is a valid geohash.
 */
@Composable
private fun GeohashRow(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenMap: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val isValid = PlaceFeedValidation.isValidGeohash(value.trim().lowercase())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = PaperSpacing.Card, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperRowIcon(icon = PaperIcons.MapPin)
        Spacer(Modifier.width(14.dp))
        Text(
            text = stringResource(R.string.hash_symbol),
            style = PaperType.monoValue,
            fontSize = 15.sp,
            color = palette.inkFaint
        )
        Spacer(Modifier.width(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = PaperType.monoValue.copy(fontSize = 15.sp, color = palette.ink),
            cursorBrush = SolidColor(palette.action),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Go
            ),
            keyboardActions = KeyboardActions(onGo = { onSubmit() }),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = stringResource(R.string.geohash_placeholder),
                            style = PaperType.monoValue,
                            fontSize = 15.sp,
                            color = palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    inner()
                }
            }
        )
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            PaperIconButton(
                icon = PaperIcons.Map,
                contentDescription = stringResource(R.string.cd_open_map),
                onClick = onOpenMap,
                flat = true,
                iconSize = 21.dp
            )
        }
        PaperButton(
            text = stringResource(R.string.action_open),
            onClick = onSubmit,
            enabled = value.isNotBlank(),
            style = if (isValid) PaperButtonStyle.Primary else PaperButtonStyle.Tonal,
            compact = true
        )
    }
}
