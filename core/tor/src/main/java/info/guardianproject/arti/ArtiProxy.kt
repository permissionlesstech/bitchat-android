package info.guardianproject.arti

import android.app.Application
import android.util.Log
import org.torproject.arti.ArtiNative
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Arti Tor proxy implementation compatible with Guardian Project API.
 *
 * This class provides a wrapper around the custom-built Arti native library,
 * maintaining API compatibility with Guardian Project's arti-mobile-ex library.
 *
 * Usage:
 * ```
 * val proxy = ArtiProxy.Builder(application)
 *     .setSocksPort(0)
 *     .setLogListener { logLine -> Log.i("Arti", logLine ?: "") }
 *     .build()
 *
 * proxy.start()
 * // ... use proxy ...
 * proxy.stop()
 * ```
 */
class ArtiProxy private constructor(
    private val application: Application,
    private val socksPort: Int,
    private val dnsPort: Int,
    private val logListener: ArtiLogListener?
) {
    companion object {
        private const val TAG = "ArtiProxy"
        private const val MAX_CAPTURED_INIT_LOGS = 256
        private const val AUTH_SECRET_BYTES = 32
        private val secureRandom = SecureRandom()
        private val initLock = Any()

        private fun generateAuthSecret(): String {
            val bytes = ByteArray(AUTH_SECRET_BYTES)
            secureRandom.nextBytes(bytes)
            return bytes.toHexString()
        }
    }

    @Volatile
    private var isRunning = false

    @Volatile
    var boundSocksPort: Int = 0
        private set

    @Volatile
    internal var activeAuthSecret: String? = null
        private set

    /**
     * Start the Arti Tor proxy.
     *
     * This method:
     * 1. Registers log callback
     * 2. Initializes Arti runtime with data directory
     * 3. Starts authenticated SOCKS5 proxy on configured port (or ephemeral port when 0)
     *
     * @throws ArtiException if initialization or startup fails
     */
    fun start() {
        if (isRunning) {
            Log.w(TAG, "Arti already running")
            return
        }

        try {
            val dataDir = getDataDirectory()
            Log.i(TAG, "Initializing Arti")

            val initResult = initializeAllowingGuardRecovery(dataDir)
            if (initResult != 0) {
                throw ArtiException("Failed to initialize Arti: error code $initResult")
            }

            if (socksPort > 0) {
                val dnsSuffix = if (dnsPort > 0) " (DNS port: $dnsPort)" else ""
                Log.i(TAG, "Starting SOCKS proxy on port $socksPort$dnsSuffix")
            } else {
                Log.i(TAG, "Starting SOCKS proxy on ephemeral loopback port")
            }
            val secret = generateAuthSecret()
            val startResult = ArtiNative.startSocksProxy(socksPort, secret)
            if (startResult in 1..65535) {
                boundSocksPort = startResult
                activeAuthSecret = secret
                isRunning = true
                Log.i(TAG, "Arti started successfully on port $startResult")
            } else {
                boundSocksPort = 0
                activeAuthSecret = null
                // Put the already-initialized resident TorClient into DormantMode::Soft so a
                // failed startup never leaves background Tor tasks awake.
                runCatching { ArtiNative.stop() }
                when (startResult) {
                    -1 -> throw ArtiException("Arti client not initialized")
                    -2 -> throw ArtiException("Tokio runtime not initialized")
                    -3 -> throw ArtiException("Failed to bind SOCKS proxy to port $socksPort (port already in use)")
                    -4 -> throw ArtiException("Invalid SOCKS proxy port or authentication secret")
                    else -> throw ArtiException("Failed to start SOCKS proxy: error code $startResult")
                }
            }
        } catch (e: Exception) {
            if (!isRunning) {
                boundSocksPort = 0
                activeAuthSecret = null
            }
            Log.e(TAG, "Failed to start Arti", e)
            if (e is ArtiException) {
                throw e
            } else {
                throw ArtiException("Failed to start Arti: ${e.message}", e)
            }
        }
    }

    /**
     * Toggle Arti's soft-dormant power-saving mode.
     *
     * Entering soft-dormant mode suspends Arti's background periodic tasks (preemptive circuit
     * building, directory refreshes, channel keepalive padding) while leaving the SOCKS listener
     * ready to wake automatically on the next connection.
     */
    fun setDormant(dormant: Boolean) {
        if (!isRunning) {
            return
        }

        try {
            val result = ArtiNative.setDormant(dormant)
            if (result != 0) {
                Log.w(TAG, "setDormant($dormant) returned error code: $result")
            } else {
                Log.d(TAG, "Arti dormant mode set to ${if (dormant) "Soft" else "Normal"}")
            }
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "Native setDormant unavailable: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Error setting Arti dormant mode: ${e.message}")
        }
    }

    /**
     * Stop the Arti Tor proxy.
     *
     * This method gracefully shuts down the Tor client and SOCKS proxy.
     */
    fun stop() {
        boundSocksPort = 0
        activeAuthSecret = null
        if (!isRunning) {
            Log.w(TAG, "Arti not running")
            return
        }

        try {
            Log.i(TAG, "Stopping Arti...")
            val stopResult = ArtiNative.stop()
            if (stopResult != 0) {
                Log.w(TAG, "Stop returned error code: $stopResult")
            }
            Log.i(TAG, "Arti stopped successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping Arti", e)
        } finally {
            isRunning = false
        }
    }

    /**
     * Native init logs the anyhow chain (including `guards.json`) before it
     * returns -3. On that specific failure, quarantine the guard file and try
     * once more. Other init failures are left alone so a network error cannot
     * wipe Tor state.
     */
    internal fun initializeAllowingGuardRecovery(
        dataDir: File,
        setLogCallback: (ArtiLogListener) -> Unit = { ArtiNative.setLogCallback(it) },
        initializeNative: (String) -> Int = { ArtiNative.initialize(it) },
        quarantineGuardsFile: (File) -> File? = { ArtiGuardStateRecovery.quarantineGuardsFile(it) }
    ): Int = synchronized(initLock) {
        val initLogs = mutableListOf<String>()
        val capturing = AtomicBoolean(true)
        val finalListener = logListener ?: ArtiLogListener {}
        var callbackRestored = false

        setLogCallback(ArtiLogListener { line ->
            if (capturing.get() && !line.isNullOrEmpty()) {
                synchronized(initLogs) {
                    if (initLogs.size < MAX_CAPTURED_INIT_LOGS) {
                        initLogs.add(line)
                    }
                }
            }
            logListener?.onLogLine(line)
        })

        try {
            val first = initializeNative(dataDir.absolutePath)
            capturing.set(false)
            if (first != -3) return first
            val capturedLogs = synchronized(initLogs) { initLogs.toList() }
            if (!ArtiGuardStateRecovery.isCorruptPersistentGuardState(capturedLogs)) return first

            val quarantined = quarantineGuardsFile(dataDir)
            if (quarantined == null) {
                Log.w(TAG, "Arti reported corrupt guard state but guards.json could not be moved")
                return first
            }

            Log.w(TAG, "Quarantined corrupt Arti guard state as ${quarantined.name}; retrying init")
            setLogCallback(finalListener)
            callbackRestored = true
            return initializeNative(dataDir.absolutePath)
        } finally {
            capturing.set(false)
            if (!callbackRestored) {
                runCatching { setLogCallback(finalListener) }
            }
        }
    }

    /**
     * Get or create Arti data directory.
     *
     * Directory structure:
     * - {app_data}/arti/cache - Tor directory cache
     * - {app_data}/arti/state - Tor persistent state
     */
    private fun getDataDirectory(): File {
        val artiDir = File(application.filesDir, "arti")
        if (!artiDir.exists()) {
            artiDir.mkdirs()
        }

        File(artiDir, "cache").apply { if (!exists()) mkdirs() }
        File(artiDir, "state").apply { if (!exists()) mkdirs() }

        return artiDir
    }

    /**
     * Builder for ArtiProxy instances.
     *
     * Provides fluent API for configuring proxy settings before creation.
     */
    class Builder(private val application: Application) {
        private var socksPort: Int = 0
        private var dnsPort: Int = 0
        private var logListener: ArtiLogListener? = null

        /**
         * Set SOCKS proxy port.
         * @param port Port number (default: 0 for kernel-assigned ephemeral loopback port)
         * @return this Builder for chaining
         */
        fun setSocksPort(port: Int) = apply {
            this.socksPort = port
        }

        /**
         * Set DNS port.
         * @param port Port number (default: 0)
         * @return this Builder for chaining
         */
        fun setDnsPort(port: Int) = apply {
            this.dnsPort = port
        }

        /**
         * Set log listener for Arti log messages.
         * @param listener Callback for log lines
         * @return this Builder for chaining
         */
        fun setLogListener(listener: ArtiLogListener) = apply {
            this.logListener = listener
        }

        /**
         * Build and return the configured ArtiProxy instance.
         * @return Configured ArtiProxy (not yet started)
         */
        fun build(): ArtiProxy {
            return ArtiProxy(application, socksPort, dnsPort, logListener)
        }
    }
}
