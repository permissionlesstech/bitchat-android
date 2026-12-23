package com.bitchat.android.onboarding

import android.app.Application
import android.util.Log
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.placefeed.PlaceFeedInitializer
import com.bitchat.android.ui.session.ChatMeshDelegate
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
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
    CHECKING,
    ONBOARDING,
    INITIALIZING,
    READY,
    INIT_FAILED
}

/**
 * Retained coordinator owning the top-level startup lifecycle (`CHECKING` -> `ONBOARDING` ->
 * `INITIALIZING` -> `READY` / `INIT_FAILED`). Runs initialization on [ChatSessionScope] so
 * configuration changes never cancel or fail startup.
 */
@ActivityRetainedScoped
class AppStartupGate internal constructor(
    private val readiness: ReadinessSource,
    private val bluetoothSkipSession: BluetoothSkipSession,
    private val scope: CoroutineScope,
    private val syncLocationPermissions: () -> Unit,
    private val startWifiAwareIfPossible: () -> Unit,
    private val performInit: suspend () -> Unit,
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
        bluetoothSkipSession: BluetoothSkipSession,
        sessionScope: ChatSessionScope,
        meshAccess: MeshAccess,
        chatMeshDelegate: ChatMeshDelegate,
        locationChannelManager: Lazy<LocationChannelManager>
    ) : this(
        readiness = readiness,
        bluetoothSkipSession = bluetoothSkipSession,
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
        postInitDelayMs = DEFAULT_POST_INIT_DELAY_MS,
        attachForegroundDelegate = {
            meshAccess.unified.delegate = chatMeshDelegate
        }
    )

    private val _phase = MutableStateFlow(AppPhase.CHECKING)
    val phase: StateFlow<AppPhase> = _phase.asStateFlow()

    private val _initError = MutableStateFlow<String?>(null)
    val initError: StateFlow<String?> = _initError.asStateFlow()

    private val _retrying = MutableStateFlow(false)
    val retrying: StateFlow<Boolean> = _retrying.asStateFlow()

    private val started = AtomicBoolean(false)
    private val initCompletedPending = AtomicBoolean(false)
    private val isActivityResumed = AtomicBoolean(false)
    private var initJob: Job? = null

    val isFirstTimeLaunch: Boolean
        get() = readiness.isFirstTimeLaunch()

    fun setForegroundServiceRequester(requester: (() -> Unit)?) {
        requestForegroundService = requester
    }

    /**
     * Evaluates initial device readiness once per retained session. Safe to call on every
     * Activity `onCreate` (idempotent across rotation).
     */
    fun startIfNeeded() {
        if (!started.compareAndSet(false, true)) return
        evaluateInitialStep()
    }

    /**
     * Called by [OnboardingViewModel] once [nextStep] reports [OnboardingStep.Ready].
     */
    fun onOnboardingReady() {
        if (_phase.value == AppPhase.INITIALIZING || _phase.value == AppPhase.READY) return
        _initError.value = null
        startInitialization()
    }

    /**
     * Retries from [AppPhase.INIT_FAILED] by re-checking readiness and restarting onboarding or
     * initialization.
     */
    fun retry() {
        _retrying.value = true
        _initError.value = null
        evaluateInitialStep()
    }

    /**
     * Returns true once after transitioning into [AppPhase.READY] so the Activity can consume
     * pending notification/verification intents exactly once.
     */
    fun takeInitCompleted(): Boolean = initCompletedPending.getAndSet(false)

    /**
     * Called on Activity `onResume`. Syncs live-location permissions and verifies radios were not
     * disabled while the app was backgrounded.
     */
    fun onResumed() {
        isActivityResumed.set(true)
        syncLocationPermissions()
        if (_phase.value != AppPhase.READY) return

        val snap = readiness.snapshot(bluetoothSkipSession.isSkipped.value)
        if ((snap.bleRequired && !snap.bluetoothSkipped && snap.bluetooth != BluetoothStatus.ENABLED) ||
            snap.location != LocationStatus.ENABLED
        ) {
            Log.w(TAG, "Required radio disabled while backgrounded; returning to onboarding")
            _phase.value = AppPhase.ONBOARDING
            return
        }
        startWifiAwareIfPossible()
    }

    fun onPaused() {
        isActivityResumed.set(false)
    }

    /**
     * Reacts to live Bluetooth / Location system broadcasts while in [AppPhase.READY].
     */
    fun onSystemEvent(event: SystemEvent) {
        if (_phase.value != AppPhase.READY) return
        when (event) {
            is SystemEvent.BluetoothChanged -> {
                if (event.status != BluetoothStatus.ENABLED &&
                    readiness.isBleRequired() &&
                    !bluetoothSkipSession.isSkipped.value
                ) {
                    Log.w(TAG, "Bluetooth disabled while active; returning to onboarding")
                    _phase.value = AppPhase.ONBOARDING
                }
            }
            is SystemEvent.LocationChanged -> {
                if (event.status != LocationStatus.ENABLED) {
                    Log.w(TAG, "Location disabled while active; returning to onboarding")
                    _phase.value = AppPhase.ONBOARDING
                } else {
                    startWifiAwareIfPossible()
                }
            }
        }
    }

    private fun evaluateInitialStep() {
        val step = nextStep(readiness.snapshot(bluetoothSkipSession.isSkipped.value))
        if (step == OnboardingStep.Ready) {
            startInitialization()
        } else {
            _phase.value = AppPhase.ONBOARDING
        }
    }

    private fun startInitialization() {
        initJob?.cancel()
        _phase.value = AppPhase.INITIALIZING
        _initError.value = null

        initJob = scope.launch {
            try {
                if (!readiness.areRequiredPermissionsGranted()) {
                    Log.w(TAG, "Required permissions missing during initialization")
                    _initError.value =
                        "Some required permissions were revoked. Please grant all required permissions to continue."
                    _phase.value = AppPhase.INIT_FAILED
                    return@launch
                }

                if (readiness.isFirstTimeLaunch()) {
                    // Permissions were already granted, so onboarding never had to request them.
                    readiness.markOnboardingComplete()
                }

                performInit()
                if (isActivityResumed.get()) {
                    attachForegroundDelegate()
                }
                requestForegroundService?.invoke()
                if (postInitDelayMs > 0L) {
                    delay(postInitDelayMs)
                }

                syncLocationPermissions()
                _retrying.value = false
                initCompletedPending.set(true)
                _phase.value = AppPhase.READY
                if (isActivityResumed.get()) {
                    attachForegroundDelegate()
                }
                Log.i(TAG, "App initialization complete")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize app", e)
                _initError.value = "Failed to initialize the app: ${e.message}"
                _phase.value = AppPhase.INIT_FAILED
            }
        }
    }
}
