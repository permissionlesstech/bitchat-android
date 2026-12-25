package com.bitchat.watch.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent

/** Asks the system's speech recognizer for one utterance. */
internal fun dictationIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak")
}

/** False on a watch where Dictate would have nothing to open. */
internal fun canDictate(packages: PackageManager): Boolean =
    dictationIntent().resolveActivity(packages) != null
