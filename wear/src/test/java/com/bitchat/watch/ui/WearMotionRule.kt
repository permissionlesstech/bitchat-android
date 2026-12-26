package com.bitchat.watch.ui

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.toSize
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/**
 * Shows watch UI and steps through its frames one by one.
 *
 * The frame clock is its own: the one Compose keeps for the process stops with the first test.
 */
class WearMotionRule : ExternalResource() {
    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var root: RootForTest
    private lateinit var scope: CoroutineScope
    private lateinit var recomposer: Recomposer
    private val clock = BroadcastFrameClock()
    private val fullSpeed = object : MotionDurationScale {
        override val scaleFactor = 1f
    }

    /** Whether something still asks for frames. */
    val isMoving: Boolean get() = clock.hasAwaiters

    override fun before() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager)
            .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        controller = Robolectric.buildActivity(ComponentActivity::class.java)
        val context = Handler(Looper.getMainLooper()).asCoroutineDispatcher() + clock + fullSpeed
        scope = CoroutineScope(context)
        recomposer = Recomposer(context)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
    }

    override fun after() {
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun show(content: @Composable () -> Unit) {
        controller.create()
        controller.get().setContent(recomposer, content)
        controller.start().resume().visible()
        root = controller.get().window.decorView.composeRoot()!!
        frames(60)
    }

    fun frames(count: Int, onEach: () -> Unit = {}) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
        frameMs += FRAME_MS
        clock.sendFrame(frameMs * 1_000_000)
        shadowOf(Looper.getMainLooper()).idle()
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        root.measureAndLayoutForTest()
        onEach()
    }

    /** Puts a finger on [text] and lifts it after [holdMs], [moveBy] further on. */
    fun press(text: String, holdMs: Long = 48, moveBy: Offset = Offset.Zero) =
        pressAt(checkNotNull(boundsOf(text)) { "$text is not shown" }.center, holdMs, moveBy)

    fun pressAt(at: Offset, holdMs: Long = 48, moveBy: Offset = Offset.Zero) {
        touch(MotionEvent.ACTION_DOWN, at.x, at.y)
        frames((holdMs / FRAME_MS).toInt())
        if (moveBy != Offset.Zero) {
            touch(MotionEvent.ACTION_MOVE, at.x + moveBy.x, at.y + moveBy.y)
            frames(2)
        }
        touch(MotionEvent.ACTION_UP, at.x + moveBy.x, at.y + moveBy.y)
        frames(30)
    }

    fun back() {
        controller.get().onBackPressedDispatcher.onBackPressed()
        frames(30)
    }

    /** The app leaves the display, as when the watch goes to sleep. */
    fun leave() {
        controller.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun tapCenter() {
        val view = controller.get().window.decorView
        touch(MotionEvent.ACTION_DOWN, view.width / 2f, view.height / 2f)
        frames(2)
        touch(MotionEvent.ACTION_UP, view.width / 2f, view.height / 2f)
    }

    /** Where [text] stands: at first, and on each frame that follows [change]. */
    fun track(text: String, count: Int = 45, change: () -> Unit): List<Rect?> {
        val seen = mutableListOf(boundsOf(text))
        change()
        frames(count) { seen += boundsOf(text) }
        return seen
    }

    /** Where the text or description stands in the window, also beyond its edges; null if absent. */
    fun boundsOf(text: String): Rect? = root.semanticsOwner
        .getAllSemanticsNodes(mergingEnabled = false)
        .firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true ||
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
        }
        ?.let { Rect(it.positionInRoot, it.size.toSize()) }

    /** How often [text] is shown. */
    fun count(text: String): Int = root.semanticsOwner
        .getAllSemanticsNodes(mergingEnabled = false)
        .count { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }

    /** Moves a finger up the middle of the display by [pixels], or down if negative. */
    fun drag(pixels: Float, steps: Int = 8, lift: Boolean = true) {
        val window = controller.get().window.decorView
        val x = window.width / 2f
        val y = window.height / 2f + pixels / 2
        touch(MotionEvent.ACTION_DOWN, x, y)
        for (step in 1..steps) {
            frames(1)
            touch(MotionEvent.ACTION_MOVE, x, y - pixels * step / steps)
        }
        frames(4)
        if (lift) touch(MotionEvent.ACTION_UP, x, y - pixels)
    }

    private var frameMs = 0L
    private var downAt = 0L

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val event = MotionEvent.obtain(downAt, now, action, x, y, 0)
        controller.get().dispatchTouchEvent(event)
        event.recycle()
    }

    private fun View.composeRoot(): RootForTest? = when (this) {
        is RootForTest -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).composeRoot() }
        else -> null
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
