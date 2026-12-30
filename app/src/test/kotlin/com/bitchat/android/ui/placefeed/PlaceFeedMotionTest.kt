package com.bitchat.android.ui.placefeed

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedPost
import com.bitchat.android.nostr.placefeed.PlaceFeedReaction
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.core.ui.LocationSearchRow
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.bitchat.android.nostr.placefeed.PlaceFeedDraft

/** What changes in the Place Feed moves its neighbours over several frames, and comes to rest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h2000dp")
class PlaceFeedMotionTest {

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

    private fun setContent(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalResources provides testResources, content = content)
    }

    /** Unit tests run without the app's resources: the English texts, and an empty picture for each icon. */
    private val testResources by lazy {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = EnglishStrings.find(id) ?: base.getText(id)
            override fun getString(id: Int): String = getText(id).toString()
            override fun getString(id: Int, vararg formatArgs: Any?): String = getString(id).format(*formatArgs)
            override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String = "$quantity"
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                outValue.string = "icon.png"
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                BitmapDrawable(base, Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888))
        }
    }

    private fun framesOf(position: () -> Float, change: () -> Unit): List<Float> {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(position())
        compose.runOnUiThread(change)
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            frames += position()
        }
        // Only returns once nothing moves any more.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("has come to rest", frames.last(), position(), 1f)
        return frames
    }

    private fun assertGlides(frames: List<Float>, atLeast: Float, largestStep: Float? = null) {
        val distance = abs(frames.last() - frames.first())
        assertTrue("moves: $frames", distance >= atLeast)
        assertSmooth(frames, largestStep ?: (distance * 0.3f))
    }

    private fun assertSmooth(frames: List<Float>, largestStep: Float) {
        val largest = frames.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest: $frames", largest <= largestStep)
    }

    private fun textNode(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
    private fun leftOf(text: String) = textNode(text).getUnclippedBoundsInRoot().left.value
    private fun topOf(text: String) = textNode(text).getUnclippedBoundsInRoot().top.value

    private fun post(id: String, text: String, replyTo: String? = null, isReply: Boolean = true) = PlaceFeedPost(
        id = id,
        pubkey = id.repeat(64).take(64),
        content = text,
        createdAtSeconds = 1_000,
        nickname = "person $id",
        geohash = "s000",
        rootEventId = if (isReply) "a" else null,
        replyToEventId = replyTo
    )

    private var ownPosts by mutableStateOf(emptySet<String>())
    private var reactions by mutableStateOf(emptyList<PlaceFeedReaction>())

    private fun ui() = PlaceFeedUi(
        nowSeconds = 2_000,
        autoLoadMedia = false,
        isSending = false,
        isMining = false,
        metaFor = { post, parentAuthor ->
            PlaceFeedPostMeta(
                isOwn = post.id in ownPosts,
                trust = PlaceFeedAuthorTrust.NONE,
                replyCount = 0,
                reactions = reactions,
                parentAuthor = parentAuthor
            )
        },
        actionsFor = { _, onReply, _ ->
            PlaceFeedPostActions(null, onReply, {}, {}, null, null, {}, {}, {})
        }
    )

    @Composable
    private fun Thread(root: PlaceFeedPost?, replies: List<PlaceFeedPost>, target: PlaceFeedPost? = null) {
        PlaceFeedThreadView(
            root = root,
            replies = replies,
            ui = ui(),
            draft = PlaceFeedDraft(),
            replyTarget = target,
            error = null,
            onDismissError = {},
            onReplyTargetChange = {},
            onSend = {},
            onBack = {},
            onClose = {}
        )
    }

    @Test
    fun answerStepsInOnceItsParentArrives() {
        val answer = post("c", "the answer", replyTo = "b")
        var replies by mutableStateOf(listOf(answer))
        setContent { Thread(post("a", "the post", isReply = false), replies) }

        val frames = framesOf({ leftOf("the answer") }) { replies = listOf(answer, post("b", "the parent")) }
        assertEquals(22f, frames.last() - frames.first(), 1f)
        assertGlides(frames, atLeast = 20f)
    }

    @Test
    fun reactionsAndTheMetaLineMakeRoomInAReply() {
        val replies = listOf(post("b", "the reply"), post("c", "the next one"))
        setContent { Thread(post("a", "the post", isReply = false), replies) }

        val meta = framesOf({ topOf("the reply") - topOf("person b") }) { ownPosts = setOf("b") }
        assertGlides(meta, atLeast = 10f)
        val coming = framesOf({ topOf("the next one") }) {
            reactions = listOf(PlaceFeedReaction("👍", 1, false), PlaceFeedReaction("🎉", 2, true))
        }
        assertSmooth(coming, largestStep = 4f)
        assertSmooth(framesOf({ topOf("the next one") }) { reactions = emptyList() }, largestStep = 4f)
    }

    @Test
    fun cancelButtonOfAReplyMakesRoomBothWays() {
        val reply = post("b", "the reply")
        var target by mutableStateOf<PlaceFeedPost?>(null)
        setContent {
            Column {
                PlaceFeedComposer(
                    draft = PlaceFeedDraft(),
                    placeholder = "",
                    isSending = false,
                    isMining = false,
                    onSend = {},
                    reach = placeReach("u4pruydq", isReply = true),
                    replyingTo = target?.displayName ?: "someone",
                    onCancelReply = if (target != null) ({}) else null
                )
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        fun below() = compose.onNodeWithTag("below").getUnclippedBoundsInRoot().top.value
        assertGlides(framesOf(::below) { target = reply }, atLeast = 10f, BUTTON_STEP)
        assertGlides(framesOf(::below) { target = null }, atLeast = 10f, BUTTON_STEP)
    }

    @Test
    fun nearbyPlacesOpenOverTime() {
        var nearby by mutableStateOf(emptyList<GeohashChannel>())
        var isAvailable by mutableStateOf(false)
        setContent {
            PlaceFeedPlacePicker(
                current = null,
                activeChannel = null,
                locationAvailable = isAvailable,
                nearby = nearby,
                locationNames = emptyMap(),
                bookmarks = listOf("s000"),
                bookmarkNames = emptyMap(),
                locationBlocker = PlaceFeedLocationBlocker.NONE,
                onEnableLocation = {},
                onRetryLocation = {},
                onPick = {},
                onBack = null,
                onClose = {},
                embedded = true
            )
        }
        val bookmark = "s000"
        fun top() = compose.onNodeWithText(bookmark, substring = true).getUnclippedBoundsInRoot().top.value

        val opening = framesOf(::top) {
            isAvailable = true
            nearby = listOf("e0", "e0000", "e000000").zip(
                listOf(GeohashChannelLevel.REGION, GeohashChannelLevel.CITY, GeohashChannelLevel.BLOCK)
            ) { geohash, level -> GeohashChannel(level, geohash) }
        }
        assertGlides(opening, atLeast = 80f)
        assertGlides(
            framesOf(::top) {
                isAvailable = false
                nearby = emptyList()
            },
            atLeast = 80f
        )
    }

    @Test
    fun namesFromBeforeLocationWasSwitchedOffDoNotEndUpOnOtherPlaces() {
        fun places(vararg geohashes: String) = geohashes.toList().zip(
            listOf(GeohashChannelLevel.REGION, GeohashChannelLevel.CITY)
        ) { geohash, level -> GeohashChannel(level, geohash) }
        var nearby by mutableStateOf(places("e0", "e0000"))
        var names by mutableStateOf(mapOf(GeohashChannelLevel.CITY to "Synthetic Town"))
        var isAvailable by mutableStateOf(true)
        setContent {
            PlaceFeedPlacePicker(
                current = null,
                activeChannel = null,
                locationAvailable = isAvailable,
                nearby = nearby,
                locationNames = names,
                bookmarks = emptyList(),
                bookmarkNames = emptyMap(),
                locationBlocker = PlaceFeedLocationBlocker.NONE,
                onEnableLocation = {},
                onRetryLocation = {},
                onPick = {},
                onBack = null,
                onClose = {},
                embedded = true
            )
        }
        compose.onNodeWithText("Synthetic Town").assertExists()

        compose.runOnUiThread {
            isAvailable = false
            nearby = emptyList()
            names = emptyMap()
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            isAvailable = true
            nearby = places("k0", "k0000")
        }
        compose.waitForIdle()
        compose.onNodeWithText("Synthetic Town").assertDoesNotExist()
    }

    @Test
    fun givingUpOnALocationMakesRoomForTheButton() {
        var isTooLong by mutableStateOf(false)
        setContent {
            Column(Modifier.size(width = 200.dp, height = 400.dp)) {
                LocationSearchRow(text = "Looking", isTakingTooLong = isTooLong, onRetry = {})
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        fun below() = compose.onNodeWithTag("below").getUnclippedBoundsInRoot().top.value
        assertGlides(framesOf(::below) { isTooLong = true }, atLeast = 5f, BUTTON_STEP)
    }

    private companion object {
        /** The most a button of 48 dp grows in a frame. */
        const val BUTTON_STEP = 9f
    }
}
