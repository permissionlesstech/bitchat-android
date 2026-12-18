package com.bitchat.android.geohash

import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Stores a user-maintained list of bookmarked geohash channels.
 * - Persistence: SharedPreferences (JSON string array)
 * - Semantics: geohashes are normalized to lowercase base32 and de-duplicated
 */
class GeohashBookmarksStore private constructor(
    private val context: Context,
    private val resolveNames: Boolean
) {

    companion object {
        private const val TAG = "GeohashBookmarksStore"
        private const val STORE_KEY = "locationChannel.bookmarks"
        private const val NAMES_STORE_KEY = "locationChannel.bookmarkNames"

        @Volatile private var INSTANCE: GeohashBookmarksStore? = null
        fun getInstance(context: Context): GeohashBookmarksStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: GeohashBookmarksStore(context.applicationContext, resolveNames = true)
                    .also { INSTANCE = it }
            }
        }

        /**
         * Isolated store for unit tests. Reverse geocoding is disabled so a test never
         * reaches the network; the persistence and bookkeeping paths are unchanged.
         */
        internal fun createForTest(context: Context): GeohashBookmarksStore =
            GeohashBookmarksStore(context.applicationContext, resolveNames = false)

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
    private val resolveJobs = mutableMapOf<String, Job>()

    init { load() }

    @Synchronized
    fun isBookmarked(geohash: String): Boolean = membership.contains(normalize(geohash))

    @Synchronized
    fun toggle(geohash: String) {
        val gh = normalize(geohash)
        if (membership.contains(gh)) remove(gh) else add(gh)
    }

    @Synchronized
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

    @Synchronized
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

    // MARK: - Destructive Reset

    @Synchronized
    fun clearAll() {
        try {
            membership.clear()
            _bookmarks.value = emptyList()
            _bookmarkNames.value = emptyMap()
            prefs.edit()
                .remove(STORE_KEY)
                .remove(NAMES_STORE_KEY)
                .apply()
            // Clear any in-flight resolutions to avoid repopulating, and
            // cancel the geocode so a panic clear does not still send the
            // bookmark's coordinates to the geocoder.
            resolveJobs.values.forEach { it.cancel() }
            resolveJobs.clear()
            resolving.clear()
            Log.i(TAG, "Cleared all geohash bookmarks and names")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear geohash bookmarks")
        }
    }


    // MARK: - Friendly Name Resolution

    @Synchronized
    fun resolveNameIfNeeded(geohash: String) {
        if (!resolveNames) return
        val gh = normalize(geohash)
        if (gh.isEmpty()) return
        if (_bookmarkNames.value?.containsKey(gh) == true) return
        if (resolving.contains(gh)) return

        resolving.add(gh)
        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                ensureActive()
                if (!isBookmarked(gh)) return@launch
                val geocoderProvider = GeocoderFactory.get(context)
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
                        ensureActive()
                        try {
                            val list = geocoderProvider.getFromLocation(loc.latitude, loc.longitude, 1)
                            val a = list.firstOrNull()
                            val admin = a?.adminArea?.takeIf { !it.isNullOrEmpty() }
                            val country = a?.countryName?.takeIf { !it.isNullOrEmpty() }
                            if (admin != null) admins.add(admin)
                            else if (country != null) admins.add(country)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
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

                ensureActive()
                commitResolvedName(gh, name)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.w(TAG, "Bookmark name resolution failed")
            } finally {
                finishResolving(gh, coroutineContext[Job])
            }
        }
        resolveJobs[gh] = job
    }

    @Synchronized
    private fun finishResolving(geohash: String, job: Job?) {
        resolving.remove(geohash)
        if (job != null && resolveJobs[geohash] === job) {
            resolveJobs.remove(geohash)
        }
    }

    /**
     * Stores a resolved friendly name, but only while the geohash is still bookmarked.
     *
     * A reverse geocode runs on the IO dispatcher and can outlive the bookmark it was
     * started for. Without this check a lookup in flight during [remove] or [clearAll]
     * writes the place name back to SharedPreferences after the wipe, so a panic clear
     * leaves a resolved location name on disk for the next launch.
     */
    @Synchronized
    internal fun commitResolvedName(geohash: String, name: String?) {
        val gh = normalize(geohash)
        if (gh.isEmpty() || name.isNullOrEmpty()) return
        if (!membership.contains(gh)) return
        val current = _bookmarkNames.value.toMutableMap()
        current[gh] = name
        _bookmarkNames.value = current
        persistNames(current)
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
