package com.bitchat.android.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.services.AppStateStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LiveVoicePanicResetInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun panicWipeTurnsOptedInLiveVoiceBackOff() {
        LiveVoicePreferences.setEnabled(context, true)
        assertTrue(LiveVoicePreferences.isEnabled(context))

        val previousIds = AppStateStore.publicMessages.value.map { it.id }.toSet()
        val viewModel = ViewModelProvider(compose.activity)[ChatViewModel::class.java]
        compose.runOnIdle { viewModel.panicClearAllData() }
        compose.waitUntil(30_000) {
            AppStateStore.publicMessages.value.any {
                it.id !in previousIds && it.content == context.getString(R.string.system_panic_completed)
            }
        }

        assertFalse(LiveVoicePreferences.isEnabled(context))
    }
}
