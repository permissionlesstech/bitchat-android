package com.bitchat.android.panic

import android.app.ActivityManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProcessRestarterTest {

    @Test
    fun `always reopens when onlyIfInFront is false`() {
        var importanceCalled = false
        val result = AppProcessRestarter.shouldReopen(onlyIfInFront = false) {
            importanceCalled = true
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        }
        assertTrue(result)
        assertFalse(importanceCalled)
    }

    @Test
    fun `reopens when onlyIfInFront is true and process is foreground`() {
        val result = AppProcessRestarter.shouldReopen(onlyIfInFront = true) {
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
        assertTrue(result)
    }

    @Test
    fun `does not reopen when onlyIfInFront is true and process is backgrounded`() {
        val result = AppProcessRestarter.shouldReopen(onlyIfInFront = true) {
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        }
        assertFalse(result)
    }

    @Test
    fun `fails safe without reopening when importance lookup throws`() {
        val result = AppProcessRestarter.shouldReopen(onlyIfInFront = true) {
            throw SecurityException("simulated failure")
        }
        assertFalse(result)
    }
}
