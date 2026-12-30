package com.bitchat.android.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Shows [WipeIncompleteScreen] and starts [onRetryWipe] once, as it ends in a new process. */
@Composable
internal fun WipeRecovery(onRetryWipe: () -> Unit) {
    var isRetrying by remember { mutableStateOf(false) }
    WipeIncompleteScreen(
        isRetrying = isRetrying,
        onRetryWipe = {
            if (isRetrying) return@WipeIncompleteScreen
            isRetrying = true
            onRetryWipe()
        }
    )
}
