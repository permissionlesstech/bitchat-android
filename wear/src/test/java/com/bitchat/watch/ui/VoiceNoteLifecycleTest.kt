package com.bitchat.watch.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceNoteLifecycleTest {
    @get:Rule
    val watch = WearMotionRule()

    private var discards = 0
    private var shown by mutableStateOf(true)
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    private fun show() = watch.show {
        CompositionLocalProvider(LocalLifecycleOwner provides owner) {
            if (shown) DiscardVoiceNoteOnLeave { discards++ }
        }
    }

    @Test
    fun `leaving the screen discards the take`() {
        show()
        shown = false
        watch.frames(2)
        assertEquals(1, discards)
    }

    @Test
    fun `the watch going to sleep discards the take`() {
        show()
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        watch.frames(2)
        assertEquals(1, discards)
    }
}
