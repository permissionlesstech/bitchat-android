package com.bitchat.android.wifiaware

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * WifiAwareController manages lifecycle and debug surfacing for the WifiAwareMeshService.
 * It starts/stops the service based on debug preferences and exposes simple flows for UI.
 */
object WifiAwareController {
    private const val TAG = "WifiAwareController"
    private const val MAX_RESTART_ATTEMPTS = 15
    private const val RESTART_RETRY_DELAY_MS = 2_000L

    private var service: WifiAwareMeshService? = null
    private val stoppingServices = mutableSetOf<WifiAwareMeshService>()
    private var appContext: Context? = null
    private val lifecycleLock = Any()
    private var starting = false
    private var activeStartAttemptId = 0L
    private val restartInFlight = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)
    // Monotonic. A deadline rather than a delay, so a request coalesced into a running loop
    // still holds that loop back; the latest deadline requested wins.
    private val restartNotBeforeMs = AtomicLong(Long.MIN_VALUE)
    private var awareReceiverRegistered = false
    private var lastBlockedReason: String? = null

    /**
     * How many hotspot sessions currently need the radio.
     *
     * Wi-Fi Aware (NAN) and Wi-Fi Direct (P2P) cannot hold interfaces at the same time on
     * common chipsets — the HAL fails to create the P2P iface and every createGroup is
     * answered with BUSY. A non-zero count also blocks [startIfPossible], so a resume or
     * mesh-service restart cannot bring Aware back while a hotspot is up.
     *
     * A count rather than a flag because teardown is asynchronous and sessions can
     * overlap. Callers receive a once-releasable [HotspotLease], so one session cannot
     * accidentally consume another session's hold.
     */
    private val hotspotHolds = AtomicInteger(0)
    private val panicSuspended = AtomicBoolean(false)
    private val panicGeneration = AtomicLong(0L)

    /** True while any hotspot session still needs the radio. */
    @VisibleForTesting
    internal fun isHeldForHotspot(): Boolean = hotspotHolds.get() > 0

    @VisibleForTesting
    internal fun isSuspendedForPanic(): Boolean = panicSuspended.get()

    @VisibleForTesting
    internal fun currentPanicGeneration(): Long = panicGeneration.get()

    private fun heldForHotspot(): Boolean = isHeldForHotspot()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _supported = MutableStateFlow(false)
    val supported: StateFlow<Boolean> = _supported.asStateFlow()

    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _supportStatus = MutableStateFlow<WifiAwareSupport.Status?>(null)
    val supportStatus: StateFlow<WifiAwareSupport.Status?> = _supportStatus.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    // Simple debug surfacing
    private val _connectedPeers = MutableStateFlow<Map<String, String>>(emptyMap()) // peerID -> ip
    val connectedPeers: StateFlow<Map<String, String>> = _connectedPeers.asStateFlow()

    private val _knownPeers = MutableStateFlow<Map<String, String>>(emptyMap()) // peerID -> nickname
    val knownPeers: StateFlow<Map<String, String>> = _knownPeers.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<Set<String>>(emptySet())
    val discoveredPeers: StateFlow<Set<String>> = _discoveredPeers.asStateFlow()

    fun initialize(context: Context, enabledByDefault: Boolean) {
        appContext = context.applicationContext
        val status = refreshSupportStatus(appContext!!)
        if (status.supported) {
            registerAwareStateReceiver(appContext!!)
        } else {
            Log.i(TAG, "Wi-Fi Aware unsupported: ${status.reason}")
        }
        setEnabled(enabledByDefault)
    }

    internal fun publishDebugSnapshot(
        connected: Map<String, String>,
        known: Map<String, String>,
        discovered: Set<String>
    ) {
        _connectedPeers.value = connected
        _knownPeers.value = known
        _discoveredPeers.value = discovered
    }

    private fun clearDebugSnapshot() {
        publishDebugSnapshot(emptyMap(), emptyMap(), emptySet())
    }

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        if (value) startIfPossible() else stop()
    }

    /**
     * A session-scoped claim on the Wi-Fi radio.
     *
     * Closing the same lease twice is a no-op; raw decrements are intentionally not
     * exposed because lifecycle retries and duplicate teardown calls must not release a
     * different hotspot session's hold.
     */
    class HotspotLease internal constructor(
        private val releaseAction: () -> Unit
    ) : AutoCloseable {
        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) {
                releaseAction()
            }
        }
    }

    /**
     * Releases the Wi-Fi radio so a Wi-Fi Direct hotspot can create its P2P interface,
     * and prevents Aware restarting until the returned lease is closed.
     *
     * Counted because a second share can start while the first is still cleaning up.
     */
    fun acquireHotspotLease(): HotspotLease {
        if (hotspotHolds.getAndIncrement() == 0) {
            Log.i(TAG, "Holding Wi-Fi Aware down so the hotspot can use the radio")
            stop()
        }
        return HotspotLease(::releaseHotspotLease)
    }

    private fun releaseHotspotLease() {
        var remaining: Int
        while (true) {
            val current = hotspotHolds.get()
            if (current == 0) return
            remaining = current - 1
            if (hotspotHolds.compareAndSet(current, remaining)) break
        }

        if (remaining != 0) {
            Log.d(TAG, "Hotspot finished, but $remaining other hold(s) remain")
            return
        }

        Log.i(TAG, "Hotspot finished; restoring Wi-Fi Aware if enabled")
        restartIfStillEnabled()
    }

    @VisibleForTesting
    internal fun resetHotspotLeasesForTest() {
        hotspotHolds.set(0)
    }

    fun startIfPossible() {
        var attemptId = 0L
        var startPanicGen = 0L
        var holderPanicGen = 0L
        val reusableService = synchronized(lifecycleLock) {
            if (!_enabled.value) return
            if (panicSuspended.get() || com.bitchat.android.service.MeshServiceHolder.isPanicSuspended()) {
                Log.d(TAG, "Not starting Wi-Fi Aware: suspended for panic wipe")
                return
            }
            if (heldForHotspot()) {
                Log.d(TAG, "Not starting Wi-Fi Aware: held down for the hotspot")
                return
            }
            val existing = service
            if (existing?.isRunning() == true) {
                _running.value = true
                return
            }
            if (starting) return
            starting = true
            attemptId = ++activeStartAttemptId
            startPanicGen = panicGeneration.get()
            holderPanicGen = com.bitchat.android.service.MeshServiceHolder.currentPanicGeneration()
            existing
        }

        val ctx = appContext ?: run {
            clearStartingFlag(attemptId)
            return
        }

        val status = refreshSupportStatus(ctx)
        if (!status.supported) {
            val reason = status.reason ?: "not supported"
            Log.w(TAG, "Wi‑Fi Aware unsupported; not starting ($reason)")
            addBlockedDebugMessage("unsupported:$reason", "Wi-Fi Aware not supported on this device ($reason)")
            clearStartingFlag(attemptId)
            return
        }

        val awareManager = WifiAwareSupport.getManager(ctx)
        if (awareManager == null || !status.available) {
            Log.w(TAG, "Wi-Fi Aware is not currently available; not starting")
            addBlockedDebugMessage("unavailable", "Wi-Fi Aware is not available right now")
            clearStartingFlag(attemptId)
            return
        }

        // Check system location setting: WifiAwareManager.attach() throws SecurityException if disabled
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
        val locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm?.isLocationEnabled == true
        } else {
            @Suppress("DEPRECATION")
            lm?.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) == true ||
            lm?.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) == true
        }

        if (!locationEnabled) {
            Log.w(TAG, "Location services are disabled; Wi-Fi Aware cannot start.")
            addBlockedDebugMessage("location-disabled", "Enable Location Services to start Wi-Fi Aware")
            clearStartingFlag(attemptId)
            return
        }

        // Android 13+: require NEARBY_WIFI_DEVICES runtime permission
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.NEARBY_WIFI_DEVICES) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                Log.w(TAG, "Missing NEARBY_WIFI_DEVICES permission; not starting Wi‑Fi Aware")
                addBlockedDebugMessage("missing-nearby-wifi", "Grant Nearby Wi-Fi Devices to start Wi-Fi Aware")
                clearStartingFlag(attemptId)
                return
            }
        }
        val preCreateBlocked = synchronized(lifecycleLock) {
            !_enabled.value ||
                heldForHotspot() ||
                panicSuspended.get() ||
                panicGeneration.get() != startPanicGen ||
                com.bitchat.android.service.MeshServiceHolder.isPanicSuspended()
        }
        if (preCreateBlocked) {
            clearStartingFlag(attemptId)
            return
        }
        try {
            val startedService = reusableService ?: run {
                Log.i(TAG, "Instantiating WifiAwareMeshService...")
                WifiAwareMeshService(ctx)
            }
            startedService.startServices()

            // Test the hold and panic generation inside the same lock that publishes the service,
            // and that stop()/stopForPanic() take. Comparing panicGeneration closes the ABA race
            // where a panic started and resumed (false -> true -> false) while this thread was
            // instantiating or starting a pre-panic service.
            var retainedForRetry = false
            var abortedForPanic = false
            var heldForHotspotAtPublish = false
            var trackedStopping = false
            var clearHolderExpectedGen: Long? = null
            val published = synchronized(lifecycleLock) {
                val withdrawn = reusableService != null && service !== reusableService
                val panicIntervened = panicSuspended.get() ||
                    panicGeneration.get() != startPanicGen ||
                    com.bitchat.android.service.MeshServiceHolder.isPanicSuspended()
                val hotspotHeld = heldForHotspot()
                abortedForPanic = panicIntervened
                heldForHotspotAtPublish = hotspotHeld
                val stillInThisPanic = panicSuspended.get() && panicGeneration.get() == startPanicGen + 1
                clearHolderExpectedGen = if (stillInThisPanic) {
                    val currentHolderGen = com.bitchat.android.service.MeshServiceHolder.currentPanicGeneration()
                    if (currentHolderGen == holderPanicGen || currentHolderGen == holderPanicGen + 1) {
                        currentHolderGen
                    } else {
                        null
                    }
                } else {
                    null
                }
                val canPublish = !hotspotHeld && !panicIntervened && !withdrawn && startedService.isRunning()
                if (canPublish) {
                    service = startedService
                    _running.value = true
                } else {
                    if ((hotspotHeld || panicIntervened) && service === startedService) service = null
                    // A reused instance can defer its start while recovery cleanup finishes.
                    // Keep it for the next attempt: it was never shut down, so replacing it
                    // would orphan it next to a second instance.
                    retainedForRetry = !panicIntervened && service === startedService
                    if (!panicIntervened && !retainedForRetry && !withdrawn) trackedStopping = stoppingServices.add(startedService)
                    _running.value = false
                }
                canPublish
            }

            if (published) {
                try { com.bitchat.android.service.MeshServiceHolder.unifiedMeshService?.refreshDelegates() } catch (_: Exception) { }
                clearBlockedDebugMessage()
                try { com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().addDebugMessage(com.bitchat.android.diagnostics.DebugMessage.SystemMessage("Wi‑Fi Aware started")) } catch (_: Exception) {}
            } else {
                // stopServices() can block, so keep it out of the lock.
                if (abortedForPanic) {
                    try { startedService.stopForPanic() } catch (_: Exception) { }
                    // Only sweep MeshServiceHolder if we are still inside the exact same active
                    // panic generation so an aborted pre-panic thread can never clobber freshly
                    // recreated post-panic services.
                    clearHolderExpectedGen?.let { expectedGen ->
                        try {
                            com.bitchat.android.service.MeshServiceHolder.clearForPanic(
                                expectedGeneration = expectedGen
                            )
                        } catch (_: Exception) { }
                    }
                } else if (!retainedForRetry) {
                    stopTrackedService(startedService, trackedStopping)
                }
                if (heldForHotspotAtPublish) {
                    Log.i(TAG, "Abandoned Wi-Fi Aware start: hotspot claimed the radio")
                }
                val detail = if (heldForHotspotAtPublish) "held down for the hotspot" else "did not start"
                try { com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().addDebugMessage(com.bitchat.android.diagnostics.DebugMessage.SystemMessage("Wi‑Fi Aware $detail")) } catch (_: Exception) {}
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start WifiAwareMeshService", e)
            _running.value = false
            val clearHolderGen = synchronized(lifecycleLock) {
                if (panicSuspended.get() && panicGeneration.get() == startPanicGen + 1) {
                    val currentHolderGen = com.bitchat.android.service.MeshServiceHolder.currentPanicGeneration()
                    if (currentHolderGen == holderPanicGen || currentHolderGen == holderPanicGen + 1) {
                        currentHolderGen
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            clearHolderGen?.let { expectedGen ->
                try {
                    com.bitchat.android.service.MeshServiceHolder.clearForPanic(
                        expectedGeneration = expectedGen
                    )
                } catch (_: Exception) { }
            }
            try { com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().addDebugMessage(com.bitchat.android.diagnostics.DebugMessage.SystemMessage("Wi‑Fi Aware failed to start: ${e.message}")) } catch (_: Exception) {}
        } finally {
            clearStartingFlag(attemptId)
        }
    }

    private fun clearStartingFlag(attemptId: Long) {
        synchronized(lifecycleLock) {
            if (activeStartAttemptId == attemptId) {
                starting = false
            }
        }
    }

    private fun stopTrackedService(target: WifiAwareMeshService, tracked: Boolean = true) {
        try {
            target.stopServices()
        } catch (_: Exception) {
            if (tracked) synchronized(lifecycleLock) { stoppingServices.remove(target) }
        }
    }

    fun stop() {
        val stopped = synchronized(lifecycleLock) {
            val current = service
            service = null
            current?.let(stoppingServices::add)
            activeStartAttemptId++
            starting = false
            _running.value = false
            current
        }
        stopped?.let(::stopTrackedService)
        try { com.bitchat.android.services.AppStateStore.clearTransportPeers("WIFI") } catch (_: Exception) { }
        clearDebugSnapshot()
        try { com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().addDebugMessage(com.bitchat.android.diagnostics.DebugMessage.SystemMessage("Wi‑Fi Aware stopped")) } catch (_: Exception) {}
    }

    /**
     * Panic teardown: prevents any concurrent or scheduled restart from reviving Wi-Fi Aware
     * with pre-panic keys, withdraws the active service, and tears it down synchronously
     * without a leave-announcement delay.
     */
    fun stopForPanic() {
        restartRequested.set(false)
        val toStop = synchronized(lifecycleLock) {
            if (panicSuspended.compareAndSet(false, true)) {
                panicGeneration.incrementAndGet()
            }
            val targets = buildSet { service?.let(::add); addAll(stoppingServices) }
            service = null
            stoppingServices.clear()
            activeStartAttemptId++
            starting = false
            _running.value = false
            targets
        }
        toStop.forEach { try { it.stopForPanic() } catch (_: Exception) { } }
        try { com.bitchat.android.services.AppStateStore.clearTransportPeers("WIFI") } catch (_: Exception) { }
        try { com.bitchat.android.services.AppStateStore.clearTransportDirectPeers("WIFI") } catch (_: Exception) { }
        clearDebugSnapshot()
    }

    /** Allows Wi-Fi Aware to start fresh with post-panic keys after a confirmed panic wipe. */
    fun resumeAfterPanic() {
        synchronized(lifecycleLock) {
            if (panicSuspended.compareAndSet(true, false)) {
                panicGeneration.incrementAndGet()
            }
        }
        try { com.bitchat.android.service.MeshServiceHolder.resumeAfterPanic() } catch (_: Exception) { }
    }

    internal fun onServiceStopped(stoppedService: WifiAwareMeshService) {
        synchronized(lifecycleLock) {
            stoppingServices.remove(stoppedService)
            if (service !== stoppedService) return
            service = null
            _running.value = false
            try { com.bitchat.android.services.AppStateStore.clearTransportPeers("WIFI") } catch (_: Exception) { }
            clearDebugSnapshot()
        }
    }

    /**
     * Records that the published service lost its sessions but was not shut down.
     *
     * Unlike [onServiceStopped] this keeps the reference: the instance still owns its scope
     * and core, and [startIfPossible] resumes it. Clearing [running] is what lets
     * [restartIfStillEnabled] act.
     */
    internal fun onServiceInterrupted(interruptedService: WifiAwareMeshService) {
        synchronized(lifecycleLock) {
            if (service !== interruptedService) return
            _running.value = false
            clearDebugSnapshot()
        }
    }

    /**
     * Schedules a restart of the Wi-Fi Aware transport. Concurrent requests are coalesced into
     * a single in-flight loop that retries with backoff. This is important because a single fixed
     * delay can land while the service is still tearing down (recoveryInProgress), in which case
     * startServices() defers and we must try again rather than give up.
     */
    internal fun restartIfStillEnabled(delayMs: Long = 0L) {
        if (panicSuspended.get()) return
        // Record the request before coalescing. A request that arrives while a loop is
        // already running — the final lease closing during a loop that has been
        // burning attempts against the hold — would otherwise be dropped, and the old
        // loop would exhaust MAX_RESTART_ATTEMPTS without ever seeing the cleared hold,
        // leaving Aware down despite the user's setting.
        restartNotBeforeMs.accumulateAndGet(monotonicNowMs() + delayMs) { current, requested ->
            maxOf(current, requested)
        }
        restartRequested.set(true)

        if (!restartInFlight.compareAndSet(false, true)) {
            Log.d(TAG, "Restart already in flight; coalescing request")
            return
        }
        scope.launch {
            try {
                awaitRestartDeadline()
                do {
                    // Consume the request before working, so anything arriving during
                    // the attempts below schedules another pass.
                    restartRequested.set(false)
                    var attempt = 0
                    while (_enabled.value && !_running.value && !panicSuspended.get() && attempt < MAX_RESTART_ATTEMPTS) {
                        // A failure answered during the previous attempt may have moved this.
                        awaitRestartDeadline()
                        if (!_enabled.value || _running.value || panicSuspended.get()) break
                        val ctx = appContext
                        if (ctx != null && !refreshSupportStatus(ctx).supported) break
                        startIfPossible()
                        if (_running.value || panicSuspended.get()) break
                        attempt++
                        delay(RESTART_RETRY_DELAY_MS)
                    }
                } while (restartRequested.get() && _enabled.value && !_running.value && !panicSuspended.get())
            } finally {
                restartInFlight.set(false)
            }

            // A request landing between the loop exiting and the flag clearing finds
            // restartInFlight still set and returns; pick it up here. Terminates because
            // each pass consumes the flag before doing any work.
            if (restartRequested.get() && _enabled.value && !_running.value && !panicSuspended.get()) {
                restartIfStillEnabled()
            }
        }
    }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    /** Re-reads the deadline after each wait, since a coalesced request can extend it. */
    private suspend fun awaitRestartDeadline() {
        while (true) {
            val remainingMs = restartNotBeforeMs.get().let { deadline ->
                val now = monotonicNowMs()
                if (deadline <= now) 0L else deadline - now
            }
            if (remainingMs == 0L) return
            delay(remainingMs)
        }
    }

    /**
     * Listens for system Wi-Fi Aware availability changes. Aware can flip off/on at runtime
     * (Wi-Fi toggling, hotspot/SoftAP, location changes); without this we would only recover on
     * an unrelated trigger.
     */
    private fun registerAwareStateReceiver(ctx: Context) {
        if (awareReceiverRegistered) return
        if (!refreshSupportStatus(ctx).supported) return
        try {
            val filter = android.content.IntentFilter(
                android.net.wifi.aware.WifiAwareManager.ACTION_WIFI_AWARE_STATE_CHANGED
            )
            ctx.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: android.content.Intent?) {
                    val status = refreshSupportStatus(ctx)
                    Log.i(TAG, "Wi-Fi Aware availability changed: supported=${status.supported} available=${status.available} enabled=${_enabled.value} running=${_running.value}")
                    if (status.available) {
                        if (_enabled.value && !panicSuspended.get()) restartIfStillEnabled(500)
                    } else if (_running.value) {
                        // Aware went away; tear down cleanly so we can re-attach when it returns.
                        // Note: this does not change the enabled preference.
                        stop()
                    }
                }
            }, filter)
            awareReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register Wi-Fi Aware state receiver: ${e.message}")
        }
    }

    private fun refreshSupportStatus(ctx: Context): WifiAwareSupport.Status {
        val status = WifiAwareSupport.evaluate(ctx)
        _supported.value = status.supported
        _available.value = status.available
        _supportStatus.value = status
        return status
    }

    private fun addBlockedDebugMessage(key: String, message: String) {
        if (lastBlockedReason == key) return
        lastBlockedReason = key
        try {
            com.bitchat.android.diagnostics.DebugSettingsManager.getInstance()
                .addDebugMessage(com.bitchat.android.diagnostics.DebugMessage.SystemMessage(message))
        } catch (_: Exception) { }
    }

    private fun clearBlockedDebugMessage() {
        lastBlockedReason = null
    }

    fun getService(): WifiAwareMeshService? = service
}
