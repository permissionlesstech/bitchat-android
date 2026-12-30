package com.bitchat.android.nostr.dm

import android.os.Build
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.UnifiedMeshService
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.service.MeshServiceHolder
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class NostrTransportFavoriteTest {
    private val app = RuntimeEnvironment.getApplication()
    private val interopFile = File(app.cacheDir, "nostr-favorite-${UUID.randomUUID()}.bin")

    @Before
    fun setUp() {
        NostrPeerInteropStore.shared.resetForTesting(interopFile, InMemoryConversationStorageCipher())
        val signingKey = Ed25519PrivateKeyParameters(ByteArray(32) { 3 }, 0)
        val mesh = mock<UnifiedMeshService>()
        whenever(mesh.myPeerID).thenReturn("1122334455667788")
        whenever(mesh.getStaticNoisePublicKey()).thenReturn(ByteArray(32) { 7 })
        whenever(mesh.getSigningPublicKey()).thenReturn(signingKey.generatePublicKey().encoded)
        whenever(mesh.signData(any())).thenAnswer {
            val data = it.getArgument<ByteArray>(0)
            Ed25519Signer().run {
                init(true, signingKey)
                update(data, 0, data.size)
                generateSignature()
            }
        }
        setMesh(mesh)
    }

    @After
    fun tearDown() {
        setMesh(null)
        NostrPeerInteropStore.shared.resetForTesting()
        interopFile.delete()
    }

    @Test
    fun `only peers seen to use the new format get the long signed favorite`() {
        val sender = NostrIdentity.generate()
        val plain = FavoriteControlMessage.encode(true, sender.npub)

        assertEquals(plain, favoriteSentTo(null, sender))
        assertEquals(plain, favoriteSentTo(NostrPeerWireMode.BITCHAT_LEGACY_V2, sender))
        assertTrue(
            FavoriteControlMessage.hasSignedIdentityBundle(
                favoriteSentTo(NostrPeerWireMode.BITCHAT_NIP44_V2, sender)
            )
        )
    }

    private fun favoriteSentTo(mode: NostrPeerWireMode?, sender: NostrIdentity): String {
        val recipient = NostrIdentity.generate()
        mode?.let { NostrPeerInteropStore.shared.recordMode(it, recipient.publicKeyHex) }
        val sent = mutableListOf<NostrEvent>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            accountIdentityProvider = { sender },
            dmRelayResolverProvider = {
                DmRelayListResolver(
                    subscribe = { _, _, _, _ -> },
                    unsubscribe = {},
                    peerInteropStore = NostrPeerInteropStore.shared,
                    relayTargetsProvider = { emptyList() }
                )
            },
            accountEventSender = { event, _ -> sent += event },
            accountInboxEventSender = { _, _ -> },
            dispatcher = Dispatchers.Unconfined
        )
        // Our Nostr identity is stored with the AndroidKeyStore, which JVM tests lack.
        Mockito.mockConstruction(SecureIdentityStateManager::class.java).use {
            try {
                transport.sendFavoriteNotification(
                    to = "8877665544332211",
                    isFavorite = true,
                    recipientNpubHint = recipient.npub
                )
            } finally {
                NostrIdentityBridge.clearAllAssociations(app)
            }
        }
        val embedded = requireNotNull(NostrProtocol.decryptPrivateMessage(sent.first(), recipient)).first
        val packet = requireNotNull(
            NostrEmbeddedPacketDecoder.decodeBounded(embedded.removePrefix("bitchat1:"))
                ?.let(BitchatPacket::fromBinaryData)
        )
        return requireNotNull(NoisePayload.decode(packet.payload)?.data?.let(PrivateMessagePacket::decode)).content
    }

    private fun setMesh(mesh: UnifiedMeshService?) {
        MeshServiceHolder::class.java.getDeclaredField("unifiedMeshService").apply {
            isAccessible = true
            set(MeshServiceHolder, mesh)
        }
    }
}
