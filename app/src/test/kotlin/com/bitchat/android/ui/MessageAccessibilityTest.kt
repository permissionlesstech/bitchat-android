package com.bitchat.android.ui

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
                currentUserNickname = "alex",
                myPeerId = myPeerId,
            ),
        )

        val selected = selectIncomingAnnouncementTarget(
            messages = listOf(ownRenamed, peerWithSameNick),
            enteringIds = setOf(ownRenamed.id, peerWithSameNick.id),
            currentUserNickname = "alex",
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
        )
        val earlierPeer = BitchatMessage(
            id = "g-peer-1",
            sender = "sam#5678",
            content = "first",
            timestamp = Date(1_000L),
            senderPeerID = "geohash:s0000",
        )
        val latestPeer = BitchatMessage(
            id = "g-peer-2",
            sender = "sam#5678",
            content = "second",
            timestamp = Date(2_000L),
            senderPeerID = "geohash:s0000",
        )

        val selected = selectIncomingAnnouncementTarget(
            messages = listOf(earlierPeer, latestPeer, geohashSelf),
            enteringIds = setOf(earlierPeer.id, latestPeer.id, geohashSelf.id),
            currentUserNickname = "alex",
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
