package com.bitchat.android.invite

import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.nostr.NostrPeerWireMode
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import android.content.Context
import android.os.Build

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class FriendInviteTest {

    @After
    fun tearDown() {
        FavoritesPersistenceService.resetForTesting()
    }

    private fun makeEd25519KeyPair(seedByte: Byte): Pair<Ed25519PrivateKeyParameters, ByteArray> {
        val priv = Ed25519PrivateKeyParameters(ByteArray(32) { (it + seedByte).toByte() }, 0)
        return priv to priv.generatePublicKey().encoded
    }

    private fun signEd25519(priv: Ed25519PrivateKeyParameters, message: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    @Test
    fun `round-trips universal fragment, legacy query, QR deep link, and share payload text`() {
        val noiseKey = ByteArray(32) { (it + 1).toByte() }
        val (edPriv, edPub) = makeEd25519KeyPair(0x21)
        val nostr = NostrIdentity.generate()

        val invite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "alice & bob #1 = who? +more",
                noisePublicKey = noiseKey,
                signingPublicKey = edPub,
                nostrIdentity = nostr,
                signWithEd25519 = { signEd25519(edPriv, it) }
            )
        )
        assertTrue(invite.hasVerifiedEd25519Binding)

        val fragmentUrl = requireNotNull(invite.universalUrl(useFragment = true))
        assertTrue(fragmentUrl.startsWith("https://bitchat.free/invite#"))
        assertFalse(fragmentUrl.contains("https://bitchat.free/invite?"))
        assertEquals(invite, FriendInvite.parse(fragmentUrl))

        val legacyQueryUrl = requireNotNull(invite.universalUrl(useFragment = false))
        assertTrue(legacyQueryUrl.startsWith("https://bitchat.free/invite?"))
        assertEquals(invite, FriendInvite.parse(legacyQueryUrl))
        // Stray non-invite fragment must not hide a legacy `?` query invite.
        assertEquals(invite, FriendInvite.parse("$legacyQueryUrl#source=message"))

        val qrUrl = requireNotNull(invite.qrCodeUrl)
        assertTrue(qrUrl.startsWith("bitchat://invite?"))
        assertEquals(invite, FriendInvite.parse(qrUrl))

        val shareText = invite.sharePayloadText()
        assertTrue(shareText.contains(ChannelShare.APP_STORE_URL))
        assertTrue(shareText.contains(ChannelShare.PLAY_STORE_URL))
        assertEquals(invite, FriendInvite.parse(shareText))

        // Surrounded by RTL BiDi isolate marks and punctuation, as messaging apps often paste.
        val bidiWrapped = "سلام \u2068$fragmentUrl\u2069!"
        assertEquals(invite, FriendInvite.parse(bidiWrapped))
    }

    @Test
    fun `rejects cleartext http, tampered keys, and forged Schnorr or Ed25519 signatures`() {
        val noiseKey = ByteArray(32) { (it + 3).toByte() }
        val (edPriv, edPub) = makeEd25519KeyPair(0x33)
        val nostr = NostrIdentity.generate()
        val invite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "alice",
                noisePublicKey = noiseKey,
                signingPublicKey = edPub,
                nostrIdentity = nostr,
                signWithEd25519 = { signEd25519(edPriv, it) }
            )
        )

        val fragmentUrl = requireNotNull(invite.universalUrl(useFragment = true))
        val cleartextUrl = fragmentUrl.replaceFirst("https://", "http://")
        assertNull(FriendInvite.parse(cleartextUrl))

        val attackerNostr = NostrIdentity.generate()
        val swappedNpubUrl = fragmentUrl.replace(invite.nostrNpub, attackerNostr.npub)
        assertNull(FriendInvite.parse(swappedNpubUrl))

        val (_, otherEdPub) = makeEd25519KeyPair(0x55)
        val swappedEdKeyUrl = fragmentUrl.replace(
            Base64UrlCoding.encode(edPub),
            Base64UrlCoding.encode(otherEdPub)
        )
        assertNull(FriendInvite.parse(swappedEdKeyUrl))
    }

    @Test
    fun `favoriteAcceptancePayload fits 255 bytes without Ed25519 and verifies sender pubkey`() {
        val noiseKey = ByteArray(32) { (it + 9).toByte() }
        val (edPriv, edPub) = makeEd25519KeyPair(0x41)
        val nostr = NostrIdentity.generate()
        val invite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "bob",
                noisePublicKey = noiseKey,
                signingPublicKey = edPub,
                nostrIdentity = nostr,
                signWithEd25519 = { signEd25519(edPriv, it) }
            )
        )

        val meshPayload = invite.favoriteAcceptancePayload(includeEd25519Binding = false)
        assertTrue(meshPayload.toByteArray(Charsets.UTF_8).size <= 255)
        val parsedMesh = requireNotNull(
            FriendInvite.parseFavoriteAcceptancePayload(meshPayload, nostr.publicKeyHex, "bob")
        )
        assertFalse(parsedMesh.hasVerifiedEd25519Binding)
        assertTrue(parsedMesh.noisePublicKey.contentEquals(noiseKey))

        val nostrPayload = invite.favoriteAcceptancePayload(includeEd25519Binding = true)
        assertTrue(nostrPayload.toByteArray(Charsets.UTF_8).size > 255)
        val parsedNostr = requireNotNull(
            FriendInvite.parseFavoriteAcceptancePayload(nostrPayload, nostr.publicKeyHex, "bob")
        )
        assertTrue(parsedNostr.hasVerifiedEd25519Binding)

        // Mismatched expected Nostr sender pubkey or duplicate ed25519= token must fail closed.
        val impostor = NostrIdentity.generate()
        assertNull(
            FriendInvite.parseFavoriteAcceptancePayload(nostrPayload, impostor.publicKeyHex, "bob")
        )
        assertNull(
            FriendInvite.parseFavoriteAcceptancePayload("$nostrPayload:ed25519=AAAA", nostr.publicKeyHex, "bob")
        )
    }

    @Test
    fun `unauthenticated binding policy protects locally known BLE peers against Nostr hijacking`() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("invite-policy-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        FavoritesPersistenceService.initializeForTesting(identityManager)
        val favorites = FavoritesPersistenceService.shared

        val blePeerNoise = ByteArray(32) { (it + 0x10).toByte() }
        val (blePeerEdPriv, blePeerEdPub) = makeEd25519KeyPair(0x60)
        val (_, attackerEdPub) = makeEd25519KeyPair(0x70)
        val attackerNostr = NostrIdentity.generate()
        val realNostr = NostrIdentity.generate()

        // Peer is already known over BLE with an authenticated signing key, without an npub yet.
        val fingerprint = FriendInvite(
            nickname = "ble-friend",
            noisePublicKey = blePeerNoise,
            signingPublicKey = blePeerEdPub,
            nostrNpub = realNostr.npub,
            bindingSignature = ByteArray(64)
        ).noiseFingerprint
        identityManager.storeAuthenticatedPeerState(
            fingerprint,
            AuthenticatedPeerState(PeerCapabilities.NONE, blePeerEdPub)
        )

        // Attacker signs a valid Schnorr invite pairing blePeerNoise with attackerNostr (no valid Ed25519 proof for blePeerEdPriv).
        val hijackAttempt = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "hijacker",
                noisePublicKey = blePeerNoise,
                signingPublicKey = attackerEdPub,
                nostrIdentity = attackerNostr
            )
        )
        assertFalse(
            FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                noiseKey = hijackAttempt.noisePublicKey,
                signingKey = hijackAttempt.signingPublicKey,
                nostrNpub = hijackAttempt.nostrNpub,
                hasVerifiedEd25519Binding = hijackAttempt.hasVerifiedEd25519Binding,
                favorites = favorites,
                identityManager = identityManager
            )
        )

        // Legitimate co-signed invite from the BLE peer's authenticated Ed25519 key succeeds.
        val legitimateInvite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "ble-friend",
                noisePublicKey = blePeerNoise,
                signingPublicKey = blePeerEdPub,
                nostrIdentity = realNostr,
                signWithEd25519 = { signEd25519(blePeerEdPriv, it) }
            )
        )
        assertTrue(
            FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                noiseKey = legitimateInvite.noisePublicKey,
                signingKey = legitimateInvite.signingPublicKey,
                nostrNpub = legitimateInvite.nostrNpub,
                hasVerifiedEd25519Binding = legitimateInvite.hasVerifiedEd25519Binding,
                favorites = favorites,
                identityManager = identityManager
            )
        )
    }

    @Test
    fun `matches iOS Swift golden vector byte for byte across URLs and favorite acceptance bundles`() {
        val expectedNpub = "npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv"
        val expectedPubkeyHex = "7c3f0429768437a942f1818ef1616c609b7a6d8a8dd245e179c8c0838e7d169d"
        val expectedUniversalUrl =
            "https://bitchat.free/invite#v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
        val expectedLegacyUrl =
            "https://bitchat.free/invite?v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
        val expectedDeepLinkUrl =
            "bitchat://invite?v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
        val expectedFullAcceptance =
            "[FAVORITED]:npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv:AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA:5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA:brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA:ed25519=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
        val expectedMeshAcceptance =
            "[FAVORITED]:npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv:AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA:5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA:brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA"

        val parsed = requireNotNull(FriendInvite.parse(expectedUniversalUrl))
        assertEquals("alice & bob", parsed.nickname)
        assertEquals(expectedNpub, parsed.nostrNpub)
        assertEquals(expectedPubkeyHex, parsed.nostrPubkeyHex)
        assertTrue(parsed.noisePublicKey.contentEquals(ByteArray(32) { (it + 1).toByte() }))
        assertTrue(parsed.hasVerifiedEd25519Binding)

        val bindingDigestHex = FriendInvite.bindingDigest(parsed.noisePublicKey, parsed.signingPublicKey)
            .joinToString("") { "%02x".format(it) }
        val edDigestHex = requireNotNull(
            FriendInvite.ed25519BindingDigest(parsed.noisePublicKey, parsed.signingPublicKey, parsed.nostrNpub)
        ).joinToString("") { "%02x".format(it) }
        assertEquals("e255150552b5e904c2cab083119b5b0951214d19716b2c866da31f53ecc0e399", bindingDigestHex)
        assertEquals("979be2b504417f6d46083d1902f47062641cbf66f493bb73e07295c81535129f", edDigestHex)

        assertEquals(expectedUniversalUrl, parsed.universalUrl(useFragment = true))
        assertEquals(expectedLegacyUrl, parsed.universalUrl(useFragment = false))
        assertEquals(expectedDeepLinkUrl, parsed.deepLinkUrl)
        assertEquals(
            "$expectedFullAcceptance:name=" + Base64UrlCoding.encode("alice & bob".toByteArray()),
            parsed.favoriteAcceptancePayload(includeEd25519Binding = true)
        )
        assertEquals(expectedMeshAcceptance, parsed.favoriteAcceptancePayload(includeEd25519Binding = false))
        assertEquals(parsed, FriendInvite.parse(expectedLegacyUrl))
        assertEquals(parsed, FriendInvite.parse(expectedDeepLinkUrl))
        assertEquals(
            parsed,
            FriendInvite.parseFavoriteAcceptancePayload(
                content = expectedFullAcceptance,
                expectedSenderPubkeyHex = expectedPubkeyHex,
                nickname = "alice & bob"
            )
        )
    }

    @Test
    fun `acceptance over Nostr says who accepted, and older ones without a name still count`() {
        val (edPriv, edPub) = makeEd25519KeyPair(0x21)
        val nostr = NostrIdentity.generate()
        val invite = requireNotNull(
            FriendInvite.makeSigned(
                nickname = "zoë: the 2nd",
                noisePublicKey = ByteArray(32) { (it + 1).toByte() },
                signingPublicKey = edPub,
                nostrIdentity = nostr,
                signWithEd25519 = { signEd25519(edPriv, it) }
            )
        )
        fun nameIn(payload: String) =
            FriendInvite.parseFavoriteAcceptancePayload(payload, nostr.publicKeyHex, "sender")?.nickname

        val payload = invite.favoriteAcceptancePayload(includeEd25519Binding = true)
        assertEquals("zoë: the 2nd", nameIn(payload))
        assertEquals("sender", nameIn(payload.substringBefore(":name=")))
        assertEquals("sender", nameIn(payload.substringBefore(":name=") + ":name=%%%"))
    }

    @Test
    fun `the signing key of an earlier invite is neither replaced nor contradicted`() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("invite-key-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        FavoritesPersistenceService.initializeForTesting(identityManager)
        val favorites = FavoritesPersistenceService.shared

        val noiseKey = ByteArray(32) { (it + 0x10).toByte() }
        val nostr = NostrIdentity.generate()
        fun signedWith(seed: Byte): FriendInvite {
            val (edPriv, edPub) = makeEd25519KeyPair(seed)
            return requireNotNull(
                FriendInvite.makeSigned("alice", noiseKey, edPub, nostr) { signEd25519(edPriv, it) }
            )
        }
        fun canBind(invite: FriendInvite) =
            FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                noiseKey = invite.noisePublicKey,
                signingKey = invite.signingPublicKey,
                nostrNpub = invite.nostrNpub,
                hasVerifiedEd25519Binding = invite.hasVerifiedEd25519Binding,
                favorites = FavoritesPersistenceService.shared,
                identityManager = identityManager
            )

        val first = signedWith(0x60)
        val other = signedWith(0x70)
        assertTrue(canBind(first))
        favorites.establishFavorite(noiseKey, first.nostrNpub, "alice", first.signingPublicKey, isMutual = false)
        assertTrue(canBind(first))
        assertFalse(canBind(other))

        favorites.updateFromInvite(noiseKey, "alice", other.signingPublicKey)
        favorites.establishFavorite(noiseKey, other.nostrNpub, "alice", other.signingPublicKey, isMutual = false)
        fun keptKey() = FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)?.peerSigningPublicKey?.toList()
        assertEquals(first.signingPublicKey.toList(), keptKey())
        // Also after a restart.
        FavoritesPersistenceService.resetForTesting()
        FavoritesPersistenceService.initializeForTesting(identityManager)
        assertEquals(first.signingPublicKey.toList(), keptKey())

        // A Noise session is proof of another key.
        identityManager.storeAuthenticatedPeerState(
            first.noiseFingerprint,
            AuthenticatedPeerState(PeerCapabilities.NONE, other.signingPublicKey)
        )
        assertTrue(canBind(other))
        assertFalse(canBind(first))
    }

    @Test
    fun `an invite wins over people who only named its npub, but not over an earlier invite`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("invite-npub-claim-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        FavoritesPersistenceService.initializeForTesting(identityManager)
        val favorites = FavoritesPersistenceService.shared

        val nostr = NostrIdentity.generate()
        fun inviteFor(seed: Byte): FriendInvite {
            val (edPriv, edPub) = makeEd25519KeyPair(seed)
            val noiseKey = ByteArray(32) { (it + seed).toByte() }
            return requireNotNull(
                FriendInvite.makeSigned("alice", noiseKey, edPub, nostr) { signEd25519(edPriv, it) }
            )
        }
        fun canBind(invite: FriendInvite) =
            FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                noiseKey = invite.noisePublicKey,
                signingKey = invite.signingPublicKey,
                nostrNpub = invite.nostrNpub,
                hasVerifiedEd25519Binding = invite.hasVerifiedEd25519Binding,
                favorites = favorites,
                identityManager = identityManager
            )

        val invite = inviteFor(0x10)
        val stranger = ByteArray(32) { 0x55 }
        val ownFavorite = ByteArray(32) { 0x66 }
        favorites.updateFavoriteStatus(ownFavorite, "bob", true)
        favorites.updateNostrPublicKey(stranger, invite.nostrNpub)
        favorites.updateNostrPublicKey(ownFavorite, invite.nostrNpub)

        assertTrue(canBind(invite))
        favorites.establishFavorite(
            invite.noisePublicKey, invite.nostrNpub, "alice", invite.signingPublicKey, isMutual = true
        )
        assertEquals(invite.noisePublicKey.toList(), favorites.findNoiseKey(invite.nostrNpub)?.toList())
        assertNull(favorites.findNostrPubkey(stranger))
        assertNull(favorites.findNostrPubkey(ownFavorite))

        assertFalse(canBind(inviteFor(0x20)))
    }

    @Test
    fun `a name cannot turn the text around it or break the line`() {
        assertEquals("alice", FriendInvite.sanitizedNickname("\u202Eal\u2066i\nce\u0000\u200F"))
        assertEquals("friend", FriendInvite.sanitizedNickname("\u202E\n"))
        // Joiners hold emoji together.
        assertEquals("👩\u200D🚀", FriendInvite.sanitizedNickname("👩\u200D🚀"))
    }

    @Test
    fun `only peers with private groups get the signed favorite over the mesh`() {
        val context = RuntimeEnvironment.getApplication()
        val npub = NostrIdentity.generate().npub
        val (edPriv, edPub) = makeEd25519KeyPair(0x21)
        val mesh = mock<MeshService>()
        whenever(mesh.getStaticNoisePublicKey()).thenReturn(ByteArray(32) { (it + 1).toByte() })
        whenever(mesh.getSigningPublicKey()).thenReturn(edPub)
        whenever(mesh.signData(any())).thenAnswer { signEd25519(edPriv, it.getArgument(0)) }
        fun peer(id: String, capabilities: PeerCapabilities?) = whenever(mesh.getPeerInfo(id)).thenReturn(
            PeerInfo(id, id, true, true, null, null, true, 0L, capabilities)
        )
        peer("new", PeerCapabilities.GROUPS)
        peer("old", PeerCapabilities.NONE)
        fun control(peerID: String, isFavorite: Boolean) =
            FriendInviteSupport.meshFavoriteControl(context, mesh, peerID, isFavorite, npub)

        val plain = FavoriteControlMessage.encode(true, npub)
        assertEquals(plain, control("old", true))
        assertEquals(plain, control("stranger", true))
        // Our Nostr identity is stored with the AndroidKeyStore, which JVM tests lack.
        Mockito.mockConstruction(SecureIdentityStateManager::class.java).use {
            try {
                assertTrue(FavoriteControlMessage.hasSignedIdentityBundle(control("new", true)))
            } finally {
                NostrIdentityBridge.clearAllAssociations(context)
            }
        }
        assertEquals(FavoriteControlMessage.encode(false, npub), control("new", false))
    }

    @Test
    fun `someone merely seen nearby can be added with a co-signed invite, but not add themselves from afar`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("invite-nearby-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        FavoritesPersistenceService.initializeForTesting(identityManager)

        val noiseKey = ByteArray(32) { (it + 0x10).toByte() }
        val (edPriv, edPub) = makeEd25519KeyPair(0x60)
        val coSigned = requireNotNull(
            FriendInvite.makeSigned("alice", noiseKey, edPub, NostrIdentity.generate()) { signEd25519(edPriv, it) }
        )
        val mesh = mock<MeshService>()
        fun seesPeerWith(signingKey: ByteArray?) {
            val info = signingKey?.let {
                PeerInfo(coSigned.shortPeerID, "alice", true, true, noiseKey, it, true, 0L)
            }
            whenever(mesh.getPeerInfo(coSigned.shortPeerID)).thenReturn(info)
        }
        fun canBind(
            isAcceptedByUser: Boolean,
            isCoSigned: Boolean = true,
            isGroupMember: Boolean = false
        ) = FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
            noiseKey = noiseKey,
            signingKey = edPub,
            nostrNpub = coSigned.nostrNpub,
            hasVerifiedEd25519Binding = isCoSigned,
            favorites = FavoritesPersistenceService.shared,
            identityManager = identityManager,
            meshService = mesh,
            isAcceptedByUser = isAcceptedByUser,
            isKnownGroupMember = { isGroupMember }
        )
        // The app remembers everyone it has seen.
        identityManager.cacheNoiseFingerprint(coSigned.noiseKeyHex, coSigned.noiseFingerprint)

        seesPeerWith(edPub)
        assertTrue(canBind(isAcceptedByUser = true))
        assertTrue(canBind(isAcceptedByUser = false))
        assertFalse(canBind(isAcceptedByUser = true, isCoSigned = false))

        seesPeerWith(null)
        assertTrue(canBind(isAcceptedByUser = true))
        assertFalse(canBind(isAcceptedByUser = false))

        seesPeerWith(makeEd25519KeyPair(0x70).second)
        assertFalse(canBind(isAcceptedByUser = true))

        // For a contact it takes the key that a Noise session has proven.
        seesPeerWith(edPub)
        assertFalse(canBind(isAcceptedByUser = true, isGroupMember = true))
        identityManager.setVerifiedFingerprint(coSigned.noiseFingerprint, true)
        assertFalse(canBind(isAcceptedByUser = true))
    }

    @Test
    fun `an invite does not change the format of someone seen to use the old one`() {
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("invite-mode-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val identityManager = SecureIdentityStateManager(prefs, testOnly = true)
        val store = NostrPeerInteropStore()
        val invite = requireNotNull(
            FriendInvite.makeSigned("alice", ByteArray(32) { 1 }, makeEd25519KeyPair(1).second, NostrIdentity.generate())
        )
        val pubkey = requireNotNull(invite.nostrPubkeyHex)

        FriendInviteSupport.cacheVerifiedInviteIdentity(invite, identityManager, store)
        assertEquals(NostrPeerWireMode.BITCHAT_NIP44_V2, store.mode(pubkey))
        store.recordMode(NostrPeerWireMode.BITCHAT_LEGACY_V2, pubkey)
        FriendInviteSupport.cacheVerifiedInviteIdentity(invite, identityManager, store)
        assertEquals(NostrPeerWireMode.BITCHAT_LEGACY_V2, store.mode(pubkey))
    }
}
