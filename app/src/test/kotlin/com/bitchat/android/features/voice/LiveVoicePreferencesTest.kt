package com.bitchat.android.features.voice

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LiveVoicePreferencesTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    private fun settings() = application.getSharedPreferences("bitchat_settings", Context.MODE_PRIVATE)

    @Before
    fun clearSettings() {
        settings().edit().clear().commit()
    }

    @After
    fun tearDown() {
        settings().edit().clear().commit()
    }

    @Test
    fun liveVoiceIsOffWhenUserHasNeverChosen() {
        assertFalse(LiveVoicePreferences.isEnabled(application))
    }

    @Test
    fun userCanOptIntoLiveVoice() {
        LiveVoicePreferences.setEnabled(application, true)

        assertTrue(LiveVoicePreferences.isEnabled(application))
    }

    @Test
    fun resetReturnsOptedInLiveVoiceToOff() {
        LiveVoicePreferences.setEnabled(application, true)

        assertTrue(LiveVoicePreferences.reset(application))

        assertFalse(LiveVoicePreferences.isEnabled(application))
    }

    @Test
    fun resetReportsWriteThatDidNotReachStorage() {
        val failingEditor = mock<SharedPreferences.Editor> {
            on { remove(any()) } doReturn it
            on { commit() } doReturn false
        }
        val failingPreferences = mock<SharedPreferences> { on { edit() } doReturn failingEditor }
        val context = mock<Context> {
            on { getSharedPreferences(any(), any()) } doReturn failingPreferences
        }
        whenever(context.applicationContext).thenReturn(context)

        assertFalse(LiveVoicePreferences.reset(context))
    }

    @Test
    fun resetLeavesOtherSettingsUntouched() {
        settings().edit().putBoolean("unrelated.setting", true).commit()
        LiveVoicePreferences.setEnabled(application, true)

        LiveVoicePreferences.reset(application)

        assertTrue(settings().getBoolean("unrelated.setting", false))
    }
}
