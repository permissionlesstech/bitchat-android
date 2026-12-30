package com.bitchat.android.geohash

import android.location.Address
import android.location.Location
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Looks up what the place around the phone is called at each channel level. */
internal class LocationNames(
    private val scope: CoroutineScope,
    private val geocoderProvider: GeocoderProvider,
    private val canUseLiveLocation: (token: Long) -> Boolean,
    private val hasSystemAccess: () -> Boolean
) {
    private var geocodingJob: Job? = null
    private val _locationNames = MutableStateFlow<Map<GeohashChannelLevel, String>>(emptyMap())
    val current: StateFlow<Map<GeohashChannelLevel, String>> = _locationNames

    fun lookUp(location: Location, token: Long) {
        if (!canUseLiveLocation(token)) return
        geocodingJob?.cancel()

        geocodingJob = scope.launch(Dispatchers.IO) {
            try {
                if (!canUseLiveLocation(token)) return@launch
                val addresses = geocoderProvider.getFromLocation(
                    location.latitude,
                    location.longitude,
                    1,
                    liveLocationToken = token
                )

                if (!isActive || !canUseLiveLocation(token)) return@launch

                if (addresses.isNotEmpty()) {
                    val address = addresses[0]
                    val names = namesByLevel(address)
                    LiveLocationPrivacyGate.runIfAllowed(token) {
                        if (hasSystemAccess()) {
                            _locationNames.value = names
                        }
                    }
                } else {
                    Log.w(TAG, "No reverse geocoding results")
                }
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    Log.e(TAG, "Reverse geocoding failed")
                }
            }
        }
    }

    fun cancel() {
        geocodingJob?.cancel()
        geocodingJob = null
    }

    fun clear() {
        _locationNames.value = emptyMap()
    }

    private fun namesByLevel(address: Address): Map<GeohashChannelLevel, String> {
        val dict = mutableMapOf<GeohashChannelLevel, String>()

        // Country
        address.countryName?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.REGION] = it
        }

        // Province (state/province or county or city)
        address.adminArea?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.PROVINCE] = it
        } ?: address.subAdminArea?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.PROVINCE] = it
        } ?: address.locality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.PROVINCE] = it
        }

        // City (locality)
        address.locality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.CITY] = it
        } ?: address.subAdminArea?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.CITY] = it
        } ?: address.adminArea?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.CITY] = it
        }

        // Neighborhood
        address.subLocality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.NEIGHBORHOOD] = it
        } ?: address.locality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.NEIGHBORHOOD] = it
        }

        // Block: reuse neighborhood/locality granularity without exposing street level
        address.subLocality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.BLOCK] = it
        } ?: address.locality?.takeIf { it.isNotEmpty() }?.let {
            dict[GeohashChannelLevel.BLOCK] = it
        }

        return dict
    }

    private companion object {
        const val TAG = "LocationChannelManager"
    }
}
