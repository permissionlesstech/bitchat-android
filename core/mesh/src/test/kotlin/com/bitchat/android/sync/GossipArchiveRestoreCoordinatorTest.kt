package com.bitchat.android.sync

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.spam.SpamFilter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Date
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class GossipArchiveRestoreCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseNowMs = 1_700_000_000_000L
    private lateinit var peerManager: PeerManager

    private val localIdentity = syntheticIdentity("me", 0x11, 0x21)
    private val peerAlice = syntheticIdentity("alice", 0x31, 0x41)
    private val peerBob = syntheticIdentity("bob", 0x51, 0x61)

    @Before
    fun setUp() {
        AppStateStore.clear()
        peerManager = PeerManager()
    }

    @After
    fun tearDown() {
        peerManager.shutdown()
        AppStateStore.clear()
    }

    @Test
    fun `startup restore hydrates #mesh chronologically, deduplicates live messages, and keeps departed peers offline`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val nowMs = AtomicLong(baseNowMs)
        peerManager.clockMs = { nowMs.get() }
        val archiveFile = File(tempFolder.root, "sync/public-messages.bin")
        val archive = GossipMessageArchive(archiveFile)

        // Persist a 2-hour-old message from departed peer Alice + our own 1-hour-old message.
        val aliceAnnounce = signPacket(
            announcePacket(peerAlice, baseNowMs - 2 * 60 * 60 * 1_000L - 5_000L),
            peerAlice.signingPrivateKey
        )
        val aliceMessage = signPacket(
            broadcastMessage(peerAlice.peerID, baseNowMs - 2 * 60 * 60 * 1_000L, "alice-2h-ago"),
            peerAlice.signingPrivateKey
        )
        val ownMessage = signPacket(
            broadcastMessage(localIdentity.peerID, baseNowMs - 60 * 60 * 1_000L, "my-1h-ago"),
            localIdentity.signingPrivateKey
        )
        assertTrue(
            archive.saveSnapshot(
                GossipMessageArchive.ArchiveSnapshot(
                    messages = listOf(aliceMessage, ownMessage),
                    announcements = listOf(aliceAnnounce)
                )
            )
        )

        // Simulate a newer live message arriving in AppStateStore before async restore completes,
        // plus a duplicate of Alice's message already present.
        val newerLive = BitchatMessage(
            id = "LIVE-NEW-1",
            sender = "carol",
            content = "live-just-now",
            senderPeerID = "cccc1111cccc1111",
            timestamp = Date(baseNowMs - 1_000L)
        )
        AppStateStore.addPublicMessage(newerLive)

        val coordinator = createCoordinator(nowMs = nowMs)
        val manager = GossipSyncManager(
            myPeerID = localIdentity.peerID,
            scope = scope,
            configProvider = defaultConfig(),
            ioDispatcher = dispatcher,
            wallClockMs = { nowMs.get() },
            archive = archive,
            archiveRestoreHandler = coordinator
        )
        manager.start()
        scope.runCurrent()

        val timeline = AppStateStore.publicMessages.value
        assertEquals(
            listOf("alice-2h-ago", "my-1h-ago", "live-just-now"),
            timeline.map { it.content }
        )
        assertEquals(listOf("alice", "me", "carol"), timeline.map { it.sender })

        // Re-running hydration with the same messages must not duplicate rows.
        coordinator.onPublicMessagesRestored(
            GossipMessageArchive.ArchiveSnapshot(listOf(aliceMessage, ownMessage), listOf(aliceAnnounce))
        )
        assertEquals(3, AppStateStore.publicMessages.value.size)

        // Alice must be registered ONLY as an offline historical key, never an online ghost peer.
        assertTrue(peerManager.getActivePeerIDs().isEmpty())
        assertNull(peerManager.getPeerInfo(peerAlice.peerID))
        val historicalAlice = peerManager.getHistoricalPeerInfo(peerAlice.peerID)
        assertNotNull(historicalAlice)
        assertEquals("alice", historicalAlice!!.nickname)
        assertEquals(false, historicalAlice.isConnected)
        assertTrue(historicalAlice.signingPublicKey!!.contentEquals(peerAlice.signingPublicKey))
        manager.stop()
    }

    @Test
    fun `restored messages of a peer without a visible name are named after its ID`() {
        val nameless = syntheticIdentity(" \u200B", 0x71, 0x81)
        val announce = signPacket(
            announcePacket(nameless, baseNowMs - 5_000L), nameless.signingPrivateKey
        )
        val message = signPacket(
            broadcastMessage(nameless.peerID, baseNowMs - 1_000L, "hello"),
            nameless.signingPrivateKey
        )

        peerManager.clockMs = { baseNowMs }
        createCoordinator(nowMs = AtomicLong(baseNowMs)).onPublicMessagesRestored(
            GossipMessageArchive.ArchiveSnapshot(listOf(message), listOf(announce))
        )

        val name = "anon${nameless.peerID.take(4)}"
        assertEquals(name, AppStateStore.publicMessages.value.single().sender)
        assertEquals(name, peerManager.getHistoricalPeerInfo(nameless.peerID)!!.nickname)
    }

    @Test
    fun `fails closed on tampered signatures, missing keys, blocked peers, and key conflicts`() {
        val nowMs = AtomicLong(baseNowMs)
        peerManager.clockMs = { nowMs.get() }
        val bobFingerprint = ContactIdentityResolver.fingerprintHex(peerBob.noisePublicKey)

        val validAliceAnnounce = signPacket(announcePacket(peerAlice, baseNowMs - 10_000L), peerAlice.signingPrivateKey)
        val validAliceMsg = signPacket(
            broadcastMessage(peerAlice.peerID, baseNowMs - 5_000L, "valid-alice"),
            peerAlice.signingPrivateKey
        )
        val tamperedAliceMsg = validAliceMsg.copy(payload = "tampered-alice".toByteArray())

        val validBobAnnounce = signPacket(announcePacket(peerBob, baseNowMs - 9_000L), peerBob.signingPrivateKey)
        val validBobMsg = signPacket(
            broadcastMessage(peerBob.peerID, baseNowMs - 4_000L, "blocked-bob"),
            peerBob.signingPrivateKey
        )

        val unknownIdentity = syntheticIdentity("charlie", 0x71, 0x81)
        val unannouncedCharlieMsg = signPacket(
            broadcastMessage(unknownIdentity.peerID, baseNowMs - 3_000L, "unannounced-charlie"),
            unknownIdentity.signingPrivateKey
        )

        val ownMsg = signPacket(
            broadcastMessage(localIdentity.peerID, baseNowMs - 2_000L, "own-v1-msg"),
            localIdentity.signingPrivateKey
        )

        val coordinator = createCoordinator(
            nowMs = nowMs,
            blockedFingerprints = setOf(bobFingerprint)
        )

        val validated = coordinator.validateRestoredArchive(
            GossipMessageArchive.ArchiveSnapshot(
                messages = listOf(validAliceMsg, tamperedAliceMsg, validBobMsg, unannouncedCharlieMsg, ownMsg),
                announcements = listOf(validAliceAnnounce, validBobAnnounce)
            )
        )

        assertEquals(listOf("valid-alice", "own-v1-msg"), validated.messages.map { String(it.payload) })
        assertEquals(1, validated.announcements.size)
        assertEquals(peerAlice.peerID, validated.announcements[0].senderID.joinToString("") { "%02x".format(it) })

        // Conflicting persisted authenticated signing key must also reject Alice's archive entries.
        val conflictingCoordinator = createCoordinator(
            nowMs = nowMs,
            authenticatedSigningKey = { key ->
                if (key.contentEquals(peerAlice.noisePublicKey)) ByteArray(32) { 0x99.toByte() } else null
            }
        )
        val rejected = conflictingCoordinator.validateRestoredArchive(
            GossipMessageArchive.ArchiveSnapshot(
                messages = listOf(validAliceMsg),
                announcements = listOf(validAliceAnnounce)
            )
        )
        assertTrue(rejected.messages.isEmpty())
        assertTrue(rejected.announcements.isEmpty())
    }

    @Test
    fun `fifteen archived messages from one sender spaced across five hours hydrate cleanly while archive spam bursts are blocked`() {
        val nowMs = AtomicLong(baseNowMs)
        peerManager.clockMs = { nowMs.get() }
        val prevEnabled = SpamFilter.shared.enabled
        val prevDebugBypass = SpamFilter.shared.debugBypass
        SpamFilter.shared.enabled = true
        SpamFilter.shared.debugBypass = false
        SpamFilter.shared.reset()
        try {
            // Confirm global live SpamFilter.shared keeps its tight 1-hour backdate clamp.
            assertEquals(60L * 60L * 1_000L, SpamFilter.shared.config.maxBackdateMs)

            val fiveHoursMs = 5 * 60 * 60 * 1_000L
            val aliceAnnounce = signPacket(
                announcePacket(peerAlice, baseNowMs - fiveHoursMs - 10_000L),
                peerAlice.signingPrivateKey
            )
            val bobAnnounce = signPacket(
                announcePacket(peerBob, baseNowMs - 3 * 60 * 60 * 1_000L - 10_000L),
                peerBob.signingPrivateKey
            )
            val distinctTexts = listOf(
                "morning check-in from the harbor boardwalk",
                "coffee cart near south pier just opened",
                "spotted clear skies over the ridge trail",
                "ferry schedule shifted fifteen minutes later",
                "picking up fresh sourdough from the bakery",
                "bicycle pump available by the library steps",
                "band is setting up acoustic guitars in the park",
                "shaded picnic tables are free on the east lawn",
                "ice water refill station works near gate two",
                "farmers market peaches are ripe this afternoon",
                "train from downtown arrived right on time",
                "book swap shelf has several travel guides",
                "breeze picked up along the waterfront path",
                "lanterns just turned on around the plaza",
                "wrapping up the walk before sunset tonight"
            )
            val aliceMessages = distinctTexts.mapIndexed { idx, text ->
                signPacket(
                    broadcastMessage(
                        senderHex = peerAlice.peerID,
                        timestampMs = baseNowMs - fiveHoursMs + idx * 20 * 60_000L,
                        text = text
                    ),
                    peerAlice.signingPrivateKey
                )
            }
            // Bob sends a rapid 10-message burst of distinct texts 1 second apart 3 hours ago:
            // only the 6-message token-bucket burst should be admitted; the remaining 4 must
            // still be caught by the ephemeral archive filter's MESSAGE_RATE check.
            val bobBurstTexts = listOf(
                "checking tide tables before launching the kayak",
                "bringing extra rope and dry bags to the pier",
                "wind gusts picked up near the north lighthouse",
                "red buoys mark the channel past the sandbar",
                "harbor patrol radio announced smooth conditions",
                "packing thermos soup and oranges for the crossing",
                "seagulls gathered around the fishing trawler dock",
                "fog bank lifted above the eastern headland ridge",
                "paddle blades rinsed and stowed on the rack",
                "returning to the boat ramp before evening dusk"
            )
            val bobBurstMessages = bobBurstTexts.mapIndexed { idx, text ->
                signPacket(
                    broadcastMessage(
                        senderHex = peerBob.peerID,
                        timestampMs = baseNowMs - 3 * 60 * 60 * 1_000L + idx * 1_000L,
                        text = text
                    ),
                    peerBob.signingPrivateKey
                )
            }

            // Omit spamFilterCheck so the real one-shot 6-hour archive SpamFilter path runs.
            val coordinator = GossipArchiveRestoreCoordinator(
                myPeerID = localIdentity.peerID,
                peerManager = peerManager,
                localSigningPublicKeyProvider = { localIdentity.signingPublicKey },
                localNicknameProvider = { localIdentity.nickname },
                verifyEd25519 = ::verifyEd25519,
                authenticatedSigningKeyProvider = { null },
                blockedFingerprintsProvider = { emptySet() },
                clockMs = { nowMs.get() }
            )

            val validated = coordinator.validateRestoredArchive(
                GossipMessageArchive.ArchiveSnapshot(
                    messages = aliceMessages + bobBurstMessages,
                    announcements = listOf(aliceAnnounce, bobAnnounce)
                )
            )
            assertEquals(25, validated.messages.size)

            coordinator.onPublicMessagesRestored(validated)
            val restored = AppStateStore.publicMessages.value
            val restoredAlice = restored.filter { it.senderPeerID == peerAlice.peerID }.map { it.content }
            val restoredBob = restored.filter { it.senderPeerID == peerBob.peerID }.map { it.content }
            assertEquals("All 15 spaced 5h messages must hydrate cleanly", distinctTexts, restoredAlice)
            assertEquals("Rapid spam burst in archive must be rate-limited to 6", 6, restoredBob.size)

            // When global SpamFilter.shared is disabled, archive restore skips spam filtering.
            AppStateStore.clear()
            SpamFilter.shared.enabled = false
            coordinator.onPublicMessagesRestored(validated)
            val restoredWhenDisabled = AppStateStore.publicMessages.value
            assertEquals(
                10,
                restoredWhenDisabled.count { it.senderPeerID == peerBob.peerID }
            )
        } finally {
            SpamFilter.shared.enabled = prevEnabled
            SpamFilter.shared.debugBypass = prevDebugBypass
            SpamFilter.shared.reset()
        }
    }

    private fun createCoordinator(
        nowMs: AtomicLong,
        blockedFingerprints: Set<String> = emptySet(),
        authenticatedSigningKey: (ByteArray) -> ByteArray? = { null }
    ): GossipArchiveRestoreCoordinator = GossipArchiveRestoreCoordinator(
        myPeerID = localIdentity.peerID,
        peerManager = peerManager,
        localSigningPublicKeyProvider = { localIdentity.signingPublicKey },
        localNicknameProvider = { localIdentity.nickname },
        verifyEd25519 = ::verifyEd25519,
        authenticatedSigningKeyProvider = authenticatedSigningKey,
        blockedFingerprintsProvider = { blockedFingerprints },
        spamFilterCheck = { false },
        clockMs = { nowMs.get() }
    )

    private fun defaultConfig() = object : GossipSyncManager.ConfigProvider {
        override fun seenCapacity(): Int = 500
        override fun gcsMaxBytes(): Int = 400
        override fun gcsTargetFpr(): Double = 0.01
    }

    private data class SyntheticIdentity(
        val nickname: String,
        val noisePublicKey: ByteArray,
        val signingPrivateKey: Ed25519PrivateKeyParameters,
        val signingPublicKey: ByteArray,
        val peerID: String
    )

    private fun syntheticIdentity(nickname: String, noiseSeed: Int, signingSeed: Int): SyntheticIdentity {
        val noiseKey = ByteArray(32) { (noiseSeed + it).toByte() }
        val signingPriv = Ed25519PrivateKeyParameters(ByteArray(32) { (signingSeed + it).toByte() }, 0)
        val signingPub = signingPriv.generatePublicKey().encoded
        val peerID = NoisePeerIdentity.derivePeerID(noiseKey)!!
        return SyntheticIdentity(nickname, noiseKey, signingPriv, signingPub, peerID)
    }

    private fun announcePacket(identity: SyntheticIdentity, timestampMs: Long): BitchatPacket {
        val announcement = IdentityAnnouncement(
            nickname = identity.nickname,
            noisePublicKey = identity.noisePublicKey,
            signingPublicKey = identity.signingPublicKey
        )
        return BitchatPacket(
            version = 1u,
            type = MessageType.ANNOUNCE.value,
            senderID = hex(identity.peerID),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = timestampMs.toULong(),
            payload = announcement.encode()!!,
            signature = null,
            ttl = 7u
        )
    }

    private fun broadcastMessage(senderHex: String, timestampMs: Long, text: String): BitchatPacket =
        BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = hex(senderHex),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = timestampMs.toULong(),
            payload = text.toByteArray(Charsets.UTF_8),
            signature = null,
            ttl = 7u
        )

    private fun signPacket(packet: BitchatPacket, privateKey: Ed25519PrivateKeyParameters): BitchatPacket {
        val canonical = packet.toBinaryDataForSigning()!!
        val signer = Ed25519Signer()
        signer.init(true, privateKey)
        signer.update(canonical, 0, canonical.size)
        return packet.copy(signature = signer.generateSignature())
    }

    private fun verifyEd25519(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != 64 || publicKey.size != 32) return false
        return try {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(data, 0, data.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
