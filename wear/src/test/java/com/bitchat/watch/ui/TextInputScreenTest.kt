package com.bitchat.watch.ui

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.speech.RecognizerIntent
import com.bitchat.watch.ui.theme.BitchatWearTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    // A sandbox of its own, see WearMotionTest.
    instrumentedPackages = ["com.bitchat.watch.ui.textinput.sandbox"],
)
class TextInputScreenTest {
    @get:Rule
    val ui = WearMotionRule()

    private val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
    private val recognizer = ComponentName("example.speech", "example.speech.Recognizer")

    private fun installDictation() {
        packages.addActivityIfNotPresent(recognizer)
        packages.addIntentFilterForActivity(
            recognizer,
            IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { addCategory("android.intent.category.DEFAULT") }
        )
    }

    private fun show() = ui.show {
        BitchatWearTheme { TextInputScreen(recipient = null, autoFocus = false, onSend = {}) }
    }

    @Test
    fun `dictation is offered where the watch has it`() {
        installDictation()
        show()
        assertNotNull(ui.boundsOf("Dictate"))
        assertNotNull(ui.boundsOf("Send"))
    }

    @Test
    fun `without dictation there is no button for it`() {
        show()
        assertNull(ui.boundsOf("Dictate"))
        assertNotNull(ui.boundsOf("Send"))
    }

    @Test
    fun `dictation that is gone when it is tapped does not crash`() {
        installDictation()
        show()
        packages.removeActivity(recognizer)
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        ui.press("Dictate")
        assertNull(ui.boundsOf("Dictate"))
    }
}
