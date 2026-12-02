package com.bitchat.android.navigation

import android.content.Context
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import kotlin.math.abs
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.di.ChatSessionLifetimeEntryPoint
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.panic.PanicRestart
import com.bitchat.android.testhook.ChatSessionTestAccess
import com.bitchat.android.testhook.MeshTestAccess
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.PanicClear
import com.bitchat.android.ui.entryPoint
import java.util.Date
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.isActive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A panic against what the screen is doing: drawing, stopped, or reopened during the wipe. Each
 * runs up to the restart the panic asks for, which is stood in for ([PanicRestart]).
 *
 * No Compose test rule here. Its clock replaces the real frames, and a drawn frame is what the first
 * tests are about. Wipes the app's data, which the clean emulator is for.
 */
@RunWith(AndroidJUnit4::class)
class PanicAroundTheScreenTest {

    companion object {
        private const val PEER = "0123456789abcdef"
        private const val SLOW_WIPE_FILES = 6000
        private const val SEEDED_TEXT = "synthetic visible text"

        @JvmStatic
        @BeforeClass
        fun completeOnboarding() = OnboardedApp.prepare()
    }

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph get() = MeshTestAccess.of(context.applicationContext)
    private var scenario: ActivityScenario<MainActivity>? = null
    private val restart = PanicRestart()

    @Before
    fun setUp() = restart.install()

    @After
    fun tearDown() {
        await("no panic left running") { !graph.identityHolder().ending.value }
        restart.uninstall()
        scenario?.close()
    }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }

    private fun await(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for: $what" }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(20)
        }
    }

    private fun <T> ActivityScenario<MainActivity>.read(block: (MainActivity) -> T): T {
        var result: Result<T>? = null
        onActivity { result = runCatching { block(it) } }
        return result!!.getOrThrow()
    }

    private fun awaitChat(activity: ActivityScenario<MainActivity>) = await("the chat") {
        activity.read {
            it.startupGate.phase.value == com.bitchat.android.AppPhase.READY && it.navigator.backStack.lastOrNull() == ChatRoute
        }
    }

    private fun access(activity: MainActivity) = ChatSessionTestAccess.of(activity)

    private fun message(private: Boolean = false) = BitchatMessage(
        id = UUID.randomUUID().toString(),
        sender = "synthetic",
        content = SEEDED_TEXT,
        timestamp = Date(),
        isPrivate = private,
    )

    /** One look at the window's pixels: whether the seeded text shows. */
    private data class Sample(val shows: Boolean)

    private fun composeRoots(view: View, into: MutableList<RootForTest> = ArrayList()): List<RootForTest> {
        if (view is RootForTest) into += view
        if (view is ViewGroup) for (i in 0 until view.childCount) composeRoots(view.getChildAt(i), into)
        return into
    }

    private fun SemanticsNode.find(text: String): SemanticsNode? =
        if (config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true) this
        else children.firstNotNullOfOrNull { it.find(text) }

    /** Where the seeded text sits in the window, or null when the Compose tree does not hold it. */
    private fun seededTextBounds(activity: MainActivity): Rect? =
        composeRoots(activity.window.decorView)
            .firstNotNullOfOrNull { it.semanticsOwner.unmergedRootSemanticsNode.find(SEEDED_TEXT) }
            ?.boundsInWindow
            ?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }

    /** Copies what the window's surface holds for [region]. Works while the main thread is blocked. */
    private fun copyPixels(activity: MainActivity, region: Rect, handler: Handler): Bitmap? {
        val bitmap = Bitmap.createBitmap(region.width(), region.height(), Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(activity.window, region, bitmap, { result = it; done.countDown() }, handler)
        return if (done.await(2, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS) bitmap else null
    }

    /** Pixels that differ clearly from the region's background colour: the ink of the text. */
    private fun ink(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val background = pixels.groupBy { it }.maxByOrNull { it.value.size }!!.key
        fun channel(color: Int, shift: Int) = (color shr shift) and 0xff
        return pixels.count { color ->
            listOf(0, 8, 16).any { abs(channel(color, it) - channel(background, it)) > 40 }
        }
    }

    /**
     * Looks at the window's pixels about every 10 ms, from before the panic until it asks for the
     * restart. A pixel copy shows what is on the display, not what the store or the Compose tree
     * holds: a row fading out has left composition and still shows.
     */
    private fun samplePixels(activity: MainActivity, region: Rect, reference: Int, stop: () -> Boolean): List<Sample> {
        val thread = HandlerThread("pixel-samples").apply { start() }
        val handler = Handler(thread.looper)
        val samples = ArrayList<Sample>()
        try {
            while (!stop()) {
                val bitmap = copyPixels(activity, region, handler)
                // A copy that ended after the restart was asked for is not of the panic's process.
                if (bitmap != null && !stop()) samples += Sample(shows = ink(bitmap) >= reference / 20)
                SystemClock.sleep(10)
            }
        } finally {
            thread.quitSafely()
        }
        return samples
    }

    private fun panicAndAwaitBlankFrame(setUp: (MainActivity) -> Unit) {
        val activity = launch()
        awaitChat(activity)
        activity.onActivity { setUp(it) }
        // The screen has settled on what was seeded before the panic.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(500)

        // Without this the test could pass on a screen that never showed the seeded text.
        val region = checkNotNull(activity.read { seededTextBounds(it) }) { "the seeded text is not on the screen" }
        val handler = HandlerThread("reference").apply { start() }
        val reference = try {
            ink(checkNotNull(copyPixels(activity.read { it }, region, Handler(handler.looper))) { "no pixel copy" })
        } finally {
            handler.quitSafely()
        }
        assertTrue("the seeded text is drawn before the panic: $reference", reference > 20)

        // Stages that block the main thread long enough to be seen: they are what the screen must
        // already be blank for.
        val incoming = File(context.filesDir, "files/incoming").apply { mkdirs() }
        repeat(SLOW_WIPE_FILES) { File(incoming, "synthetic-$it").createNewFile() }

        // The main thread is blocked during the wipe, so the sampler never calls into the Activity.
        val window = activity.read { it }
        // Ends the sampler however the test ends: its own condition never holds if an await throws.
        val stopSampling = AtomicBoolean(false)
        // Set at the restart request itself: what is drawn afterwards belongs to the stand-in.
        restart.atRestart = { stopSampling.set(true) }
        val sampling = Executors.newSingleThreadExecutor()
        val seen = try {
            val samples = sampling.submit<List<Sample>> {
                samplePixels(window, region, reference) { stopSampling.get() }
            }
            activity.onActivity { access(it).panicClear().run() }
            await("the restart request") { restart.requests == 1 }
            samples.get(30, TimeUnit.SECONDS)
        } finally {
            stopSampling.set(true)
            sampling.shutdown()
            if (!sampling.awaitTermination(10, TimeUnit.SECONDS)) sampling.shutdownNow()
        }

        val blank = seen.count { !it.shows }
        assertTrue("the text was seen on the screen in some sample: $seen", seen.isNotEmpty())
        assertTrue(
            "the screen is blank before the restart: ${seen.count { it.shows }} of ${seen.size} samples still show the text",
            blank > 0,
        )
        // Once blank, the text is never drawn again.
        val firstBlank = seen.indexOfFirst { !it.shows }
        assertTrue(
            "the text came back after the screen was blank: ${seen.map { it.shows }}",
            seen.drop(firstBlank).none { it.shows },
        )
    }

    @Test
    fun aBlankFrameIsDrawnBeforeTheRestart_fromTheMainChat() {
        panicAndAwaitBlankFrame {
            graph.appStateStore().addPublicMessage(message())
        }
    }

    @Test
    fun aBlankFrameIsDrawnBeforeTheRestart_withAPrivateChatAndASheetOpen() {
        panicAndAwaitBlankFrame { activity ->
            val store = graph.appStateStore()
            store.addPublicMessage(message())
            assertTrue(store.addPrivateMessage(PEER, message(private = true)))
            activity.navigator.openPrivateChat(PEER)
            activity.navigator.goTo(SecurityVerificationRoute(PEER))
        }
    }

    /**
     * A stopped Activity draws nothing, and the panic does not wait for it: the wipe runs and the
     * restart is asked for all the same. The launch that follows opens on the empty main chat.
     */
    @Test
    fun aPanicWhileStoppedStillWipesAndAsksForTheRestart() {
        val activity = launch()
        awaitChat(activity)
        val oldScope = activity.read { access(it).chatSessionHolder().entryPoint<ChatSessionLifetimeEntryPoint>().scope() }
        graph.appStateStore().addPublicMessage(message())
        activity.onActivity { it.navigator.openPrivateChat(PEER) }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val panicClear = activity.read { access(it).panicClear() }
        var oldScopeActive = true
        restart.atRestart = { oldScopeActive = oldScope.isActive }

        activity.moveToState(Lifecycle.State.CREATED)
        activity.onActivity { panicClear.run() }
        await("the restart request") { restart.requests == 1 && !panicClear.inProgress }

        assertFalse(oldScopeActive)
        assertTrue(restart.left!!.markerPending)
        assertFalse(restart.left!!.anIdentityCouldBeBuilt)
        assertTrue(restart.nextLaunch!!.markerClear)

        activity.recreate()
        awaitChat(activity)
        assertEquals(listOf<Any>(ChatRoute), activity.read { it.navigator.snapshot() })
        val completed = context.getString(R.string.system_panic_completed)
        await("the outcome on the new chat") {
            activity.read { access(it).chatState().messages.value.map { message -> message.content } } == listOf(completed)
        }
    }

    /**
     * Reopening during the wipe: the person leaves, the wipe goes on, and the new Activity comes up
     * with a new retained lifetime. It must not start a session on the identity being wiped, and
     * cannot start a second wipe. The one panic still ends in one restart.
     */
    @Test
    fun reopeningDuringTheWipeStartsNoSessionOnTheEndingIdentityAndNoSecondPanic() {
        val first = launch()
        awaitChat(first)
        val store = graph.appStateStore()
        val repositoryField = AppStateStore::class.java.getDeclaredField("conversationRepository").apply { isAccessible = true }
        val original = repositoryField.get(store) as ConversationRepository?

        val executor = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val queued = AtomicInteger()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.incrementAndGet()
                executor.execute(block)
            }
        }
        val database = "synthetic-reopen-held-store.db"
        val held = ConversationRepository(context, dispatcher, database)
        executor.execute {
            entered.countDown()
            check(release.await(60, TimeUnit.SECONDS))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))

        var oldPanic: PanicClear? = null
        try {
            repositoryField.set(store, held)
            first.onActivity {
                oldPanic = access(it).panicClear()
                oldPanic!!.run()
            }
            await("the wipe to be held") { queued.get() == 1 && oldPanic!!.inProgress }
            val generation = graph.identityHolder().generation.value
            assertTrue(graph.identityHolder().ending.value)

            first.close()
            val second = launch()
            await("the new Activity") { second.read { it.chatSessionHolder.generation.value } == 0 }

            val heldBackScope = second.read { it.chatSessionHolder.entryPoint<ChatSessionLifetimeEntryPoint>().scope() }
            assertFalse("the new session is over before it began", heldBackScope.isActive)
            second.onActivity { activity ->
                val panic = access(activity).panicClear()
                assertNotSame(oldPanic, panic)
                panic.run()
            }
            assertEquals("no second wipe", 1, queued.get())
            assertEquals(generation, graph.identityHolder().generation.value)
            assertEquals("nothing restarts while the wipe is held", 0, restart.requests)

            release.countDown()
            await("the restart request") { restart.requests > 0 && !oldPanic!!.inProgress }
            assertEquals("one panic, one restart", 1, restart.requests)
            assertTrue(restart.left!!.markerPending)
            assertFalse(restart.left!!.anIdentityCouldBeBuilt)
        } finally {
            release.countDown()
            await("the wipe to end") { oldPanic?.inProgress != true }
            repositoryField.set(store, original)
            held.closeForTest()
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
            context.deleteDatabase(database)
        }
    }

    private fun chatViewModel(activity: MainActivity): ChatViewModel? =
        entryViewModels(activity.screenViewModels.viewModelStore).filterIsInstance<ChatViewModel>().singleOrNull()
}
