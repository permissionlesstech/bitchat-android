package com.bitchat.android.cashu

import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * The bytes of a nearby payment (docs/cashu-nearby.md), shared with the Cashu wallet app.
 * Decoders return null for anything that is not exactly valid: the other side does the same.
 */
object CashuNearbyWire {
    enum class Kind { REQUEST, CANCEL, SELECT, OFFER, TOKEN, RECEIPT, VERIFY }

    const val ACCEPTED = 1
    const val REJECTED = 2
    /** Only in answer to a token with evidence: kept and counted, or kept and not counted, until the mint swaps it. */
    const val PENDING = 0xe1
    const val UNCONFIRMED = 0xe2
    const val STARTED = 1
    const val MATCHED = 2
    const val STOPPED = 3

    // Receipt reasons.
    const val NOT_OPEN = 1
    const val BUSY = 2
    const val UNREADABLE = 3
    const val TERMS = 4
    const val NOT_CLAIMED = 5

    data class Message(
        val kind: Kind,
        val id: String,
        /** The request (REQUEST, OFFER) or the token (TOKEN). */
        val text: String? = null,
        val expires: Long? = null,
        val direct: Boolean = false,
        /** RECEIPT: [ACCEPTED], [REJECTED], [PENDING], [UNCONFIRMED]. VERIFY: [STARTED], [MATCHED], [STOPPED]. */
        val status: Int = 0,
        val amount: Long? = null,
        val reason: Int? = null,
        /**
         * The 32 bytes of the emoji check, as hex: the payer's commitment in a SELECT, the receiver's
         * nonce in an OFFER, the payer's nonce in a [STARTED] VERIFY.
         */
        val sas: String? = null,
        /** TOKEN with evidence, in place of [text]: the payer's key (66 hex) and the NIP-44 payload sealed to the request's key. */
        val key: String? = null,
        val payload: String? = null
    )

    private const val DIRECT = 0xe0
    private const val KEY = 0xe1
    private const val SEALED = 0xe2

    fun encode(message: Message): ByteArray {
        val out = ByteArrayOutputStream()
        fun member(type: Int, value: ByteArray, wide: Boolean = false) {
            require(value.size <= if (wide) 0xffff else 0xff)
            out.write(type)
            if (wide) out.write(value.size ushr 8)
            out.write(value.size and 0xff)
            out.write(value)
        }
        fun long(value: Long) = ByteArray(8) { (value ushr (56 - it * 8)).toByte() }
        val id = message.id.toByteArray()
        require(id.isNotEmpty())
        val sas = message.sas?.let { hex -> requireNotNull(hex.dataFromHexString()).also { require(it.size == 32) } }
        member(1, id)
        when (message.kind) {
            Kind.REQUEST -> {
                member(2, message.text!!.toByteArray(), wide = true)
                message.expires?.let { member(3, long(it)) }
            }
            Kind.OFFER -> {
                member(2, message.text!!.toByteArray(), wide = true)
                sas?.let { member(3, it) }
            }
            Kind.TOKEN -> if (message.payload == null) member(2, message.text!!.toByteArray(), wide = true) else {
                member(KEY, CashuDleq.unhex(message.key!!))
                member(SEALED, message.payload.toByteArray(), wide = true)
            }
            Kind.SELECT -> {
                sas?.let { member(2, it) }
                if (message.direct) member(DIRECT, byteArrayOf(1))
            }
            Kind.VERIFY -> {
                member(2, byteArrayOf(message.status.toByte()))
                sas?.let { require(message.status == STARTED); member(3, it) }
            }
            Kind.RECEIPT -> {
                member(2, byteArrayOf(message.status.toByte()))
                message.amount?.let { member(3, long(it)) }
                message.reason?.let { member(5, byteArrayOf(it.toByte())) }
            }
            Kind.CANCEL -> Unit
        }
        return out.toByteArray()
    }

    fun decode(kind: Kind, data: ByteArray): Message? {
        var id: String? = null
        var text: String? = null
        var expires: Long? = null
        var direct = false
        var status: Int? = null
        var amount: Long? = null
        var reason: Int? = null
        var sas: String? = null
        var key: String? = null
        var payload: String? = null
        val wideText = kind == Kind.REQUEST || kind == Kind.OFFER || kind == Kind.TOKEN
        var at = 0
        while (at < data.size) {
            val type = data[at++].toInt() and 0xff
            val wide = (type == 2 && wideText) || type == SEALED
            if (at + (if (wide) 2 else 1) > data.size) return null
            var length = data[at++].toInt() and 0xff
            if (wide) length = (length shl 8) or (data[at++].toInt() and 0xff)
            if (at + length > data.size) return null
            val value = data.copyOfRange(at, at + length)
            at += length
            fun long() = value.takeIf { it.size == 8 }?.fold(0L) { sum, byte -> (sum shl 8) or (byte.toLong() and 0xff) }
            fun byte() = value.singleOrNull()?.let { it.toInt() and 0xff }
            when {
                type == 1 -> id = value.decodeToString()
                type == 2 && wideText -> text = value.decodeToString()
                type == 2 && kind == Kind.RECEIPT -> status = byte()?.takeIf { it in ACCEPTED..REJECTED || it in PENDING..UNCONFIRMED } ?: return null
                type == 2 && kind == Kind.VERIFY -> status = byte()?.takeIf { it in STARTED..STOPPED } ?: return null
                type == 3 && kind == Kind.REQUEST -> expires = long() ?: return null
                type == 3 && kind == Kind.RECEIPT -> amount = long()?.takeIf { it > 0 } ?: return null
                type == 5 && kind == Kind.RECEIPT -> reason = (byte() ?: return null).takeIf { it in NOT_OPEN..NOT_CLAIMED } ?: 0
                (type == 2 && kind == Kind.SELECT) || (type == 3 && (kind == Kind.OFFER || kind == Kind.VERIFY)) ->
                    sas = value.takeIf { it.size == 32 && sas == null }?.hexEncodedString() ?: return null
                type == DIRECT && kind == Kind.SELECT -> direct = (byte() ?: return null) == 1 || return null
                type == KEY && kind == Kind.TOKEN -> key = value.takeIf { it.size == 33 }?.hexEncodedString() ?: return null
                type == SEALED && kind == Kind.TOKEN -> payload = value.decodeToString()
                else -> return null
            }
        }
        if (id.isNullOrBlank()) return null
        // A token is the token string, or key and payload: never both, never half.
        val sealed = kind == Kind.TOKEN && text == null && key != null && !payload.isNullOrBlank()
        if (wideText && !sealed && (text.isNullOrBlank() || key != null || payload != null)) return null
        if ((kind == Kind.RECEIPT || kind == Kind.VERIFY) && status == null) return null
        // Only `started` reveals the nonce.
        if (kind == Kind.VERIFY && sas != null && status != STARTED) return null
        if (kind == Kind.RECEIPT && status!! >= PENDING && amount == null) return null
        return Message(kind, id, text, expires, direct, status ?: 0, amount, reason, sas, key, payload)
    }

    /** A NUT-18 payment request. [noiseKey] is null when it has no usable `bitchat` transport. */
    data class Request(
        val id: String?,
        val amount: Long? = null,
        val unit: String? = null,
        val singleUse: Boolean? = null,
        val mints: List<String> = emptyList(),
        val description: String? = null,
        val noiseKey: String? = null,
        val signingKey: String? = null,
        /** NUT-XX: the receiver has no internet and asks for ecash with device evidence (docs/cashu-attestation.md). */
        val att: CashuAttOption? = null
    )

    private const val PREFIX = "creqA"

    /** Members in the order the wallet app writes them: i, a, u, s, m, d, t; bitchat's att comes last. */
    fun encodeRequest(request: Request): String {
        val out = ByteArrayOutputStream()
        fun head(major: Int, value: Long) {
            val m = major shl 5
            when {
                value < 24 -> out.write(m or value.toInt())
                value < 0x100 -> { out.write(m or 24); out.write(value.toInt()) }
                value < 0x10000 -> { out.write(m or 25); out.write((value ushr 8).toInt()); out.write(value.toInt()) }
                else -> {
                    val wide = value > 0xffffffffL
                    out.write(m or if (wide) 27 else 26)
                    for (shift in (if (wide) 56 else 24) downTo 0 step 8) out.write((value ushr shift).toInt())
                }
            }
        }
        fun text(value: String) = value.toByteArray().let { head(3, it.size.toLong()); out.write(it) }
        val members = listOfNotNull(
            "i", "a".takeIf { request.amount != null }, "u".takeIf { request.unit != null },
            "s".takeIf { request.singleUse != null }, "m".takeIf { request.mints.isNotEmpty() },
            "d".takeIf { request.description != null }, "t", "att".takeIf { request.att != null }
        )
        head(5, members.size.toLong())
        for (member in members) {
            text(member)
            when (member) {
                "i" -> text(request.id!!)
                "a" -> head(0, request.amount!!)
                "u" -> text(request.unit!!)
                "s" -> out.write(if (request.singleUse == true) 0xf5 else 0xf4)
                "m" -> { head(4, request.mints.size.toLong()); request.mints.forEach(::text) }
                "d" -> text(request.description!!)
                "t" -> {
                    head(4, 1); head(5, 3)
                    text("t"); text("bitchat")
                    text("a"); text(request.noiseKey!!)
                    text("g"); head(4, 1); head(4, 2); text("s"); text(request.signingKey!!)
                }
                "att" -> request.att!!.let { att ->
                    head(5, if (att.mx == null) 2 else 3)
                    text("k"); text(att.k)
                    text("f"); head(4, att.f.size.toLong()); att.f.forEach(::text)
                    att.mx?.let { text("mx"); head(0, it) }
                }
            }
        }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    fun decodeRequest(text: String): Request? {
        if (!text.startsWith(PREFIX)) return null
        val root = runCatching {
            val reader = Cbor(Base64.getUrlDecoder().decode(text.drop(PREFIX.length)))
            reader.read(0).takeIf { reader.at == reader.data.size }
        }.getOrNull() as? Map<*, *> ?: return null
        val amount = root["a"]
        if (amount != null && (amount !is Long || amount <= 0)) return null
        fun key(value: Any?, length: Int = 64) = (value as? String)?.trim()?.lowercase()
            ?.takeIf { it.length == length && it.all { c -> c in "0123456789abcdef" } }
        // An `att` that cannot be used makes the request unpayable: it must not be paid as if it had none.
        val att = root["att"]?.let { raw ->
            val map = raw as? Map<*, *> ?: return null
            val formats = (map["f"] as? List<*>)?.filterIsInstance<String>().orEmpty()
            val limit = map["mx"]
            if (formats.isEmpty() || (limit != null && (limit !is Long || limit < 0))) return null
            CashuAttOption(key(map["k"], 66) ?: return null, formats, limit as Long?, map["exp"] as? Long)
        }
        val transport = (root["t"] as? List<*>)?.firstNotNullOfOrNull { entry ->
            (entry as? Map<*, *>)?.takeIf { (it["t"] as? String).equals("bitchat", ignoreCase = true) && key(it["a"]) != null }
        }
        return Request(
            id = root["i"] as? String,
            amount = amount as Long?,
            unit = root["u"] as? String,
            singleUse = root["s"] as? Boolean,
            mints = (root["m"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
            description = root["d"] as? String,
            noiseKey = key(transport?.get("a")),
            signingKey = (transport?.get("g") as? List<*>)?.firstNotNullOfOrNull { tag ->
                (tag as? List<*>)?.takeIf { it.size >= 2 && it[0] == "s" }?.let { key(it[1]) }
            },
            att = att
        )
    }

    /** Just enough CBOR for a request: unsigned and negative integers, bytes, text, arrays, maps, true, false, null. */
    private class Cbor(val data: ByteArray) {
        var at = 0

        fun read(depth: Int): Any? {
            require(depth <= MAX_DEPTH)
            val first = data[at++].toInt() and 0xff
            val info = first and 0x1f
            val major = first ushr 5
            if (major == 7) return when (info) {
                20 -> false
                21 -> true
                22 -> null
                else -> throw IllegalArgumentException()
            }
            val value = when (info) {
                in 0..23 -> info.toLong()
                24 -> take(1)
                25 -> take(2)
                26 -> take(4)
                27 -> take(8).also { require(it >= 0) }
                else -> throw IllegalArgumentException()
            }
            return when (major) {
                0 -> value
                1 -> -1 - value
                2 -> bytes(value)
                3 -> bytes(value).decodeToString(throwOnInvalidSequence = true)
                4 -> List(count(value)) { read(depth + 1) }
                5 -> buildMap { repeat(count(value)) { put(read(depth + 1), read(depth + 1)) } }
                else -> throw IllegalArgumentException()
            }
        }

        private fun take(bytes: Int): Long {
            require(at + bytes <= data.size)
            var value = 0L
            repeat(bytes) { value = (value shl 8) or (data[at++].toLong() and 0xff) }
            return value
        }

        private fun bytes(length: Long): ByteArray {
            require(length <= data.size - at)
            return data.copyOfRange(at, at + length.toInt()).also { at += length.toInt() }
        }

        private fun count(value: Long): Int {
            require(value <= MAX_ITEMS && value <= data.size - at)
            return value.toInt()
        }
    }

    private const val MAX_DEPTH = 16
    private const val MAX_ITEMS = 256

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    /**
     * What the payer sends before it has seen the receiver's nonce: it cannot pick its own to fit
     * afterwards. [handshakeHash] is that of the Noise session the SELECT travels on; nonces are hex.
     */
    fun commitment(handshakeHash: ByteArray, id: String, payerNonce: String): String =
        sha256("cashu-nearby-sas-commit-v2".toByteArray() + handshakeHash + payerNonce.dataFromHexString()!! + id.toByteArray()).hexEncodedString()

    /** The four emojis (with their names) both sides compare: bound to the session, the request and one fresh nonce from each side. */
    fun emojis(handshakeHash: ByteArray, id: String, payerNonce: String, receiverNonce: String): List<Pair<String, String>> =
        sha256("cashu-nearby-sas-v2".toByteArray() + handshakeHash + payerNonce.dataFromHexString()!! + receiverNonce.dataFromHexString()!! + id.toByteArray())
            .take(4).map { CASHU_NEARBY_EMOJIS[it.toInt() and 0xff] }

    fun sha256Hex(text: String): String = sha256(text.toByteArray()).hexEncodedString()
}
