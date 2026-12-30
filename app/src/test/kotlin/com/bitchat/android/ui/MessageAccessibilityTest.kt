package com.bitchat.android.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import com.bitchat.android.R
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.bitchat.android.util.RtlBidiHelper
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MessageAccessibilityTest {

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

    @Test
    fun `selectIncomingAnnouncementTarget ignores own peer id and announces shared-nickname peer`() {
        val myPeerId = "peer-self-0001"
        val ownRenamed = BitchatMessage(
            id = "m-own",
            sender = "old-nick",
            content = "my own message",
            timestamp = Date(1_000L),
            senderPeerID = myPeerId,
        )
        val peerWithSameNick = BitchatMessage(
            id = "m-peer-same-nick",
            sender = "alex",
            content = "hello from another alex",
            timestamp = Date(2_000L),
            senderPeerID = "peer-other-0002",
        )

        assertNull(
            selectIncomingAnnouncementTarget(
                messages = listOf(ownRenamed),
                enteringIds = setOf(ownRenamed.id),
                myPeerId = myPeerId,
            ),
        )

        val selected = selectIncomingAnnouncementTarget(
            messages = listOf(ownRenamed, peerWithSameNick),
            enteringIds = setOf(ownRenamed.id, peerWithSameNick.id),
            myPeerId = myPeerId,
        )
        assertEquals(peerWithSameNick.id, selected?.id)
    }

    @Test
    fun `selectIncomingAnnouncementTarget skips geohash self messages and picks latest peer`() {
        val myPeerId = "peer-self-0001"
        val geohashSelf = BitchatMessage(
            id = "g-self",
            sender = "alex#1234",
            content = "my geohash post",
            timestamp = Date(3_000L),
            senderPeerID = "geohash:s0000",
            author = MessageAuthor.Me,
        )
        val earlierPeer = BitchatMessage(
            id = "g-peer-1",
            sender = "sam#5678",
            content = "first",
            timestamp = Date(1_000L),
            senderPeerID = "nostr:synthetic",
        )
        val latestPeer = BitchatMessage(
            id = "g-peer-2",
            sender = "sam#5678",
            content = "second",
            timestamp = Date(2_000L),
            senderPeerID = "nostr:synthetic",
        )

        val selected = selectIncomingAnnouncementTarget(
            messages = listOf(earlierPeer, latestPeer, geohashSelf),
            enteringIds = setOf(earlierPeer.id, latestPeer.id, geohashSelf.id),
            myPeerId = myPeerId,
        )
        assertEquals(latestPeer.id, selected?.id)
    }

    @Test
    fun `DeliveryStatusIcon exposes localized description without raw check glyphs`() {
        var status by mutableStateOf<DeliveryStatus>(DeliveryStatus.Sending)
        compose.setContent {
            DeliveryStatusIcon(status = status)
        }

        val cases = listOf(
            DeliveryStatus.Sending to "Message sending",
            DeliveryStatus.Sent to "Message sent",
            DeliveryStatus.Delivered(to = "peer", at = Date(1_000L)) to "Message delivered",
            DeliveryStatus.Read(by = "peer", at = Date(2_000L)) to "Message read",
            DeliveryStatus.Failed(reason = "timeout") to "Message failed to send",
            DeliveryStatus.PartiallyDelivered(reached = 2, total = 5) to
                "Message sending, 2 of 5 parts delivered",
        )

        for ((nextStatus, expectedDescription) in cases) {
            status = nextStatus
            compose.waitForIdle()
            val node = compose.onNodeWithContentDescription(expectedDescription)
            node.assertIsDisplayed()
            node.assertContentDescriptionEquals(expectedDescription)
            val semantics = node.fetchSemanticsNode().config
            assertFalse(
                "raw checkmark text should be cleared from semantics",
                SemanticsProperties.Text in semantics,
            )
        }
    }

    @Test
    fun `a private file on its way out shows its progress, not a delivery count`() {
        val message = BitchatMessage(
            sender = "alex",
            content = "synthetic.m4a",
            timestamp = Date(1_000L),
            isPrivate = true,
            deliveryStatus = DeliveryStatus.PartiallyDelivered(reached = 3, total = 4),
        )
        compose.setContent {
            PaperMessageMeta(message, isSelf = true, timeFormatter = SimpleDateFormat("'time'", Locale.US))
        }
        compose.onNodeWithText("${RtlBidiHelper.isolate("TIME")} · 75%").assertIsDisplayed()
    }

    @Test
    fun `a channel message that could not be sent says so`() {
        val message = BitchatMessage(
            sender = "alex",
            content = "synthetic.jpg",
            timestamp = Date(1_000L),
            deliveryStatus = DeliveryStatus.Failed("transfer could not be sent"),
        )
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        val resources = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence =
                if (id == R.string.group_message_not_delivered) "Not delivered" else super.getText(id)
        }
        compose.setContent {
            CompositionLocalProvider(LocalResources provides resources) {
                PaperMessageMeta(message, isSelf = true, timeFormatter = SimpleDateFormat("'time'", Locale.US))
            }
        }
        compose.onNodeWithText("NOT DELIVERED").assertIsDisplayed()
    }

    @Test
    fun `a channel message that was sent shows only its time`() {
        val message = BitchatMessage(
            sender = "alex",
            content = "synthetic.jpg",
            timestamp = Date(1_000L),
            deliveryStatus = DeliveryStatus.Delivered("mesh", Date(1_000L)),
        )
        compose.setContent {
            PaperMessageMeta(message, isSelf = true, timeFormatter = SimpleDateFormat("'time'", Locale.US))
        }
        compose.onNodeWithText("TIME", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Message delivered").assertDoesNotExist()
    }

    @Test
    fun `a message offers its menu to a screen reader but no tap that does nothing`() {
        val opened = mutableListOf<String>()
        showMessage("hello there") { opened += it.content }

        val node = compose.onNodeWithText("hello there").fetchSemanticsNode().config
        assertFalse("a tap does nothing here", SemanticsActions.OnClick in node)
        compose.onNodeWithText("hello there").performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(listOf("hello there"), opened)
    }

    @Test
    fun `holding the words of a message buzzes once and opens its menu`() {
        val opened = mutableListOf<String>()
        val haptics = mutableListOf<HapticFeedbackType>()
        showMessage("hello there", haptics) { opened += it.content }

        compose.onNodeWithText("hello there").performTouchInput { longClick() }

        assertEquals(listOf("hello there"), opened)
        assertEquals(listOf(HapticFeedbackType.LongPress), haptics)
    }

    @Test
    fun `a screen reader finds the links in a message and can open them`() {
        val text = buildAnnotatedString {
            append("see ")
            pushStringAnnotation("url_click", "https://example.org")
            append("example.org")
            pop()
        }
        val opened = mutableListOf<String>()
        compose.setContent {
            AnnotatedClickableText(
                text = text,
                annotationTags = listOf("url_click"),
                onAnnotationClick = { _, item -> opened.add(item) },
            )
        }

        val spoken = compose.onNodeWithText("see example.org").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single()
        val range = spoken.getLinkAnnotations(0, spoken.length).single()
        assertEquals("example.org", spoken.text.substring(range.start, range.end))
        val link = range.item as LinkAnnotation.Clickable
        compose.runOnUiThread { link.linkInteractionListener?.onClick(link) }
        assertEquals(listOf("https://example.org"), opened)
    }

    @Test
    fun `a name is a button for a screen reader`() {
        val mentioned = mutableListOf<String>()
        compose.setContent {
            AnnotatedClickableText(
                text = buildAnnotatedString {
                    pushStringAnnotation("nickname_click", "sam#1234")
                    append("sam")
                    pop()
                },
                annotationTags = listOf("nickname_click"),
                onAnnotationClick = { _, item -> mentioned.add(item) },
                clickLabel = "Mention sam",
            )
        }

        val action = compose.onNodeWithText("sam").fetchSemanticsNode().config[SemanticsActions.OnClick]
        assertEquals("Mention sam", action.label)
        compose.onNodeWithText("sam").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("sam#1234"), mentioned)
    }

    private fun showMessage(
        text: String,
        haptics: MutableList<HapticFeedbackType> = mutableListOf(),
        onLongPress: (BitchatMessage) -> Unit,
    ) {
        val mesh = mock<MeshService> { on { myPeerID } doReturn "peer-self-0001" }
        val feedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalHapticFeedback provides feedback,
                LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources),
            ) {
                MessageItem(
                    message = BitchatMessage(
                        sender = "sam",
                        content = text,
                        timestamp = Date(1_000L),
                        senderPeerID = "peer-other-0002",
                    ),
                    currentUserNickname = "alex",
                    meshService = mesh,
                    onMessageLongPress = onLongPress,
                )
            }
        }
    }

    @Test
    fun `MessagesList emits no extra sibling layout node in a weighted Column`() {
        val app = RuntimeEnvironment.getApplication()
        val am = app.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)

        val meshService = mock<MeshService> { on { myPeerID } doReturn "peer-self-0001" }
        var timeline by mutableStateOf(
            listOf(
                BitchatMessage(
                    id = "m1",
                    sender = "sam",
                    content = "initial synthetic message",
                    timestamp = Date(1_000L),
                    senderPeerID = "peer-other-0002",
                ),
            ),
        )

        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources),
            ) {
                Column(modifier = Modifier.size(360.dp, 640.dp)) {
                    MessagesList(
                        timeline = timeline,
                        currentUserNickname = "alex",
                        meshService = meshService,
                        modifier = Modifier.weight(1f),
                        conversationKey = "dm:peer-other-0002",
                    )
                }
            }
        }
        compose.waitForIdle()

        timeline = timeline + BitchatMessage(
            id = "m2",
            sender = "sam",
            content = "newly arrived synthetic message",
            timestamp = Date(2_000L),
            senderPeerID = "peer-other-0002",
        )
        compose.waitForIdle()

        compose.onNodeWithText("newly arrived synthetic message", substring = true).assertIsDisplayed()
    }
}
