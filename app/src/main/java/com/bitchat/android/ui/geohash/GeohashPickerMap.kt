package com.bitchat.android.ui.geohash

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.res.ResourcesCompat
import com.bitchat.android.R
import com.bitchat.android.nostr.geohash.GeohashChannelActivity
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.globe.GlobeColors
import com.bitchat.android.ui.globe.GlobeView
import com.bitchat.android.ui.globe.LandData
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The bundled geography of the globe, read from assets once. [land] is null until it is there. */
internal class PickerMapData(
    land: State<List<LandData.Ring>?>,
    borders: State<List<LandData.Ring>>,
    cities: State<List<LandData.City>>
) {
    val land by land
    val borders by borders
    val cities by cities
}

@Composable
internal fun rememberPickerMapData(): PickerMapData {
    val context = LocalContext.current
    val land = produceState<List<LandData.Ring>?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { LandData.load(context) }
    }
    val borders = produceState<List<LandData.Ring>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.IO) { LandData.loadBorders(context) }
    }
    val cities = produceState<List<LandData.City>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.IO) { LandData.loadCities(context) }
    }
    return remember { PickerMapData(land, borders, cities) }
}

/** The globe in the app's colors, with the picker's reactions to taps on it. */
@Composable
internal fun PickerMap(
    state: GeohashPickerState,
    map: PickerMapData,
    activity: List<GeohashChannelActivity>,
    activityColors: GlobeActivityColors,
    /** Where floating controls sit over the globe, in root coordinates. */
    obstacles: Collection<Rect>
) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current
    val globeColors = remember(palette) { pickerGlobeColors(palette) }
    val labelTypeface = remember { ResourcesCompat.getFont(context, R.font.geist_mono_medium) }
    val labelTypefaceBold = remember { ResourcesCompat.getFont(context, R.font.geist_mono_semibold) }
    AnimatedVisibility(
        visible = map.land != null,
        enter = fadeIn(tween(BitchatMotion.EMPHASIZED_MS))
    ) {
        GlobeView(
            obstacles = obstacles,
            state = state.globe,
            colors = globeColors,
            land = map.land.orEmpty(),
            borders = map.borders,
            cities = map.cities,
            labelTypeface = labelTypeface,
            labelTypefaceBold = labelTypefaceBold,
            modifier = Modifier.fillMaxSize(),
            activity = activity,
            activityColors = activityColors,
            onMarkerTap = state::onMarkerTap,
            onBackgroundTap = state::onBackgroundTap
        )
    }
}

/**
 * Soft Paper globe: a white (or lifted charcoal) sphere on the paper, land as a warm ink wash,
 * coastlines and the selection drawn in ink. Green and orange stay reserved for live activity
 * markers.
 */
private fun pickerGlobeColors(palette: PaperPalette): GlobeColors {
    // A warm grey wash, a clear step darker (lighter at night) than the ocean.
    val land = palette.inkMuted.copy(alpha = if (palette.isDark) 0.16f else 0.22f)
        .compositeOver(palette.card)
    return GlobeColors(
        accent = palette.ink,
        land = land,
        coastline = palette.ink.copy(alpha = if (palette.isDark) 0.38f else 0.34f),
        border = palette.inkFaint.copy(alpha = if (palette.isDark) 0.45f else 0.55f),
        oceanCenter = palette.card,
        oceanEdge = palette.paper,
        atmosphere = palette.ink,
        graticule = palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.07f),
        grid = palette.inkMuted.copy(alpha = 0.65f),
        label = palette.inkMuted,
        labelHalo = palette.card,
        star = palette.inkFaint.copy(alpha = if (palette.isDark) 1f else 0.45f),
        shade = if (palette.isDark) Color.Black else palette.shadow,
        shadeStrength = if (palette.isDark) 0.85f else 0.28f,
        atmosphereStrength = if (palette.isDark) 0.35f else 0.4f
    )
}

internal fun pickerActivityColors(palette: PaperPalette) = GlobeActivityColors(
    quiet = palette.inkMuted,
    active = palette.accentGreen,
    hot = palette.accentOrange,
    text = palette.onInk,
    quietText = palette.ink,
    selection = palette.ink
)
