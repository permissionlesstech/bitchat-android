package com.bitchat.android.geohash

import android.Manifest
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.app.ActivityCompat
import com.bitchat.android.services.DataManager
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * Manages location permissions, one-shot location retrieval, and computing geohash channels.
 * Direct port from iOS LocationChannelManager for 100% compatibility
 */
class LocationChannelManager private constructor(private val context: Context) {
    
    companion object {
        private const val TAG = "LocationChannelManager"
        
        @Volatile
        private var INSTANCE: LocationChannelManager? = null
        private val liveGeohashClearedListeners = CopyOnWriteArraySet<(Collection<String>) -> Unit>()

        fun addLiveGeohashClearedListener(listener: (Collection<String>) -> Unit) {
            liveGeohashClearedListeners.add(listener)
        }

        fun removeLiveGeohashClearedListener(listener: (Collection<String>) -> Unit) {
            liveGeohashClearedListeners.remove(listener)
        }

        fun getInstance(context: Context): LocationChannelManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocationChannelManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    // State enum matching iOS
    enum class PermissionState {
        DENIED,
        AUTHORIZED
    }

    enum class LocationSelectionSource {
        NEARBY,
        MANUAL
    }

    private val locationManager: LocationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val locationProvider: LocationProvider
    private val dataManager: DataManager
    private val selectionStore: ChannelSelectionStore
    private var selectedLocationSource: LocationSelectionSource? = null
    private var activeLocationUpdateCallback: ((Location) -> Unit)? = null

    private fun checkSystemLocationEnabled(): Boolean {
        return try {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) {
            false
        }
    }

    private val locationStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            if (intent?.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                val isEnabled = checkSystemLocationEnabled()
                Log.d(TAG, "System location state changed: $isEnabled")
                _systemLocationEnabled.value = isEnabled
                if (!isEnabled) {
                    clearLiveLocationState()
                }
            }
        }
    }

    // Published state for UI bindings (matching iOS @Published properties)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _permissionState = MutableStateFlow(PermissionState.DENIED)
    val permissionState: StateFlow<PermissionState> = _permissionState

    private val _availableChannels = MutableStateFlow<List<GeohashChannel>>(emptyList())
    val availableChannels: StateFlow<List<GeohashChannel>> = _availableChannels

    private val _selectedChannel = MutableStateFlow<ChannelID>(ChannelID.Mesh)
    val selectedChannel: StateFlow<ChannelID> = _selectedChannel

    private val _teleported = MutableStateFlow(false)
    val teleported: StateFlow<Boolean> = _teleported

    private val names = LocationNames(
        scope = scope,
        geocoderProvider = GeocoderFactory.get(context),
        canUseLiveLocation = ::canUseLiveLocation,
        hasSystemAccess = { _systemLocationEnabled.value && hasRuntimeLocationPermission() }
    )
    val locationNames: StateFlow<Map<GeohashChannelLevel, String>> = names.current
    
    private val _isLoadingLocation = MutableStateFlow(false)
    val isLoadingLocation: StateFlow<Boolean> = _isLoadingLocation
    
    val locationServicesEnabled: StateFlow<Boolean> = LiveLocationPrivacyGate.enabled

    private val _systemLocationEnabled = MutableStateFlow(checkSystemLocationEnabled())
    val systemLocationEnabled: StateFlow<Boolean> = _systemLocationEnabled

    val effectiveLocationEnabled: StateFlow<Boolean> = combine(
        locationServicesEnabled,
        systemLocationEnabled
    ) { appToggle, systemToggle ->
        appToggle && systemToggle
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        false
    )


    init {
        locationProvider = createLocationProvider(context)
        Log.i(TAG, "Using ${locationProvider.javaClass.simpleName}")
        LiveLocationPrivacyGate.addRevocationListener(::cancelLiveLocationWork)

        // Initialize DataManager and load persisted settings
        dataManager = DataManager(context)
        selectionStore = ChannelSelectionStore(dataManager)
        loadLocationServicesState()
        syncPermissionState()
        if (!_systemLocationEnabled.value) clearLiveLocationState()
        loadPersistedChannelSelection()

        // Register for system location changes
        context.registerReceiver(locationStateReceiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
    }

    // MARK: - Public API (matching iOS interface)

    /**
     * Enable location channels (request permission if needed)
     * UNIFIED: Only requests location if location services are enabled by user
     */
    fun enableLocationChannels() {
        if (!LiveLocationPrivacyGate.isEnabled || !_systemLocationEnabled.value) {
            Log.w(TAG, "Location services disabled (app or system) - not requesting location")
            return
        }

        if (syncPermissionState() == PermissionState.AUTHORIZED) {
            requestOneShotLocation()
        }
    }

    /**
     * Refresh available channels from current location
     */
    fun refreshChannels() {
        if (syncPermissionState() == PermissionState.AUTHORIZED && isLocationServicesEnabled()) {
            requestOneShotLocation()
        }
    }

    /**
     * Begin real-time location updates while a selector UI is visible
     * Uses requestLocationUpdates for continuous updates, plus a one-shot to prime state immediately
     */
    fun beginLiveRefresh(interval: Long = 5000L) {
        if (syncPermissionState() != PermissionState.AUTHORIZED) {
            Log.w(TAG, "Cannot start live refresh - permission not authorized")
            return
        }

        if (!isLocationServicesEnabled()) {
            Log.w(TAG, "Cannot start live refresh - location services disabled")
            return
        }

        endLiveRefresh()
        LiveLocationPrivacyGate.resumeAccess()
        val token = LiveLocationPrivacyGate.captureToken() ?: return
        val callback: (Location) -> Unit = { location ->
            if (canUseLiveLocation(token)) {
                onLocationUpdated(location, token)
            }
        }
        activeLocationUpdateCallback = callback

        // Register for continuous updates from available provider
        val started = LiveLocationPrivacyGate.runIfAllowed(token) {
            locationProvider.requestLocationUpdates(
                intervalMs = interval,
                minDistanceMeters = 5f,
                callback = callback
            )
        }
        if (!started) {
            activeLocationUpdateCallback = null
            return
        }
        
        // Prime state immediately with last known / current location
        requestOneShotLocation()
    }

    /**
     * Stop periodic refreshes when selector UI is dismissed
     */
    fun endLiveRefresh() {
        activeLocationUpdateCallback?.let(locationProvider::removeLocationUpdates)
        activeLocationUpdateCallback = null
    }

    /**
     * Generic selection is intentionally treated as manual. GPS-derived selections must use
     * [selectNearby] so their provenance can be revoked when live location is disabled.
     */
    fun select(channel: ChannelID) {
        when (channel) {
            ChannelID.Mesh -> selectInternal(ChannelID.Mesh, source = null, teleported = false)
            is ChannelID.Location -> selectManual(channel.channel)
        }
    }

    fun selectNearby(channel: GeohashChannel): Boolean {
        val isCurrentNearbyChannel = _availableChannels.value.contains(channel)
        if (!isCurrentNearbyChannel || !isLocationServicesEnabled() ||
            syncPermissionState() != PermissionState.AUTHORIZED
        ) {
            Log.w(TAG, "Blocked nearby channel selection without live-location access")
            return false
        }
        selectInternal(
            ChannelID.Location(channel),
            source = LocationSelectionSource.NEARBY,
            teleported = false
        )
        return true
    }

    fun selectManual(channel: GeohashChannel, teleported: Boolean = true) {
        selectInternal(
            ChannelID.Location(channel),
            source = LocationSelectionSource.MANUAL,
            teleported = teleported || !LiveLocationPrivacyGate.isEnabled
        )
    }

    /**
     * Enable location services (user-controlled toggle)
     */
    fun enableLocationServices() {
        if (!LiveLocationPrivacyGate.isEnabled) {
            LiveLocationPrivacyGate.update(true)
            saveLocationServicesState(true)
        }
        
        // If we have permission and system location is on, start location operations
        if (syncPermissionState() == PermissionState.AUTHORIZED && systemLocationEnabled.value) {
            requestOneShotLocation()
        }
    }

    /**
     * Disable location services (user-controlled toggle)
     */
    fun disableLocationServices() {
        LiveLocationPrivacyGate.update(false)
        saveLocationServicesState(false)
        clearLiveLocationState(invalidateAccess = false)
    }

    /**
     * Check if location services are enabled by the user
     */
    /**
     * Check if both the app toggle and system location are enabled
     */
    fun isLocationServicesEnabled(): Boolean {
        return LiveLocationPrivacyGate.isEnabled && _systemLocationEnabled.value
    }

    fun canUseSelectedLocationChannel(channel: GeohashChannel): Boolean {
        if (_selectedChannel.value != ChannelID.Location(channel)) return false
        return selectedLocationSource == LocationSelectionSource.MANUAL ||
            LiveLocationPrivacyGate.captureToken() != null
    }

    fun isSelectedChannelLiveDerived(channel: GeohashChannel): Boolean =
        _selectedChannel.value == ChannelID.Location(channel) &&
            selectedLocationSource == LocationSelectionSource.NEARBY

    fun liveLocationTokenForSelectedChannel(channel: GeohashChannel): Long? {
        if (!isSelectedChannelLiveDerived(channel)) return null
        return LiveLocationPrivacyGate.captureToken()
    }

    private fun selectInternal(
        channel: ChannelID,
        source: LocationSelectionSource?,
        teleported: Boolean
    ) {
        selectedLocationSource = source
        _teleported.value = when (channel) {
            ChannelID.Mesh -> false
            is ChannelID.Location -> teleported
        }
        _selectedChannel.value = channel
        selectionStore.save(channel, source)
    }

    /**
     * Revokes all GPS-derived in-memory state and pending work. This deliberately does not
     * change the persisted soft setting when Android's hard permission or system provider is
     * temporarily unavailable.
     */
    private fun clearLiveLocationState(invalidateAccess: Boolean = true) {
        if (invalidateAccess) LiveLocationPrivacyGate.invalidate()
        cancelLiveLocationWork()
        _isLoadingLocation.value = false
        val clearedGeohashes = _availableChannels.value.map { it.geohash }
        liveGeohashClearedListeners.forEach { listener ->
            runCatching { listener(clearedGeohashes) }
        }
        _availableChannels.value = emptyList()
        names.clear()

        when {
            _selectedChannel.value is ChannelID.Location &&
                selectedLocationSource == LocationSelectionSource.NEARBY -> {
                selectInternal(ChannelID.Mesh, source = null, teleported = false)
            }
            _selectedChannel.value is ChannelID.Location -> {
                // Manual channels remain usable for teleports, bookmarks, and DMs. Never use
                // a previously retained GPS fix to classify them while live access is off.
                selectedLocationSource = LocationSelectionSource.MANUAL
                _teleported.value = true
                selectionStore.save(_selectedChannel.value, selectedLocationSource)
            }
        }
    }

    private fun cancelLiveLocationWork() {
        locationProvider.cancel()
        activeLocationUpdateCallback = null
        names.cancel()
    }

    // MARK: - Location Operations

    private fun requestOneShotLocation() {
        if (!isLocationServicesEnabled() ||
            syncPermissionState() != PermissionState.AUTHORIZED
        ) {
            Log.w(TAG, "No location permission for one-shot request")
            return
        }

        LiveLocationPrivacyGate.resumeAccess()
        val token = LiveLocationPrivacyGate.captureToken() ?: return
        _isLoadingLocation.value = true

        val started = LiveLocationPrivacyGate.runIfAllowed(token) {
            locationProvider.getLastKnownLocation { cached ->
                if (!canUseLiveLocation(token)) return@getLastKnownLocation

                if (cached != null) {
                    onLocationUpdated(cached, token)
                } else {
                    LiveLocationPrivacyGate.runIfAllowed(token) {
                        locationProvider.requestFreshLocation { fresh ->
                            if (!canUseLiveLocation(token)) return@requestFreshLocation

                            if (fresh != null) {
                                onLocationUpdated(fresh, token)
                            } else {
                                Log.w(TAG, "Failed to get fresh location")
                                _isLoadingLocation.value = false
                            }
                        }
                    }
                }
            }
        }
        if (!started) _isLoadingLocation.value = false
    }

    private fun onLocationUpdated(location: Location, token: Long) {
        LiveLocationPrivacyGate.runIfAllowed(token) {
            if (!_systemLocationEnabled.value || !hasRuntimeLocationPermission()) return@runIfAllowed
            _isLoadingLocation.value = false
            computeChannels(location, token)
            names.lookUp(location, token)
        }
    }


    // MARK: - Helpers

    private fun hasRuntimeLocationPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    fun syncSystemLocationState(): Boolean {
        val isEnabled = checkSystemLocationEnabled()
        if (_systemLocationEnabled.value != isEnabled) {
            _systemLocationEnabled.value = isEnabled
        }
        if (!isEnabled) {
            clearLiveLocationState()
        }
        return isEnabled
    }

    fun syncPermissionState(): PermissionState {
        val newState = if (hasRuntimeLocationPermission()) {
            PermissionState.AUTHORIZED
        } else {
            PermissionState.DENIED
        }

        if (_permissionState.value != newState) {
            _permissionState.value = newState
        }

        if (newState == PermissionState.DENIED) {
            clearLiveLocationState()
        }
        return newState
    }

    private fun canUseLiveLocation(token: Long): Boolean {
        return LiveLocationPrivacyGate.accepts(token) &&
            _systemLocationEnabled.value &&
            hasRuntimeLocationPermission()
    }

    private fun computeChannels(location: Location, token: Long) {
        if (!canUseLiveLocation(token)) return

        val levels = GeohashChannelLevel.allCases()
        val result = mutableListOf<GeohashChannel>()

        for (level in levels) {
            val geohash = Geohash.encode(
                latitude = location.latitude,
                longitude = location.longitude,
                precision = level.precision
            )
            result.add(GeohashChannel(level = level, geohash = geohash))
        }

        if (!canUseLiveLocation(token)) return
        _availableChannels.value = result
        
        val selectedChannelValue = _selectedChannel.value
        if (selectedChannelValue is ChannelID.Location &&
            selectedLocationSource == LocationSelectionSource.NEARBY
        ) {
            val currentGeohash = Geohash.encode(
                latitude = location.latitude,
                longitude = location.longitude,
                precision = selectedChannelValue.channel.level.precision
            )
            _teleported.value = currentGeohash != selectedChannelValue.channel.geohash
        } else if (selectedChannelValue is ChannelID.Mesh) {
            _teleported.value = false
        }
    }

    // MARK: - Channel Persistence

    /**
     * Load persisted channel selection from storage
     */
    private fun loadPersistedChannelSelection() {
        val saved = selectionStore.load()
        if (saved == null) {
            _selectedChannel.value = ChannelID.Mesh
            selectedLocationSource = null
            return
        }

        val channel = saved.channel
        val source = saved.source
        val canRestore = channel !is ChannelID.Location ||
            source == LocationSelectionSource.MANUAL ||
            (LiveLocationPrivacyGate.isEnabled &&
                _systemLocationEnabled.value &&
                _permissionState.value == PermissionState.AUTHORIZED)

        if (channel != null && canRestore) {
            _selectedChannel.value = channel
            selectedLocationSource = if (channel is ChannelID.Location) source else null
            _teleported.value = channel is ChannelID.Location &&
                source == LocationSelectionSource.MANUAL
        } else {
            _selectedChannel.value = ChannelID.Mesh
            selectedLocationSource = null
            _teleported.value = false
            selectionStore.save(ChannelID.Mesh, source = null)
        }
    }

    /**
     * Clear persisted channel selection (useful for testing or reset)
     */
    fun clearPersistedChannel() {
        dataManager?.clearLastGeohashChannel()
        _selectedChannel.value = ChannelID.Mesh
        selectedLocationSource = null
        _teleported.value = false
    }

    // MARK: - Location Services State Persistence

    /**
     * Save location services enabled state to persistent storage
     */
    private fun saveLocationServicesState(enabled: Boolean) {
        try {
            dataManager.saveLocationServicesEnabled(enabled)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save location services state")
        }
    }

    /**
     * Load persisted location services state from storage
     */
    private fun loadLocationServicesState() {
        try {
            val enabled = dataManager.isLocationServicesEnabled()
            LiveLocationPrivacyGate.update(enabled)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load location services state")
            LiveLocationPrivacyGate.update(false)
        }
    }

    /**
     * Cleanup resources
     */
    fun cleanup() {
        endLiveRefresh()
        locationProvider.cancel()
        
        names.cancel()
        
        // Unregister receiver
        try { context.unregisterReceiver(locationStateReceiver) } catch (_: Exception) {}
    }
}
