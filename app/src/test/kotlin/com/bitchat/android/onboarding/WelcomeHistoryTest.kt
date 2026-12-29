package com.bitchat.android.onboarding

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WelcomeHistoryTest {
    private val prefs = ApplicationProvider.getApplicationContext<Application>()
        .getSharedPreferences("welcome_history_test", Context.MODE_PRIVATE)

    private fun history(fresh: Boolean = true) = WelcomeHistory(prefs) { fresh }

    @Test
    fun `a fresh install gets the welcome once`() {
        val first = history()
        assertTrue(first.isDue.value)

        first.finish()
        assertFalse(first.isDue.value)
        assertFalse(history().isDue.value)
    }

    @Test
    fun `an update never shows it, also not after a later fresh-looking start`() {
        assertFalse(history(fresh = false).isDue.value)
        assertFalse(history(fresh = true).isDue.value)
    }

    @Test
    fun `people who finished the old onboarding never see it`() {
        prefs.edit().putBoolean(WelcomeHistory.LEGACY_ONBOARDED, true).commit()
        assertFalse(history().isDue.value)
    }

    @Test
    fun `left unfinished, it comes back on the next start`() {
        assertTrue(history().isDue.value)
        assertTrue(history().isDue.value)
    }
}
