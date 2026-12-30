package com.bitchat.android.ui.composer

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.language.EnglishApplication
import com.bitchat.android.language.EnglishResources
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.onboarding.AccessPromptsState
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.routing.MessageOutboxStore
import com.bitchat.android.services.routing.MessageRouter
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.PrivateChatSheet
import com.bitchat.android.ui.chat.createChatViewModelForTest
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the field of a chat holds while a message from it is still on its way out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = EnglishApplication::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ComposerSendRobolectricTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(compose)

    /** Runs what the session does, only when a test says so. */
    private val session = StandardTestDispatcher()
    private val application: Application = RuntimeEnvironment.getApplication()
    private val peerID = "2222222222222222"
    private val blockedFingerprint = "synthetic-blocked-fingerprint"
    private val databaseName = "composer-send-${UUID.randomUUID()}.db"
    private lateinit var sessionScope: CoroutineScope
    private lateinit var viewModel: ChatViewModel
    private lateinit var repository: ConversationRepository
    private lateinit var identityConstruction: MockedConstruction<SecureIdentityStateManager>
    private lateinit var notificationConstruction: MockedConstruction<NotificationManager>
    private val accessPrompts: AccessPromptsViewModel = mock()

    @Before
    fun setUp() {
        AppStateStore.clear()
        MessageRouter.disableSchedulerForTesting = true
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = {
            MessageOutboxStore(
                File(application.cacheDir, "composer-send-${UUID.randomUUID()}.sealed"),
                InMemoryConversationStorageCipher()
            )
        }
        val mesh: MeshService = mock()
        whenever(mesh.myPeerID).thenReturn("aaaaaaaaaaaaaaaa")
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        whenever(mesh.getIdentityFingerprint()).thenReturn("ab".repeat(32))
        whenever(accessPrompts.state).thenReturn(MutableStateFlow(AccessPromptsState()))
        whenever(accessPrompts.nearbyRequested).thenReturn(MutableStateFlow(false))
        // The view model reads the blocklist once, when it is made.
        DataManager(application).addBlockedUser(blockedFingerprint)
        identityConstruction = Mockito.mockConstruction(SecureIdentityStateManager::class.java)
        notificationConstruction = Mockito.mockConstruction(NotificationManager::class.java)
        SeenMessageStore.getInstance(application)
        ConversationListPreferences.getInstance(application).clearInMemory()
        sessionScope = CoroutineScope(SupervisorJob() + session)
        viewModel = createChatViewModelForTest(application, mock<BluetoothMeshService>(), mesh, sessionScope)
        repository = ConversationRepository(
            context = application,
            dispatcher = Dispatchers.Unconfined,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.setConversationRepositoryForTest(repository)
    }

    @After
    fun tearDown() {
        sessionScope.cancel()
        ConversationListPreferences.getInstance(application).clearInMemory()
        AppStateStore.setConversationRepositoryForTest(null)
        repository.closeForTest()
        application.deleteDatabase(databaseName)
        notificationConstruction.close()
        identityConstruction.close()
        PeerFingerprintManager.getInstance().clearAllFingerprints()
        DataManager(application).removeBlockedUser(blockedFingerprint)
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        AppStateStore.clear()
    }

    private fun show(screen: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalResources provides EnglishResources(LocalResources.current)) {
                screen()
            }
        }
    }

    private fun showPrivateChat() = show {
        PrivateChatSheet(
            isPresented = true,
            peerID = peerID,
            viewModel = viewModel,
            accessPrompts = accessPrompts,
            onDismiss = {},
            onLeft = {},
            onOpenInfo = {}
        )
    }

    private fun field() = compose.onNode(hasSetTextAction())

    private fun runSession() {
        compose.runOnIdle { session.scheduler.advanceUntilIdle() }
        compose.waitForIdle()
    }

    private fun sentTexts() = AppStateStore.privateMessages.value.values.flatten()
        .filter { !it.isAppNotice }.map { it.content }

    @Test
    fun `text typed while a private message is still being sent stays in the field`() {
        showPrivateChat()
        field().performTextInput("first")
        field().performImeAction()
        compose.waitForIdle()

        field().performTextInput("second")
        runSession()

        assertEquals(listOf("first"), sentTexts())
        field().assertTextEquals("second")
    }

    @Test
    fun `pressing send twice in a private chat sends the message once`() {
        showPrivateChat()
        field().performTextInput("only once")
        field().performImeAction()
        field().performImeAction()
        runSession()

        assertEquals(listOf("only once"), sentTexts())
    }

    @Test
    fun `text that is refused returns to the private chat above what was typed since`() {
        showPrivateChat()
        field().performTextInput("refused")
        field().performImeAction()
        field().performTextInput("next")

        // Who this is becomes known only now, and it is someone we blocked.
        PeerFingerprintManager.getInstance()
            .updatePeerIDMapping(oldPeerID = null, newPeerID = peerID, fingerprint = blockedFingerprint)
        runSession()

        field().assertTextEquals("refused\nnext")
        assertEquals(emptyList<String>(), sentTexts())
    }
}
