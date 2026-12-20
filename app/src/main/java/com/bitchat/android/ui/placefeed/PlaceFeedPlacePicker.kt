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
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PinDrop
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PlaceFeedValidation
import com.bitchat.android.ui.AboutHorizontalPadding
import com.bitchat.android.ui.GeohashPickerActivity
import com.bitchat.android.ui.SheetCardDivider
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.SheetRowLeadingGutter
import com.bitchat.android.ui.SheetRowLeadingSlot
import com.bitchat.android.ui.SheetRowSelectedDot
import com.bitchat.android.ui.SheetRowVertical
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Where to read: the active location channel, nearby cells (only when location is on and
 * authorized), bookmarks, or any geohash typed by hand. Nothing here touches location unless the
 * user taps "Use my location".
 *
 * Rows use the location sheet's geometry exactly: 22.dp leading slot (a 12.dp dot when
 * selected), title over a one-line subtitle, grouped in 16.dp cards under uppercase labels.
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
                    PlaceFeedSection(stringResource(R.string.place_feed_picker_active)) {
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
                PlaceFeedSection(stringResource(R.string.place_feed_picker_nearby)) {
                    when {
                        !locationAvailable -> PlaceRow(
                            title = stringResource(R.string.place_feed_enable_location),
                            subtitle = stringResource(
                                when (locationBlocker) {
                                    PlaceFeedLocationBlocker.NONE -> R.string.place_feed_enable_location_desc
                                    PlaceFeedLocationBlocker.PERMISSION_BLOCKED -> R.string.open_settings
                                    PlaceFeedLocationBlocker.SYSTEM_LOCATION_OFF -> R.string.open_location_settings
                                }
                            ),
                            iconRes = R.drawable.ic_spec_on_location_person,
                            selected = false,
                            titleColor = MaterialTheme.colorScheme.primary,
                            onClick = onEnableLocation
                        )
                        nearby.isEmpty() -> LoadingRow(
                            text = stringResource(R.string.place_feed_picker_locating),
                            spinning = isLocating
                        )
                        else -> nearby.forEachIndexed { index, channel ->
                            if (index > 0) SheetCardDivider()
                            val name = locationNames[channel.level]
                            PlaceRow(
                                title = name ?: levelLabel(channel.level),
                                subtitle = if (name != null) {
                                    "${levelLabel(channel.level)} · #${channel.geohash}"
                                } else {
                                    "#${channel.geohash}"
                                },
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
                    PlaceFeedSection(stringResource(R.string.place_feed_picker_bookmarks)) {
                        bookmarks.forEachIndexed { index, geohash ->
                            if (index > 0) SheetCardDivider()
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
                        fontFamily = BitchatFontFamily,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = AboutHorizontalPadding + SheetRowHorizontal, top = 8.dp)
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
    subtitle: String?,
    @DrawableRes iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
    titleColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(SheetRowLeadingSlot), contentAlignment = Alignment.Center) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(SheetRowSelectedDot)
                        .background(colorScheme.primary, CircleShape)
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(SheetRowLeadingSlot)
                )
            }
        }
        Spacer(Modifier.width(SheetRowLeadingGutter))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** The location sheet's "finding nearby channels" row. */
@Composable
private fun LoadingRow(text: String, spinning: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
        horizontalArrangement = Arrangement.spacedBy(SheetRowLeadingGutter),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(SheetRowLeadingSlot), contentAlignment = Alignment.Center) {
            if (spinning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = text,
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
            color = colorScheme.onSurfaceVariant
        )
    }
}

/**
 * The location sheet's teleport row: pin, `#`, an inline field, the map button, and a tonal
 * button that arms itself once the input is a valid geohash.
 */
@Composable
private fun GeohashRow(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenMap: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val isValid = PlaceFeedValidation.isValidGeohash(value.trim().lowercase())
    val buttonLabel by animateColorAsState(
        targetValue = if (isValid) colorScheme.primary else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedOpenLabel"
    )
    val buttonContainer by animateColorAsState(
        targetValue = if (isValid) colorScheme.primary.copy(alpha = 0.16f) else colorScheme.surfaceVariant,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeFeedOpenContainer"
    )
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.92f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = SheetRowHorizontal, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(SheetRowLeadingSlot), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.PinDrop,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(SheetRowLeadingSlot)
            )
        }
        Spacer(Modifier.width(SheetRowLeadingGutter))
        Text(
            text = stringResource(R.string.hash_symbol),
            fontFamily = BitchatFontFamily,
            fontSize = 14.sp,
            color = palette.textTertiary
        )
        Spacer(Modifier.width(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(fontFamily = BitchatFontFamily, fontSize = 14.sp, color = colorScheme.primary),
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
                            fontFamily = BitchatFontFamily,
                            fontSize = 14.sp,
                            color = palette.textTertiary
                        )
                    }
                    inner()
                }
            }
        )
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .pressScaleClickable(onClick = onOpenMap),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Map,
                contentDescription = stringResource(R.string.cd_open_map),
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
        Surface(
            onClick = onSubmit,
            enabled = value.isNotBlank(),
            shape = RoundedCornerShape(8.dp),
            color = buttonContainer,
            interactionSource = interaction,
            modifier = Modifier.scale(scale)
        ) {
            Text(
                text = stringResource(R.string.place_feed_picker_open).uppercase(),
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                color = buttonLabel,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}
