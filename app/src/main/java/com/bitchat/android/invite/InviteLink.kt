package com.bitchat.android.invite

import com.bitchat.android.identity.ContactIdentityResolver
import java.io.ByteArrayOutputStream
import java.util.Locale
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/** The keys of the person an invite comes from, which it proves belong together. */
sealed interface InviteIdentity {
    val nickname: String
    /** 32-byte Curve25519 static key for Noise sessions. */
    val noisePublicKey: ByteArray
    /** 32-byte Ed25519 key for mesh announces and private groups. */
    val signingPublicKey: ByteArray
    val nostrNpub: String
    /**
     * Whether the holder of [signingPublicKey] signed the invite too. Older links carry only the
     * signature of the Nostr key.
     */
    val hasVerifiedEd25519Binding: Boolean

    val noiseFingerprint: String
        get() = ContactIdentityResolver.fingerprintHex(noisePublicKey)

    val noiseKeyHex: String
        get() = ContactIdentityResolver.noiseKeyHex(noisePublicKey)

    val shortPeerID: String
        get() = ContactIdentityResolver.peerIdForNoiseKey(noisePublicKey)

    val contactConversationID: String
        get() = ContactIdentityResolver.contactConversationIdForNoiseKey(noisePublicKey)

    val nostrPubkeyHex: String?
        get() = ContactIdentityResolver.nostrPubkeyHex(nostrNpub)
}

/** What friend and group invite links have in common. */
internal object InviteLink {
    private const val UNIVERSAL_HOST = "bitchat.free"

    private val TRIM_CHARS = charArrayOf(
        ' ', '\t', '\n', '\r',
        '.', ',', ';', '!', '?', '(', ')', '[', ']', '<', '>', '"', '\'',
        '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2066', '\u2067', '\u2068', '\u2069'
    )
    private val WHITESPACE = Regex("\\s+")
    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()

    /** The invite in [rawText], which is a friend's or a group's link or a message around one. */
    fun parse(rawText: String): InviteIdentity? =
        FriendInvite.parse(rawText) ?: GroupInvite.parse(rawText)

    /** The first link in [rawText] that [parseUrl] accepts. */
    fun <T : Any> findIn(rawText: String, parseUrl: (String) -> T?): T? {
        val trimmed = rawText.trim(*TRIM_CHARS)
        if (trimmed.isEmpty()) return null
        parseUrl(trimmed)?.let { return it }
        return trimmed.split(WHITESPACE).firstNotNullOfOrNull { token ->
            token.trim(*TRIM_CHARS).takeIf(String::isNotEmpty)?.let(parseUrl)
        }
    }

    /**
     * The parameters of `https://bitchat.free/<name>` or `bitchat://<name>`, or null for any other
     * address. New links carry them after `#`, which browsers do not send to the server.
     */
    fun parameters(rawUrl: String, name: String): Map<String, String>? {
        val schemeEnd = rawUrl.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = rawUrl.substring(0, schemeEnd).lowercase(Locale.ROOT)
        val rest = rawUrl.substring(schemeEnd + 3)
        val beforeHash = rest.substringBefore('#')
        val address = beforeHash.substringBefore('?')
        val host = address.substringBefore('/').lowercase(Locale.ROOT)
        val path = address.substring(host.length).lowercase(Locale.ROOT)

        val isCustomScheme = scheme == "bitchat" && host == name && (path.isEmpty() || path == "/")
        val isUniversalLink = scheme == "https" &&
            (host == UNIVERSAL_HOST || host == "www.$UNIVERSAL_HOST") &&
            (path == "/$name" || path == "/$name/")
        if (!isCustomScheme && !isUniversalLink) return null

        val fragment = decodeParameters(rest.substringAfter('#', ""))
        // Only an invite, which has the signature `b`, wins over `?`: an anchor such as
        // `#source=message` must not hide an older `?` link.
        return if ("b" in fragment) fragment
        else decodeParameters(beforeHash.substringAfter('?', ""))
    }

    fun universalUrl(name: String, parameters: List<Pair<String, String>>, useFragment: Boolean): String =
        "https://$UNIVERSAL_HOST/$name${if (useFragment) '#' else '?'}${encodeParameters(parameters)}"

    fun customSchemeUrl(name: String, parameters: List<Pair<String, String>>): String =
        "bitchat://$name?${encodeParameters(parameters)}"

    fun verifyEd25519(publicKey: ByteArray, digest: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return runCatching {
            Ed25519Signer().run {
                init(false, Ed25519PublicKeyParameters(publicKey, 0))
                update(digest, 0, digest.size)
                verifySignature(signature)
            }
        }.getOrDefault(false)
    }

    private fun encodeParameters(parameters: List<Pair<String, String>>): String =
        parameters.joinToString("&") { (key, value) -> "${percentEncode(key)}=${percentEncode(value)}" }

    private fun decodeParameters(raw: String): Map<String, String> {
        val params = LinkedHashMap<String, String>()
        for (part in raw.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = percentDecode(part.substring(0, eq)) ?: continue
            val value = percentDecode(part.substring(eq + 1)) ?: continue
            params.putIfAbsent(key, value)
        }
        return params
    }

    private fun percentEncode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val isUnreserved = c in 'A'.code..'Z'.code ||
                c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (isUnreserved) {
                append(c.toChar())
            } else {
                append('%').append(HEX_UPPER[c ushr 4]).append(HEX_UPPER[c and 0x0F])
            }
        }
    }

    /** A `+` stays a plus, as on iOS. */
    private fun percentDecode(encoded: String): String? {
        val out = ByteArrayOutputStream(encoded.length)
        var i = 0
        while (i < encoded.length) {
            if (encoded[i] == '%') {
                if (i + 2 >= encoded.length) return null
                val hi = Character.digit(encoded[i + 1], 16)
                val lo = Character.digit(encoded[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                // Whole code points, so that an emoji nobody encoded survives.
                val codePoint = encoded.codePointAt(i)
                val length = Character.charCount(codePoint)
                out.write(encoded.substring(i, i + length).toByteArray(Charsets.UTF_8))
                i += length
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
