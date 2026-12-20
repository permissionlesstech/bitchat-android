package com.bitchat.android.ui.placefeed

import android.app.Activity
import android.content.Intent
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
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.ui.GeohashPickerActivity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Where to read: the active location channel, nearby cells (only when location is on and
 * authorized), bookmarks, or any geohash typed by hand. Nothing here touches location unless the
 * user taps "Use my location".
 *
 * Rows use the location sheet's Soft Paper geometry: a glyph tile (solid ink once selected), a
 * sans title over the geohash as a mono value, grouped in white cards under mono labels.
 */
@Composable
internal fun PlaceFeedPlacePicker(
    current: PlaceFeedTarget?,
    activeChannel: PlaceFeedTarget?,
    locationAvailable: Boolean,
    isLocating: Boolean,
    nearby: List<GeohashChannel>,
    locationNames: Map<GeohashChannelLevel, String>,
    bookmarks: List<String>,
    bookmarkNames: Map<String, String>,
    locationBlocker: PlaceFeedLocationBlocker,
    onEnableLocation: () -> Unit,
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
    val context = LocalContext.current
    val mapPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val picked = result.data?.getStringExtra(GeohashPickerActivity.EXTRA_RESULT_GEOHASH)
            if (!picked.isNullOrBlank()) openGeohash(picked)
        }
    }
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
        mapPickerLauncher.launch(
            Intent(context, GeohashPickerActivity::class.java)
                .putExtra(GeohashPickerActivity.EXTRA_INITIAL_GEOHASH, initial)
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!embedded) {
            BitchatSheetTopBar(
                onClose = onClose,
                navigationIcon = onBack?.let { back -> { BackIcon(back) } },
                title = { SubViewTitle(stringResource(R.string.place_feed_picker_title)) }
            )
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            if (activeChannel != null) {
                item(key = "active") {
                    PlaceFeedSection(
                        label = stringResource(R.string.place_feed_picker_active),
                        modifier = Modifier.selectableGroup()
                    ) {
                        PlaceRow(
                            title = activeChannel.locationName ?: stringResource(R.string.place_feed_picker_active_channel),
                            subtitle = "#${activeChannel.geohash}",
                            iconRes = R.drawable.ic_spec_globe,
                            selected = current?.geohash == activeChannel.geohash,
                            onClick = { onPick(activeChannel) }
                        )
                    }
                }
            }

            item(key = "nearby") {
                PlaceFeedSection(
                    label = stringResource(R.string.place_feed_picker_nearby),
                    modifier = Modifier.selectableGroup()
                ) {
                    when {
                        !locationAvailable -> EnableLocationRow(
                            title = stringResource(R.string.place_feed_enable_location),
                            subtitle = stringResource(
                                when (locationBlocker) {
                                    PlaceFeedLocationBlocker.NONE -> R.string.place_feed_enable_location_desc
                                    PlaceFeedLocationBlocker.PERMISSION_BLOCKED -> R.string.open_settings
                                    PlaceFeedLocationBlocker.SYSTEM_LOCATION_OFF -> R.string.open_location_settings
                                }
                            ),
                            onClick = onEnableLocation
                        )
                        nearby.isEmpty() -> LoadingRow(
                            text = stringResource(R.string.place_feed_picker_locating),
                            spinning = isLocating
                        )
                        else -> nearby.forEachIndexed { index, channel ->
                            if (index > 0) PlaceFeedRowDivider()
                            val name = locationNames[channel.level]
                            PlaceRow(
                                title = name ?: levelLabel(channel.level),
                                subtitle = "#${channel.geohash}",
                                caption = if (name != null) levelLabel(channel.level) else null,
                                iconRes = R.drawable.ic_spec_on_location_person,
                                selected = current?.geohash == channel.geohash,
                                onClick = {
                                    onPick(
                                        PlaceFeedTarget(
                                            geohash = channel.geohash,
                                            locationName = name,
                                            isLiveDerived = true,
                                            isTeleported = false
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }

            if (bookmarks.isNotEmpty()) {
                item(key = "bookmarks") {
                    PlaceFeedSection(
                        label = stringResource(R.string.place_feed_picker_bookmarks),
                        modifier = Modifier.selectableGroup()
                    ) {
                        bookmarks.forEachIndexed { index, geohash ->
                            if (index > 0) PlaceFeedRowDivider()
                            val name = bookmarkNames[geohash]
                            PlaceRow(
                                title = name ?: "#$geohash",
                                subtitle = if (name != null) "#$geohash" else null,
                                iconRes = R.drawable.ic_spec_bookmark_filled,
                                selected = current?.geohash == geohash,
                                onClick = {
                                    onPick(
                                        PlaceFeedTarget(
                                            geohash = geohash,
                                            locationName = name,
                                            isLiveDerived = false,
                                            isTeleported = true
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }

            item(key = "custom") {
                PlaceFeedSection(stringResource(R.string.place_feed_picker_custom)) {
                    GeohashRow(
                        value = custom,
                        onValueChange = {
                            custom = it.filter { ch -> !ch.isWhitespace() && ch != '#' }.take(12)
                            customError = false
                        },
                        onSubmit = ::submitCustom,
                        onOpenMap = ::openMap
                    )
                }
                AnimatedVisibility(
                    visible = customError,
                    enter = expandVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) +
                        fadeIn(tween(BitchatMotion.STANDARD_MS)),
                    exit = shrinkVertically(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)) +
                        fadeOut(tween(BitchatMotion.QUICK_MS))
                ) {
                    Text(
                        text = stringResource(R.string.place_feed_picker_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalBitchatPalette.current.accentRed,
                        modifier = Modifier.padding(start = PaperSpacing.Screen + 6.dp, end = PaperSpacing.Screen, top = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun levelLabel(level: GeohashChannelLevel): String = when (level) {
    GeohashChannelLevel.BUILDING -> stringResource(R.string.location_level_building)
    GeohashChannelLevel.BLOCK -> stringResource(R.string.location_level_block)
    GeohashChannelLevel.NEIGHBORHOOD -> stringResource(R.string.location_level_neighborhood)
    GeohashChannelLevel.CITY -> stringResource(R.string.location_level_city)
    GeohashChannelLevel.PROVINCE -> stringResource(R.string.location_level_province)
    GeohashChannelLevel.REGION -> stringResource(R.string.location_level_region)
}

/**
 * A place to read: glyph tile, sans title, and the geohash as a mono value. The selected place's
 * tile turns solid ink, the same mark the location sheet uses for the active channel.
 */
@Composable
private fun PlaceRow(
    title: String,
    subtitle: String?,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
    caption: String? = null
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PlaceFeedRowIcon(
            iconRes = iconRes,
            tint = if (selected) palette.onInk else palette.ink,
            container = if (selected) palette.ink else palette.sunken
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else null,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null || caption != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = PaperType.monoValue,
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (caption != null) MonoLabel(text = caption)
                }
            }
        }
    }
}

/** "Use my location": an action row, so it ends in a chevron rather than a selection mark. */
@Composable
private fun EnableLocationRow(title: String, subtitle: String, onClick: () -> Unit) {
    val palette = LocalBitchatPalette.current
    PaperRow(
        title = title,
        subtitle = subtitle,
        leading = { PlaceFeedRowIcon(R.drawable.ic_spec_on_location_person) },
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(20.dp)
            )
        },
        onClick = onClick
    )
}

/** The location sheet's "finding nearby channels" row. */
@Composable
private fun LoadingRow(text: String, spinning: Boolean) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(PlaceFeedRowIconSize),
            contentAlignment = Alignment.Center
        ) {
            if (spinning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = palette.inkMuted,
                    trackColor = Color.Transparent
                )
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted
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
    val palette = LocalBitchatPalette.current
    val isValid = PlaceFeedValidation.isValidGeohash(value.trim().lowercase())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = PaperSpacing.Card, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperRowIcon(icon = Icons.Filled.PinDrop)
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
            cursorBrush = SolidColor(palette.ink),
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
                icon = Icons.Filled.Map,
                contentDescription = stringResource(R.string.cd_open_map),
                onClick = onOpenMap,
                elevated = false,
                container = palette.sunken
            )
        }
        PaperButton(
            text = stringResource(R.string.place_feed_picker_open),
            onClick = onSubmit,
            enabled = value.isNotBlank(),
            style = if (isValid) PaperButtonStyle.Primary else PaperButtonStyle.Tonal,
            compact = true
        )
    }
}
