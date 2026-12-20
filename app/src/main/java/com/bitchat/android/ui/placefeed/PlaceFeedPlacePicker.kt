package com.bitchat.android.ui.placefeed

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedHorizontalMargin
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.ui.GeohashPickerActivity
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Where to read: the active location channel, nearby cells (only when location is on and
 * authorized), bookmarks, or any geohash typed by hand. Nothing here touches location unless the
 * user taps "Use my location".
 *
 * Polished grouped lists: rows led by coloured icon tiles, the place's name over its geohash
 * (in the mono data face), and a green check on the place that is open now.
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

    val palette = LocalBitchatPalette.current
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
                    PlaceFeedSection(stringResource(R.string.place_feed_picker_active), topGap = 8.dp) {
                        PlaceRow(
                            title = activeChannel.locationName ?: stringResource(R.string.place_feed_picker_active_channel),
                            subtitle = geohashSubtitle(activeChannel.geohash),
                            iconRes = R.drawable.ic_spec_globe,
                            tileColor = palette.link,
                            selected = current?.geohash == activeChannel.geohash,
                            onClick = { onPick(activeChannel) }
                        )
                    }
                }
            }

            item(key = "nearby") {
                PlaceFeedSection(
                    stringResource(R.string.place_feed_picker_nearby),
                    topGap = if (activeChannel != null) 24.dp else 8.dp
                ) {
                    when {
                        !locationAvailable -> PlaceRow(
                            title = stringResource(R.string.place_feed_enable_location),
                            subtitle = AnnotatedString(
                                stringResource(
                                    when (locationBlocker) {
                                        PlaceFeedLocationBlocker.NONE -> R.string.place_feed_enable_location_desc
                                        PlaceFeedLocationBlocker.PERMISSION_BLOCKED -> R.string.open_settings
                                        PlaceFeedLocationBlocker.SYSTEM_LOCATION_OFF -> R.string.open_location_settings
                                    }
                                )
                            ),
                            iconRes = R.drawable.ic_spec_on_location_person,
                            tileColor = MaterialTheme.colorScheme.primary,
                            selected = false,
                            titleColor = MaterialTheme.colorScheme.primary,
                            showChevron = true,
                            onClick = onEnableLocation
                        )
                        nearby.isEmpty() -> LoadingRow(
                            text = stringResource(R.string.place_feed_picker_locating),
                            spinning = isLocating
                        )
                        else -> nearby.forEachIndexed { index, channel ->
                            if (index > 0) GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                            val name = locationNames[channel.level]
                            PlaceRow(
                                title = name ?: levelLabel(channel.level),
                                subtitle = geohashSubtitle(
                                    geohash = channel.geohash,
                                    prefix = if (name != null) levelLabel(channel.level) else null
                                ),
                                iconRes = R.drawable.ic_spec_on_location_person,
                                tileColor = MaterialTheme.colorScheme.primary,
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
                    PlaceFeedSection(stringResource(R.string.place_feed_picker_bookmarks)) {
                        bookmarks.forEachIndexed { index, geohash ->
                            if (index > 0) GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                            val name = bookmarkNames[geohash]
                            PlaceRow(
                                title = name ?: "#$geohash",
                                titleMono = name == null,
                                subtitle = if (name != null) geohashSubtitle(geohash) else null,
                                iconRes = R.drawable.ic_spec_bookmark_filled,
                                tileColor = palette.accentOrange,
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
                        isError = customError,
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
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = GroupedHorizontalMargin + 4.dp, top = 8.dp)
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

@Composable
private fun PlaceRow(
    title: String,
    subtitle: AnnotatedString?,
    @DrawableRes iconRes: Int,
    tileColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    titleColor: Color = Color.Unspecified,
    titleMono: Boolean = false,
    showChevron: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    PlaceFeedRow(
        title = title,
        subtitle = subtitle,
        titleColor = titleColor,
        titleMono = titleMono,
        modifier = Modifier
            .clickable(onClick = onClick)
            .semantics { this.selected = selected },
        leading = { PlaceFeedIconTile(iconRes, tileColor) },
        trailing = when {
            selected -> {
                {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            showChevron -> {
                {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = LocalBitchatPalette.current.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            else -> null
        }
    )
}

/** "Finding nearby cells…" with a spinner in the tile slot. */
@Composable
private fun LoadingRow(text: String, spinning: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    PlaceFeedRow(
        title = text,
        titleColor = colorScheme.onSurfaceVariant,
        leading = {
            Box(modifier = Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                if (spinning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colorScheme.primary,
                        trackColor = Color.Transparent
                    )
                }
            }
        }
    )
}

/**
 * Teleport row: a filled mono field with a `#` prefix and the map button, then an Open pill
 * that arms itself (turns green) once the input is a valid geohash.
 */
@Composable
private fun GeohashRow(
    value: String,
    isError: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenMap: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val isValid = PlaceFeedValidation.isValidGeohash(value.trim().lowercase())
    val buttonLabel by animateColorAsState(
        targetValue = when {
            isValid -> colorScheme.onPrimary
            value.isNotBlank() -> colorScheme.onSurface
            else -> palette.textTertiary
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedOpenLabel"
    )
    val buttonContainer by animateColorAsState(
        targetValue = if (isValid) colorScheme.primary else colorScheme.surfaceContainerHighest,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedOpenContainer"
    )
    val fieldColor by animateColorAsState(
        targetValue = if (isError) colorScheme.error.copy(alpha = 0.12f) else palette.inputSurface,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedGeohashField"
    )
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.94f)
    val mono = MaterialTheme.typography.bodyLarge.copy(fontFamily = BitchatMonoFontFamily)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(fieldColor)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.hash_symbol),
                style = mono,
                color = palette.textTertiary
            )
            Spacer(Modifier.width(2.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = mono.copy(color = if (isError) colorScheme.error else colorScheme.onSurface),
                cursorBrush = SolidColor(colorScheme.primary),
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
                                style = mono,
                                color = palette.textTertiary
                            )
                        }
                        inner()
                    }
                }
            )
            CircleIconButton(
                icon = Icons.Filled.Map,
                contentDescription = stringResource(R.string.cd_open_map),
                onClick = onOpenMap,
                size = 32.dp,
                iconSize = 20.dp,
                containerColor = Color.Transparent,
                contentColor = colorScheme.onSurfaceVariant
            )
        }
        Surface(
            onClick = onSubmit,
            enabled = value.isNotBlank(),
            shape = CircleShape,
            color = buttonContainer,
            interactionSource = interaction,
            modifier = Modifier.scale(scale)
        ) {
            Text(
                text = stringResource(R.string.place_feed_picker_open),
                style = MaterialTheme.typography.labelLarge,
                color = buttonLabel,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp)
            )
        }
    }
}
