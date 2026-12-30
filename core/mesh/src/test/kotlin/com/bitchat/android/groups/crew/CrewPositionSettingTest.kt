package com.bitchat.android.groups.crew

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CrewPositionSettingTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `our position stays off the radar until the user shows it, and the choice is kept`() {
        assertFalse(CrewPositionSetting(app).isOn.value)

        CrewPositionSetting(app).set(true)
        assertTrue(CrewPositionSetting(app).isOn.value)

        CrewPositionSetting(app).set(false)
        assertFalse(CrewPositionSetting(app).isOn.value)
    }
}
