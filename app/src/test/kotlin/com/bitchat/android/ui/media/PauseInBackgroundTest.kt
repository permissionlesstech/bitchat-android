package com.bitchat.android.ui.media

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class PauseInBackgroundTest {
    private var pauses = 0
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    @Test
    fun `stopping the app pauses`() {
        owner.lifecycle.addObserver(PauseInBackground { pauses++ })
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(1, pauses)
    }

    @Test
    fun `losing focus alone does not pause`() {
        owner.lifecycle.addObserver(PauseInBackground { pauses++ })
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        assertEquals(0, pauses)
    }
}
