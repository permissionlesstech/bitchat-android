package com.bitchat.android.invite

import android.content.Context
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.nostr.NostrPeerWireMode
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.DataManager
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.security.MessageDigest
import java.util.Locale

enum class FriendInviteError {
    INVALID_LINK,
    MISSING_OWN_IDENTITY,
    CANNOT_INVITE_SELF,
    BLOCKED_CONTACT,
    /** Its keys contradict what we know about the person, or cannot be tied to it. */
    KNOWN_WITH_OTHER_KEYS,
    ALREADY_IN_GROUP
}

/**
 * Authenticated multi-key friend invite bundle, wire-identical to iOS `FriendInvite`.
 *
 * Binds:
 * - `noisePublicKey`: 32-byte Curve25519 static key for BLE/Wi-Fi Noise sessions.
 * - `signingPublicKey`: 32-byte Ed25519 key for mesh announces and private group auth.
 * - `nostrNpub`: 32-byte secp256k1 x-only key (`npub1...`) for Nostr NIP-17 / `v2:` DMs.
 *
 * `bindingSignature` is a 64-byte BIP-340 Schnorr signature by `nostrNpub` over
 * `SHA256("bitchat-invite-v1" || noisePublicKey || signingPublicKey)`.
 * `ed25519BindingSignature` is an optional 64-byte Ed25519 co-signature by `signingPublicKey`
 * over `SHA256("bitchat-invite-ed25519-v1" || noisePublicKey || signingPublicKey || xonlyPubkey)`.
 */
class FriendInvite(
    override val nickname: String,
    noisePublicKey: ByteArray,
    signingPublicKey: ByteArray,
    override val nostrNpub: String,
    bindingSignature: ByteArray,
    ed25519BindingSignature: ByteArray? = null
) : InviteIdentity {
    private val _noisePublicKey: ByteArray = noisePublicKey.copyOf()
    private val _signingPublicKey: ByteArray = signingPublicKey.copyOf()
    private val _bindingSignature: ByteArray = bindingSignature.copyOf()
    private val _ed25519BindingSignature: ByteArray? = ed25519BindingSignature?.copyOf()

    override val noisePublicKey: ByteArray get() = _noisePublicKey.copyOf()
    override val signingPublicKey: ByteArray get() = _signingPublicKey.copyOf()
    val bindingSignature: ByteArray get() = _bindingSignature.copyOf()
    val ed25519BindingSignature: ByteArray? get() = _ed25519BindingSignature?.copyOf()

    override val hasVerifiedEd25519Binding: Boolean
        get() {
            val edSig = _ed25519BindingSignature ?: return false
            return verifyEd25519Binding(
                noisePublicKey = _noisePublicKey,
                signingPublicKey = _signingPublicKey,
                nostrNpub = nostrNpub,
                signature = edSig
            )
        }

    fun universalUrl(useFragment: Boolean = true): String? =
        signedParameters()?.let { InviteLink.universalUrl(NAME, it, useFragment) }

    val deepLinkUrl: String?
        get() = signedParameters()?.let { InviteLink.customSchemeUrl(NAME, it) }

    val qrCodeUrl: String?
        get() = deepLinkUrl ?: universalUrl(useFragment = true)

    fun sharePayloadText(format: String = DEFAULT_SHARE_FORMAT): String {
        val link = universalUrl(useFragment = true) ?: deepLinkUrl.orEmpty()
        return sharePayloadText(nickname = nickname, link = link, format = format)
    }

    /**
     * Encodes `[FAVORITED]:<npub>:<k>:<s>:<b>[:ed25519=<e>:name=<nickname>]`, matching iOS
     * `FriendInvite.favoriteAcceptancePayload(includeEd25519Binding:)`. Only Android sends the name:
     * whoever made the invite has never met us, and would otherwise see an npub. iOS skips fields it
     * does not know. The short form has no room for it.
     */
    fun favoriteAcceptancePayload(includeEd25519Binding: Boolean = true): String {
        val k = Base64UrlCoding.encode(_noisePublicKey)
        val s = Base64UrlCoding.encode(_signingPublicKey)
        val b = Base64UrlCoding.encode(_bindingSignature)
        val edSig = _ed25519BindingSignature
        if (includeEd25519Binding && edSig != null && edSig.size == 64) {
            val e = Base64UrlCoding.encode(edSig)
            val name = Base64UrlCoding.encode(nickname.toByteArray(Charsets.UTF_8))
            return "[FAVORITED]:$nostrNpub:$k:$s:$b:ed25519=$e:$NAME_FIELD$name"
        }
        return "[FAVORITED]:$nostrNpub:$k:$s:$b"
    }

    /** What a link carries, or null if a signature in it is wrong. */
    private fun signedParameters(): List<Pair<String, String>>? {
        if (_noisePublicKey.size != 32 ||
            _signingPublicKey.size != 32 ||
            normalizeNostrNpub(nostrNpub) == null ||
            _bindingSignature.size != 64 ||
            !verifyBinding(_noisePublicKey, _signingPublicKey, nostrNpub, _bindingSignature)
        ) {
            return null
        }
        val edSig = _ed25519BindingSignature
        if (edSig != null &&
            !verifyEd25519Binding(_noisePublicKey, _signingPublicKey, nostrNpub, edSig)
        ) {
            return null
        }

        val items = mutableListOf(
            "v" to CURRENT_VERSION,
            "n" to sanitizedNickname(nickname),
            "k" to Base64UrlCoding.encode(_noisePublicKey),
            "s" to Base64UrlCoding.encode(_signingPublicKey),
            "p" to nostrNpub,
            "b" to Base64UrlCoding.encode(_bindingSignature)
        )
        if (edSig != null) {
            items.add("e" to Base64UrlCoding.encode(edSig))
        }
        return items
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FriendInvite) return false
        return nickname == other.nickname &&
            _noisePublicKey.contentEquals(other._noisePublicKey) &&
            _signingPublicKey.contentEquals(other._signingPublicKey) &&
            nostrNpub == other.nostrNpub &&
            _bindingSignature.contentEquals(other._bindingSignature) &&
            ((_ed25519BindingSignature == null && other._ed25519BindingSignature == null) ||
                (_ed25519BindingSignature != null &&
                    other._ed25519BindingSignature != null &&
                    _ed25519BindingSignature.contentEquals(other._ed25519BindingSignature)))
    }

    override fun hashCode(): Int {
        var result = nickname.hashCode()
        result = 31 * result + _noisePublicKey.contentHashCode()
        result = 31 * result + _signingPublicKey.contentHashCode()
        result = 31 * result + nostrNpub.hashCode()
        result = 31 * result + _bindingSignature.contentHashCode()
        result = 31 * result + (_ed25519BindingSignature?.contentHashCode() ?: 0)
        return result
    }

    companion object {
        const val CURRENT_VERSION = "1"
        private const val NAME = "invite"
        private const val NAME_FIELD = "name="
        /** They can turn the text around them. Joiners stay, since emoji need them. */
        private const val BIDI_CONTROLS = "\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
        const val MAX_NICKNAME_LENGTH = 32

        private val BINDING_DOMAIN = "bitchat-invite-v1".toByteArray(Charsets.UTF_8)
        private val ED25519_BINDING_DOMAIN = "bitchat-invite-ed25519-v1".toByteArray(Charsets.UTF_8)
        private const val DEFAULT_SHARE_FORMAT =
            "Add me (@%1\$s) on bitchat to chat privately — even offline:\n%2\$s\n\nGet bitchat: %3\$s / %4\$s"

        fun normalizeNostrNpub(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (!trimmed.all { it.code in 33..126 }) return null
            val hex = ContactIdentityResolver.nostrPubkeyHex(trimmed) ?: return null
            return ContactIdentityResolver.npubFromHex(hex)
        }

        fun makeSigned(
            nickname: String,
            noisePublicKey: ByteArray,
            signingPublicKey: ByteArray,
            nostrIdentity: NostrIdentity,
            signWithEd25519: ((ByteArray) -> ByteArray?)? = null
        ): FriendInvite? {
            if (noisePublicKey.size != 32 || signingPublicKey.size != 32) return null
            val normalizedNpub = normalizeNostrNpub(nostrIdentity.npub) ?: return null
            val digest = bindingDigest(noisePublicKey, signingPublicKey)
            val signatureHex = runCatching {
                NostrCrypto.schnorrSign(digest, nostrIdentity.privateKeyHex)
            }.getOrNull() ?: return null
            val signature = signatureHex.dataFromHexString()?.takeIf { it.size == 64 } ?: return null
            if (!verifyBinding(noisePublicKey, signingPublicKey, normalizedNpub, signature)) {
                return null
            }

            var edSignature: ByteArray? = null
            if (signWithEd25519 != null) {
                val edDigest = ed25519BindingDigest(noisePublicKey, signingPublicKey, normalizedNpub)
                    ?: return null
                val candidate = signWithEd25519(edDigest)?.takeIf { it.size == 64 } ?: return null
                if (!verifyEd25519Binding(noisePublicKey, signingPublicKey, normalizedNpub, candidate)) {
                    return null
                }
                edSignature = candidate
            }

            return FriendInvite(
                nickname = sanitizedNickname(nickname),
                noisePublicKey = noisePublicKey,
                signingPublicKey = signingPublicKey,
                nostrNpub = normalizedNpub,
                bindingSignature = signature,
                ed25519BindingSignature = edSignature
            )
        }

        fun bindingDigest(noisePublicKey: ByteArray, signingPublicKey: ByteArray): ByteArray {
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(BINDING_DOMAIN)
            sha.update(noisePublicKey)
            sha.update(signingPublicKey)
            return sha.digest()
        }

        fun ed25519BindingDigest(
            noisePublicKey: ByteArray,
            signingPublicKey: ByteArray,
            nostrNpub: String
        ): ByteArray? {
            if (noisePublicKey.size != 32 || signingPublicKey.size != 32) return null
            val pubkeyHex = normalizeNostrNpub(nostrNpub)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?: return null
            val xonlyPubkey = pubkeyHex.dataFromHexString()?.takeIf { it.size == 32 } ?: return null
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update(ED25519_BINDING_DOMAIN)
            sha.update(noisePublicKey)
            sha.update(signingPublicKey)
            sha.update(xonlyPubkey)
            return sha.digest()
        }

        fun verifyBinding(
            noisePublicKey: ByteArray,
            signingPublicKey: ByteArray,
            nostrNpub: String,
            signature: ByteArray
        ): Boolean {
            if (noisePublicKey.size != 32 || signingPublicKey.size != 32 || signature.size != 64) {
                return false
            }
            val pubkeyHex = normalizeNostrNpub(nostrNpub)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?: return false
            val digest = bindingDigest(noisePublicKey, signingPublicKey)
            return runCatching {
                NostrCrypto.schnorrVerify(digest, signature.hexEncodedString(), pubkeyHex)
            }.getOrDefault(false)
        }

        fun verifyEd25519Binding(
            noisePublicKey: ByteArray,
            signingPublicKey: ByteArray,
            nostrNpub: String,
            signature: ByteArray
        ): Boolean {
            val digest = ed25519BindingDigest(noisePublicKey, signingPublicKey, nostrNpub)
                ?: return false
            return InviteLink.verifyEd25519(signingPublicKey, digest, signature)
        }

        fun sharePayloadText(
            nickname: String,
            link: String,
            format: String = DEFAULT_SHARE_FORMAT
        ): String = String.format(
            Locale.ROOT,
            format,
            nickname,
            link,
            ChannelShare.APP_STORE_URL,
            ChannelShare.PLAY_STORE_URL
        )

        fun parseFavoriteAcceptancePayload(
            content: String,
            expectedSenderPubkeyHex: String?,
            nickname: String
        ): FriendInvite? {
            if (!content.startsWith("[FAVORITED]:")) return null
            val parts = content.split(':')
            if (parts.size < 5) return null

            val normalizedNpub = normalizeNostrNpub(parts[1]) ?: return null
            val noiseKey = Base64UrlCoding.decode(parts[2])?.takeIf { it.size == 32 } ?: return null
            val signingKey = Base64UrlCoding.decode(parts[3])?.takeIf { it.size == 32 } ?: return null
            val signature = Base64UrlCoding.decode(parts[4])?.takeIf { it.size == 64 } ?: return null

            val expectedHex = expectedSenderPubkeyHex?.trim()?.lowercase(Locale.ROOT)
            if (!expectedHex.isNullOrEmpty()) {
                val npubHex = ContactIdentityResolver.nostrPubkeyHex(normalizedNpub) ?: return null
                if (npubHex != expectedHex) return null
            }

            if (!verifyBinding(noiseKey, signingKey, normalizedNpub, signature)) {
                return null
            }

            var edSignature: ByteArray? = null
            var name = nickname
            for (trailing in parts.drop(5)) {
                if (trailing.startsWith(NAME_FIELD)) {
                    name = Base64UrlCoding.decode(trailing.removePrefix(NAME_FIELD))
                        ?.toString(Charsets.UTF_8)
                        ?.filterNot(Char::isISOControl)
                        ?.takeIf(String::isNotBlank)
                        ?: name
                }
                if (trailing.startsWith("ed25519=")) {
                    if (edSignature != null) return null
                    val decoded = Base64UrlCoding.decode(trailing.removePrefix("ed25519="))
                        ?.takeIf { it.size == 64 }
                        ?: return null
                    if (!verifyEd25519Binding(noiseKey, signingKey, normalizedNpub, decoded)) {
                        return null
                    }
                    edSignature = decoded
                }
            }

            return FriendInvite(
                nickname = sanitizedNickname(name),
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                nostrNpub = normalizedNpub,
                bindingSignature = signature,
                ed25519BindingSignature = edSignature
            )
        }

        fun parse(rawText: String): FriendInvite? = InviteLink.findIn(rawText, ::parseUrl)

        fun parseUrl(rawUrl: String): FriendInvite? {
            val params = InviteLink.parameters(rawUrl, NAME) ?: return null

            val version = params["v"]
            if (version != null && version != CURRENT_VERSION) return null

            val noiseKey = params["k"]?.let(Base64UrlCoding::decode)?.takeIf { it.size == 32 }
                ?: return null
            val signingKey = params["s"]?.let(Base64UrlCoding::decode)?.takeIf { it.size == 32 }
                ?: return null
            val normalizedNpub = normalizeNostrNpub(params["p"]) ?: return null
            val bindingSig = params["b"]?.let(Base64UrlCoding::decode)?.takeIf { it.size == 64 }
                ?: return null
            if (!verifyBinding(noiseKey, signingKey, normalizedNpub, bindingSig)) {
                return null
            }

            var edSignature: ByteArray? = null
            val edEncoded = params["e"]
            if (edEncoded != null) {
                val decoded = Base64UrlCoding.decode(edEncoded)?.takeIf { it.size == 64 } ?: return null
                if (!verifyEd25519Binding(noiseKey, signingKey, normalizedNpub, decoded)) {
                    return null
                }
                edSignature = decoded
            }

            return FriendInvite(
                nickname = sanitizedNickname(params["n"].orEmpty()),
                noisePublicKey = noiseKey,
                signingPublicKey = signingKey,
                nostrNpub = normalizedNpub,
                bindingSignature = bindingSig,
                ed25519BindingSignature = edSignature
            )
        }

        internal fun sanitizedNickname(raw: String): String {
            // Nobody signs the name in a link, and it stands in the question whether to accept.
            val trimmed = raw.filterNot { it.isISOControl() || it in BIDI_CONTROLS }.trim()
            if (trimmed.isEmpty()) return "friend"
            val codePoints = trimmed.codePointCount(0, trimmed.length)
            if (codePoints <= MAX_NICKNAME_LENGTH) return trimmed
            val endIndex = trimmed.offsetByCodePoints(0, MAX_NICKNAME_LENGTH)
            return trimmed.substring(0, endIndex)
        }
    }
}

sealed interface FriendInviteAcceptResult {
    /** The chat with the person who sent the invite is [conversationID]. */
    data class Accepted(val invite: InviteIdentity, val conversationID: String) : FriendInviteAcceptResult
    data class Failed(val error: FriendInviteError) : FriendInviteAcceptResult
}

/**
 * Coordinates cross-protocol key-binding checks and state persistence for [FriendInvite]
 * links and Nostr `[FAVORITED]` acceptance bundles.
 */
object FriendInviteSupport {

    fun installMeshVerifier() {
        FavoriteControlMessage.acceptanceVerifier = { content, senderNoiseKey ->
            val parsed = FriendInvite.parseFavoriteAcceptancePayload(
                content = content,
                expectedSenderPubkeyHex = null,
                nickname = ""
            )
            parsed != null && parsed.noisePublicKey.contentEquals(senderNoiseKey)
        }
    }

    fun buildMyInvite(
        context: Context,
        nickname: String,
        meshService: MeshService
    ): FriendInvite? {
        val noiseKey = meshService.getStaticNoisePublicKey()?.takeIf { it.size == 32 } ?: return null
        val signingKey = meshService.getSigningPublicKey()?.takeIf { it.size == 32 } ?: return null
        val nostrIdentity = runCatching {
            NostrIdentityBridge.getCurrentNostrIdentity(context)
        }.getOrNull() ?: return null

        return FriendInvite.makeSigned(
            nickname = nickname,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            nostrIdentity = nostrIdentity,
            signWithEd25519 = { digest -> meshService.signData(digest) }
        )
    }

    fun buildMyFavoriteAcceptancePayload(
        context: Context,
        meshService: MeshService?,
        includeEd25519Binding: Boolean
    ): String? {
        val mesh = meshService ?: return null
        val nickname = AppStateStore.nickname.value.ifBlank { DataManager(context).loadNickname() }
        return buildMyInvite(context, nickname, meshService = mesh)
            ?.favoriteAcceptancePayload(includeEd25519Binding = includeEd25519Binding)
    }

    /**
     * What tells [peerID] on the mesh that we favorite them. iOS trusts an npub only in the signed
     * message, and Android up to 2.2.0 reads it only from the plain one. That Android has no private
     * groups, which tells the two apart; both messages would show it two notices. The signed one
     * leaves out the Ed25519 signature to fit into 255 bytes.
     */
    fun meshFavoriteControl(
        context: Context,
        meshService: MeshService,
        peerID: String,
        isFavorite: Boolean,
        myNpub: String?
    ): String {
        val readsSigned = meshService.getPeerInfo(peerID)?.capabilities
            ?.contains(PeerCapabilities.GROUPS) == true
        val signed = if (isFavorite && readsSigned) {
            buildMyFavoriteAcceptancePayload(context, meshService, includeEd25519Binding = false)
        } else {
            null
        }
        return signed ?: FavoriteControlMessage.encode(isFavorite, myNpub)
    }

    /**
     * Validates whether an unauthenticated-for-Noise channel (a `FriendInvite` link or a Nostr
     * `[FAVORITED]` acceptance DM) may bind `(noiseKey, signingKey)` to `nostrNpub`.
     *
     * Mirrors iOS `canBindNostrIdentityFromUnauthenticatedChannel`:
     * - Rejects any `npub` already bound to a different `noiseKey`, or any `noiseKey` already
     *   bound to a different `npub`.
     * - Rejects any `signingKey` that conflicts with an already-authenticated signing key.
     * - If we already have to do with `noiseKey` without a bound `npub` (e.g., a BLE-only contact,
     *   BLE favorite, or BLE DM peer), requires a verified Ed25519 co-signature matching the
     *   locally Noise-authenticated signing key for `noiseKey`.
     *
     * Unlike iOS, someone whose announcement we merely saw is no contact yet, or two people next to
     * each other could not scan each other's code. They need the Ed25519 co-signature, and unless
     * [isAcceptedByUser], they must be on the mesh right now with that very key.
     */
    fun canBindNostrIdentityFromUnauthenticatedChannel(
        noiseKey: ByteArray,
        signingKey: ByteArray,
        nostrNpub: String,
        hasVerifiedEd25519Binding: Boolean,
        favorites: FavoritesPersistenceService,
        identityManager: SecureIdentityStateManager,
        meshService: MeshService? = null,
        isAcceptedByUser: Boolean = false,
        hasExistingPrivateConversation: (fingerprint: String, shortPeerID: String) -> Boolean = { fp, shortId ->
            val chats = AppStateStore.privateMessages.value
            chats.containsKey("contact_$fp") || chats.containsKey(shortId)
        },
        isKnownGroupMember: (fingerprint: String) -> Boolean = { false }
    ): Boolean {
        if (noiseKey.size != 32 || signingKey.size != 32) return false
        val incomingHex = FriendInvite.normalizeNostrNpub(nostrNpub)
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return false

        val existingOwner = favorites.findNoiseKey(nostrNpub)
        if (existingOwner != null && !existingOwner.contentEquals(noiseKey)) {
            return false
        }

        val storedNpubHex = favorites.findNostrPubkey(noiseKey)
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
        if (storedNpubHex != null && storedNpubHex != incomingHex) {
            return false
        }

        val fingerprint = ContactIdentityResolver.fingerprintHex(noiseKey)
        val shortPeerID = ContactIdentityResolver.peerIdForNoiseKey(noiseKey)
        val authSigningKey = identityManager.getAuthenticatedSigningKey(fingerprint)
        if (authSigningKey != null && !authSigningKey.contentEquals(signingKey)) {
            return false
        }
        // The key of an earlier signed invite stays, or whoever got hold of the Nostr key alone could
        // take the person's place in groups. Only a Noise session proves another one.
        val invitedSigningKey = favorites.getFavoriteStatus(noiseKey)?.peerSigningPublicKey
        if (authSigningKey == null && invitedSigningKey != null &&
            !invitedSigningKey.contentEquals(signingKey)
        ) {
            return false
        }
        val liveMeshSigningKey = meshService?.getPeerInfo(shortPeerID)
            ?.takeIf { it.noisePublicKey?.contentEquals(noiseKey) == true }
            ?.signingPublicKey
        if (liveMeshSigningKey != null && !liveMeshSigningKey.contentEquals(signingKey)) {
            return false
        }

        // Whoever holds the Noise key named this npub over a session, and now the npub signed for them.
        val claimedNpubHex = favorites.getFavoriteStatus(noiseKey)?.claimedNostrPublicKey
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
        if (storedNpubHex == incomingHex || claimedNpubHex == incomingHex) {
            return true
        }

        val noiseKeyHex = ContactIdentityResolver.noiseKeyHex(noiseKey)
        val isContact = favorites.getFavoriteStatus(noiseKey) != null ||
            authSigningKey != null ||
            identityManager.isVerifiedFingerprint(fingerprint) ||
            isKnownGroupMember(fingerprint) ||
            hasExistingPrivateConversation(fingerprint, shortPeerID)
        val wasSeen = liveMeshSigningKey != null ||
            identityManager.getCachedNoiseFingerprint(noiseKeyHex) != null

        // A key that contradicts the one we know has been refused above.
        return when {
            isContact -> hasVerifiedEd25519Binding && authSigningKey != null
            wasSeen -> hasVerifiedEd25519Binding && (isAcceptedByUser || liveMeshSigningKey != null)
            else -> true
        }
    }

    fun cacheVerifiedInviteIdentity(
        invite: InviteIdentity,
        identityManager: SecureIdentityStateManager,
        peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ) {
        val fingerprint = invite.noiseFingerprint
        val shortPeerID = invite.shortPeerID
        val noiseKeyHex = invite.noiseKeyHex
        identityManager.cachePeerIdentities(
            listOf(
                SecureIdentityStateManager.CachedPeerIdentity(
                    peerID = shortPeerID,
                    fingerprint = fingerprint,
                    noiseKeyHex = noiseKeyHex,
                    nickname = invite.nickname
                )
            )
        )
        invite.nostrPubkeyHex?.let { pubkeyHex ->
            peerInteropStore.recordAccountDmAlias("nostr_${pubkeyHex.take(16)}", pubkeyHex)
            // Everyone reads the legacy format, so somebody seen to use it keeps it until they change.
            if (peerInteropStore.mode(pubkeyHex) != NostrPeerWireMode.BITCHAT_LEGACY_V2) {
                peerInteropStore.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, pubkeyHex)
            }
        }
    }

    fun isGroupMemberKnown(context: Context, fingerprint: String): Boolean =
        runCatching {
            GroupRuntime.getInstance(context)
                .groups
                .value
                .any { summary -> summary.members.any { it.fingerprint.equals(fingerprint, ignoreCase = true) } }
        }.getOrDefault(false)
}
