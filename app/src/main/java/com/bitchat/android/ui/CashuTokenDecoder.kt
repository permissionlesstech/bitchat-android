package com.bitchat.android.ui

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.math.BigDecimal
import java.util.Base64
import java.util.Currency
import java.util.Locale

/**
 * Bounded, display-only Cashu token decoder. Tokens are bearer instruments, so
 * this class never contacts a mint or attempts to hold/redeem funds.
 */
object CashuTokenDecoder {
    const val MAX_TOKEN_LENGTH = 60_000
    private const val MAX_AMOUNT = 2_100_000_000_000_000L
    private const val MAX_JSON_DEPTH = 16
    private const val BITCOIN_BASE_UNIT = "sat"

    data class TokenInfo(
        val version: Char,
        val amount: Long?,
        val unit: String?,
        /** In full. If it does not fit, only its start may be cut off: its end says whose it is. */
        val mintHost: String?,
        val memo: String?
    ) {
        val displayAmount: String?
            get() = formatDisplayAmount(amount, unit)
    }

    /**
     * Bitcoin amounts use the BIP 177 notation: the base unit is the bitcoin, so 10,000 sat is
     * "₿10,000". Any other unit, "msat" and "btc" included, keeps the name the token gives it.
     */
    internal fun formatDisplayAmount(
        amount: Long?,
        unit: String?,
        minorUnits: Map<String, Int> = platformMinorUnits,
    ): String? {
        val value = amount ?: return null
        val displayUnit = unit ?: BITCOIN_BASE_UNIT
        if (displayUnit.equals(BITCOIN_BASE_UNIT, ignoreCase = true)) {
            return "₿" + String.format(Locale.ROOT, "%,d", value)
        }
        val minorDigits = minorUnits[displayUnit.uppercase(Locale.ROOT)]?.takeIf { it > 0 }
        val formatted = if (minorDigits == null) {
            value.toString()
        } else {
            BigDecimal.valueOf(value, minorDigits).toPlainString()
        }
        return "$formatted $displayUnit"
    }

    fun bareToken(raw: String): String? {
        var token = raw.trim()
        if ('%' in token) token = percentDecode(token) ?: return null
        token = when {
            token.startsWith("cashu://", ignoreCase = true) -> token.substring(8)
            token.startsWith("cashu:", ignoreCase = true) -> token.substring(6)
            else -> token
        }
        if (token.length !in 12..MAX_TOKEN_LENGTH) return null
        if (!token.startsWith("cashuA") && !token.startsWith("cashuB")) return null
        if (token.any { !it.isLetterOrDigit() && it !in "-_+/=" }) return null
        return token
    }

    /**
     * Permissive decoding is suitable for display: unsupported but plausible
     * v4 CBOR still gets a generic chip. Strict decoding is required before
     * sending and accepts only a fully parsed token with a positive amount.
     */
    fun decode(raw: String, strict: Boolean = false): TokenInfo? {
        val token = bareToken(raw) ?: return null
        val payload = decodeBase64Url(token.substring(6)) ?: return null
        if (payload.isEmpty()) return null
        val info = when (token[5]) {
            'A' -> decodeV3(payload, strict)
            'B' -> decodeV4(payload, strict) ?: if (strict) null else TokenInfo('B', null, null, null, null)
            else -> null
        } ?: return null
        return if (!strict || (info.amount != null && info.amount > 0)) info else null
    }

    fun extractTokens(text: String, max: Int = 3): List<String> {
        if (text.isEmpty() || max <= 0) return emptyList()
        val matches = TOKEN_REGEX.findAll(text)
        val result = LinkedHashSet<String>()
        for (match in matches) {
            bareToken(match.value)?.let(result::add)
            if (result.size == max) break
        }
        return result.toList()
    }

    fun walletUri(token: String): String? = bareToken(token)?.let { "cashu:${encodeUriComponent(it)}" }

    fun webRedeemUri(token: String): String? =
        bareToken(token)?.let { "https://redeem.cashu.me/?token=${encodeUriComponent(it)}" }

    private fun encodeUriComponent(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    /** Percent-decodes URI input without URLDecoder's form-specific '+' → space conversion. */
    private fun percentDecode(value: String): String? {
        val output = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            if (value[index] != '%') {
                output.append(value[index++])
                continue
            }
            val bytes = ArrayList<Byte>()
            while (index < value.length && value[index] == '%') {
                if (index + 2 >= value.length) return null
                val byte = value.substring(index + 1, index + 3).toIntOrNull(16) ?: return null
                bytes += byte.toByte()
                index += 3
            }
            output.append(String(bytes.toByteArray(), StandardCharsets.UTF_8))
        }
        return output.toString()
    }

    private fun decodeBase64Url(input: String): ByteArray? {
        val normalized = input.replace('-', '+').replace('_', '/').trimEnd('=')
        val paddingCount = input.length - normalized.length
        if (paddingCount > 2) return null
        if (normalized.length % 4 == 1) return null
        if (paddingCount != 0 && paddingCount != (4 - normalized.length % 4) % 4) return null
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        return runCatching { Base64.getDecoder().decode(padded) }.getOrNull()
    }

    private fun decodeV3(payload: ByteArray, strict: Boolean): TokenInfo? = runCatching {
        val json = decodeTokenUtf8(payload) ?: return null
        if (hasDuplicateOrInvalidJson(json)) return null
        val root = JsonParser.parseString(json).asJsonObject
        val entries = root.getAsJsonArray("token")?.takeIf { it.size() > 0 } ?: return null
        var total = 0L
        var sawAmount = false
        var canonicalMintUrl: String? = null
        var mintHost: String? = null
        for (entryElement in entries) {
            val entry = entryElement.takeIf { it.isJsonObject }?.asJsonObject
            if (entry == null) {
                if (strict) return null
                continue
            }
            val proofs = entry.get("proofs")?.takeIf { it.isJsonArray }?.asJsonArray
            if (proofs == null || proofs.size() == 0) {
                if (strict) return null
                continue
            }
            var entryTotal = 0L
            var entrySawAmount = false
            for (proofElement in proofs) {
                val amountElement = proofElement.takeIf { it.isJsonObject }?.asJsonObject?.get("amount")
                val value = amountElement?.takeIf {
                    it.isJsonPrimitive && it.asJsonPrimitive.isNumber
                }?.let { runCatching { it.asBigDecimal.longValueExact() }.getOrNull() }
                if (value == null || value <= 0 || value > MAX_AMOUNT) {
                    if (strict) return null
                    continue
                }
                if (entryTotal > MAX_AMOUNT - value) return null
                entryTotal += value
                entrySawAmount = true
            }
            if (!entrySawAmount) continue
            val rawMint = entry.get("mint")?.takeIf { !it.isJsonNull }
            val parsedMint = if (rawMint != null) {
                rawMint.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString
                    ?.let(::canonicalMint)
                    ?: return null
            } else {
                null
            }
            if (sawAmount) {
                if (parsedMint?.first != canonicalMintUrl) return null
            } else {
                canonicalMintUrl = parsedMint?.first
                mintHost = parsedMint?.second
            }
            if (total > MAX_AMOUNT - entryTotal) return null
            total += entryTotal
            sawAmount = true
        }
        TokenInfo(
            version = 'A',
            amount = total.takeIf { sawAmount },
            unit = sanitizeUnit(root.get("unit")?.takeIf { it.isJsonPrimitive }?.asString),
            mintHost = mintHost,
            memo = sanitizeMemo(root.get("memo")?.takeIf { it.isJsonPrimitive }?.asString)
        )
    }.getOrNull()

    private fun decodeV4(payload: ByteArray, strict: Boolean): TokenInfo? {
        val root = CborReader(payload).parseComplete() as? CborValue.MapValue ?: return null
        var total = 0L
        var sawAmount = false
        var mintHost: String? = null
        var unit: String? = null
        var memo: String? = null
        for ((key, value) in root.pairs) {
            when ((key as? CborValue.Text)?.value) {
                "m" -> mintHost = canonicalMint((value as? CborValue.Text)?.value)?.second ?: return null
                "u" -> unit = sanitizeUnit((value as? CborValue.Text)?.value)
                "d" -> memo = sanitizeMemo((value as? CborValue.Text)?.value)
                "t" -> {
                    val groups = (value as? CborValue.ArrayValue)?.values
                    if (groups.isNullOrEmpty()) {
                        if (strict) return null
                        continue
                    }
                    for (group in groups) {
                        val pairs = (group as? CborValue.MapValue)?.pairs
                        if (pairs == null) {
                            if (strict) return null
                            continue
                        }
                        var sawProofs = false
                        for ((groupKey, groupValue) in pairs) {
                            if ((groupKey as? CborValue.Text)?.value != "p") continue
                            val proofs = (groupValue as? CborValue.ArrayValue)?.values
                            if (proofs.isNullOrEmpty()) {
                                if (strict) return null
                                continue
                            }
                            sawProofs = true
                            for (proof in proofs) {
                                val amountField = (proof as? CborValue.MapValue)?.pairs?.firstOrNull { (key, _) ->
                                    (key as? CborValue.Text)?.value == "a"
                                }?.second
                                val amount = (amountField as? CborValue.Unsigned)?.value
                                if (amount == null || amount == 0L || amount > MAX_AMOUNT) {
                                    if (strict) return null
                                    continue
                                }
                                if (total > MAX_AMOUNT - amount) return null
                                total += amount
                                sawAmount = true
                            }
                        }
                        if (strict && !sawProofs) return null
                    }
                }
            }
        }
        return TokenInfo('B', total.takeIf { sawAmount }, unit, mintHost, memo)
    }

    /**
     * Gson keeps only one value when a JSON object repeats a key (including via `\uXXXX`
     * escapes), so the displayed total or metadata and the bytes a wallet redeems could
     * disagree. Both display and strict decoding walk the stream with [JsonReader] to
     * reject duplicate object keys and non-strict JSON syntax.
     */
    private fun hasDuplicateOrInvalidJson(json: String): Boolean = runCatching {
        JsonReader(StringReader(json)).use { reader ->
            reader.strictness = Strictness.STRICT
            if (!validateJsonValueNoDuplicateKeys(reader, depth = 0)) return@runCatching true
            reader.peek() != JsonToken.END_DOCUMENT
        }
    }.getOrDefault(true)

    private fun validateJsonValueNoDuplicateKeys(reader: JsonReader, depth: Int): Boolean {
        if (depth >= MAX_JSON_DEPTH) return false
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val keys = HashSet<String>()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!keys.add(name)) return false
                    if (!validateJsonValueNoDuplicateKeys(reader, depth + 1)) return false
                }
                reader.endObject()
                true
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) {
                    if (!validateJsonValueNoDuplicateKeys(reader, depth + 1)) return false
                }
                reader.endArray()
                true
            }
            JsonToken.STRING, JsonToken.NUMBER -> {
                reader.nextString()
                true
            }
            JsonToken.BOOLEAN -> {
                reader.nextBoolean()
                true
            }
            JsonToken.NULL -> {
                reader.nextNull()
                true
            }
            else -> false
        }
    }

    private fun canonicalMint(value: String?): Pair<String, String>? {
        val raw = value?.takeIf { it.length <= 512 } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)?.takeIf { it == "http" || it == "https" } ?: return null
        if (uri.rawUserInfo != null) return null
        val host = uri.host?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT) ?: return null
        if (uri.port != -1 && uri.port !in 1..65535) return null
        val defaultPort = if (scheme == "https") 443 else 80
        val port = uri.port.takeIf { it != -1 && it != defaultPort }
        val path = uri.rawPath.orEmpty().takeUnless { it == "/" }.orEmpty()
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        val canonical = buildString {
            append(scheme).append("://").append(host)
            if (port != null) append(':').append(port)
            append(path).append(query).append(fragment)
        }
        return canonical to host
    }

    private fun sanitizeUnit(value: String?): String? =
        value?.takeIf { it.isNotEmpty() && it.length <= 12 && it.all(Char::isLetterOrDigit) }

    private fun sanitizeMemo(value: String?): String? {
        if (value == null || value.length > 512) return null
        return value.filterNot(Char::isISOControl).trim().take(80).takeIf(String::isNotEmpty)
    }

    private val platformMinorUnits: Map<String, Int> by lazy {
        Currency.getAvailableCurrencies().associate { currency ->
            currency.currencyCode to currency.defaultFractionDigits
        }
    }

    private val TOKEN_REGEX = Regex("""(?i:cashu:(?://)?)?cashu[AB][A-Za-z0-9_+/%=-]{6,}""")
}

private fun decodeTokenUtf8(bytes: ByteArray): String? = runCatching {
    StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}.getOrNull()

private sealed interface CborValue {
    data class Unsigned(val value: Long) : CborValue
    data class Text(val value: String) : CborValue
    data class ArrayValue(val values: List<CborValue>) : CborValue
    data class MapValue(val pairs: List<Pair<CborValue, CborValue>>) : CborValue
    data object Opaque : CborValue
}

private class CborReader(private val bytes: ByteArray) {
    private var index = 0
    private var itemBudget = 50_000

    fun parseComplete(): CborValue? {
        val value = parseValue(0) ?: return null
        return value.takeIf { index == bytes.size }
    }

    private fun parseValue(depth: Int): CborValue? {
        if (depth >= 16 || itemBudget-- <= 0) return null
        val (major, argument) = readHead() ?: return null
        return when (major) {
            0 -> CborValue.Unsigned(argument.takeIf { it <= Long.MAX_VALUE }?.toLong() ?: return null)
            1 -> CborValue.Opaque
            2 -> if (readBytes(argument) != null) CborValue.Opaque else null
            3 -> readBytes(argument)?.let(::decodeTokenUtf8)?.let(CborValue::Text)
            4 -> parseContainer(argument, depth) { CborValue.ArrayValue(it) }
            5 -> {
                if (argument > 10_000 || argument > itemBudget / 2) return null
                val pairs = ArrayList<Pair<CborValue, CborValue>>(argument.coerceAtMost(64).toInt())
                val textKeys = HashSet<String>()
                repeat(argument.toInt()) {
                    val key = parseValue(depth + 1) ?: return null
                    val value = parseValue(depth + 1) ?: return null
                    if (key is CborValue.Text && !textKeys.add(key.value)) return null
                    pairs += key to value
                }
                CborValue.MapValue(pairs)
            }
            6 -> parseValue(depth + 1)
            7 -> CborValue.Opaque
            else -> null
        }
    }

    private fun parseContainer(
        count: Long,
        depth: Int,
        wrap: (List<CborValue>) -> CborValue
    ): CborValue? {
        if (count > 10_000 || count > itemBudget) return null
        val values = ArrayList<CborValue>(count.coerceAtMost(64).toInt())
        repeat(count.toInt()) { values += parseValue(depth + 1) ?: return null }
        return wrap(values)
    }

    private fun readHead(): Pair<Int, Long>? {
        if (index >= bytes.size) return null
        val head = bytes[index++].toInt() and 0xff
        val major = head ushr 5
        val info = head and 0x1f
        val argument = when (info) {
            in 0..23 -> info.toLong()
            24 -> readUInt(1)
            25 -> readUInt(2)
            26 -> readUInt(4)
            27 -> readUInt(8)
            else -> null
        } ?: return null
        return major to argument
    }

    private fun readUInt(width: Int): Long? {
        if (bytes.size - index < width) return null
        var value = 0L
        repeat(width) {
            val next = bytes[index++].toLong() and 0xff
            if (value > (Long.MAX_VALUE - next) ushr 8) return null
            value = (value shl 8) or next
        }
        return value
    }

    private fun readBytes(count: Long): ByteArray? {
        if (count < 0 || count > bytes.size - index) return null
        val end = index + count.toInt()
        return bytes.copyOfRange(index, end).also { index = end }
    }
}
