package com.bitchat.android.ui

import android.app.Application
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class AppStringsLanguageTest {

    @Test
    fun `texts written outside a screen follow the language chosen in the app on Android 12`() {
        val app = RuntimeEnvironment.getApplication()
        // Where AppCompat keeps the choice before Android 13.
        app.openFileOutput("androidx.appcompat.app.AppCompatDelegate.application_locales_record_file", 0).use {
            it.write("""<?xml version='1.0' encoding='UTF-8'?><locales application_locales="de" />""".toByteArray())
        }
        val german = app.createConfigurationContext(
            android.content.res.Configuration(app.resources.configuration).apply { setLocale(Locale.GERMAN) }
        ).getString(android.R.string.cancel)

        assertNotEquals(german, app.getString(android.R.string.cancel))
        assertEquals(german, app.appStrings().get(android.R.string.cancel))
    }
}
