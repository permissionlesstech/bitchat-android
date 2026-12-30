package com.bitchat.android.net

import android.app.Application
import android.os.SystemClock
import android.util.Log
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

/**
 * Tor provider implementation using custom-built Arti (Tor-in-Rust).
 *
 * This singleton provides Tor anonymity features using a custom Arti build
 * compiled with 16KB page size support for Google Play compliance.
 *
 * Based on the original TorManager implementation.
 */
class ArtiTorManager internal constructor(
    private val appScope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val proxyFactory: (Application, Int, ArtiLogListener) -> ArtiProxy =
        { application, socksPort, logListener ->
            ArtiProxy.Builder(application)
                .setSocksPort(socksPort)
                .setDnsPort(socksPort + 1)
                .setLogListener(logListener)
                .build()
        },
    private val backgroundStateProvider: (Application) -> Flow<Boolean> = { application ->
        defaultBackgroundProvider.isBackground(application)
    },
    backgroundDormantDelayMs: Long = BACKGROUND_DORMANT_DELAY_MS,
    private val networkAvailabilityProvider: (Application) -> Flow<Boolean> = ::networkAvailability
) {
    enum class TorState {
        OFF,
        STARTING,
        BOOTSTRAPPING,
        RUNNING,
        STOPPING,
        ERROR
    }

    data class TorStatus(
        val mode: TorMode = TorMode.OFF,
        val running: Boolean = false,
        val bootstrapPercent: Int = 0,
        val state: TorState = TorState.OFF,
        val socksPort: Int? = null,
        val circuits: TorCircuits = TorCircuits(),
        val networkAvailable: Boolean = true
    ) {
        /**
         * Whether the SOCKS port accepts connections. It does so even while the circuits are
         * failing, because only a new attempt can show that Tor has recovered.
         */
        val isProxyReady: Boolean
            get() = mode != TorMode.OFF && running && bootstrapPercent >= 100 &&
                state == TorState.RUNNING

        /** Whether Tor may be shown to the user as connected. */
        val isConnected: Boolean
            get() = isProxyReady && networkAvailable &&
                circuits.health != TorCircuitHealth.FAILING
    }

    companion object {
        private const val TAG = "ArtiTorManager"
        internal const val DEFAULT_SOCKS_PORT = 9060
        internal const val INACTIVITY_TIMEOUT_MS = 5_000L
        internal const val MAX_BIND_ATTEMPTS = 5
        internal const val FIRST_START_RETRY_MS = 2_000L
        internal const val MAX_START_RETRY_MS = 5 * 60_000L
        internal const val BACKGROUND_DORMANT_DELAY_MS = 15_000L

        // Unbindable loopback address (port 0) used whenever Tor routing must fail closed
        // (before initialization, after failed initialization, or during process shutdown).
        internal val FAIL_CLOSED_SOCKS_ADDRESS: InetSocketAddress =
            InetSocketAddress(InetAddress.getLoopbackAddress(), 0)

        @Volatile
        private var defaultBackgroundProvider: TorAppBackground = TorAppBackground { flowOf(false) }

        fun setAppBackgroundProvider(provider: TorAppBackground) {
            defaultBackgroundProvider = provider
        }

        @Volatile
        private var INSTANCE: ArtiTorManager? = null

        fun getInstance(): ArtiTorManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ArtiTorManager().also { INSTANCE = it }
            }
        }
    }

    private val route = TorRouteChanges()

    /** Emits after every Tor route change and OkHttp client reset. */
    val routeChanges: SharedFlow<Unit> = route.events

    /** Monotonic epoch incremented synchronously before [routeChanges] emits. */
    fun routeGeneration(): Long = route.generation.value

    @Volatile
    private var initialized = false
    @Volatile
    private var shuttingDown = false
    @Volatile
    private var socksAddr: InetSocketAddress? = null
    @Volatile
    private var artiProxy: ArtiProxy? = null
    @Volatile
    private var artiProxyPort: Int = DEFAULT_SOCKS_PORT
    @Volatile
    private var lastMode: TorMode = TorMode.OFF
    private val applyMutex = Mutex()
    @Volatile
    private var desiredMode: TorMode = TorMode.ON
    @Volatile
    private var currentSocksPort: Int = DEFAULT_SOCKS_PORT
    @Volatile
    private var lastLogTime = AtomicLong(0L)
    @Volatile
    private var bindRetryAttempts = 0
    private var networkResetJob: Job? = null

    /** Counts the starts. A request to restart applies only to the start that gave rise to it. */
    @Volatile
    private var startNumber = 0
    private var currentApplication: Application? = null

    @Volatile
    private var lifecycleState: ArtiLifecycleState = ArtiLifecycleState.STOPPED

    private val status = TorStatusPublisher()
    val statusFlow: StateFlow<TorStatus> = status.flow

    /** Recent Arti output, shown only in the debug screen. */
    val log = TorLog()

    internal var circuitHealthClock: () -> Long = { SystemClock.elapsedRealtime() }

    private val circuits = TorCircuitMonitor(status, clock = { circuitHealthClock() })
    private val dormancy = ArtiDormancyController(
        scope = appScope,
        backgroundDormantDelayMs = backgroundDormantDelayMs,
        currentProxy = { artiProxy },
        isProxyEnabled = ::isProxyEnabled
    )
    private val bootstrapWatchdog = ArtiBootstrapWatchdog(
        scope = appScope,
        status = status,
        lastLogTime = lastLogTime,
        lifecycleState = { lifecycleState },
        startNumber = { startNumber },
        launchRestart = ::launchRestart
    )
    private val startRetry = ArtiStartRetry(
        scope = appScope,
        startNumber = { startNumber },
        launchRestart = ::launchRestart
    )

    private val artiLogListener = ArtiLogListener { logLine ->
        val text = logLine ?: return@ArtiLogListener
        val s = text
        lastLogTime.set(System.currentTimeMillis())
        log.append(s)
        val current = status.current
        val alreadyRunning = current.state == TorState.RUNNING && current.bootstrapPercent >= 100
        handleArtiLogLine(s, alreadyRunning)
        if (!alreadyRunning) {
            bootstrapWatchdog.arm()
        }
    }

    /** Whether callers can connect through the SOCKS port, see [TorStatus.isProxyReady]. */
    fun isProxyEnabled(): Boolean =
        !shuttingDown && socksAddr != null && status.current.isProxyReady

    fun init(application: Application) {
        if (initialized || shuttingDown) return
        synchronized(this) {
            if (initialized || shuttingDown) return
            currentApplication = application
            TorPreferenceManager.init(application)

            val savedMode = TorPreferenceManager.get(application)
            artiProxy = buildArtiProxy(application)
            if (savedMode == TorMode.ON) {
                if (currentSocksPort < DEFAULT_SOCKS_PORT) {
                    currentSocksPort = DEFAULT_SOCKS_PORT
                }
                socksAddr = InetSocketAddress("127.0.0.1", currentSocksPort)
                desiredMode = TorMode.ON
            } else {
                socksAddr = null
                desiredMode = TorMode.OFF
            }
            initialized = true
            route.resetNetworkConnections()
            appScope.launch {
                applyMode(application, savedMode)
            }

            appScope.launch {
                TorPreferenceManager.modeFlow.collect { mode ->
                    applyMode(application, mode)
                }
            }

            appScope.launch {
                backgroundStateProvider(application).collect { inBackground ->
                    onAppBackgroundStateChanged(inBackground)
                }
            }

            appScope.launch {
                networkAvailabilityProvider(application).collect(::onNetworkAvailabilityChanged)
            }
        }
    }

    internal fun onNetworkAvailabilityChanged(available: Boolean) {
        val wasAvailable = status.current.networkAvailable
        status.update { it.copy(networkAvailable = available) }
        if (available) {
            if (!wasAvailable) retryFailedStartNow()
        } else {
            circuits.onNetworkLost()
        }
    }

    internal fun onAppBackgroundStateChanged(inBackground: Boolean) =
        dormancy.onAppBackgroundStateChanged(inBackground)

    fun currentSocksAddress(): InetSocketAddress? {
        if (shuttingDown) return FAIL_CLOSED_SOCKS_ADDRESS
        if (desiredMode == TorMode.ON) {
            return socksAddr ?: FAIL_CLOSED_SOCKS_ADDRESS
        }
        return socksAddr
    }

    /**
     * Wait until the currently selected HTTP route can be used.
     *
     * When Tor mode is enabled (or before initialization resolves the preference),
     * [currentSocksAddress] publishes a loopback SOCKS address so clients fail closed
     * instead of leaking traffic directly. Callers that initiate one-shot HTTP work
     * should wait here rather than repeatedly connecting to a SOCKS port that is not
     * listening yet.
     */
    suspend fun awaitSelectedRoute(timeoutMs: Long): Boolean {
        if (shuttingDown) return false
        if (currentSocksAddress() == null || isProxyEnabled()) return true

        return withTimeoutOrNull(timeoutMs) {
            merge(statusFlow, route.generation).first {
                shuttingDown || currentSocksAddress() == null || isProxyEnabled()
            }
            !shuttingDown
        } ?: false
    }

    /**
     * Stops Arti for process exit while keeping HTTP and WebSocket routing fail-closed
     * until the process terminates, so in-flight callers cannot switch to direct connections.
     */
    suspend fun shutdownForExit() {
        shuttingDown = true
        socksAddr = FAIL_CLOSED_SOCKS_ADDRESS
        status.publishNotRunning(TorState.STOPPING)
        route.resetNetworkConnections()
        applyMutex.withLock {
            try {
                lifecycleState = ArtiLifecycleState.STOPPING
                stopArtiInternal()
                socksAddr = FAIL_CLOSED_SOCKS_ADDRESS
                status.publishNotRunning(TorState.OFF)
                lifecycleState = ArtiLifecycleState.STOPPED
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop Arti during shutdown: ${e.message}")
            }
        }
    }

    suspend fun applyMode(application: Application, mode: TorMode) {
        applyMutex.withLock {
            try {
                if (shuttingDown) return
                desiredMode = mode
                lastMode = mode
                val s = status.current
                if (mode == s.mode && mode != TorMode.OFF &&
                    (lifecycleState.isUp || lifecycleState == ArtiLifecycleState.FAILED)
                ) {
                    return
                }
                circuits.reset()
                when (mode) {
                    TorMode.OFF -> {
                        Log.i(TAG, "applyMode: OFF -> stopping tor")
                        lifecycleState = ArtiLifecycleState.STOPPING
                        status.publishNotRunning(TorState.STOPPING, mode = TorMode.OFF)
                        stopArti()
                        if (shuttingDown) return
                        socksAddr = null
                        status.publishNotRunning(TorState.OFF, mode = TorMode.OFF)
                        currentSocksPort = DEFAULT_SOCKS_PORT
                        bindRetryAttempts = 0
                        lifecycleState = ArtiLifecycleState.STOPPED
                        route.resetNetworkConnections()
                    }

                    TorMode.ON -> {
                        Log.i(TAG, "applyMode: ON -> starting arti")
                        if (currentSocksPort < DEFAULT_SOCKS_PORT) {
                            currentSocksPort = DEFAULT_SOCKS_PORT
                        }
                        bindRetryAttempts = 0
                        startRetry.resetDelay()
                        lifecycleState = ArtiLifecycleState.STARTING
                        socksAddr = InetSocketAddress("127.0.0.1", currentSocksPort)
                        status.publishNotRunning(
                            state = TorState.STARTING,
                            socksPort = currentSocksPort,
                            mode = TorMode.ON
                        )
                        route.resetNetworkConnections()
                        startArti(application)
                        launchPostBootstrapNetworkReset("Tor ON")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to apply Arti mode: ${e.message}")
            }
        }
    }

    /**
     * Wait for Tor bootstrap to reach RUNNING, then republish [socksAddr] and reset clients
     * strictly under [applyMutex] so a concurrent `applyMode(TorMode.OFF)` can never be
     * overwritten by a finishing startup or automatic restart. Call only while holding
     * [applyMutex]. It replaces the wait for an earlier start, so clients are reset once.
     */
    private fun launchPostBootstrapNetworkReset(reason: String) {
        networkResetJob?.cancel()
        networkResetJob = appScope.launch {
            status.awaitBootstrapEnd()
            applyMutex.withLock {
                if (
                    !shuttingDown &&
                    desiredMode == TorMode.ON &&
                    lifecycleState == ArtiLifecycleState.RUNNING &&
                    status.current.running &&
                    status.current.state == TorState.RUNNING
                ) {
                    socksAddr = InetSocketAddress("127.0.0.1", currentSocksPort)
                    status.update { it.copy(socksPort = currentSocksPort) }
                    Log.i(TAG, "$reason: proxy set to $socksAddr")
                    route.resetNetworkConnections()
                }
            }
        }
    }

    /**
     * Starts Arti, stopping it first if it runs. Call only while holding [applyMutex].
     *
     * The new status is published before the old port closes, so nobody is sent to a closed port.
     * Until that port is closed the lifecycle is STOPPING, so the last output of the previous run is
     * not mistaken for progress of the new one.
     */
    private fun startArti(application: Application) {
        if (shuttingDown) return
        startNumber++
        lifecycleState = ArtiLifecycleState.STOPPING
        status.update {
            it.copy(running = true, bootstrapPercent = 0, state = TorState.STARTING)
        }
        stopArtiInternal()
        lifecycleState = ArtiLifecycleState.STARTING
        try {
            proxyForCurrentPort(application).start()
            lastLogTime.set(System.currentTimeMillis())
            startRetry.resetDelay()
            bindRetryAttempts = 0
            lifecycleState = ArtiLifecycleState.RUNNING
            bootstrapWatchdog.arm()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (shuttingDown) return
            Log.e(TAG, "Error starting Arti on port $currentSocksPort: ${e.message}")
            if (isBindError(e) && bindRetryAttempts < MAX_BIND_ATTEMPTS) {
                bindRetryAttempts++
                moveToSocksPort(currentSocksPort + 1)
                Log.w(TAG, "Port bind failed (attempt $bindRetryAttempts/$MAX_BIND_ATTEMPTS), retrying with port $currentSocksPort")
                startArti(application)
            } else {
                if (bindRetryAttempts > 0) {
                    // Every port was taken. Begin with the usual one again next time.
                    bindRetryAttempts = 0
                    moveToSocksPort(DEFAULT_SOCKS_PORT)
                }
                lifecycleState = ArtiLifecycleState.FAILED
                status.update {
                    it.copy(running = false, bootstrapPercent = 0, state = TorState.ERROR)
                }
                startRetry.schedule()
            }
        }
    }

    private fun moveToSocksPort(port: Int) {
        currentSocksPort = port
        socksAddr = InetSocketAddress("127.0.0.1", port)
        status.update { it.copy(socksPort = port) }
        route.resetNetworkConnections()
    }

    private fun buildArtiProxy(application: Application): ArtiProxy {
        val port = currentSocksPort
        return proxyFactory(application, port, artiLogListener).also { artiProxyPort = port }
    }

    /**
     * ArtiProxy fixes its ports at construction, so it must be rebuilt whenever
     * [currentSocksPort] moves or Tor would bind a different port than [socksAddr].
     * Call only after the previous proxy has been stopped.
     */
    private fun proxyForCurrentPort(application: Application): ArtiProxy {
        artiProxy?.takeIf { artiProxyPort == currentSocksPort }?.let { return it }
        return buildArtiProxy(application).also { artiProxy = it }
    }

    private fun isBindError(exception: Exception): Boolean {
        val message = exception.message?.lowercase() ?: ""
        return message.contains("bind") ||
                message.contains("address already in use") ||
                message.contains("port") && message.contains("use") ||
                message.contains("permission denied") && message.contains("port") ||
                message.contains("could not bind")
    }

    private fun stopArtiInternal() {
        try {
            dormancy.onProxyStopping()
            val proxy = artiProxy
            if (proxy != null) {
                try {
                    proxy.stop()
                } catch (_: Throwable) {
                }
            }
            circuits.onProxyStopped()
            bootstrapWatchdog.stop()
            startRetry.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping Arti: ${e.message}")
        }
    }

    private fun stopArti() {
        stopArtiInternal()
        socksAddr = null
        status.publishNotRunning(TorState.STOPPING)
    }

    /**
     * Starts Arti again in its own coroutine if [isStillNeeded]. The watchdog and retry jobs ask for
     * this, and stopping Arti cancels both jobs, so a restart running inside either would cancel
     * itself. Holding [applyMutex] serializes it with mode changes, so turning Tor off always ends
     * with Arti stopped, and lets [isStillNeeded] see the result of any start that came first.
     */
    private fun launchRestart(isStillNeeded: () -> Boolean) {
        val application = currentApplication ?: return
        appScope.launch {
            applyMutex.withLock {
                if (!shuttingDown && desiredMode == TorMode.ON && isStillNeeded()) {
                    Log.i(TAG, "Restarting Arti")
                    startArti(application)
                    launchPostBootstrapNetworkReset("Tor restarted")
                }
            }
        }
    }

    /** The reason for a failed start may be gone with the previous network. */
    private fun retryFailedStartNow() = launchRestart {
        val failed = lifecycleState == ArtiLifecycleState.FAILED
        if (failed) startRetry.resetDelay()
        failed
    }

    private fun onConnectOutcome(reported: TorConnectOutcome) {
        val current = startNumber
        if (circuits.onOutcome(reported)) {
            Log.w(TAG, "Tor circuits still failing; restarting Arti to clear its guard backoff")
            launchRestart { startNumber == current }
        }
    }

    private fun handleArtiLogLine(s: String, alreadyRunning: Boolean = false) {
        // Output of a run that is being stopped says nothing about the next one.
        if (!lifecycleState.isUp) return
        when (val event = ArtiLogParser.parse(s)) {
            is ArtiLogEvent.ConnectStarted -> circuits.onStarted(event.destination)
            is ArtiLogEvent.ConnectEnded -> onConnectOutcome(event.outcome)
            ArtiLogEvent.StateFilesLocked -> status.update { it.copy(state = TorState.ERROR) }

            ArtiLogEvent.SocksOpen -> if (!alreadyRunning) {
                publishProgress { it.copy(bootstrapPercent = 75, state = TorState.BOOTSTRAPPING) }
                bootstrapWatchdog.arm()
            }

            ArtiLogEvent.GuardUsable -> if (!alreadyRunning) {
                publishProgress {
                    it.copy(state = TorState.RUNNING, bootstrapPercent = 100, running = true)
                }
                bootstrapWatchdog.stop()
                dormancy.syncDormantMode()
            }

            null -> Unit
        }
    }

    /**
     * Checks the lifecycle again as part of the update. A stop changes the lifecycle first and the
     * status second, so a line that arrives during a stop cannot overwrite its status.
     */
    private fun publishProgress(progress: (TorStatus) -> TorStatus) =
        status.update { if (lifecycleState.isUp) progress(it) else it }

    /**
     * Opens a stream to [host] through Tor and closes it again. The caller learns nothing from it;
     * Arti reports how it went, which updates [TorStatus.circuits].
     */
    suspend fun tryCircuit(host: String, port: Int) {
        if (!isProxyEnabled()) return
        val socks = currentSocksAddress() ?: return
        openStream(socks, host, port)
    }

    internal suspend fun openStream(socks: InetSocketAddress, host: String, port: Int) =
        TorStreamProbe.open(socks, host, port)

    fun isTorAvailable(): Boolean = true
}
