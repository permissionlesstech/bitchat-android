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
import junit.framework.TestCase.assertFalse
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
    coroutineScope = testScope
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
        noiseSessionDelegate = mock<NoiseSessionDelegate>()
      )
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

    assertEquals("unknown command: /unknown. type / to see available commands.", chatState.getChannelMessagesValue()["#synthetic"]?.single()?.content)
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
    assertTrue(chatState.getUnreadPrivateMessagesValue().isEmpty())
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
  fun `command feedback stays in selected private chat without marking unread`() {
    val peer = "0102030405060708"
    chatState.setSelectedPrivateChatPeer(peer)
    execute("/unknown")
    assertEquals(1, chatState.getPrivateChatsValue()[peer]?.size)
    assertTrue(chatState.getUnreadPrivateMessagesValue().isEmpty())
    assertTrue(chatState.getMessagesValue().isEmpty())
  }

  @Test
  fun `join help includes the optional password`() {
    execute("/join")
    assertEquals("usage: /join <channel> [password]", chatState.getMessagesValue().single().content)
  }

  @Test
  fun `suggestions leave out commands that have a button`() {
    commandProcessor.updateCommandSuggestions("/")
    assertEquals(
      listOf("/clear", "/hug", "/j", "/pay", "/slap", "/unblock"),
      chatState.getCommandSuggestionsValue().map { it.command }
    )
    commandProcessor.updateCommandSuggestions("/bl")
    assertFalse(chatState.getShowCommandSuggestionsValue())
  }

  @Test
  fun `a chosen command shows its next step until something follows it`() {
    commandProcessor.updateCommandSuggestions("/h")
    val text = commandProcessor.selectCommandSuggestion(chatState.getCommandSuggestionsValue().single())
    assertEquals("/hug ", text)
    val chosen = chatState.getCommandSuggestionsValue().single()
    assertTrue(chosen.isChosen)
    assertEquals(R.string.command_name_next, chosen.nextStep)

    commandProcessor.updateCommandSuggestions("/hug a")
    assertFalse(chatState.getShowCommandSuggestionsValue())
  }

  @Test
  fun `commands with a button still explain their next step when typed`() {
    commandProcessor.updateCommandSuggestions("/ban ")
    assertEquals("/block", chatState.getCommandSuggestionsValue().single().command)
  }

  private fun execute(command: String) {
    commandProcessor.processCommand(command, meshService, "self", { _, _, _, _ -> })
  }

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when using lower case join command, command returns true`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/j $channel",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _ -> },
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
      onSendMessage = { _, _, _, _ -> },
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
      onSendMessage = { _, _, _, _ -> }, host = null
    )

    assertEquals(result, true)
  }

  @Test
  fun `msg command persists incoming messages as locally read through shared chat opening`() {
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

    commandProcessor = CommandProcessor(
      state = chatState,
      messageManager = messageManager,
      channelManager = channelManager,
      privateChatManager = PrivateChatManager(
        state = chatState,
        messageManager = messageManager,
        dataManager = DataManager(context = context),
        noiseSessionDelegate = mock<NoiseSessionDelegate>(),
        markMessageReadLocally = locallyRead::add
      )
    )

    commandProcessor.processCommand(
      command = "/msg alice",
      meshService = meshService,
      myPeerID = "self",
      onSendMessage = { _, _, _, _ -> },
      host = null
    )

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
        noiseSessionDelegate = mock<NoiseSessionDelegate>()
      )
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
      onSendMessage = { _, _, _, _ -> },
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
        onSendMessage = { _, _, _, _ -> error("blocking must not publish a message") },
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
        onSendMessage = { _, _, _, _ -> error("blocking must not publish a message") },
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
      onSendMessage = { _, _, _, _ -> },
      host = null
    )

    assertEquals(
      "invalid cashu token — not sending it",
      chatState.getChannelMessagesValue()["geo:$geohash"]?.single()?.content
    )
    assertEquals(0, chatState.getMessagesValue().size)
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
      onSendMessage = { _, _, _, _ -> },
      host = null
    )

    assertEquals("#backchannel", chatState.getCurrentChannelValue())
    assertEquals(ChannelID.Mesh, chatState.selectedLocationChannel.value)
  }

  @Test
  fun `clearSuggestions hides the command suggestion popup`() {
    // Typing "/" opens the command popup.
    commandProcessor.updateCommandSuggestions("/")
    assertTrue(chatState.getShowCommandSuggestionsValue())

    // The send handlers call this after clearing the field in code, which does
    // not run the text-change handler that normally hides the popup.
    commandProcessor.clearSuggestions()
    assertFalse(chatState.getShowCommandSuggestionsValue())
    assertTrue(chatState.getCommandSuggestionsValue().isEmpty())
  }

  @Test
  fun `clearSuggestions hides the mention suggestion popup`() {
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("peer-1" to "alice"))

    // Typing "@a" opens the mention popup.
    commandProcessor.updateMentionSuggestions("@a", meshService)
    assertTrue(chatState.getShowMentionSuggestionsValue())

    commandProcessor.clearSuggestions()
    assertFalse(chatState.getShowMentionSuggestionsValue())
    assertTrue(chatState.getMentionSuggestionsValue().isEmpty())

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
      mediaSendingManager = mock()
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
        onSendMessage = { _, _, _, _ -> },
        host = messageSender
      )
      val nostrMsg = chatState.getPrivateChatsValue()[nostrAlias]?.single()
      assertEquals(DeliveryStatus.Sent, nostrMsg?.deliveryStatus)

      // RouteResult.DROPPED -> DeliveryStatus.Failed
      blocked = true
      commandProcessor.processCommand(
        command = "/msg alice blocked drop",
        meshService = meshService,
        myPeerID = "1111222233334444",
        onSendMessage = { _, _, _, _ -> },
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

  @Test
  fun `text set to an inserted mention hides both popups`() {
    // A command popup is open while the user taps a nickname in the message list.
    commandProcessor.updateCommandSuggestions("/")
    assertTrue(chatState.getShowCommandSuggestionsValue())

    // The composer re-syncs both popups with the inserted text, which ends in a
    // space, so neither popup matches it.
    commandProcessor.updateCommandSuggestions("/ @alice ")
    commandProcessor.updateMentionSuggestions("/ @alice ", meshService)
    assertFalse(chatState.getShowCommandSuggestionsValue())
    assertTrue(chatState.getCommandSuggestionsValue().isEmpty())
    assertFalse(chatState.getShowMentionSuggestionsValue())
    assertTrue(chatState.getMentionSuggestionsValue().isEmpty())
  }

  @Test
  fun `a mention followed by a space no longer matches the mention popup`() {
    whenever(meshService.myPeerID).thenReturn("me")
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("peer-1" to "alice"))

    commandProcessor.updateMentionSuggestions("@a", meshService)
    assertTrue(chatState.getShowMentionSuggestionsValue())

    commandProcessor.updateMentionSuggestions("@alice ", meshService)
    assertFalse(chatState.getShowMentionSuggestionsValue())
    assertTrue(chatState.getMentionSuggestionsValue().isEmpty())
  }

  @Test
  fun `command suggestions close once the input grows past the command`() {
    // The command popup only shows while the whole input is a prefix of a
    // command name or alias, and none of them contains a space or an @. An
    // input that can match the mention popup has already closed the command
    // popup.
    commandProcessor.updateCommandSuggestions("/h")
    assertTrue(chatState.getShowCommandSuggestionsValue())

    commandProcessor.updateCommandSuggestions("/hug @ali")
    assertFalse(chatState.getShowCommandSuggestionsValue())
    assertTrue(chatState.getCommandSuggestionsValue().isEmpty())
  }

  @Test
  fun `a restored command draft reopens the command popup`() {
    // Switching conversations restores the draft in code; re-syncing with the
    // restored text brings the popup back for a command draft.
    commandProcessor.updateCommandSuggestions("/j")
    assertTrue(chatState.getShowCommandSuggestionsValue())
    assertTrue(chatState.getCommandSuggestionsValue().isNotEmpty())

    // An empty restored draft leaves both popups hidden.
    commandProcessor.updateCommandSuggestions("")
    commandProcessor.updateMentionSuggestions("", meshService)
    assertFalse(chatState.getShowCommandSuggestionsValue())
    assertFalse(chatState.getShowMentionSuggestionsValue())
  }
}
