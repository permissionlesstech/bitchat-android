package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.android.features.media.ImageDecodeBoundsRobolectricTest
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.RemoteMediaReference
import java.io.File
import java.util.Date
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What a media card goes through after it appeared must not make the conversation jump.
 *
 * The list stands on its lower edge, so the message above the card moves by exactly as much as the
 * card's height changes. Its position is followed frame by frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaMessageMotionTest {
    private val compose = createComposeRule()

    @get:Rule
    val files = TemporaryFolder()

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

    private val meshService = mock<MeshService> { on { myPeerID } doReturn "0000000000000000" }
    private val cancelled = mutableListOf<String>()
    private var messages by mutableStateOf(
        List(20) {
            BitchatMessage(id = "m$it", sender = "alice", content = "synthetic $it.", timestamp = Date(it * 1_000L))
        }
    )

    private fun setContent() {
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources)
            ) {
                MessagesList(
                    timeline = messages,
                    currentUserNickname = "me",
                    meshService = meshService,
                    modifier = Modifier.size(360.dp, 640.dp),
                    conversationKey = "mesh",
                    onCancelTransfer = { cancelled += it.id },
                )
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun above(): Float = compose.onNodeWithText("synthetic 19.").getUnclippedBoundsInRoot().top.value

    private fun frames(count: Int): List<Float> = List(count) {
        compose.mainClock.advanceTimeByFrame()
        above()
    }

    private fun arrive(message: BitchatMessage) {
        messages = messages + message
    }

    private fun change(edit: (BitchatMessage) -> BitchatMessage) {
        messages = messages.dropLast(1) + edit(messages.last())
    }

    private fun media(type: BitchatMessageType, mine: Boolean = true, status: DeliveryStatus? = null): BitchatMessage {
        val name = when (type) {
            BitchatMessageType.Audio -> "note.m4a"
            BitchatMessageType.Image -> "photo.jpg"
            else -> "a synthetic report with a name for two lines.pdf"
        }
        val file = File(files.root, name).apply { writeBytes(ByteArray(12_000)) }
        return BitchatMessage(
            id = "media", sender = if (mine) "me" else "bob", content = file.path, type = type,
            timestamp = Date(21_000), deliveryStatus = status,
            author = if (mine) MessageAuthor.Me else MessageAuthor.Other
        )
    }

    private fun largestStep(path: List<Float>): Float = path.zipWithNext { a, b -> abs(b - a) }.max()

    /** Sent within moments, as over a fast link, and slowly: neither may be seen in the layout. */
    private fun sendMovesNothing(type: BitchatMessageType) {
        setContent()
        arrive(media(type, status = DeliveryStatus.PartiallyDelivered(0, 100)))
        val path = frames(8).toMutableList()
        change { it.copy(deliveryStatus = DeliveryStatus.PartiallyDelivered(50, 100)) }
        path += frames(4)
        change { it.copy(deliveryStatus = DeliveryStatus.Delivered("mesh", Date(0))) }
        path += frames(60)
        assertTrue("$type sank back while arriving: $path", path.zipWithNext().all { (a, b) -> b <= a })

        change { it.copy(deliveryStatus = DeliveryStatus.PartiallyDelivered(10, 100)) }
        val again = frames(20).toMutableList()
        change { it.copy(deliveryStatus = DeliveryStatus.Delivered("mesh", Date(0))) }
        again += frames(20)
        assertEquals("$type changed size with its send: $again", setOf(path.last()), again.toSet())
    }

    @Test
    fun `a voice note keeps its size while it is sent`() = sendMovesNothing(BitchatMessageType.Audio)

    @Test
    fun `a file keeps its size while it is sent`() = sendMovesNothing(BitchatMessageType.File)

    @Test
    fun `a photo keeps its size while it is sent`() {
        ImageBoundsCache.put(File(files.root, "photo.jpg").path, 400, 300)
        sendMovesNothing(BitchatMessageType.Image)
    }

    @Test
    fun `a send that fails makes room for its label smoothly`() {
        setContent()
        arrive(media(BitchatMessageType.Audio, status = DeliveryStatus.PartiallyDelivered(0, 100)))
        val settled = frames(60).last()

        change { it.copy(deliveryStatus = DeliveryStatus.Failed("synthetic")) }
        val path = frames(30)

        assertTrue("no room for the label", path.last() < settled)
        assertTrue("jumped: $path", largestStep(listOf(settled) + path) <= 4f)
    }

    @Test
    fun `received media grows into what was loaded`() {
        setContent()
        val photo = media(BitchatMessageType.Image, mine = false)
        ImageBoundsCache.put(photo.content, 400, 300)
        val reference = RemoteMediaReference(
            url = "https://media.invalid/" + "a".repeat(64),
            key = "A".repeat(43),
            cipherSha256 = "a".repeat(64),
            plainSha256 = "b".repeat(64),
            sizeBytes = 12_000,
            mimeType = "image/jpeg",
            fileName = "photo.jpg",
        )
        arrive(photo.copy(content = reference.encode()))
        val settled = frames(60).last()

        change { it.copy(content = photo.content) }
        val path = frames(40)

        val grown = settled - path.last()
        assertTrue("the photo is no taller than its placeholder", grown > 50f)
        assertTrue("jumped: $path", largestStep(listOf(settled) + path) < grown / 3)
    }

    @Test
    fun `the button of a voice note stops its send and then plays it`() {
        setContent()
        arrive(media(BitchatMessageType.Audio, status = DeliveryStatus.PartiallyDelivered(0, 100)))
        frames(60)
        val cancel = compose.onNodeWithContentDescription("Cancel")
        val place = cancel.getUnclippedBoundsInRoot()
        cancel.performClick()
        assertEquals(listOf("media"), cancelled)

        change { it.copy(deliveryStatus = DeliveryStatus.Delivered("mesh", Date(0))) }
        frames(20)
        cancel.assertDoesNotExist()
        assertEquals(
            place,
            compose.onNodeWithContentDescription(EnglishStrings.get(R.string.cd_play_voice)).getUnclippedBoundsInRoot()
        )
    }

    @Test
    fun `an outgoing photo with a rejected preview remains cancellable`() {
        val oversized = ImageDecodeBoundsRobolectricTest.syntheticPngFile(files.root, width = 16_385, height = 1)
        ImageBoundsCache.put(oversized.path, 16_385, 1)
        setContent()
        arrive(
            media(BitchatMessageType.Image, status = DeliveryStatus.PartiallyDelivered(25, 100))
                .copy(content = oversized.path)
        )

        val cancelLabel = EnglishStrings.get(R.string.cd_cancel)
        val unavailableLabel = EnglishStrings.get(R.string.image_unavailable)
        val minTapPx = with(compose.density) { 24.dp.toPx() }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithContentDescription(cancelLabel).fetchSemanticsNodes().isNotEmpty()
        }
        val initialCancel = compose.onAllNodesWithContentDescription(cancelLabel).fetchSemanticsNodes().single()
        assertTrue(
            "expected usable cancel dimensions, got ${initialCancel.size}",
            initialCancel.size.width >= minTapPx && initialCancel.size.height >= minTapPx,
        )
        frames(30)

        val cancel = compose.onNodeWithContentDescription(cancelLabel)
        cancel.performClick()
        assertEquals(listOf("media"), cancelled)

        change { it.copy(deliveryStatus = DeliveryStatus.Delivered("mesh", Date(0))) }
        frames(30)
        cancel.assertDoesNotExist()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText(unavailableLabel).fetchSemanticsNodes().isNotEmpty()
        }
        frames(20)
        compose.onNodeWithText(unavailableLabel).assertIsDisplayed()

        // The first tap may happen before decoding finishes. Put the same card back
        // into the sending state to check that Cancel still works after rejection.
        change { it.copy(deliveryStatus = DeliveryStatus.PartiallyDelivered(50, 100)) }
        frames(20)
        cancel.performClick()
        assertEquals(listOf("media", "media"), cancelled)
    }
}
