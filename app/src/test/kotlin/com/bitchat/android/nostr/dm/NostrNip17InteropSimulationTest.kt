package com.bitchat.android.nostr.dm

import android.os.Build
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NoiseSessionDelegate
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.ReadReceipt
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.protocol.Nip44v2
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouter
import com.bitchat.android.services.routing.MessageRouterAccess
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * In-process simulated multi-client relay test exercising full end-to-end NIP-17 / NIP-44 v2 /
 * Kind-10050 interoperability across:
 * - Standard NIP-17 external client (Damus/Amethyst/Primal style plaintext kind-14)
 * - Upgraded BitChat NIP-44 v2 peer (1:1 DMs and private groups)
 * - Legacy BitChat v2 peer (never upgraded without observed evidence)
 * - Geohash DM isolation (never contaminates account NostrPeerInteropStore)
 * - Encrypted persistence across restarts + panic wipe
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class NostrNip17InteropSimulationTest {

    private lateinit var scope: CoroutineScope
    private lateinit var conversationRepository: ConversationRepository
    private lateinit var conversationDatabaseName: String
    private lateinit var interopFile: File
    private lateinit var interopCipher: InMemoryConversationStorageCipher

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        AppStateStore.clear()
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()

        val app = RuntimeEnvironment.getApplication()
        interopFile = File(app.cacheDir, "interop-sim-${UUID.randomUUID()}.bin")
        interopCipher = InMemoryConversationStorageCipher()
        NostrPeerInteropStore.shared.resetForTesting(interopFile, interopCipher)
        ContactDirectory.accountDmPubkeyProvider = NostrPeerInteropStore.shared::accountDmPubkey

        conversationDatabaseName = "nostr-sim-${UUID.randomUUID()}.db"
        conversationRepository = ConversationRepository(
            context = app,
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(conversationRepository)
        MessageRouter.disableSchedulerForTesting = true
        MessageRouter.resetForTesting()
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        NostrPeerInteropStore.shared.resetForTesting()
        ContactDirectory.accountDmPubkeyProvider = { null }
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        conversationRepository.closeForTest()
        RuntimeEnvironment.getApplication().deleteDatabase(conversationDatabaseName)
        interopFile.delete()
        File(interopFile.path + ".tmp").delete()
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `standard NIP-17 client round-trip suppresses BitChat ACKs and media, persists, and wipes cleanly`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val damusClient = NostrIdentity.generate()

        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val inboxOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val geohashOutbound = mutableListOf<NostrEvent>()
        val kind10050Event = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf("wss://damus-inbox.example.org"),
            senderIdentity = damusClient
        )

        val resolver = DmRelayListResolver(
            subscribe = { _, _, _, handler -> handler(kind10050Event) },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            scope = scope,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )

        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            dmRelayResolverProvider = { resolver },
            accountEventSender = { event, extraRelays -> accountOutbound += event to extraRelays },
            accountInboxEventSender = { event, inboxRelays -> inboxOutbound += event to inboxRelays },
            geohashEventSender = { event -> geohashOutbound += event },
            dispatcher = Dispatchers.Unconfined
        )

        val state = ChatState(scope).apply { setNickname("AndroidUser") }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(false)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)

        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            peerInteropStore = NostrPeerInteropStore.shared,
            nostrTransportProvider = { transport }
        )

        // 1. Damus client sends standard NIP-17 plaintext kind-14 DM in NIP-44 v2.
        val incomingWrap = NostrProtocol.createNip17PrivateMessage(
            content = "Hello from Damus!",
            recipientPubkey = androidAccount.publicKeyHex,
            senderIdentity = damusClient
        )
        val expectedRumorId = NostrProtocol.decryptPrivateMessageDetailed(incomingWrap, androidAccount)!!.rumorId

        handler.onGiftWrap(incomingWrap, geohash = "", identity = androidAccount)

        // Verify message delivered with stable rumor ID and NO BitChat ACKs sent.
        val expectedConvKey = "nostr_${damusClient.publicKeyHex.take(16)}"
        val delivered = state.getPrivateChatsValue()[expectedConvKey]?.single()
        assertNotNull(delivered)
        assertEquals(expectedRumorId, delivered!!.id)
        assertEquals("Hello from Damus!", delivered.content)
        assertEquals(BitchatMessageType.Message, delivered.type)
        assertEquals(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            NostrPeerInteropStore.shared.mode(damusClient.publicKeyHex)
        )
        assertEquals(
            damusClient.publicKeyHex,
            NostrPeerInteropStore.shared.accountDmPubkey(expectedConvKey)
        )
        // Must NOT contaminate geohash registries!
        assertNull(GeohashConversationRegistry.get(expectedConvKey))
        assertFalse(GeohashAliasRegistry.contains(expectedConvKey))
        // Zero BitChat DELIVERED / READ ACKs sent!
        assertTrue(accountOutbound.isEmpty())
        assertTrue(geohashOutbound.isEmpty())

        // 2. Android replies through account DM transport; triggers kind-10050 lookup and sends plain UTF-8 NIP-44 v2.
        transport.sendAccountDirectMessage(
            content = "Hi back from BitChat Android!",
            recipientPubkeyHex = damusClient.publicKeyHex,
            messageID = "local-reply-1"
        )
        // Each reply goes to the peer, plus a NIP-17 self-copy to our own account.
        fun toDamus() = accountOutbound.filter { (event, _) ->
            NostrProtocol.isGiftWrapAddressed(event, damusClient.publicKeyHex)
        }
        assertEquals(2, accountOutbound.size)
        assertEquals(1, toDamus().size)
        assertTrue(geohashOutbound.isEmpty())

        val (replyWrap, firstExtraRelays) = toDamus().single()
        // Resolver ran on first send; kind-10050 relay is now cached for fan-out.
        assertEquals(
            listOf("wss://damus-inbox.example.org"),
            NostrPeerInteropStore.shared.dmRelays(damusClient.publicKeyHex)
        )
        assertTrue(firstExtraRelays.isEmpty())
        // The first reply also reaches the inbox relay discovered after it was sent.
        assertEquals(
            listOf(replyWrap.id to listOf("wss://damus-inbox.example.org")),
            inboxOutbound.map { (event, relays) -> event.id to relays }
        )

        // Damus client decrypts the standard NIP-17 reply and sees plain UTF-8 (no bitchat1: wrapper).
        assertTrue(Nip44v2.isLikelyNip44v2Payload(replyWrap.content))
        val damusOpened = NostrProtocol.decryptPrivateMessageDetailed(replyWrap, damusClient)
        assertNotNull(damusOpened)
        assertEquals(NostrProtocol.EnvelopeFormat.NIP44_V2, damusOpened!!.format)
        assertEquals(androidAccount.publicKeyHex, damusOpened.senderPubkey)
        assertEquals("Hi back from BitChat Android!", damusOpened.content)
        assertFalse(damusOpened.content.startsWith("bitchat1:"))

        // Second reply fans out to discovered kind-10050 relay!
        transport.sendAccountDirectMessage(
            content = "Second reply with relay fan-out",
            recipientPubkeyHex = damusClient.publicKeyHex,
            messageID = "local-reply-2"
        )
        assertEquals(4, accountOutbound.size)
        assertEquals(listOf("wss://damus-inbox.example.org"), toDamus()[1].second)
        // Its relay was already known, so nothing needed a follow-up send.
        assertEquals(1, inboxOutbound.size)

        // 3. BitChat receipts & remote-media internet route are suppressed for STANDARD_NIP17_PLAINTEXT.
        transport.sendDeliveryAckAccount("msg-1", damusClient.publicKeyHex, androidAccount)
        transport.sendReadReceiptAccount("msg-1", damusClient.publicKeyHex, androidAccount)
        transport.sendReadReceipt(ReadReceipt("msg-1", "1122334455667788"), expectedConvKey)
        assertEquals(4, accountOutbound.size)

        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1122334455667788")
        val router = MessageRouter.getInstance(app, mesh)
        assertFalse(router.canReachOverInternet(expectedConvKey))

        // 4. Persistence across store restart.
        val reopenedStore = NostrPeerInteropStore(interopFile, interopCipher)
        assertEquals(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            reopenedStore.mode(damusClient.publicKeyHex)
        )
        assertEquals(
            damusClient.publicKeyHex,
            reopenedStore.accountDmPubkey(expectedConvKey)
        )
        assertEquals(
            listOf("wss://damus-inbox.example.org"),
            reopenedStore.dmRelays(damusClient.publicKeyHex)
        )

        // 5. Panic wipe destroys key, removes sealed file, clears memory.
        assertTrue(NostrPeerInteropStore.shared.resetForPanic())
        assertNull(NostrPeerInteropStore.shared.mode(damusClient.publicKeyHex))
        assertNull(NostrPeerInteropStore.shared.accountDmPubkey(expectedConvKey))
        assertTrue(NostrPeerInteropStore.shared.dmRelays(damusClient.publicKeyHex).isEmpty())
        assertFalse(interopFile.exists())
    }

    @Test
    fun `iOS-style bitchatNIP44v2 peer upgrades replies and groups while legacy peer stays on legacy v2`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val iosPeer = NostrIdentity.generate()
        val legacyPeer = NostrIdentity.generate()
        val unknownPeer = NostrIdentity.generate()

        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            dmRelayResolverProvider = {
                DmRelayListResolver(
                    subscribe = { _, _, _, _ -> },
                    unsubscribe = {},
                    peerInteropStore = NostrPeerInteropStore.shared,
                    scope = scope,
                    relayTargetsProvider = { emptyList() }
                )
            },
            accountEventSender = { event, extra -> accountOutbound += event to extra },
            dispatcher = Dispatchers.Unconfined
        )

        val state = ChatState(scope).apply { setNickname("AndroidUser") }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(false)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)

        val receivedGroupPayloads = mutableListOf<ByteArray>()
        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            onGroupMessage = { receivedGroupPayloads += it },
            peerInteropStore = NostrPeerInteropStore.shared,
            nostrTransportProvider = { transport }
        )

        // 1. Unknown peer defaults to LEGACY_V2 (never upgrades without observed evidence).
        transport.sendAccountDirectMessage("hello unknown", unknownPeer.publicKeyHex, "m-unknown")
        assertEquals(1, accountOutbound.size)
        assertTrue(accountOutbound.last().first.content.startsWith("v2:"))

        // 2. iOS peer sends bitchat1: DM inside NIP-44 v2.
        val iosEmbedded = requireNotNull(
            NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hello from iOS NIP-44", "ios-msg-1")
        )
        val iosWrap = NostrProtocol.createPrivateMessage(
            content = iosEmbedded,
            recipientPubkey = androidAccount.publicKeyHex,
            senderIdentity = iosPeer,
            format = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()
        handler.onGiftWrap(iosWrap, geohash = "", identity = androidAccount)

        assertEquals(NostrPeerWireMode.BITCHAT_NIP44_V2, NostrPeerInteropStore.shared.mode(iosPeer.publicKeyHex))
        // Delivery ACK sent back to iOS peer must ALSO be NIP-44 v2!
        assertEquals(2, accountOutbound.size)
        val iosAckEvent = accountOutbound[1].first
        assertTrue(Nip44v2.isLikelyNip44v2Payload(iosAckEvent.content))
        val openedAck = NostrProtocol.decryptPrivateMessageDetailed(iosAckEvent, iosPeer)
        assertNotNull(openedAck)
        assertEquals(NostrProtocol.EnvelopeFormat.NIP44_V2, openedAck!!.format)
        assertTrue(openedAck.content.startsWith("bitchat1:"))

        // Reply to iOS peer uses NIP-44 v2 with bitchat1: payload.
        transport.sendAccountDirectMessage("reply to iOS", iosPeer.publicKeyHex, "reply-ios-1")
        assertEquals(3, accountOutbound.size)
        val iosReply = NostrProtocol.decryptPrivateMessageDetailed(accountOutbound[2].first, iosPeer)!!
        assertEquals(NostrProtocol.EnvelopeFormat.NIP44_V2, iosReply.format)
        assertTrue(iosReply.content.startsWith("bitchat1:"))

        // Group message from another NIP-44 v2 peer also records BITCHAT_NIP44_V2.
        val groupPeer = NostrIdentity.generate()
        val groupEmbedded = requireNotNull(
            NostrEmbeddedBitChat.encodeGroupMessageForNostr(
                payload = byteArrayOf(1, 2, 3),
                recipientPubkeyHex = androidAccount.publicKeyHex,
                senderPeerID = "aabbccddeeff0011"
            )
        )
        val groupWrap = NostrProtocol.createPrivateMessage(
            content = groupEmbedded,
            recipientPubkey = androidAccount.publicKeyHex,
            senderIdentity = groupPeer,
            format = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()
        handler.onGiftWrap(groupWrap, geohash = "", identity = androidAccount)
        assertEquals(1, receivedGroupPayloads.size)
        assertEquals(NostrPeerWireMode.BITCHAT_NIP44_V2, NostrPeerInteropStore.shared.mode(groupPeer.publicKeyHex))

        // 3. Legacy BitChat peer sends bitchat1: inside LEGACY_V2 -> Android stays on LEGACY_V2.
        val legacyEmbedded = requireNotNull(
            NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hello legacy", "legacy-msg-1")
        )
        val legacyWrap = NostrProtocol.createPrivateMessage(
            content = legacyEmbedded,
            recipientPubkey = androidAccount.publicKeyHex,
            senderIdentity = legacyPeer,
            format = NostrProtocol.EnvelopeFormat.LEGACY_V2
        ).single()
        handler.onGiftWrap(legacyWrap, geohash = "", identity = androidAccount)

        assertEquals(NostrPeerWireMode.BITCHAT_LEGACY_V2, NostrPeerInteropStore.shared.mode(legacyPeer.publicKeyHex))
        // Delivery ACK to legacy peer stays LEGACY_V2.
        assertEquals(4, accountOutbound.size)
        assertTrue(accountOutbound[3].first.content.startsWith("v2:"))

        transport.sendAccountDirectMessage("reply legacy", legacyPeer.publicKeyHex, "reply-legacy-1")
        assertEquals(5, accountOutbound.size)
        assertTrue(accountOutbound[4].first.content.startsWith("v2:"))
    }

    @Test
    fun `geohash DMs accept NIP-44 v2 and legacy wraps without contaminating account interop store`() {
        val app = RuntimeEnvironment.getApplication()
        val geoIdentity = NostrIdentity.generate()
        val geoSender = NostrIdentity.generate()

        val geohashOutbound = mutableListOf<NostrEvent>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            geohashIdentityProvider = { geoIdentity },
            geohashEventSender = { geohashOutbound += it },
            dispatcher = Dispatchers.Unconfined
        )

        val state = ChatState(scope).apply { setNickname("GeoUser") }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasDelivered(any())).thenReturn(true)
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)

        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            peerInteropStore = NostrPeerInteropStore.shared,
            nostrTransportProvider = { transport }
        )

        // 1. Plaintext NIP-17 DM arriving on a geohash subscription is dropped & never contaminates account store.
        val geoPlaintextWrap = NostrProtocol.createNip17PrivateMessage(
            content = "Plaintext should be dropped on geohash",
            recipientPubkey = geoIdentity.publicKeyHex,
            senderIdentity = geoSender
        )
        handler.onGiftWrap(geoPlaintextWrap, geohash = "zzzzzz", identity = geoIdentity)
        assertTrue(state.getPrivateChatsValue().isEmpty())
        assertNull(NostrPeerInteropStore.shared.mode(geoSender.publicKeyHex))

        // 2. bitchat1: DM arriving on geohash subscription in NIP-44 v2 IS accepted, scoped to geohash, and never contaminates account store.
        val geoBitChatWrap = NostrProtocol.createPrivateMessage(
            content = requireNotNull(
                NostrEmbeddedBitChat.encodePMForNostrNoRecipient("hello geo nip44", "geo-nip44-1")
            ),
            recipientPubkey = geoIdentity.publicKeyHex,
            senderIdentity = geoSender,
            format = NostrProtocol.EnvelopeFormat.NIP44_V2
        ).single()
        handler.onGiftWrap(geoBitChatWrap, geohash = "zzzzzz", identity = geoIdentity)

        val convKey = "nostr_${geoSender.publicKeyHex.take(16)}"
        assertEquals("zzzzzz", GeohashConversationRegistry.get(convKey))
        assertEquals(geoSender.publicKeyHex, GeohashAliasRegistry.get(convKey))
        assertEquals("hello geo nip44", state.getPrivateChatsValue()[convKey]?.single()?.content)
        // Account interop store must remain completely untouched!
        assertNull(NostrPeerInteropStore.shared.mode(geoSender.publicKeyHex))
        assertNull(NostrPeerInteropStore.shared.accountDmPubkey(convKey))
    }

    @Test
    fun `account DM rejects verify prefix, blank, oversized plaintext, and implausible rumor timestamps`() {
        val app = RuntimeEnvironment.getApplication()
        val recipient = NostrIdentity.generate()
        val sender = NostrIdentity.generate()
        val nowSec = System.currentTimeMillis() / 1000L

        val state = ChatState(scope).apply { setNickname("AndroidUser") }
        val dataManager = DataManager(app)
        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { mock<SeenMessageStore>() },
            peerInteropStore = NostrPeerInteropStore.shared,
            clockSeconds = { nowSec }
        )

        val rejectedBodies = listOf(
            "verify:challenge-payload",
            "   \n\t  ",
            "a".repeat(16_385)
        )
        for (body in rejectedBodies) {
            val wrap = NostrProtocol.createNip17PrivateMessage(
                content = body,
                recipientPubkey = recipient.publicKeyHex,
                senderIdentity = sender,
                rumorCreatedAt = (nowSec - 30).toInt()
            )
            handler.onGiftWrap(wrap, geohash = "", identity = recipient)
        }

        // Implausible future (> 15m ahead) and stale (> 48h + 15m old) rumor timestamps
        val futureWrap = NostrProtocol.createNip17PrivateMessage(
            content = "from the future",
            recipientPubkey = recipient.publicKeyHex,
            senderIdentity = sender,
            rumorCreatedAt = (nowSec + 901).toInt()
        )
        val staleWrap = NostrProtocol.createNip17PrivateMessage(
            content = "too old",
            recipientPubkey = recipient.publicKeyHex,
            senderIdentity = sender,
            rumorCreatedAt = (nowSec - 173_701).toInt()
        )
        handler.onGiftWrap(futureWrap, geohash = "", identity = recipient)
        handler.onGiftWrap(staleWrap, geohash = "", identity = recipient)

        assertTrue(state.getPrivateChatsValue().isEmpty())
        assertNull(NostrPeerInteropStore.shared.mode(sender.publicKeyHex))
    }

    @Test
    fun `MessageRouter separates account Nostr DMs from geohash DMs without conflation`() {
        val app = RuntimeEnvironment.getApplication()
        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1122334455667788")
        MessageRouter.nostrReadyProvider = { true }
        val router = MessageRouter.getInstance(app, mesh)

        val accountPeer = NostrIdentity.generate()
        val accountConvKey = "nostr_${accountPeer.publicKeyHex.take(16)}"
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            accountPeer.publicKeyHex
        )
        NostrPeerInteropStore.shared.recordAccountDmAlias(accountConvKey, accountPeer.publicKeyHex)

        // Account DM without a source geohash routes over Nostr (not dropped, not queued)
        assertNull(GeohashConversationRegistry.get(accountConvKey))
        val accountRoute = router.sendPrivate("hello external", accountConvKey, "External", "msg-ext-1")
        assertEquals(MessageRouter.RouteResult.NOSTR, accountRoute)
        assertFalse(router.canReachOverInternet(accountConvKey))

        // Geohash DM with a source geohash routes over geohash Nostr path
        val geoPeer = NostrIdentity.generate()
        val geoConvKey = "nostr_${geoPeer.publicKeyHex.take(16)}"
        GeohashAliasRegistry.put(geoConvKey, geoPeer.publicKeyHex)
        GeohashConversationRegistry.set(geoConvKey, "zzzzzz")
        val geoRoute = router.sendPrivate("hello geo", geoConvKey, "GeoPeer", "msg-geo-1")
        assertEquals(MessageRouter.RouteResult.NOSTR, geoRoute)
        assertFalse(router.canReachOverInternet(geoConvKey))
    }

    @Test
    fun `self-copy from another client on this account is outgoing history with its recipient`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val externalPeer = NostrIdentity.generate()
        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            accountEventSender = { event, extra -> accountOutbound += event to extra },
            accountInboxEventSender = { _, _ -> },
            dispatcher = Dispatchers.Unconfined
        )
        val state = ChatState(scope).apply { setNickname("AndroidUser") }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate> {
                    on { getMyPeerID() } doReturn "1122334455667788"
                },
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            peerInteropStore = NostrPeerInteropStore.shared,
            nostrTransportProvider = { transport }
        )

        // Another NIP-17 client using this account sends a DM and wraps a copy to itself.
        val selfCopy = NostrProtocol.createNip17PrivateMessage(
            content = "Sent from my other client",
            recipientPubkey = externalPeer.publicKeyHex,
            senderIdentity = androidAccount,
            wrapRecipientPubkey = androidAccount.publicKeyHex
        )
        handler.onGiftWrap(selfCopy, geohash = "", identity = androidAccount)
        // Relays may deliver the same copy again.
        handler.onGiftWrap(selfCopy, geohash = "", identity = androidAccount)

        val selfConvKey = "nostr_${androidAccount.publicKeyHex.take(16)}"
        val peerConvKey = "nostr_${externalPeer.publicKeyHex.take(16)}"
        assertNull(state.getPrivateChatsValue()[selfConvKey])
        assertNull(NostrPeerInteropStore.shared.mode(androidAccount.publicKeyHex))

        val mirrored = state.getPrivateChatsValue()[peerConvKey]?.single()
        assertNotNull(mirrored)
        assertEquals("Sent from my other client", mirrored!!.content)
        assertEquals("AndroidUser", mirrored.sender)
        // It stays outgoing after a nickname change, like messages sent from this device.
        assertEquals("1122334455667788", mirrored.senderPeerID)
        assertTrue(mirrored.isFromSelf("1122334455667788"))
        assertEquals(DeliveryStatus.Sent, mirrored.deliveryStatus)
        assertTrue(AppStateStore.unreadPrivateMessageIDs.value.isEmpty())
        assertTrue(accountOutbound.isEmpty())
        assertEquals(
            externalPeer.publicKeyHex,
            NostrPeerInteropStore.shared.accountDmPubkey(peerConvKey)
        )
        // A reply from Android uses plain NIP-17, the way the other client reached this peer.
        assertEquals(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            NostrPeerInteropStore.shared.mode(externalPeer.publicKeyHex)
        )
    }

    @Test
    fun `reply to a plain NIP-17 contact publishes a self-copy that is not stored twice`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val externalPeer = NostrIdentity.generate()
        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            accountEventSender = { event, extra -> accountOutbound += event to extra },
            accountInboxEventSender = { _, _ -> },
            dispatcher = Dispatchers.Unconfined
        )
        val state = ChatState(scope).apply { setNickname("AndroidUser") }
        val dataManager = DataManager(app)
        val seenStore = mock<SeenMessageStore>()
        whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
        val handler = NostrDirectMessageHandler(
            application = app,
            state = state,
            privateChatManager = PrivateChatManager(
                state = state,
                messageManager = MessageManager(state),
                dataManager = dataManager,
                noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                routerAccess = MessageRouterAccess(app),
                favoritesAccess = FavoritesAccess(app),
                strings = EnglishStrings
            ),
            updateDeliveryStatus = { _, _ -> },
            scope = scope,
            repo = GeohashRepository(app, state, dataManager, scope),
            dataManager = dataManager,
            seenStoreProvider = { seenStore },
            peerInteropStore = NostrPeerInteropStore.shared,
            nostrTransportProvider = { transport }
        )
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            externalPeer.publicKeyHex
        )

        transport.sendAccountDirectMessage("Reply from Android", externalPeer.publicKeyHex, "msg-1")

        assertEquals(2, accountOutbound.size)
        val toPeer = accountOutbound.single { (event, _) ->
            NostrProtocol.isGiftWrapAddressed(event, externalPeer.publicKeyHex)
        }.first
        val (selfCopy, selfCopyRelays) = accountOutbound.single { (event, _) ->
            NostrProtocol.isGiftWrapAddressed(event, androidAccount.publicKeyHex)
        }
        assertTrue(selfCopyRelays.isEmpty())
        val received = NostrProtocol.decryptPrivateMessageDetailed(toPeer, externalPeer)!!
        val ownCopy = NostrProtocol.decryptPrivateMessageDetailed(selfCopy, androidAccount)!!
        assertEquals("Reply from Android", ownCopy.content)
        assertEquals(received.rumorId, ownCopy.rumorId)
        assertEquals(androidAccount.publicKeyHex, ownCopy.senderPubkey)
        assertEquals(externalPeer.publicKeyHex, ownCopy.firstPeerRecipientPubkey(androidAccount.publicKeyHex))

        // The relays echo our own copy back to this device; the sent message is already shown.
        handler.onGiftWrap(selfCopy, geohash = "", identity = androidAccount)
        assertNull(state.getPrivateChatsValue()["nostr_${externalPeer.publicKeyHex.take(16)}"])
        assertEquals(2, accountOutbound.size)
    }

    @Test
    fun `identical replies within one second get distinct rumor IDs`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val externalPeer = NostrIdentity.generate()
        val accountOutbound = mutableListOf<NostrEvent>()
        val fixedNow = (System.currentTimeMillis() / 1000).toInt()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            accountEventSender = { event, _ -> accountOutbound += event },
            accountInboxEventSender = { _, _ -> },
            nowSeconds = { fixedNow },
            dispatcher = Dispatchers.Unconfined
        )
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            externalPeer.publicKeyHex
        )

        transport.sendAccountDirectMessage("ok", externalPeer.publicKeyHex, "msg-1")
        transport.sendAccountDirectMessage("ok", externalPeer.publicKeyHex, "msg-2")
        transport.sendAccountDirectMessage("something else", externalPeer.publicKeyHex, "msg-3")

        val received = accountOutbound
            .filter { NostrProtocol.isGiftWrapAddressed(it, externalPeer.publicKeyHex) }
            .map { NostrProtocol.decryptPrivateMessageDetailed(it, externalPeer)!! }
        val ownCopies = accountOutbound
            .filter { NostrProtocol.isGiftWrapAddressed(it, androidAccount.publicKeyHex) }
            .map { NostrProtocol.decryptPrivateMessageDetailed(it, androidAccount)!! }
        assertEquals(listOf("ok", "ok", "something else"), received.map { it.content })
        assertEquals(3, received.map { it.rumorId }.distinct().size)
        // The repeat moves to the next second; other text keeps the current one.
        assertEquals(listOf(fixedNow, fixedNow + 1, fixedNow), received.map { it.timestamp })
        // Each self-copy still carries the same rumor as the message it mirrors.
        assertEquals(received.map { it.rumorId }, ownCopies.map { it.rumorId })
        received.forEach { assertTrue(NostrPeerInteropStore.shared.isOwnOutgoingRumor(it.rumorId)) }
    }

    @Test
    fun `receipts to a trusted NIP-44 v2 peer reach its inbox relays and legacy peers trigger no lookup`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val nip44Peer = NostrIdentity.generate()
        val verifiedPeer = NostrIdentity.generate()
        val legacyPeer = NostrIdentity.generate()
        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val inboxOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val lookedUp = mutableListOf<String>()
        val relayList = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf("wss://peer-inbox.example.org"),
            senderIdentity = nip44Peer
        )
        val verifiedRelayList = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf("wss://verified-inbox.example.org"),
            senderIdentity = verifiedPeer
        )
        val resolver = DmRelayListResolver(
            subscribe = { filter, _, _, handler ->
                val authors = filter.authors.orEmpty()
                lookedUp += authors
                if (authors.contains(nip44Peer.publicKeyHex)) handler(relayList)
                if (authors.contains(verifiedPeer.publicKeyHex)) handler(verifiedRelayList)
            },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            scope = scope,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )
        val favPrefs = app.getSharedPreferences(
            "favorites-receipt-trust-${UUID.randomUUID()}",
            android.content.Context.MODE_PRIVATE
        )
        val identityManager = com.bitchat.android.identity.SecureIdentityStateManager(favPrefs, testOnly = true)
        val previousIdentityProvider = ContactDirectory.identityManagerProvider
        FavoritesPersistenceService.initializeForTesting(identityManager)
        ContactDirectory.identityManagerProvider = { identityManager }
        try {
            // Our own favorite is enough, even if they have not favorited us back.
            val favoriteNoiseKey = ByteArray(32) { (it + 11).toByte() }
            FavoritesPersistenceService.shared.updateFavoriteStatus(favoriteNoiseKey, "FavoritePeer", true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(favoriteNoiseKey, nip44Peer.npub)

            val verifiedNoiseKey = ByteArray(32) { (it + 41).toByte() }
            FavoritesPersistenceService.shared.updatePeerFavoritedUs(verifiedNoiseKey, true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(verifiedNoiseKey, verifiedPeer.npub)
            identityManager.setVerifiedFingerprint(
                ContactIdentityResolver.fingerprintHex(verifiedNoiseKey),
                true
            )

            val legacyNoiseKey = ByteArray(32) { (it + 57).toByte() }
            FavoritesPersistenceService.shared.updateFavoriteStatus(legacyNoiseKey, "LegacyPeer", true)
            FavoritesPersistenceService.shared.updatePeerFavoritedUs(legacyNoiseKey, true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(legacyNoiseKey, legacyPeer.npub)

            val transport = NostrTransport(
                context = app,
                senderPeerID = "1122334455667788",
                peerInteropStore = NostrPeerInteropStore.shared,
                accountIdentityProvider = { androidAccount },
                dmRelayResolverProvider = { resolver },
                accountEventSender = { event, extra -> accountOutbound += event to extra },
                accountInboxEventSender = { event, relays -> inboxOutbound += event to relays },
                dispatcher = Dispatchers.Unconfined
            )
            NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, nip44Peer.publicKeyHex)
            NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, verifiedPeer.publicKeyHex)
            NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_LEGACY_V2, legacyPeer.publicKeyHex)

            transport.sendDeliveryAckAccount("msg-1", nip44Peer.publicKeyHex, androidAccount)
            // The first receipt went out before the inbox was known, so it follows there once found.
            assertEquals(listOf(nip44Peer.publicKeyHex), lookedUp)
            assertEquals(1, accountOutbound.size)
            assertTrue(accountOutbound[0].second.isEmpty())
            assertEquals(
                listOf(accountOutbound[0].first.id to listOf("wss://peer-inbox.example.org")),
                inboxOutbound.map { (event, relays) -> event.id to relays }
            )

            transport.sendReadReceiptAccount("msg-1", nip44Peer.publicKeyHex, androidAccount)
            assertEquals(2, accountOutbound.size)
            assertEquals(listOf("wss://peer-inbox.example.org"), accountOutbound[1].second)
            assertEquals(1, inboxOutbound.size)

            transport.sendDeliveryAckAccount("msg-verified", verifiedPeer.publicKeyHex, androidAccount)
            assertEquals(listOf(nip44Peer.publicKeyHex, verifiedPeer.publicKeyHex), lookedUp)
            assertEquals(2, inboxOutbound.size)
            assertEquals(listOf("wss://verified-inbox.example.org"), inboxOutbound[1].second)

            transport.sendDeliveryAckAccount("msg-2", legacyPeer.publicKeyHex, androidAccount)
            transport.sendReadReceiptAccount("msg-2", legacyPeer.publicKeyHex, androidAccount)
            assertEquals(5, accountOutbound.size)
            assertEquals(listOf(nip44Peer.publicKeyHex, verifiedPeer.publicKeyHex), lookedUp)
        } finally {
            ContactDirectory.identityManagerProvider = previousIdentityProvider
            FavoritesPersistenceService.resetForTesting()
        }
    }

    @Test
    fun `untrusted stranger receipts stay on default relays without kind 10050 lookup or cached inbox fan-out`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val stranger = NostrIdentity.generate()
        val oneWayStranger = NostrIdentity.generate()
        val accountOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val inboxOutbound = mutableListOf<Pair<NostrEvent, List<String>>>()
        val lookedUp = mutableListOf<String>()
        val relayList = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf("wss://stranger-inbox.example.org"),
            senderIdentity = stranger
        )
        val oneWayRelayList = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf("wss://oneway-inbox.example.org"),
            senderIdentity = oneWayStranger
        )
        val resolver = DmRelayListResolver(
            subscribe = { filter, _, _, handler ->
                val authors = filter.authors.orEmpty()
                lookedUp += authors
                if (authors.contains(stranger.publicKeyHex)) handler(relayList)
                if (authors.contains(oneWayStranger.publicKeyHex)) handler(oneWayRelayList)
            },
            unsubscribe = {},
            peerInteropStore = NostrPeerInteropStore.shared,
            scope = scope,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )
        val favPrefs = app.getSharedPreferences(
            "favorites-stranger-trust-${UUID.randomUUID()}",
            android.content.Context.MODE_PRIVATE
        )
        val identityManager = com.bitchat.android.identity.SecureIdentityStateManager(favPrefs, testOnly = true)
        val previousIdentityProvider = ContactDirectory.identityManagerProvider
        FavoritesPersistenceService.initializeForTesting(identityManager)
        ContactDirectory.identityManagerProvider = { identityManager }
        try {
            // Unsolicited peer-favorited-us relationship (isFavorite = false) must not unlock inbox lookups.
            val oneWayNoiseKey = ByteArray(32) { (it + 71).toByte() }
            FavoritesPersistenceService.shared.updatePeerFavoritedUs(oneWayNoiseKey, true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(oneWayNoiseKey, oneWayStranger.npub)

            val transport = NostrTransport(
                context = app,
                senderPeerID = "1122334455667788",
                peerInteropStore = NostrPeerInteropStore.shared,
                accountIdentityProvider = { androidAccount },
                dmRelayResolverProvider = { resolver },
                accountEventSender = { event, extra -> accountOutbound += event to extra },
                accountInboxEventSender = { event, relays -> inboxOutbound += event to relays },
                dispatcher = Dispatchers.Unconfined
            )
            NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, stranger.publicKeyHex)
            NostrPeerInteropStore.shared.recordDmRelays(listOf("wss://stranger-cached.example.org"), stranger.publicKeyHex)
            NostrPeerInteropStore.shared.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, oneWayStranger.publicKeyHex)
            NostrPeerInteropStore.shared.recordDmRelays(listOf("wss://oneway-cached.example.org"), oneWayStranger.publicKeyHex)

            transport.sendDeliveryAckAccount("msg-stranger-1", stranger.publicKeyHex, androidAccount)
            transport.sendReadReceiptAccount("msg-stranger-1", stranger.publicKeyHex, androidAccount)
            transport.sendDeliveryAckAccount("msg-oneway-1", oneWayStranger.publicKeyHex, androidAccount)

            assertTrue(lookedUp.isEmpty())
            assertTrue(inboxOutbound.isEmpty())
            assertEquals(3, accountOutbound.size)
            assertTrue(accountOutbound.all { it.second.isEmpty() })
        } finally {
            ContactDirectory.identityManagerProvider = previousIdentityProvider
            FavoritesPersistenceService.resetForTesting()
        }
    }

    @Test
    fun `plain NIP-17 messages over the size limit are refused instead of reported as sent`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val externalPeer = NostrIdentity.generate()
        val convKey = "nostr_${externalPeer.publicKeyHex.take(16)}"
        NostrPeerInteropStore.shared.recordMode(
            NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
            externalPeer.publicKeyHex
        )
        NostrPeerInteropStore.shared.recordAccountDmAlias(convKey, externalPeer.publicKeyHex)
        val limit = NostrProtocol.MAX_STANDARD_NIP17_PLAINTEXT_BYTES
        val atLimit = "a".repeat(limit)
        // Two UTF-8 bytes per character: one character short of the limit in length, over it in bytes.
        val overLimit = "\u00e9".repeat(limit / 2 + 1)

        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1122334455667788")
        MessageRouter.nostrReadyProvider = { true }
        val router = MessageRouter.getInstance(app, mesh)
        assertEquals(MessageRouter.RouteResult.DROPPED, router.sendPrivate(overLimit, convKey, "External", "msg-big"))
        assertEquals(MessageRouter.RouteResult.NOSTR, router.sendPrivate(atLimit, convKey, "External", "msg-ok"))

        // The transport refuses too, and a message at the limit still fits every NIP-44 v2 layer.
        val accountOutbound = mutableListOf<NostrEvent>()
        val transport = NostrTransport(
            context = app,
            senderPeerID = "1122334455667788",
            peerInteropStore = NostrPeerInteropStore.shared,
            accountIdentityProvider = { androidAccount },
            accountEventSender = { event, _ -> accountOutbound += event },
            accountInboxEventSender = { _, _ -> },
            dispatcher = Dispatchers.Unconfined
        )
        transport.sendAccountDirectMessage(overLimit, externalPeer.publicKeyHex, "msg-big")
        assertTrue(accountOutbound.isEmpty())
        transport.sendAccountDirectMessage(atLimit, externalPeer.publicKeyHex, "msg-ok")
        val toPeer = accountOutbound.single { NostrProtocol.isGiftWrapAddressed(it, externalPeer.publicKeyHex) }
        assertEquals(atLimit, NostrProtocol.decryptPrivateMessageDetailed(toPeer, externalPeer)!!.content)
    }

    @Test
    fun `mutual favorite speaking standard NIP-17 plaintext sends once without retry spam and drops oversized`() {
        val app = RuntimeEnvironment.getApplication()
        val androidAccount = NostrIdentity.generate()
        val mutualPeerNostr = NostrIdentity.generate()
        val peerNoiseKey = ByteArray(32) { 0x42 }
        val peerMeshID = "4242424242424242"

        val favPrefs = app.getSharedPreferences(
            "favorites-interop-test-${UUID.randomUUID()}",
            android.content.Context.MODE_PRIVATE
        )
        FavoritesPersistenceService.initializeForTesting(
            com.bitchat.android.identity.SecureIdentityStateManager(favPrefs, testOnly = true)
        )
        try {
            FavoritesPersistenceService.shared.updateFavoriteStatus(peerNoiseKey, "MutualDamus", true)
            FavoritesPersistenceService.shared.updatePeerFavoritedUs(peerNoiseKey, true)
            FavoritesPersistenceService.shared.updateNostrPublicKey(peerNoiseKey, mutualPeerNostr.npub)
            FavoritesPersistenceService.shared.updateNostrPublicKeyForPeerID(peerMeshID, mutualPeerNostr.npub)

            val accountOutbound = mutableListOf<NostrEvent>()
            val transport = NostrTransport(
                context = app,
                senderPeerID = "1122334455667788",
                peerInteropStore = NostrPeerInteropStore.shared,
                accountIdentityProvider = { androidAccount },
                dmRelayResolverProvider = {
                    DmRelayListResolver(
                        subscribe = { _, _, _, _ -> },
                        unsubscribe = {},
                        peerInteropStore = NostrPeerInteropStore.shared,
                        scope = scope,
                        relayTargetsProvider = { emptyList() }
                    )
                },
                accountEventSender = { event, _ -> accountOutbound += event },
                accountInboxEventSender = { _, _ -> },
                dispatcher = Dispatchers.Unconfined
            )

            // Peer sends a plain NIP-17 message from an external client -> mode switches to STANDARD_NIP17_PLAINTEXT.
            val state = ChatState(scope).apply { setNickname("AndroidUser") }
            val dataManager = DataManager(app)
            val seenStore = mock<SeenMessageStore>()
            whenever(seenStore.hasBeenReadLocally(any())).thenReturn(false)
            val handler = NostrDirectMessageHandler(
                application = app,
                state = state,
                privateChatManager = PrivateChatManager(
                    state = state,
                    messageManager = MessageManager(state),
                    dataManager = dataManager,
                    noiseSessionDelegate = mock<NoiseSessionDelegate>(),
                    routerAccess = MessageRouterAccess(app),
                    favoritesAccess = FavoritesAccess(app),
                    strings = EnglishStrings
                ),
                updateDeliveryStatus = { _, _ -> },
                scope = scope,
                repo = GeohashRepository(app, state, dataManager, scope),
                dataManager = dataManager,
                seenStoreProvider = { seenStore },
                peerInteropStore = NostrPeerInteropStore.shared,
                nostrTransportProvider = { transport }
            )
            val incoming = NostrProtocol.createNip17PrivateMessage(
                content = "Switched to Damus",
                recipientPubkey = androidAccount.publicKeyHex,
                senderIdentity = mutualPeerNostr
            )
            handler.onGiftWrap(incoming, geohash = "", identity = androidAccount)
            assertEquals(
                NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT,
                NostrPeerInteropStore.shared.mode(mutualPeerNostr.publicKeyHex)
            )

            val mesh = mock<MeshService>()
            whenever(mesh.myPeerID).thenReturn("1122334455667788")
            var fakeNow = 10_000_000L
            val expired = mutableListOf<String>()
            MessageRouter.resetForTesting()
            MessageRouter.defaultClock = { fakeNow }
            MessageRouter.nostrTransportFactory = { transport }
            MessageRouter.nostrReadyProvider = { true }
            val router = MessageRouter.getInstance(app, mesh).apply {
                clock = { fakeNow }
                onMessageExpired = { expired.add(it) }
            }

            // Oversized reply is dropped cleanly even though the peer is a mutual favorite.
            val oversized = "z".repeat(NostrProtocol.MAX_STANDARD_NIP17_PLAINTEXT_BYTES + 1)
            assertEquals(
                MessageRouter.RouteResult.DROPPED,
                router.sendPrivate(oversized, peerMeshID, "MutualDamus", "msg-mf-big")
            )
            assertTrue(accountOutbound.isEmpty())

            // Normal reply is sent ONCE (peer copy + self copy = 2 gift wraps), not queued, not retried 8x.
            assertEquals(
                MessageRouter.RouteResult.NOSTR,
                router.sendPrivate("Hello on Damus", peerMeshID, "MutualDamus", "msg-mf-ok")
            )
            val toPeerWraps = accountOutbound.filter { NostrProtocol.isGiftWrapAddressed(it, mutualPeerNostr.publicKeyHex) }
            assertEquals(1, toPeerWraps.size)
            assertEquals(0, router.pendingMessageCount())

            // Advancing past retry windows and 24h TTL sends zero duplicates and reports zero expiry failures.
            fakeNow += com.bitchat.android.util.AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 60_000L
            router.tickOutbox(fakeNow)
            assertEquals(
                1,
                accountOutbound.count { NostrProtocol.isGiftWrapAddressed(it, mutualPeerNostr.publicKeyHex) }
            )
            assertTrue(expired.isEmpty())
        } finally {
            FavoritesPersistenceService.resetForTesting()
        }
    }
}
