package com.bitchat.android.cashu

import android.content.Context
import com.bitchat.android.BuildConfig
import com.bitchat.android.net.OkHttpProvider
import okhttp3.Request
import org.json.JSONObject
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/** Keep these policy values aligned with CashuTrust.swift and the shared vectors. */
object CashuTrust {
    const val MAX_OFFLINE_MS = 7L * 24 * 60 * 60 * 1000
    const val CHALLENGE_MS = 120_000L
    /** Most ecash held on evidence alone (received attested, not yet swapped at the mint). */
    const val OFFLINE_CEILING = 5_000L

    /** The verification policy. Only a debug build can relax it, for test devices (see CashuDebugReceiver). */
    fun policy(context: Context) = CashuAttestationVerifier.Policy(
        development = BuildConfig.DEBUG && context.getSharedPreferences("cashu_debug", Context.MODE_PRIVATE).getBoolean("dev", false)
    )
    // Official release keys: https://grapheneos.org/articles/attestation-compatibility-guide
    val grapheneKeys = setOf(
        "a9c30aad5ed07dbc8b0b0d2acba0285c511bdc86830ab78d49334fcfd15ad43a",
        "304c28314919ed32bf0aaccbe20b1c4ab88f5a46b3585ee09825946c8e74ef24",
        "56593d128a1b547b22f325ac8c032cfc14defaaf60d27d5fcf002496a8e80d14",
        "3d107a0d540a4bc50c2f20835138d00b7e9738ad29b09c95d9a26f18e8a8aeb1",
        "d8f879d10419eddc9fcda6280718be763f6bf12299e1f72df3ea8ad8a8eb7f80",
        "55a2d44103e56d5ec65496399c417987ba77730e6488fc60ba058d09fc3caee3",
        "141d7fc32af7958a416f2661b37cf6f27bfb376fb5ce616aeaa27a82c7a04f74",
        "4e8ee8f717754052198ca6d2d3aaa232e2461b4293c0d6f297e519cc778de093",
        "3f7415ea26f5df5b14ea6d153256071a7a1af9ce7b0970b7311cc463c7ea02c7",
        "0508de44ee00bfb49ece32c418af1896391abde0f05b64f41bc9a2dfb589445b",
        "af4d2c6e62be0fec54f0271b9776ff061dd8392d9f51cf6ab1551d346679e24c",
        "55d3c2323db91bb91f20d38d015e85112d038f6b6b5738fe352c1a80dba57023",
        "f729cab861da1b83fdfab402fc9480758f2ae78ee0b61c1f2137dd1ab7076e86",
        "9e6a8f3e0d761a780179f93acd5721ba1ab7c8c537c7761073c0a754b0e932de",
        "096b8bd6d44527a24ac1564b308839f67e78202185cbff9cfdcb10e63250bc5e",
        "896db2d09d84e1d6bb747002b8a114950b946e5825772a9d48ba7eb01d118c1c",
        "cd7479653aa88208f9f03034810ef9b7b0af8a9d41e2000e458ac403a2acb233",
        "ee0c9dfef6f55a878538b0dbf7e78e3bc3f1a13c8c44839b095fe26dd5fe2842",
        "94df136e6c6aa08dc26580af46f36419b5f9baf46039db076f5295b91aaff230",
        "508d75dea10c5cbc3e7632260fc0b59f6055a8a49dd84e693b6d8899edbb01e4",
        "bc1c0dd95664604382bb888412026422742eb333071ea0b2d19036217d49182f",
        "3efe5392be3ac38afb894d13de639e521675e62571a8a9b3ef9fc8c44fd17fa1",
        "08c860350a9600692d10c8512f7b8e80707757468e8fbfeea2a870c0a83d6031",
        "439b76524d94c40652ce1bf0d8243773c634d2f99ba3160d8d02aa5e29ff925c",
        "f0a890375d1405e62ebfd87e8d3f475f948ef031bbf9ddd516d5f600a23677e8"
    )

    fun checkPatch(value: Long, includesDay: Boolean, now: Long) {
        val today = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate()
        val month = if (includesDay) value / 100 else value
        val date = runCatching { LocalDate.of((month / 100).toInt(), (month % 100).toInt(), if (includesDay) (value % 100).toInt() else 1) }.getOrNull()
            ?: throw CashuAttestationException("invalid security patch date")
        if (date < today.minusMonths(6).withDayOfMonth(1) || date > today.plusDays(31)) throw CashuAttestationException("security patches must be within six months")
    }
}

data class CashuRevocations(val fetchedAt: Long, val serials: Set<String>) {
    /** Fetched within the last day: no reason to ask for it again. */
    fun isRecent(now: Long) = now - fetchedAt in -300_000..24 * 60 * 60_000L

    fun check(chain: List<X509Certificate>, now: Long) {
        if (fetchedAt > now + 300_000 || now - fetchedAt > CashuTrust.MAX_OFFLINE_MS) throw CashuAttestationException("security data expired; open wallet online")
        if (chain.any { it.serialNumber.toString(16) in serials }) throw CashuAttestationException("revoked attestation certificate")
    }

    companion object {
        private const val URL = "https://android.googleapis.com/attestation/status"
        private fun prefs(context: Context) = context.getSharedPreferences("cashu_security_v2", Context.MODE_PRIVATE)

        fun parse(json: String, fetchedAt: Long): CashuRevocations {
            require(json.length <= 1_048_576)
            val entries = JSONObject(json).getJSONObject("entries")
            val serials = entries.keys().asSequence().map { serial ->
                require(serial.matches(Regex("[0-9a-f]{1,128}")))
                require(entries.getJSONObject(serial).getString("status") in setOf("REVOKED", "SUSPENDED"))
                serial.trimStart('0').ifEmpty { "0" }
            }.toSet()
            return CashuRevocations(fetchedAt, serials)
        }

        fun load(context: Context): CashuRevocations? = runCatching {
            val saved = JSONObject(prefs(context).getString("revocations", null) ?: return null)
            parse(saved.getString("body"), saved.getLong("fetchedAt"))
        }.getOrNull()

        /** Called by a wallet sync and when the network returns; payment verification never waits for the network. */
        fun refresh(context: Context) {
            // bitchat's client, which goes through Tor while bitchat is set to use it.
            val client = OkHttpProvider.httpClient().newBuilder().callTimeout(15, TimeUnit.SECONDS).followRedirects(false).build()
            client.newCall(Request.Builder().url(URL).header("Cache-Control", "no-cache").build()).execute().use { response ->
                require(response.isSuccessful)
                val source = response.body.source()
                require(!source.request(1_048_577))
                val body = source.readUtf8()
                val now = System.currentTimeMillis()
                parse(body, now)
                check(prefs(context).edit().putString("revocations", JSONObject().put("body", body).put("fetchedAt", now).toString()).commit())
            }
        }
    }
}

/** Bounded CBOR reader for Apple's authenticator data, including its COSE key. */
internal class CashuCbor(private val bytes: ByteArray, var offset: Int = 0) {
    fun read(depth: Int = 0): Any {
        require(depth < 8 && offset < bytes.size)
        val head = bytes[offset++].toInt() and 255
        var n = (head and 31).toLong()
        if (n >= 24) {
            require(n <= 27)
            val width = 1 shl (n.toInt() - 24)
            require(offset + width <= bytes.size)
            n = 0
            repeat(width) { require(n <= Long.MAX_VALUE ushr 8); n = (n shl 8) or (bytes[offset++].toLong() and 255) }
        }
        return when (head ushr 5) {
            0 -> n
            1 -> -1L - n
            2, 3 -> {
                require(n <= bytes.size - offset)
                val result = bytes.copyOfRange(offset, offset + n.toInt()); offset += n.toInt()
                if (head ushr 5 == 2) result else Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(result)).toString()
            }
            4 -> { require(n <= 64); List(n.toInt()) { read(depth + 1) } }
            5 -> {
                require(n <= 64)
                val map = mutableMapOf<Any, Any>()
                repeat(n.toInt()) {
                    val key = read(depth + 1)
                    require(key is Long || key is String)
                    require(!map.containsKey(key))
                    map[key] = read(depth + 1)
                }
                map
            }
            else -> error("unsupported CBOR")
        }
    }
}

internal data class CashuAppleAuth(val rpId: ByteArray, val counter: Long, val credential: ByteArray?, val extensions: Map<*, *>) {
    fun checkRelease(minVersion: Long) {
        // Signed by Apple: the code-signing validation category as four little-endian bytes
        // (2 TestFlight, 3 development, 4 App Store) and the bundle build number as text.
        val category = (extensions["apple_validation_category_01"] as? ByteArray)?.toList()
        val version = extensions["apple_bundle_version_01"]
        if (category !in listOf(listOf<Byte>(2, 0, 0, 0), listOf<Byte>(4, 0, 0, 0)) || version !is String || version.isEmpty() || !version.all { it in '0'..'9' } || version.toLongOrNull()?.let { it >= minVersion } != true) {
            throw CashuAttestationException("App Store or TestFlight build with attested version required")
        }
    }

    companion object {
        fun parse(bytes: ByteArray, enrollment: Boolean, development: Boolean = false): CashuAppleAuth {
            require(bytes.size in 37..16_384)
            // Flags: attested credential data (0x40) is required at enrollment. The extension flag is not
            // relied on; whatever follows the fixed part is read as the extension map.
            require(!enrollment || bytes[32].toInt() and 0x40 != 0)
            val counter = bytes.sliceArray(33..36).fold(0L) { n, b -> (n shl 8) or (b.toLong() and 255) }
            var credential: ByteArray? = null
            val reader = CashuCbor(bytes, if (enrollment) 87 else 37)
            if (enrollment) {
                require(bytes.size >= 87 && counter == 0L)
                val aaguid = bytes.copyOfRange(37, 53)
                require(aaguid.contentEquals("appattest".toByteArray() + ByteArray(7)) || (development && aaguid.contentEquals("appattestdevelop".toByteArray())))
                require(bytes[53] == 0.toByte() && bytes[54] == 32.toByte())
                credential = bytes.copyOfRange(55, 87)
                val cose = reader.read() as? Map<*, *> ?: error("missing COSE key")
                require(cose[1L] == 2L && cose[3L] == -7L && cose[-1L] == 1L)
                require((cose[-2L] as? ByteArray)?.size == 32 && (cose[-3L] as? ByteArray)?.size == 32)
            }
            val extensions = if (reader.offset == bytes.size) emptyMap<Any, Any>() else reader.read() as? Map<*, *> ?: error("malformed Apple extensions")
            require(reader.offset == bytes.size)
            return CashuAppleAuth(bytes.copyOfRange(0, 32), counter, credential, extensions)
        }
    }
}
