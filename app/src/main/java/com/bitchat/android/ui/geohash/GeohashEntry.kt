package com.bitchat.android.ui.geohash

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.geohash.Geohash

/**
 * What the map picker's geohash field shows: the place under the crosshair, or what is being typed.
 * Everything that moves the map by other means ends the typing, so the field and the Teleport
 * button never name a place that the map has left.
 */
@Stable
internal class GeohashEntry {
    /** Null while the field follows the map. */
    var typed: String? by mutableStateOf(null)
        private set

    fun type(text: String) {
        typed = text
    }

    fun followMap() {
        typed = null
    }

    fun text(mapGeohash: String): String = typed ?: mapGeohash

    /** Where Teleport leads, or null while the text is no place. */
    fun target(mapGeohash: String): String? = text(mapGeohash).takeIf(Geohash::isValidLowercase)
}
