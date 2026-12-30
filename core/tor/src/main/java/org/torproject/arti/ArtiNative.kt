package org.torproject.arti

import info.guardianproject.arti.ArtiLogListener

/**
 * JNI wrapper for custom-built Arti (Tor implementation in Rust)
 *
 * This class provides native bindings to libarti_android.so compiled from
 * the latest Arti source with rustls (no OpenSSL dependency).
 *
 * Features:
 * - Latest Arti v1.7.0 code
 * - 16KB page size support (Google Play Nov 2025 ready)
 * - Onion service client support
 * - Pure Rust TLS (rustls)
 */
object ArtiNative {

    init {
        System.loadLibrary("arti_android")
    }

    /**
     * Get Arti version string
     * @return Version string from native library
     */
    external fun getVersion(): String

    /**
     * Set log callback for Arti logs
     * @param callback Callback object with onLogLine(String?) method
     */
    external fun setLogCallback(callback: ArtiLogListener)

    /**
     * Initialize Arti runtime
     * @param dataDir Directory for Arti state/cache
     * @return 0 on success, error code otherwise
     */
    external fun initialize(dataDir: String): Int

    /**
     * Start authenticated loopback SOCKS5 proxy on specified port (0 for kernel-assigned ephemeral port).
     * @param port Port number for SOCKS proxy (0..65535)
     * @param authSecret Per-launch RFC 1929 password required from local clients (1..255 UTF-8 bytes)
     * @return Bound TCP port (1..65535) on success, negative error code otherwise
     */
    external fun startSocksProxy(port: Int, authSecret: String): Int

    /**
     * Toggle Arti's dormant power-saving mode (`DormantMode::Soft` when true,
     * `DormantMode::Normal` when false).
     *
     * In soft-dormant mode Arti suspends background periodic tasks (preemptive circuits,
     * directory refreshes, and channel padding) while keeping the SOCKS listener active;
     * any new Tor connection wakes it automatically.
     *
     * @param dormant true to enter soft-dormant mode, false to return to normal mode
     * @return 0 on success, -1 if Arti client is not initialized
     */
    external fun setDormant(dormant: Boolean): Int

    /**
     * Stop Arti and cleanup
     * @return 0 on success, error code otherwise
     */
    external fun stop(): Int
}