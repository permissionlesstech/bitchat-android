package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * The globe's gradients depend only on where the globe sits and how large it is, so they are
 * rebuilt when it zooms, not on every frame of a drag.
 */
internal class GlobeShading {
    private var cx = Float.NaN
    private var cy = Float.NaN
    private var r = Float.NaN
    private var colors: GlobeColors? = null

    lateinit var atmosphere: Brush
        private set
    lateinit var ocean: Brush
        private set
    lateinit var limb: Brush
        private set
    lateinit var night: Brush
        private set

    fun update(cx: Float, cy: Float, r: Float, colors: GlobeColors) {
        if (cx == this.cx && cy == this.cy && r == this.r && colors == this.colors) return
        this.cx = cx
        this.cy = cy
        this.r = r
        this.colors = colors
        val glow = colors.atmosphereStrength
        atmosphere = Brush.radialGradient(
            0f to colors.atmosphere.copy(alpha = 0.30f * glow),
            0.75f to colors.atmosphere.copy(alpha = 0.12f * glow),
            1f to Color.Transparent,
            center = Offset(cx, cy),
            radius = r * ATMOSPHERE_SCALE
        )
        ocean = Brush.radialGradient(
            0f to colors.oceanCenter,
            0.7f to colors.oceanCenter,
            1f to colors.oceanEdge,
            center = Offset(cx - r * 0.32f, cy - r * 0.38f),
            radius = r * 1.5f
        )
        val shade = colors.shade
        val strength = colors.shadeStrength
        limb = Brush.radialGradient(
            0f to Color.Transparent,
            0.62f to Color.Transparent,
            0.88f to shade.copy(alpha = 0.34f * strength),
            1f to shade.copy(alpha = 0.72f * strength),
            center = Offset(cx - r * 0.25f, cy - r * 0.3f),
            radius = r * 1.35f
        )
        night = Brush.linearGradient(
            0f to Color.Transparent,
            0.55f to Color.Transparent,
            1f to shade.copy(alpha = 0.42f * strength),
            start = Offset(cx - r * 0.7f, cy - r * 0.7f),
            end = Offset(cx + r * 0.75f, cy + r * 0.8f)
        )
    }
}

internal const val ATMOSPHERE_SCALE = 1.22f
