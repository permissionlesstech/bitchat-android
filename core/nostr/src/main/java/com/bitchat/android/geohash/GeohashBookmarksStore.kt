package com.bitchat.android.geohash

import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.util.Log
import com.bitchat.android.di.IoDispatcher
import com.bitchat.android.nostr.NostrHttpClients
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import javax.inject.Inject
import com.bitchat.android.identity.scope.IdentityScoped
import com.bitchat.android.identity.scope.IdentityTeardown

/**
 * Stores a user-maintained list of bookmarked geohash channels.
 * - Persistence: SharedPreferences (JSON string array)
 * - Semantics: geohashes are normalized to lowercase base32 and de-duplicated
 */
@IdentityScoped
class GeohashBookmarksStore internal constructor(
    context: Context,
    ioDispatcher: CoroutineDispatcher,
    teardown: IdentityTeardown,
    /** Asked on each lookup; a test stands in for the platform's geocoder here. */
    private val geocoder: () -> GeocoderProvider,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        liveLocationGate: LiveLocationPrivacyGate,
        httpClients: NostrHttpClients,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        teardown: IdentityTeardown,
    ) : this(context, ioDispatcher, teardown, { GeocoderFactory.get(context, liveLocationGate, httpClients) })

    companion object {
        private const val TAG = "GeohashBookmarksStore"
        private const val STORE_KEY = "locationChannel.bookmarks"
        private const val NAMES_STORE_KEY = "locationChannel.bookmarkNames"

        private val allowedChars = "0123456789bcdefghjkmnpqrstuvwxyz".toSet()
        fun normalize(raw: String): String {
            return raw.trim().lowercase(Locale.US)
                .replace("#", "")
                .filter { allowedChars.contains(it) }
        }
    }

    private val gson = Gson()
    private val prefs = context.getSharedPreferences("geohash_prefs", Context.MODE_PRIVATE)

    private val membership = mutableSetOf<String>()

    private val _bookmarks = MutableStateFlow<List<String>>(emptyList())
    val bookmarks: StateFlow<List<String>> = _bookmarks.asStateFlow()

    private val _bookmarkNames = MutableStateFlow<Map<String, String>>(emptyMap())
    val bookmarkNames: StateFlow<Map<String, String>> = _bookmarkNames.asStateFlow()

    // For throttling / preventing duplicate geocode lookups
    private val resolving = mutableSetOf<String>()

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())

    init {
        teardown.register("GeohashBookmarksStore") { scope.cancel() }
        load()
    }

    fun isBookmarked(geohash: String): Boolean = membership.contains(normalize(geohash))

    fun toggle(geohash: String) {
        val gh = normalize(geohash)
        if (membership.contains(gh)) remove(gh) else add(gh)
    }

    fun add(geohash: String) {
        val gh = normalize(geohash)
        if (gh.isEmpty() || membership.contains(gh)) return
        membership.add(gh)
        val updated = listOf(gh) + (_bookmarks.value)
        _bookmarks.value = updated
        persist(updated)
        // Resolve friendly name asynchronously
        resolveNameIfNeeded(gh)
    }

    fun remove(geohash: String) {
        val gh = normalize(geohash)
        if (!membership.contains(gh)) return
        membership.remove(gh)
        val updated = (_bookmarks.value).filterNot { it == gh }
        _bookmarks.value = updated
        // Remove stored name to avoid stale cache growth
        val names = _bookmarkNames.value.toMutableMap()
        if (names.remove(gh) != null) {
            _bookmarkNames.value = names
            persistNames(names)
        }
        persist(updated)
    }

    // MARK: - Persistence

    private fun load() {
        try {
            val arrJson = prefs.getString(STORE_KEY, null)
            if (!arrJson.isNullOrEmpty()) {
                val listType = object : TypeToken<List<String>>() {}.type
                val arr = gson.fromJson<List<String>>(arrJson, listType)
                val seen = mutableSetOf<String>()
                val ordered = mutableListOf<String>()
                arr.forEach { raw ->
                    val gh = normalize(raw)
                    if (gh.isNotEmpty() && !seen.contains(gh)) {
                        seen.add(gh)
                        ordered.add(gh)
                    }
                }
                membership.clear(); membership.addAll(seen)
                _bookmarks.value = ordered
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bookmarks")
        }
        try {
            val namesJson = prefs.getString(NAMES_STORE_KEY, null)
            if (!namesJson.isNullOrEmpty()) {
                val mapType = object : TypeToken<Map<String, String>>() {}.type
                val dict = gson.fromJson<Map<String, String>>(namesJson, mapType)
                _bookmarkNames.value = dict
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load bookmark names")
        }
    }

    private fun persist() {
        try {
            val json = gson.toJson(_bookmarks.value)
            prefs.edit().putString(STORE_KEY, json).apply()
        } catch (_: Exception) {}
    }

    private fun persistNames() {
        try {
            val json = gson.toJson(_bookmarkNames.value)
            prefs.edit().putString(NAMES_STORE_KEY, json).apply()
        } catch (_: Exception) {}
    }

    // MARK: - Friendly Name Resolution

    fun resolveNameIfNeeded(geohash: String) {
        val gh = normalize(geohash)
        if (gh.isEmpty()) return
        if (_bookmarkNames.value?.containsKey(gh) == true) return
        if (resolving.contains(gh)) return

        resolving.add(gh)
        scope.launch {
            try {
                val geocoderProvider = geocoder()
                val name: String? = if (gh.length <= 2) {
                    // Composite admin name from multiple points
                    val b = Geohash.decodeToBounds(gh)
                    val points = listOf(
                        Location(LocationManager.GPS_PROVIDER).apply { latitude = (b.latMin + b.latMax) / 2; longitude = (b.lonMin + b.lonMax) / 2 },
                        Location(LocationManager.GPS_PROVIDER).apply { latitude = b.latMin; longitude = b.lonMin },
                        Location(LocationManager.GPS_PROVIDER).apply { latitude = b.latMin; longitude = b.lonMax },
                        Location(LocationManager.GPS_PROVIDER).apply { latitude = b.latMax; longitude = b.lonMin },
                        Location(LocationManager.GPS_PROVIDER).apply { latitude = b.latMax; longitude = b.lonMax }
                    )
                    val admins = linkedSetOf<String>()
                    for (loc in points) {
                        try {
                            val list = geocoderProvider.getFromLocation(loc.latitude, loc.longitude, 1)
                            val a = list.firstOrNull()
                            val admin = a?.adminArea?.takeIf { !it.isNullOrEmpty() }
                            val country = a?.countryName?.takeIf { !it.isNullOrEmpty() }
                            if (admin != null) admins.add(admin)
                            else if (country != null) admins.add(country)
                        } catch (e: CancellationException) {
                            // A cancelled lookup asks for no further place.
                            throw e
                        } catch (_: Exception) {}
                        if (admins.size >= 2) break
                    }
                    when (admins.size) {
                        0 -> null
                        1 -> admins.first()
                        else -> admins.elementAt(0) + " and " + admins.elementAt(1)
                    }
                } else {
                    val center = Geohash.decodeToCenter(gh)
                    val list = geocoderProvider.getFromLocation(center.first, center.second, 1)
                    val a = list.firstOrNull()
                    pickNameForLength(gh.length, a)
                }

                if (!name.isNullOrEmpty()) {
                    val current = _bookmarkNames.value.toMutableMap()
                    current[gh] = name
                    _bookmarkNames.value = current
                    persistNames(current)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Bookmark name resolution failed")
            } finally {
                resolving.remove(gh)
            }
        }
    }

    private fun pickNameForLength(len: Int, address: android.location.Address?): String? {
        if (address == null) return null
        return when (len) {
            in 0..2 -> address.adminArea ?: address.countryName
            in 3..4 -> address.adminArea ?: address.subAdminArea ?: address.countryName
            5 -> address.locality ?: address.subAdminArea ?: address.adminArea
            in 6..7 -> address.subLocality ?: address.locality ?: address.adminArea
            else -> address.subLocality ?: address.locality ?: address.adminArea ?: address.countryName
        }
    }

    private fun persist(list: List<String>) {
        try {
            val json = gson.toJson(list)
            prefs.edit().putString(STORE_KEY, json).apply()
        } catch (_: Exception) {}
    }

    private fun persistNames(map: Map<String, String>) {
        try {
            val json = gson.toJson(map)
            prefs.edit().putString(NAMES_STORE_KEY, json).apply()
        } catch (_: Exception) {}
    }
}
