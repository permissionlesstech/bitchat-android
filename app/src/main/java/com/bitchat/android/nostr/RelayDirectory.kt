package com.bitchat.android.nostr

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Loads relay coordinates from assets and provides nearest-relay lookup by geohash.
 */
object RelayDirectory {

    private const val TAG = "RelayDirectory"

    // The source URL matches iOS GeoRelayDirectory. Download timing and parser
    // acceptance can leave clients with different loaded snapshots.
    internal const val ASSET_FILE_URL = "https://raw.githubusercontent.com/permissionlesstech/bitchat/refs/heads/main/relays/online_relays_gps.csv"
    // Download cache of ASSET_FILE_URL above, and the bundled list the weekly job
    // refreshes from it; the file names predate the source's move to online_relays_gps.csv.
    private const val ASSET_FILE = "nostr_relays.csv"
    private const val DOWNLOADED_FILE = "nostr_relays_latest.csv"
    private const val PREFS_NAME = "relay_directory_prefs"
    private const val KEY_LAST_UPDATE_MS = "last_update_ms"
    private const val KEY_SOURCE_URL = "source_url"
    private val ONE_DAY_MS = TimeUnit.DAYS.toMillis(1)

    // Limits follow GeoRelayDirectoryValidationPolicy.live. The directory is unsigned;
    // these checks bound accepted data without authenticating it.
    internal const val MAX_DIRECTORY_BYTES = 512 * 1024
    internal const val MAX_DIRECTORY_ROWS = 5_000
    internal const val MAX_DIRECTORY_ENTRIES = 5_000
    internal const val MIN_REMOTE_ENTRIES = 50
    internal const val MIN_RETAINED_FRACTION = 0.5

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient: OkHttpClient
        get() = com.bitchat.android.net.OkHttpProvider.httpClient()

    data class RelayInfo(
        val url: String,
        val latitude: Double,
        val longitude: Double
    )

    @Volatile
    private var initialized: Boolean = false

    private val relays: MutableList<RelayInfo> = mutableListOf()
    private val relaysLock = Any()

    fun initialize(application: Application) =
        initialize(application, ioScope, System::currentTimeMillis)

    internal fun initialize(application: Application, refreshScope: CoroutineScope, nowMillis: () -> Long) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            try {
                loadInitialDirectory(application, getDownloadedFile(application), getPrefs(application))

                initialized = true

                // One worker refreshes when stale, then sleeps until the next 24h interval
                // or retries with exponential failure backoff.
                startPeriodicRefresh(application, refreshScope, nowMillis)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize RelayDirectory: ${e.message}")
            }
        }
    }

    internal fun loadInitialDirectory(application: Application, downloaded: File, prefs: SharedPreferences) {
        val sourceChanged = invalidateCacheIfSourceChanged(prefs, downloaded)
        val loadedFromDownloaded = if (!sourceChanged && downloaded.exists() && downloaded.canRead()) {
            loadFromFile(downloaded, sourceLabel = "downloaded")
        } else {
            false
        }

        if (!loadedFromDownloaded) {
            loadFromAssets(application)
        }
    }

    /**
     * Return up to nRelays closest relay URLs to the geohash center.
     */
    fun closestRelaysForGeohash(geohash: String, nRelays: Int): List<String> {
        val snapshot = synchronized(relaysLock) { relays.toList() }
        if (snapshot.isEmpty()) return emptyList()
        val center = try {
            val c = com.bitchat.android.geohash.Geohash.decodeToCenter(geohash)
            c
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode geohash")
            return emptyList()
        }

        val (lat, lon) = center
        return closestRelays(snapshot, lat, lon, nRelays)
    }

    // City-level coordinates create distance ties. Break them by endpoint key,
    // following GeoRelayDirectory.closestRelays for the accepted directory rows.
    internal fun closestRelays(entries: List<RelayInfo>, lat: Double, lon: Double, nRelays: Int): List<String> {
        if (entries.isEmpty() || nRelays <= 0) return emptyList()
        return entries
            .map { it to haversineMeters(lat, lon, it.latitude, it.longitude) }
            .sortedWith(compareBy({ it.second }, { it.first.url }))
            .take(nRelays)
            .map { it.first.url }
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val R = 6371000.0 // meters
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = (sin(dLat / 2).pow(2.0) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0))
            .coerceIn(0.0, 1.0)
        val c = 2 * atan2(sqrt(a), sqrt(1.0 - a))
        return R * c
    }

    // ===== Implementation details =====

    private fun getPrefs(application: Application): SharedPreferences =
        application.getSharedPreferences(PREFS_NAME, Application.MODE_PRIVATE)

    /**
     * Returns true when an existing cache has a missing or different source URL.
     * That cache remains ineligible for loading even when deletion returns false.
     * Clearing the timestamp makes the next staleness check eligible to attempt a fetch.
     */
    internal fun invalidateCacheIfSourceChanged(prefs: SharedPreferences, downloaded: File): Boolean {
        if (!downloaded.exists()) return false
        if (prefs.getString(KEY_SOURCE_URL, null) == ASSET_FILE_URL) return false
        val deleted = downloaded.delete()
        prefs.edit { remove(KEY_LAST_UPDATE_MS) }
        Log.i(TAG, "Invalidated cached relay list from a different or unknown source; deleted=$deleted")
        return true
    }

    private fun getDownloadedFile(application: Application): File =
        File(application.filesDir, DOWNLOADED_FILE)

    private fun remainingUntilStaleMs(application: Application, nowMillis: () -> Long): Long {
        val last = getPrefs(application).getLong(KEY_LAST_UPDATE_MS, 0L)
        val elapsed = nowMillis() - last
        return (ONE_DAY_MS - elapsed).coerceAtLeast(0L)
    }

    private fun startPeriodicRefresh(application: Application, refreshScope: CoroutineScope, nowMillis: () -> Long) {
        refreshScope.launch {
            var consecutiveFailures = 0
            while (true) {
                val waitBeforeCheck = remainingUntilStaleMs(application, nowMillis)
                if (waitBeforeCheck > 0L) {
                    delay(waitBeforeCheck)
                }

                val ok = try {
                    // Wait for Tor route if Tor is enabled and still bootstrapping.
                    val tor = com.bitchat.android.net.ArtiTorManager.getInstance()
                    if (tor.currentSocksAddress() != null && !tor.isProxyEnabled()) {
                        tor.awaitSelectedRoute(30_000L)
                    }
                    fetchAndMaybeSwap(application, nowMillis)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Periodic refresh encountered an error: ${e.message}")
                    false
                }

                if (ok) {
                    consecutiveFailures = 0
                } else {
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(6)
                    // Exponential backoff on failure (5m -> 15m -> 45m -> 2h -> 6h)
                    val retryDelayMs = when (consecutiveFailures) {
                        1 -> TimeUnit.MINUTES.toMillis(5)
                        2 -> TimeUnit.MINUTES.toMillis(15)
                        3 -> TimeUnit.MINUTES.toMillis(45)
                        4 -> TimeUnit.HOURS.toMillis(2)
                        else -> TimeUnit.HOURS.toMillis(6)
                    }
                    delay(retryDelayMs)
                }
            }
        }
    }

    private fun fetchAndMaybeSwap(application: Application, nowMillis: () -> Long): Boolean {
        var temporaryDownload: File? = null
        return try {
            val tmpFile = File.createTempFile("relays_", ".csv", application.cacheDir)
            temporaryDownload = tmpFile
            val ok = downloadToFile(ASSET_FILE_URL, tmpFile)
            if (!ok) {
                Log.w(TAG, "Failed to fetch latest relays; keeping current list")
                return false
            }

            if (tmpFile.length() > MAX_DIRECTORY_BYTES.toLong()) {
                Log.w(TAG, "Downloaded relay CSV exceeds $MAX_DIRECTORY_BYTES bytes; keeping current list")
                return false
            }
            // Validation rejection returns before updating loaded entries, the cache
            // file or the update timestamp.
            val bytes = tmpFile.readBytes()
            val baseline = synchronized(relaysLock) { relays.toSet() }
            val parsed = validatedEntries(bytes, MIN_REMOTE_ENTRIES, baseline)
            if (parsed == null) {
                Log.w(TAG, "Downloaded relay CSV failed validation; keeping current list")
                return false
            }

            val dest = getDownloadedFile(application)
            bytes.inputStream().use { input ->
                RelayDirectoryCache.replace(input, dest)
            }

            val hash = bytes.inputStream().use(::streamSha256Hex)
            val entries = parsed.size

            synchronized(relaysLock) {
                relays.clear()
                relays.addAll(parsed)
            }

            getPrefs(application).edit {
                putLong(KEY_LAST_UPDATE_MS, nowMillis())
                putString(KEY_SOURCE_URL, ASSET_FILE_URL)
            }

            Log.i(TAG, "✅ Using downloaded relay list (${dest.absolutePath}), entries=$entries, sha256=$hash, updatedAtMs=${getPrefs(application).getLong(KEY_LAST_UPDATE_MS, 0L)}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch and swap relay list: ${e.message}")
            false
        } finally {
            temporaryDownload?.let { file ->
                if (file.exists() && !file.delete()) {
                    Log.w(TAG, "Could not remove temporary relay download")
                }
            }
        }
    }

    private fun downloadToFile(url: String, dest: File): Boolean {
        return try {
            val req = Request.Builder().url(url).get().build()
            val noRedirectClient = httpClient.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            noRedirectClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "HTTP ${resp.code} when fetching $url")
                    return false
                }
                val body = resp.body
                if (body.contentLength() > MAX_DIRECTORY_BYTES.toLong()) {
                    Log.w(TAG, "Relay CSV content length exceeds $MAX_DIRECTORY_BYTES bytes; aborting")
                    return false
                }
                FileOutputStream(dest).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            total += read
                            if (total > MAX_DIRECTORY_BYTES.toLong()) {
                                Log.w(TAG, "Relay CSV download exceeded $MAX_DIRECTORY_BYTES bytes; aborting")
                                return false
                            }
                            out.write(buf, 0, read)
                        }
                    }
                }
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Download error: ${e.message}")
            false
        }
    }

    private fun loadFromFile(file: File, sourceLabel: String): Boolean {
        return try {
            if (file.length() > MAX_DIRECTORY_BYTES.toLong()) {
                Log.w(TAG, "${sourceLabel} relay CSV exceeds $MAX_DIRECTORY_BYTES bytes; ignoring it")
                return false
            }
            val list = validatedEntries(file.readBytes(), minimumEntries = 1)
            if (list == null) {
                Log.w(TAG, "${sourceLabel} relay CSV failed validation; ignoring it")
                false
            } else {
                synchronized(relaysLock) {
                    relays.clear()
                    relays.addAll(list)
                }
                val hash = fileSha256Hex(file)
                Log.i(TAG, "📄 Loaded ${list.size} relay entries from ${sourceLabel} file (${file.absolutePath}), sha256=$hash")
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed loading ${sourceLabel} relay file: ${e.message}")
            false
        }
    }

    private fun loadFromAssets(application: Application) {
        val list = try {
            val bytes = application.assets.open(ASSET_FILE).use { it.readBytes() }
            validatedEntries(bytes, minimumEntries = 1) ?: run {
                Log.e(TAG, "Bundled asset $ASSET_FILE failed validation")
                emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open asset $ASSET_FILE: ${e.message}")
            emptyList()
        }
        synchronized(relaysLock) {
            relays.clear()
            relays.addAll(list)
        }
        // Compute asset hash for logging
        val hash = try {
            application.assets.open(ASSET_FILE).use { input ->
                streamSha256Hex(input)
            }
        } catch (e: Exception) {
            "error:${e.message}"
        }
        Log.i(TAG, "📦 Loaded ${list.size} relay entries from assets/$ASSET_FILE, sha256=$hash")
    }

    /**
     * Validates a complete directory before it replaces loaded entries. Null
     * means rejection. Downloads also check retention against the loaded rows;
     * bundled and cached startup loads use a one-entry floor without a baseline.
     */
    internal fun validatedEntries(
        data: ByteArray,
        minimumEntries: Int,
        baselineEntries: Set<RelayInfo>? = null
    ): List<RelayInfo>? {
        if (data.isEmpty() || data.size > MAX_DIRECTORY_BYTES) return null
        var text = decodeUtf8Strict(data) ?: return null
        // Kotlin trim treats these separators as whitespace; do not erase invalid CSV padding.
        if (text.any { it in '\u001C'..'\u001F' }) return null
        // Accept one UTF-8 BOM, as in the tested Foundation decoder behavior.
        if (text.startsWith('\uFEFF')) text = text.substring(1)
        if (text.startsWith('\uFEFF')) return null

        val lines = text
            .split('\u000A', '\u000B', '\u000C', '\u000D', '\u0085', '\u2028', '\u2029')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val header = lines.firstOrNull() ?: return null
        if (lines.size - 1 > MAX_DIRECTORY_ROWS) return null

        val headerParts = header.split(",").map { it.trim().lowercase() }
        val supportedHeaders = listOf(
            listOf("relay url", "latitude", "longitude"),
            listOf("relay url", "lat", "lon")
        )
        if (headerParts !in supportedHeaders) return null

        val entriesByHost = LinkedHashMap<String, RelayInfo>()
        for (line in lines.drop(1)) {
            val parts = line.split(",").map { it.trim() }
            if (parts.size != 3) return null
            val host = validatedDirectoryAddress(parts[0]) ?: return null
            val latitude = parseCoordinate(parts[1]) ?: return null
            if (latitude !in -90.0..90.0) return null
            val longitude = parseCoordinate(parts[2]) ?: return null
            if (longitude !in -180.0..180.0) return null

            val entry = RelayInfo(url = "wss://$host", latitude = latitude, longitude = longitude)
            val existing = entriesByHost[host]
            // Conflicting coordinates reject the file. IEEE equality treats
            // signed zero as equal; the later equal row supplies the stored bits.
            if (existing != null && !sameEntry(existing, entry)) {
                return null
            }
            entriesByHost[host] = entry
            if (entriesByHost.size > MAX_DIRECTORY_ENTRIES) return null
        }

        val parsed = entriesByHost.values.toList()
        if (parsed.size < minimumEntries) return null

        if (baselineEntries != null) {
            val required = ceil(baselineEntries.size * MIN_RETAINED_FRACTION).toInt()
            val baselineByUrl = baselineEntries.groupBy { it.url }
            val overlap = parsed.count { p -> baselineByUrl[p.url]?.any { b -> sameEntry(p, b) } == true }
            if (overlap < required) return null
        }

        return parsed.sortedWith(compareBy({ it.url }, { it.latitude }, { it.longitude }))
    }

    private fun isAllowedHostLabelChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in '0'..'9' || ch == '-'

    /**
     * Screens directory addresses and returns the lowercase endpoint key (with
     * non-443 port preserved and port 443 omitted). Follows iOS
     * `GeoRelayDirectory.validatedDirectoryAddress` and
     * `NostrProtocol.isDisallowedRemoteHost` (with minor platform whitespace
     * differences such as U+200B).
     */
    internal fun validatedDirectoryAddress(rawValue: String): String? {
        if (rawValue.any { it in '\u001C'..'\u001F' }) return null
        val value = rawValue.trim()
        if (value.isEmpty()) return null
        // Printable ASCII only (0x20..0x7E) — rejects all non-ASCII and control chars.
        for (ch in value) {
            if (ch.code !in 0x20..0x7E) return null
        }

        var remainder = value
        val schemeIdx = remainder.indexOf("://")
        if (schemeIdx >= 0) {
            val scheme = remainder.substring(0, schemeIdx).lowercase()
            if (scheme != "wss" && scheme != "https") return null
            remainder = remainder.substring(schemeIdx + 3)
        }

        // Reject userinfo, query, fragment, whitespace, and non-root paths.
        if (remainder.endsWith("/")) {
            remainder = remainder.dropLast(1)
        }
        if (remainder.isEmpty() ||
            '/' in remainder ||
            '@' in remainder ||
            '?' in remainder ||
            '#' in remainder ||
            ' ' in remainder
        ) {
            return null
        }

        // Colon splitting requires a digit-only port, which also rejects IPv6 literals.
        val colonIdx = remainder.indexOf(':')
        val hostPart: String
        val port: Int
        if (colonIdx >= 0) {
            hostPart = remainder.substring(0, colonIdx)
            val portPart = remainder.substring(colonIdx + 1)
            if (portPart.isEmpty() || !portPart.all { it in '0'..'9' }) return null
            val parsedPort = portPart.toIntOrNull() ?: return null
            if (parsedPort !in 1..65535) return null
            port = parsedPort
        } else {
            hostPart = remainder
            port = 443
        }

        val host = hostPart.lowercase()
        if (host.isEmpty() ||
            host.length > 253 ||
            host.endsWith(".") ||
            isDisallowedRemoteHost(host)
        ) {
            return null
        }

        val labels = host.split('.')
        if (labels.size < 2 ||
            labels.all { label -> label.all { it in '0'..'9' } } ||
            !labels.all { label ->
                label.length in 1..63 &&
                    label.first() != '-' &&
                    label.last() != '-' &&
                    label.all(::isAllowedHostLabelChar)
            }
        ) {
            return null
        }

        return if (port == 443) host else "$host:$port"
    }

    /**
     * Rejects local/special-use hostnames and non-global legacy IPv4 literals
     * (hex/octal/integer/short forms) reachable from `validatedDirectoryAddress`.
     * IPv6 literals and trailing dots are rejected earlier by colon/port and DNS
     * label checks in `validatedDirectoryAddress`.
     */
    internal fun isDisallowedRemoteHost(rawHost: String): Boolean {
        val host = rawHost.lowercase()
        if (host.isEmpty() ||
            host.endsWith(".") ||
            host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal") ||
            host.endsWith(".home.arpa")
        ) {
            return true
        }
        return parseLegacyIPv4(host)?.let(::isNonGlobalIPv4) == true
    }

    private fun parseLegacyIPv4(host: String): UInt? {
        val parts = host.split('.')
        if (parts.size !in 1..4) return null
        val values = ArrayList<ULong>(parts.size)
        for (part in parts) {
            if (part.isEmpty()) return null
            val parsed: ULong? = when {
                part.startsWith("0x") || part.startsWith("0X") -> {
                    val hex = part.substring(2)
                    if (hex.isEmpty() || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                        null
                    } else {
                        hex.toULongOrNull(16)
                    }
                }
                part.length > 1 && part[0] == '0' -> {
                    val oct = part.substring(1)
                    if (!oct.all { it in '0'..'7' }) null else oct.toULongOrNull(8)
                }
                else -> {
                    if (!part.all { it in '0'..'9' }) null else part.toULongOrNull(10)
                }
            }
            if (parsed == null) return null
            values.add(parsed)
        }
        return when (values.size) {
            1 -> if (values[0] <= 0xFFFF_FFFFUL) values[0].toUInt() else null
            2 -> if (values[0] <= 0xFFUL && values[1] <= 0x00FF_FFFFUL) {
                (values[0].toUInt() shl 24) or values[1].toUInt()
            } else null
            3 -> if (values[0] <= 0xFFUL && values[1] <= 0xFFUL && values[2] <= 0xFFFFUL) {
                (values[0].toUInt() shl 24) or (values[1].toUInt() shl 16) or values[2].toUInt()
            } else null
            4 -> if (values.all { it <= 0xFFUL }) {
                (values[0].toUInt() shl 24) or
                    (values[1].toUInt() shl 16) or
                    (values[2].toUInt() shl 8) or
                    values[3].toUInt()
            } else null
            else -> null
        }
    }

    private fun isNonGlobalIPv4(ip: UInt): Boolean {
        val a = (ip shr 24) and 0xFFu
        val b = (ip shr 16) and 0xFFu
        val c = (ip shr 8) and 0xFFu
        if (a == 0u || a == 10u || a == 127u) return true
        if (a == 100u && b in 64u..127u) return true             // 100.64.0.0/10 CGNAT
        if (a == 169u && b == 254u) return true                  // 169.254.0.0/16 link-local / metadata
        if (a == 172u && b in 16u..31u) return true              // 172.16.0.0/12 private
        if (a == 192u && b == 0u && (c == 0u || c == 2u)) return true // 192.0.0.0/24, 192.0.2.0/24
        if (a == 192u && b == 168u) return true                  // 192.168.0.0/16 private
        if (a == 198u && (b == 18u || b == 19u)) return true     // 198.18.0.0/15 benchmark
        if (a == 198u && b == 51u && c == 100u) return true      // 198.51.100.0/24 TEST-NET-2
        if (a == 203u && b == 0u && c == 113u) return true       // 203.0.113.0/24 TEST-NET-3
        if (a >= 224u) return true                               // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved
        return false
    }

    // IEEE equality on the coordinates: -0.0 equals 0.0 here, as it does in the
    // Swift Entry's ==, where equals() would call them different.
    private fun sameEntry(a: RelayInfo, b: RelayInfo): Boolean =
        a.url == b.url && a.latitude == b.latitude && a.longitude == b.longitude

    // iOS String(data:encoding:.utf8) fails on invalid UTF-8 where Kotlin's
    // String(bytes) substitutes replacement characters. Decode strictly so both
    // platforms reject invalid UTF-8.
    private fun decodeUtf8Strict(data: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(data))
            .toString()
    } catch (_: Exception) {
        null
    }

    // Java accepts type suffixes after decimal numbers and hex exponents, and
    // Double.parseDouble strips ASCII control chars <= 0x20. Require printable
    // non-space ASCII first so control chars cannot sneak in or bypass suffix
    // checks. Without an exponent, d/f can be hex mantissa digits; append p0
    // for unsuffixed hex literals such as 0x10, accepted by Swift.
    private fun parseCoordinate(raw: String): Double? {
        if (raw.isEmpty() || raw.any { it.code !in 0x21..0x7E }) return null
        val body = raw.removePrefix("+").removePrefix("-")
        val isHex = body.startsWith("0x") || body.startsWith("0X")
        val hasExponent = raw.contains('p') || raw.contains('P')
        if (!isHex || hasExponent) {
            val last = raw.last()
            if (last == 'f' || last == 'F' || last == 'd' || last == 'D') return null
        }
        val candidate = if (isHex && !hasExponent) raw + "p0" else raw
        val value = candidate.toDoubleOrNull() ?: return null
        return if (value.isFinite()) value else null
    }

    private fun fileSha256Hex(file: File): String = try {
        FileInputStream(file).use { input ->
            streamSha256Hex(input)
        }
    } catch (_: Exception) { "error" }

    private fun streamSha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        var read: Int
        while (true) {
            read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
        val bytes = digest.digest()
        return bytes.joinToString("") { b ->
            val v = b.toInt() and 0xff
            val s = Integer.toHexString(v)
            if (s.length == 1) "0$s" else s
        }
    }
}
