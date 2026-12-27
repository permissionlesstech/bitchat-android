package com.bitchat.android.ui

import com.bitchat.android.R
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.nostr.NostrTransport
import com.bitchat.android.services.ContactIdentityResolver
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.MessageOutboxStore
import com.bitchat.android.services.MessageRouter
import java.io.File
import java.util.UUID
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.util.Date
import com.bitchat.android.services.DataManager

@RunWith(RobolectricTestRunner::class)
class CommandProcessorTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  
  @OptIn(ExperimentalCoroutinesApi::class)
  private val testDispatcher = UnconfinedTestDispatcher()
  private val testScope = TestScope(testDispatcher)
  private val chatState = ChatState(scope = testScope)
  private lateinit var commandProcessor: CommandProcessor

  val messageManager: MessageManager = MessageManager(state = chatState)
  val channelManager: ChannelManager = ChannelManager(
    state = chatState,
    messageManager = messageManager,
    dataManager = DataManager(context = context),
    coroutineScope = testScope,
    strings = EnglishStrings
  )

  private val meshService: MeshService = mock()

  @Before
  fun setup() {
    AppStateStore.clear()
    commandProcessor = CommandProcessor(
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = PrivateChatManager(
        state = chatState,
        messageManager = messageManager,
        dataManager = DataManager(context = context),
        noiseSessionDelegate = mock<NoiseSessionDelegate>(),
        strings = EnglishStrings
      ),
      strings = EnglishStrings
    )
  }

  @After
  fun tearDown() {
    MessageRouter.resetForTesting()
    MessageRouter.disableSchedulerForTesting = false
    GeohashConversationRegistry.clear()
    GeohashAliasRegistry.clear()
    AppStateStore.clear()
  }

  @Test
  fun `clear geohash removes only selected history from state and store`() {
    val selected = "s000"
    val other = "s001"
    val message = BitchatMessage(sender = "synthetic", content = "history", timestamp = Date(1))
    messageManager.addMessage(message.copy(id = "public"))
    messageManager.addChannelMessage("geo:$selected", message.copy(id = "selected"))
    messageManager.addChannelMessage("geo:$other", message.copy(id = "other"))
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, selected))
    )

    execute("/clear")

    assertTrue(chatState.getChannelMessagesValue()["geo:$selected"].orEmpty().isEmpty())
    assertTrue(AppStateStore.channelMessages.value["geo:$selected"].orEmpty().isEmpty())
    assertEquals(1, chatState.getMessagesValue().size)
    assertEquals(1, AppStateStore.publicMessages.value.size)
    assertEquals(1, chatState.getChannelMessagesValue()["geo:$other"]?.size)
    assertEquals(1, AppStateStore.channelMessages.value["geo:$other"]?.size)
  }

  @Test
  fun `clear targets visible classic channel when a geohash selection remains`() {
    val message = BitchatMessage(sender = "synthetic", content = "history", timestamp = Date(1))
    messageManager.addChannelMessage("#synthetic", message.copy(id = "classic"))
    messageManager.addChannelMessage("geo:000000", message.copy(id = "geohash"))
    chatState.setCurrentChannel("#synthetic")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "000000"))
    )

    execute("/clear")

    assertTrue(chatState.getChannelMessagesValue()["#synthetic"].orEmpty().isEmpty())
    assertTrue(AppStateStore.channelMessages.value["#synthetic"].orEmpty().isEmpty())
    assertEquals(1, chatState.getChannelMessagesValue()["geo:000000"]?.size)
    assertEquals(1, AppStateStore.channelMessages.value["geo:000000"]?.size)
    assertEquals("#synthetic", chatState.getCurrentChannelValue())
  }

  @Test
  fun `command replies target visible classic channel when a geohash selection remains`() {
    chatState.setCurrentChannel("#synthetic")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "000000"))
    )

    execute("/unknown")

    assertEquals(EnglishStrings.get(R.string.cmd_unknown, "\u2066/unknown\u2069"), chatState.getChannelMessagesValue()["#synthetic"]?.single()?.content)
    assertTrue(chatState.getChannelMessagesValue()["geo:000000"].orEmpty().isEmpty())
    assertTrue(chatState.getMessagesValue().isEmpty())
  }

  @Test
  fun `private command replies keep precedence over both channel selections`() {
    val peer = "0102030405060708"
    chatState.setCurrentChannel("#synthetic")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "000000"))
    )
    chatState.setSelectedPrivateChatPeer(peer)

    execute("/unknown")

    assertEquals(1, chatState.getPrivateChatsValue()[peer]?.size)
    assertTrue(chatState.getChannelMessagesValue()["#synthetic"].orEmpty().isEmpty())
    assertTrue(chatState.getChannelMessagesValue()["geo:000000"].orEmpty().isEmpty())
  }

  @Test
  fun `clear mesh preserves joined channels and prevents snapshot resurrection`() {
    val message = BitchatMessage(sender = "synthetic", content = "history", timestamp = Date(1))
    messageManager.addMessage(message.copy(id = "mesh"))
    messageManager.addChannelMessage("#kept", message.copy(id = "kept"))

    execute("/clear")

    assertTrue(chatState.getMessagesValue().isEmpty())
    assertTrue(AppStateStore.publicMessages.value.isEmpty())
    assertEquals(1, chatState.getChannelMessagesValue()["#kept"]?.size)
    assertEquals(1, AppStateStore.channelMessages.value["#kept"]?.size)
  }

  @Test
  fun `clear in private chat cancels pending outbox messages for selected peer only`() {
    val selectedPeer = "0102030405060708"
    val otherPeer = "1112131415161718"
    whenever(meshService.myPeerID).thenReturn("self")
    val outboxFile = File(context.cacheDir, "cmd-clear-outbox-${UUID.randomUUID()}.sealed")
    try {
      MessageRouter.disableSchedulerForTesting = true
      MessageRouter.resetForTesting()
      MessageRouter.outboxStoreFactory = {
        MessageOutboxStore(outboxFile, InMemoryConversationStorageCipher())
      }
      val router = MessageRouter.getInstance(context, meshService)
      assertEquals(
        MessageRouter.RouteResult.QUEUED,
        router.sendPrivate("pending selected", selectedPeer, "alice", "msg-sel")
      )
      assertEquals(
        MessageRouter.RouteResult.QUEUED,
        router.sendPrivate("pending other", otherPeer, "bob", "msg-other")
      )
      assertEquals(2, router.pendingMessageCount())

      chatState.setSelectedPrivateChatPeer(selectedPeer)
      execute("/clear")

      assertEquals(1, router.pendingMessageCount())
      assertEquals(selectedPeer, chatState.getSelectedPrivateChatPeerValue())
    } finally {
      outboxFile.delete()
      File(outboxFile.path + ".tmp").delete()
    }
  }

  @Test
  fun `command feedback stays in selected classic channel`() {
    chatState.setCurrentChannel("#synthetic")
    execute("/channels")
    execute("/unknown")
    execute("/msg")
    execute("/unblock")
    assertEquals(4, chatState.getChannelMessagesValue()["#synthetic"]?.size)
    assertTrue(chatState.getMessagesValue().isEmpty())
  }

  @Test
  fun `command feedback stays in selected geohash`() {
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "s000"))
    )
    execute("/w")
    execute("/unknown")
    assertEquals(2, chatState.getChannelMessagesValue()["geo:s000"]?.size)
    assertTrue(chatState.getMessagesValue().isEmpty())
  }

  @Test
  fun `command feedback stays in selected private chat`() {
    val peer = "0102030405060708"
    chatState.setSelectedPrivateChatPeer(peer)
    execute("/unknown")
    assertEquals(1, chatState.getPrivateChatsValue()[peer]?.size)
    assertTrue(chatState.getMessagesValue().isEmpty())
  }

  @Test
  fun `join help includes the optional password`() {
    execute("/join")
    assertEquals("usage: \u2066/join <channel> [password]\u2069", chatState.getMessagesValue().single().content)
  }

  private fun execute(command: String) {
    commandProcessor.processCommand(command, meshService, "self", { _, _, _, _, _ -> })
  }

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when using lower case join command, command returns true`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/j $channel",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )

    assertEquals(result, true)
  }

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when using upper case join command, command returns true`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/JOIN $channel",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )

    assertEquals(result, true)
  }

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when unknown command lower case is given, command returns true but does not process special handling`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/wtfjoin $channel", meshService = meshService, myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, _ -> }, host = null
    )

    assertEquals(result, true)
  }

  @Test
  fun `msg command defers local read until the opened chat is actually viewed`() {
    val peerID = "0102030405060708"
    val message = BitchatMessage(
      id = "message-opened-by-command",
      sender = "alice",
      content = "hello",
      timestamp = Date(1),
      isPrivate = true,
      senderPeerID = peerID
    )
    val locallyRead = mutableListOf<String>()
    chatState.setPrivateChats(mapOf(peerID to listOf(message)))
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(peerID to "alice"))

    val privateChatManager = PrivateChatManager(
      state = chatState,
      messageManager = messageManager,
      dataManager = DataManager(context = context),
      noiseSessionDelegate = mock<NoiseSessionDelegate>(),
      markMessageReadLocally = locallyRead::add,
      strings = EnglishStrings
    )
    commandProcessor = CommandProcessor(
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = privateChatManager,
      strings = EnglishStrings
    )

    commandProcessor.processCommand(
      command = "/msg alice",
      meshService = meshService,
      myPeerID = "self",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )

    // Pre-open selection must not mark unseen messages read if navigation is cancelled.
    assertTrue(locallyRead.isEmpty())

    // Once the screen actually becomes visible, incoming messages are marked locally read.
    privateChatManager.onConversationViewed(peerID, meshService)
    assertTrue(locallyRead.contains(message.id))
  }

  @Test
  fun `msg command presents the conversation it selects for private sending`() {
    val peerID = "0102030405060708"
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(peerID to "alice"))

    processMessageCommand("/msg alice")

    assertEquals(peerID, chatState.getSelectedPrivateChatPeerValue())
    assertEquals(peerID, chatState.getPrivateChatSheetPeerValue())
  }

  @Test
  fun `msg command with text sends privately and presents the conversation`() {
    val peerID = "0102030405060708"
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(peerID to "alice"))
    whenever(meshService.myPeerID).thenReturn("self")

    processMessageCommand("/msg alice hello there")

    verify(meshService).sendPrivateMessage(eq("hello there"), eq(peerID), eq("alice"), any())
    assertEquals(peerID, chatState.getSelectedPrivateChatPeerValue())
    assertEquals(peerID, chatState.getPrivateChatSheetPeerValue())
  }

  @Test
  fun `msg command from an open private chat moves the sheet to the new recipient`() {
    val alice = "0102030405060708"
    val bob = "1112131415161718"
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(alice to "alice", bob to "bob"))
    chatState.setSelectedPrivateChatPeer(alice)
    chatState.setPrivateChatSheetPeer(alice)

    processMessageCommand("/msg bob")

    assertEquals(bob, chatState.getSelectedPrivateChatPeerValue())
    assertEquals(bob, chatState.getPrivateChatSheetPeerValue())
  }

  @Test
  fun `msg command to a blocked peer neither selects nor presents the conversation`() {
    val blockedPeerID =
      ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 9 })
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(blockedPeerID to "mallory"))
    val dataManager = DataManager(context = context)
    dataManager.addBlockedUser(
      ContactIdentityResolver.fingerprintFromContactConversationId(blockedPeerID)!!
    )
    commandProcessor = CommandProcessor(
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = PrivateChatManager(
        state = chatState,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = mock<NoiseSessionDelegate>(),
        strings = EnglishStrings
      ),
      strings = EnglishStrings
    )

    processMessageCommand("/msg mallory")

    assertNull(chatState.getSelectedPrivateChatPeerValue())
    assertNull(chatState.getPrivateChatSheetPeerValue())
  }

  private fun processMessageCommand(command: String) {
    commandProcessor.processCommand(
      command = command,
      meshService = meshService,
      myPeerID = "self",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )
  }

  @Test
  fun `block and ban in a geohash use the geohash block handler`() {
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "0000"))
    )
    val host: CommandHost = mock()
    for (command in listOf("/block", "/ban")) {
      assertTrue(commandProcessor.processCommand(
        command = "$command @anon#a1b2",
        meshService = meshService,
        myPeerID = "self",
        onSendMessage = { _, _, _, _, _ -> error("blocking must not publish a message") },
        host = host
      ))
    }
    verify(host, Mockito.times(2)).blockUserInGeohash("anon#a1b2", null)
    verify(meshService, Mockito.never()).getPeerNicknames()
  }

  @Test
  fun `block and ban use the named mesh timeline when a geohash is also selected`() {
    chatState.setCurrentChannel("backchannel")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "0000"))
    )
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("mesh-peer" to "anon#a1b2"))
    val host: CommandHost = mock()

    for (command in listOf("/block", "/ban")) {
      assertTrue(commandProcessor.processCommand(
        command = "$command @anon#a1b2",
        meshService = meshService,
        myPeerID = "self",
        onSendMessage = { _, _, _, _, _ -> error("blocking must not publish a message") },
        host = host
      ))
    }

    verify(host, Mockito.never()).blockUserInGeohash("anon#a1b2", null)
    verify(meshService, Mockito.times(2)).getPeerNicknames()
  }

  @Test
  fun `pay feedback is added to active geohash channel`() {
    val geohash = "u0nd"
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, geohash))
    )

    commandProcessor.processCommand(
      command = "/pay invalid",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )

    assertEquals(
      EnglishStrings.get(R.string.cmd_pay_invalid),
      chatState.getChannelMessagesValue()["geo:$geohash"]?.single()?.content
    )
    assertEquals(0, chatState.getMessagesValue().size)
  }

  private val cashuToken = "cashuA" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
    """{"token":[{"mint":"https://mint.example","proofs":[{"amount":2,"id":"a","secret":"s","C":"c"}]}],"unit":"sat"}"""
      .toByteArray()
  )

  /** Runs [command] in a location channel whose sends end in [isSent]; returns what is reported. */
  private fun resultInLocationChannel(command: String, isSent: Boolean): List<Boolean> {
    val results = mutableListOf<Boolean>()
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "u0nd"))
    )
    whenever(meshService.getPeerNicknames()).thenReturn(emptyMap())
    commandProcessor.processCommand(
      command = command,
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, onSent -> onSent(isSent) },
      onAccepted = { results += it }
    )
    return results
  }

  @Test
  fun `a command reports whether its message went out`() {
    for (command in listOf("/hug fixture-otter", "/slap fixture-otter", "/pay $cashuToken public")) {
      assertEquals(command, listOf(true), resultInLocationChannel(command, isSent = true))
      assertEquals(command, listOf(false), resultInLocationChannel(command, isSent = false))
    }
    // Nothing went out, and there is something in these that would be a pity to type again.
    for (command in listOf("/pay $cashuToken", "/pay invalid", "/msg nobody-here hello")) {
      assertEquals(command, listOf(false), resultInLocationChannel(command, isSent = true))
    }
    for (command in listOf("/w", "/msg nobody-here", "/hug", "/pay", "/nonsense")) {
      assertEquals(command, listOf(true), resultInLocationChannel(command, isSent = false))
    }
  }

  @Test
  fun `a payment is only called sent once it was`() {
    resultInLocationChannel("/pay $cashuToken public", isSent = false)
    assertEquals(emptyList<BitchatMessage>(), chatState.getChannelMessagesValue()["geo:u0nd"].orEmpty())

    resultInLocationChannel("/pay $cashuToken public", isSent = true)
    assertEquals(1, chatState.getChannelMessagesValue()["geo:u0nd"]?.size)
  }

  @Test
  fun `join command leaves active geohash selection for mesh channel routing`() {
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.REGION, "9q"))
    )

    commandProcessor.processCommand(
      command = "/join backchannel",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _, _ -> },
      host = null
    )

    assertEquals("#backchannel", chatState.getCurrentChannelValue())
    assertEquals(ChannelID.Mesh, chatState.selectedLocationChannel.value)
  }

  @Test
  fun `msg command via MessageRouter updates delivery status for NOSTR and DROPPED routes`() {
    val pubkeyHex = "1234567890abcdef".repeat(4)
    val nostrAlias = "nostr_${pubkeyHex.take(16)}"
    GeohashConversationRegistry.set(nostrAlias, "s000")
    GeohashAliasRegistry.put(nostrAlias, pubkeyHex)
    whenever(meshService.myPeerID).thenReturn("1111222233334444")
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(nostrAlias to "alice"))

    val meshAccess: com.bitchat.android.ui.session.MeshAccess = mock()
    whenever(meshAccess.unified).thenReturn(meshService)
    val sessionScope = com.bitchat.android.ui.session.ChatSessionScope.forTest(testScope)
    val messageSender = com.bitchat.android.ui.session.MessageSender(
      application = context as Application,
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = mock(),
      commandProcessor = commandProcessor,
      geohashSession = mock(),
      groupChatSession = mock(),
      privateChatSession = mock(),
      contactFavorites = mock(),
      meshAccess = meshAccess,
      sessionScope = sessionScope,
      mediaSendingManager = mock(),
      conversationListPreferences = mock()
    )
    val nostrTransport: NostrTransport = mock()
    val outboxFile = File(context.cacheDir, "cmd-route-result-${UUID.randomUUID()}.sealed")
    try {
      MessageRouter.disableSchedulerForTesting = true
      MessageRouter.resetForTesting()
      MessageRouter.outboxStoreFactory = {
        MessageOutboxStore(outboxFile, InMemoryConversationStorageCipher())
      }
      MessageRouter.nostrTransportFactory = { nostrTransport }
      var blocked = false
      MessageRouter.blockedPeerChecker = { _, _, _ -> blocked }

      // RouteResult.NOSTR -> DeliveryStatus.Sent
      commandProcessor.processCommand(
        command = "/msg alice over nostr",
        meshService = meshService,
        myPeerID = "1111222233334444",
        onSendMessage = { _, _, _, _, _ -> },
        host = messageSender
      )
      val nostrMsg = chatState.getPrivateChatsValue()[nostrAlias]?.single()
      assertEquals(DeliveryStatus.Sent, nostrMsg?.deliveryStatus)

      // RouteResult.DROPPED -> DeliveryStatus.Failed
      chatState.setSelectedPrivateChatPeer(null)
      blocked = true
      commandProcessor.processCommand(
        command = "/msg alice blocked drop",
        meshService = meshService,
        myPeerID = "1111222233334444",
        onSendMessage = { _, _, _, _, _ -> },
        host = messageSender
      )
      val droppedMsg = chatState.getPrivateChatsValue()[nostrAlias]?.last()
      assertEquals(
        DeliveryStatus.Failed("Message could not be sent"),
        droppedMsg?.deliveryStatus
      )
    } finally {
      sessionScope.clear()
      outboxFile.delete()
      File(outboxFile.path + ".tmp").delete()
    }
  }

  private fun recordingHost(
    routed: MutableList<Triple<String, String, String>>,
    opened: MutableList<String> = mutableListOf(),
    preparedGeohashPubkeys: MutableList<String> = mutableListOf(),
    ownPubkey: String? = null,
    acceptRoute: Boolean = true
  ): CommandHost = object : CommandHost {
    override fun sendGroupMessage(content: String, groupPeerID: String, onAccepted: (Boolean) -> Unit) = Unit
    override fun handleGroupCommand(arguments: List<String>, onResult: (String) -> Unit) = Unit
    override fun routePrivateMessage(
      content: String,
      peerID: String,
      recipientNickname: String,
      messageId: String
    ): Boolean {
      routed += Triple(content, peerID, recipientNickname)
      return acceptRoute
    }
    override fun onOpenPrivateChat(peerID: String) {
      opened += peerID
    }
    override fun blockPerson(peerID: String): Boolean = false
    override fun unblockPerson(peerID: String): Boolean = false
    override fun prepareGeohashPrivateChat(pubkeyHex: String): String {
      preparedGeohashPubkeys += pubkeyHex
      val convKey = "nostr_${pubkeyHex.take(16)}"
      val gh = (chatState.selectedLocationChannel.value as? ChannelID.Location)?.channel?.geohash
      if (!gh.isNullOrEmpty()) GeohashConversationRegistry.set(convKey, gh)
      GeohashAliasRegistry.put(convKey, pubkeyHex)
      return convKey
    }
    override fun ownGeohashPubkeyHex(geohash: String): String? = ownPubkey
    override fun groupCommandsMeshOnlyMessage(): String = "mesh only"
  }

  @Test
  fun `msg and subsequent pay in a geohash channel target the geohash participant instead of a mesh squatter`() {
    val geohash = "s000"
    val geoAlicePubkey = "a".repeat(60) + "1111"
    val expectedConvKey = "nostr_${geoAlicePubkey.take(16)}"
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, geohash))
    )
    chatState.setGeohashPeople(
      listOf(GeoPerson(id = geoAlicePubkey, displayName = "alice", lastSeen = Date(1)))
    )
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("deadbeef00001111" to "alice"))
    whenever(meshService.myPeerID).thenReturn("1111222233334444")

    val routed = mutableListOf<Triple<String, String, String>>()
    val opened = mutableListOf<String>()
    val prepared = mutableListOf<String>()
    val host = recordingHost(routed, opened, prepared)

    commandProcessor.processCommand("/msg @alice", meshService, "1111222233334444", { _, _, _, _, _ -> }, host)

    assertEquals(expectedConvKey, chatState.getSelectedPrivateChatPeerValue())
    assertEquals(expectedConvKey, chatState.getPrivateChatSheetPeerValue())
    assertEquals(listOf(expectedConvKey), opened)
    assertEquals(listOf(geoAlicePubkey), prepared)
    verify(meshService, Mockito.never()).getPeerNicknames()

    commandProcessor.processCommand(
      "/pay $cashuToken",
      meshService,
      "1111222233334444",
      { _, _, _, _, _ -> error("private pay must not publish publicly") },
      host
    )

    assertEquals(listOf(Triple(cashuToken, expectedConvKey, "alice")), routed)
    verify(meshService, Mockito.never()).sendPrivateMessage(any(), any(), any(), any())
  }

  @Test
  fun `msg in a geohash channel does not fall back to a mesh squatter and pay stays refused`() {
    val geohash = "s000"
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, geohash))
    )
    chatState.setGeohashPeople(emptyList())
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("deadbeef00001111" to "alice"))
    whenever(meshService.myPeerID).thenReturn("1111222233334444")

    processMessageCommand("/msg @alice")
    assertNull(chatState.getSelectedPrivateChatPeerValue())
    assertNull(chatState.getPrivateChatSheetPeerValue())
    assertTrue(
      chatState.getChannelMessagesValue()["geo:$geohash"]
        ?.lastOrNull()?.content?.contains("not found") == true
    )

    commandProcessor.processCommand(
      "/pay $cashuToken",
      meshService,
      "1111222233334444",
      { _, _, _, _, _ -> error("unconfirmed pay must not broadcast") },
      null
    )
    verify(meshService, Mockito.never()).sendPrivateMessage(any(), any(), any(), any())
    assertEquals(
      EnglishStrings.get(
        R.string.cmd_pay_confirm,
        com.bitchat.android.util.RtlBidiHelper.isolateLtr("/pay <token> public")
      ),
      chatState.getChannelMessagesValue()["geo:$geohash"]?.lastOrNull()?.content
    )
  }

  @Test
  fun `msg in a geohash channel disambiguates colliding nicknames by pubkey tail and respects classic channel precedence`() {
    val geohash = "s000"
    val alice1 = "a".repeat(60) + "1111"
    val alice2 = "b".repeat(60) + "2222"
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, geohash))
    )
    chatState.setGeohashPeople(
      listOf(
        GeoPerson(id = alice1, displayName = "alice", lastSeen = Date(1)),
        GeoPerson(id = alice2, displayName = "alice", lastSeen = Date(2))
      )
    )
    val routed = mutableListOf<Triple<String, String, String>>()
    val host = recordingHost(routed)
    whenever(meshService.myPeerID).thenReturn("self")

    commandProcessor.processCommand("/msg @alice", meshService, "self", { _, _, _, _, _ -> }, host)
    assertNull(chatState.getSelectedPrivateChatPeerValue())
    assertEquals(
      EnglishStrings.get(R.string.cmd_name_ambiguous, "alice"),
      chatState.getChannelMessagesValue()["geo:$geohash"]?.lastOrNull()?.content
    )

    commandProcessor.processCommand("/msg @alice#2222 hi geo", meshService, "self", { _, _, _, _, _ -> }, host)
    val expectedConvKey = "nostr_${alice2.take(16)}"
    assertEquals(expectedConvKey, chatState.getSelectedPrivateChatPeerValue())
    assertEquals(listOf(Triple("hi geo", expectedConvKey, "alice")), routed)

    // Classic named mesh channel takes precedence over a stale geohash selection.
    chatState.setSelectedPrivateChatPeer(null)
    chatState.setPrivateChatSheetPeer(null)
    chatState.setCurrentChannel("#backchannel")
    val meshPeer = "0102030405060708"
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf(meshPeer to "alice"))
    assertTrue(
      suggestCommands("/pay", CommandContext(isChannel = true, isLocation = false))
        .any { it.command == "/pay" }
    )

    processMessageCommand("/msg alice")
    assertEquals(meshPeer, chatState.getSelectedPrivateChatPeerValue())
  }

  @Test
  fun `pay to a blocked or router-dropped private chat peer posts no sent notice`() {
    val blockedPeerID =
      ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 7 })
    val dataManager = DataManager(context = context)
    dataManager.addBlockedUser(
      ContactIdentityResolver.fingerprintFromContactConversationId(blockedPeerID)!!
    )
    commandProcessor = CommandProcessor(
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = PrivateChatManager(
        state = chatState,
        messageManager = messageManager,
        dataManager = dataManager,
        noiseSessionDelegate = mock<NoiseSessionDelegate>(),
        strings = EnglishStrings
      ),
      strings = EnglishStrings
    )
    chatState.setSelectedPrivateChatPeer(blockedPeerID)

    commandProcessor.processCommand(
      "/pay $cashuToken",
      meshService,
      "self",
      { _, _, _, _, _ -> error("private pay must not broadcast") },
      null
    )

    verify(meshService, Mockito.never()).sendPrivateMessage(any(), any(), any(), any())
    val blockedTimeline = chatState.getPrivateChatsValue()[blockedPeerID].orEmpty()
    assertTrue(blockedTimeline.none { it.content.startsWith("sent ") })

    val unroutablePeer = "nostr_" + "f".repeat(16)
    chatState.setSelectedPrivateChatPeer(unroutablePeer)
    val droppedHost = recordingHost(mutableListOf(), acceptRoute = false)
    commandProcessor.processCommand(
      "/pay $cashuToken",
      meshService,
      "self",
      { _, _, _, _, _ -> error("private pay must not broadcast") },
      droppedHost
    )
    val droppedTimeline = chatState.getPrivateChatsValue()[unroutablePeer].orEmpty()
    assertTrue(droppedTimeline.none { it.content.startsWith("sent ") })
  }

  @Test
  fun `open geohash DM and account Nostr DM do not cross-route or fall back to mesh squatters`() {
    val openGeoPeer = "nostr_" + "d".repeat(16)
    GeohashConversationRegistry.set(openGeoPeer, "s000")
    chatState.setSelectedLocationChannel(ChannelID.Mesh)
    chatState.setSelectedPrivateChatPeer(openGeoPeer)
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("deadbeef00001111" to "alice"))

    val routed = mutableListOf<Triple<String, String, String>>()
    val host = recordingHost(routed)
    commandProcessor.processCommand("/msg @alice hi", meshService, "self", { _, _, _, _, _ -> }, host)

    assertEquals(openGeoPeer, chatState.getSelectedPrivateChatPeerValue())
    assertTrue(routed.isEmpty())
    verify(meshService, Mockito.never()).getPeerNicknames()

    // An Account-mailbox Nostr DM (no GeohashConversationRegistry entry) open over a background
    // geohash channel must not resolve background geohash participants or tag a geohash DM.
    val accountNostrPeer = "nostr_" + "e".repeat(16)
    val geoBobPubkey = "b".repeat(60) + "4444"
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "s000"))
    )
    chatState.setGeohashPeople(
      listOf(GeoPerson(id = geoBobPubkey, displayName = "bob", lastSeen = Date(1)))
    )
    chatState.setSelectedPrivateChatPeer(accountNostrPeer)
    whenever(meshService.getPeerNicknames()).thenReturn(emptyMap())

    commandProcessor.processCommand("/msg @bob hi", meshService, "self", { _, _, _, _, _ -> }, host)

    assertEquals(accountNostrPeer, chatState.getSelectedPrivateChatPeerValue())
    assertNull(GeohashConversationRegistry.get("nostr_${geoBobPubkey.take(16)}"))
  }

  @Test
  fun `geohash msg excludes own derived persona and prepares end-to-end geohash DM routing`() {
    val geohash = "s000"
    val ownPubkey =
      com.bitchat.android.nostr.NostrIdentityBridge.deriveIdentity(geohash, context).publicKeyHex.lowercase()
    val remoteAlicePubkey = "c".repeat(60) + "3333"
    val expectedConvKey = "nostr_${remoteAlicePubkey.take(16)}"
    chatState.setNickname("alice")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, geohash))
    )
    chatState.setGeohashPeople(
      listOf(
        GeoPerson(id = ownPubkey, displayName = "alice", lastSeen = Date(2)),
        GeoPerson(id = remoteAlicePubkey, displayName = "alice", lastSeen = Date(1))
      )
    )
    whenever(meshService.myPeerID).thenReturn("1111222233334444")
    val meshAccess: com.bitchat.android.ui.session.MeshAccess = mock()
    whenever(meshAccess.unified).thenReturn(meshService)
    val sessionScope = com.bitchat.android.ui.session.ChatSessionScope.forTest(testScope)
    val outboxFile = File(context.cacheDir, "cmd-geo-e2e-${UUID.randomUUID()}.sealed")
    try {
      MessageRouter.disableSchedulerForTesting = true
      MessageRouter.resetForTesting()
      MessageRouter.outboxStoreFactory = {
        MessageOutboxStore(outboxFile, InMemoryConversationStorageCipher())
      }
      MessageRouter.nostrTransportFactory = { mock() }
      val geohashSession = com.bitchat.android.ui.session.GeohashSession(
        application = context as Application,
        state = chatState,
        messageManager = messageManager,
        dataManager = DataManager(context),
        notificationManager = mock(),
        channelManager = channelManager,
        locationChannelManagerLazy = dagger.Lazy { mock() },
        nostrRelayManager = mock(),
        placeFeedManager = mock(),
        sessionScope = sessionScope
      )
      val messageSender = com.bitchat.android.ui.session.MessageSender(
        application = context as Application,
        state = chatState,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = PrivateChatManager(
          state = chatState,
          messageManager = messageManager,
          dataManager = DataManager(context),
          noiseSessionDelegate = mock<NoiseSessionDelegate>(),
          strings = EnglishStrings
        ),
        commandProcessor = commandProcessor,
        geohashSession = geohashSession,
        groupChatSession = mock(),
        privateChatSession = mock(),
        contactFavorites = mock(),
        mediaSendingManager = mock(),
        conversationListPreferences = mock(),
        meshAccess = meshAccess,
        sessionScope = sessionScope
      )

      messageSender.sendMessage("/msg @alice hello geo")

      assertEquals(expectedConvKey, chatState.getSelectedPrivateChatPeerValue())
      assertEquals(geohash, GeohashConversationRegistry.get(expectedConvKey))
      assertEquals(remoteAlicePubkey, GeohashAliasRegistry.get(expectedConvKey))
      assertEquals(
        DeliveryStatus.Sent,
        chatState.getPrivateChatsValue()[expectedConvKey]?.single()?.deliveryStatus
      )
    } finally {
      sessionScope.clear()
      outboxFile.delete()
      File(outboxFile.path + ".tmp").delete()
    }
  }
}
