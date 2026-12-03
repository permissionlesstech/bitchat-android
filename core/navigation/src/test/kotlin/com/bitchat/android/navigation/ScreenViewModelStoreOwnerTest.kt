package com.bitchat.android.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.lifecycle.RetainedLifecycle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenViewModelStoreOwnerTest {

    private class Tracked : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private class FakeLifecycle : ActivityRetainedLifecycle {
        private val listeners = ArrayList<RetainedLifecycle.OnClearedListener>()
        override fun addOnClearedListener(listener: RetainedLifecycle.OnClearedListener) {
            listeners += listener
        }
        override fun removeOnClearedListener(listener: RetainedLifecycle.OnClearedListener) {
            listeners -= listener
        }
        fun clear() = listeners.toList().forEach { it.onCleared() }
    }

    private val lifecycle = FakeLifecycle()
    private val owner = ScreenViewModelStoreOwner(lifecycle)

    private fun tracked(): Tracked = ViewModelProvider.create(
        owner,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = Tracked() as T
        },
    )[Tracked::class.java]

    @Test
    fun `the store keeps its viewmodels`() {
        val kept = tracked()

        assertSame(kept, tracked())
        assertFalse(kept.cleared)
    }

    @Test
    fun `the retained lifecycle clearing clears the viewmodels`() {
        val live = tracked()

        lifecycle.clear()

        assertTrue(live.cleared)
    }
}
