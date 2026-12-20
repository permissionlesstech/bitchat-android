package com.bitchat.android.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.ContactIdentityResolver
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when using lower case join command, command returns true`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/j $channel",
      meshService = meshService,
      myPeerID = "peer-id",
      onSendMessage = { _, _, _, _ -> },
      viewModel = null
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
      viewModel = null
    )

    assertEquals(result, true)
  }

  @Ignore // Temporarily disabled due to Mockito final class issues
  @Test
  fun `when unknown command lower case is given, command returns true but does not process special handling`() {
    val channel = "channel-1"

    val result = commandProcessor.processCommand(
      command = "/wtfjoin $channel", meshService = meshService, myPeerID = "peer-id",
      onSendMessage = { _, _, _, _ -> }, viewModel = null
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
      viewModel = null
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
      viewModel = null
    )
  }

  @Test
  fun `block and ban in a geohash use the geohash block handler`() {
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "0000"))
    )
    val viewModel: ChatViewModel = mock()
    for (command in listOf("/block", "/ban")) {
      assertTrue(commandProcessor.processCommand(
        command = "$command @anon#a1b2",
        meshService = meshService,
        myPeerID = "self",
        onSendMessage = { _, _, _, _ -> error("blocking must not publish a message") },
        viewModel = viewModel
      ))
    }
    verify(viewModel, Mockito.times(2)).blockUserInGeohash("anon#a1b2", null)
    verify(meshService, Mockito.never()).getPeerNicknames()
  }

  @Test
  fun `block and ban use the named mesh timeline when a geohash is also selected`() {
    chatState.setCurrentChannel("backchannel")
    chatState.setSelectedLocationChannel(
      ChannelID.Location(GeohashChannel(GeohashChannelLevel.PROVINCE, "0000"))
    )
    whenever(meshService.getPeerNicknames()).thenReturn(mapOf("mesh-peer" to "anon#a1b2"))
    val viewModel: ChatViewModel = mock()

    for (command in listOf("/block", "/ban")) {
      assertTrue(commandProcessor.processCommand(
        command = "$command @anon#a1b2",
        meshService = meshService,
        myPeerID = "self",
        onSendMessage = { _, _, _, _ -> error("blocking must not publish a message") },
        viewModel = viewModel
      ))
    }

    verify(viewModel, Mockito.never()).blockUserInGeohash("anon#a1b2", null)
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
      viewModel = null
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
      viewModel = null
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
    commandProcessor.updateMentionSuggestions("@a", meshService, viewModel = null)
    assertTrue(chatState.getShowMentionSuggestionsValue())

    commandProcessor.clearSuggestions()
    assertFalse(chatState.getShowMentionSuggestionsValue())
    assertTrue(chatState.getMentionSuggestionsValue().isEmpty())

  }
}
