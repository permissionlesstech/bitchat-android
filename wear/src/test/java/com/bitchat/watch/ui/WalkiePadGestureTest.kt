package com.bitchat.watch.ui

import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WalkiePadGestureTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)

    /** The pad animates while on air. Left open, it moves the clock of the tests that follow. */
    @After
    fun closeActivity() {
        controller.close()
    }

    private fun mountPad(releases: MutableList<Boolean>): ComposeView {
        val activity = controller.setup().get()
        val view = ComposeView(activity).apply {
            setContent {
                WalkiePad(
                    active = true,
                    mode = WalkieMode.ON_AIR,
                    accent = Color.Green,
                    diameter = 120.dp,
                    showSentGlyph = false,
                    shakeOffset = { 0f },
                    onPress = { true },
                    onCancelArmedChange = {},
                    onRelease = { cancel -> releases += cancel },
                )
            }
        }
        activity.setContentView(view)
        val spec = View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, 240, 240)
        shadowOf(Looper.getMainLooper()).idle()
        return view
    }

    private fun dispatch(view: View, downTime: Long, eventTime: Long, action: Int) {
        val event = MotionEvent.obtain(downTime, eventTime, action, 120f, 120f, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `lifting the finger cleanly releases to send`() {
        val releases = mutableListOf<Boolean>()
        val view = mountPad(releases)

        dispatch(view, downTime = 1_000L, eventTime = 1_000L, action = MotionEvent.ACTION_DOWN)
        dispatch(view, downTime = 1_000L, eventTime = 1_200L, action = MotionEvent.ACTION_UP)

        assertEquals(listOf(false), releases)
    }

    @Test
    fun `cancelling the touch mid-hold releases as canceled instead of sending`() {
        val releases = mutableListOf<Boolean>()
        val view = mountPad(releases)

        dispatch(view, downTime = 1_000L, eventTime = 1_000L, action = MotionEvent.ACTION_DOWN)
        dispatch(view, downTime = 1_000L, eventTime = 1_200L, action = MotionEvent.ACTION_CANCEL)

        assertEquals(listOf(true), releases)
    }
}
