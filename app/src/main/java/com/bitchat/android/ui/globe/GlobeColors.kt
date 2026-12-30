package com.bitchat.android.ui.globe

import androidx.compose.ui.graphics.Color

/**
 * Color palette for the globe, derived from the app theme by the caller.
 *
 * [shade] and [shadeStrength] set the sphere's limb darkening and night side: a full black shade
 * reads as depth on charcoal, but on warm paper the same shading turns muddy, so the day variant
 * uses a faint ink shade instead. [atmosphereStrength] scales the halo around the sphere the
 * same way.
 */
data class GlobeColors(
    val accent: Color,
    val land: Color,
    val coastline: Color,
    val border: Color,
    val oceanCenter: Color,
    val oceanEdge: Color,
    val atmosphere: Color,
    val graticule: Color,
    val grid: Color,
    val label: Color,
    val labelHalo: Color,
    val star: Color,
    val shade: Color = Color.Black,
    val shadeStrength: Float = 1f,
    val atmosphereStrength: Float = 1f
)
