package com.bitchat.android.panic

import android.app.ActivityManager.RunningAppProcessInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProcessRestarterTest {

    @Test
    fun `a restart that always reopens does not ask what is in front`() {
        assertTrue(AppProcessRestarter.shouldReopen(onlyIfInFront = false) { error("not asked") })
    }

    @Test
    fun `asked to reopen only if in front it reopens while the app holds the resumed Activity`() {
        assertTrue(AppProcessRestarter.shouldReopen(onlyIfInFront = true) { RunningAppProcessInfo.IMPORTANCE_FOREGROUND })
    }

    @Test
    fun `asked to reopen only if in front it opens nothing once the app has been left`() {
        // What the system reports after Home or with Recents up: the foreground service, or less.
        for (importance in listOf(
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            RunningAppProcessInfo.IMPORTANCE_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_CACHED,
        )) {
            assertFalse("importance $importance", AppProcessRestarter.shouldReopen(onlyIfInFront = true) { importance })
        }
    }

    @Test
    fun `when what is in front cannot be read nothing is opened`() {
        assertFalse(AppProcessRestarter.shouldReopen(onlyIfInFront = true) { error("synthetic") })
    }
}
