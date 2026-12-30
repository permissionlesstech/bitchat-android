package com.bitchat.android.invite

import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.nostr.protocol.NostrCrypto
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * An invitation to a private group, wire-identical to `CrewInvite` on iOS.
 *
 * It holds no key of the group, so nobody can join with the link alone: it introduces the inviter,
 * who then adds whoever accepted. See docs/PRIVATE_GROUPS.md.
 */
class GroupInvite private constructor(
    groupID: ByteArray,
    val groupName: String,
    val isCrewModeEnabled: Boolean,
    override val nickname: String,
    noisePublicKey: ByteArray,
    signingPublicKey: ByteArray,
    override val nostrNpub: String,
    inviteToken: ByteArray,
    bindingSignature: ByteArray,
    ed25519BindingSignature: ByteArray?
) : InviteIdentity {
    private val _groupID = groupID.copyOf()
    private val _noisePublicKey = noisePublicKey.copyOf()
    private val _signingPublicKey = signingPublicKey.copyOf()
    private val _inviteToken = inviteToken.copyOf()
    private val _bindingSignature = bindingSignature.copyOf()
    private val _ed25519BindingSignature = ed25519BindingSignature?.copyOf()

    val groupID: ByteArray get() = _groupID.copyOf()
    override val noisePublicKey: ByteArray get() = _noisePublicKey.copyOf()
    override val signingPublicKey: ByteArray get() = _signingPublicKey.copyOf()

    /** Checked where the invite is made: there is none with a second signature that is wrong. */
    override val hasVerifiedEd25519Binding: Boolean get() = _ed25519BindingSignature != null

    val groupConversationID: String get() = GroupIds.peerID(_groupID)

    fun universalUrl(useFragment: Boolean = true): String =
        InviteLink.universalUrl(NAME, parameters(), useFragment)

    /** For QR codes, which then open without the internet. */
    val customSchemeUrl: String get() = InviteLink.customSchemeUrl(NAME, parameters())

    /** [format] takes the group's name, the link and both stores. */
    fun sharePayloadText(format: String): String = String.format(
        // Without a locale, so that no bidi marks end up in the link.
        Locale.ROOT,
        format,
        groupName,
        universalUrl(),
        ChannelShare.APP_STORE_URL,
        ChannelShare.PLAY_STORE_URL
    )

    private fun parameters(): List<Pair<String, String>> = buildList {
        add("v" to VERSION)
        add("g" to Base64UrlCoding.encode(_groupID))
        add("gn" to groupName)
        add("c" to if (isCrewModeEnabled) "1" else "0")
        add("n" to nickname)
        add("k" to Base64UrlCoding.encode(_noisePublicKey))
        add("s" to Base64UrlCoding.encode(_signingPublicKey))
        add("p" to nostrNpub)
        add("t" to Base64UrlCoding.encode(_inviteToken))
        add("b" to Base64UrlCoding.encode(_bindingSignature))
        _ed25519BindingSignature?.let { add("e" to Base64UrlCoding.encode(it)) }
    }

    companion object {
        private const val NAME = "crew"
        private const val VERSION = "1"
        private const val TOKEN_LENGTH = 8
        private val BINDING_DOMAIN = "bitchat-crew-invite-v1".toByteArray()
        private val ED25519_BINDING_DOMAIN = "bitchat-crew-invite-ed25519-v1".toByteArray()

        /** Null if our keys are not ready or do not sign. */
        fun makeSigned(
            group: BitchatGroup,
            nickname: String,
            noisePublicKey: ByteArray,
            signingPublicKey: ByteArray,
            nostrIdentity: NostrIdentity,
            inviteToken: ByteArray = ByteArray(TOKEN_LENGTH).also(SecureRandom()::nextBytes),
            signWithEd25519: (ByteArray) -> ByteArray?
        ): GroupInvite? {
            if (noisePublicKey.size != 32 || signingPublicKey.size != 32) return null
            val groupName = group.name.trim()
            if (!BitchatGroup.isValidName(groupName)) return null
            val npub = FriendInvite.normalizeNostrNpub(nostrIdentity.npub) ?: return null
            val content = Content(
                group.groupID, groupName, group.crewModeEnabled,
                noisePublicKey, signingPublicKey, inviteToken
            )
            val signature = runCatching {
                NostrCrypto.schnorrSign(content.digest(), nostrIdentity.privateKeyHex)
            }.getOrNull()?.dataFromHexString() ?: return null
            val coSignature = signWithEd25519(content.ed25519Digest(npub) ?: return null) ?: return null
            return verified(
                content, FriendInvite.sanitizedNickname(nickname), npub, signature, coSignature
            )
        }

        fun parse(rawText: String): GroupInvite? = InviteLink.findIn(rawText, ::parseUrl)

        fun parseUrl(rawUrl: String): GroupInvite? {
            val params = InviteLink.parameters(rawUrl, NAME) ?: return null
            if (params["v"] != VERSION) return null
            fun bytes(name: String, size: Int): ByteArray? =
                params[name]?.let(Base64UrlCoding::decode)?.takeIf { it.size == size }

            val groupName = params["gn"]?.trim()?.takeIf(BitchatGroup::isValidName) ?: return null
            // Neither signature covers it, so a long one is cut rather than refused.
            val nickname = params["n"]?.takeIf(String::isNotBlank)
                ?.let(FriendInvite::sanitizedNickname) ?: return null
            val content = Content(
                groupID = bytes("g", BitchatGroup.GROUP_ID_LENGTH) ?: return null,
                groupName = groupName,
                isCrewModeEnabled = params["c"] == "1",
                noisePublicKey = bytes("k", 32) ?: return null,
                signingPublicKey = bytes("s", 32) ?: return null,
                inviteToken = bytes("t", TOKEN_LENGTH) ?: return null
            )
            val coSignature = params["e"]?.let { bytes("e", 64) ?: return null }
            return verified(
                content,
                nickname,
                FriendInvite.normalizeNostrNpub(params["p"]) ?: return null,
                bytes("b", 64) ?: return null,
                coSignature
            )
        }

        private fun verified(
            content: Content,
            nickname: String,
            npub: String,
            signature: ByteArray,
            coSignature: ByteArray?
        ): GroupInvite? {
            val pubkeyHex = ContactIdentityResolver.nostrPubkeyHex(npub) ?: return null
            val isSigned = runCatching {
                NostrCrypto.schnorrVerify(content.digest(), signature.hexEncodedString(), pubkeyHex)
            }.getOrDefault(false)
            if (!isSigned) return null
            if (coSignature != null) {
                val digest = content.ed25519Digest(npub) ?: return null
                if (!InviteLink.verifyEd25519(content.signingPublicKey, digest, coSignature)) return null
            }
            return GroupInvite(
                content.groupID, content.groupName, content.isCrewModeEnabled, nickname,
                content.noisePublicKey, content.signingPublicKey, npub, content.inviteToken,
                signature, coSignature
            )
        }
    }

    /** What both signatures cover. The nickname is not part of it, as on iOS. */
    private class Content(
        val groupID: ByteArray,
        val groupName: String,
        val isCrewModeEnabled: Boolean,
        val noisePublicKey: ByteArray,
        val signingPublicKey: ByteArray,
        val inviteToken: ByteArray
    ) {
        fun digest(): ByteArray = digest(BINDING_DOMAIN)

        fun ed25519Digest(npub: String): ByteArray? =
            ContactIdentityResolver.nostrPubkeyHex(npub)?.dataFromHexString()
                ?.takeIf { it.size == 32 }
                ?.let { digest(ED25519_BINDING_DOMAIN, it) }

        private fun digest(domain: ByteArray, suffix: ByteArray = ByteArray(0)): ByteArray =
            MessageDigest.getInstance("SHA-256").run {
                update(domain)
                update(groupID)
                update(MessageDigest.getInstance("SHA-256").digest(groupName.toByteArray(Charsets.UTF_8)))
                update(if (isCrewModeEnabled) 1.toByte() else 0.toByte())
                update(noisePublicKey)
                update(signingPublicKey)
                update(inviteToken)
                digest(suffix)
            }
    }
}
