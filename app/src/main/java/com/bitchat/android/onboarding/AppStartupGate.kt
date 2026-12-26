package com.bitchat.android.onboarding

import com.bitchat.android.R
import android.app.Application
import android.util.Log
import com.bitchat.android.chat.session.ChatMeshDelegate
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedInitializer
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

enum class AppPhase {
    STARTING,
    READY,
    INIT_FAILED
}

/**
 * Retained coordinator owning app startup and what nearby chat still needs from the user.
 *
 * Startup never waits for permissions or radios: the app opens into chat, and [nearby] says what
 * to offer there. Runs initialization on [ChatSessionScope] so configuration changes never cancel
 * or fail startup.
 */
@ActivityRetainedScoped
class AppStartupGate internal constructor(
    private val readiness: ReadinessSource,
    private val scope: CoroutineScope,
    private val syncLocationPermissions: () -> Unit,
    private val startWifiAwareIfPossible: () -> Unit,
    private val performInit: suspend () -> Unit,
    private val startMesh: () -> Unit,
    private val postInitDelayMs: Long,
    private val attachForegroundDelegate: () -> Unit = {}
) {
    companion object {
        private const val TAG = "AppStartupGate"
        private const val DEFAULT_POST_INIT_DELAY_MS = 300L
    }

    @Volatile
    private var requestForegroundService: (() -> Unit)? = null

    @Inject
    constructor(
        application: Application,
        readiness: ReadinessSource,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        chatMeshDelegate: ChatMeshDelegate,
        locationChannelManager: Lazy<LocationChannelManager>
    ) : this(
        readiness = readiness,
        scope = sessionScope.scope,
        syncLocationPermissions = {
            runCatching { locationChannelManager.get().syncPermissionState() }
        },
        startWifiAwareIfPossible = {
            runCatching { WifiAwareController.startIfPossible() }
        },
        performInit = {
            PoWPreferenceManager.init(application)
            PlaceFeedInitializer.initialize(application)
            meshAccess.unified.startServices()
        },
        startMesh = { meshAccess.unified.startServices() },
        postInitDelayMs = DEFAULT_POST_INIT_DELAY_MS,
        attachForegroundDelegate = {
            meshAccess.unified.delegate = chatMeshDelegate
        }
    )

    private val _phase = MutableStateFlow(AppPhase.STARTING)
    val phase: StateFlow<AppPhase> = _phase.asStateFlow()

    private val _nearby = MutableStateFlow(readiness.nearbyStatus())
    val nearby: StateFlow<NearbyStatus> = _nearby.asStateFlow()

    private val _initError = MutableStateFlow<Int?>(null)
    /** String resource saying why the app did not start. */
    val initError: StateFlow<Int?> = _initError.asStateFlow()

    /** A retry is running; the error screen stays up until it is known to have worked. */
    private val _retrying = MutableStateFlow(false)
    val retrying: StateFlow<Boolean> = _retrying.asStateFlow()

    private val started = AtomicBoolean(false)
    private val isActivityResumed = AtomicBoolean(false)
    private var initJob: Job? = null

    fun setForegroundServiceRequester(requester: (() -> Unit)?) {
        requestForegroundService = requester
    }

    /**
     * Starts initialization once per retained session. Safe to call on every Activity `onCreate`
     * (idempotent across rotation).
     */
    fun startIfNeeded() {
        if (!started.compareAndSet(false, true)) return
        startInitialization()
    }

    /** Retries from [AppPhase.INIT_FAILED]. */
    fun retry() {
        if (_phase.value == AppPhase.INIT_FAILED && !_retrying.value) startInitialization(retrying = true)
    }

    /** Called on Activity `onResume`: permissions and radios may have changed outside the app. */
    fun onResumed() {
        isActivityResumed.set(true)
        syncLocationPermissions()
        refreshNearby()
        if (_phase.value == AppPhase.READY) startWifiAwareIfPossible()
    }

    fun onPaused() {
        isActivityResumed.set(false)
    }

    /** Called when Bluetooth or device location is switched on or off while the app is open. */
    fun onRadiosChanged() {
        refreshNearby()
        if (_phase.value == AppPhase.READY) startWifiAwareIfPossible()
    }

    /**
     * Re-reads what nearby chat needs, and brings the mesh up the moment nothing is missing.
     * Initialization starts the mesh itself, so changes before [AppPhase.READY] are picked up then.
     */
    fun refreshNearby() {
        if (_phase.value != AppPhase.READY) return
        val current = readiness.nearbyStatus()
        if (current == _nearby.value) return
        _nearby.value = current
        // The Bluetooth mesh follows the radio by itself, also in the background, so nothing is
        // stopped when it goes off.
        if (current == NearbyStatus.READY) {
            startMesh()
            requestForegroundService?.invoke()
        }
    }

    private fun startInitialization(retrying: Boolean = false) {
        initJob?.cancel()
        _retrying.value = retrying
        if (!retrying) {
            _phase.value = AppPhase.STARTING
            _initError.value = null
        }
        _nearby.value = readiness.nearbyStatus()

        initJob = scope.launch {
            try {
                performInit()
                if (isActivityResumed.get()) {
                    attachForegroundDelegate()
                }
                requestForegroundService?.invoke()
                if (postInitDelayMs > 0L) {
                    delay(postInitDelayMs)
                }

                syncLocationPermissions()
                _initError.value = null
                _retrying.value = false
                _phase.value = AppPhase.READY
                refreshNearby()
                if (isActivityResumed.get()) {
                    attachForegroundDelegate()
                }
                Log.i(TAG, "App initialization complete")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize app", e)
                _initError.value = R.string.startup_error_failed
                _retrying.value = false
                _phase.value = AppPhase.INIT_FAILED
            }
        }
    }
}
