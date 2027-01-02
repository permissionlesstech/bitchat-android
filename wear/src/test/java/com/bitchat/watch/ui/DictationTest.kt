package com.bitchat.watch.ui

import android.content.ComponentName
import android.content.IntentFilter
import android.speech.RecognizerIntent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DictationTest {
    private val packages = RuntimeEnvironment.getApplication().packageManager

    @Test
    fun `no recognizer means no dictation`() {
        assertFalse(canDictate(packages))
    }

    @Test
    fun `an installed recognizer allows dictation`() {
        val recognizer = ComponentName("com.example.speech", "com.example.speech.Recognize")
        shadowOf(packages).addActivityIfNotPresent(recognizer)
        shadowOf(packages).addIntentFilterForActivity(
            recognizer,
            IntentFilter(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                addCategory("android.intent.category.DEFAULT")
            },
        )
        assertTrue(canDictate(packages))
    }
}
